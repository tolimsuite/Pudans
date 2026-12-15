import assert from "node:assert/strict";
import test from "node:test";

const groupsModule = import(new URL("./_showcase-card-groups.ts", import.meta.url).href) as Promise<
    typeof import("./_showcase-card-groups")
>;

test("completed cards from the same task share one group in card order", async () => {
    const { groupCompletedShowcaseCards } = await groupsModule;
    const groups = groupCompletedShowcaseCards([
        { key: "first", status: "completed", taskId: "task" },
        { key: "standalone", status: "completed" },
        { key: "second", status: "completed", taskId: "task" },
        { key: "pending", status: "generating", taskId: "task" },
    ]);

    assert.deepEqual(
        groups.map((group) => group.key),
        ["task", "standalone", "pending"],
    );
    assert.deepEqual(
        groups[0]?.cards.map((card) => card.key),
        ["first", "second"],
    );
});

test("active selection follows the card key when the group order changes", async () => {
    const { showcaseCardIndex } = await groupsModule;

    assert.equal(showcaseCardIndex([{ key: "first" }, { key: "second" }], "second"), 1);
    assert.equal(showcaseCardIndex([{ key: "second" }, { key: "first" }], "second"), 0);
    assert.equal(showcaseCardIndex([{ key: "first" }, { key: "second" }], "missing"), 0);
});

test("larger groups keep every result in card order", async () => {
    const { groupCompletedShowcaseCards } = await groupsModule;
    const groups = groupCompletedShowcaseCards(
        ["first", "second", "third", "fourth"].map((key) => ({ key, status: "completed", taskId: "task" })),
    );

    assert.equal(groups.length, 1);
    assert.deepEqual(
        groups[0]?.cards.map((card) => card.key),
        ["first", "second", "third", "fourth"],
    );
});
