import assert from "node:assert/strict";
import test from "node:test";

const countersModule = import(new URL("./_work-detail-counters.ts", import.meta.url).href) as Promise<
    typeof import("./_work-detail-counters")
>;

test("work detail counters prefer the freshly queried backend values", async () => {
    const { resolveWorkDetailCounters } = await countersModule;

    assert.deepEqual(
        resolveWorkDetailCounters(
            { liked: true, likeCount: 5, viewCount: 9 },
            { liked: false, likeCount: 2, viewCount: 4 },
        ),
        { liked: true, likeCount: 5, viewCount: 9 },
    );
});

test("work detail counters fall back to the selected card item", async () => {
    const { resolveWorkDetailCounters } = await countersModule;

    assert.deepEqual(resolveWorkDetailCounters(undefined, { liked: true, likeCount: 2, viewCount: 0 }), {
        liked: true,
        likeCount: 2,
        viewCount: 0,
    });
    assert.deepEqual(resolveWorkDetailCounters(undefined, {}), { liked: false, likeCount: 0, viewCount: 0 });
});
