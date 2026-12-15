package cn.tolim.pudans.core.creation.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.contract.creation.VoiceProfile;
import cn.tolim.pudans.contract.storage.StorageFile;
import cn.tolim.pudans.contract.storage.StoragePolicy;
import cn.tolim.pudans.contract.storage.StorageRoute;
import cn.tolim.pudans.core.ai.gateway.ProviderHttpException;
import cn.tolim.pudans.core.creation.content.Voices;
import cn.tolim.pudans.core.creation.provider.GenerationModelProfile;
import cn.tolim.pudans.core.creation.provider.MediaGenerationGateway;
import cn.tolim.pudans.core.creation.provider.ProviderFailureClassifier;
import cn.tolim.pudans.core.storage.StorageRoutes;
import cn.tolim.pudans.core.storage.StorageTransfer;
import cn.tolim.pudans.core.storage.upload.StorageWriteRequest;
import cn.tolim.pudans.extension.contract.Metadata;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.creation.GenerationTaskStore;
import cn.tolim.pudans.infra.utils.RequestIdentity;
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
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpStatus;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class GenerationTaskPipelineTest {

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");

    private static final UUID MODEL_ID = UUID.randomUUID();

    @Mock
    GenerationTasks tasks;

    @Mock
    StorageRoutes storageRoutes;

    @Mock
    StorageTransfer storageTransfer;

    @Mock
    ObjectProvider<GenerationResultAssets> resultAssets;

    @Mock
    GenerationTaskEvents events;

    @Mock
    GenerationTaskAudit audit;

    @Mock
    Voices voices;

    @Mock
    MediaGenerationGateway gateway;

    private GenerationTaskPipeline pipeline;

    @BeforeEach
    void setUp() {
        pipeline = new GenerationTaskPipeline(
                tasks, storageRoutes, storageTransfer, resultAssets, events, audit, voices);
        pipeline.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void submitsThenArchivesTheRealProviderResult() {
        var queued = task(GenerationTask.Status.QUEUED, false, null);
        var dispatching = task(queued.id(), GenerationTask.Status.DISPATCHING, false, null);
        var running = task(queued.id(), GenerationTask.Status.PROVIDER_RUNNING, true, "provider-task-1");
        var downloading = task(queued.id(), GenerationTask.Status.DOWNLOADING, true, "provider-task-1");
        var archiving = task(queued.id(), GenerationTask.Status.ARCHIVING, true, "provider-task-1");
        var succeeded = task(queued.id(), GenerationTask.Status.SUCCEEDED, true, "provider-task-1");
        var attempt = attempt(queued.id(), GenerationTask.AttemptStatus.REQUESTING);
        var profile = profile();
        var route = new GenerationTasks.Route(profile, gateway);
        var asset = providerAsset("provider-asset-1");
        var policy = policy();
        var file = storageFile();

        when(tasks.find(queued.id()))
                .thenReturn(Mono.just(queued), Mono.just(archiving));
        when(tasks.latestAttempt(queued.id())).thenReturn(Mono.just(Optional.empty()));
        when(tasks.nextAttemptNumber(queued.id())).thenReturn(Mono.just(1));
        when(tasks.beginProcessing(eq(queued), any()))
                .thenReturn(Mono.just(new GenerationTaskStore.Processing(dispatching, attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(tasks.markProviderRequestStarted(queued.id())).thenReturn(Mono.just(dispatching));
        when(gateway.submit(any())).thenReturn(Mono.just(submission(asset)));
        when(tasks.markAttemptSubmitted(eq(attempt.id()), anyString(), anyString(), any()))
                .thenReturn(Mono.just(attempt));
        when(tasks.confirmProviderRunning(eq(queued.id()), eq("provider-task-1")))
                .thenReturn(Mono.just(running));
        when(tasks.archivedFiles(any())).thenReturn(Mono.just(List.of()));
        when(storageRoutes.resolve(StorageRoute.Purpose.CREATION_RESULT))
                .thenReturn(Mono.just(policy));
        when(tasks.transition(
                        queued.id(),
                        Set.of(GenerationTask.Status.PROVIDER_RUNNING),
                        GenerationTask.Status.DOWNLOADING))
                .thenReturn(Mono.just(downloading));
        when(tasks.transition(
                        queued.id(),
                        Set.of(GenerationTask.Status.DOWNLOADING),
                        GenerationTask.Status.ARCHIVING))
                .thenReturn(Mono.just(archiving));
        when(storageTransfer.upload(any())).thenReturn(Mono.just(file));
        when(resultAssets.getIfAvailable()).thenReturn(null);
        when(tasks.succeed(queued.id(), attempt.id(), List.of())).thenReturn(Mono.just(succeeded));
        when(events.publish(any(), anyString(), anyMap())).thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(queued.id()))
                .assertNext(result -> {
                    assertThat(result.status()).isEqualTo(GenerationTask.Status.SUCCEEDED);
                    assertThat(result.id()).isEqualTo(queued.id());
                })
                .verifyComplete();

        var request = ArgumentCaptor.forClass(StorageWriteRequest.class);
        verify(storageTransfer).upload(request.capture());
        assertThat(request.getValue().module()).isEqualTo("creation");
        assertThat(request.getValue().attributes())
                .containsEntry("generationTaskId", queued.id().toString())
                .containsEntry("providerAssetId", "provider-asset-1")
                .containsEntry("artifactStatus", "displayable")
                .containsEntry("mediaType", "image");
        verify(gateway).submit(any());
    }

    @Test
    void resolvesTheProviderVoiceBeforeSubmittingSpeech() {
        var platformVoiceId = UUID.randomUUID();
        var settings = Map.<String, Object>of("voiceId", platformVoiceId.toString());
        var queued = audioTask(GenerationTask.Status.QUEUED, false, null, settings);
        var dispatching = audioTask(
                queued.id(), GenerationTask.Status.DISPATCHING, false, null, settings);
        var failed = audioTask(queued.id(), GenerationTask.Status.FAILED, false, null, settings);
        var attempt = attempt(queued.id(), GenerationTask.AttemptStatus.REQUESTING);
        var route = new GenerationTasks.Route(audioProfile(), gateway);
        var voice = new VoiceProfile(
                platformVoiceId,
                "alice",
                "workspace-a",
                "Cherry",
                "system",
                "dashscope",
                "qwen-audio-3.1-tts-plus",
                "Cherry",
                "active",
                "private",
                null,
                null,
                null,
                Map.of(),
                NOW,
                NOW,
                NOW);

        when(tasks.find(queued.id())).thenReturn(Mono.just(queued));
        when(tasks.latestAttempt(queued.id())).thenReturn(Mono.just(Optional.empty()));
        when(tasks.nextAttemptNumber(queued.id())).thenReturn(Mono.just(1));
        when(tasks.beginProcessing(eq(queued), any()))
                .thenReturn(Mono.just(new GenerationTaskStore.Processing(dispatching, attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(voices.requireUsableForSpeech(any(), eq(platformVoiceId)))
                .thenReturn(Mono.just(voice));
        when(tasks.markProviderRequestStarted(queued.id())).thenReturn(Mono.just(dispatching));
        when(gateway.submit(any())).thenReturn(Mono.error(new MediaGenerationGateway.Failure(
                "generation-provider-request-failed", "提交失败。", true)));
        when(tasks.fail(
                        eq(queued.id()),
                        eq(attempt.id()),
                        any(),
                        eq("generation-provider-request-failed"),
                        any(),
                        eq(true),
                        any()))
                .thenReturn(Mono.just(failed));
        when(events.publish(any(), anyString(), anyMap())).thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(queued.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.FAILED))
                .verifyComplete();

        var submitted = ArgumentCaptor.forClass(MediaGenerationGateway.Request.class);
        verify(gateway).submit(submitted.capture());
        assertThat(submitted.getValue().providerVoice()).isEqualTo("Cherry");
        assertThat(submitted.getValue().settings())
                .containsEntry("voiceId", platformVoiceId.toString());
        verify(voices).requireUsableForSpeech(
                eq(new RequestIdentity("alice", "workspace-a")), eq(platformVoiceId));
    }

    @Test
    void recordsProviderRejectedSubmissionAsNotSent() {
        var queued = task(GenerationTask.Status.QUEUED, false, null);
        var dispatching = task(queued.id(), GenerationTask.Status.DISPATCHING, false, null);
        var failed = task(queued.id(), GenerationTask.Status.FAILED, false, null);
        var attempt = attempt(queued.id(), GenerationTask.AttemptStatus.REQUESTING);
        var route = new GenerationTasks.Route(profile(), gateway);

        when(tasks.find(queued.id())).thenReturn(Mono.just(queued));
        when(tasks.latestAttempt(queued.id())).thenReturn(Mono.just(Optional.empty()));
        when(tasks.nextAttemptNumber(queued.id())).thenReturn(Mono.just(1));
        when(tasks.beginProcessing(eq(queued), any()))
                .thenReturn(Mono.just(new GenerationTaskStore.Processing(dispatching, attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(tasks.markProviderRequestStarted(queued.id())).thenReturn(Mono.just(dispatching));
        when(gateway.submit(any())).thenReturn(Mono.error(new ApiException(
                HttpStatus.BAD_REQUEST,
                "ai-provider-request-invalid",
                "输出面积档位不受支持。")));
        when(tasks.fail(
                        eq(queued.id()),
                        eq(attempt.id()),
                        any(),
                        eq(ProviderFailureClassifier.INVALID_REQUEST_CODE),
                        eq(ProviderFailureClassifier.INVALID_REQUEST_MESSAGE),
                        eq(false),
                        isNull()))
                .thenReturn(Mono.just(failed));
        when(events.publish(any(), anyString(), anyMap())).thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(queued.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.FAILED))
                .verifyComplete();

        verify(tasks).fail(
                eq(queued.id()),
                eq(attempt.id()),
                any(),
                eq(ProviderFailureClassifier.INVALID_REQUEST_CODE),
                eq(ProviderFailureClassifier.INVALID_REQUEST_MESSAGE),
                eq(false),
                isNull());
    }

    @Test
    void terminatesSensitiveSubmissionOnTheFirstAttempt() {
        var queued = task(GenerationTask.Status.QUEUED, false, null);
        var dispatching = task(queued.id(), GenerationTask.Status.DISPATCHING, false, null);
        var failed = task(queued.id(), GenerationTask.Status.FAILED, false, null);
        var attempt = attempt(queued.id(), GenerationTask.AttemptStatus.REQUESTING);
        var route = new GenerationTasks.Route(profile(), gateway);

        when(tasks.find(queued.id())).thenReturn(Mono.just(queued));
        when(tasks.latestAttempt(queued.id())).thenReturn(Mono.just(Optional.empty()));
        when(tasks.nextAttemptNumber(queued.id())).thenReturn(Mono.just(1));
        when(tasks.beginProcessing(eq(queued), any()))
                .thenReturn(Mono.just(new GenerationTaskStore.Processing(dispatching, attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(tasks.markProviderRequestStarted(queued.id())).thenReturn(Mono.just(dispatching));
        when(gateway.submit(any())).thenReturn(Mono.error(new MediaGenerationGateway.Failure(
                "1026", "input new_sensitive", true)));
        when(tasks.fail(
                        eq(queued.id()),
                        eq(attempt.id()),
                        any(),
                        eq(ProviderFailureClassifier.SENSITIVE_CODE),
                        eq(ProviderFailureClassifier.SENSITIVE_MESSAGE),
                        eq(true),
                        isNull()))
                .thenReturn(Mono.just(failed));
        when(tasks.markSensitivePrompt(failed, "provider-a")).thenReturn(Mono.empty());
        when(events.publish(any(), anyString(), anyMap())).thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(queued.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.FAILED))
                .verifyComplete();

        verify(tasks).fail(
                eq(queued.id()),
                eq(attempt.id()),
                any(),
                eq(ProviderFailureClassifier.SENSITIVE_CODE),
                eq(ProviderFailureClassifier.SENSITIVE_MESSAGE),
                eq(true),
                isNull());
        verify(tasks, never()).scheduleRetry(
                any(), any(), anyInt(), anyString(), anyString(), anyBoolean(), anyBoolean(), any(), any());
        verify(tasks).markSensitivePrompt(failed, "provider-a");
    }

    @Test
    void schedulesRetryForProviderRateLimit() {
        var queued = task(GenerationTask.Status.QUEUED, false, null);
        var dispatching = task(queued.id(), GenerationTask.Status.DISPATCHING, false, null);
        var retryQueued = task(queued.id(), GenerationTask.Status.RETRY_QUEUED, false, null);
        var attempt = attempt(queued.id(), GenerationTask.AttemptStatus.REQUESTING);
        var route = new GenerationTasks.Route(profile(), gateway);

        when(tasks.find(queued.id())).thenReturn(Mono.just(queued));
        when(tasks.latestAttempt(queued.id())).thenReturn(Mono.just(Optional.empty()));
        when(tasks.nextAttemptNumber(queued.id())).thenReturn(Mono.just(1));
        when(tasks.beginProcessing(eq(queued), any()))
                .thenReturn(Mono.just(new GenerationTaskStore.Processing(dispatching, attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(tasks.markProviderRequestStarted(queued.id())).thenReturn(Mono.just(dispatching));
        when(gateway.submit(any())).thenReturn(Mono.error(new MediaGenerationGateway.Failure(
                MediaGenerationGateway.RATE_LIMITED_CODE,
                MediaGenerationGateway.RATE_LIMITED_MESSAGE,
                false)));
        when(tasks.scheduleRetry(
                        eq(queued.id()),
                        eq(attempt.id()),
                        eq(attempt.attemptNo()),
                        eq(MediaGenerationGateway.RATE_LIMITED_CODE),
                        eq(MediaGenerationGateway.RATE_LIMITED_MESSAGE),
                        eq(false),
                        eq(false),
                        isNull(),
                        isNull()))
                .thenReturn(Mono.just(retryQueued));
        when(events.publish(any(), anyString(), anyMap())).thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(queued.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.RETRY_QUEUED))
                .verifyComplete();

        verify(tasks).scheduleRetry(
                eq(queued.id()),
                eq(attempt.id()),
                eq(attempt.attemptNo()),
                eq(MediaGenerationGateway.RATE_LIMITED_CODE),
                eq(MediaGenerationGateway.RATE_LIMITED_MESSAGE),
                eq(false),
                eq(false),
                isNull(),
                isNull());
        verify(tasks, never()).fail(any(), any(), any(), anyString(), anyString(), anyBoolean(), any());
    }

    @Test
    void schedulesRetryForTemporaryProviderUnavailable() {
        var queued = task(GenerationTask.Status.QUEUED, false, null);
        var dispatching = task(queued.id(), GenerationTask.Status.DISPATCHING, false, null);
        var retryQueued = task(queued.id(), GenerationTask.Status.RETRY_QUEUED, false, null);
        var attempt = attempt(queued.id(), GenerationTask.AttemptStatus.REQUESTING);
        var route = new GenerationTasks.Route(profile(), gateway);

        when(tasks.find(queued.id())).thenReturn(Mono.just(queued));
        when(tasks.latestAttempt(queued.id())).thenReturn(Mono.just(Optional.empty()));
        when(tasks.nextAttemptNumber(queued.id())).thenReturn(Mono.just(1));
        when(tasks.beginProcessing(eq(queued), any()))
                .thenReturn(Mono.just(new GenerationTaskStore.Processing(dispatching, attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(tasks.markProviderRequestStarted(queued.id())).thenReturn(Mono.just(dispatching));
        when(gateway.submit(any())).thenReturn(Mono.error(new MediaGenerationGateway.Failure(
                "generation-provider-request-failed", "供应商接口返回 HTTP 503", true)));
        when(tasks.scheduleRetry(
                        eq(queued.id()),
                        eq(attempt.id()),
                        eq(attempt.attemptNo()),
                        eq(ProviderFailureClassifier.UNAVAILABLE_CODE),
                        eq(ProviderFailureClassifier.UNAVAILABLE_MESSAGE),
                        eq(true),
                        eq(true),
                        isNull(),
                        isNull()))
                .thenReturn(Mono.just(retryQueued));
        when(events.publish(any(), anyString(), anyMap())).thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(queued.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.RETRY_QUEUED))
                .verifyComplete();

        verify(tasks).scheduleRetry(
                eq(queued.id()),
                eq(attempt.id()),
                eq(attempt.attemptNo()),
                eq(ProviderFailureClassifier.UNAVAILABLE_CODE),
                eq(ProviderFailureClassifier.UNAVAILABLE_MESSAGE),
                eq(true),
                eq(true),
                isNull(),
                isNull());
        verify(tasks, never()).fail(any(), any(), any(), anyString(), anyString(), anyBoolean(), any());
    }

    @Test
    void resetsProviderReferenceWhenRetryingAFailedProviderTask() {
        var running = task(GenerationTask.Status.PROVIDER_RUNNING, true, "provider-task-1");
        var retryQueued = task(running.id(), GenerationTask.Status.RETRY_QUEUED, false, null);
        var attempt = attempt(running.id(), GenerationTask.AttemptStatus.RUNNING);
        var route = new GenerationTasks.Route(profile(), gateway);

        when(tasks.find(running.id())).thenReturn(Mono.just(running));
        when(tasks.latestAttempt(running.id())).thenReturn(Mono.just(Optional.of(attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(gateway.find(any())).thenReturn(Mono.just(new MediaGenerationGateway.State(
                MediaGenerationGateway.Phase.FAILED,
                "provider-task-1",
                "provider-request-1",
                MediaGenerationGateway.RATE_LIMITED_CODE,
                MediaGenerationGateway.RATE_LIMITED_MESSAGE,
                null)));
        when(tasks.scheduleRetry(
                        eq(running.id()),
                        eq(attempt.id()),
                        eq(attempt.attemptNo()),
                        eq(MediaGenerationGateway.RATE_LIMITED_CODE),
                        eq(MediaGenerationGateway.RATE_LIMITED_MESSAGE),
                        eq(false),
                        eq(false),
                        eq("provider-task-1"),
                        isNull()))
                .thenReturn(Mono.just(retryQueued));
        when(events.publish(any(), anyString(), anyMap())).thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(running.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.RETRY_QUEUED))
                .verifyComplete();

        verify(tasks).scheduleRetry(
                eq(running.id()),
                eq(attempt.id()),
                eq(attempt.attemptNo()),
                eq(MediaGenerationGateway.RATE_LIMITED_CODE),
                eq(MediaGenerationGateway.RATE_LIMITED_MESSAGE),
                eq(false),
                eq(false),
                eq("provider-task-1"),
                isNull());
    }

    @Test
    void stopsAfterTheThirdTemporaryProviderFailure() {
        var queued = task(GenerationTask.Status.QUEUED, false, null);
        var dispatching = task(queued.id(), GenerationTask.Status.DISPATCHING, false, null);
        var failed = task(queued.id(), GenerationTask.Status.FAILED, false, null);
        var attempt = attempt(queued.id(), GenerationTask.AttemptStatus.REQUESTING, 3);
        var route = new GenerationTasks.Route(profile(), gateway);

        when(tasks.find(queued.id())).thenReturn(Mono.just(queued));
        when(tasks.latestAttempt(queued.id())).thenReturn(Mono.just(Optional.empty()));
        when(tasks.nextAttemptNumber(queued.id())).thenReturn(Mono.just(3));
        when(tasks.beginProcessing(eq(queued), any()))
                .thenReturn(Mono.just(new GenerationTaskStore.Processing(dispatching, attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(tasks.markProviderRequestStarted(queued.id())).thenReturn(Mono.just(dispatching));
        when(gateway.submit(any())).thenReturn(Mono.error(new MediaGenerationGateway.Failure(
                "generation-provider-request-failed", "供应商接口返回 HTTP 503", true)));
        when(tasks.fail(
                        eq(queued.id()),
                        eq(attempt.id()),
                        any(),
                        eq("generation-attempts-exhausted"),
                        eq("任务尝试次数已达上限。"),
                        eq(true),
                        isNull()))
                .thenReturn(Mono.just(failed));
        when(events.publish(any(), anyString(), anyMap())).thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(queued.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.FAILED))
                .verifyComplete();

        verify(tasks, never()).scheduleRetry(
                any(), any(), anyInt(), anyString(), anyString(), anyBoolean(), anyBoolean(), any(), any());
        verify(tasks).fail(
                eq(queued.id()),
                eq(attempt.id()),
                any(),
                eq("generation-attempts-exhausted"),
                eq("任务尝试次数已达上限。"),
                eq(true),
                isNull());
    }

    @Test
    void terminatesSensitiveProviderStateDuringPolling() {
        var running = task(GenerationTask.Status.PROVIDER_RUNNING, true, "provider-task-1");
        var failed = task(running.id(), GenerationTask.Status.FAILED, true, "provider-task-1");
        var attempt = attempt(running.id(), GenerationTask.AttemptStatus.RUNNING);
        var route = new GenerationTasks.Route(profile(), gateway);

        when(tasks.find(running.id())).thenReturn(Mono.just(running));
        when(tasks.latestAttempt(running.id())).thenReturn(Mono.just(Optional.of(attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(gateway.find(any())).thenReturn(Mono.just(new MediaGenerationGateway.State(
                MediaGenerationGateway.Phase.FAILED,
                "provider-task-1",
                "provider-request-1",
                "1026",
                "input new_sensitive",
                null)));
        when(tasks.fail(
                        eq(running.id()),
                        eq(attempt.id()),
                        any(),
                        eq(ProviderFailureClassifier.SENSITIVE_CODE),
                        eq(ProviderFailureClassifier.SENSITIVE_MESSAGE),
                        eq(true),
                        eq("provider-task-1")))
                .thenReturn(Mono.just(failed));
        when(tasks.markSensitivePrompt(failed, "provider-a")).thenReturn(Mono.empty());
        when(events.publish(any(), anyString(), anyMap())).thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(running.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.FAILED))
                .verifyComplete();

        verify(tasks, never()).scheduleRetry(
                any(), any(), anyInt(), anyString(), anyString(), anyBoolean(), anyBoolean(), any(), any());
        verify(tasks).markSensitivePrompt(failed, "provider-a");
    }

    @Test
    void failsInputAssetUrlUnavailableOnceWithoutCallingTheProvider() {
        var queued = task(GenerationTask.Status.QUEUED, false, null);
        var dispatching = task(queued.id(), GenerationTask.Status.DISPATCHING, false, null);
        var failed = task(queued.id(), GenerationTask.Status.FAILED, false, null);
        var attempt = attempt(queued.id(), GenerationTask.AttemptStatus.REQUESTING);
        var route = new GenerationTasks.Route(profile(), gateway);

        when(tasks.find(queued.id())).thenReturn(Mono.just(queued));
        when(tasks.latestAttempt(queued.id())).thenReturn(Mono.just(Optional.empty()));
        when(tasks.nextAttemptNumber(queued.id())).thenReturn(Mono.just(1));
        when(tasks.beginProcessing(eq(queued), any()))
                .thenReturn(Mono.just(new GenerationTaskStore.Processing(dispatching, attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(tasks.markProviderRequestStarted(queued.id())).thenReturn(Mono.just(dispatching));
        when(gateway.submit(any())).thenReturn(Mono.error(new MediaGenerationGateway.Failure(
                MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_CODE,
                MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_MESSAGE,
                false)));
        when(tasks.fail(
                        eq(queued.id()),
                        eq(attempt.id()),
                        any(),
                        eq(MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_CODE),
                        eq(MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_MESSAGE),
                        eq(false),
                        isNull()))
                .thenReturn(Mono.just(failed));
        when(events.publish(any(), anyString(), anyMap())).thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(queued.id()))
                .assertNext(result -> {
                    assertThat(result.status()).isEqualTo(GenerationTask.Status.FAILED);
                    assertThat(result.providerRequestSent()).isFalse();
                })
                .verifyComplete();

        verify(tasks, times(1)).beginProcessing(eq(queued), any());
        verify(gateway, times(1)).submit(any());
        verify(tasks).fail(
                eq(queued.id()),
                eq(attempt.id()),
                any(),
                eq(MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_CODE),
                eq(MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_MESSAGE),
                eq(false),
                isNull());
        verify(audit).localFailure(failed, MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_CODE);
        verify(audit, never()).providerFailure(any(), any());
    }

    @Test
    void resumesAcceptedProviderWorkWithoutSubmittingAgain() {
        var running = task(GenerationTask.Status.PROVIDER_RUNNING, true, "provider-task-1");
        var downloading = task(running.id(), GenerationTask.Status.DOWNLOADING, true, "provider-task-1");
        var archiving = task(running.id(), GenerationTask.Status.ARCHIVING, true, "provider-task-1");
        var succeeded = task(running.id(), GenerationTask.Status.SUCCEEDED, true, "provider-task-1");
        var attempt = attempt(running.id(), GenerationTask.AttemptStatus.RUNNING);
        var profile = profile();
        var route = new GenerationTasks.Route(profile, gateway);
        var asset = providerAsset("provider-asset-1");

        when(tasks.find(running.id()))
                .thenReturn(Mono.just(running), Mono.just(archiving));
        when(tasks.latestAttempt(running.id()))
                .thenReturn(Mono.just(Optional.of(attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(gateway.find(any())).thenReturn(Mono.just(providerState(asset)));
        when(tasks.archivedFiles(any())).thenReturn(Mono.just(List.of()));
        when(storageRoutes.resolve(StorageRoute.Purpose.CREATION_RESULT))
                .thenReturn(Mono.just(policy()));
        when(tasks.transition(
                        running.id(),
                        Set.of(GenerationTask.Status.PROVIDER_RUNNING),
                        GenerationTask.Status.DOWNLOADING))
                .thenReturn(Mono.just(downloading));
        when(tasks.transition(
                        running.id(),
                        Set.of(GenerationTask.Status.DOWNLOADING),
                        GenerationTask.Status.ARCHIVING))
                .thenReturn(Mono.just(archiving));
        when(storageTransfer.upload(any())).thenReturn(Mono.just(storageFile()));
        when(resultAssets.getIfAvailable()).thenReturn(null);
        when(tasks.succeed(running.id(), attempt.id(), List.of())).thenReturn(Mono.just(succeeded));
        when(events.publish(any(), anyString(), anyMap())).thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(running.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.SUCCEEDED))
                .verifyComplete();

        verify(gateway, never()).submit(any());
        verify(gateway).find(any());
    }

    @Test
    void schedulesTheNextProviderPollWithoutHoldingTheWorkerSlot() {
        var running = task(GenerationTask.Status.PROVIDER_RUNNING, true, "provider-task-1");
        var attempt = attempt(running.id(), GenerationTask.AttemptStatus.RUNNING);
        var route = new GenerationTasks.Route(profile(), gateway);

        when(tasks.find(running.id())).thenReturn(Mono.just(running));
        when(tasks.latestAttempt(running.id())).thenReturn(Mono.just(Optional.of(attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(gateway.find(any())).thenReturn(Mono.just(new MediaGenerationGateway.State(
                MediaGenerationGateway.Phase.RUNNING,
                "provider-task-1",
                "provider-request-1",
                null,
                null,
                null)));
        when(tasks.schedulePoll(eq(running.id()), any())).thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(running.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.PROVIDER_RUNNING))
                .verifyComplete();

        verify(gateway, times(1)).find(any());
        verify(tasks).schedulePoll(eq(running.id()), any());
    }

    @Test
    void archivesSpeechAsMp3WhenTheProviderOmitsTheContentType() {
        var running = audioTask(
                GenerationTask.Status.PROVIDER_RUNNING, true, "provider-task-1");
        var downloading = audioTask(
                running.id(), GenerationTask.Status.DOWNLOADING, true, "provider-task-1");
        var archiving = audioTask(
                running.id(), GenerationTask.Status.ARCHIVING, true, "provider-task-1");
        var succeeded = audioTask(
                running.id(), GenerationTask.Status.SUCCEEDED, true, "provider-task-1");
        var attempt = attempt(running.id(), GenerationTask.AttemptStatus.RUNNING);
        var route = new GenerationTasks.Route(audioProfile(), gateway);
        var asset = providerAsset("provider-asset-1", "speech", null);

        when(tasks.find(running.id()))
                .thenReturn(Mono.just(running), Mono.just(archiving));
        when(tasks.latestAttempt(running.id()))
                .thenReturn(Mono.just(Optional.of(attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(gateway.find(any())).thenReturn(Mono.just(providerState(asset)));
        when(tasks.archivedFiles(any())).thenReturn(Mono.just(List.of()));
        when(storageRoutes.resolve(StorageRoute.Purpose.CREATION_RESULT))
                .thenReturn(Mono.just(policy()));
        when(tasks.transition(
                        running.id(),
                        Set.of(GenerationTask.Status.PROVIDER_RUNNING),
                        GenerationTask.Status.DOWNLOADING))
                .thenReturn(Mono.just(downloading));
        when(tasks.transition(
                        running.id(),
                        Set.of(GenerationTask.Status.DOWNLOADING),
                        GenerationTask.Status.ARCHIVING))
                .thenReturn(Mono.just(archiving));
        when(storageTransfer.upload(any())).thenReturn(Mono.just(storageFile()));
        when(resultAssets.getIfAvailable()).thenReturn(null);
        when(tasks.succeed(running.id(), attempt.id(), List.of())).thenReturn(Mono.just(succeeded));
        when(events.publish(any(), anyString(), anyMap())).thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(running.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.SUCCEEDED))
                .verifyComplete();

        var request = ArgumentCaptor.forClass(StorageWriteRequest.class);
        verify(storageTransfer).upload(request.capture());
        assertThat(request.getValue().module()).isEqualTo("creation");
        assertThat(request.getValue().contentType()).isEqualTo("audio/mpeg");
        assertThat(request.getValue().originalName()).endsWith(".mp3");
        assertThat(request.getValue().attributes()).containsEntry("mediaType", "audio");
    }

    @Test
    void cancelsBeforeSubmissionWhenTheRunCancellationMarkerExists() {
        var queued = task(GenerationTask.Status.QUEUED, false, null);
        var dispatching = task(queued.id(), GenerationTask.Status.DISPATCHING, false, null);
        var cancelled = task(queued.id(), GenerationTask.Status.CANCELLED, false, null);
        var attempt = attempt(queued.id(), GenerationTask.AttemptStatus.REQUESTING);

        when(tasks.find(queued.id())).thenReturn(Mono.just(queued));
        when(tasks.latestAttempt(queued.id())).thenReturn(Mono.just(Optional.empty()));
        when(tasks.nextAttemptNumber(queued.id())).thenReturn(Mono.just(1));
        when(tasks.beginProcessing(eq(queued), any()))
                .thenReturn(Mono.just(new GenerationTaskStore.Processing(dispatching, attempt)));
        when(tasks.cancelled(dispatching)).thenReturn(Mono.just(true));
        when(tasks.markAttemptCancelled(attempt.id())).thenReturn(Mono.just(attempt));
        when(tasks.cancelByProvider(queued.id(), null, null))
                .thenReturn(Mono.just(cancelled));
        when(events.publish(eq(cancelled), eq(GenerationTaskEvents.TASK_CANCELLED), any()))
                .thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(queued.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.CANCELLED))
                .verifyComplete();

        verifyNoInteractions(gateway);
    }

    @Test
    void failsWhenTheProviderReportsSuccessWithoutResultAssets() {
        var running = task(GenerationTask.Status.PROVIDER_RUNNING, true, "provider-task-1");
        var failed = task(running.id(), GenerationTask.Status.FAILED, true, "provider-task-1");
        var attempt = attempt(running.id(), GenerationTask.AttemptStatus.RUNNING);
        var route = new GenerationTasks.Route(profile(), gateway);

        when(tasks.find(running.id())).thenReturn(Mono.just(running));
        when(tasks.latestAttempt(running.id()))
                .thenReturn(Mono.just(Optional.of(attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(gateway.find(any())).thenReturn(Mono.just(new MediaGenerationGateway.State(
                MediaGenerationGateway.Phase.SUCCEEDED,
                "provider-task-1",
                null,
                null,
                null,
                new MediaGenerationGateway.Result(List.of()))));
        when(tasks.fail(
                        eq(running.id()),
                        eq(attempt.id()),
                        any(),
                        eq("generation-provider-result-missing"),
                        anyString(),
                        eq(true),
                        any()))
                .thenReturn(Mono.just(failed));
        when(events.publish(eq(failed), eq(GenerationTaskEvents.TASK_FAILED), any()))
                .thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(running.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.FAILED))
                .verifyComplete();

        verifyNoInteractions(storageTransfer);
    }

    @Test
    void archivesPartialAssetsWhenTheProviderFailsWithUsableAssets() {
        var running = task(GenerationTask.Status.PROVIDER_RUNNING, true, "provider-task-1");
        var failed = task(running.id(), GenerationTask.Status.FAILED, true, "provider-task-1");
        var attempt = attempt(running.id(), GenerationTask.AttemptStatus.RUNNING);
        var route = new GenerationTasks.Route(profile(), gateway);
        var asset = providerAsset("provider-asset-1");

        when(tasks.find(running.id())).thenReturn(Mono.just(running));
        when(tasks.latestAttempt(running.id()))
                .thenReturn(Mono.just(Optional.of(attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(gateway.find(any())).thenReturn(Mono.just(new MediaGenerationGateway.State(
                MediaGenerationGateway.Phase.FAILED,
                "provider-task-1",
                "provider-request-1",
                "provider-video-failed",
                "供应商视频生成失败。",
                new MediaGenerationGateway.Result(List.of(asset)))));
        when(tasks.archivedFiles(any())).thenReturn(Mono.just(List.of()));
        when(storageRoutes.resolve(StorageRoute.Purpose.CREATION_RESULT))
                .thenReturn(Mono.just(policy()));
        when(storageTransfer.upload(any())).thenReturn(Mono.just(storageFile()));
        when(resultAssets.getIfAvailable()).thenReturn(null);
        when(tasks.fail(
                        eq(running.id()),
                        eq(attempt.id()),
                        any(),
                        eq("provider-video-failed"),
                        eq("供应商视频生成失败。"),
                        eq(true),
                        any()))
                .thenReturn(Mono.just(failed));
        when(events.publish(eq(failed), eq(GenerationTaskEvents.TASK_FAILED), any()))
                .thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(running.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.FAILED))
                .verifyComplete();

        var request = ArgumentCaptor.forClass(StorageWriteRequest.class);
        verify(storageTransfer).upload(request.capture());
        assertThat(request.getValue().attributes())
                .containsEntry("generationTaskId", running.id().toString())
                .containsEntry("providerAssetId", "provider-asset-1");
    }

    @Test
    void archivesPartialAssetsWhenTheProviderCancelsWithUsableAssets() {
        var running = task(GenerationTask.Status.PROVIDER_RUNNING, true, "provider-task-1");
        var cancelled = task(running.id(), GenerationTask.Status.CANCELLED, true, "provider-task-1");
        var attempt = attempt(running.id(), GenerationTask.AttemptStatus.RUNNING);
        var route = new GenerationTasks.Route(profile(), gateway);
        var asset = providerAsset("provider-asset-1");

        when(tasks.find(running.id())).thenReturn(Mono.just(running));
        when(tasks.latestAttempt(running.id()))
                .thenReturn(Mono.just(Optional.of(attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(gateway.find(any())).thenReturn(Mono.just(new MediaGenerationGateway.State(
                MediaGenerationGateway.Phase.CANCELLED,
                "provider-task-1",
                "provider-request-1",
                null,
                null,
                new MediaGenerationGateway.Result(List.of(asset)))));
        when(tasks.archivedFiles(any())).thenReturn(Mono.just(List.of()));
        when(storageRoutes.resolve(StorageRoute.Purpose.CREATION_RESULT))
                .thenReturn(Mono.just(policy()));
        when(storageTransfer.upload(any())).thenReturn(Mono.just(storageFile()));
        when(resultAssets.getIfAvailable()).thenReturn(null);
        when(tasks.markAttemptCancelled(attempt.id())).thenReturn(Mono.just(attempt));
        when(tasks.cancelByProvider(running.id(), null, null)).thenReturn(Mono.just(cancelled));
        when(events.publish(eq(cancelled), eq(GenerationTaskEvents.TASK_CANCELLED), any()))
                .thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(running.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.CANCELLED))
                .verifyComplete();

        verify(storageTransfer).upload(any());
        verify(gateway, never()).cancel(any());
    }

    @Test
    void skipsPartialArchivingWhenTheFailedProviderReturnsNoAssets() {
        var running = task(GenerationTask.Status.PROVIDER_RUNNING, true, "provider-task-1");
        var failed = task(running.id(), GenerationTask.Status.FAILED, true, "provider-task-1");
        var attempt = attempt(running.id(), GenerationTask.AttemptStatus.RUNNING);
        var route = new GenerationTasks.Route(profile(), gateway);

        when(tasks.find(running.id())).thenReturn(Mono.just(running));
        when(tasks.latestAttempt(running.id()))
                .thenReturn(Mono.just(Optional.of(attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(gateway.find(any())).thenReturn(Mono.just(new MediaGenerationGateway.State(
                MediaGenerationGateway.Phase.FAILED,
                "provider-task-1",
                "provider-request-1",
                "provider-video-failed",
                "供应商视频生成失败。",
                null)));
        when(tasks.fail(
                        eq(running.id()),
                        eq(attempt.id()),
                        any(),
                        eq("provider-video-failed"),
                        eq("供应商视频生成失败。"),
                        eq(true),
                        any()))
                .thenReturn(Mono.just(failed));
        when(events.publish(eq(failed), eq(GenerationTaskEvents.TASK_FAILED), any()))
                .thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(running.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.FAILED))
                .verifyComplete();

        verify(storageRoutes, never()).resolve(StorageRoute.Purpose.CREATION_RESULT);
        verifyNoInteractions(storageTransfer);
    }

    @Test
    void archivesOnlyDisplayableMediaWhenTheSuccessfulProviderReturnsMixedAssets() {
        var running = task(GenerationTask.Status.PROVIDER_RUNNING, true, "provider-task-1");
        var downloading = task(running.id(), GenerationTask.Status.DOWNLOADING, true, "provider-task-1");
        var archiving = task(running.id(), GenerationTask.Status.ARCHIVING, true, "provider-task-1");
        var succeeded = task(running.id(), GenerationTask.Status.SUCCEEDED, true, "provider-task-1");
        var attempt = attempt(running.id(), GenerationTask.AttemptStatus.RUNNING);
        var route = new GenerationTasks.Route(profile(), gateway);
        var preview = providerAsset("provider-preview", "preview.png", "image/png");
        var video = providerAsset("provider-video", "video.mp4", "video/mp4");
        var document = providerAsset("provider-document", "script.pdf", "application/pdf");
        var registrar = mock(GenerationResultAssets.class);

        when(tasks.find(running.id()))
                .thenReturn(Mono.just(running), Mono.just(archiving));
        when(tasks.latestAttempt(running.id()))
                .thenReturn(Mono.just(Optional.of(attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(gateway.find(any())).thenReturn(Mono.just(new MediaGenerationGateway.State(
                MediaGenerationGateway.Phase.SUCCEEDED,
                "provider-task-1",
                "provider-request-1",
                null,
                null,
                new MediaGenerationGateway.Result(List.of(preview, video, document)))));
        when(tasks.archivedFiles(any())).thenReturn(Mono.just(List.of()));
        when(storageRoutes.resolve(StorageRoute.Purpose.CREATION_RESULT))
                .thenReturn(Mono.just(policy()));
        when(tasks.transition(
                        running.id(),
                        Set.of(GenerationTask.Status.PROVIDER_RUNNING),
                        GenerationTask.Status.DOWNLOADING))
                .thenReturn(Mono.just(downloading));
        when(tasks.transition(
                        running.id(),
                        Set.of(GenerationTask.Status.DOWNLOADING),
                        GenerationTask.Status.ARCHIVING))
                .thenReturn(Mono.just(archiving));
        when(storageTransfer.upload(any())).thenReturn(Mono.just(storageFile()));
        when(resultAssets.getIfAvailable()).thenReturn(registrar);
        when(registrar.register(any(), any(), any()))
                .thenReturn(Mono.just(List.of("asset-1", "asset-2")));
        when(tasks.succeed(eq(running.id()), eq(attempt.id()), anyList()))
                .thenReturn(Mono.just(succeeded));
        when(events.publish(any(), anyString(), anyMap())).thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(running.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.SUCCEEDED))
                .verifyComplete();

        var requests = ArgumentCaptor.forClass(StorageWriteRequest.class);
        verify(storageTransfer, times(2)).upload(requests.capture());
        assertThat(requests.getAllValues())
                .extracting(StorageWriteRequest::contentType)
                .containsExactly("image/png", "video/mp4");
        assertThat(requests.getAllValues())
                .extracting(request -> request.attributes().get("mediaType"))
                .containsExactly("image", "video");
        assertThat(requests.getAllValues())
                .extracting(request -> request.attributes().get("artifactStatus"))
                .containsOnly("displayable");
        verify(registrar).register(
                eq(new RequestIdentity("alice", "workspace-a")),
                eq(archiving),
                argThat(files -> files.size() == 2));
        verify(tasks).succeed(running.id(), attempt.id(), List.of("asset-1", "asset-2"));
    }

    @Test
    void archivesOnlyDisplayableMediaWhenTheFailedProviderReturnsMixedAssets() {
        var running = task(GenerationTask.Status.PROVIDER_RUNNING, true, "provider-task-1");
        var failed = task(running.id(), GenerationTask.Status.FAILED, true, "provider-task-1");
        var attempt = attempt(running.id(), GenerationTask.AttemptStatus.RUNNING);
        var route = new GenerationTasks.Route(profile(), gateway);
        var preview = providerAsset("provider-preview", "preview.png", "image/png");
        var video = providerAsset("provider-video", "video.mp4", "video/mp4");
        var document = providerAsset("provider-document", "script.pdf", "application/pdf");
        var registrar = mock(GenerationResultAssets.class);

        when(tasks.find(running.id())).thenReturn(Mono.just(running));
        when(tasks.latestAttempt(running.id()))
                .thenReturn(Mono.just(Optional.of(attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(gateway.find(any())).thenReturn(Mono.just(new MediaGenerationGateway.State(
                MediaGenerationGateway.Phase.FAILED,
                "provider-task-1",
                "provider-request-1",
                "provider-video-failed",
                "供应商视频生成失败。",
                new MediaGenerationGateway.Result(List.of(preview, video, document)))));
        when(tasks.archivedFiles(any())).thenReturn(Mono.just(List.of()));
        when(storageRoutes.resolve(StorageRoute.Purpose.CREATION_RESULT))
                .thenReturn(Mono.just(policy()));
        when(storageTransfer.upload(any())).thenReturn(Mono.just(storageFile()));
        when(resultAssets.getIfAvailable()).thenReturn(registrar);
        when(registrar.register(any(), any(), any()))
                .thenReturn(Mono.just(List.of("asset-1", "asset-2")));
        when(tasks.fail(
                        eq(running.id()),
                        eq(attempt.id()),
                        any(),
                        eq("provider-video-failed"),
                        eq("供应商视频生成失败。"),
                        eq(true),
                        any()))
                .thenReturn(Mono.just(failed));
        when(events.publish(eq(failed), eq(GenerationTaskEvents.TASK_FAILED), any()))
                .thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(running.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.FAILED))
                .verifyComplete();

        var requests = ArgumentCaptor.forClass(StorageWriteRequest.class);
        verify(storageTransfer, times(2)).upload(requests.capture());
        assertThat(requests.getAllValues())
                .extracting(StorageWriteRequest::contentType)
                .containsExactly("image/png", "video/mp4");
        verify(registrar).register(
                eq(new RequestIdentity("alice", "workspace-a")),
                eq(running),
                argThat(files -> files.size() == 2));
        verify(tasks, never()).succeed(any(), any(), any());
    }

    @Test
    void skipsPartialArchivingWhenTheFailedProviderReturnsOnlyNonMediaAssets() {
        var running = task(GenerationTask.Status.PROVIDER_RUNNING, true, "provider-task-1");
        var failed = task(running.id(), GenerationTask.Status.FAILED, true, "provider-task-1");
        var attempt = attempt(running.id(), GenerationTask.AttemptStatus.RUNNING);
        var route = new GenerationTasks.Route(profile(), gateway);
        var document = providerAsset("provider-document", "script.pdf", "application/pdf");

        when(tasks.find(running.id())).thenReturn(Mono.just(running));
        when(tasks.latestAttempt(running.id()))
                .thenReturn(Mono.just(Optional.of(attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(gateway.find(any())).thenReturn(Mono.just(new MediaGenerationGateway.State(
                MediaGenerationGateway.Phase.FAILED,
                "provider-task-1",
                "provider-request-1",
                "provider-video-failed",
                "供应商视频生成失败。",
                new MediaGenerationGateway.Result(List.of(document)))));
        when(tasks.fail(
                        eq(running.id()),
                        eq(attempt.id()),
                        any(),
                        eq("provider-video-failed"),
                        eq("供应商视频生成失败。"),
                        eq(true),
                        any()))
                .thenReturn(Mono.just(failed));
        when(events.publish(eq(failed), eq(GenerationTaskEvents.TASK_FAILED), any()))
                .thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(running.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.FAILED))
                .verifyComplete();

        verify(storageRoutes, never()).resolve(StorageRoute.Purpose.CREATION_RESULT);
        verifyNoInteractions(storageTransfer);
        verify(resultAssets, never()).getIfAvailable();
    }

    @Test
    void keepsTheTaskFailedWhenPartialAssetRegistrationFails() {
        var running = task(GenerationTask.Status.PROVIDER_RUNNING, true, "provider-task-1");
        var failed = task(running.id(), GenerationTask.Status.FAILED, true, "provider-task-1");
        var attempt = attempt(running.id(), GenerationTask.AttemptStatus.RUNNING);
        var route = new GenerationTasks.Route(profile(), gateway);
        var preview = providerAsset("provider-preview", "preview.png", "image/png");
        var registrar = mock(GenerationResultAssets.class);

        when(tasks.find(running.id())).thenReturn(Mono.just(running));
        when(tasks.latestAttempt(running.id()))
                .thenReturn(Mono.just(Optional.of(attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(gateway.find(any())).thenReturn(Mono.just(new MediaGenerationGateway.State(
                MediaGenerationGateway.Phase.FAILED,
                "provider-task-1",
                "provider-request-1",
                "provider-video-failed",
                "供应商视频生成失败。",
                new MediaGenerationGateway.Result(List.of(preview)))));
        when(tasks.archivedFiles(any())).thenReturn(Mono.just(List.of()));
        when(storageRoutes.resolve(StorageRoute.Purpose.CREATION_RESULT))
                .thenReturn(Mono.just(policy()));
        when(storageTransfer.upload(any())).thenReturn(Mono.just(storageFile()));
        when(resultAssets.getIfAvailable()).thenReturn(registrar);
        when(registrar.register(any(), any(), any()))
                .thenReturn(Mono.error(new IllegalStateException("asset store unavailable")));
        when(tasks.fail(
                        eq(running.id()),
                        eq(attempt.id()),
                        any(),
                        eq("provider-video-failed"),
                        eq("供应商视频生成失败。"),
                        eq(true),
                        any()))
                .thenReturn(Mono.just(failed));
        when(events.publish(eq(failed), eq(GenerationTaskEvents.TASK_FAILED), any()))
                .thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(running.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.FAILED))
                .verifyComplete();

        verify(registrar).register(
                eq(new RequestIdentity("alice", "workspace-a")),
                eq(running),
                argThat(files -> files.size() == 1));
        verify(events).publish(eq(failed), eq(GenerationTaskEvents.TASK_FAILED), any());
    }

    @Test
    void schedulesProviderRetryAfterFromTheRateLimitedResponse() {
        var queued = task(GenerationTask.Status.QUEUED, false, null);
        var dispatching = task(queued.id(), GenerationTask.Status.DISPATCHING, false, null);
        var retryQueued = task(queued.id(), GenerationTask.Status.RETRY_QUEUED, false, null);
        var attempt = attempt(queued.id(), GenerationTask.AttemptStatus.REQUESTING);
        var route = new GenerationTasks.Route(profile(), gateway);

        when(tasks.find(queued.id())).thenReturn(Mono.just(queued));
        when(tasks.latestAttempt(queued.id())).thenReturn(Mono.just(Optional.empty()));
        when(tasks.nextAttemptNumber(queued.id())).thenReturn(Mono.just(1));
        when(tasks.beginProcessing(eq(queued), any()))
                .thenReturn(Mono.just(new GenerationTaskStore.Processing(dispatching, attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(tasks.markProviderRequestStarted(queued.id())).thenReturn(Mono.just(dispatching));
        when(gateway.submit(any())).thenReturn(Mono.error(new MediaGenerationGateway.Failure(
                MediaGenerationGateway.RATE_LIMITED_CODE,
                MediaGenerationGateway.RATE_LIMITED_MESSAGE,
                false,
                new ProviderHttpException(
                        HttpStatus.TOO_MANY_REQUESTS,
                        "ai-provider-request-http-error",
                        "供应商接口返回 HTTP 429。",
                        java.time.Duration.ofSeconds(120),
                        null))));
        when(tasks.scheduleRetry(
                        eq(queued.id()),
                        eq(attempt.id()),
                        eq(attempt.attemptNo()),
                        eq(MediaGenerationGateway.RATE_LIMITED_CODE),
                        eq(MediaGenerationGateway.RATE_LIMITED_MESSAGE),
                        eq(false),
                        eq(false),
                        isNull(),
                        eq(java.time.Duration.ofSeconds(120))))
                .thenReturn(Mono.just(retryQueued));
        when(events.publish(any(), anyString(), anyMap())).thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(queued.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.RETRY_QUEUED))
                .verifyComplete();

        verify(tasks).scheduleRetry(
                eq(queued.id()),
                eq(attempt.id()),
                eq(attempt.attemptNo()),
                eq(MediaGenerationGateway.RATE_LIMITED_CODE),
                eq(MediaGenerationGateway.RATE_LIMITED_MESSAGE),
                eq(false),
                eq(false),
                isNull(),
                eq(java.time.Duration.ofSeconds(120)));
    }

    @Test
    void propagatesTransientInfrastructureErrorsWithoutFailingTheTask() {
        var running = task(GenerationTask.Status.PROVIDER_RUNNING, true, "provider-task-1");
        var attempt = attempt(running.id(), GenerationTask.AttemptStatus.RUNNING);

        when(tasks.find(running.id())).thenReturn(Mono.just(running));
        when(tasks.latestAttempt(running.id())).thenReturn(Mono.just(Optional.of(attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.error(new IllegalStateException("database down")));

        StepVerifier.create(pipeline.process(running.id()))
                .expectError(IllegalStateException.class)
                .verify();

        verify(tasks, never()).fail(any(), any(), any(), anyString(), anyString(), anyBoolean(), any());
        verify(tasks, never()).scheduleRetry(
                any(), any(), anyInt(), anyString(), anyString(), anyBoolean(), anyBoolean(), any(), any());
    }

    @Test
    void retriesWhenResultArchivingFails() {
        var running = task(GenerationTask.Status.PROVIDER_RUNNING, true, "provider-task-1");
        var downloading = task(running.id(), GenerationTask.Status.DOWNLOADING, true, "provider-task-1");
        var archiving = task(running.id(), GenerationTask.Status.ARCHIVING, true, "provider-task-1");
        var retryQueued = task(running.id(), GenerationTask.Status.RETRY_QUEUED, false, null);
        var attempt = attempt(running.id(), GenerationTask.AttemptStatus.RUNNING);
        var route = new GenerationTasks.Route(profile(), gateway);

        when(tasks.find(running.id())).thenReturn(Mono.just(running));
        when(tasks.latestAttempt(running.id())).thenReturn(Mono.just(Optional.of(attempt)));
        when(tasks.cancelled(any())).thenReturn(Mono.just(false));
        when(tasks.routeFor(any(), eq(MODEL_ID))).thenReturn(Mono.just(route));
        when(gateway.find(any())).thenReturn(Mono.just(new MediaGenerationGateway.State(
                MediaGenerationGateway.Phase.SUCCEEDED,
                "provider-task-1",
                "provider-request-1",
                null,
                null,
                new MediaGenerationGateway.Result(List.of(providerAsset("provider-asset-1"))))));
        when(tasks.archivedFiles(any())).thenReturn(Mono.just(List.of()));
        when(storageRoutes.resolve(StorageRoute.Purpose.CREATION_RESULT))
                .thenReturn(Mono.just(policy()));
        when(tasks.transition(
                        running.id(),
                        Set.of(GenerationTask.Status.PROVIDER_RUNNING),
                        GenerationTask.Status.DOWNLOADING))
                .thenReturn(Mono.just(downloading));
        when(tasks.transition(
                        running.id(),
                        Set.of(GenerationTask.Status.DOWNLOADING),
                        GenerationTask.Status.ARCHIVING))
                .thenReturn(Mono.just(archiving));
        when(storageTransfer.upload(any()))
                .thenReturn(Mono.error(new IllegalStateException("storage down")));
        when(tasks.scheduleRetry(
                        eq(running.id()),
                        eq(attempt.id()),
                        eq(attempt.attemptNo()),
                        eq(ProviderFailureClassifier.ARCHIVE_FAILED_CODE),
                        eq(ProviderFailureClassifier.ARCHIVE_FAILED_MESSAGE),
                        eq(false),
                        eq(false),
                        isNull(),
                        isNull()))
                .thenReturn(Mono.just(retryQueued));
        when(events.publish(any(), anyString(), anyMap())).thenReturn(Mono.empty());

        StepVerifier.create(pipeline.process(running.id()))
                .assertNext(result -> assertThat(result.status())
                        .isEqualTo(GenerationTask.Status.RETRY_QUEUED))
                .verifyComplete();

        verify(tasks).scheduleRetry(
                eq(running.id()),
                eq(attempt.id()),
                eq(attempt.attemptNo()),
                eq(ProviderFailureClassifier.ARCHIVE_FAILED_CODE),
                eq(ProviderFailureClassifier.ARCHIVE_FAILED_MESSAGE),
                eq(false),
                eq(false),
                isNull(),
                isNull());
        verify(tasks, never()).fail(any(), any(), any(), anyString(), anyString(), anyBoolean(), any());
    }

    private static GenerationTask task(
            GenerationTask.Status status, boolean providerRequestSent, String providerTaskId) {
        return task(UUID.randomUUID(), status, providerRequestSent, providerTaskId);
    }

    private static GenerationTask task(
            UUID id,
            GenerationTask.Status status,
            boolean providerRequestSent,
            String providerTaskId) {
        return task(
                id,
                GenerationTask.MediaType.IMAGE,
                GenerationTask.Operation.TEXT,
                status,
                providerRequestSent,
                providerTaskId);
    }

    private static GenerationTask audioTask(
            GenerationTask.Status status, boolean providerRequestSent, String providerTaskId) {
        return audioTask(UUID.randomUUID(), status, providerRequestSent, providerTaskId);
    }

    private static GenerationTask audioTask(
            GenerationTask.Status status,
            boolean providerRequestSent,
            String providerTaskId,
            Map<String, Object> settings) {
        return audioTask(
                UUID.randomUUID(), status, providerRequestSent, providerTaskId, settings);
    }

    private static GenerationTask audioTask(
            UUID id,
            GenerationTask.Status status,
            boolean providerRequestSent,
            String providerTaskId) {
        return audioTask(id, status, providerRequestSent, providerTaskId, Map.of());
    }

    private static GenerationTask audioTask(
            UUID id,
            GenerationTask.Status status,
            boolean providerRequestSent,
            String providerTaskId,
            Map<String, Object> settings) {
        return task(
                id,
                GenerationTask.MediaType.AUDIO,
                GenerationTask.Operation.SPEECH,
                status,
                providerRequestSent,
                providerTaskId,
                settings);
    }

    private static GenerationTask task(
            UUID id,
            GenerationTask.MediaType mediaType,
            GenerationTask.Operation operation,
            GenerationTask.Status status,
            boolean providerRequestSent,
            String providerTaskId) {
        return task(
                id,
                mediaType,
                operation,
                status,
                providerRequestSent,
                providerTaskId,
                Map.of());
    }

    private static GenerationTask task(
            UUID id,
            GenerationTask.MediaType mediaType,
            GenerationTask.Operation operation,
            GenerationTask.Status status,
            boolean providerRequestSent,
            String providerTaskId,
            Map<String, Object> settings) {
        return new GenerationTask(
                id,
                "alice",
                "workspace-a",
                null,
                null,
                null,
                null,
                mediaType,
                operation,
                MODEL_ID,
                "prompt",
                settings,
                List.of(),
                status,
                providerRequestSent,
                providerTaskId,
                List.of(),
                status == GenerationTask.Status.FAILED ? "generation-provider-result-missing" : null,
                status == GenerationTask.Status.FAILED ? "provider returned no assets" : null,
                null,
                "idempotency",
                NOW,
                status == GenerationTask.Status.QUEUED ? null : NOW,
                status.terminal() ? NOW : null);
    }

    private static GenerationTask.Attempt attempt(
            UUID taskId, GenerationTask.AttemptStatus status) {
        return attempt(taskId, status, 1);
    }

    private static GenerationTask.Attempt attempt(
            UUID taskId, GenerationTask.AttemptStatus status, int attemptNo) {
        return new GenerationTask.Attempt(
                UUID.randomUUID(),
                taskId,
                attemptNo,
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

    private static GenerationModelProfile profile() {
        return new GenerationModelProfile(
                MODEL_ID,
                "provider-a",
                "provider-model-a",
                UUID.randomUUID(),
                Set.of(GenerationTask.MediaType.IMAGE),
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

    private static MediaGenerationGateway.Submission submission(
            MediaGenerationGateway.Asset asset) {
        return new MediaGenerationGateway.Submission(
                "provider-task-1",
                "provider-request-1",
                UUID.randomUUID(),
                providerState(asset));
    }

    private static MediaGenerationGateway.State providerState(
            MediaGenerationGateway.Asset asset) {
        return new MediaGenerationGateway.State(
                MediaGenerationGateway.Phase.SUCCEEDED,
                "provider-task-1",
                "provider-request-1",
                null,
                null,
                new MediaGenerationGateway.Result(List.of(asset)));
    }

    private static MediaGenerationGateway.Asset providerAsset(String id) {
        return providerAsset(id, "result.png", "image/png");
    }

    private static MediaGenerationGateway.Asset providerAsset(
            String id, String originalName, String contentType) {
        Flux<DataBuffer> body = Flux.just(
                DefaultDataBufferFactory.sharedInstance.wrap(new byte[] {1, 2, 3}));
        return new MediaGenerationGateway.Asset(
                id, originalName, contentType, 3, body);
    }

    private static StoragePolicy policy() {
        var policy = new StoragePolicy();
        var metadata = new Metadata();
        metadata.setName("creation-results");
        policy.setMetadata(metadata);
        return policy;
    }

    private static StorageFile storageFile() {
        var file = new StorageFile();
        var metadata = new Metadata();
        metadata.setName("storage-file-1");
        file.setMetadata(metadata);
        file.getSpec().setOriginalName("result.png");
        file.getSpec().setContentType("image/png");
        file.getSpec().setSize(3);
        file.getSpec().setAttributes(Map.of("generationTaskId", "task", "providerAssetId", "provider-asset-1"));
        return file;
    }
}
