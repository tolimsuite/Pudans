package cn.tolim.pudans.core.creation.provider;

import cn.tolim.pudans.contract.ai.dto.AiImage;
import cn.tolim.pudans.contract.ai.dto.AiImageGenerationRequest;
import cn.tolim.pudans.contract.ai.dto.AiImageGenerationResult;
import cn.tolim.pudans.contract.ai.dto.AiImageInput;
import cn.tolim.pudans.contract.ai.dto.AiVideoContent;
import cn.tolim.pudans.contract.ai.dto.AiVideoGenerationRequest;
import cn.tolim.pudans.contract.ai.dto.AiVideoGenerationTask;
import cn.tolim.pudans.contract.ai.dto.AiVideoMedia;
import cn.tolim.pudans.contract.ai.dto.AiVideoTaskSubmitted;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.core.ai.AiSupport;
import cn.tolim.pudans.core.ai.gateway.AiChannelSecrets;
import cn.tolim.pudans.core.ai.provider.AiProviderHttp;
import cn.tolim.pudans.core.ai.provider.minimax.MiniMaxGateway;
import cn.tolim.pudans.core.ai.provider.minimax.MiniMaxProvider;
import cn.tolim.pudans.core.storage.StorageTransfer;
import cn.tolim.pudans.core.storage.driver.StorageSourceOptions;
import cn.tolim.pudans.infra.r2dbc.ai.AiChannelEntity;
import cn.tolim.pudans.infra.r2dbc.ai.AiChannelRepository;
import cn.tolim.pudans.infra.r2dbc.creation.AssetRepository;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Component
@Slf4j
@RequiredArgsConstructor
public class MiniMaxMediaGenerationGateway implements MediaGenerationGateway {

    private static final String PROVIDER = "minimax";

    private static final Duration RESULT_DOWNLOAD_TIMEOUT = Duration.ofMinutes(30);

    private static final Duration INPUT_SOURCE_TTL = Duration.ofMinutes(30);

    private static final int MAX_INPUT_BYTES = 100 * 1024 * 1024;

    private static final String KIND_IMAGE = "image";

    private static final String KIND_VIDEO = "video";

    private static final String KIND_AUDIO = "audio";

    private static final Set<String> IMAGE_INPUT_TYPES =
            Set.of("image/jpeg", "image/png", "image/webp");

    private static final Set<String> VIDEO_INPUT_TYPES =
            Set.of("video/mp4", "video/quicktime", "video/webm");

    private static final Set<String> AUDIO_INPUT_TYPES =
            Set.of("audio/mpeg", "audio/wav", "audio/mp4", "audio/aac", "audio/ogg");

    private static final Set<String> IMAGE_RATIOS = Set.of(
            "auto", "1:1", "16:9", "4:3", "3:2", "2:3", "3:4", "9:16", "21:9");

    private static final Set<String> VIDEO_RATIOS =
            Set.of("adaptive", "21:9", "16:9", "4:3", "1:1", "3:4", "9:16");

    private final MiniMaxGateway gateway;

    private final AiChannelRepository channels;

    private final AiChannelSecrets secrets;

    private final AssetRepository assets;

    private final StorageTransfer storageTransfer;

    private final AiProviderHttp http;

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public Mono<Submission> submit(Request request) {
        return Mono.defer(() -> {
            if (request == null) {
                return Mono.error(localFailure(
                        "generation-request-required", "生成请求不能为空。"));
            }
            if (request.mediaType() == GenerationTask.MediaType.IMAGE) {
                return submitImage(request);
            }
            if (request.mediaType() == GenerationTask.MediaType.VIDEO) {
                return submitVideo(request);
            }
            return Mono.error(localFailure(
                    "generation-media-type-unsupported", "当前媒体类型不受支持。"));
        });
    }

    @Override
    public Mono<State> find(Reference reference) {
        return Mono.defer(() -> {
            if (reference == null || reference.mediaType() != GenerationTask.MediaType.VIDEO) {
                return Mono.just(new State(
                        Phase.UNKNOWN,
                        reference == null ? null : reference.providerTaskId(),
                        reference == null ? null : reference.providerRequestId(),
                        "generation-provider-task-unknown",
                        "图片生成结果无法恢复查询。",
                        null));
            }
            return resolve(reference.channelId())
                    .flatMap(channel -> gateway.videoTask(
                            channel.channel(), channel.credentials(), reference.providerTaskId()))
                    .map(task -> videoState(reference, task));
        });
    }

    @Override
    public Mono<Void> cancel(Reference reference) {
        if (reference == null
                || reference.mediaType() != GenerationTask.MediaType.VIDEO
                || !StringUtils.hasText(reference.providerTaskId())) {
            return Mono.empty();
        }
        return resolve(reference.channelId())
                .flatMap(channel -> gateway.deleteVideoTask(
                        channel.channel(), channel.credentials(), reference.providerTaskId()))
                .then();
    }

    private Mono<Submission> submitImage(Request request) {
        return resolve(request.channelId()).flatMap(channel -> inputs(request)
                .flatMap(inputs -> {
                    var settings = settings(request);
                    var body = new AiImageGenerationRequest(
                            request.providerModel(),
                            request.prompt(),
                            null,
                            quantity(settings),
                            null,
                            imageRatio(settings.get("ratio")),
                            imageArea(settings.get("resolution")),
                            "png",
                            "url",
                            null,
                            null,
                            null,
                            inputs.stream().map(AiImageInput::new).toList());
                    var result = inputs.isEmpty()
                            ? gateway.imageGenerations(
                                    channel.channel(), channel.credentials(), body)
                            : gateway.imageEdits(
                                    channel.channel(), channel.credentials(), body);
                    return result.flatMap(image -> imageState(request, image));
                })
                .map(state -> new Submission(
                        state.providerTaskId(), state.providerRequestId(), channel.channel().getId(), state)));
    }

    private Mono<Submission> submitVideo(Request request) {
        return resolve(request.channelId()).flatMap(channel -> videoInputs(request)
                .flatMap(inputs -> {
                    var settings = settings(request);
                    var capability = videoCapability(request.providerModel());
                    var body = new AiVideoGenerationRequest(
                            request.providerModel(),
                            videoContent(request, inputs),
                            videoResolution(settings.get("resolution"), capability),
                            videoDuration(settings.get("duration"), capability),
                            videoRatio(
                                    settings.get("ratio"),
                                    request.operation(),
                                    capability),
                            Map.of(),
                            audio(settings),
                            null,
                            null);
                    return gateway
                            .videoGeneration(channel.channel(), channel.credentials(), body)
                            .flatMap(submitted -> videoSubmission(request, channel, submitted));
                }));
    }

    private Mono<Submission> videoSubmission(
            Request request, ResolvedChannel channel, AiVideoTaskSubmitted submitted) {
        var taskId = submitted == null ? null : submitted.taskId();
        if (!StringUtils.hasText(taskId)) {
            return Mono.error(providerFailure(
                    "generation-provider-submission-invalid",
                    "供应商没有返回视频任务标识。"));
        }
        var state = new State(Phase.PENDING, taskId, null, null, null, null);
        return Mono.just(new Submission(taskId, null, channel.channel().getId(), state));
    }

    private Mono<State> imageState(Request request, AiImageGenerationResult result) {
        var images = result == null ? List.<AiImage>of() : result.data();
        if (images.isEmpty()) {
            return Mono.error(providerFailure(
                    "generation-provider-result-missing", "供应商没有返回图片结果。"));
        }
        var requestId = StringUtils.hasText(result.requestId())
                ? result.requestId()
                : request.clientReference();
        var values = new ArrayList<Asset>();
        for (var index = 0; index < images.size(); index++) {
            var image = images.get(index);
            if (image == null) {
                continue;
            }
            var assetId = requestId + "-" + index;
            if (StringUtils.hasText(image.b64Json())) {
                byte[] bytes;
                try {
                    bytes = Base64.getDecoder().decode(image.b64Json());
                } catch (IllegalArgumentException error) {
                    return Mono.error(providerFailure(
                            "generation-provider-result-invalid",
                            "供应商返回的图片内容无法解码。"));
                }
                values.add(new Asset(
                        assetId,
                        "image-" + (index + 1) + ".png",
                        "image/png",
                        bytes.length,
                        buffer(bytes)));
            } else if (StringUtils.hasText(image.url())) {
                values.add(new Asset(
                        assetId,
                        "image-" + (index + 1) + "." + imageExtension(image.url(), result.outputFormat()),
                        imageContentType(image.url(), result.outputFormat()),
                        0,
                        http.getBinaryStream(URI.create(image.url()), RESULT_DOWNLOAD_TIMEOUT)));
            }
        }
        if (values.isEmpty()) {
            return Mono.error(providerFailure(
                    "generation-provider-result-invalid", "供应商返回的图片结果缺少地址或内容。"));
        }
        return Mono.just(new State(
                Phase.SUCCEEDED,
                requestId,
                requestId,
                null,
                null,
                new Result(values)));
    }

    private State videoState(Reference reference, AiVideoGenerationTask task) {
        if (task == null) {
            return new State(
                    Phase.UNKNOWN,
                    reference.providerTaskId(),
                    reference.providerRequestId(),
                    "generation-provider-task-unknown",
                    "供应商没有返回视频任务状态。",
                    null);
        }
        var taskId = StringUtils.hasText(task.id())
                ? task.id()
                : reference.providerTaskId();
        var status = task.status() == null ? "" : task.status().trim().toLowerCase(Locale.ROOT);
        return switch (status) {
            case "queued", "queueing", "pending", "submitted" -> new State(
                    Phase.PENDING, taskId, reference.providerRequestId(), null, null, null);
            case "processing", "running", "in_progress" -> new State(
                    Phase.RUNNING, taskId, reference.providerRequestId(), null, null, null);
            case "succeeded", "success", "completed", "complete" -> videoResult(taskId, task);
            case "failed", "fail", "error" -> new State(
                    Phase.FAILED,
                    taskId,
                    reference.providerRequestId(),
                    task.error() == null || !StringUtils.hasText(task.error().code())
                            ? "generation-provider-failed"
                            : task.error().code(),
                    task.error() == null || !StringUtils.hasText(task.error().message())
                            ? "供应商任务执行失败。"
                            : task.error().message(),
                    null);
            case "cancelled", "canceled", "deleted" -> new State(
                    Phase.CANCELLED, taskId, reference.providerRequestId(), null, null, null);
            default -> new State(
                    Phase.UNKNOWN,
                    taskId,
                    reference.providerRequestId(),
                    "generation-provider-task-unknown",
                    "无法确认供应商任务状态。",
                    null);
        };
    }

    private State videoResult(String taskId, AiVideoGenerationTask task) {
        var url = task.content() == null ? null : task.content().url();
        if (!StringUtils.hasText(url)) {
            return new State(
                    Phase.SUCCEEDED,
                    taskId,
                    null,
                    null,
                    null,
                    new Result(List.of()));
        }
        var asset = new Asset(
                taskId + "-video",
                "video.mp4",
                "video/mp4",
                0,
                http.getBinaryStream(URI.create(url), RESULT_DOWNLOAD_TIMEOUT));
        return new State(
                Phase.SUCCEEDED,
                taskId,
                null,
                null,
                null,
                new Result(List.of(asset)));
    }

    private Mono<List<String>> inputs(Request request) {
        var ids = inputAssetIds(request);
        if (ids.isEmpty()) {
            return Mono.just(List.of());
        }
        var identity = new RequestIdentity(request.ownerId(), request.workspaceId());
        return Flux.fromIterable(ids)
                .concatMap(assetId -> inputDataUrl(assetId, identity))
                .collectList();
    }

    private Mono<String> inputDataUrl(String assetId, RequestIdentity identity) {
        return findInputAsset(assetId, identity)
                .flatMap(asset -> storageTransfer
                        .readBytes(asset.storageFileId(), MAX_INPUT_BYTES)
                        .publishOn(Schedulers.boundedElastic())
                        .map(bytes -> imageDataUrl(asset.contentType(), bytes)));
    }

    private Mono<cn.tolim.pudans.contract.creation.Asset> findInputAsset(
            String assetId, RequestIdentity identity) {
        UUID id;
        try {
            id = UUID.fromString(assetId == null ? "" : assetId.trim());
        } catch (IllegalArgumentException error) {
            return Mono.error(localFailure(
                    "generation-input-asset-invalid", "输入资产标识无效。"));
        }
        return assets
                .findOwned(id, identity)
                .switchIfEmpty(Mono.error(localFailure(
                        "generation-input-asset-not-found", "输入资产不存在。")));
    }

    private Mono<ResolvedChannel> resolve(UUID channelId) {
        if (channelId == null) {
            return Mono.error(localFailure(
                    "generation-provider-channel-missing", "生成任务缺少供应商渠道。"));
        }
        return channels
                .findById(channelId)
                .switchIfEmpty(Mono.error(localFailure(
                        "generation-provider-channel-not-found", "生成渠道不存在。")))
                .flatMap(channel -> {
                    if (!PROVIDER.equals(channel.getProvider())
                            || !AiSupport.ACTIVE.equals(channel.getStatus())) {
                        return Mono.error(localFailure(
                                "generation-provider-channel-unavailable", "生成渠道不可用。"));
                    }
                    return secrets
                            .resolve(channel)
                            .map(credentials -> new ResolvedChannel(channel, credentials));
                });
    }

    // 视频素材按操作固定角色与数量，图片内联、音视频使用短期直链。
    private Mono<List<InputAsset>> videoInputs(Request request) {
        var ids = inputAssetIds(request);
        return switch (request.operation()) {
            case TEXT -> ids.isEmpty()
                    ? Mono.just(List.of())
                    : Mono.error(localFailure(
                            "generation-text-input-unsupported", "纯文本生成不能携带输入素材。"));
            case FRAME -> {
                if (ids.size() < 1 || ids.size() > 2) {
                    yield Mono.error(localFailure(
                            "generation-frame-inputs-invalid", "首尾帧生成需要提供一到两张输入图片。"));
                }
                yield inputAssets(request, ids, Set.of(KIND_IMAGE), "首尾帧生成只支持图片输入。");
            }
            case REFERENCE -> {
                if (ids.isEmpty()) {
                    yield Mono.error(localFailure(
                            "generation-reference-count-invalid",
                            "参考素材数量必须在 1 到 "
                                    + MiniMaxProvider.MAX_VIDEO_REFERENCE_IMAGES
                                    + " 之间。"));
                }
                yield inputAssets(
                                request,
                                ids,
                                Set.of(KIND_IMAGE, KIND_VIDEO, KIND_AUDIO),
                                "参考素材仅支持图片、视频或音频。")
                        .flatMap(MiniMaxMediaGenerationGateway::validateReferenceInputs);
            }
            case EDIT -> {
                if (ids.isEmpty()) {
                    yield Mono.error(localFailure(
                            "generation-reference-count-invalid",
                            "视频编辑需要且仅需要一段输入视频，可附加图片或音频。"));
                }
                yield inputAssets(
                                request,
                                ids,
                                Set.of(KIND_IMAGE, KIND_VIDEO, KIND_AUDIO),
                                "视频编辑仅支持图片、视频或音频输入。")
                        .flatMap(MiniMaxMediaGenerationGateway::validateEditInputs);
            }
            case CONTINUE -> {
                if (ids.size() != 1) {
                    yield Mono.error(localFailure(
                            "generation-reference-count-invalid",
                            "视频续写需要且仅需要一段输入视频。"));
                }
                yield inputAssets(request, ids, Set.of(KIND_VIDEO), "视频续写只支持视频输入。");
            }
            case MOTION -> {
                if (ids.size() != 2) {
                    yield Mono.error(localFailure(
                            "generation-reference-count-invalid",
                            "运动生成需要一张输入图片和一段输入视频。"));
                }
                yield inputAssets(
                                request,
                                ids,
                                Set.of(KIND_IMAGE, KIND_VIDEO),
                                "运动生成仅支持图片与视频输入。")
                        .flatMap(MiniMaxMediaGenerationGateway::validateMotionInputs);
            }
            default -> Mono.error(localFailure(
                    "generation-operation-unsupported",
                    "当前模型尚未适配该生成模式：" + request.operation().getCode() + "。"));
        };
    }

    private Mono<List<InputAsset>> inputAssets(
            Request request,
            List<String> ids,
            Set<String> allowedKinds,
            String invalidMessage) {
        var identity = new RequestIdentity(request.ownerId(), request.workspaceId());
        return Flux.range(0, ids.size())
                .concatMap(index -> inputAsset(
                        ids.get(index), request.taskId(), identity, allowedKinds, invalidMessage, index))
                .collectList();
    }

    private Mono<InputAsset> inputAsset(
            String assetId,
            UUID taskId,
            RequestIdentity identity,
            Set<String> allowedKinds,
            String invalidMessage,
            int index) {
        return findInputAsset(assetId, identity)
                .flatMap(asset -> mediaInput(asset, taskId, allowedKinds, invalidMessage, index));
    }

    private Mono<InputAsset> mediaInput(
            cn.tolim.pudans.contract.creation.Asset asset,
            UUID taskId,
            Set<String> allowedKinds,
            String invalidMessage,
            int index) {
        var kind = normalized(asset.kind());
        if (!allowedKinds.contains(kind)) {
            return Mono.error(localFailure("generation-input-asset-invalid", invalidMessage));
        }
        var contentType = normalized(asset.contentType());
        var name = StringUtils.hasText(asset.name())
                ? asset.name()
                : "input-" + (index + 1);
        return switch (kind) {
            case KIND_IMAGE -> imageInput(asset, contentType);
            case KIND_VIDEO -> sourceInput(
                    asset, taskId, kind, contentType, VIDEO_INPUT_TYPES, name);
            case KIND_AUDIO -> sourceInput(
                    asset, taskId, kind, contentType, AUDIO_INPUT_TYPES, name);
            default -> Mono.error(localFailure(
                    "generation-input-asset-invalid", invalidMessage));
        };
    }

    private Mono<InputAsset> imageInput(
            cn.tolim.pudans.contract.creation.Asset asset, String contentType) {
        if (!IMAGE_INPUT_TYPES.contains(contentType)) {
            return Mono.error(localFailure(
                    "generation-input-asset-invalid", "输入图片格式不受支持。"));
        }
        if (!StringUtils.hasText(asset.storageFileId())) {
            return Mono.error(localFailure(
                    "generation-input-asset-invalid", "输入图片缺少存储文件。"));
        }
        return storageTransfer
                .readBytes(asset.storageFileId(), MAX_INPUT_BYTES)
                .publishOn(Schedulers.boundedElastic())
                .map(bytes -> new InputAsset(KIND_IMAGE, imageDataUrl(contentType, bytes)));
    }

    // 视频与音频必须使用供应商可访问的短期直链，缺失时明确失败。
    private Mono<InputAsset> sourceInput(
            cn.tolim.pudans.contract.creation.Asset asset,
            UUID taskId,
            String kind,
            String contentType,
            Set<String> allowedTypes,
            String name) {
        if (!allowedTypes.contains(contentType)) {
            return Mono.error(localFailure(
                    "generation-input-asset-invalid",
                    KIND_VIDEO.equals(kind) ? "输入视频格式不受支持。" : "输入音频格式不受支持。"));
        }
        if (!StringUtils.hasText(asset.storageFileId())) {
            log.warn(
                    "生成任务输入素材地址不可用：task={} asset={} storageFileId={} presigned=false reason=storage-file-id-missing",
                    taskId,
                    asset.id(),
                    asset.storageFileId());
            return Mono.error(localFailure(
                    INPUT_ASSET_URL_UNAVAILABLE_CODE, INPUT_ASSET_URL_UNAVAILABLE_MESSAGE));
        }
        return storageTransfer
                .providerSourceUrl(
                        asset.storageFileId(),
                        new StorageSourceOptions(true, name, INPUT_SOURCE_TTL))
                .filter(source -> source != null && source.url() != null)
                .map(source -> source.url().toString())
                .filter(url -> StringUtils.hasText(url) && !url.startsWith("data:"))
                .doOnError(error -> log.warn(
                        "生成任务输入素材地址生成失败：task={} asset={} storageFileId={} presigned=false reason={}",
                        taskId,
                        asset.id(),
                        asset.storageFileId(),
                        error.getClass().getSimpleName()))
                .switchIfEmpty(Mono.defer(() -> {
                    log.warn(
                            "生成任务输入素材地址不可用：task={} asset={} storageFileId={} presigned=false reason=source-url-empty",
                            taskId,
                            asset.id(),
                            asset.storageFileId());
                    return Mono.error(localFailure(
                            INPUT_ASSET_URL_UNAVAILABLE_CODE, INPUT_ASSET_URL_UNAVAILABLE_MESSAGE));
                }))
                .map(url -> new InputAsset(kind, url));
    }

    private static Mono<List<InputAsset>> validateReferenceInputs(List<InputAsset> inputs) {
        var images = countKind(inputs, KIND_IMAGE);
        var videos = countKind(inputs, KIND_VIDEO);
        var audios = countKind(inputs, KIND_AUDIO);
        if (images > MiniMaxProvider.MAX_VIDEO_REFERENCE_IMAGES) {
            return Mono.error(localFailure(
                    "generation-reference-count-invalid",
                    "参考图片数量不能超过 "
                            + MiniMaxProvider.MAX_VIDEO_REFERENCE_IMAGES
                            + " 张。"));
        }
        if (videos > MiniMaxProvider.MAX_VIDEO_REFERENCE_VIDEOS) {
            return Mono.error(localFailure(
                    "generation-reference-count-invalid",
                    "参考视频数量不能超过 "
                            + MiniMaxProvider.MAX_VIDEO_REFERENCE_VIDEOS
                            + " 段。"));
        }
        if (audios > MiniMaxProvider.MAX_VIDEO_REFERENCE_AUDIOS) {
            return Mono.error(localFailure(
                    "generation-reference-count-invalid",
                    "参考音频数量不能超过 "
                            + MiniMaxProvider.MAX_VIDEO_REFERENCE_AUDIOS
                            + " 段。"));
        }
        return Mono.just(inputs);
    }

    private static Mono<List<InputAsset>> validateEditInputs(List<InputAsset> inputs) {
        if (countKind(inputs, KIND_VIDEO) != 1) {
            return Mono.error(localFailure(
                    "generation-reference-count-invalid",
                    "视频编辑需要且仅需要一段输入视频，可附加图片或音频。"));
        }
        return validateReferenceInputs(inputs);
    }

    private static Mono<List<InputAsset>> validateMotionInputs(List<InputAsset> inputs) {
        if (countKind(inputs, KIND_IMAGE) != 1 || countKind(inputs, KIND_VIDEO) != 1) {
            return Mono.error(localFailure(
                    "generation-reference-count-invalid",
                    "运动生成需要一张输入图片和一段输入视频。"));
        }
        return Mono.just(inputs);
    }

    private static int countKind(List<InputAsset> inputs, String kind) {
        var count = 0;
        for (var input : inputs) {
            if (kind.equals(input.kind())) {
                count++;
            }
        }
        return count;
    }

    private static List<AiVideoContent> videoContent(Request request, List<InputAsset> inputs) {
        var values = new ArrayList<AiVideoContent>();
        values.add(new AiVideoContent("text", request.prompt(), null, null, null, null));
        if (request.operation() == GenerationTask.Operation.FRAME) {
            for (var index = 0; index < inputs.size(); index++) {
                values.add(new AiVideoContent(
                        "image_url",
                        null,
                        new AiVideoMedia(inputs.get(index).url()),
                        null,
                        null,
                        index == 0 ? "first_frame" : "last_frame"));
            }
            return List.copyOf(values);
        }
        for (var input : inputs) {
            var media = new AiVideoMedia(input.url());
            values.add(switch (input.kind()) {
                case KIND_IMAGE -> new AiVideoContent(
                        "image_url", null, media, null, null, "reference_image");
                case KIND_VIDEO -> new AiVideoContent(
                        "video_url", null, null, media, null, "reference_video");
                case KIND_AUDIO -> new AiVideoContent(
                        "audio_url", null, null, null, media, "reference_audio");
                default -> throw localFailure(
                        "generation-input-asset-invalid", "输入资产类型不受支持。");
            });
        }
        return List.copyOf(values);
    }

    private static List<String> inputAssetIds(Request request) {
        if (request.inputAssetIds() == null) {
            return List.of();
        }
        return new ArrayList<>(new LinkedHashSet<>(request.inputAssetIds()));
    }

    private static String normalized(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static int quantity(Map<String, Object> settings) {
        var value = settings == null ? null : settings.get("quantity");
        if (value == null) {
            return 1;
        }
        if (!(value instanceof Number number) || !isIntegral(number)) {
            throw localFailure("generation-quantity-invalid", "生成数量必须是整数。");
        }
        var quantity = number.intValue();
        if (quantity < 1 || quantity > MiniMaxProvider.MAX_IMAGE_OUTPUT_QUANTITY) {
            throw localFailure(
                    "generation-quantity-invalid",
                    "生成数量必须在 1 到 "
                            + MiniMaxProvider.MAX_IMAGE_OUTPUT_QUANTITY
                            + " 之间。");
        }
        return quantity;
    }

    private static boolean audio(Map<String, Object> settings) {
        var value = settings.get("audio");
        if (value == null) {
            return true;
        }
        if (value instanceof Boolean enabled) {
            return enabled;
        }
        throw localFailure("generation-audio-invalid", "音频开关必须是布尔值。");
    }

    private static boolean isIntegral(Number number) {
        return new BigDecimal(number.toString()).stripTrailingZeros().scale() <= 0;
    }

    private static Map<String, Object> settings(Request request) {
        return request.settings() == null ? Map.of() : request.settings();
    }

    private static String imageArea(Object value) {
        var resolution = text(value);
        if (resolution == null) {
            return "4K";
        }
        var normalized = resolution.toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "1K", "2K", "4K" -> normalized;
            default -> throw localFailure(
                    "generation-resolution-unsupported", "当前模型不支持所选图片输出档位。");
        };
    }

    private static String imageRatio(Object value) {
        var ratio = text(value);
        if (ratio == null || "自动".equals(ratio) || "auto".equalsIgnoreCase(ratio)) {
            return "auto";
        }
        if (IMAGE_RATIOS.contains(ratio)) {
            return ratio;
        }
        return switch (ratio) {
            case "5:4" -> "4:3";
            case "4:5" -> "3:4";
            default -> null;
        };
    }

    private static String videoResolution(
            Object value, MiniMaxProvider.VideoCapability capability) {
        var resolution = text(value);
        if (resolution == null) {
            return capability.defaultResolution();
        }
        var normalized = resolution.toUpperCase(Locale.ROOT);
        if (capability.resolutions().contains(normalized)) {
            return normalized;
        }
        throw localFailure(
                "generation-resolution-unsupported", "当前模型不支持所选视频分辨率。");
    }

    private static int videoDuration(
            Object value, MiniMaxProvider.VideoCapability capability) {
        if (value == null) {
            return capability.defaultDuration();
        }
        if (!(value instanceof Number number) || !isIntegral(number)) {
            throw localFailure("generation-duration-invalid", "视频时长必须是整数。");
        }
        var duration = number.intValue();
        if (duration < capability.minDuration() || duration > capability.maxDuration()) {
            throw localFailure(
                    "generation-duration-invalid",
                    "视频时长必须在 "
                            + capability.minDuration()
                            + " 到 "
                            + capability.maxDuration()
                            + " 秒之间。");
        }
        return duration;
    }

    private static String videoRatio(
            Object value,
            GenerationTask.Operation operation,
            MiniMaxProvider.VideoCapability capability) {
        if (operation == GenerationTask.Operation.FRAME) {
            return "adaptive";
        }
        var ratio = text(value);
        var auto = ratio == null
                || "自动".equals(ratio)
                || "auto".equalsIgnoreCase(ratio)
                || "adaptive".equalsIgnoreCase(ratio);
        if (operation == GenerationTask.Operation.TEXT) {
            return auto ? "16:9" : concreteVideoRatio(ratio);
        }
        if (auto) {
            return capability.supportsAdaptiveRatio() ? "adaptive" : "16:9";
        }
        return concreteVideoRatio(ratio);
    }

    private static String concreteVideoRatio(String ratio) {
        if (VIDEO_RATIOS.contains(ratio)) {
            return ratio;
        }
        return switch (ratio) {
            case "3:2" -> "4:3";
            case "2:3" -> "3:4";
            default -> "16:9";
        };
    }

    private static MiniMaxProvider.VideoCapability videoCapability(String model) {
        var capability = MiniMaxProvider.videoCapability(model);
        if (capability == null) {
            throw localFailure(
                    "generation-model-unsupported", "当前模型不支持视频生成。");
        }
        return capability;
    }

    private static String dataUrl(String contentType, byte[] bytes) {
        var type = StringUtils.hasText(contentType) ? contentType : "image/png";
        return "data:" + type + ";base64," + Base64.getEncoder().encodeToString(bytes);
    }

    private static String imageDataUrl(String contentType, byte[] bytes) {
        var normalized = InputImageNormalizer.normalize(contentType, bytes);
        return dataUrl(normalized.contentType(), normalized.bytes());
    }

    private static String imageContentType(String url, String outputFormat) {
        var format = StringUtils.hasText(outputFormat)
                ? outputFormat.trim().toLowerCase(Locale.ROOT)
                : imageExtension(url, null);
        return switch (format) {
            case "jpg", "jpeg" -> "image/jpeg";
            case "webp" -> "image/webp";
            default -> "image/png";
        };
    }

    private static String imageExtension(String url, String outputFormat) {
        if (StringUtils.hasText(outputFormat)) {
            var value = outputFormat.trim().toLowerCase(Locale.ROOT);
            return "jpg".equals(value) ? "jpeg" : value;
        }
        var path = URI.create(url).getPath();
        var dot = path == null ? -1 : path.lastIndexOf('.');
        return dot < 0 ? "png" : path.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String text(Object value) {
        return value == null || !StringUtils.hasText(value.toString())
                ? null
                : value.toString().trim();
    }

    private static Flux<DataBuffer> buffer(byte[] bytes) {
        return Flux.just(DefaultDataBufferFactory.sharedInstance.wrap(bytes));
    }

    private static Failure localFailure(String code, String message) {
        return new Failure(code, message, false);
    }

    private static Failure providerFailure(String code, String message) {
        return new Failure(code, message, true);
    }

    // 图片使用 data URL，视频与音频保存供应商可访问的短期直链。
    private record InputAsset(String kind, String url) {}

    private record ResolvedChannel(AiChannelEntity channel, Map<String, String> credentials) {}
}
