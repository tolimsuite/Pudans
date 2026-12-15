package cn.tolim.pudans.core.creation.task;

import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.core.creation.provider.ProviderFailureClassifier;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.properties.CreationProperties;
import cn.tolim.pudans.infra.redis.ReactiveRedisChannelLimits;
import cn.tolim.pudans.infra.redis.ReactiveRedisTokenLease.TokenLease;
import cn.tolim.pudans.infra.r2dbc.creation.GenerationTaskStore;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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

    private static final Duration READ_BLOCK = Duration.ofSeconds(2);

    private static final Duration POLL_INTERVAL = Duration.ofMillis(250);

    private static final Duration CLAIM_IDLE = Duration.ofMinutes(2);

    private static final Duration RECOVERY_AGE = Duration.ofMinutes(1);

    private static final long RECOVERY_DELAY_MS = 60_000L;

    private static final Duration RETRY_DELAY = Duration.ofSeconds(5);

    private static final long RETRY_PROMOTE_DELAY_MS = 1_000L;

    private static final long QUEUE_METRICS_REFRESH_MS = 5_000L;

    private static final long CHANNEL_SLOT_RENEW_MS = 30_000L;

    private static final Duration TRANSIENT_RETRY_DELAY = Duration.ofSeconds(2);

    private final AiTaskQueue queue;

    private final GenerationTaskLeases leases;

    private final GenerationTasks tasks;

    private final GenerationTaskPipeline pipeline;

    private final GenerationTaskStore store;

    private final ReactiveRedisChannelLimits channelLimits;

    private final AiTaskRetryQueue retryQueue;

    private final CreationProperties properties;

    private final GenerationTaskMetrics metrics;

    private final AtomicBoolean running = new AtomicBoolean();

    private final AtomicBoolean recovering = new AtomicBoolean();

    private final AtomicBoolean promoting = new AtomicBoolean();

    private final AtomicInteger active = new AtomicInteger();

    private final Sinks.Many<AiTaskQueue.Message> inbox =
            Sinks.many().unicast().onBackpressureBuffer();

    private final ConcurrentHashMap<UUID, ReactiveRedisChannelLimits.Slot> retainedChannelSlots =
            new ConcurrentHashMap<>();

    private volatile RecoveryCursor recoveryCursor;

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
        metrics.concurrency(workerConcurrency());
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
        var limit = properties.getRecoveryLimit();
        var cursor = recoveryCursor;
        var candidates = cursor == null
                ? store.listRecoverable(olderThan, limit)
                : store.listRecoverableAfter(olderThan, cursor.createdAt(), cursor.id(), limit);
        return candidates.collectList().flatMap(tasks -> {
            if (tasks.isEmpty()) {
                recoveryCursor = null;
                return Mono.empty();
            }
            return Flux.fromIterable(tasks)
                    .concatMap(this::recoverTask)
                    .then(Mono.defer(() -> {
                        var last = tasks.get(tasks.size() - 1);
                        recoveryCursor = tasks.size() < limit
                                ? null
                                : new RecoveryCursor(last.createdAt(), last.id());
                        return Mono.empty();
                    }));
        });
    }

    private Mono<Void> recoverTask(GenerationTask task) {
        return queue.enqueued(task.id()).flatMap(enqueued -> Boolean.TRUE.equals(enqueued)
                ? Mono.empty()
                : retryQueue.scheduled(task.id()).flatMap(scheduled -> Boolean.TRUE.equals(scheduled)
                        ? Mono.empty()
                        : leases
                                .claimRecovery(task.id())
                                .flatMap(claimed -> Boolean.TRUE.equals(claimed)
                                        ? queue.enqueue(task.id(), "recovery").then()
                                        : Mono.empty())
                                .onErrorResume(error -> leases
                                        .releaseRecovery(task.id())
                                        .onErrorResume(ignored -> Mono.empty())
                                        .then(Mono.error(error)))));
    }

    @Scheduled(fixedDelay = RETRY_PROMOTE_DELAY_MS, initialDelay = RETRY_PROMOTE_DELAY_MS)
    public void scheduleRetries() {
        if (!promoting.compareAndSet(false, true)) {
            return;
        }
        promoteDueRetries()
                .subscribeOn(Schedulers.boundedElastic())
                .doFinally(signal -> promoting.set(false))
                .subscribe(
                        ignored -> {},
                        error -> log.warn("生成任务延迟重试提升失败", error));
    }

    Mono<Void> promoteDueRetries() {
        return retryQueue
                .due(now(), properties.getRetryPromoteBatchSize())
                .concatMap(taskId -> queue.enqueue(taskId, "retry-due")
                        .then()
                        .onErrorResume(error -> {
                            log.warn("提升到期重试失败，重新安排任务：task={}", taskId, error);
                            return retryQueue
                                    .schedule(taskId, now())
                                    .onErrorResume(ignored -> {
                                        log.warn("重新安排到期重试失败：task={}", taskId, ignored);
                                        return Mono.empty();
                                    });
                        }))
                .then();
    }

    @Scheduled(fixedDelay = QUEUE_METRICS_REFRESH_MS, initialDelay = QUEUE_METRICS_REFRESH_MS)
    public void refreshQueueMetrics() {
        Mono.zip(queue.depth(), retryQueue.depth())
                .subscribe(
                        counts -> {
                            metrics.queueDepth(counts.getT1());
                            metrics.delayedRetryDepth(counts.getT2());
                        },
                        error -> log.warn("刷新生成任务队列指标失败", error));
    }

    @Scheduled(fixedDelay = CHANNEL_SLOT_RENEW_MS, initialDelay = CHANNEL_SLOT_RENEW_MS)
    public void renewChannelSlots() {
        renewRetainedChannelSlots().subscribe(
                ignored -> {},
                error -> log.warn("续租保留渠道名额失败", error));
    }

    Mono<Void> renewRetainedChannelSlots() {
        if (retainedChannelSlots.isEmpty()) {
            return Mono.empty();
        }
        return Flux.fromIterable(new ArrayList<>(retainedChannelSlots.entrySet()))
                .concatMap(this::renewRetainedSlot)
                .then();
    }

    private Mono<Void> renewRetainedSlot(
            Map.Entry<UUID, ReactiveRedisChannelLimits.Slot> entry) {
        return store
                .findById(entry.getKey())
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(found -> found
                        .map(task -> task.terminal()
                                ? releaseTerminalRetainedSlot(entry)
                                : renewSlot(entry))
                        .orElseGet(() -> releaseTerminalRetainedSlot(entry)))
                .onErrorResume(error -> {
                    log.warn("检查保留渠道名额任务状态失败，继续续租：task={}", entry.getKey(), error);
                    return renewSlot(entry);
                });
    }

    private Mono<Void> renewSlot(
            Map.Entry<UUID, ReactiveRedisChannelLimits.Slot> entry) {
        return channelLimits
                .renew(entry.getValue())
                .onErrorResume(error -> {
                    log.warn("续租保留渠道名额失败：task={}", entry.getKey(), error);
                    return Mono.just(true);
                })
                .doOnNext(renewed -> {
                    if (!Boolean.TRUE.equals(renewed)) {
                        retainedChannelSlots.remove(entry.getKey(), entry.getValue());
                    }
                })
                .then();
    }

    private Mono<Void> releaseTerminalRetainedSlot(
            Map.Entry<UUID, ReactiveRedisChannelLimits.Slot> entry) {
        if (retainedChannelSlots.remove(entry.getKey(), entry.getValue())) {
            releaseSlotQuietly(entry.getKey(), entry.getValue());
        }
        return Mono.empty();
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
                        .flatMap(this::processQueuedMessage, workerConcurrency())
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
        var available = workerConcurrency() - active.get();
        return available <= 0 ? Flux.empty() : queue.read(consumerName, available, READ_BLOCK);
    }

    private Flux<AiTaskQueue.Message> claimAvailable() {
        var available = workerConcurrency() - active.get();
        return available <= 0
                ? Flux.empty()
                : queue.autoClaim(consumerName, CLAIM_IDLE, available);
    }

    // 读取与执行解耦，任意任务完成都立即释放一个消费名额。
    private void dispatch(AiTaskQueue.Message message) {
        active.incrementAndGet();
        metrics.active(active.get());
        var result = inbox.tryEmitNext(message);
        if (result.isFailure()) {
            active.decrementAndGet();
            metrics.active(active.get());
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
                            "生成任务消息处理失败，稍后重试：record={}",
                            message.recordId(),
                            error);
                    return message.taskId() == null
                            ? Mono.empty()
                            : deferMessage(message, message.taskId())
                                    .onErrorResume(ignored -> Mono.empty());
                })
                .doFinally(signal -> {
                    active.decrementAndGet();
                    metrics.active(active.get());
                });
    }

    private Mono<Void> processTask(
            AiTaskQueue.Message message,
            GenerationTask task) {
        if (task.terminal()) {
            releaseRetainedChannelSlot(task.id());
            return queue.acknowledge(message.recordId(), task.id());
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
                if (ProviderFailureClassifier.canRetry(classification)) {
                    return processWithAttemptBudget(message, task);
                }
                releaseRetainedChannelSlot(task.id());
                return pipeline
                        .terminate(task, classification.errorCode(), classification.errorMessage())
                        .then(queue.deadLetter(
                                message.recordId(), task.id(), "terminal-retry-blocked"));
            });
        }
        if (task.status() == GenerationTask.Status.QUEUED) {
            return processWithAttemptBudget(message, task);
        }
        return processWithLease(message, task);
    }

    private Mono<Void> processWithAttemptBudget(
            AiTaskQueue.Message message, GenerationTask task) {
        return store
                .countAttempts(task.id())
                .flatMap(count -> count >= GenerationTaskKeys.MAX_ATTEMPTS
                        ? pipeline
                                .exhaust(task)
                                .then(Mono.defer(() -> {
                                    releaseRetainedChannelSlot(task.id());
                                    return queue.deadLetter(
                                            message.recordId(),
                                            task.id(),
                                            "attempts-exhausted");
                                }))
                        : processWithLease(message, task));
    }

    private Mono<Void> processWithLease(
            AiTaskQueue.Message message, GenerationTask task) {
        return leases
                .acquire(task.id())
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(lease -> lease.isPresent()
                        ? execute(message, task, lease.get())
                        : leases.alive(task.id()).flatMap(alive -> alive
                                ? queue.acknowledge(message.recordId(), task.id()).then(Mono.empty())
                                : deferMessage(message, task.id())));
    }

    // 租约竞争或渠道繁忙时短暂延迟后重新入队，避免消息滞留在 PEL。
    private Mono<Void> deferMessage(AiTaskQueue.Message message, UUID taskId) {
        return retryQueue
                .schedule(taskId, now().plus(TRANSIENT_RETRY_DELAY))
                .onErrorResume(error -> {
                    log.warn("生成任务延迟调度失败，回退为立即入队：task={}", taskId, error);
                    return queue.enqueue(taskId, "defer-fallback").then();
                })
                .then(queue.acknowledge(message.recordId(), taskId));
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
        return channelAdmission(task)
                .flatMap(admission -> switch (admission.state()) {
                    case ADMITTED -> processWithChannel(message, task, leaseLost, admission.slot());
                    case BUSY, TRANSIENT -> deferMessage(message, task.id());
                })
                .doFinally(signal -> {
                    heartbeat.dispose();
                    leases.release(lease).subscribe(
                            ignored -> {},
                            error -> log.warn("释放生成任务租约失败：task={}", task.id(), error));
                });
    }

    private Mono<ChannelAdmission> channelAdmission(GenerationTask task) {
        return tasks
                .routeFor(task.mediaType(), task.modelId())
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(route -> {
                    if (route.isEmpty()) {
                        return Mono.just(new ChannelAdmission(AdmissionState.ADMITTED, null));
                    }
                    var profile = route.get().profile();
                    return channelLimits
                            .acquire(
                                    profile.channelId(),
                                    task.id().toString(),
                                    profile.maxConcurrency(),
                                    profile.rateLimit())
                            .map(slot -> slot
                                    .map(value -> new ChannelAdmission(AdmissionState.ADMITTED, value))
                                    .orElseGet(() -> {
                                        metrics.channelBusy();
                                        return new ChannelAdmission(AdmissionState.BUSY, null);
                                    }));
                })
                .onErrorResume(error -> {
                    if (error instanceof ApiException) {
                        return Mono.just(new ChannelAdmission(AdmissionState.ADMITTED, null));
                    }
                    log.warn("生成任务路由解析失败，稍后重试：task={}", task.id(), error);
                    return Mono.just(new ChannelAdmission(AdmissionState.TRANSIENT, null));
                });
    }

    private Mono<Void> processWithChannel(
            AiTaskQueue.Message message,
            GenerationTask task,
            Sinks.Empty<Void> leaseLost,
            ReactiveRedisChannelLimits.Slot slot) {
        releaseStaleRetainedSlot(task.id(), slot);
        var channelLost = Sinks.<Void>empty();
        var channelHeartbeat = slot == null
                ? null
                : channelLimits
                        .heartbeats(slot)
                        .doOnNext(alive -> {
                            if (!alive) {
                                channelLost.tryEmitEmpty();
                            }
                        })
                        .onErrorResume(error -> {
                            log.warn("生成任务渠道租约心跳失败：task={}", task.id(), error);
                            channelLost.tryEmitEmpty();
                            return Mono.empty();
                        })
                        .subscribe();
        var outcome = new AtomicReference<GenerationTask>();
        var execution = pipeline
                .process(task.id())
                .takeUntilOther(leaseLost.asMono());
        if (slot != null) {
            execution = execution.takeUntilOther(channelLost.asMono());
        }
        return execution
                .flatMap(result -> {
                    outcome.set(result);
                    return shouldAcknowledge(result)
                            ? queue.acknowledge(message.recordId(), task.id())
                            : Mono.empty();
                })
                .onErrorResume(error -> {
                    log.warn("生成任务处理遇到瞬时基础设施异常，稍后重试：task={}", task.id(), error);
                    return deferMessage(message, task.id());
                })
                .doFinally(signal -> {
                    if (channelHeartbeat != null) {
                        channelHeartbeat.dispose();
                    }
                    finishChannelSlot(task.id(), slot, keepsChannelSlot(outcome.get()));
                });
    }

    private void retainChannelSlot(UUID taskId, ReactiveRedisChannelLimits.Slot slot) {
        var previous = retainedChannelSlots.put(taskId, slot);
        if (previous != null && !sameSlot(previous, slot)) {
            releaseSlotQuietly(taskId, previous);
        }
    }

    private void releaseStaleRetainedSlot(
            UUID taskId, ReactiveRedisChannelLimits.Slot current) {
        if (current == null) {
            return;
        }
        var previous = retainedChannelSlots.get(taskId);
        if (previous != null && !sameSlot(previous, current)) {
            retainedChannelSlots.remove(taskId, previous);
            releaseSlotQuietly(taskId, previous);
        }
    }

    private void finishChannelSlot(
            UUID taskId, ReactiveRedisChannelLimits.Slot slot, boolean keep) {
        if (keep) {
            if (slot != null) {
                retainChannelSlot(taskId, slot);
            }
            return;
        }
        var retained = retainedChannelSlots.remove(taskId);
        if (slot != null) {
            releaseSlotQuietly(taskId, slot);
        }
        if (retained != null && (slot == null || !sameSlot(retained, slot))) {
            releaseSlotQuietly(taskId, retained);
        }
    }

    private void releaseRetainedChannelSlot(UUID taskId) {
        var slot = retainedChannelSlots.remove(taskId);
        if (slot != null) {
            releaseSlotQuietly(taskId, slot);
        }
    }

    private void releaseSlotQuietly(UUID taskId, ReactiveRedisChannelLimits.Slot slot) {
        channelLimits.release(slot).subscribe(
                ignored -> {},
                error -> log.warn("释放渠道执行名额失败：task={}", taskId, error));
    }

    private static boolean sameSlot(
            ReactiveRedisChannelLimits.Slot left, ReactiveRedisChannelLimits.Slot right) {
        return Objects.equals(left.key(), right.key())
                && Objects.equals(left.token(), right.token());
    }

    private static boolean shouldAcknowledge(GenerationTask task) {
        return task.terminal()
                || task.status() == GenerationTask.Status.RETRY_QUEUED
                || task.status() == GenerationTask.Status.PROVIDER_RUNNING;
    }

    private static boolean keepsChannelSlot(GenerationTask task) {
        return task != null
                && !task.terminal()
                && (task.status() == GenerationTask.Status.PROVIDER_RUNNING
                        || (task.status() == GenerationTask.Status.RETRY_QUEUED
                                && task.providerRequestSent()));
    }

    private int workerConcurrency() {
        return properties.getWorkerConcurrency();
    }

    private enum AdmissionState {
        ADMITTED,
        BUSY,
        TRANSIENT
    }

    private record ChannelAdmission(
            AdmissionState state, ReactiveRedisChannelLimits.Slot slot) {}

    private record RecoveryCursor(Instant createdAt, UUID id) {}

    private Instant now() {
        return clock.instant();
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }
}
