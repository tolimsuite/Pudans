import { axiosInstance } from "@pudans-dev/api-client";

import { csrfHeaders } from "@/modules/_auth/composables/_auth-login";

export { absoluteShareUrl, resolveSiteOrigin } from "@/composables/share";

const API_ROOT = "/apis/api.pudans.tolim.cn/v1alpha1";

export type ShareResourceType = "work" | "generation" | "agent-session";

export type ShareCreation = {
    expiresAt: string;
    id: string;
    token: string;
    url: string;
};

export type ShareRecord = {
    accessCount: number;
    createdAt: string;
    expired: boolean;
    expiresAt: string;
    id: string;
    resourceId: string;
    resourceType: ShareResourceType;
    revoked: boolean;
    summary?: string | null;
    title: string;
};

type PublicShareMedia = {
    contentType?: string | null;
    durationMs?: number | null;
    height?: number | null;
    size?: number | null;
    url: string;
    width?: number | null;
};

export type PublicShare = {
    authorName?: string | null;
    createdAt?: string | null;
    expiresAt?: string | null;
    kind: string;
    media?: PublicShareMedia | null;
    messages?: PublicShareMessage[];
    modelName?: string | null;
    parameters?: Record<string, unknown> | null;
    prompt?: string | null;
    resourceType?: ShareResourceType;
    title: string;
};

type PublicShareMessage = {
    createdAt?: string | null;
    id: string;
    role: "assistant" | "user";
    text: string;
};

export type CreateShareInput = {
    resourceId: string;
    resourceType: ShareResourceType;
    ttlHours?: number;
};

type ShareListResponse = ShareRecord[] | { items?: ShareRecord[] };

export async function createShare(input: CreateShareInput): Promise<ShareCreation> {
    const response = await axiosInstance.post<ShareCreation>(`${API_ROOT}/shares`, input, {
        headers: csrfHeaders(),
    });

    return response.data;
}

export async function listMyShares(): Promise<ShareRecord[]> {
    const response = await axiosInstance.get<ShareListResponse>(`${API_ROOT}/shares/-/mine`);
    const payload = response.data;
    const items = Array.isArray(payload) ? payload : (payload.items ?? []);

    return items.filter((item): item is ShareRecord => Boolean(item?.id));
}

export async function revokeShare(id: string): Promise<void> {
    await axiosInstance.delete(`${API_ROOT}/shares/${encodeURIComponent(id)}`, {
        headers: csrfHeaders(),
    });
}

export async function getPublicShare(token: string): Promise<PublicShare> {
    const response = await axiosInstance.get<PublicShare>(`${API_ROOT}/publicshares/${encodeURIComponent(token)}`);

    return {
        ...response.data,
        media: response.data.media
            ? {
                  ...response.data.media,
                  url: resolveMediaUrl(response.data.media.url),
              }
            : null,
    };
}

// 后端返回的媒体地址可能是站点相对路径或 API 相对路径，统一落到版本前缀。
function resolveMediaUrl(url: string | undefined): string {
    if (!url) {
        return "";
    }
    if (/^https?:\/\//i.test(url) || url.startsWith(API_ROOT)) {
        return url;
    }

    return url.startsWith("/") ? `${API_ROOT}${url}` : `${API_ROOT}/${url}`;
}
