package cn.tolim.pudans.contract.creation.dto;

public record PromptRiskCheckRequest(
        String prompt,
        String mediaType,
        String operation,
        String modelId,
        String provider) {}
