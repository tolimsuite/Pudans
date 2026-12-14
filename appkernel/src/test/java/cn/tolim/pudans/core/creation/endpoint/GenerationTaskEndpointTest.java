package cn.tolim.pudans.core.creation.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskAttemptView;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskEvent;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskFailurePage;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskFailureSummary;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskNoteRequest;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskPage;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskQuote;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskResultView;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskStartRequest;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskStatusView;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskSummary;
import cn.tolim.pudans.contract.creation.dto.PromptRiskCheckRequest;
import cn.tolim.pudans.contract.creation.dto.PromptRiskCheckResponse;
import cn.tolim.pudans.core.creation.task.GenerationTaskAudit;
import cn.tolim.pudans.core.creation.task.GenerationTaskEvents;
import cn.tolim.pudans.core.creation.task.GenerationTasks;
import cn.tolim.pudans.core.creation.task.PromptRiskChecker;
import cn.tolim.pudans.core.rbac.BuiltinEntities;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.utils.ReactiveRequestIdentity;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@ExtendWith(MockitoExtension.class)
class GenerationTaskEndpointTest {

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");

    private static final UUID TASK_ID = UUID.randomUUID();

    private static final UUID MODEL_ID = UUID.randomUUID();

    private static final RequestIdentity ALICE = new RequestIdentity("alice", "workspace-a");

    @Mock
    GenerationTasks tasks;

    @Mock
    GenerationTaskEvents events;

    @Mock
    ReactiveRequestIdentity identity;

    @Mock
    GenerationTaskAudit audits;

    @Mock
    PromptRiskChecker promptRiskChecker;

    private WebTestClient client;

    @BeforeEach
    void setUp() {
        var endpoint = new GenerationTaskEndpoint(tasks, events, identity, audits, promptRiskChecker);
        client = WebTestClient.bindToRouterFunction(endpoint.endpoint()).build();
    }

    @Test
    void listsEveryTaskForAdministrativeInspection() {
        var summary = summary(GenerationTask.Status.QUEUED);
        when(tasks.listAll(isNull(), eq(20)))
                .thenReturn(Mono.just(new GenerationTaskPage(List.of(summary), null)));

        client.get()
                .uri("/generationtasks/-/all?limit=20")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items[0].id")
                .isEqualTo(TASK_ID.toString());

        verify(tasks).listAll(isNull(), eq(20));
    }

    @Test
    void listsFailedTasksForTroubleshooting() {
        var summary = summary(GenerationTask.Status.FAILED);
        var failure = new GenerationTaskFailureSummary(summary, "供应商持续限流", "admin", NOW, "error-code");
        when(tasks.listFailed(isNull(), eq(20)))
                .thenReturn(Mono.just(new GenerationTaskFailurePage(List.of(failure), null)));

        client.get()
                .uri("/generationtasks/-/failed?limit=20")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items[0].task.id")
                .isEqualTo(TASK_ID.toString())
                .jsonPath("$.items[0].task.status")
                .isEqualTo("failed")
                .jsonPath("$.items[0].adminNote")
                .isEqualTo("供应商持续限流")
                .jsonPath("$.items[0].adminNoteSource")
                .isEqualTo("error-code");

        verify(tasks).listFailed(isNull(), eq(20));
    }

    @Test
    void updatesAFailedTaskNoteAndRecordsTheAdministrativeAction() {
        var summary = summary(GenerationTask.Status.FAILED);
        var failure = new GenerationTaskFailureSummary(
                summary, "复核供应商返回值", ALICE.ownerId(), NOW, "task");
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(tasks.updateNote(TASK_ID, "复核供应商返回值", ALICE.ownerId(), false))
                .thenReturn(Mono.just(failure));
        when(audits.record(
                        any(), eq("UPDATE_GENERATION_TASK_NOTE"), eq(summary), eq(true), anyMap()))
                .thenReturn(Mono.empty());

        client.put()
                .uri("/generationtasks/{name}/note", TASK_ID)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new GenerationTaskNoteRequest("复核供应商返回值", false))
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.adminNote")
                .isEqualTo("复核供应商返回值")
                .jsonPath("$.adminNoteUpdatedBy")
                .isEqualTo(ALICE.ownerId());

        var extra = ArgumentCaptor.forClass(Map.class);
        verify(audits).record(
                any(),
                eq("UPDATE_GENERATION_TASK_NOTE"),
                eq(summary),
                eq(true),
                extra.capture());
        assertThat(extra.getValue()).containsEntry("notePresent", true);
        assertThat(extra.getValue())
                .containsEntry("applyToSameError", false)
                .containsEntry("errorCode", "provider-failed")
                .containsEntry("adminNoteSource", "task");
    }

    @Test
    void updatesTheSharedErrorCodeNoteAndRecordsTheEffectiveSource() {
        var summary = summary(GenerationTask.Status.FAILED);
        var failure = new GenerationTaskFailureSummary(
                summary, "检查存储策略", ALICE.ownerId(), NOW, "error-code");
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(tasks.updateNote(TASK_ID, "检查存储策略", ALICE.ownerId(), true))
                .thenReturn(Mono.just(failure));
        when(audits.record(
                        any(), eq("UPDATE_GENERATION_TASK_NOTE"), eq(summary), eq(true), anyMap()))
                .thenReturn(Mono.empty());

        client.put()
                .uri("/generationtasks/{name}/note", TASK_ID)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new GenerationTaskNoteRequest("检查存储策略", true))
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.adminNote")
                .isEqualTo("检查存储策略")
                .jsonPath("$.adminNoteSource")
                .isEqualTo("error-code");

        var extra = ArgumentCaptor.forClass(Map.class);
        verify(audits).record(
                any(),
                eq("UPDATE_GENERATION_TASK_NOTE"),
                eq(summary),
                eq(true),
                extra.capture());
        assertThat(extra.getValue())
                .containsEntry("applyToSameError", true)
                .containsEntry("errorCode", "provider-failed")
                .containsEntry("notePresent", true)
                .containsEntry("adminNoteSource", "error-code");
    }

    @Test
    void defaultsApplyToSameErrorToFalseForLegacyNoteRequests() {
        var summary = summary(GenerationTask.Status.FAILED);
        var failure = new GenerationTaskFailureSummary(
                summary, "旧客户端备注", ALICE.ownerId(), NOW, "task");
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(tasks.updateNote(TASK_ID, "旧客户端备注", ALICE.ownerId(), false))
                .thenReturn(Mono.just(failure));
        when(audits.record(
                        any(), eq("UPDATE_GENERATION_TASK_NOTE"), eq(summary), eq(true), anyMap()))
                .thenReturn(Mono.empty());

        client.put()
                .uri("/generationtasks/{name}/note", TASK_ID)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("note", "旧客户端备注"))
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.adminNoteSource")
                .isEqualTo("task");

        verify(tasks).updateNote(TASK_ID, "旧客户端备注", ALICE.ownerId(), false);
    }

    @Test
    void rejectsAnEmptyNoteBodyBeforeResolvingTheIdentity() {
        client.put()
                .uri("/generationtasks/{name}/note", TASK_ID)
                .contentType(MediaType.APPLICATION_JSON)
                .exchange()
                .expectStatus()
                .isBadRequest();

        verifyNoInteractions(identity, tasks, audits);
    }

    @Test
    void forceCancelsATaskAndRecordsTheAdministrativeAction() {
        var summary = summary(GenerationTask.Status.CANCELLED);
        when(tasks.forceCancel(TASK_ID)).thenReturn(Mono.just(summary));
        when(audits.record(any(), eq("FORCE_CANCEL_GENERATION_TASK"), eq(summary), eq(true), anyMap()))
                .thenReturn(Mono.empty());

        client.post()
                .uri("/generationtasks/{id}/force-cancel", TASK_ID)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.status")
                .isEqualTo("cancelled");

        verify(tasks).forceCancel(TASK_ID);
    }

    @Test
    void startsANewTaskAndRecordsTheIdempotentRequest() {
        var summary = summary(GenerationTask.Status.QUEUED);
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(identity.roles()).thenReturn(Mono.just(Set.of()));
        when(tasks.start(
                        eq(ALICE),
                        eq(Set.of()),
                        any(GenerationTaskStartRequest.class),
                        eq("request-1")))
                .thenReturn(Mono.just(new GenerationTasks.StartResult(summary, true)));
        when(audits.record(any(), eq("START_GENERATION_TASK"), eq(summary), eq(true), anyMap()))
                .thenReturn(Mono.empty());

        client.post()
                .uri("/generationtasks/-/start")
                .header("Idempotency-Key", "request-1")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(startRequest())
                .exchange()
                .expectStatus()
                .isCreated()
                .expectBody()
                .jsonPath("$.id")
                .isEqualTo(TASK_ID.toString())
                .jsonPath("$.status")
                .isEqualTo("queued");

        var extra = ArgumentCaptor.forClass(Map.class);
        verify(audits).record(
                any(),
                eq("START_GENERATION_TASK"),
                eq(summary),
                eq(true),
                extra.capture());
        assertThat(extra.getValue()).containsEntry("replayed", false);
    }

    @Test
    void returnsTheExistingTaskWhenIdempotencyReplays() {
        var summary = summary(GenerationTask.Status.QUEUED);
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(identity.roles()).thenReturn(Mono.just(Set.of()));
        when(tasks.start(
                        eq(ALICE),
                        eq(Set.of()),
                        any(GenerationTaskStartRequest.class),
                        eq("request-1")))
                .thenReturn(Mono.just(new GenerationTasks.StartResult(summary, false)));
        when(audits.record(any(), eq("START_GENERATION_TASK"), eq(summary), eq(true), anyMap()))
                .thenReturn(Mono.empty());

        client.post()
                .uri("/generationtasks/-/start")
                .header("Idempotency-Key", "request-1")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(startRequest())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.id")
                .isEqualTo(TASK_ID.toString());

        var extra = ArgumentCaptor.forClass(Map.class);
        verify(audits).record(
                any(),
                eq("START_GENERATION_TASK"),
                eq(summary),
                eq(true),
                extra.capture());
        assertThat(extra.getValue()).containsEntry("replayed", true);
    }

    @Test
    void rejectsAnEmptyStartBodyBeforeResolvingTheIdentity() {
        client.post()
                .uri("/generationtasks/-/start")
                .contentType(MediaType.APPLICATION_JSON)
                .exchange()
                .expectStatus()
                .isBadRequest();

        verifyNoInteractions(identity, tasks, audits);
    }

    @Test
    void rejectsAClientSuppliedQuotaReservationBeforeResolvingTheIdentity() {
        client.post()
                .uri("/generationtasks/-/start")
                .header("Idempotency-Key", "request-1")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(startRequest(UUID.randomUUID()))
                .exchange()
                .expectStatus()
                .isBadRequest();

        verifyNoInteractions(identity, tasks, audits);
    }

    @Test
    void quotesAValidatedRequestWithoutAuditingOrStartingATask() {
        var quote = new GenerationTaskQuote(
                UUID.randomUUID(),
                "unit_credit",
                MODEL_ID,
                "image",
                "text",
                "credits",
                new BigDecimal("3.5"),
                "image",
                BigDecimal.ONE,
                Map.of("request", BigDecimal.ONE, "image", BigDecimal.ONE),
                BigDecimal.ONE,
                false);
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(tasks.quote(eq(ALICE), any(GenerationTaskStartRequest.class)))
                .thenReturn(Mono.just(quote));

        client.post()
                .uri("/generationtasks/-/quote")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(startRequest())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.modelId")
                .isEqualTo(MODEL_ID.toString())
                .jsonPath("$.currency")
                .isEqualTo("credits")
                .jsonPath("$.credits")
                .isEqualTo(3.5)
                .jsonPath("$.unit")
                .isEqualTo("image")
                .jsonPath("$.usage.image")
                .isEqualTo(1);

        verify(tasks).quote(eq(ALICE), any(GenerationTaskStartRequest.class));
        verifyNoInteractions(audits);
    }

    @Test
    void rejectsAClientQuotaReservationForAQuoteBeforeResolvingTheIdentity() {
        client.post()
                .uri("/generationtasks/-/quote")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(startRequest(UUID.randomUUID()))
                .exchange()
                .expectStatus()
                .isBadRequest();

        verifyNoInteractions(identity, tasks, audits);
    }

    @Test
    void rejectsAnEmptyQuoteBodyBeforeResolvingTheIdentity() {
        client.post()
                .uri("/generationtasks/-/quote")
                .contentType(MediaType.APPLICATION_JSON)
                .exchange()
                .expectStatus()
                .isBadRequest();

        verifyNoInteractions(identity, tasks, audits);
    }

    @Test
    void checksPromptRiskWithoutCreatingATaskOrReservingQuota() {
        var response = new PromptRiskCheckResponse(
                PromptRiskCheckResponse.Decision.WARNING,
                List.of("sexual"),
                List.of(new PromptRiskCheckResponse.Span("sexual", "sexual-explicit", 0, 2, "全裸")),
                List.of("命中「露骨性内容、裸露、性暗示」风险类别"),
                List.of("使用合规、非露骨的服饰、姿态与场景描述。"),
                "prompt-hash",
                UUID.randomUUID(),
                NOW.plusSeconds(120),
                "2026.12.14.1");
        when(promptRiskChecker.check(any(PromptRiskCheckRequest.class))).thenReturn(response);

        client.post()
                .uri("/generationtasks/-/prompt-check")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new PromptRiskCheckRequest(
                        "全裸人体写真", "image", "text", MODEL_ID.toString(), "dashscope"))
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.decision")
                .isEqualTo("warning")
                .jsonPath("$.categories[0]")
                .isEqualTo("sexual")
                .jsonPath("$.spans[0].text")
                .isEqualTo("全裸")
                .jsonPath("$.promptHash")
                .isEqualTo("prompt-hash")
                .jsonPath("$.ruleVersion")
                .isEqualTo("2026.12.14.1");

        verify(promptRiskChecker).check(any(PromptRiskCheckRequest.class));
        verifyNoInteractions(identity, tasks, audits);
    }

    @Test
    void rejectsAnEmptyPromptCheckBodyWithoutRunningTheChecker() {
        client.post()
                .uri("/generationtasks/-/prompt-check")
                .contentType(MediaType.APPLICATION_JSON)
                .exchange()
                .expectStatus()
                .isBadRequest();

        verifyNoInteractions(identity, tasks, audits, promptRiskChecker);
    }

    @Test
    void listsMineWithTheRequestedCursorAndLimit() {
        var page = new GenerationTaskPage(List.of(summary(GenerationTask.Status.QUEUED)), "next");
        var before = NOW.minusSeconds(30);
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(tasks.mine(ALICE, null, before, 5)).thenReturn(Mono.just(page));

        client.get()
                .uri(uri -> uri.path("/generationtasks/-/mine")
                        .queryParam("before", before.toString())
                        .queryParam("limit", 5)
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items[0].id")
                .isEqualTo(TASK_ID.toString())
                .jsonPath("$.nextCursor")
                .isEqualTo("next");

        verify(tasks).mine(ALICE, null, before, 5);
    }

    @Test
    void listsMineForASingleSession() {
        var sessionId = UUID.randomUUID();
        var page = new GenerationTaskPage(List.of(summary(GenerationTask.Status.QUEUED, sessionId)), null);
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(tasks.mine(ALICE, sessionId, null, 20)).thenReturn(Mono.just(page));

        client.get()
                .uri(uri -> uri.path("/generationtasks/-/mine")
                        .queryParam("sessionId", sessionId)
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items[0].sessionId")
                .isEqualTo(sessionId.toString());

        verify(tasks).mine(ALICE, sessionId, null, 20);
    }

    @Test
    void rejectsMalformedListParameters() {
        client.get()
                .uri("/generationtasks/-/mine?before=yesterday")
                .exchange()
                .expectStatus()
                .isBadRequest();
        client.get()
                .uri("/generationtasks/-/mine?limit=all")
                .exchange()
                .expectStatus()
                .isBadRequest();
        client.get()
                .uri("/generationtasks/-/mine?sessionId=not-a-uuid")
                .exchange()
                .expectStatus()
                .isBadRequest();

        verifyNoInteractions(identity, tasks);
    }

    @Test
    void treatsMalformedTaskNamesAsMissing() {
        client.get()
                .uri("/generationtasks/not-a-uuid/status")
                .exchange()
                .expectStatus()
                .isNotFound();

        verifyNoInteractions(identity, tasks);
    }

    @Test
    void returnsStatusWithAttempts() {
        var task = task(GenerationTask.Status.PROVIDER_RUNNING);
        var attempt = new GenerationTaskAttemptView(
                UUID.randomUUID(),
                1,
                UUID.randomUUID(),
                MODEL_ID,
                "provider-task-1",
                "provider-request-1",
                GenerationTask.AttemptStatus.RUNNING,
                null,
                null,
                NOW,
                null);
        var view = new GenerationTaskStatusView(
                summary(task.status()),
                null,
                null,
                null,
                null,
                null,
                null,
                task.settings(),
                task.inputAssetIds(),
                List.of(attempt));
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(identity.roles()).thenReturn(Mono.just(Set.of("normal-role")));
        when(tasks.status(ALICE, TASK_ID)).thenReturn(Mono.just(view));

        client.get()
                .uri("/generationtasks/{name}/status", TASK_ID)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.task.id")
                .isEqualTo(TASK_ID.toString())
                .jsonPath("$.attempts[0].providerTaskId")
                .isEqualTo("provider-task-1");
    }

    @Test
    void returnsTheArchivedResultView() {
        var result = new GenerationTaskResultView(
                TASK_ID,
                "succeeded",
                List.of(),
                List.of(new GenerationTaskResultView.ArchivedResult(
                        "file-1", "result.png", "image/png", 3L, "image")),
                "registration-pending",
                "结果已归档为 StorageFile，逻辑资产登记尚未完成。",
                NOW);
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(identity.roles()).thenReturn(Mono.just(Set.of("normal-role")));
        when(tasks.result(ALICE, TASK_ID)).thenReturn(Mono.just(result));

        client.get()
                .uri("/generationtasks/{name}/result", TASK_ID)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.registrationState")
                .isEqualTo("registration-pending")
                .jsonPath("$.storageFiles[0].fileId")
                .isEqualTo("file-1");
    }

    @Test
    void returnsBatchResultsAsAnArray() {
        var result = new GenerationTaskResultView(
                TASK_ID,
                "succeeded",
                List.of(),
                List.of(),
                "not-archived",
                "任务成功但没有可用的归档结果。",
                NOW);
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(tasks.results(ALICE, List.of(TASK_ID))).thenReturn(Mono.just(List.of(result)));

        client.get()
                .uri("/generationtasks/-/results?ids=" + TASK_ID)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$[0].taskId")
                .isEqualTo(TASK_ID.toString());

        verify(tasks).results(ALICE, List.of(TASK_ID));
    }

    @Test
    void rejectsBatchResultsWithoutIds() {
        client.get()
                .uri("/generationtasks/-/results")
                .exchange()
                .expectStatus()
                .isBadRequest();

        verifyNoInteractions(identity, tasks);
    }

    @Test
    void rejectsBatchResultsAboveTheLimit() {
        var ids = java.util.stream.IntStream.range(0, 51)
                .mapToObj(ignored -> UUID.randomUUID().toString())
                .collect(java.util.stream.Collectors.joining(","));

        client.get()
                .uri("/generationtasks/-/results?ids=" + ids)
                .exchange()
                .expectStatus()
                .isBadRequest();

        verifyNoInteractions(identity, tasks);
    }

    @Test
    void rejectsMalformedBatchResultId() {
        client.get()
                .uri("/generationtasks/-/results?ids=not-a-uuid")
                .exchange()
                .expectStatus()
                .isBadRequest();

        verifyNoInteractions(identity, tasks);
    }

    @Test
    void returnsStatusForPlatformAdministratorsAcrossWorkspaces() {
        var task = task(GenerationTask.Status.SUCCEEDED);
        var view = new GenerationTaskStatusView(
                summary(task.status()),
                null,
                null,
                null,
                null,
                null,
                null,
                task.settings(),
                task.inputAssetIds(),
                List.of());
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(identity.roles()).thenReturn(Mono.just(Set.of(BuiltinEntities.SYSTEM_ADMIN_ROLE)));
        when(tasks.statusAny(TASK_ID)).thenReturn(Mono.just(view));

        client.get()
                .uri("/generationtasks/{name}/status", TASK_ID)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.task.id")
                .isEqualTo(TASK_ID.toString());

        verify(tasks).statusAny(TASK_ID);
        verify(tasks, never()).status(any(), any());
    }

    @Test
    void returnsResultForPlatformAdministratorsAcrossWorkspaces() {
        var result = new GenerationTaskResultView(
                TASK_ID,
                "succeeded",
                List.of(),
                List.of(),
                "not-archived",
                "任务成功但没有可用的归档结果。",
                NOW);
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(identity.roles()).thenReturn(Mono.just(Set.of(BuiltinEntities.SYSTEM_ADMIN_ROLE)));
        when(tasks.resultAny(TASK_ID)).thenReturn(Mono.just(result));

        client.get()
                .uri("/generationtasks/{name}/result", TASK_ID)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.registrationState")
                .isEqualTo("not-archived");

        verify(tasks).resultAny(TASK_ID);
        verify(tasks, never()).result(any(), any());
    }

    @Test
    void cancelsAndAuditsTheTask() {
        var summary = summary(GenerationTask.Status.CANCELLED);
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(tasks.cancel(ALICE, TASK_ID)).thenReturn(Mono.just(summary));
        when(audits.record(any(), eq("CANCEL_GENERATION_TASK"), eq(summary), eq(true), anyMap()))
                .thenReturn(Mono.empty());

        client.post()
                .uri("/generationtasks/{name}/cancel", TASK_ID)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.status")
                .isEqualTo("cancelled");

        verify(audits).record(
                any(), eq("CANCEL_GENERATION_TASK"), eq(summary), eq(true), anyMap());
    }

    @Test
    void retriesAndAuditsTheProviderState() {
        var summary = summary(GenerationTask.Status.RETRY_QUEUED);
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(identity.roles()).thenReturn(Mono.just(Set.of()));
        when(tasks.retry(ALICE, Set.of(), TASK_ID)).thenReturn(Mono.just(summary));
        when(audits.record(any(), eq("RETRY_GENERATION_TASK"), eq(summary), eq(true), anyMap()))
                .thenReturn(Mono.empty());

        client.post()
                .uri("/generationtasks/{name}/-/retry", TASK_ID)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.status")
                .isEqualTo("retry_queued");

        var extra = ArgumentCaptor.forClass(Map.class);
        verify(audits).record(
                any(),
                eq("RETRY_GENERATION_TASK"),
                eq(summary),
                eq(true),
                extra.capture());
        assertThat(extra.getValue()).containsEntry("providerRequestSent", true);
    }

    @Test
    void streamsReplayedEventsWithTheRedisId() {
        var task = task(GenerationTask.Status.SUCCEEDED);
        var event = new GenerationTaskEvent(
                "1700000000000-0",
                3,
                null,
                null,
                GenerationTaskEvents.TASK_RESULT,
                Map.of("taskId", TASK_ID, "status", "succeeded"),
                NOW);
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(tasks.requireOwned(ALICE, TASK_ID)).thenReturn(Mono.just(task));
        when(events.stream(task, "1600000000000-0")).thenReturn(Flux.just(event));

        client.get()
                .uri("/generationtasks/{name}/events", TASK_ID)
                .header("Last-Event-ID", "1600000000000-0")
                .accept(MediaType.TEXT_EVENT_STREAM)
                .exchange()
                .expectStatus()
                .isOk()
                .expectHeader()
                .contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM)
                .expectHeader()
                .valueEquals("Cache-Control", "no-cache")
                .expectBody(String.class)
                .value(body -> assertThat(body)
                        .contains("id:1700000000000-0")
                        .contains("event:task.result")
                        .contains("\"type\":\"task.result\""));
    }

    @Test
    void rejectsAMalformedLastEventIdBeforeResolvingTheIdentity() {
        client.get()
                .uri("/generationtasks/{name}/events", TASK_ID)
                .header("Last-Event-ID", "not-a-stream-id")
                .exchange()
                .expectStatus()
                .isBadRequest();

        verifyNoInteractions(identity, tasks, events);
    }

    @Test
    void omitsSseIdsFromFallbackEvents() {
        var task = task(GenerationTask.Status.SUCCEEDED);
        var event = new GenerationTaskEvent(
                "fallback-" + TASK_ID + "-succeeded-1",
                0,
                null,
                null,
                GenerationTaskEvents.TASK_RESULT,
                Map.of("taskId", TASK_ID, "fallback", true),
                NOW);
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(tasks.requireOwned(ALICE, TASK_ID)).thenReturn(Mono.just(task));
        when(events.stream(task, null)).thenReturn(Flux.just(event));

        client.get()
                .uri("/generationtasks/{name}/events", TASK_ID)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .value(body -> assertThat(body)
                        .contains("event:task.result")
                        .doesNotContain("id:fallback-"));
    }

    @Test
    void hidesEventsForTasksOutsideTheCurrentOwner() {
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(tasks.requireOwned(ALICE, TASK_ID)).thenReturn(Mono.error(new ApiException(
                HttpStatus.NOT_FOUND, "generation-task-not-found", "生成任务不存在。")));

        client.get()
                .uri("/generationtasks/{name}/events", TASK_ID)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .exchange()
                .expectStatus()
                .isNotFound();

        verify(events, never()).stream(any(), any());
    }

    private static GenerationTaskStartRequest startRequest() {
        return startRequest(null);
    }

    private static GenerationTaskStartRequest startRequest(UUID quotaReservationId) {
        return new GenerationTaskStartRequest(
                "image",
                "text",
                MODEL_ID,
                "prompt",
                Map.of("ratio", "1:1"),
                List.of(),
                null,
                null,
                null,
                null,
                quotaReservationId);
    }

    private static GenerationTask task(GenerationTask.Status status) {
        return task(status, null);
    }

    private static GenerationTask task(GenerationTask.Status status, UUID sessionId) {
        return new GenerationTask(
                TASK_ID,
                ALICE.ownerId(),
                ALICE.workspaceId(),
                sessionId,
                null,
                null,
                null,
                GenerationTask.MediaType.IMAGE,
                GenerationTask.Operation.TEXT,
                MODEL_ID,
                "prompt",
                Map.of("ratio", "1:1"),
                List.of(),
                status,
                status != GenerationTask.Status.QUEUED,
                status == GenerationTask.Status.PROVIDER_RUNNING ? "provider-task-1" : null,
                List.of(),
                status == GenerationTask.Status.FAILED ? "provider-failed" : null,
                status == GenerationTask.Status.FAILED ? "provider failed" : null,
                null,
                "idempotency",
                NOW,
                status == GenerationTask.Status.QUEUED ? null : NOW,
                status.terminal() ? NOW : null);
    }

    private static GenerationTaskSummary summary(GenerationTask.Status status) {
        return summary(status, null);
    }

    private static GenerationTaskSummary summary(GenerationTask.Status status, UUID sessionId) {
        var task = task(status, sessionId);
        return new GenerationTaskSummary(
                task.id(),
                task.ownerId(),
                null,
                task.workspaceId(),
                null,
                task.sessionId(),
                task.mediaType().getCode(),
                task.operation().getCode(),
                task.modelId(),
                null,
                task.prompt(),
                task.status(),
                task.providerRequestSent(),
                task.resultAssetIds(),
                task.errorCode(),
                task.errorMessage(),
                task.createdAt(),
                task.startedAt(),
                task.finishedAt());
    }
}
