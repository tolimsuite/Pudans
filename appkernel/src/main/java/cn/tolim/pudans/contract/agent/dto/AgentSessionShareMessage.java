package cn.tolim.pudans.contract.agent.dto;

import java.time.Instant;
import java.util.UUID;

public record AgentSessionShareMessage(UUID id, String role, String text, Instant createdAt) {}
