import { axiosInstance } from "@pudans-dev/api-client";

import { csrfHeaders } from "@/modules/_auth/composables/_auth-login";
import { type WorkRecord, listMyPublishedWorks } from "@/modules/_workspace/_index/composables/_work";

const API_ROOT = "/apis/api.pudans.tolim.cn/v1alpha1";
const ACTIVITY_WORK_PAGE_SIZE = 12;
const SUBMISSION_CANDIDATE_LIMIT = 100;

export type ActivityRecord = {
    id: string;
    ownerId?: string | null;
    workspaceId?: string | null;
    title?: string | null;
    description?: string | null;
    categoryKey?: string | null;
    rules?: string | null;
    coverAssetId?: string | null;
    coverUrl?: string | null;
    templateId?: string | null;
    status?: string | null;
    visibility?: string | null;
    official?: boolean | null;
    startsAt?: string | null;
    endsAt?: string | null;
    createdAt?: string | null;
    updatedAt?: string | null;
};

export type ActivityWorkPage = {
    items?: WorkRecord[];
    nextCursor?: string | null;
    limit?: number;
    emptyState?: string | null;
    generatedAt?: string | null;
};

export type ActivitySubmission = {
    id: string;
    activityId: string;
    workId: string;
    ownerId?: string | null;
    workspaceId?: string | null;
    status?: string | null;
    reviewNote?: string | null;
    submittedAt?: string | null;
    reviewedAt?: string | null;
    createdAt?: string | null;
    updatedAt?: string | null;
};

export type ActivitySubmissionPage = {
    items?: ActivitySubmission[];
    nextCursor?: string | null;
    limit?: number;
    emptyState?: string | null;
};

const ACTIVITY_VISIBILITY_LABELS: Partial<Record<string, string>> = {
    private: "私密",
    public: "公开",
};

// 查询键带活动名称，切换活动时直接复用缓存而不串数据。
export function activityQueryKey(name: string) {
    return ["index", "activity", "view", name] as const;
}

export function activityWorksQueryKey(name: string) {
    return ["index", "activity", "works", name] as const;
}

export function activitySubmissionsQueryKey(name: string) {
    return ["index", "activity", "submissions", name] as const;
}

export function activityCandidateWorksQueryKey(creator: string) {
    return ["index", "activity", "candidate-works", creator] as const;
}

// 未知可见范围返回 undefined，由调用方决定是否隐藏该行。
export function activityVisibilityLabel(visibility?: string | null): string | undefined {
    return visibility ? ACTIVITY_VISIBILITY_LABELS[visibility] : undefined;
}

// 只有公开上架且有发布时间的作品才允许投稿，草稿和私有作品不可选。
export function isSubmissionEligible(work: WorkRecord): boolean {
    return Boolean(work.id && work.status === "published" && work.visibility === "public" && work.publishedAt);
}

// 标题为空时统一兜底，避免投稿列表出现空单元格。
export function activityWorkTitle(work?: WorkRecord | null): string {
    return work?.title?.trim() || "未命名作品";
}

type ActivitySubmissionPhase = "ended" | "ongoing" | "upcoming";

// 投稿时间窗与后端一致：到达结束时刻即关闭，未到开始时刻不可提交。
function activitySubmissionPhase(
    activity: Pick<ActivityRecord, "startsAt" | "endsAt"> | null | undefined,
    now = Date.now(),
): ActivitySubmissionPhase {
    const startsAt = activity?.startsAt ? Date.parse(activity.startsAt) : Number.NaN;

    if (Number.isFinite(startsAt) && now < startsAt) {
        return "upcoming";
    }

    const endsAt = activity?.endsAt ? Date.parse(activity.endsAt) : Number.NaN;

    return Number.isFinite(endsAt) && now >= endsAt ? "ended" : "ongoing";
}

// 未上架活动同样不可投稿，提示文案与后端校验保持一致。
export function activitySubmissionNotice(
    activity: ActivityRecord | null | undefined,
    now = Date.now(),
): string | undefined {
    if (!activity) {
        return undefined;
    }
    if (activity.status !== "published") {
        return "活动尚未上架，暂不能投稿。";
    }

    const phase = activitySubmissionPhase(activity, now);

    if (phase === "upcoming") {
        return "活动尚未开始，开始后即可投稿。";
    }
    if (phase === "ended") {
        return "活动已结束，投稿已关闭。";
    }

    return undefined;
}

export async function getActivityView(name: string): Promise<ActivityRecord> {
    const response = await axiosInstance.get<ActivityRecord>(`${API_ROOT}/activities/${encodeURIComponent(name)}/view`);

    return response.data;
}

export async function listActivityWorks(
    name: string,
    cursor: string | null,
    limit = ACTIVITY_WORK_PAGE_SIZE,
): Promise<ActivityWorkPage> {
    // 作品列表按游标分页，避免活动作品增长后出现深分页。
    const response = await axiosInstance.get<ActivityWorkPage>(
        `${API_ROOT}/activities/${encodeURIComponent(name)}/works`,
        { params: { cursor: cursor ?? undefined, limit } },
    );

    return response.data;
}

export async function listMyActivitySubmissions(name: string): Promise<ActivitySubmissionPage> {
    const response = await axiosInstance.get<ActivitySubmissionPage>(
        `${API_ROOT}/activities/${encodeURIComponent(name)}/submissions/-/mine`,
    );

    return response.data;
}

// 候选接口按登录身份返回本人已发布作品，上限 100 条避免弹窗一次拉全量。
export async function listSubmissionCandidates(): Promise<ActivityWorkPage> {
    return listMyPublishedWorks(SUBMISSION_CANDIDATE_LIMIT);
}

// 重复投稿由后端幂等返回已有记录，前端不额外去重。
export async function submitActivityWork(name: string, workId: string): Promise<ActivitySubmission> {
    const response = await axiosInstance.post<ActivitySubmission>(
        `${API_ROOT}/activities/${encodeURIComponent(name)}/submissions`,
        { workId },
        { headers: csrfHeaders() },
    );

    return response.data;
}
