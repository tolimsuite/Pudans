import assert from "node:assert/strict";
import test from "node:test";

const taskNoticeModule = import(new URL("./_task-notice.ts", import.meta.url).href) as Promise<
    typeof import("./_task-notice")
>;

test("submitting always shows the task notice", async () => {
    const { shouldShowTaskNotice } = await taskNoticeModule;

    assert.equal(
        shouldShowTaskNotice({
            dismissedTaskId: "previous-task",
            lastTaskId: "previous-task",
            submitting: true,
        }),
        true,
    );
});

test("dismissal hides only the matching task notice", async () => {
    const { shouldShowTaskNotice } = await taskNoticeModule;

    assert.equal(
        shouldShowTaskNotice({
            dismissedTaskId: "current-task",
            lastTaskId: "current-task",
            submitting: false,
        }),
        false,
    );
    assert.equal(
        shouldShowTaskNotice({
            dismissedTaskId: "previous-task",
            lastTaskId: "current-task",
            submitting: false,
        }),
        true,
    );
    assert.equal(
        shouldShowTaskNotice({
            dismissedTaskId: null,
            lastTaskId: null,
            submitting: false,
        }),
        false,
    );
});
