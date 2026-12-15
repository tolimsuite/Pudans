import {
    type TemplateDraftRequest,
    type TemplateOwnerUpdateRequest,
    apiClient,
    axiosInstance,
} from "@pudans-dev/api-client";

import { csrfHeaders } from "@/modules/_auth/composables/_auth-login";
import type { Activity, Template } from "@/modules/_workspace/_console/modules/dans/composables/_dans";

const API_ROOT = "/apis/api.pudans.tolim.cn/v1alpha1";

export type ActivityPage = {
    emptyState?: string | null;
    generatedAt?: string | null;
    items: Activity[];
    limit?: number;
    nextCursor?: string | null;
};

export type ActivityPageOptions = {
    category?: string | null;
    cursor?: string | null;
    limit?: number;
    q?: string;
};

export type TemplatePage = {
    emptyState?: string | null;
    generatedAt?: string | null;
    items: Template[];
    limit?: number;
    nextCursor?: string | null;
};

export type TemplatePageOptions = {
    cursor?: string | null;
    limit?: number;
    mediaType?: string;
    q?: string;
    status?: string;
};

type ExploreCatalogItem = {
    key?: string;
    label?: string;
};

type ExploreCatalogResponse = {
    catalog?: {
        categories?: ExploreCatalogItem[];
    };
};

export type CreateCategoryOption = {
    key: string;
    label: string;
};

export type PublishTemplateInput = {
    categoryKey?: string;
    description?: string;
    generationTaskId: string;
    resultAssetId: string;
    tags?: string[];
    title: string;
    visibility: "private" | "public";
};

export type EditOwnedTemplateInput = {
    categoryKey?: string;
    coverAssetId?: string;
    description?: string;
    operation?: string;
    prompt?: string;
    settings?: Record<string, unknown>;
    tags?: string[];
    title?: string;
    toolMode?: string;
};

export async function listPublicCategories(): Promise<CreateCategoryOption[]> {
    const response = await axiosInstance.get<ExploreCatalogResponse>(`${API_ROOT}/catalogs/-/explore`);

    return (response.data.catalog?.categories ?? []).flatMap((item) =>
        item.key ? [{ key: item.key, label: item.label || item.key }] : [],
    );
}

export async function listPublicTemplates(options: TemplatePageOptions = {}): Promise<TemplatePage> {
    const response = await apiClient.creationContent.getTemplateFeed({
        cursor: options.cursor ?? undefined,
        limit: options.limit ?? 100,
        mediaType: options.mediaType,
        q: options.q?.trim() || undefined,
    });

    return {
        emptyState: response.data.emptyState,
        generatedAt: response.data.generatedAt,
        items: (response.data.items ?? []) as Template[],
        limit: response.data.limit,
        nextCursor: response.data.nextCursor ?? null,
    };
}

export async function listMyTemplates(options: TemplatePageOptions = {}): Promise<TemplatePage> {
    const response = await apiClient.creationContent.listOwnedTemplates({
        cursor: options.cursor ?? undefined,
        limit: options.limit ?? 100,
        mediaType: options.mediaType,
        status: options.status,
    });

    return {
        emptyState: response.data.emptyState,
        generatedAt: response.data.generatedAt,
        items: (response.data.items ?? []) as Template[],
        limit: response.data.limit,
        nextCursor: response.data.nextCursor ?? null,
    };
}

export async function publishTemplate(input: PublishTemplateInput): Promise<Template> {
    const response = await apiClient.creationContent.publishTemplateFromResult(
        { templateDraftRequest: input as TemplateDraftRequest },
        { headers: csrfHeaders() },
    );

    return response.data as Template;
}

export async function submitOwnedTemplate(id: string): Promise<Template> {
    const response = await apiClient.creationContent.submitTemplate({ name: id }, { headers: csrfHeaders() });

    return response.data as Template;
}

export async function archiveOwnedTemplate(id: string): Promise<Template> {
    const response = await apiClient.creationContent.archiveOwnedTemplate({ name: id }, { headers: csrfHeaders() });

    return response.data as Template;
}

export async function editOwnedTemplate(id: string, input: EditOwnedTemplateInput): Promise<Template> {
    const response = await apiClient.creationContent.editOwnedTemplate(
        { name: id, templateOwnerUpdateRequest: input as TemplateOwnerUpdateRequest },
        { headers: csrfHeaders() },
    );

    return response.data as Template;
}

export async function listPublicActivities(options: ActivityPageOptions = {}): Promise<ActivityPage> {
    const response = await apiClient.activity.getActivityFeed({
        category: options.category ?? undefined,
        cursor: options.cursor ?? undefined,
        limit: options.limit ?? 100,
        q: options.q?.trim() || undefined,
    });

    return {
        ...response.data,
        items: (response.data.items ?? []) as Activity[],
    };
}

export async function viewPublicTemplate(id: string): Promise<Template> {
    const response = await apiClient.creationContent.viewTemplate({ name: id });

    return response.data as Template;
}
