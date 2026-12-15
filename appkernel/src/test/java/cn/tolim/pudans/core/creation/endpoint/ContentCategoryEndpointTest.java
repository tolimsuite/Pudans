package cn.tolim.pudans.core.creation.endpoint;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.ai.CatalogEntry;
import cn.tolim.pudans.contract.ai.dto.CatalogEntryCreateRequest;
import cn.tolim.pudans.contract.ai.dto.CatalogEntryUpdateRequest;
import cn.tolim.pudans.core.audit.AuditLog;
import cn.tolim.pudans.core.creation.content.ContentCategories;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@ExtendWith(MockitoExtension.class)
class ContentCategoryEndpointTest {

    private static final Instant NOW = Instant.parse("2026-11-27T08:00:00Z");

    @Mock
    ContentCategories categories;

    @Mock
    CreationAudit audits;

    @Mock
    AuditLog auditLog;

    private WebTestClient client;

    @BeforeEach
    void setUp() {
        var endpoint = new ContentCategoryEndpoint(categories, audits);
        client = WebTestClient.bindToRouterFunction(endpoint.endpoint()).build();
        lenient().when(audits.record(any(), any(), any(), any(), anyMap())).thenReturn(Mono.empty());
    }

    @Test
    void listsExploreCategories() {
        var category = category(UUID.randomUUID(), true);
        when(categories.list()).thenReturn(Flux.just(category));

        client.get()
                .uri("/contentcategories")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$[0].entryKey")
                .isEqualTo("image-design");
    }

    @Test
    void createsACategoryAndRecordsAnAudit() {
        var request =
                new CatalogEntryCreateRequest(null, "image-design", "图片设计", null, null, 10, true, null, null, null);
        var category = category(UUID.randomUUID(), true);
        when(categories.create(any(CatalogEntryCreateRequest.class))).thenReturn(Mono.just(category));

        client.post()
                .uri("/contentcategories")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .exchange()
                .expectStatus()
                .isCreated()
                .expectBody()
                .jsonPath("$.id")
                .isEqualTo(category.id().toString());

        verify(audits).record(
                any(),
                eq("CREATE_CATEGORY"),
                eq("ContentCategory"),
                eq(category.id().toString()),
                anyMap());
    }

    @Test
    void updatesACategoryAndRecordsAnAudit() {
        var category = category(UUID.randomUUID(), true);
        var request =
                new CatalogEntryUpdateRequest(null, null, "图片设计", null, null, 20, true, null, null, null);
        when(categories.update(eq(category.id()), any(CatalogEntryUpdateRequest.class)))
                .thenReturn(Mono.just(category));

        client.patch()
                .uri("/contentcategories/{id}", category.id())
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.id")
                .isEqualTo(category.id().toString());

        verify(audits).record(
                any(),
                eq("UPDATE_CATEGORY"),
                eq("ContentCategory"),
                eq(category.id().toString()),
                anyMap());
    }

    @Test
    void disablesACategoryAndRecordsAnAudit() {
        var category = category(UUID.randomUUID(), false);
        when(categories.disable(category.id())).thenReturn(Mono.just(category));

        client.delete()
                .uri("/contentcategories/{id}", category.id())
                .exchange()
                .expectStatus()
                .isNoContent();

        verify(categories).disable(category.id());
        verify(audits).record(
                any(),
                eq("DISABLE_CATEGORY"),
                eq("ContentCategory"),
                eq(category.id().toString()),
                anyMap());
    }

    @Test
    void rejectsAnInvalidCategoryIdentifierWithoutQuerying() {
        client.delete()
                .uri("/contentcategories/not-a-uuid")
                .exchange()
                .expectStatus()
                .isNotFound();

        verify(categories, never()).disable(any());
    }

    @Test
    void rejectsTheOperationWhenAuditRecordingFails() {
        var category = category(UUID.randomUUID(), false);
        when(categories.disable(category.id())).thenReturn(Mono.just(category));
        when(auditLog.recordChild(any(), any(), any(), any(), any(), any(), anyMap(), any()))
                .thenReturn(Mono.error(new IllegalStateException("audit unavailable")));
        var endpoint = new ContentCategoryEndpoint(categories, new CreationAudit(auditLog));
        var auditedClient = WebTestClient.bindToRouterFunction(endpoint.endpoint()).build();

        auditedClient
                .delete()
                .uri("/contentcategories/{id}", category.id())
                .exchange()
                .expectStatus()
                .is5xxServerError();
    }

    private static CatalogEntry category(UUID id, boolean enabled) {
        return new CatalogEntry(
                id,
                "explore_category",
                "image-design",
                "图片设计",
                "图片设计分类",
                null,
                10,
                enabled,
                Map.of(),
                null,
                null,
                NOW,
                NOW);
    }
}
