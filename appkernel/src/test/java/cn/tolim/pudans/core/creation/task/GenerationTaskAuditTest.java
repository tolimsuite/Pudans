package cn.tolim.pudans.core.creation.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.audit.AuditRecord;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.core.audit.AuditLog;
import cn.tolim.pudans.infra.exception.ApiException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

@ExtendWith(MockitoExtension.class)
class GenerationTaskAuditTest {

    @Mock
    AuditLog auditLog;

    @Test
    void settlementFailureRecordsOnlyReconciliationIdentifiers() {
        var task = task();
        var record = new AuditRecord();
        var error = new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE, "ai-quota-settlement-failed", "配额结算暂时不可用。");
        when(auditLog.newRecord(
                        task.id().toString(), task.ownerId(), "GENERATION_TASK_SETTLEMENT_FAILURE"))
                .thenReturn(record);

        new GenerationTaskAudit(auditLog).settlementFailure(task, error);

        verify(auditLog).record(record);
        assertThat(record.getResourceType()).isEqualTo("GenerationTask");
        assertThat(record.getResourceName()).isEqualTo(task.id().toString());
        assertThat(record.getResult()).isEqualTo("FAILURE");
        assertThat(record.getContext())
                .containsOnlyKeys("taskId", "quotaReservationId", "modelId", "errorType", "errorCode")
                .containsEntry("taskId", task.id())
                .containsEntry("quotaReservationId", task.quotaReservationId())
                .containsEntry("modelId", task.modelId())
                .containsEntry("errorType", "ApiException")
                .containsEntry("errorCode", "ai-quota-settlement-failed");
    }

    @Test
    void quotaReleaseFailureRecordsOnlyReconciliationIdentifiers() {
        var task = task();
        var record = new AuditRecord();
        var error = new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE, "ai-quota-release-failed", "配额释放暂时不可用。");
        when(auditLog.newRecord(
                        task.id().toString(), task.ownerId(), "GENERATION_TASK_QUOTA_RELEASE_FAILURE"))
                .thenReturn(record);

        new GenerationTaskAudit(auditLog).quotaReleaseFailure(task, error);

        verify(auditLog).record(record);
        assertThat(record.getResourceType()).isEqualTo("GenerationTask");
        assertThat(record.getResourceName()).isEqualTo(task.id().toString());
        assertThat(record.getResult()).isEqualTo("FAILURE");
        assertThat(record.getContext())
                .containsOnlyKeys("taskId", "quotaReservationId", "modelId", "errorType", "errorCode")
                .containsEntry("taskId", task.id())
                .containsEntry("quotaReservationId", task.quotaReservationId())
                .containsEntry("modelId", task.modelId())
                .containsEntry("errorType", "ApiException")
                .containsEntry("errorCode", "ai-quota-release-failed");
    }

    @Test
    void quotaReleaseFailureWithoutTaskUsesTheReservationAsTheResource() {
        var reservationId = UUID.randomUUID();
        var record = new AuditRecord();
        var error = new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE, "ai-quota-release-failed", "配额释放暂时不可用。");
        when(auditLog.newRecord(
                        reservationId.toString(), null, "GENERATION_TASK_QUOTA_RELEASE_FAILURE"))
                .thenReturn(record);

        new GenerationTaskAudit(auditLog).quotaReleaseFailure(reservationId, error);

        verify(auditLog).record(record);
        assertThat(record.getResourceType()).isEqualTo("QuotaReservation");
        assertThat(record.getResourceName()).isEqualTo(reservationId.toString());
        assertThat(record.getResult()).isEqualTo("FAILURE");
        assertThat(record.getContext())
                .containsOnlyKeys("taskId", "quotaReservationId", "modelId", "errorType", "errorCode")
                .containsEntry("taskId", null)
                .containsEntry("quotaReservationId", reservationId)
                .containsEntry("modelId", null)
                .containsEntry("errorType", "ApiException")
                .containsEntry("errorCode", "ai-quota-release-failed");
    }

    @Test
    void providerFailureRecordsAttemptAndProviderContextWithoutPromptText() {
        var task = task();
        var attempt = new GenerationTask.Attempt(
                UUID.randomUUID(),
                task.id(),
                2,
                UUID.randomUUID(),
                task.modelId(),
                "provider-task-1",
                "provider-request-1",
                GenerationTask.AttemptStatus.FAILED,
                "generation-input-sensitive",
                "sensitive",
                Instant.parse("2026-11-25T08:00:01Z"),
                Instant.parse("2026-11-25T08:00:02Z"));
        var record = new AuditRecord();
        when(auditLog.newRecord(
                        task.id().toString(), task.ownerId(), "GENERATION_TASK_PROVIDER_FAILURE"))
                .thenReturn(record);

        new GenerationTaskAudit(auditLog).providerFailure(
                task, attempt, "dashscope", "generation-input-sensitive", true);

        assertThat(record.getContext())
                .containsEntry("taskId", task.id())
                .containsEntry("provider", "dashscope")
                .containsEntry("providerRequestSent", true)
                .containsEntry("attemptNo", 2)
                .containsEntry("providerRequestId", "provider-request-1")
                .containsEntry("providerTaskId", "provider-task-1")
                .doesNotContainKey("prompt")
                .doesNotContainValue("secret prompt");
    }

    @Test
    void localInputFailureUsesTheLocalAuditOperation() {
        var task = task();
        var record = new AuditRecord();
        var code = "generation-input-asset-url-unavailable";
        when(auditLog.newRecord(task.id().toString(), task.ownerId(), "GENERATION_TASK_LOCAL_FAILURE"))
                .thenReturn(record);

        new GenerationTaskAudit(auditLog).localFailure(task, code);

        verify(auditLog).record(record);
        assertThat(record.getResult()).isEqualTo("FAILURE");
        assertThat(record.getContext())
                .containsOnlyKeys("taskId", "modelId", "errorCode")
                .containsEntry("taskId", task.id())
                .containsEntry("modelId", task.modelId())
                .containsEntry("errorCode", code);
    }

    private static GenerationTask task() {
        return new GenerationTask(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                null,
                null,
                null,
                null,
                GenerationTask.MediaType.IMAGE,
                GenerationTask.Operation.TEXT,
                UUID.randomUUID(),
                "secret prompt",
                Map.of("ratio", "1:1"),
                List.of(),
                GenerationTask.Status.SUCCEEDED,
                false,
                null,
                List.of("asset-1"),
                null,
                null,
                UUID.randomUUID(),
                "request-1",
                Instant.parse("2026-11-25T08:00:00Z"),
                Instant.parse("2026-11-25T08:00:01Z"),
                Instant.parse("2026-11-25T08:00:02Z"));
    }
}
