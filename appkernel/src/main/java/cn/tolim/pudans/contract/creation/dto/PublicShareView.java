package cn.tolim.pudans.contract.creation.dto;

import cn.tolim.pudans.contract.agent.dto.AgentSessionShareMessage;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public record PublicShareView(
        String resourceType,
        String kind,
        String title,
        String prompt,
        String modelName,
        Map<String, Object> parameters,
        Instant createdAt,
        Instant expiresAt,
        String authorName,
        PublicShareMedia media,
        List<AgentSessionShareMessage> messages) {}
