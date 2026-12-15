package cn.tolim.pudans.contract.creation;

import java.time.Instant;
import java.util.UUID;

public record Activity(
        UUID id,
        String ownerId,
        String workspaceId,
        String title,
        String description,
        String categoryKey,
        String rules,
        UUID coverAssetId,
        UUID templateId,
        String status,
        String visibility,
        boolean official,
        Instant startsAt,
        Instant endsAt,
        Instant createdAt,
        Instant updatedAt,
        String prizes,
        String coverUrl) {

    public Activity(
            UUID id,
            String ownerId,
            String workspaceId,
            String title,
            String description,
            String categoryKey,
            String rules,
            UUID coverAssetId,
            UUID templateId,
            String status,
            String visibility,
            boolean official,
            Instant startsAt,
            Instant endsAt,
            Instant createdAt,
            Instant updatedAt) {
        this(
                id,
                ownerId,
                workspaceId,
                title,
                description,
                categoryKey,
                rules,
                coverAssetId,
                templateId,
                status,
                visibility,
                official,
                startsAt,
                endsAt,
                createdAt,
                updatedAt,
                null,
                null);
    }

    public Activity(
            UUID id,
            String ownerId,
            String workspaceId,
            String title,
            String description,
            String categoryKey,
            String rules,
            UUID coverAssetId,
            UUID templateId,
            String status,
            String visibility,
            boolean official,
            Instant startsAt,
            Instant endsAt,
            Instant createdAt,
            Instant updatedAt,
            String coverUrl) {
        this(
                id,
                ownerId,
                workspaceId,
                title,
                description,
                categoryKey,
                rules,
                coverAssetId,
                templateId,
                status,
                visibility,
                official,
                startsAt,
                endsAt,
                createdAt,
                updatedAt,
                null,
                coverUrl);
    }

    public Activity withCoverUrl(String coverUrl) {
        return new Activity(
                id,
                ownerId,
                workspaceId,
                title,
                description,
                categoryKey,
                rules,
                coverAssetId,
                templateId,
                status,
                visibility,
                official,
                startsAt,
                endsAt,
                createdAt,
                updatedAt,
                prizes,
                coverUrl);
    }
}
