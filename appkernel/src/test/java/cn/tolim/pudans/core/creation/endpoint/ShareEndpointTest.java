package cn.tolim.pudans.core.creation.endpoint;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.creation.dto.PublicShareMedia;
import cn.tolim.pudans.contract.creation.dto.PublicShareView;
import cn.tolim.pudans.contract.creation.dto.ShareCreateRequest;
import cn.tolim.pudans.contract.creation.dto.ShareCreation;
import cn.tolim.pudans.contract.creation.dto.ShareView;
import cn.tolim.pudans.contract.storage.StorageFile;
import cn.tolim.pudans.contract.storage.StorageFileState;
import cn.tolim.pudans.core.creation.content.Shares;
import cn.tolim.pudans.core.storage.driver.StorageObject;
import cn.tolim.pudans.core.storage.driver.StorageReadResult;
import cn.tolim.pudans.extension.contract.Metadata;
import cn.tolim.pudans.infra.exception.ApiException;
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
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@ExtendWith(MockitoExtension.class)
class ShareEndpointTest {

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");

    private static final RequestIdentity ALICE = new RequestIdentity("alice", "workspace-a");

    @Mock
    Shares shares;

    @Mock
    ReactiveRequestIdentity identity;

    @Mock
    CreationAudit audits;

    private WebTestClient client;

    @BeforeEach
    void setUp() {
        var endpoint = new ShareEndpoint(shares, identity, audits);
        client = WebTestClient.bindToRouterFunction(endpoint.endpoint()).build();
        lenient().when(audits.record(any(), any(), any(), any(), anyMap())).thenReturn(Mono.empty());
    }

    @Test
    void createsShareAndRecordsAnAuditWithoutTheToken() {
        var workId = UUID.randomUUID();
        var creation = new ShareCreation(UUID.randomUUID(), "token-1", "/s/token-1", NOW.plusSeconds(3600));
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(shares.create(eq(ALICE), any())).thenReturn(Mono.just(creation));

        client.post()
                .uri("/shares")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new ShareCreateRequest("work", workId, 24))
                .exchange()
                .expectStatus()
                .isCreated()
                .expectBody()
                .jsonPath("$.url")
                .isEqualTo("/s/token-1");

        verify(audits).record(
                any(),
                eq("CREATE_SHARE"),
                eq("Share"),
                eq(creation.id().toString()),
                anyMap());
    }

    @Test
    void listsOwnedShares() {
        var view = new ShareView(
                UUID.randomUUID(), "work", UUID.randomUUID(), "Title", "Summary",
                NOW, NOW.plusSeconds(3600), false, false, 2);
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(shares.listOwned(ALICE)).thenReturn(Mono.just(List.of(view)));

        client.get().uri("/shares/-/mine")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$[0].title").isEqualTo("Title");
    }

    @Test
    void revokesShareIdempotentlyWithNoContent() {
        var shareId = UUID.randomUUID();
        when(identity.resolve(any())).thenReturn(Mono.just(ALICE));
        when(shares.revoke(ALICE, shareId)).thenReturn(Mono.empty());

        client.delete().uri("/shares/{id}", shareId)
                .exchange()
                .expectStatus().isNoContent();

        verify(audits).record(
                any(),
                eq("REVOKE_SHARE"),
                eq("Share"),
                eq(shareId.toString()),
                anyMap());
    }

    @Test
    void publicViewIsAnonymous() {
        var view = new PublicShareView(
                "work",
                "image",
                "Title",
                "prompt",
                "Model",
                Map.of("ratio", "16:9"),
                NOW,
                NOW.plusSeconds(3600),
                "Author",
                new PublicShareMedia("/apis/api.pudans.tolim.cn/v1alpha1/publicshares/token/media",
                        "image/png", 4L, 640, 480, null),
                List.of());
        when(shares.publicView(anyString(), anyString())).thenReturn(Mono.just(view));

        client.get().uri("/publicshares/token")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store")
                .expectBody()
                .jsonPath("$.title").isEqualTo("Title")
                .jsonPath("$.media.contentType").isEqualTo("image/png");

        verify(identity, never()).resolve(any());
    }

    @Test
    void streamsMediaAndCountsSuccessfulGet() {
        var shareId = UUID.randomUUID();
        var file = file();
        var result = new StorageReadResult(
                new StorageObject("key", 4, NOW, "etag"), 0, 3, 4,
                Flux.just(DefaultDataBufferFactory.sharedInstance.wrap(new byte[] {1, 2, 3, 4})));
        when(shares.publicMedia(anyString(), anyString()))
                .thenReturn(Mono.just(new Shares.PublicMedia(shareId, file, result)));
        when(shares.recordAccess(shareId)).thenReturn(Mono.empty());

        client.get().uri("/publicshares/token/media")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().contentType("image/png")
                .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "private, max-age=300")
                .expectHeader().exists(HttpHeaders.CONTENT_DISPOSITION);

        verify(shares).recordAccess(shareId);
    }

    @Test
    void headReturnsHeadersWithoutCountingAccess() {
        var shareId = UUID.randomUUID();
        var file = file();
        when(shares.publicMediaMetadata(anyString(), anyString()))
                .thenReturn(Mono.just(new Shares.PublicMediaMetadata(shareId, file)));

        client.head().uri("/publicshares/token/media")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().contentType("image/png")
                .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "private, max-age=300");

        verify(shares, never()).recordAccess(any());
    }

    @Test
    void rateLimitedPublicReadReturnsTooManyRequests() {
        when(shares.publicView(anyString(), anyString())).thenReturn(Mono.error(new ApiException(
                HttpStatus.TOO_MANY_REQUESTS, "public-share-rate-limited", "分享链接访问过于频繁，请稍后再试。")));

        client.get().uri("/publicshares/token")
                .exchange()
                .expectStatus().isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    private static StorageFile file() {
        var file = new StorageFile();
        var metadata = new Metadata();
        metadata.setName("file-1");
        file.setMetadata(metadata);
        file.getSpec().setPolicy("local");
        file.getSpec().setStorageKey("uploads/file-1");
        file.getSpec().setOriginalName("image.png");
        file.getSpec().setContentType("image/png");
        file.getSpec().setSize(4);
        file.getSpec().setState(StorageFileState.ACTIVE);
        file.getSpec().setOwner("alice");
        return file;
    }
}
