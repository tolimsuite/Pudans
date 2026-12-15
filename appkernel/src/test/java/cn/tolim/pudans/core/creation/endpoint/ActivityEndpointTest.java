package cn.tolim.pudans.core.creation.endpoint;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.creation.Activity;
import cn.tolim.pudans.contract.creation.ActivitySubmission;
import cn.tolim.pudans.contract.creation.CreationValues;
import cn.tolim.pudans.contract.creation.dto.ActivityFeed;
import cn.tolim.pudans.contract.creation.dto.ActivitySubmissionPage;
import cn.tolim.pudans.contract.creation.dto.ActivitySubmissionRequest;
import cn.tolim.pudans.contract.creation.dto.ActivitySubmissionReviewRequest;
import cn.tolim.pudans.contract.creation.dto.ActivityUpsertRequest;
import cn.tolim.pudans.contract.creation.dto.CreatorFollowResult;
import cn.tolim.pudans.contract.creation.dto.WorkPage;
import cn.tolim.pudans.core.creation.content.Activities;
import cn.tolim.pudans.core.creation.content.Creators;
import cn.tolim.pudans.core.rbac.permission.UiPermissions;
import cn.tolim.pudans.infra.utils.ReactiveRequestIdentity;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

@ExtendWith(MockitoExtension.class)
class ActivityEndpointTest {

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");

    private static final RequestIdentity ALICE = new RequestIdentity("alice", "workspace-a");

    @Mock
    Activities activities;

    @Mock
    Creators creators;

    @Mock
    ReactiveRequestIdentity identity;

    @Mock
    CreationAudit audits;

    @Mock
    UiPermissions uiPermissions;

    private WebTestClient client;

    @BeforeEach
    void setUp() {
        var endpoint = new ActivityEndpoint(activities, creators, identity, audits, uiPermissions);
        client = WebTestClient.bindToRouterFunction(endpoint.endpoint()).build();
        lenient().when(audits.record(any(), any(), any(), any(), anyMap())).thenReturn(Mono.empty());
        lenient().when(uiPermissions.uiPermissionsOf(any())).thenReturn(Mono.just(List.of(UiPermissions.ALL_UI_PERMISSIONS)));
    }

    @Test
    void listsEveryActivityForAdministrativeInspection() {
        when(activities.allFeed(null, null, null, null, null))
                .thenReturn(Mono.just(new ActivityFeed(List.of(), null, 20, "暂无活动。", NOW)));

        client.get()
                .uri("/activities/-/all")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items")
                .isArray()
                .jsonPath("$.emptyState")
                .isEqualTo("暂无活动。");
    }

    @Test
    void filtersAdministrativeActivitiesByStatus() {
        when(activities.allFeed(null, null, "draft", null, null))
                .thenReturn(Mono.just(new ActivityFeed(List.of(), null, 20, "暂无活动。", NOW)));

        client.get()
                .uri("/activities/-/all?status=draft")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items")
                .isArray()
                .jsonPath("$.emptyState")
                .isEqualTo("暂无活动。");
    }

    @Test
    void approvesAnActivityForAdministrativeReview() {
        var activity = new Activity(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                "活动",
                "描述",
                null,
                null,
                null,
                null,
                CreationValues.CONTENT_STATUS_DRAFT,
                CreationValues.VISIBILITY_PRIVATE,
                false,
                null,
                null,
                NOW,
                NOW);
        when(activities.approve(activity.id())).thenReturn(Mono.just(activity));

        client.post()
                .uri("/activities/{id}/approve", activity.id())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.id")
                .isEqualTo(activity.id().toString());

        verify(audits).record(
                any(), eq("APPROVE_ACTIVITY"), eq("Activity"), eq(activity.id().toString()), anyMap());
    }

    @Test
    void returnsAnEmptyActivityFeedWithoutPublishedActivities() {
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(activities.feed(ALICE, null, null, null, null))
                .thenReturn(Mono.just(new ActivityFeed(List.of(), null, 20, "暂无公开活动。", NOW)));

        client.get()
                .uri("/activities/-/feed")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items")
                .isArray()
                .jsonPath("$.emptyState")
                .isEqualTo("暂无公开活动。");
    }

    @Test
    void listsPublicWorksForAVisibleActivity() {
        var activityId = UUID.randomUUID();
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(activities.works(ALICE, activityId, null, null))
                .thenReturn(Mono.just(
                        new WorkPage(List.of(), null, 20, "暂无公开作品。", NOW)));

        client.get()
                .uri("/activities/{id}/works", activityId)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items")
                .isArray()
                .jsonPath("$.emptyState")
                .isEqualTo("暂无公开作品。");
    }

    @Test
    void submitsAnOwnedWorkAndRecordsAnAudit() {
        var activityId = UUID.randomUUID();
        var workId = UUID.randomUUID();
        var submission = new ActivitySubmission(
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
        var request = new ActivitySubmissionRequest(workId);
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(activities.submit(ALICE, activityId, request)).thenReturn(Mono.just(submission));
        when(audits.record(
                        any(),
                        eq("SUBMIT_ACTIVITY"),
                        eq("ActivitySubmission"),
                        eq(submission.id().toString()),
                        anyMap()))
                .thenReturn(Mono.empty());

        client.post()
                .uri("/activities/{id}/submissions", activityId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.workId")
                .isEqualTo(workId.toString())
                .jsonPath("$.status")
                .isEqualTo("submitted");

        verify(audits).record(
                any(),
                eq("SUBMIT_ACTIVITY"),
                eq("ActivitySubmission"),
                eq(submission.id().toString()),
                anyMap());
    }

    @Test
    void listsOnlyTheCurrentOwnersActivitySubmissions() {
        var activityId = UUID.randomUUID();
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(activities.mine(ALICE, activityId)).thenReturn(Mono.just(
                new ActivitySubmissionPage(List.of(), "暂无提交记录。")));

        client.get()
                .uri("/activities/{id}/submissions/-/mine", activityId)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items")
                .isArray()
                .jsonPath("$.emptyState")
                .isEqualTo("暂无提交记录。");
    }

    @Test
    void createsAnActivityAndRecordsAnAudit() {
        var activityId = UUID.randomUUID();
        var request = new ActivityUpsertRequest(
                "官方活动",
                null,
                "image-design",
                null,
                null,
                null,
                true,
                NOW.plusSeconds(3600),
                NOW.plusSeconds(7200),
                "一等奖");
        var activity = new Activity(
                activityId,
                "alice",
                "workspace-a",
                "官方活动",
                null,
                "image-design",
                null,
                null,
                null,
                CreationValues.CONTENT_STATUS_DRAFT,
                CreationValues.VISIBILITY_PRIVATE,
                true,
                request.startsAt(),
                request.endsAt(),
                NOW,
                NOW,
                "一等奖",
                null);
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(activities.create(ALICE, request, true)).thenReturn(Mono.just(activity));

        client.post()
                .uri("/activities/-/create")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .exchange()
                .expectStatus()
                .isCreated()
                .expectBody()
                .jsonPath("$.id")
                .isEqualTo(activityId.toString())
                .jsonPath("$.prizes")
                .isEqualTo("一等奖");

        verify(audits).record(
                any(), eq("CREATE_ACTIVITY"), eq("Activity"), eq(activityId.toString()), anyMap());
    }

    @Test
    void updatesAnActivityWithTheResolvedIdentity() {
        var activityId = UUID.randomUUID();
        var request = new ActivityUpsertRequest(
                "更新活动", null, null, null, null, null, true, null, null);
        var activity = new Activity(
                activityId,
                "alice",
                "workspace-a",
                "更新活动",
                null,
                null,
                null,
                null,
                null,
                CreationValues.CONTENT_STATUS_DRAFT,
                CreationValues.VISIBILITY_PRIVATE,
                true,
                null,
                null,
                NOW,
                NOW);
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(activities.update(ALICE, activityId, request, true)).thenReturn(Mono.just(activity));

        client.put()
                .uri("/activities/{id}", activityId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.title")
                .isEqualTo("更新活动");

        verify(audits).record(
                any(), eq("UPDATE_ACTIVITY"), eq("Activity"), eq(activityId.toString()), anyMap());
    }

    @Test
    void listsTheActivitySubmissionQueueForAdministrators() {
        var activityId = UUID.randomUUID();
        var submission = new ActivitySubmission(
                UUID.randomUUID(),
                activityId,
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                CreationValues.SUBMISSION_STATUS_SUBMITTED,
                null,
                NOW,
                null,
                NOW,
                NOW);
        when(activities.submissions(activityId, null, "submitted", null, null))
                .thenReturn(Mono.just(new ActivitySubmissionPage(
                        List.of(submission), "next", 20, null)));
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));

        client.get()
                .uri("/activities/{id}/submission-queue?status=submitted", activityId)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items[0].id")
                .isEqualTo(submission.id().toString())
                .jsonPath("$.nextCursor")
                .isEqualTo("next");
    }

    @Test
    void rejectsSubmissionQueueWithoutReviewPermission() {
        var activityId = UUID.randomUUID();
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(uiPermissions.uiPermissionsOf(ALICE.ownerId())).thenReturn(Mono.just(List.of()));

        client.get()
                .uri("/activities/{id}/submission-queue", activityId)
                .exchange()
                .expectStatus()
                .isForbidden();

        verify(activities, never()).submissions(any(), any(), any(), any(), any());
    }

    @Test
    void rejectsSubmissionReviewWithoutReviewPermission() {
        var activityId = UUID.randomUUID();
        var submissionId = UUID.randomUUID();
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(uiPermissions.uiPermissionsOf(ALICE.ownerId())).thenReturn(Mono.just(List.of()));

        client.post()
                .uri("/activities/{id}/submission-queue/{submissionId}/approve", activityId, submissionId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new ActivitySubmissionReviewRequest(null))
                .exchange()
                .expectStatus()
                .isForbidden();

        verify(activities, never()).reviewSubmission(any(), any(), any(), any());
    }

    @Test
    void reviewsASubmissionAndRecordsAnAudit() {
        var activityId = UUID.randomUUID();
        var submission = new ActivitySubmission(
                UUID.randomUUID(),
                activityId,
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                CreationValues.SUBMISSION_STATUS_SUBMITTED,
                null,
                NOW,
                null,
                NOW,
                NOW);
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
        var request = new ActivitySubmissionReviewRequest("通过");
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(activities.reviewSubmission(
                        activityId,
                        submission.id(),
                        CreationValues.SUBMISSION_STATUS_APPROVED,
                        request))
                .thenReturn(Mono.just(approved));

        client.post()
                .uri("/activities/{id}/submission-queue/{submissionId}/approve", activityId, submission.id())
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.status")
                .isEqualTo("approved");

        verify(audits).record(
                any(),
                eq("APPROVE_ACTIVITY_SUBMISSION"),
                eq("ActivitySubmission"),
                eq(submission.id().toString()),
                anyMap());
    }

    @Test
    void followsACreatorAndRecordsAnAudit() {
        var creatorId = "bob";
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(creators.follow(ALICE, creatorId))
                .thenReturn(Mono.just(new CreatorFollowResult(true, 12)));
        when(audits.record(
                        any(),
                        eq("FOLLOW_CREATOR"),
                        eq("CreatorFollow"),
                        eq(creatorId),
                        anyMap()))
                .thenReturn(Mono.empty());

        client.post()
                .uri("/creators/{id}/-/follow", creatorId)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.following")
                .isEqualTo(true)
                .jsonPath("$.followerCount")
                .isEqualTo(12);
    }

    @Test
    void activityFeedExposesSignedCoverUrl() {
        var activity = activityWithCover("https://cdn.example/cover?token=feed");
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(activities.feed(ALICE, null, null, null, null))
                .thenReturn(Mono.just(new ActivityFeed(List.of(activity), null, 20, null, NOW)));

        client.get()
                .uri("/activities/-/feed")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.items[0].coverUrl")
                .isEqualTo("https://cdn.example/cover?token=feed");
    }

    @Test
    void activityViewExposesSignedCoverUrl() {
        var activity = activityWithCover("https://cdn.example/cover?token=view");
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(activities.view(ALICE, activity.id())).thenReturn(Mono.just(activity));

        client.get()
                .uri("/activities/{id}/view", activity.id())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.coverUrl")
                .isEqualTo("https://cdn.example/cover?token=view");
    }

    private static Activity activityWithCover(String coverUrl) {
        return new Activity(
                UUID.randomUUID(),
                "bob",
                "workspace-b",
                "活动",
                "描述",
                null,
                null,
                null,
                null,
                CreationValues.CONTENT_STATUS_PUBLISHED,
                CreationValues.VISIBILITY_PUBLIC,
                true,
                NOW.minusSeconds(3600),
                NOW.plusSeconds(3600),
                NOW,
                NOW,
                coverUrl);
    }

}
