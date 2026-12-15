package cn.tolim.pudans.core.creation.content;

import cn.tolim.pudans.contract.creation.Asset;
import cn.tolim.pudans.contract.creation.CreationValues;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.contract.creation.Work;
import cn.tolim.pudans.contract.creation.dto.ExploreFeed;
import cn.tolim.pudans.contract.creation.dto.ExploreItem;
import cn.tolim.pudans.contract.creation.dto.WorkDetail;
import cn.tolim.pudans.contract.creation.dto.WorkInteractionResult;
import cn.tolim.pudans.contract.creation.dto.WorkPage;
import cn.tolim.pudans.contract.creation.dto.WorkPlay;
import cn.tolim.pudans.contract.creation.dto.WorkPublishRequest;
import cn.tolim.pudans.contract.creation.dto.WorkRelated;
import cn.tolim.pudans.contract.creation.dto.WorkReportRequest;
import cn.tolim.pudans.contract.creation.dto.WorkReportResult;
import cn.tolim.pudans.contract.creation.dto.WorkShareResult;
import cn.tolim.pudans.contract.creation.dto.WorkThumbnail;
import cn.tolim.pudans.contract.user.User;
import cn.tolim.pudans.core.creation.archive.Assets;
import cn.tolim.pudans.core.creation.task.GenerationTasks;
import cn.tolim.pudans.core.storage.StorageTransfer;
import cn.tolim.pudans.core.user.Accounts;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.creation.AssetRepository;
import cn.tolim.pudans.infra.r2dbc.creation.AssetRepository.ExploreRow;
import cn.tolim.pudans.infra.r2dbc.creation.CreationCursor;
import cn.tolim.pudans.infra.r2dbc.creation.InteractionRepository;
import cn.tolim.pudans.infra.r2dbc.creation.TemplateRepository;
import cn.tolim.pudans.infra.r2dbc.creation.WorkRepository;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import javax.imageio.ImageIO;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
@RequiredArgsConstructor
public class Works {

    private static final int RELATED_LIMIT = 12;

    private static final int TITLE_MAX_LENGTH = 512;

    private static final String WORK_NOT_FOUND = "work-not-found";

    private static final String EXPLORE_EMPTY_STATE = "暂无作品。";

    private static final String ALL_EMPTY_STATE = "暂无作品。";

    private static final String OWNED_PUBLISHED_EMPTY_STATE = "暂无已发布作品。";

    private static final String ACTIVITY_WORKS_EMPTY_STATE = "暂无公开作品。";

    private static final String EXPLORE_SORT_LATEST = "latest";

    private static final int EXPLORE_URL_CONCURRENCY = 8;

    private static final int THUMBNAIL_DEFAULT_WIDTH = 480;

    private static final int THUMBNAIL_MIN_WIDTH = 64;

    private static final int THUMBNAIL_MAX_WIDTH = 1024;

    private static final int THUMBNAIL_SOURCE_MAX_BYTES = 32 * 1024 * 1024;

    private static final GeneratedResultGuard.Messages RESULT_MESSAGES =
            new GeneratedResultGuard.Messages(
                    "work-generation-not-succeeded",
                    "只有成功完成的生成记录可以发布作品。",
                    "work-generation-results-missing",
                    "生成记录尚未登记可用的结果资产。",
                    "work-result-asset-invalid",
                    "所选资产不是该生成记录的结果。",
                    "所选资产不是该生成记录的有效结果。");

    private static final String EXPLORE_STATUS_COMPLETED = "completed";

    private static final String EXPLORE_STATUS_FAILED = "failed";

    private static final String EXPLORE_STATUS_CANCELLED = "cancelled";

    private static final String EXPLORE_STATUS_GENERATING = "generating";

    private static final String EXPLORE_STATUS_DRAFT = "draft";

    private final WorkRepository works;

    private final InteractionRepository interactions;

    private final AssetRepository assets;

    private final StorageTransfer storageTransfer;

    private final ContentCategories categories;

    private final Accounts accounts;

    private final GenerationTasks generationTasks;

    private final TemplateRepository templateRepository;

    private final Assets assetArchive;

    private final StorageDownloadUrlCache storageDownloadUrls;

    private final WorkViewCounters viewCounters;

    private final WorkInteractionGuard interactionGuard;

    private Clock clock = Clock.systemUTC();

    // 匿名探索流只返回已上架公开作品，未登录用户看不到草稿。
    public Mono<ExploreFeed> exploreFeed(
            String mediaType,
            String sort,
            String cursor,
            Integer requestedLimit) {
        return exploreFeed(null, mediaType, sort, cursor, requestedLimit);
    }

    // 公开流可选携带身份，只用于附加当前用户的互动状态。
    public Mono<ExploreFeed> exploreFeed(
            RequestIdentity identity,
            String mediaType,
            String sort,
            String cursor,
            Integer requestedLimit) {
        return exploreFeed(identity, false, mediaType, sort, cursor, requestedLimit);
    }

    // 工作台探索流按当前身份过滤，只列出本人或本空间可读的作品。
    public Mono<ExploreFeed> ownedFeed(
            RequestIdentity identity,
            String mediaType,
            String sort,
            String cursor,
            Integer requestedLimit) {
        return Mono.defer(() -> {
            if (identity == null) {
                return Mono.error(new ApiException(
                        HttpStatus.UNAUTHORIZED,
                        "request-owner-missing",
                        "当前请求没有已认证用户。"));
            }
            return exploreFeed(identity, true, mediaType, sort, cursor, requestedLimit);
        });
    }

    // 公开流只保留已发布作品，个人流按归属过滤，二者共用分页口径。
    private Mono<ExploreFeed> exploreFeed(
            RequestIdentity identity,
            boolean ownedOnly,
            String mediaType,
            String sort,
            String cursor,
            Integer requestedLimit) {
        return Mono.defer(() -> {
            var normalizedMediaType = ContentMediaTypes.normalizeFilter(
                    mediaType, "explore-media-type-invalid");
            validateSort(sort);
            var limit = CreationCursor.limit(requestedLimit);
            var position = CreationCursor.decode(cursor, "explore-cursor-invalid");
            var fetchedRows = ownedOnly
                    ? assets.exploreOwned(
                            identity.ownerId(),
                            identity.workspaceId(),
                            normalizedMediaType,
                            position,
                            limit + 1)
                    : assets.explore(normalizedMediaType, position, limit + 1);
            return fetchedRows
                    .flatMap(fetched -> {
                        var eligibleRows = ownedOnly
                                ? fetched.stream()
                                        .filter(row -> ContentVisibility.owns(
                                                row.ownerId(), row.workspaceId(), identity))
                                        .toList()
                                : fetched.stream()
                                        .filter(Works::isExploreVisibleRow)
                                        .toList();
                        var hasMore = eligibleRows.size() > limit;
                        var rows = hasMore
                                ? eligibleRows.subList(0, limit)
                                : eligibleRows;
                        var nextCursor = hasMore && !rows.isEmpty()
                                ? CreationCursor.encode(
                                        rows.getLast().createdAt(), rows.getLast().assetId())
                                : null;
                        return exploreItems(rows, identity, !ownedOnly)
                                .map(items -> new ExploreFeed(
                                        items,
                                        nextCursor,
                                        limit,
                                        items.isEmpty() ? EXPLORE_EMPTY_STATE : null,
                                        now()));
                    });
        });
    }

    // 全部作品页支持模板、活动、作者、分类组合筛选，游标基于更新时间。
    public Mono<WorkPage> allFeed(
            String q,
            UUID templateId,
            UUID activityId,
            String creator,
            String category,
            String cursor,
            Integer requestedLimit) {
        var limit = CreationCursor.limit(requestedLimit);
        var position = CreationCursor.decode(cursor, "explore-cursor-invalid");
        return works
                .allFeed(q, templateId, activityId, creator, category, position, limit + 1)
                .map(fetched -> page(fetched, limit, Work::updatedAt, ALL_EMPTY_STATE));
    }

    // 投稿候选只返回当前用户在本空间内已发布的公开作品。
    public Mono<WorkPage> ownedPublishedFeed(
            RequestIdentity identity, String cursor, Integer requestedLimit) {
        return ownedPublishedFeed(identity, null, cursor, requestedLimit);
    }

    public Mono<WorkPage> ownedPublishedFeed(
            RequestIdentity identity, String q, String cursor, Integer requestedLimit) {
        if (identity == null) {
            return Mono.error(new ApiException(
                    HttpStatus.UNAUTHORIZED,
                    "request-owner-missing",
                    "当前请求没有已认证用户。"));
        }
        var limit = CreationCursor.limit(requestedLimit);
        var position = CreationCursor.decode(cursor, "works-cursor-invalid");
        return works
                .ownedPublishedFeed(
                        identity.ownerId(), identity.workspaceId(), q, position, limit + 1)
                .map(fetched -> page(fetched, limit, Work::publishedAt, OWNED_PUBLISHED_EMPTY_STATE));
    }

    // 活动作品列表只展示公开上架内容，避免活动页泄露私有草稿。
    public Mono<WorkPage> publicActivityWorks(
            UUID activityId, String cursor, Integer requestedLimit) {
        var limit = CreationCursor.limit(requestedLimit);
        var position = CreationCursor.decode(cursor, "activity-work-cursor-invalid");
        return works
                .publicByActivity(activityId, position, limit + 1)
                .map(fetched ->
                        page(fetched, limit, Work::publishedAt, ACTIVITY_WORKS_EMPTY_STATE));
    }

    // 作品分页共用游标与空态生成，排序时间由各列表指定。
    private WorkPage page(
            List<Work> fetched,
            int limit,
            Function<Work, Instant> cursorTime,
            String emptyState) {
        var hasMore = fetched.size() > limit;
        var items = hasMore ? fetched.subList(0, limit) : fetched;
        var nextCursor = hasMore && !items.isEmpty()
                ? CreationCursor.encode(cursorTime.apply(items.getLast()), items.getLast().id())
                : null;
        return new WorkPage(
                List.copyOf(items),
                nextCursor,
                limit,
                items.isEmpty() ? emptyState : null,
                now());
    }

    public Mono<WorkDetail> view(RequestIdentity identity, UUID workId) {
        return requireVisible(identity, workId).flatMap(work -> {
            var viewCount = viewCounters.record(identity, work, now());
            return Mono.zip(
                            viewCount,
                            interactions.exists(
                                    work.id(), identity.ownerId(), CreationValues.INTERACTION_LIKE),
                            interactions.exists(
                                    work.id(), identity.ownerId(), CreationValues.INTERACTION_FAVORITE),
                            interactions.isFollowing(identity.ownerId(), work.ownerId()))
                    .map(tuple -> new WorkDetail(
                            work,
                            tuple.getT1(),
                            work.likeCount(),
                            work.favoriteCount(),
                            work.shareCount(),
                            work.remixCount(),
                            tuple.getT2(),
                            tuple.getT3(),
                            tuple.getT4()));
        });
    }

    public Mono<WorkPlay> play(RequestIdentity identity, UUID workId) {
        return requireVisible(identity, workId).flatMap(work -> {
            if (work.primaryAssetId() == null) {
                return Mono.error(notReady());
            }
            return assets.findById(work.primaryAssetId()).flatMap(asset -> {
                if (!work.ownerId().equals(asset.ownerId())
                        || !work.workspaceId().equals(asset.workspaceId())
                        || !StringUtils.hasText(asset.storageFileId())) {
                    return Mono.error(notReady());
                }
                return storageTransfer
                        .downloadUrl(asset.storageFileId(), null)
                        .map(url -> new WorkPlay(
                                work.id().toString(),
                                asset.storageFileId(),
                                url.url(),
                                url.expiresAt()))
                        .onErrorMap(
                                ApiException.class,
                                error -> "storage-file-not-found".equals(error.getCode())
                                        ? notReady()
                                        : error);
            }).switchIfEmpty(Mono.error(notReady()));
        });
    }

    // 卡片缩略图只读取封面或主资产，不触发视频抽帧。
    public Mono<WorkThumbnail> thumbnail(
            RequestIdentity identity, UUID workId, Integer requestedWidth) {
        var width = thumbnailWidth(requestedWidth);
        return works
                .findById(workId)
                .filter(work -> ContentVisibility.isPublicPublished(
                                work.status(), work.visibility(), work.publishedAt())
                        || (identity != null
                                && ContentVisibility.owns(work.ownerId(), work.workspaceId(), identity)))
                .switchIfEmpty(Mono.error(notFound()))
                .flatMap(work -> imageAsset(work)
                        .switchIfEmpty(Mono.error(thumbnailUnsupported()))
                        .flatMap(asset -> storageTransfer
                                .readBytes(asset.storageFileId(), THUMBNAIL_SOURCE_MAX_BYTES)
                                .map(bytes -> renderThumbnail(bytes, width, asset.contentType()))
                                .map(payload -> new WorkThumbnail(
                                        payload.bytes(),
                                        payload.contentType(),
                                        ContentVisibility.isPublicPublished(
                                                work.status(), work.visibility(), work.publishedAt())))));
    }

    public Mono<WorkRelated> related(RequestIdentity identity, UUID workId) {
        return requireVisible(identity, workId)
                .flatMap(work -> works.related(work, RELATED_LIMIT))
                .map(items -> new WorkRelated(
                        items.stream()
                                .filter(work -> ContentVisibility.isPublicPublished(
                                        work.status(), work.visibility(), work.publishedAt()))
                                .toList(),
                        "暂无相关作品。"));
    }

    public Mono<WorkInteractionResult> like(
            RequestIdentity identity, UUID workId, Boolean active) {
        return requireVisible(identity, workId)
                .flatMap(work -> interact(identity, work, active, CreationValues.INTERACTION_LIKE))
                .switchIfEmpty(Mono.error(notFound()));
    }

    public Mono<WorkInteractionResult> favorite(
            RequestIdentity identity, UUID workId, Boolean active) {
        return requireVisible(identity, workId)
                .flatMap(work -> interact(identity, work, active, CreationValues.INTERACTION_FAVORITE))
                .switchIfEmpty(Mono.error(notFound()));
    }

    // 分享按 60 秒窗口去重，重复请求只回读当前计数。
    public Mono<WorkShareResult> share(RequestIdentity identity, UUID workId) {
        return requireVisible(identity, workId)
                .flatMap(work -> interactionGuard
                        .claimShare(work.id(), identity.ownerId())
                        .flatMap(unique -> unique
                                ? interactions.share(
                                        work.id(), identity.ownerId(), identity.workspaceId(), now())
                                : Mono.just(work.shareCount())))
                .switchIfEmpty(Mono.error(notFound()))
                .map(WorkShareResult::new);
    }

    public Mono<WorkReportResult> report(
            RequestIdentity identity, UUID workId, WorkReportRequest request) {
        if (request == null || !StringUtils.hasText(request.reason())) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "work-report-reason-required", "举报原因不能为空。"));
        }
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("reason", request.reason().trim());
        if (StringUtils.hasText(request.details())) {
            metadata.put("details", request.details().trim());
        }
        var recordedAt = now();
        return requireVisible(identity, workId)
                .flatMap(work -> interactions.report(
                        work.id(), identity.ownerId(), identity.workspaceId(), metadata, recordedAt))
                .switchIfEmpty(Mono.error(notFound()))
                .map(reportId -> new WorkReportResult(reportId, "recorded", recordedAt));
    }

    // 从成功生成结果直接发布为公开作品，重复请求按主资产幂等。
    public Mono<Work> selfPublish(RequestIdentity identity, WorkPublishRequest request) {
        if (request == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "work-publish-body-required",
                    "发布内容不能为空。"));
        }
        if (request.generationTaskId() == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "work-generation-task-required",
                    "必须选择一条已完成的生成记录。"));
        }
        if (request.resultAssetId() == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "work-result-asset-required",
                    "必须选择一个生成结果。"));
        }
        var categoryKey = ContentCategories.normalize(request.categoryKey());
        var validation = categoryKey == null
                ? Mono.<Void>empty()
                : categories.validate(categoryKey);
        return validation
                .then(Mono.defer(() -> generationTasks.requireOwned(identity, request.generationTaskId())))
                .flatMap(task -> {
                    if (request.templateId() != null
                            && task.templateId() != null
                            && !request.templateId().equals(task.templateId())) {
                        return Mono.error(reviewConflict(
                                "work-template-attribution-conflict",
                                "作品模板归因与生成任务使用的模板不一致。"));
                    }
                    var templateId = request.templateId() == null ? task.templateId() : request.templateId();
                    return requireVisibleTemplate(identity, templateId, task)
                            .then(Mono.defer(() -> GeneratedResultGuard.require(
                                            assetArchive, identity, task, request.resultAssetId(), RESULT_MESSAGES)
                                    .flatMap(asset -> works
                                            .findByPrimaryAssetId(
                                                    request.resultAssetId(),
                                                    identity.ownerId(),
                                                    identity.workspaceId())
                                            .flatMap(existing -> publishExisting(existing, templateId))
                                            .switchIfEmpty(Mono.defer(() -> works.insert(newPublishedWork(
                                                    identity, request, task, asset, categoryKey, templateId)))))));
                });
    }

    // 作品发布沿用任务归因，并对客户端补充的模板标识做可见性与一致性校验。
    private Mono<Void> requireVisibleTemplate(RequestIdentity identity, UUID templateId, GenerationTask task) {
        if (templateId == null) {
            return Mono.empty();
        }
        return templateRepository
                .findById(templateId)
                .flatMap(template -> {
                    if ("audio".equals(template.mediaType())) {
                        return Mono.error(new ApiException(
                                HttpStatus.BAD_REQUEST,
                                "template-media-type-unsupported",
                                "音频模板暂不支持用于作品归因。"));
                    }
                    if (!ContentVisibility.templateVisibleTo(template, identity)) {
                        return Mono.error(new ApiException(
                                HttpStatus.NOT_FOUND,
                                "template-not-found",
                                "模板不存在或当前身份不可使用。"));
                    }
                    if (!TemplateAttribution.mediaMatches(template, task.mediaType().getCode())) {
                        return Mono.error(new ApiException(
                                HttpStatus.BAD_REQUEST,
                                "template-media-type-mismatch",
                                "模板媒体类型与当前生成不一致。"));
                    }
                    var hasInputs = !task.inputAssetIds().isEmpty();
                    if (!TemplateAttribution.operationMatches(template, task.operation().getCode(), hasInputs)) {
                        return Mono.error(new ApiException(
                                HttpStatus.BAD_REQUEST,
                                "template-operation-mismatch",
                                "模板生成模式与当前生成不一致。"));
                    }
                    return Mono.just(template);
                })
                .switchIfEmpty(Mono.error(new ApiException(
                        HttpStatus.NOT_FOUND,
                        "template-not-found",
                        "模板不存在或当前身份不可使用。")))
                .then();
    }

    // 已发布作品直接返回，草稿与审核通过作品转为公开上架。
    private Mono<Work> publishExisting(Work existing, UUID templateId) {
        if (templateId != null
                && existing.templateId() != null
                && !templateId.equals(existing.templateId())) {
            return Mono.error(reviewConflict("work-template-conflict", "该作品已关联其他模板。"));
        }
        var attributed = templateId != null && existing.templateId() == null
                ? works.updateTemplate(existing.id(), templateId, now())
                        .switchIfEmpty(Mono.error(reviewConflict(
                                "work-template-conflict", "作品模板归因已被其他操作修改。")))
                : Mono.just(existing);
        return attributed.flatMap(current -> {
            if (ContentVisibility.isPublicPublished(
                    current.status(), current.visibility(), current.publishedAt())) {
                return Mono.just(current);
            }
            if (CreationValues.CONTENT_STATUS_DRAFT.equals(current.status())
                    || CreationValues.CONTENT_STATUS_APPROVED.equals(current.status())) {
                var now = now();
                return works.updateStatus(
                        current.id(),
                        CreationValues.CONTENT_STATUS_PUBLISHED,
                        CreationValues.VISIBILITY_PUBLIC,
                        now,
                        now);
            }
            return Mono.error(reviewConflict("work-publish-conflict", "该作品当前状态不能发布到探索。"));
        });
    }

    // 新作品以结果资产同时作为封面与主资产，并记录来源生成信息。
    private Work newPublishedWork(
            RequestIdentity identity,
            WorkPublishRequest request,
            GenerationTask task,
            Asset asset,
            String categoryKey,
            UUID templateId) {
        var now = now();
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("generationTaskId", task.id().toString());
        metadata.put("resultAssetId", request.resultAssetId().toString());
        metadata.put("modelId", task.modelId().toString());
        return new Work(
                UUID.randomUUID(),
                identity.ownerId(),
                identity.workspaceId(),
                publishTitle(request, task, asset),
                ContentText.normalizeNullable(request.description()),
                categoryKey,
                request.resultAssetId(),
                request.resultAssetId(),
                templateId,
                null,
                null,
                ContentText.normalizedTags(request.tags()),
                Map.copyOf(metadata),
                CreationValues.CONTENT_STATUS_PUBLISHED,
                CreationValues.VISIBILITY_PUBLIC,
                0,
                0,
                0,
                0,
                0,
                now,
                now,
                now);
    }

    // 标题按请求、提示词、资产名称顺序回退，并限制在存储上限内。
    private static String publishTitle(
            WorkPublishRequest request, GenerationTask task, Asset asset) {
        if (StringUtils.hasText(request.title())) {
            return truncate(request.title().trim());
        }
        if (StringUtils.hasText(task.prompt())) {
            return truncate(task.prompt().trim());
        }
        if (StringUtils.hasText(asset.name())) {
            return truncate(asset.name().trim());
        }
        return "未命名作品";
    }

    public Mono<Work> findById(UUID workId) {
        return works
                .findById(workId)
                .switchIfEmpty(Mono.error(new ApiException(
                        HttpStatus.NOT_FOUND, WORK_NOT_FOUND, "作品不存在。")));
    }

    // 审核通过只改变审核状态，上架时才公开。
    public Mono<Work> approve(UUID workId) {
        return findById(workId).flatMap(work -> {
            if (CreationValues.CONTENT_STATUS_ARCHIVED.equals(work.status())) {
                return Mono.error(reviewConflict("work-archived", "归档中的作品不能审核。"));
            }
            if (CreationValues.CONTENT_STATUS_PUBLISHED.equals(work.status())) {
                return Mono.error(reviewConflict("work-already-published", "已上架作品不能重复审核。"));
            }
            return works.updateStatus(
                    work.id(),
                    CreationValues.CONTENT_STATUS_APPROVED,
                    work.visibility(),
                    null,
                    now());
        });
    }

    // 审核拒绝内容保持私有且不公开。
    public Mono<Work> reject(UUID workId) {
        return findById(workId).flatMap(work -> {
            if (CreationValues.CONTENT_STATUS_ARCHIVED.equals(work.status())) {
                return Mono.error(reviewConflict("work-archived", "归档中的作品不能审核。"));
            }
            if (CreationValues.CONTENT_STATUS_PUBLISHED.equals(work.status())) {
                return Mono.error(reviewConflict("work-already-published", "已上架作品不能审核拒绝。"));
            }
            return works.updateStatus(
                    work.id(),
                    CreationValues.CONTENT_STATUS_REJECTED,
                    CreationValues.VISIBILITY_PRIVATE,
                    null,
                    now());
        });
    }

    // 只有审核通过的作品允许上架。
    public Mono<Work> publish(UUID workId) {
        return findById(workId).flatMap(work -> {
            if (!CreationValues.CONTENT_STATUS_APPROVED.equals(work.status())) {
                return Mono.error(reviewConflict("work-not-approved", "只有审核通过的作品可以上架。"));
            }
            var now = now();
            return works.updateStatus(
                    work.id(),
                    CreationValues.CONTENT_STATUS_PUBLISHED,
                    CreationValues.VISIBILITY_PUBLIC,
                    now,
                    now);
        });
    }

    // 下架后保留审核通过状态，等待再次上架。
    public Mono<Work> unpublish(UUID workId) {
        return findById(workId).flatMap(this::unpublishPublished);
    }

    // 自助重命名只允许作者本人操作，标题不能为空。
    public Mono<Work> renameOwned(RequestIdentity identity, UUID workId, String requestedTitle) {
        var title = requestedTitle == null ? null : requestedTitle.trim();
        if (!StringUtils.hasText(title)) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "work-title-required", "作品标题不能为空。"));
        }
        return works
                .findById(workId)
                .filter(work -> isOwned(work, identity))
                .switchIfEmpty(Mono.error(notFound()))
                .flatMap(work -> works
                        .updateTitle(workId, truncate(title), now())
                        .switchIfEmpty(Mono.error(notFound())));
    }

    // 自助删除只允许作者本人操作，沿用软删保留互动与统计。
    public Mono<Void> deleteOwned(RequestIdentity identity, UUID workId) {
        return works
                .findById(workId)
                .filter(work -> isOwned(work, identity))
                .switchIfEmpty(Mono.error(notFound()))
                .flatMap(work -> softDelete(workId));
    }

    // 自助下架只允许操作本人空间内的已发布作品。
    public Mono<Work> unpublishOwned(RequestIdentity identity, UUID workId) {
        return works
                .findById(workId)
                .filter(work -> isOwned(work, identity))
                .switchIfEmpty(Mono.error(notFound()))
                .flatMap(this::unpublishPublished);
    }

    // 管理端与自助下架共用同一状态校验与状态流转。
    private Mono<Work> unpublishPublished(Work work) {
        if (!CreationValues.CONTENT_STATUS_PUBLISHED.equals(work.status())) {
            return Mono.error(reviewConflict("work-not-published", "只有已上架作品可以下架。"));
        }
        return works.updateStatus(
                work.id(),
                CreationValues.CONTENT_STATUS_APPROVED,
                CreationValues.VISIBILITY_PRIVATE,
                null,
                now());
    }

    // 已上架作品必须先下架才能归档。
    public Mono<Work> archive(UUID workId) {
        return findById(workId).flatMap(work -> {
            if (CreationValues.CONTENT_STATUS_PUBLISHED.equals(work.status())) {
                return Mono.error(reviewConflict(
                        "work-published-archive-conflict", "请先下架作品再归档。"));
            }
            if (CreationValues.CONTENT_STATUS_ARCHIVED.equals(work.status())) {
                return Mono.error(reviewConflict("work-already-archived", "作品已经归档。"));
            }
            return works.updateStatus(
                    work.id(),
                    CreationValues.CONTENT_STATUS_ARCHIVED,
                    CreationValues.VISIBILITY_PRIVATE,
                    null,
                    now());
        });
    }

    // 软删除立即从所有读取路径隐藏，且不提供恢复入口。
    public Mono<Void> softDelete(UUID workId) {
        return works.softDelete(workId, now()).flatMap(deleted -> deleted
                ? Mono.empty()
                : Mono.error(notFound()));
    }

    // 换分类要先校验目标分类存在，避免写入悬空 category_key。
    public Mono<Work> moveCategory(UUID workId, String requestedCategoryKey) {
        var categoryKey = ContentCategories.normalize(requestedCategoryKey);
        if (categoryKey == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "content-category-required", "必须选择目标分类。"));
        }
        return categories
                .validate(categoryKey)
                .then(Mono.defer(() -> findById(workId)))
                .flatMap(work -> works.updateCategory(work.id(), categoryKey, now()));
    }

    // 当前只支持最新排序，未知值直接拒绝避免静默降级。
    private static void validateSort(String sort) {
        if (!StringUtils.hasText(sort) || EXPLORE_SORT_LATEST.equals(sort.trim())) {
            return;
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, "explore-sort-invalid", "排序方式无效。");
    }

    // 空结果不触发作者与互动查询，减少不必要的用户服务调用。
    private Mono<List<ExploreItem>> exploreItems(
            List<ExploreRow> rows, RequestIdentity identity, boolean publicFeed) {
        if (rows.isEmpty()) {
            return Mono.just(List.of());
        }
        var workIds = rows.stream()
                .filter(Works::isPublicPublishedWork)
                .filter(row -> identity != null && !identity.ownerId().equals(row.ownerId()))
                .map(ExploreRow::workId)
                .filter(workId -> workId != null)
                .distinct()
                .toList();
        var interactionStates = identity == null || workIds.isEmpty()
                ? Mono.just(Map.<UUID, InteractionRepository.WorkInteractions>of())
                : interactions.states(identity.ownerId(), workIds);
        return Mono.zip(authorNames(rows), interactionStates).flatMap(tuple -> Flux.fromIterable(rows)
                .flatMapSequential(
                        row -> exploreItem(row, tuple.getT1(), tuple.getT2(), identity, publicFeed),
                        EXPLORE_URL_CONCURRENCY)
                .collectList());
    }

    // 作者名缺失或查询失败都不阻断列表，按空名展示。
    private Mono<Map<String, String>> authorNames(List<ExploreRow> rows) {
        var ownerIds = rows.stream()
                .map(ExploreRow::ownerId)
                .distinct()
                .toList();
        return Flux.fromIterable(ownerIds)
                .flatMap(ownerId -> accounts
                        .getUser(ownerId)
                        .map(Works::displayName)
                        .filter(StringUtils::hasText)
                        .onErrorResume(error -> Mono.empty())
                        .map(name -> Map.entry(ownerId, name))
                        .defaultIfEmpty(Map.entry(ownerId, "")))
                .collectMap(Map.Entry::getKey, Map.Entry::getValue);
    }

    // 公开流隐藏未发布作品的标题与缩略图，避免提前泄露。
    private Mono<ExploreItem> exploreItem(
            ExploreRow row,
            Map<String, String> authors,
            Map<UUID, InteractionRepository.WorkInteractions> interactionStates,
            RequestIdentity identity,
            boolean publicFeed) {
        var exposeWork = !publicFeed || isPublicPublishedWork(row);
        var workTitle = exposeWork ? blankToNull(row.workTitle()) : null;
        var title = workTitle != null ? workTitle : blankToNull(row.assetName());
        var thumbnailStorageFileId = exposeWork ? row.thumbnailStorageFileId() : null;
        var prompt = exposeWork ? blankToNull(row.prompt()) : null;
        var modelId = exposeWork ? row.modelId() : null;
        var model = exposeWork ? blankToNull(row.modelLabel()) : null;
        var aspectRatio = exposeWork ? settingText(row.settings(), "ratio") : null;
        var resolution = exposeWork ? settingText(row.settings(), "resolution", "size") : null;
        var durationMs = exploreDurationMs(row);
        var interactionVisible = identity != null
                && isPublicPublishedWork(row)
                && !identity.ownerId().equals(row.ownerId());
        var interactionState = interactionVisible && row.workId() != null
                ? interactionStates.get(row.workId())
                : null;
        return Mono.zip(
                        downloadUrlOrEmpty(row.storageFileId()),
                        downloadUrlOrEmpty(thumbnailStorageFileId))
                .map(urls -> new ExploreItem(
                        row.assetId(),
                        exposeWork ? row.workId() : null,
                        row.kind(),
                        exploreStatus(row),
                        title,
                        blankToNull(authors.get(row.ownerId())),
                        blankToNull(urls.getT1()),
                        blankToNull(urls.getT2()),
                        row.width(),
                        row.height(),
                        durationMs,
                        prompt,
                        modelId,
                        model,
                        aspectRatio,
                        resolution,
                        row.createdAt(),
                        row.ownerId(),
                        exposeWork ? zeroIfNull(row.workViewCount()) : 0L,
                        exposeWork ? zeroIfNull(row.workLikeCount()) : 0L,
                        interactionState != null && interactionState.liked(),
                        interactionState != null && interactionState.favorited()));
    }

    private static long zeroIfNull(Long value) {
        return value == null ? 0L : value;
    }

    // 单个文件签名失败不影响整页，降级为空地址。
    private Mono<String> downloadUrlOrEmpty(String storageFileId) {
        if (!StringUtils.hasText(storageFileId)) {
            return Mono.just("");
        }
        return storageDownloadUrls
                .get(storageFileId)
                .map(url -> url.url())
                .filter(StringUtils::hasText)
                .onErrorResume(error -> Mono.empty())
                .defaultIfEmpty("");
    }

    // 公开探索只展示已发布公开作品关联的成功生成媒体，草稿、失败和取消内容不进入公共流。
    private static boolean isExploreVisibleRow(ExploreRow row) {
        return StringUtils.hasText(row.storageFileId())
                && row.workId() != null
                && isPublicPublishedWork(row);
    }

    // 下架时间存在即视为不可见，公开判断与作品口径保持一致。
    private static boolean isPublicPublishedWork(ExploreRow row) {
        return row.workUnpublishedAt() == null
                && ContentVisibility.isPublicPublished(
                        row.workStatus(), row.workVisibility(), row.workPublishedAt());
    }

    // 有生成任务时以任务状态为准，否则回退到作品发布状态。
    private static String exploreStatus(ExploreRow row) {
        var taskStatus = row.taskStatus();
        if (StringUtils.hasText(taskStatus)) {
            try {
                return switch (GenerationTask.Status.fromCode(taskStatus)) {
                    case QUEUED, RETRY_QUEUED -> EXPLORE_STATUS_DRAFT;
                    case SUCCEEDED -> EXPLORE_STATUS_COMPLETED;
                    case FAILED -> EXPLORE_STATUS_FAILED;
                    case CANCELLED -> EXPLORE_STATUS_CANCELLED;
                    default -> EXPLORE_STATUS_GENERATING;
                };
            } catch (IllegalArgumentException error) {
                return EXPLORE_STATUS_GENERATING;
            }
        }
        if (CreationValues.CONTENT_STATUS_PUBLISHED.equals(row.workStatus())
                && CreationValues.VISIBILITY_PUBLIC.equals(row.workVisibility())
                && row.workPublishedAt() != null) {
            return EXPLORE_STATUS_COMPLETED;
        }
        return EXPLORE_STATUS_DRAFT;
    }

    // 用户资料可能缺少 spec，缺失时返回空由上层补默认。
    private static String displayName(User user) {
        var spec = user.getSpec();
        return spec == null ? null : spec.getDisplayName();
    }

    // 空白字符串统一归一为 null，便于前端判空。
    private static String blankToNull(String value) {
        return StringUtils.hasText(value) ? value : null;
    }

    // 设置值只接受文本，缺失或空白时回退到后续候选键。
    private static String settingText(Map<String, Object> settings, String... keys) {
        if (settings == null) {
            return null;
        }
        for (var key : keys) {
            if (settings.get(key) instanceof String value) {
                var text = blankToNull(value);
                if (text != null) {
                    return text;
                }
            }
        }
        return null;
    }

    // 归档结果未保存时长时回退任务设置中的秒数，兼容数值与数字字符串。
    private static Long exploreDurationMs(ExploreRow row) {
        if (row.durationMs() != null) {
            return row.durationMs();
        }
        var value = row.settings() == null ? null : row.settings().get("duration");
        if (value == null) {
            return null;
        }
        BigDecimal seconds;
        try {
            seconds = value instanceof Number number
                    ? new BigDecimal(number.toString())
                    : new BigDecimal(value.toString().trim());
        } catch (NumberFormatException error) {
            return null;
        }
        if (seconds.signum() <= 0) {
            return null;
        }
        return seconds.multiply(BigDecimal.valueOf(1000))
                .setScale(0, RoundingMode.HALF_UP)
                .longValue();
    }

    private static ApiException reviewConflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }

    public boolean isOwned(Work work, RequestIdentity identity) {
        return ContentVisibility.owns(work.ownerId(), work.workspaceId(), identity);
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    private Mono<Work> requireVisible(RequestIdentity identity, UUID workId) {
        return works
                .findById(workId)
                .filter(work -> ContentVisibility.isPublicPublished(
                                work.status(), work.visibility(), work.publishedAt())
                        || ContentVisibility.owns(work.ownerId(), work.workspaceId(), identity))
                .switchIfEmpty(Mono.error(notFound()));
    }

    // 作者本人不能自赞/自收藏，限频在进入状态机前执行。
    private Mono<WorkInteractionResult> interact(
            RequestIdentity identity, Work work, Boolean requestedActive, String interaction) {
        if (identity.ownerId().equals(work.ownerId())) {
            return Mono.error(selfInteractionForbidden());
        }
        return interactionGuard
                .allowInteraction(identity.ownerId(), interaction)
                .flatMap(allowed -> allowed
                        ? toggle(identity, work, requestedActive, interaction)
                        : Mono.error(interactionRateLimited()));
    }

    private Mono<WorkInteractionResult> toggle(
            RequestIdentity identity, Work work, Boolean requestedActive, String interaction) {
        return interactions
                .exists(work.id(), identity.ownerId(), interaction)
                .flatMap(exists -> {
                    var desired = requestedActive == null ? !exists : requestedActive;
                    if (desired == exists) {
                        return Mono.just(new InteractionRepository.InteractionCount(
                                exists, count(work, interaction)));
                    }
                    return desired
                            ? add(work.id(), identity, interaction)
                            : remove(work.id(), identity, interaction);
                })
                .map(count -> new WorkInteractionResult(
                        interaction, count.active(), count.count()));
    }

    private static long count(Work work, String interaction) {
        return CreationValues.INTERACTION_LIKE.equals(interaction)
                ? work.likeCount()
                : work.favoriteCount();
    }

    private Mono<InteractionRepository.InteractionCount> add(
            UUID workId, RequestIdentity identity, String interaction) {
        if (CreationValues.INTERACTION_LIKE.equals(interaction)) {
            return interactions.addLike(
                    workId, identity.ownerId(), identity.workspaceId(), now());
        }
        return interactions.addFavorite(
                workId, identity.ownerId(), identity.workspaceId(), now());
    }

    private Mono<InteractionRepository.InteractionCount> remove(
            UUID workId, RequestIdentity identity, String interaction) {
        if (CreationValues.INTERACTION_LIKE.equals(interaction)) {
            return interactions.removeLike(workId, identity.ownerId(), now());
        }
        return interactions.removeFavorite(workId, identity.ownerId(), now());
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, WORK_NOT_FOUND, "作品不存在。");
    }

    private static ApiException notReady() {
        return new ApiException(
                HttpStatus.CONFLICT, "work-play-not-ready", "作品暂无可播放的文件。");
    }

    private static ApiException selfInteractionForbidden() {
        return new ApiException(
                HttpStatus.CONFLICT, "work-self-interaction-forbidden", "不能对自己的作品点赞或收藏。");
    }

    private static ApiException interactionRateLimited() {
        return new ApiException(
                HttpStatus.TOO_MANY_REQUESTS,
                "work-interaction-rate-limited",
                "操作过于频繁，请稍后再试。");
    }

    private static int thumbnailWidth(Integer requestedWidth) {
        if (requestedWidth == null) {
            return THUMBNAIL_DEFAULT_WIDTH;
        }
        if (requestedWidth < THUMBNAIL_MIN_WIDTH || requestedWidth > THUMBNAIL_MAX_WIDTH) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "work-thumbnail-width-invalid",
                    "缩略图宽度必须在 64 到 1024 之间。");
        }
        return requestedWidth;
    }

    // 封面优先，缺失或非图片时回退到同归属的主资产。
    private Mono<Asset> imageAsset(Work work) {
        var ids = new LinkedHashSet<UUID>();
        if (work.coverAssetId() != null) {
            ids.add(work.coverAssetId());
        }
        if (work.primaryAssetId() != null) {
            ids.add(work.primaryAssetId());
        }
        return Flux.fromIterable(ids)
                .concatMap(assetId -> assets
                        .findById(assetId)
                        .filter(asset -> work.ownerId().equals(asset.ownerId())
                                && work.workspaceId().equals(asset.workspaceId())
                                && imageAsset(asset)))
                .next();
    }

    private static boolean imageAsset(Asset asset) {
        return "image".equalsIgnoreCase(asset.kind())
                || (StringUtils.hasText(asset.contentType())
                        && asset.contentType().toLowerCase(Locale.ROOT).startsWith("image/"));
    }

    private static ThumbnailPayload renderThumbnail(byte[] source, int width, String contentType) {
        try {
            var image = ImageIO.read(new ByteArrayInputStream(source));
            if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) {
                throw thumbnailUnsupported();
            }
            var format = StringUtils.hasText(contentType)
                    ? thumbnailFormat(contentType)
                    : detectedImageFormat(source);
            if (format == null) {
                return new ThumbnailPayload(source, normalizedImageContentType(contentType));
            }
            if (image.getWidth() <= width) {
                return new ThumbnailPayload(source, imageContentType(format));
            }
            var height = Math.max(
                    1, (int) Math.round(image.getHeight() * (width / (double) image.getWidth())));
            var resized = new BufferedImage(
                    width,
                    height,
                    "jpeg".equals(format) ? BufferedImage.TYPE_INT_RGB : BufferedImage.TYPE_INT_ARGB);
            var graphics = resized.createGraphics();
            try {
                graphics.setRenderingHint(
                        java.awt.RenderingHints.KEY_INTERPOLATION,
                        java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                graphics.setRenderingHint(
                        java.awt.RenderingHints.KEY_RENDERING,
                        java.awt.RenderingHints.VALUE_RENDER_QUALITY);
                graphics.drawImage(image, 0, 0, width, height, null);
            } finally {
                graphics.dispose();
            }
            var output = new ByteArrayOutputStream();
            if (!ImageIO.write(resized, format, output)) {
                return new ThumbnailPayload(source, normalizedImageContentType(contentType));
            }
            return new ThumbnailPayload(output.toByteArray(), imageContentType(format));
        } catch (IOException | RuntimeException error) {
            if (error instanceof ApiException apiException) {
                throw apiException;
            }
            throw thumbnailUnsupported();
        }
    }

    private static String thumbnailFormat(String contentType) {
        if (!StringUtils.hasText(contentType)) {
            return "png";
        }
        var normalized = contentType.toLowerCase(Locale.ROOT);
        if (normalized.contains("jpeg") || normalized.contains("jpg")) {
            return "jpeg";
        }
        if (normalized.contains("png")) {
            return "png";
        }
        if (normalized.contains("gif")) {
            return "gif";
        }
        if (normalized.contains("webp")) {
            return ImageIO.getImageWritersByFormatName("webp").hasNext() ? "webp" : null;
        }
        return null;
    }

    private static String imageContentType(String format) {
        return "jpeg".equals(format) ? "image/jpeg" : "image/" + format;
    }

    private static String detectedImageFormat(byte[] source) {
        try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(source))) {
            if (input == null) {
                return null;
            }
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return null;
            }
            return readers.next().getFormatName().toLowerCase(Locale.ROOT);
        } catch (IOException error) {
            return null;
        }
    }

    private static String normalizedImageContentType(String contentType) {
        return StringUtils.hasText(contentType) ? contentType : "image/png";
    }

    private static ApiException thumbnailUnsupported() {
        return new ApiException(
                HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                "work-thumbnail-unsupported",
                "作品封面不是可缩略的图片。");
    }

    private record ThumbnailPayload(byte[] bytes, String contentType) {}

    private static String truncate(String value) {
        return value.length() <= TITLE_MAX_LENGTH ? value : value.substring(0, TITLE_MAX_LENGTH);
    }

    private Instant now() {
        return clock.instant();
    }
}
