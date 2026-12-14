package cn.tolim.pudans.core.creation.task;

import cn.tolim.pudans.contract.audit.AuditRecord;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskSummary;
import cn.tolim.pudans.core.audit.AuditLog;
import cn.tolim.pudans.infra.exception.ApiException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@Component
public class GenerationTaskAudit {

    private final AuditLog auditLog;

    public GenerationTaskAudit(AuditLog auditLog) {
        this.auditLog = auditLog;
    }

    // 请求内的启动、取消和重试审计复用统一审计链路。
    public Mono<Void> record(
            ServerWebExchange exchange,
            String operation,
            GenerationTask task,
            boolean success,
            Map<String, Object> extra) {
        return record(exchange, operation, summary(task), success, extra);
    }

    // 请求响应只含摘要时同样记录统一审计字段。
    public Mono<Void> record(
            ServerWebExchange exchange,
            String operation,
            GenerationTaskSummary task,
            boolean success,
            Map<String, Object> extra) {
        var context = new LinkedHashMap<String, Object>();
        context.put("taskId", task.id());
        context.put("status", task.status().getCode());
        context.put("mediaType", task.mediaType());
        context.put("operation", task.operation());
        context.put("modelId", task.modelId());
        context.put("providerRequestSent", task.providerRequestSent());
        if (extra != null) {
            context.putAll(extra);
        }
        return auditLog.recordChild(
                exchange,
                null,
                operation,
                "GenerationTask",
                task.id().toString(),
                success ? "SUCCESS" : "FAILURE",
                context,
                null);
    }

    private static GenerationTaskSummary summary(GenerationTask task) {
        return GenerationTasks.summary(task);
    }

    // 后台供应商失败没有请求上下文，使用任务自身作为追踪来源。
    public void providerFailure(GenerationTask task, String errorCode) {
        providerFailure(task, null, null, errorCode, task.providerRequestSent());
    }

    // 供应商尝试失败保留最小排查字段，不记录提示词正文。
    public void providerFailure(
            GenerationTask task,
            GenerationTask.Attempt attempt,
            String provider,
            String errorCode,
            boolean providerRequestSent) {
        var extra = new LinkedHashMap<String, Object>();
        extra.put("provider", provider);
        extra.put("providerRequestSent", providerRequestSent);
        if (attempt != null) {
            extra.put("attemptNo", attempt.attemptNo());
            extra.put("providerRequestId", attempt.providerRequestId());
            extra.put("providerTaskId", attempt.providerTaskId());
        }
        failure(task, errorCode, "GENERATION_TASK_PROVIDER_FAILURE", extra);
    }

    // 输入素材或本地存储配置失败与供应商故障分开记录。
    public void localFailure(GenerationTask task, String errorCode) {
        failure(task, errorCode, "GENERATION_TASK_LOCAL_FAILURE", Map.of());
    }

    // 两类失败复用同一审计结构，只通过操作名区分来源。
    private void failure(
            GenerationTask task, String errorCode, String operation, Map<String, Object> extra) {
        var record = auditLog.newRecord(task.id().toString(), task.ownerId(), operation);
        record.setResourceType("GenerationTask");
        record.setResourceName(task.id().toString());
        record.setResult("FAILURE");
        var context = new LinkedHashMap<String, Object>();
        context.put("taskId", task.id());
        context.put("modelId", task.modelId());
        context.put("errorCode", errorCode);
        context.putAll(extra);
        record.setContext(context);
        auditLog.record(record);
    }

    // 结算失败保留任务与预扣标识，供后台按稳定错误码对账。
    public void settlementFailure(GenerationTask task, Throwable error) {
        quotaFailure(
                "GENERATION_TASK_SETTLEMENT_FAILURE",
                "GenerationTask",
                task.id().toString(),
                task.id(),
                task.ownerId(),
                task.modelId(),
                task.quotaReservationId(),
                error);
    }

    // 释放失败保留任务与预扣标识，供后台按稳定错误码对账。
    public void quotaReleaseFailure(GenerationTask task, Throwable error) {
        quotaFailure(
                "GENERATION_TASK_QUOTA_RELEASE_FAILURE",
                "GenerationTask",
                task.id().toString(),
                task.id(),
                task.ownerId(),
                task.modelId(),
                task.quotaReservationId(),
                error);
    }

    // 无任务上下文时以预扣记录作为资源，不为审计反查数据库。
    public void quotaReleaseFailure(UUID reservationId, Throwable error) {
        quotaFailure(
                "GENERATION_TASK_QUOTA_RELEASE_FAILURE",
                "QuotaReservation",
                reservationId.toString(),
                null,
                null,
                null,
                reservationId,
                error);
    }

    // 预扣失败共用一套上下文，任务缺失时以预扣记录定位。
    private void quotaFailure(
            String operation,
            String resourceType,
            String resourceName,
            UUID taskId,
            String ownerId,
            UUID modelId,
            UUID quotaReservationId,
            Throwable error) {
        var record = auditLog.newRecord(resourceName, ownerId, operation);
        record.setResourceType(resourceType);
        record.setResourceName(resourceName);
        record.setResult("FAILURE");
        var context = new LinkedHashMap<String, Object>();
        context.put("taskId", taskId);
        context.put("quotaReservationId", quotaReservationId);
        context.put("modelId", modelId);
        if (error != null) {
            context.put("errorType", error.getClass().getSimpleName());
            if (error instanceof ApiException apiError) {
                context.put("errorCode", apiError.getCode());
            }
        }
        record.setContext(context);
        auditLog.record(record);
    }

    // 记录成功归档结果，不包含提示词和对象地址。
    public void completed(GenerationTask task, int storageFileCount, boolean assetsRegistered) {
        var record = auditLog.newRecord(
                task.id().toString(), task.ownerId(), "GENERATION_TASK_COMPLETED");
        record.setResourceType("GenerationTask");
        record.setResourceName(task.id().toString());
        record.setResult("SUCCESS");
        var context = new LinkedHashMap<String, Object>();
        context.put("taskId", task.id());
        context.put("modelId", task.modelId());
        context.put("storageFileCount", storageFileCount);
        context.put("assetsRegistered", assetsRegistered);
        record.setContext(context);
        auditLog.record(record);
    }
}
