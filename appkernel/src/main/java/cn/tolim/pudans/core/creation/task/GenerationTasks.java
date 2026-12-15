package cn.tolim.pudans.core.creation.task;

import cn.tolim.pudans.contract.ai.AiQuotaReservation;
import cn.tolim.pudans.contract.creation.CreationValues;
import cn.tolim.pudans.contract.creation.GenerationErrorNote;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.contract.creation.GenerationTaskNote;
import cn.tolim.pudans.contract.creation.Template;
import cn.tolim.pudans.contract.creation.VoiceProfile;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskAttemptView;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskFailurePage;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskFailureSummary;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskPage;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskQuote;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskResultView;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskStartRequest;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskStatusView;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskSummary;
import cn.tolim.pudans.contract.storage.StorageFile;
import cn.tolim.pudans.contract.storage.StorageFileState;
import cn.tolim.pudans.core.ai.catalog.AiCapabilities;
import cn.tolim.pudans.core.ai.quota.AiPricing;
import cn.tolim.pudans.core.ai.quota.AiQuotas;
import cn.tolim.pudans.core.creation.content.ContentVisibility;
import cn.tolim.pudans.core.creation.content.TemplateAttribution;
import cn.tolim.pudans.core.creation.content.Voices;
import cn.tolim.pudans.core.creation.provider.ProviderFailureClassifier;
import cn.tolim.pudans.core.creation.provider.GenerationModelCatalog;
import cn.tolim.pudans.core.creation.provider.GenerationModelProfile;
import cn.tolim.pudans.core.creation.provider.GenerationParameterSchema;
import cn.tolim.pudans.core.creation.provider.MediaGenerationGateway;
import cn.tolim.pudans.core.creation.provider.MediaGenerationGateways;
import cn.tolim.pudans.core.rbac.permission.PermissionDirectory;
import cn.tolim.pudans.core.storage.FileRecords;
import cn.tolim.pudans.core.storage.StorageFileQuery;
import cn.tolim.pudans.core.user.Accounts;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.properties.CreationProperties;
import cn.tolim.pudans.infra.r2dbc.agent.AgentRunRepository;
import cn.tolim.pudans.infra.r2dbc.agent.AgentSessionRepository;
import cn.tolim.pudans.infra.r2dbc.creation.AssetRepository;
import cn.tolim.pudans.infra.r2dbc.creation.GenerationTaskStore;
import cn.tolim.pudans.infra.r2dbc.creation.TemplateRepository;
import cn.tolim.pudans.infra.utils.Digests;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Slf4j
@Service
@RequiredArgsConstructor
public class GenerationTasks {

    private static final BigDecimal ONE = BigDecimal.ONE;

    private static final String UNIT_REQUEST = "request";

    private static final String UNIT_IMAGE = "image";

    private static final String UNIT_VIDEO_SECOND = "video_second";

    private static final String UNIT_AUDIO_SECOND = "audio_second";

    private static final String UNIT_TTS_CHARACTER = "tts_character";

    private static final String CURRENCY_CREDITS = "credits";

    private static final String SETTING_DURATION = "duration";

    private static final String SETTING_QUANTITY = "quantity";

    private static final String SETTING_N = "n";

    private static final String SETTING_RATE = "rate";

    private static final String SETTING_LANGUAGE = "language";

    private static final String SETTING_INSTRUCTION = "instruction";

    private static final String VOICE_METADATA_STYLE = "style";

    private static final Set<GenerationTask.Status> CANCELLABLE = Set.of(
            GenerationTask.Status.QUEUED,
            GenerationTask.Status.RETRY_QUEUED,
            GenerationTask.Status.DISPATCHING,
            GenerationTask.Status.PROVIDER_RUNNING);

    private static final Set<GenerationTask.Operation> VIDEO_MODES = Set.of(
            GenerationTask.Operation.TEXT,
            GenerationTask.Operation.REFERENCE,
            GenerationTask.Operation.FRAME,
            GenerationTask.Operation.EDIT,
            GenerationTask.Operation.MOTION,
            GenerationTask.Operation.CONTINUE);

    private static final int RESULT_PAGE_SIZE = 100;

    private static final int RESULT_MAX_PAGES = 50;

    private static final int RESULT_BATCH_CONCURRENCY = 8;

    private static final int NOTE_MAX_LENGTH = 2000;

    private static final String NOTE_SOURCE_TASK = "task";

    private static final String NOTE_SOURCE_ERROR_CODE = "error-code";

    private static final String SENSITIVE_RETRY_MESSAGE =
            "该提示词已被官方服务判定为不可用，请修改提示词或输入素材后重新生成。";

    private static final List<GenerationTask.Status> PROCESSING_EXPECTED = List.of(
            GenerationTask.Status.QUEUED,
            GenerationTask.Status.RETRY_QUEUED,
            GenerationTask.Status.DISPATCHING,
            GenerationTask.Status.PROVIDER_RUNNING,
            GenerationTask.Status.DOWNLOADING,
            GenerationTask.Status.ARCHIVING);

    private static final List<GenerationTask.Status> DISPATCHABLE = List.of(
            GenerationTask.Status.QUEUED, GenerationTask.Status.RETRY_QUEUED);

    private final GenerationTaskStore store;

    private final AiTaskQueue queue;

    private final ObjectProvider<GenerationModelCatalog> catalogs;

    private final AiCapabilities capabilities;

    private final MediaGenerationGateways gateways;

    private final GenerationTaskEvents events;

    private final GenerationTaskCancellations cancellations;

    private final GenerationSensitivePromptGuard sensitivePromptGuard;

    private final TemplateRepository templateRepository;

    private final FileRecords fileRecords;

    private final AiPricing pricing;

    private final AiQuotas quotas;

    private final AssetRepository assets;

    private final Voices voices;

    private final Accounts accounts;

    private final GenerationTaskAudit audit;

    private final AgentSessionRepository agentSessions;

    private final AgentRunRepository agentRuns;

    private final PermissionDirectory permissions;

    private final CreationProperties properties;

    private final AiTaskRetryQueue retryQueue;

    private Clock clock = Clock.systemUTC();

    public record StartResult(GenerationTaskSummary task, boolean created) {}

    // 创建任务前先由模型目录校验模型能力与 settings schema。
    public Mono<StartResult> start(
            RequestIdentity identity, GenerationTaskStartRequest request, String idempotencyKey) {
        return start(identity, Set.of(), request, idempotencyKey);
    }

    // 生成任务由服务端重新报价并预占，HTTP 与内部调用都不信任请求携带的预扣标识。
    public Mono<StartResult> start(
            RequestIdentity identity,
            Collection<String> roles,
            GenerationTaskStartRequest request,
            String idempotencyKey) {
        var idempotencyError = validateIdempotency(idempotencyKey);
        if (idempotencyError != null) {
            return Mono.error(idempotencyError);
        }
        if (request == null) {
            return Mono.error(requestRequired());
        }
        var reservationError = validateClientReservation(request);
        if (reservationError != null) {
            return Mono.error(reservationError);
        }
        var scopedKey = scopedIdempotencyKey(identity, idempotencyKey);
        return store.findByIdempotencyKey(scopedKey)
                .flatMap(existing -> Objects.equals(existing.ownerId(), identity.ownerId())
                                && Objects.equals(existing.workspaceId(), identity.workspaceId())
                        ? Mono.just(new StartResult(summary(existing), false))
                        : Mono.error(new ApiException(
                                HttpStatus.CONFLICT,
                                "generation-idempotency-key-conflict",
                                "幂等键已被其他归属使用。")))
                .switchIfEmpty(Mono.defer(() -> startNewTask(identity, roles, request, scopedKey)));
    }

    private Mono<StartResult> startNewTask(
            RequestIdentity identity,
            Collection<String> roles,
            GenerationTaskStartRequest request,
            String scopedKey) {
        return ensureUserTaskCapacity(identity)
                .then(Mono.defer(() -> prepareQuote(identity, request)))
                .flatMap(prepared -> assertPromptSubmissionAllowed(
                                identity, request, prepared.provider())
                        .then(Mono.defer(() -> reserve(identity, roles, request, prepared.quote())))
                        .flatMap(reserved -> ensureParent(identity, request.parentTaskId())
                                .then(Mono.defer(() -> insert(
                                        identity,
                                        request,
                                        scopedKey,
                                        reserved.taskId(),
                                        prepared.mediaType(),
                                        prepared.operation(),
                                        prepared.settings(),
                                        reserved.reservation().id())))
                                .onErrorResume(error -> releaseQuietly(
                                                reserved.reservation().id())
                                        .then(Mono.error(error)))));
    }

    // 同一归属的活跃任务超过上限时拒绝继续创建，避免单用户挤占队列。
    private Mono<Void> ensureUserTaskCapacity(RequestIdentity identity) {
        return store
                .countActiveByOwner(identity.ownerId(), identity.workspaceId())
                .flatMap(count -> count >= properties.getMaxActiveTasksPerUser()
                        ? Mono.error(new ApiException(
                                HttpStatus.TOO_MANY_REQUESTS,
                                GenerationTask.ACTIVE_LIMIT_CODE,
                                GenerationTask.ACTIVE_LIMIT_MESSAGE))
                        : Mono.empty());
    }

    // 只读报价复用启动校验链，不落库也不预占，供前端确认积分。
    public Mono<GenerationTaskQuote> quote(
            RequestIdentity identity, GenerationTaskStartRequest request) {
        if (request == null) {
            return Mono.error(requestRequired());
        }
        return prepareQuote(identity, request)
                .map(prepared -> quoteView(request, prepared));
    }

    // 启动与报价共用同一校验入口，避免两套规则漂移。
    private Mono<PreparedQuote> prepareQuote(
            RequestIdentity identity, GenerationTaskStartRequest request) {
        var validation = validateStart(request);
        if (validation != null) {
            return Mono.error(validation);
        }
        return validateTemplate(identity, request)
                .then(Mono.defer(() -> validateAgentScope(identity, request)))
                .then(Mono.defer(() -> resolveQuote(identity, request)));
    }

    // 模板只能引用当前身份可见的公开已上架模板或本人模板，越权统一按不存在处理。
    private Mono<Void> validateTemplate(
            RequestIdentity identity, GenerationTaskStartRequest request) {
        var templateId = request.templateId();
        if (templateId == null) {
            return Mono.empty();
        }
        var mediaType = GenerationTask.MediaType.fromCode(request.mediaType());
        var operation = GenerationTask.Operation.fromCode(request.operation());
        var hasInputs = !inputAssetIds(request).isEmpty();
        return templateRepository
                .findById(templateId)
                .flatMap(template -> {
                    if ("audio".equals(template.mediaType())) {
                        return Mono.error(new ApiException(
                                HttpStatus.BAD_REQUEST,
                                "template-media-type-unsupported",
                                "音频模板暂不支持用于生成。"));
                    }
                    if (!ContentVisibility.templateVisibleTo(template, identity)) {
                        return Mono.error(new ApiException(
                                HttpStatus.NOT_FOUND,
                                "template-not-found",
                                "模板不存在或当前身份不可使用。"));
                    }
                    if (!TemplateAttribution.mediaMatches(template, mediaType.getCode())) {
                        return Mono.error(new ApiException(
                                HttpStatus.BAD_REQUEST,
                                "template-media-type-mismatch",
                                "模板媒体类型与当前生成不一致。"));
                    }
                    if (!TemplateAttribution.operationMatches(template, operation.getCode(), hasInputs)) {
                        return Mono.error(new ApiException(
                                HttpStatus.BAD_REQUEST,
                                "template-operation-mismatch",
                                "模板生成模式与当前生成不一致。"));
                    }
                    return Mono.just(template);
                })
                .switchIfEmpty(Mono.error(new ApiException(
                        HttpStatus.NOT_FOUND,
                        "template-not-found",
                        "模板不存在或当前身份不可使用。")))
                .then();
    }

    // 报价只读目录与价格，不落库也不预占；模型能力不符直接拒绝。
    private Mono<PreparedQuote> resolveQuote(
            RequestIdentity identity, GenerationTaskStartRequest request) {
        var mediaType = GenerationTask.MediaType.fromCode(request.mediaType());
        var operation = GenerationTask.Operation.fromCode(request.operation());
        var catalog = catalogs.getIfAvailable();
        if (catalog == null) {
            return Mono.error(catalogMissing());
        }
        return capabilities.isEnabled(mediaType.getCode()).flatMap(enabled -> {
            if (!enabled) {
                return Mono.error(new ApiException(
                        HttpStatus.CONFLICT,
                        "ai-capability-disabled",
                        "当前能力已停用，无法创建生成任务。"));
            }
            return catalog.resolve(request.modelId(), mediaType)
                    .switchIfEmpty(Mono.error(modelMissing()))
                    .flatMap(profile -> {
                    if (!profile.mediaTypes().contains(mediaType)) {
                        return Mono.error(new ApiException(
                                HttpStatus.BAD_REQUEST,
                                "generation-model-media-type-unsupported",
                                "当前模型不支持该媒体类型。"));
                    }
                    var rawSettings = settings(request);
                    var normalizedSettings = catalog.normalize(profile, mediaType, rawSettings);
                    return catalog
                            .validate(
                                    profile,
                                    mediaType,
                                    operation,
                                    request.prompt(),
                                    normalizedSettings,
                                    inputAssetIds(request))
                            .then(validateAssetOwnership(
                                    identity, inputAssetIds(request), request.parentAssetId()))
                            .then(Mono.defer(() -> applyVoiceSettings(
                                    identity,
                                    normalizedSettings,
                                    rawSettings,
                                    profile,
                                    mediaType,
                                    operation)))
                            .flatMap(settingsWithVoice -> {
                                var validation = settingsWithVoice.equals(normalizedSettings)
                                        ? Mono.<Void>empty()
                                        : catalog.validate(
                                                profile,
                                                mediaType,
                                                operation,
                                                request.prompt(),
                                                settingsWithVoice,
                                                inputAssetIds(request));
                                return validation.then(Mono.defer(() -> {
                                    if (gateways.find(profile.provider()).isEmpty()) {
                                        return Mono.error(providerMissing());
                                    }
                                    var units = mediaUnits(
                                            mediaType, operation, request.prompt(), settingsWithVoice);
                                    return pricing
                                            .quoteMedia(request.modelId(), units, now())
                                            .map(quote -> new PreparedQuote(
                                                    mediaType,
                                                    operation,
                                                    settingsWithVoice,
                                                    units,
                                                    quote,
                                                    profile.provider()));
                                }));
                            });
                    });
        });
    }

    // 语音任务校验音色归属，并把音色语言与风格合并进请求参数。
    private Mono<Map<String, Object>> applyVoiceSettings(
            RequestIdentity identity,
            Map<String, Object> settings,
            Map<String, Object> rawSettings,
            GenerationModelProfile profile,
            GenerationTask.MediaType mediaType,
            GenerationTask.Operation operation) {
        var value = settings.get(GenerationParameterSchema.VOICE_ID);
        if (value == null) {
            if (mediaType == GenerationTask.MediaType.AUDIO
                    && operation == GenerationTask.Operation.SPEECH) {
                return Mono.error(voiceRequired());
            }
            return Mono.just(settings);
        }
        UUID voiceId;
        try {
            voiceId = UUID.fromString(value.toString().trim());
        } catch (IllegalArgumentException error) {
            return Mono.error(voiceIdInvalid());
        }
        return voices
                .requireUsableForSpeech(identity, voiceId)
                .flatMap(voice -> voiceModelMatches(voice, profile, mediaType, operation)
                        ? Mono.just(withVoiceMetadata(
                                settings, rawSettings, voice, mediaType, operation))
                        : Mono.error(voiceModelMismatch()));
    }

    // 音色语言与指令只补充缺失参数，请求显式传入的值优先。
    private static Map<String, Object> withVoiceMetadata(
            Map<String, Object> settings,
            Map<String, Object> rawSettings,
            VoiceProfile voice,
            GenerationTask.MediaType mediaType,
            GenerationTask.Operation operation) {
        if (mediaType != GenerationTask.MediaType.AUDIO
                || operation != GenerationTask.Operation.SPEECH
                || !CreationValues.VOICE_PROVIDER_QWEN.equals(voice.provider())) {
            return settings;
        }
        var merged = new LinkedHashMap<>(settings);
        var changed = mergeVoiceMetadata(
                merged,
                rawSettings,
                SETTING_LANGUAGE,
                metadataText(voice.metadata(), SETTING_LANGUAGE));
        changed |= mergeVoiceMetadata(
                merged, rawSettings, SETTING_INSTRUCTION, voiceInstruction(voice));
        return changed ? Map.copyOf(merged) : settings;
    }

    // 模型默认值可被音色配置覆盖，但请求显式值不能被覆盖。
    private static boolean mergeVoiceMetadata(
            Map<String, Object> settings,
            Map<String, Object> rawSettings,
            String key,
            String value) {
        if (value == null
                || (rawSettings != null
                        && rawSettings.containsKey(key)
                        && rawSettings.get(key) != null)) {
            return false;
        }
        if (Objects.equals(settings.get(key), value)) {
            return false;
        }
        settings.put(key, value);
        return true;
    }

    // 新指令优先，旧音色沿用原有的风格字段。
    private static String voiceInstruction(VoiceProfile voice) {
        var instruction = metadataText(voice.metadata(), SETTING_INSTRUCTION);
        return instruction == null
                ? metadataText(voice.metadata(), VOICE_METADATA_STYLE)
                : instruction;
    }

    // 元数据只接受非空文本，避免把结构化值误传给语音参数。
    private static String metadataText(Map<String, Object> metadata, String key) {
        if (metadata == null) {
            return null;
        }
        var value = metadata.get(key);
        return value instanceof CharSequence text && StringUtils.hasText(text)
                ? text.toString().trim()
                : null;
    }

    // 仅千问语音要求模型一致，其他供应商音色允许跨模型复用。
    private static boolean voiceModelMatches(
            VoiceProfile voice,
            GenerationModelProfile profile,
            GenerationTask.MediaType mediaType,
            GenerationTask.Operation operation) {
        if (mediaType != GenerationTask.MediaType.AUDIO
                || operation != GenerationTask.Operation.SPEECH) {
            return true;
        }
        if (!CreationValues.VOICE_PROVIDER_QWEN.equals(voice.provider())) {
            return true;
        }
        if (!StringUtils.hasText(voice.providerModelId())) {
            return true;
        }
        return voice.providerModelId().trim().equals(profile.providerModel().trim());
    }

    public Mono<GenerationTaskPage> mine(
            RequestIdentity identity, UUID sessionId, Instant before, int limit) {
        var boundedLimit = boundedLimit(limit);
        return page(
                store.listMine(identity.ownerId(), identity.workspaceId(), sessionId, before, boundedLimit),
                boundedLimit);
    }

    public Mono<GenerationTaskPage> listAll(Instant before, int limit) {
        var boundedLimit = boundedLimit(limit);
        return page(store.listAll(before, boundedLimit), boundedLimit);
    }

    // 管理端异常任务列表读取失败或取消状态，并附带管理员排查备注。
    public Mono<GenerationTaskFailurePage> listFailed(Instant before, int limit) {
        var boundedLimit = boundedLimit(limit);
        return store.listFailed(before, boundedLimit)
                .collectList()
                .flatMap(tasks -> {
                    if (tasks.isEmpty()) {
                        return Mono.just(new GenerationTaskFailurePage(List.of(), null));
                    }
                    var taskIds = tasks.stream().map(GenerationTask::id).toList();
                    var errorCodes = tasks.stream()
                            .map(GenerationTask::errorCode)
                            .map(GenerationTasks::normalizeErrorCode)
                            .filter(Objects::nonNull)
                            .distinct()
                            .toList();
                    var errorNoteStream = errorCodes.isEmpty()
                            ? Flux.<GenerationErrorNote>empty()
                            : store.findErrorNotesByErrorCodes(errorCodes);
                    return Mono.zip(
                                    summaries(tasks),
                                    store.findNotesByTaskIds(taskIds)
                                            .collectMap(GenerationTaskNote::taskId),
                                    errorNoteStream.collectMap(GenerationErrorNote::errorCode))
                            .map(tuple -> {
                                var taskNotes = tuple.getT2();
                                var errorNotes = tuple.getT3();
                                var items = tuple.getT1().stream()
                                        .map(summary -> failureSummary(
                                                summary,
                                                taskNotes.get(summary.id()),
                                                errorCodeNote(summary, errorNotes)))
                                        .toList();
                                var nextCursor = items.size() < boundedLimit
                                        ? null
                                        : items.get(items.size() - 1)
                                                .task()
                                                .createdAt()
                                                .toString();
                                return new GenerationTaskFailurePage(items, nextCursor);
                            });
                });
    }

    // 同类错误备注只维护一份模板，任务通过错误码在读取时继承。
    public Mono<GenerationTaskFailureSummary> updateNote(
            UUID taskId, String note, String updatedBy, boolean applyToSameError) {
        var normalized = normalizeNote(note);
        if (normalized != null && normalized.length() > NOTE_MAX_LENGTH) {
            return Mono.error(noteTooLong());
        }
        return store.findById(taskId)
                .switchIfEmpty(Mono.error(taskNotFound()))
                .flatMap(task -> {
                    if (task.status() != GenerationTask.Status.FAILED
                            && task.status() != GenerationTask.Status.CANCELLED) {
                        return Mono.error(noteNotAllowed());
                    }
                    var errorCode = normalizeErrorCode(task.errorCode());
                    if (applyToSameError && errorCode == null) {
                        return Mono.error(errorCodeRequired());
                    }
                    return summaries(List.of(task)).flatMap(items -> {
                        var summary = items.getFirst();
                        if (applyToSameError) {
                            if (normalized == null) {
                                return store.deleteErrorNote(errorCode)
                                        .then(store.deleteNote(taskId))
                                        .thenReturn(failureSummary(summary, null, null));
                            }
                            return store
                                    .upsertErrorNote(errorCode, normalized, updatedBy, now())
                                    .flatMap(saved -> store.deleteNote(taskId)
                                            .thenReturn(failureSummary(summary, null, saved)));
                        }
                        if (normalized == null) {
                            return store.deleteNote(taskId)
                                    .then(findErrorCodeNote(task))
                                    .map(inherited -> failureSummary(summary, null, inherited))
                                    .defaultIfEmpty(failureSummary(summary, null, null));
                        }
                        return store.upsertNote(taskId, normalized, updatedBy, now())
                                .map(saved -> failureSummary(summary, saved, null));
                    });
                });
    }

    private Mono<GenerationTaskPage> page(Flux<GenerationTask> tasks, int boundedLimit) {
        return tasks.collectList()
                .flatMap(this::summaries)
                .map(items -> {
                    var nextCursor = items.size() < boundedLimit
                            ? null
                            : items.get(items.size() - 1).createdAt().toString();
                    return new GenerationTaskPage(items, nextCursor);
                });
    }

    private static int boundedLimit(int limit) {
        return Math.max(1, Math.min(limit, 100));
    }

    private static String normalizeNote(String note) {
        return StringUtils.hasText(note) ? note.trim() : null;
    }

    private static String normalizeErrorCode(String errorCode) {
        return StringUtils.hasText(errorCode) ? errorCode.trim().toLowerCase(Locale.ROOT) : null;
    }

    private Mono<GenerationErrorNote> findErrorCodeNote(GenerationTask task) {
        var errorCode = normalizeErrorCode(task.errorCode());
        if (errorCode == null) {
            return Mono.empty();
        }
        return store.findErrorNotesByErrorCodes(List.of(errorCode)).next();
    }

    private static GenerationErrorNote errorCodeNote(
            GenerationTaskSummary summary, Map<String, GenerationErrorNote> notes) {
        var errorCode = normalizeErrorCode(summary.errorCode());
        return errorCode == null ? null : notes.get(errorCode);
    }

    private static GenerationTaskFailureSummary failureSummary(
            GenerationTaskSummary summary,
            GenerationTaskNote taskNote,
            GenerationErrorNote errorNote) {
        if (taskNote != null) {
            return new GenerationTaskFailureSummary(
                    summary, taskNote.note(), taskNote.updatedBy(), taskNote.updatedAt(), NOTE_SOURCE_TASK);
        }
        if (errorNote != null) {
            return new GenerationTaskFailureSummary(
                    summary,
                    errorNote.note(),
                    errorNote.updatedBy(),
                    errorNote.updatedAt(),
                    NOTE_SOURCE_ERROR_CODE);
        }
        return new GenerationTaskFailureSummary(
                summary, null, null, null, null);
    }

    public Mono<GenerationTaskStatusView> status(RequestIdentity identity, UUID taskId) {
        return requireOwned(identity, taskId).flatMap(this::statusView);
    }

    // 管理端跨归属读取任务状态。
    public Mono<GenerationTaskStatusView> statusAny(UUID taskId) {
        return store.findById(taskId)
                .switchIfEmpty(Mono.error(taskNotFound()))
                .flatMap(this::statusView);
    }

    public Mono<GenerationTaskResultView> result(RequestIdentity identity, UUID taskId) {
        return requireOwned(identity, taskId).flatMap(this::resultView);
    }

    // 批量结果只返回当前归属下可读取的任务，缺失或未完成的任务由前端占位。
    public Mono<List<GenerationTaskResultView>> results(
            RequestIdentity identity, List<UUID> taskIds) {
        return Flux.fromIterable(taskIds)
                .flatMapSequential(
                        taskId -> result(identity, taskId)
                                .onErrorResume(
                                        ApiException.class,
                                        error -> isUnavailableResult(error)
                                                ? Mono.empty()
                                                : Mono.error(error)),
                        RESULT_BATCH_CONCURRENCY)
                .collectList();
    }

    private static boolean isUnavailableResult(ApiException error) {
        return error.getStatusCode().value() == HttpStatus.NOT_FOUND.value()
                || error.getStatusCode().value() == HttpStatus.CONFLICT.value();
    }

    // 管理端跨归属读取任务结果。
    public Mono<GenerationTaskResultView> resultAny(UUID taskId) {
        return store.findById(taskId)
                .switchIfEmpty(Mono.error(taskNotFound()))
                .flatMap(this::resultView);
    }

    private Mono<GenerationTaskStatusView> statusView(GenerationTask task) {
        return Mono.zip(
                        store.listAttempts(task.id())
                                .map(GenerationTasks::attemptView)
                                .collectList(),
                        summaries(List.of(task)),
                        parentTaskPrompt(task.parentTaskId()),
                        parentAssetName(task.parentAssetId()))
                .map(tuple -> view(
                        task,
                        tuple.getT2().getFirst(),
                        tuple.getT1(),
                        tuple.getT3(),
                        tuple.getT4()));
    }

    // 父任务与父资产补展示名，详情不再只显示 UUID。
    private Mono<Optional<String>> parentTaskPrompt(UUID parentTaskId) {
        if (parentTaskId == null) {
            return Mono.just(Optional.empty());
        }
        return store.findById(parentTaskId)
                .map(parent -> Optional.ofNullable(parent.prompt()))
                .defaultIfEmpty(Optional.empty());
    }

    private Mono<Optional<String>> parentAssetName(UUID parentAssetId) {
        if (parentAssetId == null) {
            return Mono.just(Optional.empty());
        }
        return assets.findById(parentAssetId)
                .map(asset -> Optional.ofNullable(asset.name()))
                .defaultIfEmpty(Optional.empty());
    }

    // 取消先写 Redis 标记并尝试供应商取消，数据库状态是最终事实。
    public Mono<GenerationTaskSummary> cancel(RequestIdentity identity, UUID taskId) {
        return requireOwned(identity, taskId)
                .flatMap(task -> cancelTask(task, () -> requireOwned(identity, taskId)));
    }

    // 管理端强制取消不校验归属，但复用同一取消状态机。
    public Mono<GenerationTaskSummary> forceCancel(UUID taskId) {
        return store
                .findById(taskId)
                .switchIfEmpty(Mono.error(taskNotFound()))
                .flatMap(task -> cancelTask(
                        task,
                        () -> store.findById(taskId).switchIfEmpty(Mono.error(taskNotFound()))));
    }

    // 先写取消标记再尝试远端取消，数据库状态作为最终事实。
    private Mono<GenerationTaskSummary> cancelTask(
            GenerationTask task, Supplier<Mono<GenerationTask>> reload) {
        if (task.status() == GenerationTask.Status.CANCELLED) {
            return releaseQuietly(task).map(GenerationTasks::summary);
        }
        if (!CANCELLABLE.contains(task.status())) {
            return Mono.error(notCancellable());
        }
        var marks = cancellations.markTask(task.id());
        if (task.runId() != null) {
            marks = marks.then(cancellations.markRun(task.runId()));
        }
        return marks
                .then(cancelProvider(task))
                .flatMap(outcome -> store.cancel(
                                task.id(),
                                CANCELLABLE,
                                outcome.errorCode(),
                                outcome.errorMessage(),
                                now())
                        .flatMap(this::releaseQuietly)
                        .flatMap(cancelled -> events
                                .publish(cancelled, GenerationTaskEvents.TASK_CANCELLED, cancelledData(cancelled))
                                .thenReturn(summary(cancelled)))
                        .switchIfEmpty(Mono.defer(() -> reload.get()
                                .flatMap(current -> current.status() == GenerationTask.Status.CANCELLED
                                        ? releaseQuietly(current).map(GenerationTasks::summary)
                                        : Mono.error(notCancellable())))));
    }

    // 重试沿用原任务参数生成新尝试，已发送请求时先与供应商对账。
    public Mono<GenerationTaskSummary> retry(RequestIdentity identity, UUID taskId) {
        return retry(identity, Set.of(), taskId);
    }

    // 重试由服务端重新报价预占，内部重放使用独立幂等键。
    public Mono<GenerationTaskSummary> retry(
            RequestIdentity identity, Collection<String> roles, UUID taskId) {
        return requireOwned(identity, taskId).flatMap(task -> {
            if (task.status() != GenerationTask.Status.FAILED) {
                return Mono.error(new ApiException(
                        HttpStatus.CONFLICT,
                        "generation-task-not-retryable",
                        "只有失败任务可以重试。"));
            }
            var modeError = validateVideoMode(task.mediaType(), task.operation());
            if (modeError != null) {
                return Mono.error(modeError);
            }
            return rejectForbiddenRetry(task)
                    .then(Mono.defer(() -> ensureUserTaskCapacity(identity)))
                    .then(Mono.defer(() -> validateAssetOwnership(
                                    identity, task.inputAssetIds(), task.parentAssetId())
                            .then(Mono.defer(() -> retryAfterAssetCheck(task, roles)))));
        });
    }

    // 已发出请求的任务先查供应商状态，避免重复提交生成。
    private Mono<GenerationTaskSummary> retryAfterAssetCheck(
            GenerationTask task, Collection<String> roles) {
        var taskId = task.id();
        return store.countAttempts(taskId).flatMap(count -> {
            if (count >= GenerationTaskKeys.MAX_ATTEMPTS) {
                return Mono.error(new ApiException(
                        HttpStatus.CONFLICT,
                        "generation-task-attempts-exhausted",
                        "任务尝试次数已达上限。"));
            }
            return routeFor(task.mediaType(), task.modelId()).flatMap(route -> {
                if (!task.providerRequestSent()) {
                    return enqueueRetry(task, false, null, route, roles);
                }
                return latestAttempt(taskId).flatMap(attempt -> {
                    if (canResubmitImageWithoutProviderTask(task, attempt.orElse(null))) {
                        return enqueueRetry(task, false, null, route, roles);
                    }
                    return route.gateway()
                            .find(reference(task, route.profile(), attempt.orElse(null)))
                            .subscribeOn(Schedulers.boundedElastic())
                            .timeout(GenerationTaskTimeouts.PROVIDER_STATUS)
                            .switchIfEmpty(Mono.error(providerStatusUnavailable()))
                            .flatMap(state -> retryAcceptedTask(task, state, route, roles))
                            .onErrorResume(error -> error instanceof ApiException
                                    ? Mono.error(error)
                                    : Mono.error(providerStatusUnavailable()));
                });
            });
        });
    }

    // 同步图片任务没有远端任务标识时无法对账，允许重新提交。
    private static boolean canResubmitImageWithoutProviderTask(
            GenerationTask task, GenerationTask.Attempt attempt) {
        return task.mediaType() == GenerationTask.MediaType.IMAGE
                && !StringUtils.hasText(task.providerTaskId())
                && (attempt == null
                        || (!StringUtils.hasText(attempt.providerTaskId())
                                && !StringUtils.hasText(attempt.providerRequestId())));
    }

    // 读取任务并校验 owner 与 workspace，跨归属统一返回不存在。
    public Mono<GenerationTask> requireOwned(RequestIdentity identity, UUID taskId) {
        return store.findById(taskId)
                .filter(task -> Objects.equals(task.ownerId(), identity.ownerId())
                        && Objects.equals(task.workspaceId(), identity.workspaceId()))
                .switchIfEmpty(Mono.error(taskNotFound()));
    }

    Mono<GenerationTask> find(UUID taskId) {
        return store.findById(taskId);
    }

    Mono<Integer> nextAttemptNumber(UUID taskId) {
        return store.countAttempts(taskId).map(count -> Math.toIntExact(count + 1));
    }

    Mono<GenerationTaskStore.Processing> beginProcessing(
            GenerationTask task, GenerationTask.Attempt attempt) {
        return store.beginProcessing(task.id(), PROCESSING_EXPECTED, DISPATCHABLE, attempt);
    }

    Mono<GenerationTask> markProviderRequestStarted(UUID taskId) {
        return store.markProviderRequestStarted(taskId);
    }

    Mono<GenerationTask> confirmProviderRunning(UUID taskId, String providerTaskId) {
        return store.confirmProviderRunning(taskId, providerTaskId);
    }

    Mono<GenerationTask> transition(
            UUID taskId, Set<GenerationTask.Status> expected, GenerationTask.Status target) {
        return store.transition(taskId, expected, target);
    }

    // 成功落库后结算配额，结算失败不回滚已产生的结果。
    Mono<GenerationTask> succeed(UUID taskId, UUID attemptId, List<String> resultAssetIds) {
        return store.succeed(taskId, attemptId, resultAssetIds, now())
                .flatMap(this::settleQuietly);
    }

    // 失败落库后释放预占，保留错误码供前端提示与重试判断。
    Mono<GenerationTask> fail(
            UUID taskId,
            UUID attemptId,
            Set<GenerationTask.Status> expected,
            String errorCode,
            String errorMessage,
            boolean providerRequestSent,
            String providerTaskId) {
        return store.fail(
                        taskId,
                        attemptId,
                        expected,
                        errorCode,
                        errorMessage,
                        providerRequestSent,
                        providerTaskId,
                        now())
                .flatMap(this::releaseQuietly);
    }

    // 可重试的供应商故障回到重试队列，保留原预占并让 worker 创建下一次 attempt。
    Mono<GenerationTask> scheduleRetry(
            UUID taskId,
            UUID attemptId,
            int attemptNo,
            String errorCode,
            String errorMessage,
            boolean providerRequestSent,
            boolean preserveProviderReference,
            String providerTaskId,
            Duration retryAfter) {
        var dueAt = now().plus(GenerationRetryPolicy.delay(attemptNo, retryAfter));
        return store
                .retryAfterFailure(
                        taskId,
                        attemptId,
                        PROCESSING_EXPECTED,
                        errorCode,
                        errorMessage,
                        providerRequestSent,
                        preserveProviderReference,
                        providerTaskId,
                        now())
                .flatMap(queued -> retryQueue
                        .schedule(taskId, dueAt)
                        .onErrorResume(error -> {
                            log.warn("生成任务延迟重试入队失败，回退为立即入队：task={}", taskId, error);
                            return queue.enqueue(taskId, "retry-fallback").then();
                        })
                        .thenReturn(queued));
    }

    Mono<Void> schedulePoll(UUID taskId, Instant dueAt) {
        return retryQueue.schedule(taskId, dueAt).onErrorResume(error -> {
            log.warn("生成任务轮询调度失败，回退为立即入队：task={}", taskId, error);
            return queue.enqueue(taskId, "poll-fallback").then();
        });
    }

    // 官方确认敏感后记录短期同提示词保护，不覆盖任务失败结果。
    Mono<Void> markSensitivePrompt(GenerationTask task, String provider) {
        if (task == null
                || !ProviderFailureClassifier.sensitiveInput(task.errorCode(), task.errorMessage())) {
            return Mono.empty();
        }
        return sensitivePromptGuard.mark(task, provider);
    }

    // 供应商侧已取消时同步本地状态并释放配额。
    Mono<GenerationTask> cancelByProvider(
            UUID taskId, String errorCode, String errorMessage) {
        return store.cancel(
                        taskId,
                        Set.of(
                                GenerationTask.Status.DISPATCHING,
                                GenerationTask.Status.PROVIDER_RUNNING,
                                GenerationTask.Status.DOWNLOADING,
                                GenerationTask.Status.ARCHIVING),
                        errorCode,
                        errorMessage,
                        now())
                .flatMap(this::releaseQuietly)
                .switchIfEmpty(Mono.defer(() -> store.findById(taskId)
                        .flatMap(current -> current.status() == GenerationTask.Status.CANCELLED
                                ? releaseQuietly(current)
                                : Mono.just(current))));
    }

    Mono<GenerationTask.Attempt> markAttemptSubmitted(
            UUID attemptId, String providerTaskId, String providerRequestId, UUID channelId) {
        return store.markAttemptSubmitted(attemptId, providerTaskId, providerRequestId, channelId);
    }

    Mono<GenerationTask.Attempt> markAttemptRunning(UUID attemptId) {
        return store.markAttemptRunning(attemptId);
    }

    Mono<GenerationTask.Attempt> markAttemptCancelled(UUID attemptId) {
        return store.markAttemptCancelled(attemptId, now());
    }

    Mono<Optional<GenerationTask.Attempt>> latestAttempt(UUID taskId) {
        return store.listAttempts(taskId)
                .collectList()
                .map(attempts -> attempts.isEmpty()
                        ? Optional.empty()
                        : Optional.of(attempts.get(attempts.size() - 1)));
    }

    Mono<List<StorageFile>> archivedFiles(GenerationTask task) {
        return archivedFiles(task, 1, new ArrayList<>());
    }

    static String attribute(StorageFile file, String name) {
        var attributes = file.getSpec() == null ? null : file.getSpec().getAttributes();
        return attributes == null ? null : attributes.get(name);
    }

    Mono<Boolean> cancelled(GenerationTask task) {
        return store.findById(task.id())
                .map(current -> current.status() == GenerationTask.Status.CANCELLED)
                .defaultIfEmpty(false)
                .flatMap(dbCancelled -> dbCancelled
                        ? Mono.just(true)
                        : cancellations.cancelled(task));
    }

    Mono<Route> routeFor(GenerationTask.MediaType mediaType, UUID modelId) {
        var catalog = catalogs.getIfAvailable();
        if (catalog == null) {
            return Mono.error(catalogMissing());
        }
        return catalog.resolve(modelId, mediaType)
                .switchIfEmpty(Mono.error(modelMissing()))
                .flatMap(profile -> {
                    var gateway = gateways.find(profile.provider()).orElse(null);
                    return gateway == null
                            ? Mono.error(providerMissing())
                            : Mono.just(new Route(profile, gateway));
                });
    }

    record Route(GenerationModelProfile profile, MediaGenerationGateway gateway) {}

    // 任务标识在预占前生成，确保配额记录与最终任务使用同一服务端标识。
    private Mono<ReservedStart> reserve(
            RequestIdentity identity,
            Collection<String> roles,
            GenerationTaskStartRequest request,
            AiPricing.UnitPriceQuote quote) {
        var taskId = UUID.randomUUID();
        return quotas.reserve(
                        identity,
                        roles == null ? Set.of() : roles,
                        new AiQuotas.ReservationRequest(
                                request.runId(),
                                taskId,
                                quote.credits(),
                                0,
                                0,
                                "generation:" + taskId))
                .map(reservation -> new ReservedStart(taskId, reservation));
    }

    // 仅提交与当前媒体类型相匹配的计量单位，价格规则自行选择。
    private static Map<String, BigDecimal> mediaUnits(
            GenerationTask.MediaType mediaType,
            GenerationTask.Operation operation,
            String prompt,
            Map<String, Object> settings) {
        var values = settings == null ? Map.<String, Object>of() : settings;
        var units = new LinkedHashMap<String, BigDecimal>();
        units.put(UNIT_REQUEST, ONE);
        var quantity = quantity(values);
        switch (mediaType) {
            case IMAGE -> units.put(UNIT_IMAGE, quantity);
            case VIDEO -> {
                var duration = duration(values);
                if (duration != null) {
                    units.put(UNIT_VIDEO_SECOND, duration.multiply(quantity));
                }
            }
            case AUDIO -> {
                if (operation == GenerationTask.Operation.SPEECH) {
                    units.put(
                            UNIT_TTS_CHARACTER,
                            speechCharacters(prompt, values).multiply(quantity));
                } else {
                    var duration = duration(values);
                    if (duration == null) {
                        throw new ApiException(
                                HttpStatus.BAD_REQUEST,
                                "generation-duration-invalid",
                                "模型未声明时长能力，无法安全生成。");
                    }
                    units.put(UNIT_AUDIO_SECOND, duration.multiply(quantity));
                }
            }
        }
        return Map.copyOf(units);
    }

    // 语音按文本码点计费，忽略客户端时长与语速。
    private static BigDecimal speechCharacters(String prompt, Map<String, Object> settings) {
        if (!StringUtils.hasText(prompt)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "generation-speech-prompt-required",
                    "语音生成必须提供文本内容。");
        }
        validateSpeechRate(settings.get(SETTING_RATE));
        return BigDecimal.valueOf(prompt.codePointCount(0, prompt.length()));
    }

    // 语速只做正数校验，具体范围由模型参数 schema 负责。
    private static void validateSpeechRate(Object value) {
        if (value == null) {
            return;
        }
        BigDecimal rate;
        try {
            rate = value instanceof Number number
                    ? new BigDecimal(number.toString())
                    : new BigDecimal(value.toString().trim());
        } catch (NumberFormatException error) {
            throw speechRateInvalid();
        }
        if (rate.signum() <= 0) {
            throw speechRateInvalid();
        }
    }

    // 语速非法时统一返回 400，避免暴露解析细节。
    private static ApiException speechRateInvalid() {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "generation-speech-rate-invalid",
                "语音语速必须是大于 0 的数值。");
    }

    // 兼容 n 与 quantity 两种历史字段，缺省为 1。
    private static BigDecimal quantity(Map<String, Object> settings) {
        var value = settings.containsKey(SETTING_N)
                ? settings.get(SETTING_N)
                : settings.get(SETTING_QUANTITY);
        var quantity = positiveDecimal(value, "生成数量必须是大于 0 的数值。");
        return quantity == null ? ONE : quantity;
    }

    // 时长缺失由调用方决定是否报错，图片等类型不需要。
    private static BigDecimal duration(Map<String, Object> settings) {
        return positiveDecimal(
                settings.get(SETTING_DURATION), "生成时长必须是大于 0 的数值。");
    }

    // 统一数字解析与正数校验，避免各参数重复实现。
    private static BigDecimal positiveDecimal(Object value, String message) {
        if (value == null) {
            return null;
        }
        BigDecimal resolved;
        try {
            resolved = value instanceof Number number
                    ? new BigDecimal(number.toString())
                    : new BigDecimal(value.toString().trim());
        } catch (NumberFormatException error) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "generation-parameter-invalid", message);
        }
        if (resolved.signum() <= 0) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "generation-parameter-invalid", message);
        }
        return resolved;
    }

    // 释放失败不改变任务终态，无任务上下文时按预扣记录写审计。
    private Mono<Void> releaseQuietly(UUID reservationId) {
        if (reservationId == null) {
            return Mono.empty();
        }
        return quotas.release(reservationId)
                .then()
                .onErrorResume(error -> {
                    log.warn("生成任务配额释放失败：reservation={}", reservationId, error);
                    auditReleaseFailure(
                            reservationId, () -> audit.quotaReleaseFailure(reservationId, error));
                    return Mono.empty();
                });
    }

    // 任务释放失败保留数据库终态，并记录任务与预扣的对账审计。
    private Mono<GenerationTask> releaseQuietly(GenerationTask task) {
        if (task == null) {
            return Mono.empty();
        }
        var reservationId = task.quotaReservationId();
        if (reservationId == null) {
            return Mono.just(task);
        }
        return quotas.release(reservationId)
                .thenReturn(task)
                .onErrorResume(error -> {
                    log.warn(
                            "生成任务配额释放失败：task={} reservation={}",
                            task.id(),
                            reservationId,
                            error);
                    auditReleaseFailure(task.id(), () -> audit.quotaReleaseFailure(task, error));
                    return Mono.just(task);
                });
    }

    // 审计失败只告警，保持静默释放不向调用方抛错。
    private void auditReleaseFailure(UUID reference, Runnable writer) {
        try {
            writer.run();
        } catch (RuntimeException auditError) {
            log.warn("生成任务配额释放失败审计写入异常：reference={}", reference, auditError);
        }
    }

    // 结算失败不能回滚已完成的结果，但要留下可对账的审计记录。
    private Mono<GenerationTask> settleQuietly(GenerationTask task) {
        if (task == null || task.quotaReservationId() == null) {
            return task == null ? Mono.empty() : Mono.just(task);
        }
        return quotas.settleReserved(task.quotaReservationId())
                .thenReturn(task)
                .onErrorResume(error -> {
                    log.warn(
                            "生成任务配额结算失败：task={} reservation={}",
                            task.id(),
                            task.quotaReservationId(),
                            error);
                    try {
                        audit.settlementFailure(task, error);
                    } catch (RuntimeException auditError) {
                        log.warn("生成任务结算失败审计写入异常：task={}", task.id(), auditError);
                    }
                    return Mono.just(task);
                });
    }

    // 落库失败或命中他人幂等键时释放预占，保证配额不悬挂。
    private Mono<StartResult> insert(
            RequestIdentity identity,
            GenerationTaskStartRequest request,
            String scopedKey,
            UUID taskId,
            GenerationTask.MediaType mediaType,
            GenerationTask.Operation operation,
            Map<String, Object> normalizedSettings,
            UUID quotaReservationId) {
        var task = new GenerationTask(
                taskId,
                identity.ownerId(),
                identity.workspaceId(),
                request.sessionId(),
                request.runId(),
                request.parentTaskId(),
                request.parentAssetId(),
                request.templateId(),
                mediaType,
                operation,
                request.modelId(),
                request.prompt(),
                normalizedSettings,
                inputAssetIds(request),
                GenerationTask.Status.QUEUED,
                false,
                null,
                List.of(),
                null,
                null,
                quotaReservationId,
                scopedKey,
                now(),
                null,
                null);
        return store.insertIfAbsent(task, properties.getMaxActiveTasksPerUser()).flatMap(insertion -> {
            if (!insertion.created()) {
                var existing = insertion.task();
                if (!Objects.equals(existing.ownerId(), identity.ownerId())
                        || !Objects.equals(existing.workspaceId(), identity.workspaceId())) {
                    return releaseQuietly(quotaReservationId)
                            .then(Mono.error(new ApiException(
                                    HttpStatus.CONFLICT,
                                    "generation-idempotency-key-conflict",
                                    "幂等键已被其他归属使用。")));
                }
                return releaseQuietly(quotaReservationId)
                        .thenReturn(new StartResult(summary(existing), false));
            }
            var created = insertion.task();
            var data = new LinkedHashMap<String, Object>();
            data.put("taskId", created.id());
            data.put("status", created.status().getCode());
            data.put("mediaType", created.mediaType().getCode());
            data.put("operation", created.operation().getCode());
            return events.publish(created, GenerationTaskEvents.TASK_QUEUED, data)
                    .then(queue.enqueue(created.id(), "created"))
                    .thenReturn(new StartResult(summary(created), true))
                    .onErrorResume(error -> failQueued(created, error));
        });
    }

    // 入队失败把任务置为失败并广播事件，避免队列故障留下假排队。
    private Mono<StartResult> failQueued(GenerationTask task, Throwable error) {
        log.warn("生成任务入队失败：task={}", task.id(), error);
        return fail(
                        task.id(),
                        null,
                        Set.of(GenerationTask.Status.QUEUED),
                        "generation-queue-unavailable",
                        "任务队列暂时不可用。",
                        false,
                        null)
                .flatMap(failed -> events.publish(
                        failed, GenerationTaskEvents.TASK_FAILED, failedData(failed)))
                .then(Mono.error(new ApiException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "generation-queue-unavailable",
                        "任务队列暂时不可用。")));
    }

    // 重试重新报价预占后入队，失败时释放新预占。
    private Mono<GenerationTaskSummary> enqueueRetry(
            GenerationTask task,
            boolean providerRequestSent,
            String providerTaskId,
            Route route,
            Collection<String> roles) {
        return retryReservation(task, route, roles).flatMap(reserved -> store
                .retry(
                        task.id(),
                        providerRequestSent,
                        providerTaskId,
                        reserved.reservation().id(),
                        reserved.settings())
                .switchIfEmpty(Mono.defer(() -> Mono.error(new ApiException(
                                HttpStatus.CONFLICT,
                                "generation-task-not-retryable",
                                "任务状态已变化，不能重试。"))))
                .onErrorResume(error -> releaseQuietly(reserved.reservation().id())
                        .then(Mono.error(error)))
                .flatMap(queued -> {
                    var data = new LinkedHashMap<String, Object>();
                    data.put("taskId", queued.id());
                    data.put("status", queued.status().getCode());
                    data.put("retry", true);
                    data.put("resumed", providerRequestSent);
                    return events.publish(queued, GenerationTaskEvents.TASK_QUEUED, data)
                            .then(queue.enqueue(queued.id(), "retry"))
                            .thenReturn(summary(queued))
                            .onErrorResume(error -> fail(
                                            queued.id(),
                                            null,
                                            Set.of(GenerationTask.Status.RETRY_QUEUED),
                                            "generation-queue-unavailable",
                                            "任务队列暂时不可用。",
                                            providerRequestSent,
                                            providerTaskId)
                                    .switchIfEmpty(Mono.defer(() -> releaseQuietly(queued)))
                                    .then(Mono.error(new ApiException(
                                            HttpStatus.SERVICE_UNAVAILABLE,
                                            "generation-queue-unavailable",
                                            "任务队列暂时不可用。"))));
                }));
    }

    // 按供应商回报的阶段决定续用远端任务还是重新提交。
    private Mono<GenerationTaskSummary> retryAcceptedTask(
            GenerationTask task,
            MediaGenerationGateway.State state,
            Route route,
            Collection<String> roles) {
        var phase = state.phase();
        if (phase == null) {
            return Mono.error(providerStatusUnavailable());
        }
        return switch (phase) {
            case SUCCEEDED -> enqueueRetry(
                    task,
                    true,
                    StringUtils.hasText(state.providerTaskId())
                            ? state.providerTaskId()
                            : task.providerTaskId(),
                    route,
                    roles);
            case FAILED, CANCELLED -> enqueueRetry(task, false, null, route, roles);
            case UNKNOWN -> Mono.error(new ApiException(
                    HttpStatus.CONFLICT,
                    "generation-provider-task-unknown",
                    "无法确认供应商任务状态，不能安全重试。"));
            case PENDING, RUNNING -> Mono.error(new ApiException(
                    HttpStatus.CONFLICT,
                    "generation-provider-task-active",
                    "供应商仍有活动任务，不能重复提交。"));
        };
    }

    // 重试使用独立幂等键重新预占，避免复用失败任务已释放的预扣。
    private Mono<ReservedRetry> retryReservation(
            GenerationTask task, Route route, Collection<String> roles) {
        if (task == null || task.modelId() == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "generation-model-required",
                    "生成任务必须选择模型。"));
        }
        return validateRetry(task, route.profile())
                .flatMap(settingsWithVoice -> pricing
                        .quoteMedia(
                                task.modelId(),
                                mediaUnits(
                                        task.mediaType(),
                                        task.operation(),
                                        task.prompt(),
                                        settingsWithVoice),
                                now())
                        .flatMap(quote -> quotas
                                .reserve(
                                        new RequestIdentity(
                                                task.ownerId(), task.workspaceId()),
                                        roles == null ? Set.of() : roles,
                                        new AiQuotas.ReservationRequest(
                                                task.runId(),
                                                task.id(),
                                                quote.credits(),
                                                0,
                                                0,
                                                "generation-retry:" + task.id() + ":"
                                                        + UUID.randomUUID()))
                                .map(reservation ->
                                        new ReservedRetry(settingsWithVoice, reservation))));
    }

    // 重试前按当前能力矩阵补齐缺失参数，防止旧任务绕过当前约束。
    private Mono<Map<String, Object>> validateRetry(
            GenerationTask task, GenerationModelProfile profile) {
        var catalog = catalogs.getIfAvailable();
        if (catalog == null) {
            return Mono.error(catalogMissing());
        }
        var rawSettings = task.settings() == null ? Map.<String, Object>of() : task.settings();
        var normalized = catalog.normalize(profile, task.mediaType(), rawSettings);
        return catalog.validate(
                        profile,
                        task.mediaType(),
                        task.operation(),
                        task.prompt(),
                        normalized,
                        task.inputAssetIds())
                .then(Mono.defer(() -> applyVoiceSettings(
                        new RequestIdentity(task.ownerId(), task.workspaceId()),
                        normalized,
                        rawSettings,
                        profile,
                        task.mediaType(),
                        task.operation())))
                .flatMap(settingsWithVoice -> settingsWithVoice.equals(normalized)
                        ? Mono.just(settingsWithVoice)
                        : catalog.validate(
                                        profile,
                                        task.mediaType(),
                                        task.operation(),
                                        task.prompt(),
                                        settingsWithVoice,
                                        task.inputAssetIds())
                                .thenReturn(settingsWithVoice));
    }

    // 只有确认供应商未受理或已终止时才发起远端取消。
    private Mono<CancelOutcome> cancelProvider(GenerationTask task) {
        if (!task.providerRequestSent()) {
            return Mono.just(CancelOutcome.NONE);
        }
        return routeFor(task.mediaType(), task.modelId())
                .flatMap(route -> latestAttempt(task.id())
                        .flatMap(attempt -> route.gateway()
                                .cancel(reference(task, route.profile(), attempt.orElse(null)))
                                .subscribeOn(Schedulers.boundedElastic())
                                .timeout(GenerationTaskTimeouts.PROVIDER_CANCEL)
                                .thenReturn(CancelOutcome.NONE)))
                .onErrorResume(error -> {
                    var code = error instanceof ApiException api
                            ? api.getCode()
                            : "generation-provider-cancel-failed";
                    return Mono.just(new CancelOutcome(code, "供应商取消失败，任务已本地取消。"));
                });
    }

    MediaGenerationGateway.Reference reference(
            GenerationTask task,
            GenerationModelProfile profile,
            GenerationTask.Attempt attempt) {
        return new MediaGenerationGateway.Reference(
                attempt == null ? task.id().toString() : attempt.id().toString(),
                task.providerTaskId(),
                attempt == null ? null : attempt.providerRequestId(),
                attempt == null || attempt.channelId() == null
                        ? profile.channelId()
                        : attempt.channelId(),
                task.modelId(),
                profile.providerModel(),
                task.mediaType());
    }

    private Mono<Void> ensureParent(RequestIdentity identity, UUID parentTaskId) {
        if (parentTaskId == null) {
            return Mono.empty();
        }
        return store.findById(parentTaskId)
                .filter(parent -> Objects.equals(parent.ownerId(), identity.ownerId())
                        && Objects.equals(parent.workspaceId(), identity.workspaceId()))
                .switchIfEmpty(Mono.error(new ApiException(
                        HttpStatus.NOT_FOUND,
                        "generation-parent-task-not-found",
                        "父生成任务不存在。")))
                .then();
    }

    // 结果视图说明资产登记状态，前端据此区分可播放与待登记。
    private Mono<GenerationTaskResultView> resultView(GenerationTask task) {
        if (task.status() != GenerationTask.Status.SUCCEEDED) {
            return Mono.error(new ApiException(
                    HttpStatus.CONFLICT,
                    "generation-task-not-finished",
                    "生成任务尚未成功完成。"));
        }
        return archivedFiles(task).map(files -> {
            var archived = files.stream()
                    .map(this::archivedResult)
                    .toList();
            var registrationState = !task.resultAssetIds().isEmpty()
                    ? "registered"
                    : archived.isEmpty() ? "not-archived" : "registration-pending";
            var message = switch (registrationState) {
                case "registered" -> "生成结果已登记为逻辑资产。";
                case "registration-pending" -> "结果已归档为 StorageFile，逻辑资产登记尚未完成。";
                default -> "任务成功但没有可用的归档结果。";
            };
            return new GenerationTaskResultView(
                    task.id(),
                    task.status().getCode(),
                    task.resultAssetIds(),
                    archived,
                    registrationState,
                    message,
                    task.finishedAt());
        });
    }

    private Mono<List<StorageFile>> archivedFiles(
            GenerationTask task, int page, List<StorageFile> collected) {
        var query = new StorageFileQuery(
                null,
                task.ownerId(),
                "creation",
                StorageFileState.ACTIVE,
                null,
                page,
                RESULT_PAGE_SIZE);
        return fileRecords.list(query).flatMap(result -> {
            result.getItems().stream()
                    .filter(file -> task.id().toString().equals(attribute(file, "generationTaskId")))
                    .forEach(collected::add);
            if (page >= result.getTotalPages() || page >= RESULT_MAX_PAGES) {
                return Mono.just(List.copyOf(collected));
            }
            return archivedFiles(task, page + 1, collected);
        });
    }

    private GenerationTaskResultView.ArchivedResult archivedResult(StorageFile file) {
        var spec = file.getSpec();
        return new GenerationTaskResultView.ArchivedResult(
                file.getMetadata().getName(),
                spec.getOriginalName(),
                spec.getContentType(),
                spec.getSize(),
                spec.getAttributes() == null ? null : spec.getAttributes().get("mediaType"));
    }

    private static ApiException validateIdempotency(String idempotencyKey) {
        if (!StringUtils.hasText(idempotencyKey)) {
            return new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "generation-idempotency-key-missing",
                    "缺少 Idempotency-Key 请求头。");
        }
        if (idempotencyKey.length() > 255) {
            return new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "generation-idempotency-key-invalid",
                    "幂等键长度不能超过 255。");
        }
        return null;
    }

    // 启动参数必须包含模型、媒体类型与合法操作。
    private static ApiException validateStart(GenerationTaskStartRequest request) {
        var reservationError = validateClientReservation(request);
        if (reservationError != null) {
            return reservationError;
        }
        if (request.modelId() == null) {
            return new ApiException(
                    HttpStatus.BAD_REQUEST, "generation-model-required", "生成任务必须选择模型。");
        }
        if (!StringUtils.hasText(request.mediaType())) {
            return new ApiException(
                    HttpStatus.BAD_REQUEST, "generation-media-type-required", "媒体类型不能为空。");
        }
        if (!StringUtils.hasText(request.operation())) {
            return new ApiException(
                    HttpStatus.BAD_REQUEST, "generation-operation-required", "生成操作不能为空。");
        }
        GenerationTask.MediaType mediaType;
        try {
            mediaType = GenerationTask.MediaType.fromCode(request.mediaType());
        } catch (IllegalArgumentException error) {
            return new ApiException(
                    HttpStatus.BAD_REQUEST, "generation-media-type-invalid", "媒体类型不受支持。");
        }
        GenerationTask.Operation operation;
        try {
            operation = GenerationTask.Operation.fromCode(request.operation());
        } catch (IllegalArgumentException error) {
            return new ApiException(
                    HttpStatus.BAD_REQUEST, "generation-operation-invalid", "生成操作不受支持。");
        }
        var modeError = validateVideoMode(mediaType, operation);
        if (modeError != null) {
            return modeError;
        }
        return null;
    }

    // 预扣只能由服务端创建，客户端携带一律拒绝。
    private static ApiException validateClientReservation(GenerationTaskStartRequest request) {
        if (request.quotaReservationId() == null) {
            return null;
        }
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "generation-quota-reservation-forbidden",
                "生成任务预扣由服务端创建，客户端不能指定预扣标识。");
    }

    // 运行与预算维度必须属于当前身份，避免把生成成本记到他人运行上。
    private Mono<Void> validateAgentScope(
            RequestIdentity identity, GenerationTaskStartRequest request) {
        var sessionId = request.sessionId();
        var runId = request.runId();
        if (sessionId == null) {
            return runId == null ? Mono.empty() : Mono.error(agentSessionRequired());
        }
        return agentSessions
                .findByIdAndOwnerIdAndWorkspaceId(
                        sessionId, identity.ownerId(), identity.workspaceId())
                .switchIfEmpty(Mono.error(agentSessionNotFound()))
                .flatMap(session -> {
                    if (runId == null) {
                        return Mono.empty();
                    }
                    return agentRuns
                            .findByIdAndSessionId(runId, sessionId)
                            .switchIfEmpty(Mono.error(agentRunNotFound()))
                            .then();
                });
    }

    // 会话型生成必须显式带上会话标识。
    private static ApiException agentSessionRequired() {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "generation-agent-session-required",
                "指定 Agent 运行时必须同时提供会话标识。");
    }

    // 会话不可见时按不存在处理，避免跨用户探测。
    private static ApiException agentSessionNotFound() {
        return new ApiException(
                HttpStatus.NOT_FOUND,
                "generation-agent-session-not-found",
                "Agent 会话不存在或不属于当前空间。");
    }

    // Run 缺失或不属于当前会话时统一按不存在处理。
    private static ApiException agentRunNotFound() {
        return new ApiException(
                HttpStatus.NOT_FOUND,
                "generation-agent-run-not-found",
                "Agent 运行不存在或不属于该会话。");
    }

    // 视频只支持声明的六种生成模式，其他组合直接拒绝。
    private static ApiException validateVideoMode(
            GenerationTask.MediaType mediaType, GenerationTask.Operation operation) {
        if (mediaType == GenerationTask.MediaType.VIDEO && !VIDEO_MODES.contains(operation)) {
            return new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "generation-video-mode-unsupported",
                    "视频生成仅支持文生、参考、首尾帧、编辑、运镜和延长六种模式。");
        }
        return null;
    }

    // 任务启动与重试都要先确认输入的图片、视频与父资产属于当前用户和空间。
    private Mono<Void> validateAssetOwnership(
            RequestIdentity identity, List<String> inputAssetIds, UUID parentAssetId) {
        var parsed = new ArrayList<UUID>();
        for (var value : inputAssetIds == null ? List.<String>of() : inputAssetIds) {
            if (!StringUtils.hasText(value)) {
                return Mono.error(inputAssetInvalid());
            }
            try {
                parsed.add(UUID.fromString(value.trim()));
            } catch (IllegalArgumentException error) {
                return Mono.error(inputAssetInvalid());
            }
        }
        var inputValidation = Flux.fromIterable(parsed)
                .distinct()
                .concatMap(assetId -> assets
                        .findOwned(assetId, identity)
                        .switchIfEmpty(Mono.error(inputAssetNotFound())))
                .then();
        if (parentAssetId == null) {
            return inputValidation;
        }
        return inputValidation.then(assets
                .findOwned(parentAssetId, identity)
                .switchIfEmpty(Mono.error(parentAssetNotFound()))
                .then());
    }

    // 输入资产类型必须与生成媒体类型匹配。
    private static ApiException inputAssetInvalid() {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "generation-input-asset-invalid",
                "输入资产标识无效。");
    }

    // 音色标识必须是合法 UUID，格式错误直接拒绝。
    private static ApiException voiceIdInvalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "voice-id-invalid", "音色标识无效。");
    }

    // 语音合成必须明确指定音色，避免供应商默认值漂移。
    private static ApiException voiceRequired() {
        return new ApiException(
                HttpStatus.BAD_REQUEST, "generation-voice-required", "语音生成需要明确的音色标识。");
    }

    // 音色所属厂商模型必须与本次生成模型一致。
    private static ApiException voiceModelMismatch() {
        return new ApiException(
                HttpStatus.CONFLICT,
                "voice-model-mismatch",
                "音色所属模型与本次生成模型不一致。");
    }

    // 输入资产不可见时返回 404，不区分越权与缺失。
    private static ApiException inputAssetNotFound() {
        return new ApiException(
                HttpStatus.NOT_FOUND,
                "generation-input-asset-not-found",
                "输入资产不存在或不属于当前空间。");
    }

    // 父资产不可见时与缺失同样处理。
    private static ApiException parentAssetNotFound() {
        return new ApiException(
                HttpStatus.NOT_FOUND,
                "generation-parent-asset-not-found",
                "父资产不存在或不属于当前空间。");
    }

    private static ApiException requestRequired() {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "generation-task-request-required",
                "生成任务请求不能为空。");
    }

    private static Map<String, Object> settings(GenerationTaskStartRequest request) {
        return request.settings() == null ? Map.of() : request.settings();
    }

    private static List<String> inputAssetIds(GenerationTaskStartRequest request) {
        return request.inputAssetIds() == null ? List.of() : request.inputAssetIds();
    }

    private static String scopedIdempotencyKey(RequestIdentity identity, String idempotencyKey) {
        return Digests.sha256Hex(
                identity.ownerId() + '\0' + identity.workspaceId() + '\0' + idempotencyKey);
    }

    private Mono<Void> assertPromptSubmissionAllowed(
            RequestIdentity identity, GenerationTaskStartRequest request, String provider) {
        return sensitivePromptGuard
                .blocked(identity, request, provider)
                .flatMap(blocked -> blocked
                        ? Mono.error(new ApiException(
                                HttpStatus.CONFLICT,
                                "generation-sensitive-prompt-forbidden",
                                SENSITIVE_RETRY_MESSAGE))
                        : Mono.empty());
    }

    private Mono<Void> rejectForbiddenRetry(GenerationTask task) {
        if (ProviderFailureClassifier.sensitiveInput(task.errorCode(), task.errorMessage())) {
            return Mono.error(new ApiException(
                    HttpStatus.CONFLICT,
                    "generation-sensitive-retry-forbidden",
                    SENSITIVE_RETRY_MESSAGE));
        }
        return latestAttempt(task.id()).flatMap(attempt -> {
            var latest = attempt.orElse(null);
            if (taskSensitive(task, latest)) {
                return Mono.error(new ApiException(
                        HttpStatus.CONFLICT,
                        "generation-sensitive-retry-forbidden",
                        SENSITIVE_RETRY_MESSAGE));
            }
            if (latest != null
                    && (StringUtils.hasText(latest.errorCode())
                            || StringUtils.hasText(latest.errorMessage()))) {
                var classification = ProviderFailureClassifier.classify(
                        latest.errorCode(),
                        latest.errorMessage(),
                        null,
                        null,
                        ProviderFailureClassifier.Stage.RETRY);
                if (!ProviderFailureClassifier.canRetry(classification)) {
                    return Mono.error(new ApiException(
                            HttpStatus.CONFLICT,
                            "generation-task-not-retryable",
                            "该失败不支持重试，请调整参数或重新创建任务。"));
                }
            }
            return Mono.empty();
        });
    }

    private static boolean taskSensitive(GenerationTask task, GenerationTask.Attempt attempt) {
        return ProviderFailureClassifier.sensitiveInput(task.errorCode(), task.errorMessage())
                || (attempt != null
                        && ProviderFailureClassifier.sensitiveInput(
                                attempt.errorCode(), attempt.errorMessage()));
    }

    // 列表和详情统一补齐用户、模型与工作区展示名，查询失败不阻断任务读取。
    private Mono<List<GenerationTaskSummary>> summaries(List<GenerationTask> tasks) {
        if (tasks.isEmpty()) {
            return Mono.just(List.of());
        }
        return Mono.zip(ownerNames(tasks), modelNames(tasks), workspaceNames(tasks))
                .map(names -> tasks.stream()
                        .map(task -> summary(
                                task,
                                names.getT1().get(task.ownerId()),
                                names.getT2().get(new ModelKey(task.modelId(), task.mediaType())),
                                names.getT3().get(task.workspaceId())))
                        .toList());
    }

    // 工作区名称只来自权限目录，目录不可用时保留标识由前端回退。
    private Mono<Map<String, String>> workspaceNames(List<GenerationTask> tasks) {
        var workspaceIds = tasks.stream()
                .map(GenerationTask::workspaceId)
                .distinct()
                .toList();
        return permissions
                .catalog()
                .map(catalog -> catalog.workspaces().stream()
                        .filter(workspace -> workspaceIds.contains(workspace.id()))
                        .collect(Collectors.toMap(
                                PermissionDirectory.Workspace::id,
                                PermissionDirectory.Workspace::name)))
                .onErrorResume(error -> Mono.just(Map.of()));
    }

    // 用户显示名按归属标识去重查询，缺失时保留空值由前端回退标识。
    private Mono<Map<String, String>> ownerNames(List<GenerationTask> tasks) {
        var ownerIds = tasks.stream()
                .map(GenerationTask::ownerId)
                .distinct()
                .toList();
        return Flux.fromIterable(ownerIds)
                .flatMap(ownerId -> accounts
                        .getUser(ownerId)
                        .flatMap(user -> {
                            var spec = user.getSpec();
                            var displayName = spec == null ? null : spec.getDisplayName();
                            return StringUtils.hasText(displayName)
                                    ? Mono.just(Map.entry(ownerId, displayName))
                                    : Mono.empty();
                        })
                        .onErrorResume(error -> Mono.empty()))
                .collectMap(Map.Entry::getKey, Map.Entry::getValue);
    }

    // 模型展示名按模型和媒体类型去重解析，模型下线时保留模型标识。
    private Mono<Map<ModelKey, String>> modelNames(List<GenerationTask> tasks) {
        var catalog = catalogs.getIfAvailable();
        if (catalog == null) {
            return Mono.just(Map.of());
        }
        var keys = tasks.stream()
                .map(task -> new ModelKey(task.modelId(), task.mediaType()))
                .distinct()
                .toList();
        return Flux.fromIterable(keys)
                .flatMap(key -> catalog.resolve(key.modelId(), key.mediaType())
                        .flatMap(profile -> StringUtils.hasText(profile.displayName())
                                ? Mono.just(Map.entry(key, profile.displayName()))
                                : Mono.empty())
                        .onErrorResume(error -> Mono.empty()))
                .collectMap(Map.Entry::getKey, Map.Entry::getValue);
    }

    static GenerationTaskSummary summary(GenerationTask task) {
        return summary(task, null, null, null);
    }

    private static GenerationTaskSummary summary(
            GenerationTask task, String ownerName, String modelName, String workspaceName) {
        return new GenerationTaskSummary(
                task.id(),
                task.ownerId(),
                ownerName,
                task.workspaceId(),
                workspaceName,
                task.sessionId(),
                task.templateId(),
                task.mediaType().getCode(),
                task.operation().getCode(),
                task.modelId(),
                modelName,
                task.prompt(),
                task.status(),
                task.providerRequestSent(),
                task.resultAssetIds(),
                task.errorCode(),
                task.errorMessage(),
                task.createdAt(),
                task.startedAt(),
                task.finishedAt());
    }

    // 报价视图附带服务端计量单位，前端无需重复计算。
    private static GenerationTaskQuote quoteView(
            GenerationTaskStartRequest request, PreparedQuote prepared) {
        var quote = prepared.quote();
        return new GenerationTaskQuote(
                quote.pricingRuleId(),
                quote.pricingMode(),
                request.modelId(),
                prepared.mediaType().getCode(),
                prepared.operation().getCode(),
                CURRENCY_CREDITS,
                quote.credits(),
                quote.unit(),
                quote.units(),
                prepared.units(),
                quote.multiplier(),
                quote.peak());
    }

    private static GenerationTaskStatusView view(
            GenerationTask task,
            GenerationTaskSummary summary,
            List<GenerationTaskAttemptView> attempts,
            Optional<String> parentTaskPrompt,
            Optional<String> parentAssetName) {
        return new GenerationTaskStatusView(
                summary,
                task.sessionId(),
                task.runId(),
                task.parentTaskId(),
                task.parentAssetId(),
                parentTaskPrompt.orElse(null),
                parentAssetName.orElse(null),
                task.settings(),
                task.inputAssetIds(),
                attempts);
    }

    private static GenerationTaskAttemptView attemptView(GenerationTask.Attempt attempt) {
        return new GenerationTaskAttemptView(
                attempt.id(),
                attempt.attemptNo(),
                attempt.channelId(),
                attempt.modelId(),
                attempt.providerTaskId(),
                attempt.providerRequestId(),
                attempt.status(),
                attempt.errorCode(),
                attempt.errorMessage(),
                attempt.startedAt(),
                attempt.finishedAt());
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

    private static Map<String, Object> failedData(GenerationTask task) {
        var data = new LinkedHashMap<String, Object>();
        data.put("taskId", task.id());
        data.put("status", task.status().getCode());
        data.put("errorCode", task.errorCode());
        return data;
    }

    private Instant now() {
        return clock.instant();
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    private record CancelOutcome(String errorCode, String errorMessage) {

        static final CancelOutcome NONE = new CancelOutcome(null, null);
    }

    private record ReservedStart(UUID taskId, AiQuotaReservation reservation) {}

    private record ReservedRetry(
            Map<String, Object> settings, AiQuotaReservation reservation) {}

    private record ModelKey(UUID modelId, GenerationTask.MediaType mediaType) {}

    private record PreparedQuote(
            GenerationTask.MediaType mediaType,
            GenerationTask.Operation operation,
            Map<String, Object> settings,
            Map<String, BigDecimal> units,
            AiPricing.UnitPriceQuote quote,
            String provider) {}

    private static ApiException catalogMissing() {
        return new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "generation-model-catalog-not-configured",
                "生成模型目录尚未配置。");
    }

    private static ApiException modelMissing() {
        return new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "generation-model-not-configured",
                "所选生成模型尚未配置或不可用。");
    }

    private static ApiException providerMissing() {
        return new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "generation-provider-not-configured",
                "所选生成模型没有可用的供应商实现。");
    }

    private static ApiException providerStatusUnavailable() {
        return new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "generation-provider-status-unavailable",
                "暂时无法查询供应商任务状态。");
    }

    private static ApiException notCancellable() {
        return new ApiException(
                HttpStatus.CONFLICT, "generation-task-not-cancellable", "当前任务状态不能取消。");
    }

    private static ApiException taskNotFound() {
        return new ApiException(
                HttpStatus.NOT_FOUND, "generation-task-not-found", "生成任务不存在。");
    }

    private static ApiException noteNotAllowed() {
        return new ApiException(
                HttpStatus.CONFLICT,
                "generation-task-note-not-allowed",
                "只能为失败或已取消任务维护排查备注。");
    }

    private static ApiException noteTooLong() {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "generation-task-note-too-long",
                "排查备注不能超过 2000 个字符。");
    }

    private static ApiException errorCodeRequired() {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "generation-task-error-code-required",
                "当前任务没有错误码，无法同步为同类错误备注。");
    }
}
