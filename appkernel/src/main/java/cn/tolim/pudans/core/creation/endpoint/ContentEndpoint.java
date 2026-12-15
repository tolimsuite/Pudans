package cn.tolim.pudans.core.creation.endpoint;

import static org.springdoc.core.fn.builders.apiresponse.Builder.responseBuilder;
import static org.springdoc.core.fn.builders.content.Builder.contentBuilder;
import static org.springdoc.core.fn.builders.parameter.Builder.parameterBuilder;
import static org.springdoc.core.fn.builders.requestbody.Builder.requestBodyBuilder;
import static org.springdoc.core.fn.builders.schema.Builder.schemaBuilder;

import cn.tolim.pudans.contract.creation.Template;
import cn.tolim.pudans.contract.creation.Work;
import cn.tolim.pudans.contract.creation.dto.ContentCategoryRequest;
import cn.tolim.pudans.contract.creation.dto.DraftCreateRequest;
import cn.tolim.pudans.contract.creation.dto.TemplateDraftRequest;
import cn.tolim.pudans.contract.creation.dto.TemplateFeed;
import cn.tolim.pudans.contract.creation.dto.TemplateOwnerUpdateRequest;
import cn.tolim.pudans.contract.creation.dto.TemplateReviewRequest;
import cn.tolim.pudans.contract.creation.dto.TemplateUpdateRequest;
import cn.tolim.pudans.contract.creation.dto.WorkInteractionRequest;
import cn.tolim.pudans.contract.creation.dto.WorkPublishRequest;
import cn.tolim.pudans.contract.creation.dto.WorkPage;
import cn.tolim.pudans.contract.creation.dto.WorkRenameRequest;
import cn.tolim.pudans.contract.creation.dto.WorkReportRequest;
import cn.tolim.pudans.core.creation.archive.AssetCatalog;
import cn.tolim.pudans.core.creation.content.ContentCategories;
import cn.tolim.pudans.core.creation.content.Templates;
import cn.tolim.pudans.core.creation.content.Works;
import cn.tolim.pudans.core.rbac.BuiltinEntities;
import cn.tolim.pudans.core.rbac.permission.UiPermissions;
import cn.tolim.pudans.extension.contract.endpoint.CustomEndpoint;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.utils.ReactiveRequestIdentity;
import cn.tolim.pudans.security.authorization.AuthorityUtils;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import java.util.Collection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springdoc.webflux.core.fn.SpringdocRouteBuilder;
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
public class ContentEndpoint implements CustomEndpoint {

    private static final String TAG = "CreationContentV1alpha1";

    private final Works works;

    private final Templates templates;

    private final AssetCatalog catalog;

    private final ReactiveRequestIdentity identity;

    private final CreationAudit audits;

    private final UiPermissions uiPermissions;

    // 路由声明覆盖作品与模板的浏览、审核和互动全流程。
    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return SpringdocRouteBuilder.route()
                .GET("/catalogs/-/explore", this::exploreCatalog, builder -> builder.operationId("getExploreCatalog")
                        .description("Get the catalog_entries-backed explore categories and filters.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("200").description("Explore catalog")))
                .GET("/explore/-/feed", this::exploreFeed, builder -> builder.operationId("getExploreFeed")
                        .description(
                                "List public creation media from works that their authors "
                                        + "explicitly published. Only media attached to a "
                                        + "published, public, non-archived, non-deleted work is "
                                        + "returned; drafts, in-progress, failed, cancelled and "
                                        + "process assets without a published work are excluded. "
                                        + "Supports all, image, video and audio tabs with cursor "
                                        + "pagination and server-side ordering.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("mediaType")
                                .required(false)
                                .description("Media type filter: ALL (default), VIDEO, IMAGE or AUDIO. "
                                        + "Matching is case-insensitive.")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("sort")
                                .required(false)
                                .description("Sort order: latest (default).")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("cursor")
                                .required(false)
                                .description("Opaque cursor from nextCursor for the next page.")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("limit")
                                .required(false)
                                .description("Maximum number of items (1-100, default 20).")
                                .implementation(Integer.class))
                        .response(responseBuilder().responseCode("200").description("Explore feed")))
                .GET("/explore/-/mine", this::myExploreFeed, builder -> builder.operationId("listMyExploreFeed")
                        .description(
                                "List the creation feed owned by the current identity and workspace, "
                                        + "including drafts, in-progress, failed, cancelled and completed assets. "
                                        + "Ownership is always resolved from the authenticated request.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("mediaType")
                                .required(false)
                                .description("Media type filter: ALL (default), VIDEO, IMAGE or AUDIO. "
                                        + "Matching is case-insensitive.")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("sort")
                                .required(false)
                                .description("Sort order: latest (default).")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("cursor")
                                .required(false)
                                .description("Opaque cursor from nextCursor for the next page.")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("limit")
                                .required(false)
                                .description("Maximum number of items (1-100, default 20).")
                                .implementation(Integer.class))
                        .response(responseBuilder().responseCode("200").description("Owned creation feed")))
                .GET("/works/-/all", this::allWorks, builder -> builder.operationId("listAllWorks")
                        .description("List all works with cursor pagination for administration.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("200").description("Work feed")))
                .GET("/works/-/mine", this::myWorks, builder -> builder.operationId("listMyWorks")
                        .description("List published public works owned by the current identity and workspace.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("q")
                                .required(false)
                                .description("Search title or description.")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("cursor")
                                .required(false)
                                .description("Opaque cursor from nextCursor.")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("limit")
                                .required(false)
                                .description("Maximum number of items (1-100, default 20).")
                                .implementation(Integer.class))
                        .response(responseBuilder().implementation(WorkPage.class)))
                .POST("/works/-/self-publish", this::selfPublishWork, builder -> builder
                        .operationId("selfPublishWork")
                        .description("Publish a succeeded generation result as a public work owned by the current identity.")
                        .tag(TAG)
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder().implementation(WorkPublishRequest.class))))
                        .response(responseBuilder()
                                .responseCode("201")
                                .description("Published work")
                                .implementation(Work.class)))
                .PUT("/works/{name}/-/title", this::renameWork, builder -> builder.operationId("renameWork")
                        .description("Rename a work owned by the current identity.")
                        .tag(TAG)
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder().implementation(WorkRenameRequest.class))))
                        .response(responseBuilder().implementation(Work.class)))
                .DELETE("/works/{name}/-/self", this::deleteOwnWork, builder -> builder
                        .operationId("deleteOwnWork")
                        .description("Soft delete a work owned by the current identity.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("204").description("Work deleted")))
                .POST("/works/{name}/-/unpublish", this::unpublishOwnWork, builder -> builder
                        .operationId("unpublishOwnWork")
                        .description("Unpublish a published work owned by the current identity.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(Work.class)))
                .GET("/works/{name}/view", this::viewWork, builder -> builder.operationId("viewWork")
                        .description("View a public published work or a work owned by the current identity.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(Work.class)))
                .GET("/works/{name}/thumbnail", this::workThumbnail, builder -> builder
                        .operationId("getWorkThumbnail")
                        .description("Get a downscaled image thumbnail for a visible work cover.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("w")
                                .required(false)
                                .description("Thumbnail width in pixels (64-1024, default 480).")
                                .implementation(Integer.class))
                        .response(responseBuilder().responseCode("200").description("Work thumbnail")))
                .POST("/works/{name}/approve", this::approveWork, builder -> builder.operationId("approveWork")
                        .description("Approve a work for publication.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(Work.class)))
                .POST("/works/{name}/reject", this::rejectWork, builder -> builder.operationId("rejectWork")
                        .description("Reject a work during content review.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(Work.class)))
                .POST("/works/{name}/publish", this::publishWork, builder -> builder.operationId("publishWork")
                        .description("Publish an approved work.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(Work.class)))
                .POST("/works/{name}/unpublish", this::unpublishWork, builder -> builder.operationId("unpublishWork")
                        .description("Unpublish a published work.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(Work.class)))
                .POST("/works/{name}/archive", this::archiveWork, builder -> builder.operationId("archiveWork")
                        .description("Archive a work that is not published.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(Work.class)))
                .DELETE("/works/{name}", this::deleteWork, builder -> builder.operationId("deleteWork")
                        .description("Soft delete a work and remove it from every read path.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("204").description("Work deleted")))
                .PUT("/works/{name}/category", this::moveWorkCategory, builder -> builder
                        .operationId("moveWorkCategory")
                        .description("Move a work to an active content category.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(Work.class)))
                .GET("/works/{name}/play", this::playWork, builder -> builder.operationId("playWork")
                        .description("Resolve a real storage download URL for the work primary asset.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("200").description("Work playback URL")))
                .GET("/works/{name}/related", this::relatedWorks, builder -> builder.operationId("relatedWorks")
                        .description("List public works related by creator, template or activity.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("200").description("Related works")))
                .POST("/works/{name}/-/like", this::likeWork, builder -> builder.operationId("likeWork")
                        .description("Set or toggle an idempotent work like.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("200").description("Like state")))
                .POST("/works/{name}/-/favorite", this::favoriteWork, builder -> builder.operationId("favoriteWork")
                        .description("Set or toggle an idempotent work favorite.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("200").description("Favorite state")))
                .POST("/works/{name}/-/share", this::shareWork, builder -> builder.operationId("shareWork")
                        .description("Record a work share and return the real share count.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("200").description("Share count")))
                .POST("/works/{name}/-/report", this::reportWork, builder -> builder.operationId("reportWork")
                        .description("Record a work report without fabricating a moderation decision.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("200").description("Recorded report")))
                .GET("/templates/-/feed", this::templateFeed, builder -> builder.operationId("getTemplateFeed")
                        .description("List published public templates with cursor pagination.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("q")
                                .required(false)
                                .description("Case-insensitive search over the template title and summary.")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("category")
                                .required(false)
                                .description("Template category key from the template catalog.")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("mediaType")
                                .required(false)
                                .description("Media type filter: ALL (default), VIDEO or IMAGE. "
                                        + "Matching is case-insensitive.")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("cursor")
                                .required(false)
                                .description("Opaque cursor from nextCursor for the next page.")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("limit")
                                .required(false)
                                .description("Maximum number of items (1-100, default 20).")
                                .implementation(Integer.class))
                        .response(responseBuilder().responseCode("200").implementation(TemplateFeed.class)))
                .GET("/templates/-/mine", this::ownedTemplates, builder -> builder.operationId("listOwnedTemplates")
                        .description("List templates owned by the current identity with cursor pagination.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("mediaType")
                                .required(false)
                                .description("Media type filter: ALL (default), VIDEO or IMAGE. "
                                        + "Matching is case-insensitive.")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("status")
                                .required(false)
                                .description("Review status filter: draft, submitted, approved, "
                                        + "rejected, published or archived. Omit for all statuses.")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("cursor")
                                .required(false)
                                .description("Opaque cursor from nextCursor for the next page.")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("limit")
                                .required(false)
                                .description("Maximum number of items (1-100, default 20).")
                                .implementation(Integer.class))
                        .response(responseBuilder().responseCode("200").implementation(TemplateFeed.class)))
                .GET("/templates/-/all", this::allTemplates, builder -> builder.operationId("listAllTemplates")
                        .description("List all templates with cursor pagination for administration.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("q")
                                .required(false)
                                .description("Case-insensitive search over the template title and summary.")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("category")
                                .required(false)
                                .description("Template category key from the template catalog.")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("mediaType")
                                .required(false)
                                .description("Media type filter: ALL (default), VIDEO or IMAGE. "
                                        + "Matching is case-insensitive.")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("status")
                                .required(false)
                                .description("Review status filter: draft, submitted, approved, "
                                        + "rejected, published or archived. Omit for all statuses.")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("cursor")
                                .required(false)
                                .description("Opaque cursor from nextCursor for the next page.")
                                .implementation(String.class))
                        .parameter(parameterBuilder()
                                .in(ParameterIn.QUERY)
                                .name("limit")
                                .required(false)
                                .description("Maximum number of items (1-100, default 20).")
                                .implementation(Integer.class))
                        .response(responseBuilder().responseCode("200").implementation(TemplateFeed.class)))
                .GET("/templates/{name}/view", this::viewTemplate, builder -> builder.operationId("viewTemplate")
                        .description("View a public published template or a template owned by the current identity.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .in(ParameterIn.PATH)
                                .name("name")
                                .required(true)
                                .implementation(String.class))
                        .response(responseBuilder().responseCode("200").implementation(Template.class)))
                .POST("/templates/-/draft", this::createTemplateDraft, builder -> builder
                        .operationId("createTemplateDraft")
                        .description("Create a private template draft from an owned succeeded generation result.")
                        .tag(TAG)
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder().implementation(TemplateDraftRequest.class))))
                        .response(responseBuilder().responseCode("201").implementation(Template.class)))
                .POST("/templates/-/publish", this::publishTemplateFromResult, builder -> builder
                        .operationId("publishTemplateFromResult")
                        .description("Publish a template from an owned succeeded generation result.")
                        .tag(TAG)
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder().implementation(TemplateDraftRequest.class))))
                        .response(responseBuilder().responseCode("201").implementation(Template.class)))
                .POST("/templates", this::createTemplate, builder -> builder
                        .operationId("createTemplate")
                        .description("Create a private template draft from real content fields and an owned cover.")
                        .tag(TAG)
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder().implementation(DraftCreateRequest.class))))
                        .response(responseBuilder().responseCode("201").implementation(Template.class)))
                .POST("/templates/{name}/edit", this::editOwnedTemplate, builder -> builder
                        .operationId("editOwnedTemplate")
                        .description("Edit an owned draft, rejected or private template.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .in(ParameterIn.PATH)
                                .name("name")
                                .required(true)
                                .implementation(String.class))
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder().implementation(TemplateOwnerUpdateRequest.class))))
                        .response(responseBuilder().implementation(Template.class)))
                .POST("/templates/{name}/self-archive", this::archiveOwnedTemplate, builder -> builder
                        .operationId("archiveOwnedTemplate")
                        .description("Archive a non-published template owned by the current identity.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .in(ParameterIn.PATH)
                                .name("name")
                                .required(true)
                                .implementation(String.class))
                        .response(responseBuilder().implementation(Template.class)))
                .POST("/templates/{name}/submit", this::submitTemplate, builder -> builder
                        .operationId("submitTemplate")
                        .description("Submit an owned draft, rejected or private template for review.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .in(ParameterIn.PATH)
                                .name("name")
                                .required(true)
                                .implementation(String.class))
                        .response(responseBuilder().implementation(Template.class)))
                .POST("/templates/{name}/archive", this::archiveTemplate, builder -> builder
                        .operationId("archiveTemplate")
                        .description("Archive a template that is not published.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .in(ParameterIn.PATH)
                                .name("name")
                                .required(true)
                                .implementation(String.class))
                        .response(responseBuilder().implementation(Template.class)))
                .PUT("/templates/{name}/category", this::moveTemplateCategory, builder -> builder
                        .operationId("moveTemplateCategory")
                        .description("Move a template to an active content category.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .in(ParameterIn.PATH)
                                .name("name")
                                .required(true)
                                .implementation(String.class))
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder().implementation(ContentCategoryRequest.class))))
                        .response(responseBuilder().implementation(Template.class)))
                .PUT("/templates/{name}", this::updateTemplate, builder -> builder
                        .operationId("updateTemplate")
                        .description("Update template content that is not publicly published or archived.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .in(ParameterIn.PATH)
                                .name("name")
                                .required(true)
                                .implementation(String.class))
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder().implementation(TemplateUpdateRequest.class))))
                        .response(responseBuilder().implementation(Template.class)))
                .POST("/templates/{name}/approve", this::approveTemplate, builder -> builder
                        .operationId("approveTemplate")
                        .description("Approve a template for publication.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .in(ParameterIn.PATH)
                                .name("name")
                                .required(true)
                                .implementation(String.class))
                        .response(responseBuilder().implementation(Template.class)))
                .POST("/templates/{name}/approve-publish", this::approveAndPublishTemplate, builder -> builder
                        .operationId("approveAndPublishTemplate")
                        .description("Approve and publish a submitted template in one atomic operation.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .in(ParameterIn.PATH)
                                .name("name")
                                .required(true)
                                .implementation(String.class))
                        .response(responseBuilder().implementation(Template.class)))
                .POST("/templates/{name}/reject", this::rejectTemplate, builder -> builder
                        .operationId("rejectTemplate")
                        .description("Reject a template during content review.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .in(ParameterIn.PATH)
                                .name("name")
                                .required(true)
                                .implementation(String.class))
                        .requestBody(requestBodyBuilder()
                                .required(false)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder().implementation(TemplateReviewRequest.class))))
                        .response(responseBuilder().implementation(Template.class)))
                .POST("/templates/{name}/publish", this::publishTemplate, builder -> builder
                        .operationId("publishTemplate")
                        .description("Publish an approved template.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .in(ParameterIn.PATH)
                                .name("name")
                                .required(true)
                                .implementation(String.class))
                        .response(responseBuilder().implementation(Template.class)))
                .POST("/templates/{name}/unpublish", this::unpublishTemplate, builder -> builder
                        .operationId("unpublishTemplate")
                        .description("Unpublish a published template and return it to an editable private draft.")
                        .tag(TAG)
                        .parameter(parameterBuilder()
                                .in(ParameterIn.PATH)
                                .name("name")
                                .required(true)
                                .implementation(String.class))
                        .response(responseBuilder().implementation(Template.class)))
                .build();
    }

    private Mono<ServerResponse> exploreCatalog(ServerRequest request) {
        return identity
                .resolve(request)
                .flatMap(ignored -> catalog.explore())
                .flatMap(view -> ServerResponse.ok().bodyValue(view));
    }

    // 公开探索只展示已发布公开作品。
    private Mono<ServerResponse> exploreFeed(ServerRequest request) {
        var mediaType = query(request, "mediaType");
        var sort = query(request, "sort");
        var cursor = query(request, "cursor");
        var limit = integerQuery(request, "limit");
        return identity
                .resolveOptional(request)
                .flatMap(owner -> works.exploreFeed(owner, mediaType, sort, cursor, limit))
                .switchIfEmpty(Mono.defer(
                        () -> works.exploreFeed(mediaType, sort, cursor, limit)))
                .flatMap(feed -> ServerResponse.ok().bodyValue(feed));
    }

    // 我的探索包含本人草稿与私有内容。
    private Mono<ServerResponse> myExploreFeed(ServerRequest request) {
        return identity
                .resolve(request)
                .flatMap(owner -> works.ownedFeed(
                        owner,
                        query(request, "mediaType"),
                        query(request, "sort"),
                        query(request, "cursor"),
                        integerQuery(request, "limit")))
                .flatMap(feed -> ServerResponse.ok().bodyValue(feed));
    }

    // 我的作品只按当前身份返回已发布公开内容。
    private Mono<ServerResponse> myWorks(ServerRequest request) {
        return identity
                .resolve(request)
                .flatMap(owner -> works.ownedPublishedFeed(
                        owner,
                        query(request, "q"),
                        query(request, "cursor"),
                        integerQuery(request, "limit")))
                .flatMap(page -> ServerResponse.ok().bodyValue(page));
    }

    // 全部作品支持模板、活动、作者与分类组合筛选。
    private Mono<ServerResponse> allWorks(ServerRequest request) {
        return works
                .allFeed(
                        query(request, "q"),
                        uuidQuery(request, "templateId", "explore-template-invalid"),
                        uuidQuery(request, "activityId", "explore-activity-invalid"),
                        query(request, "creator"),
                        query(request, "category"),
                        query(request, "cursor"),
                        integerQuery(request, "limit"))
                .flatMap(feed -> ServerResponse.ok().bodyValue(feed));
    }

    private Mono<ServerResponse> viewWork(ServerRequest request) {
        var workId = uuidPath(request, "work-not-found", "作品不存在。");
        return identity
                .resolve(request)
                .flatMap(owner -> works.view(owner, workId))
                .flatMap(detail -> ServerResponse.ok().bodyValue(detail));
    }

    // 缩略图允许公开作品匿名读取，私有作品仍按当前身份校验。
    private Mono<ServerResponse> workThumbnail(ServerRequest request) {
        var workId = uuidPath(request, "work-not-found", "作品不存在。");
        var width = integerQuery(request, "w");
        return identity
                .resolveOptional(request)
                .flatMap(owner -> works.thumbnail(owner, workId, width))
                .switchIfEmpty(Mono.defer(() -> works.thumbnail(null, workId, width)))
                .flatMap(thumbnail -> ServerResponse.ok()
                        .contentType(MediaType.parseMediaType(thumbnail.contentType()))
                        .header(
                                "Cache-Control",
                                thumbnail.publicCache()
                                        ? "public, max-age=86400, immutable"
                                        : "private, no-store")
                        .header("Content-Length", Integer.toString(thumbnail.bytes().length))
                        .bodyValue(thumbnail.bytes()));
    }

    // 审核通过只改状态，上架由单独接口触发。
    private Mono<ServerResponse> approveWork(ServerRequest request) {
        return auditedReview(
                request,
                works.approve(uuidPath(request, "work-not-found", "作品不存在。")),
                "APPROVE_WORK",
                "Work");
    }

    // 拒绝作品保持私有，审计记录操作结果。
    private Mono<ServerResponse> rejectWork(ServerRequest request) {
        return auditedReview(
                request,
                works.reject(uuidPath(request, "work-not-found", "作品不存在。")),
                "REJECT_WORK",
                "Work");
    }

    // 上架要求作品已审核通过。
    private Mono<ServerResponse> publishWork(ServerRequest request) {
        return auditedReview(
                request,
                works.publish(uuidPath(request, "work-not-found", "作品不存在。")),
                "PUBLISH_WORK",
                "Work");
    }

    // 个人创作结果直接发布为公开作品，来源任务写入审计。
    private Mono<ServerResponse> selfPublishWork(ServerRequest request) {
        return identity.resolve(request).flatMap(owner -> request
                .bodyToMono(WorkPublishRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(body -> works.selfPublish(owner, body)
                        .flatMap(work -> audits
                                .record(
                                        request,
                                        "PUBLISH_GENERATED_WORK",
                                        "Work",
                                        work.id().toString(),
                                        generatedSnapshot(
                                                body.generationTaskId(),
                                                body.resultAssetId(),
                                                work.categoryKey()))
                                .thenReturn(work))))
                .flatMap(work -> ServerResponse.status(HttpStatus.CREATED).bodyValue(work));
    }

    // 个人作品下架只按当前身份校验归属。
    private Mono<ServerResponse> renameWork(ServerRequest request) {
        var workId = uuidPath(request, "work-not-found", "作品不存在。");
        return identity
                .resolve(request)
                .flatMap(owner -> request
                        .bodyToMono(WorkRenameRequest.class)
                        .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                        .flatMap(body -> works.renameOwned(owner, workId, body.title())))
                .flatMap(work -> ServerResponse.ok().bodyValue(work));
    }

    private Mono<ServerResponse> deleteOwnWork(ServerRequest request) {
        var workId = uuidPath(request, "work-not-found", "作品不存在。");
        return identity
                .resolve(request)
                .flatMap(owner -> works.deleteOwned(owner, workId))
                .then(ServerResponse.noContent().build());
    }

    private Mono<ServerResponse> unpublishOwnWork(ServerRequest request) {
        var workId = uuidPath(request, "work-not-found", "作品不存在。");
        return identity.resolve(request).flatMap(owner -> auditedReview(
                request,
                works.unpublishOwned(owner, workId),
                "UNPUBLISH_OWN_WORK",
                "Work"));
    }

    // 下架保留审核状态，等待再次上架。
    private Mono<ServerResponse> unpublishWork(ServerRequest request) {
        return auditedReview(
                request,
                works.unpublish(uuidPath(request, "work-not-found", "作品不存在。")),
                "UNPUBLISH_WORK",
                "Work");
    }

    // 已上架作品必须先下架才能归档。
    private Mono<ServerResponse> archiveWork(ServerRequest request) {
        return auditedReview(
                request,
                works.archive(uuidPath(request, "work-not-found", "作品不存在。")),
                "ARCHIVE_WORK",
                "Work");
    }

    // 软删除不提供恢复入口，删除后立即从读取路径隐藏。
    private Mono<ServerResponse> deleteWork(ServerRequest request) {
        var workId = uuidPath(request, "work-not-found", "作品不存在。");
        return works
                .softDelete(workId)
                .then(audits.record(
                        request,
                        "DELETE_WORK",
                        "Work",
                        workId.toString(),
                        Map.of("mode", "soft")))
                .then(ServerResponse.noContent().build());
    }

    // 改分类先校验目标分类存在，避免悬空引用。
    private Mono<ServerResponse> moveWorkCategory(ServerRequest request) {
        var workId = uuidPath(request, "work-not-found", "作品不存在。");
        return request
                .bodyToMono(ContentCategoryRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(body -> works.moveCategory(workId, body.categoryKey())
                        .flatMap(work -> audits
                                .record(
                                        request,
                                        "MOVE_WORK_CATEGORY",
                                        "Work",
                                        work.id().toString(),
                                        categorySnapshot(body.categoryKey()))
                                .thenReturn(work)))
                .flatMap(work -> ServerResponse.ok().bodyValue(work));
    }

    private Mono<ServerResponse> playWork(ServerRequest request) {
        var workId = uuidPath(request, "work-not-found", "作品不存在。");
        return identity
                .resolve(request)
                .flatMap(owner -> works.play(owner, workId))
                .flatMap(play -> ServerResponse.ok().bodyValue(play));
    }

    private Mono<ServerResponse> relatedWorks(ServerRequest request) {
        var workId = uuidPath(request, "work-not-found", "作品不存在。");
        return identity
                .resolve(request)
                .flatMap(owner -> works.related(owner, workId))
                .flatMap(related -> ServerResponse.ok().bodyValue(related));
    }

    private Mono<ServerResponse> likeWork(ServerRequest request) {
        var workId = uuidPath(request, "work-not-found", "作品不存在。");
        return identity.resolve(request).flatMap(owner -> interactionBody(request)
                .flatMap(body -> works.like(owner, workId, body.active())))
                .flatMap(result -> auditInteraction(request, result.interaction(), result.active(), result.count())
                        .thenReturn(result))
                .flatMap(result -> ServerResponse.ok().bodyValue(result));
    }

    private Mono<ServerResponse> favoriteWork(ServerRequest request) {
        var workId = uuidPath(request, "work-not-found", "作品不存在。");
        return identity.resolve(request).flatMap(owner -> interactionBody(request)
                .flatMap(body -> works.favorite(owner, workId, body.active())))
                .flatMap(result -> auditInteraction(request, result.interaction(), result.active(), result.count())
                        .thenReturn(result))
                .flatMap(result -> ServerResponse.ok().bodyValue(result));
    }

    private Mono<ServerResponse> shareWork(ServerRequest request) {
        var workId = uuidPath(request, "work-not-found", "作品不存在。");
        return identity
                .resolve(request)
                .flatMap(owner -> works.share(owner, workId))
                .flatMap(result -> auditInteraction(request, "share", true, result.shareCount())
                        .thenReturn(result))
                .flatMap(result -> ServerResponse.ok().bodyValue(result));
    }

    private Mono<ServerResponse> reportWork(ServerRequest request) {
        var workId = uuidPath(request, "work-not-found", "作品不存在。");
        return identity.resolve(request).flatMap(owner -> request
                .bodyToMono(WorkReportRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(body -> works.report(owner, workId, body)))
                .flatMap(result -> auditInteraction(request, "report", true, null)
                        .thenReturn(result))
                .flatMap(result -> ServerResponse.ok().bodyValue(result));
    }

    // 模板公开流只返回已发布公开模板。
    private Mono<ServerResponse> templateFeed(ServerRequest request) {
        return identity
                .resolve(request)
                .flatMap(owner -> templates.feed(
                        owner,
                        query(request, "q"),
                        query(request, "category"),
                        query(request, "mediaType"),
                        query(request, "cursor"),
                        integerQuery(request, "limit")))
                .flatMap(feed -> ServerResponse.ok().bodyValue(feed));
    }

    // 我的模板包含各状态，支持类型与状态筛选。
    private Mono<ServerResponse> ownedTemplates(ServerRequest request) {
        return identity
                .resolve(request)
                .flatMap(owner -> templates.ownedFeed(
                        owner,
                        query(request, "mediaType"),
                        query(request, "status"),
                        query(request, "cursor"),
                        integerQuery(request, "limit")))
                .flatMap(feed -> ServerResponse.ok().bodyValue(feed));
    }

    // 管理端模板列表不做归属过滤。
    private Mono<ServerResponse> allTemplates(ServerRequest request) {
        return templates
                .allFeed(
                        query(request, "q"),
                        query(request, "category"),
                        query(request, "mediaType"),
                        query(request, "status"),
                        query(request, "cursor"),
                        integerQuery(request, "limit"))
                .flatMap(feed -> ServerResponse.ok().bodyValue(feed));
    }

    private Mono<ServerResponse> viewTemplate(ServerRequest request) {
        var templateId = uuidPath(request, "template-not-found", "模板不存在。");
        return identity
                .resolve(request)
                .flatMap(owner -> templates.view(owner, templateId))
                .flatMap(template -> ServerResponse.ok().bodyValue(template));
    }

    // 模板审核通过后仍需单独上架。
    private Mono<ServerResponse> approveTemplate(ServerRequest request) {
        return auditedReview(
                request,
                templates.approve(uuidPath(request, "template-not-found", "模板不存在。")),
                "APPROVE_TEMPLATE",
                "Template");
    }

    // 快捷审核需要同时具备审核通过与上架权限，缺少项直接返回明确提示。
    private Mono<ServerResponse> approveAndPublishTemplate(ServerRequest request) {
        var templateId = uuidPath(request, "template-not-found", "模板不存在。");
        return identity
                .resolve(request)
                .flatMap(owner -> uiPermissions
                        .uiPermissionsOf(owner.ownerId())
                        .flatMap(granted -> requireTemplateReviewPermissions(granted)
                                .then(Mono.defer(() -> templates.approveAndPublish(templateId)))))
                .flatMap(template -> audits
                        .record(
                                request,
                                "APPROVE_PUBLISH_TEMPLATE",
                                "Template",
                                template.id().toString(),
                                Map.of())
                        .thenReturn(template))
                .flatMap(template -> ServerResponse.ok().bodyValue(template));
    }

    private static Mono<Void> requireTemplateReviewPermissions(List<String> granted) {
        if (granted.contains(UiPermissions.ALL_UI_PERMISSIONS)) {
            return Mono.empty();
        }
        var missing = new ArrayList<String>();
        if (!granted.contains("creation-content:approve")) {
            missing.add("审核通过");
        }
        if (!granted.contains("creation-content:publish")) {
            missing.add("上架");
        }
        return missing.isEmpty()
                ? Mono.empty()
                : Mono.error(new ApiException(
                        HttpStatus.FORBIDDEN,
                        "template-review-permission-required",
                        "模板快捷审核缺少权限：" + String.join("、", missing) + "。"));
    }

    // 拒绝模板保留审核意见，状态冲突由服务层抛出。
    private Mono<ServerResponse> rejectTemplate(ServerRequest request) {
        var templateId = uuidPath(request, "template-not-found", "模板不存在。");
        return request
                .bodyToMono(TemplateReviewRequest.class)
                .defaultIfEmpty(new TemplateReviewRequest(null))
                .flatMap(body -> templates.reject(templateId, body))
                .flatMap(template -> audits
                        .record(
                                request,
                                "REJECT_TEMPLATE",
                                "Template",
                                template.id().toString(),
                                templateReviewSnapshot(template))
                        .thenReturn(template))
                .flatMap(template -> ServerResponse.ok().bodyValue(template));
    }

    // 上架要求模板已审核通过。
    private Mono<ServerResponse> publishTemplate(ServerRequest request) {
        return auditedReview(
                request,
                templates.publish(uuidPath(request, "template-not-found", "模板不存在。")),
                "PUBLISH_TEMPLATE",
                "Template");
    }

    // 下架保留审核状态，等待再次上架。
    private Mono<ServerResponse> unpublishTemplate(ServerRequest request) {
        return auditedReview(
                request,
                templates.unpublish(uuidPath(request, "template-not-found", "模板不存在。")),
                "UNPUBLISH_TEMPLATE",
                "Template");
    }

    // 草稿由成功生成记录转化，来源任务写入审计。
    private Mono<ServerResponse> createTemplateDraft(ServerRequest request) {
        return identity.resolve(request).flatMap(owner -> request
                .bodyToMono(TemplateDraftRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(body -> templates.draft(owner, body)
                        .flatMap(template -> audits
                                .record(
                                        request,
                                        "CREATE_TEMPLATE_DRAFT",
                                        "Template",
                                        template.id().toString(),
                                        draftSnapshot(body, template))
                                .thenReturn(template))))
                .flatMap(template -> ServerResponse.status(HttpStatus.CREATED).bodyValue(template));
    }

    // 发布范围决定私有立即生效或公开进入审核。
    private Mono<ServerResponse> publishTemplateFromResult(ServerRequest request) {
        return identity
                .resolve(request)
                .zipWith(identity.roles())
                .flatMap(access -> request
                        .bodyToMono(TemplateDraftRequest.class)
                        .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                        .flatMap(body -> templates.publishFromResult(
                                        access.getT1(), body, isPlatformAdmin(access.getT2()))
                                .flatMap(template -> audits
                                        .record(
                                                request,
                                                "PUBLISH_TEMPLATE_FROM_RESULT",
                                                "Template",
                                                template.id().toString(),
                                                draftSnapshot(body, template))
                                        .thenReturn(template))))
                .flatMap(template -> ServerResponse.status(HttpStatus.CREATED).bodyValue(template));
    }

    // 平台管理员可跳过模板审核。
    private static boolean isPlatformAdmin(Collection<String> roles) {
        return AuthorityUtils.containsSuperRole(roles)
                || roles.contains(BuiltinEntities.SYSTEM_ADMIN_ROLE);
    }

    // 直接创建模板不依赖生成记录，封面与媒体类型由服务层校验。
    private Mono<ServerResponse> createTemplate(ServerRequest request) {
        return identity.resolve(request).flatMap(owner -> request
                .bodyToMono(DraftCreateRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(body -> templates.create(owner, body)
                        .flatMap(template -> audits
                                .record(
                                        request,
                                        "CREATE_TEMPLATE",
                                        "Template",
                                        template.id().toString(),
                                        createSnapshot(body, template))
                                .thenReturn(template))))
                .flatMap(template -> ServerResponse.status(HttpStatus.CREATED).bodyValue(template));
    }

    // 作者编辑只触达本人的草稿或驳回模板。
    private Mono<ServerResponse> editOwnedTemplate(ServerRequest request) {
        var templateId = uuidPath(request, "template-not-found", "模板不存在。");
        return identity.resolve(request).flatMap(owner -> request
                .bodyToMono(TemplateOwnerUpdateRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(body -> templates.editOwned(owner, templateId, body)
                        .flatMap(template -> audits
                                .record(
                                        request,
                                        "EDIT_TEMPLATE_DRAFT",
                                        "Template",
                                        template.id().toString(),
                                        templateSnapshot(template))
                                .thenReturn(template))))
                .flatMap(template -> ServerResponse.ok().bodyValue(template));
    }

    // 作者归档先解析当前身份，再由服务层校验归属。
    private Mono<ServerResponse> archiveOwnedTemplate(ServerRequest request) {
        var templateId = uuidPath(request, "template-not-found", "模板不存在。");
        return identity
                .resolve(request)
                .flatMap(owner -> auditedReview(
                        request,
                        templates.archiveOwned(owner, templateId),
                        "ARCHIVE_TEMPLATE",
                        "Template"));
    }

    // 提交审核后进入后台队列。
    private Mono<ServerResponse> submitTemplate(ServerRequest request) {
        return identity.resolve(request).flatMap(owner -> auditedReview(
                request,
                templates.submit(owner, uuidPath(request, "template-not-found", "模板不存在。")),
                "SUBMIT_TEMPLATE",
                "Template"));
    }

    // 归档前需先下架，状态机由服务层校验。
    private Mono<ServerResponse> archiveTemplate(ServerRequest request) {
        return auditedReview(
                request,
                templates.archive(uuidPath(request, "template-not-found", "模板不存在。")),
                "ARCHIVE_TEMPLATE",
                "Template");
    }

    // 改分类要求目标分类存在且模板可编辑。
    private Mono<ServerResponse> moveTemplateCategory(ServerRequest request) {
        var templateId = uuidPath(request, "template-not-found", "模板不存在。");
        return request
                .bodyToMono(ContentCategoryRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(body -> templates.moveCategory(templateId, body.categoryKey())
                        .flatMap(template -> audits
                                .record(
                                        request,
                                        "MOVE_TEMPLATE_CATEGORY",
                                        "Template",
                                        template.id().toString(),
                                        categorySnapshot(body.categoryKey()))
                                .thenReturn(template)))
                .flatMap(template -> ServerResponse.ok().bodyValue(template));
    }

    // 管理端编辑模板内容，状态流转仍由审核接口控制。
    private Mono<ServerResponse> updateTemplate(ServerRequest request) {
        var templateId = uuidPath(request, "template-not-found", "模板不存在。");
        return request
                .bodyToMono(TemplateUpdateRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(body -> templates.update(templateId, body)
                        .flatMap(template -> audits
                                .record(
                                        request,
                                        "UPDATE_TEMPLATE",
                                        "Template",
                                        template.id().toString(),
                                        templateSnapshot(template))
                                .thenReturn(template)))
                .flatMap(template -> ServerResponse.ok().bodyValue(template));
    }

    // 审核成功统一记审计，资源标识取自路径参数。
    private Mono<ServerResponse> auditedReview(
            ServerRequest request, Mono<?> result, String operation, String resourceType) {
        return result
                .flatMap(value -> audits
                        .record(
                                request,
                                operation,
                                resourceType,
                                request.pathVariable("name"),
                                Map.of())
                        .thenReturn(value))
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    // 审计快照只记录来源任务、结果资产与分类。
    private static Map<String, Object> draftSnapshot(
            TemplateDraftRequest request, Template template) {
        return generatedSnapshot(
                request.generationTaskId(), request.resultAssetId(), template.categoryKey());
    }

    // 直接创建快照只记录媒体类型、封面与分类，不写入提示词。
    private static Map<String, Object> createSnapshot(
            DraftCreateRequest request, Template template) {
        var snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("mediaType", template.mediaType());
        snapshot.put("coverAssetId", request.coverAssetId().toString());
        if (template.categoryKey() != null) {
            snapshot.put("categoryKey", template.categoryKey());
        }
        return Map.copyOf(snapshot);
    }

    // 生成结果快照只写入实际存在的来源字段。
    private static Map<String, Object> generatedSnapshot(
            UUID generationTaskId, UUID resultAssetId, String categoryKey) {
        var snapshot = new LinkedHashMap<String, Object>();
        if (generationTaskId != null) {
            snapshot.put("generationTaskId", generationTaskId.toString());
        }
        if (resultAssetId != null) {
            snapshot.put("resultAssetId", resultAssetId.toString());
        }
        if (categoryKey != null) {
            snapshot.put("categoryKey", categoryKey);
        }
        return Map.copyOf(snapshot);
    }

    // 分类快照归一空白值，空分类不写字段。
    private static Map<String, Object> categorySnapshot(String categoryKey) {
        var normalized = ContentCategories.normalize(categoryKey);
        return normalized == null ? Map.of() : Map.of("categoryKey", normalized);
    }

    // 模板编辑快照记录状态与分类，不写入完整提示词。
    private static Map<String, Object> templateSnapshot(Template template) {
        var snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("status", template.status());
        if (template.categoryKey() != null) {
            snapshot.put("categoryKey", template.categoryKey());
        }
        return Map.copyOf(snapshot);
    }

    // 拒绝原因存在 metadata 中，快照只取该字段。
    private static Map<String, Object> templateReviewSnapshot(Template template) {
        var reviewNote = template.metadata().get("reviewNote");
        return reviewNote == null ? Map.of() : Map.of("reviewNote", reviewNote.toString());
    }

    private Mono<WorkInteractionRequest> interactionBody(ServerRequest request) {
        return request
                .bodyToMono(WorkInteractionRequest.class)
                .defaultIfEmpty(new WorkInteractionRequest(null));
    }

    private Mono<Void> auditInteraction(
            ServerRequest request, String interaction, boolean active, Long count) {
        var snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("interaction", interaction);
        snapshot.put("active", active);
        if (count != null) {
            snapshot.put("count", count);
        }
        return audits.record(
                request,
                "WORK_" + interaction.toUpperCase(),
                "Work",
                request.pathVariable("name"),
                snapshot);
    }

    private static UUID uuidPath(ServerRequest request, String errorCode, String message) {
        try {
            return UUID.fromString(request.pathVariable("name"));
        } catch (IllegalArgumentException error) {
            throw new ApiException(HttpStatus.NOT_FOUND, errorCode, message);
        }
    }

    private static UUID uuidQuery(ServerRequest request, String name, String errorCode) {
        var value = query(request, name);
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException error) {
            throw new ApiException(HttpStatus.BAD_REQUEST, errorCode, "查询参数不是有效标识。");
        }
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
                    HttpStatus.BAD_REQUEST, "content-limit-invalid", "分页数量不是有效整数。");
        }
    }
}
