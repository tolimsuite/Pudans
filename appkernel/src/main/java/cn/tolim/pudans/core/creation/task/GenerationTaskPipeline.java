package cn.tolim.pudans.core.creation.task;

import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.contract.storage.StorageFile;
import cn.tolim.pudans.contract.storage.StoragePolicy;
import cn.tolim.pudans.contract.storage.StorageRoute;
import cn.tolim.pudans.core.creation.content.Voices;
import cn.tolim.pudans.core.creation.provider.GenerationModelProfile;
import cn.tolim.pudans.core.creation.provider.MediaGenerationGateway;
import cn.tolim.pudans.core.creation.provider.GenerationParameterSchema;
import cn.tolim.pudans.core.ai.gateway.ProviderFailureSignals;
import cn.tolim.pudans.core.creation.provider.ProviderFailureClassifier;
import cn.tolim.pudans.core.creation.provider.ProviderRateLimits;
import cn.tolim.pudans.core.storage.StorageRoutes;
import cn.tolim.pudans.core.storage.StorageTransfer;
import cn.tolim.pudans.core.storage.upload.StorageWriteRequest;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Slf4j
@Component
@RequiredArgsConstructor
public class GenerationTaskPipeline {

    private static final Duration SUBMIT_TIMEOUT = Duration.ofMinutes(2);

    private static final Duration STORAGE_TIMEOUT = Duration.ofMinutes(30);

    // 按 30 个并行任务、300 RPM 均摊，轮询间隔取 7 秒。
    private static final Duration PROVIDER_POLL_INTERVAL = Duration.ofSeconds(7);

    private static final int MAX_ERROR_CODE_LENGTH = 128;

    private static final int MAX_ERROR_MESSAGE_LENGTH = 2_000;

    private static final Set<GenerationTask.Status> ACTIVE_STATUSES = Set.of(
            GenerationTask.Status.QUEUED,
            GenerationTask.Status.RETRY_QUEUED,
            GenerationTask.Status.DISPATCHING,
            GenerationTask.Status.PROVIDER_RUNNING,
            GenerationTask.Status.DOWNLOADING,
            GenerationTask.Status.ARCHIVING);

    private final GenerationTasks tasks;

    private final StorageRoutes storageRoutes;

    private final StorageTransfer storageTransfer;

    private final ObjectProvider<GenerationResultAssets> resultAssets;

    private final GenerationTaskEvents events;

    private final GenerationTaskAudit audit;

    private final Voices voices;

    private Clock clock = Clock.systemUTC();

    // 处理单条队列消息，业务状态始终以数据库为准。
    public Mono<GenerationTask> process(UUID taskId) {
        return tasks.find(taskId).flatMap(this::process);
    }

    // 尝试次数耗尽后终止任务并发送失败事件。
    public Mono<GenerationTask> exhaust(GenerationTask task) {
        if (task.terminal()) {
            return Mono.just(task);
        }
        return failTask(
                task,
                null,
                "generation-attempts-exhausted",
                "任务尝试次数已达上限。",
                task.providerRequestSent(),
                task.providerTaskId());
    }

    // Worker 在重试前发现终态失败时直接收敛，避免把敏感错误带入下一次 attempt。
    public Mono<GenerationTask> terminate(GenerationTask task, String errorCode, String errorMessage) {
        return failTask(
                task,
                null,
                errorCode,
                errorMessage,
                task.providerRequestSent(),
                task.providerTaskId(),
                null);
    }

    private Mono<GenerationTask> process(GenerationTask task) {
        if (task.terminal()) {
            return Mono.just(task);
        }
        return prepare(task).flatMap(context -> {
            if (context.task().terminal()) {
                return Mono.just(context.task());
            }
            return tasks.cancelled(context.task()).flatMap(cancelled -> cancelled
                    ? cancelTask(context.task(), context.attempt(), false)
                    : continueProcessing(context));
        });
    }

    // 已发出请求的任务走对账，未发出的才允许重新提交。
    private Mono<GenerationTask> continueProcessing(TaskContext context) {
        if (!context.task().providerRequestSent()) {
            if (context.task().status() != GenerationTask.Status.DISPATCHING) {
                return failTask(
                        context.task(),
                        context.attempt(),
                        "generation-task-state-invalid",
                        "生成任务缺少安全的供应商提交状态。",
                        false,
                        context.task().providerTaskId());
            }
            return submit(context);
        }
        return tasks.routeFor(context.task().mediaType(), context.task().modelId())
                .flatMap(route -> reconcile(context, route))
                .onErrorResume(error -> failOrPropagate(
                        context.task(),
                        context.attempt(),
                        error,
                        context.task().providerRequestSent(),
                        context.task().providerTaskId()));
    }

    private Mono<TaskContext> prepare(GenerationTask task) {
        if (task.terminal()) {
            return Mono.just(new TaskContext(task, null, Optional.empty()));
        }
        return switch (task.status()) {
            case QUEUED, RETRY_QUEUED -> newAttempt(task);
            case DISPATCHING -> tasks.latestAttempt(task.id()).flatMap(latest -> latest
                    .filter(attempt -> attempt.status().active())
                    .map(attempt -> Mono.just(new TaskContext(task, attempt, latest)))
                    .orElseGet(() -> newAttempt(task)));
            case PROVIDER_RUNNING, DOWNLOADING, ARCHIVING -> tasks.latestAttempt(task.id())
                    .flatMap(latest -> latest
                            .map(attempt -> Mono.just(new TaskContext(task, attempt, latest)))
                            .orElseGet(() -> failTask(
                                            task,
                                            null,
                                            "generation-attempt-missing",
                                            "生成任务缺少可恢复的尝试记录。",
                                            task.providerRequestSent(),
                                            task.providerTaskId())
                                    .map(failed -> new TaskContext(failed, null, Optional.empty()))));
            case SUCCEEDED, FAILED, CANCELLED -> Mono.just(task)
                    .map(current -> new TaskContext(current, null, Optional.empty()));
        };
    }

    private Mono<TaskContext> newAttempt(GenerationTask task) {
        return tasks.latestAttempt(task.id()).flatMap(previous -> tasks
                .nextAttemptNumber(task.id())
                .flatMap(attemptNo -> {
                    var attempt = new GenerationTask.Attempt(
                            UUID.randomUUID(),
                            task.id(),
                            attemptNo,
                            null,
                            task.modelId(),
                            null,
                            null,
                            GenerationTask.AttemptStatus.REQUESTING,
                            null,
                            null,
                            now(),
                            null);
                    return tasks
                            .beginProcessing(task, attempt)
                            .map(processing -> new TaskContext(
                                    processing.task(), processing.attempt(), previous))
                            .switchIfEmpty(Mono.defer(() -> tasks
                                    .find(task.id())
                                    .flatMap(current -> current.terminal()
                                            ? Mono.just(new TaskContext(current, null, previous))
                                            : Mono.error(new IllegalStateException(
                                                    "generation task changed while starting an attempt")))));
                }));
    }

    // 解析模型路由失败时把任务落到失败态，避免消息重试空转。
    private Mono<GenerationTask> submit(TaskContext context) {
        return tasks
                .routeFor(context.task().mediaType(), context.task().modelId())
                .map(route -> new RouteResolution(route, null))
                .onErrorResume(error -> failOrPropagate(
                                context.task(),
                                context.attempt(),
                                error,
                                false,
                                context.task().providerTaskId())
                        .map(failed -> new RouteResolution(null, failed)))
                .flatMap(resolution -> resolution.route() == null
                        ? Mono.just(resolution.failure())
                        : submitWithRoute(context, resolution.route()));
    }

    // 构造供应商请求失败时按未发送处理，允许后续重试。
    private Mono<GenerationTask> submitWithRoute(
            TaskContext context, GenerationTasks.Route route) {
        return request(context.task(), context.attempt(), route)
                .map(request -> new RequestResolution(request, null))
                .onErrorResume(error -> failOrPropagate(
                                context.task(),
                                context.attempt(),
                                error,
                                false,
                                context.task().providerTaskId())
                        .map(failed -> new RequestResolution(null, failed)))
                .flatMap(resolution -> resolution.request() == null
                        ? Mono.just(resolution.failure())
                        : submitWithRequest(context, route, resolution.request()));
    }

    // 发送前先落标记，成功后才确认运行态，崩溃后可对账。
    private Mono<GenerationTask> submitWithRequest(
            TaskContext context, GenerationTasks.Route route, MediaGenerationGateway.Request request) {
        return tasks
                .markProviderRequestStarted(context.task().id())
                .switchIfEmpty(Mono.defer(() -> tasks
                        .find(context.task().id())
                        .flatMap(current -> current.terminal()
                                ? Mono.just(current)
                                : Mono.error(new IllegalStateException(
                                        "generation task changed before provider submission")))))
                .flatMap(started -> {
                    if (started.terminal()) {
                        return Mono.just(started);
                    }
                    return route
                            .gateway()
                            .submit(request)
                            .subscribeOn(Schedulers.boundedElastic())
                            .timeout(providerTimeout(route.profile(), SUBMIT_TIMEOUT))
                            .map(submission -> new SubmissionResult(submission, null))
                            .onErrorResume(error -> submissionFailure(
                                            started,
                                            context.attempt(),
                                            error,
                                            route.profile().provider())
                                    .map(failed -> new SubmissionResult(null, failed)))
                            .flatMap(result -> result.failure() != null
                                    ? Mono.just(result.failure())
                                    : accept(
                                            started,
                                            context.attempt(),
                                            route,
                                            result.submission()));
                });
    }

    // 语音请求先把平台音色换成供应商音色，再组装请求。
    private Mono<MediaGenerationGateway.Request> request(
            GenerationTask task, GenerationTask.Attempt attempt, GenerationTasks.Route route) {
        if (task.mediaType() == GenerationTask.MediaType.AUDIO
                && task.operation() == GenerationTask.Operation.SPEECH) {
            return providerVoice(task)
                    .map(providerVoice -> request(task, attempt, route, providerVoice));
        }
        return Mono.just(request(task, attempt, route, null));
    }

    // 平台音色标识必须解析成供应商音色后才能提交，不能直接透传。
    private Mono<String> providerVoice(GenerationTask task) {
        var settings = task.settings() == null ? Map.<String, Object>of() : task.settings();
        var value = settings.get(GenerationParameterSchema.VOICE_ID);
        if (value == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "generation-voice-required",
                    "语音生成需要明确的音色标识。"));
        }
        UUID voiceId;
        try {
            voiceId = UUID.fromString(value.toString().trim());
        } catch (IllegalArgumentException error) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "voice-id-invalid", "音色标识无效。"));
        }
        var identity = new RequestIdentity(task.ownerId(), task.workspaceId());
        return voices
                .requireUsableForSpeech(identity, voiceId)
                .map(voice -> voice.providerVoiceId())
                .filter(StringUtils::hasText)
                .switchIfEmpty(Mono.error(new ApiException(
                        HttpStatus.CONFLICT,
                        "voice-provider-voice-missing",
                        "音色缺少厂商音色标识，无法用于语音生成。")));
    }

    // 纯请求组装不访问数据库，便于测试和复用。
    private static MediaGenerationGateway.Request request(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            GenerationTasks.Route route,
            String providerVoice) {
        var profile = route.profile();
        return new MediaGenerationGateway.Request(
                task.ownerId(),
                task.workspaceId(),
                attempt.id().toString(),
                task.id(),
                attempt.id(),
                profile.channelId(),
                task.modelId(),
                profile.providerModel(),
                task.mediaType(),
                task.operation(),
                task.prompt(),
                task.settings(),
                task.inputAssetIds(),
                task.parentAssetId(),
                providerVoice);
    }

    private Mono<GenerationTask> accept(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            GenerationTasks.Route route,
            MediaGenerationGateway.Submission submission) {
        if (submission == null) {
            return failTask(
                    task,
                    attempt,
                    "generation-provider-submission-invalid",
                    "供应商没有返回有效的提交结果。",
                    true,
                    null);
        }
        var providerTaskId = providerTaskId(submission);
        var providerRequestId = submission.providerRequestId() == null
                ? stateValue(submission, MediaGenerationGateway.State::providerRequestId)
                : submission.providerRequestId();
        var channelId = submission.channelId() == null ? route.profile().channelId() : submission.channelId();
        return tasks
                .markAttemptSubmitted(attempt.id(), providerTaskId, providerRequestId, channelId)
                .then(tasks.cancelled(task))
                .flatMap(cancelled -> cancelled
                        ? cancelTask(
                                withProviderReference(task, providerTaskId),
                                attempt,
                                true)
                        : applySubmissionState(
                                withProviderReference(task, providerTaskId),
                                attempt,
                                route,
                                submission.state()));
    }

    private Mono<GenerationTask> applySubmissionState(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            GenerationTasks.Route route,
            MediaGenerationGateway.State state) {
        var providerTaskId = state == null ? task.providerTaskId() : state.providerTaskId();
        return tasks
                .confirmProviderRunning(task.id(), providerTaskId)
                .switchIfEmpty(Mono.defer(() -> tasks.find(task.id())))
                .flatMap(running -> running.terminal()
                        ? Mono.just(running)
                        : applyProviderState(
                                running, attempt, route, state));
    }

    private Mono<GenerationTask> reconcile(TaskContext context, GenerationTasks.Route route) {
        var referenceAttempt = context.referenceAttempt().orElse(context.attempt());
        var reference = tasks.reference(
                context.task(), route.profile(), referenceAttempt);
        return tasks.cancelled(context.task()).flatMap(cancelled -> cancelled
                ? cancelTask(context.task(), context.attempt(), true)
                : lookup(route, reference)
                        .map(state -> new LookupResolution(state, null))
                        .onErrorResume(error -> transientInfrastructureFailure(error)
                                ? Mono.error(error)
                                : providerFailure(
                                                context.task(),
                                                context.attempt(),
                                                error,
                                                route.profile().provider(),
                                                true,
                                                context.task().providerTaskId(),
                                                ProviderFailureClassifier.Stage.INTERNAL)
                                        .map(failed -> new LookupResolution(null, failed)))
                        .flatMap(resolution -> resolution.failure() != null
                                ? Mono.just(resolution.failure())
                                : applyProviderState(
                                        context.task(),
                                        context.attempt(),
                                        route,
                                        resolution.state())));
    }

    private Mono<MediaGenerationGateway.State> lookup(
            GenerationTasks.Route route,
            MediaGenerationGateway.Reference reference) {
        return route
                .gateway()
                .find(reference)
                .subscribeOn(Schedulers.boundedElastic())
                .timeout(providerTimeout(route.profile(), GenerationTaskTimeouts.PROVIDER_STATUS))
                .switchIfEmpty(Mono.error(new ApiException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "generation-provider-status-unavailable",
                        "供应商没有返回任务状态。")));
    }

    // 供应商阶段映射为本地状态，成功结果进入归档。
    private Mono<GenerationTask> applyProviderState(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            GenerationTasks.Route route,
            MediaGenerationGateway.State state) {
        if (state == null || state.phase() == null) {
            return failTask(
                    task,
                    attempt,
                    "generation-provider-status-invalid",
                    "供应商返回了无法识别的任务状态。",
                    true,
                    task.providerTaskId());
        }
        var providerTaskId = StringUtils.hasText(state.providerTaskId())
                ? state.providerTaskId()
                : task.providerTaskId();
        return switch (state.phase()) {
            case SUCCEEDED -> ensureProviderRunning(task, attempt, providerTaskId)
                    .flatMap(running -> running.terminal()
                            ? Mono.just(running)
                            : archive(running, attempt, state, route.profile().provider()));
            case FAILED -> archivePartial(withProviderReference(task, providerTaskId), state)
                    .then(Mono.defer(() -> providerFailure(
                            withProviderReference(task, providerTaskId),
                            attempt,
                            state.errorCode() == null
                                    ? "generation-provider-failed"
                                    : state.errorCode(),
                            state.errorMessage() == null ? "供应商任务执行失败。" : state.errorMessage(),
                            route.profile().provider(),
                            true,
                            providerTaskId,
                            ProviderFailureClassifier.Stage.POLL,
                            false)));
            case CANCELLED -> archivePartial(withProviderReference(task, providerTaskId), state)
                    .then(Mono.defer(() -> cancelTask(
                            withProviderReference(task, providerTaskId), attempt, false)));
            case UNKNOWN -> failTask(
                    withProviderReference(task, providerTaskId),
                    attempt,
                    "generation-provider-task-unknown",
                    "无法确认供应商任务状态，不能安全继续。",
                    true,
                    providerTaskId);
            case PENDING, RUNNING -> ensureProviderRunning(task, attempt, providerTaskId)
                    .flatMap(running -> running.terminal()
                            ? Mono.just(running)
                            : scheduleProviderPoll(running, attempt));
        };
    }

    private Mono<GenerationTask> scheduleProviderPoll(
            GenerationTask task,
            GenerationTask.Attempt attempt) {
        var progress = attempt.status() == GenerationTask.AttemptStatus.RUNNING
                ? Mono.empty()
                : tasks.markAttemptRunning(attempt.id())
                        .then(events.publish(
                                task,
                                GenerationTaskEvents.TASK_PROGRESS,
                                progressData(task, attempt)))
                        .then();
        return progress
                .then(tasks.schedulePoll(task.id(), now().plus(PROVIDER_POLL_INTERVAL)))
                .onErrorResume(error -> {
                    log.warn("生成任务轮询调度失败：task={}", task.id(), error);
                    return Mono.empty();
                })
                .thenReturn(task);
    }

    private Mono<GenerationTask> ensureProviderRunning(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            String providerTaskId) {
        var running = task.status() == GenerationTask.Status.DISPATCHING
                ? tasks.confirmProviderRunning(task.id(), providerTaskId)
                        .switchIfEmpty(Mono.defer(() -> tasks.find(task.id())))
                : Mono.just(withProviderReference(task, providerTaskId));
        return running.flatMap(current -> {
            if (current.terminal()) {
                return Mono.just(current);
            }
            if (current.status() == GenerationTask.Status.DOWNLOADING
                    || current.status() == GenerationTask.Status.ARCHIVING
                    || attempt.status().active()) {
                return Mono.just(current);
            }
            return tasks.markAttemptRunning(attempt.id()).thenReturn(current);
        });
    }

    // 成功结果先下载再登记资产，失败时保留已归档文件。
    private Mono<GenerationTask> archive(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            MediaGenerationGateway.State state,
            String provider) {
        var result = state.result();
        var providerAssets = result == null ? List.<MediaGenerationGateway.Asset>of() : result.assets();
        if (providerAssets.isEmpty()) {
            return failTask(
                    task,
                    attempt,
                    "generation-provider-result-missing",
                    "供应商任务成功但没有返回可归档的结果。",
                    true,
                    state.providerTaskId());
        }
        for (var asset : providerAssets) {
            if (asset == null
                    || !StringUtils.hasText(asset.providerAssetId())
                    || asset.body() == null) {
                return failTask(
                        task,
                        attempt,
                        "generation-provider-result-invalid",
                        "供应商结果缺少稳定标识或内容。",
                        true,
                        state.providerTaskId());
            }
        }
        var displayable = providerAssets.stream()
                .filter(asset -> displayableContentType(asset.contentType()))
                .toList();
        if (displayable.isEmpty()) {
            return failTask(
                    task,
                    attempt,
                    "generation-provider-result-invalid",
                    "供应商结果不包含可展示的媒体内容。",
                    true,
                    state.providerTaskId());
        }
        return tasks
                .archivedFiles(task)
                .flatMap(existing -> storageRoutes
                        .resolve(StorageRoute.Purpose.CREATION_RESULT)
                        .flatMap(policy -> enterDownloading(task)
                                .flatMap(downloading -> enterArchiving(downloading)
                                        .flatMap(archiving -> archiveAssets(
                                                        archiving, policy, displayable, existing)
                                                .flatMap(files -> register(archiving, files)
                                                        .flatMap(assetIds -> tasks
                                                                .find(archiving.id())
                                                                .defaultIfEmpty(archiving)
                                                                .flatMap(current -> succeed(
                                                                        current,
                                                                        attempt,
                                                                        files,
                                                                        assetIds))))))))
                .onErrorResume(error -> archiveFailure(task, attempt, state, provider, error));
    }

    // 下载或归档失败按可恢复重试处理，视频保留供应商引用直接重新对账，同步媒体重新提交。
    private Mono<GenerationTask> archiveFailure(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            MediaGenerationGateway.State state,
            String provider,
            Throwable error) {
        log.warn("生成任务结果下载或归档失败：task={}", task.id(), error);
        if (task.terminal()) {
            return Mono.just(task);
        }
        var providerTaskId = state == null ? task.providerTaskId() : state.providerTaskId();
        var classification = ProviderFailureClassifier.classify(
                ProviderFailureClassifier.ARCHIVE_FAILED_CODE,
                ProviderFailureClassifier.ARCHIVE_FAILED_MESSAGE,
                provider,
                null,
                ProviderFailureClassifier.Stage.POLL);
        if (attempt != null && attempt.attemptNo() < GenerationTaskKeys.MAX_ATTEMPTS) {
            var video = task.mediaType() == GenerationTask.MediaType.VIDEO;
            return retryTask(
                    task,
                    attempt,
                    classification,
                    provider,
                    video,
                    video ? providerTaskId : null,
                    video);
        }
        return failTask(
                task,
                attempt,
                classification.errorCode(),
                classification.errorMessage(),
                true,
                providerTaskId,
                provider);
    }

    // 失败或取消时保留供应商已返回的过程产物，供探索聚合展示。
    private Mono<GenerationTask> archivePartial(
            GenerationTask task, MediaGenerationGateway.State state) {
        var result = state.result();
        var assets = result == null ? List.<MediaGenerationGateway.Asset>of() : result.assets();
        var valid = assets.stream()
                .filter(GenerationTaskPipeline::displayable)
                .toList();
        if (valid.isEmpty()) {
            return Mono.just(task);
        }
        return tasks
                .archivedFiles(task)
                .flatMap(existing -> storageRoutes
                        .resolve(StorageRoute.Purpose.CREATION_RESULT)
                        .flatMap(policy -> archiveAssets(task, policy, valid, existing)
                                .flatMap(files -> register(task, files).thenReturn(task))))
                .onErrorResume(error -> {
                    log.warn("生成任务过程产物归档失败：task={}", task.id(), error);
                    return Mono.just(task);
                });
    }

    private Mono<GenerationTask> enterDownloading(GenerationTask task) {
        if (task.status() == GenerationTask.Status.DOWNLOADING
                || task.status() == GenerationTask.Status.ARCHIVING) {
            return Mono.just(task);
        }
        if (task.status() != GenerationTask.Status.PROVIDER_RUNNING) {
            return Mono.error(new IllegalStateException(
                    "generation task is not ready to enter downloading"));
        }
        return requireUpdate(
                tasks.transition(
                        task.id(),
                        Set.of(GenerationTask.Status.PROVIDER_RUNNING),
                        GenerationTask.Status.DOWNLOADING),
                task);
    }

    private Mono<GenerationTask> enterArchiving(GenerationTask task) {
        if (task.status() == GenerationTask.Status.ARCHIVING) {
            return Mono.just(task);
        }
        if (task.status() != GenerationTask.Status.DOWNLOADING) {
            return Mono.error(new IllegalStateException(
                    "generation task is not ready to archive results"));
        }
        return requireUpdate(
                tasks.transition(
                        task.id(),
                        Set.of(GenerationTask.Status.DOWNLOADING),
                        GenerationTask.Status.ARCHIVING),
                task);
    }

    private Mono<List<StorageFile>> archiveAssets(
            GenerationTask task,
            StoragePolicy policy,
            List<MediaGenerationGateway.Asset> assets,
            List<StorageFile> existing) {
        var indexed = IntStream.range(0, assets.size())
                .mapToObj(index -> new IndexedAsset(index, assets.get(index)))
                .toList();
        return Flux.fromIterable(indexed)
                .concatMap(asset -> archiveAsset(task, policy, asset, existing))
                .collectList();
    }

    // 同一供应商资产只归档一次，重复消息直接复用。
    private Mono<StorageFile> archiveAsset(
            GenerationTask task,
            StoragePolicy policy,
            IndexedAsset indexed,
            List<StorageFile> existing) {
        var asset = indexed.asset();
        var archived = existing.stream()
                .filter(file -> asset.providerAssetId().equals(
                        GenerationTasks.attribute(file, "providerAssetId")))
                .findFirst();
        if (archived.isPresent()) {
            return Mono.just(archived.get());
        }
        var contentType = normalizedContentType(asset.contentType(), task.mediaType());
        var mediaType = GenerationTask.MediaType.fromContentType(contentType)
                .orElse(task.mediaType());
        var originalName = originalName(task, asset, indexed.index(), contentType);
        var attributes = new LinkedHashMap<String, String>();
        attributes.put("generationTaskId", task.id().toString());
        attributes.put("mediaType", mediaType.getCode());
        // 归档媒体默认可公开展示，探索聚合依赖该标记。
        attributes.put("artifactStatus", "displayable");
        attributes.put("providerAssetId", asset.providerAssetId());
        if (StringUtils.hasText(task.providerTaskId())) {
            attributes.put("providerTaskId", task.providerTaskId());
        }
        if (task.runId() != null) {
            attributes.put("runId", task.runId().toString());
        }
        var request = new StorageWriteRequest(
                policyName(policy),
                task.ownerId(),
                "creation",
                originPath(task, asset, indexed.index()),
                originalName,
                contentType,
                Math.max(0, asset.size()),
                Map.copyOf(attributes),
                asset.body(),
                false);
        return storageTransfer
                .upload(request)
                .subscribeOn(Schedulers.boundedElastic())
                .timeout(STORAGE_TIMEOUT);
    }

    private Mono<List<String>> register(GenerationTask task, List<StorageFile> files) {
        var registrar = resultAssets.getIfAvailable();
        if (registrar == null) {
            return Mono.just(List.of());
        }
        var identity = new RequestIdentity(task.ownerId(), task.workspaceId());
        return registrar
                .register(identity, task, files)
                .switchIfEmpty(Mono.error(new ApiException(
                        HttpStatus.BAD_GATEWAY,
                        "generation-result-assets-not-registered",
                        "生成结果未能登记为逻辑资产。")))
                .flatMap(ids -> ids == null || ids.isEmpty()
                        ? Mono.error(new ApiException(
                                HttpStatus.BAD_GATEWAY,
                                "generation-result-assets-not-registered",
                                "生成结果未能登记为逻辑资产。"))
                        : Mono.just(List.copyOf(ids)));
    }

    // 成功终态与事件一并完成，前端轮询可立即看到结果。
    private Mono<GenerationTask> succeed(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            List<StorageFile> files,
            List<String> resultAssetIds) {
        return tasks
                .succeed(task.id(), attempt.id(), resultAssetIds)
                .switchIfEmpty(Mono.defer(() -> tasks.find(task.id())))
                .flatMap(completed -> {
                    if (completed.status() != GenerationTask.Status.SUCCEEDED) {
                        return Mono.just(completed);
                    }
                    var data = new LinkedHashMap<String, Object>();
                    data.put("taskId", completed.id());
                    data.put("status", completed.status().getCode());
                    data.put("resultAssetIds", completed.resultAssetIds());
                    data.put("storageFileCount", files.size());
                    data.put(
                            "registrationState",
                            resultAssetIds.isEmpty() ? "registration-pending" : "registered");
                    audit.completed(completed, files.size(), !resultAssetIds.isEmpty());
                    return events
                            .publish(completed, GenerationTaskEvents.TASK_RESULT, data)
                            .thenReturn(completed);
                });
    }

    private Mono<GenerationTask> cancelTask(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            boolean callProvider) {
        if (task.status() == GenerationTask.Status.CANCELLED) {
            return Mono.just(task);
        }
        var providerCancel = providerCancel(task, attempt, callProvider);
        return providerCancel
                .flatMap(errorCode -> (attempt != null && attempt.status().active()
                                ? tasks.markAttemptCancelled(attempt.id()).then()
                                : Mono.<Void>empty())
                        .then(tasks.cancelByProvider(
                                task.id(),
                                errorCode.orElse(null),
                                errorCode.isPresent() ? "供应商取消失败，任务已本地取消。" : null)))
                .switchIfEmpty(Mono.defer(() -> tasks.find(task.id())))
                .flatMap(cancelled -> {
                    if (cancelled.status() != GenerationTask.Status.CANCELLED
                            || task.status() == GenerationTask.Status.CANCELLED) {
                        return Mono.just(cancelled);
                    }
                    return events
                            .publish(
                                    cancelled,
                                    GenerationTaskEvents.TASK_CANCELLED,
                                    cancelledData(cancelled))
                            .thenReturn(cancelled);
                });
    }

    // 未发送或不需要远端取消时直接跳过。
    private Mono<Optional<String>> providerCancel(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            boolean callProvider) {
        if (!callProvider || !task.providerRequestSent()) {
            return Mono.just(Optional.empty());
        }
        return tasks.routeFor(task.mediaType(), task.modelId())
                .flatMap(route -> route
                        .gateway()
                        .cancel(tasks.reference(task, route.profile(), attempt))
                        .subscribeOn(Schedulers.boundedElastic())
                        .timeout(providerTimeout(route.profile(), GenerationTaskTimeouts.PROVIDER_CANCEL)))
                .thenReturn(Optional.<String>empty())
                .onErrorResume(error -> {
                    log.warn("生成任务供应商取消失败：task={}", task.id(), error);
                    return Mono.just(Optional.of("generation-provider-cancel-failed"));
                });
    }

    private Mono<GenerationTask> submissionFailure(
            GenerationTask task, GenerationTask.Attempt attempt, Throwable error, String provider) {
        var classification = ProviderFailureClassifier.classify(
                error, provider, ProviderFailureClassifier.Stage.SUBMIT);
        var providerRequestSent = error instanceof MediaGenerationGateway.Failure failure
                ? failure.requestSent()
                : !(error instanceof ApiException api && api.getStatusCode().is4xxClientError());
        return providerFailure(
                task,
                attempt,
                classification,
                provider,
                providerRequestSent,
                task.providerTaskId());
    }

    private Mono<GenerationTask> providerFailure(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            Throwable error,
            String provider,
            boolean providerRequestSent,
            String providerTaskId,
            ProviderFailureClassifier.Stage stage) {
        return providerFailure(
                task,
                attempt,
                ProviderFailureClassifier.classify(error, provider, stage),
                provider,
                providerRequestSent,
                providerTaskId);
    }

    private Mono<GenerationTask> providerFailure(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            String errorCode,
            String errorMessage,
            String provider,
            boolean providerRequestSent,
            String providerTaskId,
            ProviderFailureClassifier.Stage stage) {
        return providerFailure(
                task,
                attempt,
                errorCode,
                errorMessage,
                provider,
                providerRequestSent,
                providerTaskId,
                stage,
                providerRequestSent);
    }

    private Mono<GenerationTask> providerFailure(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            String errorCode,
            String errorMessage,
            String provider,
            boolean providerRequestSent,
            String providerTaskId,
            ProviderFailureClassifier.Stage stage,
            boolean preserveProviderReference) {
        return providerFailure(
                task,
                attempt,
                ProviderFailureClassifier.classify(
                        errorCode,
                        errorMessage,
                        provider,
                        ProviderFailureSignals.httpStatus(errorMessage),
                        stage),
                provider,
                providerRequestSent,
                providerTaskId,
                preserveProviderReference);
    }

    private Mono<GenerationTask> providerFailure(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            ProviderFailureClassifier.Classification classification,
            String provider,
            boolean providerRequestSent,
            String providerTaskId) {
        return providerFailure(
                task,
                attempt,
                classification,
                provider,
                providerRequestSent,
                providerTaskId,
                providerRequestSent);
    }

    private Mono<GenerationTask> providerFailure(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            ProviderFailureClassifier.Classification classification,
            String provider,
            boolean providerRequestSent,
            String providerTaskId,
            boolean preserveProviderReference) {
        if (classification.sensitive()
                || classification.kind() == ProviderFailureClassifier.Kind.TERMINAL
                || classification.kind() == ProviderFailureClassifier.Kind.LOCAL
                || classification.kind() == ProviderFailureClassifier.Kind.UNKNOWN) {
            return failTask(
                    task,
                    attempt,
                    classification.errorCode(),
                    classification.errorMessage(),
                    providerRequestSent,
                    providerTaskId,
                    provider);
        }
        if (attempt != null && attempt.attemptNo() < GenerationTaskKeys.MAX_ATTEMPTS) {
            return retryTask(
                    task,
                    attempt,
                    classification,
                    provider,
                    providerRequestSent,
                    providerTaskId,
                    preserveProviderReference);
        }
        return failTask(
                task,
                attempt,
                "generation-attempts-exhausted",
                "任务尝试次数已达上限。",
                providerRequestSent,
                providerTaskId,
                provider);
    }

    private Mono<GenerationTask> retryTask(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            ProviderFailureClassifier.Classification classification,
            String provider,
            boolean providerRequestSent,
            String providerTaskId,
            boolean preserveProviderReference) {
        var taskRequestSent = providerRequestSent && preserveProviderReference;
        return tasks
                .scheduleRetry(
                        task.id(),
                        attempt.id(),
                        attempt.attemptNo(),
                        classification.errorCode(),
                        classification.errorMessage(),
                        taskRequestSent,
                        preserveProviderReference,
                        providerTaskId,
                        classification.retryAfter())
                .flatMap(queued -> {
                    audit.providerFailure(
                            queued, attempt, provider, classification.errorCode(), providerRequestSent);
                    return events
                            .publish(
                                    queued,
                                    GenerationTaskEvents.TASK_PROGRESS,
                                    retryData(queued, attempt, classification.errorCode()))
                            .thenReturn(queued);
                })
                .switchIfEmpty(Mono.defer(() -> tasks.find(task.id())))
                .defaultIfEmpty(task);
    }

    // 基础设施瞬时异常交回 Worker 延迟重试，不把仍在进行的任务直接置为终态失败。
    private Mono<GenerationTask> failOrPropagate(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            Throwable error,
            boolean providerRequestSent,
            String providerTaskId) {
        if (transientInfrastructureFailure(error)) {
            return Mono.error(error);
        }
        return failFromError(task, attempt, error, providerRequestSent, providerTaskId);
    }

    // 业务异常与供应商失败有明确分类，其余数据库或网络异常按基础设施瞬时故障处理。
    private static boolean transientInfrastructureFailure(Throwable error) {
        return error != null
                && !(error instanceof MediaGenerationGateway.Failure)
                && !(error instanceof ApiException)
                && !(error instanceof com.alibaba.dashscope.exception.ApiException);
    }

    private Mono<GenerationTask> failFromError(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            Throwable error,
            boolean providerRequestSent,
            String providerTaskId) {
        if (ProviderRateLimits.isRateLimited(error)) {
            return failTask(
                    task,
                    attempt,
                    MediaGenerationGateway.RATE_LIMITED_CODE,
                    MediaGenerationGateway.RATE_LIMITED_MESSAGE,
                    providerRequestSent,
                    providerTaskId);
        }
        if (error instanceof ApiException api) {
            return failTask(
                    task,
                    attempt,
                    api.getCode(),
                    api.getReason(),
                    providerRequestSent,
                    providerTaskId);
        }
        if (error instanceof MediaGenerationGateway.Failure failure) {
            return failTask(
                    task,
                    attempt,
                    failure.code(),
                    errorMessage(error),
                    failure.requestSent(),
                    providerTaskId);
        }
        return failTask(
                task,
                attempt,
                "generation-task-failed",
                errorMessage(error),
                providerRequestSent,
                providerTaskId);
    }

    private Mono<GenerationTask> failTask(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            String errorCode,
            String errorMessage,
            boolean providerRequestSent,
            String providerTaskId) {
        return failTask(
                task,
                attempt,
                errorCode,
                errorMessage,
                providerRequestSent,
                providerTaskId,
                null);
    }

    private Mono<GenerationTask> failTask(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            String errorCode,
            String errorMessage,
            boolean providerRequestSent,
            String providerTaskId,
            String provider) {
        if (task.terminal()) {
            return Mono.just(task);
        }
        var code = errorCode(errorCode);
        var message = errorMessage(errorMessage);
        var terminalLocal = ProviderFailureClassifier.localInputFailure(code);
        var requestSent = terminalLocal ? false : providerRequestSent;
        if (terminalLocal) {
            log.warn("生成任务本地输入素材配置失败：task={} code={}", task.id(), code);
        }
        return tasks.fail(
                        task.id(),
                        attempt == null ? null : attempt.id(),
                        ACTIVE_STATUSES,
                        code,
                        message,
                        requestSent,
                        providerTaskId)
                .flatMap(failed -> {
                    if (failed.status() != GenerationTask.Status.FAILED) {
                        return Mono.just(failed);
                    }
                    if (terminalLocal) {
                        audit.localFailure(failed, code);
                    } else {
                        audit.providerFailure(failed, attempt, provider, code, requestSent);
                    }
                    var markSensitive = ProviderFailureClassifier.sensitiveInput(code, message)
                            ? tasks.markSensitivePrompt(failed, provider)
                            : Mono.<Void>empty();
                    return events
                            .publish(
                                    failed,
                                    GenerationTaskEvents.TASK_FAILED,
                                    failedData(failed))
                            .then(markSensitive)
                            .thenReturn(failed);
                })
                .switchIfEmpty(Mono.defer(() -> tasks.find(task.id())))
                .defaultIfEmpty(task);
    }

    private Mono<GenerationTask> requireUpdate(
            Mono<GenerationTask> update, GenerationTask fallback) {
        return update
                .switchIfEmpty(Mono.defer(() -> tasks.find(fallback.id())))
                .flatMap(current -> current.terminal()
                        ? Mono.just(current)
                        : current.status() == fallback.status()
                                ? Mono.error(new IllegalStateException(
                                        "generation task status update was rejected"))
                                : Mono.just(current))
                .switchIfEmpty(Mono.error(new IllegalStateException(
                        "generation task disappeared during status update")));
    }

    private static GenerationTask withProviderReference(
            GenerationTask task, String providerTaskId) {
        if (Objects.equals(task.providerTaskId(), providerTaskId)) {
            return task;
        }
        return new GenerationTask(
                task.id(),
                task.ownerId(),
                task.workspaceId(),
                task.sessionId(),
                task.runId(),
                task.parentTaskId(),
                task.parentAssetId(),
                task.templateId(),
                task.mediaType(),
                task.operation(),
                task.modelId(),
                task.prompt(),
                task.settings(),
                task.inputAssetIds(),
                task.status(),
                task.providerRequestSent(),
                providerTaskId,
                task.resultAssetIds(),
                task.errorCode(),
                task.errorMessage(),
                task.quotaReservationId(),
                task.idempotencyKey(),
                task.createdAt(),
                task.startedAt(),
                task.finishedAt());
    }

    private static Duration providerTimeout(GenerationModelProfile profile, Duration maximum) {
        var configured = Duration.ofMillis(profile.timeoutMs());
        return configured.compareTo(maximum) > 0 ? maximum : configured;
    }

    private static String providerTaskId(MediaGenerationGateway.Submission submission) {
        if (StringUtils.hasText(submission.providerTaskId())) {
            return submission.providerTaskId();
        }
        return stateValue(submission, MediaGenerationGateway.State::providerTaskId);
    }

    private static String stateValue(
            MediaGenerationGateway.Submission submission,
            java.util.function.Function<MediaGenerationGateway.State, String> getter) {
        return submission.state() == null ? null : getter.apply(submission.state());
    }

    private static Map<String, Object> progressData(
            GenerationTask task, GenerationTask.Attempt attempt) {
        var data = new LinkedHashMap<String, Object>();
        data.put("taskId", task.id());
        data.put("status", task.status().getCode());
        data.put("attemptNo", attempt.attemptNo());
        data.put("providerTaskId", task.providerTaskId());
        return data;
    }

    private static Map<String, Object> retryData(
            GenerationTask task, GenerationTask.Attempt attempt, String errorCode) {
        var data = new LinkedHashMap<String, Object>();
        data.put("taskId", task.id());
        data.put("status", task.status().getCode());
        data.put("attemptNo", attempt.attemptNo());
        data.put("nextAttemptNo", attempt.attemptNo() + 1);
        data.put("errorCode", errorCode);
        data.put("retry", true);
        return data;
    }

    private static Map<String, Object> failedData(GenerationTask task) {
        var data = new LinkedHashMap<String, Object>();
        data.put("taskId", task.id());
        data.put("status", task.status().getCode());
        data.put("errorCode", task.errorCode());
        data.put("errorMessage", task.errorMessage());
        return data;
    }

    private static Map<String, Object> cancelledData(GenerationTask task) {
        var data = new LinkedHashMap<String, Object>();
        data.put("taskId", task.id());
        data.put("status", task.status().getCode());
        if (task.errorCode() != null) {
            data.put("errorCode", task.errorCode());
        }
        return data;
    }

    private static String policyName(StoragePolicy policy) {
        if (policy == null
                || policy.getMetadata() == null
                || !StringUtils.hasText(policy.getMetadata().getName())) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "generation-result-storage-policy-invalid",
                    "生成结果存储策略无效。");
        }
        return policy.getMetadata().getName();
    }

    // 供应商未给类型时按媒体类型推断，保证下载可识别。
    private static String normalizedContentType(
            String requested, GenerationTask.MediaType mediaType) {
        if (StringUtils.hasText(requested)) {
            return requested;
        }
        return switch (mediaType) {
            case VIDEO -> "video/mp4";
            case AUDIO -> "audio/mpeg";
            case IMAGE -> "image/png";
        };
    }

    // 过程素材只保留可展示媒体，非媒体内容不得进入探索聚合。
    private static boolean displayable(MediaGenerationGateway.Asset asset) {
        return asset != null
                && StringUtils.hasText(asset.providerAssetId())
                && asset.body() != null
                && displayableContentType(asset.contentType());
    }

    // 未知类型不进入探索聚合，避免前端无法渲染。
    private static boolean displayableContentType(String contentType) {
        return !StringUtils.hasText(contentType)
                || GenerationTask.MediaType.fromContentType(contentType).isPresent();
    }

    private static String originalName(
            GenerationTask task,
            MediaGenerationGateway.Asset asset,
            int index,
            String contentType) {
        var original = safeFileName(asset.originalName());
        var fallback = task.mediaType().getCode() + "-" + index + "-"
                + safeSegment(asset.providerAssetId(), 48);
        var name = StringUtils.hasText(original) ? original : fallback;
        if (!name.contains(".")) {
            name = name + "." + extension(contentType);
        }
        return name;
    }

    private static String safeFileName(String value) {
        var name = StringUtils.getFilename(value);
        if (!StringUtils.hasText(name)) {
            return null;
        }
        return name.replaceAll("[\\p{Cntrl}/\\\\]+", "_");
    }

    private static String originPath(
            GenerationTask task, MediaGenerationGateway.Asset asset, int index) {
        return "generation/" + task.id() + "/" + index + "-"
                + safeSegment(asset.providerAssetId(), 96);
    }

    private static String safeSegment(String value, int maxLength) {
        var normalized = value == null
                ? "asset"
                : value.replaceAll("[^A-Za-z0-9._-]+", "_");
        if (!StringUtils.hasText(normalized)) {
            normalized = "asset";
        }
        return normalized.length() <= maxLength
                ? normalized
                : normalized.substring(0, maxLength);
    }

    // 从 MIME 推断扩展名，保证下载文件名可用。
    private static String extension(String contentType) {
        var type = contentType == null ? "" : contentType.toLowerCase();
        var separator = type.indexOf('/');
        var extension = separator < 0 ? type : type.substring(separator + 1);
        var parameter = extension.indexOf(';');
        if (parameter >= 0) {
            extension = extension.substring(0, parameter);
        }
        extension = extension.replaceAll("[^a-z0-9]+", "");
        if ("mpeg".equals(extension) && type.startsWith("audio/mpeg")) {
            return "mp3";
        }
        if ("jpeg".equals(extension)) {
            return "jpg";
        }
        return StringUtils.hasText(extension) ? extension : "bin";
    }

    private static String errorMessage(Throwable error) {
        if (error instanceof ApiException api && StringUtils.hasText(api.getReason())) {
            return api.getReason();
        }
        return StringUtils.hasText(error.getMessage())
                ? error.getMessage()
                : "生成任务执行失败。";
    }

    private static String errorCode(String code) {
        var normalized = StringUtils.hasText(code) ? code.trim() : "generation-task-failed";
        return normalized.length() <= MAX_ERROR_CODE_LENGTH
                ? normalized
                : normalized.substring(0, MAX_ERROR_CODE_LENGTH);
    }

    private static String errorMessage(String message) {
        var normalized = StringUtils.hasText(message) ? message.trim() : "生成任务执行失败。";
        return normalized.length() <= MAX_ERROR_MESSAGE_LENGTH
                ? normalized
                : normalized.substring(0, MAX_ERROR_MESSAGE_LENGTH);
    }

    private Instant now() {
        return clock.instant();
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    private record TaskContext(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            Optional<GenerationTask.Attempt> referenceAttempt) {}

    private record IndexedAsset(int index, MediaGenerationGateway.Asset asset) {}

    private record RouteResolution(GenerationTasks.Route route, GenerationTask failure) {}

    private record LookupResolution(
            MediaGenerationGateway.State state, GenerationTask failure) {}

    private record SubmissionResult(
            MediaGenerationGateway.Submission submission, GenerationTask failure) {}

    private record RequestResolution(
            MediaGenerationGateway.Request request, GenerationTask failure) {}
}
