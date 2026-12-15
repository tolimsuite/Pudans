package cn.tolim.pudans.contract.creation.dto;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public record TemplateOwnerUpdateRequest(
        String title,
        String description,
        List<String> tags,
        String categoryKey,
        UUID coverAssetId,
        String prompt,
        Map<String, Object> settings,
        String operation,
        String toolMode) {

    public TemplateOwnerUpdateRequest(
            String title,
            String description,
            List<String> tags,
            String categoryKey,
            UUID coverAssetId,
            String prompt,
            Map<String, Object> settings) {
        this(title, description, tags, categoryKey, coverAssetId, prompt, settings, null, null);
    }
}
