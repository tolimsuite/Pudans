package cn.tolim.pudans.core.creation.provider;

import cn.tolim.pudans.contract.ai.AiChannelModel;
import cn.tolim.pudans.contract.ai.AiModel;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.core.ai.AiSupport;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.ai.AiChannelEntity;
import cn.tolim.pudans.infra.r2dbc.ai.AiChannelModelRepository;
import cn.tolim.pudans.infra.r2dbc.ai.AiChannelRepository;
import cn.tolim.pudans.infra.r2dbc.ai.AiModelRepository;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Component
@RequiredArgsConstructor
public class AiGenerationModelCatalog implements GenerationModelCatalog {

    private static final int MAX_PROMPT_LENGTH = 20_000;

    private final AiModelRepository models;

    private final AiChannelModelRepository channelModels;

    private final AiChannelRepository channels;

    @Override
    public Mono<GenerationModelProfile> resolve(UUID modelId) {
        return resolveModel(modelId, null, null);
    }

    @Override
    public Mono<GenerationModelProfile> resolve(
            UUID modelId, GenerationTask.MediaType mediaType) {
        if (mediaType == null) {
            return Mono.empty();
        }
        return resolveModel(modelId, mediaType, Set.of(mediaType));
    }

    private Mono<GenerationModelProfile> resolveModel(
            UUID modelId,
            GenerationTask.MediaType requestedMediaType,
            Set<GenerationTask.MediaType> profileMediaTypes) {
        if (modelId == null) {
            return Mono.empty();
        }
        return models.findById(modelId)
                .filter(model -> AiSupport.ACTIVE.equals(model.status()))
                .filter(model -> AiSupport.catalogMetadata(model.capabilities()).status() == null)
                .flatMap(model -> {
                    var mediaTypes = mediaTypes(model);
                    if (mediaTypes.isEmpty()) {
                        return Mono.empty();
                    }
                    if (requestedMediaType != null && !mediaTypes.contains(requestedMediaType)) {
                        return Mono.error(new ApiException(
                                HttpStatus.BAD_REQUEST,
                                "generation-model-media-type-unsupported",
                                "当前模型不支持该媒体类型。"));
                    }
                    var resolvedMediaTypes = profileMediaTypes == null ? mediaTypes : profileMediaTypes;
                    return channelModels
                            .findEnabledRoute(modelId)
                            .flatMap(route -> channels
                                    .findById(route.channelId())
                                    .filter(channel -> AiSupport.ACTIVE.equals(channel.getStatus()))
                                    .map(channel -> profile(
                                            model,
                                            route,
                                            channel,
                                            resolvedMediaTypes)));
                });
    }

    @Override
    public Mono<Map<String, Object>> parameterSchema(UUID modelId) {
        if (modelId == null) {
            return Mono.empty();
        }
        return models.findById(modelId).map(AiGenerationModelCatalog::declaredSchema);
    }

    @Override
    public Mono<Void> validate(
            GenerationModelProfile profile,
            GenerationTask.MediaType mediaType,
            GenerationTask.Operation operation,
            String prompt,
            Map<String, Object> settings,
            List<String> inputAssetIds) {
        return Mono.defer(() -> {
            if (profile == null || !profile.mediaTypes().contains(mediaType)) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "generation-model-media-type-unsupported",
                        "当前模型不支持该媒体类型。");
            }
            if (prompt != null && prompt.length() > MAX_PROMPT_LENGTH) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "generation-prompt-too-long",
                        "生成提示词长度不能超过 " + MAX_PROMPT_LENGTH + "。");
            }
            var schema = GenerationParameterSchema.of(profile.parameterSchema(), mediaType);
            schema.validate(operation, schema.normalize(settings), inputAssetIds);
            return Mono.empty();
        });
    }

    @Override
    public Map<String, Object> normalize(
            GenerationModelProfile profile,
            GenerationTask.MediaType mediaType,
            Map<String, Object> settings) {
        if (profile == null) {
            return settings;
        }
        return GenerationParameterSchema.of(profile.parameterSchema(), mediaType)
                .normalize(settings);
    }

    private static GenerationModelProfile profile(
            AiModel model,
            AiChannelModel route,
            AiChannelEntity channel,
            Set<GenerationTask.MediaType> mediaTypes) {
        var schema = declaredSchema(model);
        var modes = new LinkedHashSet<GenerationTask.Operation>();
        mediaTypes.forEach(mediaType -> modes.addAll(
                GenerationParameterSchema.of(schema, mediaType).supportedModes()));
        var metadata = AiSupport.catalogMetadata(model.capabilities());
        return new GenerationModelProfile(
                model.id(),
                channel.getProvider(),
                route.upstreamModelKey(),
                channel.getId(),
                mediaTypes,
                modes,
                schema,
                model.displayName(),
                metadata.adaptationStatus(),
                metadata.enabled(),
                metadata.source(),
                metadata.verifiedAt(),
                channel.getMaxConcurrency(),
                channel.getRateLimit(),
                channel.getTimeoutMs());
    }

    private static Map<String, Object> declaredSchema(AiModel model) {
        return model.parameterSchema() == null ? Map.of() : Map.copyOf(model.parameterSchema());
    }

    private static Set<GenerationTask.MediaType> mediaTypes(AiModel model) {
        var types = new LinkedHashSet<GenerationTask.MediaType>();
        var capabilities = model.capabilities() == null ? Map.<String, Object>of() : model.capabilities();
        if (capabilities.containsKey("image")) {
            types.add(GenerationTask.MediaType.IMAGE);
        }
        if (capabilities.containsKey("video")) {
            types.add(GenerationTask.MediaType.VIDEO);
        }
        if (capabilities.containsKey("audio")) {
            types.add(GenerationTask.MediaType.AUDIO);
        }
        return Set.copyOf(types);
    }

}
