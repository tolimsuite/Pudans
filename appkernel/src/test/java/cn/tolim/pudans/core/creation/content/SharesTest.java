package cn.tolim.pudans.core.creation.content;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.creation.Asset;
import cn.tolim.pudans.contract.creation.CreationValues;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.contract.creation.Share;
import cn.tolim.pudans.contract.creation.Work;
import cn.tolim.pudans.contract.creation.dto.ShareCreateRequest;
import cn.tolim.pudans.contract.creation.dto.ShareCreation;
import cn.tolim.pudans.contract.agent.dto.AgentSessionShareMessage;
import cn.tolim.pudans.contract.storage.StorageFile;
import cn.tolim.pudans.contract.storage.StorageFileState;
import cn.tolim.pudans.contract.user.User;
import cn.tolim.pudans.core.creation.provider.GenerationModelCatalog;
import cn.tolim.pudans.core.creation.provider.GenerationModelProfile;
import cn.tolim.pudans.core.storage.StorageTransfer;
import cn.tolim.pudans.core.storage.driver.StorageObject;
import cn.tolim.pudans.core.storage.driver.StorageReadOptions;
import cn.tolim.pudans.core.storage.driver.StorageReadResult;
import cn.tolim.pudans.core.user.Accounts;
import cn.tolim.pudans.extension.contract.Metadata;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.creation.AssetRepository;
import cn.tolim.pudans.infra.r2dbc.creation.GenerationTaskStore;
import cn.tolim.pudans.infra.r2dbc.creation.ShareRepository;
import cn.tolim.pudans.infra.r2dbc.creation.WorkRepository;
import cn.tolim.pudans.infra.r2dbc.agent.AgentMessageEntity;
import cn.tolim.pudans.infra.r2dbc.agent.AgentMessageRepository;
import cn.tolim.pudans.infra.r2dbc.agent.AgentSessionEntity;
import cn.tolim.pudans.infra.r2dbc.agent.AgentSessionRepository;
import cn.tolim.pudans.infra.utils.Digests;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class SharesTest {

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");

    private static final RequestIdentity ALICE = new RequestIdentity("alice", "workspace-a");

    private static final String TOKEN = "share-token-value";

    @Mock
    ShareRepository shares;

    @Mock
    WorkRepository works;

    @Mock
    AssetRepository assets;

    @Mock
    GenerationTaskStore tasks;

    @Mock
    AgentSessionRepository agentSessions;

    @Mock
    AgentMessageRepository agentMessages;

    @Mock
    StorageTransfer storageTransfer;

    @Mock
    GenerationModelCatalog models;

    @Mock
    Accounts accounts;

    @Mock
    PublicShareLimits limits;

    private Shares service;

    @BeforeEach
    void setUp() {
        service = new Shares(
                shares,
                works,
                assets,
                tasks,
                agentSessions,
                agentMessages,
                storageTransfer,
                models,
                accounts,
                limits);
        service.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
        lenient().when(limits.check(anyString(), anyString())).thenReturn(Mono.empty());
        lenient().when(accounts.getUser(anyString())).thenReturn(Mono.empty());
    }

    @Test
    void createsAWorkShareForAnOwnedPrivateWork() {
        var workId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var file = file("file-1");
        when(works.findById(workId)).thenReturn(Mono.just(work(workId, "alice", "workspace-a", "draft", assetId)));
        when(assets.findById(assetId)).thenReturn(Mono.just(asset(assetId, "alice", "workspace-a", file.getMetadata().getName())));
        when(storageTransfer.getFile("file-1")).thenReturn(Mono.just(file));
        when(shares.insert(any(Share.class))).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.create(ALICE, new ShareCreateRequest("work", workId, null)))
                .assertNext(created -> {
                    assertThat(created.id()).isNotNull();
                    assertThat(created.url()).isEqualTo("/s/" + created.token());
                    assertThat(created.expiresAt()).isEqualTo(NOW.plusSeconds(168 * 3600));
                })
                .verifyComplete();

        verify(shares).insert(org.mockito.ArgumentMatchers.argThat(share ->
                share.tokenHash().length() == 64
                        && share.resourceType().equals("work")
                        && share.resourceId().equals(workId)));
    }

    @Test
    void storesOnlyTheHashOfTheGeneratedToken() {
        var workId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var file = file("file-1");
        when(works.findById(workId)).thenReturn(Mono.just(work(workId, "alice", "workspace-a", "draft", assetId)));
        when(assets.findById(assetId)).thenReturn(Mono.just(asset(assetId, "alice", "workspace-a", "file-1")));
        when(storageTransfer.getFile("file-1")).thenReturn(Mono.just(file));
        when(shares.insert(any(Share.class))).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        var created = service.create(ALICE, new ShareCreateRequest("work", workId, 24)).block();

        assertThat(created).isNotNull();
        assertThat(created.token()).isNotBlank();
        assertThat(created.token()).doesNotContain("=");
        org.assertj.core.api.Assertions.assertThat(created.token()).doesNotContain("+").doesNotContain("/");
        verify(shares).insert(org.mockito.ArgumentMatchers.argThat(share ->
                share.tokenHash().equals(Digests.sha256Hex(created.token()))));
    }

    @Test
    void createsIndependentLinksForTheSameResource() {
        var workId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        var file = file("file-1");
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "alice", "workspace-a", "draft", assetId)));
        when(assets.findById(assetId)).thenReturn(Mono.just(asset(
                assetId, "alice", "workspace-a", file.getMetadata().getName())));
        when(storageTransfer.getFile("file-1")).thenReturn(Mono.just(file));
        when(shares.insert(any(Share.class))).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        var first = service.create(ALICE, new ShareCreateRequest("work", workId, 24)).block();
        var second = service.create(ALICE, new ShareCreateRequest("work", workId, 24)).block();

        assertThat(first).isNotNull();
        assertThat(second).isNotNull();
        assertThat(first.token()).isNotEqualTo(second.token());
        verify(shares, times(2)).insert(any(Share.class));
    }

    @Test
    void rejectsAnotherUsersWork() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(workId, "bob", "workspace-b", "draft", UUID.randomUUID())));

        StepVerifier.create(service.create(ALICE, new ShareCreateRequest("work", workId, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("share-resource-not-found");
                        }))
                .verify();
    }

    @Test
    void rejectsArchivedWork() {
        var workId = UUID.randomUUID();
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "alice", "workspace-a", CreationValues.CONTENT_STATUS_ARCHIVED, UUID.randomUUID())));

        StepVerifier.create(service.create(ALICE, new ShareCreateRequest("work", workId, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> assertThat(api.getStatusCode().value()).isEqualTo(404)))
                .verify();
    }

    @Test
    void rejectsGenerationThatHasNotSucceeded() {
        var taskId = UUID.randomUUID();
        when(tasks.findById(taskId)).thenReturn(Mono.just(task(taskId, GenerationTask.Status.FAILED, List.of())));

        StepVerifier.create(service.create(ALICE, new ShareCreateRequest("generation", taskId, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("share-generation-not-succeeded");
                        }))
                .verify();
    }

    @Test
    void rejectsGenerationWithoutAnActiveResultAsset() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        when(tasks.findById(taskId)).thenReturn(Mono.just(task(
                taskId, GenerationTask.Status.SUCCEEDED, List.of(assetId.toString()))));
        when(assets.findById(assetId)).thenReturn(Mono.empty());

        StepVerifier.create(service.create(ALICE, new ShareCreateRequest("generation", taskId, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> assertThat(api.getStatusCode().value()).isEqualTo(404)))
                .verify();
    }

    @Test
    void rejectsGenerationWhoseResultAssetWasDeleted() {
        var taskId = UUID.randomUUID();
        var assetId = UUID.randomUUID();
        when(tasks.findById(taskId)).thenReturn(Mono.just(task(
                taskId, GenerationTask.Status.SUCCEEDED, List.of(assetId.toString()))));
        when(assets.findById(assetId)).thenReturn(Mono.just(asset(
                assetId, "alice", "workspace-a", "file-1", CreationValues.ASSET_STATUS_DELETED)));

        StepVerifier.create(service.create(ALICE, new ShareCreateRequest("generation", taskId, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("share-resource-not-found");
                        }))
                .verify();
    }

    @Test
    void publicViewRejectsADeletedWork() {
        var share = share("work", UUID.randomUUID(), "alice", "workspace-a", NOW.plusSeconds(3600), null);
        when(shares.findByTokenHash(Digests.sha256Hex(share.tokenHash()))).thenReturn(Mono.just(share));
        when(works.findById(share.resourceId())).thenReturn(Mono.empty());

        StepVerifier.create(service.publicView(share.tokenHash(), "127.0.0.1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("share-resource-not-found");
                        }))
                .verify();
    }

    @Test
    void publicViewRejectsAnArchivedWork() {
        var share = share("work", UUID.randomUUID(), "alice", "workspace-a", NOW.plusSeconds(3600), null);
        when(shares.findByTokenHash(Digests.sha256Hex(share.tokenHash()))).thenReturn(Mono.just(share));
        when(works.findById(share.resourceId())).thenReturn(Mono.just(work(
                share.resourceId(), "alice", "workspace-a", CreationValues.CONTENT_STATUS_ARCHIVED, UUID.randomUUID())));

        StepVerifier.create(service.publicView(share.tokenHash(), "127.0.0.1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("share-resource-not-found");
                        }))
                .verify();
    }

    @Test
    void publicViewRejectsAGenerationWhoseResultAssetWasDeleted() {
        var share = share("generation", UUID.randomUUID(), "alice", "workspace-a", NOW.plusSeconds(3600), null);
        var taskId = share.resourceId();
        var assetId = UUID.randomUUID();
        when(shares.findByTokenHash(Digests.sha256Hex(share.tokenHash()))).thenReturn(Mono.just(share));
        when(tasks.findById(taskId)).thenReturn(Mono.just(task(
                taskId, GenerationTask.Status.SUCCEEDED, List.of(assetId.toString()))));
        when(assets.findById(assetId)).thenReturn(Mono.just(asset(
                assetId, "alice", "workspace-a", "file-1", CreationValues.ASSET_STATUS_DELETED)));

        StepVerifier.create(service.publicView(share.tokenHash(), "127.0.0.1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("share-resource-not-found");
                        }))
                .verify();
    }

    @Test
    void rejectsAnOutOfRangeTtl() {
        StepVerifier.create(service.create(ALICE, new ShareCreateRequest("work", UUID.randomUUID(), 0)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("share-ttl-invalid");
                        }))
                .verify();
        verify(shares, never()).insert(any());
    }

    @Test
    void publicViewOmitsInternalIdentifiersAndShowsMetadata() {
        var share = share("work", UUID.randomUUID(), "alice", "workspace-a", NOW.plusSeconds(3600), null);
        var assetId = UUID.randomUUID();
        var workId = share.resourceId();
        var work = work(workId, "alice", "workspace-a", "draft", assetId);
        var file = file("file-1");
        var user = user("Writer");
        var modelId = UUID.randomUUID();
        when(shares.findByTokenHash(Digests.sha256Hex(share.tokenHash()))).thenReturn(Mono.just(share));
        when(works.findById(workId)).thenReturn(Mono.just(work));
        when(assets.findById(assetId)).thenReturn(Mono.just(asset(assetId, "alice", "workspace-a", file.getMetadata().getName())));
        when(storageTransfer.getFile("file-1")).thenReturn(Mono.just(file));
        when(accounts.getUser("alice")).thenReturn(Mono.just(user));
        when(models.resolve(modelId)).thenReturn(Mono.just(profile(modelId)));
        when(works.findById(workId)).thenReturn(Mono.just(new Work(
                work.id(), work.ownerId(), work.workspaceId(), "A shared work", "description", null,
                null, assetId, null, null, null, List.of(), Map.of("modelId", modelId.toString()),
                work.status(), work.visibility(), 0, 0, 0, 0, 0, null, NOW, NOW)));

        StepVerifier.create(service.publicView(share.tokenHash(), "127.0.0.1"))
                .assertNext(view -> {
                    assertThat(view.title()).isEqualTo("A shared work");
                    assertThat(view.authorName()).isEqualTo("Writer");
                    assertThat(view.modelName()).isEqualTo("Model display");
                    assertThat(view.media().url()).contains("/publicshares/").endsWith("/media");
                    assertThat(view.toString()).doesNotContain(work.ownerId(), work.workspaceId(), assetId.toString(), "file-1");
                })
                .verifyComplete();
    }

    @Test
    void expiredShareReturnsGone() {
        var share = share("work", UUID.randomUUID(), "alice", "workspace-a", NOW.minusSeconds(1), null);
        when(shares.findByTokenHash(Digests.sha256Hex(share.tokenHash()))).thenReturn(Mono.just(share));

        StepVerifier.create(service.publicView(share.tokenHash(), "127.0.0.1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(410);
                            assertThat(api.getCode()).isEqualTo("share-expired");
                            assertThat(api.getReason()).contains("分享链接已过期");
                        }))
                .verify();
    }

    @Test
    void unpublishedWorkRemainsAvailableThroughThePrivateShare() {
        var share = share("work", UUID.randomUUID(), "alice", "workspace-a", NOW.plusSeconds(3600), null);
        var workId = share.resourceId();
        var assetId = UUID.randomUUID();
        var file = file("file-1");
        when(shares.findByTokenHash(Digests.sha256Hex(share.tokenHash()))).thenReturn(Mono.just(share));
        when(works.findById(workId)).thenReturn(Mono.just(work(
                workId, "alice", "workspace-a", CreationValues.CONTENT_STATUS_APPROVED, assetId)));
        when(assets.findById(assetId)).thenReturn(Mono.just(asset(assetId, "alice", "workspace-a", "file-1")));
        when(storageTransfer.getFile("file-1")).thenReturn(Mono.just(file));

        StepVerifier.create(service.publicView(share.tokenHash(), "127.0.0.1"))
                .assertNext(view -> assertThat(view.title()).isEqualTo("Title"))
                .verifyComplete();
    }

    @Test
    void revokedShareReturnsNotFound() {
        var share = share("work", UUID.randomUUID(), "alice", "workspace-a", NOW.plusSeconds(3600), NOW);
        when(shares.findByTokenHash(Digests.sha256Hex(share.tokenHash()))).thenReturn(Mono.just(share));

        StepVerifier.create(service.publicView(share.tokenHash(), "127.0.0.1"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> assertThat(api.getStatusCode().value()).isEqualTo(404)))
                .verify();
    }

    @Test
    void revokesOwnShareIdempotently() {
        var share = share("work", UUID.randomUUID(), "alice", "workspace-a", NOW.plusSeconds(3600), null);
        var revoked = new Share(
                share.id(), share.tokenHash(), share.resourceType(), share.resourceId(),
                share.ownerId(), share.workspaceId(), share.createdAt(), share.expiresAt(),
                NOW, null, 0);
        when(shares.findById(share.id())).thenReturn(Mono.just(share), Mono.just(revoked));
        when(shares.revoke(share.id(), "alice", "workspace-a", NOW)).thenReturn(Mono.just(share));

        StepVerifier.create(service.revoke(ALICE, share.id())).verifyComplete();
        StepVerifier.create(service.revoke(ALICE, share.id())).verifyComplete();

        verify(shares).revoke(share.id(), "alice", "workspace-a", NOW);
    }

    @Test
    void rejectsRevokingAnotherUsersShare() {
        var share = share("work", UUID.randomUUID(), "bob", "workspace-b", NOW.plusSeconds(3600), null);
        when(shares.findById(share.id())).thenReturn(Mono.just(share));

        StepVerifier.create(service.revoke(ALICE, share.id()))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> assertThat(api.getStatusCode().value()).isEqualTo(404)))
                .verify();
    }

    @Test
    void publicMediaUsesStorageStreaming() {
        var share = share("work", UUID.randomUUID(), "alice", "workspace-a", NOW.plusSeconds(3600), null);
        var workId = share.resourceId();
        var assetId = UUID.randomUUID();
        var file = file("file-1");
        var result = new StorageReadResult(
                new StorageObject("key", 4, NOW, "etag"),
                0,
                3,
                4,
                Flux.empty());
        when(shares.findByTokenHash(Digests.sha256Hex(share.tokenHash()))).thenReturn(Mono.just(share));
        when(works.findById(workId)).thenReturn(Mono.just(work(workId, "alice", "workspace-a", "draft", assetId)));
        when(assets.findById(assetId)).thenReturn(Mono.just(asset(assetId, "alice", "workspace-a", "file-1")));
        when(storageTransfer.getFile("file-1")).thenReturn(Mono.just(file));
        when(storageTransfer.open(eq("file-1"), eq(StorageReadOptions.full()))).thenReturn(Mono.just(result));

        StepVerifier.create(service.publicMedia(share.tokenHash(), "127.0.0.1"))
                .assertNext(media -> {
                    assertThat(media.shareId()).isEqualTo(share.id());
                    assertThat(media.result()).isSameAs(result);
                })
                .verifyComplete();
    }

    @Test
    void recordsAccessOnlyExplicitly() {
        var shareId = UUID.randomUUID();
        when(shares.recordAccess(shareId, NOW)).thenReturn(Mono.just(share(
                "work", UUID.randomUUID(), "alice", "workspace-a", NOW.plusSeconds(3600), null)));

        StepVerifier.create(service.recordAccess(shareId)).verifyComplete();
        verify(shares).recordAccess(shareId, NOW);
    }

    @Test
    void createsAnAgentSessionShareForAnOwnedSession() {
        var session = agentSession();
        when(agentSessions.findByIdAndOwnerIdAndWorkspaceId(
                        session.getId(), "alice", "workspace-a"))
                .thenReturn(Mono.just(session));
        when(shares.insert(any(Share.class))).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.create(
                        ALICE, new ShareCreateRequest("agent-session", session.getId(), 24)))
                .assertNext(created -> {
                    assertThat(created.id()).isNotNull();
                    assertThat(created.url()).isEqualTo("/s/" + created.token());
                    assertThat(created.expiresAt()).isEqualTo(NOW.plusSeconds(24 * 3600));
                })
                .verifyComplete();

        verify(shares).insert(org.mockito.ArgumentMatchers.argThat(share ->
                share.resourceType().equals("agent-session")
                        && share.resourceId().equals(session.getId())
                        && share.ownerId().equals("alice")
                        && share.workspaceId().equals("workspace-a")
                        && share.tokenHash().length() == 64));
    }

    @Test
    void rejectsAnotherUsersAgentSession() {
        var sessionId = UUID.randomUUID();
        when(agentSessions.findByIdAndOwnerIdAndWorkspaceId(
                        sessionId, "alice", "workspace-a"))
                .thenReturn(Mono.empty());

        StepVerifier.create(service.create(
                        ALICE, new ShareCreateRequest("agent-session", sessionId, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("share-resource-not-found");
                        }))
                .verify();
    }

    @Test
    void publicAgentSessionShareReturnsOnlyVisibleTranscript() {
        var session = agentSession();
        var share = share(
                "agent-session",
                session.getId(),
                "alice",
                "workspace-a",
                NOW.plusSeconds(3600),
                null);
        var at = OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC);
        var summary = AgentMessageEntity.systemSummary(
                session.getId(),
                UUID.randomUUID(),
                Map.of("type", "summary", "text", "system-secret"),
                Map.of(),
                at);
        var assistant = AgentMessageEntity.assistantMessage(
                session.getId(),
                UUID.randomUUID(),
                Map.of(
                        "blocks",
                        List.of(
                                Map.of("type", "text", "text", "回答"),
                                Map.of(
                                        "type",
                                        "toolcall",
                                        "toolCallId",
                                        "tool-1",
                                        "toolName",
                                        "secret_tool",
                                        "args",
                                        "tool-secret"))),
                List.of(),
                Map.of(),
                at.plusSeconds(2));
        var user = AgentMessageEntity.userMessage(
                session.getId(),
                UUID.randomUUID(),
                Map.of(
                        "type",
                        "text",
                        "text",
                        "你好",
                        "attachments",
                        List.of(Map.of("name", "a.txt", "text", "attachment-secret"))),
                List.of(),
                at.plusSeconds(1));
        when(shares.findByTokenHash(Digests.sha256Hex(share.tokenHash())))
                .thenReturn(Mono.just(share));
        when(agentSessions.findByIdAndOwnerIdAndWorkspaceId(
                        session.getId(), "alice", "workspace-a"))
                .thenReturn(Mono.just(session));
        when(agentMessages.findBySessionIdOrderByCreatedAtDesc(
                        eq(session.getId()), any(PageRequest.class)))
                .thenReturn(Flux.just(summary, assistant, user));
        when(shares.recordAccess(share.id(), NOW)).thenReturn(Mono.just(share));

        StepVerifier.create(service.publicView(share.tokenHash(), "127.0.0.1"))
                .assertNext(view -> {
                    assertThat(view.resourceType()).isEqualTo("agent-session");
                    assertThat(view.kind()).isEqualTo("session");
                    assertThat(view.title()).isEqualTo("Planning");
                    assertThat(view.media()).isNull();
                    assertThat(view.messages())
                            .extracting(AgentSessionShareMessage::text)
                            .containsExactly("你好", "回答");
                    assertThat(view.toString())
                            .doesNotContain(
                                    "system-secret",
                                    "tool-secret",
                                    "attachment-secret",
                                    "secret_tool",
                                    "alice",
                                    "workspace-a");
                })
                .verifyComplete();

        verify(shares).recordAccess(share.id(), NOW);
    }

    private static AgentSessionEntity agentSession() {
        return AgentSessionEntity.create(
                "alice",
                "workspace-a",
                "Planning",
                null,
                null,
                null,
                OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC));
    }

    private Share share(String type, UUID resourceId, String owner, String workspace, Instant expiresAt, Instant revokedAt) {
        return new Share(
                UUID.randomUUID(),
                Digests.sha256Hex(TOKEN + resourceId),
                type,
                resourceId,
                owner,
                workspace,
                NOW,
                expiresAt,
                revokedAt,
                null,
                0);
    }

    private Work work(UUID id, String owner, String workspace, String status, UUID assetId) {
        return new Work(
                id, owner, workspace, "Title", "Description", null, null, assetId, null, null, null,
                List.of(), Map.of(), status, CreationValues.VISIBILITY_PRIVATE, 0, 0, 0, 0, 0,
                null, NOW, NOW);
    }

    private Asset asset(UUID id, String owner, String workspace, String storageFileId) {
        return asset(id, owner, workspace, storageFileId, CreationValues.ASSET_STATUS_ACTIVE);
    }

    private Asset asset(UUID id, String owner, String workspace, String storageFileId, String status) {
        return new Asset(
                id, owner, workspace, "image", "creation", storageFileId, null, null,
                "image-1.png", null, "prompt", Map.of("ratio", "16:9", "resolution", "1K"), "image/png",
                4L, 640, 480, null, List.of(), Map.of(), status, NOW, NOW);
    }

    private GenerationTask task(UUID id, GenerationTask.Status status, List<String> resultAssetIds) {
        return new GenerationTask(
                id, "alice", "workspace-a", null, null, null, null,
                GenerationTask.MediaType.IMAGE, GenerationTask.Operation.TEXT, UUID.randomUUID(), "prompt",
                Map.of(), List.of(), status, false, null, resultAssetIds, null, null, null,
                "idempotency-" + id, NOW, null, null);
    }

    private StorageFile file(String id) {
        var file = new StorageFile();
        var metadata = new Metadata();
        metadata.setName(id);
        file.setMetadata(metadata);
        file.getSpec().setPolicy("local");
        file.getSpec().setStorageKey("uploads/" + id);
        file.getSpec().setOriginalName("image-1.png");
        file.getSpec().setContentType("image/png");
        file.getSpec().setSize(4);
        file.getSpec().setState(StorageFileState.ACTIVE);
        file.getSpec().setOwner("alice");
        return file;
    }

    private static User user(String displayName) {
        var user = new User();
        user.getSpec().setDisplayName(displayName);
        return user;
    }

    private static GenerationModelProfile profile(UUID modelId) {
        return new GenerationModelProfile(
                modelId, "provider", "provider-model", UUID.randomUUID(),
                Set.of(GenerationTask.MediaType.IMAGE), Set.of(GenerationTask.Operation.TEXT),
                Map.of(), "Model display", "stable", true, "test", NOW);
    }
}
