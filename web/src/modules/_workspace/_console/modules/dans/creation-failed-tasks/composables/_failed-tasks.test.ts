import assert from "node:assert/strict";
import test from "node:test";

const failedTasksModule = import(new URL("./_failed-tasks.ts", import.meta.url).href) as Promise<
    typeof import("./_failed-tasks")
>;

const TASK = {
    adminNote: "等待供应商恢复后重试",
    adminNoteSource: "error-code" as const,
    adminNoteUpdatedBy: "admin",
    errorCode: "generation-provider-rate-limited",
    errorMessage: "供应商繁忙",
    id: "task-1",
    mediaType: "video",
    modelId: "model-1",
    modelName: "MiniMax H3",
    operation: "reference",
    ownerId: "alice",
    ownerName: "曾曦洁",
    prompt: "口播视频生成",
};

test("matches failure search terms across task columns and notes", async () => {
    const { failedTaskMatchesKeyword } = await failedTasksModule;

    assert.equal(failedTaskMatchesKeyword(TASK, "曾曦洁"), true);
    assert.equal(failedTaskMatchesKeyword(TASK, "minimax"), true);
    assert.equal(failedTaskMatchesKeyword(TASK, "供应商繁忙", ["供应商繁忙"]), true);
    assert.equal(failedTaskMatchesKeyword(TASK, "等待供应商恢复"), true);
    assert.equal(failedTaskMatchesKeyword(TASK, "参考生视频", ["参考生视频"]), true);
    assert.equal(failedTaskMatchesKeyword(TASK, "不存在的关键字"), false);
});

test("matches everything when the failure search keyword is blank", async () => {
    const { failedTaskMatchesKeyword } = await failedTasksModule;

    assert.equal(failedTaskMatchesKeyword(TASK, "   "), true);
});

test("matches an inherited same-error note", async () => {
    const { failedTaskMatchesKeyword } = await failedTasksModule;

    assert.equal(
        failedTaskMatchesKeyword(
            { ...TASK, adminNote: "同类错误排查结论", adminNoteSource: "error-code" },
            "同类错误排查结论",
        ),
        true,
    );
});

test("labels note sources and shared-note controls", async () => {
    const {
        canSyncFailedTaskNote,
        failedTaskNoteSourceLabel,
        failedTaskNoteSubmitLabel,
        requiresSameErrorNoteClearConfirmation,
    } = await failedTasksModule;

    assert.equal(failedTaskNoteSourceLabel("task"), "本任务");
    assert.equal(failedTaskNoteSourceLabel("error-code"), "同类错误");
    assert.equal(failedTaskNoteSourceLabel(null), "");
    assert.equal(canSyncFailedTaskNote(" generation-x "), true);
    assert.equal(canSyncFailedTaskNote("   "), false);
    assert.equal(failedTaskNoteSubmitLabel(true, "generation-x"), "保存并同步同类错误");
    assert.equal(failedTaskNoteSubmitLabel(false, "generation-x"), "保存备注");
    assert.equal(failedTaskNoteSubmitLabel(true, null), "保存备注");
    assert.equal(requiresSameErrorNoteClearConfirmation("   ", true), true);
    assert.equal(requiresSameErrorNoteClearConfirmation("排查结论", true), false);
    assert.equal(requiresSameErrorNoteClearConfirmation("   ", false), false);
});

test("resolves the failure tab only for authorized users", async () => {
    const { resolveCreationTaskTab } = await failedTasksModule;

    assert.equal(resolveCreationTaskTab("failed", true), "failed");
    assert.equal(resolveCreationTaskTab("failed", false), "all");
    assert.equal(resolveCreationTaskTab("all", true), "all");
    assert.equal(resolveCreationTaskTab(null, true), "all");
});
