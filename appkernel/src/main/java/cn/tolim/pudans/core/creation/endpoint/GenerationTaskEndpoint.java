package cn.tolim.pudans.core.creation.endpoint;

import static org.springdoc.core.fn.builders.apiresponse.Builder.responseBuilder;
import static org.springdoc.core.fn.builders.content.Builder.contentBuilder;
import static org.springdoc.core.fn.builders.requestbody.Builder.requestBodyBuilder;
import static org.springdoc.core.fn.builders.schema.Builder.schemaBuilder;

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
import cn.tolim.pudans.core.creation.task.AiEventStreams;
import cn.tolim.pudans.core.creation.task.GenerationTaskAudit;
import cn.tolim.pudans.core.creation.task.GenerationTaskEvents;
import cn.tolim.pudans.core.creation.task.GenerationTasks;
import cn.tolim.pudans.core.creation.task.PromptRiskChecker;
import cn.tolim.pudans.core.rbac.BuiltinEntities;
import cn.tolim.pudans.extension.contract.endpoint.CustomEndpoint;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.utils.ReactiveRequestIdentity;
import cn.tolim.pudans.security.authorization.AuthorityUtils;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springdoc.webflux.core.fn.SpringdocRouteBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Component
@RequiredArgsConstructor
public class GenerationTaskEndpoint implements CustomEndpoint {

    private static final String TAG = "GenerationTaskV1alpha1";

    private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";

    private static final String LAST_EVENT_ID_HEADER = "Last-Event-ID";

    private static final int DEFAULT_LIMIT = 20;

    private static final int RESULT_BATCH_LIMIT = 50;

    private final GenerationTasks tasks;

    private final GenerationTaskEvents events;

    private final ReactiveRequestIdentity identity;

    private final GenerationTaskAudit audits;

    private final PromptRiskChecker promptRiskChecker;

    // 注册任务启动、列表、状态、事件、结果、取消和重试路由。
    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return SpringdocRouteBuilder.route()
                .POST("/generationtasks/-/start", this::start, builder -> builder
                        .operationId("startGenerationTask")
                        .description("Validate and enqueue a media generation task for the current identity.")
                        .tag(TAG)
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder().implementation(GenerationTaskStartRequest.class))))
                        .response(responseBuilder().implementation(GenerationTaskSummary.class)))
                .POST("/generationtasks/-/quote", this::quote, builder -> builder
                        .operationId("quoteGenerationTask")
                        .description("Validate a media generation request and quote its cost without creating a task.")
                        .tag(TAG)
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder().implementation(GenerationTaskStartRequest.class))))
                        .response(responseBuilder().implementation(GenerationTaskQuote.class)))
                .POST("/generationtasks/-/prompt-check", this::promptCheck, builder -> builder
                        .operationId("checkGenerationPromptRisk")
                        .description("Check a generation prompt locally for advisory official-API risk hints without creating a task, reserving quota or calling a provider.")
                        .tag(TAG)
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder().implementation(PromptRiskCheckRequest.class))))
                        .response(responseBuilder().implementation(PromptRiskCheckResponse.class)))
                .GET("/generationtasks/-/mine", this::mine, builder -> builder
                        .operationId("listGenerationTasks")
                        .description("List generation tasks owned by the current user and workspace.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(GenerationTaskPage.class)))
                .GET("/generationtasks/-/all", this::all, builder -> builder
                        .operationId("listAllGenerationTasks")
                        .description("List generation tasks across the platform for administration.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(GenerationTaskPage.class)))
                .GET("/generationtasks/-/failed", this::failed, builder -> builder
                        .operationId("listFailedGenerationTasks")
                        .description("List failed or cancelled generation tasks across the platform for troubleshooting.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(GenerationTaskFailurePage.class)))
                .GET("/generationtasks/-/results", this::results, builder -> builder
                        .operationId("listGenerationTaskResults")
                        .description("Get archived results for up to 50 owned generation tasks.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("200").description("Task results")))
                .GET("/generationtasks/{name}/status", this::status, builder -> builder
                        .operationId("getGenerationTaskStatus")
                        .description("Get a generation task and its attempt history.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(GenerationTaskStatusView.class)))
                .GET("/generationtasks/{name}/events", this::taskEvents, builder -> builder
                        .operationId("streamGenerationTaskEvents")
                        .description("Stream task events with Last-Event-ID replay and keepalive pings.")
                        .tag(TAG)
                        .response(responseBuilder()
                                .content(contentBuilder().mediaType(MediaType.TEXT_EVENT_STREAM_VALUE)
                                        .schema(schemaBuilder().implementation(GenerationTaskEvent.class)))))
                .GET("/generationtasks/{name}/result", this::result, builder -> builder
                        .operationId("getGenerationTaskResult")
                        .description("Get archived result files and logical asset registration state.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(GenerationTaskResultView.class)))
                .POST("/generationtasks/{name}/cancel", this::cancel, builder -> builder
                        .operationId("cancelGenerationTask")
                        .description("Cancel a queued or provider-running generation task.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(GenerationTaskSummary.class)))
                .POST("/generationtasks/{name}/force-cancel", this::forceCancel, builder -> builder
                        .operationId("forceCancelGenerationTask")
                        .description("Force cancel any queued or provider-running generation task as an administrator.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(GenerationTaskSummary.class)))
                .PUT("/generationtasks/{name}/note", this::note, builder -> builder
                        .operationId("updateGenerationTaskNote")
                        .description("Add, update or clear a failed task troubleshooting note, optionally sharing it with every task that has the same error code.")
                        .tag(TAG)
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder().implementation(GenerationTaskNoteRequest.class))))
                        .response(responseBuilder().implementation(GenerationTaskFailureSummary.class)))
                .POST("/generationtasks/{name}/-/retry", this::retry, builder -> builder
                        .operationId("retryGenerationTask")
                        .description("Safely retry a failed generation task after provider reconciliation.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(GenerationTaskSummary.class)))
                .build();
    }

    // 启动前拒绝客户端自带预扣标识，幂等键从请求头透传。
    private Mono<ServerResponse> start(ServerRequest request) {
        return request
                .bodyToMono(GenerationTaskStartRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(body -> {
                    if (body.quotaReservationId() != null) {
                        return Mono.error(new ApiException(
                                HttpStatus.BAD_REQUEST,
                                "generation-quota-reservation-forbidden",
                                "生成任务预扣由服务端创建，客户端不能指定预扣标识。"));
                    }
                    return identity
                            .resolve(request)
                            .zipWith(identity.roles())
                            .flatMap(identity -> tasks.start(
                                    identity.getT1(),
                                    identity.getT2(),
                                    body,
                                    request.headers().firstHeader(IDEMPOTENCY_HEADER)));
                })
                .flatMap(result -> {
                    var extra = new LinkedHashMap<String, Object>();
                    extra.put("replayed", !result.created());
                    return audits
                            .record(
                                    request.exchange(),
                                    "START_GENERATION_TASK",
                                    result.task(),
                                    true,
                                    Map.copyOf(extra))
                            .thenReturn(result);
                })
                .flatMap(result -> ServerResponse.status(
                                result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                        .bodyValue(result.task()));
    }

    // 报价只计算不落库，预扣标识同样由服务端生成。
    private Mono<ServerResponse> quote(ServerRequest request) {
        return request
                .bodyToMono(GenerationTaskStartRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(body -> {
                    if (body.quotaReservationId() != null) {
                        return Mono.error(new ApiException(
                                HttpStatus.BAD_REQUEST,
                                "generation-quota-reservation-forbidden",
                                "生成任务预扣由服务端创建，客户端不能指定预扣标识。"));
                    }
                    return identity.resolve(request).flatMap(owner -> tasks.quote(owner, body));
                })
                .flatMap(view -> ServerResponse.ok().bodyValue(view));
    }

    // 预检只运行本地规则，不接触任务状态、额度或供应商。
    private Mono<ServerResponse> promptCheck(ServerRequest request) {
        return request
                .bodyToMono(PromptRiskCheckRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(body -> Mono.fromCallable(() -> promptRiskChecker.check(body))
                        .subscribeOn(Schedulers.parallel()))
                .flatMap(view -> ServerResponse.ok().bodyValue(view));
    }

    private Mono<ServerResponse> mine(ServerRequest request) {
        return Mono.defer(() -> {
            var sessionId = sessionId(request);
            var before = before(request);
            var limit = limit(request);
            return identity
                    .resolve(request)
                    .flatMap(owner -> tasks.mine(owner, sessionId, before, limit))
                    .flatMap(page -> ServerResponse.ok().bodyValue(page));
        });
    }

    private Mono<ServerResponse> all(ServerRequest request) {
        return Mono.defer(() -> tasks
                .listAll(before(request), limit(request))
                .flatMap(page -> ServerResponse.ok().bodyValue(page)));
    }

    private Mono<ServerResponse> failed(ServerRequest request) {
        return Mono.defer(() -> tasks
                .listFailed(before(request), limit(request))
                .flatMap(page -> ServerResponse.ok().bodyValue(page)));
    }

    private Mono<ServerResponse> results(ServerRequest request) {
        return Mono.defer(() -> {
            var taskIds = resultIds(request);
            return identity
                    .resolve(request)
                    .flatMap(owner -> tasks.results(owner, taskIds))
                    .flatMap(items -> ServerResponse.ok().bodyValue(items));
        });
    }

    // 批量结果只接受去重后的显式任务标识，避免大列表无界查询。
    private static List<UUID> resultIds(ServerRequest request) {
        var raw = request.queryParam("ids").orElse(null);
        if (!StringUtils.hasText(raw)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "generation-results-ids-required",
                    "必须指定任务标识。");
        }
        var values = Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (values.isEmpty()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "generation-results-ids-required",
                    "必须指定任务标识。");
        }
        if (values.size() > RESULT_BATCH_LIMIT) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "generation-results-ids-too-many",
                    "一次最多查询 50 个任务。");
        }
        var ids = new ArrayList<UUID>(values.size());
        for (var value : values) {
            try {
                ids.add(UUID.fromString(value));
            } catch (IllegalArgumentException error) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "generation-results-id-invalid",
                        "任务标识不是有效 UUID。");
            }
        }
        return ids;
    }

    private Mono<ServerResponse> status(ServerRequest request) {
        return Mono.defer(() -> {
            var taskId = uuidPath(request);
            return identity
                    .resolve(request)
                    .zipWith(identity.roles())
                    .flatMap(access -> isPlatformAdmin(access.getT2())
                            ? tasks.statusAny(taskId)
                            : tasks.status(access.getT1(), taskId))
                    .flatMap(view -> ServerResponse.ok().bodyValue(view));
        });
    }

    private Mono<ServerResponse> taskEvents(ServerRequest request) {
        return Mono.defer(() -> {
            var taskId = uuidPath(request);
            var lastEventId = request.headers().firstHeader(LAST_EVENT_ID_HEADER);
            if (StringUtils.hasText(lastEventId) && !AiEventStreams.validId(lastEventId)) {
                return Mono.error(new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "generation-event-id-invalid",
                        "Last-Event-ID 不是有效的 Redis Stream 事件标识。"));
            }
            return identity
                    .resolve(request)
                    .flatMap(owner -> tasks.requireOwned(owner, taskId))
                    .flatMap(task -> ServerResponse.ok()
                            .contentType(MediaType.TEXT_EVENT_STREAM)
                            .header("Cache-Control", "no-cache")
                            .header("X-Accel-Buffering", "no")
                            .body(
                                    events.stream(task, lastEventId)
                                            .map(event -> serverSentEvent(event)),
                                    ServerSentEvent.class));
        });
    }

    private Mono<ServerResponse> result(ServerRequest request) {
        return Mono.defer(() -> {
            var taskId = uuidPath(request);
            return identity
                    .resolve(request)
                    .zipWith(identity.roles())
                    .flatMap(access -> isPlatformAdmin(access.getT2())
                            ? tasks.resultAny(taskId)
                            : tasks.result(access.getT1(), taskId))
                    .flatMap(view -> ServerResponse.ok().bodyValue(view));
        });
    }

    // 平台管理员可跨工作区查看任务详情。
    private static boolean isPlatformAdmin(Collection<String> roles) {
        return AuthorityUtils.containsSuperRole(roles)
                || roles.contains(BuiltinEntities.SYSTEM_ADMIN_ROLE);
    }

    private Mono<ServerResponse> cancel(ServerRequest request) {
        return Mono.defer(() -> {
            var taskId = uuidPath(request);
            return identity
                    .resolve(request)
                    .flatMap(owner -> tasks.cancel(owner, taskId))
                    .flatMap(task -> audits
                            .record(
                                    request.exchange(),
                                    "CANCEL_GENERATION_TASK",
                                    task,
                                    true,
                                    Map.of())
                            .thenReturn(task))
                    .flatMap(task -> ServerResponse.ok().bodyValue(task));
        });
    }

    private Mono<ServerResponse> forceCancel(ServerRequest request) {
        return Mono.defer(() -> {
            var taskId = uuidPath(request);
            return tasks
                    .forceCancel(taskId)
                    .flatMap(task -> audits
                            .record(
                                    request.exchange(),
                                    "FORCE_CANCEL_GENERATION_TASK",
                                    task,
                                    true,
                                    Map.of())
                            .thenReturn(task))
                    .flatMap(task -> ServerResponse.ok().bodyValue(task));
        });
    }

    private Mono<ServerResponse> note(ServerRequest request) {
        return Mono.defer(() -> {
            var taskId = uuidPath(request);
            return request
                    .bodyToMono(GenerationTaskNoteRequest.class)
                    .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                    .flatMap(body -> identity
                            .resolve(request)
                            .flatMap(actor -> tasks.updateNote(
                                    taskId, body.note(), actor.ownerId(), body.applyToSameError()))
                            .flatMap(task -> {
                                var auditContext = new LinkedHashMap<String, Object>();
                                auditContext.put("applyToSameError", body.applyToSameError());
                                auditContext.put(
                                        "errorCode",
                                        task.task().errorCode() == null ? "" : task.task().errorCode());
                                auditContext.put("notePresent", task.adminNote() != null);
                                auditContext.put(
                                        "adminNoteSource",
                                        task.adminNoteSource() == null ? "none" : task.adminNoteSource());
                                return audits
                                        .record(
                                                request.exchange(),
                                                "UPDATE_GENERATION_TASK_NOTE",
                                                task.task(),
                                                true,
                                                auditContext)
                                        .thenReturn(task);
                            }))
                    .flatMap(task -> ServerResponse.ok().bodyValue(task));
        });
    }

    // 重试前校验角色，避免普通用户重跑他人任务。
    private Mono<ServerResponse> retry(ServerRequest request) {
        return Mono.defer(() -> {
            var taskId = uuidPath(request);
            return identity
                    .resolve(request)
                    .zipWith(identity.roles())
                    .flatMap(identity -> tasks.retry(
                            identity.getT1(), identity.getT2(), taskId))
                    .flatMap(task -> audits
                            .record(
                                    request.exchange(),
                                    "RETRY_GENERATION_TASK",
                                    task,
                                    true,
                                    Map.of("providerRequestSent", task.providerRequestSent()))
                            .thenReturn(task))
                    .flatMap(task -> ServerResponse.ok().bodyValue(task));
        });
    }

    private static ServerSentEvent<GenerationTaskEvent> serverSentEvent(
            GenerationTaskEvent event) {
        var builder = ServerSentEvent.<GenerationTaskEvent>builder()
                .event(event.type())
                .data(event);
        if (AiEventStreams.validId(event.eventId())) {
            builder.id(event.eventId());
        }
        return builder.build();
    }

    private static UUID uuidPath(ServerRequest request) {
        try {
            return UUID.fromString(request.pathVariable("name"));
        } catch (IllegalArgumentException error) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND,
                    "generation-task-not-found",
                    "生成任务不存在。");
        }
    }

    private static Instant before(ServerRequest request) {
        var raw = request.queryParam("before").orElse(null);
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            return Instant.parse(raw.trim());
        } catch (DateTimeParseException error) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "generation-cursor-invalid",
                    "分页游标不是有效时间。");
        }
    }

    private static UUID sessionId(ServerRequest request) {
        var raw = request.queryParam("sessionId").orElse(null);
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException error) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "generation-session-id-invalid",
                    "会话标识不是有效 UUID。");
        }
    }

    private static int limit(ServerRequest request) {
        var raw = request.queryParam("limit").orElse(null);
        if (!StringUtils.hasText(raw)) {
            return DEFAULT_LIMIT;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException error) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "generation-limit-invalid",
                    "分页数量不是有效整数。");
        }
    }
}
