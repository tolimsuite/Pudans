package cn.tolim.pudans.core.creation.task;

import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.core.creation.provider.ProviderFailureClassifier;
import cn.tolim.pudans.infra.redis.ReactiveRedisTokenLease.TokenLease;
import cn.tolim.pudans.infra.r2dbc.creation.GenerationTaskStore;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

@Slf4j
@Component
@RequiredArgsConstructor
public class GenerationTaskWorker {

    // MiniMax-H3 官方最大并行任务数为 30。
    private static final int CONCURRENCY = 30;

    private static final Duration READ_BLOCK = Duration.ofSeconds(2);

    private static final Duration POLL_INTERVAL = Duration.ofMillis(250);

    private static final Duration CLAIM_IDLE = Duration.ofMinutes(2);

    private static final Duration RECOVERY_AGE = Duration.ofMinutes(1);

    private static final long RECOVERY_DELAY_MS = 60_000L;

    private static final Duration RETRY_DELAY = Duration.ofSeconds(5);

    private static final int RECOVERY_LIMIT = 200;

    private final AiTaskQueue queue;

    private final GenerationTaskLeases leases;

    private final GenerationTasks tasks;

    private final GenerationTaskPipeline pipeline;

    private final GenerationTaskStore store;

    private final AtomicBoolean running = new AtomicBoolean();

    private final AtomicBoolean recovering = new AtomicBoolean();

    private final AtomicInteger active = new AtomicInteger();

    private final Sinks.Many<AiTaskQueue.Message> inbox =
            Sinks.many().unicast().onBackpressureBuffer();

    private final String consumerName =
            "pudans-ai-" + UUID.randomUUID().toString().substring(0, 8);

    private Clock clock = Clock.systemUTC();

    private Disposable subscription;

    // 扩展初始化后再启动消费，避免提前访问未注册的资源。
    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady(ApplicationReadyEvent ignored) {
        start();
    }

    void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        subscription = initializeWithRetry()
                .then(Mono.defer(this::runWorkers))
                .subscribe(
                        ignored -> {},
                        error -> log.error("生成任务 worker 已停止", error));
    }

    // 启动恢复之外持续补偿丢失的队列消息。
    @Scheduled(fixedDelay = RECOVERY_DELAY_MS, initialDelay = RECOVERY_DELAY_MS)
    public void scheduleRecovery() {
        if (!recovering.compareAndSet(false, true)) {
            return;
        }
        recoverStale()
                .subscribeOn(Schedulers.boundedElastic())
                .doFinally(signal -> recovering.set(false))
                .subscribe(
                        ignored -> {},
                        error -> log.warn("生成任务恢复扫描失败", error));
    }

    // 关闭时停止领取消息，正在处理的订阅随后释放各自租约。
    @PreDestroy
    public void stop() {
        running.set(false);
        inbox.tryEmitComplete();
        if (subscription != null) {
            subscription.dispose();
        }
    }

    Mono<Void> recoverStale() {
        var olderThan = now().minus(RECOVERY_AGE);
        return store
                .listRecoverable(olderThan, RECOVERY_LIMIT)
                .concatMap(task -> queue.enqueue(task.id(), "recovery"))
                .then();
    }

    Mono<Void> processMessage(AiTaskQueue.Message message) {
        if (message.taskId() == null) {
            return queue.deadLetter(
                    message.recordId(), null, "invalid-task-id");
        }
        return tasks
                .find(message.taskId())
                .switchIfEmpty(Mono.defer(() -> queue
                        .deadLetter(message.recordId(), message.taskId(), "task-not-found")
                        .then(Mono.empty())))
                .flatMap(task -> processTask(message, task));
    }

    private Mono<Void> initialize() {
        return queue.ensureGroup().then(recoverStale());
    }

    private Mono<Void> initializeWithRetry() {
        return initialize().onErrorResume(error -> {
            log.warn("生成任务 worker 初始化失败，稍后重试", error);
            return Mono.delay(RETRY_DELAY).then(Mono.defer(() -> running.get()
                    ? initializeWithRetry()
                    : Mono.empty()));
        });
    }

    private Mono<Void> runWorkers() {
        return Mono.when(
                inbox.asFlux()
                        .flatMap(this::processQueuedMessage, CONCURRENCY)
                        .then(),
                consumeLoop());
    }

    private Mono<Void> consumeLoop() {
        return Flux.interval(POLL_INTERVAL)
                .onBackpressureDrop()
                .takeWhile(ignored -> running.get())
                .concatMap(ignored -> dispatchBatch())
                .then();
    }

    private Mono<Void> dispatchBatch() {
        return Flux.concat(Flux.defer(this::readAvailable), Flux.defer(this::claimAvailable))
                .distinct(AiTaskQueue.Message::recordId)
                .doOnNext(this::dispatch)
                .then()
                .onErrorResume(error -> {
                    log.warn("生成任务队列读取失败", error);
                    return Mono.delay(RETRY_DELAY).then();
                });
    }

    private Flux<AiTaskQueue.Message> readAvailable() {
        var available = CONCURRENCY - active.get();
        return available <= 0 ? Flux.empty() : queue.read(consumerName, available, READ_BLOCK);
    }

    private Flux<AiTaskQueue.Message> claimAvailable() {
        var available = CONCURRENCY - active.get();
        return available <= 0
                ? Flux.empty()
                : queue.autoClaim(consumerName, CLAIM_IDLE, available);
    }

    // 读取与执行解耦，任意任务完成都立即释放一个消费名额。
    private void dispatch(AiTaskQueue.Message message) {
        active.incrementAndGet();
        var result = inbox.tryEmitNext(message);
        if (result.isFailure()) {
            active.decrementAndGet();
            log.warn(
                    "生成任务消息入队失败：record={}, result={}",
                    message.recordId(),
                    result);
        }
    }

    private Mono<Void> processQueuedMessage(AiTaskQueue.Message message) {
        return processMessage(message)
                .onErrorResume(error -> {
                    log.warn(
                            "生成任务消息处理失败：record={}",
                            message.recordId(),
                            error);
                    return Mono.empty();
                })
                .doFinally(signal -> active.decrementAndGet());
    }

    private Mono<Void> processTask(
            AiTaskQueue.Message message,
            GenerationTask task) {
        if (task.terminal()) {
            return queue.acknowledge(message.recordId());
        }
        if (task.status() == GenerationTask.Status.RETRY_QUEUED) {
            return tasks.latestAttempt(task.id()).flatMap(latest -> {
                if (latest.isEmpty()) {
                    return processWithAttemptBudget(message, task);
                }
                var attempt = latest.get();
                var classification = ProviderFailureClassifier.classify(
                        attempt.errorCode(),
                        attempt.errorMessage(),
                        null,
                        null,
                        ProviderFailureClassifier.Stage.RETRY);
                // 本地输入失败可由用户修复配置后手动重试。
                if (classification.retryable() || classification.kind() == ProviderFailureClassifier.Kind.LOCAL) {
                    return processWithAttemptBudget(message, task);
                }
                return pipeline
                        .terminate(task, classification.errorCode(), classification.errorMessage())
                        .then(queue.deadLetter(
                                message.recordId(), task.id(), "terminal-retry-blocked"));
            });
        }
        return processWithAttemptBudget(message, task);
    }

    private Mono<Void> processWithAttemptBudget(
            AiTaskQueue.Message message, GenerationTask task) {
        return store
                .countAttempts(task.id())
                .flatMap(count -> count >= GenerationTaskKeys.MAX_ATTEMPTS
                        ? pipeline
                                .exhaust(task)
                                .then(queue.deadLetter(
                                        message.recordId(),
                                        task.id(),
                                        "attempts-exhausted"))
                        : leases
                                .acquire(task.id())
                                .map(Optional::of)
                                .defaultIfEmpty(Optional.empty())
                                .flatMap(lease -> lease.isPresent()
                                        ? execute(message, task, lease.get())
                                        : leases
                                                .alive(task.id())
                                                .flatMap(alive -> alive
                                                        ? queue.acknowledge(message.recordId())
                                                                .then(Mono.empty())
                                                        : Mono.empty())));
    }

    private Mono<Void> execute(
            AiTaskQueue.Message message,
            GenerationTask task,
            TokenLease lease) {
        var leaseLost = Sinks.<Void>empty();
        var heartbeat = leases
                .heartbeats(lease, consumerName)
                .doOnNext(alive -> {
                    if (!alive) {
                        leaseLost.tryEmitEmpty();
                    }
                })
                .onErrorResume(error -> {
                    log.warn("生成任务心跳失败：task={}", task.id(), error);
                    leaseLost.tryEmitEmpty();
                    return Mono.empty();
                })
                .subscribe();
        return pipeline
                .process(task.id())
                .takeUntilOther(leaseLost.asMono())
                .flatMap(result -> result.terminal()
                        ? queue.acknowledge(message.recordId())
                        : Mono.empty())
                .doFinally(signal -> {
                    heartbeat.dispose();
                    leases.release(lease).subscribe(
                            ignored -> {},
                            error -> log.warn("释放生成任务租约失败：task={}", task.id(), error));
                });
    }

    private Instant now() {
        return clock.instant();
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }
}
