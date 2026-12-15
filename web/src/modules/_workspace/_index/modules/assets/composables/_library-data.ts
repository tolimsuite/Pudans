import { type Asset, type MemoryItem, axiosInstance } from "@pudans-dev/api-client";

import { csrfHeaders } from "@/modules/_auth/composables/_auth-login";
import { formatDateTime } from "@/modules/_workspace/_console/composables/_format";
import {
    type WorkspaceAsset,
    type WorkspaceAssetFacets,
    type WorkspaceAssetKind,
    type WorkspaceAssetSource,
    getWorkspaceAssetDownloadUrl,
} from "@/modules/_workspace/_index/composables/_workspace-assets";

import { EXPLORE_KIND_LABELS } from "../../explore/composables/_explore";

const API_ROOT = "/apis/api.pudans.tolim.cn/v1alpha1";

export const ASSET_PAGE_SIZE = 24;
export const MEMORY_PAGE_SIZE = 100;
export const CHAT_SESSION_LIMIT = 100;
export const SUBJECT_PAGE_SIZE = 24;

export const ASSET_LIBRARY_QUERY_ROOT = ["index", "assets"] as const;
export const ASSET_CHAT_SESSIONS_QUERY_KEY = [...ASSET_LIBRARY_QUERY_ROOT, "conversation-sessions"] as const;
export const ASSET_FACETS_QUERY_KEY = [...ASSET_LIBRARY_QUERY_ROOT, "facets"] as const;
const ASSET_SUBJECTS_QUERY_KEY = [...ASSET_LIBRARY_QUERY_ROOT, "subjects"] as const;

export type WorkspaceSubject = {
    avatarAssetId?: string;
    createdAt?: string;
    description?: string;
    id: string;
    kind?: string;
    metadata?: Record<string, unknown>;
    name?: string;
    ownerId?: string;
    status?: string;
    tags?: string[];
    updatedAt?: string;
    visibility?: string;
    workspaceId?: string;
};

type WorkspaceSubjectPage = {
    emptyState?: string | null;
    generatedAt?: string | null;
    items: WorkspaceSubject[];
    limit?: number;
    nextCursor?: string | null;
};

type WorkspaceSubjectApiItem = Omit<WorkspaceSubject, "id"> & { id?: string };

type WorkspaceSubjectApiPage = Omit<WorkspaceSubjectPage, "items"> & {
    items?: WorkspaceSubjectApiItem[];
};

export type WorkspaceMemory = MemoryItem & { id: string };

type WorkspaceMemoryList = {
    items: WorkspaceMemory[];
};

type WorkspaceMemoryApiList = {
    items?: MemoryItem[];
};

const ASSET_KIND_LABELS: Record<string, string> = {
    ...EXPLORE_KIND_LABELS,
    document: "文档",
    other: "其他",
    text: "文本",
};

const ASSET_SOURCE_LABELS: Record<string, string> = {
    chat: "对话",
    creation: "创作",
    generation: "创作",
    upload: "上传",
};

const ASSET_SOURCE_VERBS: Record<string, string> = {
    chat: "生成于",
    creation: "创作于",
    generation: "创作于",
    upload: "上传于",
};

const ASSET_FILE_ACTION_LABELS: Record<string, string> = {
    audio: "播放音频",
    document: "预览文档",
    other: "下载文件",
};

const CONTENT_TYPE_FORMATS: Record<string, string> = {
    "application/csv": "CSV",
    "application/msword": "DOC",
    "application/pdf": "PDF",
    "application/vnd.ms-excel": "XLS",
    "application/vnd.ms-powerpoint": "PPT",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation": "PPTX",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet": "XLSX",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document": "DOCX",
    "application/x-7z-compressed": "7Z",
    "application/x-rar-compressed": "RAR",
    "application/x-zip-compressed": "ZIP",
    "application/zip": "ZIP",
    "audio/aac": "AAC",
    "audio/flac": "FLAC",
    "audio/m4a": "M4A",
    "audio/mpeg": "MP3",
    "audio/ogg": "OGG",
    "audio/wav": "WAV",
    "audio/x-wav": "WAV",
    "font/otf": "OTF",
    "font/ttf": "TTF",
    "font/woff": "WOFF",
    "font/woff2": "WOFF2",
    "text/csv": "CSV",
    "text/markdown": "MD",
    "text/plain": "TXT",
    "text/x-markdown": "MD",
};

const SUBJECT_KIND_LABELS: Record<string, string> = {
    character: "角色",
    product: "商品",
    scene: "场景",
    style: "风格",
};

const SUBJECT_STATUS_LABELS: Record<string, string> = {
    active: "有效",
    archived: "已归档",
};

const ASSET_STATUS_LABELS: Record<string, string> = {
    active: "有效",
    deleted: "已删除",
};

const SUBJECT_VISIBILITY_LABELS: Record<string, string> = {
    private: "私有",
    public: "公开",
};

const MEMORY_TYPE_LABELS: Record<string, string> = {
    conversation: "对话",
    creation: "创作",
    fact: "事实",
    intent: "意图",
    observation: "观察",
    preference: "偏好",
    policy: "策略",
    process: "流程",
    project: "项目",
    requirement: "要求",
    subject: "主体",
};

const MEMORY_STATUS_LABELS: Record<string, string> = {
    active: "生效中",
    approved: "已通过",
    candidate: "候选",
    expired: "已过期",
    needs_review: "待审核",
    published: "已发布",
    rejected: "已拒绝",
    superseded: "已替代",
};

export const WORKSPACE_MEMORY_LAYERS = ["L1", "L2", "L3"] as const;

export type WorkspaceMemoryLayer = (typeof WORKSPACE_MEMORY_LAYERS)[number];

export type WorkspaceMemoryLayerFilter = "all" | WorkspaceMemoryLayer;

type MemoryTagTheme = "danger" | "default" | "primary" | "success" | "warning";

type MemoryLayerDisplay = {
    description: string;
    label: string;
    theme: MemoryTagTheme;
    title: string;
};

const MEMORY_LAYER_DISPLAY: Record<WorkspaceMemoryLayer, MemoryLayerDisplay> = {
    L1: {
        description: "跨工作区沉淀的稳定偏好、原则与工作方式",
        label: "L1 长期",
        theme: "success",
        title: "核心偏好",
    },
    L2: {
        description: "当前工作区中反复出现的创作与协作习惯",
        label: "L2 工作区",
        theme: "primary",
        title: "场景习惯",
    },
    L3: {
        description: "单次任务期间生效的上下文，任务结束后自然淡出",
        label: "L3 任务",
        theme: "warning",
        title: "临时任务",
    },
};

const SESSION_STATUS_LABELS: Record<string, string> = {
    active: "活跃",
    archived: "已归档",
};

export function workspaceAssetItemsQueryKey(
    kind: WorkspaceAssetKind | "all",
    source: WorkspaceAssetSource | "all",
    keyword: string,
) {
    // 筛选条件全部进入查询键，切换筛选即复用独立缓存。
    return [...ASSET_LIBRARY_QUERY_ROOT, "items", kind, source, keyword] as const;
}

export function workspaceSubjectsQueryKey(pageSize: number) {
    // 分页大小参与键，切换规格不会命中旧页。
    return [...ASSET_SUBJECTS_QUERY_KEY, pageSize] as const;
}

export function workspaceMemoriesQueryKey(layer: string) {
    // 记忆按层级缓存，切层不必重新请求其他层。
    return [...ASSET_LIBRARY_QUERY_ROOT, "memories", layer] as const;
}

export function workspaceAssetDownloadUrlQueryKey(storageFileId: string) {
    // 下载地址按文件缓存，避免重复生成签名链接。
    return [...ASSET_LIBRARY_QUERY_ROOT, "download-url", storageFileId] as const;
}

export async function listMyWorkspaceSubjects(
    options: {
        cursor?: string | null;
        limit?: number;
    } = {},
): Promise<WorkspaceSubjectPage> {
    // 只返回带标识的主体，结构不完整的记录无法深链。
    const response = await axiosInstance.get<WorkspaceSubjectApiPage>(`${API_ROOT}/subjects/-/mine`, {
        params: {
            cursor: options.cursor ?? undefined,
            limit: options.limit ?? SUBJECT_PAGE_SIZE,
        },
    });

    return {
        ...response.data,
        items: ensureSubjects(response.data.items ?? []),
    };
}

export async function listWorkspaceMemories(
    options: {
        layer?: string;
        limit?: number;
        status?: string;
    } = {},
): Promise<WorkspaceMemoryList> {
    // 记忆列表沿用接口分页参数，缺省值由调用方决定。
    const response = await axiosInstance.get<WorkspaceMemoryApiList>(`${API_ROOT}/memories`, {
        params: {
            layer: options.layer,
            limit: options.limit ?? MEMORY_PAGE_SIZE,
            status: options.status,
        },
    });

    return {
        items: ensureMemories(response.data.items ?? []),
    };
}

export type WorkspaceMemoryCreateInput = {
    content: string;
    layer: string;
    memoryType?: string;
    summary?: string;
};

export type WorkspaceSubjectCreateInput = {
    description?: string;
    kind?: string;
    metadata?: Record<string, unknown>;
    name: string;
    tags?: string[];
    visibility?: string;
};

export type WorkspaceSubjectUpdateInput = {
    description?: string;
    kind?: string;
    metadata?: Record<string, unknown>;
    name: string;
    tags?: string[];
    visibility?: string;
};

export async function renameWorkspaceAsset(id: string, name: string): Promise<WorkspaceAsset> {
    const response = await axiosInstance.patch<Asset>(
        `${API_ROOT}/assets/${encodeURIComponent(id)}`,
        { name },
        { headers: csrfHeaders() },
    );

    if (!response.data.id) {
        throw new Error("重命名结果缺少资产标识。");
    }

    return response.data as WorkspaceAsset;
}

export async function deleteWorkspaceAsset(id: string): Promise<void> {
    await axiosInstance.delete(`${API_ROOT}/assets/${encodeURIComponent(id)}`, {
        headers: csrfHeaders(),
    });
}

// 读取真实文件内容，下载和创作引用共用同一份校验。
export async function fetchWorkspaceAssetFile(
    asset: Pick<WorkspaceAsset, "contentType" | "name" | "storageFileId">,
): Promise<File> {
    if (!asset.storageFileId) {
        throw new Error("该素材没有关联存储文件。");
    }

    const url = await getWorkspaceAssetDownloadUrl(asset.storageFileId);
    const response = await fetch(url);

    if (!response.ok) {
        throw new Error(`文件读取失败（${response.status}）`);
    }

    const blob = await response.blob();

    if (blob.size < 1) {
        throw new Error("文件内容为空。");
    }

    const name = asset.name?.trim() || "asset";

    return new File([blob], name, { type: asset.contentType || blob.type || "application/octet-stream" });
}

// 记忆与主体沿用工作区标识，由后端返回完整记录
export async function createWorkspaceMemory(input: WorkspaceMemoryCreateInput): Promise<WorkspaceMemory> {
    const response = await axiosInstance.post<MemoryItem>(`${API_ROOT}/memories`, input, {
        headers: csrfHeaders(),
    });

    if (!response.data.id) {
        throw new Error("新增记忆缺少标识。");
    }

    return response.data as WorkspaceMemory;
}

export async function updateWorkspaceMemory(
    id: string,
    input: { content: string; summary?: string },
): Promise<WorkspaceMemory> {
    const response = await axiosInstance.patch<MemoryItem>(`${API_ROOT}/memories/${encodeURIComponent(id)}`, input, {
        headers: csrfHeaders(),
    });

    if (!response.data.id) {
        throw new Error("记忆更新缺少标识。");
    }

    return response.data as WorkspaceMemory;
}

export async function deleteWorkspaceMemory(id: string): Promise<void> {
    await axiosInstance.delete(`${API_ROOT}/memories/${encodeURIComponent(id)}`, {
        headers: csrfHeaders(),
    });
}

export async function createWorkspaceSubject(input: WorkspaceSubjectCreateInput): Promise<WorkspaceSubject> {
    const response = await axiosInstance.post<WorkspaceSubject>(`${API_ROOT}/subjects/-/create`, input, {
        headers: csrfHeaders(),
    });

    if (!response.data.id) {
        throw new Error("新建主体缺少标识。");
    }

    return response.data;
}

export async function updateWorkspaceSubject(
    id: string,
    input: WorkspaceSubjectUpdateInput,
): Promise<WorkspaceSubject> {
    const response = await axiosInstance.put<WorkspaceSubject>(
        `${API_ROOT}/subjects/${encodeURIComponent(id)}`,
        input,
        {
            headers: csrfHeaders(),
        },
    );

    if (!response.data.id) {
        throw new Error("主体更新缺少标识。");
    }

    return response.data;
}

export async function archiveWorkspaceSubject(id: string): Promise<void> {
    await axiosInstance.post(`${API_ROOT}/subjects/${encodeURIComponent(id)}/archive`, undefined, {
        headers: csrfHeaders(),
    });
}

export function assetKindLabel(kind?: string | null): string {
    // 未识别类型原样回显，便于发现后端新增枚举。
    return kind ? (ASSET_KIND_LABELS[kind] ?? kind) : "素材";
}

export function assetSourceLabel(source?: string | null): string {
    return source ? (ASSET_SOURCE_LABELS[source] ?? source) : "未知来源";
}

export function assetSourceVerb(source?: string | null): string {
    return source ? (ASSET_SOURCE_VERBS[source] ?? "来自") : "来自";
}

export function assetStatusLabel(status?: string | null): string {
    return status ? (ASSET_STATUS_LABELS[status] ?? status) : "未知状态";
}

export function assetStatusTheme(status?: string | null): MemoryTagTheme {
    if (status === "active") {
        return "success";
    }
    if (status === "deleted") {
        return "danger";
    }

    return "default";
}

export function assetSourceIsGenerated(source?: string | null): boolean {
    return source === "chat" || source === "creation" || source === "generation";
}

export function assetFileActionLabel(kind?: string | null): string {
    return kind ? (ASSET_FILE_ACTION_LABELS[kind] ?? "打开文件") : "打开文件";
}

export function assetFileFormat(asset: { contentType?: string | null; name?: string | null } | undefined): string {
    const name = asset?.name?.trim() ?? "";
    const extensionStart = name.lastIndexOf(".");

    if (extensionStart > 0 && extensionStart < name.length - 1) {
        return name.slice(extensionStart + 1).toUpperCase();
    }

    const contentType = asset?.contentType?.split(";")[0]?.trim().toLowerCase();

    return (contentType ? CONTENT_TYPE_FORMATS[contentType] : undefined) ?? "文件";
}

export function assetMetadataText(asset: { metadata?: Record<string, unknown> } | undefined, key: string) {
    // 元数据字段可能来自后端任意类型，只回传非空字符串。
    const value = asset?.metadata?.[key];

    return typeof value === "string" && value.trim() ? value : null;
}

export function subjectKindLabel(kind?: string | null): string {
    return kind ? (SUBJECT_KIND_LABELS[kind] ?? kind) : "主体";
}

export function subjectReferenceImages(subject?: WorkspaceSubject): string[] {
    // 参考图优先，旧数据只有 avatarUrl 时回落到头像。
    const images = subject?.metadata?.referenceImages;

    if (Array.isArray(images)) {
        const references = images.filter(
            (image): image is string => typeof image === "string" && image.trim().length > 0,
        );

        if (references.length > 0) {
            return references;
        }
    }

    const avatarUrl = subject?.metadata?.avatarUrl;

    return typeof avatarUrl === "string" && avatarUrl.trim() ? [avatarUrl] : [];
}

export function subjectStatusLabel(status?: string | null): string {
    return status ? (SUBJECT_STATUS_LABELS[status] ?? status) : "未知状态";
}

export function subjectVisibilityLabel(visibility?: string | null): string {
    return visibility ? (SUBJECT_VISIBILITY_LABELS[visibility] ?? visibility) : "未知可见性";
}

export function memoryTypeLabel(type?: string | null): string {
    return type ? (MEMORY_TYPE_LABELS[type] ?? type) : "未分类";
}

export function memoryStatusLabel(status?: string | null): string {
    return status ? (MEMORY_STATUS_LABELS[status] ?? status) : "未知状态";
}

export function memoryStatusTheme(status?: string | null): MemoryTagTheme {
    if (status === "active" || status === "approved" || status === "published") {
        return "success";
    }
    if (status === "needs_review" || status === "candidate") {
        return "warning";
    }
    if (status === "rejected") {
        return "danger";
    }

    return "default";
}

export function memoryLayerDisplay(layer?: string | null): MemoryLayerDisplay {
    if (layer && layer in MEMORY_LAYER_DISPLAY) {
        return MEMORY_LAYER_DISPLAY[layer as WorkspaceMemoryLayer];
    }

    return {
        description: "层级尚未归类，仍会参与当前工作区的记忆关联",
        label: layer?.trim() || "未分层",
        theme: "default",
        title: "未分层记忆",
    };
}

export function memoryConfidenceLabel(confidence?: number): string | null {
    return typeof confidence === "number" && Number.isFinite(confidence) ? `${Math.round(confidence * 100)}%` : null;
}

export function memoryValidityLabel(memory: Pick<WorkspaceMemory, "validFrom" | "validTo">): string | null {
    if (memory.validFrom && memory.validTo) {
        return `${formatDateTime(memory.validFrom)} 至 ${formatDateTime(memory.validTo)}`;
    }
    if (memory.validFrom) {
        return `${formatDateTime(memory.validFrom)} 起`;
    }
    if (memory.validTo) {
        return `至 ${formatDateTime(memory.validTo)}`;
    }

    return null;
}

export function sessionStatusLabel(status?: string | null): string {
    return status ? (SESSION_STATUS_LABELS[status] ?? status) : "未知状态";
}

export function workspaceAssetKindCount(
    facets: WorkspaceAssetFacets | undefined,
    kinds: readonly WorkspaceAssetKind[],
): number | null {
    // 汇总多个类型数量，facet 缺失时返回 null 表示未知。
    if (!facets) {
        return null;
    }

    const counts = new Map(facets.kinds.map((facet) => [facet.key, facet.count]));

    return kinds.reduce((total, kind) => total + (counts.get(kind) ?? 0), 0);
}

function ensureSubjects(items: WorkspaceSubjectApiItem[]): WorkspaceSubject[] {
    // 缺少标识的主体无法深链，直接过滤。
    return items.flatMap((subject) => (subject.id ? [subject as WorkspaceSubject] : []));
}

function ensureMemories(items: MemoryItem[]): WorkspaceMemory[] {
    // 记忆标识用于更新与撤回，缺失记录不进入列表。
    return items.flatMap((memory) => (memory.id ? [memory as WorkspaceMemory] : []));
}
