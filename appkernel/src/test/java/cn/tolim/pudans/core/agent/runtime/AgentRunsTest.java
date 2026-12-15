package cn.tolim.pudans.core.agent.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.agent.AgentProject;
import cn.tolim.pudans.contract.agent.dto.AgentApprovalDecisionRequest;
import cn.tolim.pudans.contract.agent.dto.AgentRunStartRequest;
import cn.tolim.pudans.contract.creation.Asset;
import cn.tolim.pudans.core.creation.archive.Assets;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.agent.AgentApprovalEntity;
import cn.tolim.pudans.infra.r2dbc.agent.AgentApprovalRepository;
import cn.tolim.pudans.infra.r2dbc.agent.AgentMessageEntity;
import cn.tolim.pudans.infra.r2dbc.agent.AgentRunEntity;
import cn.tolim.pudans.infra.r2dbc.agent.AgentRunRepository;
import cn.tolim.pudans.infra.r2dbc.agent.AgentRuntimeStore;
import cn.tolim.pudans.infra.r2dbc.agent.AgentSessionEntity;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class AgentRunsTest {

    private static final RequestIdentity OWNER = new RequestIdentity("alice", "workspace-a");

    @Mock
    AgentRunRepository runs;

    @Mock
    AgentApprovalRepository approvals;

    @Mock
    AgentSessions sessions;

    @Mock
    Assets assets;

    @Mock
    AgentAttachments attachments;

    @Mock
    AgentCapabilities capabilities;

    @Mock
    AgentProjects projects;

    @Mock
    ObjectProvider<AgentRuntime> runtimes;

    @Mock
    AgentRunEvents events;

    @Mock
    AgentRuntimeStore records;

    private AgentRuns service;

    @BeforeEach
    void setUp() {
        service = new AgentRuns(
                runs, approvals, sessions, assets, attachments, capabilities, projects,
                runtimes, events, records);
        lenient().when(attachments.read(anyList())).thenReturn(Mono.just(List.of()));
    }

    @Test
    void rejectsStartWhenNoRuntimeIsConfigured() {
        when(runtimes.getIfAvailable()).thenReturn(null);

        StepVerifier.create(service.start(OWNER, Set.of("agent-user"), new AgentRunStartRequest(
                        UUID.randomUUID(), "hello", null, null, null, null, null, null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> assertThat(api.getCode())
                                .isEqualTo("agent-runtime-not-configured")))
                .verify();
    }

    @Test
    void persistsTheUserMessageAndQueuedRunBeforeInvokingRuntime() {
        var session = session();
        var runtime = org.mockito.Mockito.mock(AgentRuntime.class);
        when(runtimes.getIfAvailable()).thenReturn(runtime);
        when(sessions.require(OWNER, session.getId())).thenReturn(Mono.just(session));
        when(records.insertMessage(any(AgentMessageEntity.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(records.updateMessageRun(any(), any())).thenReturn(Mono.empty());
        when(records.insertRun(any(AgentRunEntity.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(sessions.touch(eq(OWNER), eq(session.getId()), any())).thenReturn(Mono.empty());
        when(runtime.start(any())).thenReturn(Mono.empty());
        when(events.publish(any(), any(), any(), anyMap())).thenReturn(Mono.empty());

        var result = service.start(OWNER, Set.of("agent-user"), new AgentRunStartRequest(
                        session.getId(),
                        "hello",
                        null,
                        "work",
                        "medium",
                        List.of("generate_media"),
                        null,
                        null,
                        null,
                        null))
                .block();

        assertThat(result).isNotNull();
        assertThat(result.status()).isEqualTo("queued");
        var runCaptor = ArgumentCaptor.forClass(AgentRunEntity.class);
        verify(records).insertRun(runCaptor.capture());
        assertThat(runCaptor.getValue().getInputMessageId()).isNotNull();
        assertThat(runCaptor.getValue().getReasoning()).isEqualTo("medium");
        var insertedMessage = ArgumentCaptor.forClass(AgentMessageEntity.class);
        verify(records).insertMessage(insertedMessage.capture());
        verify(records)
                .updateMessageRun(
                        eq(insertedMessage.getValue().getId()), eq(runCaptor.getValue().getId()));
        var contextCaptor = ArgumentCaptor.forClass(AgentRunContext.class);
        verify(runtime).start(contextCaptor.capture());
        assertThat(contextCaptor.getValue().roles()).containsExactly("agent-user");
        assertThat(contextCaptor.getValue().reasoning()).isEqualTo("medium");
        assertThat(contextCaptor.getValue().temperature()).isEqualTo(0.7);
        assertThat(contextCaptor.getValue().maxOutputTokens()).isEqualTo(4096);
        verify(events).publish(any(), eq(session.getId()), eq(AgentRunEvents.RUN_QUEUED), anyMap());
    }

    @Test
    void clearsToolsWhenTheRunIsNotInWorkMode() {
        var session = session();
        var runtime = org.mockito.Mockito.mock(AgentRuntime.class);
        when(runtimes.getIfAvailable()).thenReturn(runtime);
        when(sessions.require(OWNER, session.getId())).thenReturn(Mono.just(session));
        when(records.insertMessage(any(AgentMessageEntity.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(records.updateMessageRun(any(), any())).thenReturn(Mono.empty());
        when(records.insertRun(any(AgentRunEntity.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(sessions.touch(eq(OWNER), eq(session.getId()), any())).thenReturn(Mono.empty());
        when(runtime.start(any())).thenReturn(Mono.empty());
        when(events.publish(any(), any(), any(), anyMap())).thenReturn(Mono.empty());

        service.start(OWNER, Set.of("agent-user"), new AgentRunStartRequest(
                        session.getId(),
                        "hello",
                        null,
                        "chat",
                        null,
                        List.of("web_search"),
                        null,
                        null,
                        null,
                        null))
                .block();

        var runCaptor = ArgumentCaptor.forClass(AgentRunEntity.class);
        verify(records).insertRun(runCaptor.capture());
        assertThat(runCaptor.getValue().getToolIdsJson()).isEqualTo("[]");
        var contextCaptor = ArgumentCaptor.forClass(AgentRunContext.class);
        verify(runtime).start(contextCaptor.capture());
        assertThat(contextCaptor.getValue().toolIds()).isEmpty();
    }

    @Test
    void persistsValidatedAssetIdsWithTheUserMessage() {
        var session = session();
        var assetId = UUID.randomUUID();
        var runtime = org.mockito.Mockito.mock(AgentRuntime.class);
        when(runtimes.getIfAvailable()).thenReturn(runtime);
        when(sessions.require(OWNER, session.getId())).thenReturn(Mono.just(session));
        when(assets.require(OWNER, assetId)).thenReturn(Mono.just(asset(assetId)));
        when(records.insertMessage(any(AgentMessageEntity.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(records.updateMessageRun(any(), any())).thenReturn(Mono.empty());
        when(records.insertRun(any(AgentRunEntity.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(sessions.touch(eq(OWNER), eq(session.getId()), any())).thenReturn(Mono.empty());
        when(runtime.start(any())).thenReturn(Mono.empty());
        when(events.publish(any(), any(), any(), anyMap())).thenReturn(Mono.empty());

        service.start(OWNER, Set.of("agent-user"), new AgentRunStartRequest(
                        session.getId(), "看图", null, null, null, null, List.of(assetId), null, null, null))
                .block();

        var messageCaptor = ArgumentCaptor.forClass(AgentMessageEntity.class);
        verify(records).insertMessage(messageCaptor.capture());
        assertThat(messageCaptor.getValue().toContract().assetIds()).containsExactly(assetId);
        verify(assets).require(OWNER, assetId);
    }

    @Test
    void storesExtractedAttachmentContentWithTheUserMessageAndRunContext() {
        var session = session();
        var assetId = UUID.randomUUID();
        var extracted = new AgentAttachment(
                assetId, "report.pdf", "document", "application/pdf", "storage-file", "季度报告正文");
        var runtime = org.mockito.Mockito.mock(AgentRuntime.class);
        when(runtimes.getIfAvailable()).thenReturn(runtime);
        when(sessions.require(OWNER, session.getId())).thenReturn(Mono.just(session));
        when(assets.require(OWNER, assetId)).thenReturn(Mono.just(asset(assetId)));
        when(attachments.read(anyList())).thenReturn(Mono.just(List.of(extracted)));
        when(records.insertMessage(any(AgentMessageEntity.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(records.updateMessageRun(any(), any())).thenReturn(Mono.empty());
        when(records.insertRun(any(AgentRunEntity.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(sessions.touch(eq(OWNER), eq(session.getId()), any())).thenReturn(Mono.empty());
        when(runtime.start(any())).thenReturn(Mono.empty());
        when(events.publish(any(), any(), any(), anyMap())).thenReturn(Mono.empty());

        service.start(OWNER, Set.of("agent-user"), new AgentRunStartRequest(
                        session.getId(), "解读附件", null, null, null, null, List.of(assetId), null, null, null))
                .block();

        var messageCaptor = ArgumentCaptor.forClass(AgentMessageEntity.class);
        verify(records).insertMessage(messageCaptor.capture());
        var content = messageCaptor.getValue().toContract().content();
        assertThat(content).containsEntry("text", "解读附件");
        var stored = (List<?>) content.get("attachments");
        assertThat(stored).hasSize(1);
        var attachment = (Map<?, ?>) stored.getFirst();
        assertThat(attachment.get("name")).isEqualTo("report.pdf");
        assertThat(attachment.get("kind")).isEqualTo("document");
        assertThat(attachment.get("text")).isEqualTo("季度报告正文");
        var contextCaptor = ArgumentCaptor.forClass(AgentRunContext.class);
        verify(runtime).start(contextCaptor.capture());
        assertThat(contextCaptor.getValue().attachments()).containsExactly(extracted);
    }

    @Test
    void passesTheSelectedSkillToTheRunContext() {
        var session = session();
        var skill = new AgentSkill(
                "translate", "翻译", "在中文与常用外语之间准确互译", "skill", "skill", "chat", "只输出译文。");
        var runtime = org.mockito.Mockito.mock(AgentRuntime.class);
        when(runtimes.getIfAvailable()).thenReturn(runtime);
        when(capabilities.find("translate")).thenReturn(Optional.of(skill));
        when(sessions.require(OWNER, session.getId())).thenReturn(Mono.just(session));
        when(records.insertMessage(any(AgentMessageEntity.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(records.updateMessageRun(any(), any())).thenReturn(Mono.empty());
        when(records.insertRun(any(AgentRunEntity.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(sessions.touch(eq(OWNER), eq(session.getId()), any())).thenReturn(Mono.empty());
        when(runtime.start(any())).thenReturn(Mono.empty());
        when(events.publish(any(), any(), any(), anyMap())).thenReturn(Mono.empty());

        service.start(OWNER, Set.of("agent-user"), new AgentRunStartRequest(
                        session.getId(),
                        "把这段翻译成英文",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        "translate"))
                .block();

        var contextCaptor = ArgumentCaptor.forClass(AgentRunContext.class);
        verify(runtime).start(contextCaptor.capture());
        assertThat(contextCaptor.getValue().skill()).isEqualTo(skill);
    }

    @Test
    void rejectsUnknownSkillsBeforeCreatingTheRun() {
        when(runtimes.getIfAvailable()).thenReturn(org.mockito.Mockito.mock(AgentRuntime.class));
        when(capabilities.find("missing")).thenReturn(Optional.empty());

        StepVerifier.create(service.start(OWNER, Set.of("agent-user"), new AgentRunStartRequest(
                        UUID.randomUUID(),
                        "hello",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        "missing")))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> assertThat(api.getCode())
                                .isEqualTo("agent-skill-unknown")))
                .verify();

        verifyNoInteractions(sessions);
    }

    @Test
    void injectsTheBoundProjectIntoTheRunContext() {
        var projectId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var session = AgentSessionEntity.create(
                "alice",
                "workspace-a",
                "Planning",
                null,
                null,
                projectId,
                OffsetDateTime.now(ZoneOffset.UTC));
        var runtime = org.mockito.Mockito.mock(AgentRuntime.class);
        when(runtimes.getIfAvailable()).thenReturn(runtime);
        when(sessions.require(OWNER, session.getId())).thenReturn(Mono.just(session));
        when(projects.require(OWNER, projectId)).thenReturn(Mono.just(new AgentProject(
                projectId,
                OWNER.ownerId(),
                OWNER.workspaceId(),
                "火星计划",
                "围绕火星基地的系列短片",
                List.of(assetId),
                "active",
                OffsetDateTime.now(ZoneOffset.UTC).toInstant(),
                OffsetDateTime.now(ZoneOffset.UTC).toInstant())));
        when(assets.require(OWNER, assetId)).thenReturn(Mono.just(asset(assetId)));
        when(records.insertMessage(any(AgentMessageEntity.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(records.updateMessageRun(any(), any())).thenReturn(Mono.empty());
        when(records.insertRun(any(AgentRunEntity.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(sessions.touch(eq(OWNER), eq(session.getId()), any())).thenReturn(Mono.empty());
        when(runtime.start(any())).thenReturn(Mono.empty());
        when(events.publish(any(), any(), any(), anyMap())).thenReturn(Mono.empty());

        service.start(OWNER, Set.of("agent-user"), new AgentRunStartRequest(
                        session.getId(), "继续火星计划", null, null, null, null, null, null, null, null))
                .block();

        var contextCaptor = ArgumentCaptor.forClass(AgentRunContext.class);
        verify(runtime).start(contextCaptor.capture());
        assertThat(contextCaptor.getValue().projectContext())
                .contains("火星计划")
                .contains("围绕火星基地的系列短片")
                .contains("reference.png");
    }

    @Test
    void cancelsBeforeProviderAcceptance() {
        var session = session();
        var run = AgentRunEntity.queued(
                session.getId(),
                UUID.randomUUID(),
                null,
                null,
                null,
                java.util.List.of(),
                OffsetDateTime.now(ZoneOffset.UTC));
        when(runs.findById(run.getId())).thenReturn(Mono.just(run));
        when(sessions.require(OWNER, session.getId())).thenReturn(Mono.just(session));
        when(records.updateRun(any(AgentRunEntity.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(events.publish(any(), any(), any(), anyMap())).thenReturn(Mono.empty());

        var result = service.cancel(OWNER, Set.of("agent-user"), run.getId()).block();

        assertThat(result).isNotNull();
        assertThat(result.status()).isEqualTo("cancelled");
        assertThat(result.cancelRequested()).isTrue();
        assertThat(result.finishedAt()).isNotNull();
        verify(events).publish(
                eq(run.getId()),
                eq(session.getId()),
                eq(AgentRunEvents.RUN_CANCELLED),
                anyMap());
    }

    @Test
    void approvesAPendingApproval() {
        var runtime = org.mockito.Mockito.mock(AgentRuntime.class);
        var session = session();
        var run = AgentRunEntity.queued(
                session.getId(),
                UUID.randomUUID(),
                null,
                null,
                null,
                java.util.List.of(),
                OffsetDateTime.now(ZoneOffset.UTC));
        var approval = new AgentApprovalEntity();
        approval.setId(UUID.randomUUID());
        approval.setRunId(run.getId());
        approval.setStatus("pending");
        approval.setRequestJson("{}");
        approval.setExpiresAt(OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(5));
        when(runs.findById(run.getId())).thenReturn(Mono.just(run));
        when(sessions.require(OWNER, session.getId())).thenReturn(Mono.just(session));
        when(approvals.findByIdAndRunId(approval.getId(), run.getId())).thenReturn(Mono.just(approval));
        when(records.updateApproval(any(AgentApprovalEntity.class)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(runtimes.getIfAvailable()).thenReturn(runtime);
        when(runtime.resume(any(), eq(approval.getId()), eq(true))).thenReturn(Mono.just(true));

        var result = service
                .decide(
                        OWNER,
                        Set.of("agent-user"),
                        run.getId(),
                        approval.getId(),
                        new AgentApprovalDecisionRequest("approve", Map.of("note", "ok")))
                .block();

        assertThat(result).isNotNull();
        assertThat(result.status()).isEqualTo("approved");
        assertThat(result.decidedBy()).isEqualTo("alice");
        var order = org.mockito.Mockito.inOrder(runtime, records);
        order.verify(runtime).resume(any(), eq(approval.getId()), eq(true));
        order.verify(records).updateApproval(approval);
        var contextCaptor = ArgumentCaptor.forClass(AgentRunContext.class);
        verify(runtime).resume(contextCaptor.capture(), eq(approval.getId()), eq(true));
        assertThat(contextCaptor.getValue().roles()).containsExactly("agent-user");
    }

    @Test
    void doesNotPersistApprovalWhenTheRuntimeCannotResume() {
        var runtime = org.mockito.Mockito.mock(AgentRuntime.class);
        var session = session();
        var run = AgentRunEntity.queued(
                session.getId(),
                UUID.randomUUID(),
                null,
                null,
                null,
                java.util.List.of(),
                OffsetDateTime.now(ZoneOffset.UTC));
        var approval = new AgentApprovalEntity();
        approval.setId(UUID.randomUUID());
        approval.setRunId(run.getId());
        approval.setStatus("pending");
        approval.setRequestJson("{}");
        approval.setExpiresAt(OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(5));
        when(runs.findById(run.getId())).thenReturn(Mono.just(run));
        when(sessions.require(OWNER, session.getId())).thenReturn(Mono.just(session));
        when(approvals.findByIdAndRunId(approval.getId(), run.getId())).thenReturn(Mono.just(approval));
        when(runtimes.getIfAvailable()).thenReturn(runtime);
        when(runtime.resume(any(), eq(approval.getId()), eq(true))).thenReturn(Mono.just(false));

        StepVerifier.create(service.decide(
                        OWNER,
                        Set.of("agent-user"),
                        run.getId(),
                        approval.getId(),
                        new AgentApprovalDecisionRequest("approve", Map.of())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> assertThat(api.getCode())
                                .isEqualTo("agent-approval-resume-unavailable")))
                .verify();

        assertThat(approval.getStatus()).isEqualTo("pending");
        verify(records, never()).updateApproval(any(AgentApprovalEntity.class));
    }

    @Test
    void statusHidesStoredRawProviderErrors() {
        var session = session();
        var run = AgentRunEntity.queued(
                session.getId(),
                UUID.randomUUID(),
                null,
                "chat",
                null,
                List.of(),
                OffsetDateTime.now(ZoneOffset.UTC));
        run.setStatus("failed");
        run.setErrorCode("agent-runtime-failed");
        run.setErrorMessage(
                """
                {"error":{"message":"input new_sensitive (1026)","type":"invalid_request_error"},"request_id":"request-sensitive-1","type":"error"}
                """);
        when(runs.findById(run.getId())).thenReturn(Mono.just(run));
        when(sessions.require(OWNER, session.getId())).thenReturn(Mono.just(session));

        var result = service.status(OWNER, run.getId()).block();

        assertThat(result).isNotNull();
        assertThat(result.errorCode()).isEqualTo("agent-input-sensitive");
        assertThat(result.errorMessage()).isEqualTo(AgentRunFailures.SENSITIVE_INPUT_MESSAGE);
        assertThat(result.errorMessage()).doesNotContain("invalid_request_error", "request_id", "new_sensitive");
    }

    @Test
    void hidesRunStatusFromAnotherOwner() {
        var session = session();
        var run = AgentRunEntity.queued(
                session.getId(),
                UUID.randomUUID(),
                null,
                null,
                null,
                List.of(),
                OffsetDateTime.now(ZoneOffset.UTC));
        when(runs.findById(run.getId())).thenReturn(Mono.just(run));
        when(sessions.require(new RequestIdentity("bob", "workspace-b"), session.getId()))
                .thenReturn(Mono.error(new ApiException(
                        org.springframework.http.HttpStatus.NOT_FOUND,
                        "agent-session-not-found",
                        "Agent 会话不存在。")));

        StepVerifier.create(service.status(new RequestIdentity("bob", "workspace-b"), run.getId()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("agent-session-not-found");
                        }))
                .verify();
    }

    private static AgentSessionEntity session() {
        return AgentSessionEntity.create(
                "alice",
                "workspace-a",
                "Planning",
                null,
                null,
                null,
                OffsetDateTime.now(ZoneOffset.UTC));
    }

    private static Asset asset(UUID id) {
        return new Asset(
                id,
                OWNER.ownerId(),
                OWNER.workspaceId(),
                "image",
                "chat",
                "storage-file",
                null,
                null,
                "reference.png",
                null,
                null,
                Map.of(),
                "image/png",
                1024L,
                null,
                null,
                null,
                List.of(),
                Map.of(),
                "active",
                OffsetDateTime.now(ZoneOffset.UTC).toInstant(),
                OffsetDateTime.now(ZoneOffset.UTC).toInstant());
    }
}
