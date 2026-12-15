import assert from "node:assert/strict";
import test from "node:test";

import type { CatalogEntry } from "../../composables/_dans";

const catalogModule = import(new URL("./_catalog.ts", import.meta.url).href) as Promise<typeof import("./_catalog")>;

const NOW = Date.parse("2026-12-15T08:00:00Z");

function entry(id: string, catalogKind: string, values: Partial<CatalogEntry> = {}): CatalogEntry {
    return {
        catalogKind,
        createdAt: "2026-12-01T00:00:00Z",
        enabled: true,
        entryKey: id,
        id,
        label: id,
        metadata: {},
        sortOrder: 100,
        updatedAt: "2026-12-01T00:00:00Z",
        validFrom: "2026-12-01T00:00:00Z",
        validTo: null,
        ...values,
    } as CatalogEntry;
}

test("managed catalog kinds are excluded from maintenance options", async () => {
    const { CATALOG_MANAGEABLE_KIND_OPTIONS, catalogDisableActionLabel, isSystemManagedCatalogKind } =
        await catalogModule;

    assert.equal(isSystemManagedCatalogKind("creation_media_mode"), true);
    assert.equal(isSystemManagedCatalogKind("creation_operation"), true);
    assert.equal(isSystemManagedCatalogKind("creation_parameter_option"), true);
    assert.equal(isSystemManagedCatalogKind("explore_category"), false);
    assert.deepEqual(
        CATALOG_MANAGEABLE_KIND_OPTIONS.map((option) => option.value).filter((value) =>
            ["creation_media_mode", "creation_operation", "creation_parameter_option"].includes(value),
        ),
        [],
    );
    assert.equal(catalogDisableActionLabel("explore_category"), "移除展示");
    assert.equal(catalogDisableActionLabel("explore_filter"), "停用");
});

test("catalog entry state follows active windows", async () => {
    const { catalogEntryState } = await catalogModule;

    assert.equal(catalogEntryState(entry("active", "explore_filter"), NOW), "active");
    assert.equal(catalogEntryState(entry("disabled", "explore_filter", { enabled: false }), NOW), "disabled");
    assert.equal(
        catalogEntryState(entry("pending", "explore_filter", { validFrom: "2026-12-16T00:00:00Z" }), NOW),
        "pending",
    );
    assert.equal(
        catalogEntryState(entry("expired", "explore_filter", { validTo: "2026-12-15T07:59:59Z" }), NOW),
        "expired",
    );
});

test("last usable protection blocks disabling or expiring the final active entry", async () => {
    const { catalogUpdateWouldRemoveLastUsableEntry } = await catalogModule;
    const active = entry("category-a", "explore_category");

    assert.equal(catalogUpdateWouldRemoveLastUsableEntry([active], active, { ...active, enabled: false }, NOW), true);
    assert.equal(
        catalogUpdateWouldRemoveLastUsableEntry([active], active, { ...active, validTo: "2026-12-15T07:59:59Z" }, NOW),
        true,
    );
    assert.equal(
        catalogUpdateWouldRemoveLastUsableEntry(
            [active, entry("category-b", "explore_category")],
            active,
            { ...active, enabled: false },
            NOW,
        ),
        false,
    );
    assert.equal(
        catalogUpdateWouldRemoveLastUsableEntry(
            [active],
            active,
            { ...active, validFrom: "2026-12-16T00:00:00Z" },
            NOW,
        ),
        true,
    );
    assert.equal(
        catalogUpdateWouldRemoveLastUsableEntry(
            [active],
            { ...active, enabled: false },
            { ...active, enabled: false },
            NOW,
        ),
        false,
    );
});

test("validity shortening is detected before an early expiry", async () => {
    const { catalogUpdateShortensValidity } = await catalogModule;
    const active = entry("category-a", "explore_category");

    assert.equal(catalogUpdateShortensValidity(active, { ...active, validTo: "2026-12-20T00:00:00Z" }), true);
    assert.equal(
        catalogUpdateShortensValidity(
            { ...active, validTo: "2026-12-20T00:00:00Z" },
            { ...active, validTo: "2026-12-18T00:00:00Z" },
        ),
        true,
    );
    assert.equal(
        catalogUpdateShortensValidity(
            { ...active, validTo: "2026-12-20T00:00:00Z" },
            { ...active, validTo: "2026-12-22T00:00:00Z" },
        ),
        false,
    );
});
