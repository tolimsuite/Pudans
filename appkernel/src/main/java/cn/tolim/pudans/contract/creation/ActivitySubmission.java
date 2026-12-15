package cn.tolim.pudans.contract.creation;

import java.time.Instant;
import java.util.UUID;

public record ActivitySubmission(
        UUID id,
        UUID activityId,
        UUID workId,
        String workTitle,
        String workStatus,
        UUID workCoverAssetId,
        String ownerId,
        String ownerDisplayName,
        String workspaceId,
        String status,
        String reviewNote,
        Instant submittedAt,
        Instant reviewedAt,
        Instant createdAt,
        Instant updatedAt) {

    public ActivitySubmission(
            UUID id,
            UUID activityId,
            UUID workId,
            String ownerId,
            String workspaceId,
            String status,
            String reviewNote,
            Instant submittedAt,
            Instant reviewedAt,
            Instant createdAt,
            Instant updatedAt) {
        this(
                id,
                activityId,
                workId,
                null,
                null,
                null,
                ownerId,
                null,
                workspaceId,
                status,
                reviewNote,
                submittedAt,
                reviewedAt,
                createdAt,
                updatedAt);
    }

    public ActivitySubmission withWorkDetails(
            String workTitle,
            String workStatus,
            UUID workCoverAssetId,
            String ownerDisplayName) {
        return new ActivitySubmission(
                id,
                activityId,
                workId,
                workTitle,
                workStatus,
                workCoverAssetId,
                ownerId,
                ownerDisplayName,
                workspaceId,
                status,
                reviewNote,
                submittedAt,
                reviewedAt,
                createdAt,
                updatedAt);
    }
}
