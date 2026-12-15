export type GenerationStatusTheme = "danger" | "default" | "primary" | "success" | "warning";

// 任务处于未终结阶段时后台需要更高频刷新。
const ACTIVE_TASK_STATUSES = new Set([
    "archiving",
    "dispatching",
    "downloading",
    "provider_running",
    "queued",
    "retry_queued",
]);

// 取消集合与后端 GenerationTasks.CANCELLABLE 保持一致，不把下载或归档阶段纳入。
const CANCELLABLE_TASK_STATUSES = new Set(["queued", "retry_queued", "dispatching", "provider_running"]);

// 进度来自真实任务阶段，用于前台展示可核对的阶段值而非供应商百分比。
const TASK_PROGRESS: Record<string, number> = {
    archiving: 90,
    cancelled: 100,
    dispatching: 25,
    downloading: 75,
    failed: 100,
    provider_running: 50,
    queued: 10,
    retry_queued: 10,
    succeeded: 100,
};

// 任务状态覆盖排队、分发、执行、归档和终态，未知值回退原文。
const TASK_STATUS_LABELS: Record<string, string> = {
    archiving: "归档中",
    cancelled: "已取消",
    dispatching: "分发中",
    downloading: "下载中",
    failed: "失败",
    provider_running: "供应商运行中",
    queued: "排队中",
    retry_queued: "重试排队",
    succeeded: "成功",
};

// 尝试状态只反映单次供应商调用阶段，不等同于整个任务状态。
const ATTEMPT_STATUS_LABELS: Record<string, string> = {
    cancelled: "已取消",
    failed: "失败",
    requesting: "请求中",
    running: "运行中",
    submitted: "已提交",
    succeeded: "成功",
};

// 登记状态说明归档文件与逻辑资产的对应进度。
const REGISTRATION_STATE_LABELS: Record<string, string> = {
    "not-archived": "未归档",
    registered: "已登记",
    "registration-pending": "登记待完成",
};

// 常见生成错误码转换成中文，未知错误码保留原文供排查。
const TASK_ERROR_LABELS: Record<string, string> = {
    "1026": "输入含敏感词",
    "agent-input-sensitive": "输入含敏感词",
    "generation-attempts-exhausted": "多次尝试仍失败",
    "generation-input-asset-url-unavailable": "输入素材地址不可用",
    "generation-input-sensitive": "输入含敏感词",
    "generation-provider-authentication-failed": "官方服务认证失败",
    "generation-provider-model-not-found": "模型不可用",
    "generation-provider-rate-limited": "供应商繁忙",
    "generation-provider-request-invalid": "请求参数或内容被拒绝",
    "generation-provider-request-failed": "供应商请求失败",
    "generation-provider-timeout": "官方服务超时",
    "generation-provider-unavailable": "官方服务暂时不可用",
    "generation-task-failed": "生成失败",
    "storage-endpoint-forbidden": "存储地址不可用",
};

const SENSITIVE_ERROR_CODES = new Set([
    "1026",
    "agent-input-sensitive",
    "content_filter",
    "content_filtered",
    "generation-input-sensitive",
]);

const SENSITIVE_ERROR_HINTS = [
    "new_sensitive",
    "input text sensitive",
    "input_sensitive",
    "input_sensitive_type",
    "content_filter",
    "敏感词",
    "敏感内容",
];

const TEMPORARY_ERROR_CODES = new Set([
    "429",
    "500",
    "502",
    "503",
    "504",
    "generation-attempts-exhausted",
    "generation-provider-rate-limited",
    "generation-provider-request-failed",
    "generation-provider-status-unavailable",
    "generation-provider-timeout",
    "generation-provider-unavailable",
]);

const AUTHENTICATION_ERROR_CODES = new Set(["401", "403", "generation-provider-authentication-failed"]);

const MODEL_NOT_FOUND_ERROR_CODES = new Set(["404", "generation-provider-model-not-found"]);

const INVALID_REQUEST_ERROR_CODES = new Set([
    "400",
    "422",
    "ai-provider-request-invalid",
    "generation-provider-request-invalid",
]);

const ATTEMPTS_EXHAUSTED_CODE = "generation-attempts-exhausted";
export const GENERATION_PROVIDER_CANCEL_FAILED_CODE = "generation-provider-cancel-failed";

const GENERATION_TASK_MAX_ATTEMPTS = 3;

export const GENERATION_SENSITIVE_MESSAGE =
    "你输入的提示词或素材包含敏感内容，请修改提示词或更换输入素材后重新创建生成任务。";

type GenerationTaskFailureRootCauseKind =
    "asset" | "authentication" | "invalid" | "model" | "sensitive" | "temporary" | "unknown";

export type GenerationTaskFailurePresentation = {
    canRetry: boolean;
    diagnosticCodes: string[];
    retryLabel: string;
    rootCauseCode?: string;
    rootCauseMessage?: string;
    showResult: boolean;
    summaryMessage: string;
    summaryTitle: string;
};

type FailureTaskLike = {
    errorCode?: string | null;
    errorMessage?: string | null;
    status?: string | null;
};

type FailureAttemptLike = {
    errorCode?: string | null;
    errorMessage?: string | null;
};

const INPUT_ASSET_URL_UNAVAILABLE_CODE = "generation-input-asset-url-unavailable";

export const GENERATION_INPUT_ASSET_URL_MESSAGE =
    "输入素材无法生成官方服务可访问的地址，请检查素材是否有效、站点地址是否为公网 HTTP(S) 地址，以及存储策略是否支持官方拉取。";

const FAILURE_ROOT_CAUSE_SENSITIVE_MESSAGE = "输入内容被官方服务判定为敏感，请修改提示词或输入素材后重新生成。";

const FAILURE_ROOT_CAUSE_ASSET_MESSAGE = "输入素材地址不可用，请检查素材、站点公网地址和存储策略后重试。";

const FAILURE_ROOT_CAUSE_TEMPORARY_MESSAGE = "供应商暂时不可用，可稍后重新生成。";

const FAILURE_ROOT_CAUSE_UNKNOWN_MESSAGE = "生成失败，请检查尝试记录。";

// 媒体类型与操作码统一转中文，未知值回退原文供排查。
const MEDIA_TYPE_LABELS: Record<string, string> = {
    audio: "音频",
    image: "图片",
    video: "视频",
};

const TASK_OPERATION_LABELS: Record<string, string> = {
    continue: "视频续写",
    edit: "视频编辑",
    frame: "首尾帧",
    motion: "动作迁移",
    reference: "参考生视频",
    speech: "语音合成",
};

// 保证列表和详情使用一致的中文状态文案。
export function generationTaskStatusLabel(status?: string | null): string {
    return status ? (TASK_STATUS_LABELS[status] ?? status) : "未知";
}

// 列表和详情共用同一份错误码中文文案。
export function generationTaskErrorLabel(code?: string | null): string {
    return code ? (TASK_ERROR_LABELS[code] ?? code) : "";
}

// 供应商敏感词拦截统一成可操作的提示，避免把原始错误直接暴露给用户。
export function isGenerationTaskSensitiveError(code?: string | null, message?: string | null): boolean {
    const normalizedCode = code?.trim().toLowerCase();

    if (normalizedCode && SENSITIVE_ERROR_CODES.has(normalizedCode)) {
        return true;
    }

    const normalizedMessage = message?.trim().toLowerCase();

    return Boolean(normalizedMessage && SENSITIVE_ERROR_HINTS.some((hint) => normalizedMessage.includes(hint)));
}

// 敏感失败不允许原样重试；预检 warning 不属于官方确认错误，不参与该判断。
export function canRetryGenerationTask(
    code?: string | null,
    message?: string | null,
    attempts?: readonly { errorCode?: string | null; errorMessage?: string | null }[] | null,
): boolean {
    return resolveTaskFailurePresentation({ errorCode: code, errorMessage: message, status: "failed" }, attempts ?? [])
        .canRetry;
}

// 详情的主错误只取具体根因，attempts-exhausted 仅保留为尝试汇总。
export function resolveTaskFailurePresentation(
    task: FailureTaskLike,
    attempts: readonly FailureAttemptLike[] = [],
): GenerationTaskFailurePresentation {
    const status = task.status?.trim();
    const diagnosticCodes = uniqueCodes([task.errorCode, ...attempts.map((attempt) => attempt.errorCode)]);
    const showResult = status === "succeeded";

    if (status === "cancelled") {
        return {
            canRetry: false,
            diagnosticCodes,
            retryLabel: "",
            showResult: false,
            summaryMessage: "任务已取消，未生成可用结果。",
            summaryTitle: "任务已取消",
        };
    }

    if (status === "succeeded") {
        return {
            canRetry: false,
            diagnosticCodes,
            retryLabel: "",
            showResult,
            summaryMessage: "",
            summaryTitle: "生成成功",
        };
    }

    if (status !== "failed") {
        return {
            canRetry: false,
            diagnosticCodes,
            retryLabel: "",
            showResult: false,
            summaryMessage: "任务正在处理中，请稍候。",
            summaryTitle: "任务处理中",
        };
    }

    const rootCause = resolveFailureRootCause(task, attempts);
    const rootCauseKind = failureRootCauseKind(rootCause.code, rootCause.message);
    const retryBudgetExhausted =
        normalizedCode(task.errorCode) === ATTEMPTS_EXHAUSTED_CODE || attempts.length >= GENERATION_TASK_MAX_ATTEMPTS;
    const retryableRootCause = rootCauseKind === "asset" || rootCauseKind === "temporary";
    const canRetry = retryableRootCause && !retryBudgetExhausted;

    return {
        canRetry,
        diagnosticCodes,
        retryLabel:
            retryableRootCause && retryBudgetExhausted
                ? "尝试次数已达上限，请重新创建任务"
                : failureRetryLabel(rootCauseKind),
        rootCauseCode: rootCause.code,
        rootCauseMessage: rootCause.message,
        showResult: false,
        summaryMessage: failureRootCauseMessage(rootCauseKind),
        summaryTitle: "生成失败",
    };
}

function resolveFailureRootCause(
    task: FailureTaskLike,
    attempts: readonly FailureAttemptLike[],
): { code?: string; message?: string } {
    const taskCode = normalizedCode(task.errorCode);
    const taskHasConcreteError = Boolean(taskCode && taskCode !== ATTEMPTS_EXHAUSTED_CODE);

    if (taskHasConcreteError) {
        return { code: task.errorCode?.trim() || undefined, message: task.errorMessage?.trim() || undefined };
    }

    const candidates = [...attempts]
        .reverse()
        .map((attempt) => ({
            code: attempt.errorCode?.trim() || undefined,
            message: attempt.errorMessage?.trim() || undefined,
        }))
        .filter(
            (candidate) =>
                Boolean(candidate.code || candidate.message) &&
                normalizedCode(candidate.code) !== ATTEMPTS_EXHAUSTED_CODE,
        );

    const specific = candidates.find((candidate) =>
        ["sensitive", "asset", "authentication", "invalid", "model"].includes(
            failureRootCauseKind(candidate.code, candidate.message),
        ),
    );

    if (specific) {
        return specific;
    }
    if (candidates[0]) {
        return candidates[0];
    }

    return { code: task.errorCode?.trim() || undefined, message: task.errorMessage?.trim() || undefined };
}

function failureRootCauseKind(code?: string | null, message?: string | null): GenerationTaskFailureRootCauseKind {
    if (isGenerationTaskSensitiveError(code, message)) {
        return "sensitive";
    }

    const normalized = normalizedCode(code);

    if (normalized === INPUT_ASSET_URL_UNAVAILABLE_CODE) {
        return "asset";
    }
    if (AUTHENTICATION_ERROR_CODES.has(normalized)) {
        return "authentication";
    }
    if (MODEL_NOT_FOUND_ERROR_CODES.has(normalized)) {
        return "model";
    }
    if (INVALID_REQUEST_ERROR_CODES.has(normalized)) {
        return "invalid";
    }
    if (normalized && normalized !== ATTEMPTS_EXHAUSTED_CODE && TEMPORARY_ERROR_CODES.has(normalized)) {
        return "temporary";
    }

    const normalizedMessage = message?.trim().toLowerCase() ?? "";

    if (
        normalizedMessage &&
        [
            "timeout",
            "timed out",
            "超时",
            "temporarily unavailable",
            "429",
            "http 500",
            "http 502",
            "http 503",
            "http 504",
        ].some((hint) => normalizedMessage.includes(hint))
    ) {
        return "temporary";
    }

    return "unknown";
}

function failureRootCauseMessage(kind: GenerationTaskFailureRootCauseKind): string {
    if (kind === "sensitive") {
        return FAILURE_ROOT_CAUSE_SENSITIVE_MESSAGE;
    }
    if (kind === "asset") {
        return FAILURE_ROOT_CAUSE_ASSET_MESSAGE;
    }
    if (kind === "temporary") {
        return FAILURE_ROOT_CAUSE_TEMPORARY_MESSAGE;
    }
    if (kind === "authentication") {
        return "官方服务认证失败，请联系管理员检查渠道凭据。";
    }
    if (kind === "model") {
        return "当前模型不可用，请更换模型后重新生成。";
    }
    if (kind === "invalid") {
        return "官方服务拒绝了请求参数或内容，请修改后重新生成。";
    }

    return FAILURE_ROOT_CAUSE_UNKNOWN_MESSAGE;
}

function failureRetryLabel(kind: GenerationTaskFailureRootCauseKind): string {
    if (kind === "sensitive") {
        return "修改提示词后重新生成";
    }
    if (kind === "asset") {
        return "检查素材/站点/存储配置后重试";
    }
    if (kind === "temporary") {
        return "重新生成";
    }
    if (kind === "authentication") {
        return "联系管理员检查渠道后重新创建";
    }
    if (kind === "model") {
        return "更换模型后重新生成";
    }
    if (kind === "invalid") {
        return "修改参数或内容后重新生成";
    }

    return "检查尝试记录后重新生成";
}

function uniqueCodes(codes: readonly (string | null | undefined)[]): string[] {
    return [...new Set(codes.map((code) => code?.trim()).filter((code): code is string => Boolean(code)))];
}

function normalizedCode(code?: string | null): string {
    return code?.trim().toLowerCase() || "";
}

// 任务可能只保留尝试次数耗尽的摘要错误，尝试记录里的敏感词错误同样需要转成友好文案。
export function generationTaskErrorMessage(
    code?: string | null,
    message?: string | null,
    attempts?: readonly { errorCode?: string | null; errorMessage?: string | null }[] | null,
): string {
    if (code?.trim() === INPUT_ASSET_URL_UNAVAILABLE_CODE) {
        return GENERATION_INPUT_ASSET_URL_MESSAGE;
    }
    if (isGenerationTaskSensitiveError(code, message)) {
        return GENERATION_SENSITIVE_MESSAGE;
    }
    for (const attempt of attempts ?? []) {
        if (isGenerationTaskSensitiveError(attempt.errorCode, attempt.errorMessage)) {
            return GENERATION_SENSITIVE_MESSAGE;
        }
    }

    return message?.trim() || "生成失败，请稍后重试。";
}

export function generationTaskMediaTypeLabel(mediaType?: string | null): string {
    return mediaType ? (MEDIA_TYPE_LABELS[mediaType] ?? mediaType) : "未知";
}

// 文生操作依赖媒体类型才能给出业务口径的生成方式。
export function generationTaskOperationLabel(operation?: string | null, mediaType?: string | null): string {
    if (!operation) {
        return "未知";
    }
    if (operation === "text") {
        return mediaType === "video" ? "文生视频" : "文生图";
    }

    return TASK_OPERATION_LABELS[operation] ?? operation;
}

// 让任务状态在列表和详情中保持相同的颜色语义。
export function generationTaskStatusTheme(status?: string | null): GenerationStatusTheme {
    if (status === "failed" || status === "cancelled") {
        return "danger";
    }
    if (status === "succeeded") {
        return "success";
    }
    if (status === "retry_queued") {
        return "warning";
    }
    if (status === "queued" || !status) {
        return "default";
    }

    return "primary";
}

// 用同一份状态集合驱动前后台轮询判断。
export function isActiveGenerationTaskStatus(status?: string | null): boolean {
    return ACTIVE_TASK_STATUSES.has(status ?? "");
}

export function isGenerationTaskCancellable(status?: string | null): boolean {
    return CANCELLABLE_TASK_STATUSES.has(status ?? "");
}

export type GenerationTaskCancelNotice = {
    message: string;
    tone: "success" | "warning";
};

export function generationTaskCancelNotice(task?: {
    errorCode?: string | null;
    errorMessage?: string | null;
    status?: string | null;
}): GenerationTaskCancelNotice {
    const providerCancelFailed =
        task?.status === "cancelled" &&
        (task.errorCode?.trim() === GENERATION_PROVIDER_CANCEL_FAILED_CODE || Boolean(task.errorMessage?.trim()));

    if (providerCancelFailed) {
        return { message: "已取消本地任务，供应商侧可能稍后停止。", tone: "warning" };
    }

    return { message: "已提交取消请求。", tone: "success" };
}

// 未知状态返回 0，界面据此不展示虚假进度。
export function generationTaskProgress(status?: string | null): number {
    return TASK_PROGRESS[status ?? ""] ?? 0;
}

// 保证尝试记录的状态文案与任务状态一致。
export function generationTaskAttemptStatusLabel(status?: string | null): string {
    return status ? (ATTEMPT_STATUS_LABELS[status] ?? status) : "未知";
}

// 让尝试状态在任务详情中保持相同的颜色语义。
export function generationTaskAttemptStatusTheme(status?: string | null): GenerationStatusTheme {
    if (status === "failed" || status === "cancelled") {
        return "danger";
    }
    if (status === "succeeded") {
        return "success";
    }
    if (!status) {
        return "default";
    }

    return "primary";
}

// 向运营说明生成结果是否已登记为资产。
export function generationTaskRegistrationStateLabel(state?: string | null): string {
    return state ? (REGISTRATION_STATE_LABELS[state] ?? state) : "未知";
}
