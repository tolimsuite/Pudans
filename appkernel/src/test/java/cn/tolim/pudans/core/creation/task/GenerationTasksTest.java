package cn.tolim.pudans.core.creation.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.creation.Asset;
import cn.tolim.pudans.contract.creation.GenerationErrorNote;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.contract.creation.Template;
import cn.tolim.pudans.contract.creation.GenerationTaskNote;
import cn.tolim.pudans.contract.creation.VoiceProfile;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskResultView;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskStartRequest;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskSummary;
import cn.tolim.pudans.contract.storage.StorageFile;
import cn.tolim.pudans.contract.ai.AiQuotaReservation;
import cn.tolim.pudans.contract.user.User;
import cn.tolim.pudans.core.ai.catalog.AiCapabilities;
import cn.tolim.pudans.core.ai.quota.AiPricing;
import cn.tolim.pudans.core.ai.quota.AiQuotas;
import cn.tolim.pudans.core.creation.content.Voices;
import cn.tolim.pudans.core.creation.provider.GenerationModelCatalog;
import cn.tolim.pudans.core.creation.provider.GenerationModelProfile;
import cn.tolim.pudans.core.creation.provider.MediaGenerationGateway;
import cn.tolim.pudans.core.creation.provider.MediaGenerationGateways;
import cn.tolim.pudans.core.creation.provider.ProviderFailureClassifier;
import cn.tolim.pudans.core.rbac.permission.PermissionDirectory;
import cn.tolim.pudans.core.storage.FileRecords;
import cn.tolim.pudans.core.user.Accounts;
import cn.tolim.pudans.extension.contract.ListResult;
import cn.tolim.pudans.extension.contract.Metadata;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.properties.CreationProperties;
import cn.tolim.pudans.infra.r2dbc.agent.AgentRunRepository;
import cn.tolim.pudans.infra.r2dbc.agent.AgentSessionEntity;
import cn.tolim.pudans.infra.r2dbc.agent.AgentSessionRepository;
import cn.tolim.pudans.infra.r2dbc.creation.AssetRepository;
import cn.tolim.pudans.infra.r2dbc.creation.GenerationTaskStore;
import cn.tolim.pudans.infra.r2dbc.creation.TemplateRepository;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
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
import org.springframework.http.HttpStatus;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class GenerationTasksTest {

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");

    private static final RequestIdentity ALICE = new RequestIdentity("alice", "workspace-a");

    private static final UUID MODEL_ID = UUID.randomUUID();

    private static final UUID RESERVATION_ID = UUID.randomUUID();

    private static final UUID RETRY_RESERVATION_ID = UUID.randomUUID();

    private static final UUID RESERVATION_TASK_ID = UUID.randomUUID();

    private static final UUID AGENT_SESSION_ID = UUID.randomUUID();

    private static final UUID AGENT_RUN_ID = UUID.randomUUID();

    @Mock
    GenerationTaskStore store;

    @Mock
    AiTaskQueue queue;

    @Mock
    ObjectProvider<GenerationModelCatalog> catalogs;

    @Mock
    GenerationModelCatalog catalog;

    @Mock
    AiCapabilities capabilities;

    @Mock
    MediaGenerationGateways gateways;

    @Mock
    MediaGenerationGateway gateway;

    @Mock
    GenerationTaskEvents events;

    @Mock
    GenerationTaskCancellations cancellations;

    @Mock
    GenerationSensitivePromptGuard sensitivePromptGuard;

    @Mock
    TemplateRepository templateRepository;

    @Mock
    FileRecords fileRecords;

    @Mock
    AiPricing pricing;

    @Mock
    AiQuotas quotas;

    @Mock
    AssetRepository assets;

    @Mock
    Voices voices;

    @Mock
    Accounts accounts;

    @Mock
    GenerationTaskAudit audit;

    @Mock
    AgentSessionRepository agentSessions;

    @Mock
    AgentRunRepository agentRuns;

    @Mock
    PermissionDirectory permissions;

    @Mock
    AiTaskRetryQueue retryQueue;

    private CreationProperties properties;

    private GenerationTasks tasks;

    @BeforeEach
    void setUp() {
        properties = new CreationProperties();
        tasks = new GenerationTasks(
                store,
                queue,
                catalogs,
                capabilities,
                gateways,
                events,
                cancellations,
                sensitivePromptGuard,
                templateRepository,
                fileRecords,
                pricing,
                quotas,
                assets,
                voices,
                accounts,
                audit,
                agentSessions,
                agentRuns,
                permissions,
                properties,
                retryQueue);
        tasks.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
        lenient().when(capabilities.isEnabled(anyString())).thenReturn(Mono.just(true));
        lenient()
                .when(sensitivePromptGuard.blocked(any(), any(), anyString()))
                .thenReturn(Mono.just(false));
        lenient().when(store.listAttempts(any())).thenReturn(Flux.empty());
        lenient().when(store.listAttempts(any())).thenReturn(Flux.empty());
        lenient().when(store.countActiveByOwner(anyString(), anyString())).thenReturn(Mono.just(0L));
        lenient().when(retryQueue.schedule(any(), any())).thenReturn(Mono.empty());
        lenient().when(accounts.getUser(anyString())).thenReturn(Mono.empty());
        lenient()
                .when(permissions.catalog())
                .thenReturn(Mono.just(new PermissionDirectory.PermissionCatalog(
                        List.of(workspace("workspace-a", "工作区 A"), workspace("workspace-b", "工作区 B")),
                        Map.of())));
    }

    @Test
    void rejectsAQuoteWhenTheMediaCapabilityIsDisabled() {
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(capabilities.isEnabled("image")).thenReturn(Mono.just(false));

        StepVerifier.create(tasks.quote(ALICE, request()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("ai-capability-disabled");
                        }))
                .verify();

        verify(catalog, never()).resolve(any(), any());
        verify(pricing, never()).quoteMedia(any(), any(), any());
    }

    @Test
    void returnsTheExistingTaskForARepeatedIdempotencyKeyWithoutLoadingTheModel() {
        var existing = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.QUEUED,
                false,
                null);
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.just(existing));

        StepVerifier.create(tasks.start(ALICE, request(), "request-1"))
                .assertNext(result -> {
                    assertThat(result.created()).isFalse();
                    assertThat(result.task().id()).isEqualTo(existing.id());
                })
                .verifyComplete();

        verify(catalogs, never()).getIfAvailable();
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void rejectsAnIdempotencyReplayFromAnotherOwner() {
        var existing = task(
                UUID.randomUUID(),
                "bob",
                "workspace-a",
                GenerationTask.Status.QUEUED,
                false,
                null);
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.just(existing));

        StepVerifier.create(tasks.start(ALICE, request(), "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("generation-idempotency-key-conflict");
                        }))
                .verify();
    }

    @Test
    void rejectsAStartWhenTheOwnerAlreadyHasTheMaximumActiveTasks() {
        properties.setMaxActiveTasksPerUser(1);
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(store.countActiveByOwner("alice", "workspace-a")).thenReturn(Mono.just(1L));

        StepVerifier.create(tasks.start(ALICE, request(), "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(429);
                            assertThat(api.getCode()).isEqualTo("generation-user-active-limit");
                        }))
                .verify();

        verifyNoInteractions(catalogs, quotas, queue);
    }

    @Test
    void rejectsAQuoteWhenTheAgentSessionBelongsToAnotherOwner() {
        when(agentSessions.findByIdAndOwnerIdAndWorkspaceId(
                        AGENT_SESSION_ID, "alice", "workspace-a"))
                .thenReturn(Mono.empty());

        StepVerifier.create(tasks.quote(ALICE, agentRequest(AGENT_SESSION_ID, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-agent-session-not-found");
                        }))
                .verify();

        verify(catalogs, never()).getIfAvailable();
    }

    @Test
    void rejectsAQuoteWhenTheAgentRunDoesNotBelongToTheSession() {
        when(agentSessions.findByIdAndOwnerIdAndWorkspaceId(
                        AGENT_SESSION_ID, "alice", "workspace-a"))
                .thenReturn(Mono.just(new AgentSessionEntity()));
        when(agentRuns.findByIdAndSessionId(AGENT_RUN_ID, AGENT_SESSION_ID))
                .thenReturn(Mono.empty());

        StepVerifier.create(tasks.quote(ALICE, agentRequest(AGENT_SESSION_ID, AGENT_RUN_ID)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-agent-run-not-found");
                        }))
                .verify();

        verify(catalogs, never()).getIfAvailable();
    }

    @Test
    void rejectsAQuoteWithARunButNoSessionWithoutTouchingTheDatabase() {
        StepVerifier.create(tasks.quote(ALICE, agentRequest(null, AGENT_RUN_ID)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-agent-session-required");
                        }))
                .verify();

        verifyNoInteractions(agentSessions, agentRuns, catalogs);
    }

    @Test
    void rejectsAStartWithAForeignAgentSessionBeforeReservingOrInserting() {
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(agentSessions.findByIdAndOwnerIdAndWorkspaceId(
                        AGENT_SESSION_ID, "alice", "workspace-a"))
                .thenReturn(Mono.empty());

        StepVerifier.create(tasks.start(
                        ALICE, agentRequest(AGENT_SESSION_ID, AGENT_RUN_ID), "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-agent-session-not-found");
                        }))
                .verify();

        verifyNoInteractions(quotas, gateways, gateway, pricing, events);
        verify(store, never()).insertIfAbsent(any(), anyInt());
    }

    @Test
    void failsExplicitlyWhenNoModelCatalogIsConfigured() {
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(null);

        StepVerifier.create(tasks.start(ALICE, request(), "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(503);
                            assertThat(api.getCode()).isEqualTo("generation-model-catalog-not-configured");
                        }))
                .verify();
    }

    @Test
    void failsWhenTheResolvedModelIsUnavailableWithoutQuotingOrReserving() {
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.empty());

        StepVerifier.create(tasks.start(ALICE, request(), "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(503);
                            assertThat(api.getCode()).isEqualTo("generation-model-not-configured");
                        }))
                .verify();

        verifyNoInteractions(gateways, gateway, pricing, quotas, events);
        verify(store, never()).insertIfAbsent(any(), anyInt());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void failsExplicitlyWhenTheResolvedProviderHasNoGateway() {
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(Map.of());
        when(catalog.validate(any(), any(), any(), any(), any(), anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.empty());

        StepVerifier.create(tasks.start(ALICE, request(), "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(503);
                            assertThat(api.getCode()).isEqualTo("generation-provider-not-configured");
                        }))
                .verify();

        verify(store, never()).insertIfAbsent(any(), anyInt());
    }

    @Test
    void rejectsTheMediaTypeOutsideTheModelProfileBeforeResolvingTheProvider() {
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));

        StepVerifier.create(tasks.start(
                        ALICE,
                        request("audio", "text", Map.of("duration", 6), List.of()),
                        "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-model-media-type-unsupported");
                        }))
                .verify();

        verifyNoInteractions(gateways, gateway, pricing, quotas);
        verify(store, never()).insertIfAbsent(any(), anyInt());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void rejectsTheModeOutsideTheModelProfileWithoutQuoteOrReservation() {
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(Map.of());
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.FRAME),
                        any(),
                        any(),
                        anyList()))
                .thenReturn(Mono.error(new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "generation-model-mode-unsupported",
                        "当前模型不支持所选生成模式。")));

        StepVerifier.create(tasks.start(
                        ALICE,
                        request(
                                "image",
                                "frame",
                                Map.of(),
                                List.of("asset-1", "asset-2")),
                        "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-model-mode-unsupported");
                        }))
                .verify();

        verifyNoInteractions(gateways, gateway, pricing, quotas);
        verify(store, never()).insertIfAbsent(any(), anyInt());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void rejectsInvalidParametersBeforeQuoteReservationInsertOrQueue() {
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(Map.of("ratio", "2:1"));
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        any(),
                        anyList()))
                .thenReturn(Mono.error(new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "generation-parameter-invalid",
                        "参数 ratio 的值不在模型支持范围内。")));

        StepVerifier.create(tasks.start(ALICE, request(), "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("generation-parameter-invalid");
                        }))
                .verify();

        verifyNoInteractions(gateways, gateway, pricing, quotas);
        verify(store, never()).insertIfAbsent(any(), anyInt());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void rejectsEveryOperationOutsideTheSixSupportedVideoModesBeforeLoadingTheModel() {
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());

        for (var operation : List.of(
                GenerationTask.Operation.SPEECH,
                GenerationTask.Operation.UPSCALE,
                GenerationTask.Operation.WATERMARK,
                GenerationTask.Operation.LIP_SYNC,
                GenerationTask.Operation.SOUND_EFFECT,
                GenerationTask.Operation.DEPTH_MAP)) {
            StepVerifier.create(tasks.start(
                            ALICE,
                            request("video", operation.getCode(), Map.of(), List.of()),
                            "request-" + operation.getCode()))
                    .expectErrorSatisfies(error -> assertThat(error)
                            .isInstanceOfSatisfying(ApiException.class, api -> {
                                assertThat(api.getStatusCode().value()).isEqualTo(400);
                                assertThat(api.getCode())
                                        .isEqualTo("generation-video-mode-unsupported");
                            }))
                    .verify();
        }

        verifyNoInteractions(catalog, gateways, pricing, quotas);
        verify(store, never()).insertIfAbsent(any(), anyInt());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void rejectsAnInputAssetOutsideTheOwnerBeforeQuoteOrReservation() {
        var assetId = UUID.randomUUID();
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(Map.of());
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        any(),
                        anyList()))
                .thenReturn(Mono.empty());
        when(assets.findOwned(assetId, ALICE)).thenReturn(Mono.empty());

        StepVerifier.create(tasks.start(
                        ALICE,
                        request(
                                "image",
                                "text",
                                Map.of(),
                                List.of(assetId.toString())),
                        "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-input-asset-not-found");
                        }))
                .verify();

        verifyNoInteractions(gateways, pricing, quotas);
        verify(store, never()).insertIfAbsent(any(), anyInt());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void rejectsAParentAssetOutsideTheOwnerBeforeQuoteOrReservation() {
        var parentAssetId = UUID.randomUUID();
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(Map.of());
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        any(),
                        anyList()))
                .thenReturn(Mono.empty());
        when(assets.findOwned(parentAssetId, ALICE)).thenReturn(Mono.empty());

        StepVerifier.create(tasks.start(
                        ALICE,
                        request("image", "text", Map.of(), List.of(), parentAssetId),
                        "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-parent-asset-not-found");
                        }))
                .verify();

        verifyNoInteractions(gateways, pricing, quotas);
        verify(store, never()).insertIfAbsent(any(), anyInt());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void rejectsAnInputAssetOutsideTheOwnerBeforeQuote() {
        var assetId = UUID.randomUUID();
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(Map.of());
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        any(),
                        anyList()))
                .thenReturn(Mono.empty());
        when(assets.findOwned(assetId, ALICE)).thenReturn(Mono.empty());

        StepVerifier.create(tasks.quote(
                        ALICE,
                        request(
                                "image", "text", Map.of(), List.of(assetId.toString()))))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-input-asset-not-found");
                        }))
                .verify();

        verifyNoInteractions(gateways, pricing, quotas, store, queue, events);
    }

    @Test
    void rejectsAParentAssetOutsideTheOwnerBeforeQuote() {
        var parentAssetId = UUID.randomUUID();
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(Map.of());
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        any(),
                        anyList()))
                .thenReturn(Mono.empty());
        when(assets.findOwned(parentAssetId, ALICE)).thenReturn(Mono.empty());

        StepVerifier.create(tasks.quote(
                        ALICE,
                        request("image", "text", Map.of(), List.of(), parentAssetId)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-parent-asset-not-found");
                        }))
                .verify();

        verifyNoInteractions(gateways, pricing, quotas, store, queue, events);
    }

    @Test
    void rejectsAnInvalidInputAssetIdentifierBeforeQueryingAssets() {
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(Map.of());
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        any(),
                        anyList()))
                .thenReturn(Mono.empty());

        StepVerifier.create(tasks.start(
                        ALICE,
                        request("image", "text", Map.of(), List.of("not-a-uuid")),
                        "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-input-asset-invalid");
                        }))
                .verify();

        verifyNoInteractions(assets, gateways, pricing, quotas);
        verify(store, never()).insertIfAbsent(any(), anyInt());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void refusesToRetryWhenAnInputAssetIsNoLongerOwned() {
        var assetId = UUID.randomUUID();
        var failed = withAssets(
                task(
                        UUID.randomUUID(),
                        "alice",
                        "workspace-a",
                        GenerationTask.Status.FAILED,
                        false,
                        null),
                List.of(assetId.toString()),
                null);
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(assets.findOwned(assetId, ALICE)).thenReturn(Mono.empty());

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-input-asset-not-found");
                        }))
                .verify();

        verifyNoInteractions(catalog, gateways, pricing, quotas);
        verify(store, never()).countAttempts(any());
        verify(store, never()).retry(any(), anyBoolean(), any(), any(), any());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void refusesToRetryASensitiveFailureWithoutCallingTheProvider() {
        var failed = withFailure(
                task(
                        UUID.randomUUID(),
                        "alice",
                        "workspace-a",
                        GenerationTask.Status.FAILED,
                        false,
                        null),
                ProviderFailureClassifier.SENSITIVE_CODE);
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-sensitive-retry-forbidden");
                            assertThat(api.getReason())
                                    .isEqualTo("该提示词已被官方服务判定为不可用，请修改提示词或输入素材后重新生成。");
                        }))
                .verify();

        verifyNoInteractions(catalog, gateways, quotas);
        verify(store, never()).countAttempts(any());
        verify(store, never()).retry(any(), anyBoolean(), any(), any(), any());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void refusesToRetryWhenOnlyTheLatestAttemptWasSensitive() {
        var failed = withFailure(
                task(
                        UUID.randomUUID(),
                        "alice",
                        "workspace-a",
                        GenerationTask.Status.FAILED,
                        false,
                        null),
                "generation-attempts-exhausted");
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.listAttempts(failed.id()))
                .thenReturn(Flux.just(failedAttempt(failed.id(), "1026")));

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-sensitive-retry-forbidden");
                        }))
                .verify();

        verify(store, never()).retry(any(), anyBoolean(), any(), any(), any());
    }

    @Test
    void refusesToRetryATerminalProviderFailure() {
        var failed = withFailure(
                task(
                        UUID.randomUUID(),
                        "alice",
                        "workspace-a",
                        GenerationTask.Status.FAILED,
                        false,
                        null),
                ProviderFailureClassifier.INVALID_REQUEST_CODE);
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.listAttempts(failed.id()))
                .thenReturn(Flux.just(failedAttempt(
                        failed.id(), ProviderFailureClassifier.INVALID_REQUEST_CODE)));

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("generation-task-not-retryable");
                        }))
                .verify();

        verify(store, never()).retry(any(), anyBoolean(), any(), any(), any());
        verifyNoInteractions(pricing, quotas);
    }

    @Test
    void fallsBackToImmediateQueueWhenDelayedRetrySchedulingFails() {
        var taskId = UUID.randomUUID();
        var attemptId = UUID.randomUUID();
        var queued = task(
                taskId,
                "alice",
                "workspace-a",
                GenerationTask.Status.RETRY_QUEUED,
                false,
                null);
        when(store.retryAfterFailure(
                        eq(taskId),
                        eq(attemptId),
                        anyCollection(),
                        eq(ProviderFailureClassifier.TIMEOUT_CODE),
                        eq(ProviderFailureClassifier.TIMEOUT_MESSAGE),
                        eq(false),
                        eq(false),
                        isNull(),
                        eq(NOW)))
                .thenReturn(Mono.just(queued));
        when(retryQueue.schedule(eq(taskId), any(Instant.class)))
                .thenReturn(Mono.error(new IllegalStateException("redis unavailable")));
        when(queue.enqueue(taskId, "retry-fallback")).thenReturn(Mono.just("3-0"));

        StepVerifier.create(tasks.scheduleRetry(
                        taskId,
                        attemptId,
                        1,
                        ProviderFailureClassifier.TIMEOUT_CODE,
                        ProviderFailureClassifier.TIMEOUT_MESSAGE,
                        false,
                        false,
                        null,
                        null))
                .expectNext(queued)
                .verifyComplete();

        verify(queue).enqueue(taskId, "retry-fallback");
    }

    @Test
    void fallsBackToImmediateQueueWhenPollSchedulingFails() {
        var taskId = UUID.randomUUID();
        when(retryQueue.schedule(eq(taskId), any(Instant.class)))
                .thenReturn(Mono.error(new IllegalStateException("redis unavailable")));
        when(queue.enqueue(taskId, "poll-fallback")).thenReturn(Mono.just("4-0"));

        StepVerifier.create(tasks.schedulePoll(taskId, NOW.plusSeconds(7)))
                .verifyComplete();

        verify(queue).enqueue(taskId, "poll-fallback");
    }

    @Test
    void rejectsARetryWhenTheOwnerAlreadyHasTheMaximumActiveTasks() {
        properties.setMaxActiveTasksPerUser(1);
        var failed = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.FAILED,
                false,
                null);
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.countActiveByOwner("alice", "workspace-a")).thenReturn(Mono.just(1L));

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(429);
                            assertThat(api.getCode()).isEqualTo("generation-user-active-limit");
                        }))
                .verify();

        verifyNoInteractions(catalog, gateways, pricing, quotas);
        verify(store, never()).retry(any(), anyBoolean(), any(), any(), any());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void refusesToRetryAFailedVideoTaskOutsideTheSixSupportedModes() {
        var failed = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.FAILED,
                false,
                null,
                GenerationTask.MediaType.VIDEO,
                GenerationTask.Operation.UPSCALE,
                "prompt",
                Map.of());
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-video-mode-unsupported");
                        }))
                .verify();

        verifyNoInteractions(catalog, gateways, pricing, quotas);
        verify(store, never()).countAttempts(any());
        verify(store, never()).retry(any(), anyBoolean(), any(), any(), any());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void retriesAFailedVideoTaskWithCatalogDefaultResolution() {
        var failed = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.FAILED,
                false,
                null,
                GenerationTask.MediaType.VIDEO,
                GenerationTask.Operation.TEXT,
                "prompt",
                Map.of("duration", 4));
        var normalized = Map.<String, Object>of(
                "resolution", "480P",
                "duration", 4,
                "ratio", "adaptive",
                "audio", false);
        var retryQueued = withReservation(
                withStatus(failed, GenerationTask.Status.RETRY_QUEUED),
                RETRY_RESERVATION_ID);
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.countAttempts(failed.id())).thenReturn(Mono.just(1L));
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(videoProfile()));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.VIDEO), eq(failed.settings())))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.VIDEO),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(RETRY_RESERVATION_ID, failed.id())));
        when(store.retry(failed.id(), false, null, RETRY_RESERVATION_ID, normalized))
                .thenReturn(Mono.just(retryQueued));
        when(events.publish(eq(retryQueued), eq(GenerationTaskEvents.TASK_QUEUED), any()))
                .thenReturn(Mono.empty());
        when(queue.enqueue(retryQueued.id(), "retry")).thenReturn(Mono.just("2-0"));

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.RETRY_QUEUED))
                .verifyComplete();

        var units = ArgumentCaptor.forClass(Map.class);
        verify(pricing).quoteMedia(eq(MODEL_ID), units.capture(), eq(NOW));
        assertThat(units.getValue())
                .containsEntry("request", BigDecimal.ONE)
                .containsEntry("video_second", new BigDecimal("4"));
        verify(store).retry(failed.id(), false, null, RETRY_RESERVATION_ID, normalized);
    }

    @Test
    void retriesAnInputAssetUrlFailureAfterTheStorageConfigurationIsFixed() {
        var failed = withFailure(
                task(
                        UUID.randomUUID(),
                        "alice",
                        "workspace-a",
                        GenerationTask.Status.FAILED,
                        false,
                        null,
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        "prompt",
                        Map.of("duration", 4)),
                MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_CODE);
        var normalized = Map.<String, Object>of(
                "resolution", "480P",
                "duration", 4,
                "ratio", "adaptive",
                "audio", false);
        var retryQueued = withReservation(
                withStatus(failed, GenerationTask.Status.RETRY_QUEUED),
                RETRY_RESERVATION_ID);
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.countAttempts(failed.id())).thenReturn(Mono.just(1L));
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(videoProfile()));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.VIDEO), eq(failed.settings())))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.VIDEO),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(RETRY_RESERVATION_ID, failed.id())));
        when(store.retry(failed.id(), false, null, RETRY_RESERVATION_ID, normalized))
                .thenReturn(Mono.just(retryQueued));
        when(events.publish(eq(retryQueued), eq(GenerationTaskEvents.TASK_QUEUED), any()))
                .thenReturn(Mono.empty());
        when(queue.enqueue(retryQueued.id(), "retry")).thenReturn(Mono.just("2-0"));

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.RETRY_QUEUED))
                .verifyComplete();

        verify(store).retry(failed.id(), false, null, RETRY_RESERVATION_ID, normalized);
    }

    @Test
    void refusesToRetryWhenTheCatalogProvidesNoSafeVideoDurationDefault() {
        var failed = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.FAILED,
                false,
                null,
                GenerationTask.MediaType.VIDEO,
                GenerationTask.Operation.TEXT,
                "prompt",
                Map.of("resolution", "720P"));
        var normalized = Map.<String, Object>of("resolution", "720P");
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.countAttempts(failed.id())).thenReturn(Mono.just(1L));
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(videoProfile()));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.VIDEO), eq(failed.settings())))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.VIDEO),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.error(new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "generation-duration-invalid",
                        "模型未声明时长能力，无法安全生成。")));

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("generation-duration-invalid");
                        }))
                .verify();

        verifyNoInteractions(pricing, quotas);
        verify(store, never()).retry(any(), anyBoolean(), any(), any(), any());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void createsAndQueuesAValidatedTask() {
        var templateId = UUID.randomUUID();
        var created = task(
                RESERVATION_TASK_ID,
                "alice",
                "workspace-a",
                GenerationTask.Status.QUEUED,
                false,
                null);
        var normalized = Map.<String, Object>of("ratio", "1:1");
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(templateRepository.findById(templateId)).thenReturn(Mono.just(template(
                templateId, "alice", "workspace-a", "published", "public", NOW, "image")));
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(
                        any(GenerationModelProfile.class), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(GenerationModelProfile.class),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        eq("prompt"),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, RESERVATION_TASK_ID)));
        when(store.insertIfAbsent(any(), anyInt())).thenReturn(Mono.just(
                new GenerationTaskStore.Insertion(created, true)));
        when(events.publish(eq(created), eq(GenerationTaskEvents.TASK_QUEUED), any()))
                .thenReturn(Mono.empty());
        when(queue.enqueue(created.id(), "created")).thenReturn(Mono.just("1-0"));

        StepVerifier.create(tasks.start(ALICE, requestWithTemplate(templateId), "request-1"))
                .assertNext(result -> {
                    assertThat(result.created()).isTrue();
                    assertThat(result.task().id()).isEqualTo(created.id());
                })
                .verifyComplete();

        var inserted = ArgumentCaptor.forClass(GenerationTask.class);
        verify(store).insertIfAbsent(inserted.capture(), anyInt());
        assertThat(inserted.getValue().ownerId()).isEqualTo("alice");
        assertThat(inserted.getValue().workspaceId()).isEqualTo("workspace-a");
        assertThat(inserted.getValue().idempotencyKey()).isNotEqualTo("request-1");
        assertThat(inserted.getValue().settings()).isEqualTo(normalized);
        assertThat(inserted.getValue().quotaReservationId()).isEqualTo(RESERVATION_ID);
        assertThat(inserted.getValue().templateId()).isEqualTo(templateId);
        var reservationRequest = ArgumentCaptor.forClass(AiQuotas.ReservationRequest.class);
        verify(quotas).reserve(eq(ALICE), anyCollection(), reservationRequest.capture());
        assertThat(reservationRequest.getValue().taskId()).isEqualTo(inserted.getValue().id());
        assertThat(reservationRequest.getValue().credits()).isEqualByComparingTo("3.5");
        verify(queue).enqueue(created.id(), "created");
    }

    @Test
    void rejectsQuoteForAnotherOwnersPrivateTemplate() {
        var templateId = UUID.randomUUID();
        when(templateRepository.findById(templateId)).thenReturn(Mono.just(template(
                templateId, "bob", "workspace-b", "published", "private", null, "image")));

        StepVerifier.create(tasks.quote(ALICE, requestWithTemplate(templateId)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("template-not-found");
                        }))
                .verify();

        verify(catalogs, never()).getIfAvailable();
    }

    @Test
    void rejectsQuoteForAnAudioTemplate() {
        var templateId = UUID.randomUUID();
        when(templateRepository.findById(templateId)).thenReturn(Mono.just(template(
                templateId, "alice", "workspace-a", "published", "public", NOW, "audio")));

        StepVerifier.create(tasks.quote(ALICE, requestWithTemplate(templateId)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-media-type-unsupported");
                        }))
                .verify();

        verify(catalogs, never()).getIfAvailable();
    }

    @Test
    void rejectsQuoteWhenTemplateMediaTypeDoesNotMatchRequest() {
        var templateId = UUID.randomUUID();
        when(templateRepository.findById(templateId)).thenReturn(Mono.just(template(
                templateId, "alice", "workspace-a", "published", "public", NOW, "video", "text")));

        StepVerifier.create(tasks.quote(ALICE, requestWithTemplate(templateId)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-media-type-mismatch");
                        }))
                .verify();

        verify(catalogs, never()).getIfAvailable();
    }

    @Test
    void rejectsQuoteWhenTemplateOperationDoesNotMatchRequest() {
        var templateId = UUID.randomUUID();
        when(templateRepository.findById(templateId)).thenReturn(Mono.just(template(
                templateId, "alice", "workspace-a", "published", "public", NOW, "video", "reference")));

        StepVerifier.create(tasks.quote(ALICE, requestWithTemplate(templateId, "video", "text", List.of())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-operation-mismatch");
                        }))
                .verify();

        verify(catalogs, never()).getIfAvailable();
    }

    @Test
    void quotesImageTemplateWhenOperationFollowsAttachedInput() {
        var templateId = UUID.randomUUID();
        var normalized = Map.<String, Object>of("ratio", "1:1");
        when(templateRepository.findById(templateId)).thenReturn(Mono.just(template(
                templateId, "alice", "workspace-a", "published", "public", NOW, "image", "edit")));
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        eq("prompt"),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));

        StepVerifier.create(tasks.quote(ALICE, requestWithTemplate(templateId)))
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    void rejectsTheSamePromptCombinationAfterAnOfficialSensitiveFailure() {
        var normalized = Map.<String, Object>of("ratio", "1:1");
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(sensitivePromptGuard.blocked(eq(ALICE), any(), eq("provider-a")))
                .thenReturn(Mono.just(true));

        StepVerifier.create(tasks.start(ALICE, request(), "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-sensitive-prompt-forbidden");
                        }))
                .verify();

        verify(quotas, never()).reserve(any(), anyCollection(), any());
        verify(store, never()).insertIfAbsent(any(), anyInt());
        verify(queue, never()).enqueue(any(), anyString());
        verifyNoInteractions(events);
    }

    @Test
    void startsARiskyPromptWithoutLocalRejection() {
        var created = task(
                RESERVATION_TASK_ID,
                "alice",
                "workspace-a",
                GenerationTask.Status.QUEUED,
                false,
                null);
        var riskyPrompt = "全裸人体写真，色情挑逗姿势";
        var normalized = Map.<String, Object>of("ratio", "1:1");
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(
                        any(GenerationModelProfile.class), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(GenerationModelProfile.class),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        eq(riskyPrompt),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, RESERVATION_TASK_ID)));
        when(store.insertIfAbsent(any(), anyInt())).thenReturn(Mono.just(
                new GenerationTaskStore.Insertion(created, true)));
        when(events.publish(eq(created), eq(GenerationTaskEvents.TASK_QUEUED), any()))
                .thenReturn(Mono.empty());
        when(queue.enqueue(created.id(), "created")).thenReturn(Mono.just("1-0"));

        StepVerifier.create(tasks.start(
                        ALICE,
                        request("image", "text", riskyPrompt, Map.of("ratio", "1:1")),
                        "request-1"))
                .assertNext(result -> assertThat(result.created()).isTrue())
                .verifyComplete();

        verify(quotas).reserve(eq(ALICE), anyCollection(), any());
        verify(queue).enqueue(created.id(), "created");
    }

    @Test
    void quotesTheValidatedRequestWithoutTouchingTaskState() {
        var expected = quote();
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(Map.of("ratio", "1:1"));
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        eq("prompt"),
                        any(),
                        anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(expected));

        StepVerifier.create(tasks.quote(ALICE, request()))
                .assertNext(quoted -> {
                    assertThat(quoted.pricingRuleId()).isEqualTo(expected.pricingRuleId());
                    assertThat(quoted.pricingMode()).isEqualTo(expected.pricingMode());
                    assertThat(quoted.modelId()).isEqualTo(MODEL_ID);
                    assertThat(quoted.mediaType()).isEqualTo("image");
                    assertThat(quoted.operation()).isEqualTo("text");
                    assertThat(quoted.currency()).isEqualTo("credits");
                    assertThat(quoted.credits()).isEqualByComparingTo(expected.credits());
                    assertThat(quoted.unit()).isEqualTo(expected.unit());
                    assertThat(quoted.units()).isEqualByComparingTo(expected.units());
                    assertThat(quoted.usage())
                            .containsEntry("request", BigDecimal.ONE)
                            .containsEntry("image", BigDecimal.ONE);
                    assertThat(quoted.multiplier()).isEqualByComparingTo(expected.multiplier());
                    assertThat(quoted.peak()).isEqualTo(expected.peak());
                })
                .verifyComplete();

        verifyNoInteractions(store, queue, quotas, gateway, events);
    }

    @Test
    void quotesTheSameAmountThatStartReserves() {
        var expected = quote();
        var created = task(
                RESERVATION_TASK_ID,
                "alice",
                "workspace-a",
                GenerationTask.Status.QUEUED,
                false,
                null);
        var normalized = Map.<String, Object>of("ratio", "1:1");
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        eq("prompt"),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(expected));
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, RESERVATION_TASK_ID)));
        when(store.insertIfAbsent(any(), anyInt())).thenReturn(Mono.just(
                new GenerationTaskStore.Insertion(created, true)));
        when(events.publish(eq(created), eq(GenerationTaskEvents.TASK_QUEUED), any()))
                .thenReturn(Mono.empty());
        when(queue.enqueue(created.id(), "created")).thenReturn(Mono.just("1-0"));

        var quoted = tasks.quote(ALICE, request()).block();
        StepVerifier.create(tasks.start(ALICE, request(), "request-1"))
                .expectNextCount(1)
                .verifyComplete();

        var reservationRequest = ArgumentCaptor.forClass(AiQuotas.ReservationRequest.class);
        verify(quotas).reserve(eq(ALICE), anyCollection(), reservationRequest.capture());
        assertThat(reservationRequest.getValue().credits())
                .isEqualByComparingTo(quoted.credits());
    }

    @Test
    void rejectsAQuoteForAnUnsupportedModeWithoutPricing() {
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(Map.of());
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        any(),
                        anyList()))
                .thenReturn(Mono.error(new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "generation-model-mode-unsupported",
                        "当前模型不支持所选生成模式。")));

        StepVerifier.create(tasks.quote(ALICE, request()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-model-mode-unsupported");
                        }))
                .verify();

        verifyNoInteractions(store, queue, gateways, gateway, pricing, quotas, events);
    }

    @Test
    void rejectsAQuoteForInvalidParametersWithoutPricing() {
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(Map.of("ratio", "2:1"));
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        any(),
                        anyList()))
                .thenReturn(Mono.error(new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "generation-parameter-invalid",
                        "参数 ratio 的值不在模型支持范围内。")));

        StepVerifier.create(tasks.quote(ALICE, request()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("generation-parameter-invalid");
                        }))
                .verify();

        verifyNoInteractions(store, queue, gateways, gateway, pricing, quotas, events);
    }

    @Test
    void rejectsAQuoteWithoutAModelBeforeLoadingTheCatalog() {
        var request = new GenerationTaskStartRequest(
                "image",
                "text",
                null,
                "prompt",
                Map.of(),
                List.of(),
                null,
                null,
                null,
                null,
                null);

        StepVerifier.create(tasks.quote(ALICE, request))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("generation-model-required");
                        }))
                .verify();

        verifyNoInteractions(catalogs, store, queue, gateways, pricing, quotas, events);
    }

    @Test
    void rejectsAClientSuppliedQuotaReservationForAQuoteBeforeAnyWork() {
        StepVerifier.create(tasks.quote(ALICE, request(UUID.randomUUID())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-quota-reservation-forbidden");
                        }))
                .verify();

        verifyNoInteractions(catalogs, store, queue, gateways, pricing, quotas, events);
    }

    @Test
    void quotesExplicitVideoSettingsThroughTheNormalizedCatalogSettings() {
        var created = task(
                RESERVATION_TASK_ID,
                "alice",
                "workspace-a",
                GenerationTask.Status.QUEUED,
                false,
                null);
        var normalized = Map.<String, Object>of(
                "resolution", "480P",
                "duration", 4,
                "ratio", "16:9");
        var videoProfile = new GenerationModelProfile(
                MODEL_ID,
                "provider-a",
                "provider-model-a",
                UUID.randomUUID(),
                Set.of(GenerationTask.MediaType.VIDEO),
                Set.of(GenerationTask.Operation.TEXT));
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(videoProfile));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.VIDEO), any()))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.VIDEO),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, RESERVATION_TASK_ID)));
        when(store.insertIfAbsent(any(), anyInt())).thenReturn(Mono.just(
                new GenerationTaskStore.Insertion(created, true)));
        when(events.publish(eq(created), eq(GenerationTaskEvents.TASK_QUEUED), any()))
                .thenReturn(Mono.empty());
        when(queue.enqueue(created.id(), "created")).thenReturn(Mono.just("1-0"));

        StepVerifier.create(tasks.start(
                        ALICE,
                        request(
                                "video",
                                "text",
                                Map.of("resolution", "480P", "duration", 4),
                                List.of()),
                        "request-1"))
                .expectNextCount(1)
                .verifyComplete();

        var units = ArgumentCaptor.forClass(Map.class);
        verify(pricing).quoteMedia(eq(MODEL_ID), units.capture(), eq(NOW));
        assertThat(units.getValue())
                .containsEntry("request", BigDecimal.ONE)
                .containsEntry("video_second", new BigDecimal("4"));
        var inserted = ArgumentCaptor.forClass(GenerationTask.class);
        verify(store).insertIfAbsent(inserted.capture(), anyInt());
        assertThat(inserted.getValue().settings()).isEqualTo(normalized);
    }

    @Test
    void quotesVideoWithLowestCostDefaultsWhenSettingsAreOmitted() {
        var rawSettings = Map.<String, Object>of();
        var normalized = Map.<String, Object>of("resolution", "480P", "duration", 4);
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(videoProfile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.VIDEO), eq(rawSettings)))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.VIDEO),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));

        StepVerifier.create(tasks.quote(
                        ALICE, request("video", "text", rawSettings, List.of())))
                .assertNext(result -> assertThat(result.usage())
                        .containsEntry("request", BigDecimal.ONE)
                        .containsEntry("video_second", new BigDecimal("4")))
                .verifyComplete();

        verify(catalog).normalize(any(), eq(GenerationTask.MediaType.VIDEO), eq(rawSettings));
        var units = ArgumentCaptor.forClass(Map.class);
        verify(pricing).quoteMedia(eq(MODEL_ID), units.capture(), eq(NOW));
        assertThat(units.getValue())
                .containsEntry("request", BigDecimal.ONE)
                .containsEntry("video_second", new BigDecimal("4"));
        verifyNoInteractions(store, queue, quotas, events);
    }

    @Test
    void rejectsVideoQuoteWhenTheNormalizedResolutionIsBlank() {
        var rawSettings = Map.<String, Object>of("resolution", "  ", "duration", 4);
        var normalized = Map.<String, Object>of("resolution", "  ", "duration", 4);
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(videoProfile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.VIDEO), eq(rawSettings)))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.VIDEO),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.error(new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "generation-resolution-invalid",
                        "分辨率不在模型支持范围内。")));

        StepVerifier.create(tasks.quote(
                        ALICE, request("video", "text", rawSettings, List.of())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("generation-resolution-invalid");
                        }))
                .verify();

        verify(catalog).normalize(any(), eq(GenerationTask.MediaType.VIDEO), eq(rawSettings));
        verifyNoInteractions(gateways, gateway, pricing, quotas, store, queue, events);
    }

    @Test
    void startsVideoWithLowestCostDurationWhenItIsOmitted() {
        var created = task(
                RESERVATION_TASK_ID,
                "alice",
                "workspace-a",
                GenerationTask.Status.QUEUED,
                false,
                null,
                GenerationTask.MediaType.VIDEO,
                GenerationTask.Operation.TEXT,
                "prompt",
                Map.of("resolution", "480P", "duration", 4));
        var rawSettings = Map.<String, Object>of("resolution", "480P");
        var normalized = Map.<String, Object>of("resolution", "480P", "duration", 4);
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(videoProfile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.VIDEO), eq(rawSettings)))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.VIDEO),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, RESERVATION_TASK_ID)));
        when(store.insertIfAbsent(any(), anyInt())).thenReturn(Mono.just(
                new GenerationTaskStore.Insertion(created, true)));
        when(events.publish(eq(created), eq(GenerationTaskEvents.TASK_QUEUED), any()))
                .thenReturn(Mono.empty());
        when(queue.enqueue(created.id(), "created")).thenReturn(Mono.just("1-0"));

        StepVerifier.create(tasks.start(
                        ALICE, request("video", "text", rawSettings, List.of()), "request-1"))
                .assertNext(result -> assertThat(result.created()).isTrue())
                .verifyComplete();

        var units = ArgumentCaptor.forClass(Map.class);
        verify(pricing).quoteMedia(eq(MODEL_ID), units.capture(), eq(NOW));
        assertThat(units.getValue())
                .containsEntry("request", BigDecimal.ONE)
                .containsEntry("video_second", new BigDecimal("4"));
        var inserted = ArgumentCaptor.forClass(GenerationTask.class);
        verify(store).insertIfAbsent(inserted.capture(), anyInt());
        assertThat(inserted.getValue().settings()).isEqualTo(normalized);
    }

    @Test
    void quotesVideoWithExplicitResolutionAndDuration() {
        var normalized = Map.<String, Object>of(
                "resolution", "480P",
                "duration", 4);
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(videoProfile()));
        when(catalog.normalize(
                        any(),
                        eq(GenerationTask.MediaType.VIDEO),
                        eq(Map.of("resolution", "480P", "duration", 4))))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.VIDEO),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));

        StepVerifier.create(tasks.quote(
                        ALICE,
                        request(
                                "video",
                                "text",
                                Map.of("resolution", "480P", "duration", 4),
                                List.of())))
                .expectNextCount(1)
                .verifyComplete();

        var units = ArgumentCaptor.forClass(Map.class);
        verify(pricing).quoteMedia(eq(MODEL_ID), units.capture(), eq(NOW));
        assertThat(units.getValue())
                .containsEntry("request", BigDecimal.ONE)
                .containsEntry("video_second", new BigDecimal("4"));
        verifyNoInteractions(store, queue, quotas, events);
    }

    @Test
    void quotesSpeechByUnicodeCodePointsAndQuantity() {
        var created = task(
                RESERVATION_TASK_ID,
                "alice",
                "workspace-a",
                GenerationTask.Status.QUEUED,
                false,
                null);
        var voiceId = UUID.randomUUID();
        var normalized = Map.<String, Object>of(
                "rate", 1.0, "n", 2, "voiceId", voiceId.toString());
        stubSuccessfulSpeechStart(normalized, created, speechProfile("qwen-tts"));
        when(voices.requireUsableForSpeech(ALICE, voiceId)).thenReturn(Mono.just(voice(voiceId)));

        StepVerifier.create(tasks.start(
                        ALICE,
                        request(
                                "audio",
                                "speech",
                                "你好世界！",
                                Map.of("rate", 1.0, "n", 2, "voiceId", voiceId.toString())),
                        "request-1"))
                .assertNext(result -> assertThat(result.created()).isTrue())
                .verifyComplete();

        var units = ArgumentCaptor.forClass(Map.class);
        verify(pricing).quoteMedia(eq(MODEL_ID), units.capture(), eq(NOW));
        assertThat(units.getValue())
                .containsEntry("request", BigDecimal.ONE)
                .containsEntry("tts_character", new BigDecimal("10"));
        var inserted = ArgumentCaptor.forClass(GenerationTask.class);
        verify(store).insertIfAbsent(inserted.capture(), anyInt());
        assertThat(inserted.getValue().settings()).isEqualTo(normalized);
    }

    @Test
    void quotesNonSpeechAudioByDurationAndQuantity() {
        var created = task(
                RESERVATION_TASK_ID,
                "alice",
                "workspace-a",
                GenerationTask.Status.QUEUED,
                false,
                null,
                GenerationTask.MediaType.AUDIO,
                GenerationTask.Operation.TEXT,
                "prompt",
                Map.of("duration", 6, "n", 2));
        var normalized = Map.<String, Object>of("duration", 6, "n", 2);
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(audioGenerationProfile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.AUDIO), any()))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.AUDIO),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, RESERVATION_TASK_ID)));
        when(store.insertIfAbsent(any(), anyInt())).thenReturn(Mono.just(
                new GenerationTaskStore.Insertion(created, true)));
        when(events.publish(eq(created), eq(GenerationTaskEvents.TASK_QUEUED), any()))
                .thenReturn(Mono.empty());
        when(queue.enqueue(created.id(), "created")).thenReturn(Mono.just("1-0"));

        StepVerifier.create(tasks.start(
                        ALICE,
                        request("audio", "text", Map.of("duration", 6, "n", 2), List.of()),
                        "request-1"))
                .assertNext(result -> assertThat(result.created()).isTrue())
                .verifyComplete();

        var units = ArgumentCaptor.forClass(Map.class);
        verify(pricing).quoteMedia(eq(MODEL_ID), units.capture(), eq(NOW));
        assertThat(units.getValue())
                .containsEntry("request", BigDecimal.ONE)
                .containsEntry("audio_second", new BigDecimal("12"))
                .doesNotContainKey("tts_character");
    }

    @Test
    void quotesNonSpeechAudioWithLowestCostDurationWhenItIsOmitted() {
        var rawSettings = Map.<String, Object>of();
        var normalized = Map.<String, Object>of("duration", 6);
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(audioGenerationProfile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.AUDIO), eq(rawSettings)))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.AUDIO),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));

        StepVerifier.create(tasks.quote(
                        ALICE, request("audio", "text", rawSettings, List.of())))
                .assertNext(result -> assertThat(result.usage())
                        .containsEntry("request", BigDecimal.ONE)
                        .containsEntry("audio_second", new BigDecimal("6"))
                        .doesNotContainKey("tts_character"))
                .verifyComplete();

        var units = ArgumentCaptor.forClass(Map.class);
        verify(pricing).quoteMedia(eq(MODEL_ID), units.capture(), eq(NOW));
        assertThat(units.getValue())
                .containsEntry("request", BigDecimal.ONE)
                .containsEntry("audio_second", new BigDecimal("6"))
                .doesNotContainKey("tts_character");
        verifyNoInteractions(store, queue, quotas, events);
    }

    @Test
    void startsNonSpeechAudioWithLowestCostDurationWhenItIsOmitted() {
        var created = task(
                RESERVATION_TASK_ID,
                "alice",
                "workspace-a",
                GenerationTask.Status.QUEUED,
                false,
                null,
                GenerationTask.MediaType.AUDIO,
                GenerationTask.Operation.TEXT,
                "prompt",
                Map.of("duration", 6));
        var rawSettings = Map.<String, Object>of();
        var normalized = Map.<String, Object>of("duration", 6);
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(audioGenerationProfile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.AUDIO), eq(rawSettings)))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.AUDIO),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, RESERVATION_TASK_ID)));
        when(store.insertIfAbsent(any(), anyInt())).thenReturn(Mono.just(
                new GenerationTaskStore.Insertion(created, true)));
        when(events.publish(eq(created), eq(GenerationTaskEvents.TASK_QUEUED), any()))
                .thenReturn(Mono.empty());
        when(queue.enqueue(created.id(), "created")).thenReturn(Mono.just("1-0"));

        StepVerifier.create(tasks.start(
                        ALICE, request("audio", "text", rawSettings, List.of()), "request-1"))
                .assertNext(result -> assertThat(result.created()).isTrue())
                .verifyComplete();

        var units = ArgumentCaptor.forClass(Map.class);
        verify(pricing).quoteMedia(eq(MODEL_ID), units.capture(), eq(NOW));
        assertThat(units.getValue())
                .containsEntry("request", BigDecimal.ONE)
                .containsEntry("audio_second", new BigDecimal("6"))
                .doesNotContainKey("tts_character");
        var inserted = ArgumentCaptor.forClass(GenerationTask.class);
        verify(store).insertIfAbsent(inserted.capture(), anyInt());
        assertThat(inserted.getValue().settings()).isEqualTo(normalized);
    }

    @Test
    void ignoresTheClientDurationForSpeechBilling() {
        var created = task(
                RESERVATION_TASK_ID,
                "alice",
                "workspace-a",
                GenerationTask.Status.QUEUED,
                false,
                null);
        var voiceId = UUID.randomUUID();
        var normalized = Map.<String, Object>of(
                "rate", 2.0, "duration", 999, "seconds", 999, "voiceId", voiceId.toString());
        stubSuccessfulSpeechStart(normalized, created, speechProfile("qwen-tts"));
        when(voices.requireUsableForSpeech(ALICE, voiceId)).thenReturn(Mono.just(voice(voiceId)));

        StepVerifier.create(tasks.start(
                        ALICE,
                        request(
                                "audio",
                                "speech",
                                "你好世界",
                                Map.of(
                                        "rate", 2.0,
                                        "duration", 999,
                                        "seconds", 999,
                                        "voiceId", voiceId.toString())),
                        "request-1"))
                .expectNextCount(1)
                .verifyComplete();

        var units = ArgumentCaptor.forClass(Map.class);
        verify(pricing).quoteMedia(eq(MODEL_ID), units.capture(), eq(NOW));
        assertThat(units.getValue())
                .containsEntry("request", BigDecimal.ONE)
                .containsEntry("tts_character", new BigDecimal("4"));
    }

    @Test
    void countsUnicodeCodePointsForSpeechBilling() {
        var created = task(
                RESERVATION_TASK_ID,
                "alice",
                "workspace-a",
                GenerationTask.Status.QUEUED,
                false,
                null);
        var voiceId = UUID.randomUUID();
        var normalized = Map.<String, Object>of("rate", 1.0, "voiceId", voiceId.toString());
        stubSuccessfulSpeechStart(normalized, created, speechProfile("qwen-tts"));
        when(voices.requireUsableForSpeech(ALICE, voiceId)).thenReturn(Mono.just(voice(voiceId)));

        StepVerifier.create(tasks.start(
                        ALICE,
                        request(
                                "audio",
                                "speech",
                                "\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00",
                                Map.of("voiceId", voiceId.toString())),
                        "request-1"))
                .expectNextCount(1)
                .verifyComplete();

        var units = ArgumentCaptor.forClass(Map.class);
        verify(pricing).quoteMedia(eq(MODEL_ID), units.capture(), eq(NOW));
        assertThat(units.getValue())
                .containsEntry("request", BigDecimal.ONE)
                .containsEntry("tts_character", new BigDecimal("4"));
    }

    @Test
    void rejectsBlankSpeechPromptBeforeQuoting() {
        stubSpeechValidation();
        var voiceId = UUID.randomUUID();
        when(voices.requireUsableForSpeech(ALICE, voiceId))
                .thenReturn(Mono.just(voice(voiceId, "cloned", "qwen", null)));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.AUDIO), any()))
                .thenAnswer(invocation -> invocation.getArgument(2));

        StepVerifier.create(tasks.start(
                        ALICE,
                        request(
                                "audio",
                                "speech",
                                "  \n ",
                                Map.of("rate", 1.0, "voiceId", voiceId.toString())),
                        "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-speech-prompt-required");
                        }))
                .verify();

        verifyNoInteractions(pricing, quotas);
        verify(store, never()).insertIfAbsent(any(), anyInt());
    }

    @Test
    void rejectsAnInvalidSpeechRateBeforeQuoting() {
        stubSpeechValidation();
        var voiceId = UUID.randomUUID();
        when(voices.requireUsableForSpeech(ALICE, voiceId))
                .thenReturn(Mono.just(voice(voiceId, "cloned", "qwen", null)));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.AUDIO), any()))
                .thenAnswer(invocation -> invocation.getArgument(2));

        for (var rate : List.of("fast", 0, -1)) {
            StepVerifier.create(tasks.start(
                            ALICE,
                            request(
                                    "audio",
                                    "speech",
                                    "你好世界",
                                    Map.of("rate", rate, "voiceId", voiceId.toString())),
                            "request-1"))
                    .expectErrorSatisfies(error -> assertThat(error)
                            .isInstanceOfSatisfying(ApiException.class, api -> {
                                assertThat(api.getStatusCode().value()).isEqualTo(400);
                                assertThat(api.getCode())
                                        .isEqualTo("generation-speech-rate-invalid");
                            }))
                    .verify();
        }

        verifyNoInteractions(pricing, quotas);
        verify(store, never()).insertIfAbsent(any(), anyInt());
    }

    @Test
    void quotesSpeechWithADeclaredUsableVoice() {
        var voiceId = UUID.randomUUID();
        var normalized = Map.<String, Object>of("voiceId", voiceId.toString());
        stubSpeechVoiceValidation(normalized, speechProfile("qwen-tts"));
        when(voices.requireUsableForSpeech(ALICE, voiceId))
                .thenReturn(Mono.just(voice(voiceId)));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));

        StepVerifier.create(tasks.quote(
                        ALICE,
                        request(
                                "audio",
                                "speech",
                                "你好世界",
                                Map.of("voiceId", voiceId.toString()))))
                .expectNextCount(1)
                .verifyComplete();

        verify(voices).requireUsableForSpeech(ALICE, voiceId);
        verifyNoInteractions(store, queue, quotas, gateway, events);
    }

    @Test
    void startsSpeechWithADeclaredUsableVoice() {
        var voiceId = UUID.randomUUID();
        var normalized = Map.<String, Object>of("voiceId", voiceId.toString());
        var created = task(
                RESERVATION_TASK_ID,
                "alice",
                "workspace-a",
                GenerationTask.Status.QUEUED,
                false,
                null);
        stubSuccessfulSpeechStart(normalized, created, speechProfile("qwen-tts"));
        when(voices.requireUsableForSpeech(ALICE, voiceId))
                .thenReturn(Mono.just(voice(voiceId)));

        StepVerifier.create(tasks.start(
                        ALICE,
                        request(
                                "audio",
                                "speech",
                                "你好世界",
                                Map.of("voiceId", voiceId.toString())),
                        "request-1"))
                .assertNext(result -> assertThat(result.created()).isTrue())
                .verifyComplete();

        verify(voices).requireUsableForSpeech(ALICE, voiceId);
        verify(quotas).reserve(eq(ALICE), anyCollection(), any());
    }

    @Test
    void mergesVoiceLanguageAndInstructionIntoSpeechSettings() {
        var voiceId = UUID.randomUUID();
        var raw = Map.<String, Object>of("rate", 1.0, "voiceId", voiceId.toString());
        var normalized =
                Map.<String, Object>of("format", "wav", "rate", 1.0, "voiceId", voiceId.toString());
        var merged = Map.<String, Object>of(
                "format",
                "wav",
                "instruction",
                "用温柔的语气朗读",
                "language",
                "ja",
                "rate",
                1.0,
                "voiceId",
                voiceId.toString());
        var created = task(
                RESERVATION_TASK_ID,
                "alice",
                "workspace-a",
                GenerationTask.Status.QUEUED,
                false,
                null,
                GenerationTask.MediaType.AUDIO,
                GenerationTask.Operation.SPEECH,
                "こんにちは",
                raw);
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any()))
                .thenReturn(Mono.just(speechProfile("qwen-audio-3.1-tts-plus")));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.AUDIO), any()))
                .thenAnswer(invocation -> {
                    Map<String, Object> settings = invocation.getArgument(2);
                    return settings.containsKey("language") || settings.containsKey("instruction")
                            ? merged
                            : normalized;
                });
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.AUDIO),
                        eq(GenerationTask.Operation.SPEECH),
                        any(),
                        any(),
                        anyList()))
                .thenReturn(Mono.empty());
        when(voices.requireUsableForSpeech(ALICE, voiceId))
                .thenReturn(Mono.just(voice(
                        voiceId,
                        "cloned",
                        "qwen",
                        "qwen-audio-3.1-tts-plus",
                        "provider-voice-a",
                        Map.of("instruction", "用温柔的语气朗读", "language", "ja"))));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW))).thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, created.id())));
        when(store.insertIfAbsent(any(), anyInt()))
                .thenAnswer(invocation -> Mono.just(new GenerationTaskStore.Insertion(
                        invocation.getArgument(0, GenerationTask.class), true)));
        when(events.publish(any(), eq(GenerationTaskEvents.TASK_QUEUED), any()))
                .thenReturn(Mono.empty());
        when(queue.enqueue(any(), anyString())).thenReturn(Mono.just("1-0"));

        var inserted = ArgumentCaptor.forClass(GenerationTask.class);
        StepVerifier.create(tasks.start(
                        ALICE,
                        request("audio", "speech", "こんにちは", raw),
                        "request-1"))
                .assertNext(result -> assertThat(result.created()).isTrue())
                .verifyComplete();

        verify(store).insertIfAbsent(inserted.capture(), anyInt());
        assertThat(inserted.getValue().settings())
                .containsEntry("language", "ja")
                .containsEntry("instruction", "用温柔的语气朗读");
    }

    @Test
    void keepsExplicitSpeechSettingsAheadOfVoiceMetadata() {
        var voiceId = UUID.randomUUID();
        var normalized = Map.<String, Object>of(
                "instruction",
                "用户指定",
                "language",
                "zh-CN",
                "rate",
                1.0,
                "voiceId",
                voiceId.toString());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any()))
                .thenReturn(Mono.just(speechProfile("qwen-audio-3.1-tts-plus")));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.AUDIO), any()))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.AUDIO),
                        eq(GenerationTask.Operation.SPEECH),
                        any(),
                        any(),
                        anyList()))
                .thenReturn(Mono.empty());
        when(voices.requireUsableForSpeech(ALICE, voiceId))
                .thenReturn(Mono.just(voice(
                        voiceId,
                        "cloned",
                        "qwen",
                        "qwen-audio-3.1-tts-plus",
                        "provider-voice-a",
                        Map.of("instruction", "温柔", "language", "ja"))));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW))).thenReturn(Mono.just(quote()));

        var validated = ArgumentCaptor.forClass(Map.class);
        StepVerifier.create(tasks.quote(
                        ALICE,
                        request("audio", "speech", "你好", normalized)))
                .expectNextCount(1)
                .verifyComplete();

        verify(catalog).validate(
                any(),
                eq(GenerationTask.MediaType.AUDIO),
                eq(GenerationTask.Operation.SPEECH),
                any(),
                validated.capture(),
                anyList());
        assertThat(validated.getValue())
                .containsEntry("language", "zh-CN")
                .containsEntry("instruction", "用户指定");
    }

    @Test
    void rejectsAVoiceRegisteredForAnotherSpeechModelBeforePricingOrReservation() {
        var voiceId = UUID.randomUUID();
        var normalized = Map.<String, Object>of("voiceId", voiceId.toString());
        stubSpeechVoiceValidation(normalized, speechProfile("qwen-audio-3.1-tts-flash"));
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(voices.requireUsableForSpeech(ALICE, voiceId))
                .thenReturn(Mono.just(voice(
                        voiceId,
                        "cloned",
                        "qwen",
                        "qwen-audio-3.1-tts-plus")));

        StepVerifier.create(tasks.start(
                        ALICE,
                        request(
                                "audio",
                                "speech",
                                "你好世界",
                                Map.of("voiceId", voiceId.toString())),
                        "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("voice-model-mismatch");
                        }))
                .verify();

        verifyNoInteractions(gateways, gateway, pricing, quotas);
        verify(store, never()).insertIfAbsent(any(), anyInt());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void quotesSpeechWithASystemVoiceWithoutAProviderModel() {
        var voiceId = UUID.randomUUID();
        var normalized = Map.<String, Object>of("voiceId", voiceId.toString());
        stubSpeechVoiceValidation(normalized, speechProfile("qwen-audio-3.1-tts-plus"));
        when(voices.requireUsableForSpeech(ALICE, voiceId))
                .thenReturn(Mono.just(voice(
                        voiceId,
                        "system",
                        "qwen",
                        null,
                        "system-voice-1")));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));

        StepVerifier.create(tasks.quote(
                        ALICE,
                        request(
                                "audio",
                                "speech",
                                "你好世界",
                                Map.of("voiceId", voiceId.toString()))))
                .expectNextCount(1)
                .verifyComplete();

        verify(voices).requireUsableForSpeech(ALICE, voiceId);
        verifyNoInteractions(store, queue, quotas, gateway, events);
    }

    @Test
    void doesNotCompareTheModelOfANonQwenVoiceForSpeech() {
        var voiceId = UUID.randomUUID();
        var normalized = Map.<String, Object>of("voiceId", voiceId.toString());
        stubSpeechVoiceValidation(normalized, speechProfile("qwen-audio-3.1-tts-plus"));
        when(voices.requireUsableForSpeech(ALICE, voiceId))
                .thenReturn(Mono.just(voice(
                        voiceId,
                        "cloned",
                        "minimax",
                        "minimax-speech-1")));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));

        StepVerifier.create(tasks.quote(
                        ALICE,
                        request(
                                "audio",
                                "speech",
                                "你好世界",
                                Map.of("voiceId", voiceId.toString()))))
                .expectNextCount(1)
                .verifyComplete();

        verify(voices).requireUsableForSpeech(ALICE, voiceId);
    }

    @Test
    void doesNotCompareVoiceModelsForNonSpeechGeneration() {
        var voiceId = UUID.randomUUID();
        var normalized = Map.<String, Object>of("voiceId", voiceId.toString());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(voices.requireUsableForSpeech(ALICE, voiceId))
                .thenReturn(Mono.just(voice(
                        voiceId,
                        "cloned",
                        "qwen",
                        "qwen-audio-3.1-tts-plus",
                        "provider-voice-a",
                        Map.of("instruction", "温柔", "language", "ja"))));

        StepVerifier.create(tasks.quote(
                        ALICE,
                        request(
                                "image",
                                "text",
                                "prompt",
                                Map.of("voiceId", voiceId.toString()))))
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    void rejectsAPrivateVoiceBeforePricingOrReservation() {
        var voiceId = UUID.randomUUID();
        var normalized = Map.<String, Object>of("voiceId", voiceId.toString());
        stubSpeechVoiceValidation(normalized);
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(voices.requireUsableForSpeech(ALICE, voiceId))
                .thenReturn(Mono.error(new ApiException(
                        HttpStatus.NOT_FOUND, "voice-not-found", "音色不存在。")));

        StepVerifier.create(tasks.start(
                        ALICE,
                        request(
                                "audio",
                                "speech",
                                "你好世界",
                                Map.of("voiceId", voiceId.toString())),
                        "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("voice-not-found");
                        }))
                .verify();

        verifyNoInteractions(gateways, gateway, pricing, quotas);
        verify(store, never()).insertIfAbsent(any(), anyInt());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void rejectsANonActiveVoiceBeforePricingOrReservation() {
        var voiceId = UUID.randomUUID();
        var normalized = Map.<String, Object>of("voiceId", voiceId.toString());
        stubSpeechVoiceValidation(normalized);
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(voices.requireUsableForSpeech(ALICE, voiceId))
                .thenReturn(Mono.error(new ApiException(
                        HttpStatus.CONFLICT,
                        "voice-not-active",
                        "只有已启用的音色可以用于语音生成。")));

        StepVerifier.create(tasks.start(
                        ALICE,
                        request(
                                "audio",
                                "speech",
                                "你好世界",
                                Map.of("voiceId", voiceId.toString())),
                        "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("voice-not-active");
                        }))
                .verify();

        verifyNoInteractions(gateways, gateway, pricing, quotas);
        verify(store, never()).insertIfAbsent(any(), anyInt());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void rejectsAVoiceWithoutAProviderVoiceBeforePricingOrReservation() {
        var voiceId = UUID.randomUUID();
        var normalized = Map.<String, Object>of("voiceId", voiceId.toString());
        stubSpeechVoiceValidation(normalized);
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(voices.requireUsableForSpeech(ALICE, voiceId))
                .thenReturn(Mono.error(new ApiException(
                        HttpStatus.CONFLICT,
                        "voice-provider-voice-missing",
                        "音色缺少厂商模型或音色标识，无法用于语音生成。")));

        StepVerifier.create(tasks.start(
                        ALICE,
                        request(
                                "audio",
                                "speech",
                                "你好世界",
                                Map.of("voiceId", voiceId.toString())),
                        "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode())
                                    .isEqualTo("voice-provider-voice-missing");
                        }))
                .verify();

        verifyNoInteractions(gateways, gateway, pricing, quotas);
        verify(store, never()).insertIfAbsent(any(), anyInt());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void rejectsSpeechWithoutAVoiceBeforePricingOrReservation() {
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(audioProfile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.AUDIO), any()))
                .thenReturn(Map.of("rate", 1.0));
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.AUDIO),
                        eq(GenerationTask.Operation.SPEECH),
                        any(),
                        any(),
                        anyList()))
                .thenReturn(Mono.empty());

        StepVerifier.create(tasks.quote(
                        ALICE,
                        request("audio", "speech", "你好世界", Map.of("rate", 1.0))))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("generation-voice-required");
                        }))
                .verify();

        verifyNoInteractions(voices, store, queue, quotas, gateway, pricing, events);
    }

    @Test
    void rejectsAnInvalidVoiceIdentifierBeforePricing() {
        var normalized = Map.<String, Object>of("voiceId", "not-a-uuid");
        stubSpeechVoiceValidation(normalized);

        StepVerifier.create(tasks.quote(
                        ALICE,
                        request(
                                "audio",
                                "speech",
                                "你好世界",
                                Map.of("voiceId", "not-a-uuid"))))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("voice-id-invalid");
                        }))
                .verify();

        verifyNoInteractions(voices, gateways, gateway, pricing, quotas, store, queue, events);
    }

    @Test
    void rejectsAClientSuppliedQuotaReservationBeforeIdempotencyLookup() {
        var clientReservation = UUID.randomUUID();

        StepVerifier.create(tasks.start(ALICE, request(clientReservation), "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode())
                                    .isEqualTo("generation-quota-reservation-forbidden");
                        }))
                .verify();

        verifyNoInteractions(catalogs, gateways, gateway, pricing, quotas, store, queue, events);
    }

    @Test
    void rejectsAStartWhenNoPriceRuleCanQuoteTheMedia() {
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(Map.of());
        when(catalog.validate(any(), any(), any(), any(), any(), anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.error(new ApiException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "ai-price-rule-missing",
                        "当前时间没有可用的价格规则。")));

        StepVerifier.create(tasks.start(ALICE, request(), "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(503);
                            assertThat(api.getCode()).isEqualTo("ai-price-rule-missing");
                        }))
                .verify();

        verifyNoInteractions(quotas);
        verify(store, never()).insertIfAbsent(any(), anyInt());
        verify(queue, never()).enqueue(any(), anyString());
        verifyNoInteractions(gateway);
    }

    @Test
    void rejectsAStartWhenTheServerReservationFails() {
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(Map.of());
        when(catalog.validate(any(), any(), any(), any(), any(), anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.error(new ApiException(
                        HttpStatus.TOO_MANY_REQUESTS,
                        "ai-quota-insufficient",
                        "剩余配额不足。")));

        StepVerifier.create(tasks.start(ALICE, request(), "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(429);
                            assertThat(api.getCode()).isEqualTo("ai-quota-insufficient");
                        }))
                .verify();

        verify(store, never()).insertIfAbsent(any(), anyInt());
        verify(queue, never()).enqueue(any(), anyString());
        verifyNoInteractions(gateway);
    }

    @Test
    void releasesTheReservationWhenTaskInsertionFails() {
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(Map.of("ratio", "1:1"));
        when(catalog.validate(any(), any(), any(), any(), any(), anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, RESERVATION_TASK_ID)));
        when(store.insertIfAbsent(any(), anyInt()))
                .thenReturn(Mono.error(new IllegalStateException("insert unavailable")));
        when(quotas.release(RESERVATION_ID))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, RESERVATION_TASK_ID)));

        StepVerifier.create(tasks.start(ALICE, request(), "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessage("insert unavailable"))
                .verify();

        verify(quotas).release(RESERVATION_ID);
        verifyNoInteractions(queue, events);
    }

    @Test
    void releasesTheNewReservationWhenAConcurrentIdempotencyInsertWins() {
        var existing = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.QUEUED,
                false,
                null);
        var normalized = Map.<String, Object>of("ratio", "1:1");
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(normalized);
        when(catalog.validate(any(), any(), any(), any(), any(), anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, RESERVATION_TASK_ID)));
        when(store.insertIfAbsent(any(), anyInt())).thenReturn(Mono.just(
                new GenerationTaskStore.Insertion(existing, false)));
        when(quotas.release(RESERVATION_ID))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, RESERVATION_TASK_ID)));

        StepVerifier.create(tasks.start(ALICE, request(), "request-1"))
                .assertNext(result -> {
                    assertThat(result.created()).isFalse();
                    assertThat(result.task().id()).isEqualTo(existing.id());
                })
                .verifyComplete();

        verify(quotas).release(RESERVATION_ID);
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void keepsTheExistingTaskWhenTheNewReservationReleaseFailsAndAuditsTheReservation() {
        var existing = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.QUEUED,
                false,
                null);
        var normalized = Map.<String, Object>of("ratio", "1:1");
        var releaseError = new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE, "ai-quota-release-failed", "配额释放暂时不可用。");
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(normalized);
        when(catalog.validate(any(), any(), any(), any(), any(), anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, RESERVATION_TASK_ID)));
        when(store.insertIfAbsent(any(), anyInt())).thenReturn(Mono.just(
                new GenerationTaskStore.Insertion(existing, false)));
        when(quotas.release(RESERVATION_ID)).thenReturn(Mono.error(releaseError));

        StepVerifier.create(tasks.start(ALICE, request(), "request-1"))
                .assertNext(result -> {
                    assertThat(result.created()).isFalse();
                    assertThat(result.task().id()).isEqualTo(existing.id());
                })
                .verifyComplete();

        verify(audit).quotaReleaseFailure(RESERVATION_ID, releaseError);
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void releasesTheReservationAndFailsTheTaskWhenQueueingFails() {
        var created = task(
                RESERVATION_TASK_ID,
                "alice",
                "workspace-a",
                GenerationTask.Status.QUEUED,
                false,
                null);
        var failed = withReservation(
                withStatus(created, GenerationTask.Status.FAILED), RESERVATION_ID);
        var normalized = Map.<String, Object>of("ratio", "1:1");
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(normalized);
        when(catalog.validate(any(), any(), any(), any(), any(), anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, RESERVATION_TASK_ID)));
        when(store.insertIfAbsent(any(), anyInt())).thenReturn(Mono.just(
                new GenerationTaskStore.Insertion(created, true)));
        when(events.publish(eq(created), eq(GenerationTaskEvents.TASK_QUEUED), any()))
                .thenReturn(Mono.empty());
        when(queue.enqueue(created.id(), "created"))
                .thenReturn(Mono.error(new IllegalStateException("queue unavailable")));
        when(store.fail(
                        eq(created.id()),
                        isNull(),
                        any(),
                        eq("generation-queue-unavailable"),
                        anyString(),
                        eq(false),
                        isNull(),
                        any(Instant.class)))
                .thenReturn(Mono.just(failed));
        when(events.publish(eq(failed), eq(GenerationTaskEvents.TASK_FAILED), any()))
                .thenReturn(Mono.empty());
        when(quotas.release(RESERVATION_ID))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, RESERVATION_TASK_ID)));

        StepVerifier.create(tasks.start(ALICE, request(), "request-1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(503);
                            assertThat(api.getCode()).isEqualTo("generation-queue-unavailable");
                        }))
                .verify();

        verify(store).fail(
                eq(created.id()),
                isNull(),
                any(),
                eq("generation-queue-unavailable"),
                anyString(),
                eq(false),
                isNull(),
                any(Instant.class));
        verify(quotas, org.mockito.Mockito.atLeastOnce()).release(RESERVATION_ID);
    }

    @Test
    void cancelsALocalTaskWithoutCallingTheProvider() {
        var queued = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.QUEUED,
                false,
                null);
        var cancelled = withStatus(queued, GenerationTask.Status.CANCELLED);
        when(store.findById(queued.id())).thenReturn(Mono.just(queued));
        when(cancellations.markTask(queued.id())).thenReturn(Mono.empty());
        when(store.cancel(eq(queued.id()), any(), isNull(), isNull(), any(Instant.class)))
                .thenReturn(Mono.just(cancelled));
        when(events.publish(eq(cancelled), eq(GenerationTaskEvents.TASK_CANCELLED), any()))
                .thenReturn(Mono.empty());

        StepVerifier.create(tasks.cancel(ALICE, queued.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.CANCELLED))
                .verifyComplete();

        verify(cancellations).markTask(queued.id());
        verify(cancellations, never()).markRun(any());
        verifyNoInteractions(gateways);
    }

    @Test
    void listsEveryTaskForAdministrativeInspection() {
        var queued = task(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                GenerationTask.Status.QUEUED,
                false,
                null);
        when(store.listAll(isNull(), eq(20))).thenReturn(Flux.just(queued));
        stubTaskNames("bob", "鲍勃", "Seedream 4.0");

        var result = tasks.listAll(null, 20).block();

        assertThat(result).isNotNull();
        assertThat(result.items()).extracting(GenerationTaskSummary::id)
                .containsExactly(queued.id());
        assertThat(result.items().getFirst().ownerId()).isEqualTo("bob");
        assertThat(result.items().getFirst().ownerName()).isEqualTo("鲍勃");
        assertThat(result.items().getFirst().modelId()).isEqualTo(MODEL_ID);
        assertThat(result.items().getFirst().modelName()).isEqualTo("Seedream 4.0");
        assertThat(result.items().getFirst().workspaceId()).isEqualTo("workspace-b");
        assertThat(result.items().getFirst().workspaceName()).isEqualTo("工作区 B");
    }

    @Test
    void listsFailedTasksWithAdministrativeNotes() {
        var failed = task(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                GenerationTask.Status.FAILED,
                true,
                "provider-task-1");
        var cancelled = task(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                GenerationTask.Status.CANCELLED,
                false,
                null);
        var note = new GenerationTaskNote(
                failed.id(), "供应商持续限流，等待平台恢复", "admin", NOW);
        when(store.listFailed(isNull(), eq(20))).thenReturn(Flux.just(failed, cancelled));
        when(store.findNotesByTaskIds(List.of(failed.id(), cancelled.id())))
                .thenReturn(Flux.just(note));
        stubTaskNames("bob", "鲍勃", "Seedream 4.0");

        var result = tasks.listFailed(null, 20).block();

        assertThat(result).isNotNull();
        assertThat(result.items()).hasSize(2);
        assertThat(result.items().getFirst().task().status())
                .isEqualTo(GenerationTask.Status.FAILED);
        assertThat(result.items().getLast().task().status())
                .isEqualTo(GenerationTask.Status.CANCELLED);
        assertThat(result.items().getFirst().adminNote())
                .isEqualTo("供应商持续限流，等待平台恢复");
        assertThat(result.items().getLast().adminNote()).isNull();
        assertThat(result.items().getFirst().adminNoteUpdatedBy()).isEqualTo("admin");
        assertThat(result.items().getFirst().adminNoteUpdatedAt()).isEqualTo(NOW);
        assertThat(result.items().getFirst().adminNoteSource()).isEqualTo("task");
        assertThat(result.items().getLast().adminNoteSource()).isNull();
    }

    @Test
    void updatesTheAdministrativeNoteOnAFailedTask() {
        var failed = task(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                GenerationTask.Status.FAILED,
                true,
                "provider-task-1");
        var saved = new GenerationTaskNote(failed.id(), "复核供应商响应", "admin", NOW);
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.upsertNote(
                        eq(failed.id()),
                        eq("复核供应商响应"),
                        eq("admin"),
                        any(Instant.class)))
                .thenReturn(Mono.just(saved));
        stubTaskNames("bob", "鲍勃", "Seedream 4.0");

        var result = tasks.updateNote(failed.id(), "  复核供应商响应  ", "admin", false).block();

        assertThat(result).isNotNull();
        assertThat(result.adminNote()).isEqualTo("复核供应商响应");
        assertThat(result.adminNoteUpdatedBy()).isEqualTo("admin");
        verify(store).upsertNote(eq(failed.id()), eq("复核供应商响应"), eq("admin"), any(Instant.class));
    }

    @Test
    void updatesTheAdministrativeNoteOnACancelledTask() {
        var cancelled = task(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                GenerationTask.Status.CANCELLED,
                false,
                null);
        var saved = new GenerationTaskNote(cancelled.id(), "用户取消，已确认无残留请求", "admin", NOW);
        when(store.findById(cancelled.id())).thenReturn(Mono.just(cancelled));
        when(store.upsertNote(
                        eq(cancelled.id()),
                        eq("用户取消，已确认无残留请求"),
                        eq("admin"),
                        any(Instant.class)))
                .thenReturn(Mono.just(saved));
        stubTaskNames("bob", "鲍勃", "Seedream 4.0");

        var result = tasks.updateNote(cancelled.id(), "用户取消，已确认无残留请求", "admin", false).block();

        assertThat(result).isNotNull();
        assertThat(result.task().status()).isEqualTo(GenerationTask.Status.CANCELLED);
        assertThat(result.adminNote()).isEqualTo("用户取消，已确认无残留请求");
    }

    @Test
    void clearsTheAdministrativeNoteOnAFailedTask() {
        var failed = task(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                GenerationTask.Status.FAILED,
                true,
                "provider-task-1");
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.deleteNote(failed.id())).thenReturn(Mono.empty());
        stubTaskNames("bob", "鲍勃", "Seedream 4.0");

        var result = tasks.updateNote(failed.id(), "   ", "admin", false).block();

        assertThat(result).isNotNull();
        assertThat(result.adminNote()).isNull();
        assertThat(result.adminNoteUpdatedBy()).isNull();
        verify(store).deleteNote(failed.id());
    }

    @Test
    void listsFailedTasksWithInheritedErrorCodeNotesAndTaskOverrides() {
        var taskNoted = withFailure(
                task(
                        UUID.randomUUID(),
                        "bob",
                        "workspace-b",
                        GenerationTask.Status.FAILED,
                        true,
                        "provider-task-1"),
                "generation-x");
        var inherited = withFailure(
                task(
                        UUID.randomUUID(),
                        "bob",
                        "workspace-b",
                        GenerationTask.Status.FAILED,
                        false,
                        null),
                "generation-x");
        var other = withFailure(
                task(
                        UUID.randomUUID(),
                        "bob",
                        "workspace-b",
                        GenerationTask.Status.FAILED,
                        false,
                        null),
                "generation-y");
        var taskNote = new GenerationTaskNote(
                taskNoted.id(), "本任务已确认", "admin-a", NOW.minusSeconds(60));
        var errorNote = new GenerationErrorNote("generation-x", "同类错误处理建议", "admin-b", NOW);
        when(store.listFailed(isNull(), eq(20)))
                .thenReturn(Flux.just(taskNoted, inherited, other));
        when(store.findNotesByTaskIds(List.of(taskNoted.id(), inherited.id(), other.id())))
                .thenReturn(Flux.just(taskNote));
        when(store.findErrorNotesByErrorCodes(List.of("generation-x", "generation-y")))
                .thenReturn(Flux.just(errorNote));
        stubTaskNames("bob", "鲍勃", "Seedream 4.0");

        var result = tasks.listFailed(null, 20).block();

        assertThat(result).isNotNull();
        assertThat(result.items().get(0).adminNote()).isEqualTo("本任务已确认");
        assertThat(result.items().get(0).adminNoteSource()).isEqualTo("task");
        assertThat(result.items().get(1).adminNote()).isEqualTo("同类错误处理建议");
        assertThat(result.items().get(1).adminNoteSource()).isEqualTo("error-code");
        assertThat(result.items().get(1).adminNoteUpdatedBy()).isEqualTo("admin-b");
        assertThat(result.items().get(2).adminNote()).isNull();
        assertThat(result.items().get(2).adminNoteSource()).isNull();
    }

    @Test
    void updatesTheSharedErrorCodeNoteAndRemovesTheTaskLevelNote() {
        var failed = withFailure(
                task(
                        UUID.randomUUID(),
                        "bob",
                        "workspace-b",
                        GenerationTask.Status.FAILED,
                        true,
                        "provider-task-1"),
                " Generation-X ");
        var saved = new GenerationErrorNote("generation-x", "检查存储策略", "admin", NOW);
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.upsertErrorNote(eq("generation-x"), eq("检查存储策略"), eq("admin"), any(Instant.class)))
                .thenReturn(Mono.just(saved));
        when(store.deleteNote(failed.id())).thenReturn(Mono.empty());
        stubTaskNames("bob", "鲍勃", "Seedream 4.0");

        var result = tasks.updateNote(failed.id(), "  检查存储策略  ", "admin", true).block();

        assertThat(result).isNotNull();
        assertThat(result.adminNote()).isEqualTo("检查存储策略");
        assertThat(result.adminNoteSource()).isEqualTo("error-code");
        verify(store).upsertErrorNote(eq("generation-x"), eq("检查存储策略"), eq("admin"), any(Instant.class));
        verify(store).deleteNote(failed.id());
        verify(store, never()).upsertNote(any(), anyString(), anyString(), any());
    }

    @Test
    void clearsTheSharedErrorCodeNoteAndTheTaskLevelNoteTogether() {
        var failed = withFailure(
                task(
                        UUID.randomUUID(),
                        "bob",
                        "workspace-b",
                        GenerationTask.Status.FAILED,
                        true,
                        "provider-task-1"),
                "generation-x");
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.deleteErrorNote("generation-x")).thenReturn(Mono.empty());
        when(store.deleteNote(failed.id())).thenReturn(Mono.empty());
        stubTaskNames("bob", "鲍勃", "Seedream 4.0");

        var result = tasks.updateNote(failed.id(), "   ", "admin", true).block();

        assertThat(result).isNotNull();
        assertThat(result.adminNote()).isNull();
        assertThat(result.adminNoteSource()).isNull();
        verify(store).deleteErrorNote("generation-x");
        verify(store).deleteNote(failed.id());
    }

    @Test
    void clearingATaskNoteFallsBackToTheSharedErrorCodeNote() {
        var failed = withFailure(
                task(
                        UUID.randomUUID(),
                        "bob",
                        "workspace-b",
                        GenerationTask.Status.FAILED,
                        true,
                        "provider-task-1"),
                "generation-x");
        var inherited = new GenerationErrorNote("generation-x", "平台统一处理建议", "admin", NOW);
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.deleteNote(failed.id())).thenReturn(Mono.empty());
        when(store.findErrorNotesByErrorCodes(List.of("generation-x")))
                .thenReturn(Flux.just(inherited));
        stubTaskNames("bob", "鲍勃", "Seedream 4.0");

        var result = tasks.updateNote(failed.id(), "   ", "admin", false).block();

        assertThat(result).isNotNull();
        assertThat(result.adminNote()).isEqualTo("平台统一处理建议");
        assertThat(result.adminNoteSource()).isEqualTo("error-code");
        verify(store).deleteNote(failed.id());
        verify(store, never()).deleteErrorNote(anyString());
    }

    @Test
    void rejectsSharedErrorCodeNotesWhenTheTaskHasNoErrorCode() {
        var failed = task(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                GenerationTask.Status.FAILED,
                true,
                "provider-task-1");
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));

        StepVerifier.create(tasks.updateNote(failed.id(), "排查结论", "admin", true))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("generation-task-error-code-required");
                        }))
                .verify();

        verify(store, never()).upsertErrorNote(anyString(), anyString(), anyString(), any());
        verify(store, never()).upsertNote(any(), anyString(), anyString(), any());
    }

    @Test
    void sharedErrorCodeNoteUpdatesAreVisibleToInheritedTasksImmediately() {
        var updatedTask = withFailure(
                task(
                        UUID.randomUUID(),
                        "bob",
                        "workspace-b",
                        GenerationTask.Status.FAILED,
                        true,
                        "provider-task-1"),
                "generation-x");
        var inheritedTask = withFailure(
                task(
                        UUID.randomUUID(),
                        "bob",
                        "workspace-b",
                        GenerationTask.Status.FAILED,
                        false,
                        null),
                "generation-x");
        var updatedNote = new GenerationErrorNote("generation-x", "更新后的排查建议", "admin", NOW);
        when(store.findById(updatedTask.id())).thenReturn(Mono.just(updatedTask));
        when(store.upsertErrorNote(eq("generation-x"), eq("更新后的排查建议"), eq("admin"), any(Instant.class)))
                .thenReturn(Mono.just(updatedNote));
        when(store.deleteNote(updatedTask.id())).thenReturn(Mono.empty());
        when(store.listFailed(isNull(), eq(20))).thenReturn(Flux.just(inheritedTask));
        when(store.findNotesByTaskIds(List.of(inheritedTask.id()))).thenReturn(Flux.empty());
        when(store.findErrorNotesByErrorCodes(List.of("generation-x")))
                .thenReturn(Flux.just(updatedNote));
        stubTaskNames("bob", "鲍勃", "Seedream 4.0");

        var updated = tasks.updateNote(updatedTask.id(), "更新后的排查建议", "admin", true).block();
        var listed = tasks.listFailed(null, 20).block();

        assertThat(updated).isNotNull();
        assertThat(updated.adminNote()).isEqualTo("更新后的排查建议");
        assertThat(listed).isNotNull();
        assertThat(listed.items().getFirst().adminNote()).isEqualTo("更新后的排查建议");
        assertThat(listed.items().getFirst().adminNoteSource()).isEqualTo("error-code");
    }

    @Test
    void rejectsNotesForNonFailedTasks() {
        var succeeded = task(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                GenerationTask.Status.SUCCEEDED,
                true,
                "provider-task-1");
        when(store.findById(succeeded.id())).thenReturn(Mono.just(succeeded));

        StepVerifier.create(tasks.updateNote(succeeded.id(), "复核响应", "admin", false))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("generation-task-note-not-allowed");
                        }))
                .verify();

        verify(store, never()).upsertNote(any(), anyString(), anyString(), any());
    }

    @Test
    void rejectsOverlongAdministrativeNotesBeforeLoadingTheTask() {
        StepVerifier.create(tasks.updateNote(UUID.randomUUID(), "x".repeat(2001), "admin", false))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("generation-task-note-too-long");
                        }))
                .verify();

        verifyNoInteractions(store);
    }

    @Test
    void returnsStatusAcrossOwnerAndWorkspaceForAdministrativeInspection() {
        var running = task(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                GenerationTask.Status.PROVIDER_RUNNING,
                true,
                "provider-task-1");
        when(store.findById(running.id())).thenReturn(Mono.just(running));
        when(store.listAttempts(running.id()))
                .thenReturn(Flux.just(attempt(UUID.randomUUID(), GenerationTask.AttemptStatus.RUNNING)));
        stubTaskNames("bob", "鲍勃", "Seedream 4.0");

        StepVerifier.create(tasks.statusAny(running.id()))
                .assertNext(view -> {
                    assertThat(view.task().id()).isEqualTo(running.id());
                    assertThat(view.task().status()).isEqualTo(GenerationTask.Status.PROVIDER_RUNNING);
                    assertThat(view.task().ownerName()).isEqualTo("鲍勃");
                    assertThat(view.task().modelName()).isEqualTo("Seedream 4.0");
                    assertThat(view.attempts()).hasSize(1);
                })
                .verifyComplete();
    }

    @Test
    void returnsParentTaskAndAssetNamesInTheStatusView() {
        var parentTaskId = UUID.randomUUID();
        var parentAssetId = UUID.randomUUID();
        var running = new GenerationTask(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                null,
                null,
                parentTaskId,
                parentAssetId,
                GenerationTask.MediaType.IMAGE,
                GenerationTask.Operation.TEXT,
                MODEL_ID,
                "prompt",
                Map.of(),
                List.of(),
                GenerationTask.Status.PROVIDER_RUNNING,
                true,
                "provider-task-1",
                List.of(),
                null,
                null,
                null,
                "idempotency",
                NOW,
                NOW,
                null);
        when(store.findById(running.id())).thenReturn(Mono.just(running));
        when(store.findById(parentTaskId))
                .thenReturn(Mono.just(task(
                        parentTaskId,
                        "bob",
                        "workspace-b",
                        GenerationTask.Status.SUCCEEDED,
                        true,
                        "provider-task-0")));
        when(assets.findById(parentAssetId)).thenReturn(Mono.just(parentAsset(parentAssetId)));
        when(store.listAttempts(running.id())).thenReturn(Flux.empty());
        stubTaskNames("bob", "鲍勃", "Seedream 4.0");

        StepVerifier.create(tasks.statusAny(running.id()))
                .assertNext(view -> {
                    assertThat(view.parentTaskId()).isEqualTo(parentTaskId);
                    assertThat(view.parentTaskPrompt()).isEqualTo("prompt");
                    assertThat(view.parentAssetId()).isEqualTo(parentAssetId);
                    assertThat(view.parentAssetName()).isEqualTo("父资产");
                    assertThat(view.task().workspaceName()).isEqualTo("工作区 B");
                })
                .verifyComplete();
    }

    @Test
    void fallsBackToIdentifiersWhenOwnerAndModelNamesAreUnavailable() {
        var queued = task(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                GenerationTask.Status.QUEUED,
                false,
                null);
        when(store.listAll(isNull(), eq(20))).thenReturn(Flux.just(queued));
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.empty());

        var result = tasks.listAll(null, 20).block();

        assertThat(result).isNotNull();
        assertThat(result.items().getFirst().ownerId()).isEqualTo("bob");
        assertThat(result.items().getFirst().ownerName()).isNull();
        assertThat(result.items().getFirst().modelId()).isEqualTo(MODEL_ID);
        assertThat(result.items().getFirst().modelName()).isNull();
    }

    @Test
    void refusesStatusForTaskInAnotherWorkspace() {
        var running = task(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                GenerationTask.Status.PROVIDER_RUNNING,
                true,
                "provider-task-1");
        when(store.findById(running.id())).thenReturn(Mono.just(running));

        StepVerifier.create(tasks.status(ALICE, running.id()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("generation-task-not-found");
                        }))
                .verify();
    }

    @Test
    void returnsResultAcrossOwnerAndWorkspaceForAdministrativeInspection() {
        var succeeded = task(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                GenerationTask.Status.SUCCEEDED,
                true,
                "provider-task-1");
        when(store.findById(succeeded.id())).thenReturn(Mono.just(succeeded));
        when(fileRecords.list(any())).thenReturn(Mono.just(new ListResult<>(
                List.of(storageFile(succeeded.id(), "file-1")))));

        StepVerifier.create(tasks.resultAny(succeeded.id()))
                .assertNext(result -> {
                    assertThat(result.registrationState()).isEqualTo("registration-pending");
                    assertThat(result.storageFiles())
                            .extracting(GenerationTaskResultView.ArchivedResult::fileId)
                            .containsExactly("file-1");
                })
                .verifyComplete();
    }

    @Test
    void rejectsResultForAnyTaskThatHasNotSucceeded() {
        var running = task(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                GenerationTask.Status.PROVIDER_RUNNING,
                true,
                "provider-task-1");
        when(store.findById(running.id())).thenReturn(Mono.just(running));

        StepVerifier.create(tasks.resultAny(running.id()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("generation-task-not-finished");
                        }))
                .verify();

        verify(fileRecords, never()).list(any());
    }

    @Test
    void reportsArchivedFilesWithoutLogicalAssetsAsRegistrationPending() {
        var succeeded = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.SUCCEEDED,
                true,
                "provider-task-1");
        when(store.findById(succeeded.id())).thenReturn(Mono.just(succeeded));
        when(fileRecords.list(any())).thenReturn(Mono.just(new ListResult<>(
                List.of(storageFile(succeeded.id(), "file-1")))));

        StepVerifier.create(tasks.result(ALICE, succeeded.id()))
                .assertNext(result -> {
                    assertThat(result.registrationState()).isEqualTo("registration-pending");
                    assertThat(result.message()).isEqualTo("结果已归档为 StorageFile，逻辑资产登记尚未完成。");
                    assertThat(result.storageFiles())
                            .extracting(GenerationTaskResultView.ArchivedResult::fileId)
                            .containsExactly("file-1");
                })
                .verifyComplete();
    }

    @Test
    void reportsRegisteredWhenResultAssetsExist() {
        var succeeded = withResultAssets(
                task(
                        UUID.randomUUID(),
                        "alice",
                        "workspace-a",
                        GenerationTask.Status.SUCCEEDED,
                        true,
                        "provider-task-1"),
                List.of("asset-1"));
        when(store.findById(succeeded.id())).thenReturn(Mono.just(succeeded));
        when(fileRecords.list(any())).thenReturn(Mono.just(new ListResult<>(List.of())));

        StepVerifier.create(tasks.result(ALICE, succeeded.id()))
                .assertNext(result -> {
                    assertThat(result.registrationState()).isEqualTo("registered");
                    assertThat(result.message()).isEqualTo("生成结果已登记为逻辑资产。");
                    assertThat(result.resultAssetIds()).containsExactly("asset-1");
                })
                .verifyComplete();
    }

    @Test
    void reportsNotArchivedWhenNoResultAssetsOrStorageFilesExist() {
        var succeeded = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.SUCCEEDED,
                true,
                "provider-task-1");
        when(store.findById(succeeded.id())).thenReturn(Mono.just(succeeded));
        when(fileRecords.list(any())).thenReturn(Mono.just(new ListResult<>(List.of())));

        StepVerifier.create(tasks.result(ALICE, succeeded.id()))
                .assertNext(result -> {
                    assertThat(result.registrationState()).isEqualTo("not-archived");
                    assertThat(result.message()).isEqualTo("任务成功但没有可用的归档结果。");
                    assertThat(result.storageFiles()).isEmpty();
                })
                .verifyComplete();
    }

    @Test
    void batchResultsSkipUnownedAndMissingTasks() {
        var owned = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.SUCCEEDED,
                true,
                "provider-task-1");
        var unowned = task(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                GenerationTask.Status.SUCCEEDED,
                true,
                "provider-task-2");
        var missingId = UUID.randomUUID();
        when(store.findById(owned.id())).thenReturn(Mono.just(owned));
        when(store.findById(unowned.id())).thenReturn(Mono.just(unowned));
        when(store.findById(missingId)).thenReturn(Mono.empty());
        when(fileRecords.list(any())).thenReturn(Mono.just(new ListResult<>(List.of())));

        StepVerifier.create(tasks.results(ALICE, List.of(owned.id(), unowned.id(), missingId)))
                .assertNext(items -> {
                    assertThat(items).hasSize(1);
                    assertThat(items.getFirst().taskId()).isEqualTo(owned.id());
                })
                .verifyComplete();
    }

    @Test
    void forceCancelsAnotherOwnersLocalTask() {
        var queued = task(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                GenerationTask.Status.QUEUED,
                false,
                null);
        var cancelled = withStatus(queued, GenerationTask.Status.CANCELLED);
        when(store.findById(queued.id())).thenReturn(Mono.just(queued));
        when(cancellations.markTask(queued.id())).thenReturn(Mono.empty());
        when(store.cancel(eq(queued.id()), any(), isNull(), isNull(), any(Instant.class)))
                .thenReturn(Mono.just(cancelled));
        when(events.publish(eq(cancelled), eq(GenerationTaskEvents.TASK_CANCELLED), any()))
                .thenReturn(Mono.empty());

        StepVerifier.create(tasks.forceCancel(queued.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.CANCELLED))
                .verifyComplete();

        verify(cancellations).markTask(queued.id());
        verify(cancellations, never()).markRun(any());
        verifyNoInteractions(gateways);
    }

    @Test
    void asksTheProviderToCancelAfterAcceptance() {
        var attempt = attempt(UUID.randomUUID(), GenerationTask.AttemptStatus.RUNNING);
        var running = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.PROVIDER_RUNNING,
                true,
                "provider-task-1");
        var withAttempt = new GenerationTask(
                running.id(),
                running.ownerId(),
                running.workspaceId(),
                running.sessionId(),
                running.runId(),
                running.parentTaskId(),
                running.parentAssetId(),
                running.mediaType(),
                running.operation(),
                running.modelId(),
                running.prompt(),
                running.settings(),
                running.inputAssetIds(),
                running.status(),
                running.providerRequestSent(),
                running.providerTaskId(),
                running.resultAssetIds(),
                running.errorCode(),
                running.errorMessage(),
                running.quotaReservationId(),
                running.idempotencyKey(),
                running.createdAt(),
                running.startedAt(),
                running.finishedAt());
        var cancelled = withStatus(withAttempt, GenerationTask.Status.CANCELLED);
        when(store.findById(withAttempt.id())).thenReturn(Mono.just(withAttempt));
        when(cancellations.markTask(withAttempt.id())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(store.listAttempts(withAttempt.id())).thenReturn(Flux.just(attempt));
        when(gateway.cancel(any())).thenReturn(Mono.empty());
        when(store.cancel(eq(withAttempt.id()), any(), isNull(), isNull(), any(Instant.class)))
                .thenReturn(Mono.just(cancelled));
        when(events.publish(eq(cancelled), eq(GenerationTaskEvents.TASK_CANCELLED), any()))
                .thenReturn(Mono.empty());

        StepVerifier.create(tasks.cancel(ALICE, withAttempt.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.CANCELLED))
                .verifyComplete();

        var reference = ArgumentCaptor.forClass(MediaGenerationGateway.Reference.class);
        verify(gateway).cancel(reference.capture());
        assertThat(reference.getValue().clientReference()).isEqualTo(attempt.id().toString());
        assertThat(reference.getValue().providerTaskId()).isEqualTo("provider-task-1");
        assertThat(reference.getValue().channelId()).isEqualTo(attempt.channelId());
        assertThat(reference.getValue().providerModel()).isEqualTo("provider-model-a");
        assertThat(reference.getValue().mediaType()).isEqualTo(GenerationTask.MediaType.IMAGE);
    }

    @Test
    void refusesToRetryWhileTheProviderTaskIsStillActive() {
        var attempt = attempt(UUID.randomUUID(), GenerationTask.AttemptStatus.RUNNING);
        var failed = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.FAILED,
                true,
                "provider-task-1");
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.countAttempts(failed.id())).thenReturn(Mono.just(1L));
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(store.listAttempts(failed.id())).thenReturn(Flux.just(attempt));
        when(gateway.find(any())).thenReturn(Mono.just(new MediaGenerationGateway.State(
                MediaGenerationGateway.Phase.RUNNING,
                "provider-task-1",
                null,
                null,
                null,
                null)));

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("generation-provider-task-active");
                        }))
                .verify();

        verify(store, never()).retry(any(), anyBoolean(), any(), any(), any());
        verify(queue, never()).enqueue(any(), anyString());
        verifyNoInteractions(pricing, quotas);
    }

    @Test
    void resubmitsAFailedImageTaskWithoutAProviderTaskReference() {
        var failed = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.FAILED,
                true,
                null);
        var attempt = failedAttempt(failed.id(), ProviderFailureClassifier.UNAVAILABLE_CODE);
        var retryQueued = withReservation(
                withStatus(failed, GenerationTask.Status.RETRY_QUEUED),
                RETRY_RESERVATION_ID);
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.countAttempts(failed.id())).thenReturn(Mono.just(1L));
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(store.listAttempts(failed.id())).thenReturn(Flux.just(attempt));
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        any(),
                        anyList()))
                .thenReturn(Mono.empty());
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(failed.settings());
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(
                        RETRY_RESERVATION_ID, failed.id())));
        when(store.retry(failed.id(), false, null, RETRY_RESERVATION_ID, failed.settings()))
                .thenReturn(Mono.just(retryQueued));
        when(events.publish(eq(retryQueued), eq(GenerationTaskEvents.TASK_QUEUED), any()))
                .thenReturn(Mono.empty());
        when(queue.enqueue(retryQueued.id(), "retry")).thenReturn(Mono.just("2-0"));

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.RETRY_QUEUED))
                .verifyComplete();

        verify(gateway, never()).find(any());
        verify(store).retry(failed.id(), false, null, RETRY_RESERVATION_ID, failed.settings());
    }

    @Test
    void resumesArchivingWhenProviderReportsSuccessOnRetry() {
        var attempt = attempt(UUID.randomUUID(), GenerationTask.AttemptStatus.RUNNING);
        var failed = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.FAILED,
                true,
                "provider-task-1");
        var retryQueued = withReservation(
                withStatus(failed, GenerationTask.Status.RETRY_QUEUED),
                RETRY_RESERVATION_ID);
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.countAttempts(failed.id())).thenReturn(Mono.just(1L));
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(store.listAttempts(failed.id())).thenReturn(Flux.just(attempt));
        when(gateway.find(any())).thenReturn(Mono.just(new MediaGenerationGateway.State(
                MediaGenerationGateway.Phase.SUCCEEDED,
                "provider-task-1",
                null,
                null,
                null,
                new MediaGenerationGateway.Result(List.of()))));
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        any(),
                        anyList()))
                .thenReturn(Mono.empty());
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(failed.settings());
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(
                        RETRY_RESERVATION_ID, failed.id())));
        when(store.retry(
                        failed.id(),
                        true,
                        "provider-task-1",
                        RETRY_RESERVATION_ID,
                        failed.settings()))
                .thenReturn(Mono.just(retryQueued));
        when(events.publish(eq(retryQueued), eq(GenerationTaskEvents.TASK_QUEUED), any()))
                .thenReturn(Mono.empty());
        when(queue.enqueue(retryQueued.id(), "retry")).thenReturn(Mono.just("2-0"));

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.RETRY_QUEUED))
                .verifyComplete();

        verify(store).retry(
                failed.id(), true, "provider-task-1", RETRY_RESERVATION_ID, failed.settings());
        var reservationRequest = ArgumentCaptor.forClass(AiQuotas.ReservationRequest.class);
        verify(quotas).reserve(eq(ALICE), anyCollection(), reservationRequest.capture());
        assertThat(reservationRequest.getValue().taskId()).isEqualTo(failed.id());
        assertThat(reservationRequest.getValue().idempotencyKey())
                .startsWith("generation-retry:" + failed.id());
        verify(queue).enqueue(retryQueued.id(), "retry");
    }

    @Test
    void reusesSpeechCharacterBillingWhenRetryingAFailedTask() {
        var voiceId = UUID.randomUUID();
        var failed = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.FAILED,
                false,
                null,
                GenerationTask.MediaType.AUDIO,
                GenerationTask.Operation.SPEECH,
                "你好世界！",
                Map.of("rate", 1.0, "voiceId", voiceId.toString()));
        var retryQueued = withReservation(
                withStatus(failed, GenerationTask.Status.RETRY_QUEUED),
                RETRY_RESERVATION_ID);
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.countAttempts(failed.id())).thenReturn(Mono.just(0L));
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(speechProfile("qwen-tts")));
        when(voices.requireUsableForSpeech(ALICE, voiceId)).thenReturn(Mono.just(voice(voiceId)));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        var normalized = Map.<String, Object>of("rate", 1.0, "voiceId", voiceId.toString());
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.AUDIO), eq(failed.settings())))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.AUDIO),
                        eq(GenerationTask.Operation.SPEECH),
                        eq(failed.prompt()),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(
                        RETRY_RESERVATION_ID, failed.id())));
        when(store.retry(failed.id(), false, null, RETRY_RESERVATION_ID, normalized))
                .thenReturn(Mono.just(retryQueued));
        when(events.publish(eq(retryQueued), eq(GenerationTaskEvents.TASK_QUEUED), any()))
                .thenReturn(Mono.empty());
        when(queue.enqueue(retryQueued.id(), "retry")).thenReturn(Mono.just("2-0"));

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.RETRY_QUEUED))
                .verifyComplete();

        var units = ArgumentCaptor.forClass(Map.class);
        verify(pricing).quoteMedia(eq(MODEL_ID), units.capture(), eq(NOW));
        assertThat(units.getValue())
                .containsEntry("request", BigDecimal.ONE)
                .containsEntry("tts_character", new BigDecimal("5"));
    }

    @Test
    void mergesVoiceLanguageAndLegacyStyleWhenRetryingSpeech() {
        var voiceId = UUID.randomUUID();
        var raw = Map.<String, Object>of("rate", 1.0, "voiceId", voiceId.toString());
        var normalized =
                Map.<String, Object>of("format", "wav", "rate", 1.0, "voiceId", voiceId.toString());
        var merged = Map.<String, Object>of(
                "format",
                "wav",
                "instruction",
                "用温柔的语气朗读",
                "language",
                "ja",
                "rate",
                1.0,
                "voiceId",
                voiceId.toString());
        var failed = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.FAILED,
                false,
                null,
                GenerationTask.MediaType.AUDIO,
                GenerationTask.Operation.SPEECH,
                "こんにちは",
                raw);
        var retryQueued = withReservation(
                withStatus(failed, GenerationTask.Status.RETRY_QUEUED),
                RETRY_RESERVATION_ID);
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.countAttempts(failed.id())).thenReturn(Mono.just(0L));
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any()))
                .thenReturn(Mono.just(speechProfile("qwen-audio-3.1-tts-plus")));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.AUDIO), any()))
                .thenAnswer(invocation -> {
                    Map<String, Object> settings = invocation.getArgument(2);
                    return settings.containsKey("language") || settings.containsKey("instruction")
                            ? merged
                            : normalized;
                });
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.AUDIO),
                        eq(GenerationTask.Operation.SPEECH),
                        eq(failed.prompt()),
                        any(),
                        anyList()))
                .thenReturn(Mono.empty());
        when(voices.requireUsableForSpeech(ALICE, voiceId))
                .thenReturn(Mono.just(voice(
                        voiceId,
                        "cloned",
                        "qwen",
                        "qwen-audio-3.1-tts-plus",
                        "provider-voice-a",
                        Map.of("style", "用温柔的语气朗读", "language", "ja"))));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW))).thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(RETRY_RESERVATION_ID, failed.id())));
        when(store.retry(
                        eq(failed.id()), eq(false), isNull(), eq(RETRY_RESERVATION_ID), any()))
                .thenReturn(Mono.just(retryQueued));
        when(events.publish(eq(retryQueued), eq(GenerationTaskEvents.TASK_QUEUED), any()))
                .thenReturn(Mono.empty());
        when(queue.enqueue(retryQueued.id(), "retry")).thenReturn(Mono.just("2-0"));

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.RETRY_QUEUED))
                .verifyComplete();

        var settings = ArgumentCaptor.forClass(Map.class);
        verify(store).retry(
                eq(failed.id()), eq(false), isNull(), eq(RETRY_RESERVATION_ID), settings.capture());
        assertThat(settings.getValue())
                .containsEntry("language", "ja")
                .containsEntry("instruction", "用温柔的语气朗读");
    }

    @Test
    void releasesTheRetryReservationOnceWhenTheTaskTransitionLosesTheRace() {
        var failed = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.FAILED,
                false,
                null);
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.countAttempts(failed.id())).thenReturn(Mono.just(1L));
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        any(),
                        anyList()))
                .thenReturn(Mono.empty());
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(failed.settings());
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(RETRY_RESERVATION_ID, failed.id())));
        when(store.retry(failed.id(), false, null, RETRY_RESERVATION_ID, failed.settings()))
                .thenReturn(Mono.empty());
        when(quotas.release(RETRY_RESERVATION_ID))
                .thenReturn(Mono.just(reservation(RETRY_RESERVATION_ID, failed.id())));

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("generation-task-not-retryable");
                        }))
                .verify();

        verify(quotas, times(1)).release(RETRY_RESERVATION_ID);
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void releasesTheRetryReservationOnceWhenQueueingFails() {
        var failed = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.FAILED,
                false,
                null);
        var retryQueued = withReservation(
                withStatus(failed, GenerationTask.Status.RETRY_QUEUED),
                RETRY_RESERVATION_ID);
        var failedAgain = withStatus(retryQueued, GenerationTask.Status.FAILED);
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.countAttempts(failed.id())).thenReturn(Mono.just(1L));
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        any(),
                        anyList()))
                .thenReturn(Mono.empty());
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(failed.settings());
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(RETRY_RESERVATION_ID, failed.id())));
        when(store.retry(failed.id(), false, null, RETRY_RESERVATION_ID, failed.settings()))
                .thenReturn(Mono.just(retryQueued));
        when(events.publish(eq(retryQueued), eq(GenerationTaskEvents.TASK_QUEUED), any()))
                .thenReturn(Mono.empty());
        when(queue.enqueue(retryQueued.id(), "retry"))
                .thenReturn(Mono.error(new IllegalStateException("queue unavailable")));
        when(store.fail(
                        eq(retryQueued.id()),
                        isNull(),
                        eq(Set.of(GenerationTask.Status.RETRY_QUEUED)),
                        eq("generation-queue-unavailable"),
                        anyString(),
                        eq(false),
                        isNull(),
                        any(Instant.class)))
                .thenReturn(Mono.just(failedAgain));
        when(quotas.release(RETRY_RESERVATION_ID))
                .thenReturn(Mono.just(reservation(RETRY_RESERVATION_ID, failed.id())));

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(503);
                            assertThat(api.getCode()).isEqualTo("generation-queue-unavailable");
                        }))
                .verify();

        verify(quotas, times(1)).release(RETRY_RESERVATION_ID);
    }

    @Test
    void refusesToRetryWhenStoredSettingsNoLongerValidate() {
        var failed = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.FAILED,
                false,
                null);
        var normalized = Map.<String, Object>of("duration", 5);
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.countAttempts(failed.id())).thenReturn(Mono.just(1L));
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), eq(failed.settings())))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.error(new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "generation-duration-invalid",
                        "生成时长不在模型支持范围内。")));

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("generation-duration-invalid");
                        }))
                .verify();

        verifyNoInteractions(pricing, quotas);
        verify(store, never()).retry(any(), anyBoolean(), any(), any(), any());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void normalizesLegacySettingsBeforePersistingARetry() {
        var failed = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.FAILED,
                false,
                null,
                GenerationTask.MediaType.IMAGE,
                GenerationTask.Operation.TEXT,
                "prompt",
                Map.of());
        var normalized = Map.<String, Object>of("resolution", "720P", "n", 1);
        var retryQueued = withReservation(
                withStatus(failed, GenerationTask.Status.RETRY_QUEUED),
                RETRY_RESERVATION_ID);
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.countAttempts(failed.id())).thenReturn(Mono.just(1L));
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), eq(Map.of())))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(RETRY_RESERVATION_ID, failed.id())));
        when(store.retry(failed.id(), false, null, RETRY_RESERVATION_ID, normalized))
                .thenReturn(Mono.just(retryQueued));
        when(events.publish(eq(retryQueued), eq(GenerationTaskEvents.TASK_QUEUED), any()))
                .thenReturn(Mono.empty());
        when(queue.enqueue(retryQueued.id(), "retry")).thenReturn(Mono.just("2-0"));

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.RETRY_QUEUED))
                .verifyComplete();

        verify(store).retry(failed.id(), false, null, RETRY_RESERVATION_ID, normalized);
    }

    @Test
    void refusesToRetryWhenAStoredVoiceIsNoLongerUsable() {
        var voiceId = UUID.randomUUID();
        var failed = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.FAILED,
                false,
                null,
                GenerationTask.MediaType.AUDIO,
                GenerationTask.Operation.SPEECH,
                "你好世界",
                Map.of("voiceId", voiceId.toString()));
        var normalized = Map.<String, Object>of("voiceId", voiceId.toString(), "rate", 1.0);
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.countAttempts(failed.id())).thenReturn(Mono.just(1L));
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(audioProfile()));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.AUDIO), eq(failed.settings())))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.AUDIO),
                        eq(GenerationTask.Operation.SPEECH),
                        any(),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
        when(voices.requireUsableForSpeech(ALICE, voiceId))
                .thenReturn(Mono.error(new ApiException(
                        HttpStatus.CONFLICT,
                        "voice-not-active",
                        "只有已启用的音色可以用于语音生成。")));

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("voice-not-active");
                        }))
                .verify();

        verifyNoInteractions(pricing, quotas);
        verify(store, never()).retry(any(), anyBoolean(), any(), any(), any());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void refusesToRetryWhenTheServerCannotQuoteTheStoredSettings() {
        var failed = task(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                GenerationTask.Status.FAILED,
                false,
                null);
        when(store.findById(failed.id())).thenReturn(Mono.just(failed));
        when(store.countAttempts(failed.id())).thenReturn(Mono.just(1L));
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile()));
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.IMAGE), any()))
                .thenReturn(failed.settings());
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.IMAGE),
                        eq(GenerationTask.Operation.TEXT),
                        any(),
                        any(),
                        anyList()))
                .thenReturn(Mono.empty());
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.error(new ApiException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "ai-price-rule-missing",
                        "当前时间没有可用的价格规则。")));

        StepVerifier.create(tasks.retry(ALICE, failed.id()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(503);
                            assertThat(api.getCode()).isEqualTo("ai-price-rule-missing");
                        }))
                .verify();

        verifyNoInteractions(quotas);
        verify(store, never()).retry(any(), anyBoolean(), any(), any(), any());
        verify(queue, never()).enqueue(any(), anyString());
    }

    @Test
    void settlesTheReservationWhenATaskSucceeds() {
        var taskId = UUID.randomUUID();
        var attemptId = UUID.randomUUID();
        var succeeded = withReservation(
                task(
                        taskId,
                        "alice",
                        "workspace-a",
                        GenerationTask.Status.SUCCEEDED,
                        false,
                        null),
                RESERVATION_ID);
        when(store.succeed(taskId, attemptId, List.of("asset-1"), NOW))
                .thenReturn(Mono.just(succeeded));
        when(quotas.settleReserved(RESERVATION_ID))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, taskId)));

        StepVerifier.create(tasks.succeed(taskId, attemptId, List.of("asset-1")))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.SUCCEEDED))
                .verifyComplete();

        verify(quotas).settleReserved(RESERVATION_ID);
        verify(quotas, never()).release(any());
    }

    @Test
    void keepsTheSuccessfulResultWhenSettlementAndItsAuditFail() {
        var taskId = UUID.randomUUID();
        var attemptId = UUID.randomUUID();
        var succeeded = withReservation(
                task(
                        taskId,
                        "alice",
                        "workspace-a",
                        GenerationTask.Status.SUCCEEDED,
                        false,
                        null),
                RESERVATION_ID);
        var settlementError = new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE, "ai-quota-settlement-failed", "配额结算暂时不可用。");
        when(store.succeed(taskId, attemptId, List.of("asset-1"), NOW))
                .thenReturn(Mono.just(succeeded));
        when(quotas.settleReserved(RESERVATION_ID)).thenReturn(Mono.error(settlementError));
        doThrow(new IllegalStateException("audit unavailable"))
                .when(audit)
                .settlementFailure(succeeded, settlementError);

        StepVerifier.create(tasks.succeed(taskId, attemptId, List.of("asset-1")))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.SUCCEEDED))
                .verifyComplete();

        verify(audit).settlementFailure(succeeded, settlementError);
        verify(quotas, never()).release(any());
    }

    @Test
    void doesNotSettleOrReleaseAgainWhenADuplicateSuccessCallbackIsRejected() {
        var taskId = UUID.randomUUID();
        var attemptId = UUID.randomUUID();
        when(store.succeed(taskId, attemptId, List.of("asset-1"), NOW)).thenReturn(Mono.empty());

        StepVerifier.create(tasks.succeed(taskId, attemptId, List.of("asset-1")))
                .verifyComplete();

        verify(quotas, never()).settleReserved(any());
        verify(quotas, never()).release(any());
    }

    @Test
    void releasesTheReservationWhenATaskFails() {
        var taskId = UUID.randomUUID();
        var attemptId = UUID.randomUUID();
        var failed = withReservation(
                task(
                        taskId,
                        "alice",
                        "workspace-a",
                        GenerationTask.Status.FAILED,
                        true,
                        "provider-task-1"),
                RESERVATION_ID);
        when(store.fail(
                        taskId,
                        attemptId,
                        Set.of(GenerationTask.Status.PROVIDER_RUNNING),
                        "provider-error",
                        "provider failed",
                        true,
                        "provider-task-1",
                        NOW))
                .thenReturn(Mono.just(failed));
        when(quotas.release(RESERVATION_ID))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, taskId)));

        StepVerifier.create(tasks.fail(
                        taskId,
                        attemptId,
                        Set.of(GenerationTask.Status.PROVIDER_RUNNING),
                        "provider-error",
                        "provider failed",
                        true,
                        "provider-task-1"))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.FAILED))
                .verifyComplete();

        verify(quotas).release(RESERVATION_ID);
        verify(quotas, never()).settleReserved(any());
    }

    @Test
    void keepsTheFailedTaskWhenQuotaReleaseFailsAndAuditsTheReservation() {
        var taskId = UUID.randomUUID();
        var attemptId = UUID.randomUUID();
        var failed = withReservation(
                task(
                        taskId,
                        "alice",
                        "workspace-a",
                        GenerationTask.Status.FAILED,
                        true,
                        "provider-task-1"),
                RESERVATION_ID);
        var releaseError = new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE, "ai-quota-release-failed", "配额释放暂时不可用。");
        when(store.fail(
                        taskId,
                        attemptId,
                        Set.of(GenerationTask.Status.PROVIDER_RUNNING),
                        "provider-error",
                        "provider failed",
                        true,
                        "provider-task-1",
                        NOW))
                .thenReturn(Mono.just(failed));
        when(quotas.release(RESERVATION_ID)).thenReturn(Mono.error(releaseError));

        StepVerifier.create(tasks.fail(
                        taskId,
                        attemptId,
                        Set.of(GenerationTask.Status.PROVIDER_RUNNING),
                        "provider-error",
                        "provider failed",
                        true,
                        "provider-task-1"))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.FAILED))
                .verifyComplete();

        verify(store).fail(
                taskId,
                attemptId,
                Set.of(GenerationTask.Status.PROVIDER_RUNNING),
                "provider-error",
                "provider failed",
                true,
                "provider-task-1",
                NOW);
        verify(audit).quotaReleaseFailure(failed, releaseError);
    }

    @Test
    void doesNotReleaseWhenTheFailureTransitionLosesTheRace() {
        var taskId = UUID.randomUUID();
        var attemptId = UUID.randomUUID();
        when(store.fail(
                        eq(taskId),
                        eq(attemptId),
                        any(),
                        anyString(),
                        anyString(),
                        anyBoolean(),
                        isNull(),
                        any(Instant.class)))
                .thenReturn(Mono.empty());

        StepVerifier.create(tasks.fail(
                        taskId,
                        attemptId,
                        Set.of(GenerationTask.Status.PROVIDER_RUNNING),
                        "provider-error",
                        "provider failed",
                        false,
                        null))
                .verifyComplete();

        verifyNoInteractions(quotas);
    }

    @Test
    void releasesTheReservationWhenACancellableTaskIsCancelled() {
        var queued = withReservation(
                task(
                        UUID.randomUUID(),
                        "alice",
                        "workspace-a",
                        GenerationTask.Status.QUEUED,
                        false,
                        null),
                RESERVATION_ID);
        var cancelled = withReservation(
                withStatus(queued, GenerationTask.Status.CANCELLED), RESERVATION_ID);
        when(store.findById(queued.id())).thenReturn(Mono.just(queued));
        when(cancellations.markTask(queued.id())).thenReturn(Mono.empty());
        when(store.cancel(eq(queued.id()), any(), isNull(), isNull(), any(Instant.class)))
                .thenReturn(Mono.just(cancelled));
        when(events.publish(eq(cancelled), eq(GenerationTaskEvents.TASK_CANCELLED), any()))
                .thenReturn(Mono.empty());
        when(quotas.release(RESERVATION_ID))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, queued.id())));

        StepVerifier.create(tasks.cancel(ALICE, queued.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.CANCELLED))
                .verifyComplete();

        verify(quotas).release(RESERVATION_ID);
        verify(quotas, never()).settleReserved(any());
    }

    @Test
    void releasesTheReservationWhenAnAdministratorForceCancelsATask() {
        var queued = withReservation(
                task(
                        UUID.randomUUID(),
                        "bob",
                        "workspace-b",
                        GenerationTask.Status.QUEUED,
                        false,
                        null),
                RESERVATION_ID);
        var cancelled = withReservation(
                withStatus(queued, GenerationTask.Status.CANCELLED), RESERVATION_ID);
        when(store.findById(queued.id())).thenReturn(Mono.just(queued));
        when(cancellations.markTask(queued.id())).thenReturn(Mono.empty());
        when(store.cancel(eq(queued.id()), any(), isNull(), isNull(), any(Instant.class)))
                .thenReturn(Mono.just(cancelled));
        when(events.publish(eq(cancelled), eq(GenerationTaskEvents.TASK_CANCELLED), any()))
                .thenReturn(Mono.empty());
        when(quotas.release(RESERVATION_ID))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, queued.id())));

        StepVerifier.create(tasks.forceCancel(queued.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.CANCELLED))
                .verifyComplete();

        verify(quotas).release(RESERVATION_ID);
        verify(quotas, never()).settleReserved(any());
    }

    @Test
    void releasesTheReservationWhenTheProviderCancelsATask() {
        var taskId = UUID.randomUUID();
        var cancelled = withReservation(
                task(
                        taskId,
                        "alice",
                        "workspace-a",
                        GenerationTask.Status.CANCELLED,
                        true,
                        "provider-task-1"),
                RESERVATION_ID);
        when(store.cancel(
                        eq(taskId),
                        any(),
                        eq("provider-cancelled"),
                        eq("provider cancelled the task"),
                        any(Instant.class)))
                .thenReturn(Mono.just(cancelled));
        when(quotas.release(RESERVATION_ID))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, taskId)));

        StepVerifier.create(tasks.cancelByProvider(
                        taskId, "provider-cancelled", "provider cancelled the task"))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.CANCELLED))
                .verifyComplete();

        verify(quotas).release(RESERVATION_ID);
        verify(quotas, never()).settleReserved(any());
    }

    @Test
    void keepsTheCancelledTaskWhenQuotaReleaseAuditAlsoFails() {
        var taskId = UUID.randomUUID();
        var cancelled = withReservation(
                task(
                        taskId,
                        "alice",
                        "workspace-a",
                        GenerationTask.Status.CANCELLED,
                        true,
                        "provider-task-1"),
                RESERVATION_ID);
        var releaseError = new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE, "ai-quota-release-failed", "配额释放暂时不可用。");
        when(store.cancel(
                        eq(taskId),
                        any(),
                        eq("provider-cancelled"),
                        eq("provider cancelled the task"),
                        any(Instant.class)))
                .thenReturn(Mono.just(cancelled));
        when(quotas.release(RESERVATION_ID)).thenReturn(Mono.error(releaseError));
        doThrow(new IllegalStateException("audit unavailable"))
                .when(audit)
                .quotaReleaseFailure(cancelled, releaseError);

        StepVerifier.create(tasks.cancelByProvider(
                        taskId, "provider-cancelled", "provider cancelled the task"))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.CANCELLED))
                .verifyComplete();

        verify(audit).quotaReleaseFailure(cancelled, releaseError);
    }

    private void stubSpeechValidation() {
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(audioProfile()));
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.AUDIO),
                        eq(GenerationTask.Operation.SPEECH),
                        any(),
                        any(),
                        anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
    }

    private void stubSpeechVoiceValidation(Map<String, Object> normalized) {
        stubSpeechVoiceValidation(normalized, audioProfile());
    }

    private void stubSpeechVoiceValidation(
            Map<String, Object> normalized, GenerationModelProfile profile) {
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.AUDIO), any()))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.AUDIO),
                        eq(GenerationTask.Operation.SPEECH),
                        any(),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
    }

    private void stubSuccessfulSpeechStart(
            Map<String, Object> normalized, GenerationTask created) {
        stubSuccessfulSpeechStart(normalized, created, audioProfile());
    }

    private void stubSuccessfulSpeechStart(
            Map<String, Object> normalized,
            GenerationTask created,
            GenerationModelProfile profile) {
        when(store.findByIdempotencyKey(anyString())).thenReturn(Mono.empty());
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(profile));
        when(catalog.normalize(any(), eq(GenerationTask.MediaType.AUDIO), any()))
                .thenReturn(normalized);
        when(catalog.validate(
                        any(),
                        eq(GenerationTask.MediaType.AUDIO),
                        eq(GenerationTask.Operation.SPEECH),
                        any(),
                        eq(normalized),
                        anyList()))
                .thenReturn(Mono.empty());
        when(gateways.find("provider-a")).thenReturn(Optional.of(gateway));
        when(pricing.quoteMedia(eq(MODEL_ID), any(), eq(NOW)))
                .thenReturn(Mono.just(quote()));
        when(quotas.reserve(eq(ALICE), anyCollection(), any()))
                .thenReturn(Mono.just(reservation(RESERVATION_ID, created.id())));
        when(store.insertIfAbsent(any(), anyInt())).thenReturn(Mono.just(
                new GenerationTaskStore.Insertion(created, true)));
        when(events.publish(eq(created), eq(GenerationTaskEvents.TASK_QUEUED), any()))
                .thenReturn(Mono.empty());
        when(queue.enqueue(created.id(), "created")).thenReturn(Mono.just("1-0"));
    }

    private static GenerationTaskStartRequest agentRequest(UUID sessionId, UUID runId) {
        return new GenerationTaskStartRequest(
                "image",
                "text",
                MODEL_ID,
                "prompt",
                Map.of("ratio", "1:1"),
                List.of(),
                sessionId,
                runId,
                null,
                null,
                null);
    }

    private static GenerationTaskStartRequest request() {
        return request(null);
    }

    private static GenerationTaskStartRequest requestWithTemplate(UUID templateId) {
        return requestWithTemplate(templateId, "image", "text", List.of());
    }

    private static GenerationTaskStartRequest requestWithTemplate(
            UUID templateId, String mediaType, String operation, List<String> inputAssetIds) {
        return new GenerationTaskStartRequest(
                mediaType,
                operation,
                MODEL_ID,
                "prompt",
                Map.of("ratio", "1:1"),
                inputAssetIds,
                null,
                null,
                null,
                null,
                null,
                templateId);
    }

    private static Template template(
            UUID id,
            String ownerId,
            String workspaceId,
            String status,
            String visibility,
            Instant publishedAt,
            String mediaType) {
        return template(id, ownerId, workspaceId, status, visibility, publishedAt, mediaType, null);
    }

    private static Template template(
            UUID id,
            String ownerId,
            String workspaceId,
            String status,
            String visibility,
            Instant publishedAt,
            String mediaType,
            String operation) {
        return new Template(
                id,
                ownerId,
                workspaceId,
                "template-" + id,
                "Template",
                "description",
                mediaType,
                operation,
                null,
                null,
                "prompt",
                Map.of(),
                Map.of(),
                null,
                List.of(),
                Map.of(),
                status,
                visibility,
                publishedAt,
                NOW,
                NOW);
    }

    private static GenerationTaskStartRequest request(
            String mediaType,
            String operation,
            Map<String, Object> settings,
            List<String> inputAssetIds) {
        return new GenerationTaskStartRequest(
                mediaType,
                operation,
                MODEL_ID,
                "prompt",
                settings,
                inputAssetIds,
                null,
                null,
                null,
                null,
                null);
    }

    private static GenerationTaskStartRequest request(
            String mediaType,
            String operation,
            Map<String, Object> settings,
            List<String> inputAssetIds,
            UUID parentAssetId) {
        return new GenerationTaskStartRequest(
                mediaType,
                operation,
                MODEL_ID,
                "prompt",
                settings,
                inputAssetIds,
                null,
                null,
                null,
                parentAssetId,
                null);
    }

    private static GenerationTaskStartRequest request(
            String mediaType,
            String operation,
            String prompt,
            Map<String, Object> settings) {
        return new GenerationTaskStartRequest(
                mediaType,
                operation,
                MODEL_ID,
                prompt,
                settings,
                List.of(),
                null,
                null,
                null,
                null,
                null);
    }

    private static GenerationTaskStartRequest request(UUID quotaReservationId) {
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

    private static AiPricing.UnitPriceQuote quote() {
        return new AiPricing.UnitPriceQuote(
                UUID.randomUUID(),
                "unit_credit",
                "image",
                BigDecimal.ONE,
                new BigDecimal("3.5"),
                BigDecimal.ONE,
                false);
    }

    private static AiQuotaReservation reservation(UUID id, UUID taskId) {
        return new AiQuotaReservation(
                id,
                "user",
                "alice",
                null,
                null,
                taskId,
                new BigDecimal("3.5"),
                null,
                0,
                0,
                0,
                0,
                null,
                null,
                "reserved",
                "reservation-" + id,
                null,
                NOW,
                null);
    }

    private static VoiceProfile voice(UUID id) {
        return voice(id, "cloned", "qwen", "qwen-tts", "provider-voice-a");
    }

    private static VoiceProfile voice(
            UUID id, String kind, String provider, String providerModelId) {
        return voice(id, kind, provider, providerModelId, "provider-voice-a");
    }

    private static VoiceProfile voice(
            UUID id,
            String kind,
            String provider,
            String providerModelId,
            String providerVoiceId) {
        return voice(id, kind, provider, providerModelId, providerVoiceId, Map.of());
    }

    private static VoiceProfile voice(
            UUID id,
            String kind,
            String provider,
            String providerModelId,
            String providerVoiceId,
            Map<String, Object> metadata) {
        return new VoiceProfile(
                id,
                "alice",
                "workspace-a",
                "voice-a",
                kind,
                provider,
                providerModelId,
                providerVoiceId,
                "ACTIVE",
                "private",
                null,
                null,
                null,
                metadata,
                NOW,
                NOW,
                NOW);
    }

    private static GenerationModelProfile profile() {
        return new GenerationModelProfile(
                MODEL_ID,
                "provider-a",
                "provider-model-a",
                UUID.randomUUID(),
                Set.of(GenerationTask.MediaType.IMAGE),
                Set.of(GenerationTask.Operation.TEXT));
    }

    private void stubTaskNames(String ownerId, String ownerName, String modelName) {
        when(accounts.getUser(ownerId)).thenReturn(Mono.just(taskUser(ownerName)));
        when(catalogs.getIfAvailable()).thenReturn(catalog);
        when(catalog.resolve(eq(MODEL_ID), any())).thenReturn(Mono.just(namedProfile(modelName)));
    }

    private static Asset parentAsset(UUID id) {
        return new Asset(
                id,
                "bob",
                "workspace-b",
                "image",
                "generation",
                null,
                null,
                null,
                "父资产",
                null,
                null,
                Map.of(),
                null,
                null,
                null,
                null,
                null,
                List.of(),
                Map.of(),
                "active",
                NOW,
                NOW);
    }

    private static PermissionDirectory.Workspace workspace(String id, String name) {
        return new PermissionDirectory.Workspace(id, id, name, "", null, 0, List.of());
    }

    private static User taskUser(String displayName) {
        var user = new User();
        user.getSpec().setDisplayName(displayName);
        return user;
    }

    private static GenerationModelProfile namedProfile(String displayName) {
        return new GenerationModelProfile(
                MODEL_ID,
                "provider-a",
                "provider-model-a",
                UUID.randomUUID(),
                Set.of(GenerationTask.MediaType.IMAGE),
                Set.of(GenerationTask.Operation.TEXT),
                Map.of(),
                displayName,
                "adapted",
                true,
                "manual",
                NOW);
    }

    private static GenerationModelProfile videoProfile() {
        return new GenerationModelProfile(
                MODEL_ID,
                "provider-a",
                "provider-model-a",
                UUID.randomUUID(),
                Set.of(GenerationTask.MediaType.VIDEO),
                Set.of(GenerationTask.Operation.TEXT));
    }

    private static GenerationModelProfile audioProfile() {
        return new GenerationModelProfile(
                MODEL_ID,
                "provider-a",
                "provider-model-a",
                UUID.randomUUID(),
                Set.of(GenerationTask.MediaType.AUDIO),
                Set.of(GenerationTask.Operation.SPEECH));
    }

    private static GenerationModelProfile speechProfile(String providerModel) {
        return new GenerationModelProfile(
                MODEL_ID,
                "provider-a",
                providerModel,
                UUID.randomUUID(),
                Set.of(GenerationTask.MediaType.AUDIO),
                Set.of(GenerationTask.Operation.SPEECH));
    }

    private static GenerationModelProfile audioGenerationProfile() {
        return new GenerationModelProfile(
                MODEL_ID,
                "provider-a",
                "provider-model-a",
                UUID.randomUUID(),
                Set.of(GenerationTask.MediaType.AUDIO),
                Set.of(GenerationTask.Operation.TEXT));
    }

    private static GenerationTask task(
            UUID id,
            String owner,
            String workspace,
            GenerationTask.Status status,
            boolean providerRequestSent,
            String providerTaskId) {
        return task(
                id,
                owner,
                workspace,
                status,
                providerRequestSent,
                providerTaskId,
                GenerationTask.MediaType.IMAGE,
                GenerationTask.Operation.TEXT,
                "prompt",
                Map.of());
    }

    private static GenerationTask task(
            UUID id,
            String owner,
            String workspace,
            GenerationTask.Status status,
            boolean providerRequestSent,
            String providerTaskId,
            GenerationTask.MediaType mediaType,
            GenerationTask.Operation operation,
            String prompt,
            Map<String, Object> settings) {
        return new GenerationTask(
                id,
                owner,
                workspace,
                null,
                null,
                null,
                null,
                mediaType,
                operation,
                MODEL_ID,
                prompt,
                settings,
                List.of(),
                status,
                providerRequestSent,
                providerTaskId,
                List.of(),
                null,
                null,
                null,
                "idempotency",
                NOW,
                NOW,
                status.terminal() ? NOW : null);
    }

    private static GenerationTask.Attempt attempt(
            UUID id, GenerationTask.AttemptStatus status) {
        return new GenerationTask.Attempt(
                id,
                UUID.randomUUID(),
                1,
                UUID.randomUUID(),
                MODEL_ID,
                "provider-task-1",
                "provider-request-1",
                status,
                null,
                null,
                NOW,
                null);
    }

    private static GenerationTask.Attempt failedAttempt(UUID taskId, String errorCode) {
        return new GenerationTask.Attempt(
                UUID.randomUUID(),
                taskId,
                1,
                UUID.randomUUID(),
                MODEL_ID,
                null,
                null,
                GenerationTask.AttemptStatus.FAILED,
                errorCode,
                "供应商拒绝了请求。",
                NOW,
                NOW);
    }

    private static GenerationTask withStatus(
            GenerationTask task, GenerationTask.Status status) {
        return new GenerationTask(
                task.id(),
                task.ownerId(),
                task.workspaceId(),
                task.sessionId(),
                task.runId(),
                task.parentTaskId(),
                task.parentAssetId(),
                task.mediaType(),
                task.operation(),
                task.modelId(),
                task.prompt(),
                task.settings(),
                task.inputAssetIds(),
                status,
                task.providerRequestSent(),
                task.providerTaskId(),
                task.resultAssetIds(),
                task.errorCode(),
                task.errorMessage(),
                task.quotaReservationId(),
                task.idempotencyKey(),
                task.createdAt(),
                task.startedAt(),
                status.terminal() ? NOW : null);
    }

    private static GenerationTask withFailure(GenerationTask task, String errorCode) {
        return new GenerationTask(
                task.id(),
                task.ownerId(),
                task.workspaceId(),
                task.sessionId(),
                task.runId(),
                task.parentTaskId(),
                task.parentAssetId(),
                task.mediaType(),
                task.operation(),
                task.modelId(),
                task.prompt(),
                task.settings(),
                task.inputAssetIds(),
                GenerationTask.Status.FAILED,
                task.providerRequestSent(),
                task.providerTaskId(),
                task.resultAssetIds(),
                errorCode,
                "输入素材地址不可用。",
                task.quotaReservationId(),
                task.idempotencyKey(),
                task.createdAt(),
                task.startedAt(),
                task.finishedAt());
    }

    private static GenerationTask withResultAssets(
            GenerationTask task, List<String> resultAssetIds) {
        return new GenerationTask(
                task.id(),
                task.ownerId(),
                task.workspaceId(),
                task.sessionId(),
                task.runId(),
                task.parentTaskId(),
                task.parentAssetId(),
                task.mediaType(),
                task.operation(),
                task.modelId(),
                task.prompt(),
                task.settings(),
                task.inputAssetIds(),
                task.status(),
                task.providerRequestSent(),
                task.providerTaskId(),
                resultAssetIds,
                task.errorCode(),
                task.errorMessage(),
                task.quotaReservationId(),
                task.idempotencyKey(),
                task.createdAt(),
                task.startedAt(),
                task.finishedAt());
    }

    private static StorageFile storageFile(UUID taskId, String fileId) {
        var metadata = new Metadata();
        metadata.setName(fileId);
        var file = new StorageFile();
        file.setMetadata(metadata);
        file.getSpec().setOriginalName("result.png");
        file.getSpec().setContentType("image/png");
        file.getSpec().setSize(3);
        file.getSpec().setAttributes(Map.of("generationTaskId", taskId.toString()));
        return file;
    }

    private static GenerationTask withReservation(
            GenerationTask task, UUID quotaReservationId) {
        return new GenerationTask(
                task.id(),
                task.ownerId(),
                task.workspaceId(),
                task.sessionId(),
                task.runId(),
                task.parentTaskId(),
                task.parentAssetId(),
                task.mediaType(),
                task.operation(),
                task.modelId(),
                task.prompt(),
                task.settings(),
                task.inputAssetIds(),
                task.status(),
                task.providerRequestSent(),
                task.providerTaskId(),
                task.resultAssetIds(),
                task.errorCode(),
                task.errorMessage(),
                quotaReservationId,
                task.idempotencyKey(),
                task.createdAt(),
                task.startedAt(),
                task.finishedAt());
    }

    private static GenerationTask withAssets(
            GenerationTask task, List<String> inputAssetIds, UUID parentAssetId) {
        return new GenerationTask(
                task.id(),
                task.ownerId(),
                task.workspaceId(),
                task.sessionId(),
                task.runId(),
                task.parentTaskId(),
                parentAssetId,
                task.mediaType(),
                task.operation(),
                task.modelId(),
                task.prompt(),
                task.settings(),
                inputAssetIds,
                task.status(),
                task.providerRequestSent(),
                task.providerTaskId(),
                task.resultAssetIds(),
                task.errorCode(),
                task.errorMessage(),
                task.quotaReservationId(),
                task.idempotencyKey(),
                task.createdAt(),
                task.startedAt(),
                task.finishedAt());
    }
}
