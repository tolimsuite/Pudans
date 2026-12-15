package cn.tolim.pudans.core.creation.content;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.creation.Asset;
import cn.tolim.pudans.contract.creation.CreationValues;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.contract.creation.Template;
import cn.tolim.pudans.contract.creation.Work;
import cn.tolim.pudans.contract.user.User;
import cn.tolim.pudans.contract.creation.dto.ExploreItem;
import cn.tolim.pudans.contract.creation.dto.WorkReportRequest;
import cn.tolim.pudans.contract.creation.dto.WorkPublishRequest;
import cn.tolim.pudans.core.creation.archive.Assets;
import cn.tolim.pudans.core.creation.task.GenerationTasks;
import cn.tolim.pudans.core.storage.StorageTransfer;
import cn.tolim.pudans.core.storage.download.DownloadUrl;
import cn.tolim.pudans.core.user.Accounts;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.creation.AssetRepository;
import cn.tolim.pudans.infra.r2dbc.creation.AssetRepository.ExploreRow;
import cn.tolim.pudans.infra.r2dbc.creation.CreationCursor;
import cn.tolim.pudans.infra.r2dbc.creation.InteractionRepository;
import cn.tolim.pudans.infra.r2dbc.creation.TemplateRepository;
import cn.tolim.pudans.infra.r2dbc.creation.WorkRepository;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class WorksTest {

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");

    private static final RequestIdentity ALICE = new RequestIdentity("alice", "workspace-a");

    @Mock
    WorkRepository works;

    @Mock
    InteractionRepository interactions;

    @Mock
    AssetRepository assets;

    @Mock
    StorageTransfer storageTransfer;

    @Mock
    ContentCategories categories;

    @Mock
    Accounts accounts;

    @Mock
    GenerationTasks generationTasks;

    @Mock
    TemplateRepository templateRepository;

    @Mock
    Assets assetArchive;

    @Mock
    WorkViewCounters viewCounters;

    @Mock
    WorkInteractionGuard interactionGuard;

    private Works service;

    @BeforeEach
    void setUp() {
        var downloadUrls = new StorageDownloadUrlCache(storageTransfer);
        downloadUrls.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
        service = new Works(
                works,
                interactions,
                assets,
                storageTransfer,
                categories,
                accounts,
                generationTasks,
                templateRepository,
                assetArchive,
                downloadUrls,
                viewCounters,
                interactionGuard);
        service.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
        lenient().when(accounts.getUser(anyString())).thenReturn(Mono.empty());
        lenient().when(storageTransfer.downloadUrl(anyString(), isNull())).thenReturn(Mono.empty());
        lenient().when(categories.validate(any())).thenReturn(Mono.empty());
        lenient().when(interactions.states(anyString(), any())).thenReturn(Mono.just(Map.of()));
        lenient()
                .when(viewCounters.record(any(), any(), any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(1, Work.class).viewCount()));
        lenient().when(interactionGuard.allowInteraction(anyString(), anyString())).thenReturn(Mono.just(true));
        lenient().when(interactionGuard.claimShare(any(UUID.class), anyString())).thenReturn(Mono.just(true));
    }

    @Test
    void hidesAnotherUsersDraft() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "bob", "workspace-a", "draft", "private", null, 0, 0)));

        StepVerifier.create(service.view(ALICE, workId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("work-not-found");
                        }))
                .verify();
    }

    @Test
    void allowsTheOwnerToViewADraftWithoutIncrementingPublicViews() {
        var workId = UUID.randomUUID();
        var work = work(workId, "alice", "workspace-a", "draft", "private", null, 4, 5);
        when(works.findById(workId)).thenReturn(Mono.just(work));
        when(interactions.exists(workId, "alice", CreationValues.INTERACTION_LIKE))
                .thenReturn(Mono.just(true));
        when(interactions.exists(workId, "alice", CreationValues.INTERACTION_FAVORITE))
                .thenReturn(Mono.just(false));
        when(interactions.isFollowing("alice", "alice")).thenReturn(Mono.just(false));

        StepVerifier.create(service.view(ALICE, workId))
                .assertNext(detail -> {
                    assertThat(detail.viewCount()).isEqualTo(4);
                    assertThat(detail.likeCount()).isEqualTo(5);
                    assertThat(detail.liked()).isTrue();
                    assertThat(detail.favorited()).isFalse();
                })
                .verifyComplete();

        verify(viewCounters).record(ALICE, work, NOW);
    }

    @Test
    void doesNotCountAnOwnersViewOfAPublicWork() {
        var workId = UUID.randomUUID();
        var work = work(workId, "alice", "workspace-a", "published", "public", NOW, 4, 5);
        when(works.findById(workId)).thenReturn(Mono.just(work));
        when(interactions.exists(workId, "alice", CreationValues.INTERACTION_LIKE))
                .thenReturn(Mono.just(false));
        when(interactions.exists(workId, "alice", CreationValues.INTERACTION_FAVORITE))
                .thenReturn(Mono.just(false));
        when(interactions.isFollowing("alice", "alice")).thenReturn(Mono.just(false));

        StepVerifier.create(service.view(ALICE, workId))
                .assertNext(detail -> assertThat(detail.viewCount()).isEqualTo(4))
                .verifyComplete();

        verify(viewCounters).record(ALICE, work, NOW);
    }

    @Test
    void recordsAUniqueViewForANonOwner() {
        var workId = UUID.randomUUID();
        var work = work(workId, "bob", "workspace-b", "published", "public", NOW, 4, 5);
        when(works.findById(workId)).thenReturn(Mono.just(work));
        when(viewCounters.record(ALICE, work, NOW))
                .thenReturn(Mono.just(8L));
        when(interactions.exists(workId, "alice", CreationValues.INTERACTION_LIKE))
                .thenReturn(Mono.just(false));
        when(interactions.exists(workId, "alice", CreationValues.INTERACTION_FAVORITE))
                .thenReturn(Mono.just(false));
        when(interactions.isFollowing("alice", "bob")).thenReturn(Mono.just(false));

        StepVerifier.create(service.view(ALICE, workId))
                .assertNext(detail -> assertThat(detail.viewCount()).isEqualTo(8))
                .verifyComplete();
    }

    @Test
    void rendersADownscaledPublicThumbnail() {
        var workId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var work = work(workId, "bob", "workspace-b", "published", "public", NOW, 0, 0, assetId);
        when(works.findById(workId)).thenReturn(Mono.just(work));
        when(assets.findById(assetId)).thenReturn(Mono.just(asset(assetId, "bob", "workspace-b", "file-1")));
        when(storageTransfer.readBytes(eq("file-1"), anyInt())).thenReturn(Mono.just(png(200, 100)));

        StepVerifier.create(service.thumbnail(ALICE, workId, 100))
                .assertNext(thumbnail -> {
                    assertThat(thumbnail.contentType()).isEqualTo("image/png");
                    assertThat(thumbnail.publicCache()).isTrue();
                    var image = readImage(thumbnail.bytes());
                    assertThat(image.getWidth()).isEqualTo(100);
                    assertThat(image.getHeight()).isEqualTo(50);
                })
                .verifyComplete();
    }

    @Test
    void rejectsAThumbnailWhenTheWorkHasNoImageAsset() {
        var workId = UUID.randomUUID();
        var work = work(workId, "bob", "workspace-b", "published", "public", NOW, 0, 0, null);
        when(works.findById(workId)).thenReturn(Mono.just(work));

        StepVerifier.create(service.thumbnail(ALICE, workId, 480))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(415);
                            assertThat(api.getCode()).isEqualTo("work-thumbnail-unsupported");
                        }))
                .verify();
    }

    @Test
    void exploreFeedAttachesMetadataFromAPublishedPublicWork() {
        var assetId = UUID.randomUUID();
        var workId = UUID.randomUUID();
        var row = exploreRow(
                assetId,
                "alice",
                "video",
                "succeeded",
                "file-1",
                workId,
                "published work",
                "thumb-1",
                NOW);
        when(assets.explore(isNull(), isNull(), eq(21))).thenReturn(Mono.just(List.of(row)));
        when(accounts.getUser("alice")).thenReturn(Mono.just(user("Alice")));
        when(storageTransfer.downloadUrl("file-1", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/file-1")));
        when(storageTransfer.downloadUrl("thumb-1", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/thumb-1")));

        StepVerifier.create(service.exploreFeed(null, null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).hasSize(1);
                    var item = feed.items().getFirst();
                    assertThat(item.workId()).isEqualTo(workId);
                    assertThat(item.title()).isEqualTo("published work");
                    assertThat(item.authorName()).isEqualTo("Alice");
                    assertThat(item.playbackUrl())
                            .isEqualTo("https://storage.example/file-1");
                    assertThat(item.thumbnailUrl())
                            .isEqualTo("https://storage.example/thumb-1");
                })
                .verifyComplete();
    }

    @Test
    void exploreFeedAttachesTheCurrentUsersLikeAndFavoriteState() {
        var assetId = UUID.randomUUID();
        var workId = UUID.randomUUID();
        var row = exploreRow(
                assetId,
                "bob",
                "workspace-b",
                "video",
                "generated asset",
                "succeeded",
                "file-1",
                workId,
                "published work",
                CreationValues.CONTENT_STATUS_PUBLISHED,
                CreationValues.VISIBILITY_PUBLIC,
                NOW,
                null,
                0,
                0,
                "thumb-1",
                NOW,
                null,
                Map.of(),
                null,
                null);
        when(assets.explore(isNull(), isNull(), eq(21))).thenReturn(Mono.just(List.of(row)));
        when(interactions.states("alice", List.of(workId)))
                .thenReturn(Mono.just(Map.of(
                        workId, new InteractionRepository.WorkInteractions(workId, true, true))));

        StepVerifier.create(service.exploreFeed(ALICE, null, null, null, null))
                .assertNext(feed -> {
                    var item = feed.items().getFirst();
                    assertThat(item.liked()).isTrue();
                    assertThat(item.favorited()).isTrue();
                })
                .verifyComplete();
    }

    @Test
    void exploreFeedHidesInteractionStateForTheAuthorsOwnWork() {
        var assetId = UUID.randomUUID();
        var workId = UUID.randomUUID();
        var row = exploreRow(
                assetId,
                "alice",
                "workspace-a",
                "video",
                "generated asset",
                "succeeded",
                "file-1",
                workId,
                "published work",
                CreationValues.CONTENT_STATUS_PUBLISHED,
                CreationValues.VISIBILITY_PUBLIC,
                NOW,
                null,
                "thumb-1",
                NOW);
        when(assets.explore(isNull(), isNull(), eq(21))).thenReturn(Mono.just(List.of(row)));

        StepVerifier.create(service.exploreFeed(ALICE, null, null, null, null))
                .assertNext(feed -> {
                    var item = feed.items().getFirst();
                    assertThat(item.liked()).isFalse();
                    assertThat(item.favorited()).isFalse();
                })
                .verifyComplete();

        verify(interactions, never()).states(anyString(), any());
    }

    @Test
    void ownedExploreFeedHidesInteractionStateForUnpublishedWorks() {
        var assetId = UUID.randomUUID();
        var workId = UUID.randomUUID();
        var row = exploreRow(
                assetId,
                "alice",
                "workspace-a",
                "video",
                "generated asset",
                "succeeded",
                "file-1",
                workId,
                "draft work",
                CreationValues.CONTENT_STATUS_DRAFT,
                CreationValues.VISIBILITY_PRIVATE,
                null,
                null,
                0,
                0,
                "thumb-1",
                NOW,
                null,
                Map.of(),
                null,
                null);
        when(assets.exploreOwned(
                        eq("alice"), eq("workspace-a"), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of(row)));

        StepVerifier.create(service.ownedFeed(ALICE, null, null, null, null))
                .assertNext(feed -> {
                    var item = feed.items().getFirst();
                    assertThat(item.liked()).isFalse();
                    assertThat(item.favorited()).isFalse();
                })
                .verifyComplete();

        verify(interactions, never()).states(anyString(), any());
    }

    @Test
    void exploreFeedMapsRemixMetadataForGeneratedAssets() {
        var assetId = UUID.randomUUID();
        var workId = UUID.randomUUID();
        var modelId = UUID.randomUUID();
        var row = exploreRow(
                assetId,
                "alice",
                ALICE.workspaceId(),
                "video",
                "generated asset",
                "succeeded",
                "file-remix",
                workId,
                "published remix work",
                CreationValues.CONTENT_STATUS_PUBLISHED,
                CreationValues.VISIBILITY_PUBLIC,
                NOW.minusSeconds(60),
                null,
                0L,
                0L,
                "thumb-remix",
                NOW,
                "task prompt",
                Map.of("ratio", "16:9", "resolution", "1080P", "duration", 10),
                modelId,
                "model display name");
        when(assets.explore(isNull(), isNull(), eq(21))).thenReturn(Mono.just(List.of(row)));
        when(accounts.getUser("alice")).thenReturn(Mono.just(user("Alice")));
        when(storageTransfer.downloadUrl("file-remix", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/file-remix")));
        when(storageTransfer.downloadUrl("thumb-remix", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/thumb-remix")));

        StepVerifier.create(service.exploreFeed(null, null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).hasSize(1);
                    var item = feed.items().getFirst();
                    assertThat(item.prompt()).isEqualTo("task prompt");
                    assertThat(item.modelId()).isEqualTo(modelId);
                    assertThat(item.model()).isEqualTo("model display name");
                    assertThat(item.aspectRatio()).isEqualTo("16:9");
                    assertThat(item.resolution()).isEqualTo("1080P");
                    assertThat(item.durationMs()).isEqualTo(10_000L);
                })
                .verifyComplete();
    }

    @Test
    void exploreFeedExposesWorkCounters() {
        var assetId = UUID.randomUUID();
        var workId = UUID.randomUUID();
        var row = exploreRow(
                assetId,
                "alice",
                ALICE.workspaceId(),
                "video",
                "generated asset",
                "succeeded",
                "file-counters",
                workId,
                "published work",
                CreationValues.CONTENT_STATUS_PUBLISHED,
                CreationValues.VISIBILITY_PUBLIC,
                NOW.minusSeconds(60),
                null,
                12L,
                3L,
                null,
                NOW,
                "task prompt",
                Map.of(),
                null,
                null);
        when(assets.explore(isNull(), isNull(), eq(21))).thenReturn(Mono.just(List.of(row)));
        when(accounts.getUser("alice")).thenReturn(Mono.just(user("Alice")));
        when(storageTransfer.downloadUrl("file-counters", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/file-counters")));

        StepVerifier.create(service.exploreFeed(null, null, null, null))
                .assertNext(feed -> {
                    var item = feed.items().getFirst();
                    assertThat(item.ownerId()).isEqualTo("alice");
                    assertThat(item.viewCount()).isEqualTo(12L);
                    assertThat(item.likeCount()).isEqualTo(3L);
                })
                .verifyComplete();
    }

    @Test
    void exploreFeedParsesNumericStringDurationFromTaskSettings() {
        var assetId = UUID.randomUUID();
        var workId = UUID.randomUUID();
        var row = exploreRow(
                assetId,
                "alice",
                ALICE.workspaceId(),
                "video",
                "generated asset",
                "succeeded",
                "file-string-duration",
                workId,
                "published work",
                CreationValues.CONTENT_STATUS_PUBLISHED,
                CreationValues.VISIBILITY_PUBLIC,
                NOW.minusSeconds(60),
                null,
                0L,
                0L,
                null,
                NOW,
                "task prompt",
                Map.of("duration", "10"),
                null,
                null);
        when(assets.explore(isNull(), isNull(), eq(21))).thenReturn(Mono.just(List.of(row)));
        when(accounts.getUser("alice")).thenReturn(Mono.just(user("Alice")));
        when(storageTransfer.downloadUrl("file-string-duration", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/file-string-duration")));

        StepVerifier.create(service.exploreFeed(null, null, null, null))
                .assertNext(feed -> assertThat(feed.items().getFirst().durationMs()).isEqualTo(10_000L))
                .verifyComplete();
    }

    @Test
    void exploreFeedOmitsBlankPromptAndFallsBackToImageSizeSettings() {
        var assetId = UUID.randomUUID();
        var workId = UUID.randomUUID();
        var row = exploreRow(
                assetId,
                "alice",
                ALICE.workspaceId(),
                "image",
                "uploaded image",
                null,
                "file-image",
                workId,
                "published image",
                CreationValues.CONTENT_STATUS_PUBLISHED,
                CreationValues.VISIBILITY_PUBLIC,
                NOW.minusSeconds(30),
                null,
                0L,
                0L,
                null,
                NOW,
                "   ",
                Map.of("size", "1024*1024"),
                null,
                null);
        when(assets.explore(isNull(), isNull(), eq(21))).thenReturn(Mono.just(List.of(row)));
        when(accounts.getUser("alice")).thenReturn(Mono.just(user("Alice")));
        when(storageTransfer.downloadUrl("file-image", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/file-image")));

        StepVerifier.create(service.exploreFeed(null, null, null, null))
                .assertNext(feed -> {
                    var item = feed.items().getFirst();
                    assertThat(item.prompt()).isNull();
                    assertThat(item.modelId()).isNull();
                    assertThat(item.model()).isNull();
                    assertThat(item.aspectRatio()).isNull();
                    assertThat(item.resolution()).isEqualTo("1024*1024");
                    assertThat(item.durationMs()).isNull();
                })
                .verifyComplete();
    }

    @Test
    void ownedFeedMapsTerminalTaskStates() {
        var failedAssetId = UUID.randomUUID();
        var cancelledAssetId = UUID.randomUUID();
        var rows = List.of(
                exploreRow(
                        failedAssetId,
                        "alice",
                        "video",
                        "failed",
                        "failed-file",
                        UUID.randomUUID(),
                        "failed work",
                        null,
                        NOW),
                exploreRow(
                        cancelledAssetId,
                        "alice",
                        "video",
                        "cancelled",
                        null,
                        UUID.randomUUID(),
                        "cancelled work",
                        null,
                        NOW.minusSeconds(1)));
        when(assets.exploreOwned(
                        eq(ALICE.ownerId()),
                        eq(ALICE.workspaceId()),
                        eq("video"),
                        isNull(),
                        eq(21)))
                .thenReturn(Mono.just(rows));
        when(storageTransfer.downloadUrl("failed-file", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/failed-file")));

        StepVerifier.create(service.ownedFeed(ALICE, "video", "latest", null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).extracting(ExploreItem::assetId)
                            .containsExactly(failedAssetId, cancelledAssetId);
                    assertThat(feed.items()).extracting(ExploreItem::status)
                            .containsExactly("failed", "cancelled");
                    assertThat(feed.items().getFirst().playbackUrl())
                            .isEqualTo("https://storage.example/failed-file");
                })
                .verifyComplete();
    }

    @Test
    void ownedFeedMapsQueuedTasksToDraft() {
        var assetId = UUID.randomUUID();
        var row = exploreRow(
                assetId,
                "alice",
                "audio",
                "queued",
                "file-audio",
                UUID.randomUUID(),
                "audio work",
                null,
                NOW);
        when(assets.exploreOwned(
                        eq(ALICE.ownerId()),
                        eq(ALICE.workspaceId()),
                        eq("audio"),
                        isNull(),
                        eq(21)))
                .thenReturn(Mono.just(List.of(row)));
        when(accounts.getUser("alice")).thenReturn(Mono.just(user("Alice")));
        when(storageTransfer.downloadUrl("file-audio", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/file-audio")));

        StepVerifier.create(service.ownedFeed(ALICE, "audio", null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).hasSize(1);
                    assertThat(feed.items().getFirst().status()).isEqualTo("draft");
                    assertThat(feed.items().getFirst().kind()).isEqualTo("audio");
                    assertThat(feed.items().getFirst().playbackUrl())
                            .isEqualTo("https://storage.example/file-audio");
                })
                .verifyComplete();
    }

    @Test
    void ownedFeedMapsRunningTasksToGenerating() {
        var assetId = UUID.randomUUID();
        var row = exploreRow(
                assetId,
                "alice",
                "video",
                "provider_running",
                null,
                UUID.randomUUID(),
                "running work",
                null,
                NOW);
        when(assets.exploreOwned(
                        eq(ALICE.ownerId()),
                        eq(ALICE.workspaceId()),
                        eq("video"),
                        isNull(),
                        eq(21)))
                .thenReturn(Mono.just(List.of(row)));

        StepVerifier.create(service.ownedFeed(ALICE, "video", null, null, null))
                .assertNext(feed -> assertThat(feed.items())
                        .extracting(ExploreItem::status)
                        .containsExactly("generating"))
                .verifyComplete();
    }

    @Test
    void ownedFeedMapsWorkStatusWhenTaskStatusIsMissing() {
        var draftAssetId = UUID.randomUUID();
        var publishedAssetId = UUID.randomUUID();
        var processAssetId = UUID.randomUUID();
        var rows = List.of(
                exploreRow(
                        draftAssetId,
                        "alice",
                        ALICE.workspaceId(),
                        "image",
                        "draft asset",
                        null,
                        "draft-file",
                        UUID.randomUUID(),
                        "draft work",
                        CreationValues.CONTENT_STATUS_DRAFT,
                        CreationValues.VISIBILITY_PRIVATE,
                        null,
                        null,
                        null,
                        NOW),
                exploreRow(
                        publishedAssetId,
                        "alice",
                        ALICE.workspaceId(),
                        "image",
                        "published asset",
                        null,
                        "published-file",
                        UUID.randomUUID(),
                        "published work",
                        CreationValues.CONTENT_STATUS_PUBLISHED,
                        CreationValues.VISIBILITY_PUBLIC,
                        NOW,
                        null,
                        null,
                        NOW.minusSeconds(1)),
                exploreRow(
                        processAssetId,
                        "alice",
                        ALICE.workspaceId(),
                        "image",
                        "process asset",
                        null,
                        "process-file",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        NOW.minusSeconds(2)));
        when(assets.exploreOwned(
                        eq(ALICE.ownerId()),
                        eq(ALICE.workspaceId()),
                        isNull(),
                        isNull(),
                        eq(21)))
                .thenReturn(Mono.just(rows));

        StepVerifier.create(service.ownedFeed(ALICE, null, null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).extracting(ExploreItem::status)
                            .containsExactly("draft", "completed", "draft");
                    assertThat(feed.items().getFirst().workId()).isNotNull();
                    assertThat(feed.items().getFirst().title()).isEqualTo("draft work");
                    assertThat(feed.items().get(1).workId()).isNotNull();
                    assertThat(feed.items().get(1).title()).isEqualTo("published work");
                    assertThat(feed.items().getLast().workId()).isNull();
                })
                .verifyComplete();
    }

    @Test
    void ownedFeedPrefersTaskStatusOverWorkStatus() {
        var failedAssetId = UUID.randomUUID();
        var succeededAssetId = UUID.randomUUID();
        var rows = List.of(
                exploreRow(
                        failedAssetId,
                        "alice",
                        ALICE.workspaceId(),
                        "video",
                        "failed asset",
                        "failed",
                        "failed-file",
                        UUID.randomUUID(),
                        "published work",
                        CreationValues.CONTENT_STATUS_PUBLISHED,
                        CreationValues.VISIBILITY_PUBLIC,
                        NOW,
                        null,
                        null,
                        NOW),
                exploreRow(
                        succeededAssetId,
                        "alice",
                        ALICE.workspaceId(),
                        "video",
                        "succeeded asset",
                        "succeeded",
                        "succeeded-file",
                        UUID.randomUUID(),
                        "draft work",
                        CreationValues.CONTENT_STATUS_DRAFT,
                        CreationValues.VISIBILITY_PRIVATE,
                        null,
                        null,
                        null,
                        NOW.minusSeconds(1)));
        when(assets.exploreOwned(
                        eq(ALICE.ownerId()),
                        eq(ALICE.workspaceId()),
                        isNull(),
                        isNull(),
                        eq(21)))
                .thenReturn(Mono.just(rows));

        StepVerifier.create(service.ownedFeed(ALICE, null, null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).extracting(ExploreItem::status)
                            .containsExactly("failed", "completed");
                    assertThat(feed.items().getFirst().workId()).isNotNull();
                    assertThat(feed.items().get(1).workId()).isNotNull();
                    assertThat(feed.items().get(1).title()).isEqualTo("draft work");
                })
                .verifyComplete();
    }

    @Test
    void exploreFeedReturnsOnlyAssetsFromPublishedPublicWorks() {
        var draftAssetId = UUID.randomUUID();
        var draftWorkId = UUID.randomUUID();
        var processAssetId = UUID.randomUUID();
        var failedAssetId = UUID.randomUUID();
        var cancelledAssetId = UUID.randomUUID();
        var publicAssetId = UUID.randomUUID();
        var publicWorkId = UUID.randomUUID();
        var rows = List.of(
                exploreRow(
                        draftAssetId,
                        "bob",
                        "workspace-b",
                        "image",
                        "draft asset",
                        "queued",
                        "draft-file",
                        draftWorkId,
                        "draft work",
                        CreationValues.CONTENT_STATUS_DRAFT,
                        CreationValues.VISIBILITY_PRIVATE,
                        null,
                        null,
                        "private-thumb",
                        NOW),
                exploreRow(
                        processAssetId,
                        "dave",
                        "workspace-b",
                        "image",
                        "frame-0001.png",
                        null,
                        "process-file",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        NOW.minusSeconds(1)),
                exploreRow(
                        failedAssetId,
                        "carol",
                        "workspace-b",
                        "video",
                        "failed asset",
                        "failed",
                        "failed-file",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        NOW.minusSeconds(2)),
                exploreRow(
                        cancelledAssetId,
                        "carol",
                        "workspace-b",
                        "audio",
                        "cancelled asset",
                        "cancelled",
                        "cancelled-file",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        NOW.minusSeconds(3)),
                exploreRow(
                        publicAssetId,
                        "erin",
                        "workspace-b",
                        "image",
                        "public asset",
                        "succeeded",
                        "public-file",
                        publicWorkId,
                        "public work",
                        CreationValues.CONTENT_STATUS_PUBLISHED,
                        CreationValues.VISIBILITY_PUBLIC,
                        NOW,
                        null,
                        "public-thumb",
                        NOW.minusSeconds(4)),
                exploreRow(
                        UUID.randomUUID(),
                        "frank",
                        "workspace-b",
                        "image",
                        "archived asset",
                        "succeeded",
                        "archived-file",
                        UUID.randomUUID(),
                        "archived work",
                        CreationValues.CONTENT_STATUS_ARCHIVED,
                        CreationValues.VISIBILITY_PRIVATE,
                        null,
                        null,
                        null,
                        NOW.minusSeconds(5)),
                exploreRow(
                        UUID.randomUUID(),
                        "grace",
                        "workspace-b",
                        "image",
                        "unpublished asset",
                        "succeeded",
                        "unpublished-file",
                        UUID.randomUUID(),
                        "unpublished work",
                        CreationValues.CONTENT_STATUS_PUBLISHED,
                        CreationValues.VISIBILITY_PRIVATE,
                        NOW,
                        NOW,
                        null,
                        NOW.minusSeconds(6)),
                exploreRow(
                        UUID.randomUUID(),
                        "heidi",
                        "workspace-b",
                        "image",
                        "missing media",
                        "succeeded",
                        null,
                        UUID.randomUUID(),
                        "missing media work",
                        CreationValues.CONTENT_STATUS_DRAFT,
                        CreationValues.VISIBILITY_PRIVATE,
                        null,
                        null,
                        null,
                        NOW.minusSeconds(7)),
                exploreRow(
                        UUID.randomUUID(),
                        "ivan",
                        "workspace-b",
                        "image",
                        "blank media",
                        "succeeded",
                        "   ",
                        UUID.randomUUID(),
                        "blank media work",
                        CreationValues.CONTENT_STATUS_DRAFT,
                        CreationValues.VISIBILITY_PRIVATE,
                        null,
                        null,
                        null,
                        NOW.minusSeconds(8)));
        when(assets.explore(isNull(), isNull(), eq(21))).thenReturn(Mono.just(rows));
        when(accounts.getUser("erin")).thenReturn(Mono.just(user("Erin")));
        when(storageTransfer.downloadUrl("public-file", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/public-file")));
        when(storageTransfer.downloadUrl("public-thumb", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/public-thumb")));

        StepVerifier.create(service.exploreFeed(null, null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).extracting(ExploreItem::assetId)
                            .containsExactly(publicAssetId);
                    assertThat(feed.items()).extracting(ExploreItem::status)
                            .containsExactly("completed");
                    assertThat(feed.items()).extracting(ExploreItem::title)
                            .containsExactly("public work");
                    assertThat(feed.items()).extracting(ExploreItem::authorName)
                            .containsExactly("Erin");
                    var item = feed.items().getFirst();
                    assertThat(item.workId()).isEqualTo(publicWorkId);
                    assertThat(item.playbackUrl())
                            .isEqualTo("https://storage.example/public-file");
                    assertThat(item.thumbnailUrl())
                            .isEqualTo("https://storage.example/public-thumb");
                    assertThat(feed.nextCursor()).isNull();
                    assertThat(feed.emptyState()).isNull();
                })
                .verifyComplete();

        verify(storageTransfer, never()).downloadUrl("draft-file", null);
        verify(storageTransfer, never()).downloadUrl("process-file", null);
        verify(storageTransfer, never()).downloadUrl("failed-file", null);
        verify(storageTransfer, never()).downloadUrl("cancelled-file", null);
        verify(storageTransfer, never()).downloadUrl("private-thumb", null);
        verify(storageTransfer, never()).downloadUrl("archived-file", null);
        verify(storageTransfer, never()).downloadUrl("unpublished-file", null);
        verify(accounts, never()).getUser("bob");
        verify(accounts, never()).getUser("dave");
        verify(accounts, never()).getUser("carol");
        verify(accounts, never()).getUser("frank");
        verify(accounts, never()).getUser("grace");
        verify(accounts, never()).getUser("heidi");
        verify(accounts, never()).getUser("ivan");
    }

    @Test
    void exploreFeedExcludesTasklessAssetsWithoutAPublishedWork() {
        var publicAssetId = UUID.randomUUID();
        var orphanAssetId = UUID.randomUUID();
        var rows = List.of(
                exploreRow(
                        publicAssetId,
                        "erin",
                        "workspace-b",
                        "audio",
                        "taskless public asset",
                        null,
                        "public-audio",
                        UUID.randomUUID(),
                        "taskless public work",
                        CreationValues.CONTENT_STATUS_PUBLISHED,
                        CreationValues.VISIBILITY_PUBLIC,
                        NOW,
                        null,
                        null,
                        NOW.minusSeconds(1)),
                exploreRow(
                        orphanAssetId,
                        "frank",
                        "workspace-b",
                        "audio",
                        "taskless orphan asset",
                        null,
                        "orphan-audio",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        NOW.minusSeconds(2)));
        when(assets.explore(isNull(), isNull(), eq(21))).thenReturn(Mono.just(rows));
        when(accounts.getUser("erin")).thenReturn(Mono.just(user("Erin")));
        when(storageTransfer.downloadUrl("public-audio", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/public-audio")));

        StepVerifier.create(service.exploreFeed(null, null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).extracting(ExploreItem::assetId)
                            .containsExactly(publicAssetId);
                    assertThat(feed.items()).extracting(ExploreItem::status)
                            .containsExactly("completed");
                    assertThat(feed.items()).extracting(ExploreItem::title)
                            .containsExactly("taskless public work");
                    assertThat(feed.items().getFirst().playbackUrl())
                            .isEqualTo("https://storage.example/public-audio");
                })
                .verifyComplete();

        verify(storageTransfer, never()).downloadUrl("orphan-audio", null);
        verify(accounts, never()).getUser("frank");
    }

    @Test
    void exploreFeedExcludesAnotherOwnersDraftMedia() {
        var assetId = UUID.randomUUID();
        var workId = UUID.randomUUID();
        var row = exploreRow(
                assetId,
                "bob",
                "workspace-b",
                "video",
                "draft-frame.png",
                "queued",
                "private-file",
                workId,
                "OTHER_OWNER_DRAFT_TITLE",
                CreationValues.CONTENT_STATUS_DRAFT,
                CreationValues.VISIBILITY_PRIVATE,
                null,
                null,
                "private-thumb",
                NOW);
        when(assets.explore(isNull(), isNull(), eq(21))).thenReturn(Mono.just(List.of(row)));

        StepVerifier.create(service.exploreFeed(null, null, null, null))
                .assertNext(feed -> assertThat(feed.items()).isEmpty())
                .verifyComplete();

        verify(storageTransfer, never()).downloadUrl("private-file", null);
        verify(storageTransfer, never()).downloadUrl("private-thumb", null);
        verify(accounts, never()).getUser("bob");
    }

    @Test
    void exploreFeedExcludesQueuedRunningFailedAndCancelledRowsWithoutPublishedWork() {
        var queuedAssetId = UUID.randomUUID();
        var runningAssetId = UUID.randomUUID();
        var failedAssetId = UUID.randomUUID();
        var cancelledAssetId = UUID.randomUUID();
        var rows = List.of(
                exploreRow(
                        queuedAssetId,
                        "bob",
                        "image",
                        "queued",
                        "queued-file",
                        null,
                        null,
                        null,
                        NOW),
                exploreRow(
                        runningAssetId,
                        "bob",
                        "image",
                        "provider_running",
                        "running-file",
                        null,
                        null,
                        null,
                        NOW.minusSeconds(1)),
                exploreRow(
                        failedAssetId,
                        "bob",
                        "video",
                        "failed",
                        "failed-file",
                        null,
                        null,
                        null,
                        NOW.minusSeconds(2)),
                exploreRow(
                        cancelledAssetId,
                        "bob",
                        "video",
                        "cancelled",
                        "cancelled-file",
                        null,
                        null,
                        null,
                        NOW.minusSeconds(3)));
        when(assets.explore(isNull(), isNull(), eq(21))).thenReturn(Mono.just(rows));

        StepVerifier.create(service.exploreFeed(null, null, null, null))
                .assertNext(feed -> assertThat(feed.items()).isEmpty())
                .verifyComplete();

        verify(storageTransfer, never()).downloadUrl("queued-file", null);
        verify(storageTransfer, never()).downloadUrl("running-file", null);
        verify(storageTransfer, never()).downloadUrl("failed-file", null);
        verify(storageTransfer, never()).downloadUrl("cancelled-file", null);
        verify(accounts, never()).getUser("bob");
    }

    @Test
    void exploreFeedExcludesProcessAssetsWithoutAPublishedWork() {
        var assetId = UUID.randomUUID();
        var row = exploreRow(
                assetId,
                "alice",
                "workspace-b",
                "image",
                "frame-0001.png",
                null,
                "process-file",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                NOW);
        when(assets.explore(isNull(), isNull(), eq(21))).thenReturn(Mono.just(List.of(row)));

        StepVerifier.create(service.exploreFeed(null, null, null, null))
                .assertNext(feed -> assertThat(feed.items()).isEmpty())
                .verifyComplete();

        verify(storageTransfer, never()).downloadUrl("process-file", null);
        verify(accounts, never()).getUser("alice");
    }

    @Test
    void ownedFeedKeepsProcessAssetsWithoutAPublishedWork() {
        var assetId = UUID.randomUUID();
        var row = exploreRow(
                assetId,
                "alice",
                ALICE.workspaceId(),
                "image",
                "frame-0001.png",
                null,
                "process-file",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                NOW);
        when(assets.exploreOwned(
                        eq(ALICE.ownerId()),
                        eq(ALICE.workspaceId()),
                        isNull(),
                        isNull(),
                        eq(21)))
                .thenReturn(Mono.just(List.of(row)));
        when(storageTransfer.downloadUrl("process-file", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/process-file")));

        StepVerifier.create(service.ownedFeed(ALICE, null, null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).hasSize(1);
                    var item = feed.items().getFirst();
                    assertThat(item.assetId()).isEqualTo(assetId);
                    assertThat(item.workId()).isNull();
                    assertThat(item.title()).isEqualTo("frame-0001.png");
                    assertThat(item.status()).isEqualTo("draft");
                    assertThat(item.playbackUrl())
                            .isEqualTo("https://storage.example/process-file");
                })
                .verifyComplete();
    }

    @Test
    void exploreFeedExcludesArchivedAndUnpublishedWorkAssets() {
        var visibleAssetId = UUID.randomUUID();
        var rows = List.of(
                exploreRow(
                        visibleAssetId,
                        "bob",
                        "image",
                        "succeeded",
                        "visible-file",
                        UUID.randomUUID(),
                        "visible work",
                        CreationValues.CONTENT_STATUS_PUBLISHED,
                        CreationValues.VISIBILITY_PUBLIC,
                        NOW,
                        null,
                        null,
                        NOW),
                exploreRow(
                        UUID.randomUUID(),
                        "bob",
                        "workspace-b",
                        "image",
                        "archived asset",
                        "succeeded",
                        "archived-file",
                        UUID.randomUUID(),
                        "archived work",
                        CreationValues.CONTENT_STATUS_ARCHIVED,
                        CreationValues.VISIBILITY_PRIVATE,
                        null,
                        null,
                        null,
                        NOW.minusSeconds(1)),
                exploreRow(
                        UUID.randomUUID(),
                        "bob",
                        "workspace-b",
                        "image",
                        "unpublished asset",
                        "succeeded",
                        "unpublished-file",
                        UUID.randomUUID(),
                        "unpublished work",
                        CreationValues.CONTENT_STATUS_PUBLISHED,
                        CreationValues.VISIBILITY_PRIVATE,
                        NOW,
                        NOW,
                        null,
                        NOW.minusSeconds(2)));
        when(assets.explore(isNull(), isNull(), eq(21))).thenReturn(Mono.just(rows));

        StepVerifier.create(service.exploreFeed(null, null, null, null))
                .assertNext(feed -> assertThat(feed.items())
                        .extracting(ExploreItem::assetId)
                        .containsExactly(visibleAssetId))
                .verifyComplete();
    }

    @Test
    void ownedFeedRejectsRowsFromAnotherOwnerOrWorkspace() {
        var ownAssetId = UUID.randomUUID();
        var rows = List.of(
                exploreRow(
                        ownAssetId,
                        "alice",
                        ALICE.workspaceId(),
                        "image",
                        "own asset",
                        "succeeded",
                        "own-file",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        NOW),
                exploreRow(
                        UUID.randomUUID(),
                        "bob",
                        ALICE.workspaceId(),
                        "image",
                        "other owner asset",
                        "succeeded",
                        "other-owner-file",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        NOW.minusSeconds(1)),
                exploreRow(
                        UUID.randomUUID(),
                        "alice",
                        "workspace-b",
                        "image",
                        "other workspace asset",
                        "succeeded",
                        "other-workspace-file",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        NOW.minusSeconds(2)));
        when(assets.exploreOwned(
                        eq(ALICE.ownerId()),
                        eq(ALICE.workspaceId()),
                        isNull(),
                        isNull(),
                        eq(21)))
                .thenReturn(Mono.just(rows));

        StepVerifier.create(service.ownedFeed(ALICE, null, null, null, null))
                .assertNext(feed -> assertThat(feed.items())
                        .extracting(ExploreItem::assetId)
                        .containsExactly(ownAssetId))
                .verifyComplete();

        verify(storageTransfer, never()).downloadUrl("other-owner-file", null);
        verify(storageTransfer, never()).downloadUrl("other-workspace-file", null);
    }

    @Test
    void exploreItemContractExposesOnlyPublicFields() {
        var componentNames = new ArrayList<String>();
        for (var component : ExploreItem.class.getRecordComponents()) {
            componentNames.add(component.getName());
        }

        assertThat(componentNames)
                .contains(
                        "assetId",
                        "workId",
                        "kind",
                        "status",
                        "title",
                        "authorName",
                        "playbackUrl",
                        "thumbnailUrl",
                        "width",
                        "height",
                        "durationMs",
                        "prompt",
                        "modelId",
                        "model",
                        "aspectRatio",
                        "resolution",
                        "createdAt",
                        "ownerId",
                        "viewCount",
                        "likeCount")
                .doesNotContain("workspaceId", "settings", "metadata", "storageFileId");
    }

    @Test
    void publicFeedExcludesOwnerDraftMediaWhileOwnedFeedKeepsIt() {
        var assetId = UUID.randomUUID();
        var workId = UUID.randomUUID();
        var row = exploreRow(
                assetId,
                "alice",
                ALICE.workspaceId(),
                "video",
                "own draft asset",
                "queued",
                "file-own-draft",
                workId,
                "own draft work",
                CreationValues.CONTENT_STATUS_DRAFT,
                CreationValues.VISIBILITY_PRIVATE,
                null,
                null,
                "private-thumb",
                NOW);
        when(assets.explore(eq("video"), isNull(), eq(21))).thenReturn(Mono.just(List.of(row)));
        when(assets.exploreOwned(
                        eq(ALICE.ownerId()),
                        eq(ALICE.workspaceId()),
                        eq("video"),
                        isNull(),
                        eq(21)))
                .thenReturn(Mono.just(List.of(row)));
        when(accounts.getUser("alice")).thenReturn(Mono.just(user("Alice")));
        when(storageTransfer.downloadUrl("file-own-draft", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/file-own-draft")));
        when(storageTransfer.downloadUrl("private-thumb", null))
                .thenReturn(Mono.just(downloadUrl("https://storage.example/private-thumb")));

        StepVerifier.create(service.exploreFeed("video", null, null, null))
                .assertNext(feed -> assertThat(feed.items()).isEmpty())
                .verifyComplete();

        StepVerifier.create(service.ownedFeed(ALICE, "VIDEO", "latest", null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).hasSize(1);
                    var item = feed.items().getFirst();
                    assertThat(item.workId()).isEqualTo(workId);
                    assertThat(item.title()).isEqualTo("own draft work");
                    assertThat(item.thumbnailUrl())
                            .isEqualTo("https://storage.example/private-thumb");
                    assertThat(item.status()).isEqualTo("draft");
                })
                .verifyComplete();
    }

    @Test
    void exploreFeedRejectsUnknownMediaTypesAndSorts() {
        StepVerifier.create(service.exploreFeed("text", null, null, null))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("explore-media-type-invalid");
                        }))
                .verify();

        StepVerifier.create(service.exploreFeed(null, "popular", null, null))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("explore-sort-invalid");
                        }))
                .verify();
    }

    @Test
    void exploreFeedAcceptsAllAndUppercaseMediaCategories() {
        when(assets.explore(isNull(), isNull(), eq(21))).thenReturn(Mono.just(List.of()));
        StepVerifier.create(service.exploreFeed("ALL", null, null, null))
                .assertNext(feed -> assertThat(feed.items()).isEmpty())
                .verifyComplete();

        when(assets.explore(eq("video"), isNull(), eq(21))).thenReturn(Mono.just(List.of()));
        StepVerifier.create(service.exploreFeed("VIDEO", null, null, null))
                .assertNext(feed -> assertThat(feed.items()).isEmpty())
                .verifyComplete();

        when(assets.explore(eq("image"), isNull(), eq(21))).thenReturn(Mono.just(List.of()));
        StepVerifier.create(service.exploreFeed("IMAGE", null, null, null))
                .assertNext(feed -> assertThat(feed.items()).isEmpty())
                .verifyComplete();

        when(assets.explore(eq("audio"), isNull(), eq(21))).thenReturn(Mono.just(List.of()));
        StepVerifier.create(service.exploreFeed("AUDIO", null, null, null))
                .assertNext(feed -> assertThat(feed.items()).isEmpty())
                .verifyComplete();
    }

    @Test
    void exploreFeedKeepsRowsWhenAuthorOrSignedUrlsCannotBeResolved() {
        var assetId = UUID.randomUUID();
        var row = exploreRow(
                assetId,
                "bob",
                "image",
                "queued",
                "protected-file",
                UUID.randomUUID(),
                "public work",
                "protected-thumb",
                NOW);
        when(assets.explore(isNull(), isNull(), eq(21))).thenReturn(Mono.just(List.of(row)));
        when(accounts.getUser("bob")).thenReturn(Mono.error(new IllegalStateException("missing user")));
        when(storageTransfer.downloadUrl("protected-file", null))
                .thenReturn(Mono.error(new IllegalStateException("signing failed")));
        when(storageTransfer.downloadUrl("protected-thumb", null))
                .thenReturn(Mono.error(new IllegalStateException("signing failed")));

        StepVerifier.create(service.exploreFeed(null, null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).hasSize(1);
                    assertThat(feed.items().getFirst().authorName()).isNull();
                    assertThat(feed.items().getFirst().playbackUrl()).isNull();
                    assertThat(feed.items().getFirst().thumbnailUrl()).isNull();
                })
                .verifyComplete();
    }

    @Test
    void exploreFeedUsesAssetCreationTimeForAStableCursor() {
        var rows = IntStream.range(0, 21)
                .mapToObj(index -> exploreRow(
                        UUID.randomUUID(),
                        "bob",
                        "image",
                        "succeeded",
                        "file-" + index,
                        UUID.randomUUID(),
                        "work",
                        null,
                        NOW.minusSeconds(index)))
                .toList();
        when(assets.explore(isNull(), isNull(), eq(21))).thenReturn(Mono.just(rows));

        StepVerifier.create(service.exploreFeed(null, null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).hasSize(20);
                    assertThat(feed.nextCursor()).isNotNull();
                    var position = CreationCursor.decode(feed.nextCursor());
                    assertThat(position.sortTime()).isEqualTo(rows.get(19).createdAt());
                    assertThat(position.id()).isEqualTo(rows.get(19).assetId());
                })
                .verifyComplete();
    }

    @Test
    void allFeedIncludesEveryStatusAndVisibility() {
        var draft = work(UUID.randomUUID(), "bob", "workspace-b", "draft", "private", null, 0, 0);
        var published = work(
                UUID.randomUUID(), "bob", "workspace-b", "published", "public", NOW, 1, 1);
        when(works.allFeed(isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of(draft, published)));

        StepVerifier.create(service.allFeed(null, null, null, null, null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).extracting(Work::id)
                            .containsExactly(draft.id(), published.id());
                    assertThat(feed.emptyState()).isNull();
                })
                .verifyComplete();
    }

    @Test
    void publicActivityWorksUsesThePublishedAtAndWorkIdCursor() {
        var activityId = UUID.randomUUID();
        var first = work(UUID.randomUUID(), "bob", "workspace-b", "published", "public", NOW, 1, 1);
        var second = work(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                "published",
                "public",
                NOW.minusSeconds(1),
                1,
                1);
        var third = work(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                "published",
                "public",
                NOW.minusSeconds(2),
                1,
                1);
        when(works.publicByActivity(eq(activityId), isNull(), eq(3)))
                .thenReturn(Mono.just(List.of(first, second, third)));

        StepVerifier.create(service.publicActivityWorks(activityId, null, 2))
                .assertNext(page -> {
                    assertThat(page.items()).extracting(Work::id)
                            .containsExactly(first.id(), second.id());
                    var position = CreationCursor.decode(page.nextCursor());
                    assertThat(position.sortTime()).isEqualTo(second.publishedAt());
                    assertThat(position.id()).isEqualTo(second.id());
                    assertThat(page.limit()).isEqualTo(2);
                    assertThat(page.emptyState()).isNull();
                    assertThat(page.generatedAt()).isEqualTo(NOW);
                })
                .verifyComplete();
    }

    @Test
    void emptyPublicActivityWorksHasADedicatedEmptyState() {
        var activityId = UUID.randomUUID();
        when(works.publicByActivity(eq(activityId), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of()));

        StepVerifier.create(service.publicActivityWorks(activityId, null, null))
                .assertNext(page -> {
                    assertThat(page.items()).isEmpty();
                    assertThat(page.nextCursor()).isNull();
                    assertThat(page.emptyState()).isEqualTo("暂无公开作品。");
                })
                .verifyComplete();
    }

    @Test
    void emptyFeedHasAnEmptyStateAndNoCursor() {
        when(assets.explore(isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of()));

        StepVerifier.create(service.exploreFeed(null, null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).isEmpty();
                    assertThat(feed.nextCursor()).isNull();
                    assertThat(feed.emptyState()).isNotBlank();
                })
                .verifyComplete();
    }

    @Test
    void approvesAndPublishesAWorkThroughTheAdministrativeTransitions() {
        var workId = UUID.randomUUID();
        var draft = work(workId, "bob", "workspace-b", "draft", "private", null, 0, 0);
        var approved = work(workId, "bob", "workspace-b", "approved", "private", null, 0, 0);
        var published = work(workId, "bob", "workspace-b", "published", "public", NOW, 0, 0);
        when(works.findById(workId)).thenReturn(Mono.just(draft));
        when(works.updateStatus(
                        workId,
                        CreationValues.CONTENT_STATUS_APPROVED,
                        CreationValues.VISIBILITY_PRIVATE,
                        null,
                        NOW))
                .thenReturn(Mono.just(approved));

        StepVerifier.create(service.approve(workId))
                .assertNext(result -> assertThat(result.status()).isEqualTo("approved"))
                .verifyComplete();

        when(works.findById(workId)).thenReturn(Mono.just(approved));
        when(works.updateStatus(
                        workId,
                        CreationValues.CONTENT_STATUS_PUBLISHED,
                        CreationValues.VISIBILITY_PUBLIC,
                        NOW,
                        NOW))
                .thenReturn(Mono.just(published));

        StepVerifier.create(service.publish(workId))
                .assertNext(result -> assertThat(result.status()).isEqualTo("published"))
                .verifyComplete();
    }

    @Test
    void archivesAPrivateWork() {
        var workId = UUID.randomUUID();
        var draft = work(workId, "bob", "workspace-b", "draft", "private", null, 0, 0);
        var archived = work(workId, "bob", "workspace-b", "archived", "private", null, 0, 0);
        when(works.findById(workId)).thenReturn(Mono.just(draft));
        when(works.updateStatus(workId, "archived", "private", null, NOW))
                .thenReturn(Mono.just(archived));

        StepVerifier.create(service.archive(workId))
                .assertNext(result -> assertThat(result.status()).isEqualTo("archived"))
                .verifyComplete();
    }

    @Test
    void rejectsArchivingAPublishedWork() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(
                work(workId, "bob", "workspace-b", "published", "public", NOW, 0, 0)));

        StepVerifier.create(service.archive(workId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("work-published-archive-conflict");
                        }))
                .verify();
    }

    @Test
    void rejectsArchivingAnAlreadyArchivedWork() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(
                work(workId, "bob", "workspace-b", "archived", "private", null, 0, 0)));

        StepVerifier.create(service.archive(workId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("work-already-archived");
                        }))
                .verify();
    }

    @Test
    void rejectsApprovingAnArchivedWork() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(
                work(workId, "bob", "workspace-b", "archived", "private", null, 0, 0)));

        StepVerifier.create(service.approve(workId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("work-archived");
                        }))
                .verify();

        verify(works, never()).updateStatus(any(), any(), any(), any(), any());
    }

    @Test
    void rejectsRejectingAnArchivedWork() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(
                work(workId, "bob", "workspace-b", "archived", "private", null, 0, 0)));

        StepVerifier.create(service.reject(workId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("work-archived");
                        }))
                .verify();

        verify(works, never()).updateStatus(any(), any(), any(), any(), any());
    }

    @Test
    void softDeletesAWorkThroughTheRepository() {
        var workId = UUID.randomUUID();
        when(works.softDelete(workId, NOW)).thenReturn(Mono.just(true));

        StepVerifier.create(service.softDelete(workId)).verifyComplete();
    }

    @Test
    void softDeleteHidesAnAlreadyDeletedWork() {
        var workId = UUID.randomUUID();
        when(works.softDelete(workId, NOW)).thenReturn(Mono.just(false));

        StepVerifier.create(service.softDelete(workId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("work-not-found");
                        }))
                .verify();
    }

    @Test
    void movesAWorkToAnActiveCategory() {
        var workId = UUID.randomUUID();
        var draft = work(workId, "bob", "workspace-b", "draft", "private", null, 0, 0);
        when(works.findById(workId)).thenReturn(Mono.just(draft));
        when(categories.validate("video-cinema")).thenReturn(Mono.empty());
        when(works.updateCategory(workId, "video-cinema", NOW)).thenReturn(Mono.just(draft));

        StepVerifier.create(service.moveCategory(workId, "video-cinema"))
                .assertNext(result -> assertThat(result.id()).isEqualTo(workId))
                .verifyComplete();
    }

    @Test
    void rejectsMovingAWorkWithoutACategory() {
        StepVerifier.create(service.moveCategory(UUID.randomUUID(), "  "))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("content-category-required");
                        }))
                .verify();
    }

    @Test
    void rejectsPublishingAWorkThatHasNotBeenApproved() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "bob", "workspace-b", "draft", "private", null, 0, 0)));

        StepVerifier.create(service.publish(workId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("work-not-approved");
                        }))
                .verify();
    }

    @Test
    void unpublishesAPublishedWorkAndKeepsItApproved() {
        var workId = UUID.randomUUID();
        var published = work(workId, "bob", "workspace-b", "published", "public", NOW, 0, 0);
        var approved = work(workId, "bob", "workspace-b", "approved", "private", null, 0, 0);
        when(works.findById(workId)).thenReturn(Mono.just(published));
        when(works.updateStatus(
                        workId,
                        CreationValues.CONTENT_STATUS_APPROVED,
                        CreationValues.VISIBILITY_PRIVATE,
                        null,
                        NOW))
                .thenReturn(Mono.just(approved));

        StepVerifier.create(service.unpublish(workId))
                .assertNext(result -> {
                    assertThat(result.status()).isEqualTo(CreationValues.CONTENT_STATUS_APPROVED);
                    assertThat(result.visibility()).isEqualTo(CreationValues.VISIBILITY_PRIVATE);
                })
                .verifyComplete();
    }

    @Test
    void rejectsUnpublishingAWorkThatIsNotPublished() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "bob", "workspace-b", "draft", "private", null, 0, 0)));

        StepVerifier.create(service.unpublish(workId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("work-not-published");
                        }))
                .verify();
    }

    @Test
    void unpublishOwnedAllowsTheOwnerToRemoveAPublishedWork() {
        var workId = UUID.randomUUID();
        var published = work(workId, "alice", "workspace-a", "published", "public", NOW, 0, 0);
        var approved = work(workId, "alice", "workspace-a", "approved", "private", null, 0, 0);
        when(works.findById(workId)).thenReturn(Mono.just(published));
        when(works.updateStatus(
                        workId,
                        CreationValues.CONTENT_STATUS_APPROVED,
                        CreationValues.VISIBILITY_PRIVATE,
                        null,
                        NOW))
                .thenReturn(Mono.just(approved));

        StepVerifier.create(service.unpublishOwned(ALICE, workId))
                .assertNext(result -> {
                    assertThat(result.status()).isEqualTo(CreationValues.CONTENT_STATUS_APPROVED);
                    assertThat(result.visibility()).isEqualTo(CreationValues.VISIBILITY_PRIVATE);
                })
                .verifyComplete();
    }

    @Test
    void unpublishOwnedHidesAnotherUsersPublishedWork() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "bob", "workspace-b", "published", "public", NOW, 0, 0)));

        StepVerifier.create(service.unpublishOwned(ALICE, workId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("work-not-found");
                        }))
                .verify();
    }

    @Test
    void unpublishOwnedRejectsAnOwnedWorkThatIsNotPublished() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "alice", "workspace-a", "draft", "private", null, 0, 0)));

        StepVerifier.create(service.unpublishOwned(ALICE, workId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("work-not-published");
                        }))
                .verify();
    }

    @Test
    void explicitLikeIsIdempotentWhenTheInteractionAlreadyExists() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "bob", "workspace-b", "published", "public", NOW, 1, 7)));
        when(interactions.exists(workId, "alice", CreationValues.INTERACTION_LIKE))
                .thenReturn(Mono.just(true));

        StepVerifier.create(service.like(ALICE, workId, true))
                .assertNext(result -> {
                    assertThat(result.active()).isTrue();
                    assertThat(result.count()).isEqualTo(7);
                })
                .verifyComplete();

        verify(interactions, never()).addLike(any(), any(), any(), any());
        verify(interactions, never()).removeLike(any(), any(), any());
    }

    @Test
    void explicitLikeAddsTheUniqueInteractionWhenMissing() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "bob", "workspace-b", "published", "public", NOW, 0, 0)));
        when(interactions.exists(workId, "alice", CreationValues.INTERACTION_LIKE))
                .thenReturn(Mono.just(false));
        when(interactions.addLike(eq(workId), eq("alice"), eq("workspace-a"), eq(NOW)))
                .thenReturn(Mono.just(new InteractionRepository.InteractionCount(true, 1)));

        StepVerifier.create(service.like(ALICE, workId, true))
                .assertNext(result -> {
                    assertThat(result.active()).isTrue();
                    assertThat(result.count()).isEqualTo(1);
                })
                .verifyComplete();
    }

    @Test
    void explicitLikeRemovesTheExistingInteractionWhenInactive() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "bob", "workspace-b", "published", "public", NOW, 0, 6)));
        when(interactions.exists(workId, "alice", CreationValues.INTERACTION_LIKE))
                .thenReturn(Mono.just(true));
        when(interactions.removeLike(workId, "alice", NOW))
                .thenReturn(Mono.just(new InteractionRepository.InteractionCount(false, 5)));

        StepVerifier.create(service.like(ALICE, workId, false))
                .assertNext(result -> {
                    assertThat(result.active()).isFalse();
                    assertThat(result.count()).isEqualTo(5);
                })
                .verifyComplete();
    }

    @Test
    void rejectsLikingYourOwnWork() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "alice", "workspace-a", "published", "public", NOW, 0, 0)));

        StepVerifier.create(service.like(ALICE, workId, true))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("work-self-interaction-forbidden");
                            assertThat(api.getReason()).isEqualTo("不能对自己的作品点赞或收藏。");
                        }))
                .verify();

        verify(interactions, never()).addLike(any(), any(), any(), any());
    }

    @Test
    void rejectsFavoritingYourOwnWork() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "alice", "workspace-a", "published", "public", NOW, 0, 0)));

        StepVerifier.create(service.favorite(ALICE, workId, true))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("work-self-interaction-forbidden");
                        }))
                .verify();

        verify(interactions, never()).addFavorite(any(), any(), any(), any());
    }

    @Test
    void rejectsLikeWhenTheInteractionRateLimitIsExceeded() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "bob", "workspace-b", "published", "public", NOW, 0, 0)));
        when(interactionGuard.allowInteraction("alice", CreationValues.INTERACTION_LIKE))
                .thenReturn(Mono.just(false));

        StepVerifier.create(service.like(ALICE, workId, true))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(429);
                            assertThat(api.getCode()).isEqualTo("work-interaction-rate-limited");
                            assertThat(api.getReason()).isEqualTo("操作过于频繁，请稍后再试。");
                        }))
                .verify();

        verify(interactions, never()).addLike(any(), any(), any(), any());
    }

    @Test
    void returnsTheCurrentCountWhenARepeatedShareIsDeduplicated() {
        var workId = UUID.randomUUID();
        var work = work(workId, "bob", "workspace-b", "published", "public", NOW, 0, 0);
        when(works.findById(workId)).thenReturn(Mono.just(work));
        when(interactionGuard.claimShare(workId, "alice")).thenReturn(Mono.just(false));

        StepVerifier.create(service.share(ALICE, workId))
                .assertNext(result -> assertThat(result.shareCount()).isEqualTo(3))
                .verifyComplete();

        verify(interactions, never()).share(any(), anyString(), anyString(), any());
    }

    @Test
    void incrementsShareWhenTheDedupeClaimSucceeds() {
        var workId = UUID.randomUUID();
        var work = work(workId, "bob", "workspace-b", "published", "public", NOW, 0, 0);
        when(works.findById(workId)).thenReturn(Mono.just(work));
        when(interactionGuard.claimShare(workId, "alice")).thenReturn(Mono.just(true));
        when(interactions.share(workId, "alice", "workspace-a", NOW)).thenReturn(Mono.just(6L));

        StepVerifier.create(service.share(ALICE, workId))
                .assertNext(result -> assertThat(result.shareCount()).isEqualTo(6))
                .verifyComplete();
    }

    @Test
    void rejectsLikingAMissingWork() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.empty());

        StepVerifier.create(service.like(ALICE, workId, true))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("work-not-found");
                        }))
                .verify();
    }

    @Test
    void favoriteToggleRemovesAnExistingFavorite() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "bob", "workspace-b", "published", "public", NOW, 0, 2)));
        when(interactions.exists(workId, "alice", CreationValues.INTERACTION_FAVORITE))
                .thenReturn(Mono.just(true));
        when(interactions.removeFavorite(eq(workId), eq("alice"), eq(NOW)))
                .thenReturn(Mono.just(new InteractionRepository.InteractionCount(false, 1)));

        StepVerifier.create(service.favorite(ALICE, workId, null))
                .assertNext(result -> {
                    assertThat(result.active()).isFalse();
                    assertThat(result.count()).isEqualTo(1);
                })
                .verifyComplete();
    }

    @Test
    void playFailsExplicitlyWhenTheWorkHasNoPrimaryAsset() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "bob", "workspace-b", "published", "public", NOW, 0, 0, null)));

        StepVerifier.create(service.play(ALICE, workId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("work-play-not-ready");
                        }))
                .verify();
    }

    @Test
    void playResolvesThePrimaryAssetThroughTheStorageDownloadUrl() {
        var workId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var expiresAt = NOW.plusSeconds(300);
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "bob", "workspace-b", "published", "public", NOW, 0, 0, assetId)));
        when(assets.findById(assetId)).thenReturn(Mono.just(asset(
                assetId, "bob", "workspace-b", "file-1")));
        when(storageTransfer.downloadUrl("file-1", null))
                .thenReturn(Mono.just(new DownloadUrl("https://storage.example/file-1", expiresAt)));

        StepVerifier.create(service.play(ALICE, workId))
                .assertNext(play -> {
                    assertThat(play.storageFileId()).isEqualTo("file-1");
                    assertThat(play.downloadUrl()).isEqualTo("https://storage.example/file-1");
                    assertThat(play.expiresAt()).isEqualTo(expiresAt);
                })
                .verifyComplete();
    }

    @Test
    void playRejectsAnotherOwnersPrivateDraftBeforeResolvingTheAsset() {
        var workId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "bob", "workspace-b", "draft", "private", null, 0, 0, assetId)));

        StepVerifier.create(service.play(ALICE, workId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("work-not-found");
                        }))
                .verify();

        verify(assets, never()).findById(any());
        verify(storageTransfer, never()).downloadUrl(anyString(), isNull());
    }

    @Test
    void playAllowsTheOwnerToPreviewAPrivateDraft() {
        var workId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "alice", "workspace-a", "draft", "private", null, 0, 0, assetId)));
        when(assets.findById(assetId)).thenReturn(Mono.just(asset(
                assetId, "alice", "workspace-a", "file-1")));
        when(storageTransfer.downloadUrl("file-1", null))
                .thenReturn(Mono.just(new DownloadUrl("https://storage.example/file-1", NOW)));

        StepVerifier.create(service.play(ALICE, workId))
                .assertNext(play -> assertThat(play.downloadUrl())
                        .isEqualTo("https://storage.example/file-1"))
                .verifyComplete();
    }

    @Test
    void playRejectsAPublicWorkWhoseAssetBelongsToAnotherOwner() {
        var workId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "bob", "workspace-b", "published", "public", NOW, 0, 0, assetId)));
        when(assets.findById(assetId)).thenReturn(Mono.just(asset(
                assetId, "carol", "workspace-b", "file-1")));

        StepVerifier.create(service.play(ALICE, workId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("work-play-not-ready");
                        }))
                .verify();

        verify(storageTransfer, never()).downloadUrl(anyString(), isNull());
    }

    @Test
    void playRejectsAPublicWorkWhoseAssetBelongsToAnotherWorkspace() {
        var workId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "bob", "workspace-b", "published", "public", NOW, 0, 0, assetId)));
        when(assets.findById(assetId)).thenReturn(Mono.just(asset(
                assetId, "bob", "workspace-a", "file-1")));

        StepVerifier.create(service.play(ALICE, workId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("work-play-not-ready");
                        }))
                .verify();

        verify(storageTransfer, never()).downloadUrl(anyString(), isNull());
    }

    @Test
    void reportRecordsARealInteractionWithoutModerationResult() {
        var workId = UUID.randomUUID();
        var reportId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "bob", "workspace-b", "published", "public", NOW, 0, 0)));
        when(interactions.report(
                        eq(workId), eq("alice"), eq("workspace-a"), anyMap(), eq(NOW)))
                .thenReturn(Mono.just(reportId));

        StepVerifier.create(service.report(ALICE, workId, new WorkReportRequest("spam", "details")))
                .assertNext(result -> {
                    assertThat(result.reportId()).isEqualTo(reportId);
                    assertThat(result.status()).isEqualTo("recorded");
                    assertThat(result.recordedAt()).isEqualTo(NOW);
                })
                .verifyComplete();
    }

    @Test
    void selfPublishCreatesAPublicWorkFromASucceededGeneration() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var templateId = UUID.randomUUID();
        var task = generationTask(
                taskId, assetId, GenerationTask.Status.SUCCEEDED, " 根据提示词生成 ", templateId);
        var asset = generatedAsset(assetId, taskId, "结果图");
        when(generationTasks.requireOwned(ALICE, taskId)).thenReturn(Mono.just(task));
        when(templateRepository.findById(templateId)).thenReturn(Mono.just(template(
                templateId, "alice", "workspace-a", "published", "public", NOW, "image")));
        when(assetArchive.require(ALICE, assetId)).thenReturn(Mono.just(asset));
        when(works.findByPrimaryAssetId(assetId, "alice", "workspace-a")).thenReturn(Mono.empty());
        when(works.insert(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));
        when(categories.validate("image-design")).thenReturn(Mono.empty());

        StepVerifier.create(service.selfPublish(
                        ALICE,
                        new WorkPublishRequest(
                                taskId,
                                assetId,
                                " 我的海报 ",
                                " 描述 ",
                                " image-design ",
                                List.of(" 海报 ", "海报", "设计"),
                                templateId)))
                .assertNext(work -> {
                    assertThat(work.status()).isEqualTo(CreationValues.CONTENT_STATUS_PUBLISHED);
                    assertThat(work.visibility()).isEqualTo(CreationValues.VISIBILITY_PUBLIC);
                    assertThat(work.publishedAt()).isEqualTo(NOW);
                    assertThat(work.coverAssetId()).isEqualTo(assetId);
                    assertThat(work.primaryAssetId()).isEqualTo(assetId);
                    assertThat(work.categoryKey()).isEqualTo("image-design");
                    assertThat(work.templateId()).isEqualTo(templateId);
                    assertThat(work.title()).isEqualTo("我的海报");
                    assertThat(work.description()).isEqualTo("描述");
                    assertThat(work.tags()).containsExactly("海报", "设计");
                    assertThat(work.metadata())
                            .containsEntry("generationTaskId", taskId.toString())
                            .containsEntry("resultAssetId", assetId.toString())
                            .containsEntry("modelId", task.modelId().toString());
                })
                .verifyComplete();
    }

    @Test
    void selfPublishRejectsAnotherOwnersPrivateTemplate() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var templateId = UUID.randomUUID();
        when(generationTasks.requireOwned(ALICE, taskId))
                .thenReturn(Mono.just(generationTask(
                        taskId, assetId, GenerationTask.Status.SUCCEEDED, "prompt")));
        when(templateRepository.findById(templateId)).thenReturn(Mono.just(template(
                templateId, "bob", "workspace-b", "published", "private", null, "image")));

        StepVerifier.create(service.selfPublish(
                        ALICE,
                        new WorkPublishRequest(
                                taskId, assetId, "title", null, null, null, templateId)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("template-not-found");
                        }))
                .verify();

        verify(assetArchive, never()).require(any(), any());
        verify(works, never()).insert(any());
    }

    @Test
    void selfPublishRejectsAudioTemplateAttribution() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var templateId = UUID.randomUUID();
        when(generationTasks.requireOwned(ALICE, taskId))
                .thenReturn(Mono.just(generationTask(
                        taskId, assetId, GenerationTask.Status.SUCCEEDED, "prompt")));
        when(templateRepository.findById(templateId)).thenReturn(Mono.just(template(
                templateId, "alice", "workspace-a", "published", "public", NOW, "audio")));

        StepVerifier.create(service.selfPublish(
                        ALICE,
                        new WorkPublishRequest(
                                taskId, assetId, "title", null, null, null, templateId)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-media-type-unsupported");
                        }))
                .verify();

        verify(works, never()).insert(any());
    }

    @Test
    void selfPublishRejectsTemplateWhoseMediaTypeDiffersFromTask() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var templateId = UUID.randomUUID();
        when(generationTasks.requireOwned(ALICE, taskId))
                .thenReturn(Mono.just(generationTask(
                        taskId, assetId, GenerationTask.Status.SUCCEEDED, "prompt")));
        when(templateRepository.findById(templateId)).thenReturn(Mono.just(template(
                templateId, "alice", "workspace-a", "published", "public", NOW, "video")));

        StepVerifier.create(service.selfPublish(
                        ALICE,
                        new WorkPublishRequest(
                                taskId, assetId, "title", null, null, null, templateId)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-media-type-mismatch");
                        }))
                .verify();

        verify(works, never()).insert(any());
        verify(assetArchive, never()).require(any(), any());
    }

    @Test
    void selfPublishRejectsTemplateWhoseOperationDiffersFromTask() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var templateId = UUID.randomUUID();
        when(generationTasks.requireOwned(ALICE, taskId))
                .thenReturn(Mono.just(generationTask(
                        taskId,
                        assetId,
                        GenerationTask.Status.SUCCEEDED,
                        "prompt",
                        null,
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT)));
        when(templateRepository.findById(templateId)).thenReturn(Mono.just(template(
                templateId, "alice", "workspace-a", "published", "public", NOW, "video", "reference")));

        StepVerifier.create(service.selfPublish(
                        ALICE,
                        new WorkPublishRequest(
                                taskId, assetId, "title", null, null, null, templateId)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("template-operation-mismatch");
                        }))
                .verify();

        verify(works, never()).insert(any());
    }

    @Test
    void selfPublishRejectsConflictingTemplateAttributionFromTheTask() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var taskTemplateId = UUID.randomUUID();
        var requestTemplateId = UUID.randomUUID();
        when(generationTasks.requireOwned(ALICE, taskId))
                .thenReturn(Mono.just(generationTask(
                        taskId,
                        assetId,
                        GenerationTask.Status.SUCCEEDED,
                        "prompt",
                        taskTemplateId)));

        StepVerifier.create(service.selfPublish(
                        ALICE,
                        new WorkPublishRequest(
                                taskId, assetId, "title", null, null, null, requestTemplateId)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("work-template-attribution-conflict");
                        }))
                .verify();

        verifyNoInteractions(templateRepository);
        verify(works, never()).insert(any());
    }

    @Test
    void selfPublishFallsBackThroughPromptAssetNameAndDefaultTitle() {
        var promptTaskId = UUID.randomUUID();
        var promptAssetId = UUID.randomUUID();
        var nameTaskId = UUID.randomUUID();
        var nameAssetId = UUID.randomUUID();
        var defaultTaskId = UUID.randomUUID();
        var defaultAssetId = UUID.randomUUID();
        when(generationTasks.requireOwned(ALICE, promptTaskId))
                .thenReturn(Mono.just(generationTask(
                        promptTaskId, promptAssetId, GenerationTask.Status.SUCCEEDED, " 提示词标题 ")));
        when(generationTasks.requireOwned(ALICE, nameTaskId))
                .thenReturn(Mono.just(generationTask(
                        nameTaskId, nameAssetId, GenerationTask.Status.SUCCEEDED, "   ")));
        when(generationTasks.requireOwned(ALICE, defaultTaskId))
                .thenReturn(Mono.just(generationTask(
                        defaultTaskId, defaultAssetId, GenerationTask.Status.SUCCEEDED, "   ")));
        when(assetArchive.require(ALICE, promptAssetId))
                .thenReturn(Mono.just(generatedAsset(promptAssetId, promptTaskId, "结果图")));
        when(assetArchive.require(ALICE, nameAssetId))
                .thenReturn(Mono.just(generatedAsset(nameAssetId, nameTaskId, " 资产名称 ")));
        when(assetArchive.require(ALICE, defaultAssetId))
                .thenReturn(Mono.just(generatedAsset(defaultAssetId, defaultTaskId, "   ")));
        when(works.findByPrimaryAssetId(any(), eq("alice"), eq("workspace-a")))
                .thenReturn(Mono.empty());
        when(works.insert(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.selfPublish(
                        ALICE, new WorkPublishRequest(promptTaskId, promptAssetId, " ", null, null, null)))
                .assertNext(work -> assertThat(work.title()).isEqualTo("提示词标题"))
                .verifyComplete();
        StepVerifier.create(service.selfPublish(
                        ALICE, new WorkPublishRequest(nameTaskId, nameAssetId, null, null, null, null)))
                .assertNext(work -> assertThat(work.title()).isEqualTo("资产名称"))
                .verifyComplete();
        StepVerifier.create(service.selfPublish(
                        ALICE, new WorkPublishRequest(defaultTaskId, defaultAssetId, null, null, null, null)))
                .assertNext(work -> assertThat(work.title()).isEqualTo("未命名作品"))
                .verifyComplete();
    }

    @Test
    void selfPublishTruncatesAnExplicitTitleToTheStoredMaximum() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        when(generationTasks.requireOwned(ALICE, taskId)).thenReturn(Mono.just(generationTask(
                taskId, assetId, GenerationTask.Status.SUCCEEDED, "prompt")));
        when(assetArchive.require(ALICE, assetId))
                .thenReturn(Mono.just(generatedAsset(assetId, taskId, "asset")));
        when(works.findByPrimaryAssetId(assetId, "alice", "workspace-a")).thenReturn(Mono.empty());
        when(works.insert(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.selfPublish(
                        ALICE,
                        new WorkPublishRequest(taskId, assetId, "x".repeat(600), null, null, null)))
                .assertNext(work -> assertThat(work.title()).hasSize(512))
                .verifyComplete();
    }

    @Test
    void selfPublishRejectsANonSucceededTask() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        when(generationTasks.requireOwned(ALICE, taskId)).thenReturn(Mono.just(generationTask(
                taskId, assetId, GenerationTask.Status.FAILED, "prompt")));

        StepVerifier.create(service.selfPublish(
                        ALICE, new WorkPublishRequest(taskId, assetId, "title", null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("work-generation-not-succeeded");
                        }))
                .verify();
    }

    @Test
    void selfPublishRejectsAnAssetOutsideTheTaskResults() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var otherAssetId = UUID.randomUUID();
        when(generationTasks.requireOwned(ALICE, taskId)).thenReturn(Mono.just(generationTask(
                taskId, otherAssetId, GenerationTask.Status.SUCCEEDED, "prompt")));

        StepVerifier.create(service.selfPublish(
                        ALICE, new WorkPublishRequest(taskId, assetId, "title", null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("work-result-asset-invalid");
                        }))
                .verify();

        verify(assetArchive, never()).require(any(), any());
    }

    @Test
    void selfPublishReturnsAnExistingPublicWorkIdempotently() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var existing = work(
                UUID.randomUUID(), "alice", "workspace-a", "published", "public", NOW, 0, 0, assetId);
        when(generationTasks.requireOwned(ALICE, taskId)).thenReturn(Mono.just(generationTask(
                taskId, assetId, GenerationTask.Status.SUCCEEDED, "prompt")));
        when(assetArchive.require(ALICE, assetId))
                .thenReturn(Mono.just(generatedAsset(assetId, taskId, "asset")));
        when(works.findByPrimaryAssetId(assetId, "alice", "workspace-a"))
                .thenReturn(Mono.just(existing));

        StepVerifier.create(service.selfPublish(
                        ALICE, new WorkPublishRequest(taskId, assetId, "title", null, null, null)))
                .assertNext(work -> assertThat(work.id()).isEqualTo(existing.id()))
                .verifyComplete();

        verify(works, never()).insert(any());
        verify(works, never()).updateStatus(any(), anyString(), anyString(), any(), any());
    }

    @Test
    void selfPublishPromotesAnExistingDraft() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var existing = work(
                UUID.randomUUID(), "alice", "workspace-a", "draft", "private", null, 0, 0, assetId);
        var published = work(
                existing.id(), "alice", "workspace-a", "published", "public", NOW, 0, 0, assetId);
        when(generationTasks.requireOwned(ALICE, taskId)).thenReturn(Mono.just(generationTask(
                taskId, assetId, GenerationTask.Status.SUCCEEDED, "prompt")));
        when(assetArchive.require(ALICE, assetId))
                .thenReturn(Mono.just(generatedAsset(assetId, taskId, "asset")));
        when(works.findByPrimaryAssetId(assetId, "alice", "workspace-a"))
                .thenReturn(Mono.just(existing));
        when(works.updateStatus(
                        existing.id(),
                        CreationValues.CONTENT_STATUS_PUBLISHED,
                        CreationValues.VISIBILITY_PUBLIC,
                        NOW,
                        NOW))
                .thenReturn(Mono.just(published));

        StepVerifier.create(service.selfPublish(
                        ALICE, new WorkPublishRequest(taskId, assetId, "title", null, null, null)))
                .assertNext(work -> assertThat(work.status())
                        .isEqualTo(CreationValues.CONTENT_STATUS_PUBLISHED))
                .verifyComplete();

        verify(works).updateStatus(
                existing.id(),
                CreationValues.CONTENT_STATUS_PUBLISHED,
                CreationValues.VISIBILITY_PUBLIC,
                NOW,
                NOW);
    }

    @Test
    void selfPublishRejectsAnArchivedExistingWork() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var existing = work(
                UUID.randomUUID(), "alice", "workspace-a", "archived", "private", null, 0, 0, assetId);
        when(generationTasks.requireOwned(ALICE, taskId)).thenReturn(Mono.just(generationTask(
                taskId, assetId, GenerationTask.Status.SUCCEEDED, "prompt")));
        when(assetArchive.require(ALICE, assetId))
                .thenReturn(Mono.just(generatedAsset(assetId, taskId, "asset")));
        when(works.findByPrimaryAssetId(assetId, "alice", "workspace-a"))
                .thenReturn(Mono.just(existing));

        StepVerifier.create(service.selfPublish(
                        ALICE, new WorkPublishRequest(taskId, assetId, "title", null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("work-publish-conflict");
                        }))
                .verify();
    }

    @Test
    void selfPublishRequiresGenerationTaskAndResultAssetIdentifiers() {
        StepVerifier.create(service.selfPublish(ALICE, null))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("work-publish-body-required");
                        }))
                .verify();
        StepVerifier.create(service.selfPublish(
                        ALICE, new WorkPublishRequest(null, UUID.randomUUID(), "title", null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("work-generation-task-required");
                        }))
                .verify();
        StepVerifier.create(service.selfPublish(
                        ALICE, new WorkPublishRequest(UUID.randomUUID(), null, "title", null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("work-result-asset-required");
                        }))
                .verify();
    }

    @Test
    void selfPublishPropagatesMissingTaskOrAssetAsNotFound() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        when(generationTasks.requireOwned(ALICE, taskId))
                .thenReturn(Mono.error(new ApiException(
                        HttpStatus.NOT_FOUND, "generation-task-not-found", "生成记录不存在。")));
        StepVerifier.create(service.selfPublish(
                        ALICE, new WorkPublishRequest(taskId, assetId, "title", null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("generation-task-not-found");
                        }))
                .verify();

        var ownedTaskId = UUID.randomUUID();
        when(generationTasks.requireOwned(ALICE, ownedTaskId)).thenReturn(Mono.just(generationTask(
                ownedTaskId, assetId, GenerationTask.Status.SUCCEEDED, "prompt")));
        when(assetArchive.require(ALICE, assetId))
                .thenReturn(Mono.error(new ApiException(
                        HttpStatus.NOT_FOUND, "asset-not-found", "资产不存在。")));
        StepVerifier.create(service.selfPublish(
                        ALICE, new WorkPublishRequest(ownedTaskId, assetId, "title", null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("asset-not-found");
                        }))
                .verify();
    }

    @Test
    void ownedPublishedFeedUsesTheCurrentIdentityAndPublishedCursor() {
        var newest = work(
                UUID.randomUUID(), "alice", "workspace-a", "published", "public", NOW, 0, 0);
        var older = work(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                "published",
                "public",
                NOW.minusSeconds(10),
                0,
                0);
        when(works.ownedPublishedFeed("alice", "workspace-a", null, null, 2))
                .thenReturn(Mono.just(List.of(newest, older)));

        StepVerifier.create(service.ownedPublishedFeed(ALICE, null, 1))
                .assertNext(page -> {
                    assertThat(page.items()).containsExactly(newest);
                    assertThat(page.nextCursor()).isNotBlank();
                    assertThat(page.emptyState()).isNull();
                })
                .verifyComplete();
    }

    private static Asset asset(
            UUID id, String owner, String workspace, String storageFileId) {
        return new Asset(
                id,
                owner,
                workspace,
                "image",
                "creation",
                storageFileId,
                null,
                null,
                "asset",
                null,
                "prompt",
                Map.of(),
                "image/png",
                1L,
                1,
                1,
                null,
                List.of(),
                Map.of(),
                CreationValues.ASSET_STATUS_ACTIVE,
                NOW,
                NOW);
    }

    private static Asset generatedAsset(UUID id, UUID generationTaskId, String name) {
        return new Asset(
                id,
                "alice",
                "workspace-a",
                "image",
                "creation",
                "file-" + id,
                generationTaskId,
                null,
                name,
                null,
                "prompt",
                Map.of(),
                "image/png",
                1L,
                1024,
                1024,
                null,
                List.of(),
                Map.of(),
                CreationValues.ASSET_STATUS_ACTIVE,
                NOW,
                NOW);
    }

    private static GenerationTask generationTask(
            UUID id, UUID resultAssetId, GenerationTask.Status status, String prompt) {
        return generationTask(id, resultAssetId, status, prompt, null);
    }

    private static GenerationTask generationTask(
            UUID id, UUID resultAssetId, GenerationTask.Status status, String prompt, UUID templateId) {
        return generationTask(
                id,
                resultAssetId,
                status,
                prompt,
                templateId,
                GenerationTask.MediaType.IMAGE,
                GenerationTask.Operation.TEXT);
    }

    private static GenerationTask generationTask(
            UUID id,
            UUID resultAssetId,
            GenerationTask.Status status,
            String prompt,
            UUID templateId,
            GenerationTask.MediaType mediaType,
            GenerationTask.Operation operation) {
        return new GenerationTask(
                id,
                "alice",
                "workspace-a",
                null,
                null,
                null,
                null,
                templateId,
                mediaType,
                operation,
                UUID.randomUUID(),
                prompt,
                Map.of(),
                List.of(),
                status,
                true,
                "provider-task",
                List.of(resultAssetId.toString()),
                null,
                null,
                null,
                "idempotency",
                NOW,
                NOW,
                NOW);
    }

    private static Template template(
            UUID id,
            String ownerId,
            String workspaceId,
            String status,
            String visibility,
            Instant publishedAt,
            String mediaType) {
        return template(id, ownerId, workspaceId, status, visibility, publishedAt, mediaType, null);
    }

    private static Template template(
            UUID id,
            String ownerId,
            String workspaceId,
            String status,
            String visibility,
            Instant publishedAt,
            String mediaType,
            String operation) {
        return new Template(
                id,
                ownerId,
                workspaceId,
                "template-" + id,
                "Template",
                "description",
                mediaType,
                operation,
                null,
                null,
                "prompt",
                Map.of(),
                Map.of(),
                null,
                List.of(),
                Map.of(),
                status,
                visibility,
                publishedAt,
                NOW,
                NOW);
    }

    private static ExploreRow exploreRow(
            UUID assetId,
            String ownerId,
            String workspaceId,
            String kind,
            String assetName,
            String taskStatus,
            String storageFileId,
            UUID workId,
            String workTitle,
            String workStatus,
            String workVisibility,
            Instant workPublishedAt,
            Instant workUnpublishedAt,
            String thumbnailStorageFileId,
            Instant createdAt) {
        return exploreRow(
                assetId,
                ownerId,
                workspaceId,
                kind,
                assetName,
                taskStatus,
                storageFileId,
                workId,
                workTitle,
                workStatus,
                workVisibility,
                workPublishedAt,
                workUnpublishedAt,
                0L,
                0L,
                thumbnailStorageFileId,
                createdAt,
                null,
                null,
                null,
                null);
    }

    private static ExploreRow exploreRow(
            UUID assetId,
            String ownerId,
            String workspaceId,
            String kind,
            String assetName,
            String taskStatus,
            String storageFileId,
            UUID workId,
            String workTitle,
            String workStatus,
            String workVisibility,
            Instant workPublishedAt,
            Instant workUnpublishedAt,
            long workViewCount,
            long workLikeCount,
            String thumbnailStorageFileId,
            Instant createdAt,
            String prompt,
            Map<String, Object> settings,
            UUID modelId,
            String modelLabel) {
        return new ExploreRow(
                assetId,
                ownerId,
                workspaceId,
                kind,
                assetName,
                null,
                null,
                null,
                createdAt,
                storageFileId,
                taskStatus,
                workId,
                workTitle,
                workStatus,
                workVisibility,
                workPublishedAt,
                workUnpublishedAt,
                workViewCount,
                workLikeCount,
                thumbnailStorageFileId,
                prompt,
                settings,
                modelId,
                modelLabel);
    }

    private static ExploreRow exploreRow(
            UUID assetId,
            String ownerId,
            String kind,
            String taskStatus,
            String storageFileId,
            UUID workId,
            String workTitle,
            String thumbnailStorageFileId,
            Instant createdAt) {
        return workId == null
                ? exploreRow(
                        assetId,
                        ownerId,
                        kind,
                        taskStatus,
                        storageFileId,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        thumbnailStorageFileId,
                        createdAt)
                : exploreRow(
                        assetId,
                        ownerId,
                        kind,
                        taskStatus,
                        storageFileId,
                        workId,
                        workTitle,
                        CreationValues.CONTENT_STATUS_PUBLISHED,
                        CreationValues.VISIBILITY_PUBLIC,
                        createdAt,
                        null,
                        thumbnailStorageFileId,
                        createdAt);
    }

    private static ExploreRow exploreRow(
            UUID assetId,
            String ownerId,
            String kind,
            String taskStatus,
            String storageFileId,
            UUID workId,
            String workTitle,
            String workStatus,
            String workVisibility,
            Instant workPublishedAt,
            Instant workUnpublishedAt,
            String thumbnailStorageFileId,
            Instant createdAt) {
        return exploreRow(
                assetId,
                ownerId,
                ALICE.workspaceId(),
                kind,
                null,
                taskStatus,
                storageFileId,
                workId,
                workTitle,
                workStatus,
                workVisibility,
                workPublishedAt,
                workUnpublishedAt,
                thumbnailStorageFileId,
                createdAt);
    }

    private static User user(String displayName) {
        var user = new User();
        var spec = new User.UserSpec();
        spec.setDisplayName(displayName);
        user.setSpec(spec);
        return user;
    }

    private static byte[] png(int width, int height) {
        try {
            var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            var output = new ByteArrayOutputStream();
            ImageIO.write(image, "png", output);
            return output.toByteArray();
        } catch (java.io.IOException error) {
            throw new AssertionError(error);
        }
    }

    private static BufferedImage readImage(byte[] bytes) {
        try {
            return ImageIO.read(new java.io.ByteArrayInputStream(bytes));
        } catch (java.io.IOException error) {
            throw new AssertionError(error);
        }
    }

    private static DownloadUrl downloadUrl(String url) {
        return new DownloadUrl(url, NOW.plusSeconds(300));
    }

    private static Work work(
            UUID id,
            String owner,
            String workspace,
            String status,
            String visibility,
            Instant publishedAt,
            long views,
            long likes) {
        return work(id, owner, workspace, status, visibility, publishedAt, views, likes, UUID.randomUUID());
    }

    private static Work work(
            UUID id,
            String owner,
            String workspace,
            String status,
            String visibility,
            Instant publishedAt,
            long views,
            long likes,
            UUID primaryAssetId) {
        return new Work(
                id,
                owner,
                workspace,
                "title",
                "description",
                null,
                null,
                primaryAssetId,
                null,
                null,
                null,
                List.of(),
                Map.of(),
                status,
                visibility,
                views,
                likes,
                2,
                3,
                4,
                publishedAt,
                NOW,
                NOW);
    }
}
