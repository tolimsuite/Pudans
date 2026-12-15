import assert from "node:assert/strict";
import test from "node:test";

const taskStatusModule = import(new URL("./_task-status.ts", import.meta.url).href) as Promise<
    typeof import("./_task-status")
>;

test("maps provider sensitive error to a friendly message", async () => {
    const { GENERATION_SENSITIVE_MESSAGE, generationTaskErrorMessage, isGenerationTaskSensitiveError } =
        await taskStatusModule;

    assert.equal(isGenerationTaskSensitiveError("1026", "input new_sensitive, input text sensitive"), true);
    assert.equal(
        generationTaskErrorMessage("1026", "input new_sensitive, input text sensitive"),
        GENERATION_SENSITIVE_MESSAGE,
    );
});

test("uses attempt errors when the task summary only reports attempts exhausted", async () => {
    const { GENERATION_SENSITIVE_MESSAGE, generationTaskErrorMessage } = await taskStatusModule;

    assert.equal(
        generationTaskErrorMessage("generation-attempts-exhausted", "任务尝试次数已达上限。", [
            { errorCode: "1026", errorMessage: "input new_sensitive, input text sensitive" },
        ]),
        GENERATION_SENSITIVE_MESSAGE,
    );
});

test("keeps non-sensitive error messages and maps the error label", async () => {
    const { generationTaskErrorMessage, generationTaskErrorLabel } = await taskStatusModule;

    assert.equal(generationTaskErrorMessage("generation-provider-rate-limited", "供应商繁忙。"), "供应商繁忙。");
    assert.equal(generationTaskErrorLabel("1026"), "输入含敏感词");
});

test("hides retry for official sensitive failures and keeps it for temporary failures", async () => {
    const { canRetryGenerationTask } = await taskStatusModule;

    assert.equal(canRetryGenerationTask("generation-input-sensitive", "sensitive"), false);
    assert.equal(
        canRetryGenerationTask("generation-attempts-exhausted", "任务尝试次数已达上限。", [
            { errorCode: "generation-input-sensitive", errorMessage: "sensitive" },
        ]),
        false,
    );
    assert.equal(canRetryGenerationTask("generation-provider-rate-limited", "供应商繁忙。"), true);
    assert.equal(canRetryGenerationTask("generation-provider-request-invalid", "参数无效"), false);
    assert.equal(canRetryGenerationTask("generation-attempts-exhausted", "任务尝试次数已达上限。"), false);
});

test("friendly sensitive messages never contain provider JSON", async () => {
    const { generationTaskErrorMessage } = await taskStatusModule;
    const message = generationTaskErrorMessage(
        "generation-input-sensitive",
        '{"error":{"message":"input new_sensitive","request_id":"request-1"}}',
    );

    assert.equal(message.includes("request_id"), false);
    assert.equal(message.includes("{"), false);
});

test("maps input asset URL failures to a storage-specific message", async () => {
    const {
        GENERATION_INPUT_ASSET_URL_MESSAGE,
        generationTaskErrorLabel,
        generationTaskErrorMessage,
        isGenerationTaskSensitiveError,
    } = await taskStatusModule;

    assert.equal(generationTaskErrorLabel("generation-input-asset-url-unavailable"), "输入素材地址不可用");
    assert.equal(
        generationTaskErrorMessage("generation-input-asset-url-unavailable", "输入素材缺少可访问的存储地址。"),
        GENERATION_INPUT_ASSET_URL_MESSAGE,
    );
    assert.equal(
        isGenerationTaskSensitiveError("generation-input-asset-url-unavailable", "输入素材缺少可访问的存储地址。"),
        false,
    );
});

test("resolves an exhausted task to its concrete sensitive attempt", async () => {
    const { resolveTaskFailurePresentation } = await taskStatusModule;
    const presentation = resolveTaskFailurePresentation(
        {
            errorCode: "generation-attempts-exhausted",
            errorMessage: "任务尝试次数已达上限。",
            status: "failed",
        },
        [
            { errorCode: "generation-provider-rate-limited", errorMessage: "供应商接口返回 429。" },
            { errorCode: "1026", errorMessage: "input new_sensitive" },
        ],
    );

    assert.equal(presentation.summaryTitle, "生成失败");
    assert.equal(presentation.rootCauseCode, "1026");
    assert.equal(presentation.summaryMessage, "输入内容被官方服务判定为敏感，请修改提示词或输入素材后重新生成。");
    assert.equal(presentation.showResult, false);
    assert.equal(presentation.canRetry, false);
    assert.equal(presentation.retryLabel, "修改提示词后重新生成");
});

test("resolves an input asset URL failure as a manual-retry root cause", async () => {
    const { resolveTaskFailurePresentation } = await taskStatusModule;
    const presentation = resolveTaskFailurePresentation({
        errorCode: "generation-input-asset-url-unavailable",
        errorMessage: "输入素材缺少可访问的存储地址。",
        status: "failed",
    });

    assert.equal(presentation.summaryTitle, "生成失败");
    assert.equal(presentation.rootCauseCode, "generation-input-asset-url-unavailable");
    assert.equal(presentation.summaryMessage, "输入素材地址不可用，请检查素材、站点公网地址和存储策略后重试。");
    assert.equal(presentation.showResult, false);
    assert.equal(presentation.canRetry, true);
    assert.equal(presentation.retryLabel, "检查素材/站点/存储配置后重试");
});

test("allows a manual retry for a temporary provider failure", async () => {
    const { resolveTaskFailurePresentation } = await taskStatusModule;
    const presentation = resolveTaskFailurePresentation({
        errorCode: "503",
        errorMessage: "供应商接口返回 HTTP 503。",
        status: "failed",
    });

    assert.equal(presentation.summaryMessage, "供应商暂时不可用，可稍后重新生成。");
    assert.equal(presentation.showResult, false);
    assert.equal(presentation.canRetry, true);
    assert.equal(presentation.retryLabel, "重新生成");
});

test("cancelled tasks hide result and retry actions", async () => {
    const { resolveTaskFailurePresentation } = await taskStatusModule;
    const presentation = resolveTaskFailurePresentation({ status: "cancelled" });

    assert.equal(presentation.summaryTitle, "任务已取消");
    assert.equal(presentation.showResult, false);
    assert.equal(presentation.canRetry, false);
    assert.equal(presentation.retryLabel, "");
});

test("only succeeded tasks expose the result section", async () => {
    const { resolveTaskFailurePresentation } = await taskStatusModule;

    assert.equal(resolveTaskFailurePresentation({ status: "succeeded" }).showResult, true);
    for (const status of ["queued", "dispatching", "provider_running", "downloading", "archiving", "retry_queued"]) {
        assert.equal(resolveTaskFailurePresentation({ status }).showResult, false);
    }
});

test("unknown failures use a Chinese fallback and keep raw details out of the summary", async () => {
    const { resolveTaskFailurePresentation } = await taskStatusModule;
    const rawJson = '{"error":{"message":"provider secret","request_id":"request-1"}}';
    const presentation = resolveTaskFailurePresentation({
        errorCode: "custom-provider-error",
        errorMessage: rawJson,
        status: "failed",
    });

    assert.equal(presentation.rootCauseCode, "custom-provider-error");
    assert.equal(presentation.rootCauseMessage, rawJson);
    assert.equal(presentation.summaryMessage, "生成失败，请检查尝试记录。");
    assert.equal(presentation.summaryMessage.includes("{"), false);
    assert.equal(presentation.summaryMessage.includes("provider secret"), false);
    assert.equal(presentation.canRetry, false);
});

test("uses the task-level error when attempts do not contain a concrete cause", async () => {
    const { resolveTaskFailurePresentation } = await taskStatusModule;
    const presentation = resolveTaskFailurePresentation(
        {
            errorCode: "generation-input-sensitive",
            errorMessage: "input new_sensitive",
            status: "failed",
        },
        [],
    );

    assert.equal(presentation.rootCauseCode, "generation-input-sensitive");
    assert.equal(presentation.summaryMessage, "输入内容被官方服务判定为敏感，请修改提示词或输入素材后重新生成。");
    assert.equal(presentation.canRetry, false);
    assert.deepEqual(presentation.diagnosticCodes, ["generation-input-sensitive"]);
});

test("an exhausted task without concrete attempts falls back to the generic failure message", async () => {
    const { resolveTaskFailurePresentation } = await taskStatusModule;
    const presentation = resolveTaskFailurePresentation(
        {
            errorCode: "generation-attempts-exhausted",
            errorMessage: "任务尝试次数已达上限。",
            status: "failed",
        },
        [],
    );

    assert.equal(presentation.rootCauseCode, "generation-attempts-exhausted");
    assert.equal(presentation.summaryMessage, "生成失败，请检查尝试记录。");
    assert.equal(presentation.canRetry, false);
});

test("skips an exhausted attempt code and uses the earlier concrete error", async () => {
    const { resolveTaskFailurePresentation } = await taskStatusModule;
    const presentation = resolveTaskFailurePresentation(
        {
            errorCode: "generation-attempts-exhausted",
            errorMessage: "任务尝试次数已达上限。",
            status: "failed",
        },
        [
            { errorCode: "503", errorMessage: "供应商接口返回 HTTP 503。" },
            {
                errorCode: "generation-attempts-exhausted",
                errorMessage: "任务尝试次数已达上限。",
            },
        ],
    );

    assert.equal(presentation.rootCauseCode, "503");
    assert.equal(presentation.summaryMessage, "供应商暂时不可用，可稍后重新生成。");
});

test("does not offer retry after the attempt budget is exhausted", async () => {
    const { resolveTaskFailurePresentation } = await taskStatusModule;
    const presentation = resolveTaskFailurePresentation(
        {
            errorCode: "generation-attempts-exhausted",
            errorMessage: "任务尝试次数已达上限。",
            status: "failed",
        },
        [
            { errorCode: "503", errorMessage: "供应商接口返回 HTTP 503。" },
            { errorCode: "503", errorMessage: "供应商接口返回 HTTP 503。" },
            { errorCode: "503", errorMessage: "供应商接口返回 HTTP 503。" },
        ],
    );

    assert.equal(presentation.summaryMessage, "供应商暂时不可用，可稍后重新生成。");
    assert.equal(presentation.canRetry, false);
    assert.equal(presentation.retryLabel, "尝试次数已达上限，请重新创建任务");
});

test("only backend-supported active stages are cancellable", async () => {
    const { isGenerationTaskCancellable } = await taskStatusModule;

    for (const status of ["queued", "retry_queued", "dispatching", "provider_running"]) {
        assert.equal(isGenerationTaskCancellable(status), true);
    }
    for (const status of ["succeeded", "failed", "cancelled", "downloading", "archiving", undefined, null]) {
        assert.equal(isGenerationTaskCancellable(status), false);
    }
});

test("provider cancel failure is presented as local cancellation", async () => {
    const { generationTaskCancelNotice } = await taskStatusModule;

    assert.deepEqual(
        generationTaskCancelNotice({ errorCode: "generation-provider-cancel-failed", status: "cancelled" }),
        { message: "已取消本地任务，供应商侧可能稍后停止。", tone: "warning" },
    );
    assert.deepEqual(
        generationTaskCancelNotice({
            errorCode: "ai-provider-request-http-error",
            errorMessage: "供应商取消失败，任务已本地取消。",
            status: "cancelled",
        }),
        { message: "已取消本地任务，供应商侧可能稍后停止。", tone: "warning" },
    );
    assert.deepEqual(generationTaskCancelNotice({ status: "cancelled" }), {
        message: "已提交取消请求。",
        tone: "success",
    });
});
