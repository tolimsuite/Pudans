import assert from "node:assert/strict";
import test from "node:test";

const createModule = import(new URL("./_create.ts", import.meta.url).href) as Promise<typeof import("./_create")>;

test("discover media filters follow available creation modes", async () => {
    const { visibleCreateMediaFilters } = await createModule;

    assert.deepEqual(
        visibleCreateMediaFilters(["image", "video"]).map((filter) => filter.key),
        ["ALL", "VIDEO", "IMAGE"],
    );
    assert.deepEqual(
        visibleCreateMediaFilters(["image"]).map((filter) => filter.key),
        ["ALL", "IMAGE"],
    );
    assert.deepEqual(
        visibleCreateMediaFilters(["image", "audio"]).map((filter) => filter.key),
        ["ALL", "IMAGE", "AUDIO"],
    );
});

test("model supported modes resolve operations without directory entries", async () => {
    const { resolveCreationOperation } = await createModule;

    assert.equal(resolveCreationOperation("video", "reference", true, ["text", "edit", "reference"]), "reference");
    assert.equal(resolveCreationOperation("image", "default", true, ["text", "edit", "reference"]), "edit");
    assert.equal(resolveCreationOperation("video", "text", false, ["text", "edit", "reference"]), "text");
});

test("model supported modes still reject unsupported operations", async () => {
    const { resolveCreationOperation } = await createModule;

    assert.equal(resolveCreationOperation("video", "frame", true, ["text", "edit", "reference"]), null);
    assert.equal(resolveCreationOperation("image", "default", true, ["text"]), null);
    assert.equal(resolveCreationOperation("audio", "default", false, ["text"]), null);
    assert.equal(resolveCreationOperation("video", "text", false, undefined), null);
});

test("audio resolves speech only when the model declares it", async () => {
    const { resolveCreationOperation } = await createModule;

    assert.equal(resolveCreationOperation("audio", "default", false, ["speech"]), "speech");
    assert.equal(resolveCreationOperation("audio", "default", true, ["speech"]), null);
});
