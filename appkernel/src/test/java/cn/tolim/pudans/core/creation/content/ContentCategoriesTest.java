package cn.tolim.pudans.core.creation.content;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.ai.CatalogEntry;
import cn.tolim.pudans.contract.ai.dto.CatalogEntryCreateRequest;
import cn.tolim.pudans.contract.ai.dto.CatalogEntryUpdateRequest;
import cn.tolim.pudans.core.ai.catalog.AiCatalogs;
import cn.tolim.pudans.core.ai.catalog.CatalogEntries;
import cn.tolim.pudans.infra.exception.ApiException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class ContentCategoriesTest {

    private static final Instant NOW = Instant.parse("2026-11-27T08:00:00Z");

    @Mock
    AiCatalogs catalogs;

    @Mock
    CatalogEntries entries;

    private ContentCategories service;

    @BeforeEach
    void setUp() {
        service = new ContentCategories(catalogs, entries);
    }

    @Test
    void listsOnlyExploreCategories() {
        var category = category(UUID.randomUUID(), "explore_category", "image-design", true);
        when(entries.list("explore_category")).thenReturn(Flux.just(category));

        StepVerifier.create(service.list().collectList())
                .assertNext(items -> assertThat(items).extracting(CatalogEntry::id)
                        .containsExactly(category.id()))
                .verifyComplete();

        verify(entries).list("explore_category");
    }

    @Test
    void creatingACategoryAlwaysUsesTheExploreCatalogKind() {
        when(entries.create(any(CatalogEntryCreateRequest.class)))
                .thenAnswer(invocation -> Mono.just(
                        entry((CatalogEntryCreateRequest) invocation.getArgument(0))));

        StepVerifier.create(service.create(new CatalogEntryCreateRequest(
                        null,
                        "image-design",
                        "图片设计",
                        "图片设计分类",
                        null,
                        10,
                        true,
                        Map.of(),
                        null,
                        null)))
                .assertNext(created -> assertThat(created.catalogKind()).isEqualTo("explore_category"))
                .verifyComplete();

        verify(entries).create(org.mockito.ArgumentMatchers.argThat(
                request -> "explore_category".equals(request.catalogKind())));
    }

    @Test
    void rejectsCreatingACategoryForAnotherCatalogKind() {
        StepVerifier.create(service.create(new CatalogEntryCreateRequest(
                        "chat_answer_mode",
                        "image-design",
                        "图片设计",
                        null,
                        null,
                        10,
                        true,
                        Map.of(),
                        null,
                        null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("content-category-kind-invalid");
                        }))
                .verify();

        verifyNoInteractions(entries);
    }

    @Test
    void updatingACategoryKeepsTheExploreCatalogKindAndExistingKey() {
        var categoryId = UUID.randomUUID();
        var existing = category(categoryId, "explore_category", "image-design", true);
        when(entries.find(categoryId)).thenReturn(Mono.just(existing));
        when(entries.update(eq(categoryId), any(CatalogEntryUpdateRequest.class)))
                .thenAnswer(invocation -> Mono.just(
                        entry((CatalogEntryUpdateRequest) invocation.getArgument(1))));

        StepVerifier.create(service.update(
                        categoryId,
                        new CatalogEntryUpdateRequest(
                                null,
                                null,
                                "图片设计",
                                null,
                                null,
                                20,
                                true,
                                null,
                                null,
                                null)))
                .assertNext(updated -> {
                    assertThat(updated.catalogKind()).isEqualTo("explore_category");
                    assertThat(updated.entryKey()).isEqualTo("image-design");
                    assertThat(updated.sortOrder()).isEqualTo(20);
                })
                .verifyComplete();
    }

    @Test
    void rejectsChangingTheCategoryKey() {
        var categoryId = UUID.randomUUID();
        when(entries.find(categoryId))
                .thenReturn(Mono.just(category(categoryId, "explore_category", "image-design", true)));

        StepVerifier.create(service.update(
                        categoryId,
                        new CatalogEntryUpdateRequest(
                                null,
                                "video-cinema",
                                "图片设计",
                                null,
                                null,
                                null,
                                true,
                                null,
                                null,
                                null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("content-category-key-immutable");
                        }))
                .verify();

        verify(entries, never()).update(any(), any());
    }

    @Test
    void rejectsUpdatingACatalogEntryOfAnotherKind() {
        var categoryId = UUID.randomUUID();
        when(entries.find(categoryId))
                .thenReturn(Mono.just(category(categoryId, "chat_answer_mode", "image-design", true)));

        StepVerifier.create(service.update(
                        categoryId,
                        new CatalogEntryUpdateRequest(
                                null, null, "图片设计", null, null, null, true, null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("content-category-not-found");
                        }))
                .verify();

        verify(entries, never()).update(any(), any());
    }

    @Test
    void rejectsUpdatingAnUnknownCategory() {
        var categoryId = UUID.randomUUID();
        when(entries.find(categoryId)).thenReturn(Mono.empty());

        StepVerifier.create(service.update(
                        categoryId,
                        new CatalogEntryUpdateRequest(
                                null, null, "图片设计", null, null, null, true, null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("content-category-not-found");
                        }))
                .verify();
    }

    @Test
    void disablingACategoryKeepsItsKeyInsteadOfDeletingIt() {
        var categoryId = UUID.randomUUID();
        var existing = category(categoryId, "explore_category", "image-design", true);
        var disabled = category(categoryId, "explore_category", "image-design", false);
        when(entries.find(categoryId)).thenReturn(Mono.just(existing));
        when(entries.disable(existing)).thenReturn(Mono.just(disabled));

        StepVerifier.create(service.disable(categoryId))
                .assertNext(result -> assertThat(result.enabled()).isFalse())
                .verifyComplete();

        verify(entries).disable(existing);
        verify(entries, never()).update(any(), any());
        verify(entries, never()).delete(any());
    }

    @Test
    void disablingACatalogEntryOfAnotherKindIsRejectedAsNotFound() {
        var categoryId = UUID.randomUUID();
        when(entries.find(categoryId))
                .thenReturn(Mono.just(category(categoryId, "explore_filter", "image-design", true)));

        StepVerifier.create(service.disable(categoryId))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("content-category-not-found");
                        }))
                .verify();

        verify(entries, never()).update(any(), any());
    }

    private static CatalogEntry category(
            UUID id, String catalogKind, String entryKey, boolean enabled) {
        return new CatalogEntry(
                id,
                catalogKind,
                entryKey,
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

    private static CatalogEntry entry(CatalogEntryCreateRequest request) {
        return new CatalogEntry(
                UUID.randomUUID(),
                request.catalogKind(),
                request.entryKey(),
                request.label(),
                request.description(),
                request.parentKey(),
                request.sortOrder(),
                request.enabled() == null || request.enabled(),
                request.metadata() == null ? Map.of() : request.metadata(),
                request.validFrom(),
                request.validTo(),
                NOW,
                NOW);
    }

    private static CatalogEntry entry(CatalogEntryUpdateRequest request) {
        return new CatalogEntry(
                UUID.randomUUID(),
                request.catalogKind(),
                request.entryKey(),
                request.label(),
                request.description(),
                request.parentKey(),
                request.sortOrder(),
                request.enabled() == null || request.enabled(),
                request.metadata() == null ? Map.of() : request.metadata(),
                request.validFrom(),
                request.validTo(),
                NOW,
                NOW);
    }
}
