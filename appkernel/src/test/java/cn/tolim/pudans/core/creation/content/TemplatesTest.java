package cn.tolim.pudans.core.creation.content;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.creation.Asset;
import cn.tolim.pudans.contract.creation.CreationValues;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.contract.creation.Template;
import cn.tolim.pudans.contract.creation.dto.DraftCreateRequest;
import cn.tolim.pudans.contract.creation.dto.TemplateDraftRequest;
import cn.tolim.pudans.contract.creation.dto.TemplateOwnerUpdateRequest;
import cn.tolim.pudans.contract.creation.dto.TemplateReviewRequest;
import cn.tolim.pudans.contract.creation.dto.TemplateUpdateRequest;
import cn.tolim.pudans.core.creation.archive.Assets;
import cn.tolim.pudans.core.creation.provider.GenerationModelCatalog;
import cn.tolim.pudans.core.creation.task.GenerationTasks;
import cn.tolim.pudans.core.storage.StorageTransfer;
import cn.tolim.pudans.core.storage.download.DownloadUrl;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.creation.AssetRepository;
import cn.tolim.pudans.infra.r2dbc.creation.CreationCursor;
import cn.tolim.pudans.infra.r2dbc.creation.TemplateRepository;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class TemplatesTest {

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");

    private static final RequestIdentity ALICE = new RequestIdentity("alice", "workspace-a");

    @Mock
    TemplateRepository templates;

    @Mock
    GenerationTasks generationTasks;

    @Mock
    Assets assets;

    @Mock
    ContentCategories categories;

    @Mock
    GenerationModelCatalog models;

    @Mock
    AssetRepository assetRepository;

    @Mock
    StorageTransfer storageTransfer;

    private Templates service;

    @BeforeEach
    void setUp() {
        service = new Templates(
                templates, generationTasks, assets, categories, models, assetRepository, storageTransfer);
        service.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
        lenient().when(categories.validate(isNull())).thenReturn(Mono.empty());
    }

    @Test
    void feedKeepsOnlyPublishedPublicTemplates() {
        var draft = template(UUID.randomUUID(), "bob", "draft", "public", null);
        var submitted = template(UUID.randomUUID(), "bob", "submitted", "public", null);
        var approved = template(UUID.randomUUID(), "bob", "approved", "public", null);
        var rejected = template(UUID.randomUUID(), "bob", "rejected", "public", null);
        var archived = template(UUID.randomUUID(), "bob", "archived", "public", null);
        var privatePublished = template(UUID.randomUUID(), "bob", "published", "private", NOW);
        var unpublished = template(UUID.randomUUID(), "bob", "published", "public", null);
        var published = template(UUID.randomUUID(), "bob", "published", "public", NOW);
        when(templates.feed(isNull(), isNull(), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of(
                        draft, submitted, approved, rejected, archived, privatePublished,
                        unpublished, published)));

        StepVerifier.create(service.feed(ALICE, null, null, null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).extracting(Template::id).containsExactly(published.id());
                    assertThat(feed.emptyState()).isNull();
                })
                .verifyComplete();
    }

    @Test
    void publicTemplateFeedHidesOwnerWorkspaceAndInternalMetadata() {
        var published = template(
                UUID.randomUUID(),
                "bob",
                "published",
                "public",
                NOW,
                null,
                NOW,
                Map.<String, Object>of(
                        "generationTaskId", "task-1", "reviewNote", "内部审核意见"));
        when(templates.feed(isNull(), isNull(), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of(published)));

        StepVerifier.create(service.feed(ALICE, null, null, null, null, null))
                .assertNext(feed -> {
                    var item = feed.items().getFirst();
                    assertThat(item.ownerId()).isNull();
                    assertThat(item.workspaceId()).isNull();
                    assertThat(item.metadata()).isEmpty();
                    assertThat(item.prompt()).isEqualTo("prompt");
                })
                .verifyComplete();
    }

    @Test
    void publicTemplateFeedExposesSignedImageCoverPreview() {
        var coverAssetId = UUID.randomUUID();
        var published = template(
                UUID.randomUUID(),
                "bob",
                "published",
                "public",
                NOW,
                null,
                NOW,
                Map.<String, Object>of(
                        "generationTaskId", "task-1",
                        "reviewNote", "内部审核意见",
                        "modelId", "model-1"),
                "image",
                coverAssetId);
        when(templates.feed(isNull(), isNull(), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of(published)));
        when(assetRepository.findById(coverAssetId))
                .thenReturn(Mono.just(asset(
                        coverAssetId, UUID.randomUUID(), "image", "cover-file")));
        when(storageTransfer.downloadUrl("cover-file", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/cover-file")));

        StepVerifier.create(service.feed(ALICE, null, null, null, null, null))
                .assertNext(feed -> assertThat(feed.items().getFirst().metadata())
                        .isEqualTo(Map.of(
                                "modelId", "model-1",
                                "previewUrl", "https://storage.example/cover-file")))
                .verifyComplete();
    }

    @Test
    void publicTemplateFeedExposesSignedVideoCoverPreview() {
        var coverAssetId = UUID.randomUUID();
        var published = template(
                UUID.randomUUID(),
                "bob",
                "published",
                "public",
                NOW,
                null,
                NOW,
                Map.of(),
                "video",
                coverAssetId);
        when(templates.feed(isNull(), isNull(), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of(published)));
        when(assetRepository.findById(coverAssetId))
                .thenReturn(Mono.just(asset(
                        coverAssetId, UUID.randomUUID(), "video", "video-file")));
        when(storageTransfer.downloadUrl("video-file", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/video-file")));

        StepVerifier.create(service.feed(ALICE, null, null, null, null, null))
                .assertNext(feed -> assertThat(feed.items().getFirst().metadata())
                        .isEqualTo(Map.of(
                                "previewVideoUrl", "https://storage.example/video-file")))
                .verifyComplete();
    }

    @Test
    void publicTemplateFeedOmitsPreviewWhenTheCoverAssetIsMissing() {
        var coverAssetId = UUID.randomUUID();
        var published = template(
                UUID.randomUUID(),
                "bob",
                "published",
                "public",
                NOW,
                null,
                NOW,
                Map.of(),
                "image",
                coverAssetId);
        when(templates.feed(isNull(), isNull(), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of(published)));
        when(assetRepository.findById(coverAssetId)).thenReturn(Mono.empty());

        StepVerifier.create(service.feed(ALICE, null, null, null, null, null))
                .assertNext(feed -> assertThat(feed.items().getFirst().metadata())
                        .isEmpty())
                .verifyComplete();
    }

    @Test
    void publicTemplateFeedOmitsPreviewWhenTheCoverAssetHasNoStorageFile() {
        var coverAssetId = UUID.randomUUID();
        var published = template(
                UUID.randomUUID(),
                "bob",
                "published",
                "public",
                NOW,
                null,
                NOW,
                Map.of(),
                "image",
                coverAssetId);
        when(templates.feed(isNull(), isNull(), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of(published)));
        when(assetRepository.findById(coverAssetId))
                .thenReturn(Mono.just(asset(coverAssetId, UUID.randomUUID(), "image", "")));

        StepVerifier.create(service.feed(ALICE, null, null, null, null, null))
                .assertNext(feed -> assertThat(feed.items().getFirst().metadata())
                        .isEmpty())
                .verifyComplete();
    }

    @Test
    void publicTemplateFeedOmitsPreviewWhenSigningFails() {
        var coverAssetId = UUID.randomUUID();
        var published = template(
                UUID.randomUUID(),
                "bob",
                "published",
                "public",
                NOW,
                null,
                NOW,
                Map.of(),
                "image",
                coverAssetId);
        when(templates.feed(isNull(), isNull(), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of(published)));
        when(assetRepository.findById(coverAssetId))
                .thenReturn(Mono.just(asset(
                        coverAssetId, UUID.randomUUID(), "image", "cover-file")));
        when(storageTransfer.downloadUrl("cover-file", null))
                .thenReturn(Mono.error(new IllegalStateException("storage unavailable")));

        StepVerifier.create(service.feed(ALICE, null, null, null, null, null))
                .assertNext(feed -> assertThat(feed.items().getFirst().metadata())
                        .isEmpty())
                .verifyComplete();
    }

    @Test
    void allFeedIncludesEveryStatusAndVisibility() {
        var draft = template(UUID.randomUUID(), "bob", "draft", "private", null);
        var published = template(UUID.randomUUID(), "bob", "published", "public", NOW);
        when(templates.allFeed(isNull(), isNull(), isNull(), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of(draft, published)));

        StepVerifier.create(service.allFeed(null, null, null, null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).extracting(Template::id)
                            .containsExactly(draft.id(), published.id());
                    assertThat(feed.emptyState()).isNull();
                })
                .verifyComplete();
    }

    @Test
    void emptyTemplateFeedReturnsAnEmptyState() {
        when(templates.feed(isNull(), isNull(), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of()));

        StepVerifier.create(service.feed(ALICE, null, null, null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).isEmpty();
                    assertThat(feed.nextCursor()).isNull();
                    assertThat(feed.emptyState()).isNotBlank();
                })
                .verifyComplete();
    }

    @Test
    void normalizesTheTemplateMediaTypeFilter() {
        when(templates.feed(isNull(), isNull(), eq("audio"), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of()));

        StepVerifier.create(service.feed(ALICE, null, null, "AUDIO", null, null))
                .assertNext(feed -> assertThat(feed.items()).isEmpty())
                .verifyComplete();
    }

    @Test
    void rejectsAnInvalidTemplateMediaTypeFilterBeforeQuerying() {
        StepVerifier.create(service.feed(ALICE, null, null, "text", null, null))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-media-type-invalid");
                        }))
                .verify();

        verifyNoInteractions(templates);
    }

    @Test
    void passesTheMediaTypeFilterToTheAdministrativeTemplateFeed() {
        when(templates.allFeed(isNull(), isNull(), eq("video"), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of()));

        StepVerifier.create(service.allFeed(null, null, "VIDEO", null, null, null))
                .assertNext(feed -> assertThat(feed.items()).isEmpty())
                .verifyComplete();
    }

    @Test
    void passesTheStatusFilterToTheAdministrativeTemplateFeed() {
        when(templates.allFeed(isNull(), isNull(), isNull(), eq("submitted"), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of()));

        StepVerifier.create(service.allFeed(null, null, null, "SUBMITTED", null, null))
                .assertNext(feed -> assertThat(feed.items()).isEmpty())
                .verifyComplete();
    }

    @Test
    void rejectsAnInvalidTemplateStatusFilterBeforeQuerying() {
        StepVerifier.create(service.allFeed(null, null, null, "deleted", null, null))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-status-invalid");
                        }))
                .verify();

        verifyNoInteractions(templates);
    }

    @Test
    void feedKeepsItsCursorWhenTheRepositoryReturnsANonPublicRow() {
        var rows = new ArrayList<Template>();
        for (var index = 0; index < 20; index++) {
            rows.add(template(
                    UUID.randomUUID(),
                    "bob",
                    "published",
                    "public",
                    NOW.minusSeconds(index + 1L)));
        }
        rows.add(template(UUID.randomUUID(), "bob", "draft", "private", null));
        when(templates.feed(isNull(), isNull(), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(rows));

        StepVerifier.create(service.feed(ALICE, null, null, null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).hasSize(20);
                    assertThat(feed.nextCursor()).isNotBlank();
                    assertThat(CreationCursor.decode(feed.nextCursor()).id())
                            .isEqualTo(rows.get(19).id());
                })
                .verifyComplete();
    }

    @Test
    void allFeedEncodesTheUpdatedAtCursorOfTheLastReturnedTemplate() {
        var first = template(
                UUID.randomUUID(), "bob", "published", "public", NOW, null, NOW, Map.of());
        var second = template(
                UUID.randomUUID(),
                "bob",
                "draft",
                "private",
                null,
                null,
                NOW.minusSeconds(1),
                Map.of());
        var third = template(
                UUID.randomUUID(),
                "bob",
                "draft",
                "private",
                null,
                null,
                NOW.minusSeconds(2),
                Map.of());
        when(templates.allFeed(isNull(), isNull(), isNull(), isNull(), isNull(), eq(3)))
                .thenReturn(Mono.just(List.of(first, second, third)));

        StepVerifier.create(service.allFeed(null, null, null, null, null, 2))
                .assertNext(feed -> {
                    assertThat(feed.items()).extracting(Template::id)
                            .containsExactly(first.id(), second.id());
                    var position = CreationCursor.decode(feed.nextCursor());
                    assertThat(position.sortTime()).isEqualTo(second.updatedAt());
                    assertThat(position.id()).isEqualTo(second.id());
                })
                .verifyComplete();
    }

    @Test
    void administrativeTemplateFeedExposesTheSignedCoverPreview() {
        var coverAssetId = UUID.randomUUID();
        var metadata = Map.<String, Object>of("generationTaskId", "task-1");
        var item = template(
                UUID.randomUUID(),
                "bob",
                "published",
                "public",
                NOW,
                null,
                NOW,
                metadata,
                "image",
                coverAssetId);
        when(templates.allFeed(isNull(), isNull(), isNull(), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of(item)));
        when(assetRepository.findById(coverAssetId))
                .thenReturn(Mono.just(asset(
                        coverAssetId, UUID.randomUUID(), "image", "cover-file")));
        when(storageTransfer.downloadUrl("cover-file", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/cover-file")));

        StepVerifier.create(service.allFeed(null, null, null, null, null, null))
                .assertNext(feed -> assertThat(feed.items().getFirst().metadata())
                        .containsEntry("generationTaskId", "task-1")
                        .containsEntry("previewUrl", "https://storage.example/cover-file"))
                .verifyComplete();
    }

    @Test
    void ownedFeedListsDefaultNonArchivedStatusesForTheCurrentIdentity() {
        var draft = template(UUID.randomUUID(), "alice", "draft", "private", null);
        var submitted = template(UUID.randomUUID(), "alice", "submitted", "private", null);
        var approved = template(UUID.randomUUID(), "alice", "approved", "private", null);
        var rejected = template(UUID.randomUUID(), "alice", "rejected", "private", null);
        var published = template(UUID.randomUUID(), "alice", "published", "public", NOW);
        when(templates.ownedFeed(
                        eq("alice"), eq("workspace-a"), isNull(), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of(draft, submitted, approved, rejected, published)));

        StepVerifier.create(service.ownedFeed(ALICE, null, null, null, null))
                .assertNext(feed -> assertThat(feed.items()).extracting(Template::id)
                        .containsExactly(
                                draft.id(),
                                submitted.id(),
                                approved.id(),
                                rejected.id(),
                                published.id()))
                .verifyComplete();
    }

    @Test
    void ownedFeedAllowsExplicitArchivedStatus() {
        var archived = template(UUID.randomUUID(), "alice", "archived", "private", null);
        when(templates.ownedFeed(
                        eq("alice"), eq("workspace-a"), isNull(), eq("archived"), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of(archived)));

        StepVerifier.create(service.ownedFeed(ALICE, null, "ARCHIVED", null, null))
                .assertNext(feed -> assertThat(feed.items()).extracting(Template::id)
                        .containsExactly(archived.id()))
                .verifyComplete();
    }

    @Test
    void ownedTemplateFeedExposesTheSignedCoverPreviewWithInternalMetadata() {
        var coverAssetId = UUID.randomUUID();
        var metadata = Map.<String, Object>of("generationTaskId", "task-1");
        var published = template(
                UUID.randomUUID(),
                "alice",
                "published",
                "public",
                NOW,
                null,
                NOW,
                metadata,
                "image",
                coverAssetId);
        when(templates.ownedFeed(
                        eq("alice"), eq("workspace-a"), isNull(), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of(published)));
        when(assetRepository.findById(coverAssetId))
                .thenReturn(Mono.just(asset(
                        coverAssetId, UUID.randomUUID(), "image", "cover-file")));
        when(storageTransfer.downloadUrl("cover-file", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/cover-file")));

        StepVerifier.create(service.ownedFeed(ALICE, null, null, null, null))
                .assertNext(feed -> assertThat(feed.items().getFirst().metadata())
                        .containsEntry("generationTaskId", "task-1")
                        .containsEntry("previewUrl", "https://storage.example/cover-file"))
                .verifyComplete();
    }

    @Test
    void ownedFeedNormalizesTheMediaTypeAndStatusFilters() {
        when(templates.ownedFeed(
                        eq("alice"), eq("workspace-a"), eq("audio"), eq("submitted"), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of()));

        StepVerifier.create(service.ownedFeed(ALICE, "AUDIO", "SUBMITTED", null, null))
                .assertNext(feed -> assertThat(feed.items()).isEmpty())
                .verifyComplete();
    }

    @Test
    void ownedFeedEncodesTheUpdatedAtCursorOfTheLastReturnedTemplate() {
        var first = template(
                UUID.randomUUID(), "alice", "published", "public", NOW, null, NOW, Map.of());
        var second = template(
                UUID.randomUUID(),
                "alice",
                "draft",
                "private",
                null,
                null,
                NOW.minusSeconds(1),
                Map.of());
        var third = template(
                UUID.randomUUID(),
                "alice",
                "draft",
                "private",
                null,
                null,
                NOW.minusSeconds(2),
                Map.of());
        when(templates.ownedFeed(
                        eq("alice"), eq("workspace-a"), isNull(), isNull(), isNull(), eq(3)))
                .thenReturn(Mono.just(List.of(first, second, third)));

        StepVerifier.create(service.ownedFeed(ALICE, null, null, null, 2))
                .assertNext(feed -> {
                    assertThat(feed.items()).extracting(Template::id)
                            .containsExactly(first.id(), second.id());
                    var position = CreationCursor.decode(feed.nextCursor());
                    assertThat(position.sortTime()).isEqualTo(second.updatedAt());
                    assertThat(position.id()).isEqualTo(second.id());
                })
                .verifyComplete();
    }

    @Test
    void ownedFeedRejectsAnInvalidStatusFilterBeforeQuerying() {
        StepVerifier.create(service.ownedFeed(ALICE, null, "deleted", null, null))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-status-invalid");
                        }))
                .verify();

        verifyNoInteractions(templates);
    }

    @Test
    void approvesASubmittedTemplateForReview() {
        var templateId = UUID.randomUUID();
        var submitted = template(
                templateId,
                "bob",
                "submitted",
                "private",
                null,
                null,
                NOW,
                Map.of("generationTaskId", "task-1", "reviewNote", "请补充说明"));
        var approved = template(
                templateId,
                "bob",
                "approved",
                "private",
                null,
                null,
                NOW,
                Map.of("generationTaskId", "task-1"));
        when(templates.findById(templateId)).thenReturn(Mono.just(submitted));
        when(templates.updateStatus(
                        templateId,
                        "submitted",
                        "approved",
                        "private",
                        null,
                        NOW))
                .thenReturn(Mono.just(approved));

        StepVerifier.create(service.approve(templateId))
                .assertNext(result -> {
                    assertThat(result.status()).isEqualTo("approved");
                    assertThat(result.metadata())
                            .containsEntry("generationTaskId", "task-1")
                            .doesNotContainKey("reviewNote");
                })
                .verifyComplete();
    }

    @Test
    void rejectsApprovingATemplateThatHasNotBeenSubmitted() {
        var templateId = UUID.randomUUID();
        when(templates.findById(templateId))
                .thenReturn(Mono.just(template(templateId, "bob", "draft", "private", null)));

        StepVerifier.create(service.approve(templateId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("template-not-submitted");
                        }))
                .verify();
    }

    @Test
    void rejectsATemplateWithATrimmedReviewNote() {
        var templateId = UUID.randomUUID();
        var submitted = template(templateId, "bob", "submitted", "private", null);
        var rejected = template(templateId, "bob", "rejected", "private", null);
        when(templates.findById(templateId)).thenReturn(Mono.just(submitted));
        when(templates.reject(templateId, "内容不合规", NOW)).thenReturn(Mono.just(rejected));

        StepVerifier.create(service.reject(templateId, new TemplateReviewRequest("  内容不合规  ")))
                .assertNext(result -> assertThat(result.status()).isEqualTo("rejected"))
                .verifyComplete();

        verify(templates).reject(templateId, "内容不合规", NOW);
    }

    @Test
    void allowsRejectingATemplateWithoutAReviewNote() {
        var templateId = UUID.randomUUID();
        var submitted = template(templateId, "bob", "submitted", "private", null);
        var rejected = template(templateId, "bob", "rejected", "private", null);
        when(templates.findById(templateId)).thenReturn(Mono.just(submitted));
        when(templates.reject(templateId, null, NOW)).thenReturn(Mono.just(rejected));

        StepVerifier.create(service.reject(templateId, new TemplateReviewRequest("   ")))
                .assertNext(result -> assertThat(result.status()).isEqualTo("rejected"))
                .verifyComplete();

        verify(templates).reject(templateId, null, NOW);
    }

    @Test
    void rejectsRejectingATemplateThatHasNotBeenSubmitted() {
        var templateId = UUID.randomUUID();
        when(templates.findById(templateId))
                .thenReturn(Mono.just(template(templateId, "bob", "draft", "private", null)));

        StepVerifier.create(service.reject(templateId, null))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("template-not-submitted");
                        }))
                .verify();

        verify(templates, never()).reject(any(), any(), any());
    }

    @Test
    void rejectsAReviewNoteLongerThanTheLimit() {
        var templateId = UUID.randomUUID();
        var note = "x".repeat(2001);

        StepVerifier.create(service.reject(templateId, new TemplateReviewRequest(note)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-review-note-too-long");
                        }))
                .verify();

        verifyNoInteractions(templates);
    }

    @Test
    void rejectsPublishingATemplateThatHasNotBeenApproved() {
        var templateId = UUID.randomUUID();
        when(templates.findById(templateId))
                .thenReturn(Mono.just(template(templateId, "bob", "draft", "private", null)));

        StepVerifier.create(service.publish(templateId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("template-not-approved");
                        }))
                .verify();
    }

    @Test
    void publishesAnApprovedTemplate() {
        var templateId = UUID.randomUUID();
        var approved = template(templateId, "bob", "approved", "private", null);
        var published = template(templateId, "bob", "published", "public", NOW);
        when(templates.findById(templateId)).thenReturn(Mono.just(approved));
        when(templates.updateStatus(templateId, "approved", "published", "public", NOW, NOW))
                .thenReturn(Mono.just(published));

        StepVerifier.create(service.publish(templateId))
                .assertNext(result -> {
                    assertThat(result.status()).isEqualTo("published");
                    assertThat(result.visibility()).isEqualTo("public");
                })
                .verifyComplete();

        verify(templates).updateStatus(templateId, "approved", "published", "public", NOW, NOW);
    }

    @Test
    void unpublishesAPublishedTemplate() {
        var templateId = UUID.randomUUID();
        var published = template(templateId, "bob", "published", "public", NOW);
        var draft = template(templateId, "bob", "draft", "private", null);
        when(templates.findById(templateId)).thenReturn(Mono.just(published));
        when(templates.updateStatus(templateId, "published", "draft", "private", null, NOW))
                .thenReturn(Mono.just(draft));

        StepVerifier.create(service.unpublish(templateId))
                .assertNext(result -> {
                    assertThat(result.status()).isEqualTo("draft");
                    assertThat(result.visibility()).isEqualTo("private");
                    assertThat(result.publishedAt()).isNull();
                })
                .verifyComplete();
    }

    @Test
    void rejectsUnpublishingATemplateThatHasNotBeenPublished() {
        var templateId = UUID.randomUUID();
        when(templates.findById(templateId))
                .thenReturn(Mono.just(template(templateId, "bob", "approved", "private", null)));

        StepVerifier.create(service.unpublish(templateId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("template-not-published");
                        }))
                .verify();

        verify(templates, never()).updateStatus(any(), any(), any(), any(), any(), any());
    }

    @Test
    void rejectsArchivingAPubliclyPublishedTemplate() {
        var templateId = UUID.randomUUID();
        when(templates.findById(templateId))
                .thenReturn(Mono.just(template(templateId, "bob", "published", "public", NOW)));

        StepVerifier.create(service.archive(templateId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("template-published-archive-conflict");
                        }))
                .verify();
    }

    @Test
    void rejectsMovingATemplateWithoutATargetCategory() {
        StepVerifier.create(service.moveCategory(UUID.randomUUID(), "  "))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("content-category-required");
                        }))
                .verify();

        verifyNoInteractions(templates);
    }

    @Test
    void hidesAnotherUsersDraftTemplate() {
        var templateId = UUID.randomUUID();
        when(templates.findById(templateId))
                .thenReturn(Mono.just(template(templateId, "bob", "draft", "private", null)));

        StepVerifier.create(service.view(ALICE, templateId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("template-not-found");
                        }))
                .verify();
    }

    @Test
    void ownerCanViewOwnDraftTemplate() {
        var templateId = UUID.randomUUID();
        when(templates.findById(templateId))
                .thenReturn(Mono.just(template(templateId, "alice", "draft", "private", null)));

        StepVerifier.create(service.view(ALICE, templateId))
                .assertNext(template -> assertThat(template.id()).isEqualTo(templateId))
                .verifyComplete();
    }

    @Test
    void ownerCanViewOwnArchivedTemplate() {
        var templateId = UUID.randomUUID();
        when(templates.findById(templateId))
                .thenReturn(Mono.just(template(templateId, "alice", "archived", "private", null)));

        StepVerifier.create(service.view(ALICE, templateId))
                .assertNext(template -> {
                    assertThat(template.id()).isEqualTo(templateId);
                    assertThat(template.status()).isEqualTo(CreationValues.CONTENT_STATUS_ARCHIVED);
                })
                .verifyComplete();
    }

    @Test
    void hidesInternalMetadataWhenAnotherUserViewsAPublicTemplate() {
        var templateId = UUID.randomUUID();
        when(templates.findById(templateId))
                .thenReturn(Mono.just(template(
                        templateId,
                        "bob",
                        "published",
                        "public",
                        NOW,
                        null,
                        NOW,
                        Map.<String, Object>of(
                                "generationTaskId", "task-1", "reviewNote", "内部审核意见"))));

        StepVerifier.create(service.view(ALICE, templateId))
                .assertNext(template -> {
                    assertThat(template.ownerId()).isNull();
                    assertThat(template.workspaceId()).isNull();
                    assertThat(template.metadata()).isEmpty();
                })
                .verifyComplete();
    }

    @Test
    void publicTemplateViewExposesTheSignedCoverPreview() {
        var templateId = UUID.randomUUID();
        var coverAssetId = UUID.randomUUID();
        when(templates.findById(templateId))
                .thenReturn(Mono.just(template(
                        templateId,
                        "bob",
                        "published",
                        "public",
                        NOW,
                        null,
                        NOW,
                        Map.of(
                                "generationTaskId", "task-1",
                                "reviewNote", "内部审核意见",
                                "modelId", "model-1"),
                        "image",
                        coverAssetId)));
        when(assetRepository.findById(coverAssetId))
                .thenReturn(Mono.just(asset(
                        coverAssetId, UUID.randomUUID(), "image", "cover-file")));
        when(storageTransfer.downloadUrl("cover-file", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/cover-file")));

        StepVerifier.create(service.view(ALICE, templateId))
                .assertNext(template -> assertThat(template.metadata())
                        .isEqualTo(Map.of(
                                "modelId", "model-1",
                                "previewUrl", "https://storage.example/cover-file")))
                .verifyComplete();
    }

    @Test
    void keepsInternalMetadataAndAddsPreviewWhenTheOwnerViewsAPublicTemplate() {
        var templateId = UUID.randomUUID();
        var coverAssetId = UUID.randomUUID();
        var metadata = Map.<String, Object>of("generationTaskId", "task-1");
        when(templates.findById(templateId))
                .thenReturn(Mono.just(template(
                        templateId,
                        "alice",
                        "published",
                        "public",
                        NOW,
                        null,
                        NOW,
                        metadata,
                        "image",
                        coverAssetId)));
        when(assetRepository.findById(coverAssetId))
                .thenReturn(Mono.just(asset(
                        coverAssetId, UUID.randomUUID(), "image", "cover-file")));
        when(storageTransfer.downloadUrl("cover-file", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/cover-file")));

        StepVerifier.create(service.view(ALICE, templateId))
                .assertNext(template -> assertThat(template.metadata())
                        .containsEntry("generationTaskId", "task-1")
                        .containsEntry("previewUrl", "https://storage.example/cover-file"))
                .verifyComplete();
    }

    @Test
    void createsADraftFromAnOwnedSucceededGenerationTask() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var task = succeededTask(taskId, assetId);
        var modelSchema = Map.<String, Object>of(
                "mediaTypes",
                Map.of(
                        "image",
                        Map.of(
                                "supportedModes",
                                List.of("text"),
                                "parameters",
                                Map.of("size", Map.of("type", "string")))));
        var request = new TemplateDraftRequest(
                taskId,
                assetId,
                "  Poster template  ",
                "description",
                List.of(" poster ", ""),
                Map.of("ratio", "1:1", "clientOnly", "ignored"),
                "image-design");
        when(generationTasks.requireOwned(ALICE, taskId)).thenReturn(Mono.just(task));
        when(assets.require(ALICE, assetId)).thenReturn(Mono.just(asset(assetId, taskId)));
        when(categories.validate("image-design")).thenReturn(Mono.empty());
        when(models.parameterSchema(task.modelId())).thenReturn(Mono.just(modelSchema));
        when(templates.insert(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.draft(ALICE, request))
                .assertNext(template -> {
                    assertThat(template.ownerId()).isEqualTo("alice");
                    assertThat(template.workspaceId()).isEqualTo("workspace-a");
                    assertThat(template.title()).isEqualTo("Poster template");
                    assertThat(template.mediaType()).isEqualTo("image");
                    assertThat(template.categoryKey()).isEqualTo("image-design");
                    assertThat(template.prompt()).isEqualTo("prompt");
                    assertThat(template.settings()).containsEntry("size", "1K");
                    assertThat(template.parameterSchema()).isEqualTo(modelSchema);
                    assertThat(template.parameterSchema()).doesNotContainKey("clientOnly");
                    assertThat(template.coverAssetId()).isEqualTo(assetId);
                    assertThat(template.tags()).containsExactly("poster");
                    assertThat(template.metadata())
                            .containsEntry("generationTaskId", taskId.toString())
                            .containsEntry("resultAssetId", assetId.toString());
                    assertThat(template.status()).isEqualTo(CreationValues.CONTENT_STATUS_DRAFT);
                    assertThat(template.visibility()).isEqualTo(CreationValues.VISIBILITY_PRIVATE);
                    assertThat(template.publishedAt()).isNull();
                })
                .verifyComplete();
    }

    @Test
    void publishesAPrivateTemplateImmediatelyByDefault() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        stubPublishResult(taskId, assetId);
        var request = new TemplateDraftRequest(
                taskId, assetId, "Poster", "description", List.of(), Map.of(), null, null);

        StepVerifier.create(service.publishFromResult(ALICE, request, false))
                .assertNext(template -> {
                    assertThat(template.status()).isEqualTo(CreationValues.CONTENT_STATUS_PUBLISHED);
                    assertThat(template.visibility()).isEqualTo(CreationValues.VISIBILITY_PRIVATE);
                    assertThat(template.publishedAt()).isEqualTo(NOW);
                })
                .verifyComplete();
    }

    @Test
    void submitsAPublicTemplateForReviewForRegularUsers() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        stubPublishResult(taskId, assetId);
        var request = new TemplateDraftRequest(
                taskId, assetId, "Poster", "description", List.of(), Map.of(), null, "public");

        StepVerifier.create(service.publishFromResult(ALICE, request, false))
                .assertNext(template -> {
                    assertThat(template.status()).isEqualTo(CreationValues.CONTENT_STATUS_SUBMITTED);
                    assertThat(template.visibility()).isEqualTo(CreationValues.VISIBILITY_PUBLIC);
                    assertThat(template.publishedAt()).isNull();
                })
                .verifyComplete();
    }

    @Test
    void letsAdministratorsPublishPublicTemplatesDirectly() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        stubPublishResult(taskId, assetId);
        var request = new TemplateDraftRequest(
                taskId, assetId, "Poster", "description", List.of(), Map.of(), null, "public");

        StepVerifier.create(service.publishFromResult(ALICE, request, true))
                .assertNext(template -> {
                    assertThat(template.status()).isEqualTo(CreationValues.CONTENT_STATUS_PUBLISHED);
                    assertThat(template.visibility()).isEqualTo(CreationValues.VISIBILITY_PUBLIC);
                    assertThat(template.publishedAt()).isEqualTo(NOW);
                })
                .verifyComplete();
    }

    @Test
    void rejectsAnUnknownPublishVisibility() {
        var request = new TemplateDraftRequest(
                UUID.randomUUID(), UUID.randomUUID(), "Poster", null, List.of(), Map.of(), null, "followers");

        StepVerifier.create(service.publishFromResult(ALICE, request, false))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-visibility-invalid");
                        }))
                .verify();

        verifyNoInteractions(generationTasks, assets, templates);
    }

    @Test
    void rejectsDraftCreationWhenTheModelHasNoParameterSchema() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var task = succeededTask(taskId, assetId);
        var request = new TemplateDraftRequest(
                taskId, assetId, "title", null, List.of(), Map.of("ratio", "1:1"), null);
        when(generationTasks.requireOwned(ALICE, taskId)).thenReturn(Mono.just(task));
        when(assets.require(ALICE, assetId)).thenReturn(Mono.just(asset(assetId, taskId)));
        when(models.parameterSchema(task.modelId())).thenReturn(Mono.empty());

        StepVerifier.create(service.draft(ALICE, request))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode())
                                    .isEqualTo("template-model-capability-unavailable");
                        }))
                .verify();

        verify(templates, never()).insert(any());
    }

    @Test
    void rejectsDraftCreationWhenTheModelDoesNotSupportTheGenerationMode() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var task = succeededTask(taskId, assetId);
        var request = new TemplateDraftRequest(
                taskId, assetId, "title", null, List.of(), Map.of("ratio", "1:1"), null);
        var modelSchema = Map.<String, Object>of(
                "mediaTypes",
                Map.of("image", Map.of("supportedModes", List.of("reference"))));
        when(generationTasks.requireOwned(ALICE, taskId)).thenReturn(Mono.just(task));
        when(assets.require(ALICE, assetId)).thenReturn(Mono.just(asset(assetId, taskId)));
        when(models.parameterSchema(task.modelId())).thenReturn(Mono.just(modelSchema));

        StepVerifier.create(service.draft(ALICE, request))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode())
                                    .isEqualTo("template-model-mode-unsupported");
                        }))
                .verify();

        verify(templates, never()).insert(any());
    }

    @Test
    void rejectsDraftCreationForAnotherOwnersTask() {
        var taskId = UUID.randomUUID();
        var request = new TemplateDraftRequest(
                taskId, UUID.randomUUID(), "title", null, List.of(), Map.of(), null);
        when(generationTasks.requireOwned(ALICE, taskId))
                .thenReturn(Mono.error(new ApiException(
                        org.springframework.http.HttpStatus.NOT_FOUND,
                        "generation-task-not-found",
                        "生成任务不存在。")));

        StepVerifier.create(service.draft(ALICE, request))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api ->
                                assertThat(api.getCode()).isEqualTo("generation-task-not-found")))
                .verify();

        verify(templates, never()).insert(any());
    }

    @Test
    void rejectsDraftCreationBeforeTheGenerationSucceeds() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var task = generationTask(taskId, assetId, GenerationTask.Status.PROVIDER_RUNNING);
        var request = new TemplateDraftRequest(
                taskId, assetId, "title", null, List.of(), Map.of(), null);
        when(generationTasks.requireOwned(ALICE, taskId)).thenReturn(Mono.just(task));

        StepVerifier.create(service.draft(ALICE, request))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("template-generation-not-succeeded");
                        }))
                .verify();
    }

    @Test
    void rejectsAResultAssetThatDoesNotBelongToTheGenerationTask() {
        var taskId = UUID.randomUUID();
        var task = succeededTask(taskId, UUID.randomUUID());
        var request = new TemplateDraftRequest(
                taskId, UUID.randomUUID(), "title", null, List.of(), Map.of(), null);
        when(generationTasks.requireOwned(ALICE, taskId)).thenReturn(Mono.just(task));

        StepVerifier.create(service.draft(ALICE, request))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-result-asset-invalid");
                        }))
                .verify();
    }

    @Test
    void rejectsAResultAssetThatIsNotOwnedByTheCaller() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var request = new TemplateDraftRequest(
                taskId, assetId, "title", null, List.of(), Map.of(), null);
        when(generationTasks.requireOwned(ALICE, taskId))
                .thenReturn(Mono.just(succeededTask(taskId, assetId)));
        when(assets.require(ALICE, assetId)).thenReturn(Mono.error(new ApiException(
                org.springframework.http.HttpStatus.NOT_FOUND,
                "asset-not-found",
                "资产不存在。")));

        StepVerifier.create(service.draft(ALICE, request))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api ->
                                assertThat(api.getCode()).isEqualTo("asset-not-found")))
                .verify();
    }

    @Test
    void submitsOnlyAnOwnedDraftTemplate() {
        var templateId = UUID.randomUUID();
        var draft = template(templateId, "alice", "draft", "private", null);
        var submitted = template(templateId, "alice", "submitted", "private", null);
        when(templates.findById(templateId)).thenReturn(Mono.just(draft));
        when(templates.updateStatus(templateId, "draft", "submitted", "private", null, NOW))
                .thenReturn(Mono.just(submitted));

        StepVerifier.create(service.submit(ALICE, templateId))
                .assertNext(result -> assertThat(result.status()).isEqualTo("submitted"))
                .verifyComplete();
    }

    @Test
    void submitsAPrivatelyPublishedTemplateForReview() {
        var templateId = UUID.randomUUID();
        var published = template(templateId, "alice", "published", "private", NOW);
        var submitted = template(templateId, "alice", "submitted", "private", null);
        when(templates.findById(templateId)).thenReturn(Mono.just(published));
        when(templates.updateStatus(templateId, "published", "submitted", "private", null, NOW))
                .thenReturn(Mono.just(submitted));

        StepVerifier.create(service.submit(ALICE, templateId))
                .assertNext(result -> assertThat(result.status()).isEqualTo("submitted"))
                .verifyComplete();
    }

    @Test
    void clearsTheReviewNoteWhenResubmittingARejectedTemplate() {
        var templateId = UUID.randomUUID();
        var rejected = template(
                templateId,
                "alice",
                "rejected",
                "private",
                null,
                null,
                NOW,
                Map.of(
                        "generationTaskId", "task-1",
                        "resultAssetId", "asset-1",
                        "reviewNote", "请补充说明"));
        var submitted = template(
                templateId,
                "alice",
                "submitted",
                "private",
                null,
                null,
                NOW,
                Map.of(
                        "generationTaskId", "task-1",
                        "resultAssetId", "asset-1"));
        when(templates.findById(templateId)).thenReturn(Mono.just(rejected));
        when(templates.updateStatus(templateId, "rejected", "submitted", "private", null, NOW))
                .thenReturn(Mono.just(submitted));

        StepVerifier.create(service.submit(ALICE, templateId))
                .assertNext(result -> {
                    assertThat(result.status()).isEqualTo("submitted");
                    assertThat(result.metadata())
                            .containsEntry("generationTaskId", "task-1")
                            .containsEntry("resultAssetId", "asset-1")
                            .doesNotContainKey("reviewNote");
                })
                .verifyComplete();
    }

    @Test
    void rejectsARepeatedSubmissionOfAnAlreadySubmittedTemplate() {
        var templateId = UUID.randomUUID();
        var draft = template(templateId, "alice", "draft", "private", null);
        var submitted = template(templateId, "alice", "submitted", "private", null);
        when(templates.findById(templateId)).thenReturn(Mono.just(draft), Mono.just(submitted));
        when(templates.updateStatus(templateId, "draft", "submitted", "private", null, NOW))
                .thenReturn(Mono.just(submitted));

        StepVerifier.create(service.submit(ALICE, templateId))
                .assertNext(result -> assertThat(result.status()).isEqualTo("submitted"))
                .verifyComplete();

        StepVerifier.create(service.submit(ALICE, templateId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("template-not-draft");
                        }))
                .verify();

        verify(templates, times(1)).updateStatus(any(), any(), any(), any(), any(), any());
    }

    @Test
    void rejectsSubmittingAnotherOwnersTemplate() {
        var templateId = UUID.randomUUID();
        when(templates.findById(templateId))
                .thenReturn(Mono.just(template(templateId, "bob", "draft", "private", null)));

        StepVerifier.create(service.submit(ALICE, templateId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("template-not-found");
                        }))
                .verify();
    }

    @Test
    void archivesANonPublishedTemplate() {
        var templateId = UUID.randomUUID();
        var approved = template(templateId, "bob", "approved", "private", null);
        var archived = template(templateId, "bob", "archived", "private", null);
        when(templates.findById(templateId)).thenReturn(Mono.just(approved));
        when(templates.updateStatus(templateId, "approved", "archived", "private", null, NOW))
                .thenReturn(Mono.just(archived));

        StepVerifier.create(service.archive(templateId))
                .assertNext(result -> assertThat(result.status()).isEqualTo("archived"))
                .verifyComplete();
    }

    @Test
    void movesATemplateToAnActiveCategory() {
        var templateId = UUID.randomUUID();
        var draft = template(templateId, "bob", "draft", "private", null);
        var moved = template(templateId, "bob", "draft", "private", null, "video-cinema");
        when(templates.findById(templateId)).thenReturn(Mono.just(draft));
        when(categories.validate("video-cinema")).thenReturn(Mono.empty());
        when(templates.updateCategory(templateId, "video-cinema", NOW)).thenReturn(Mono.just(moved));

        StepVerifier.create(service.moveCategory(templateId, "video-cinema"))
                .assertNext(result -> assertThat(result.categoryKey()).isEqualTo("video-cinema"))
                .verifyComplete();
    }

    @Test
    void updatesTheContentOfAnEditableTemplate() {
        var templateId = UUID.randomUUID();
        var draft = template(templateId, "bob", "draft", "private", null);
        var request = new TemplateUpdateRequest(
                "  新标题  ",
                "  新描述  ",
                List.of("poster", " poster ", " "),
                "video-cinema",
                null,
                null,
                null,
                null);
        when(templates.findById(templateId)).thenReturn(Mono.just(draft));
        when(categories.validate("video-cinema")).thenReturn(Mono.empty());
        when(templates.updateContent(any(Template.class), eq(NOW)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.update(templateId, request))
                .assertNext(updated -> {
                    assertThat(updated.title()).isEqualTo("新标题");
                    assertThat(updated.description()).isEqualTo("新描述");
                    assertThat(updated.tags()).containsExactly("poster");
                    assertThat(updated.categoryKey()).isEqualTo("video-cinema");
                    assertThat(updated.status()).isEqualTo("draft");
                    assertThat(updated.updatedAt()).isEqualTo(NOW);
                })
                .verifyComplete();
        verify(templates).updateContent(
                argThat(template -> template.id().equals(templateId)
                        && template.ownerId().equals("bob")
                        && template.prompt().equals("prompt")),
                eq(NOW));
    }

    @Test
    void updatesAPrivatelyPublishedTemplate() {
        var templateId = UUID.randomUUID();
        var published = templateWithSchema(
                templateId, "bob", "published", "private", NOW, ratioSchema());
        var request = new TemplateUpdateRequest(
                "新标题",
                "新描述",
                List.of("poster"),
                null,
                null,
                "新提示词",
                Map.of("ratio", "1:1"),
                null);
        when(templates.findById(templateId)).thenReturn(Mono.just(published));
        when(templates.updateContent(any(Template.class), eq(NOW)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.update(templateId, request))
                .assertNext(updated -> {
                    assertThat(updated.title()).isEqualTo("新标题");
                    assertThat(updated.status()).isEqualTo("published");
                    assertThat(updated.visibility()).isEqualTo("private");
                })
                .verifyComplete();
    }

    @Test
    void rejectsEditingAPubliclyPublishedTemplate() {
        var templateId = UUID.randomUUID();
        var published = template(templateId, "bob", "published", "public", NOW);
        when(templates.findById(templateId)).thenReturn(Mono.just(published));

        StepVerifier.create(service.update(
                        templateId,
                        new TemplateUpdateRequest("新标题", null, List.of(), null, null, null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("template-not-editable");
                        }))
                .verify();
        verify(templates, never()).updateContent(any(), any());
    }

    @Test
    void rejectsEditingAnArchivedTemplate() {
        var archivedId = UUID.randomUUID();
        when(templates.findById(archivedId))
                .thenReturn(Mono.just(template(archivedId, "bob", "archived", "private", null)));

        StepVerifier.create(service.update(
                        archivedId,
                        new TemplateUpdateRequest(
                                "新标题", null, List.of(), null, null, null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("template-not-editable");
                        }))
                .verify();
        verify(templates, never()).updateContent(any(), any());
    }

    @Test
    void returnsTheEditConflictWhenTheAdministrativeTemplateStateChangedConcurrently() {
        var templateId = UUID.randomUUID();
        var draft = template(templateId, "bob", "draft", "private", null);
        when(templates.findById(templateId)).thenReturn(Mono.just(draft));
        when(templates.updateContent(any(Template.class), eq(NOW))).thenReturn(Mono.empty());

        StepVerifier.create(service.update(
                        templateId,
                        new TemplateUpdateRequest(
                                "新标题", null, List.of(), null, null, null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("template-not-editable");
                            assertThat(api.getMessage()).contains("模板状态已变更，无法编辑。");
                        }))
                .verify();
    }

    @Test
    void rejectsAnUpdateWithoutATitle() {
        StepVerifier.create(service.update(
                        UUID.randomUUID(),
                        new TemplateUpdateRequest(" ", null, null, null, null, null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-title-required");
                        }))
                .verify();
        verifyNoInteractions(templates);
    }

    @Test
    void updatesPromptSettingsAndCoverForAnEditableTemplate() {
        var templateId = UUID.randomUUID();
        var oldCoverAssetId = UUID.randomUUID();
        var newCoverAssetId = UUID.randomUUID();
        var draft = template(
                templateId,
                "bob",
                CreationValues.CONTENT_STATUS_DRAFT,
                CreationValues.VISIBILITY_PRIVATE,
                null,
                null,
                NOW,
                Map.of(),
                "image",
                oldCoverAssetId);
        var request = new TemplateUpdateRequest(
                "新标题",
                null,
                List.of(),
                null,
                newCoverAssetId,
                "  新提示词  ",
                Map.of("ratio", "1:1"),
                ratioSchema());
        when(templates.findById(templateId)).thenReturn(Mono.just(draft));
        when(assets.requireAny(eq(newCoverAssetId)))
                .thenReturn(Mono.just(asset(newCoverAssetId, null, "image", "cover-file")));
        when(templates.updateContent(any(Template.class), eq(NOW)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.update(templateId, request))
                .assertNext(updated -> {
                    assertThat(updated.prompt()).isEqualTo("新提示词");
                    assertThat(updated.settings()).containsEntry("ratio", "1:1");
                    assertThat(updated.parameterSchema()).containsKey("mediaTypes");
                    assertThat(updated.coverAssetId()).isEqualTo(newCoverAssetId);
                })
                .verifyComplete();
    }

    @Test
    void createsAPrivateDraftTemplateFromRealContentFields() {
        var coverAssetId = UUID.randomUUID();
        var request = new DraftCreateRequest(
                "  Poster template  ",
                "  description  ",
                "IMAGE",
                "  poster prompt  ",
                Map.of("ratio", "1:1"),
                ratioSchema(),
                coverAssetId,
                "image-design",
                List.of(" poster ", "poster", ""));
        when(categories.validate("image-design")).thenReturn(Mono.empty());
        when(assets.require(ALICE, coverAssetId))
                .thenReturn(Mono.just(asset(coverAssetId, null, "image", "cover-file")));
        when(templates.insert(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.create(ALICE, request))
                .assertNext(template -> {
                    assertThat(template.ownerId()).isEqualTo("alice");
                    assertThat(template.workspaceId()).isEqualTo("workspace-a");
                    assertThat(template.title()).isEqualTo("Poster template");
                    assertThat(template.description()).isEqualTo("description");
                    assertThat(template.mediaType()).isEqualTo("image");
                    assertThat(template.categoryKey()).isEqualTo("image-design");
                    assertThat(template.prompt()).isEqualTo("poster prompt");
                    assertThat(template.settings()).containsEntry("ratio", "1:1");
                    assertThat(template.parameterSchema()).isEqualTo(ratioSchema());
                    assertThat(template.coverAssetId()).isEqualTo(coverAssetId);
                    assertThat(template.tags()).containsExactly("poster");
                    assertThat(template.operation()).isEqualTo("text");
                    assertThat(template.toolMode()).isEqualTo("default");
                    assertThat(template.metadata()).containsEntry("source", "direct");
                    assertThat(template.status()).isEqualTo(CreationValues.CONTENT_STATUS_DRAFT);
                    assertThat(template.visibility()).isEqualTo(CreationValues.VISIBILITY_PRIVATE);
                    assertThat(template.publishedAt()).isNull();
                    assertThat(template.createdAt()).isEqualTo(NOW);
                    assertThat(template.updatedAt()).isEqualTo(NOW);
                    assertThat(template.name()).startsWith("template-");
                })
                .verifyComplete();
    }

    @Test
    void rejectsDirectCreationWithoutATitle() {
        StepVerifier.create(service.create(
                        ALICE,
                        new DraftCreateRequest(
                                " ",
                                null,
                                "image",
                                "prompt",
                                Map.of(),
                                Map.of(),
                                UUID.randomUUID(),
                                null,
                                List.of())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-title-required");
                        }))
                .verify();
        verifyNoInteractions(templates, categories, assets);
    }

    @Test
    void rejectsDirectCreationWithoutAPrompt() {
        StepVerifier.create(service.create(
                        ALICE,
                        new DraftCreateRequest(
                                "title",
                                null,
                                "image",
                                " ",
                                Map.of(),
                                Map.of(),
                                UUID.randomUUID(),
                                null,
                                List.of())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-prompt-required");
                        }))
                .verify();
        verifyNoInteractions(templates, categories, assets);
    }

    @Test
    void rejectsDirectCreationWithAnUnsupportedMediaType() {
        StepVerifier.create(service.create(
                        ALICE,
                        new DraftCreateRequest(
                                "title",
                                null,
                                "audio",
                                "prompt",
                                Map.of(),
                                Map.of(),
                                UUID.randomUUID(),
                                null,
                                List.of())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-media-type-invalid");
                        }))
                .verify();
        verifyNoInteractions(templates, categories, assets);
    }

    @Test
    void rejectsDirectCreationWithoutACoverAsset() {
        StepVerifier.create(service.create(
                        ALICE,
                        new DraftCreateRequest(
                                "title",
                                null,
                                "image",
                                "prompt",
                                Map.of(),
                                Map.of(),
                                null,
                                null,
                                List.of())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-cover-asset-required");
                        }))
                .verify();
        verifyNoInteractions(templates, categories, assets);
    }

    @Test
    void rejectsDirectCreationWhenTheCategoryDoesNotExist() {
        var coverAssetId = UUID.randomUUID();
        when(categories.validate("missing"))
                .thenReturn(Mono.error(new ApiException(
                        org.springframework.http.HttpStatus.BAD_REQUEST,
                        "content-category-invalid",
                        "分类不存在或已停用。")));

        StepVerifier.create(service.create(
                        ALICE,
                        new DraftCreateRequest(
                                "title",
                                null,
                                "image",
                                "prompt",
                                Map.of(),
                                Map.of(),
                                coverAssetId,
                                "missing",
                                List.of())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api ->
                                assertThat(api.getCode()).isEqualTo("content-category-invalid")))
                .verify();
        verify(assets, never()).require(ALICE, coverAssetId);
        verify(templates, never()).insert(any());
    }

    @Test
    void rejectsDirectCreationWhenTheCoverBelongsToAnotherIdentity() {
        var coverAssetId = UUID.randomUUID();
        when(categories.validate(null)).thenReturn(Mono.empty());
        when(assets.require(ALICE, coverAssetId))
                .thenReturn(Mono.error(new ApiException(
                        org.springframework.http.HttpStatus.NOT_FOUND,
                        "asset-not-found",
                        "资产不存在。")));

        StepVerifier.create(service.create(
                        ALICE,
                        new DraftCreateRequest(
                                "title",
                                null,
                                "image",
                                "prompt",
                                Map.of(),
                                Map.of(),
                                coverAssetId,
                                null,
                                List.of())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api ->
                                assertThat(api.getCode()).isEqualTo("asset-not-found")))
                .verify();
        verify(templates, never()).insert(any());
    }

    @Test
    void rejectsDirectCreationWhenTheCoverKindDoesNotMatchTheMediaType() {
        var coverAssetId = UUID.randomUUID();
        when(categories.validate(null)).thenReturn(Mono.empty());
        when(assets.require(ALICE, coverAssetId))
                .thenReturn(Mono.just(asset(coverAssetId, null, "video", "cover-file")));

        StepVerifier.create(service.create(
                        ALICE,
                        new DraftCreateRequest(
                                "title",
                                null,
                                "image",
                                "prompt",
                                Map.of(),
                                Map.of(),
                                coverAssetId,
                                null,
                                List.of())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-cover-kind-mismatch");
                        }))
                .verify();
        verify(templates, never()).insert(any());
    }

    @Test
    void ownerEditsTheEditableFieldsOfAnOwnedDraft() {
        var templateId = UUID.randomUUID();
        var coverAssetId = UUID.randomUUID();
        var draft = templateWithSchema(templateId, "alice", "draft", "private", null, ratioSchema());
        var request = new TemplateOwnerUpdateRequest(
                "  New title  ",
                "  New description  ",
                List.of(" poster ", "poster", " "),
                "image-design",
                coverAssetId,
                "  New prompt  ",
                Map.of("ratio", "16:9"));
        when(categories.validate("image-design")).thenReturn(Mono.empty());
        when(templates.findById(templateId)).thenReturn(Mono.just(draft));
        when(assets.require(ALICE, coverAssetId))
                .thenReturn(Mono.just(asset(coverAssetId, null, "image", "cover-file")));
        when(templates.updateOwnedContent(any(Template.class), eq(NOW)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.editOwned(ALICE, templateId, request))
                .assertNext(updated -> {
                    assertThat(updated.title()).isEqualTo("New title");
                    assertThat(updated.description()).isEqualTo("New description");
                    assertThat(updated.tags()).containsExactly("poster");
                    assertThat(updated.categoryKey()).isEqualTo("image-design");
                    assertThat(updated.coverAssetId()).isEqualTo(coverAssetId);
                    assertThat(updated.prompt()).isEqualTo("New prompt");
                    assertThat(updated.settings()).containsEntry("ratio", "16:9");
                    assertThat(updated.mediaType()).isEqualTo("image");
                    assertThat(updated.parameterSchema()).isEqualTo(ratioSchema());
                    assertThat(updated.status()).isEqualTo("draft");
                    assertThat(updated.updatedAt()).isEqualTo(NOW);
                })
                .verifyComplete();
    }

    @Test
    void ownerEditsAPrivatelyPublishedTemplate() {
        var templateId = UUID.randomUUID();
        var published = templateWithSchema(
                templateId, "alice", "published", "private", NOW, ratioSchema());
        var request = new TemplateOwnerUpdateRequest(
                "New title", null, List.of(), null, null, "New prompt", Map.of());
        when(templates.findById(templateId)).thenReturn(Mono.just(published));
        when(templates.updateOwnedContent(any(Template.class), eq(NOW)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.editOwned(ALICE, templateId, request))
                .assertNext(updated -> {
                    assertThat(updated.title()).isEqualTo("New title");
                    assertThat(updated.status()).isEqualTo("published");
                    assertThat(updated.visibility()).isEqualTo("private");
                })
                .verifyComplete();
    }

    @Test
    void ownerEditsAnApprovedPrivateTemplate() {
        var templateId = UUID.randomUUID();
        var approved = templateWithSchema(
                templateId, "alice", "approved", "private", null, ratioSchema());
        var request = new TemplateOwnerUpdateRequest(
                "New title", null, List.of(), null, null, "New prompt", Map.of());
        when(templates.findById(templateId)).thenReturn(Mono.just(approved));
        when(templates.updateOwnedContent(any(Template.class), eq(NOW)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.editOwned(ALICE, templateId, request))
                .assertNext(updated -> {
                    assertThat(updated.title()).isEqualTo("New title");
                    assertThat(updated.status()).isEqualTo("approved");
                    assertThat(updated.visibility()).isEqualTo("private");
                })
                .verifyComplete();
    }

    @Test
    void rejectsOwnerEditingPublicPublishedAndArchivedTemplates() {
        var publishedId = UUID.randomUUID();
        var archivedId = UUID.randomUUID();
        when(templates.findById(publishedId))
                .thenReturn(Mono.just(template(publishedId, "alice", "published", "public", NOW)));
        when(templates.findById(archivedId))
                .thenReturn(Mono.just(template(archivedId, "alice", "archived", "private", null)));

        for (var templateId : List.of(publishedId, archivedId)) {
            StepVerifier.create(service.editOwned(
                            ALICE,
                            templateId,
                            new TemplateOwnerUpdateRequest(
                                    "title", null, List.of(), null, null, "prompt", Map.of())))
                    .expectErrorSatisfies(error -> assertThat(error)
                            .isInstanceOfSatisfying(ApiException.class, api -> {
                                assertThat(api.getStatusCode().value()).isEqualTo(409);
                                assertThat(api.getCode()).isEqualTo("template-not-editable");
                            }))
                    .verify();
        }
        verify(templates, never()).updateOwnedContent(any(), any());
    }

    @Test
    void returnsTheEditConflictWhenTheOwnedTemplateStateChangedConcurrently() {
        var templateId = UUID.randomUUID();
        var published = template(templateId, "alice", "published", "private", NOW);
        when(templates.findById(templateId)).thenReturn(Mono.just(published));
        when(templates.updateOwnedContent(any(Template.class), eq(NOW))).thenReturn(Mono.empty());

        StepVerifier.create(service.editOwned(
                        ALICE,
                        templateId,
                        new TemplateOwnerUpdateRequest(
                                "title", null, List.of(), null, null, "prompt", Map.of())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("template-not-editable");
                            assertThat(api.getMessage()).contains("模板状态已变更，无法编辑。");
                        }))
                .verify();
    }

    @Test
    void rejectsOwnerEditingASubmittedTemplate() {
        var templateId = UUID.randomUUID();
        var submitted = template(templateId, "alice", "submitted", "private", null);
        when(templates.findById(templateId)).thenReturn(Mono.just(submitted));

        StepVerifier.create(service.editOwned(
                        ALICE,
                        templateId,
                        new TemplateOwnerUpdateRequest(
                                "title", null, List.of(), null, null, "prompt", Map.of())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("template-not-editable");
                        }))
                .verify();
        verify(templates, never()).updateOwnedContent(any(), any());
    }

    @Test
    void rejectsOwnerEditingAnotherOwnersTemplate() {
        var templateId = UUID.randomUUID();
        when(templates.findById(templateId))
                .thenReturn(Mono.just(template(templateId, "bob", "draft", "private", null)));

        StepVerifier.create(service.editOwned(
                        ALICE,
                        templateId,
                        new TemplateOwnerUpdateRequest(
                                "title", null, List.of(), null, null, "prompt", Map.of())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("template-not-found");
                        }))
                .verify();
        verify(templates, never()).updateOwnedContent(any(), any());
    }

    @Test
    void rejectsOwnerEditingWithoutAPrompt() {
        StepVerifier.create(service.editOwned(
                        ALICE,
                        UUID.randomUUID(),
                        new TemplateOwnerUpdateRequest(
                                "title", null, List.of(), null, null, " ", Map.of())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-prompt-required");
                        }))
                .verify();
        verifyNoInteractions(templates);
    }

    @Test
    void archivesAnOwnedNonPublishedTemplate() {
        var templateId = UUID.randomUUID();
        var draft = template(templateId, "alice", "draft", "private", null);
        var archived = template(templateId, "alice", "archived", "private", null);
        when(templates.findById(templateId)).thenReturn(Mono.just(draft));
        when(templates.updateStatus(templateId, "draft", "archived", "private", null, NOW))
                .thenReturn(Mono.just(archived));

        StepVerifier.create(service.archiveOwned(ALICE, templateId))
                .assertNext(result -> assertThat(result.status()).isEqualTo("archived"))
                .verifyComplete();
    }

    @Test
    void archivesAnOwnedPrivatelyPublishedTemplate() {
        var templateId = UUID.randomUUID();
        var published = template(templateId, "alice", "published", "private", NOW);
        var archived = template(templateId, "alice", "archived", "private", null);
        when(templates.findById(templateId)).thenReturn(Mono.just(published));
        when(templates.updateStatus(templateId, "published", "archived", "private", null, NOW))
                .thenReturn(Mono.just(archived));

        StepVerifier.create(service.archiveOwned(ALICE, templateId))
                .assertNext(result -> assertThat(result.status()).isEqualTo("archived"))
                .verifyComplete();
    }

    @Test
    void rejectsArchivingAnotherOwnersTemplate() {
        var templateId = UUID.randomUUID();
        when(templates.findById(templateId))
                .thenReturn(Mono.just(template(templateId, "bob", "draft", "private", null)));

        StepVerifier.create(service.archiveOwned(ALICE, templateId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("template-not-found");
                        }))
                .verify();
        verify(templates, never()).updateStatus(any(), any(), any(), any(), any(), any());
    }

    @Test
    void rejectsAudioGenerationResultsAsTemplates() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var task = generationTask(
                taskId,
                assetId,
                GenerationTask.Status.SUCCEEDED,
                GenerationTask.MediaType.AUDIO,
                GenerationTask.Operation.SPEECH);
        when(generationTasks.requireOwned(ALICE, taskId)).thenReturn(Mono.just(task));
        when(assets.require(ALICE, assetId))
                .thenReturn(Mono.just(asset(assetId, taskId, "audio", "result-file")));

        StepVerifier.create(service.draft(
                        ALICE,
                        new TemplateDraftRequest(
                                taskId, assetId, "Audio template", null, List.of(), Map.of(), null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-media-type-unsupported");
                            assertThat(api.getMessage()).contains("音频");
                        }))
                .verify();

        verify(models, never()).parameterSchema(any());
        verify(templates, never()).insert(any());
    }

    @Test
    void legacyTemplatesInferOperationAndToolModeFromMediaType() {
        var video = new Template(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                "legacy-video",
                "Legacy video",
                null,
                "video",
                null,
                "prompt",
                Map.of(),
                Map.of(),
                null,
                List.of(),
                Map.of(),
                "draft",
                "private",
                null,
                NOW,
                NOW);
        var audio = new Template(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                "legacy-audio",
                "Legacy audio",
                null,
                "audio",
                null,
                "prompt",
                Map.of(),
                Map.of(),
                null,
                List.of(),
                Map.of(),
                "draft",
                "private",
                null,
                NOW,
                NOW);

        assertThat(video.operation()).isEqualTo("text");
        assertThat(video.toolMode()).isEqualTo("text");
        assertThat(audio.operation()).isEqualTo("speech");
        assertThat(audio.toolMode()).isEqualTo("default");
        assertThat(video.usageCount()).isZero();
    }

    @Test
    void preservesTheGenerationOperationAndVideoSettingsInATemplate() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var task = generationTask(
                taskId,
                assetId,
                GenerationTask.Status.SUCCEEDED,
                GenerationTask.MediaType.VIDEO,
                GenerationTask.Operation.REFERENCE);
        var schema = Map.<String, Object>of(
                "mediaTypes",
                Map.of(
                        "video",
                        Map.of(
                                "supportedModes",
                                List.of("reference"),
                                "parameters",
                                Map.of(
                                        "ratio", Map.of("type", "string"),
                                        "resolution", Map.of("type", "enum", "enum", List.of("720P", "1080P")),
                                        "duration", Map.of("type", "integer", "min", 1, "max", 10)),
                                "limits",
                                Map.of("referenceCount", Map.of("min", 1, "max", 3)))));
        when(generationTasks.requireOwned(ALICE, taskId)).thenReturn(Mono.just(task));
        when(assets.require(ALICE, assetId))
                .thenReturn(Mono.just(asset(assetId, taskId, "video", "result-file")));
        when(models.parameterSchema(task.modelId())).thenReturn(Mono.just(schema));
        when(templates.insert(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.draft(
                        ALICE,
                        new TemplateDraftRequest(
                                taskId, assetId, "Reference template", null, List.of(), Map.of(), null)))
                .assertNext(template -> {
                    assertThat(template.mediaType()).isEqualTo("video");
                    assertThat(template.operation()).isEqualTo("reference");
                    assertThat(template.toolMode()).isEqualTo("reference");
                    assertThat(template.settings()).containsEntry("ratio", "16:9");
                    assertThat(template.metadata())
                            .containsEntry("source", "generation")
                            .containsEntry("modelId", task.modelId().toString());
                })
                .verifyComplete();
    }

    @Test
    void rejectsDirectTemplateSettingsThatAreNotDeclaredByTheSchema() {
        var coverAssetId = UUID.randomUUID();

        StepVerifier.create(service.create(
                        ALICE,
                        new DraftCreateRequest(
                                "Poster",
                                null,
                                "image",
                                "prompt",
                                Map.of("resolution", "4K"),
                                ratioSchema(),
                                coverAssetId,
                                null,
                                List.of())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("generation-parameter-unsupported");
                        }))
                .verify();

        verify(assets, never()).require(any(), any());
        verify(templates, never()).insert(any());
    }

    @Test
    void approveAndPublishCompletesInOneRepositoryOperation() {
        var templateId = UUID.randomUUID();
        var submitted = template(templateId, "bob", "submitted", "private", null);
        var published = template(templateId, "bob", "published", "public", NOW);
        when(templates.findById(templateId)).thenReturn(Mono.just(submitted));
        when(templates.approveAndPublish(templateId, NOW)).thenReturn(Mono.just(published));

        StepVerifier.create(service.approveAndPublish(templateId))
                .assertNext(template -> {
                    assertThat(template.status()).isEqualTo("published");
                    assertThat(template.visibility()).isEqualTo("public");
                })
                .verifyComplete();

        verify(templates, never()).updateStatus(any(), any(), any(), any(), any(), any());
    }

    @Test
    void approveAndPublishReturnsAConflictWhenTheStateChanged() {
        var templateId = UUID.randomUUID();
        when(templates.findById(templateId))
                .thenReturn(Mono.just(template(templateId, "bob", "submitted", "private", null)));
        when(templates.approveAndPublish(templateId, NOW)).thenReturn(Mono.empty());

        StepVerifier.create(service.approveAndPublish(templateId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("template-status-changed");
                        }))
                .verify();

        verify(templates, never()).updateStatus(any(), any(), any(), any(), any(), any());
    }

    private static Template template(
            UUID id, String owner, String status, String visibility, Instant publishedAt) {
        return template(id, owner, status, visibility, publishedAt, null);
    }

    private static Template template(
            UUID id,
            String owner,
            String status,
            String visibility,
            Instant publishedAt,
            String categoryKey) {
        return template(id, owner, status, visibility, publishedAt, categoryKey, NOW, Map.of());
    }

    private static Template template(
            UUID id,
            String owner,
            String status,
            String visibility,
            Instant publishedAt,
            String categoryKey,
            Instant updatedAt,
            Map<String, Object> metadata) {
        return template(
                id, owner, status, visibility, publishedAt, categoryKey, updatedAt, metadata, "image", null);
    }

    private static Template template(
            UUID id,
            String owner,
            String status,
            String visibility,
            Instant publishedAt,
            String categoryKey,
            Instant updatedAt,
            Map<String, Object> metadata,
            String mediaType,
            UUID coverAssetId) {
        return new Template(
                id,
                owner,
                "workspace-a",
                "template-" + id,
                "title",
                "description",
                mediaType,
                categoryKey,
                "prompt",
                Map.of(),
                Map.of(),
                coverAssetId,
                List.of(),
                metadata,
                status,
                visibility,
                publishedAt,
                NOW,
                updatedAt);
    }

    private static Template templateWithSchema(
            UUID id,
            String owner,
            String status,
            String visibility,
            Instant publishedAt,
            Map<String, Object> parameterSchema) {
        return new Template(
                id,
                owner,
                "workspace-a",
                "template-" + id,
                "title",
                "description",
                "image",
                "text",
                "default",
                null,
                "prompt",
                Map.of(),
                parameterSchema,
                null,
                List.of(),
                Map.of(),
                status,
                visibility,
                publishedAt,
                NOW,
                NOW);
    }

    private static Map<String, Object> ratioSchema() {
        return Map.of(
                "mediaTypes",
                Map.of(
                        "image",
                        Map.of(
                                "supportedModes",
                                List.of("text"),
                                "parameters",
                                Map.of("ratio", Map.of("type", "string")))));
    }

    private void stubPublishResult(UUID taskId, UUID assetId) {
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
        when(generationTasks.requireOwned(ALICE, taskId)).thenReturn(Mono.just(task));
        when(assets.require(ALICE, assetId)).thenReturn(Mono.just(asset(assetId, taskId)));
        when(models.parameterSchema(task.modelId())).thenReturn(Mono.just(schema));
        when(templates.insert(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
    }

    private static GenerationTask succeededTask(UUID taskId, UUID assetId) {
        return generationTask(taskId, assetId, GenerationTask.Status.SUCCEEDED);
    }

    private static GenerationTask generationTask(
            UUID taskId, UUID assetId, GenerationTask.Status status) {
        return generationTask(
                taskId,
                assetId,
                status,
                GenerationTask.MediaType.IMAGE,
                GenerationTask.Operation.TEXT);
    }

    private static GenerationTask generationTask(
            UUID taskId,
            UUID assetId,
            GenerationTask.Status status,
            GenerationTask.MediaType mediaType,
            GenerationTask.Operation operation) {
        var settings = mediaType == GenerationTask.MediaType.VIDEO
                ? Map.<String, Object>of("ratio", "16:9", "resolution", "720P", "duration", 5)
                : Map.<String, Object>of("size", "1K");
        return new GenerationTask(
                taskId,
                "alice",
                "workspace-a",
                null,
                null,
                null,
                null,
                null,
                mediaType,
                operation,
                UUID.randomUUID(),
                "prompt",
                settings,
                List.of(),
                status,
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
        return asset(assetId, taskId, "image", "file-1");
    }

    private static Asset asset(UUID assetId, UUID taskId, String kind, String storageFileId) {
        return new Asset(
                assetId,
                "alice",
                "workspace-a",
                kind,
                "creation",
                storageFileId,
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

    private static DownloadUrl downloadUrl(String url) {
        return new DownloadUrl(url, NOW.plusSeconds(300));
    }
}
