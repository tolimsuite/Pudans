package cn.tolim.pudans.core.agent.endpoint;

import static org.springdoc.core.fn.builders.apiresponse.Builder.responseBuilder;
import static org.springdoc.core.fn.builders.content.Builder.contentBuilder;
import static org.springdoc.core.fn.builders.parameter.Builder.parameterBuilder;
import static org.springdoc.core.fn.builders.requestbody.Builder.requestBodyBuilder;
import static org.springdoc.core.fn.builders.schema.Builder.schemaBuilder;

import cn.tolim.pudans.contract.agent.AgentSession;
import cn.tolim.pudans.contract.agent.dto.AgentSessionBatchDeleteRequest;
import cn.tolim.pudans.contract.agent.dto.AgentSessionBatchDeleteResult;
import cn.tolim.pudans.contract.agent.dto.AgentMessagePage;
import cn.tolim.pudans.contract.agent.dto.AgentSessionCreateRequest;
import cn.tolim.pudans.contract.agent.dto.AgentSessionContextView;
import cn.tolim.pudans.contract.agent.dto.AgentSessionPage;
import cn.tolim.pudans.contract.agent.dto.AgentSessionShare;
import cn.tolim.pudans.contract.agent.dto.AgentSessionSummary;
import cn.tolim.pudans.contract.agent.dto.AgentSessionUpdateRequest;
import cn.tolim.pudans.core.agent.runtime.AgentRuntimeAudit;
import cn.tolim.pudans.core.agent.runtime.AgentContexts;
import cn.tolim.pudans.core.agent.runtime.AgentSessions;
import cn.tolim.pudans.extension.contract.endpoint.CustomEndpoint;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.utils.ReactiveRequestIdentity;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springdoc.webflux.core.fn.SpringdocRouteBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;

@Component
@RequiredArgsConstructor
public class AgentSessionEndpoint implements CustomEndpoint {

    private static final String TAG = "AgentSessionV1alpha1";

    private final AgentSessions sessions;

    private final AgentContexts contexts;

    private final AgentRuntimeAudit audits;

    private final ReactiveRequestIdentity identity;

    // 注册会话创建、列表、汇总、详情、元数据、归档、分享、删除和消息路由。
    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return SpringdocRouteBuilder.route()
                .POST("/agentsessions/-/create", this::create, builder -> builder.operationId("createAgentSession")
                        .description("Create a conversation session for the current owner and workspace.")
                        .tag(TAG)
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder().implementation(AgentSessionCreateRequest.class))))
                        .response(responseBuilder().implementation(AgentSession.class)))
                .GET("/agentsessions/-/mine", this::mine, builder -> builder.operationId("listAgentSessions")
                        .description("List conversation sessions owned by the current user.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(AgentSessionPage.class)))
                .GET("/agentsessions/-/all", this::all, builder -> builder.operationId("listAllAgentSessions")
                        .description("List conversation sessions across the platform for administration.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(AgentSessionPage.class)))
                .GET("/agentsessions/-/summary", this::summary, builder -> builder.operationId("summarizeAgentSessions")
                        .description("Summarize the current user's conversation sessions.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(AgentSessionSummary.class)))
                .GET("/agentsessions/-/all-summary", this::allSummary, builder -> builder
                        .operationId("summarizeAllAgentSessions")
                        .description("Summarize conversation sessions across the platform for administration.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(AgentSessionSummary.class)))
                .GET("/agentsessions/{name}/view", this::view, builder -> builder.operationId("getAgentSession")
                        .description("Get one conversation session.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(AgentSession.class)))
                .PATCH("/agentsessions/{name}/-/metadata", this::metadata, builder -> builder.operationId("updateAgentSessionMetadata")
                        .description("Update the title, profile, default model or pinned state of a conversation session.")
                        .tag(TAG)
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder().implementation(AgentSessionUpdateRequest.class))))
                        .response(responseBuilder().implementation(AgentSession.class)))
                .POST("/agentsessions/{name}/-/archive", this::archive, builder -> builder.operationId("archiveAgentSession")
                        .description("Archive a conversation session.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(AgentSession.class)))
                .POST("/agentsessions/{name}/-/share", this::share, builder -> builder.operationId("shareAgentSession")
                        .description("Create an expiring private share for an owned conversation session.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .name("ttlHours")
                                .in(ParameterIn.QUERY)
                                .required(false)
                                .description("Share lifetime in hours, between 1 and 720."))
                        .response(responseBuilder().implementation(AgentSessionShare.class)))
                .DELETE("/agentsessions/{name}", this::delete, builder -> builder.operationId("deleteAgentSession")
                        .description("Soft delete a conversation session owned by the current workspace.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("204").description("Conversation session deleted")))
                .POST("/agentsessions/-/batch-delete", this::batchDelete, builder -> builder
                        .operationId("batchDeleteAgentSessions")
                        .description("Soft delete up to one hundred owned conversation sessions and report each result.")
                        .tag(TAG)
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder().implementation(AgentSessionBatchDeleteRequest.class))))
                        .response(responseBuilder().implementation(AgentSessionBatchDeleteResult.class)))
                .GET("/agentsessions/{name}/messages", this::messages, builder -> builder.operationId("listAgentSessionMessages")
                        .description("List messages in reverse chronological order with a time cursor.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(AgentMessagePage.class)))
                .GET("/agentsessions/{name}/-/context", this::context, builder -> builder
                        .operationId("getAgentSessionContext")
                        .description("Read the current token budget and context parts for a conversation session.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(AgentSessionContextView.class)))
                .POST("/agentsessions/{name}/-/compact", this::compact, builder -> builder
                        .operationId("compactAgentSessionContext")
                        .description("Summarize older messages into a reusable context summary.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(AgentSessionContextView.class)))
                .DELETE("/agentsessions/{name}/messages/{messageId}", this::deleteMessage, builder -> builder
                        .operationId("deleteAgentSessionMessage")
                        .description("Delete one message from an owned conversation session.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("204").description("Conversation message deleted")))
                .build();
    }

    // 创建当前身份下的新会话。
    private Mono<ServerResponse> create(ServerRequest request) {
        return request.bodyToMono(AgentSessionCreateRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(body -> identity.resolve(request).flatMap(owner -> sessions.create(owner, body)))
                .flatMap(session -> audits.sessionCreated(request, session).thenReturn(session))
                .flatMap(session -> ServerResponse.status(HttpStatus.CREATED).bodyValue(session));
    }

    // 返回当前身份可见的会话列表。
    private Mono<ServerResponse> mine(ServerRequest request) {
        return identity
                .resolve(request)
                .flatMap(owner -> sessions.list(owner, limit(request)))
                .flatMap(page -> ServerResponse.ok().bodyValue(page));
    }

    // 返回全平台会话列表。
    private Mono<ServerResponse> all(ServerRequest request) {
        return sessions
                .listAll(limit(request))
                .flatMap(page -> ServerResponse.ok().bodyValue(page));
    }

    // 返回当前身份的会话统计。
    private Mono<ServerResponse> summary(ServerRequest request) {
        return identity
                .resolve(request)
                .flatMap(sessions::summary)
                .flatMap(result -> ServerResponse.ok().bodyValue(result));
    }

    // 返回全平台会话统计。
    private Mono<ServerResponse> allSummary(ServerRequest request) {
        return sessions.summaryAll().flatMap(result -> ServerResponse.ok().bodyValue(result));
    }

    // 读取单个会话详情。
    private Mono<ServerResponse> view(ServerRequest request) {
        var sessionId = uuid(request.pathVariable("name"), "agent-session-id-invalid");
        return identity
                .resolve(request)
                .flatMap(owner -> sessions.view(owner, sessionId))
                .flatMap(session -> ServerResponse.ok().bodyValue(session));
    }

    // 更新会话展示元数据。
    private Mono<ServerResponse> metadata(ServerRequest request) {
        var sessionId = uuid(request.pathVariable("name"), "agent-session-id-invalid");
        return request.bodyToMono(AgentSessionUpdateRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(body -> identity
                        .resolve(request)
                        .flatMap(owner -> sessions.updateMetadata(owner, sessionId, body)))
                .flatMap(session -> audits.sessionUpdated(request, session).thenReturn(session))
                .flatMap(session -> ServerResponse.ok().bodyValue(session));
    }

    // 归档会话并保留历史消息。
    private Mono<ServerResponse> archive(ServerRequest request) {
        var sessionId = uuid(request.pathVariable("name"), "agent-session-id-invalid");
        return identity
                .resolve(request)
                .flatMap(owner -> sessions.archive(owner, sessionId))
                .flatMap(session -> audits.sessionArchived(request, session).thenReturn(session))
                .flatMap(session -> ServerResponse.ok().bodyValue(session));
    }

    // 分享复用私有令牌链接，由服务端校验归属并生成访问地址。
    private Mono<ServerResponse> share(ServerRequest request) {
        var sessionId = uuid(request.pathVariable("name"), "agent-session-id-invalid");
        var ttlHours = optionalInt(request, "ttlHours");
        return identity
                .resolve(request)
                .flatMap(owner -> sessions.share(owner, sessionId, ttlHours))
                .flatMap(share -> audits
                        .sessionShared(request, sessionId, share.id(), share.expiresAt())
                        .thenReturn(share))
                .flatMap(share -> ServerResponse.ok().bodyValue(share));
    }

    // 删除使用逻辑状态，保留消息、运行与审计外键。
    private Mono<ServerResponse> delete(ServerRequest request) {
        var sessionId = uuid(request.pathVariable("name"), "agent-session-id-invalid");
        return identity
                .resolve(request)
                .flatMap(owner -> sessions.delete(owner, sessionId))
                .flatMap(session -> audits.sessionDeleted(request, session).thenReturn(session))
                .then(ServerResponse.noContent().build());
    }

    // 批量删除逐项返回结果，便于前端保留失败项的勾选状态。
    private Mono<ServerResponse> batchDelete(ServerRequest request) {
        return request.bodyToMono(AgentSessionBatchDeleteRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(body -> identity
                        .resolve(request)
                        .flatMap(owner -> sessions.batchDelete(owner, body)))
                .flatMap(result -> audits.sessionsBatchDeleted(request, result).thenReturn(result))
                .flatMap(result -> ServerResponse.ok().bodyValue(result));
    }

    // 分页读取会话消息。
    private Mono<ServerResponse> messages(ServerRequest request) {
        var sessionId = uuid(request.pathVariable("name"), "agent-session-id-invalid");
        var before = request.queryParam("before").orElse(null);
        return identity
                .resolve(request)
                .flatMap(owner -> sessions.messages(owner, sessionId, before, limit(request)))
                .flatMap(page -> ServerResponse.ok().bodyValue(page));
    }

    // 上下文视图只暴露用量与分区，不返回消息正文。
    private Mono<ServerResponse> context(ServerRequest request) {
        var sessionId = uuid(request.pathVariable("name"), "agent-session-id-invalid");
        return identity
                .resolve(request)
                .flatMap(owner -> contexts.view(owner, sessionId))
                .flatMap(view -> ServerResponse.ok().bodyValue(view));
    }

    // 压缩由服务层执行，端点返回刷新后的上下文视图。
    private Mono<ServerResponse> compact(ServerRequest request) {
        var sessionId = uuid(request.pathVariable("name"), "agent-session-id-invalid");
        return identity
                .resolve(request)
                .flatMap(owner -> contexts.compact(owner, sessionId))
                .flatMap(view -> ServerResponse.ok().bodyValue(view));
    }

    // 删除归属会话内的单条消息，用于消息操作菜单。
    private Mono<ServerResponse> deleteMessage(ServerRequest request) {
        var sessionId = uuid(request.pathVariable("name"), "agent-session-id-invalid");
        var messageId = uuid(request.pathVariable("messageId"), "agent-message-id-invalid");
        return identity
                .resolve(request)
                .flatMap(owner -> sessions.deleteMessage(owner, sessionId, messageId))
                .then(ServerResponse.noContent().build());
    }

    private static int limit(ServerRequest request) {
        var raw = request.queryParam("limit").orElse(null);
        if (raw == null || raw.isBlank()) {
            return AgentSessions.normalizeLimit(0);
        }
        try {
            return AgentSessions.normalizeLimit(Integer.parseInt(raw));
        } catch (NumberFormatException error) {
            throw new ServerWebInputException("查询参数 'limit' 必须是整数。");
        }
    }

    private static Integer optionalInt(ServerRequest request, String name) {
        var raw = request.queryParam(name).orElse(null);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException error) {
            throw new ServerWebInputException("查询参数 '" + name + "' 必须是整数。");
        }
    }

    private static UUID uuid(String value, String code) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException error) {
            throw new ApiException(HttpStatus.BAD_REQUEST, code, "资源标识不是有效 UUID。");
        }
    }
}
