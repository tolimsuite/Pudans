package cn.tolim.pudans.core.agent.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.agent.AgentProject;
import cn.tolim.pudans.contract.agent.AgentSession;
import cn.tolim.pudans.contract.agent.dto.AgentSessionBatchDeleteRequest;
import cn.tolim.pudans.contract.agent.dto.AgentSessionCreateRequest;
import cn.tolim.pudans.contract.agent.dto.AgentSessionUpdateRequest;
import cn.tolim.pudans.contract.creation.dto.ShareCreation;
import cn.tolim.pudans.contract.creation.dto.ShareCreateRequest;
import cn.tolim.pudans.core.creation.content.Shares;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.agent.AgentMessageEntity;
import cn.tolim.pudans.infra.r2dbc.agent.AgentMessageRepository;
import cn.tolim.pudans.infra.r2dbc.agent.AgentRuntimeStore;
import cn.tolim.pudans.infra.r2dbc.agent.AgentSessionEntity;
import cn.tolim.pudans.infra.r2dbc.agent.AgentSessionRepository;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class AgentSessionsTest {

    private static final RequestIdentity OWNER = new RequestIdentity("alice", "workspace-a");

    @Mock
    AgentSessionRepository sessions;

    @Mock
    AgentMessageRepository messages;

    @Mock
    AgentProjects projects;

    @Mock
    AgentRuntimeStore records;

    @Mock
    Shares shares;

    private AgentSessions service;

    @BeforeEach
    void setUp() {
        service = new AgentSessions(sessions, messages, projects, records, shares);
    }

    @Test
    void createsAnOwnedActiveSession() {
        when(records.insertSession(any(AgentSessionEntity.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        var result = service.create(OWNER, new AgentSessionCreateRequest("Planning", "default", null, null))
                .block();

        assertThat(result).isNotNull();
        assertThat(result.ownerId()).isEqualTo("alice");
        assertThat(result.workspaceId()).isEqualTo("workspace-a");
        assertThat(result.status()).isEqualTo("active");
        assertThat(result.title()).isEqualTo("Planning");
        assertThat(result.projectId()).isNull();
    }

    @Test
    void createsAProjectSessionWhenTheProjectBelongsToTheOwner() {
        var projectId = UUID.randomUUID();
        when(projects.require(OWNER, projectId)).thenReturn(Mono.just(project(projectId)));
        when(records.insertSession(any(AgentSessionEntity.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        var result = service
                .create(OWNER, new AgentSessionCreateRequest("Planning", null, null, projectId))
                .block();

        assertThat(result).isNotNull();
        assertThat(result.projectId()).isEqualTo(projectId);
    }

    @Test
    void rejectsASessionForAnUnknownProject() {
        var projectId = UUID.randomUUID();
        when(projects.require(OWNER, projectId)).thenReturn(Mono.error(
                new ApiException(HttpStatus.NOT_FOUND, "agent-project-not-found", "项目不存在。")));

        StepVerifier.create(service.create(
                        OWNER, new AgentSessionCreateRequest("Planning", null, null, projectId)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> assertThat(api.getCode())
                                .isEqualTo("agent-project-not-found")))
                .verify();
    }

    @Test
    void hidesSessionsOwnedByAnotherUser() {
        var sessionId = UUID.randomUUID();
        when(sessions.findByIdAndOwnerIdAndWorkspaceIdAndStatusNot(
                        sessionId, "alice", "workspace-a", "deleted"))
                .thenReturn(Mono.empty());

        StepVerifier.create(service.view(OWNER, sessionId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> assertThat(api.getCode())
                                .isEqualTo("agent-session-not-found")))
                .verify();
    }

    @Test
    void rejectsEveryOwnerOperationForAnotherUsersSession() {
        var sessionId = UUID.randomUUID();
        var messageId = UUID.randomUUID();
        when(sessions.findByIdAndOwnerIdAndWorkspaceIdAndStatusNot(
                        sessionId, "alice", "workspace-a", "deleted"))
                .thenReturn(Mono.empty());

        StepVerifier.create(service.view(OWNER, sessionId))
                .expectErrorSatisfies(AgentSessionsTest::assertSessionNotFound)
                .verify();
        StepVerifier.create(service.messages(OWNER, sessionId, null, 20))
                .expectErrorSatisfies(AgentSessionsTest::assertSessionNotFound)
                .verify();
        StepVerifier.create(service.updateMetadata(
                        OWNER, sessionId, new AgentSessionUpdateRequest("Renamed", null, null, null)))
                .expectErrorSatisfies(AgentSessionsTest::assertSessionNotFound)
                .verify();
        StepVerifier.create(service.delete(OWNER, sessionId))
                .expectErrorSatisfies(AgentSessionsTest::assertSessionNotFound)
                .verify();
        StepVerifier.create(service.deleteMessage(OWNER, sessionId, messageId))
                .expectErrorSatisfies(AgentSessionsTest::assertSessionNotFound)
                .verify();
    }

    @Test
    void viewsSessionWithItsLatestActivityStatus() {
        var session = session();
        when(sessions.findByIdAndOwnerIdAndWorkspaceIdAndStatusNot(
                        session.getId(), "alice", "workspace-a", "deleted"))
                .thenReturn(Mono.just(session));
        when(records.latestActivityStatuses(List.of(session.getId())))
                .thenReturn(Mono.just(Map.of(session.getId(), "failed")));

        var result = service.view(OWNER, session.getId()).block();

        assertThat(result).isNotNull();
        assertThat(result.lastRunStatus()).isEqualTo("failed");
    }

    @Test
    void readsMessagesBeforeTheTimeCursor() {
        var session = session();
        var message = message(session.getId(), Instant.parse("2026-11-25T01:00:00Z"));
        var pageable = org.springframework.data.domain.PageRequest.of(0, 20);
        when(sessions.findByIdAndOwnerIdAndWorkspaceIdAndStatusNot(
                        session.getId(), "alice", "workspace-a", "deleted"))
                .thenReturn(Mono.just(session));
        when(messages.findBySessionIdAndCreatedAtLessThanOrderByCreatedAtDesc(
                        eq(session.getId()), any(OffsetDateTime.class), eq(pageable)))
                .thenReturn(Flux.just(message));

        var result = service
                .messages(OWNER, session.getId(), "2026-11-25T02:00:00Z", 20)
                .block();

        assertThat(result).isNotNull();
        assertThat(result.items()).hasSize(1);
        assertThat(result.items().getFirst().id()).isEqualTo(message.getId());
    }

    @Test
    void summarizesWithoutMessages() {
        when(sessions.countByOwnerIdAndWorkspaceIdAndStatusNot("alice", "workspace-a", "deleted"))
                .thenReturn(Mono.just(2L));
        when(sessions.countByOwnerIdAndWorkspaceIdAndStatus("alice", "workspace-a", "active"))
                .thenReturn(Mono.just(1L));
        when(records.tokenUsage("alice", "workspace-a"))
                .thenReturn(Mono.just(new AgentRuntimeStore.TokenUsage(120L, 80L, 200L)));
        when(sessions.findFirstByOwnerIdAndWorkspaceIdAndStatusNotOrderByLastMessageAtDesc(
                        "alice", "workspace-a", "deleted"))
                .thenReturn(Mono.empty());

        var result = service.summary(OWNER).block();

        assertThat(result).isNotNull();
        assertThat(result.total()).isEqualTo(2);
        assertThat(result.active()).isEqualTo(1);
        assertThat(result.latestMessageAt()).isNull();
        assertThat(result.totalInputTokens()).isEqualTo(120L);
        assertThat(result.totalOutputTokens()).isEqualTo(80L);
        assertThat(result.totalTokens()).isEqualTo(200L);
    }

    @Test
    void listsSessionsWithTheirLatestActivityStatus() {
        var failed = session();
        var succeeded = session();
        var untouched = session();
        when(sessions.findVisibleByOwnerIdAndWorkspaceId(
                        "alice", "workspace-a", org.springframework.data.domain.PageRequest.of(0, 20)))
                .thenReturn(Flux.just(failed, succeeded, untouched));
        when(records.latestActivityStatuses(List.of(failed.getId(), succeeded.getId(), untouched.getId())))
                .thenReturn(Mono.just(Map.of(failed.getId(), "failed", succeeded.getId(), "succeeded")));

        var result = service.list(OWNER, 20).block();

        assertThat(result).isNotNull();
        assertThat(result.items())
                .extracting(AgentSession::lastRunStatus)
                .containsExactly("failed", "succeeded", null);
    }

    @Test
    void listsEverySessionForAdministrativeInspection() {
        var session = session();
        when(sessions.findAllVisible(
                        org.springframework.data.domain.PageRequest.of(0, 20)))
                .thenReturn(Flux.just(session));

        var result = service.listAll(0).block();

        assertThat(result).isNotNull();
        assertThat(result.limit()).isEqualTo(20);
        assertThat(result.items()).extracting(sessionItem -> sessionItem.id())
                .containsExactly(session.getId());
    }

    @Test
    void summarizesEverySessionForAdministrativeInspection() {
        when(sessions.countByStatusNot("deleted")).thenReturn(Mono.just(5L));
        when(sessions.countByStatus("active")).thenReturn(Mono.just(3L));
        when(records.tokenUsageAll())
                .thenReturn(Mono.just(new AgentRuntimeStore.TokenUsage(500L, 300L, 800L)));
        when(sessions.findFirstByStatusNotOrderByLastMessageAtDesc("deleted")).thenReturn(Mono.empty());

        var result = service.summaryAll().block();

        assertThat(result).isNotNull();
        assertThat(result.total()).isEqualTo(5);
        assertThat(result.active()).isEqualTo(3);
        assertThat(result.latestMessageAt()).isNull();
        assertThat(result.totalInputTokens()).isEqualTo(500L);
        assertThat(result.totalOutputTokens()).isEqualTo(300L);
        assertThat(result.totalTokens()).isEqualTo(800L);
    }

    @Test
    void pinsAndUnpinsAnOwnedSession() {
        var session = session();
        when(sessions.findByIdAndOwnerIdAndWorkspaceIdAndStatusNot(
                        session.getId(), "alice", "workspace-a", "deleted"))
                .thenReturn(Mono.just(session));
        when(sessions.save(any(AgentSessionEntity.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        var pinned = service
                .updateMetadata(OWNER, session.getId(), new AgentSessionUpdateRequest(null, null, null, true))
                .block();
        assertThat(pinned).isNotNull();
        assertThat(pinned.pinnedAt()).isNotNull();
        assertThat(session.getPinnedAt()).isNotNull();

        var unpinned = service
                .updateMetadata(OWNER, session.getId(), new AgentSessionUpdateRequest(null, null, null, false))
                .block();
        assertThat(unpinned).isNotNull();
        assertThat(unpinned.pinnedAt()).isNull();
        assertThat(session.getPinnedAt()).isNull();
    }

    @Test
    void deletesAnOwnedSessionWithoutRemovingItsHistory() {
        var session = session();
        session.setPinnedAt(OffsetDateTime.now(ZoneOffset.UTC));
        when(sessions.findByIdAndOwnerIdAndWorkspaceIdAndStatusNot(
                        session.getId(), "alice", "workspace-a", "deleted"))
                .thenReturn(Mono.just(session));
        when(sessions.save(any(AgentSessionEntity.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        var deleted = service.delete(OWNER, session.getId()).block();

        assertThat(deleted).isNotNull();
        assertThat(deleted.status()).isEqualTo("deleted");
        assertThat(deleted.pinnedAt()).isNull();
    }

    @Test
    void batchDeleteKeepsFailedItemsAvailableForRetry() {
        var owned = session();
        var missingId = UUID.randomUUID();
        when(sessions.findByIdAndOwnerIdAndWorkspaceIdAndStatusNot(
                        owned.getId(), "alice", "workspace-a", "deleted"))
                .thenReturn(Mono.just(owned));
        when(sessions.findByIdAndOwnerIdAndWorkspaceIdAndStatusNot(
                        missingId, "alice", "workspace-a", "deleted"))
                .thenReturn(Mono.empty());
        when(sessions.save(any(AgentSessionEntity.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        var result = service
                .batchDelete(OWNER, new AgentSessionBatchDeleteRequest(List.of(owned.getId(), missingId)))
                .block();

        assertThat(result).isNotNull();
        assertThat(result.items()).hasSize(2);
        assertThat(result.items().get(0).deleted()).isTrue();
        assertThat(result.items().get(1).deleted()).isFalse();
        assertThat(result.items().get(1).code()).isEqualTo("agent-session-not-found");
    }

    @Test
    void sharesAnOwnedSessionThroughAnExpiringPrivateLink() {
        var session = session();
        var expiresAt = Instant.parse("2026-12-01T08:00:00Z");
        var created = new ShareCreation(UUID.randomUUID(), "share-token", "/s/share-token", expiresAt);
        when(shares.create(eq(OWNER), any(ShareCreateRequest.class))).thenReturn(Mono.just(created));

        var share = service.share(OWNER, session.getId(), 24).block();

        assertThat(share).isNotNull();
        assertThat(share.id()).isEqualTo(created.id());
        assertThat(share.path()).isEqualTo(created.url());
        assertThat(share.expiresAt()).isEqualTo(expiresAt);
        var captor = org.mockito.ArgumentCaptor.forClass(ShareCreateRequest.class);
        org.mockito.Mockito.verify(shares).create(eq(OWNER), captor.capture());
        assertThat(captor.getValue().resourceType()).isEqualTo("agent-session");
        assertThat(captor.getValue().resourceId()).isEqualTo(session.getId());
        assertThat(captor.getValue().ttlHours()).isEqualTo(24);
    }

    @Test
    void deletesAMessageFromTheOwnedSession() {
        var session = session();
        var messageId = UUID.randomUUID();
        when(sessions.findByIdAndOwnerIdAndWorkspaceIdAndStatusNot(
                        session.getId(), OWNER.ownerId(), OWNER.workspaceId(), "deleted"))
                .thenReturn(Mono.just(session));
        when(records.deleteMessage(messageId, session.getId())).thenReturn(Mono.just(true));

        StepVerifier.create(service.deleteMessage(OWNER, session.getId(), messageId))
                .verifyComplete();
    }

    @Test
    void rejectsDeletingAMissingMessage() {
        var session = session();
        var messageId = UUID.randomUUID();
        when(sessions.findByIdAndOwnerIdAndWorkspaceIdAndStatusNot(
                        session.getId(), OWNER.ownerId(), OWNER.workspaceId(), "deleted"))
                .thenReturn(Mono.just(session));
        when(records.deleteMessage(messageId, session.getId())).thenReturn(Mono.just(false));

        StepVerifier.create(service.deleteMessage(OWNER, session.getId(), messageId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> assertThat(api.getCode())
                                .isEqualTo("agent-message-not-found")))
                .verify();
    }

    private static AgentSessionEntity session() {
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        var entity = AgentSessionEntity.create("alice", "workspace-a", "Planning", null, null, null, now);
        return entity;
    }

    private static void assertSessionNotFound(Throwable error) {
        assertThat(error)
                .isInstanceOfSatisfying(ApiException.class, api -> {
                    assertThat(api.getStatusCode().value()).isEqualTo(404);
                    assertThat(api.getCode()).isEqualTo("agent-session-not-found");
                });
    }

    private static AgentMessageEntity message(UUID sessionId, Instant createdAt) {
        var entity = AgentMessageEntity.userMessage(
                sessionId,
                UUID.randomUUID(),
                Map.of("type", "text", "text", "hello"),
                List.of(),
                OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC));
        return entity;
    }

    private static AgentProject project(UUID projectId) {
        var now = Instant.parse("2026-11-27T00:00:00Z");
        return new AgentProject(
                projectId,
                "alice",
                "workspace-a",
                "Atlas",
                null,
                List.of(),
                "active",
                now,
                now);
    }
}
