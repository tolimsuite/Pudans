import { useMemo } from "react";

import {
    type AiCreationCatalog,
    type AiCreationMediaMode,
    type GenerationTaskResultView,
    type GenerationTaskStatusView,
    type GenerationTaskSummary,
    axiosInstance,
} from "@pudans-dev/api-client";
import { useInfiniteQuery, useQuery } from "@tanstack/react-query";

import { csrfHeaders } from "@/modules/_auth/composables/_auth-login";
import { CREATION_CATALOG_QUERY_KEY } from "@/modules/_workspace/_console/modules/dans/composables/_query-keys";
import { useGenerationSensitiveNotice } from "@/modules/_workspace/_console/modules/dans/creation-tasks/composables/_task-notice";
import { isActiveGenerationTaskStatus } from "@/modules/_workspace/_console/modules/dans/creation-tasks/composables/_task-status";
import type { PromptRiskCheckInput, PromptRiskCheckResult } from "@/modules/_workspace/_index/composables/_prompt-risk";

import { uploadWorkspaceAssets } from "../../../composables/_workspace-assets";
import { GENERATION_TASKS_QUERY_ROOT, useGenerationTaskEvents } from "./_generation-events";

const API_ROOT = "/apis/api.pudans.tolim.cn/v1alpha1";
const CREATION_UPLOAD_MODULE = "creation";
const SUPPORTED_OPERATIONS = new Set([
    "text",
    "reference",
    "frame",
    "edit",
    "motion",
    "continue",
    "upscale",
    "watermark",
    "lip_sync",
    "sound_effect",
    "depth_map",
    "speech",
]);

export { CREATION_CATALOG_QUERY_KEY };
export const CREATION_TASKS_QUERY_KEY = GENERATION_TASKS_QUERY_ROOT;

export function isActiveGenerationTask(task: GenerationTaskSummary): boolean {
    return isActiveGenerationTaskStatus(task.status);
}

export type GenerationAspectRatio = {
    width: number;
    height: number;
};

function parseGenerationAspectRatio(value: unknown): GenerationAspectRatio | undefined {
    if (typeof value !== "string") {
        return undefined;
    }

    const [width, height] = value.split(":").map((part) => Number(part.trim()));

    if (!Number.isFinite(width) || !Number.isFinite(height) || width <= 0 || height <= 0) {
        return undefined;
    }

    return { width, height };
}

export function resolveGenerationAspectRatio(
    settings: Record<string, object> | undefined,
    mediaType: string | undefined,
): GenerationAspectRatio {
    return (
        parseGenerationAspectRatio(settings?.ratio) ??
        (mediaType === "image" ? { width: 3, height: 4 } : { width: 16, height: 9 })
    );
}

type GenerationTaskPage = {
    items?: GenerationTaskSummary[];
    nextCursor?: string | null;
};

function flattenTaskPages(data: { pages?: readonly GenerationTaskPage[] } | undefined): GenerationTaskSummary[] {
    return data?.pages?.flatMap((page) => page.items ?? []) ?? [];
}

// 活跃任务由 SSE 驱动，30 秒轮询只用于断流兜底。
export function useCreationTasks(limit = 24, enabled = true) {
    const query = useInfiniteQuery({
        enabled,
        initialPageParam: null as string | null,
        queryFn: ({ pageParam }) => listGenerationTaskPage(limit, undefined, pageParam),
        getNextPageParam: (lastPage) => lastPage.nextCursor ?? null,
        queryKey: [...CREATION_TASKS_QUERY_KEY, limit],
        refetchInterval: (query) => {
            const tasks = flattenTaskPages(query.state.data);

            return tasks.some((task) => isActiveGenerationTask(task)) ? 30_000 : false;
        },
    });
    const tasks = useMemo(() => flattenTaskPages(query.data), [query.data]);

    useGenerationTaskEvents(tasks);
    useGenerationSensitiveNotice(tasks);

    return { query, tasks };
}

export type CreationSettingValues = {
    audioEnabled: boolean;
    audioSettings: {
        backgroundPrompt?: string;
        language?: string;
        speed: number;
        voiceId?: string;
        volume: number;
    };
    frameRole?: "first" | "last";
    mediaMode: "audio" | "image" | "video";
    multiCamera: boolean;
    operation: string;
    parameterKeys: readonly string[];
    provider?: string;
    quantity: number;
    settings: {
        background: string;
        duration: number;
        previewMode: boolean;
        ratio: string;
        resolution: string;
        size?: string;
    };
};

export type CreationGenerationRequest = {
    files: File[];
    mediaMode: "audio" | "image" | "video";
    modelId: string;
    operation: string;
    prompt: string;
    sessionId?: string;
    settings: Record<string, unknown>;
};
// 服务端一次返回全部创作模式，前端不再按 12 个 operation 发请求。
export async function getCreationCatalog(): Promise<AiCreationCatalog> {
    const response = await axiosInstance.get<AiCreationCatalog>(`${API_ROOT}/catalogs/-/creation`);

    return { mediaModes: response.data.mediaModes ?? [] };
}

export async function checkPromptRisk(
    input: PromptRiskCheckInput,
    signal?: AbortSignal,
): Promise<PromptRiskCheckResult> {
    const response = await axiosInstance.post<PromptRiskCheckResult>(
        `${API_ROOT}/generationtasks/-/prompt-check`,
        input,
        { headers: csrfHeaders(), signal },
    );

    return response.data;
}

export async function listGenerationTasks(limit = 8, sessionId?: string): Promise<GenerationTaskSummary[]> {
    const page = await listGenerationTaskPage(limit, sessionId);

    return page.items ?? [];
}

async function listGenerationTaskPage(
    limit = 8,
    sessionId?: string,
    before?: string | null,
): Promise<GenerationTaskPage> {
    const response = await axiosInstance.get<GenerationTaskPage>(`${API_ROOT}/generationtasks/-/mine`, {
        params: { limit, sessionId, before: before ?? undefined },
    });

    return response.data;
}

// 会话历史按会话拉取生成任务，未终结任务保持轮询。
export function useSessionGenerationTasks(sessionId: string | null) {
    const query = useQuery({
        enabled: Boolean(sessionId),
        queryFn: () => listGenerationTasks(100, sessionId ?? undefined),
        queryKey: [...CREATION_TASKS_QUERY_KEY, "session", sessionId],
        refetchInterval: (query) => {
            const tasks = query.state.data ?? [];

            return tasks.some((task) => isActiveGenerationTask(task)) ? 30_000 : false;
        },
    });
    useGenerationTaskEvents(query.data ?? []);
    useGenerationSensitiveNotice(query.data ?? []);

    return query;
}

export async function getGenerationTaskResults(taskIds: readonly string[]): Promise<GenerationTaskResultView[]> {
    const ids = [...new Set(taskIds.filter(Boolean))];

    if (ids.length === 0) {
        return [];
    }

    const response = await axiosInstance.get<GenerationTaskResultView[]>(`${API_ROOT}/generationtasks/-/results`, {
        params: { ids: ids.join(",") },
    });

    return Array.isArray(response.data) ? response.data : [];
}

export async function getGenerationTaskResult(taskId: string): Promise<GenerationTaskResultView> {
    return (
        await axiosInstance.get<GenerationTaskResultView>(
            `${API_ROOT}/generationtasks/${encodeURIComponent(taskId)}/result`,
        )
    ).data;
}

export async function getGenerationTaskStatus(taskId: string): Promise<GenerationTaskStatusView> {
    return (
        await axiosInstance.get<GenerationTaskStatusView>(
            `${API_ROOT}/generationtasks/${encodeURIComponent(taskId)}/status`,
        )
    ).data;
}

export async function retryGenerationTask(taskId: string): Promise<GenerationTaskSummary> {
    return (
        await axiosInstance.post<GenerationTaskSummary>(
            `${API_ROOT}/generationtasks/${encodeURIComponent(taskId)}/-/retry`,
            undefined,
            { headers: csrfHeaders() },
        )
    ).data;
}

export type PublishGeneratedWorkInput = {
    generationTaskId: string;
    resultAssetId: string;
    title?: string;
    description?: string;
    categoryKey?: string;
    tags?: string[];
};

export type PublishedGeneratedWork = { id: string };

export async function selfPublishGeneratedWork(input: PublishGeneratedWorkInput): Promise<PublishedGeneratedWork> {
    const response = await axiosInstance.post<PublishedGeneratedWork>(`${API_ROOT}/works/-/self-publish`, input, {
        headers: csrfHeaders(),
    });

    return response.data;
}

export function resolveCreationOperation(
    mode: AiCreationMediaMode | undefined,
    toolMode: string,
    hasInput: boolean,
    modelSupportedModes?: readonly string[],
): string | null {
    if (!mode) {
        return null;
    }
    const supported = new Set((mode.operations ?? []).flatMap((item) => (item.key ? [item.key] : [])));

    if (mode.id === "audio") {
        if (toolMode !== "default" || hasInput) {
            return null;
        }
        if (modelSupportedModes?.length && !modelSupportedModes.includes("speech")) {
            return null;
        }

        return supported.size === 0 || supported.has("speech") ? "speech" : null;
    }
    if (toolMode !== "default" && !SUPPORTED_OPERATIONS.has(toolMode)) {
        return null;
    }

    const defaultOperation = mode.id === "image" ? (hasInput ? "edit" : "text") : hasInput ? "reference" : "text";
    const textWithInput = toolMode === "text" && hasInput;
    const operation = toolMode === "default" || textWithInput ? defaultOperation : toolMode;
    if (modelSupportedModes?.length && !modelSupportedModes.includes(operation)) {
        return null;
    }

    return supported.size === 0 || supported.has(operation) ? operation : null;
}

export function creationSettings(input: CreationSettingValues): Record<string, unknown> {
    const allowed = new Set(input.parameterKeys);
    const settings: Record<string, unknown> = {};
    const put = (key: string, value: unknown) => {
        if (allowed.has(key) && value !== undefined && value !== null) {
            settings[key] = value;
        }
    };

    const resolution = input.settings.resolution.trim();
    const size = input.settings.size?.trim() || resolution;

    if (size) {
        put("size", normalizePixelSize(size));
    }
    if (resolution) {
        put("resolution", input.settings.resolution);
    }
    if (input.operation === "frame") {
        put("ratio", "adaptive");
        put("frameRole", input.frameRole === "last" ? "last" : undefined);
    } else if (input.settings.ratio) {
        put("ratio", creationRatio(input.operation, input.settings.ratio, input.provider));
    }
    put("duration", input.settings.duration);
    put("background", input.settings.background);
    put("previewMode", input.settings.previewMode);
    put("multiCamera", input.multiCamera);
    put("quantity", input.quantity);
    if (allowed.has("audio")) {
        settings.audio = input.audioEnabled;
    }
    if (input.mediaMode !== "audio" && input.audioEnabled) {
        put("audioSpeed", input.audioSettings.speed);
        put("audioVolume", input.audioSettings.volume);
    }
    if (input.mediaMode === "audio") {
        const voiceId = input.audioSettings.voiceId?.trim();
        const language = speechLanguage(input.audioSettings.language);
        const instruction = input.audioSettings.backgroundPrompt?.trim();

        if (voiceId) {
            put("voiceId", voiceId);
        }
        put("format", "wav");
        put("rate", input.audioSettings.speed);
        put("volume", input.audioSettings.volume);
        if (language) {
            put("language", language);
        }
        if (instruction) {
            put("instruction", instruction);
        }
    }

    return settings;
}

// 界面使用 BCP-47，语音接口只接收短语种代码。
function speechLanguage(language: string | undefined): string | undefined {
    const normalized = language?.trim().toLowerCase();

    return normalized ? normalized.split("-")[0] || undefined : undefined;
}

// MiniMax 文生视频不接受自适应比例，其他模型保留调用方选择。
function creationRatio(operation: string, ratio: string, provider?: string): string {
    return operation === "text" && ratio === "adaptive" && provider?.trim().toLowerCase() === "minimax"
        ? "16:9"
        : ratio;
}

function normalizePixelSize(value: string): string {
    return value.trim().replace(/[xX×]/g, "*");
}

export async function startCreationGeneration(request: CreationGenerationRequest): Promise<GenerationTaskSummary> {
    const inputAssetIds = await uploadWorkspaceAssets(request.files, {
        module: CREATION_UPLOAD_MODULE,
        source: "creation",
    });
    const response = await axiosInstance.post<GenerationTaskSummary>(
        `${API_ROOT}/generationtasks/-/start`,
        {
            inputAssetIds,
            mediaType: request.mediaMode,
            modelId: request.modelId,
            operation: request.operation,
            prompt: request.prompt,
            sessionId: request.sessionId,
            settings: request.settings,
        },
        {
            headers: {
                "Idempotency-Key": crypto.randomUUID(),
                ...csrfHeaders(),
            },
        },
    );

    if (!response.data.id) {
        throw new Error("生成任务响应缺少任务标识。");
    }

    return response.data;
}
