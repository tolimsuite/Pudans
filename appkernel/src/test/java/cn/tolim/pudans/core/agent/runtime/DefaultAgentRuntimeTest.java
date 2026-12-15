package cn.tolim.pudans.core.agent.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.ai.AiQuotaReservation;
import cn.tolim.pudans.core.agent.memory.AgentMemoryContext;
import cn.tolim.pudans.core.agent.tool.GenerateMediaTool;
import cn.tolim.pudans.core.agent.tool.WebTools;
import cn.tolim.pudans.core.ai.catalog.AiCapabilities;
import cn.tolim.pudans.core.ai.quota.AiPricing;
import cn.tolim.pudans.core.ai.quota.AiQuotas;
import cn.tolim.pudans.core.ai.quota.AiUsageRecords;
import cn.tolim.pudans.infra.contract.utils.JsonUtils;
import cn.tolim.pudans.infra.r2dbc.agent.AgentApprovalRepository;
import cn.tolim.pudans.infra.r2dbc.agent.AgentMessageEntity;
import cn.tolim.pudans.infra.r2dbc.agent.AgentMessageRepository;
import cn.tolim.pudans.infra.r2dbc.agent.AgentRunEntity;
import cn.tolim.pudans.infra.r2dbc.agent.AgentRunRepository;
import cn.tolim.pudans.infra.r2dbc.agent.AgentRuntimeStore;
import cn.tolim.pudans.infra.r2dbc.agent.AgentToolCallEntity;
import cn.tolim.pudans.infra.r2dbc.agent.AgentToolCallRepository;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.core.type.TypeReference;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.InvalidRequestException;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.response.ChatModelStreamingEvent;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.CompleteResponse;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialThinking;
import dev.langchain4j.model.openai.OpenAiTokenUsage;
import dev.langchain4j.model.output.TokenUsage;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.SubmissionPublisher;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class DefaultAgentRuntimeTest {

    private static final String SENSITIVE_PROVIDER_PAYLOAD = """
            {"error":{"code":1026,"message":"input new_sensitive","type":"invalid_request_error","request_id":"request-sensitive-1"}}
            """;

    private static final String INVALID_PROVIDER_PAYLOAD = """
            {"error":{"code":2000,"message":"unsupported request","type":"invalid_request_error","request_id":"request-invalid-1"}}
            """;

    @Mock
    AgentModelRouteResolver routes;

    @Mock
    GenerateMediaTool mediaTool;

    @Mock
    WebTools webTools;

    @Mock
    AiCapabilities capabilities;

    @Mock
    AgentRunEvents events;

    @Mock
    AgentContexts contexts;

    @Mock
    AgentRunRepository runs;

    @Mock
    AgentMessageRepository messages;

    @Mock
    AgentToolCallRepository toolCalls;

    @Mock
    AgentApprovalRepository approvals;

    @Mock
    AiQuotas quotas;

    @Mock
    AiPricing pricing;

    @Mock
    AgentChatModelFactory modelFactory;

    @Mock
    AgentMemoryContext memoryContext;

    @Mock
    AgentAttachments attachments;

    @Mock
    AgentRuntimeStore records;

    @Mock
    AiUsageRecords usageRecords;

    private DefaultAgentRuntime runtime;

    @BeforeEach
    void setUp() {
        runtime = new DefaultAgentRuntime(
                routes,
                mediaTool,
                webTools,
                capabilities,
                events,
                contexts,
                runs,
                messages,
                toolCalls,
                approvals,
                quotas,
                pricing,
                modelFactory,
                memoryContext,
                attachments,
                records,
                usageRecords);
        lenient().when(capabilities.isEnabled(GenerateMediaTool.NAME)).thenReturn(Mono.just(true));
        lenient().when(capabilities.isEnabled(WebTools.SEARCH)).thenReturn(Mono.just(false));
        lenient().when(capabilities.isEnabled(WebTools.FETCH)).thenReturn(Mono.just(false));
        lenient().when(contexts.compactIfNeeded(any(), any())).thenReturn(Mono.empty());
    }

    @Test
    void omitsTheMediaToolWhenItsCapabilityIsDisabled() throws Exception {
        var context = context();
        givenBackend(context);
        var model = new CapturingModel();
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(model);
        when(capabilities.isEnabled(GenerateMediaTool.NAME)).thenReturn(Mono.just(false));
        var completed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(model.request().toolSpecifications()).isEmpty();
        verify(mediaTool, never()).specification();
    }

    @Test
    void omitsToolsWhenNoneAreSelected() throws Exception {
        var context = context();
        givenBackend(context);
        when(capabilities.isEnabled(WebTools.SEARCH)).thenReturn(Mono.just(true));
        when(capabilities.isEnabled(WebTools.FETCH)).thenReturn(Mono.just(true));
        var model = new CapturingModel();
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(model);
        var completed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(model.request().toolSpecifications()).isEmpty();
    }

    @Test
    void registersOnlySelectedToolsInTheModelRequest() throws Exception {
        var context = context(List.of(WebTools.SEARCH));
        givenBackend(context);
        when(webTools.searchSpecification()).thenReturn(specification(WebTools.SEARCH));
        when(capabilities.isEnabled(WebTools.SEARCH)).thenReturn(Mono.just(true));
        when(capabilities.isEnabled(WebTools.FETCH)).thenReturn(Mono.just(true));
        var model = new CapturingModel();
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(model);
        var completed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(model.request().toolSpecifications())
                .extracting(ToolSpecification::name)
                .containsExactly(WebTools.SEARCH);
    }

    @Test
    void doesNotExposeToolsOutsideWorkMode() throws Exception {
        var context = context(List.of(WebTools.SEARCH), List.of(), null, "chat");
        givenBackend(context);
        when(capabilities.isEnabled(WebTools.SEARCH)).thenReturn(Mono.just(true));
        var model = new CapturingModel();
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(model);
        var completed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(model.request().toolSpecifications()).isEmpty();
        verify(webTools, never()).searchSpecification();
    }

    @Test
    void failsUnselectedToolRequestsWithoutExecutingThem() throws Exception {
        var context = context();
        var run = givenBackend(context);
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(new ApprovalModel());
        var failed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_FAILED.equals(type)) {
                    failed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(failed.await(5, TimeUnit.SECONDS)).isTrue();
        verify(mediaTool, never()).execute(any(), any());
        verify(records, never()).insertApproval(any());
        assertThat(run.getStatus()).isEqualTo("failed");
        assertThat(run.getErrorCode()).isEqualTo("agent-tool-not-selected");
    }

    @Test
    void cancelReturnsFalseWhenNoLocalHandleExists() {
        StepVerifier.create(runtime.cancel(context()))
                .expectNext(false)
                .verifyComplete();

        verifyNoInteractions(runs, events, quotas);
    }

    @Test
    void resumeReturnsFalseWhenNoLocalApprovalExists() {
        StepVerifier.create(runtime.resume(context(), UUID.randomUUID(), true))
                .expectNext(false)
                .verifyComplete();

        verifyNoInteractions(runs, events, quotas);
    }

    @Test
    void propagatesModelRouteFailuresBeforeReservingQuota() {
        var context = context();
        when(routes.resolve(context.workspaceId(), context.modelId()))
                .thenReturn(Mono.error(new IllegalStateException("route unavailable")));

        StepVerifier.create(runtime.start(context))
                .expectErrorSatisfies(error -> assertThat(error)
                        .hasMessage("route unavailable"))
                .verify();

        verifyNoInteractions(runs, events, quotas);
    }

    @Test
    void buildsTheModelBeforeReservingQuota() {
        var context = context();
        when(routes.resolve(context.workspaceId(), context.modelId()))
                .thenReturn(Mono.just(route()));
        when(memoryContext.recall(anyString(), anyString(), anyString())).thenReturn(Mono.just(""));
        when(messages.findBySessionIdOrderByCreatedAtDesc(any(), any())).thenReturn(Flux.empty());
        when(modelFactory.create(any(), any(), any(), any())).thenThrow(new IllegalStateException("model invalid"));

        StepVerifier.create(runtime.start(context))
                .expectErrorSatisfies(error -> assertThat(error)
                        .hasMessage("model invalid"))
                .verify();

        verifyNoInteractions(quotas);
    }

    @Test
    void completesARealStreamedModelTurn() throws Exception {
        var context = context();
        var run = givenBackend(context);
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(new CompletedModel());
        var completed = new CountDownLatch(1);
        var published = new java.util.concurrent.CopyOnWriteArrayList<String>();
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                published.add(type);
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS))
                .as("published=%s status=%s error=%s", published, run.getStatus(), run.getErrorMessage())
                .isTrue();
        var messageCaptor = ArgumentCaptor.forClass(cn.tolim.pudans.infra.r2dbc.agent.AgentMessageEntity.class);
        verify(records).insertMessage(messageCaptor.capture());
        assertThat(messageCaptor.getValue().getContentJson())
                .contains("\"thinking\"")
                .contains("\"text\":\"model reasoning\"");
        assertThat(run.getStatus()).isEqualTo("completed");
    }

    @Test
    void timesOutAfterTheRunBudget() throws Exception {
        var context = context(List.of(), List.of(), null, "work");
        var run = givenBackend(context);
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(new HangingModel());
        runtime.setRunTimeout(Duration.ofMillis(50));
        var failed = new CountDownLatch(1);
        var failedData = new AtomicReference<Map<String, Object>>();
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            @SuppressWarnings("unchecked")
            var data = (Map<String, Object>) invocation.getArgument(3);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_FAILED.equals(type)) {
                    failedData.set(data);
                    failed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(failed.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(run.getStatus()).isEqualTo("failed");
        assertThat(run.getErrorCode()).isEqualTo("agent-run-timeout");
        assertThat(failedData.get())
                .containsEntry("errorCode", "agent-run-timeout")
                .containsEntry("errorMessage", "Agent 执行超过 90 秒，已中止任务。");
    }

    @Test
    void mapsSensitiveProviderRejectionToStableChineseError() throws Exception {
        var context = context();
        var run = givenBackend(context);
        when(modelFactory.create(any(), any(), any(), any()))
                .thenReturn(new FailingModel(new InvalidRequestException(
                        new HttpException(400, SENSITIVE_PROVIDER_PAYLOAD))));
        var failed = new CountDownLatch(1);
        var failedData = new AtomicReference<Map<String, Object>>();
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            @SuppressWarnings("unchecked")
            var data = (Map<String, Object>) invocation.getArgument(3);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_FAILED.equals(type)) {
                    failedData.set(data);
                    failed.countDown();
                }
            });
        });
        var logger = (Logger) LoggerFactory.getLogger(DefaultAgentRuntime.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);

        try {
            runtime.start(context).block();

            assertThat(failed.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }

        assertThat(run.getStatus()).isEqualTo("failed");
        assertThat(run.getErrorCode()).isEqualTo("agent-input-sensitive");
        assertThat(run.getErrorMessage()).isEqualTo(AgentRunFailures.SENSITIVE_INPUT_MESSAGE);
        assertThat(run.getErrorMessage()).doesNotContain("invalid_request_error", "request_id", "new_sensitive");
        assertThat(failedData.get())
                .containsEntry("errorCode", "agent-input-sensitive")
                .containsEntry("errorMessage", AgentRunFailures.SENSITIVE_INPUT_MESSAGE)
                .doesNotContainValue(SENSITIVE_PROVIDER_PAYLOAD);
        assertThat(appender.list)
                .anySatisfy(log -> assertThat(log.getFormattedMessage()).contains("request-sensitive-1"));
        assertThat(appender.list).anySatisfy(log -> {
            assertThat(log.getThrowableProxy()).isNotNull();
            assertThat(log.getThrowableProxy().getMessage()).contains("input new_sensitive");
        });
    }

    @Test
    void mapsOtherProviderInvalidRequestsWithoutExposingProviderJson() throws Exception {
        var context = context();
        var run = givenBackend(context);
        when(modelFactory.create(any(), any(), any(), any()))
                .thenReturn(new FailingModel(new InvalidRequestException(
                        new HttpException(400, INVALID_PROVIDER_PAYLOAD))));
        var failed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_FAILED.equals(type)) {
                    failed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(failed.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(run.getStatus()).isEqualTo("failed");
        assertThat(run.getErrorCode()).isEqualTo("agent-provider-request-invalid");
        assertThat(run.getErrorMessage()).isEqualTo("模型服务拒绝了本轮请求，请调整输入后重试。");
        assertThat(run.getErrorMessage()).doesNotContain("invalid_request_error", "request_id");
    }

    @Test
    void doesNotApplyTheRunBudgetToChatMode() throws Exception {
        var context = context();
        var run = givenBackend(context);
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(new DelayedModel(80));
        runtime.setRunTimeout(Duration.ofMillis(10));
        var completed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(run.getStatus()).isEqualTo("completed");
    }

    @Test
    void hidesReasoningDeltasInWorkModeWithoutDeepThinking() throws Exception {
        var context = context(List.of(), List.of(), null, "work");
        var run = givenBackend(context);
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(new ReasoningModel());
        var published = new java.util.concurrent.CopyOnWriteArrayList<String>();
        var completed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                published.add(type);
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(published).doesNotContain(AgentRunEvents.REASONING_DELTA);
        var messageCaptor = ArgumentCaptor.forClass(AgentMessageEntity.class);
        verify(records).insertMessage(messageCaptor.capture());
        assertThat(messageCaptor.getValue().getContentJson()).doesNotContain("\"thinking\"");
        assertThat(run.getStatus()).isEqualTo("completed");
    }

    @Test
    void forwardsSessionHistoryAndModelParametersToTheModel() throws Exception {
        var context = context();
        givenBackend(context);
        var current = AgentMessageEntity.userMessage(
                context.sessionId(),
                context.runId(),
                Map.of("type", "text", "text", "hello"),
                List.of(),
                OffsetDateTime.now());
        var earlierAnswer = AgentMessageEntity.assistantMessage(
                context.sessionId(),
                UUID.randomUUID(),
                Map.of("type", "text", "text", "earlier answer"),
                List.of(),
                Map.of(),
                OffsetDateTime.now().minusMinutes(1));
        var earlierQuestion = AgentMessageEntity.userMessage(
                context.sessionId(),
                UUID.randomUUID(),
                Map.of("type", "text", "text", "earlier question"),
                List.of(),
                OffsetDateTime.now().minusMinutes(2));
        var toolCall = AgentMessageEntity.assistantMessage(
                context.sessionId(),
                UUID.randomUUID(),
                Map.of("type", "tool_call"),
                List.of(Map.of("id", "call-1")),
                Map.of(),
                OffsetDateTime.now().minusSeconds(30));
        when(messages.findBySessionIdOrderByCreatedAtDesc(any(), any()))
                .thenReturn(Flux.just(current, toolCall, earlierAnswer, earlierQuestion));
        var model = new CapturingModel();
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(model);
        var completed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        var request = model.request.get();
        assertThat(request).isNotNull();
        assertThat(request.messages()).hasSize(4);
        assertThat(request.messages().get(1)).isInstanceOf(UserMessage.class);
        assertThat(((UserMessage) request.messages().get(1)).singleText()).isEqualTo("earlier question");
        assertThat(request.messages().get(2)).isInstanceOf(AiMessage.class);
        assertThat(((AiMessage) request.messages().get(2)).text()).isEqualTo("earlier answer");
        assertThat(((UserMessage) request.messages().get(3)).singleText()).isEqualTo("hello");
        assertThat(request.messages().getFirst()).isInstanceOf(SystemMessage.class);
        assertThat(((SystemMessage) request.messages().getFirst()).text())
                .contains("Custom")
                .contains("custom/model")
                .contains("custom")
                .contains("不得声称自己是 Claude")
                .contains("本轮未启用任何工具");
        verify(modelFactory).create(any(), any(), eq(0.7), eq(4096));
    }

    @Test
    void injectsAttachmentTextAndImagesIntoTheUserMessage() throws Exception {
        var document = new AgentAttachment(
                UUID.randomUUID(),
                "report.pdf",
                "document",
                "application/pdf",
                "doc-file",
                "季度收入增长百分之二十。");
        var image = new AgentAttachment(
                UUID.randomUUID(), "photo.png", "image", "image/png", "image-file", null);
        var context = context(List.of(), List.of(document, image));
        givenBackend(context, route(Map.of("chat", Map.of("features", List.of("vision")))));
        when(attachments.images(context.attachments()))
                .thenReturn(Mono.just(List.of(new ImageContent("cGhvdG8=", "image/png"))));
        var model = new CapturingModel();
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(model);
        var completed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        var message = (UserMessage) model.request().messages().getLast();
        assertThat(message.contents()).hasSize(2);
        assertThat(((TextContent) message.contents().getFirst()).text())
                .contains("--- 附件「report.pdf」---")
                .contains("季度收入增长百分之二十。");
        assertThat(message.contents().getLast()).isInstanceOf(ImageContent.class);
    }

    @Test
    void tellsTheModelWhenImagesCannotBeAttached() throws Exception {
        var image = new AgentAttachment(
                UUID.randomUUID(), "photo.png", "image", "image/png", "image-file", null);
        var context = context(List.of(), List.of(image));
        givenBackend(context, route(Map.of("chat", Map.of("features", List.of("tools")))));
        var model = new CapturingModel();
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(model);
        var completed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        verify(attachments, never()).images(any());
        var message = (UserMessage) model.request().messages().getLast();
        assertThat(message.contents()).hasSize(1);
        assertThat(((TextContent) message.contents().getFirst()).text())
                .contains("当前模型不支持图片输入");
    }

    @Test
    void replaysExtractedAttachmentTextFromHistory() throws Exception {
        var context = context();
        givenBackend(context);
        var earlierQuestion = AgentMessageEntity.userMessage(
                context.sessionId(),
                UUID.randomUUID(),
                Map.of(
                        "type",
                        "text",
                        "text",
                        "这份报告说了什么",
                        "attachments",
                        List.of(Map.of(
                                "name", "report.pdf",
                                "kind", "document",
                                "text", "季度收入增长百分之二十。"))),
                List.of(),
                OffsetDateTime.now().minusMinutes(2));
        when(messages.findBySessionIdOrderByCreatedAtDesc(any(), any()))
                .thenReturn(Flux.just(earlierQuestion));
        var model = new CapturingModel();
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(model);
        var completed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        var history = (UserMessage) model.request().messages().get(1);
        assertThat(history.singleText())
                .contains("这份报告说了什么")
                .contains("--- 附件「report.pdf」---")
                .contains("季度收入增长百分之二十。");
    }

    @Test
    void includesTheSkillInstructionsInTheSystemPrompt() throws Exception {
        var skill = new AgentSkill(
                "translate", "翻译", "在中文与常用外语之间准确互译", "skill", "skill", "chat", "只输出译文，不做解释。");
        var context = context(List.of(), List.of(), skill);
        givenBackend(context);
        var model = new CapturingModel();
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(model);
        var completed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        var system = (SystemMessage) model.request().messages().getFirst();
        assertThat(system.text())
                .contains("当前技能「翻译」的要求")
                .contains("只输出译文，不做解释。");
    }

    @Test
    void includesTheProjectContextInTheSystemPrompt() throws Exception {
        var context = contextWithProject("当前会话绑定了项目「火星计划」。项目描述：围绕火星基地的系列短片。");
        givenBackend(context);
        var model = new CapturingModel();
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(model);
        var completed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        var request = model.request.get();
        assertThat(request).isNotNull();
        assertThat(request.messages().getFirst()).isInstanceOf(SystemMessage.class);
        assertThat(((SystemMessage) request.messages().getFirst()).text())
                .contains("火星计划")
                .contains("围绕火星基地的系列短片");
    }

    @Test
    void trimsHistoryToTheModelTokenBudget() throws Exception {
        var context = context();
        givenBackend(context);
        var longText = "历".repeat(10_000);
        var newest = AgentMessageEntity.assistantMessage(
                context.sessionId(),
                UUID.randomUUID(),
                Map.of("type", "text", "text", longText),
                List.of(),
                Map.of(),
                OffsetDateTime.now().minusSeconds(10));
        var second = AgentMessageEntity.userMessage(
                context.sessionId(),
                UUID.randomUUID(),
                Map.of("type", "text", "text", longText),
                List.of(),
                OffsetDateTime.now().minusSeconds(20));
        var third = AgentMessageEntity.assistantMessage(
                context.sessionId(),
                UUID.randomUUID(),
                Map.of("type", "text", "text", longText),
                List.of(),
                Map.of(),
                OffsetDateTime.now().minusSeconds(30));
        var oldest = AgentMessageEntity.userMessage(
                context.sessionId(),
                UUID.randomUUID(),
                Map.of("type", "text", "text", longText),
                List.of(),
                OffsetDateTime.now().minusSeconds(40));
        when(messages.findBySessionIdOrderByCreatedAtDesc(any(), any()))
                .thenReturn(Flux.just(newest, second, third, oldest));
        var model = new CapturingModel();
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(model);
        var completed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        var request = model.request.get();
        assertThat(request).isNotNull();
        // 上下文窗口 32000 → 历史预算 16000 token；单条约 5000 token，只保留最新 3 条。
        assertThat(request.messages()).hasSize(5);
        assertThat(request.messages().get(1)).isInstanceOf(AiMessage.class);
        assertThat(((AiMessage) request.messages().get(1)).text()).isEqualTo(longText);
        assertThat(request.messages().get(4)).isInstanceOf(UserMessage.class);
        assertThat(((UserMessage) request.messages().get(4)).singleText()).isEqualTo("hello");
    }

    @Test
    void recordsUsageForACompletedRun() throws Exception {
        var context = context();
        givenBackend(context);
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(new CompletedModel());
        var completed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        var usageContext = ArgumentCaptor.forClass(AiUsageRecords.UsageContext.class);
        var quote = ArgumentCaptor.forClass(AiPricing.PriceQuote.class);
        verify(usageRecords).recordTokens(usageContext.capture(), quote.capture(), eq(0));
        assertThat(usageContext.getValue().runId()).isEqualTo(context.runId());
        assertThat(usageContext.getValue().status()).isEqualTo("settled");
        assertThat(usageContext.getValue().idempotencyKey())
                .isEqualTo("agent-run:" + context.runId() + ":usage");
        assertThat(quote.getValue().credits()).isEqualByComparingTo("1");
    }

    @Test
    void reservesQuotaWithTheEffectiveOutputLimit() throws Exception {
        var context = context();
        givenBackend(context);
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(new CompletedModel());
        var completed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        var usageCaptor = ArgumentCaptor.forClass(AiPricing.TokenUsage.class);
        verify(pricing, atLeastOnce()).quoteTokens(any(), usageCaptor.capture(), any());
        assertThat(usageCaptor.getAllValues().getFirst().outputTokens()).isEqualByComparingTo("4096");
    }

    @Test
    void pausesForToolApprovalAndContinuesAfterTheDecision() throws Exception {
        var context = context(List.of(GenerateMediaTool.NAME));
        var run = givenBackend(context);
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(new ApprovalModel());
        when(mediaTool.execute(any(), any())).thenReturn(Mono.just(Map.of("taskId", "task-1")));
        when(approvals.findFirstByRunIdAndToolCallIdAndStatus(any(), any(), any()))
                .thenReturn(Mono.empty());
        when(records.insertApproval(any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(records.insertToolCall(any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(toolCalls.findById(any(UUID.class))).thenReturn(Mono.just(new AgentToolCallEntity()));
        when(toolCalls.save(any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        var approvalRequested = new CountDownLatch(1);
        var completed = new CountDownLatch(1);
        var approvalId = new java.util.concurrent.atomic.AtomicReference<UUID>();
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            @SuppressWarnings("unchecked")
            var data = (Map<String, Object>) invocation.getArgument(3);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.TOOL_APPROVAL_REQUIRED.equals(type)) {
                    approvalId.set((UUID) data.get("approvalId"));
                    approvalRequested.countDown();
                }
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        var approvalReached = approvalRequested.await(5, TimeUnit.SECONDS);
        assertThat(approvalReached).isTrue();
        assertThat(approvalId.get()).isNotNull();
        assertThat(runtime.resume(context, approvalId.get(), true).block()).isTrue();
        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        verify(mediaTool).execute(any(), any());
        assertThat(run.getStatus()).isEqualTo("completed");
    }

    @Test
    void refusesAnApprovedToolCallWhenTheCapabilityWasDisabledAfterThePause() throws Exception {
        var context = context(List.of(GenerateMediaTool.NAME));
        givenBackend(context);
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(new ApprovalModel());
        when(capabilities.isEnabled(GenerateMediaTool.NAME)).thenReturn(Mono.just(true), Mono.just(false));
        when(approvals.findFirstByRunIdAndToolCallIdAndStatus(any(), any(), any()))
                .thenReturn(Mono.empty());
        when(records.insertApproval(any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(records.insertToolCall(any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(toolCalls.findById(any(UUID.class))).thenReturn(Mono.just(new AgentToolCallEntity()));
        when(toolCalls.save(any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        var approvalRequested = new CountDownLatch(1);
        var completed = new CountDownLatch(1);
        var approvalId = new AtomicReference<UUID>();
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            @SuppressWarnings("unchecked")
            var data = (Map<String, Object>) invocation.getArgument(3);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.TOOL_APPROVAL_REQUIRED.equals(type)) {
                    approvalId.set((UUID) data.get("approvalId"));
                    approvalRequested.countDown();
                }
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(approvalRequested.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(runtime.resume(context, approvalId.get(), true).block()).isTrue();
        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        verify(mediaTool, never()).execute(any(), any());
    }

    @Test
    void executesAWebSearchToolWithoutApproval() throws Exception {
        var context = context(List.of(WebTools.SEARCH));
        var run = givenBackend(context);
        when(webTools.searchSpecification()).thenReturn(specification(WebTools.SEARCH));
        when(modelFactory.create(any(), any(), any(), any()))
                .thenReturn(new WebToolModel(WebTools.SEARCH, "{\"query\":\"Pudans\",\"count\":3}"));
        when(capabilities.isEnabled(WebTools.SEARCH)).thenReturn(Mono.just(true));
        when(webTools.search(any(), any()))
                .thenReturn(Mono.just(Map.of("query", "Pudans", "results", List.of())));
        when(records.insertToolCall(any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(toolCalls.findById(any(UUID.class))).thenReturn(Mono.just(new AgentToolCallEntity()));
        when(toolCalls.save(any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        var approvalRequested = new AtomicBoolean();
        var toolStart = new AtomicReference<Map<String, Object>>();
        var toolResult = new AtomicReference<Map<String, Object>>();
        var completed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            @SuppressWarnings("unchecked")
            var data = (Map<String, Object>) invocation.getArgument(3);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.TOOL_APPROVAL_REQUIRED.equals(type)) {
                    approvalRequested.set(true);
                }
                if (AgentRunEvents.TOOL_START.equals(type)) {
                    toolStart.set(data);
                }
                if (AgentRunEvents.TOOL_RESULT.equals(type)) {
                    toolResult.set(data);
                }
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        verify(webTools).search(any(), any());
        assertThat(approvalRequested).isFalse();
        assertThat(run.getStatus()).isEqualTo("completed");
        assertThat(toolStart.get())
                .containsEntry("input", "{\"query\":\"Pudans\",\"count\":3}")
                .containsKey("startedAt");
        assertThat(toolResult.get())
                .containsEntry(
                        "result",
                        JsonUtils.objectToJson(Map.of("query", "Pudans", "results", List.of())))
                .containsKey("durationMs");

        var assistantMessage = ArgumentCaptor.forClass(AgentMessageEntity.class);
        verify(records).insertMessage(assistantMessage.capture());
        var persistedToolCalls = JsonUtils.jsonToObject(
                assistantMessage.getValue().getToolCallsJson(),
                new TypeReference<List<Map<String, Object>>>() {});
        assertThat(persistedToolCalls).hasSize(1);
        var persistedToolCall = persistedToolCalls.getFirst();
        assertThat(persistedToolCall)
                .containsEntry("id", WebTools.SEARCH + "-1")
                .containsEntry("name", WebTools.SEARCH)
                .containsEntry("input", Map.of("query", "Pudans", "count", 3))
                .containsEntry("state", "succeeded")
                .containsEntry(
                        "result",
                        JsonUtils.objectToJson(Map.of("query", "Pudans", "results", List.of())))
                .containsEntry("ext", Map.of("state", "succeeded"));
    }

    @Test
    void continuesToolRoundsWithoutAFixedLoopLimit() throws Exception {
        var context = context(List.of(WebTools.SEARCH));
        var run = givenBackend(context);
        when(webTools.searchSpecification()).thenReturn(specification(WebTools.SEARCH));
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(new LoopingToolModel(5));
        when(capabilities.isEnabled(WebTools.SEARCH)).thenReturn(Mono.just(true));
        when(webTools.search(any(), any())).thenReturn(Mono.just(Map.of("query", "Pudans", "results", List.of())));
        when(records.insertToolCall(any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(toolCalls.findById(any(UUID.class))).thenReturn(Mono.just(new AgentToolCallEntity()));
        when(toolCalls.save(any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        var completed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        verify(webTools, times(5)).search(any(), any());
        assertThat(run.getStatus()).isEqualTo("completed");
        assertThat(run.getErrorCode()).isNull();
    }

    @Test
    void enforcesRunBudgetAcrossToolRounds() throws Exception {
        var context = context(List.of(WebTools.SEARCH));
        var run = givenBackend(context);
        when(webTools.searchSpecification()).thenReturn(specification(WebTools.SEARCH));
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(new LoopingToolModel());
        when(capabilities.isEnabled(WebTools.SEARCH)).thenReturn(Mono.just(true));
        var searchCalls = new AtomicInteger();
        when(webTools.search(any(), any())).thenAnswer(invocation ->
                searchCalls.incrementAndGet() <= 2
                        ? Mono.just(Map.of("query", "Pudans", "results", List.of()))
                        : Mono.never());
        when(records.insertToolCall(any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(toolCalls.findById(any(UUID.class))).thenReturn(Mono.just(new AgentToolCallEntity()));
        when(toolCalls.save(any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        runtime.setRunTimeout(Duration.ofMillis(500));
        var failed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_FAILED.equals(type)) {
                    failed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(failed.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(searchCalls).hasValue(3);
        assertThat(run.getStatus()).isEqualTo("failed");
        assertThat(run.getErrorCode()).isEqualTo("agent-run-timeout");
    }

    @Test
    void executesAWebFetchToolWithoutApproval() throws Exception {
        var context = context(List.of(WebTools.FETCH));
        var run = givenBackend(context);
        when(webTools.fetchSpecification()).thenReturn(specification(WebTools.FETCH));
        when(modelFactory.create(any(), any(), any(), any()))
                .thenReturn(new WebToolModel(WebTools.FETCH, "{\"url\":\"https://example.com\"}"));
        when(capabilities.isEnabled(WebTools.FETCH)).thenReturn(Mono.just(true));
        when(webTools.fetch(any(), any()))
                .thenReturn(Mono.just(Map.of("url", "https://example.com", "title", "Example")));
        when(records.insertToolCall(any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(toolCalls.findById(any(UUID.class))).thenReturn(Mono.just(new AgentToolCallEntity()));
        when(toolCalls.save(any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        var approvalRequested = new AtomicBoolean();
        var completed = new CountDownLatch(1);
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.TOOL_APPROVAL_REQUIRED.equals(type)) {
                    approvalRequested.set(true);
                }
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        verify(webTools).fetch(any(), any());
        assertThat(approvalRequested).isFalse();
        assertThat(run.getStatus()).isEqualTo("completed");
    }

    @Test
    void reportsCachedTokensInTheCompletedUsage() throws Exception {
        var context = context();
        givenBackend(context);
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(new CachedTokenModel());
        var completed = new CountDownLatch(1);
        var completedData = new AtomicReference<Map<String, Object>>();
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            @SuppressWarnings("unchecked")
            var data = (Map<String, Object>) invocation.getArgument(3);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.RUN_COMPLETED.equals(type)) {
                    completedData.set(data);
                    completed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        @SuppressWarnings("unchecked")
        var usage = (Map<String, Object>) completedData.get().get("usage");
        assertThat(usage).containsEntry("cachedTokens", 40L);
    }

    @Test
    void rejectsAToolWithoutExecutingItAndFailsTheRun() throws Exception {
        var context = context(List.of(GenerateMediaTool.NAME));
        var run = givenBackend(context);
        when(modelFactory.create(any(), any(), any(), any())).thenReturn(new ApprovalModel());
        when(approvals.findFirstByRunIdAndToolCallIdAndStatus(any(), any(), any()))
                .thenReturn(Mono.empty());
        when(records.insertApproval(any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(records.insertToolCall(any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(toolCalls.findById(any(UUID.class))).thenReturn(Mono.just(new AgentToolCallEntity()));
        when(toolCalls.save(any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        var approvalRequested = new CountDownLatch(1);
        var failed = new CountDownLatch(1);
        var approvalId = new java.util.concurrent.atomic.AtomicReference<UUID>();
        when(events.publish(any(), any(), anyString(), any())).thenAnswer(invocation -> {
            var type = invocation.getArgument(2, String.class);
            @SuppressWarnings("unchecked")
            var data = (Map<String, Object>) invocation.getArgument(3);
            return Mono.fromRunnable(() -> {
                if (AgentRunEvents.TOOL_APPROVAL_REQUIRED.equals(type)) {
                    approvalId.set((UUID) data.get("approvalId"));
                    approvalRequested.countDown();
                }
                if (AgentRunEvents.RUN_FAILED.equals(type)) {
                    failed.countDown();
                }
            });
        });

        runtime.start(context).block();

        assertThat(approvalRequested.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(runtime.resume(context, approvalId.get(), false).block()).isTrue();
        assertThat(failed.await(5, TimeUnit.SECONDS)).isTrue();
        verify(mediaTool, never()).execute(any(), any());
        assertThat(run.getStatus()).isEqualTo("failed");
        assertThat(run.getErrorCode()).isEqualTo("agent-tools-denied");
    }

    private AgentRunEntity givenBackend(AgentRunContext context) {
        return givenBackend(context, route());
    }

    private AgentRunEntity givenBackend(AgentRunContext context, AgentModelRoute route) {
        var run = run(context.runId(), context.sessionId());
        var reservation = new AiQuotaReservation(
                UUID.randomUUID(),
                "user",
                context.ownerId(),
                null,
                context.runId(),
                null,
                BigDecimal.ONE,
                null,
                1,
                null,
                0,
                null,
                null,
                null,
                "reserved",
                "agent-run:" + context.runId(),
                null,
                null,
                null);
        when(routes.resolve(context.workspaceId(), context.modelId())).thenReturn(Mono.just(route));
        when(memoryContext.recall(anyString(), anyString(), anyString())).thenReturn(Mono.just(""));
        when(messages.findBySessionIdOrderByCreatedAtDesc(any(), any())).thenReturn(Flux.empty());
        lenient().when(memoryContext.record(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Mono.empty());
        when(pricing.quoteTokens(any(), any(), any()))
                .thenReturn(Mono.just(new AiPricing.PriceQuote(
                        null, "token", BigDecimal.ONE, BigDecimal.ONE, false)));
        when(quotas.reserve(any(), any(), any())).thenReturn(Mono.just(reservation));
        when(quotas.settle(any(), any(), anyInt(), anyInt())).thenReturn(Mono.just(reservation));
        when(runs.findById(context.runId())).thenReturn(Mono.just(run));
        when(records.updateRun(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        lenient().when(records.insertMessage(any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        lenient().when(usageRecords.recordTokens(any(), any(AiPricing.PriceQuote.class), anyInt()))
                .thenReturn(Mono.empty());
        return run;
    }

    private static AgentModelRoute route() {
        return route(java.util.Map.of());
    }

    private static AgentModelRoute route(java.util.Map<String, Object> capabilities) {
        var modelId = UUID.randomUUID();
        var channelId = UUID.randomUUID();
        var model = new cn.tolim.pudans.contract.ai.AiModel(
                modelId,
                "custom/model",
                "Custom",
                null,
                capabilities,
                32_000,
                393_216,
                java.util.Map.of(),
                "active",
                null,
                null);
        var channelModel = new cn.tolim.pudans.contract.ai.AiChannelModel(
                UUID.randomUUID(),
                channelId,
                modelId,
                "upstream-model",
                1,
                100,
                true,
                java.util.Map.of(),
                java.util.Map.of(),
                null,
                null);
        var channel = new cn.tolim.pudans.contract.ai.AiChannel(
                channelId,
                "workspace",
                "custom",
                "chat-completions",
                "https://api.example.com",
                null,
                true,
                java.util.Map.of(),
                "active",
                30_000,
                10,
                100,
                null,
                java.util.Map.of(),
                null,
                null);
        return new AgentModelRoute(model, channelModel, channel, java.util.Map.of("apiKey", "secret"));
    }

    private static AgentRunEntity run(UUID runId, UUID sessionId) {
        var run = new AgentRunEntity();
        run.setId(runId);
        run.setSessionId(sessionId);
        run.setStatus("queued");
        run.setCreatedAt(OffsetDateTime.now());
        return run;
    }

    private static ToolSpecification specification(String name) {
        return ToolSpecification.builder()
                .name(name)
                .description("test tool")
                .parameters(JsonObjectSchema.builder().build())
                .build();
    }

    private static AgentRunContext context() {
        return context(List.of());
    }

    private static AgentRunContext context(List<String> toolIds) {
        return context(toolIds, List.of());
    }

    private static AgentRunContext context(
            List<String> toolIds, List<AgentAttachment> attachments) {
        return context(toolIds, attachments, null);
    }

    private static AgentRunContext context(
            List<String> toolIds, List<AgentAttachment> attachments, AgentSkill skill) {
        return context(toolIds, attachments, skill, toolIds.isEmpty() ? "chat" : "work");
    }

    private static AgentRunContext context(
            List<String> toolIds, List<AgentAttachment> attachments, AgentSkill skill, String answerMode) {
        return new AgentRunContext(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                UUID.randomUUID(),
                answerMode,
                null,
                toolIds,
                Set.of("agent-user"),
                "hello",
                null,
                null,
                "",
                attachments,
                skill);
    }

    private static AgentRunContext contextWithProject(String projectContext) {
        return new AgentRunContext(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                UUID.randomUUID(),
                null,
                null,
                List.of(),
                Set.of("agent-user"),
                "hello",
                null,
                null,
                projectContext,
                List.of(),
                null);
    }

    private static final class CompletedModel implements StreamingChatModel {

        @Override
        public Flow.Publisher<ChatModelStreamingEvent> doChat(ChatRequest request) {
            return publisher(new PartialResponse("hello"), new CompleteResponse(ChatResponse.builder()
                    .aiMessage(AiMessage.builder()
                            .text("hello")
                            .thinking("model reasoning")
                            .build())
                    .tokenUsage(new TokenUsage(3, 2))
                    .build()));
        }
    }

    private static final class ReasoningModel implements StreamingChatModel {

        @Override
        public Flow.Publisher<ChatModelStreamingEvent> doChat(ChatRequest request) {
            return publisher(new PartialThinking("hidden reasoning"), new CompleteResponse(ChatResponse.builder()
                    .aiMessage(AiMessage.builder().text("hello").thinking("hidden reasoning").build())
                    .tokenUsage(new TokenUsage(3, 2))
                    .build()));
        }
    }

    private static final class CapturingModel implements StreamingChatModel {

        private final AtomicReference<ChatRequest> request = new AtomicReference<>();

        @Override
        public Flow.Publisher<ChatModelStreamingEvent> doChat(ChatRequest chatRequest) {
            request.set(chatRequest);
            return publisher(new CompleteResponse(ChatResponse.builder()
                    .aiMessage(AiMessage.builder().text("done").build())
                    .tokenUsage(new TokenUsage(3, 2))
                    .build()));
        }

        private ChatRequest request() {
            return request.get();
        }
    }

    private static final class CachedTokenModel implements StreamingChatModel {

        @Override
        public Flow.Publisher<ChatModelStreamingEvent> doChat(ChatRequest request) {
            var usage = OpenAiTokenUsage.builder()
                    .inputTokenCount(100)
                    .inputTokensDetails(OpenAiTokenUsage.InputTokensDetails.builder()
                            .cachedTokens(40)
                            .build())
                    .outputTokenCount(20)
                    .totalTokenCount(120)
                    .build();
            return publisher(new CompleteResponse(ChatResponse.builder()
                    .aiMessage(AiMessage.from("done"))
                    .tokenUsage(usage)
                    .build()));
        }
    }

    private static final class ApprovalModel implements StreamingChatModel {

        private final java.util.concurrent.atomic.AtomicInteger calls =
                new java.util.concurrent.atomic.AtomicInteger();

        @Override
        public Flow.Publisher<ChatModelStreamingEvent> doChat(ChatRequest request) {
            if (calls.getAndIncrement() == 0) {
                return publisher(new CompleteResponse(ChatResponse.builder()
                        .aiMessage(AiMessage.builder()
                                .toolExecutionRequests(List.of(ToolExecutionRequest.builder()
                                        .id("call-1")
                                        .name(GenerateMediaTool.NAME)
                                        .arguments("{\"media_type\":\"image\",\"model_id\":\"" + UUID.randomUUID()
                                                + "\",\"prompt\":\"a real prompt\"}")
                                        .build()))
                                .build())
                        .tokenUsage(new TokenUsage(3, 2))
                        .build()));
            }
            return publisher(new PartialResponse("done"), new CompleteResponse(ChatResponse.builder()
                    .aiMessage(AiMessage.from("done"))
                    .tokenUsage(new TokenUsage(4, 2))
                    .build()));
        }
    }

    private static final class WebToolModel implements StreamingChatModel {

        private final AtomicInteger calls = new AtomicInteger();

        private final String arguments;

        private final String toolName;

        private WebToolModel(String toolName, String arguments) {
            this.toolName = toolName;
            this.arguments = arguments;
        }

        @Override
        public Flow.Publisher<ChatModelStreamingEvent> doChat(ChatRequest request) {
            if (calls.getAndIncrement() == 0) {
                return publisher(new CompleteResponse(ChatResponse.builder()
                        .aiMessage(AiMessage.builder()
                                .toolExecutionRequests(List.of(ToolExecutionRequest.builder()
                                        .id(toolName + "-1")
                                        .name(toolName)
                                        .arguments(arguments)
                                        .build()))
                                .build())
                        .tokenUsage(new TokenUsage(3, 2))
                        .build()));
            }
            return publisher(new CompleteResponse(ChatResponse.builder()
                    .aiMessage(AiMessage.from("done"))
                    .tokenUsage(new TokenUsage(4, 2))
                    .build()));
        }
    }

    private static final class LoopingToolModel implements StreamingChatModel {

        private final int maxToolCalls;

        private final AtomicInteger calls = new AtomicInteger();

        private LoopingToolModel() {
            this(Integer.MAX_VALUE);
        }

        private LoopingToolModel(int maxToolCalls) {
            this.maxToolCalls = maxToolCalls;
        }

        @Override
        public Flow.Publisher<ChatModelStreamingEvent> doChat(ChatRequest request) {
            var call = calls.incrementAndGet();

            if (call > maxToolCalls) {
                return publisher(new CompleteResponse(ChatResponse.builder()
                        .aiMessage(AiMessage.from("done"))
                        .tokenUsage(new TokenUsage(4, 2))
                        .build()));
            }
            return publisher(new CompleteResponse(ChatResponse.builder()
                    .aiMessage(AiMessage.builder()
                            .toolExecutionRequests(List.of(ToolExecutionRequest.builder()
                                    .id("search-" + call)
                                    .name(WebTools.SEARCH)
                                    .arguments("{\"query\":\"Pudans\",\"count\":3}")
                                    .build()))
                            .build())
                    .tokenUsage(new TokenUsage(3, 2))
                    .build()));
        }
    }

    private static final class HangingModel implements StreamingChatModel {

        @Override
        public Flow.Publisher<ChatModelStreamingEvent> doChat(ChatRequest request) {
            return subscriber -> {};
        }
    }

    private static final class FailingModel implements StreamingChatModel {

        private final Throwable error;

        private FailingModel(Throwable error) {
            this.error = error;
        }

        @Override
        public Flow.Publisher<ChatModelStreamingEvent> doChat(ChatRequest request) {
            return subscriber -> {
                var publisher = new SubmissionPublisher<ChatModelStreamingEvent>();
                publisher.subscribe(subscriber);
                publisher.closeExceptionally(error);
            };
        }
    }

    private static final class DelayedModel implements StreamingChatModel {

        private final long delayMillis;

        private DelayedModel(long delayMillis) {
            this.delayMillis = delayMillis;
        }

        @Override
        public Flow.Publisher<ChatModelStreamingEvent> doChat(ChatRequest request) {
            return subscriber -> CompletableFuture.delayedExecutor(delayMillis, TimeUnit.MILLISECONDS)
                    .execute(() -> {
                        var publisher = new SubmissionPublisher<ChatModelStreamingEvent>();
                        publisher.subscribe(subscriber);
                        publisher.submit(new CompleteResponse(ChatResponse.builder()
                                .aiMessage(AiMessage.from("hello"))
                                .tokenUsage(new TokenUsage(3, 2))
                                .build()));
                        publisher.close();
                    });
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
