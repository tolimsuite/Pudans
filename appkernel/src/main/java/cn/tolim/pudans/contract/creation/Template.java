package cn.tolim.pudans.contract.creation;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.util.StringUtils;

public record Template(
        UUID id,
        String ownerId,
        String workspaceId,
        String name,
        String title,
        String description,
        String mediaType,
        String operation,
        String toolMode,
        String categoryKey,
        String prompt,
        Map<String, Object> settings,
        Map<String, Object> parameterSchema,
        UUID coverAssetId,
        List<String> tags,
        Map<String, Object> metadata,
        String status,
        String visibility,
        Instant publishedAt,
        Instant createdAt,
        Instant updatedAt,
        long usageCount) {

    private static final Set<String> VIDEO_TOOL_MODES =
            Set.of("text", "reference", "frame", "edit", "motion", "continue");

    public Template {
        mediaType = normalize(mediaType, "image");
        operation = normalize(operation, "audio".equals(mediaType) ? "speech" : "text");
        toolMode = normalizeToolMode(toolMode, mediaType, operation);
    }

    public Template(
            UUID id,
            String ownerId,
            String workspaceId,
            String name,
            String title,
            String description,
            String mediaType,
            String categoryKey,
            String prompt,
            Map<String, Object> settings,
            Map<String, Object> parameterSchema,
            UUID coverAssetId,
            List<String> tags,
            Map<String, Object> metadata,
            String status,
            String visibility,
            Instant publishedAt,
            Instant createdAt,
            Instant updatedAt) {
        this(
                id,
                ownerId,
                workspaceId,
                name,
                title,
                description,
                mediaType,
                null,
                null,
                categoryKey,
                prompt,
                settings,
                parameterSchema,
                coverAssetId,
                tags,
                metadata,
                status,
                visibility,
                publishedAt,
                createdAt,
                updatedAt,
                0L);
    }

    public Template(
            UUID id,
            String ownerId,
            String workspaceId,
            String name,
            String title,
            String description,
            String mediaType,
            String operation,
            String toolMode,
            String categoryKey,
            String prompt,
            Map<String, Object> settings,
            Map<String, Object> parameterSchema,
            UUID coverAssetId,
            List<String> tags,
            Map<String, Object> metadata,
            String status,
            String visibility,
            Instant publishedAt,
            Instant createdAt,
            Instant updatedAt) {
        this(
                id,
                ownerId,
                workspaceId,
                name,
                title,
                description,
                mediaType,
                operation,
                toolMode,
                categoryKey,
                prompt,
                settings,
                parameterSchema,
                coverAssetId,
                tags,
                metadata,
                status,
                visibility,
                publishedAt,
                createdAt,
                updatedAt,
                0L);
    }

    private static String normalize(String value, String fallback) {
        return StringUtils.hasText(value) ? value.trim().toLowerCase(Locale.ROOT) : fallback;
    }

    private static String normalizeToolMode(String toolMode, String mediaType, String operation) {
        if (StringUtils.hasText(toolMode) && !"default".equalsIgnoreCase(toolMode.trim())) {
            return toolMode.trim().toLowerCase(Locale.ROOT);
        }
        if ("video".equals(mediaType)) {
            return VIDEO_TOOL_MODES.contains(operation) ? operation : "text";
        }
        return "default";
    }
}
