package cn.tolim.pudans.core.agent.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.agent.AgentApproval;
import cn.tolim.pudans.contract.agent.AgentRun;
import cn.tolim.pudans.contract.agent.AgentSession;
import cn.tolim.pudans.contract.agent.dto.AgentSessionBatchDeleteItem;
import cn.tolim.pudans.contract.agent.dto.AgentSessionBatchDeleteResult;
import cn.tolim.pudans.core.audit.AuditLog;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@ExtendWith(MockitoExtension.class)
class AgentRuntimeAuditTest {

    @Mock
    AuditLog auditLog;

    @Mock
    ServerRequest request;

    @Mock
    ServerWebExchange exchange;

    private AgentRuntimeAudit audits;

    @BeforeEach
    void setUp() {
        audits = new AgentRuntimeAudit(auditLog);
        when(request.exchange()).thenReturn(exchange);
        when(auditLog.recordChild(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(Mono.empty());
    }

    @Test
    void sessionAuditRecordsWorkspaceAndStatusWithoutTitle() {
        var session = session();

        audits.sessionUpdated(request, session).block();

        var context = captureContext("UPDATE_AGENT_SESSION_METADATA", "AgentSession", session.id());
        assertThat(context)
                .containsEntry("sessionId", session.id())
                .containsEntry("workspaceId", "workspace-a")
                .containsEntry("status", "active")
                .containsEntry("pinned", false)
                .doesNotContainKeys("title", "profile");
    }

    @Test
    void sessionDeletionAuditRecordsTheSoftDeleteWithoutTitle() {
        var session = session();

        audits.sessionDeleted(request, session).block();

        var context = captureContext("DELETE_AGENT_SESSION", "AgentSession", session.id());
        assertThat(context)
                .containsEntry("sessionId", session.id())
                .containsEntry("status", "active")
                .doesNotContainKeys("title", "profile");
    }

    @Test
    void batchDeletionAuditRecordsCountsAndFailedIdentifiers() {
        var deleted = UUID.randomUUID();
        var missing = UUID.randomUUID();
        var result = new AgentSessionBatchDeleteResult(List.of(
                new AgentSessionBatchDeleteItem(deleted, true, null, null),
                new AgentSessionBatchDeleteItem(missing, false, "agent-session-not-found", "Agent 会话不存在。")));

        audits.sessionsBatchDeleted(request, result).block();

        var context = captureContext("BATCH_DELETE_AGENT_SESSIONS", "AgentSession", "batch");
        assertThat(context)
                .containsEntry("requested", 2)
                .containsEntry("deleted", 1L)
                .containsEntry("failed", 1)
                .containsEntry("failedSessionIds", List.of(missing));
    }

    @Test
    void shareAuditRecordsTheSessionWithoutTheLink() {
        var sessionId = UUID.randomUUID();
        var shareId = UUID.randomUUID();
        var expiresAt = Instant.parse("2026-12-01T08:00:00Z");

        audits.sessionShared(request, sessionId, shareId, expiresAt).block();

        var context = captureContext("SHARE_AGENT_SESSION", "AgentSession", sessionId);
        assertThat(context)
                .containsEntry("sessionId", sessionId)
                .containsEntry("shareId", shareId)
                .containsEntry("expiresAt", expiresAt)
                .containsEntry("mode", "private-token-share")
                .doesNotContainKey("path");
    }

    @Test
    void runAuditRecordsSessionAndProviderState() {
        var run = run();

        audits.runCancelled(request, run).block();

        var context = captureContext("CANCEL_AGENT_RUN", "AgentRun", run.id());
        assertThat(context)
                .containsEntry("runId", run.id())
                .containsEntry("sessionId", run.sessionId())
                .containsEntry("status", "running")
                .containsEntry("cancelRequested", true)
                .containsEntry("providerRequestSent", true);
    }

    @Test
    void approvalAuditRecordsDecisionIdentityAndStatus() {
        var runId = UUID.randomUUID();
        var approval = new AgentApproval(
                UUID.randomUUID(),
                runId,
                UUID.randomUUID(),
                "approved",
                Map.of("tool", "shell"),
                Map.of("approved", true),
                "alice",
                Instant.now(),
                Instant.now().plusSeconds(300));

        audits.approvalDecided(request, approval).block();

        var context = captureContext("DECIDE_AGENT_APPROVAL", "AgentApproval", approval.id());
        assertThat(context)
                .containsEntry("approvalId", approval.id())
                .containsEntry("runId", runId)
                .containsEntry("status", "approved")
                .containsEntry("decidedBy", "alice")
                .doesNotContainKeys("request", "decision");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> captureContext(String operation, String resourceType, UUID resourceId) {
        return captureContext(operation, resourceType, resourceId.toString());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> captureContext(String operation, String resourceType, String resourceId) {
        var captor = ArgumentCaptor.forClass(Map.class);
        verify(auditLog).recordChild(
                eq(exchange),
                isNull(),
                eq(operation),
                eq(resourceType),
                eq(resourceId),
                eq("SUCCESS"),
                captor.capture(),
                isNull());
        return (Map<String, Object>) captor.getValue();
    }

    private static AgentSession session() {
        return new AgentSession(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                "Planning",
                null,
                null,
                null,
                "active",
                null,
                null,
                null,
                Instant.now(),
                Instant.now());
    }

    private static AgentRun run() {
        return new AgentRun(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                "running",
                null,
                null,
                null,
                List.of(),
                null,
                true,
                true,
                null,
                null,
                Instant.now(),
                Instant.now(),
                null);
    }
}
