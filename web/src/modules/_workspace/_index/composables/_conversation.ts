import {
    type AgentMessagePage,
    type AgentProject,
    type AgentProjectCreateRequest,
    type AgentRun,
    type AgentRunEvent,
    type AgentRunStartRequest,
    type AgentSession,
    type AgentSessionCreateRequest,
    type AgentSessionSummary,
    type AgentSessionUpdateRequest,
    type Asset,
    apiClient,
    axiosInstance,
} from "@pudans-dev/api-client";
import type { QueryClient } from "@tanstack/react-query";

import { csrfHeaders } from "@/modules/_auth/composables/_auth-login";
import { createStorageFileDownloadUrl } from "@/modules/_workspace/_console/composables/_storage";

import { readServerSentEvents, serverSentEventErrorDetail, serverSentEventHeaders } from "./_sse";
import { uploadWorkspaceAssets } from "./_workspace-assets";

const API_ROOT = "/apis/api.pudans.tolim.cn/v1alpha1";
const CONVERSATION_UPLOAD_MODULE = "agent";
export const CONVERSATION_DEFAULT_TEMPERATURE = 0.7;
export const CONVERSATION_DEFAULT_MAX_OUTPUT_TOKENS = 4096;

const CONVERSATION_QUERY_ROOT = ["index", "conversation"] as const;
export const CONVERSATION_PROJECTS_QUERY_KEY = [...CONVERSATION_QUERY_ROOT, "projects"] as const;
export const CONVERSATION_SESSIONS_QUERY_KEY = [...CONVERSATION_QUERY_ROOT, "sessions"] as const;
export const CONVERSATION_SUMMARY_QUERY_KEY = [...CONVERSATION_QUERY_ROOT, "summary"] as const;

export type ConversationProject = AgentProject & { id: string };

export type ConversationSession = AgentSession & { id: string; pinnedAt?: string | null };

type ConversationSessionBatchDeleteItem = {
    code?: string | null;
    deleted: boolean;
    message?: string | null;
    sessionId: string;
};

export type ConversationSessionBatchDeleteResult = {
    items: ConversationSessionBatchDeleteItem[];
};

export type ConversationMessagePage = AgentMessagePage;

type ConversationContextPartKind = "attachments" | "history" | "summary" | "system" | "tools";

type ConversationContextPart = {
    items: number;
    kind: ConversationContextPartKind;
    tokens: number;
};

export type ConversationContextView = {
    contextWindow?: number | null;
    lastRunId?: string | null;
    modelId?: string | null;
    modelName?: string | null;
    parts: ConversationContextPart[];
    ratio: number;
    usedTokens: number;
};

export type ConversationAssetView = {
    asset: Asset;
    ancestors: Asset[];
};

// 删除会话内的一条消息。
export async function deleteConversationMessage(sessionId: string, messageId: string): Promise<void> {
    await axiosInstance.delete(
        `${API_ROOT}/agentsessions/${encodeURIComponent(sessionId)}/messages/${encodeURIComponent(messageId)}`,
        { headers: csrfHeaders() },
    );
}

export function conversationSessionQueryKey(sessionId: string) {
    return [...CONVERSATION_QUERY_ROOT, "session", sessionId] as const;
}

export function conversationMessagesQueryKey(sessionId: string) {
    return [...CONVERSATION_QUERY_ROOT, "messages", sessionId] as const;
}

export function conversationContextQueryKey(sessionId: string) {
    return [...CONVERSATION_QUERY_ROOT, "context", sessionId] as const;
}

export function conversationAssetQueryKey(assetId: string) {
    return [...CONVERSATION_QUERY_ROOT, "asset", assetId] as const;
}

export function conversationDownloadUrlQueryKey(storageFileId: string) {
    return [...CONVERSATION_QUERY_ROOT, "download-url", storageFileId] as const;
}

export function removeConversationSessionsFromCache(queryClient: QueryClient, sessionIds: readonly string[]): void {
    const removedIds = new Set(sessionIds);

    queryClient.setQueryData<ConversationSession[]>(CONVERSATION_SESSIONS_QUERY_KEY, (current) =>
        current?.filter((session) => !removedIds.has(session.id)),
    );
    for (const sessionId of removedIds) {
        queryClient.removeQueries({ queryKey: conversationSessionQueryKey(sessionId) });
        queryClient.removeQueries({ queryKey: conversationMessagesQueryKey(sessionId) });
    }
}

export async function removeConversationSessionsWithCache(
    queryClient: QueryClient,
    sessionIds: readonly string[],
): Promise<void> {
    removeConversationSessionsFromCache(queryClient, sessionIds);
    await Promise.all([
        queryClient.invalidateQueries({ queryKey: CONVERSATION_SESSIONS_QUERY_KEY }),
        queryClient.invalidateQueries({ queryKey: CONVERSATION_SUMMARY_QUERY_KEY }),
    ]);
}

export async function listMyConversationSessions(limit = 20): Promise<ConversationSession[]> {
    const response = await apiClient.agentSession.listAgentSessions({ params: { limit } });

    return ensureSessions(response.data.items ?? []);
}

export async function listMyConversationProjects(limit = 100): Promise<ConversationProject[]> {
    const response = await apiClient.agentProject.listAgentProjects({ params: { limit } });

    return ensureProjects(response.data.items ?? []);
}

export async function getMyConversationSummary(): Promise<AgentSessionSummary> {
    return (await apiClient.agentSession.summarizeAgentSessions()).data;
}

export async function getConversationSession(sessionId: string): Promise<ConversationSession> {
    const response = await apiClient.agentSession.getAgentSession({ name: sessionId });

    if (!response.data.id) {
        throw new Error("会话响应缺少标识。");
    }

    return response.data as ConversationSession;
}

export async function createConversationProject(input: {
    assetIds?: string[];
    description?: string;
    name: string;
}): Promise<ConversationProject> {
    const request: AgentProjectCreateRequest = {
        assetIds: input.assetIds?.length ? input.assetIds : undefined,
        description: input.description?.trim() || undefined,
        name: input.name.trim() || undefined,
    };
    const response = await apiClient.agentProject.createAgentProject(
        { agentProjectCreateRequest: request },
        { headers: csrfHeaders() },
    );

    if (!response.data.id) {
        throw new Error("创建项目响应缺少标识。");
    }

    return response.data as ConversationProject;
}

export async function createConversationSession(
    title?: string,
    projectId?: string,
    defaultModelId?: string,
): Promise<ConversationSession> {
    const request: AgentSessionCreateRequest = {
        defaultModelId,
        projectId,
        title: title?.trim() || undefined,
    };
    const response = await apiClient.agentSession.createAgentSession(
        { agentSessionCreateRequest: request },
        { headers: csrfHeaders() },
    );

    if (!response.data.id) {
        throw new Error("创建会话响应缺少标识。");
    }

    return response.data as ConversationSession;
}

export async function createProjectConversationSession(
    projectId: string,
    title?: string,
): Promise<ConversationSession> {
    return createConversationSession(title, projectId);
}

async function updateConversationSessionMetadata(
    sessionId: string,
    request: AgentSessionUpdateRequest,
): Promise<ConversationSession> {
    const response = await apiClient.agentSession.updateAgentSessionMetadata(
        {
            name: sessionId,
            agentSessionUpdateRequest: request,
        },
        { headers: csrfHeaders() },
    );

    if (!response.data.id) {
        throw new Error("更新会话响应缺少标识。");
    }

    return response.data as ConversationSession;
}

export async function renameConversationSession(sessionId: string, title: string): Promise<ConversationSession> {
    return updateConversationSessionMetadata(sessionId, { title });
}

export async function updateConversationSessionModel(
    sessionId: string,
    defaultModelId: string,
): Promise<ConversationSession> {
    return updateConversationSessionMetadata(sessionId, { defaultModelId });
}

export async function setConversationSessionPinned(sessionId: string, pinned: boolean): Promise<ConversationSession> {
    const response = await axiosInstance.patch<AgentSession>(
        `${API_ROOT}/agentsessions/${encodeURIComponent(sessionId)}/-/metadata`,
        { pinned },
        { headers: csrfHeaders() },
    );

    if (!response.data.id) {
        throw new Error("更新置顶状态响应缺少标识。");
    }

    return response.data as ConversationSession;
}

export async function deleteConversationSession(sessionId: string): Promise<void> {
    await axiosInstance.delete(`${API_ROOT}/agentsessions/${encodeURIComponent(sessionId)}`, {
        headers: csrfHeaders(),
    });
}

export async function deleteConversationSessionWithCache(queryClient: QueryClient, sessionId: string): Promise<void> {
    await deleteConversationSession(sessionId);
    await removeConversationSessionsWithCache(queryClient, [sessionId]);
}

export async function deleteConversationSessions(
    sessionIds: readonly string[],
): Promise<ConversationSessionBatchDeleteResult> {
    const response = await axiosInstance.post<ConversationSessionBatchDeleteResult>(
        `${API_ROOT}/agentsessions/-/batch-delete`,
        { sessionIds },
        { headers: csrfHeaders() },
    );

    return {
        items: response.data.items ?? [],
    };
}

export async function listConversationMessages(
    sessionId: string,
    options: { before?: string; limit?: number } = {},
): Promise<ConversationMessagePage> {
    const response = await apiClient.agentSession.listAgentSessionMessages(
        { name: sessionId },
        {
            params: {
                before: options.before,
                limit: options.limit ?? 50,
            },
        },
    );

    return response.data;
}

export async function getConversationContext(sessionId: string): Promise<ConversationContextView> {
    return normalizeConversationContext(
        (
            await axiosInstance.get<ConversationContextView>(
                `${API_ROOT}/agentsessions/${encodeURIComponent(sessionId)}/-/context`,
            )
        ).data,
    );
}

export async function compactConversationContext(sessionId: string): Promise<ConversationContextView> {
    return normalizeConversationContext(
        (
            await axiosInstance.post<ConversationContextView>(
                `${API_ROOT}/agentsessions/${encodeURIComponent(sessionId)}/-/compact`,
                undefined,
                { headers: csrfHeaders() },
            )
        ).data,
    );
}

function normalizeConversationContext(value: ConversationContextView): ConversationContextView {
    return {
        ...value,
        parts: value.parts ?? [],
        ratio: typeof value.ratio === "number" ? value.ratio : 0,
        usedTokens: value.usedTokens ?? 0,
    };
}

export async function startConversationRun(input: AgentRunStartRequest): Promise<AgentRun> {
    const request: AgentRunStartRequest = {
        ...input,
        maxOutputTokens: conversationOutputLimit(input.maxOutputTokens),
        temperature: conversationTemperature(input.temperature),
    };
    const response = await apiClient.agentRun.startAgentRun(
        { agentRunStartRequest: request },
        { headers: csrfHeaders() },
    );

    if (!response.data.id) {
        throw new Error("启动运行响应缺少运行标识。");
    }

    return response.data;
}

// 缺少采样温度时下发最低保底值，避免后端按渠道默认高温参数计费。
function conversationTemperature(value: number | undefined): number {
    return typeof value === "number" && Number.isFinite(value)
        ? Math.min(2, Math.max(0, value))
        : CONVERSATION_DEFAULT_TEMPERATURE;
}

// 缺少输出上限时按保底值请求，防止空值放大为模型最大输出。
function conversationOutputLimit(value: number | undefined): number {
    return typeof value === "number" && Number.isFinite(value) && value > 0
        ? Math.floor(value)
        : CONVERSATION_DEFAULT_MAX_OUTPUT_TOKENS;
}

export async function cancelConversationRun(runId: string): Promise<AgentRun> {
    return (await apiClient.agentRun.cancelAgentRun({ name: runId }, { headers: csrfHeaders() })).data;
}

export async function getConversationRunStatus(runId: string): Promise<AgentRun> {
    return (await apiClient.agentRun.getAgentRunStatus({ name: runId })).data;
}

export async function decideConversationApproval(runId: string, approvalId: string, decision: "approve" | "reject") {
    return (
        await apiClient.agentRun.decideAgentApproval(
            {
                name: runId,
                approvalName: approvalId,
                agentApprovalDecisionRequest: { decision },
            },
            { headers: csrfHeaders() },
        )
    ).data;
}

export async function uploadConversationAssets(files: readonly File[]): Promise<string[]> {
    return uploadWorkspaceAssets(files, {
        module: CONVERSATION_UPLOAD_MODULE,
        source: "chat",
    });
}

export async function getConversationAsset(assetId: string): Promise<ConversationAssetView> {
    return (await axiosInstance.get<ConversationAssetView>(`${API_ROOT}/assets/${encodeURIComponent(assetId)}/view`))
        .data;
}

export async function getConversationAssetDownloadUrl(storageFileId: string): Promise<string> {
    return createStorageFileDownloadUrl(storageFileId);
}

export type AgentRunEventSubscription = {
    lastEventId?: string;
    onEvent: (event: AgentRunEvent) => void | Promise<void>;
    onEventId?: (eventId: string) => void;
    signal?: AbortSignal;
};

export class ConversationStreamError extends Error {
    readonly status: number;

    constructor(status: number, message: string) {
        super(message);
        this.name = "ConversationStreamError";
        this.status = status;
    }
}

export async function subscribeAgentRunEvents(runId: string, options: AgentRunEventSubscription): Promise<void> {
    const response = await fetch(`${API_ROOT}/agentruns/${encodeURIComponent(runId)}/events`, {
        credentials: "include",
        headers: serverSentEventHeaders(options.lastEventId),
        signal: options.signal,
    });

    if (!response.ok) {
        const detail = await serverSentEventErrorDetail(response);
        throw new ConversationStreamError(response.status, detail || `运行事件流连接失败（${response.status}）。`);
    }
    await readServerSentEvents(response, async (message) => {
        const parsed = JSON.parse(message.data) as AgentRunEvent;
        const event = {
            ...parsed,
            type: parsed.type || message.event || undefined,
        };
        const eventId = event.eventId || message.id;

        if (eventId) {
            options.onEventId?.(eventId);
        }
        await options.onEvent(event);
    });
}

function ensureSessions(items: AgentSession[]): ConversationSession[] {
    return items.flatMap((session) => (session.id ? [session as ConversationSession] : []));
}

function ensureProjects(items: AgentProject[]): ConversationProject[] {
    return items.flatMap((project) => (project.id ? [project as ConversationProject] : []));
}
