package cn.tolim.pudans.core.agent.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.ai.AiChannel;
import cn.tolim.pudans.contract.ai.AiChannelModel;
import cn.tolim.pudans.contract.ai.AiModel;
import cn.tolim.pudans.core.ai.AiModels;
import cn.tolim.pudans.core.ai.quota.AiPricing;
import cn.tolim.pudans.core.ai.quota.AiUsageRecords;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.agent.AgentMessageEntity;
import cn.tolim.pudans.infra.r2dbc.agent.AgentMessageRepository;
import cn.tolim.pudans.infra.r2dbc.agent.AgentRunEntity;
import cn.tolim.pudans.infra.r2dbc.agent.AgentRunRepository;
import cn.tolim.pudans.infra.r2dbc.agent.AgentRuntimeStore;
import cn.tolim.pudans.infra.r2dbc.agent.AgentSessionEntity;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import cn.tolim.pudans.infra.contract.utils.JsonUtils;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatModelStreamingEvent;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.CompleteResponse;
import dev.langchain4j.model.output.TokenUsage;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Flow;
import java.util.concurrent.SubmissionPublisher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class AgentContextsTest {

    @Mock
    AgentSessions sessions;

    @Mock
    AgentMessageRepository messages;

    @Mock
    AgentRunRepository runs;

    @Mock
    AgentRuntimeStore records;

    @Mock
    AiModels models;

    @Mock
    AgentModelRouteResolver routes;

    @Mock
    AgentChatModelFactory modelFactory;

    @Mock
    AgentRunEvents events;

    @Mock
    AiUsageRecords usageRecords;

    private AgentContexts contexts;

    @BeforeEach
    void setUp() {
        contexts = new AgentContexts(
                sessions, messages, runs, records, models, routes, modelFactory, events, usageRecords);
    }

    @Test
    void readsContextUsageFromTheLatestSuccessfulRun() {
        var identity = new RequestIdentity("alice", "workspace-a");
        var session = session();
        var model = model(128_000);
        var outputMessageId = UUID.randomUUID();
        var run = new AgentRunEntity();
        run.setId(UUID.randomUUID());
        run.setSessionId(session.getId());
        run.setModelId(model.id());
        run.setStatus("completed");
        run.setOutputMessageId(outputMessageId);
        var message = message("user", "你好", session.getId());
        var usage = new AgentMessageEntity();
        usage.setId(outputMessageId);
        usage.setSessionId(session.getId());
        usage.setRole("assistant");
        usage.setContentJson("{\"text\":\"done\"}");
        usage.setUsageJson("{\"inputTokens\":123,\"outputTokens\":10}");
        assertThat(message.getContentJson()).isNotNull();
        assertThat(message.toContract().content()).containsKey("text");

        when(sessions.require(identity, session.getId())).thenReturn(Mono.just(session));
        when(messages.findBySessionIdAndRoleOrderByCreatedAtDesc(session.getId(), "system"))
                .thenReturn(Flux.empty());
        when(messages.findBySessionIdOrderByCreatedAtDesc(any(), any())).thenReturn(Flux.just(message));
        when(runs.findFirstBySessionIdAndStatusOrderByFinishedAtDesc(session.getId(), "completed"))
                .thenReturn(Mono.just(run));
        when(models.get(model.id())).thenReturn(Mono.just(model));
        when(messages.findById(outputMessageId)).thenReturn(Mono.just(usage));

        StepVerifier.create(contexts.view(identity, session.getId()))
                .assertNext(view -> {
                    assertThat(view.usedTokens()).isEqualTo(123);
                    assertThat(view.contextWindow()).isEqualTo(128_000);
                    assertThat(view.ratio()).isEqualTo(123d / 128_000d);
                    assertThat(view.parts()).extracting("kind")
                            .containsExactly("system", "summary", "history", "tools", "attachments");
                })
                .verifyComplete();
    }

    @Test
    void rejectsManualCompactionWhileTheSessionIsRunning() {
        var identity = new RequestIdentity("alice", "workspace-a");
        var session = session();
        when(sessions.require(identity, session.getId())).thenReturn(Mono.just(session));
        when(runs.existsBySessionIdAndStatusIn(session.getId(), List.of(
                        "queued", "running", "waiting_approval")))
                .thenReturn(Mono.just(true));

        StepVerifier.create(contexts.compact(identity, session.getId()))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(ApiException.class);
                    assertThat(((ApiException) error).getCode()).isEqualTo("agent-session-running");
                })
                .verify();

        verify(records, never()).insertMessage(any());
    }

    @Test
    void persistsSummaryWithCompactionBoundaryAndMessageIds() {
        var identity = new RequestIdentity("alice", "workspace-a");
        var session = session();
        var model = model(1_000);
        var route = route(model);
        session.setDefaultModelId(model.id());
        var history = new java.util.ArrayList<AgentMessageEntity>();
        for (var index = 0; index < 10; index++) {
            history.add(message("user", "消息-" + index + "-".repeat(180), session.getId()));
        }
        when(messages.findBySessionIdAndRoleOrderByCreatedAtDesc(session.getId(), "system"))
                .thenReturn(Flux.empty());
        when(messages.findBySessionIdOrderByCreatedAtDesc(any(), any()))
                .thenReturn(Flux.fromIterable(history));
        when(runs.existsBySessionIdAndStatusIn(session.getId(), List.of(
                        "queued", "running", "waiting_approval")))
                .thenReturn(Mono.just(false));
        when(runs.findFirstBySessionIdAndStatusOrderByFinishedAtDesc(session.getId(), "completed"))
                .thenReturn(Mono.empty());
        when(models.get(model.id())).thenReturn(Mono.just(model));
        when(routes.resolve(session.getWorkspaceId(), model.id())).thenReturn(Mono.just(route));
        when(modelFactory.create(route)).thenReturn(new SummaryModel());
        when(records.insertMessage(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(usageRecords.recordTokens(any(), any(AiPricing.TokenUsage.class))).thenReturn(Mono.empty());
        when(sessions.require(identity, session.getId())).thenReturn(Mono.just(session));
        assertThat(history).allSatisfy(item -> assertThat(item.getContentJson()).isNotNull());

        StepVerifier.create(contexts.compact(identity, session.getId()))
                .expectNextCount(1)
                .verifyComplete();

        var captor = ArgumentCaptor.forClass(AgentMessageEntity.class);
        verify(records).insertMessage(captor.capture());
        var saved = captor.getValue();
        assertThat(saved.getRole()).isEqualTo("system");
        var content = JsonUtils.jsonToObject(saved.getContentJson(), new com.fasterxml.jackson.core.type.TypeReference<
                Map<String, Object>>() {});
        assertThat(content.get("type")).isEqualTo("summary");
        var compaction = (Map<?, ?>) content.get("compaction");
        assertThat(compaction.get("coversUpToMessageId")).isEqualTo(history.get(3).getId().toString());
        assertThat((List<?>) compaction.get("messageIds")).hasSize(7);
        assertThat(compaction.get("tokensBefore")).isNotNull();
        assertThat(compaction.get("tokensAfter")).isNotNull();
    }

    @Test
    void compactsAutomaticallyWhenTheEstimatedContextCrossesTheThreshold() {
        var session = session();
        var model = model(1_000);
        var route = route(model);
        session.setDefaultModelId(model.id());
        var history = new java.util.ArrayList<AgentMessageEntity>();
        for (var index = 0; index < 10; index++) {
            history.add(message("user", "消息-" + index + "-".repeat(180), session.getId()));
        }
        var savedSummary = new java.util.concurrent.atomic.AtomicReference<AgentMessageEntity>();
        when(messages.findBySessionIdAndRoleOrderByCreatedAtDesc(session.getId(), "system"))
                .thenAnswer(invocation -> savedSummary.get() == null
                        ? Flux.empty()
                        : Flux.just(savedSummary.get()));
        when(messages.findBySessionIdOrderByCreatedAtDesc(any(), any()))
                .thenReturn(Flux.fromIterable(history));
        when(modelFactory.create(route)).thenReturn(new SummaryModel());
        when(records.insertMessage(any())).thenAnswer(invocation -> {
            var saved = invocation.getArgument(0, AgentMessageEntity.class);
            savedSummary.set(saved);
            return Mono.just(saved);
        });
        when(usageRecords.recordTokens(any(), any(AiPricing.TokenUsage.class))).thenReturn(Mono.empty());
        when(events.publish(any(), any(), anyString(), any())).thenReturn(Mono.empty());
        var context = new AgentRunContext(
                UUID.randomUUID(), session.getId(), "alice", "workspace-a", model.id(), "work", null,
                List.of(), Set.of(), "当前问题", null, null, "", List.of(), null);

        StepVerifier.create(contexts.compactIfNeeded(context, route))
                .assertNext(messages -> assertThat(messages).isNotEmpty())
                .verifyComplete();
        assertThat(savedSummary.get()).isNotNull();
        var summaryContent = JsonUtils.jsonToObject(
                savedSummary.get().getContentJson(),
                new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
        assertThat(summaryContent.get("type")).isEqualTo("summary");
    }

    @Test
    void leavesShortContextUntouched() {
        var session = session();
        var model = model(128_000);
        var route = route(model);
        var context = new AgentRunContext(
                UUID.randomUUID(), session.getId(), "alice", "workspace-a", model.id(), "work", null,
                List.of(), Set.of(), "当前问题", null, null, "", List.of(), null);
        when(messages.findBySessionIdAndRoleOrderByCreatedAtDesc(session.getId(), "system"))
                .thenReturn(Flux.empty());
        when(messages.findBySessionIdOrderByCreatedAtDesc(any(), any()))
                .thenReturn(Flux.just(message("user", "你好", session.getId())));

        StepVerifier.create(contexts.compactIfNeeded(context, route))
                .assertNext(history -> assertThat(history).hasSize(1))
                .verifyComplete();

        verify(records, never()).insertMessage(any());
    }

    @Test
    void excludesModerationRejectedInputFromLaterContext() {
        var session = session();
        var model = model(128_000);
        var route = route(model);
        var rejectedRun = run(
                session.getId(),
                UUID.randomUUID(),
                "agent-input-sensitive",
                AgentRunFailures.SENSITIVE_INPUT_MESSAGE);
        var rejected = message("user", "被风控拒绝的输入", session.getId());
        rejected.setRunId(rejectedRun.getId());
        var normal = message("user", "之前正常的提问", session.getId());
        var context = new AgentRunContext(
                UUID.randomUUID(), session.getId(), "alice", "workspace-a", model.id(), "work", null,
                List.of(), Set.of(), "新的生成请求", null, null, "", List.of(), null);
        when(messages.findBySessionIdAndRoleOrderByCreatedAtDesc(session.getId(), "system"))
                .thenReturn(Flux.empty());
        when(messages.findBySessionIdOrderByCreatedAtDesc(any(), any()))
                .thenReturn(Flux.just(normal, rejected));
        when(runs.findAllById(List.of(rejectedRun.getId()))).thenReturn(Flux.just(rejectedRun));

        StepVerifier.create(contexts.compactIfNeeded(context, route))
                .assertNext(history -> {
                    assertThat(history).hasSize(1);
                    assertThat(((UserMessage) history.getFirst()).singleText()).isEqualTo("之前正常的提问");
                })
                .verifyComplete();
    }

    @Test
    void loadsSummaryAndOnlyMessagesAfterTheBoundaryBelowThreshold() {
        var session = session();
        var model = model(128_000);
        var route = route(model);
        var boundary = message("user", "旧消息", session.getId());
        var recent = message("user", "新消息", session.getId());
        var summary = new AgentMessageEntity();
        summary.setId(UUID.randomUUID());
        summary.setSessionId(session.getId());
        summary.setRole("system");
        summary.setContentJson(JsonUtils.objectToJson(Map.of(
                "type", "summary",
                "text", "早前对话摘要",
                "compaction", Map.of(
                        "coversUpToMessageId", boundary.getId().toString(),
                        "messageIds", List.of(boundary.getId().toString()),
                        "tokensBefore", 10,
                        "tokensAfter", 5,
                        "modelId", model.id().toString(),
                        "createdAt", OffsetDateTime.now().minusMinutes(2).toInstant().toString()))));
        summary.setAssetIdsJson("[]");
        summary.setToolCallsJson("[]");
        summary.setUsageJson("{}");
        summary.setCreatedAt(OffsetDateTime.now().minusMinutes(2));
        when(messages.findBySessionIdAndRoleOrderByCreatedAtDesc(session.getId(), "system"))
                .thenReturn(Flux.just(summary));
        when(messages.findBySessionIdOrderByCreatedAtDesc(any(), any()))
                .thenReturn(Flux.just(recent, boundary));
        var context = new AgentRunContext(
                UUID.randomUUID(), session.getId(), "alice", "workspace-a", model.id(), "work", null,
                List.of(), Set.of(), "继续", null, null, "", List.of(), null);

        StepVerifier.create(contexts.compactIfNeeded(context, route))
                .assertNext(history -> {
                    assertThat(history).hasSize(2);
                    assertThat(history.getFirst()).isInstanceOf(SystemMessage.class);
                    assertThat(history.get(1)).isInstanceOf(UserMessage.class);
                })
                .verifyComplete();
    }

    @Test
    void fallsBackWhenSummaryGenerationFails() {
        var session = session();
        var model = model(1_000);
        var route = route(model);
        session.setDefaultModelId(model.id());
        var history = new java.util.ArrayList<AgentMessageEntity>();
        for (var index = 0; index < 10; index++) {
            history.add(message("user", "消息-" + index + "-".repeat(180), session.getId()));
        }
        when(messages.findBySessionIdAndRoleOrderByCreatedAtDesc(session.getId(), "system"))
                .thenReturn(Flux.empty());
        when(messages.findBySessionIdOrderByCreatedAtDesc(any(), any()))
                .thenReturn(Flux.fromIterable(history));
        when(modelFactory.create(route)).thenThrow(new IllegalStateException("模型不可用"));

        StepVerifier.create(contexts.compactIfNeeded(
                        new AgentRunContext(
                                UUID.randomUUID(),
                                session.getId(),
                                "alice",
                                "workspace-a",
                                model.id(),
                                "work",
                                null,
                                List.of(),
                                Set.of(),
                                "当前问题",
                                null,
                                null,
                                "",
                                List.of(),
                                null),
                        route))
                .assertNext(messages -> assertThat(messages).isNotEmpty())
                .verifyComplete();

        verify(records, never()).insertMessage(any());
    }

    @Test
    void hidesContextFromAnotherOwner() {
        var identity = new RequestIdentity("alice", "workspace-a");
        var session = session();
        when(sessions.require(identity, session.getId()))
                .thenReturn(Mono.error(new ApiException(
                        org.springframework.http.HttpStatus.NOT_FOUND,
                        "agent-session-not-found",
                        "Agent 会话不存在。")));

        StepVerifier.create(contexts.view(identity, session.getId()))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(ApiException.class);
                    assertThat(((ApiException) error).getStatusCode().value()).isEqualTo(404);
                })
                .verify();
    }

    @Test
    void hidesCompactionFromAnotherOwner() {
        var identity = new RequestIdentity("alice", "workspace-a");
        var session = session();
        when(sessions.require(identity, session.getId()))
                .thenReturn(Mono.error(new ApiException(
                        org.springframework.http.HttpStatus.NOT_FOUND,
                        "agent-session-not-found",
                        "Agent 会话不存在。")));

        StepVerifier.create(contexts.compact(identity, session.getId()))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(ApiException.class);
                    assertThat(((ApiException) error).getStatusCode().value()).isEqualTo(404);
                })
                .verify();
    }

    private static AgentSessionEntity session() {
        var session = new AgentSessionEntity();
        session.setId(UUID.randomUUID());
        session.setOwnerId("alice");
        session.setWorkspaceId("workspace-a");
        session.setStatus("active");
        return session;
    }

    private static AgentMessageEntity message(String role, String text, UUID sessionId) {
        var message = new AgentMessageEntity();
        message.setId(UUID.randomUUID());
        message.setSessionId(sessionId);
        message.setRole(role);
        message.setContentJson(JsonUtils.objectToJson(Map.of("type", "text", "text", text)));
        message.setAssetIdsJson("[]");
        message.setToolCallsJson("[]");
        message.setUsageJson("{}");
        message.setCreatedAt(OffsetDateTime.now());
        return message;
    }

    private static AgentRunEntity run(
            UUID sessionId, UUID runId, String errorCode, String errorMessage) {
        var run = new AgentRunEntity();
        run.setId(runId);
        run.setSessionId(sessionId);
        run.setStatus("failed");
        run.setErrorCode(errorCode);
        run.setErrorMessage(errorMessage);
        return run;
    }

    private static AiModel model(int contextWindow) {
        return new AiModel(
                UUID.randomUUID(),
                "custom/model",
                "Custom",
                null,
                Map.of("chat", Map.of("features", List.of("tools"))),
                contextWindow,
                4_096,
                Map.of(),
                "active",
                null,
                null);
    }

    private static AgentModelRoute route(AiModel model) {
        var channelId = UUID.randomUUID();
        return new AgentModelRoute(
                model,
                new AiChannelModel(
                        UUID.randomUUID(), channelId, model.id(), "upstream", 1, 100, true, Map.of(), Map.of(), null,
                        null),
                new AiChannel(
                        channelId, "workspace", "custom", "chat-completions", "https://api.example.com", null, true,
                        Map.of(), "active", 30_000, 10, 100, null, Map.of(), null, null),
                Map.of("apiKey", "secret"));
    }

    private static final class SummaryModel implements StreamingChatModel {
        @Override
        public Flow.Publisher<ChatModelStreamingEvent> doChat(ChatRequest request) {
            return publisher(new CompleteResponse(ChatResponse.builder()
                    .aiMessage(AiMessage.from("摘要内容"))
                    .tokenUsage(new TokenUsage(20, 8))
                    .build()));
        }
    }

    private static Flow.Publisher<ChatModelStreamingEvent> publisher(ChatModelStreamingEvent... events) {
        return subscriber -> {
            var publisher = new SubmissionPublisher<ChatModelStreamingEvent>();
            publisher.subscribe(subscriber);
            for (var event : events) {
                publisher.submit(event);
            }
            publisher.close();
        };
    }
}
