package cn.tolim.pudans.core.agent.runtime;

import cn.tolim.pudans.contract.agent.AgentMessage;
import cn.tolim.pudans.contract.agent.AgentSession;
import cn.tolim.pudans.contract.agent.dto.AgentMessagePage;
import cn.tolim.pudans.contract.agent.dto.AgentSessionBatchDeleteItem;
import cn.tolim.pudans.contract.agent.dto.AgentSessionBatchDeleteRequest;
import cn.tolim.pudans.contract.agent.dto.AgentSessionBatchDeleteResult;
import cn.tolim.pudans.contract.agent.dto.AgentSessionCreateRequest;
import cn.tolim.pudans.contract.agent.dto.AgentSessionPage;
import cn.tolim.pudans.contract.agent.dto.AgentSessionShare;
import cn.tolim.pudans.contract.agent.dto.AgentSessionSummary;
import cn.tolim.pudans.contract.agent.dto.AgentSessionUpdateRequest;
import cn.tolim.pudans.contract.creation.dto.ShareCreateRequest;
import cn.tolim.pudans.core.creation.content.Shares;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.agent.AgentMessageEntity;
import cn.tolim.pudans.infra.r2dbc.agent.AgentMessageRepository;
import cn.tolim.pudans.infra.r2dbc.agent.AgentRuntimeStore;
import cn.tolim.pudans.infra.r2dbc.agent.AgentSessionEntity;
import cn.tolim.pudans.infra.r2dbc.agent.AgentSessionRepository;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
@RequiredArgsConstructor
public class AgentSessions {

    private static final int DEFAULT_LIMIT = 20;

    private static final int MAX_LIMIT = 100;

    private static final String DEFAULT_TITLE = "新会话";

    private static final String DELETED_STATUS = "deleted";

    private static final int MAX_BATCH_DELETE = 100;

    private final AgentSessionRepository sessions;

    private final AgentMessageRepository messages;

    private final AgentProjects projects;

    private final AgentRuntimeStore records;

    private final Shares shares;

    private Clock clock = Clock.systemUTC();

    // 只允许删除归属会话内的消息，未命中时返回 404。
    public Mono<Void> deleteMessage(RequestIdentity identity, UUID sessionId, UUID messageId) {
        return require(identity, sessionId)
                .flatMap(session -> records.deleteMessage(messageId, sessionId))
                .flatMap(deleted -> deleted
                        ? Mono.empty()
                        : Mono.error(new ApiException(
                                HttpStatus.NOT_FOUND, "agent-message-not-found", "消息不存在。")))
                .then();
    }

    // 列出当前用户在工作区内的会话。
    public Mono<AgentSessionPage> list(RequestIdentity identity, int limit) {
        var pageSize = normalizeLimit(limit);
        return sessions
                .findVisibleByOwnerIdAndWorkspaceId(
                        identity.ownerId(),
                        identity.workspaceId(),
                        PageRequest.of(0, pageSize))
                .collectList()
                .flatMap(items -> withLatestActivityStatus(items, pageSize));
    }

    // 会话列表批量补上最新活动状态，供侧栏展示失败标记。
    private Mono<AgentSessionPage> withLatestActivityStatus(List<AgentSessionEntity> items, int pageSize) {
        return records
                .latestActivityStatuses(items.stream().map(AgentSessionEntity::getId).toList())
                .map(statuses -> new AgentSessionPage(
                        items.stream()
                                .map(item -> item.toContract(statuses.get(item.getId())))
                                .toList(),
                        pageSize));
    }

    // 列出全平台会话供管理端巡检。
    public Mono<AgentSessionPage> listAll(int limit) {
        var pageSize = normalizeLimit(limit);
        return sessions
                .findAllVisible(PageRequest.of(0, pageSize))
                .map(AgentSessionEntity::toContract)
                .collectList()
                .map(items -> new AgentSessionPage(items, pageSize));
    }

    // 汇总当前用户的会话数量、最近消息时间和 Token 用量。
    public Mono<AgentSessionSummary> summary(RequestIdentity identity) {
        return Mono.zip(
                        sessions.countByOwnerIdAndWorkspaceIdAndStatusNot(
                                identity.ownerId(), identity.workspaceId(), DELETED_STATUS),
                        sessions.countByOwnerIdAndWorkspaceIdAndStatus(
                                identity.ownerId(), identity.workspaceId(), "active"),
                        sessions.findFirstByOwnerIdAndWorkspaceIdAndStatusNotOrderByLastMessageAtDesc(
                                identity.ownerId(), identity.workspaceId(), DELETED_STATUS)
                                .switchIfEmpty(Mono.just(new AgentSessionEntity())),
                        records.tokenUsage(identity.ownerId(), identity.workspaceId()))
                .map(tuple -> new AgentSessionSummary(
                        tuple.getT1(),
                        tuple.getT2(),
                        tuple.getT3().getLastMessageAt() == null
                                ? null
                                : tuple.getT3().getLastMessageAt().toInstant(),
                        tuple.getT4().inputTokens(),
                        tuple.getT4().outputTokens(),
                        tuple.getT4().totalTokens()));
    }

    // 汇总全平台会话数量、最近消息时间和 Token 用量。
    public Mono<AgentSessionSummary> summaryAll() {
        return Mono.zip(
                        sessions.countByStatusNot(DELETED_STATUS),
                        sessions.countByStatus("active"),
                        sessions.findFirstByStatusNotOrderByLastMessageAtDesc(DELETED_STATUS)
                                .switchIfEmpty(Mono.just(new AgentSessionEntity())),
                        records.tokenUsageAll())
                .map(tuple -> new AgentSessionSummary(
                        tuple.getT1(),
                        tuple.getT2(),
                        tuple.getT3().getLastMessageAt() == null
                                ? null
                                : tuple.getT3().getLastMessageAt().toInstant(),
                        tuple.getT4().inputTokens(),
                        tuple.getT4().outputTokens(),
                        tuple.getT4().totalTokens()));
    }

    // 按归属读取会话详情。
    public Mono<AgentSession> view(RequestIdentity identity, UUID sessionId) {
        return require(identity, sessionId)
                .flatMap(session -> records
                        .latestActivityStatuses(List.of(session.getId()))
                        .map(statuses -> session.toContract(statuses.get(session.getId()))));
    }

    // 创建归属于当前身份的新会话。
    public Mono<AgentSession> create(RequestIdentity identity, AgentSessionCreateRequest request) {
        var body = request == null ? new AgentSessionCreateRequest(null, null, null, null) : request;
        var title = StringUtils.hasText(body.title()) ? body.title().trim() : DEFAULT_TITLE;
        var profile = StringUtils.hasText(body.profile()) ? body.profile().trim() : null;
        var projectId = body.projectId();
        return requireProject(identity, projectId).then(Mono.defer(() -> {
            var entity = AgentSessionEntity.create(
                    identity.ownerId(),
                    identity.workspaceId(),
                    title,
                    profile,
                    body.defaultModelId(),
                    projectId,
                    now());
            return records.insertSession(entity).map(AgentSessionEntity::toContract);
        }));
    }

    // 更新会话可编辑元数据并保持归属不变。
    public Mono<AgentSession> updateMetadata(
            RequestIdentity identity, UUID sessionId, AgentSessionUpdateRequest request) {
        if (request == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "agent-session-body-required", "会话更新内容不能为空。"));
        }
        return require(identity, sessionId).flatMap(session -> {
            if (request.title() != null) {
                session.setTitle(StringUtils.hasText(request.title()) ? request.title().trim() : DEFAULT_TITLE);
            }
            if (request.profile() != null) {
                session.setProfile(StringUtils.hasText(request.profile()) ? request.profile().trim() : null);
            }
            if (request.defaultModelId() != null) {
                session.setDefaultModelId(request.defaultModelId());
            }
            if (request.pinned() != null) {
                session.setPinnedAt(Boolean.TRUE.equals(request.pinned()) ? now() : null);
            }
            session.setUpdatedAt(now());
            return sessions.save(session);
        }).map(AgentSessionEntity::toContract);
    }

    // 删除只隐藏会话，保留消息、运行和审计记录。
    public Mono<AgentSession> delete(RequestIdentity identity, UUID sessionId) {
        return require(identity, sessionId).flatMap(session -> {
            session.setStatus(DELETED_STATUS);
            session.setPinnedAt(null);
            session.setUpdatedAt(now());
            return sessions.save(session);
        }).map(AgentSessionEntity::toContract);
    }

    // 批量删除逐项返回结果，失败项不阻断其余会话。
    public Mono<AgentSessionBatchDeleteResult> batchDelete(
            RequestIdentity identity, AgentSessionBatchDeleteRequest request) {
        if (request == null || request.sessionIds() == null || request.sessionIds().isEmpty()) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "agent-session-batch-required", "请选择要删除的会话。"));
        }
        var sessionIds = new ArrayList<>(new LinkedHashSet<>(request.sessionIds()));
        if (sessionIds.size() > MAX_BATCH_DELETE) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "agent-session-batch-too-large", "单次最多删除 100 个会话。"));
        }
        return Flux.fromIterable(sessionIds)
                .concatMap(sessionId -> delete(identity, sessionId)
                        .map(session -> new AgentSessionBatchDeleteItem(sessionId, true, null, null))
                        .onErrorResume(ApiException.class, error -> Mono.just(new AgentSessionBatchDeleteItem(
                                sessionId, false, error.getCode(), error.getMessage())))
                        .onErrorResume(error -> Mono.just(new AgentSessionBatchDeleteItem(
                                sessionId, false, "agent-session-delete-failed", "删除会话失败。"))))
                .collectList()
                .map(AgentSessionBatchDeleteResult::new);
    }

    // 分享复用内容分享的令牌、过期与访问统计能力，不再返回仅本人可用的深链。
    public Mono<AgentSessionShare> share(RequestIdentity identity, UUID sessionId, Integer ttlHours) {
        return shares
                .create(identity, new ShareCreateRequest("agent-session", sessionId, ttlHours))
                .map(created -> new AgentSessionShare(created.id(), created.url(), created.expiresAt()));
    }

    // 归档会话但不删除历史消息与运行记录。
    public Mono<AgentSession> archive(RequestIdentity identity, UUID sessionId) {
        return require(identity, sessionId).flatMap(session -> {
            session.setStatus("archived");
            session.setUpdatedAt(now());
            return sessions.save(session);
        }).map(AgentSessionEntity::toContract);
    }

    // 按时间游标倒序读取会话消息。
    public Mono<AgentMessagePage> messages(
            RequestIdentity identity, UUID sessionId, String before, int limit) {
        var pageSize = normalizeLimit(limit);
        var cursor = parseCursor(before);
        return require(identity, sessionId)
                .flatMapMany(session -> cursor == null
                        ? messages.findBySessionIdOrderByCreatedAtDesc(
                                sessionId, PageRequest.of(0, pageSize))
                        : messages.findBySessionIdAndCreatedAtLessThanOrderByCreatedAtDesc(
                                sessionId, cursor, PageRequest.of(0, pageSize)))
                .map(AgentMessageEntity::toContract)
                .collectList()
                .map(items -> new AgentMessagePage(items, nextCursor(items, pageSize)));
    }

    // 运行完成后推进会话的最近消息时间。
    public Mono<Void> touch(RequestIdentity identity, UUID sessionId, Instant occurredAt) {
        return require(identity, sessionId)
                .flatMap(session -> {
                    session.setLastMessageAt(toOffset(occurredAt));
                    session.setUpdatedAt(toOffset(occurredAt));
                    return sessions.save(session);
                })
                .then();
    }

    // 读取并校验会话归属。
    public Mono<AgentSessionEntity> require(RequestIdentity identity, UUID sessionId) {
        return sessions
                .findByIdAndOwnerIdAndWorkspaceIdAndStatusNot(
                        sessionId, identity.ownerId(), identity.workspaceId(), DELETED_STATUS)
                .switchIfEmpty(Mono.error(new ApiException(
                        HttpStatus.NOT_FOUND, "agent-session-not-found", "Agent 会话不存在。")));
    }

    // 项目会话必须引用当前身份可见的项目。
    private Mono<Void> requireProject(RequestIdentity identity, UUID projectId) {
        return projectId == null ? Mono.empty() : projects.require(identity, projectId).then();
    }

    // 限制列表大小并拒绝非正数。
    public static int normalizeLimit(int limit) {
        if (limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }

    // 解析可选的消息时间游标。
    private static OffsetDateTime parseCursor(String before) {
        if (!StringUtils.hasText(before)) {
            return null;
        }
        try {
            return toOffset(Instant.parse(before));
        } catch (DateTimeParseException error) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "agent-message-cursor-invalid", "消息游标不是有效时间。");
        }
    }

    // 仅在整页返回时提供下一页时间游标。
    private static String nextCursor(List<AgentMessage> items, int limit) {
        if (items.size() < limit || items.isEmpty()) {
            return null;
        }
        var last = items.getLast();
        return last.createdAt() == null ? null : last.createdAt().toString();
    }

    private static OffsetDateTime toOffset(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private OffsetDateTime now() {
        return toOffset(clock.instant());
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }
}
