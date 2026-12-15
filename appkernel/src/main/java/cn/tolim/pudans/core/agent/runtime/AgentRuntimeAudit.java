package cn.tolim.pudans.core.agent.runtime;

import cn.tolim.pudans.contract.agent.AgentApproval;
import cn.tolim.pudans.contract.agent.AgentRun;
import cn.tolim.pudans.contract.agent.AgentSession;
import cn.tolim.pudans.contract.agent.dto.AgentSessionBatchDeleteItem;
import cn.tolim.pudans.contract.agent.dto.AgentSessionBatchDeleteResult;
import cn.tolim.pudans.core.audit.AuditLog;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.ServerRequest;
import reactor.core.publisher.Mono;

@Slf4j
@Component
@RequiredArgsConstructor
public class AgentRuntimeAudit {

    private final AuditLog auditLog;

    // 会话创建记录归属和工作区，不记录消息正文。
    public Mono<Void> sessionCreated(ServerRequest request, AgentSession session) {
        return record(
                request,
                "CREATE_AGENT_SESSION",
                "AgentSession",
                session.id().toString(),
                sessionContext(session));
    }

    // 会话元数据更新记录状态与默认模型。
    public Mono<Void> sessionUpdated(ServerRequest request, AgentSession session) {
        return record(
                request,
                "UPDATE_AGENT_SESSION_METADATA",
                "AgentSession",
                session.id().toString(),
                sessionContext(session));
    }

    // 会话归档记录状态变化。
    public Mono<Void> sessionArchived(ServerRequest request, AgentSession session) {
        return record(
                request,
                "ARCHIVE_AGENT_SESSION",
                "AgentSession",
                session.id().toString(),
                sessionContext(session));
    }

    // 会话删除记录软删除状态，不包含标题或消息正文。
    public Mono<Void> sessionDeleted(ServerRequest request, AgentSession session) {
        return record(
                request,
                "DELETE_AGENT_SESSION",
                "AgentSession",
                session.id().toString(),
                sessionContext(session));
    }

    // 批量删除只记录成功、失败数量与失败会话标识。
    public Mono<Void> sessionsBatchDeleted(ServerRequest request, AgentSessionBatchDeleteResult result) {
        var items = result.items() == null ? List.<AgentSessionBatchDeleteItem>of() : result.items();
        var failedIds = items.stream().filter(item -> !item.deleted()).map(AgentSessionBatchDeleteItem::sessionId).toList();
        var context = new LinkedHashMap<String, Object>();
        context.put("requested", items.size());
        context.put("deleted", items.stream().filter(AgentSessionBatchDeleteItem::deleted).count());
        context.put("failed", failedIds.size());
        if (!failedIds.isEmpty()) {
            context.put("failedSessionIds", failedIds);
        }
        return record(request, "BATCH_DELETE_AGENT_SESSIONS", "AgentSession", "batch", context);
    }

    // 分享记录会话、分享标识与有效期，令牌本身不写入审计。
    public Mono<Void> sessionShared(
            ServerRequest request, UUID sessionId, UUID shareId, Instant expiresAt) {
        var context = new LinkedHashMap<String, Object>();
        context.put("sessionId", sessionId);
        context.put("shareId", shareId);
        context.put("expiresAt", expiresAt);
        context.put("mode", "private-token-share");
        return record(request, "SHARE_AGENT_SESSION", "AgentSession", sessionId.toString(), context);
    }

    // 运行启动记录运行与所属会话，不记录提示词内容。
    public Mono<Void> runStarted(ServerRequest request, AgentRun run) {
        return record(request, "START_AGENT_RUN", "AgentRun", run.id().toString(), runContext(run));
    }

    // 运行取消记录状态和取消标记。
    public Mono<Void> runCancelled(ServerRequest request, AgentRun run) {
        return record(request, "CANCEL_AGENT_RUN", "AgentRun", run.id().toString(), runContext(run));
    }

    // 审批决策记录审批标识、运行标识和结果状态。
    public Mono<Void> approvalDecided(ServerRequest request, AgentApproval approval) {
        var context = new LinkedHashMap<String, Object>();
        context.put("approvalId", approval.id());
        context.put("runId", approval.runId());
        context.put("status", approval.status());
        if (approval.decidedBy() != null) {
            context.put("decidedBy", approval.decidedBy());
        }
        return record(
                request,
                "DECIDE_AGENT_APPROVAL",
                "AgentApproval",
                approval.id().toString(),
                context);
    }

    // 会话审计只保留状态与默认模型，不写标题正文。
    private Map<String, Object> sessionContext(AgentSession session) {
        var context = new LinkedHashMap<String, Object>();
        context.put("sessionId", session.id());
        context.put("workspaceId", session.workspaceId());
        context.put("status", session.status());
        context.put("pinned", session.pinnedAt() != null);
        if (session.defaultModelId() != null) {
            context.put("defaultModelId", session.defaultModelId());
        }
        return context;
    }

    // 运行审计保留状态标记，用于排查卡住或取消。
    private Map<String, Object> runContext(AgentRun run) {
        var context = new LinkedHashMap<String, Object>();
        context.put("runId", run.id());
        context.put("sessionId", run.sessionId());
        context.put("status", run.status());
        context.put("cancelRequested", run.cancelRequested());
        context.put("providerRequestSent", run.providerRequestSent());
        if (run.errorCode() != null) {
            context.put("errorCode", run.errorCode());
        }
        return context;
    }

    // 审计写入子记录，资源标识由调用方保证。
    private Mono<Void> record(
            ServerRequest request,
            String operation,
            String resourceType,
            String resourceId,
            Map<String, Object> context) {
        return auditLog
                .recordChild(
                        request.exchange(),
                        null,
                        operation,
                        resourceType,
                        resourceId,
                        "SUCCESS",
                        context,
                        null)
                .onErrorResume(error -> {
                    log.warn("记录 Agent 审计失败：{}", error.getMessage());
                    return Mono.empty();
                });
    }
}
