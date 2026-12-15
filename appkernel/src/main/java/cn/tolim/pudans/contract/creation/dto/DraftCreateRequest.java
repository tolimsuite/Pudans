package cn.tolim.pudans.contract.creation.dto;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public record DraftCreateRequest(
        String title,
        String description,
        String mediaType,
        String operation,
        String toolMode,
        String prompt,
        Map<String, Object> settings,
        Map<String, Object> parameterSchema,
        UUID coverAssetId,
        String categoryKey,
        List<String> tags) {

    public DraftCreateRequest(
            String title,
            String description,
            String mediaType,
            String prompt,
            Map<String, Object> settings,
            Map<String, Object> parameterSchema,
            UUID coverAssetId,
            String categoryKey,
            List<String> tags) {
        this(
                title,
                description,
                mediaType,
                null,
                null,
                prompt,
                settings,
                parameterSchema,
                coverAssetId,
                categoryKey,
                tags);
    }
}
