package cn.tolim.pudans.core.creation.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.creation.Asset;
import cn.tolim.pudans.contract.creation.CreationValues;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.contract.creation.Template;
import cn.tolim.pudans.contract.creation.Work;
import cn.tolim.pudans.contract.creation.dto.ExploreFeed;
import cn.tolim.pudans.contract.creation.dto.ExploreItem;
import cn.tolim.pudans.contract.creation.dto.TemplateFeed;
import cn.tolim.pudans.contract.creation.dto.DraftCreateRequest;
import cn.tolim.pudans.contract.creation.dto.TemplateDraftRequest;
import cn.tolim.pudans.contract.creation.dto.TemplateOwnerUpdateRequest;
import cn.tolim.pudans.contract.creation.dto.TemplateUpdateRequest;
import cn.tolim.pudans.contract.creation.dto.WorkDetail;
import cn.tolim.pudans.contract.creation.dto.WorkInteractionResult;
import cn.tolim.pudans.contract.creation.dto.WorkPage;
import cn.tolim.pudans.contract.creation.dto.WorkPlay;
import cn.tolim.pudans.contract.creation.dto.WorkPublishRequest;
import cn.tolim.pudans.contract.creation.dto.WorkRenameRequest;
import cn.tolim.pudans.contract.creation.dto.WorkReportRequest;
import cn.tolim.pudans.contract.creation.dto.WorkReportResult;
import cn.tolim.pudans.contract.creation.dto.WorkThumbnail;
import cn.tolim.pudans.core.creation.archive.AssetCatalog;
import cn.tolim.pudans.core.creation.archive.Assets;
import cn.tolim.pudans.core.creation.content.ContentCategories;
import cn.tolim.pudans.core.creation.content.Templates;
import cn.tolim.pudans.core.creation.content.Works;
import cn.tolim.pudans.core.creation.provider.GenerationModelCatalog;
import cn.tolim.pudans.core.creation.task.GenerationTasks;
import cn.tolim.pudans.core.rbac.BuiltinEntities;
import cn.tolim.pudans.core.rbac.permission.UiPermissions;
import cn.tolim.pudans.core.storage.StorageTransfer;
import cn.tolim.pudans.infra.r2dbc.creation.AssetRepository;
import cn.tolim.pudans.infra.r2dbc.creation.TemplateRepository;
import cn.tolim.pudans.infra.utils.ReactiveRequestIdentity;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

@ExtendWith(MockitoExtension.class)
class ContentEndpointTest {

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");

    private static final RequestIdentity ALICE = new RequestIdentity("alice", "workspace-a");

    @Mock
    Works works;

    @Mock
    Templates templates;

    @Mock
    AssetCatalog catalog;

    @Mock
    ReactiveRequestIdentity identity;

    @Mock
    CreationAudit audits;

    @Mock
    UiPermissions uiPermissions;

    private WebTestClient client;

    @BeforeEach
    void setUp() {
        var endpoint = new ContentEndpoint(works, templates, catalog, identity, audits, uiPermissions);
        client = WebTestClient.bindToRouterFunction(endpoint.endpoint()).build();
        lenient().when(audits.record(any(), any(), any(), any(), anyMap()))
                .thenReturn(Mono.empty());
        lenient().when(identity.resolveOptional(any())).thenReturn(Mono.empty());
    }

    @Test
    void returnsAnEmptyExploreFeedWithoutDisplayableAssets() {
        when(works.exploreFeed(null, null, null, null))
                .thenReturn(Mono.just(new ExploreFeed(List.of(), null, 20, "暂无作品。", NOW)));

        client.get()
                .uri("/explore/-/feed")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items")
                .isArray()
                .jsonPath("$.emptyState")
                .isEqualTo("暂无作品。");
    }

    @Test
    void attachesTheCurrentIdentityToThePublicExploreFeed() {
        when(identity.resolveOptional(any())).thenReturn(Mono.just(ALICE));
        when(works.exploreFeed(ALICE, null, null, null, null))
                .thenReturn(Mono.just(new ExploreFeed(List.of(), null, 20, "暂无作品。", NOW)));

        client.get()
                .uri("/explore/-/feed")
                .exchange()
                .expectStatus()
                .isOk();

        verify(works).exploreFeed(ALICE, null, null, null, null);
    }

    @Test
    void passesMediaTypeSortCursorAndLimitToTheExploreFeed() {
        var assetId = UUID.randomUUID();
        var item = new ExploreItem(
                assetId,
                null,
                "image",
                "completed",
                null,
                "Alice",
                "https://storage.example/play",
                null,
                1024,
                1024,
                null,
                null,
                null,
                null,
                null,
                null,
                NOW,
                "alice",
                0L,
                0L,
                false,
                false);
        when(works.exploreFeed("image", "latest", "cursor-1", 10))
                .thenReturn(Mono.just(new ExploreFeed(List.of(item), null, 10, null, NOW)));

        client.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/explore/-/feed")
                        .queryParam("mediaType", "image")
                        .queryParam("sort", "latest")
                        .queryParam("category", "image-design")
                        .queryParam("cursor", "cursor-1")
                        .queryParam("limit", "10")
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items[0].assetId")
                .isEqualTo(assetId.toString())
                .jsonPath("$.items[0].ownerId")
                .isEqualTo("alice")
                .jsonPath("$.items[0].workspaceId")
                .doesNotExist()
                .jsonPath("$.items[0].prompt")
                .doesNotExist()
                .jsonPath("$.items[0].settings")
                .doesNotExist()
                .jsonPath("$.items[0].metadata")
                .doesNotExist()
                .jsonPath("$.items[0].storageFileId")
                .doesNotExist();

        verify(works).exploreFeed("image", "latest", "cursor-1", 10);
    }

    @Test
    void passesAllAndUppercaseMediaTypesToTheExploreFeed() {
        when(works.exploreFeed("ALL", null, null, null))
                .thenReturn(Mono.just(new ExploreFeed(List.of(), null, 20, "暂无作品。", NOW)));
        when(works.exploreFeed("VIDEO", null, null, null))
                .thenReturn(Mono.just(new ExploreFeed(List.of(), null, 20, "暂无作品。", NOW)));

        client.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/explore/-/feed")
                        .queryParam("mediaType", "ALL")
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items")
                .isArray();

        client.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/explore/-/feed")
                        .queryParam("mediaType", "VIDEO")
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items")
                .isArray();
    }

    @Test
    void resolvesTheOwnerForMyExploreFeedAndIgnoresForgedOwnershipParameters() {
        var assetId = UUID.randomUUID();
        var workId = UUID.randomUUID();
        var item = new ExploreItem(
                assetId,
                workId,
                "audio",
                "completed",
                "voice note",
                "Alice",
                "https://storage.example/voice",
                "https://storage.example/voice-thumb",
                null,
                null,
                12000L,
                null,
                null,
                null,
                null,
                null,
                NOW,
                "alice",
                0L,
                0L,
                false,
                false);
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(works.ownedFeed(ALICE, "audio", "latest", "cursor-1", 10))
                .thenReturn(Mono.just(new ExploreFeed(List.of(item), null, 10, null, NOW)));

        client.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/explore/-/mine")
                        .queryParam("mediaType", "audio")
                        .queryParam("sort", "latest")
                        .queryParam("cursor", "cursor-1")
                        .queryParam("limit", "10")
                        .queryParam("ownerId", "bob")
                        .queryParam("workspaceId", "workspace-b")
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items[0].assetId")
                .isEqualTo(assetId.toString())
                .jsonPath("$.items[0].workId")
                .isEqualTo(workId.toString())
                .jsonPath("$.items[0].ownerId")
                .isEqualTo("alice")
                .jsonPath("$.items[0].workspaceId")
                .doesNotExist()
                .jsonPath("$.items[0].prompt")
                .doesNotExist()
                .jsonPath("$.items[0].settings")
                .doesNotExist()
                .jsonPath("$.items[0].metadata")
                .doesNotExist();

        verify(works).ownedFeed(ALICE, "audio", "latest", "cursor-1", 10);
    }

    @Test
    void listsEveryWorkForAdministrativeInspection() {
        var work = work(UUID.randomUUID());
        when(works.allFeed(null, null, null, null, null, null, null))
                .thenReturn(Mono.just(new WorkPage(List.of(work), null, 20, null, NOW)));

        client.get()
                .uri("/works/-/all")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items[0].ownerId")
                .isEqualTo("bob")
                .jsonPath("$.nextCursor")
                .isEmpty()
                .jsonPath("$.limit")
                .isEqualTo(20)
                .jsonPath("$.emptyState")
                .isEmpty()
                .jsonPath("$.generatedAt")
                .isEqualTo("2026-11-25T08:00:00Z");
    }

    @Test
    void listsTheCurrentOwnersPublishedWorksForSubmissionCandidates() {
        var work = work(UUID.randomUUID());
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(works.ownedPublishedFeed(ALICE, null, "cursor-1", 100))
                .thenReturn(Mono.just(new WorkPage(List.of(work), null, 100, null, NOW)));

        client.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/works/-/mine")
                        .queryParam("cursor", "cursor-1")
                        .queryParam("limit", "100")
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items[0].id")
                .isEqualTo(work.id().toString());

        verify(works).ownedPublishedFeed(ALICE, null, "cursor-1", 100);
    }

    @Test
    void listsEveryTemplateForAdministrativeInspection() {
        var template = template(UUID.randomUUID());
        when(templates.allFeed(null, null, null, null, null, null))
                .thenReturn(Mono.just(new TemplateFeed(List.of(template), null, 20, null, NOW)));

        client.get()
                .uri("/templates/-/all")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items[0].ownerId")
                .isEqualTo("bob");
    }

    @Test
    void passesTheMediaTypeFilterToTheTemplateFeeds() {
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(templates.feed(ALICE, null, null, "audio", null, null))
                .thenReturn(Mono.just(new TemplateFeed(List.of(), null, 20, "暂无公开模板。", NOW)));
        when(templates.allFeed(null, null, "audio", null, null, null))
                .thenReturn(Mono.just(new TemplateFeed(List.of(), null, 20, "暂无模板。", NOW)));

        client.get()
                .uri(uriBuilder -> uriBuilder.path("/templates/-/feed")
                        .queryParam("mediaType", "audio")
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items")
                .isArray();

        client.get()
                .uri(uriBuilder -> uriBuilder.path("/templates/-/all")
                        .queryParam("mediaType", "audio")
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items")
                .isArray();
    }

    @Test
    void passesTheStatusFilterToAdministrativeTemplateInspection() {
        when(templates.allFeed(null, null, null, "submitted", null, null))
                .thenReturn(Mono.just(new TemplateFeed(List.of(), null, 20, "暂无模板。", NOW)));

        client.get()
                .uri(uriBuilder -> uriBuilder.path("/templates/-/all")
                        .queryParam("status", "submitted")
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items")
                .isArray();
    }

    @Test
    void listsOnlyTemplatesOwnedByTheResolvedIdentity() {
        var template = template(UUID.randomUUID());
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(templates.ownedFeed(ALICE, "video", "submitted", null, null))
                .thenReturn(Mono.just(new TemplateFeed(List.of(template), null, 20, null, NOW)));

        client.get()
                .uri(uriBuilder -> uriBuilder.path("/templates/-/mine")
                        .queryParam("mediaType", "video")
                        .queryParam("status", "submitted")
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items[0].id")
                .isEqualTo(template.id().toString());
    }

    @Test
    void returnsTemplateTraceabilityAndReviewMetadataInTheOwnedFeed() {
        var templateId = UUID.randomUUID();
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var rejected = new Template(
                templateId,
                "alice",
                "workspace-a",
                "template-" + templateId,
                "title",
                "description",
                "image",
                null,
                "prompt",
                Map.of(),
                Map.of(),
                assetId,
                List.of(),
                Map.of(
                        "generationTaskId", taskId.toString(),
                        "resultAssetId", assetId.toString(),
                        "reviewNote", "请补充说明"),
                CreationValues.CONTENT_STATUS_REJECTED,
                CreationValues.VISIBILITY_PRIVATE,
                null,
                NOW,
                NOW);
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(templates.ownedFeed(ALICE, null, null, null, null))
                .thenReturn(Mono.just(new TemplateFeed(List.of(rejected), null, 20, null, NOW)));

        client.get()
                .uri("/templates/-/mine")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items[0].metadata.generationTaskId")
                .isEqualTo(taskId.toString())
                .jsonPath("$.items[0].metadata.resultAssetId")
                .isEqualTo(assetId.toString())
                .jsonPath("$.items[0].metadata.reviewNote")
                .isEqualTo("请补充说明");
    }

    @Test
    void approvesAWorkForAdministrativeReview() {
        var work = work(UUID.randomUUID());
        when(works.approve(work.id())).thenReturn(Mono.just(work));

        client.post()
                .uri("/works/{id}/approve", work.id())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.id")
                .isEqualTo(work.id().toString());
    }

    @Test
    void archivesWorkAndRecordsAnAudit() {
        var work = work(UUID.randomUUID());
        when(works.archive(work.id())).thenReturn(Mono.just(work));

        client.post()
                .uri("/works/{id}/archive", work.id())
                .exchange()
                .expectStatus()
                .isOk();

        verify(audits).record(
                any(), eq("ARCHIVE_WORK"), eq("Work"), eq(work.id().toString()), anyMap());
    }

    @Test
    void softDeletesWorkAndRecordsAnAudit() {
        var work = work(UUID.randomUUID());
        when(works.softDelete(work.id())).thenReturn(Mono.empty());

        client.delete()
                .uri("/works/{id}", work.id())
                .exchange()
                .expectStatus()
                .isNoContent();

        verify(audits).record(
                any(), eq("DELETE_WORK"), eq("Work"), eq(work.id().toString()), anyMap());
    }

    @Test
    void movesWorkCategoryAndRecordsAnAudit() {
        var work = work(UUID.randomUUID());
        when(works.moveCategory(work.id(), "image-design")).thenReturn(Mono.just(work));

        client.put()
                .uri("/works/{id}/category", work.id())
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"categoryKey\":\"image-design\"}")
                .exchange()
                .expectStatus()
                .isOk();

        verify(audits).record(
                any(), eq("MOVE_WORK_CATEGORY"), eq("Work"), eq(work.id().toString()), anyMap());
    }

    @Test
    void recordsAuditsForAdministrativeWorkReviewActions() {
        var work = work(UUID.randomUUID());
        when(works.approve(work.id())).thenReturn(Mono.just(work));
        when(works.reject(work.id())).thenReturn(Mono.just(work));
        when(works.publish(work.id())).thenReturn(Mono.just(work));
        when(works.unpublish(work.id())).thenReturn(Mono.just(work));

        client.post().uri("/works/{id}/approve", work.id()).exchange().expectStatus().isOk();
        client.post().uri("/works/{id}/reject", work.id()).exchange().expectStatus().isOk();
        client.post().uri("/works/{id}/publish", work.id()).exchange().expectStatus().isOk();
        client.post().uri("/works/{id}/unpublish", work.id()).exchange().expectStatus().isOk();

        verify(audits).record(any(), eq("APPROVE_WORK"), eq("Work"),
                eq(work.id().toString()), anyMap());
        verify(audits).record(any(), eq("REJECT_WORK"), eq("Work"),
                eq(work.id().toString()), anyMap());
        verify(audits).record(any(), eq("PUBLISH_WORK"), eq("Work"),
                eq(work.id().toString()), anyMap());
        verify(audits).record(any(), eq("UNPUBLISH_WORK"), eq("Work"),
                eq(work.id().toString()), anyMap());
    }

    @Test
    void unpublishesOwnWorkAndRecordsAnAudit() {
        var work = work(UUID.randomUUID());
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(works.unpublishOwned(ALICE, work.id())).thenReturn(Mono.just(work));

        client.post()
                .uri("/works/{id}/-/unpublish", work.id())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.id")
                .isEqualTo(work.id().toString());

        verify(audits).record(
                any(),
                eq("UNPUBLISH_OWN_WORK"),
                eq("Work"),
                eq(work.id().toString()),
                anyMap());
    }

    @Test
    void renamesOwnWork() {
        var work = work(UUID.randomUUID());
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(works.renameOwned(ALICE, work.id(), "新标题")).thenReturn(Mono.just(work));

        client.put()
                .uri("/works/{id}/-/title", work.id())
                .bodyValue(new WorkRenameRequest("新标题"))
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.id")
                .isEqualTo(work.id().toString());
    }

    @Test
    void deletesOwnWork() {
        var work = work(UUID.randomUUID());
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(works.deleteOwned(ALICE, work.id())).thenReturn(Mono.empty());

        client.delete().uri("/works/{id}/-/self", work.id()).exchange().expectStatus().isNoContent();
    }

    @Test
    void publishesATemplateForAdministrativeReview() {
        var template = template(UUID.randomUUID());
        when(templates.publish(template.id())).thenReturn(Mono.just(template));

        client.post()
                .uri("/templates/{id}/publish", template.id())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.id")
                .isEqualTo(template.id().toString());
    }

    @Test
    void publishesAResultTemplateWithTheRequestedVisibility() {
        var template = template(UUID.randomUUID());
        var request = new TemplateDraftRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "Poster",
                "description",
                List.of("poster"),
                Map.of("ratio", "1:1"),
                "image-design",
                "public");
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(identity.roles()).thenReturn(Mono.just(Set.of()));
        when(templates.publishFromResult(ALICE, request, false)).thenReturn(Mono.just(template));

        client.post()
                .uri("/templates/-/publish")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .exchange()
                .expectStatus()
                .isCreated()
                .expectBody()
                .jsonPath("$.id")
                .isEqualTo(template.id().toString());

        verify(audits).record(
                any(),
                eq("PUBLISH_TEMPLATE_FROM_RESULT"),
                eq("Template"),
                eq(template.id().toString()),
                anyMap());
    }

    @Test
    void passesAdministratorPrivilegeToResultTemplatePublishing() {
        var template = template(UUID.randomUUID());
        var request = new TemplateDraftRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "Poster",
                null,
                List.of(),
                Map.of(),
                null,
                "public");
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(identity.roles()).thenReturn(Mono.just(Set.of(BuiltinEntities.SYSTEM_ADMIN_ROLE)));
        when(templates.publishFromResult(ALICE, request, true)).thenReturn(Mono.just(template));

        client.post()
                .uri("/templates/-/publish")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .exchange()
                .expectStatus()
                .isCreated();
    }

    @Test
    void createsATemplateDraftAndRecordsAnAudit() {
        var template = template(UUID.randomUUID());
        var request = new TemplateDraftRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "Poster",
                "description",
                List.of("poster"),
                Map.of("ratio", "1:1"),
                "image-design");
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(templates.draft(ALICE, request)).thenReturn(Mono.just(template));

        client.post()
                .uri("/templates/-/draft")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .exchange()
                .expectStatus()
                .isCreated()
                .expectBody()
                .jsonPath("$.id")
                .isEqualTo(template.id().toString());

        verify(audits).record(
                any(),
                eq("CREATE_TEMPLATE_DRAFT"),
                eq("Template"),
                eq(template.id().toString()),
                anyMap());
    }

    @Test
    void createsATemplateDirectlyAndRecordsAnAudit() {
        var template = template(UUID.randomUUID());
        var request = new DraftCreateRequest(
                "Poster template",
                "description",
                "image",
                "poster prompt",
                Map.of("ratio", "1:1"),
                Map.of(),
                UUID.randomUUID(),
                "image-design",
                List.of("poster"));
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(templates.create(ALICE, request)).thenReturn(Mono.just(template));

        client.post()
                .uri("/templates")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .exchange()
                .expectStatus()
                .isCreated()
                .expectBody()
                .jsonPath("$.id")
                .isEqualTo(template.id().toString());

        verify(audits).record(
                any(),
                eq("CREATE_TEMPLATE"),
                eq("Template"),
                eq(template.id().toString()),
                anyMap());
    }

    @Test
    void editsAnOwnedTemplateAndRecordsAnAudit() {
        var templateId = UUID.randomUUID();
        var template = template(templateId);
        var request = new TemplateOwnerUpdateRequest(
                "New title",
                "New description",
                List.of("poster"),
                "image-design",
                UUID.randomUUID(),
                "New prompt",
                Map.of("ratio", "16:9"));
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(templates.editOwned(ALICE, templateId, request)).thenReturn(Mono.just(template));

        client.post()
                .uri("/templates/{id}/edit", templateId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.id")
                .isEqualTo(templateId.toString());

        verify(audits).record(
                any(),
                eq("EDIT_TEMPLATE_DRAFT"),
                eq("Template"),
                eq(templateId.toString()),
                anyMap());
    }

    @Test
    void archivesAnOwnedTemplateAndRecordsAnAudit() {
        var template = template(UUID.randomUUID());
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(templates.archiveOwned(ALICE, template.id())).thenReturn(Mono.just(template));

        client.post()
                .uri("/templates/{id}/self-archive", template.id())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.id")
                .isEqualTo(template.id().toString());

        verify(audits).record(
                any(),
                eq("ARCHIVE_TEMPLATE"),
                eq("Template"),
                eq(template.id().toString()),
                anyMap());
    }

    @Test
    void selfPublishesAGeneratedResultAndRecordsAnAudit() {
        var work = work(UUID.randomUUID());
        var request = new WorkPublishRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "title",
                "description",
                "image-design",
                List.of("poster"));
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(works.selfPublish(ALICE, request)).thenReturn(Mono.just(work));

        client.post()
                .uri("/works/-/self-publish")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .exchange()
                .expectStatus()
                .isCreated()
                .expectBody()
                .jsonPath("$.id")
                .isEqualTo(work.id().toString());

        verify(audits).record(
                any(),
                eq("PUBLISH_GENERATED_WORK"),
                eq("Work"),
                eq(work.id().toString()),
                anyMap());
    }

    @Test
    void submitsTemplateForReviewAndRecordsAnAudit() {
        var template = template(UUID.randomUUID());
        when(templates.submit(ALICE, template.id())).thenReturn(Mono.just(template));
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));

        client.post()
                .uri("/templates/{id}/submit", template.id())
                .exchange()
                .expectStatus()
                .isOk();

        verify(audits).record(
                any(),
                eq("SUBMIT_TEMPLATE"),
                eq("Template"),
                eq(template.id().toString()),
                anyMap());
    }

    @Test
    void createsAndSubmitsATemplateThroughTheHttpFlow() {
        var templateRepository = mock(TemplateRepository.class);
        var generationTasks = mock(GenerationTasks.class);
        var assetArchive = mock(Assets.class);
        var categories = mock(ContentCategories.class);
        var models = mock(GenerationModelCatalog.class);
        var service = new Templates(
                templateRepository,
                generationTasks,
                assetArchive,
                categories,
                models,
                mock(AssetRepository.class),
                mock(StorageTransfer.class));
        var flowClient = WebTestClient.bindToRouterFunction(
                        new ContentEndpoint(works, service, catalog, identity, audits, uiPermissions).endpoint())
                .build();
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var task = succeededTask(taskId, assetId);
        var schema = Map.<String, Object>of(
                "mediaTypes",
                Map.of(
                        "image",
                        Map.of(
                                "supportedModes",
                                List.of("text"),
                                "parameters",
                                Map.of("size", Map.of("type", "string")))));
        var saved = new AtomicReference<Template>();
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(generationTasks.requireOwned(ALICE, taskId)).thenReturn(Mono.just(task));
        when(assetArchive.require(ALICE, assetId)).thenReturn(Mono.just(asset(assetId, taskId)));
        when(categories.validate("image-design")).thenReturn(Mono.empty());
        when(models.parameterSchema(task.modelId())).thenReturn(Mono.just(schema));
        when(templateRepository.insert(any())).thenAnswer(invocation -> {
            var created = invocation.getArgument(0, Template.class);
            saved.set(created);
            return Mono.just(created);
        });
        when(templateRepository.findById(any()))
                .thenAnswer(invocation -> Mono.justOrEmpty(saved.get()));
        when(templateRepository.updateStatus(
                        any(), eq("draft"), eq("submitted"), eq("private"), isNull(), any()))
                .thenAnswer(invocation -> {
                    var draft = saved.get();
                    var submitted = new Template(
                            draft.id(),
                            draft.ownerId(),
                            draft.workspaceId(),
                            draft.name(),
                            draft.title(),
                            draft.description(),
                            draft.mediaType(),
                            draft.categoryKey(),
                            draft.prompt(),
                            draft.settings(),
                            draft.parameterSchema(),
                            draft.coverAssetId(),
                            draft.tags(),
                            draft.metadata(),
                            CreationValues.CONTENT_STATUS_SUBMITTED,
                            CreationValues.VISIBILITY_PRIVATE,
                            null,
                            draft.createdAt(),
                            NOW);
                    saved.set(submitted);
                    return Mono.just(submitted);
                });
        var request = new TemplateDraftRequest(
                taskId,
                assetId,
                "Poster",
                "description",
                List.of("poster"),
                Map.of("ratio", "1:1"),
                "image-design");

        var draft = flowClient.post()
                .uri("/templates/-/draft")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .exchange()
                .expectStatus()
                .isCreated()
                .expectBody(Template.class)
                .returnResult()
                .getResponseBody();

        assertThat(draft).isNotNull();
        assertThat(draft.metadata())
                .containsEntry("generationTaskId", taskId.toString())
                .containsEntry("resultAssetId", assetId.toString());
        assertThat(draft.parameterSchema()).isEqualTo(schema);

        flowClient.post()
                .uri("/templates/{id}/submit", draft.id())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.status")
                .isEqualTo("submitted");

        verify(templateRepository).updateStatus(
                eq(draft.id()), eq("draft"), eq("submitted"), eq("private"), isNull(), any());
        verify(audits).record(
                any(),
                eq("SUBMIT_TEMPLATE"),
                eq("Template"),
                eq(draft.id().toString()),
                anyMap());
    }

    @Test
    void archivesTemplateAndRecordsAnAudit() {
        var template = template(UUID.randomUUID());
        when(templates.archive(template.id())).thenReturn(Mono.just(template));

        client.post()
                .uri("/templates/{id}/archive", template.id())
                .exchange()
                .expectStatus()
                .isOk();

        verify(audits).record(
                any(),
                eq("ARCHIVE_TEMPLATE"),
                eq("Template"),
                eq(template.id().toString()),
                anyMap());
    }

    @Test
    void approvesAndPublishesATemplateOnlyWithBothReviewPermissions() {
        var template = template(UUID.randomUUID());
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(uiPermissions.uiPermissionsOf("alice"))
                .thenReturn(Mono.just(List.of("creation-content:approve", "creation-content:publish")));
        when(templates.approveAndPublish(template.id())).thenReturn(Mono.just(template));

        client.post()
                .uri("/templates/{id}/approve-publish", template.id())
                .exchange()
                .expectStatus()
                .isOk();

        verify(templates).approveAndPublish(template.id());
        verify(audits).record(
                any(),
                eq("APPROVE_PUBLISH_TEMPLATE"),
                eq("Template"),
                eq(template.id().toString()),
                eq(Map.of()));
    }

    @Test
    void rejectsQuickReviewWhenThePublisherPermissionIsMissing() {
        var templateId = UUID.randomUUID();
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(uiPermissions.uiPermissionsOf("alice"))
                .thenReturn(Mono.just(List.of("creation-content:approve")));

        client.post()
                .uri("/templates/{id}/approve-publish", templateId)
                .exchange()
                .expectStatus()
                .isForbidden();

        verify(templates, never()).approveAndPublish(any());
    }

    @Test
    void movesTemplateCategoryAndRecordsAnAudit() {
        var template = template(UUID.randomUUID());
        when(templates.moveCategory(template.id(), "video-cinema"))
                .thenReturn(Mono.just(template));

        client.put()
                .uri("/templates/{id}/category", template.id())
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"categoryKey\":\"video-cinema\"}")
                .exchange()
                .expectStatus()
                .isOk();

        verify(audits).record(
                any(),
                eq("MOVE_TEMPLATE_CATEGORY"),
                eq("Template"),
                eq(template.id().toString()),
                anyMap());
    }

    @Test
    void updatesTemplateAndRecordsAnAudit() {
        var template = template(UUID.randomUUID());
        var request = new TemplateUpdateRequest(
                "新标题", "新描述", List.of("poster"), "video-cinema", null, null, null, null);
        when(templates.update(template.id(), request)).thenReturn(Mono.just(template));

        client.put()
                .uri("/templates/{id}", template.id())
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.id")
                .isEqualTo(template.id().toString());

        verify(audits).record(
                any(),
                eq("UPDATE_TEMPLATE"),
                eq("Template"),
                eq(template.id().toString()),
                anyMap());
    }

    @Test
    void recordsAuditsForAdministrativeTemplateReviewActions() {
        var template = template(UUID.randomUUID());
        when(templates.approve(template.id())).thenReturn(Mono.just(template));
        when(templates.reject(eq(template.id()), any())).thenReturn(Mono.just(template));
        when(templates.publish(template.id())).thenReturn(Mono.just(template));
        when(templates.unpublish(template.id())).thenReturn(Mono.just(template));

        client.post().uri("/templates/{id}/approve", template.id()).exchange()
                .expectStatus().isOk();
        client.post().uri("/templates/{id}/reject", template.id()).exchange()
                .expectStatus().isOk();
        client.post().uri("/templates/{id}/publish", template.id()).exchange()
                .expectStatus().isOk();
        client.post().uri("/templates/{id}/unpublish", template.id()).exchange()
                .expectStatus().isOk();

        verify(audits).record(any(), eq("APPROVE_TEMPLATE"), eq("Template"),
                eq(template.id().toString()), anyMap());
        verify(audits).record(any(), eq("REJECT_TEMPLATE"), eq("Template"),
                eq(template.id().toString()), anyMap());
        verify(audits).record(any(), eq("PUBLISH_TEMPLATE"), eq("Template"),
                eq(template.id().toString()), anyMap());
        verify(audits).record(any(), eq("UNPUBLISH_TEMPLATE"), eq("Template"),
                eq(template.id().toString()), anyMap());
    }

    @Test
    void rejectsATemplateWithAReviewNoteAndAuditsTheNote() {
        var template = new Template(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                "template",
                "title",
                "description",
                "image",
                null,
                "prompt",
                Map.of(),
                Map.of(),
                null,
                List.of(),
                Map.of("reviewNote", "内容不合规"),
                CreationValues.CONTENT_STATUS_REJECTED,
                CreationValues.VISIBILITY_PRIVATE,
                null,
                NOW,
                NOW);
        when(templates.reject(eq(template.id()), any())).thenReturn(Mono.just(template));

        client.post()
                .uri("/templates/{id}/reject", template.id())
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new cn.tolim.pudans.contract.creation.dto.TemplateReviewRequest("  内容不合规  "))
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.metadata.reviewNote")
                .isEqualTo("内容不合规");

        verify(audits).record(
                any(),
                eq("REJECT_TEMPLATE"),
                eq("Template"),
                eq(template.id().toString()),
                argThat(snapshot -> "内容不合规".equals(snapshot.get("reviewNote"))));
    }

    @Test
    void viewsAWorkWithTheCurrentIdentity() {
        var work = work(UUID.randomUUID());
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(works.view(ALICE, work.id())).thenReturn(Mono.just(new WorkDetail(
                work, 1, 2, 3, 4, 5, true, false, true)));

        client.get()
                .uri("/works/{id}/view", work.id())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.work.id")
                .isEqualTo(work.id().toString())
                .jsonPath("$.liked")
                .isEqualTo(true);
    }

    @Test
    void returnsAThumbnailWithPublicCacheHeaders() {
        var workId = UUID.randomUUID();
        var bytes = new byte[] {1, 2, 3, 4};
        when(works.thumbnail(isNull(), eq(workId), isNull()))
                .thenReturn(Mono.just(new WorkThumbnail(bytes, "image/png", true)));

        client.get()
                .uri("/works/{id}/thumbnail", workId)
                .exchange()
                .expectStatus()
                .isOk()
                .expectHeader()
                .valueEquals("Cache-Control", "public, max-age=86400, immutable")
                .expectHeader()
                .contentType("image/png")
                .expectBody(byte[].class)
                .isEqualTo(bytes);
    }

    @Test
    void likesAWorkAndRecordsTheInteractionAudit() {
        var workId = UUID.randomUUID();
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(works.like(ALICE, workId, true))
                .thenReturn(Mono.just(new WorkInteractionResult("like", true, 8)));
        when(audits.record(any(), eq("WORK_LIKE"), eq("Work"), eq(workId.toString()), anyMap()))
                .thenReturn(Mono.empty());

        client.post()
                .uri("/works/{id}/-/like", workId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"active\":true}")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.interaction")
                .isEqualTo("like")
                .jsonPath("$.count")
                .isEqualTo(8);

        verify(works).like(ALICE, workId, true);
    }

    @Test
    void returnsTheResolvedStorageDownloadUrlForPlayback() {
        var workId = UUID.randomUUID();
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(works.play(ALICE, workId)).thenReturn(Mono.just(new WorkPlay(
                workId.toString(), "file-1", "https://storage.example/file-1", NOW.plusSeconds(300))));

        client.get()
                .uri("/works/{id}/play", workId)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.storageFileId")
                .isEqualTo("file-1")
                .jsonPath("$.downloadUrl")
                .isEqualTo("https://storage.example/file-1");
    }

    @Test
    void reportsAWorkWithoutFabricatingAModerationOutcome() {
        var workId = UUID.randomUUID();
        var reportId = UUID.randomUUID();
        var request = new WorkReportRequest("spam", "details");
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(works.report(ALICE, workId, request))
                .thenReturn(Mono.just(new WorkReportResult(reportId, "recorded", NOW)));
        when(audits.record(any(), eq("WORK_REPORT"), eq("Work"), eq(workId.toString()), anyMap()))
                .thenReturn(Mono.empty());

        client.post()
                .uri("/works/{id}/-/report", workId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.reportId")
                .isEqualTo(reportId.toString())
                .jsonPath("$.status")
                .isEqualTo("recorded");
    }

    @Test
    void viewsATemplateWithTheTemplateErrorDomain() {
        var template = template(UUID.randomUUID());
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(templates.view(ALICE, template.id())).thenReturn(Mono.just(template));

        client.get()
                .uri("/templates/{id}/view", template.id())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.id")
                .isEqualTo(template.id().toString());
    }

    private static Work work(UUID id) {
        return new Work(
                id,
                "bob",
                "workspace-b",
                "title",
                "description",
                null,
                null,
                null,
                null,
                null,
                null,
                List.of(),
                Map.of(),
                CreationValues.CONTENT_STATUS_PUBLISHED,
                CreationValues.VISIBILITY_PUBLIC,
                1,
                2,
                3,
                4,
                5,
                NOW,
                NOW,
                NOW);
    }

    private static Template template(UUID id) {
        return new Template(
                id,
                "bob",
                "workspace-b",
                "template",
                "title",
                "description",
                "image",
                null,
                "prompt",
                Map.of(),
                Map.of(),
                null,
                List.of(),
                Map.of(),
                CreationValues.CONTENT_STATUS_PUBLISHED,
                CreationValues.VISIBILITY_PUBLIC,
                NOW,
                NOW,
                NOW);
    }

    private static GenerationTask succeededTask(UUID taskId, UUID assetId) {
        return new GenerationTask(
                taskId,
                "alice",
                "workspace-a",
                null,
                null,
                null,
                null,
                GenerationTask.MediaType.IMAGE,
                GenerationTask.Operation.TEXT,
                UUID.randomUUID(),
                "prompt",
                Map.of("size", "1K"),
                List.of(),
                GenerationTask.Status.SUCCEEDED,
                true,
                "provider-task",
                List.of(assetId.toString()),
                null,
                null,
                null,
                "idempotency",
                NOW,
                NOW,
                NOW);
    }

    private static Asset asset(UUID assetId, UUID taskId) {
        return new Asset(
                assetId,
                "alice",
                "workspace-a",
                "image",
                "creation",
                "file-1",
                taskId,
                null,
                "result",
                null,
                "prompt",
                Map.of("size", "1K"),
                "image/png",
                42L,
                1024,
                1024,
                null,
                List.of(),
                Map.of(),
                CreationValues.ASSET_STATUS_ACTIVE,
                NOW,
                NOW);
    }
}
