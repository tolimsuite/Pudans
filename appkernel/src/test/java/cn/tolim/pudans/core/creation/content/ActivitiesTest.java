package cn.tolim.pudans.core.creation.content;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.creation.Activity;
import cn.tolim.pudans.contract.creation.ActivitySubmission;
import cn.tolim.pudans.contract.creation.Asset;
import cn.tolim.pudans.contract.creation.CreationValues;
import cn.tolim.pudans.contract.creation.Template;
import cn.tolim.pudans.contract.creation.Work;
import cn.tolim.pudans.contract.creation.dto.ActivitySubmissionReviewRequest;
import cn.tolim.pudans.contract.creation.dto.ActivitySubmissionRequest;
import cn.tolim.pudans.contract.creation.dto.ActivityUpsertRequest;
import cn.tolim.pudans.contract.creation.dto.WorkPage;
import cn.tolim.pudans.core.creation.archive.Assets;
import cn.tolim.pudans.core.storage.StorageTransfer;
import cn.tolim.pudans.core.storage.download.DownloadUrl;
import cn.tolim.pudans.core.user.Accounts;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.creation.ActivityRepository;
import cn.tolim.pudans.infra.r2dbc.creation.ActivitySubmissionRepository;
import cn.tolim.pudans.infra.r2dbc.creation.AssetRepository;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class ActivitiesTest {

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");

    private static final RequestIdentity ALICE = new RequestIdentity("alice", "workspace-a");

    @Mock
    ActivityRepository activities;

    @Mock
    ActivitySubmissionRepository submissions;

    @Mock
    Works works;

    @Mock
    ContentCategories categories;

    @Mock
    Assets assets;

    @Mock
    Templates templates;

    @Mock
    AssetRepository assetRepository;

    @Mock
    StorageTransfer storageTransfer;

    @Mock
    Accounts accounts;

    private Activities service;

    @BeforeEach
    void setUp() {
        service = new Activities(
                activities,
                submissions,
                works,
                categories,
                assets,
                templates,
                assetRepository,
                storageTransfer,
                accounts);
        service.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void feedUsesOneExtraRepositoryRowToDetectTheNextPage() {
        var first = activity(UUID.randomUUID(), "bob", "published", "public");
        var second = activity(UUID.randomUUID(), "bob", "published", "public");
        var third = activity(UUID.randomUUID(), "bob", "published", "public");
        when(activities.feed(isNull(), isNull(), isNull(), eq(3)))
                .thenReturn(Mono.just(List.of(first, second, third)));

        StepVerifier.create(service.feed(ALICE, null, null, null, 2))
                .assertNext(feed -> {
                    assertThat(feed.items()).extracting(Activity::id)
                            .containsExactly(first.id(), second.id());
                    assertThat(feed.nextCursor()).isNotBlank();
                    assertThat(feed.emptyState()).isNull();
                })
                .verifyComplete();
    }

    @Test
    void allFeedIncludesEveryStatusAndVisibility() {
        var draft = activity(UUID.randomUUID(), "bob", "draft", "private", false);
        var published = activity(UUID.randomUUID(), "bob", "published", "public");
        when(activities.allFeed(isNull(), isNull(), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of(draft, published)));

        StepVerifier.create(service.allFeed(null, null, null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).extracting(Activity::id)
                            .containsExactly(draft.id(), published.id());
                    assertThat(feed.emptyState()).isNull();
                })
                .verifyComplete();
    }

    @Test
    void filtersTheAdministrativeFeedByNormalizedStatus() {
        var rejected = activity(UUID.randomUUID(), "bob", "rejected", "private", false);
        when(activities.allFeed(isNull(), isNull(), eq("rejected"), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of(rejected)));

        StepVerifier.create(service.allFeed(null, null, " REJECTED ", null, null))
                .assertNext(feed -> assertThat(feed.items()).extracting(Activity::id)
                        .containsExactly(rejected.id()))
                .verifyComplete();
    }

    @Test
    void rejectsAnUnknownAdministrativeStatus() {
        assertThatThrownBy(() -> service.allFeed(null, null, "deleted", null, null))
                .isInstanceOfSatisfying(ApiException.class, api -> {
                    assertThat(api.getStatusCode().value()).isEqualTo(400);
                    assertThat(api.getCode()).isEqualTo("activity-status-invalid");
                });
    }

    @Test
    void hidesANonOfficialPublicActivityFromOtherUsers() {
        var activityId = UUID.randomUUID();
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(
                        activityId, "bob", "published", "public", false)));

        StepVerifier.create(service.view(ALICE, activityId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("activity-not-found");
                        }))
                .verify();
    }

    @Test
    void showsAPublicOfficialActivityToOtherUsers() {
        var activityId = UUID.randomUUID();
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(
                        activityId, "bob", "published", "public", true)));

        StepVerifier.create(service.view(ALICE, activityId))
                .assertNext(activity -> assertThat(activity.id()).isEqualTo(activityId))
                .verifyComplete();
    }

    @Test
    void ownerCanViewOwnNonOfficialDraftActivity() {
        var activityId = UUID.randomUUID();
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(
                        activityId, "alice", "draft", "private", false)));

        StepVerifier.create(service.view(ALICE, activityId))
                .assertNext(activity -> assertThat(activity.id()).isEqualTo(activityId))
                .verifyComplete();
    }

    @Test
    void publicOfficialActivityListsOnlyPublicActivityWorks() {
        var activityId = UUID.randomUUID();
        var work = work(UUID.randomUUID(), "bob", "workspace-b");
        var page = new WorkPage(List.of(work), null, 20, null, NOW);
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(
                        activityId, "bob", "published", "public", true)));
        when(works.publicActivityWorks(activityId, null, null)).thenReturn(Mono.just(page));

        StepVerifier.create(service.works(ALICE, activityId, null, null))
                .assertNext(result -> assertThat(result.items()).containsExactly(work))
                .verifyComplete();
    }

    @Test
    void hidesWorksOfANonOfficialPublicActivityFromOtherUsers() {
        var activityId = UUID.randomUUID();
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(
                        activityId, "bob", "published", "public", false)));

        StepVerifier.create(service.works(ALICE, activityId, null, null))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("activity-not-found");
                        }))
                .verify();

        verify(works, never()).publicActivityWorks(any(), any(), any());
    }

    @Test
    void ownerCanListWorksOfOwnDraftActivity() {
        var activityId = UUID.randomUUID();
        var page = new WorkPage(List.of(), null, 20, "暂无公开作品。", NOW);
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(
                        activityId, "alice", "draft", "private", false)));
        when(works.publicActivityWorks(activityId, null, null)).thenReturn(Mono.just(page));

        StepVerifier.create(service.works(ALICE, activityId, null, null))
                .assertNext(result -> assertThat(result.items()).isEmpty())
                .verifyComplete();
    }

    @Test
    void emptyActivityFeedReturnsAnEmptyState() {
        when(activities.feed(isNull(), isNull(), isNull(), eq(21))).thenReturn(Mono.just(List.of()));

        StepVerifier.create(service.feed(ALICE, null, null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).isEmpty();
                    assertThat(feed.emptyState()).isNotBlank();
                })
                .verifyComplete();
    }

    @Test
    void feedAddsSignedCoverUrlsToPublicActivities() {
        var item = activityWithCover(UUID.randomUUID(), UUID.randomUUID());
        when(activities.feed(isNull(), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of(item)));
        when(assetRepository.findById(item.coverAssetId()))
                .thenReturn(Mono.just(asset(item.coverAssetId())));
        when(storageTransfer.downloadUrl(eq("file-1"), isNull()))
                .thenReturn(Mono.just(new DownloadUrl(
                        "https://cdn.example/cover?token=1", NOW.plusSeconds(300))));

        StepVerifier.create(service.feed(ALICE, null, null, null, null))
                .assertNext(feed -> assertThat(feed.items())
                        .extracting(Activity::coverUrl)
                        .containsExactly("https://cdn.example/cover?token=1"))
                .verifyComplete();
    }

    @Test
    void feedKeepsActivitiesWhenCoverAssetLookupFails() {
        var item = activityWithCover(UUID.randomUUID(), UUID.randomUUID());
        when(activities.feed(isNull(), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of(item)));
        when(assetRepository.findById(item.coverAssetId()))
                .thenReturn(Mono.error(new IllegalStateException("asset lookup failed")));

        StepVerifier.create(service.feed(ALICE, null, null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).extracting(Activity::id).containsExactly(item.id());
                    assertThat(feed.items()).extracting(Activity::coverUrl).containsExactly((String) null);
                })
                .verifyComplete();
    }

    @Test
    void feedKeepsActivitiesWhenCoverSigningFails() {
        var item = activityWithCover(UUID.randomUUID(), UUID.randomUUID());
        when(activities.feed(isNull(), isNull(), isNull(), eq(21)))
                .thenReturn(Mono.just(List.of(item)));
        when(assetRepository.findById(item.coverAssetId()))
                .thenReturn(Mono.just(asset(item.coverAssetId())));
        when(storageTransfer.downloadUrl(eq("file-1"), isNull()))
                .thenReturn(Mono.error(new IllegalStateException("storage unavailable")));

        StepVerifier.create(service.feed(ALICE, null, null, null, null))
                .assertNext(feed -> {
                    assertThat(feed.items()).extracting(Activity::id).containsExactly(item.id());
                    assertThat(feed.items()).extracting(Activity::coverUrl).containsExactly((String) null);
                })
                .verifyComplete();
    }

    @Test
    void viewAddsSignedCoverUrlToPublicOfficialActivity() {
        var activityId = UUID.randomUUID();
        var item = activityWithCover(activityId, UUID.randomUUID());
        when(activities.findById(activityId)).thenReturn(Mono.just(item));
        when(assetRepository.findById(item.coverAssetId()))
                .thenReturn(Mono.just(asset(item.coverAssetId())));
        when(storageTransfer.downloadUrl(eq("file-1"), isNull()))
                .thenReturn(Mono.just(new DownloadUrl(
                        "https://cdn.example/cover?token=2", NOW.plusSeconds(300))));

        StepVerifier.create(service.view(ALICE, activityId))
                .assertNext(activity -> assertThat(activity.coverUrl())
                        .isEqualTo("https://cdn.example/cover?token=2"))
                .verifyComplete();
    }

    @Test
    void viewDoesNotSignCoverForOwnedDraftActivity() {
        var activityId = UUID.randomUUID();
        var item = activityWithCover(
                activityId, UUID.randomUUID(), "alice", "draft", "private", false);
        when(activities.findById(activityId)).thenReturn(Mono.just(item));

        StepVerifier.create(service.view(ALICE, activityId))
                .assertNext(activity -> assertThat(activity.coverUrl()).isNull())
                .verifyComplete();

        verify(assetRepository, never()).findById(any());
        verify(storageTransfer, never()).downloadUrl(any(), any());
    }

    @Test
    void approvesAnActivityForReview() {
        var activityId = UUID.randomUUID();
        var draft = activity(activityId, "bob", "draft", "private");
        var approved = activity(activityId, "bob", "approved", "private");
        when(activities.findById(activityId)).thenReturn(Mono.just(draft));
        when(activities.updateStatus(activityId, "draft", "approved", "private", NOW))
                .thenReturn(Mono.just(approved));

        StepVerifier.create(service.approve(activityId))
                .assertNext(result -> assertThat(result.status()).isEqualTo("approved"))
                .verifyComplete();
    }

    @Test
    void rejectsPublishingAnActivityThatHasNotBeenApproved() {
        var activityId = UUID.randomUUID();
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(activityId, "bob", "draft", "private")));

        StepVerifier.create(service.publish(activityId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("activity-not-approved");
                        }))
                .verify();
    }

    @Test
    void cannotSubmitAWorkOwnedByAnotherUser() {
        var activityId = UUID.randomUUID();
        var workId = UUID.randomUUID();
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(activityId, "bob", "published", "public")));
        when(works.findById(workId)).thenReturn(Mono.just(work(workId, "bob", "workspace-a")));
        when(works.isOwned(org.mockito.ArgumentMatchers.any(), eq(ALICE))).thenReturn(false);

        StepVerifier.create(service.submit(ALICE, activityId, new ActivitySubmissionRequest(workId)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("work-not-found");
                        }))
                .verify();
    }

    @Test
    void emptySubmissionListHasAnEmptyState() {
        var activityId = UUID.randomUUID();
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(activityId, "bob", "published", "public")));
        when(submissions.listMine(activityId, "alice", "workspace-a")).thenReturn(Mono.just(List.of()));

        StepVerifier.create(service.mine(ALICE, activityId))
                .assertNext(page -> {
                    assertThat(page.items()).isEmpty();
                    assertThat(page.emptyState()).isNotBlank();
                })
                .verifyComplete();
    }

    @Test
    void ownerCanReadSubmissionHistoryAfterTheActivityIsArchived() {
        var activityId = UUID.randomUUID();
        var submission = submission(activityId, CreationValues.SUBMISSION_STATUS_REJECTED);
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(activityId, "alice", "archived", "private", false)));
        when(submissions.listMine(activityId, "alice", "workspace-a"))
                .thenReturn(Mono.just(List.of(submission)));
        when(works.findById(submission.workId())).thenReturn(Mono.just(work(
                submission.workId(), "alice", "workspace-a")));
        when(accounts.getUser("alice")).thenReturn(Mono.empty());

        StepVerifier.create(service.mine(ALICE, activityId))
                .assertNext(page -> {
                    assertThat(page.items()).hasSize(1);
                    assertThat(page.items().getFirst().id()).isEqualTo(submission.id());
                    assertThat(page.items().getFirst().workTitle()).isEqualTo("title");
                })
                .verifyComplete();
    }

    @Test
    void submissionStatusComesFromTheRealSubmittedState() {
        var activityId = UUID.randomUUID();
        var workId = UUID.randomUUID();
        var activity = activity(activityId, "bob", "published", "public");
        var work = work(workId, "alice", "workspace-a");
        when(activities.findById(activityId)).thenReturn(Mono.just(activity));
        when(works.findById(workId)).thenReturn(Mono.just(work));
        when(works.isOwned(work, ALICE)).thenReturn(true);
        when(submissions.find(activityId, workId)).thenReturn(Mono.empty());
        when(submissions.insert(org.mockito.ArgumentMatchers.any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.submit(ALICE, activityId, new ActivitySubmissionRequest(workId)))
                .assertNext(submission -> {
                    assertThat(submission.activityId()).isEqualTo(activityId);
                    assertThat(submission.workId()).isEqualTo(workId);
                    assertThat(submission.ownerId()).isEqualTo("alice");
                    assertThat(submission.status()).isEqualTo(CreationValues.SUBMISSION_STATUS_SUBMITTED);
                    assertThat(submission.submittedAt()).isEqualTo(NOW);
                })
                .verifyComplete();
    }

    @Test
    void submissionQueueEnrichesWorksWithTitleStatusCoverAndOwner() {
        var activityId = UUID.randomUUID();
        var submission = submission(activityId, CreationValues.SUBMISSION_STATUS_SUBMITTED);
        var work = work(submission.workId(), "alice", "workspace-a");
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(activityId, "bob", "published", "public")));
        when(submissions.listAll(activityId, null, null, null, 21))
                .thenReturn(Mono.just(List.of(submission)));
        when(works.findById(submission.workId())).thenReturn(Mono.just(work));
        when(accounts.getUser("alice")).thenReturn(Mono.empty());

        StepVerifier.create(service.submissions(activityId, null, null, null, null))
                .assertNext(page -> {
                    assertThat(page.items()).hasSize(1);
                    assertThat(page.items().getFirst().workTitle()).isEqualTo(work.title());
                    assertThat(page.items().getFirst().workStatus()).isEqualTo(work.status());
                    assertThat(page.items().getFirst().ownerDisplayName()).isEqualTo("alice");
                })
                .verifyComplete();
    }

    @Test
    void returnsAnExistingSubmissionWithoutInsertingItAgain() {
        var activityId = UUID.randomUUID();
        var workId = UUID.randomUUID();
        var existing = new ActivitySubmission(
                UUID.randomUUID(),
                activityId,
                workId,
                "alice",
                "workspace-a",
                CreationValues.SUBMISSION_STATUS_SUBMITTED,
                null,
                NOW,
                null,
                NOW,
                NOW);
        var activity = activity(activityId, "bob", "published", "public");
        var work = work(workId, "alice", "workspace-a");
        when(activities.findById(activityId)).thenReturn(Mono.just(activity));
        when(works.findById(workId)).thenReturn(Mono.just(work));
        when(works.isOwned(work, ALICE)).thenReturn(true);
        when(submissions.find(activityId, workId)).thenReturn(Mono.just(existing));

        StepVerifier.create(service.submit(ALICE, activityId, new ActivitySubmissionRequest(workId)))
                .assertNext(submission -> assertThat(submission.id()).isEqualTo(existing.id()))
                .verifyComplete();

        verify(submissions, never()).insert(any());
    }

    @Test
    void returnsAnExistingApprovedSubmissionWithoutInsertingItAgain() {
        var activityId = UUID.randomUUID();
        var workId = UUID.randomUUID();
        var existing = new ActivitySubmission(
                UUID.randomUUID(),
                activityId,
                workId,
                "alice",
                "workspace-a",
                CreationValues.SUBMISSION_STATUS_APPROVED,
                "通过",
                NOW.minusSeconds(3600),
                NOW.minusSeconds(1800),
                NOW.minusSeconds(3600),
                NOW.minusSeconds(1800));
        var activity = activity(activityId, "bob", "published", "public");
        var work = work(workId, "alice", "workspace-a");
        when(activities.findById(activityId)).thenReturn(Mono.just(activity));
        when(works.findById(workId)).thenReturn(Mono.just(work));
        when(works.isOwned(work, ALICE)).thenReturn(true);
        when(submissions.find(activityId, workId)).thenReturn(Mono.just(existing));

        StepVerifier.create(service.submit(ALICE, activityId, new ActivitySubmissionRequest(workId)))
                .assertNext(submission -> {
                    assertThat(submission.id()).isEqualTo(existing.id());
                    assertThat(submission.status()).isEqualTo(CreationValues.SUBMISSION_STATUS_APPROVED);
                })
                .verifyComplete();

        verify(submissions, never()).insert(any());
        verify(submissions, never()).resubmit(any(), any(), any(), any());
    }

    @Test
    void resubmitsARejectedSubmissionIntoTheReviewQueue() {
        var activityId = UUID.randomUUID();
        var workId = UUID.randomUUID();
        var existing = new ActivitySubmission(
                UUID.randomUUID(),
                activityId,
                workId,
                "alice",
                "workspace-a",
                CreationValues.SUBMISSION_STATUS_REJECTED,
                "需修改",
                NOW.minusSeconds(3600),
                NOW.minusSeconds(1800),
                NOW.minusSeconds(7200),
                NOW.minusSeconds(1800));
        var resubmitted = new ActivitySubmission(
                existing.id(),
                activityId,
                workId,
                "alice",
                "workspace-a",
                CreationValues.SUBMISSION_STATUS_SUBMITTED,
                null,
                NOW,
                null,
                existing.createdAt(),
                NOW);
        var activity = activity(activityId, "bob", "published", "public");
        var work = work(workId, "alice", "workspace-a");
        when(activities.findById(activityId)).thenReturn(Mono.just(activity));
        when(works.findById(workId)).thenReturn(Mono.just(work));
        when(works.isOwned(work, ALICE)).thenReturn(true);
        when(submissions.find(activityId, workId)).thenReturn(Mono.just(existing));
        when(submissions.resubmit(activityId, existing.id(), NOW, NOW)).thenReturn(Mono.just(resubmitted));

        StepVerifier.create(service.submit(ALICE, activityId, new ActivitySubmissionRequest(workId)))
                .assertNext(submission -> {
                    assertThat(submission.id()).isEqualTo(existing.id());
                    assertThat(submission.status()).isEqualTo(CreationValues.SUBMISSION_STATUS_SUBMITTED);
                    assertThat(submission.reviewNote()).isNull();
                    assertThat(submission.reviewedAt()).isNull();
                    assertThat(submission.submittedAt()).isEqualTo(NOW);
                })
                .verifyComplete();

        verify(submissions, never()).insert(any());
    }

    @Test
    void createsAnOfficialActivityAsAPrivateDraft() {
        var request = new ActivityUpsertRequest(
                "  官方活动  ",
                " 活动说明 ",
                "image-design",
                " 规则 ",
                UUID.randomUUID(),
                UUID.randomUUID(),
                true,
                NOW.plusSeconds(3600),
                NOW.plusSeconds(7200),
                "一等奖：限定周边");
        when(categories.validate("image-design")).thenReturn(Mono.empty());
        when(assets.require(ALICE, request.coverAssetId())).thenReturn(Mono.just(asset(request.coverAssetId())));
        when(templates.view(ALICE, request.templateId())).thenReturn(Mono.just(template(request.templateId())));
        when(activities.insert(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.create(ALICE, request))
                .assertNext(activity -> {
                    assertThat(activity.ownerId()).isEqualTo("alice");
                    assertThat(activity.workspaceId()).isEqualTo("workspace-a");
                    assertThat(activity.title()).isEqualTo("官方活动");
                    assertThat(activity.description()).isEqualTo("活动说明");
                    assertThat(activity.rules()).isEqualTo("规则");
                    assertThat(activity.categoryKey()).isEqualTo("image-design");
                    assertThat(activity.status()).isEqualTo(CreationValues.CONTENT_STATUS_DRAFT);
                    assertThat(activity.visibility()).isEqualTo(CreationValues.VISIBILITY_PRIVATE);
                    assertThat(activity.official()).isTrue();
                    assertThat(activity.prizes()).isEqualTo("一等奖：限定周边");
                    assertThat(activity.createdAt()).isEqualTo(NOW);
                })
                .verifyComplete();
    }

    @Test
    void defaultsPlatformActivityCreationToOfficialWhenTheFlagIsMissing() {
        var request = new ActivityUpsertRequest(
                "平台活动", null, null, null, null, null, null, null, null);
        when(activities.insert(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.create(ALICE, request))
                .assertNext(activity -> assertThat(activity.official()).isTrue())
                .verifyComplete();
    }

    @Test
    void rejectsAnActivityWithAnInvalidDateRange() {
        var request = new ActivityUpsertRequest(
                "活动",
                null,
                null,
                null,
                null,
                null,
                true,
                NOW.plusSeconds(7200),
                NOW.plusSeconds(3600));

        StepVerifier.create(service.create(ALICE, request))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("activity-date-range-invalid");
                        }))
                .verify();
    }

    @Test
    void blocksUpdatingAPublishedActivity() {
        var activityId = UUID.randomUUID();
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(activityId, "bob", "published", "public")));

        StepVerifier.create(service.update(ALICE, activityId, activityRequest()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("activity-not-editable");
                        }))
                .verify();
    }

    @Test
    void blocksUpdatingAnApprovedActivity() {
        var activityId = UUID.randomUUID();
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(activityId, "bob", "approved", "private")));

        StepVerifier.create(service.update(ALICE, activityId, activityRequest()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("activity-not-editable");
                        }))
                .verify();
    }

    @Test
    void rejectsUpdatingAnotherOwnersDraftActivityWithoutPlatformPermission() {
        var activityId = UUID.randomUUID();
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(activityId, "bob", "draft", "private", false)));

        StepVerifier.create(service.update(ALICE, activityId, activityRequest()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("activity-not-found");
                        }))
                .verify();

        verify(activities, never()).updateContent(any(Activity.class), any());
    }

    @Test
    void allowsPlatformAdminUpdatingAnotherOwnersDraftActivity() {
        var activityId = UUID.randomUUID();
        var draft = activity(activityId, "bob", "draft", "private", false);
        when(activities.findById(activityId)).thenReturn(Mono.just(draft));
        when(activities.updateContent(any(Activity.class), eq(NOW)))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.update(ALICE, activityId, activityRequest(), true))
                .assertNext(activity -> assertThat(activity.title()).isEqualTo("更新活动"))
                .verifyComplete();
    }

    @Test
    void allowsPlatformAdminCreatingAnActivityWithAPlatformCoverAsset() {
        var coverAssetId = UUID.randomUUID();
        var request = new ActivityUpsertRequest(
                "平台活动", null, null, null, coverAssetId, null, true, null, null);
        when(assets.requireAny(coverAssetId)).thenReturn(Mono.just(asset(coverAssetId)));
        when(activities.insert(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.create(ALICE, request, true))
                .assertNext(activity -> {
                    assertThat(activity.coverAssetId()).isEqualTo(coverAssetId);
                    assertThat(activity.official()).isTrue();
                })
                .verifyComplete();

        verify(assets, never()).require(any(), any());
    }

    @Test
    void rejectsPlatformCoverAssetOwnedByAnotherUser() {
        var coverAssetId = UUID.randomUUID();
        var request = new ActivityUpsertRequest(
                "平台活动", null, null, null, coverAssetId, null, true, null, null);
        var otherOwnerAsset = new Asset(
                coverAssetId,
                "bob",
                "workspace-b",
                "image",
                "creation",
                "file-1",
                null,
                null,
                "result",
                null,
                null,
                Map.of(),
                "image/png",
                42L,
                null,
                null,
                null,
                List.of(),
                Map.of(),
                CreationValues.ASSET_STATUS_ACTIVE,
                NOW,
                NOW);
        when(assets.requireAny(coverAssetId)).thenReturn(Mono.just(otherOwnerAsset));

        StepVerifier.create(service.create(ALICE, request, true))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("activity-cover-owner-invalid");
                        }))
                .verify();

        verify(activities, never()).insert(any(Activity.class));
    }

    @Test
    void blocksApprovingAnArchivedActivity() {
        var activityId = UUID.randomUUID();
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(activityId, "bob", "archived", "private")));

        StepVerifier.create(service.approve(activityId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("activity-archived");
                        }))
                .verify();
    }

    @Test
    void blocksRejectingAnArchivedActivity() {
        var activityId = UUID.randomUUID();
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(activityId, "bob", "archived", "private")));

        StepVerifier.create(service.reject(activityId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("activity-archived");
                        }))
                .verify();
    }

    @Test
    void rejectsAnActivityCoverAssetThatIsNotOwnedByTheCurrentIdentity() {
        var activityId = UUID.randomUUID();
        var coverAssetId = UUID.randomUUID();
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(activityId, "alice", "draft", "private", false)));
        when(assets.require(ALICE, coverAssetId))
                .thenReturn(Mono.error(new ApiException(
                        HttpStatus.NOT_FOUND, "asset-not-found", "资产不存在。")));

        StepVerifier.create(service.update(
                        ALICE,
                        activityId,
                        new ActivityUpsertRequest(
                                "活动", null, null, null, coverAssetId, null, true, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("asset-not-found");
                        }))
                .verify();

        verify(activities, never()).updateContent(any(Activity.class), any());
    }

    @Test
    void rejectsAnActivityTemplateThatIsNotVisibleToTheCurrentIdentity() {
        var templateId = UUID.randomUUID();
        when(templates.view(ALICE, templateId))
                .thenReturn(Mono.error(new ApiException(
                        HttpStatus.NOT_FOUND, "template-not-found", "模板不存在。")));

        StepVerifier.create(service.create(
                        ALICE,
                        new ActivityUpsertRequest(
                                "活动", null, null, null, null, templateId, true, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("template-not-found");
                        }))
                .verify();

        verify(activities, never()).insert(any(Activity.class));
    }

    @Test
    void rejectsSubmittingAnUnpublishedWork() {
        var activityId = UUID.randomUUID();
        var workId = UUID.randomUUID();
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(activityId, "bob", "published", "public")));
        when(works.findById(workId))
                .thenReturn(Mono.just(work(
                        workId,
                        "alice",
                        "workspace-a",
                        CreationValues.CONTENT_STATUS_ARCHIVED,
                        CreationValues.VISIBILITY_PRIVATE,
                        null)));
        when(works.isOwned(any(), eq(ALICE))).thenReturn(true);

        StepVerifier.create(service.submit(ALICE, activityId, new ActivitySubmissionRequest(workId)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("activity-work-not-published");
                        }))
                .verify();

        verify(submissions, never()).insert(any(ActivitySubmission.class));
    }

    @Test
    void rejectsSubmittingToAnUnpublishedActivity() {
        var activityId = UUID.randomUUID();
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(activityId, "alice", "draft", "private")));

        StepVerifier.create(service.submit(
                        ALICE, activityId, new ActivitySubmissionRequest(UUID.randomUUID())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("activity-not-published");
                        }))
                .verify();

        verify(submissions, never()).insert(any(ActivitySubmission.class));
    }

    @Test
    void rejectsSubmittingBeforeAnActivityStarts() {
        var activityId = UUID.randomUUID();
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(
                        activityId,
                        "bob",
                        "published",
                        "public",
                        true,
                        NOW.plusSeconds(3600),
                        NOW.plusSeconds(7200))));

        StepVerifier.create(service.submit(
                        ALICE, activityId, new ActivitySubmissionRequest(UUID.randomUUID())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("activity-submission-not-started");
                        }))
                .verify();

        verify(submissions, never()).insert(any(ActivitySubmission.class));
    }

    @Test
    void rejectsSubmittingAfterAnActivityEnds() {
        var activityId = UUID.randomUUID();
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(
                        activityId,
                        "bob",
                        "published",
                        "public",
                        true,
                        NOW.minusSeconds(7200),
                        NOW.minusSeconds(3600))));

        StepVerifier.create(service.submit(
                        ALICE, activityId, new ActivitySubmissionRequest(UUID.randomUUID())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("activity-submission-ended");
                        }))
                .verify();

        verify(submissions, never()).insert(any(ActivitySubmission.class));
    }

    @Test
    void rejectsSubmittingExactlyAtTheActivityEnd() {
        var activityId = UUID.randomUUID();
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(
                        activityId,
                        "bob",
                        "published",
                        "public",
                        true,
                        NOW.minusSeconds(3600),
                        NOW)));

        StepVerifier.create(service.submit(
                        ALICE, activityId, new ActivitySubmissionRequest(UUID.randomUUID())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("activity-submission-ended");
                        }))
                .verify();

        verify(submissions, never()).insert(any(ActivitySubmission.class));
    }

    @Test
    void allowsSubmittingJustBeforeTheActivityEnd() {
        var activityId = UUID.randomUUID();
        var workId = UUID.randomUUID();
        var activity = activity(
                activityId,
                "bob",
                "published",
                "public",
                true,
                NOW.minusSeconds(3600),
                NOW.plusMillis(1));
        var work = work(workId, "alice", "workspace-a");
        when(activities.findById(activityId)).thenReturn(Mono.just(activity));
        when(works.findById(workId)).thenReturn(Mono.just(work));
        when(works.isOwned(work, ALICE)).thenReturn(true);
        when(submissions.find(activityId, workId)).thenReturn(Mono.empty());
        when(submissions.insert(any()))
                .thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.submit(ALICE, activityId, new ActivitySubmissionRequest(workId)))
                .assertNext(submission -> {
                    assertThat(submission.status()).isEqualTo(CreationValues.SUBMISSION_STATUS_SUBMITTED);
                    assertThat(submission.submittedAt()).isEqualTo(NOW);
                })
                .verifyComplete();
    }

    @Test
    void archivesAnUnpublishedActivity() {
        var activityId = UUID.randomUUID();
        var draft = activity(activityId, "bob", "draft", "private");
        var archived = activity(activityId, "bob", "archived", "private");
        when(activities.findById(activityId)).thenReturn(Mono.just(draft));
        when(activities.updateStatus(activityId, "draft", "archived", "private", NOW))
                .thenReturn(Mono.just(archived));

        StepVerifier.create(service.archive(activityId))
                .assertNext(result -> assertThat(result.status()).isEqualTo("archived"))
                .verifyComplete();
    }

    @Test
    void rejectsReviewingAnAlreadyReviewedSubmission() {
        var activityId = UUID.randomUUID();
        var submission = submission(activityId, CreationValues.SUBMISSION_STATUS_APPROVED);
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(activityId, "bob", "published", "public")));
        when(submissions.findById(activityId, submission.id())).thenReturn(Mono.just(submission));
        when(works.findById(submission.workId())).thenReturn(Mono.just(work(
                submission.workId(), "alice", "workspace-a")));

        StepVerifier.create(service.reviewSubmission(
                        activityId,
                        submission.id(),
                        CreationValues.SUBMISSION_STATUS_REJECTED,
                        new ActivitySubmissionReviewRequest("重复审核")))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("activity-submission-not-reviewable");
                        }))
                .verify();
    }

    @Test
    void approvesASubmittedSubmissionWithTheRealReviewTime() {
        var activityId = UUID.randomUUID();
        var submission = submission(activityId, CreationValues.SUBMISSION_STATUS_SUBMITTED);
        var approved = new ActivitySubmission(
                submission.id(),
                submission.activityId(),
                submission.workId(),
                submission.ownerId(),
                submission.workspaceId(),
                CreationValues.SUBMISSION_STATUS_APPROVED,
                "通过",
                submission.submittedAt(),
                NOW,
                submission.createdAt(),
                NOW);
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(activityId, "bob", "published", "public")));
        when(submissions.findById(activityId, submission.id())).thenReturn(Mono.just(submission));
        when(works.findById(submission.workId())).thenReturn(Mono.just(work(
                submission.workId(), "alice", "workspace-a")));
        when(submissions.review(
                        activityId,
                        submission.id(),
                        CreationValues.SUBMISSION_STATUS_APPROVED,
                        "通过",
                        NOW,
                        NOW))
                .thenReturn(Mono.just(approved));

        StepVerifier.create(service.reviewSubmission(
                        activityId,
                        submission.id(),
                        CreationValues.SUBMISSION_STATUS_APPROVED,
                        new ActivitySubmissionReviewRequest(" 通过 ")))
                .assertNext(result -> {
                    assertThat(result.status()).isEqualTo(CreationValues.SUBMISSION_STATUS_APPROVED);
                    assertThat(result.reviewNote()).isEqualTo("通过");
                    assertThat(result.reviewedAt()).isEqualTo(NOW);
                })
                .verifyComplete();
    }

    @Test
    void rejectsReviewingASubmissionWhoseWorkIsNoLongerPublic() {
        var activityId = UUID.randomUUID();
        var submission = submission(activityId, CreationValues.SUBMISSION_STATUS_SUBMITTED);
        when(activities.findById(activityId))
                .thenReturn(Mono.just(activity(activityId, "bob", "published", "public")));
        when(submissions.findById(activityId, submission.id())).thenReturn(Mono.just(submission));
        when(works.findById(submission.workId())).thenReturn(Mono.just(work(
                submission.workId(),
                "alice",
                "workspace-a",
                CreationValues.CONTENT_STATUS_PUBLISHED,
                CreationValues.VISIBILITY_PRIVATE,
                NOW)));

        StepVerifier.create(service.reviewSubmission(
                        activityId,
                        submission.id(),
                        CreationValues.SUBMISSION_STATUS_APPROVED,
                        new ActivitySubmissionReviewRequest("通过")))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("activity-submission-work-unavailable");
                        }))
                .verify();

        verify(submissions, never()).review(any(), any(), any(), any(), any(), any());
    }

    private static Activity activity(UUID id, String owner, String status, String visibility) {
        return activity(id, owner, status, visibility, true);
    }

    private static Activity activity(
            UUID id, String owner, String status, String visibility, boolean official) {
        return activity(
                id,
                owner,
                status,
                visibility,
                official,
                NOW.minusSeconds(3600),
                NOW.plusSeconds(3600));
    }

    private static Activity activity(
            UUID id,
            String owner,
            String status,
            String visibility,
            boolean official,
            Instant startsAt,
            Instant endsAt) {
        return new Activity(
                id,
                owner,
                "workspace-a",
                "activity",
                "description",
                null,
                "rules",
                null,
                null,
                status,
                visibility,
                official,
                startsAt,
                endsAt,
                NOW,
                NOW);
    }

    private static Activity activityWithCover(UUID id, UUID coverAssetId) {
        return activityWithCover(id, coverAssetId, "bob", "published", "public", true);
    }

    private static Activity activityWithCover(
            UUID id,
            UUID coverAssetId,
            String owner,
            String status,
            String visibility,
            boolean official) {
        return new Activity(
                id,
                owner,
                "workspace-a",
                "activity",
                "description",
                null,
                "rules",
                coverAssetId,
                null,
                status,
                visibility,
                official,
                NOW.minusSeconds(3600),
                NOW.plusSeconds(3600),
                NOW,
                NOW,
                null);
    }

    private static Work work(UUID id, String owner, String workspace) {
        return work(
                id,
                owner,
                workspace,
                CreationValues.CONTENT_STATUS_PUBLISHED,
                CreationValues.VISIBILITY_PUBLIC,
                NOW);
    }

    private static Work work(
            UUID id,
            String owner,
            String workspace,
            String status,
            String visibility,
            Instant publishedAt) {
        return new Work(
                id,
                owner,
                workspace,
                "title",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                List.of(),
                Map.of(),
                status,
                visibility,
                0,
                0,
                0,
                0,
                0,
                publishedAt,
                NOW,
                NOW);
    }

    private static Asset asset(UUID id) {
        return new Asset(
                id,
                "alice",
                "workspace-a",
                "image",
                "creation",
                "file-1",
                null,
                null,
                "result",
                null,
                null,
                Map.of(),
                "image/png",
                42L,
                null,
                null,
                null,
                List.of(),
                Map.of(),
                CreationValues.ASSET_STATUS_ACTIVE,
                NOW,
                NOW);
    }

    private static Template template(UUID id) {
        return new Template(
                id,
                "alice",
                "workspace-a",
                "template",
                "Template",
                null,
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

    private static ActivitySubmission submission(UUID activityId, String status) {
        return new ActivitySubmission(
                UUID.randomUUID(),
                activityId,
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                status,
                null,
                NOW,
                null,
                NOW,
                NOW);
    }

    private static ActivityUpsertRequest activityRequest() {
        return new ActivityUpsertRequest(
                "更新活动",
                null,
                null,
                null,
                null,
                null,
                true,
                null,
                null);
    }
}
