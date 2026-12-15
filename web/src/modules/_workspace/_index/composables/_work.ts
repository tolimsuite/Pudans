import { axiosInstance } from "@pudans-dev/api-client";
import { isAxiosError } from "axios";

import { csrfHeaders } from "@/modules/_auth/composables/_auth-login";

const API_ROOT = "/apis/api.pudans.tolim.cn/v1alpha1";
const MEDIA_KINDS = new Set(["image", "video", "audio"]);

export const DOWNLOAD_URL_STALE_TIME = 4 * 60 * 1000;

export const WORK_VIEW_QUERY_KEY = (name: string) => ["index", "work", "view", name] as const;

export type WorkRecord = {
    activityId?: string | null;
    categoryKey?: string | null;
    coverAssetId?: string | null;
    createdAt?: string | null;
    description?: string | null;
    favoriteCount?: number | null;
    id?: string | null;
    likeCount?: number | null;
    metadata?: Record<string, unknown> | null;
    ownerId?: string | null;
    primaryAssetId?: string | null;
    publishedAt?: string | null;
    remixedFromWorkId?: string | null;
    remixCount?: number | null;
    shareCount?: number | null;
    status?: string | null;
    tags?: string[];
    templateId?: string | null;
    title?: string | null;
    updatedAt?: string | null;
    viewCount?: number | null;
    visibility?: string | null;
    workspaceId?: string | null;
};

export type WorkDetail = {
    work: WorkRecord;
    viewCount: number;
    likeCount: number;
    favoriteCount: number;
    shareCount: number;
    remixCount: number;
    liked: boolean;
    favorited: boolean;
    creatorFollowed: boolean;
};

export type WorkPage = {
    emptyState?: string | null;
    generatedAt?: string | null;
    items?: WorkRecord[];
    limit?: number;
    nextCursor?: string | null;
};

export type WorkPlay = {
    workId: string;
    storageFileId: string;
    downloadUrl: string;
    expiresAt?: string | null;
};

export type WorkRelated = {
    items?: WorkRecord[];
    emptyState?: string | null;
};

export type WorkInteractionResult = {
    interaction?: string | null;
    active: boolean;
    count: number;
};

export type WorkShareResult = {
    shareCount: number;
};

export type CreatorFollowResult = {
    following: boolean;
    followerCount: number;
};

export type WorkReportResult = {
    reportId: string;
    status: string;
    recordedAt?: string | null;
};

export async function getWorkView(name: string): Promise<WorkDetail> {
    const response = await axiosInstance.get<WorkDetail>(`${API_ROOT}/works/${encodeURIComponent(name)}/view`);

    return response.data;
}

export async function listMyPublishedWorks(limit = 100, cursor?: string | null, q?: string): Promise<WorkPage> {
    const response = await axiosInstance.get<WorkPage>(`${API_ROOT}/works/-/mine`, {
        params: { cursor: cursor ?? undefined, limit, q: q?.trim() || undefined },
    });

    return { ...response.data, items: response.data.items ?? [] };
}

export async function getWorkPlay(name: string): Promise<WorkPlay> {
    const response = await axiosInstance.get<WorkPlay>(`${API_ROOT}/works/${encodeURIComponent(name)}/play`);

    return response.data;
}

export async function getRelatedWorks(name: string): Promise<WorkRelated> {
    const response = await axiosInstance.get<WorkRelated>(`${API_ROOT}/works/${encodeURIComponent(name)}/related`);

    return response.data;
}

export async function setWorkLike(name: string, active: boolean): Promise<WorkInteractionResult> {
    return postInteraction(`${API_ROOT}/works/${encodeURIComponent(name)}/-/like`, { active });
}

export async function setWorkFavorite(name: string, active: boolean): Promise<WorkInteractionResult> {
    return postInteraction(`${API_ROOT}/works/${encodeURIComponent(name)}/-/favorite`, { active });
}

export async function shareWork(name: string): Promise<WorkShareResult> {
    const response = await axiosInstance.post<WorkShareResult>(
        `${API_ROOT}/works/${encodeURIComponent(name)}/-/share`,
        undefined,
        { headers: csrfHeaders() },
    );

    return response.data;
}

export async function unpublishWork(name: string): Promise<WorkRecord> {
    const response = await axiosInstance.post<WorkRecord>(
        `${API_ROOT}/works/${encodeURIComponent(name)}/-/unpublish`,
        undefined,
        { headers: csrfHeaders() },
    );

    return response.data;
}

// 管理端下架走内容审核接口，不校验作者归属。
export async function takedownWork(name: string): Promise<void> {
    await axiosInstance.post(`${API_ROOT}/works/${encodeURIComponent(name)}/unpublish`, undefined, {
        headers: csrfHeaders(),
    });
}

export async function renameWork(name: string, title: string): Promise<WorkRecord> {
    const response = await axiosInstance.put<WorkRecord>(
        `${API_ROOT}/works/${encodeURIComponent(name)}/-/title`,
        { title },
        { headers: csrfHeaders() },
    );

    return response.data;
}

export async function deleteOwnWork(name: string): Promise<void> {
    await axiosInstance.delete(`${API_ROOT}/works/${encodeURIComponent(name)}/-/self`, {
        headers: csrfHeaders(),
    });
}

export async function followCreator(creatorId: string): Promise<CreatorFollowResult> {
    const response = await axiosInstance.post<CreatorFollowResult>(
        `${API_ROOT}/creators/${encodeURIComponent(creatorId)}/-/follow`,
        undefined,
        { headers: csrfHeaders() },
    );

    return response.data;
}

export async function reportWork(name: string, reason: string, details: string): Promise<WorkReportResult> {
    const response = await axiosInstance.post<WorkReportResult>(
        `${API_ROOT}/works/${encodeURIComponent(name)}/-/report`,
        {
            reason: reason.trim(),
            details: details.trim() || undefined,
        },
        { headers: csrfHeaders() },
    );

    return response.data;
}

// 播放资源尚未转码时后端返回该错误码，前端据此进入等待而不是报错。
export function isWorkPlayNotReady(error: unknown): boolean {
    return isAxiosError<{ code?: string }>(error) && error.response?.data?.code === "work-play-not-ready";
}

// 依次用显式提示、元数据和下载地址后缀推断媒体类型。
export function resolveWorkKind(work: WorkRecord, kindHint?: string, downloadUrl?: string): string | undefined {
    if (kindHint && MEDIA_KINDS.has(kindHint)) {
        return kindHint;
    }

    const metadataKind = work.metadata?.mediaType;

    if (typeof metadataKind === "string" && MEDIA_KINDS.has(metadataKind)) {
        return metadataKind;
    }

    const path = downloadUrl?.split("?")[0]?.toLowerCase() ?? "";

    if (/\.(mp4|webm|mov|m4v)$/.test(path)) {
        return "video";
    }
    if (/\.(jpe?g|png|webp|gif|avif)$/.test(path)) {
        return "image";
    }
    if (/\.(mp3|wav|m4a|aac|ogg|flac)$/.test(path)) {
        return "audio";
    }

    return undefined;
}

// 点赞、收藏等交互共用同一 CSRF 提交路径。
async function postInteraction(url: string, body: { active: boolean }): Promise<WorkInteractionResult> {
    const response = await axiosInstance.post<WorkInteractionResult>(url, body, {
        headers: csrfHeaders(),
    });

    return response.data;
}
