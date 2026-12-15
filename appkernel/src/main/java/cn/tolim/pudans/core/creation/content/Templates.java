package cn.tolim.pudans.core.creation.content;

import cn.tolim.pudans.contract.creation.CreationValues;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.contract.creation.Template;
import cn.tolim.pudans.contract.creation.dto.DraftCreateRequest;
import cn.tolim.pudans.contract.creation.dto.TemplateFeed;
import cn.tolim.pudans.contract.creation.dto.TemplateDraftRequest;
import cn.tolim.pudans.contract.creation.dto.TemplateOwnerUpdateRequest;
import cn.tolim.pudans.contract.creation.dto.TemplateReviewRequest;
import cn.tolim.pudans.contract.creation.dto.TemplateUpdateRequest;
import cn.tolim.pudans.core.creation.archive.Assets;
import cn.tolim.pudans.core.creation.provider.GenerationModelCatalog;
import cn.tolim.pudans.core.creation.provider.GenerationParameterSchema;
import cn.tolim.pudans.core.creation.task.GenerationTasks;
import cn.tolim.pudans.core.storage.StorageTransfer;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.creation.AssetRepository;
import cn.tolim.pudans.infra.r2dbc.creation.CreationCursor;
import cn.tolim.pudans.infra.r2dbc.creation.TemplateRepository;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
@RequiredArgsConstructor
public class Templates {

    private static final String EMPTY_STATE = "暂无公开模板。";

    private static final String ALL_EMPTY_STATE = "暂无模板。";

    private static final int TITLE_MAX_LENGTH = 512;

    private static final int REVIEW_NOTE_MAX_LENGTH = 2000;

    private static final int TEMPLATE_PREVIEW_CONCURRENCY = 8;

    private static final Set<String> TEMPLATE_STATUSES = Set.of(
            CreationValues.CONTENT_STATUS_DRAFT,
            CreationValues.CONTENT_STATUS_SUBMITTED,
            CreationValues.CONTENT_STATUS_APPROVED,
            CreationValues.CONTENT_STATUS_REJECTED,
            CreationValues.CONTENT_STATUS_PUBLISHED,
            CreationValues.CONTENT_STATUS_ARCHIVED);

    private static final Set<String> DIRECT_CREATE_MEDIA_TYPES = Set.of("image", "video");

    private static final Set<GenerationTask.Operation> IMAGE_TEMPLATE_OPERATIONS =
            Set.of(GenerationTask.Operation.TEXT, GenerationTask.Operation.EDIT);

    private static final Set<GenerationTask.Operation> VIDEO_TEMPLATE_OPERATIONS = Set.of(
            GenerationTask.Operation.TEXT,
            GenerationTask.Operation.REFERENCE,
            GenerationTask.Operation.FRAME,
            GenerationTask.Operation.EDIT,
            GenerationTask.Operation.MOTION,
            GenerationTask.Operation.CONTINUE);

    private static final Set<String> PUBLISH_VISIBILITIES =
            Set.of(CreationValues.VISIBILITY_PRIVATE, CreationValues.VISIBILITY_PUBLIC);

    private static final GeneratedResultGuard.Messages RESULT_MESSAGES =
            new GeneratedResultGuard.Messages(
                    "template-generation-not-succeeded",
                    "只有成功完成的生成记录可以创建模板。",
                    "template-generation-results-missing",
                    "生成记录尚未登记可用的结果资产。",
                    "template-result-asset-invalid",
                    "所选资产不是该生成记录的结果。",
                    "所选资产不是该生成记录的有效结果。");

    private final TemplateRepository templates;

    private final GenerationTasks generationTasks;

    private final Assets assets;

    private final ContentCategories categories;

    private final GenerationModelCatalog models;

    private final AssetRepository assetRepository;

    private final StorageTransfer storageTransfer;

    private Clock clock = Clock.systemUTC();

    // 公开模板流只返回已上架内容，并按发布时间游标翻页。
    public Mono<TemplateFeed> feed(
            RequestIdentity identity,
            String q,
            String categoryKey,
            String mediaType,
            String cursor,
            Integer requestedLimit) {
        return Mono.defer(() -> {
            var normalizedMediaType =
                    ContentMediaTypes.normalizeFilter(mediaType, "template-media-type-invalid");
            var limit = CreationCursor.limit(requestedLimit);
            var position = CreationCursor.decode(cursor, "template-cursor-invalid");
            return templates
                    .feed(
                            q,
                            ContentCategories.normalize(categoryKey),
                            normalizedMediaType,
                            position,
                            limit + 1)
                    .flatMap(fetched -> {
                        var publicItems = fetched.stream()
                                .filter(template -> ContentVisibility.isPublicPublished(
                                        template.status(),
                                        template.visibility(),
                                        template.publishedAt()))
                                .toList();
                        return Flux.fromIterable(publicItems)
                                .flatMapSequential(this::publicView, TEMPLATE_PREVIEW_CONCURRENCY)
                                .collectList()
                                .map(items -> page(
                                        items,
                                        fetched.size() > limit,
                                        limit,
                                        Template::publishedAt,
                                        EMPTY_STATE));
                    });
        });
    }

    // 管理端模板列表支持状态筛选，游标基于更新时间。
    public Mono<TemplateFeed> allFeed(
            String q,
            String categoryKey,
            String mediaType,
            String status,
            String cursor,
            Integer requestedLimit) {
        return Mono.defer(() -> {
            var normalizedMediaType =
                    ContentMediaTypes.normalizeFilter(mediaType, "template-media-type-invalid");
            var normalizedStatus = normalizeStatusFilter(status);
            var limit = CreationCursor.limit(requestedLimit);
            var position = CreationCursor.decode(cursor, "template-cursor-invalid");
            return templates
                    .allFeed(
                            q,
                            ContentCategories.normalize(categoryKey),
                            normalizedMediaType,
                            normalizedStatus,
                            position,
                            limit + 1)
                    .flatMap(fetched -> previewPage(
                            fetched, limit, Template::updatedAt, ALL_EMPTY_STATE));
        });
    }

    // 我的模板流按 owner 和空间隔离，避免跨工作区读取。
    public Mono<TemplateFeed> ownedFeed(
            RequestIdentity identity,
            String mediaType,
            String status,
            String cursor,
            Integer requestedLimit) {
        return Mono.defer(() -> {
            var normalizedMediaType =
                    ContentMediaTypes.normalizeFilter(mediaType, "template-media-type-invalid");
            var normalizedStatus = normalizeStatusFilter(status);
            var limit = CreationCursor.limit(requestedLimit);
            var position = CreationCursor.decode(cursor, "template-cursor-invalid");
            return templates
                    .ownedFeed(
                            identity.ownerId(),
                            identity.workspaceId(),
                            normalizedMediaType,
                            normalizedStatus,
                            position,
                            limit + 1)
                    .flatMap(fetched -> previewPage(
                            fetched, limit, Template::updatedAt, ALL_EMPTY_STATE));
        });
    }

    // 公开详情脱敏归属字段，私有模板仅归属者可见。
    public Mono<Template> view(RequestIdentity identity, UUID templateId) {
        return templates
                .findById(templateId)
                .filter(template -> ContentVisibility.isPublicPublished(
                                template.status(),
                                template.visibility(),
                                template.publishedAt())
                                && supportedTemplateMedia(template.mediaType())
                        || ContentVisibility.owns(
                                template.ownerId(), template.workspaceId(), identity))
                .flatMap(template -> ContentVisibility.owns(
                                template.ownerId(), template.workspaceId(), identity)
                        ? withPreviewMetadata(template)
                        : publicView(template))
                .switchIfEmpty(Mono.error(new ApiException(
                        HttpStatus.NOT_FOUND, "template-not-found", "模板不存在。")));
    }

    // 模板草稿只信任服务端生成记录和已登记的结果资产。
    public Mono<Template> draft(RequestIdentity identity, TemplateDraftRequest request) {
        return fromResult(
                identity,
                request,
                CreationValues.CONTENT_STATUS_DRAFT,
                CreationValues.VISIBILITY_PRIVATE);
    }

    // 发布模板时私有立即生效，公开由普通用户提交审核、管理员直接上架。
    public Mono<Template> publishFromResult(
            RequestIdentity identity, TemplateDraftRequest request, boolean admin) {
        return Mono.defer(() -> {
            var visibility = publishVisibility(request == null ? null : request.visibility());
            var directPublish = CreationValues.VISIBILITY_PRIVATE.equals(visibility) || admin;
            var status = directPublish
                    ? CreationValues.CONTENT_STATUS_PUBLISHED
                    : CreationValues.CONTENT_STATUS_SUBMITTED;
            return fromResult(identity, request, status, visibility);
        });
    }

    // 草稿与直接发布共用生成结果校验和模板构造。
    private Mono<Template> fromResult(
            RequestIdentity identity, TemplateDraftRequest request, String status, String visibility) {
        if (request == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "template-draft-body-required",
                    "模板草稿内容不能为空。"));
        }
        if (request.generationTaskId() == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "template-generation-task-required",
                    "必须选择一条已完成的生成记录。"));
        }
        if (request.resultAssetId() == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "template-result-asset-required",
                    "必须选择一个生成结果。"));
        }
        if (!org.springframework.util.StringUtils.hasText(request.title())) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "template-title-required", "模板标题不能为空。"));
        }
        var title = request.title().trim();
        if (title.length() > TITLE_MAX_LENGTH) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "template-title-too-long", "模板标题不能超过 512 个字符。"));
        }
        var categoryKey = ContentCategories.normalize(request.categoryKey());
        return categories
                .validate(categoryKey)
                .then(Mono.defer(() -> generationTasks.requireOwned(identity, request.generationTaskId())))
                .flatMap(task -> GeneratedResultGuard.require(
                                assets, identity, task, request.resultAssetId(), RESULT_MESSAGES)
                        .then(Mono.defer(() -> requireTemplateParameters(task)))
                        .flatMap(parameters -> templates.insert(draft(
                                identity,
                                task,
                                request,
                                title,
                                categoryKey,
                                parameters,
                                status,
                                visibility))));
    }

    // 直接创建模板只接受真实资产封面，不接受客户端推导的生成来源。
    public Mono<Template> create(RequestIdentity identity, DraftCreateRequest request) {
        return Mono.defer(() -> createDeferred(identity, request));
    }

    private Mono<Template> createDeferred(RequestIdentity identity, DraftCreateRequest request) {
        if (request == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "template-create-body-required",
                    "模板内容不能为空。"));
        }
        if (!StringUtils.hasText(request.title())) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "template-title-required", "模板标题不能为空。"));
        }
        var title = request.title().trim();
        if (title.length() > TITLE_MAX_LENGTH) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "template-title-too-long", "模板标题不能超过 512 个字符。"));
        }
        var mediaType = directMediaType(request.mediaType());
        var operation = templateOperation(mediaType, request.operation());
        var toolMode = templateToolMode(mediaType, operation.getCode(), request.toolMode());
        PreparedParameters parameters;
        try {
            parameters = prepareParameters(
                    mediaType, operation, request.parameterSchema(), request.settings());
        } catch (ApiException error) {
            return Mono.error(error);
        }
        if (!StringUtils.hasText(request.prompt())) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "template-prompt-required", "模板提示词不能为空。"));
        }
        var prompt = request.prompt().trim();
        if (request.coverAssetId() == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "template-cover-asset-required", "必须选择模板封面资产。"));
        }
        var categoryKey = ContentCategories.normalize(request.categoryKey());
        return categories
                .validate(categoryKey)
                .then(Mono.defer(() -> assets.require(identity, request.coverAssetId())))
                .flatMap(cover -> {
                    if (!mediaType.equals(cover.kind())) {
                        return Mono.error(new ApiException(
                                HttpStatus.BAD_REQUEST,
                                "template-cover-kind-mismatch",
                                "封面资产类型必须与模板媒体类型一致。"));
                    }
                    return templates.insert(create(
                            identity,
                            request,
                            title,
                            mediaType,
                            operation,
                            toolMode,
                            prompt,
                            categoryKey,
                            parameters));
                });
    }

    // 提交人和工作区必须同时匹配，跨归属统一隐藏。
    public Mono<Template> submit(RequestIdentity identity, UUID templateId) {
        return requireOwned(identity, templateId).flatMap(template -> {
            if (!submittableByOwner(template)) {
                return Mono.error(reviewConflict(
                        "template-not-draft", "只有草稿、已驳回或私有模板可以提交审核。"));
            }
            return templates.updateStatus(
                    template.id(),
                    template.status(),
                    CreationValues.CONTENT_STATUS_SUBMITTED,
                    CreationValues.VISIBILITY_PRIVATE,
                    null,
                    now())
                    .switchIfEmpty(Mono.error(reviewConflict(
                            "template-status-changed", "模板状态已变更，请刷新后重试。")));
        });
    }

    // 审核通过只改变审核状态，上架时才公开。
    public Mono<Template> approve(UUID templateId) {
        return require(templateId).flatMap(template -> {
            if (!CreationValues.CONTENT_STATUS_SUBMITTED.equals(template.status())) {
                return Mono.error(reviewConflict("template-not-submitted", "只有已提交模板可以审核。"));
            }
            return templates.updateStatus(
                    template.id(),
                    CreationValues.CONTENT_STATUS_SUBMITTED,
                    CreationValues.CONTENT_STATUS_APPROVED,
                    template.visibility(),
                    null,
                    now())
                    .switchIfEmpty(Mono.error(reviewConflict(
                            "template-status-changed", "模板状态已变更，请刷新后重试。")));
        });
    }

    // 快捷审核在一个原子更新中完成通过和上架，避免停在已通过未上架状态。
    public Mono<Template> approveAndPublish(UUID templateId) {
        return require(templateId).flatMap(template -> {
            if (!CreationValues.CONTENT_STATUS_SUBMITTED.equals(template.status())) {
                return Mono.error(reviewConflict("template-not-submitted", "只有已提交模板可以审核。"));
            }
            var now = now();
            return templates
                    .approveAndPublish(template.id(), now)
                    .switchIfEmpty(Mono.error(reviewConflict(
                            "template-status-changed", "模板状态已变更，请刷新后重试。")));
        });
    }

    // 审核拒绝模板保持私有，并把审核意见写入既有元数据。
    public Mono<Template> reject(UUID templateId, TemplateReviewRequest request) {
        var reviewNote = normalizeReviewNote(request == null ? null : request.reviewNote());
        if (reviewNote != null && reviewNote.length() > REVIEW_NOTE_MAX_LENGTH) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "template-review-note-too-long",
                    "审核意见不能超过 2000 个字符。"));
        }
        return require(templateId).flatMap(template -> {
            if (!CreationValues.CONTENT_STATUS_SUBMITTED.equals(template.status())) {
                return Mono.error(reviewConflict("template-not-submitted", "只有已提交模板可以审核。"));
            }
            return templates
                    .reject(template.id(), reviewNote, now())
                    .switchIfEmpty(Mono.error(
                            reviewConflict("template-not-submitted", "只有已提交模板可以审核。")));
        });
    }

    // 只有审核通过的模板允许上架。
    public Mono<Template> publish(UUID templateId) {
        return require(templateId).flatMap(template -> {
            if (!CreationValues.CONTENT_STATUS_APPROVED.equals(template.status())) {
                return Mono.error(reviewConflict("template-not-approved", "只有审核通过的模板可以上架。"));
            }
            var now = now();
            return templates.updateStatus(
                    template.id(),
                    CreationValues.CONTENT_STATUS_APPROVED,
                    CreationValues.CONTENT_STATUS_PUBLISHED,
                    CreationValues.VISIBILITY_PUBLIC,
                    now,
                    now)
                    .switchIfEmpty(Mono.error(reviewConflict(
                            "template-status-changed", "模板状态已变更，请刷新后重试。")));
        });
    }

    // 下架回到作者草稿，允许继续编辑并重新提交审核。
    public Mono<Template> unpublish(UUID templateId) {
        return require(templateId).flatMap(template -> {
            if (!CreationValues.CONTENT_STATUS_PUBLISHED.equals(template.status())) {
                return Mono.error(reviewConflict("template-not-published", "只有已上架模板可以下架。"));
            }
            return templates.updateStatus(
                    template.id(),
                    CreationValues.CONTENT_STATUS_PUBLISHED,
                    CreationValues.CONTENT_STATUS_DRAFT,
                    CreationValues.VISIBILITY_PRIVATE,
                    null,
                    now())
                    .switchIfEmpty(Mono.error(reviewConflict(
                            "template-status-changed", "模板状态已变更，请刷新后重试。")));
        });
    }

    // 公开上架的模板必须先下架，避免归档后仍暴露公开内容。
    public Mono<Template> archive(UUID templateId) {
        return require(templateId).flatMap(this::archive);
    }

    // 作者归档只校验本人的模板，避免复用管理端全局归档权限。
    public Mono<Template> archiveOwned(RequestIdentity identity, UUID templateId) {
        return requireOwned(identity, templateId).flatMap(this::archive);
    }

    // 换分类先校验分类存在，避免写入悬空 category_key。
    public Mono<Template> moveCategory(UUID templateId, String requestedCategoryKey) {
        var categoryKey = ContentCategories.normalize(requestedCategoryKey);
        if (categoryKey == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "content-category-required", "必须选择目标分类。"));
        }
        return categories
                .validate(categoryKey)
                .then(Mono.defer(() -> require(templateId)))
                .flatMap(template -> templates.updateCategory(template.id(), categoryKey, now()));
    }

    // 管理端编辑模板只改内容字段，审核与上下架仍走独立操作。
    public Mono<Template> update(UUID templateId, TemplateUpdateRequest request) {
        if (request == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "template-update-body-required",
                    "模板更新内容不能为空。"));
        }
        if (!org.springframework.util.StringUtils.hasText(request.title())) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "template-title-required", "模板标题不能为空。"));
        }
        var title = request.title().trim();
        if (title.length() > TITLE_MAX_LENGTH) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "template-title-too-long", "模板标题不能超过 512 个字符。"));
        }
        var prompt = request.prompt() == null ? null : request.prompt().trim();
        if (request.prompt() != null && prompt.isEmpty()) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "template-prompt-required", "模板提示词不能为空。"));
        }
        var categoryKey = ContentCategories.normalize(request.categoryKey());
        var validation = categoryKey == null
                ? Mono.<Void>empty()
                : categories.validate(categoryKey);
        return validation
                .then(Mono.defer(() -> require(templateId)))
                .flatMap(template -> {
                    if (!editableByAdministrator(template)) {
                        return Mono.error(reviewConflict(
                                "template-not-editable", "公开上架或归档中的模板不能编辑。"));
                    }
                    var operation = request.operation() == null
                            ? operationOf(template)
                            : templateOperation(template.mediaType(), request.operation());
                    var toolMode =
                            templateToolMode(template.mediaType(), operation.getCode(), request.toolMode());
                    var parameterSchema = request.parameterSchema() == null
                            ? template.parameterSchema()
                            : request.parameterSchema();
                    var settings = request.settings() == null ? template.settings() : request.settings();
                    PreparedParameters parameters;
                    try {
                        parameters = prepareParameters(
                                template.mediaType(), operation, parameterSchema, settings);
                    } catch (ApiException error) {
                        return Mono.error(error);
                    }
                    var owner = new RequestIdentity(template.ownerId(), template.workspaceId());
                    return validateCover(owner, template, request.coverAssetId(), true)
                            .map(coverAssetId -> new Template(
                                    template.id(),
                                    template.ownerId(),
                                    template.workspaceId(),
                                    template.name(),
                                    title,
                                    ContentText.normalizeNullable(request.description()),
                                    template.mediaType(),
                                    operation.getCode(),
                                    toolMode,
                                    categoryKey,
                                    prompt == null ? template.prompt() : prompt,
                                    parameters.settings(),
                                    parameters.schema(),
                                    coverAssetId.orElse(null),
                                    ContentText.normalizedTags(request.tags()),
                                    template.metadata(),
                                    template.status(),
                                    template.visibility(),
                                    template.publishedAt(),
                                    template.createdAt(),
                                    now()))
                            .flatMap(updated -> templates
                                    .updateContent(updated, updated.updatedAt())
                                    .switchIfEmpty(Mono.error(reviewConflict(
                                            "template-not-editable", "模板状态已变更，无法编辑。"))));
                });
    }

    // 作者只能编辑草稿、驳回或私有模板，且不能改变媒体类型和参数能力声明。
    public Mono<Template> editOwned(
            RequestIdentity identity, UUID templateId, TemplateOwnerUpdateRequest request) {
        if (request == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "template-edit-body-required",
                    "模板编辑内容不能为空。"));
        }
        var title = ContentText.normalizeNullable(request.title());
        if (request.title() != null && title == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "template-title-required", "模板标题不能为空。"));
        }
        if (title != null && title.length() > TITLE_MAX_LENGTH) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "template-title-too-long", "模板标题不能超过 512 个字符。"));
        }
        var prompt = StringUtils.hasText(request.prompt()) ? request.prompt().trim() : null;
        if (request.prompt() != null && prompt == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "template-prompt-required", "模板提示词不能为空。"));
        }
        var categoryKey = request.categoryKey() == null
                ? null
                : ContentCategories.normalize(request.categoryKey());
        var validation = request.categoryKey() == null || categoryKey == null
                ? Mono.<Void>empty()
                : categories.validate(categoryKey);
        return validation
                .then(Mono.defer(() -> requireOwned(identity, templateId)))
                .flatMap(template -> {
                    if (!editableByOwner(template)) {
                        return Mono.error(reviewConflict(
                                "template-not-editable", "只有草稿、已驳回或私有模板可以编辑。"));
                    }
                    var operation = request.operation() == null
                            ? operationOf(template)
                            : templateOperation(template.mediaType(), request.operation());
                    var toolMode =
                            templateToolMode(template.mediaType(), operation.getCode(), request.toolMode());
                    var settings = request.settings() == null ? template.settings() : request.settings();
                    PreparedParameters parameters;
                    try {
                        parameters = prepareParameters(
                                template.mediaType(), operation, template.parameterSchema(), settings);
                    } catch (ApiException error) {
                        return Mono.error(error);
                    }
                    return validateCover(identity, template, request.coverAssetId(), false)
                            .map(coverAssetId -> {
                                var updated = new Template(
                                        template.id(),
                                        template.ownerId(),
                                        template.workspaceId(),
                                        template.name(),
                                        title == null ? template.title() : title,
                                        request.description() == null
                                                ? template.description()
                                                : ContentText.normalizeNullable(request.description()),
                                        template.mediaType(),
                                        operation.getCode(),
                                        toolMode,
                                        request.categoryKey() == null
                                                ? template.categoryKey()
                                                : categoryKey,
                                        prompt == null ? template.prompt() : prompt,
                                        parameters.settings(),
                                        parameters.schema(),
                                        coverAssetId.orElse(null),
                                        request.tags() == null
                                                ? template.tags()
                                                : ContentText.normalizedTags(request.tags()),
                                        template.metadata(),
                                        template.status(),
                                        template.visibility(),
                                        template.publishedAt(),
                                        template.createdAt(),
                                        now());
                                return updated;
                            })
                            .flatMap(updated -> templates
                                    .updateOwnedContent(updated, updated.updatedAt())
                                    .switchIfEmpty(Mono.error(reviewConflict(
                                            "template-not-editable", "模板状态已变更，无法编辑。"))));
                });
    }

    // 前台模板操作要求同空间归属，越权按不存在处理。
    private Mono<Template> requireOwned(RequestIdentity identity, UUID templateId) {
        return templates
                .findById(templateId)
                .filter(template -> ContentVisibility.owns(
                        template.ownerId(), template.workspaceId(), identity))
                .switchIfEmpty(Mono.error(new ApiException(
                        HttpStatus.NOT_FOUND, "template-not-found", "模板不存在。")));
    }

    private Mono<Template> require(UUID templateId) {
        return templates
                .findById(templateId)
                .switchIfEmpty(Mono.error(new ApiException(
                        HttpStatus.NOT_FOUND, "template-not-found", "模板不存在。")));
    }

    private static ApiException reviewConflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }

    private static boolean editableByOwner(Template template) {
        return CreationValues.CONTENT_STATUS_DRAFT.equals(template.status())
                || CreationValues.CONTENT_STATUS_REJECTED.equals(template.status())
                || (CreationValues.VISIBILITY_PRIVATE.equals(template.visibility())
                        && (CreationValues.CONTENT_STATUS_APPROVED.equals(template.status())
                                || CreationValues.CONTENT_STATUS_PUBLISHED.equals(template.status())));
    }

    private static boolean editableByAdministrator(Template template) {
        return editableByOwner(template)
                || CreationValues.CONTENT_STATUS_SUBMITTED.equals(template.status());
    }

    private static boolean submittableByOwner(Template template) {
        return CreationValues.CONTENT_STATUS_DRAFT.equals(template.status())
                || CreationValues.CONTENT_STATUS_REJECTED.equals(template.status())
                || (CreationValues.VISIBILITY_PRIVATE.equals(template.visibility())
                        && (CreationValues.CONTENT_STATUS_APPROVED.equals(template.status())
                                || CreationValues.CONTENT_STATUS_PUBLISHED.equals(template.status())));
    }

    private static GenerationTask.Operation operationOf(Template template) {
        try {
            return GenerationTask.Operation.fromCode(template.operation());
        } catch (IllegalArgumentException ignored) {
            return GenerationTask.Operation.TEXT;
        }
    }

    // 模板只保留媒体类型允许的操作，并将工具模式收敛为前端 composer 的稳定标识。
    private static GenerationTask.Operation templateOperation(String mediaType, String requested) {
        if (!StringUtils.hasText(requested)) {
            return GenerationTask.Operation.TEXT;
        }
        GenerationTask.Operation operation;
        try {
            operation = GenerationTask.Operation.fromCode(requested.trim().toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "template-operation-invalid", "模板生成模式无效。");
        }
        if (!supportedTemplateOperation(mediaType, operation)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "template-operation-unsupported",
                    "模板生成模式与媒体类型不匹配。");
        }
        return operation;
    }

    private static String templateToolMode(String mediaType, String operation, String requested) {
        var canonical = "image".equals(mediaType) ? "default" : operation;
        if (!StringUtils.hasText(requested) || "default".equalsIgnoreCase(requested.trim())) {
            return canonical;
        }
        var normalized = requested.trim().toLowerCase(Locale.ROOT);
        if (!canonical.equals(normalized)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "template-tool-mode-invalid",
                    "模板工具模式必须与生成模式一致。");
        }
        return canonical;
    }

    private static boolean supportedTemplateMedia(String mediaType) {
        return DIRECT_CREATE_MEDIA_TYPES.contains(mediaType);
    }

    private static boolean supportedTemplateOperation(
            String mediaType, GenerationTask.Operation operation) {
        return "image".equals(mediaType)
                ? IMAGE_TEMPLATE_OPERATIONS.contains(operation)
                : "video".equals(mediaType) && VIDEO_TEMPLATE_OPERATIONS.contains(operation);
    }

    private static PreparedParameters prepareParameters(
            String mediaType,
            GenerationTask.Operation operation,
            Map<String, Object> parameterSchema,
            Map<String, Object> settings) {
        var schema = parameterSchema == null ? Map.<String, Object>of() : parameterSchema;
        var providedSettings = settings == null ? Map.<String, Object>of() : settings;
        if (schema.isEmpty()) {
            if (!providedSettings.isEmpty()) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "template-parameter-schema-required",
                        "模板包含生成参数时必须同时提供参数能力声明。");
            }
            return new PreparedParameters(Map.of(), Map.of());
        }
        GenerationParameterSchema.validateDefinition(schema);
        var schemaReader =
                GenerationParameterSchema.of(schema, GenerationTask.MediaType.fromCode(mediaType));
        return new PreparedParameters(schema, schemaReader.normalizeAndValidate(operation, providedSettings));
    }

    // 直接创建的媒体类型只允许图片与视频。
    private static String directMediaType(String mediaType) {
        if (!StringUtils.hasText(mediaType)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "template-media-type-invalid", "模板媒体类型必须为图片或视频。");
        }
        var normalized = mediaType.trim().toLowerCase(Locale.ROOT);
        if (!DIRECT_CREATE_MEDIA_TYPES.contains(normalized)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "template-media-type-invalid", "模板媒体类型必须为图片或视频。");
        }
        return normalized;
    }

    // 未提交封面时保留原资产，提交后必须仍是同类型有效资产。
    private Mono<Optional<UUID>> validateCover(
            RequestIdentity identity,
            Template template,
            UUID requestedCoverAssetId,
            boolean anyOwner) {
        if (requestedCoverAssetId == null) {
            return Mono.just(Optional.ofNullable(template.coverAssetId()));
        }
        var coverMono = anyOwner
                ? assets.requireAny(requestedCoverAssetId)
                : assets.require(identity, requestedCoverAssetId);
        return coverMono
                .flatMap(cover -> template.mediaType().equals(cover.kind())
                        ? Mono.just(Optional.of(requestedCoverAssetId))
                        : Mono.error(new ApiException(
                                HttpStatus.BAD_REQUEST,
                                "template-cover-kind-mismatch",
                                "封面资产类型必须与模板媒体类型一致。")));
    }

    // 管理端与作者归档共用同一状态机，只保留归属校验差异。
    private Mono<Template> archive(Template template) {
        if (CreationValues.CONTENT_STATUS_PUBLISHED.equals(template.status())
                && !isPrivatelyPublished(template.status(), template.visibility())) {
            return Mono.error(
                    reviewConflict("template-published-archive-conflict", "请先下架模板再归档。"));
        }
        if (CreationValues.CONTENT_STATUS_ARCHIVED.equals(template.status())) {
            return Mono.error(reviewConflict("template-already-archived", "模板已经归档。"));
        }
        return templates.updateStatus(
                template.id(),
                template.status(),
                CreationValues.CONTENT_STATUS_ARCHIVED,
                CreationValues.VISIBILITY_PRIVATE,
                null,
                now())
                .switchIfEmpty(Mono.error(reviewConflict(
                        "template-status-changed", "模板状态已变更，请刷新后重试。")));
    }

    // 审核意见去空白，空串按未填写处理。
    private static String normalizeReviewNote(String reviewNote) {
        return org.springframework.util.StringUtils.hasText(reviewNote) ? reviewNote.trim() : null;
    }

    // 空值表示不筛选，非法状态直接报错避免静默全量。
    private static String normalizeStatusFilter(String status) {
        if (!org.springframework.util.StringUtils.hasText(status)) {
            return null;
        }
        var normalized = status.trim().toLowerCase(Locale.ROOT);
        if (!TEMPLATE_STATUSES.contains(normalized)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "template-status-invalid", "模板状态无效。");
        }
        return normalized;
    }

    // 排序时间由调用方提供，游标必须与排序字段保持一致。
    private TemplateFeed page(
            List<Template> candidates,
            boolean hasMore,
            int limit,
            Function<Template, Instant> sortTime,
            String emptyState) {
        var items = candidates.size() > limit ? candidates.subList(0, limit) : candidates;
        var nextCursor = hasMore && !items.isEmpty()
                ? CreationCursor.encode(sortTime.apply(items.getLast()), items.getLast().id())
                : null;
        return new TemplateFeed(
                List.copyOf(items),
                nextCursor,
                limit,
                items.isEmpty() ? emptyState : null,
                now());
    }

    // 归属者列表保留内部元数据，同时补充签名后的封面预览。
    private Mono<TemplateFeed> previewPage(
            List<Template> fetched,
            int limit,
            Function<Template, Instant> sortTime,
            String emptyState) {
        var hasMore = fetched.size() > limit;
        var candidates = hasMore ? fetched.subList(0, limit) : fetched;
        return Flux.fromIterable(candidates)
                .flatMapSequential(this::withPreviewMetadata, TEMPLATE_PREVIEW_CONCURRENCY)
                .collectList()
                .map(items -> page(items, hasMore, limit, sortTime, emptyState));
    }

    // 公开视图抹除归属与内部元数据，仅保留安全的模型标识并补充封面预览。
    private Mono<Template> publicView(Template template) {
        return coverPreviewMetadata(template).map(preview -> {
            var metadata = new LinkedHashMap<String, Object>();
            var modelId = template.metadata().get("modelId");
            if (modelId instanceof String value && StringUtils.hasText(value)) {
                metadata.put("modelId", value);
            }
            var source = template.metadata().get("source");
            if (source instanceof String value && StringUtils.hasText(value)) {
                metadata.put("source", value);
            }
            metadata.putAll(preview);
            return copyTemplate(template, null, null, Map.copyOf(metadata));
        });
    }

    // 归属者视图保留内部元数据，并合并签名后的封面预览。
    private Mono<Template> withPreviewMetadata(Template template) {
        return coverPreviewMetadata(template).map(preview -> {
            if (preview.isEmpty()) {
                return template;
            }
            var metadata = new LinkedHashMap<String, Object>(template.metadata());
            metadata.putAll(preview);
            return copyTemplate(
                    template,
                    template.ownerId(),
                    template.workspaceId(),
                    Map.copyOf(metadata));
        });
    }

    private static Template copyTemplate(
            Template template,
            String ownerId,
            String workspaceId,
            Map<String, Object> metadata) {
        return new Template(
                template.id(),
                ownerId,
                workspaceId,
                template.name(),
                template.title(),
                template.description(),
                template.mediaType(),
                template.operation(),
                template.toolMode(),
                template.categoryKey(),
                template.prompt(),
                template.settings(),
                template.parameterSchema(),
                template.coverAssetId(),
                template.tags(),
                metadata,
                template.status(),
                template.visibility(),
                template.publishedAt(),
                template.createdAt(),
                template.updatedAt(),
                template.usageCount());
    }

    // 封面预览只从有效资产签名生成，失败时不影响模板列表。
    private Mono<Map<String, Object>> coverPreviewMetadata(Template template) {
        if (template.coverAssetId() == null) {
            return Mono.just(Map.of());
        }
        return assetRepository
                .findById(template.coverAssetId())
                .flatMap(asset -> {
                    if (!StringUtils.hasText(asset.storageFileId())) {
                        return Mono.<Map<String, Object>>just(Map.of());
                    }
                    return storageTransfer
                            .downloadUrl(asset.storageFileId(), null)
                            .map(url -> previewEntry(asset.kind(), url.url()))
                            .onErrorResume(error -> Mono.<Map<String, Object>>empty())
                            .defaultIfEmpty(Map.of());
                })
                .onErrorResume(error -> Mono.<Map<String, Object>>empty())
                .defaultIfEmpty(Map.of());
    }

    private static Map<String, Object> previewEntry(String kind, String url) {
        if (!StringUtils.hasText(kind) || !StringUtils.hasText(url)) {
            return Map.of();
        }
        return switch (kind) {
            case "image" -> Map.of("previewUrl", url);
            case "video" -> Map.of("previewVideoUrl", url);
            default -> Map.of();
        };
    }

    private static boolean isPrivatelyPublished(String status, String visibility) {
        return CreationValues.CONTENT_STATUS_PUBLISHED.equals(status)
                && CreationValues.VISIBILITY_PRIVATE.equals(visibility);
    }

    // 音频模板当前没有前端使用链路，从源头拒绝以免产生不可用模板。
    private Mono<PreparedParameters> requireTemplateParameters(GenerationTask task) {
        if (!supportedTemplateMedia(task.mediaType().getCode())) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "template-media-type-unsupported",
                    "模板暂不支持音频生成结果，请改用图片或视频生成结果创建模板。"));
        }
        if (!supportedTemplateOperation(task.mediaType().getCode(), task.operation())) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "template-operation-unsupported",
                    "模板暂不支持该生成模式，请使用图片或视频模板支持的生成模式。"));
        }
        return models.parameterSchema(task.modelId())
                .filter(schema -> !schema.isEmpty())
                .switchIfEmpty(Mono.error(reviewConflict(
                        "template-model-capability-unavailable",
                        "生成记录所用模型缺少参数能力声明，无法创建模板。")))
                .flatMap(schema -> {
                    var schemaReader = GenerationParameterSchema.of(schema, task.mediaType());
                    if (!schemaReader.supportedModes().contains(task.operation())) {
                        return Mono.error(reviewConflict(
                                "template-model-mode-unsupported",
                                "生成记录所用模型不支持该生成模式，无法创建模板。"));
                    }
                    return Mono.just(new PreparedParameters(
                            schema, schemaReader.normalizeAndValidate(task.operation(), task.settings())));
                });
    }

    // 模板从生成结果创建，状态和可见性由发布范围决定。
    private Template draft(
            RequestIdentity identity,
            GenerationTask task,
            TemplateDraftRequest request,
            String title,
            String categoryKey,
            PreparedParameters parameters,
            String status,
            String visibility) {
        var now = now();
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("source", "generation");
        metadata.put("generationTaskId", task.id().toString());
        metadata.put("resultAssetId", request.resultAssetId().toString());
        metadata.put("modelId", task.modelId().toString());
        return new Template(
                UUID.randomUUID(),
                identity.ownerId(),
                identity.workspaceId(),
                "template-" + UUID.randomUUID(),
                title,
                request.description(),
                task.mediaType().getCode(),
                task.operation().getCode(),
                templateToolMode(task.mediaType().getCode(), task.operation().getCode(), null),
                categoryKey,
                task.prompt(),
                parameters.settings(),
                parameters.schema(),
                request.resultAssetId(),
                ContentText.normalizedTags(request.tags()),
                Map.copyOf(metadata),
                status,
                visibility,
                CreationValues.CONTENT_STATUS_PUBLISHED.equals(status) ? now : null,
                now,
                now);
    }

    // 空值默认私有，只接受 private 和 public。
    private static String publishVisibility(String visibility) {
        if (!StringUtils.hasText(visibility)) {
            return CreationValues.VISIBILITY_PRIVATE;
        }
        var normalized = visibility.trim().toLowerCase(Locale.ROOT);
        if (!PUBLISH_VISIBILITIES.contains(normalized)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "template-visibility-invalid",
                    "模板发布范围必须为私有或公开。");
        }
        return normalized;
    }

    // 直接创建不写入生成来源，元数据保持为空。
    private Template create(
            RequestIdentity identity,
            DraftCreateRequest request,
            String title,
            String mediaType,
            GenerationTask.Operation operation,
            String toolMode,
            String prompt,
            String categoryKey,
            PreparedParameters parameters) {
        var now = now();
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("source", "direct");
        return new Template(
                UUID.randomUUID(),
                identity.ownerId(),
                identity.workspaceId(),
                "template-" + UUID.randomUUID(),
                title,
                ContentText.normalizeNullable(request.description()),
                mediaType,
                operation.getCode(),
                toolMode,
                categoryKey,
                prompt,
                parameters.settings(),
                parameters.schema(),
                request.coverAssetId(),
                ContentText.normalizedTags(request.tags()),
                Map.copyOf(metadata),
                CreationValues.CONTENT_STATUS_DRAFT,
                CreationValues.VISIBILITY_PRIVATE,
                null,
                now,
                now);
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    private Instant now() {
        return clock.instant();
    }

    private record PreparedParameters(Map<String, Object> schema, Map<String, Object> settings) {}
}
