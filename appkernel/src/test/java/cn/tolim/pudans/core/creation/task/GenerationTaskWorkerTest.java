package cn.tolim.pudans.core.creation.task;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.core.creation.provider.MediaGenerationGateway;
import cn.tolim.pudans.core.creation.provider.ProviderFailureClassifier;
import cn.tolim.pudans.infra.redis.ReactiveRedisTokenLease.LeaseResult;
import cn.tolim.pudans.infra.redis.ReactiveRedisTokenLease.TokenLease;
import cn.tolim.pudans.infra.r2dbc.creation.GenerationTaskStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class GenerationTaskWorkerTest {

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");

    private static final UUID TASK_ID = UUID.randomUUID();

    private static final UUID MODEL_ID = UUID.randomUUID();

    @Mock
    AiTaskQueue queue;

    @Mock
    GenerationTaskLeases leases;

    @Mock
    GenerationTasks tasks;

    @Mock
    GenerationTaskPipeline pipeline;

    @Mock
    GenerationTaskStore store;

    private GenerationTaskWorker worker;

    @BeforeEach
    void setUp() {
        worker = new GenerationTaskWorker(queue, leases, tasks, pipeline, store);
        worker.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void acknowledgesTerminalTasksWithoutAcquiringALease() {
        var task = task(GenerationTask.Status.SUCCEEDED);
        var message = message(TASK_ID);
        when(tasks.find(TASK_ID)).thenReturn(Mono.just(task));
        when(queue.acknowledge("1-0")).thenReturn(Mono.empty());

        StepVerifier.create(worker.processMessage(message)).verifyComplete();

        verify(queue).acknowledge("1-0");
        verifyNoInteractions(leases, pipeline, store);
    }

    @Test
    void deadLettersMessagesWithInvalidTaskIds() {
        var message = new AiTaskQueue.Message("1-0", null);
        when(queue.deadLetter("1-0", null, "invalid-task-id")).thenReturn(Mono.empty());

        StepVerifier.create(worker.processMessage(message)).verifyComplete();

        verify(queue).deadLetter("1-0", null, "invalid-task-id");
        verifyNoInteractions(tasks, leases, pipeline, store);
    }

    @Test
    void deadLettersMessagesForMissingTasks() {
        var message = message(TASK_ID);
        when(tasks.find(TASK_ID)).thenReturn(Mono.empty());
        when(queue.deadLetter("1-0", TASK_ID, "task-not-found")).thenReturn(Mono.empty());

        StepVerifier.create(worker.processMessage(message)).verifyComplete();

        verify(queue).deadLetter("1-0", TASK_ID, "task-not-found");
        verifyNoInteractions(leases, pipeline);
    }

    @Test
    void exhaustsTasksThatReachedTheAttemptLimitBeforeTakingALease() {
        var task = task(GenerationTask.Status.QUEUED);
        var failed = task(GenerationTask.Status.FAILED);
        var message = message(TASK_ID);
        when(tasks.find(TASK_ID)).thenReturn(Mono.just(task));
        when(store.countAttempts(TASK_ID))
                .thenReturn(Mono.just((long) GenerationTaskKeys.MAX_ATTEMPTS));
        when(pipeline.exhaust(task)).thenReturn(Mono.just(failed));
        when(queue.deadLetter("1-0", TASK_ID, "attempts-exhausted")).thenReturn(Mono.empty());

        StepVerifier.create(worker.processMessage(message)).verifyComplete();

        verify(queue).deadLetter("1-0", TASK_ID, "attempts-exhausted");
        verifyNoInteractions(leases);
    }

    @Test
    void terminatesARetryTaskWhoseLatestAttemptWasSensitive() {
        var retrying = task(GenerationTask.Status.RETRY_QUEUED);
        var failed = task(GenerationTask.Status.FAILED);
        var attempt = failedAttempt(
                ProviderFailureClassifier.SENSITIVE_CODE,
                ProviderFailureClassifier.SENSITIVE_MESSAGE);
        var message = message(TASK_ID);
        when(tasks.find(TASK_ID)).thenReturn(Mono.just(retrying));
        when(tasks.latestAttempt(TASK_ID)).thenReturn(Mono.just(Optional.of(attempt)));
        when(pipeline.terminate(
                        retrying,
                        ProviderFailureClassifier.SENSITIVE_CODE,
                        ProviderFailureClassifier.SENSITIVE_MESSAGE))
                .thenReturn(Mono.just(failed));
        when(queue.deadLetter("1-0", TASK_ID, "terminal-retry-blocked")).thenReturn(Mono.empty());

        StepVerifier.create(worker.processMessage(message)).verifyComplete();

        verify(pipeline).terminate(
                retrying,
                ProviderFailureClassifier.SENSITIVE_CODE,
                ProviderFailureClassifier.SENSITIVE_MESSAGE);
        verify(queue).deadLetter("1-0", TASK_ID, "terminal-retry-blocked");
        verify(store, never()).countAttempts(any());
        verifyNoInteractions(leases);
    }

    @Test
    void allowsARetryTaskWhoseLatestAttemptWasLocalInputFailure() {
        var retrying = task(GenerationTask.Status.RETRY_QUEUED);
        var succeeded = task(GenerationTask.Status.SUCCEEDED);
        var attempt = failedAttempt(
                MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_CODE,
                MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_MESSAGE);
        var lease = lease();
        var message = message(TASK_ID);
        when(tasks.find(TASK_ID)).thenReturn(Mono.just(retrying));
        when(tasks.latestAttempt(TASK_ID)).thenReturn(Mono.just(Optional.of(attempt)));
        when(store.countAttempts(TASK_ID)).thenReturn(Mono.just(1L));
        when(leases.acquire(TASK_ID)).thenReturn(Mono.just(lease));
        when(leases.heartbeats(eq(lease), anyString())).thenReturn(Flux.never());
        when(pipeline.process(TASK_ID)).thenReturn(Mono.just(succeeded));
        when(queue.acknowledge("1-0")).thenReturn(Mono.empty());
        when(leases.release(lease)).thenReturn(Mono.just(LeaseResult.APPLIED));

        StepVerifier.create(worker.processMessage(message)).verifyComplete();

        verify(pipeline, never()).terminate(any(), anyString(), anyString());
        verify(pipeline).process(TASK_ID);
        verify(queue).acknowledge("1-0");
    }

    @Test
    void allowsARetryTaskWhoseLatestAttemptWasTemporary() {
        var retrying = task(GenerationTask.Status.RETRY_QUEUED);
        var succeeded = task(GenerationTask.Status.SUCCEEDED);
        var attempt = failedAttempt(
                ProviderFailureClassifier.UNAVAILABLE_CODE,
                ProviderFailureClassifier.UNAVAILABLE_MESSAGE);
        var lease = lease();
        var message = message(TASK_ID);
        when(tasks.find(TASK_ID)).thenReturn(Mono.just(retrying));
        when(tasks.latestAttempt(TASK_ID)).thenReturn(Mono.just(Optional.of(attempt)));
        when(store.countAttempts(TASK_ID)).thenReturn(Mono.just(1L));
        when(leases.acquire(TASK_ID)).thenReturn(Mono.just(lease));
        when(leases.heartbeats(eq(lease), anyString())).thenReturn(Flux.never());
        when(pipeline.process(TASK_ID)).thenReturn(Mono.just(succeeded));
        when(queue.acknowledge("1-0")).thenReturn(Mono.empty());
        when(leases.release(lease)).thenReturn(Mono.just(LeaseResult.APPLIED));

        StepVerifier.create(worker.processMessage(message)).verifyComplete();

        verify(pipeline, never()).terminate(any(), anyString(), anyString());
        verify(pipeline).process(TASK_ID);
        verify(queue).acknowledge("1-0");
    }

    @Test
    void executesUnderAHeartbeatLeaseAndAcknowledgesTheTerminalResult() {
        var task = task(GenerationTask.Status.QUEUED);
        var succeeded = task(GenerationTask.Status.SUCCEEDED);
        var lease = lease();
        var message = message(TASK_ID);
        when(tasks.find(TASK_ID)).thenReturn(Mono.just(task));
        when(store.countAttempts(TASK_ID)).thenReturn(Mono.just(1L));
        when(leases.acquire(TASK_ID)).thenReturn(Mono.just(lease));
        when(leases.heartbeats(eq(lease), anyString())).thenReturn(Flux.never());
        when(pipeline.process(TASK_ID)).thenReturn(Mono.just(succeeded));
        when(queue.acknowledge("1-0")).thenReturn(Mono.empty());
        when(leases.release(lease)).thenReturn(Mono.just(LeaseResult.APPLIED));

        StepVerifier.create(worker.processMessage(message)).verifyComplete();

        verify(pipeline).process(TASK_ID);
        verify(queue).acknowledge("1-0");
        verify(leases).release(lease);
    }

    @Test
    void acknowledgesDuplicatesWhenAnotherWorkerStillOwnsTheHeartbeat() {
        var task = task(GenerationTask.Status.QUEUED);
        var message = message(TASK_ID);
        when(tasks.find(TASK_ID)).thenReturn(Mono.just(task));
        when(store.countAttempts(TASK_ID)).thenReturn(Mono.just(1L));
        when(leases.acquire(TASK_ID)).thenReturn(Mono.empty());
        when(leases.alive(TASK_ID)).thenReturn(Mono.just(true));
        when(queue.acknowledge("1-0")).thenReturn(Mono.empty());

        StepVerifier.create(worker.processMessage(message)).verifyComplete();

        verify(queue).acknowledge("1-0");
        verifyNoInteractions(pipeline);
        verify(leases, never()).release(any());
    }

    @Test
    void leavesTheMessagePendingWhenNeitherTheLeaseNorHeartbeatExists() {
        var task = task(GenerationTask.Status.QUEUED);
        var message = message(TASK_ID);
        when(tasks.find(TASK_ID)).thenReturn(Mono.just(task));
        when(store.countAttempts(TASK_ID)).thenReturn(Mono.just(1L));
        when(leases.acquire(TASK_ID)).thenReturn(Mono.empty());
        when(leases.alive(TASK_ID)).thenReturn(Mono.just(false));

        StepVerifier.create(worker.processMessage(message)).verifyComplete();

        verify(queue, never()).acknowledge(any());
        verifyNoInteractions(pipeline);
    }

    @Test
    void stopsProcessingWithoutAcknowledgingWhenTheLeaseHeartbeatIsLost() {
        var task = task(GenerationTask.Status.QUEUED);
        var lease = lease();
        var message = message(TASK_ID);
        when(tasks.find(TASK_ID)).thenReturn(Mono.just(task));
        when(store.countAttempts(TASK_ID)).thenReturn(Mono.just(1L));
        when(leases.acquire(TASK_ID)).thenReturn(Mono.just(lease));
        when(leases.heartbeats(eq(lease), anyString())).thenReturn(Flux.just(false));
        when(pipeline.process(TASK_ID)).thenReturn(Mono.never());
        when(leases.release(lease)).thenReturn(Mono.just(LeaseResult.LOST));

        StepVerifier.create(worker.processMessage(message)).verifyComplete();

        verify(queue, never()).acknowledge(any());
        verify(leases).release(lease);
    }

    @Test
    void requeuesStaleTasksWithTheRecoveryReason() {
        var first = task(GenerationTask.Status.QUEUED);
        var second = task(UUID.randomUUID(), GenerationTask.Status.PROVIDER_RUNNING);
        when(store.listRecoverable(NOW.minus(Duration.ofMinutes(1)), 200))
                .thenReturn(Flux.just(first, second));
        when(queue.enqueue(first.id(), "recovery")).thenReturn(Mono.just("1-0"));
        when(queue.enqueue(second.id(), "recovery")).thenReturn(Mono.just("2-0"));

        StepVerifier.create(worker.recoverStale()).verifyComplete();

        verify(queue).enqueue(first.id(), "recovery");
        verify(queue).enqueue(second.id(), "recovery");
    }

    @Test
    void periodicallyRequeuesStaleTasks() {
        var task = task(GenerationTask.Status.QUEUED);
        when(store.listRecoverable(NOW.minus(Duration.ofMinutes(1)), 200))
                .thenReturn(Flux.just(task));
        when(queue.enqueue(task.id(), "recovery")).thenReturn(Mono.just("1-0"));

        worker.scheduleRecovery();

        verify(queue, timeout(1_000)).enqueue(task.id(), "recovery");
    }

    @Test
    void keepsPollingAfterEachBatch() {
        when(queue.ensureGroup()).thenReturn(Mono.empty());
        when(store.listRecoverable(NOW.minus(Duration.ofMinutes(1)), 200))
                .thenReturn(Flux.empty());
        when(queue.read(anyString(), eq(30), any())).thenReturn(Flux.empty());
        when(queue.autoClaim(anyString(), any(), eq(30))).thenReturn(Flux.empty());

        worker.start();

        verify(queue, timeout(1_000)).read(anyString(), eq(30), any());
        clearInvocations(queue);
        verify(queue, timeout(1_000)).read(anyString(), eq(30), any());

        worker.stop();
    }

    @Test
    void dispatchesNextTaskWhileAnotherTaskIsStillRunning() {
        var runningTaskId = UUID.randomUUID();
        var readyTaskId = UUID.randomUUID();
        var running = task(runningTaskId, GenerationTask.Status.QUEUED);
        var ready = task(readyTaskId, GenerationTask.Status.QUEUED);
        var succeeded = task(readyTaskId, GenerationTask.Status.SUCCEEDED);
        var runningLease = lease(runningTaskId);
        var readyLease = lease(readyTaskId);
        when(queue.ensureGroup()).thenReturn(Mono.empty());
        when(store.listRecoverable(NOW.minus(Duration.ofMinutes(1)), 200))
                .thenReturn(Flux.empty());
        when(queue.read(anyString(), anyInt(), any()))
                .thenReturn(Flux.just(message("1-0", runningTaskId)))
                .thenReturn(Flux.just(message("2-0", readyTaskId)))
                .thenReturn(Flux.empty());
        when(queue.autoClaim(anyString(), any(), anyInt())).thenReturn(Flux.empty());
        when(tasks.find(runningTaskId)).thenReturn(Mono.just(running));
        when(tasks.find(readyTaskId)).thenReturn(Mono.just(ready));
        when(store.countAttempts(runningTaskId)).thenReturn(Mono.just(1L));
        when(store.countAttempts(readyTaskId)).thenReturn(Mono.just(1L));
        when(leases.acquire(runningTaskId)).thenReturn(Mono.just(runningLease));
        when(leases.acquire(readyTaskId)).thenReturn(Mono.just(readyLease));
        when(leases.heartbeats(any(TokenLease.class), anyString())).thenReturn(Flux.never());
        when(pipeline.process(runningTaskId)).thenReturn(Mono.never());
        when(pipeline.process(readyTaskId)).thenReturn(Mono.just(succeeded));
        when(queue.acknowledge("2-0")).thenReturn(Mono.empty());
        when(leases.release(any(TokenLease.class))).thenReturn(Mono.just(LeaseResult.APPLIED));

        worker.start();

        verify(queue, timeout(2_000)).acknowledge("2-0");
        verify(queue, never()).acknowledge("1-0");

        worker.stop();
    }

    @Test
    void dispatchesOnlyUpToTheConfiguredConcurrencyLimit() {
        var taskIds = java.util.stream.IntStream.range(0, 31)
                .mapToObj(ignored -> UUID.randomUUID())
                .toList();
        var messages = taskIds.stream()
                .map(taskId -> message(UUID.randomUUID().toString(), taskId))
                .toList();
        var remaining = new java.util.ArrayList<>(messages);
        when(queue.ensureGroup()).thenReturn(Mono.empty());
        when(store.listRecoverable(NOW.minus(Duration.ofMinutes(1)), 200))
                .thenReturn(Flux.empty());
        when(queue.read(anyString(), anyInt(), any())).thenAnswer(invocation -> {
            var count = (Integer) invocation.getArgument(1);
            var batch = remaining.stream().limit(count).toList();
            remaining.removeAll(batch);
            return Flux.fromIterable(batch);
        });
        when(tasks.find(any(UUID.class))).thenAnswer(invocation -> Mono.just(
                task((UUID) invocation.getArgument(0), GenerationTask.Status.QUEUED)));
        when(store.countAttempts(any(UUID.class))).thenReturn(Mono.just(1L));
        when(leases.acquire(any(UUID.class))).thenAnswer(invocation -> Mono.just(
                lease((UUID) invocation.getArgument(0))));
        when(leases.heartbeats(any(TokenLease.class), anyString())).thenReturn(Flux.never());
        when(pipeline.process(any(UUID.class))).thenReturn(Mono.never());

        worker.start();

        verify(pipeline, timeout(2_000).times(30)).process(any(UUID.class));

        worker.stop();
    }

    private static AiTaskQueue.Message message(UUID taskId) {
        return message("1-0", taskId);
    }

    private static AiTaskQueue.Message message(String recordId, UUID taskId) {
        return new AiTaskQueue.Message(recordId, taskId);
    }

    private static TokenLease lease() {
        return lease(TASK_ID);
    }

    private static TokenLease lease(UUID taskId) {
        return new TokenLease(
                GenerationTaskKeys.lock(taskId), UUID.randomUUID().toString(), Duration.ofSeconds(90));
    }

    private static GenerationTask task(GenerationTask.Status status) {
        return task(TASK_ID, status);
    }

    private static GenerationTask task(UUID id, GenerationTask.Status status) {
        return new GenerationTask(
                id,
                "alice",
                "workspace-a",
                null,
                null,
                null,
                null,
                GenerationTask.MediaType.IMAGE,
                GenerationTask.Operation.TEXT,
                MODEL_ID,
                "prompt",
                Map.of(),
                List.of(),
                status,
                status != GenerationTask.Status.QUEUED,
                null,
                List.of(),
                null,
                null,
                null,
                "idempotency",
                NOW,
                status == GenerationTask.Status.QUEUED ? null : NOW,
                status.terminal() ? NOW : null);
    }

    private static GenerationTask.Attempt failedAttempt(String errorCode, String errorMessage) {
        return new GenerationTask.Attempt(
                UUID.randomUUID(),
                TASK_ID,
                1,
                UUID.randomUUID(),
                MODEL_ID,
                null,
                null,
                GenerationTask.AttemptStatus.FAILED,
                errorCode,
                errorMessage,
                NOW,
                NOW);
    }
}
