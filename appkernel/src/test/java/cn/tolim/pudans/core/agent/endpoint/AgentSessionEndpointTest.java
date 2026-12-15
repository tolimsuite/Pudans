package cn.tolim.pudans.core.agent.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.agent.AgentSession;
import cn.tolim.pudans.contract.agent.dto.AgentSessionBatchDeleteItem;
import cn.tolim.pudans.contract.agent.dto.AgentSessionBatchDeleteRequest;
import cn.tolim.pudans.contract.agent.dto.AgentSessionBatchDeleteResult;
import cn.tolim.pudans.contract.agent.dto.AgentSessionCreateRequest;
import cn.tolim.pudans.contract.agent.dto.AgentSessionContextPart;
import cn.tolim.pudans.contract.agent.dto.AgentSessionContextView;
import cn.tolim.pudans.contract.agent.dto.AgentSessionPage;
import cn.tolim.pudans.contract.agent.dto.AgentSessionShare;
import cn.tolim.pudans.contract.agent.dto.AgentSessionSummary;
import cn.tolim.pudans.core.agent.runtime.AgentRuntimeAudit;
import cn.tolim.pudans.core.agent.runtime.AgentContexts;
import cn.tolim.pudans.core.agent.runtime.AgentSessions;
import cn.tolim.pudans.infra.utils.ReactiveRequestIdentity;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

@ExtendWith(MockitoExtension.class)
class AgentSessionEndpointTest {

    @Mock
    AgentSessions sessions;

    @Mock
    AgentRuntimeAudit audits;

    @Mock
    AgentContexts contexts;

    @Mock
    ReactiveRequestIdentity identity;

    private WebTestClient client;

    @BeforeEach
    void setUp() {
        var endpoint = new AgentSessionEndpoint(sessions, contexts, audits, identity);
        client = WebTestClient.bindToRouterFunction(endpoint.endpoint()).build();
    }

    @Test
    void createsASessionForTheCurrentOwner() {
        var projectId = UUID.randomUUID();
        when(identity.resolve(any())).thenReturn(Mono.just(new RequestIdentity("alice", "workspace-a")));
        when(sessions.create(any(), any())).thenReturn(Mono.just(session(projectId)));
        when(audits.sessionCreated(any(), any())).thenReturn(Mono.empty());

        client.post()
                .uri("/agentsessions/-/create")
                .header("Content-Type", "application/json")
                .bodyValue("{\"title\":\"Planning\",\"projectId\":\"" + projectId + "\"}")
                .exchange()
                .expectStatus()
                .isCreated()
                .expectBody()
                .jsonPath("$.title")
                .isEqualTo("Planning")
                .jsonPath("$.ownerId")
                .isEqualTo("alice")
                .jsonPath("$.projectId")
                .isEqualTo(projectId.toString());

        var captor = ArgumentCaptor.forClass(AgentSessionCreateRequest.class);
        verify(sessions).create(any(), captor.capture());
        assertThat(captor.getValue().projectId()).isEqualTo(projectId);
        verify(audits).sessionCreated(any(), any());
    }

    @Test
    void readsSessionMessages() {
        when(identity.resolve(any())).thenReturn(Mono.just(new RequestIdentity("alice", "workspace-a")));
        when(sessions.messages(any(), any(), any(), anyInt()))
                .thenReturn(Mono.just(new cn.tolim.pudans.contract.agent.dto.AgentMessagePage(
                        java.util.List.of(), null)));

        client.get()
                .uri("/agentsessions/{id}/messages", UUID.randomUUID())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items")
                .isArray();
    }

    @Test
    void readsSessionContext() {
        var sessionId = UUID.randomUUID();
        when(identity.resolve(any())).thenReturn(Mono.just(new RequestIdentity("alice", "workspace-a")));
        when(contexts.view(any(), eq(sessionId))).thenReturn(Mono.just(new AgentSessionContextView(
                UUID.randomUUID(),
                "Custom",
                128_000,
                123,
                123d / 128_000d,
                UUID.randomUUID(),
                java.util.List.of(new AgentSessionContextPart("history", 123, 1)))));

        client.get()
                .uri("/agentsessions/{id}/-/context", sessionId)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.usedTokens")
                .isEqualTo(123)
                .jsonPath("$.parts[0].kind")
                .isEqualTo("history");
    }

    @Test
    void compactsSessionContext() {
        var sessionId = UUID.randomUUID();
        when(identity.resolve(any())).thenReturn(Mono.just(new RequestIdentity("alice", "workspace-a")));
        when(contexts.compact(any(), eq(sessionId))).thenReturn(Mono.just(new AgentSessionContextView(
                UUID.randomUUID(),
                "Custom",
                128_000,
                10,
                10d / 128_000d,
                UUID.randomUUID(),
                java.util.List.of(new AgentSessionContextPart("summary", 10, 1)))));

        client.post()
                .uri("/agentsessions/{id}/-/compact", sessionId)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.parts[0].kind")
                .isEqualTo("summary");
    }

    @Test
    void listsEverySessionForAdministrativeInspection() {
        var session = session();
        when(sessions.listAll(100)).thenReturn(Mono.just(new AgentSessionPage(java.util.List.of(session), 100)));

        client.get()
                .uri("/agentsessions/-/all?limit=100")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items[0].ownerId")
                .isEqualTo("alice");

        org.mockito.Mockito.verify(sessions).listAll(100);
    }

    @Test
    void summarizesEverySessionForAdministrativeInspection() {
        when(sessions.summaryAll())
                .thenReturn(Mono.just(new AgentSessionSummary(3, 2, Instant.now(), 120, 80, 200)));

        client.get()
                .uri("/agentsessions/-/all-summary")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.total")
                .isEqualTo(3)
                .jsonPath("$.active")
                .isEqualTo(2)
                .jsonPath("$.totalInputTokens")
                .isEqualTo(120)
                .jsonPath("$.totalOutputTokens")
                .isEqualTo(80)
                .jsonPath("$.totalTokens")
                .isEqualTo(200);
    }

    @Test
    void deletesASessionAndRecordsAudit() {
        var session = session();
        when(identity.resolve(any())).thenReturn(Mono.just(new RequestIdentity("alice", "workspace-a")));
        when(sessions.delete(any(), any())).thenReturn(Mono.just(session));
        when(audits.sessionDeleted(any(), any())).thenReturn(Mono.empty());

        client.delete()
                .uri("/agentsessions/{id}", session.id())
                .exchange()
                .expectStatus()
                .isNoContent()
                .expectBody()
                .isEmpty();

        verify(sessions).delete(any(), org.mockito.ArgumentMatchers.eq(session.id()));
        verify(audits).sessionDeleted(any(), any());
    }

    @Test
    void batchDeletesSessionsAndReturnsPerItemResults() {
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        var result = new AgentSessionBatchDeleteResult(java.util.List.of(
                new AgentSessionBatchDeleteItem(first, true, null, null),
                new AgentSessionBatchDeleteItem(second, false, "agent-session-not-found", "Agent 会话不存在。")));
        when(identity.resolve(any())).thenReturn(Mono.just(new RequestIdentity("alice", "workspace-a")));
        when(sessions.batchDelete(any(), any())).thenReturn(Mono.just(result));
        when(audits.sessionsBatchDeleted(any(), any())).thenReturn(Mono.empty());

        client.post()
                .uri("/agentsessions/-/batch-delete")
                .header("Content-Type", "application/json")
                .bodyValue("{\"sessionIds\":[\"" + first + "\",\"" + second + "\"]}")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items[0].deleted")
                .isEqualTo(true)
                .jsonPath("$.items[1].code")
                .isEqualTo("agent-session-not-found");

        var captor = ArgumentCaptor.forClass(AgentSessionBatchDeleteRequest.class);
        verify(sessions).batchDelete(any(), captor.capture());
        assertThat(captor.getValue().sessionIds()).containsExactly(first, second);
        verify(audits).sessionsBatchDeleted(any(), any());
    }

    @Test
    void sharesASessionThroughAnExpiringPrivateLink() {
        var sessionId = UUID.randomUUID();
        var shareId = UUID.randomUUID();
        var expiresAt = Instant.parse("2026-12-01T08:00:00Z");
        var share = new AgentSessionShare(
                shareId, "/s/share-token", expiresAt);
        when(identity.resolve(any())).thenReturn(Mono.just(new RequestIdentity("alice", "workspace-a")));
        when(sessions.share(any(), any(), any())).thenReturn(Mono.just(share));
        when(audits.sessionShared(any(), any(), any(), any())).thenReturn(Mono.empty());

        client.post()
                .uri("/agentsessions/{id}/-/share?ttlHours=24", sessionId)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.path")
                .isEqualTo(share.path());

        verify(audits).sessionShared(
                any(),
                org.mockito.ArgumentMatchers.eq(sessionId),
                org.mockito.ArgumentMatchers.eq(shareId),
                org.mockito.ArgumentMatchers.eq(expiresAt));
    }

    private static AgentSession session() {
        return session(null);
    }

    private static AgentSession session(UUID projectId) {
        return new AgentSession(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                "Planning",
                null,
                null,
                projectId,
                "active",
                null,
                null,
                null,
                Instant.now(),
                Instant.now());
    }
}
