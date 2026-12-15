package cn.tolim.pudans.core.creation.provider;

import cn.tolim.pudans.contract.creation.GenerationTask;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public record GenerationModelProfile(
        UUID modelId,
        String provider,
        String providerModel,
        UUID channelId,
        Set<GenerationTask.MediaType> mediaTypes,
        Set<GenerationTask.Operation> supportedModes,
        Map<String, Object> parameterSchema,
        String displayName,
        String adaptationStatus,
        Boolean enabled,
        String source,
        Instant verifiedAt,
        Integer maxConcurrency,
        Integer rateLimit,
        Integer timeoutMs) {

    public GenerationModelProfile {
        if (modelId == null) {
            throw new IllegalArgumentException("modelId must not be null");
        }
        if (provider == null || provider.isBlank()) {
            throw new IllegalArgumentException("provider must not be blank");
        }
        if (providerModel == null || providerModel.isBlank()) {
            throw new IllegalArgumentException("providerModel must not be blank");
        }
        mediaTypes = mediaTypes == null ? Set.of() : Set.copyOf(mediaTypes);
        supportedModes = supportedModes == null ? Set.of() : Set.copyOf(supportedModes);
        parameterSchema = parameterSchema == null ? Map.of() : Map.copyOf(parameterSchema);
        maxConcurrency = maxConcurrency == null || maxConcurrency <= 0 ? 1 : maxConcurrency;
        rateLimit = rateLimit == null || rateLimit < 0 ? null : rateLimit;
        timeoutMs = timeoutMs == null || timeoutMs <= 0 ? 30_000 : timeoutMs;
    }

    public GenerationModelProfile(
            UUID modelId,
            String provider,
            String providerModel,
            UUID channelId,
            Set<GenerationTask.MediaType> mediaTypes,
            Set<GenerationTask.Operation> supportedModes,
            Map<String, Object> parameterSchema,
            String displayName,
            String adaptationStatus,
            Boolean enabled,
            String source,
            Instant verifiedAt) {
        this(
                modelId,
                provider,
                providerModel,
                channelId,
                mediaTypes,
                supportedModes,
                parameterSchema,
                displayName,
                adaptationStatus,
                enabled,
                source,
                verifiedAt,
                1,
                null,
                30_000);
    }

    public GenerationModelProfile(
            UUID modelId,
            String provider,
            String providerModel,
            UUID channelId,
            Set<GenerationTask.MediaType> mediaTypes,
            Set<GenerationTask.Operation> supportedModes) {
        this(
                modelId,
                provider,
                providerModel,
                channelId,
                mediaTypes,
                supportedModes,
                Map.of(),
                null,
                null,
                null,
                null,
                null,
                1,
                null,
                30_000);
    }

    public GenerationModelProfile(
            UUID modelId,
            String provider,
            String providerModel,
            UUID channelId,
            Set<GenerationTask.MediaType> mediaTypes,
            Set<GenerationTask.Operation> supportedModes,
            Map<String, Object> parameterSchema) {
        this(
                modelId,
                provider,
                providerModel,
                channelId,
                mediaTypes,
                supportedModes,
                parameterSchema,
                null,
                null,
                null,
                null,
                null,
                1,
                null,
                30_000);
    }

    public Set<GenerationTask.Operation> operations() {
        return supportedModes;
    }
}
