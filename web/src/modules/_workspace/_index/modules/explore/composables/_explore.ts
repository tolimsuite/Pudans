import { axiosInstance } from "@pudans-dev/api-client";

const EXPLORE_API_ROOT = "/apis/api.pudans.tolim.cn/v1alpha1";
const EXPLORE_PAGE_SIZE = 24;
const EXPLORE_THUMBNAIL_WIDTH = 480;

export const EXPLORE_FEED_QUERY_KEY = ["index", "explore", "feed"] as const;

export const EXPLORE_MEDIA_TABS = [
    { key: "ALL", label: "全部" },
    { key: "VIDEO", label: "视频" },
    { key: "IMAGE", label: "图片" },
    { key: "AUDIO", label: "音频" },
] as const;

export type ExploreMediaType = (typeof EXPLORE_MEDIA_TABS)[number]["key"];

export const EXPLORE_KIND_LABELS: Record<string, string> = {
    audio: "音频",
    image: "图片",
    video: "视频",
};

const EXPLORE_STATUS_LABELS: Record<string, string> = {
    approved: "已通过",
    archived: "已归档",
    cancelled: "已取消",
    completed: "已完成",
    draft: "草稿",
    failed: "失败",
    generating: "生成中",
    published: "已发布",
    rejected: "未通过",
    submitted: "待审核",
};

type ExploreStatusTheme = "danger" | "default" | "success" | "warning";

// 未知类型统一显示“素材”，避免界面直接暴露后端 kind 值。
export function exploreKindLabel(kind?: string | null): string {
    return kind ? (EXPLORE_KIND_LABELS[kind] ?? "素材") : "素材";
}

// 未知状态兜底为“未知状态”，防止后端新增枚举时界面出现空白。
export function exploreStatusLabel(status?: string | null): string {
    return status ? (EXPLORE_STATUS_LABELS[status] ?? "未知状态") : "未知状态";
}

// 状态色只分成功、失败、进行中三档，其余保持中性。
export function exploreStatusTheme(status?: string | null): ExploreStatusTheme {
    if (status === "completed" || status === "published" || status === "approved") {
        return "success";
    }
    if (status === "failed" || status === "rejected") {
        return "danger";
    }
    if (status === "generating" || status === "submitted") {
        return "warning";
    }

    return "default";
}

export type ExploreItem = {
    aspectRatio?: string | null;
    assetId: string;
    authorAvatar?: string | null;
    authorBio?: string | null;
    authorHandle?: string | null;
    authorName?: string | null;
    createdAt?: string | null;
    durationMs?: number | null;
    favoriteCount?: number | null;
    favorited?: boolean | null;
    height?: number | null;
    kind?: string | null;
    likeCount?: number | null;
    liked?: boolean | null;
    model?: string | null;
    modelId?: string | null;
    ownerId?: string | null;
    playbackUrl?: string | null;
    prompt?: string | null;
    resolution?: string | null;
    status?: string | null;
    tags?: string[];
    thumbnailUrl?: string | null;
    title?: string | null;
    transcription?: string | null;
    viewCount?: number | null;
    visibility?: "private" | "public" | null;
    waveformSeed?: number | null;
    width?: number | null;
    workId?: string | null;
};

export type ExploreFeed = {
    emptyState?: string | null;
    generatedAt?: string | null;
    items?: ExploreItem[];
    limit?: number;
    nextCursor?: string | null;
};

// 标题、封面与时长在卡片和详情中复用同一套回落规则
export function exploreItemTitle(item: ExploreItem): string {
    return item.title?.trim() || "未命名作品";
}

// 列表图片优先走后端缩略图，详情仍优先使用 playbackUrl 原图。
export function exploreItemCoverUrl(item: ExploreItem): string | undefined {
    if (item.kind === "video") {
        return undefined;
    }

    const thumbnailUrl = exploreWorkThumbnailUrl(item.workId);

    if (item.kind === "image" && thumbnailUrl) {
        return thumbnailUrl;
    }

    const cover = item.thumbnailUrl?.trim();

    if (cover) {
        return cover;
    }

    return item.kind === "image" ? item.playbackUrl?.trim() || undefined : undefined;
}

export function exploreWorkThumbnailUrl(workId: string | null | undefined): string | undefined {
    const id = workId?.trim();

    return id
        ? `${EXPLORE_API_ROOT}/works/${encodeURIComponent(id)}/thumbnail?w=${EXPLORE_THUMBNAIL_WIDTH}`
        : undefined;
}

export function formatExploreMediaDuration(durationMs?: number | null): string | null {
    if (!durationMs || durationMs <= 0) {
        return null;
    }

    const totalSeconds = Math.max(1, Math.round(durationMs / 1000));
    const minutes = Math.floor(totalSeconds / 60);
    const seconds = totalSeconds % 60;

    return `${minutes}:${String(seconds).padStart(2, "0")}`;
}

// 探索流只取已发布公开内容，cursor 为空时从第一页开始。
export async function listExploreFeed(
    mediaType: ExploreMediaType,
    cursor: string | null,
    limit = EXPLORE_PAGE_SIZE,
    workId?: string,
): Promise<ExploreFeed> {
    const response = await axiosInstance.get<ExploreFeed>(`${EXPLORE_API_ROOT}/explore/-/feed`, {
        params: { cursor: cursor ?? undefined, limit, mediaType, workId },
    });

    return response.data;
}
