package cn.tolim.pudans.contract.creation.dto;

import cn.tolim.pudans.contract.creation.GenerationTask;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record GenerationTaskSummary(
        UUID id,
        String ownerId,
        String ownerName,
        String workspaceId,
        String workspaceName,
        UUID sessionId,
        UUID templateId,
        String mediaType,
        String operation,
        UUID modelId,
        String modelName,
        String prompt,
        GenerationTask.Status status,
        boolean providerRequestSent,
        List<String> resultAssetIds,
        String errorCode,
        String errorMessage,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt) {

    public GenerationTaskSummary(
            UUID id,
            String ownerId,
            String ownerName,
            String workspaceId,
            String workspaceName,
            UUID sessionId,
            String mediaType,
            String operation,
            UUID modelId,
            String modelName,
            String prompt,
            GenerationTask.Status status,
            boolean providerRequestSent,
            List<String> resultAssetIds,
            String errorCode,
            String errorMessage,
            Instant createdAt,
            Instant startedAt,
            Instant finishedAt) {
        this(
                id,
                ownerId,
                ownerName,
                workspaceId,
                workspaceName,
                sessionId,
                null,
                mediaType,
                operation,
                modelId,
                modelName,
                prompt,
                status,
                providerRequestSent,
                resultAssetIds,
                errorCode,
                errorMessage,
                createdAt,
                startedAt,
                finishedAt);
    }
}
