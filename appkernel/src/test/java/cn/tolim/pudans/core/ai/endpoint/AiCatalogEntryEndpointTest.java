package cn.tolim.pudans.core.ai.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.ai.CatalogEntry;
import cn.tolim.pudans.contract.ai.dto.CatalogEntryCreateRequest;
import cn.tolim.pudans.contract.ai.dto.CatalogEntryUpdateRequest;
import cn.tolim.pudans.core.ai.catalog.CatalogEntries;
import cn.tolim.pudans.core.audit.AuditLog;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

@ExtendWith(MockitoExtension.class)
class AiCatalogEntryEndpointTest {

    @Mock
    CatalogEntries entries;

    @Mock
    AuditLog auditLog;

    private WebTestClient client;

    private final UUID catalogEntryId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        client = WebTestClient.bindToRouterFunction(
                        new AiCatalogEntryEndpoint(entries, auditLog).endpoint())
                .build();
    }

    @Test
    void mutationsRecordCatalogEntryAudit() {
        var entry = catalogEntry();
        when(entries.create(any())).thenReturn(Mono.just(entry));
        when(entries.update(eq(catalogEntryId), any())).thenReturn(Mono.just(entry));
        when(entries.disable(catalogEntryId)).thenReturn(Mono.just(catalogEntry(false)));
        when(auditLog.recordChild(
                        any(),
                        isNull(),
                        any(),
                        eq("CatalogEntry"),
                        eq(catalogEntryId.toString()),
                        eq("SUCCESS"),
                        any(),
                        isNull()))
                .thenReturn(Mono.empty());

        client.post()
                .uri("/catalogentries")
                .bodyValue(new CatalogEntryCreateRequest(
                        "explore_category",
                        "image",
                        "图片",
                        null,
                        null,
                        10,
                        true,
                        Map.of("layout", "grid"),
                        null,
                        null))
                .exchange()
                .expectStatus()
                .isCreated();
        client.patch()
                .uri("/catalogentries/{name}", catalogEntryId)
                .bodyValue(new CatalogEntryUpdateRequest(
                        null,
                        null,
                        "图片资源",
                        null,
                        "media",
                        20,
                        false,
                        null,
                        null,
                        null))
                .exchange()
                .expectStatus()
                .isOk();
        client.delete()
                .uri("/catalogentries/{name}", catalogEntryId)
                .exchange()
                .expectStatus()
                .isNoContent();

        var snapshot = ArgumentCaptor.forClass(Map.class);
        verify(auditLog)
                .recordChild(
                        any(),
                        isNull(),
                        eq("CREATE_CATALOG_ENTRY"),
                        eq("CatalogEntry"),
                        eq(catalogEntryId.toString()),
                        eq("SUCCESS"),
                        snapshot.capture(),
                        isNull());
        assertThat(snapshot.getValue())
                .containsEntry("catalogKind", "explore_category")
                .containsEntry("entryKey", "image")
                .containsEntry("sortOrder", 10)
                .containsEntry("enabled", true);
        verify(auditLog)
                .recordChild(
                        any(),
                        isNull(),
                        eq("UPDATE_CATALOG_ENTRY"),
                        eq("CatalogEntry"),
                        eq(catalogEntryId.toString()),
                        eq("SUCCESS"),
                        any(),
                        isNull());
        verify(auditLog)
                .recordChild(
                        any(),
                        isNull(),
                        eq("DISABLE_CATALOG_ENTRY"),
                        eq("CatalogEntry"),
                        eq(catalogEntryId.toString()),
                        eq("SUCCESS"),
                        any(),
                        isNull());
    }

    @Test
    void mutationSucceedsWhenAuditFails() {
        when(entries.create(any())).thenReturn(Mono.just(catalogEntry()));
        when(auditLog.recordChild(
                        any(),
                        isNull(),
                        eq("CREATE_CATALOG_ENTRY"),
                        eq("CatalogEntry"),
                        eq(catalogEntryId.toString()),
                        eq("SUCCESS"),
                        any(),
                        isNull()))
                .thenReturn(Mono.error(new IllegalStateException("audit down")));

        client.post()
                .uri("/catalogentries")
                .bodyValue(new CatalogEntryCreateRequest(
                        "explore_category",
                        "image",
                        "图片",
                        null,
                        null,
                        10,
                        true,
                        null,
                        null,
                        null))
                .exchange()
                .expectStatus()
                .isCreated();
    }

    private CatalogEntry catalogEntry() {
        return catalogEntry(true);
    }

    private CatalogEntry catalogEntry(boolean enabled) {
        var now = Instant.parse("2026-11-27T00:00:00Z");
        return new CatalogEntry(
                catalogEntryId,
                "explore_category",
                "image",
                "图片",
                null,
                null,
                10,
                enabled,
                Map.of("layout", "grid"),
                null,
                null,
                now,
                now);
    }
}
