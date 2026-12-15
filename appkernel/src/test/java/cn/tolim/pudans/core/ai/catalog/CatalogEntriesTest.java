package cn.tolim.pudans.core.ai.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.ai.CatalogEntry;
import cn.tolim.pudans.contract.ai.dto.CatalogEntryCreateRequest;
import cn.tolim.pudans.contract.ai.dto.CatalogEntryUpdateRequest;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.ai.catalog.CatalogEntryRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class CatalogEntriesTest {

    private static final Instant NOW = Instant.parse("2026-11-25T02:00:00Z");

    @Mock
    CatalogEntryRepository entries;

    private CatalogEntries service;

    @BeforeEach
    void setUp() {
        service = new CatalogEntries(entries);
        service.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void createsAValidCatalogEntry() {
        when(entries.insert(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        var result = service.create(new CatalogEntryCreateRequest(
                        "creation_media_mode",
                        "image",
                        "图片",
                        null,
                        null,
                        10,
                        true,
                        Map.of("layout", "grid"),
                        null,
                        null))
                .block();

        assertThat(result).isNotNull();
        assertThat(result.catalogKind()).isEqualTo("creation_media_mode");
        assertThat(result.entryKey()).isEqualTo("image");
        assertThat(result.metadata()).containsEntry("layout", "grid");
    }

    @Test
    void rejectsAnUnregisteredCatalogKind() {
        StepVerifier.create(service.create(new CatalogEntryCreateRequest(
                        "unknown_kind",
                        "image",
                        "图片",
                        null,
                        null,
                        null,
                        true,
                        null,
                        null,
                        null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> assertThat(api.getCode())
                                .isEqualTo("catalog-entry-kind-invalid")))
                .verify();
        verify(entries, never()).insert(any());
    }

    @Test
    void rejectsAnInvalidValidityWindow() {
        StepVerifier.create(service.create(new CatalogEntryCreateRequest(
                        "asset_kind",
                        "image",
                        "图片",
                        null,
                        null,
                        null,
                        true,
                        null,
                        NOW,
                        NOW.minusSeconds(60))))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> assertThat(api.getCode())
                                .isEqualTo("catalog-entry-validity-invalid")))
                .verify();
    }

    @Test
    void rejectsChangingCatalogKindOnUpdate() {
        var id = UUID.randomUUID();
        when(entries.findById(id))
                .thenReturn(Mono.just(entry(id, "creation_media_mode", "image", true, null)));

        StepVerifier.create(service.update(
                        id,
                        new CatalogEntryUpdateRequest(
                                "asset_kind", null, null, null, null, null, null, null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("catalog-entry-kind-immutable");
                        }))
                .verify();

        verify(entries, never()).update(any());
    }

    @Test
    void rejectsChangingEntryKeyOnUpdate() {
        var id = UUID.randomUUID();
        when(entries.findById(id))
                .thenReturn(Mono.just(entry(id, "creation_media_mode", "image", true, null)));

        StepVerifier.create(service.update(
                        id,
                        new CatalogEntryUpdateRequest(
                                null, "video", null, null, null, null, null, null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("catalog-entry-key-immutable");
                        }))
                .verify();

        verify(entries, never()).update(any());
    }

    @Test
    void keepsCatalogIdentityWhenUpdateSendsUnchangedValues() {
        var id = UUID.randomUUID();
        var existing = entry(id, "creation_media_mode", "image", true, null);
        when(entries.findById(id)).thenReturn(Mono.just(existing));
        when(entries.update(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        var result = service.update(
                        id,
                        new CatalogEntryUpdateRequest(
                                "creation_media_mode",
                                "image",
                                "图片",
                                null,
                                null,
                                20,
                                true,
                                null,
                                null,
                                null))
                .block();

        assertThat(result).isNotNull();
        assertThat(result.catalogKind()).isEqualTo("creation_media_mode");
        assertThat(result.entryKey()).isEqualTo("image");
        assertThat(result.sortOrder()).isEqualTo(20);
    }

    @Test
    void rejectsCreatingWithAMissingParent() {
        when(entries.existsByKindAndKey("asset_kind", "missing")).thenReturn(Mono.just(false));

        StepVerifier.create(service.create(new CatalogEntryCreateRequest(
                        "asset_kind",
                        "image",
                        "图片",
                        null,
                        "missing",
                        null,
                        true,
                        null,
                        null,
                        null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("catalog-entry-parent-invalid");
                        }))
                .verify();

        verify(entries, never()).insert(any());
    }

    @Test
    void createsWithAnExistingParentOfTheSameKind() {
        when(entries.existsByKindAndKey("asset_kind", "root")).thenReturn(Mono.just(true));
        when(entries.insert(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        var result = service.create(new CatalogEntryCreateRequest(
                        "asset_kind",
                        "image",
                        "图片",
                        null,
                        "root",
                        null,
                        true,
                        null,
                        null,
                        null))
                .block();

        assertThat(result).isNotNull();
        assertThat(result.parentKey()).isEqualTo("root");
    }

    @Test
    void rejectsUpdatingToAMissingParent() {
        var id = UUID.randomUUID();
        when(entries.findById(id))
                .thenReturn(Mono.just(entry(id, "asset_kind", "image", true, null)));
        when(entries.existsByKindAndKey("asset_kind", "missing")).thenReturn(Mono.just(false));

        StepVerifier.create(service.update(
                        id,
                        new CatalogEntryUpdateRequest(
                                null, null, null, null, "missing", null, null, null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("catalog-entry-parent-invalid");
                        }))
                .verify();

        verify(entries, never()).update(any());
    }

    @Test
    void rejectsSelfParentOnUpdate() {
        var id = UUID.randomUUID();
        when(entries.findById(id))
                .thenReturn(Mono.just(entry(id, "asset_kind", "image", true, null)));

        StepVerifier.create(service.update(
                        id,
                        new CatalogEntryUpdateRequest(
                                null, null, null, null, "image", null, null, null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("catalog-entry-parent-invalid");
                        }))
                .verify();

        verify(entries, never()).update(any());
    }

    @Test
    void disablingTheLastUsableEntryConflicts() {
        var id = UUID.randomUUID();
        var existing = entry(id, "explore_category", "image-design", true, null);
        when(entries.findById(id)).thenReturn(Mono.just(existing));
        when(entries.isReferenced("explore_category", "image-design")).thenReturn(Mono.just(false));
        when(entries.findActiveByKind("explore_category", NOW)).thenReturn(Flux.just(existing));

        StepVerifier.create(service.disable(id))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("catalog-entry-last-active");
                        }))
                .verify();

        verify(entries, never()).update(any());
    }

    @Test
    void disablingTheLastUsableEntryOfAnotherKindConflicts() {
        var id = UUID.randomUUID();
        var existing = entry(id, "asset_kind", "image", true, null);
        when(entries.findById(id)).thenReturn(Mono.just(existing));
        when(entries.findActiveByKind("asset_kind", NOW)).thenReturn(Flux.just(existing));

        StepVerifier.create(service.disable(id))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("catalog-entry-last-active");
                        }))
                .verify();

        verify(entries, never()).update(any());
    }

    @Test
    void disablingAReferencedEntryConflicts() {
        var id = UUID.randomUUID();
        var existing = entry(id, "explore_category", "image-design", true, null);
        when(entries.findById(id)).thenReturn(Mono.just(existing));
        when(entries.isReferenced("explore_category", "image-design")).thenReturn(Mono.just(true));

        StepVerifier.create(service.disable(id))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("catalog-entry-in-use");
                        }))
                .verify();

        verify(entries, never()).update(any());
    }

    @Test
    void deleteSoftDisablesTheEntryInsteadOfRemovingHistory() {
        var id = UUID.randomUUID();
        var existing = entry(id, "explore_category", "image-design", true, null);
        var other = entry(UUID.randomUUID(), "explore_category", "video-design", true, null);
        when(entries.findById(id)).thenReturn(Mono.just(existing));
        when(entries.isReferenced("explore_category", "image-design")).thenReturn(Mono.just(false));
        when(entries.findActiveByKind("explore_category", NOW)).thenReturn(Flux.just(existing, other));
        when(entries.update(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(service.delete(id)).verifyComplete();

        var update = ArgumentCaptor.forClass(CatalogEntry.class);
        verify(entries).update(update.capture());
        assertThat(update.getValue().catalogKind()).isEqualTo("explore_category");
        assertThat(update.getValue().entryKey()).isEqualTo("image-design");
        assertThat(update.getValue().enabled()).isFalse();
        assertThat(update.getValue().createdAt()).isEqualTo(NOW);
        assertThat(update.getValue().updatedAt()).isEqualTo(NOW);
    }

    @Test
    void disablingAnAlreadyDisabledEntryIsIdempotent() {
        var id = UUID.randomUUID();
        var existing = entry(id, "explore_category", "image-design", false, null);
        when(entries.findById(id)).thenReturn(Mono.just(existing));

        StepVerifier.create(service.disable(id))
                .assertNext(result -> assertThat(result.enabled()).isFalse())
                .verifyComplete();

        verify(entries, never()).update(any());
    }

    @Test
    void updatingEnabledToFalseCannotBypassTheLastUsableEntryProtection() {
        var id = UUID.randomUUID();
        var existing = entry(id, "explore_category", "image-design", true, null);
        when(entries.findById(id)).thenReturn(Mono.just(existing));
        when(entries.isReferenced("explore_category", "image-design")).thenReturn(Mono.just(false));
        when(entries.findActiveByKind("explore_category", NOW)).thenReturn(Flux.just(existing));

        StepVerifier.create(service.update(
                        id,
                        new CatalogEntryUpdateRequest(
                                null, null, null, null, null, null, false, null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("catalog-entry-last-active");
                        }))
                .verify();

        verify(entries, never()).update(any());
    }

    @Test
    void updatingEnabledToFalseCannotBypassReferenceProtection() {
        var id = UUID.randomUUID();
        var existing = entry(id, "explore_category", "image-design", true, null);
        when(entries.findById(id)).thenReturn(Mono.just(existing));
        when(entries.isReferenced("explore_category", "image-design")).thenReturn(Mono.just(true));

        StepVerifier.create(service.update(
                        id,
                        new CatalogEntryUpdateRequest(
                                null, null, null, null, null, null, false, null, null, null)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("catalog-entry-in-use");
                        }))
                .verify();

        verify(entries, never()).update(any());
    }

    private static CatalogEntry entry(
            UUID id, String catalogKind, String entryKey, boolean enabled, String parentKey) {
        return new CatalogEntry(
                id,
                catalogKind,
                entryKey,
                "图片",
                "目录项",
                parentKey,
                10,
                enabled,
                Map.of(),
                null,
                null,
                NOW,
                NOW);
    }
}
