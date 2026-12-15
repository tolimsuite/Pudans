package cn.tolim.pudans.contract.agent.dto;

import java.time.Instant;
import java.util.UUID;

public record AgentSessionShare(UUID id, String path, Instant expiresAt) {}
