package cn.tolim.pudans.contract.creation.dto;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public record TemplateUpdateRequest(
        String title,
        String description,
        List<String> tags,
        String categoryKey,
        UUID coverAssetId,
        String prompt,
        Map<String, Object> settings,
        Map<String, Object> parameterSchema,
        String operation,
        String toolMode) {

    public TemplateUpdateRequest(
            String title,
            String description,
            List<String> tags,
            String categoryKey,
            UUID coverAssetId,
            String prompt,
            Map<String, Object> settings,
            Map<String, Object> parameterSchema) {
        this(
                title,
                description,
                tags,
                categoryKey,
                coverAssetId,
                prompt,
                settings,
                parameterSchema,
                null,
                null);
    }
}
