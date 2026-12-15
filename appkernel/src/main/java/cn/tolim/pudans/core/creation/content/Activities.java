package cn.tolim.pudans.core.creation.content;

import cn.tolim.pudans.contract.creation.Activity;
import cn.tolim.pudans.contract.creation.ActivitySubmission;
import cn.tolim.pudans.contract.creation.CreationValues;
import cn.tolim.pudans.contract.creation.Work;
import cn.tolim.pudans.contract.creation.dto.ActivityFeed;
import cn.tolim.pudans.contract.creation.dto.ActivitySubmissionPage;
import cn.tolim.pudans.contract.creation.dto.ActivitySubmissionReviewRequest;
import cn.tolim.pudans.contract.creation.dto.ActivitySubmissionRequest;
import cn.tolim.pudans.contract.creation.dto.ActivityUpsertRequest;
import cn.tolim.pudans.contract.creation.dto.WorkPage;
import cn.tolim.pudans.core.creation.archive.Assets;
import cn.tolim.pudans.core.storage.StorageTransfer;
import cn.tolim.pudans.core.user.Accounts;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.creation.ActivityRepository;
import cn.tolim.pudans.infra.r2dbc.creation.ActivitySubmissionRepository;
import cn.tolim.pudans.infra.r2dbc.creation.AssetRepository;
import cn.tolim.pudans.infra.r2dbc.creation.CreationCursor;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
@RequiredArgsConstructor
public class Activities {

    private static final String EMPTY_STATE = "暂无公开活动。";

    private static final String ALL_EMPTY_STATE = "暂无活动。";

    private static final String SUBMISSION_EMPTY_STATE = "暂无提交记录。";

    private static final String SUBMISSION_WORK_UNAVAILABLE = "activity-submission-work-unavailable";

    private static final String SUBMISSION_WORK_UNAVAILABLE_MESSAGE =
            "投稿作品已失效或已下架，无法审核。";
    // 活动状态与内容状态共用一套值，筛选时只接受已登记的状态。
    private static final Set<String> ACTIVITY_STATUSES = Set.of(
            CreationValues.CONTENT_STATUS_DRAFT,
            CreationValues.CONTENT_STATUS_APPROVED,
            CreationValues.CONTENT_STATUS_REJECTED,
            CreationValues.CONTENT_STATUS_PUBLISHED,
            CreationValues.CONTENT_STATUS_ARCHIVED);

    private static final int TITLE_MAX_LENGTH = 512;

    private static final int REVIEW_NOTE_MAX_LENGTH = 2000;

    private final ActivityRepository activities;

    private final ActivitySubmissionRepository submissions;

    private final Works works;

    private final ContentCategories categories;

    private final Assets assets;

    private final Templates templates;

    private final AssetRepository assetRepository;

    private final StorageTransfer storageTransfer;

    private final Accounts accounts;

    private Clock clock = Clock.systemUTC();

    // 公开活动流只返回已上架官方活动，草稿和私有活动不进入前台。
    public Mono<ActivityFeed> feed(
            RequestIdentity identity,
            String q,
            String category,
            String cursor,
            Integer requestedLimit) {
        var limit = CreationCursor.limit(requestedLimit);
        var position = CreationCursor.decode(cursor, "activity-cursor-invalid");
        return activities
                .feed(q, category, position, limit + 1)
                .flatMap(fetched -> {
                    var hasMore = fetched.size() > limit;
                    var items = hasMore ? fetched.subList(0, limit) : fetched;
                    var nextCursor = hasMore && !items.isEmpty()
                            ? CreationCursor.encode(sortAt(items.getLast()), items.getLast().id())
                            : null;
                    return enrichCovers(items)
                            .map(enriched -> new ActivityFeed(
                                    List.copyOf(enriched),
                                    nextCursor,
                                    limit,
                                    enriched.isEmpty() ? EMPTY_STATE : null,
                                    now()));
                });
    }

    // 管理端活动列表可按状态筛选，游标基于更新时间避免翻页重复。
    public Mono<ActivityFeed> allFeed(
            String q, String category, String status, String cursor, Integer requestedLimit) {
        var limit = CreationCursor.limit(requestedLimit);
        var normalizedStatus = normalizeActivityStatus(status);
        var position = CreationCursor.decode(cursor, "activity-cursor-invalid");
        return activities
                .allFeed(q, category, normalizedStatus, position, limit + 1)
                .map(fetched -> {
                    var hasMore = fetched.size() > limit;
                    var items = hasMore ? fetched.subList(0, limit) : fetched;
                    var nextCursor = hasMore && !items.isEmpty()
                            ? CreationCursor.encode(items.getLast().updatedAt(), items.getLast().id())
                            : null;
                    return new ActivityFeed(
                            List.copyOf(items),
                            nextCursor,
                            limit,
                            items.isEmpty() ? ALL_EMPTY_STATE : null,
                            now());
                });
    }

    public Mono<Activity> view(RequestIdentity identity, UUID activityId) {
        return requireVisible(identity, activityId)
                .flatMap(activity -> isPublicOfficial(activity)
                        ? withCoverUrl(activity)
                        : Mono.just(activity));
    }

    // 活动作品页只列出该活动下已公开上架的作品。
    public Mono<WorkPage> works(
            RequestIdentity identity,
            UUID activityId,
            String cursor,
            Integer requestedLimit) {
        return requireVisible(identity, activityId)
                .flatMap(activity -> works.publicActivityWorks(activity.id(), cursor, requestedLimit));
    }

    // 管理端创建的活动先保持私有草稿，审核后再公开。
    public Mono<Activity> create(RequestIdentity identity, ActivityUpsertRequest request) {
        return create(identity, request, false);
    }

    // 平台运营可从平台资产库选择活动封面，资产归属仍按活动创建者校验。
    public Mono<Activity> create(
            RequestIdentity identity, ActivityUpsertRequest request, boolean platformAdmin) {
        return validateContent(identity, request, platformAdmin, identity.ownerId())
                .flatMap(content -> {
                    var now = now();
                    var official = content.official() == null || content.official();
                    return activities.insert(new Activity(
                            UUID.randomUUID(),
                            identity.ownerId(),
                            identity.workspaceId(),
                            content.title(),
                            content.description(),
                            content.categoryKey(),
                            content.rules(),
                            content.coverAssetId(),
                            content.templateId(),
                            CreationValues.CONTENT_STATUS_DRAFT,
                            CreationValues.VISIBILITY_PRIVATE,
                            official,
                            content.startsAt(),
                            content.endsAt(),
                            now,
                            now,
                            content.prizes(),
                            null));
                })
                .onErrorMap(
                        DataIntegrityViolationException.class,
                        ignored -> referenceInvalid());
    }

    // 已审核、上架或归档中的活动必须保持不可变。
    public Mono<Activity> update(
            RequestIdentity identity, UUID activityId, ActivityUpsertRequest request) {
        return update(identity, activityId, request, false);
    }

    // 平台运营可按管理权限编辑其他工作区活动，普通调用仍要求同归属。
    public Mono<Activity> update(
            RequestIdentity identity,
            UUID activityId,
            ActivityUpsertRequest request,
            boolean platformAdmin) {
        return require(activityId)
                .flatMap(activity -> {
                    if (CreationValues.CONTENT_STATUS_PUBLISHED.equals(activity.status())
                            || CreationValues.CONTENT_STATUS_APPROVED.equals(activity.status())
                            || CreationValues.CONTENT_STATUS_ARCHIVED.equals(activity.status())) {
                        return Mono.error(reviewConflict(
                                "activity-not-editable", "已审核、上架或归档中的活动不能编辑。"));
                    }
                    if (!platformAdmin
                            && !ContentVisibility.owns(
                                    activity.ownerId(), activity.workspaceId(), identity)) {
                        return Mono.error(new ApiException(
                                HttpStatus.NOT_FOUND, "activity-not-found", "活动不存在。"));
                    }
                    return validateContent(identity, request, platformAdmin, activity.ownerId())
                            .flatMap(content -> {
                                var updated = new Activity(
                                        activity.id(),
                                        activity.ownerId(),
                                        activity.workspaceId(),
                                        content.title(),
                                        content.description(),
                                        content.categoryKey(),
                                        content.rules(),
                                        content.coverAssetId(),
                                        content.templateId(),
                                        activity.status(),
                                        activity.visibility(),
                                        content.official() == null
                                                ? activity.official()
                                                : content.official(),
                                        content.startsAt(),
                                        content.endsAt(),
                                        activity.createdAt(),
                                        now(),
                                        content.prizes(),
                                        null);
                                return activities
                                        .updateContent(updated, updated.updatedAt())
                                        .switchIfEmpty(Mono.error(reviewConflict(
                                                "activity-not-editable", "活动状态已变更，无法编辑。")));
                            });
                })
                .onErrorMap(
                        DataIntegrityViolationException.class,
                        ignored -> referenceInvalid());
    }

    // 审核通过只改变审核状态，上架时才公开。
    public Mono<Activity> approve(UUID activityId) {
        return require(activityId).flatMap(activity -> {
            if (CreationValues.CONTENT_STATUS_ARCHIVED.equals(activity.status())) {
                return Mono.error(reviewConflict("activity-archived", "归档中的活动不能审核。"));
            }
            if (CreationValues.CONTENT_STATUS_PUBLISHED.equals(activity.status())) {
                return Mono.error(
                        reviewConflict("activity-already-published", "已上架活动不能重复审核。"));
            }
            return activities.updateStatus(
                    activity.id(),
                    activity.status(),
                    CreationValues.CONTENT_STATUS_APPROVED,
                    activity.visibility(),
                    now())
                    .switchIfEmpty(Mono.error(reviewConflict(
                            "activity-status-changed", "活动状态已变更，请刷新后重试。")));
        });
    }

    // 审核拒绝活动保持私有且不公开。
    public Mono<Activity> reject(UUID activityId) {
        return require(activityId).flatMap(activity -> {
            if (CreationValues.CONTENT_STATUS_ARCHIVED.equals(activity.status())) {
                return Mono.error(reviewConflict("activity-archived", "归档中的活动不能审核。"));
            }
            if (CreationValues.CONTENT_STATUS_PUBLISHED.equals(activity.status())) {
                return Mono.error(
                        reviewConflict("activity-already-published", "已上架活动不能审核拒绝。"));
            }
            return activities.updateStatus(
                    activity.id(),
                    activity.status(),
                    CreationValues.CONTENT_STATUS_REJECTED,
                    CreationValues.VISIBILITY_PRIVATE,
                    now())
                    .switchIfEmpty(Mono.error(reviewConflict(
                            "activity-status-changed", "活动状态已变更，请刷新后重试。")));
        });
    }

    // 只有审核通过的活动允许上架。
    public Mono<Activity> publish(UUID activityId) {
        return require(activityId).flatMap(activity -> {
            if (!CreationValues.CONTENT_STATUS_APPROVED.equals(activity.status())) {
                return Mono.error(reviewConflict("activity-not-approved", "只有审核通过的活动可以上架。"));
            }
            return activities.updateStatus(
                    activity.id(),
                    activity.status(),
                    CreationValues.CONTENT_STATUS_PUBLISHED,
                    CreationValues.VISIBILITY_PUBLIC,
                    now())
                    .switchIfEmpty(Mono.error(reviewConflict(
                            "activity-status-changed", "活动状态已变更，请刷新后重试。")));
        });
    }

    // 下架后保留审核通过状态，等待再次上架。
    public Mono<Activity> unpublish(UUID activityId) {
        return require(activityId).flatMap(activity -> {
            if (!CreationValues.CONTENT_STATUS_PUBLISHED.equals(activity.status())) {
                return Mono.error(reviewConflict("activity-not-published", "只有已上架活动可以下架。"));
            }
            return activities.updateStatus(
                    activity.id(),
                    activity.status(),
                    CreationValues.CONTENT_STATUS_APPROVED,
                    CreationValues.VISIBILITY_PRIVATE,
                    now())
                    .switchIfEmpty(Mono.error(reviewConflict(
                            "activity-status-changed", "活动状态已变更，请刷新后重试。")));
        });
    }

    // 已上架活动必须先下架再归档，避免前台突然失去入口。
    public Mono<Activity> archive(UUID activityId) {
        return require(activityId).flatMap(activity -> {
            if (CreationValues.CONTENT_STATUS_PUBLISHED.equals(activity.status())) {
                return Mono.error(reviewConflict(
                        "activity-published-archive-conflict", "请先下架活动再归档。"));
            }
            if (CreationValues.CONTENT_STATUS_ARCHIVED.equals(activity.status())) {
                return Mono.error(reviewConflict("activity-already-archived", "活动已经归档。"));
            }
            return activities.updateStatus(
                    activity.id(),
                    activity.status(),
                    CreationValues.CONTENT_STATUS_ARCHIVED,
                    CreationValues.VISIBILITY_PRIVATE,
                    now())
                    .switchIfEmpty(Mono.error(reviewConflict(
                            "activity-status-changed", "活动状态已变更，请刷新后重试。")));
        });
    }

    private Mono<Activity> require(UUID activityId) {
        return activities
                .findById(activityId)
                .switchIfEmpty(Mono.error(new ApiException(
                        HttpStatus.NOT_FOUND, "activity-not-found", "活动不存在。")));
    }

    private static ApiException reviewConflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }

    // 投稿要求活动已上架且在时间窗内，并且作品已公开。
    public Mono<ActivitySubmission> submit(
            RequestIdentity identity, UUID activityId, ActivitySubmissionRequest request) {
        if (request == null || request.workId() == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "activity-work-required", "提交作品不能为空。"));
        }
        return requireVisible(identity, activityId)
                .flatMap(activity -> {
                    if (!CreationValues.CONTENT_STATUS_PUBLISHED.equals(activity.status())) {
                        return Mono.error(reviewConflict(
                                "activity-not-published", "活动尚未上架，不能投稿。"));
                    }
                    var submittedAt = now();
                    if (activity.startsAt() != null && submittedAt.isBefore(activity.startsAt())) {
                        return Mono.error(reviewConflict(
                                "activity-submission-not-started", "活动尚未开始。"));
                    }
                    if (activity.endsAt() != null && !submittedAt.isBefore(activity.endsAt())) {
                        return Mono.error(reviewConflict(
                                "activity-submission-ended", "活动已结束。"));
                    }
                    return works.findById(request.workId()).flatMap(work -> {
                        if (!works.isOwned(work, identity)) {
                            return Mono.error(new ApiException(
                                    HttpStatus.NOT_FOUND, "work-not-found", "作品不存在。"));
                        }
                        if (!ContentVisibility.isPublicPublished(
                                work.status(), work.visibility(), work.publishedAt())) {
                            return Mono.error(reviewConflict(
                                    "activity-work-not-published", "只能提交已公开上架的作品。"));
                        }
                        return submissions
                                .find(activity.id(), work.id())
                                .flatMap(existing -> reuseOrResubmitSubmission(existing, activity))
                                .switchIfEmpty(Mono.defer(() -> insertSubmission(
                                        identity, activity, work.id())))
                                .onErrorResume(DuplicateKeyException.class, ignored -> submissions
                                        .find(activity.id(), work.id())
                                        .flatMap(existing -> reuseOrResubmitSubmission(
                                                existing, activity)));
                    });
                })
                .switchIfEmpty(Mono.error(new ApiException(
                        HttpStatus.CONFLICT, "activity-submission-conflict", "活动提交发生并发冲突。")));
    }

    public Mono<ActivitySubmissionPage> mine(RequestIdentity identity, UUID activityId) {
        return require(activityId)
                .flatMap(activity -> submissions.listMine(
                        activity.id(), identity.ownerId(), identity.workspaceId()))
                .flatMap(this::enrichSubmissions)
                .map(items -> new ActivitySubmissionPage(
                        items, items.isEmpty() ? SUBMISSION_EMPTY_STATE : null));
    }

    // 管理端投稿列表按状态过滤，游标基于提交时间。
    public Mono<ActivitySubmissionPage> submissions(
            UUID activityId,
            String q,
            String status,
            String cursor,
            Integer requestedLimit) {
        var normalizedStatus = normalizeSubmissionStatus(status);
        var limit = CreationCursor.limit(requestedLimit);
        var position = CreationCursor.decode(cursor, "activity-submission-cursor-invalid");
        return require(activityId)
                .flatMap(activity -> submissions.listAll(
                        activity.id(), q, normalizedStatus, position, limit + 1))
                .flatMap(fetched -> enrichSubmissions(fetched).map(items -> {
                    var hasMore = fetched.size() > limit;
                    var pageItems = hasMore ? items.subList(0, limit) : items;
                    var nextCursor = hasMore && !pageItems.isEmpty()
                            ? CreationCursor.encode(
                            pageItems.getLast().submittedAt(), pageItems.getLast().id())
                            : null;
                    return new ActivitySubmissionPage(
                            List.copyOf(pageItems),
                            nextCursor,
                            limit,
                            pageItems.isEmpty() ? SUBMISSION_EMPTY_STATE : null);
                }));
    }

    // 只有已提交状态可审核，避免重复审核覆盖结果。
    public Mono<ActivitySubmission> reviewSubmission(
            UUID activityId,
            UUID submissionId,
            String requestedStatus,
            ActivitySubmissionReviewRequest request) {
        var status = normalizeReviewStatus(requestedStatus);
        var note = normalizeReviewNote(request == null ? null : request.reviewNote());
        if (note != null && note.length() > REVIEW_NOTE_MAX_LENGTH) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "activity-submission-review-note-too-long",
                    "审核意见不能超过 2000 个字符。"));
        }
        return require(activityId)
                .flatMap(activity -> submissions
                        .findById(activity.id(), submissionId)
                        .switchIfEmpty(Mono.error(new ApiException(
                                HttpStatus.NOT_FOUND,
                                "activity-submission-not-found",
                                "提交记录不存在。"))))
                .flatMap(submission -> requireReviewableWork(submission).thenReturn(submission))
                .flatMap(submission -> {
                    if (!CreationValues.SUBMISSION_STATUS_SUBMITTED.equals(submission.status())) {
                        return Mono.error(reviewConflict(
                                "activity-submission-not-reviewable",
                                "只有已提交记录可以审核。"));
                    }
                    var reviewedAt = now();
                    return submissions
                            .review(
                                    activityId,
                                    submission.id(),
                                    status,
                                    note,
                                    reviewedAt,
                                    reviewedAt)
                            .switchIfEmpty(Mono.error(reviewConflict(
                                    "activity-submission-not-reviewable",
                                    "提交状态已变更，无法审核。")));
                });
    }

    // 投稿队列需要作品卡片信息，作品已删除时保留记录并返回空作品详情。
    private Mono<List<ActivitySubmission>> enrichSubmissions(List<ActivitySubmission> items) {
        return Flux.fromIterable(items)
                .concatMap(this::withSubmissionWork)
                .collectList();
    }

    private Mono<ActivitySubmission> withSubmissionWork(ActivitySubmission submission) {
        return works.findById(submission.workId())
                .flatMap(work -> ownerDisplayName(submission.ownerId())
                        .map(name -> submission.withWorkDetails(
                                work.title(),
                                work.status(),
                                work.coverAssetId(),
                                name)))
                .onErrorResume(error -> Mono.just(submission))
                .defaultIfEmpty(submission);
    }

    private Mono<String> ownerDisplayName(String ownerId) {
        return accounts.getUser(ownerId)
                .map(user -> {
                    var spec = user.getSpec();
                    return spec == null || !StringUtils.hasText(spec.getDisplayName())
                            ? ownerId
                            : spec.getDisplayName().trim();
                })
                .onErrorResume(error -> Mono.just(ownerId))
                .defaultIfEmpty(ownerId);
    }

    // 审核前再次确认作品仍是公开上架状态，避免用失效作品通过投稿。
    private Mono<Void> requireReviewableWork(ActivitySubmission submission) {
        return works.findById(submission.workId())
                .flatMap(work -> ContentVisibility.isPublicPublished(
                                work.status(), work.visibility(), work.publishedAt())
                        ? Mono.<Void>empty()
                        : Mono.error(reviewConflict(
                                SUBMISSION_WORK_UNAVAILABLE,
                                SUBMISSION_WORK_UNAVAILABLE_MESSAGE)))
                .onErrorMap(
                        ApiException.class,
                        error -> "work-not-found".equals(error.getCode())
                                ? reviewConflict(
                                        SUBMISSION_WORK_UNAVAILABLE,
                                        SUBMISSION_WORK_UNAVAILABLE_MESSAGE)
                                : error);
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    // 公开官方活动对所有人可见，其余只对本人当前空间开放。
    private Mono<Activity> requireVisible(RequestIdentity identity, UUID activityId) {
        return activities
                .findById(activityId)
                .filter(activity -> isPublicOfficial(activity)
                        || ContentVisibility.owns(
                        activity.ownerId(), activity.workspaceId(), identity))
                .switchIfEmpty(Mono.error(new ApiException(
                        HttpStatus.NOT_FOUND, "activity-not-found", "活动不存在。")));
    }

    // 官方活动也必须已上架且公开，未发布的不进入前台。
    private static boolean isPublicOfficial(Activity activity) {
        return activity.official()
                && ContentVisibility.isPublicPublished(
                activity.status(), activity.visibility());
    }

    // 平台运营使用平台资产库时，只放宽资产可读范围，不放开归属校验。
    private Mono<NormalizedActivity> validateContent(
            RequestIdentity identity,
            ActivityUpsertRequest request,
            boolean platformAdmin,
            String activityOwnerId) {
        if (request == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "activity-body-required", "活动内容不能为空。"));
        }
        if (!StringUtils.hasText(request.title())) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "activity-title-required", "活动标题不能为空。"));
        }
        var title = request.title().trim();
        if (title.length() > TITLE_MAX_LENGTH) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "activity-title-too-long",
                    "活动标题不能超过 512 个字符。"));
        }
        if (request.startsAt() != null
                && request.endsAt() != null
                && !request.endsAt().isAfter(request.startsAt())) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "activity-date-range-invalid",
                    "活动结束时间必须晚于开始时间。"));
        }
        var categoryKey = ContentCategories.normalize(request.categoryKey());
        var validation = categoryKey == null
                ? Mono.<Void>empty()
                : categories.validate(categoryKey);
        var coverValidation = request.coverAssetId() == null
                ? Mono.<Void>empty()
                : (platformAdmin
                                ? assets.requireAny(request.coverAssetId())
                                : assets.require(identity, request.coverAssetId()))
                        .flatMap(cover -> !"image".equals(cover.kind())
                                ? Mono.error(new ApiException(
                                        HttpStatus.BAD_REQUEST,
                                        "activity-cover-kind-invalid",
                                        "活动封面必须是图片资产。"))
                                : platformAdmin && !activityOwnerId.equals(cover.ownerId())
                                        ? Mono.error(new ApiException(
                                                HttpStatus.BAD_REQUEST,
                                                "activity-cover-owner-invalid",
                                                "活动封面必须属于活动创建者。"))
                                        : Mono.<Void>empty());
        var templateValidation = request.templateId() == null
                ? Mono.<Void>empty()
                : templates.view(identity, request.templateId()).then();
        return validation
                .then(coverValidation)
                .then(templateValidation)
                .thenReturn(new NormalizedActivity(
                        title,
                        normalizeNullable(request.description()),
                        categoryKey,
                        normalizeNullable(request.rules()),
                        normalizeNullable(request.prizes()),
                        request.coverAssetId(),
                        request.templateId(),
                        request.official(),
                        request.startsAt(),
                        request.endsAt()));
    }

    // 空值表示不筛选，非法状态直接报错避免静默返回全量。
    private static String normalizeSubmissionStatus(String status) {
        if (!StringUtils.hasText(status)) {
            return null;
        }
        var normalized = status.trim();
        if (!CreationValues.SUBMISSION_STATUS_SUBMITTED.equals(normalized)
                && !CreationValues.SUBMISSION_STATUS_APPROVED.equals(normalized)
                && !CreationValues.SUBMISSION_STATUS_REJECTED.equals(normalized)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "activity-submission-status-invalid",
                    "提交状态筛选无效。");
        }
        return normalized;
    }

    // 状态比较统一转小写，兼容前端传入的大小写差异。
    private static String normalizeActivityStatus(String status) {
        if (!StringUtils.hasText(status)) {
            return null;
        }
        var normalized = status.trim().toLowerCase(Locale.ROOT);
        if (!ACTIVITY_STATUSES.contains(normalized)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "activity-status-invalid", "活动状态筛选无效。");
        }
        return normalized;
    }

    // 审核结果只接受通过与拒绝两种终态。
    private static String normalizeReviewStatus(String status) {
        if (CreationValues.SUBMISSION_STATUS_APPROVED.equals(status)
                || CreationValues.SUBMISSION_STATUS_REJECTED.equals(status)) {
            return status;
        }
        throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "activity-submission-review-invalid",
                "审核结果只能是通过或拒绝。");
    }

    // 审核意见去空白，空串按未填写处理。
    private static String normalizeReviewNote(String note) {
        return StringUtils.hasText(note) ? note.trim() : null;
    }

    // 可空文本统一去空白，空串归一为 null。
    private static String normalizeNullable(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    // 引用校验失败共用同一错误码，不暴露具体缺失项。
    private static ApiException referenceInvalid() {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "activity-reference-invalid",
                "活动封面或模板引用无效。");
    }

    private Mono<ActivitySubmission> insertSubmission(
            RequestIdentity identity, Activity activity, UUID workId) {
        var now = now();
        return submissions.insert(new ActivitySubmission(
                UUID.randomUUID(),
                activity.id(),
                workId,
                identity.ownerId(),
                identity.workspaceId(),
                CreationValues.SUBMISSION_STATUS_SUBMITTED,
                null,
                now,
                null,
                now,
                now));
    }

    // 已通过的重复投稿保持幂等，被拒绝的投稿重新进入待审队列。
    private Mono<ActivitySubmission> reuseOrResubmitSubmission(
            ActivitySubmission existing, Activity activity) {
        if (CreationValues.SUBMISSION_STATUS_REJECTED.equals(existing.status())) {
            var submittedAt = now();
            return submissions
                    .resubmit(activity.id(), existing.id(), submittedAt, submittedAt)
                    .switchIfEmpty(Mono.error(reviewConflict(
                            "activity-submission-not-resubmittable",
                            "提交状态已变更，无法重新提交。")));
        }
        if (CreationValues.SUBMISSION_STATUS_SUBMITTED.equals(existing.status())
                || CreationValues.SUBMISSION_STATUS_APPROVED.equals(existing.status())) {
            return Mono.just(existing);
        }
        return Mono.error(reviewConflict(
                "activity-submission-state-invalid", "提交状态无效。"));
    }

    // 公开活动封面按资产文件签名，单条失败不影响整页列表。
    private Mono<List<Activity>> enrichCovers(List<Activity> items) {
        return Flux.fromIterable(items)
                .concatMap(this::withCoverUrl)
                .collectList();
    }

    // 封面资产缺失或签名失败时降级为空地址。
    private Mono<Activity> withCoverUrl(Activity activity) {
        if (activity.coverAssetId() == null) {
            return Mono.just(activity);
        }
        return assetRepository
                .findById(activity.coverAssetId())
                .flatMap(asset -> {
                    if (!StringUtils.hasText(asset.storageFileId())) {
                        return Mono.just(activity);
                    }
                    return storageTransfer
                            .downloadUrl(asset.storageFileId(), null)
                            .map(url -> activity.withCoverUrl(url.url()))
                            .onErrorResume(error -> Mono.just(activity));
                })
                .onErrorResume(error -> Mono.just(activity))
                .defaultIfEmpty(activity);
    }

    private static Instant sortAt(Activity activity) {
        return activity.startsAt() == null ? activity.createdAt() : activity.startsAt();
    }

    private Instant now() {
        return clock.instant();
    }

    private record NormalizedActivity(
            String title,
            String description,
            String categoryKey,
            String rules,
            String prizes,
            UUID coverAssetId,
            UUID templateId,
            Boolean official,
            Instant startsAt,
            Instant endsAt) {}
}
