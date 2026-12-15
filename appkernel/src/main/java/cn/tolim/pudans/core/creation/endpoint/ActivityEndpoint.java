package cn.tolim.pudans.core.creation.endpoint;

import static org.springdoc.core.fn.builders.apiresponse.Builder.responseBuilder;
import static org.springdoc.core.fn.builders.content.Builder.contentBuilder;
import static org.springdoc.core.fn.builders.parameter.Builder.parameterBuilder;
import static org.springdoc.core.fn.builders.requestbody.Builder.requestBodyBuilder;
import static org.springdoc.core.fn.builders.schema.Builder.schemaBuilder;

import cn.tolim.pudans.contract.creation.Activity;
import cn.tolim.pudans.contract.creation.ActivitySubmission;
import cn.tolim.pudans.contract.creation.CreationValues;
import cn.tolim.pudans.contract.creation.dto.ActivityFeed;
import cn.tolim.pudans.contract.creation.dto.ActivitySubmissionPage;
import cn.tolim.pudans.contract.creation.dto.ActivitySubmissionReviewRequest;
import cn.tolim.pudans.contract.creation.dto.ActivitySubmissionRequest;
import cn.tolim.pudans.contract.creation.dto.ActivityUpsertRequest;
import cn.tolim.pudans.contract.creation.dto.WorkPage;
import cn.tolim.pudans.core.creation.content.Activities;
import cn.tolim.pudans.core.creation.content.Creators;
import cn.tolim.pudans.core.rbac.permission.UiPermissions;
import cn.tolim.pudans.extension.contract.endpoint.CustomEndpoint;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.utils.ReactiveRequestIdentity;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springdoc.webflux.core.fn.SpringdocRouteBuilder;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;

@Component
@RequiredArgsConstructor
public class ActivityEndpoint implements CustomEndpoint {

    private static final String TAG = "ActivityV1alpha1";

    private static final String MANAGE_ACTIVITIES = "creation-content:manage-activities";

    private static final String REVIEW_SUBMISSIONS = "creation-content:review-submissions";

    private final Activities activities;

    private final Creators creators;

    private final ReactiveRequestIdentity identity;

    private final CreationAudit audits;

    private final UiPermissions uiPermissions;

    // 路由声明集中在此，路径顺序与文档描述保持一致。
    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return SpringdocRouteBuilder.route()
                .GET("/activities/-/feed", this::activityFeed, builder -> builder.operationId("getActivityFeed")
                        .description("List published public activities with cursor pagination.")
                        .tag(TAG)
                        .parameter(queryParameter("q", "Search title, description or prizes."))
                        .parameter(queryParameter("category", "Content category key."))
                        .parameter(queryParameter("cursor", "Opaque cursor from nextCursor."))
                        .parameter(limitParameter())
                        .response(responseBuilder()
                                .responseCode("200")
                                .implementation(ActivityFeed.class)))
                .GET("/activities/-/all", this::allActivityFeed, builder -> builder.operationId("listAllActivities")
                        .description("List all activities with cursor pagination for administration.")
                        .tag(TAG)
                        .parameter(queryParameter("q", "Search title, description or prizes."))
                        .parameter(queryParameter("category", "Content category key."))
                        .parameter(queryParameter("status", "Activity status filter."))
                        .parameter(queryParameter("cursor", "Opaque cursor from nextCursor."))
                        .parameter(limitParameter())
                        .response(responseBuilder()
                                .responseCode("200")
                                .implementation(ActivityFeed.class)))
                .GET("/activities/{name}/view", this::viewActivity, builder -> builder.operationId("viewActivity")
                        .description("View a public published activity or an owned activity.")
                        .tag(TAG)
                        .parameter(pathParameter("name", "Activity identifier."))
                        .response(responseBuilder().implementation(Activity.class)))
                .GET("/activities/{name}/works", this::activityWorks, builder -> builder
                        .operationId("listActivityWorks")
                        .description("List publicly published works approved for a visible activity.")
                        .tag(TAG)
                        .parameter(pathParameter("name", "Activity identifier."))
                        .parameter(queryParameter("cursor", "Opaque cursor from nextCursor."))
                        .parameter(limitParameter())
                        .response(responseBuilder().implementation(WorkPage.class)))
                .POST("/activities/-/create", this::createActivity, builder -> builder
                        .operationId("createActivity")
                        .description("Create a private draft activity for platform operations.")
                        .tag(TAG)
                        .requestBody(activityUpsertRequest())
                        .response(responseBuilder().responseCode("201").implementation(Activity.class)))
                .PUT("/activities/{name}", this::updateActivity, builder -> builder
                        .operationId("updateActivity")
                        .description("Update an activity that is not approved, published or archived.")
                        .tag(TAG)
                        .parameter(pathParameter("name", "Activity identifier."))
                        .requestBody(activityUpsertRequest())
                        .response(responseBuilder().implementation(Activity.class)))
                .POST("/activities/{name}/approve", this::approveActivity, builder -> builder
                        .operationId("approveActivity")
                        .description("Approve an activity for publication.")
                        .tag(TAG)
                        .parameter(pathParameter("name", "Activity identifier."))
                        .response(responseBuilder().implementation(Activity.class)))
                .POST("/activities/{name}/reject", this::rejectActivity, builder -> builder
                        .operationId("rejectActivity")
                        .description("Reject an activity during content review.")
                        .tag(TAG)
                        .parameter(pathParameter("name", "Activity identifier."))
                        .response(responseBuilder().implementation(Activity.class)))
                .POST("/activities/{name}/publish", this::publishActivity, builder -> builder
                        .operationId("publishActivity")
                        .description("Publish an approved activity.")
                        .tag(TAG)
                        .parameter(pathParameter("name", "Activity identifier."))
                        .response(responseBuilder().implementation(Activity.class)))
                .POST("/activities/{name}/unpublish", this::unpublishActivity, builder -> builder
                        .operationId("unpublishActivity")
                        .description("Unpublish a published activity.")
                        .tag(TAG)
                        .parameter(pathParameter("name", "Activity identifier."))
                        .response(responseBuilder().implementation(Activity.class)))
                .POST("/activities/{name}/archive", this::archiveActivity, builder -> builder
                        .operationId("archiveActivity")
                        .description("Archive an activity that is not published.")
                        .tag(TAG)
                        .parameter(pathParameter("name", "Activity identifier."))
                        .response(responseBuilder().implementation(Activity.class)))
                .POST(
                        "/activities/{name}/submissions",
                        this::submitActivity,
                        builder -> builder.operationId("submitActivity")
                                .description("Submit an owned work to a visible activity.")
                                .tag(TAG)
                                .parameter(pathParameter("name", "Activity identifier."))
                                .requestBody(requestBodyBuilder()
                                        .required(true)
                                        .content(contentBuilder()
                                                .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                                .schema(schemaBuilder().implementation(ActivitySubmissionRequest.class))))
                                .response(responseBuilder().implementation(ActivitySubmission.class)))
                .GET(
                        "/activities/{name}/submissions/-/mine",
                        this::mySubmissions,
                        builder -> builder.operationId("getMyActivitySubmissions")
                                .description("List the current identity activity submissions.")
                                .tag(TAG)
                                .parameter(pathParameter("name", "Activity identifier."))
                                .response(responseBuilder().implementation(ActivitySubmissionPage.class)))
                .GET(
                        "/activities/{name}/submission-queue",
                        this::submissionQueue,
                        builder -> builder.operationId("listActivitySubmissionQueue")
                                .description("List all submissions for an activity for administration.")
                                .tag(TAG)
                                .parameter(pathParameter("name", "Activity identifier."))
                                .parameter(queryParameter("q", "Search work title, description or owner."))
                                .parameter(queryParameter("status", "Submission status filter."))
                                .parameter(queryParameter("cursor", "Opaque cursor from nextCursor."))
                                .parameter(limitParameter())
                                .response(responseBuilder().implementation(ActivitySubmissionPage.class)))
                .POST(
                        "/activities/{name}/submission-queue/{submissionId}/approve",
                        request -> reviewSubmission(request, CreationValues.SUBMISSION_STATUS_APPROVED),
                        builder -> builder.operationId("approveActivitySubmission")
                                .description("Approve a submitted activity work.")
                                .tag(TAG)
                                .parameter(pathParameter("name", "Activity identifier."))
                                .parameter(pathParameter("submissionId", "Submission identifier."))
                                .requestBody(activitySubmissionReviewRequest())
                                .response(responseBuilder().implementation(ActivitySubmission.class)))
                .POST(
                        "/activities/{name}/submission-queue/{submissionId}/reject",
                        request -> reviewSubmission(request, CreationValues.SUBMISSION_STATUS_REJECTED),
                        builder -> builder.operationId("rejectActivitySubmission")
                                .description("Reject a submitted activity work.")
                                .tag(TAG)
                                .parameter(pathParameter("name", "Activity identifier."))
                                .parameter(pathParameter("submissionId", "Submission identifier."))
                                .requestBody(activitySubmissionReviewRequest())
                                .response(responseBuilder().implementation(ActivitySubmission.class)))
                .POST("/creators/{name}/-/follow", this::followCreator, builder -> builder.operationId("followCreator")
                        .description("Follow a creator idempotently and return the real follower count.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("200").description("Creator follow state")))
                .build();
    }

    // 公开流只返回已发布公开活动，支持关键词与分类筛选。
    private Mono<ServerResponse> activityFeed(ServerRequest request) {
        return identity
                .resolve(request)
                .flatMap(owner -> activities.feed(
                        owner,
                        query(request, "q"),
                        query(request, "category"),
                        query(request, "cursor"),
                        integerQuery(request, "limit")))
                .flatMap(feed -> ServerResponse.ok().bodyValue(feed));
    }

    // 管理端列表包含全部状态，状态值由服务层归一。
    private Mono<ServerResponse> allActivityFeed(ServerRequest request) {
        return activities
                .allFeed(
                        query(request, "q"),
                        query(request, "category"),
                        query(request, "status"),
                        query(request, "cursor"),
                        integerQuery(request, "limit"))
                .flatMap(feed -> ServerResponse.ok().bodyValue(feed));
    }

    private Mono<ServerResponse> viewActivity(ServerRequest request) {
        var activityId = uuidPath(request, "activity-not-found");
        return identity
                .resolve(request)
                .flatMap(owner -> activities.view(owner, activityId))
                .flatMap(activity -> ServerResponse.ok().bodyValue(activity));
    }

    // 活动作品只返回审核通过并公开上架的作品。
    private Mono<ServerResponse> activityWorks(ServerRequest request) {
        var activityId = uuidPath(request, "activity-not-found");
        return identity
                .resolve(request)
                .flatMap(owner -> activities.works(
                        owner,
                        activityId,
                        query(request, "cursor"),
                        integerQuery(request, "limit")))
                .flatMap(page -> ServerResponse.ok().bodyValue(page));
    }

    // 新建活动先记审计再返回 201，草稿默认不公开。
    private Mono<ServerResponse> createActivity(ServerRequest request) {
        return identity.resolve(request).flatMap(owner -> isPlatformAdmin(owner.ownerId())
                .flatMap(platformAdmin -> request
                        .bodyToMono(ActivityUpsertRequest.class)
                        .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                        .flatMap(body -> activities.create(owner, body, platformAdmin)
                                .flatMap(activity -> audits
                                        .record(
                                                request,
                                                "CREATE_ACTIVITY",
                                                "Activity",
                                                activity.id().toString(),
                                                activitySnapshot(activity))
                                        .thenReturn(activity)))))
                .flatMap(activity -> ServerResponse.status(HttpStatus.CREATED).bodyValue(activity));
    }

    // 更新前先解析路径 ID，审计快照记录变更后的状态。
    private Mono<ServerResponse> updateActivity(ServerRequest request) {
        var activityId = uuidPath(request, "activity-not-found");
        return identity
                .resolve(request)
                .flatMap(owner -> isPlatformAdmin(owner.ownerId())
                        .flatMap(platformAdmin -> request
                                .bodyToMono(ActivityUpsertRequest.class)
                                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                                .flatMap(body -> activities.update(owner, activityId, body, platformAdmin)
                                        .flatMap(activity -> audits
                                                .record(
                                                        request,
                                                        "UPDATE_ACTIVITY",
                                                        "Activity",
                                                        activity.id().toString(),
                                                        activitySnapshot(activity))
                                                .thenReturn(activity)))))
                .flatMap(activity -> ServerResponse.ok().bodyValue(activity));
    }

    // 审核动作统一走审计包装，避免遗漏操作记录。
    private Mono<ServerResponse> approveActivity(ServerRequest request) {
        return auditedReview(
                request,
                activities.approve(uuidPath(request, "activity-not-found")),
                "APPROVE_ACTIVITY");
    }

    // 拒绝活动保持私有状态，审计记录拒绝结果。
    private Mono<ServerResponse> rejectActivity(ServerRequest request) {
        return auditedReview(
                request,
                activities.reject(uuidPath(request, "activity-not-found")),
                "REJECT_ACTIVITY");
    }

    // 上架要求活动已审核通过，失败由服务层抛出冲突。
    private Mono<ServerResponse> publishActivity(ServerRequest request) {
        return auditedReview(
                request,
                activities.publish(uuidPath(request, "activity-not-found")),
                "PUBLISH_ACTIVITY");
    }

    // 下架保留审核状态，等待再次上架。
    private Mono<ServerResponse> unpublishActivity(ServerRequest request) {
        return auditedReview(
                request,
                activities.unpublish(uuidPath(request, "activity-not-found")),
                "UNPUBLISH_ACTIVITY");
    }

    // 归档前必须先下架，服务层负责状态校验。
    private Mono<ServerResponse> archiveActivity(ServerRequest request) {
        return auditedReview(
                request,
                activities.archive(uuidPath(request, "activity-not-found")),
                "ARCHIVE_ACTIVITY");
    }

    private Mono<ServerResponse> submitActivity(ServerRequest request) {
        var activityId = uuidPath(request, "activity-not-found");
        return identity.resolve(request).flatMap(owner -> request
                .bodyToMono(ActivitySubmissionRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(body -> activities.submit(owner, activityId, body)))
                .flatMap(submission -> audits
                        .record(
                                request,
                                "SUBMIT_ACTIVITY",
                                "ActivitySubmission",
                                submission.id().toString(),
                                Map.of(
                                        "activityId", submission.activityId().toString(),
                                        "workId", submission.workId().toString()))
                        .thenReturn(submission))
                .flatMap(submission -> ServerResponse.ok().bodyValue(submission));
    }

    private Mono<ServerResponse> mySubmissions(ServerRequest request) {
        var activityId = uuidPath(request, "activity-not-found");
        return identity
                .resolve(request)
                .flatMap(owner -> activities.mine(owner, activityId))
                .flatMap(page -> ServerResponse.ok().bodyValue(page));
    }

    // 管理端队列按状态过滤，游标基于提交时间。
    private Mono<ServerResponse> submissionQueue(ServerRequest request) {
        var activityId = uuidPath(request, "activity-not-found");
        return identity
                .resolve(request)
                .flatMap(owner -> requirePermission(owner.ownerId(), REVIEW_SUBMISSIONS)
                        .then(Mono.defer(() -> activities.submissions(
                                activityId,
                                query(request, "q"),
                                query(request, "status"),
                                query(request, "cursor"),
                                integerQuery(request, "limit")))))
                .flatMap(page -> ServerResponse.ok().bodyValue(page));
    }

    // 通过与拒绝共用入口，仅审核结果不同。
    private Mono<ServerResponse> reviewSubmission(ServerRequest request, String status) {
        var activityId = uuidPath(request, "activity-not-found");
        var submissionId = uuidPath(
                request, "submissionId", "activity-submission-not-found", "提交记录不存在。");
        return identity
                .resolve(request)
                .flatMap(owner -> requirePermission(owner.ownerId(), REVIEW_SUBMISSIONS)
                        .then(Mono.defer(() -> request
                                .bodyToMono(ActivitySubmissionReviewRequest.class)
                                .defaultIfEmpty(new ActivitySubmissionReviewRequest(null))
                                .flatMap(body -> activities.reviewSubmission(
                                        activityId, submissionId, status, body)))))
                .flatMap(submission -> audits
                        .record(
                                request,
                                CreationValues.SUBMISSION_STATUS_APPROVED.equals(status)
                                        ? "APPROVE_ACTIVITY_SUBMISSION"
                                        : "REJECT_ACTIVITY_SUBMISSION",
                                "ActivitySubmission",
                                submission.id().toString(),
                                Map.of(
                                        "activityId", submission.activityId().toString(),
                                        "workId", submission.workId().toString()))
                        .thenReturn(submission))
                .flatMap(submission -> ServerResponse.ok().bodyValue(submission));
    }

    private Mono<ServerResponse> followCreator(ServerRequest request) {
        var creatorId = request.pathVariable("name");
        return identity
                .resolve(request)
                .flatMap(owner -> creators.follow(owner, creatorId))
                .flatMap(result -> audits
                        .record(
                                request,
                                "FOLLOW_CREATOR",
                                "CreatorFollow",
                                creatorId,
                                Map.of("followerCount", result.followerCount()))
                        .thenReturn(result))
                .flatMap(result -> ServerResponse.ok().bodyValue(result));
    }

    // 状态流转成功后统一记审计，保证操作可追溯。
    private Mono<ServerResponse> auditedReview(
            ServerRequest request, Mono<Activity> result, String operation) {
        return result
                .flatMap(activity -> audits
                        .record(
                                request,
                                operation,
                                "Activity",
                                request.pathVariable("name"),
                                activitySnapshot(activity))
                        .thenReturn(activity))
                .flatMap(activity -> ServerResponse.ok().bodyValue(activity));
    }

    // 审计快照只保留状态相关字段，避免写入冗余内容。
    private static Map<String, Object> activitySnapshot(Activity activity) {
        var snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("status", activity.status());
        snapshot.put("official", activity.official());
        if (activity.categoryKey() != null) {
            snapshot.put("categoryKey", activity.categoryKey());
        }
        if (activity.startsAt() != null) {
            snapshot.put("startsAt", activity.startsAt());
        }
        if (activity.endsAt() != null) {
            snapshot.put("endsAt", activity.endsAt());
        }
        return Map.copyOf(snapshot);
    }

    // 路径参数不是合法 UUID 时按资源不存在处理。
    private static UUID uuidPath(ServerRequest request, String errorCode) {
        return uuidPath(request, "name", errorCode, "资源不存在。");
    }

    // 指定变量名解析 UUID，错误文案由调用方决定。
    private static UUID uuidPath(
            ServerRequest request, String variableName, String errorCode, String message) {
        try {
            return UUID.fromString(request.pathVariable(variableName));
        } catch (IllegalArgumentException error) {
            throw new ApiException(HttpStatus.NOT_FOUND, errorCode, message);
        }
    }

    private Mono<Void> requirePermission(String ownerId, String permission) {
        return uiPermissions
                .uiPermissionsOf(ownerId)
                .map(granted -> granted.contains(UiPermissions.ALL_UI_PERMISSIONS)
                        || granted.contains(permission))
                .flatMap(granted -> granted
                        ? Mono.empty()
                        : Mono.error(new ApiException(
                                HttpStatus.FORBIDDEN,
                                "activity-permission-required",
                                "当前身份缺少活动管理权限。")));
    }

    private Mono<Boolean> isPlatformAdmin(String ownerId) {
        return uiPermissions
                .uiPermissionsOf(ownerId)
                .map(granted -> granted.contains(UiPermissions.ALL_UI_PERMISSIONS)
                        || granted.contains(MANAGE_ACTIVITIES));
    }

    private static org.springdoc.core.fn.builders.parameter.Builder queryParameter(
            String name, String description) {
        return parameterBuilder()
                .in(ParameterIn.QUERY)
                .name(name)
                .required(false)
                .description(description)
                .implementation(String.class);
    }

    private static org.springdoc.core.fn.builders.parameter.Builder limitParameter() {
        return parameterBuilder()
                .in(ParameterIn.QUERY)
                .name("limit")
                .required(false)
                .description("Maximum number of items (1-100, default 20).")
                .implementation(Integer.class);
    }

    private static org.springdoc.core.fn.builders.parameter.Builder pathParameter(
            String name, String description) {
        return parameterBuilder()
                .in(ParameterIn.PATH)
                .name(name)
                .required(true)
                .description(description)
                .implementation(String.class);
    }

    private static org.springdoc.core.fn.builders.requestbody.Builder activityUpsertRequest() {
        return requestBodyBuilder()
                .required(true)
                .content(contentBuilder()
                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                        .schema(schemaBuilder().implementation(ActivityUpsertRequest.class)));
    }

    private static org.springdoc.core.fn.builders.requestbody.Builder activitySubmissionReviewRequest() {
        return requestBodyBuilder()
                .required(false)
                .content(contentBuilder()
                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                        .schema(schemaBuilder().implementation(ActivitySubmissionReviewRequest.class)));
    }

    private static String query(ServerRequest request, String name) {
        var value = request.queryParam(name).orElse(null);
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private static Integer integerQuery(ServerRequest request, String name) {
        var raw = request.queryParam(name).orElse(null);
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            return Integer.valueOf(raw.trim());
        } catch (NumberFormatException error) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "activity-limit-invalid", "分页数量不是有效整数。");
        }
    }
}
