import {
    type AiChannelCreateRequest,
    type AiChannelModelCreateRequest,
    type AiChannelModelUpdateRequest,
    type AiChannelUpdateRequest,
    type AiModelCreateRequest,
    type AiModelUpdateRequest,
    type AiPriceRuleCreateRequest,
    type AiPriceRuleUpdateRequest,
    type AiQuotaAssignmentCreateRequest,
    type AiQuotaAssignmentUpdateRequest,
    type AiQuotaPlanCreateRequest,
    type AiQuotaPlanUpdateRequest,
    type Activity as ApiActivity,
    type ActivitySubmission as ApiActivitySubmission,
    type ActivitySubmissionPage as ApiActivitySubmissionPage,
    type ActivityUpsertRequest as ApiActivityUpsertRequest,
    type AiChannel as ApiAiChannel,
    type AiChannelModel as ApiAiChannelModel,
    type AiChannelTestResult as ApiAiChannelTestResult,
    type AiDefaultModel as ApiAiDefaultModel,
    type AiModel as ApiAiModel,
    type AiModelImportResult as ApiAiModelImportResult,
    type AiPriceRule as ApiAiPriceRule,
    type AiProviderDescriptor as ApiAiProviderDescriptor,
    type AiProviderModelDescriptor as ApiAiProviderModelDescriptor,
    type AiQuotaAssignment as ApiAiQuotaAssignment,
    type AiQuotaPlan as ApiAiQuotaPlan,
    type AiToolDescriptor as ApiAiToolDescriptor,
    type CatalogEntry as ApiCatalogEntry,
    type Template as ApiTemplate,
    type TemplateReviewRequest as ApiTemplateReviewRequest,
    type CatalogEntryCreateRequest,
    type CatalogEntryUpdateRequest,
    type DraftCreateRequest,
    type TemplateUpdateRequest,
    apiClient,
    axiosInstance,
} from "@pudans-dev/api-client";

import { csrfHeaders } from "@/modules/_auth/composables/_auth-login";

const API_ROOT = "/apis/api.pudans.tolim.cn/v1alpha1";

type JsonObject = Record<string, unknown>;
type AiChannelInput = Omit<AiChannelCreateRequest, "config"> & { config?: JsonObject };
type AiChannelUpdateInput = Omit<AiChannelUpdateRequest, "config"> & { config?: JsonObject };
type AiModelCreateInput = Omit<AiModelCreateRequest, "capabilities" | "parameterSchema"> & {
    capabilities?: JsonObject;
    parameterSchema?: JsonObject;
};
type AiModelUpdateInput = Omit<AiModelUpdateRequest, "capabilities" | "parameterSchema"> & {
    capabilities?: JsonObject;
    parameterSchema?: JsonObject;
};
type AiChannelModelInput = Omit<AiChannelModelCreateRequest, "parameterOverrides" | "providerMetadata"> & {
    parameterOverrides?: JsonObject;
    providerMetadata?: JsonObject;
};
type AiChannelModelUpdateInput = Omit<AiChannelModelUpdateRequest, "parameterOverrides" | "providerMetadata"> & {
    parameterOverrides?: JsonObject;
    providerMetadata?: JsonObject;
};

type CollectionResponse<T> = T[] | { items?: T[] };

type PageResponse<T> = {
    items?: T[];
    nextCursor?: string;
};

export type AiChannel = ApiAiChannel & { id: string };
export type AiModel = ApiAiModel & { id: string };
export type AiChannelModel = ApiAiChannelModel & { id: string };
export type AiProviderDescriptor = ApiAiProviderDescriptor & {
    displayName: string;
    logoUrl?: string;
    provider: string;
};
export type AiProviderModelDescriptor = Omit<
    ApiAiProviderModelDescriptor,
    "catalog" | "modelId" | "parameterSchema" | "provider"
> & {
    catalog?: JsonObject;
    modelId: string;
    parameterSchema?: JsonObject;
    provider: string;
};
export type AiChannelTestResult = ApiAiChannelTestResult & { success: boolean };
export type AiModelImportResult = ApiAiModelImportResult & { channelId: string };
export type AiDefaultModel = ApiAiDefaultModel & { id: string };
export type AiToolDescriptor = ApiAiToolDescriptor & { key: string };
export type AiCapability = {
    description?: string;
    enabled: boolean;
    key: string;
    label?: string;
    modelCount?: number;
    source?: string;
    updatedAt?: string;
};

export type AiCapabilityModel = {
    capability?: string;
    displayName?: string;
    id: string;
    logicalName?: string;
    provider?: string;
    status?: string;
    updatedAt?: string;
    upstreamModelKey?: string;
};

export type AiOfficialModel = {
    capability?: string;
    provider?: string;
    upstreamModelKeys?: string[];
};
export type AiCatalogModel = {
    capabilities?: string[];
    contextWindow?: number;
    description?: string;
    displayName?: string;
    id: string;
    logicalName?: string;
    maxOutputTokens?: number;
    parameterSchema?: Record<string, unknown>;
    supportsReasoning?: boolean;
};
export type AiPriceRule = ApiAiPriceRule & { id: string };
export type AiQuotaPlan = ApiAiQuotaPlan & { id: string };
export type AiQuotaAssignment = ApiAiQuotaAssignment & { id: string };
export type AiPriceRuleInput = AiPriceRuleCreateRequest;
export type AiPriceRuleUpdateInput = AiPriceRuleUpdateRequest;
export type AiQuotaPlanInput = AiQuotaPlanCreateRequest;
export type AiQuotaPlanUpdateInput = AiQuotaPlanUpdateRequest;
export type AiQuotaAssignmentInput = AiQuotaAssignmentCreateRequest;
export type AiQuotaAssignmentUpdateInput = AiQuotaAssignmentUpdateRequest;
export type CatalogEntry = ApiCatalogEntry & { id: string };
export type CatalogEntryInput = CatalogEntryCreateRequest;
export type CatalogEntryUpdateInput = CatalogEntryUpdateRequest;

export type AgentSession = {
    createdAt?: string;
    defaultModelId?: string;
    id: string;
    lastMessageAt?: string;
    ownerId?: string;
    profile?: string;
    status?: string;
    title?: string;
    updatedAt?: string;
    workspaceId?: string;
};

export type AgentMessage = {
    assetIds?: string[];
    content?: Record<string, unknown>;
    createdAt?: string;
    id: string;
    role?: string;
    runId?: string;
    sessionId?: string;
    toolCalls?: Record<string, unknown>[];
    usage?: Record<string, unknown>;
};

export type AgentMessagePage = {
    items?: AgentMessage[];
    nextCursor?: string;
};

export type AgentSessionSummary = {
    active?: number;
    latestMessageAt?: string;
    total?: number;
    totalInputTokens?: number;
    totalOutputTokens?: number;
    totalTokens?: number;
};

export type Sandbox = {
    agentSessionId?: string;
    createdAt?: string;
    errorCode?: string;
    errorMessage?: string;
    expiresAt?: string;
    id: string;
    lastHeartbeatAt?: string;
    ownerId?: string;
    provider?: string;
    region?: string;
    runId?: string;
    startedAt?: string;
    status?: string;
    stoppedAt?: string;
    template?: string;
    workspaceId?: string;
    workspaceRoot?: string;
};

export type SandboxCreateInput = {
    agentSessionId?: string;
    provider?: string;
    region?: string;
    runId?: string;
    template?: string;
    ttlSeconds?: number;
};

export type SandboxExecInput = {
    command: string;
    riskLevel?: string;
    timeoutSeconds?: number;
    workdir?: string;
};

export type SandboxExecResult = {
    exitCode?: number;
    finishedAt?: string;
    operationId?: string;
    outputTruncated?: boolean;
    startedAt?: string;
    status?: string;
    stderr?: string;
    stdout?: string;
};

export type SandboxOperation = {
    approvalId?: string;
    command?: string;
    errorCode?: string;
    errorMessage?: string;
    exitCode?: number;
    finishedAt?: string;
    id: string;
    operationType?: string;
    outputTruncated?: boolean;
    sandboxId?: string;
    startedAt?: string;
    status?: string;
    stderr?: string;
    stderrRef?: string;
    stdout?: string;
    stdoutRef?: string;
    timeoutSeconds?: number;
};
export type MemoryPoolItem = {
    confidence?: number;
    createdAt?: string;
    generalizedContent?: string;
    id: string;
    layer?: string;
    memoryType?: string;
    nextReviewAt?: string;
    reviewedAt?: string;
    reviewerId?: string;
    safetyClass?: string;
    sourceOwnerCount?: number;
    sourceWorkspaceCount?: number;
    status?: string;
    summary?: string;
    supportCount?: number;
    title?: string;
    updatedAt?: string;
    validFrom?: string;
    validTo?: string;
};

export type MemoryJob = {
    createdAt?: string;
    errorCode?: string;
    failedItems?: number;
    finishedAt?: string;
    id: string;
    jobType?: string;
    processedItems?: number;
    scopeType?: string;
    startedAt?: string;
    status?: string;
    totalItems?: number;
};

export type MemoryVectorSpace = {
    dimension?: number;
    embeddingModelId?: string;
    id: string;
    metric?: string;
    modelKey?: string;
    status?: string;
    storageType?: string;
    tableName?: string;
    updatedAt?: string;
};

export type GenerationTask = {
    createdAt?: string;
    errorCode?: string;
    errorMessage?: string;
    finishedAt?: string;
    id: string;
    mediaType?: string;
    modelId?: string;
    modelName?: string;
    operation?: string;
    ownerId?: string;
    ownerName?: string;
    prompt?: string;
    providerRequestSent?: boolean;
    resultAssetIds?: string[];
    startedAt?: string;
    status?: string;
    workspaceId?: string;
    workspaceName?: string;
};

export type GenerationTaskNoteSource = "task" | "error-code";

export type FailedGenerationTask = GenerationTask & {
    adminNote?: string;
    adminNoteSource?: GenerationTaskNoteSource;
    adminNoteUpdatedAt?: string;
    adminNoteUpdatedBy?: string;
};

type GenerationTaskFailureSummary = {
    adminNote?: string;
    adminNoteSource?: GenerationTaskNoteSource;
    adminNoteUpdatedAt?: string;
    adminNoteUpdatedBy?: string;
    task: GenerationTask;
};

type GenerationTaskFailurePage = {
    items?: GenerationTaskFailureSummary[];
    nextCursor?: string;
};

export type GenerationTaskAttempt = {
    attemptNo?: number;
    channelId?: string;
    errorCode?: string;
    errorMessage?: string;
    finishedAt?: string;
    id: string;
    modelId?: string;
    providerRequestId?: string;
    providerTaskId?: string;
    startedAt?: string;
    status?: string;
    taskId?: string;
};

export type GenerationTaskStatus = {
    attempts?: GenerationTaskAttempt[];
    inputAssetIds?: string[];
    parentAssetId?: string;
    parentAssetName?: string;
    parentTaskId?: string;
    parentTaskPrompt?: string;
    runId?: string;
    sessionId?: string;
    settings?: Record<string, unknown>;
    task: GenerationTask;
};

export type GenerationTaskArchivedFile = {
    contentType?: string;
    fileId?: string;
    mediaType?: string;
    originalName?: string;
    size?: number;
};

export type GenerationTaskResult = {
    finishedAt?: string;
    message?: string;
    registrationState?: string;
    resultAssetIds?: string[];
    status?: string;
    storageFiles?: GenerationTaskArchivedFile[];
    taskId?: string;
};

type AssetFacet = {
    count?: number;
    key?: string;
};

export type AssetFacets = {
    kinds?: AssetFacet[];
    sources?: AssetFacet[];
    total?: number;
};

export type Asset = {
    contentType?: string;
    createdAt?: string;
    description?: string;
    durationMs?: number;
    generationTaskId?: string;
    height?: number;
    id: string;
    kind?: string;
    metadata?: Record<string, unknown>;
    name?: string;
    ownerId?: string;
    parentAssetId?: string;
    prompt?: string;
    size?: number;
    source?: string;
    status?: string;
    storageFileId?: string;
    tags?: string[];
    width?: number;
    workspaceId?: string;
};

export type Subject = {
    createdAt?: string;
    description?: string;
    id: string;
    kind?: string;
    name?: string;
    ownerId?: string;
    status?: string;
    visibility?: string;
    workspaceId?: string;
};

export type ActivitySubmission = ApiActivitySubmission & { id: string };

export type ActivitySubmissionPage = Omit<ApiActivitySubmissionPage, "items"> & {
    items?: ActivitySubmission[];
};

export type ActivityUpsertInput = ApiActivityUpsertRequest;

export type VoiceProfile = {
    consentReference?: string;
    createdAt?: string;
    designPrompt?: string;
    id: string;
    kind?: string;
    metadata?: Record<string, unknown>;
    name?: string;
    ownerId?: string;
    provider?: string;
    providerModelId?: string;
    providerVoiceId?: string;
    sourceAssetId?: string;
    status?: string;
    updatedAt?: string;
    verifiedAt?: string;
    visibility?: string;
    workspaceId?: string;
};

export type VoiceProfilePage = {
    emptyState?: string;
    generatedAt?: string;
    items?: VoiceProfile[];
    limit?: number;
    nextCursor?: string;
};

export type VoiceProfileCreateInput = {
    consentReference?: string;
    designPrompt?: string;
    kind?: string;
    metadata?: Record<string, unknown>;
    name?: string;
    sourceAssetId?: string;
};

export type VoiceProfileUpdateInput = {
    consentReference?: string;
    designPrompt?: string;
    metadata?: Record<string, unknown>;
    name?: string;
};

export type Work = {
    createdAt?: string;
    favoriteCount?: number;
    id: string;
    likeCount?: number;
    ownerId?: string;
    publishedAt?: string;
    status?: string;
    title?: string;
    viewCount?: number;
    visibility?: string;
};

export type Template = ApiTemplate & { id: string };

export type TemplateUpdateInput = Omit<TemplateUpdateRequest, "parameterSchema" | "settings"> & {
    parameterSchema?: JsonObject;
    settings?: JsonObject;
};

export type TemplateCreateInput = Omit<
    DraftCreateRequest,
    "coverAssetId" | "mediaType" | "parameterSchema" | "prompt" | "settings" | "title"
> & {
    categoryKey?: string;
    coverAssetId: string;
    mediaType: "image" | "video";
    parameterSchema?: JsonObject;
    prompt: string;
    settings?: JsonObject;
    title: string;
};

export type Activity = ApiActivity & {
    id: string;
    categoryKey?: string;
    prizes?: string;
};

async function getCollection<T>(path: string, params?: Record<string, unknown>): Promise<T[]> {
    const response = await axiosInstance.get<CollectionResponse<T>>(`${API_ROOT}${path}`, { params });

    return Array.isArray(response.data) ? response.data : (response.data.items ?? []);
}

async function getPage<T>(path: string, params?: Record<string, unknown>): Promise<PageResponse<T>> {
    return (await axiosInstance.get<PageResponse<T>>(`${API_ROOT}${path}`, { params })).data;
}

export async function listWorkspaceAiChannels(): Promise<AiChannel[]> {
    return (await apiClient.aiChannel.listAiChannels()).data as AiChannel[];
}

export async function createAiChannel(input: AiChannelInput): Promise<AiChannel> {
    return (
        await apiClient.aiChannel.createAiChannel({
            aiChannelCreateRequest: input as unknown as AiChannelCreateRequest,
        })
    ).data as AiChannel;
}

export async function updateAiChannel(name: string, input: AiChannelUpdateInput): Promise<AiChannel> {
    return (
        await apiClient.aiChannel.updateAiChannel({
            aiChannelUpdateRequest: input as unknown as AiChannelUpdateRequest,
            name,
        })
    ).data as AiChannel;
}

export async function deleteAiChannel(name: string): Promise<void> {
    await apiClient.aiChannel.deleteAiChannel({ name });
}

export async function testAiChannel(name: string, model?: string): Promise<AiChannelTestResult> {
    return (
        await apiClient.aiChannel.testAiChannel({
            aiChannelTestRequest: { model },
            name,
        })
    ).data as AiChannelTestResult;
}

export async function importAiChannelModels(name: string, modelKeys?: string[]): Promise<AiModelImportResult> {
    return (
        await apiClient.aiChannel.importAiChannelModels({
            aiModelImportRequest: { modelKeys: modelKeys ?? [] },
            name,
        })
    ).data as AiModelImportResult;
}

export async function listAiProviders(): Promise<AiProviderDescriptor[]> {
    return (await apiClient.aiProvider.listAiProviders()).data as AiProviderDescriptor[];
}

export async function listAiProviderModels(): Promise<AiProviderModelDescriptor[]> {
    return (await apiClient.aiProvider.listAiProviderModels()).data as AiProviderModelDescriptor[];
}

export async function listAiModels(): Promise<AiModel[]> {
    return (await apiClient.aiModel.listAiModels()).data as AiModel[];
}

export async function createAiModel(input: AiModelCreateInput): Promise<AiModel> {
    return (
        await apiClient.aiModel.createAiModel({
            aiModelCreateRequest: input as unknown as AiModelCreateRequest,
        })
    ).data as AiModel;
}

export async function updateAiModel(name: string, input: AiModelUpdateInput): Promise<AiModel> {
    return (
        await apiClient.aiModel.updateAiModel({
            aiModelUpdateRequest: input as unknown as AiModelUpdateRequest,
            name,
        })
    ).data as AiModel;
}

export async function deleteAiModel(name: string): Promise<void> {
    await apiClient.aiModel.deleteAiModel({ name });
}

export async function listAiChannelModels(): Promise<AiChannelModel[]> {
    return (await apiClient.aiChannelModel.listAiChannelModels()).data as AiChannelModel[];
}

export async function createAiChannelModel(input: AiChannelModelInput): Promise<AiChannelModel> {
    return (
        await apiClient.aiChannelModel.createAiChannelModel({
            aiChannelModelCreateRequest: input as unknown as AiChannelModelCreateRequest,
        })
    ).data as AiChannelModel;
}

export async function updateAiChannelModel(name: string, input: AiChannelModelUpdateInput): Promise<AiChannelModel> {
    return (
        await apiClient.aiChannelModel.updateAiChannelModel({
            aiChannelModelUpdateRequest: input as unknown as AiChannelModelUpdateRequest,
            name,
        })
    ).data as AiChannelModel;
}

export async function deleteAiChannelModel(name: string): Promise<void> {
    await apiClient.aiChannelModel.deleteAiChannelModel({ name });
}

export async function listAiDefaultModels(): Promise<AiDefaultModel[]> {
    return (await apiClient.aiDefaultModel.listAiDefaultModels()).data as AiDefaultModel[];
}

export async function putAiDefaultModel(capability: string, modelId: string): Promise<AiDefaultModel> {
    return (
        await apiClient.aiDefaultModel.putAiDefaultModel({
            aiDefaultModelRequest: { modelId },
            capability,
        })
    ).data as AiDefaultModel;
}

export async function listAiPriceRules(): Promise<AiPriceRule[]> {
    return (await apiClient.aiPriceRule.listAiPriceRules()).data as AiPriceRule[];
}

export async function createAiPriceRule(input: AiPriceRuleInput): Promise<AiPriceRule> {
    return (await apiClient.aiPriceRule.createAiPriceRule({ aiPriceRuleCreateRequest: input })).data as AiPriceRule;
}

export async function updateAiPriceRule(id: string, input: AiPriceRuleUpdateInput): Promise<AiPriceRule> {
    return (
        await apiClient.aiPriceRule.updateAiPriceRule({
            aiPriceRuleUpdateRequest: input,
            name: id,
        })
    ).data as AiPriceRule;
}

export async function deleteAiPriceRule(id: string): Promise<void> {
    await apiClient.aiPriceRule.deleteAiPriceRule({ name: id });
}

export async function listAiQuotaPlans(): Promise<AiQuotaPlan[]> {
    return (await apiClient.aiQuotaPlan.listAiQuotaPlans()).data as AiQuotaPlan[];
}

export async function createAiQuotaPlan(input: AiQuotaPlanInput): Promise<AiQuotaPlan> {
    return (await apiClient.aiQuotaPlan.createAiQuotaPlan({ aiQuotaPlanCreateRequest: input })).data as AiQuotaPlan;
}

export async function updateAiQuotaPlan(id: string, input: AiQuotaPlanUpdateInput): Promise<AiQuotaPlan> {
    return (
        await apiClient.aiQuotaPlan.updateAiQuotaPlan({
            aiQuotaPlanUpdateRequest: input,
            name: id,
        })
    ).data as AiQuotaPlan;
}

export async function deleteAiQuotaPlan(id: string): Promise<void> {
    await apiClient.aiQuotaPlan.deleteAiQuotaPlan({ name: id });
}

export async function listAiQuotaAssignments(): Promise<AiQuotaAssignment[]> {
    return (await apiClient.aiQuotaAssignment.listAiQuotaAssignments()).data as AiQuotaAssignment[];
}

export async function createAiQuotaAssignment(input: AiQuotaAssignmentInput): Promise<AiQuotaAssignment> {
    return (
        await apiClient.aiQuotaAssignment.createAiQuotaAssignment({
            aiQuotaAssignmentCreateRequest: input,
        })
    ).data as AiQuotaAssignment;
}

export async function updateAiQuotaAssignment(
    id: string,
    input: AiQuotaAssignmentUpdateInput,
): Promise<AiQuotaAssignment> {
    return (
        await apiClient.aiQuotaAssignment.updateAiQuotaAssignment({
            aiQuotaAssignmentUpdateRequest: input,
            name: id,
        })
    ).data as AiQuotaAssignment;
}

export async function deleteAiQuotaAssignment(id: string): Promise<void> {
    await apiClient.aiQuotaAssignment.deleteAiQuotaAssignment({ name: id });
}

export async function listCatalogEntries(kind?: string): Promise<CatalogEntry[]> {
    return getCollection<CatalogEntry>("/catalogentries", { kind });
}

export async function createCatalogEntry(input: CatalogEntryInput): Promise<CatalogEntry> {
    return (
        await apiClient.catalogEntry.createCatalogEntry({
            catalogEntryCreateRequest: input,
        })
    ).data as CatalogEntry;
}

export async function updateCatalogEntry(id: string, input: CatalogEntryUpdateInput): Promise<CatalogEntry> {
    return (
        await apiClient.catalogEntry.updateCatalogEntry({
            catalogEntryUpdateRequest: input,
            name: id,
        })
    ).data as CatalogEntry;
}

export async function deleteCatalogEntry(id: string): Promise<void> {
    await apiClient.catalogEntry.deleteCatalogEntry({ name: id });
}

export async function listAiTools(): Promise<AiToolDescriptor[]> {
    return getCollection<AiToolDescriptor>("/catalogs/-/tools");
}

export async function listAiCapabilities(): Promise<AiCapability[]> {
    return getCollection<AiCapability>("/capabilities");
}

// 能力下钻只返回官方矩阵内的可用模型，与卡片计数同源。
export async function listAiCapabilityModels(key: string): Promise<AiCapabilityModel[]> {
    return getCollection<AiCapabilityModel>(`/capabilities/${encodeURIComponent(key)}/models`);
}

// 官方模型矩阵是前台白名单的唯一事实源，不带可用性过滤。
export async function listOfficialModelMatrix(): Promise<AiOfficialModel[]> {
    return getCollection<AiOfficialModel>("/capabilities/-/official-matrix");
}

// 用户模型目录只返回有启用渠道的模型，普通账号可直接读取。
export async function listAiCatalogModels(): Promise<AiCatalogModel[]> {
    return getCollection<AiCatalogModel>("/catalogs/-/models");
}

export async function updateAiCapabilityStatus(key: string, enabled: boolean): Promise<AiCapability> {
    return (
        await axiosInstance.put<AiCapability>(`${API_ROOT}/capabilities/${encodeURIComponent(key)}/status`, {
            enabled,
        })
    ).data;
}

export async function getAgentSessionSummary(): Promise<AgentSessionSummary> {
    return (await axiosInstance.get<AgentSessionSummary>(`${API_ROOT}/agentsessions/-/all-summary`)).data;
}

export async function listAgentMessages(id: string): Promise<AgentMessagePage> {
    return (await axiosInstance.get<AgentMessagePage>(`${API_ROOT}/agentsessions/${id}/messages`)).data;
}

export async function listAgentSessions(limit = 100): Promise<PageResponse<AgentSession>> {
    return getPage<AgentSession>("/agentsessions/-/all", { limit });
}

// 普通用户只读取自己的会话列表，避免命中平台管理接口。
export async function listMyAgentSessions(limit = 100): Promise<PageResponse<AgentSession>> {
    return getPage<AgentSession>("/agentsessions/-/mine", { limit });
}

// 用户范围汇总与本人会话口径保持一致。
export async function getMyAgentSessionSummary(): Promise<AgentSessionSummary> {
    return (await axiosInstance.get<AgentSessionSummary>(`${API_ROOT}/agentsessions/-/summary`)).data;
}

export async function listSandboxes(limit = 100): Promise<PageResponse<Sandbox>> {
    return getPage<Sandbox>("/sandboxes/-/all", { limit });
}

// 普通用户只读取自己的沙箱，详情接口继续按 owner 校验。
export async function listMySandboxes(limit = 100): Promise<PageResponse<Sandbox>> {
    return getPage<Sandbox>("/sandboxes/-/mine", { limit });
}

export async function getSandbox(id: string): Promise<Sandbox> {
    return (await axiosInstance.get<Sandbox>(`${API_ROOT}/sandboxes/${id}/view`)).data;
}

export async function execSandbox(id: string, input: SandboxExecInput): Promise<SandboxExecResult> {
    return (await axiosInstance.post<SandboxExecResult>(`${API_ROOT}/sandboxes/${id}/-/exec`, input)).data;
}

export async function stopSandbox(id: string): Promise<Sandbox> {
    return (await axiosInstance.post<Sandbox>(`${API_ROOT}/sandboxes/${id}/-/stop`)).data;
}

export async function resumeSandbox(id: string): Promise<Sandbox> {
    return (await axiosInstance.post<Sandbox>(`${API_ROOT}/sandboxes/${id}/-/resume`)).data;
}

export async function deleteSandbox(id: string): Promise<void> {
    await axiosInstance.delete(`${API_ROOT}/sandboxes/${id}`);
}

export async function listSandboxOperations(id: string, limit = 100): Promise<SandboxOperation[]> {
    return (
        (
            await axiosInstance.get<PageResponse<SandboxOperation>>(`${API_ROOT}/sandboxes/${id}/operations`, {
                params: { limit },
            })
        ).data.items ?? []
    );
}

export async function listMemoryPool(status = "published", limit = 100): Promise<MemoryPoolItem[]> {
    return (await getPage<MemoryPoolItem>("/memories/-/pool", { limit, status })).items ?? [];
}

export type MemoryReviewInput = {
    generalizedContent?: string;
    reason?: string;
    summary?: string;
};

export async function approveMemory(id: string, input: MemoryReviewInput = {}): Promise<MemoryPoolItem> {
    return (await axiosInstance.post<MemoryPoolItem>(`${API_ROOT}/memories/${id}/-/approve`, input)).data;
}

export async function rejectMemory(id: string, input: MemoryReviewInput = {}): Promise<MemoryPoolItem> {
    return (await axiosInstance.post<MemoryPoolItem>(`${API_ROOT}/memories/${id}/-/reject`, input)).data;
}

export async function publishMemory(id: string): Promise<MemoryPoolItem> {
    return (await axiosInstance.post<MemoryPoolItem>(`${API_ROOT}/memories/${id}/-/publish`)).data;
}

export async function listMemoryJobs(limit = 100): Promise<MemoryJob[]> {
    return (await getPage<MemoryJob>("/memoryjobs/-/all", { limit })).items ?? [];
}

export async function listMemoryVectorSpaces(): Promise<MemoryVectorSpace[]> {
    return getCollection<MemoryVectorSpace>("/memoryvectorspaces");
}

export async function listGenerationTasks(limit = 100): Promise<PageResponse<GenerationTask>> {
    return getPage<GenerationTask>("/generationtasks/-/all", { limit });
}

// 管理端失败任务列表只返回失败状态，并附带可检索的排查备注。
export async function listFailedGenerationTasks(limit = 100): Promise<PageResponse<FailedGenerationTask>> {
    const page = (
        await axiosInstance.get<GenerationTaskFailurePage>(`${API_ROOT}/generationtasks/-/failed`, {
            params: { limit },
        })
    ).data;

    return {
        items: (page.items ?? []).map(failedTask),
        nextCursor: page.nextCursor,
    };
}

// 用户范围任务列表只返回当前身份发起的生成任务。
export async function listMyGenerationTasks(limit = 100): Promise<PageResponse<GenerationTask>> {
    return getPage<GenerationTask>("/generationtasks/-/mine", { limit });
}

// 备注保存后返回同一失败任务视图，列表刷新仍以服务端为准。
export async function updateGenerationTaskNote(
    id: string,
    note: string,
    applyToSameError = false,
): Promise<FailedGenerationTask> {
    const item = (
        await axiosInstance.put<GenerationTaskFailureSummary>(`${API_ROOT}/generationtasks/${id}/note`, {
            note,
            applyToSameError,
        })
    ).data;

    return failedTask(item);
}

function failedTask(item: GenerationTaskFailureSummary): FailedGenerationTask {
    return {
        ...item.task,
        adminNote: item.adminNote,
        adminNoteSource: item.adminNoteSource,
        adminNoteUpdatedAt: item.adminNoteUpdatedAt,
        adminNoteUpdatedBy: item.adminNoteUpdatedBy,
    };
}

export async function getGenerationTaskStatus(id: string): Promise<GenerationTaskStatus> {
    return (await axiosInstance.get<GenerationTaskStatus>(`${API_ROOT}/generationtasks/${id}/status`)).data;
}

export async function getGenerationTaskResult(id: string): Promise<GenerationTaskResult> {
    return (await axiosInstance.get<GenerationTaskResult>(`${API_ROOT}/generationtasks/${id}/result`)).data;
}

// 复用现有任务重试接口，后端仍校验任务发起人和工作区。
export async function retryGenerationTask(id: string): Promise<GenerationTask> {
    return (
        await axiosInstance.post<GenerationTask>(
            `${API_ROOT}/generationtasks/${encodeURIComponent(id)}/-/retry`,
            undefined,
            { headers: csrfHeaders() },
        )
    ).data;
}

export async function getAssetFacets(): Promise<AssetFacets> {
    return (await axiosInstance.get<AssetFacets>(`${API_ROOT}/assets/-/all-facets`)).data;
}

export async function listAssets(limit = 100, kind?: string, source?: string): Promise<PageResponse<Asset>> {
    return getPage<Asset>("/assets/-/all", { kind, limit, source });
}

export async function getAsset(id: string): Promise<Asset> {
    return (await axiosInstance.get<Asset>(`${API_ROOT}/assets/${id}/view`)).data;
}

export async function listSubjects(limit = 100): Promise<PageResponse<Subject>> {
    return getPage<Subject>("/subjects/-/all", { limit });
}

export async function getSubject(id: string): Promise<Subject> {
    return (await axiosInstance.get<Subject>(`${API_ROOT}/subjects/${id}/view`)).data;
}

export async function listExploreWorks(
    limit = 100,
    category?: string | null,
    cursor?: string | null,
): Promise<PageResponse<Work>> {
    return getPage<Work>("/works/-/all", { category: category ?? undefined, cursor: cursor ?? undefined, limit });
}

export async function listTemplates(
    limit = 100,
    category?: string | null,
    status?: string,
    cursor?: string | null,
    q?: string,
    mediaType?: string,
): Promise<PageResponse<Template>> {
    const response = await apiClient.creationContent.listAllTemplates({
        category: category ?? undefined,
        cursor: cursor ?? undefined,
        limit,
        mediaType,
        q: q?.trim() || undefined,
        status,
    });

    return {
        items: (response.data.items ?? []) as Template[],
        nextCursor: response.data.nextCursor,
    };
}

export async function createTemplate(input: TemplateCreateInput): Promise<Template> {
    const response = await apiClient.creationContent.createTemplate(
        { draftCreateRequest: input as DraftCreateRequest },
        { headers: csrfHeaders() },
    );

    return response.data as Template;
}

export async function updateTemplate(id: string, input: TemplateUpdateInput): Promise<Template> {
    const response = await apiClient.creationContent.updateTemplate(
        { name: id, templateUpdateRequest: input as TemplateUpdateRequest },
        { headers: csrfHeaders() },
    );

    return response.data as Template;
}

export async function listActivities(
    limit = 100,
    cursor?: string | null,
    q?: string,
    status?: string,
    category?: string,
): Promise<PageResponse<Activity>> {
    return (
        await apiClient.activity.listAllActivities({
            category,
            cursor: cursor ?? undefined,
            limit,
            q: q?.trim() || undefined,
            status,
        })
    ).data as PageResponse<Activity>;
}

export async function createActivity(input: ActivityUpsertInput): Promise<Activity> {
    const response = await apiClient.activity.createActivity(
        { activityUpsertRequest: input },
        { headers: csrfHeaders() },
    );

    return response.data as Activity;
}

export async function updateActivity(id: string, input: ActivityUpsertInput): Promise<Activity> {
    const response = await apiClient.activity.updateActivity(
        { activityUpsertRequest: input, name: id },
        { headers: csrfHeaders() },
    );

    return response.data as Activity;
}

export async function listActivitySubmissions(
    activityId: string,
    options: { cursor?: string | null; limit?: number; q?: string; status?: string } = {},
): Promise<ActivitySubmissionPage> {
    return (
        await apiClient.activity.listActivitySubmissionQueue({
            cursor: options.cursor ?? undefined,
            limit: options.limit ?? 100,
            name: activityId,
            q: options.q?.trim() || undefined,
            status: options.status,
        })
    ).data as ActivitySubmissionPage;
}

export async function reviewActivitySubmission(
    activityId: string,
    submissionId: string,
    action: "approve" | "reject",
    reviewNote?: string,
): Promise<ActivitySubmission> {
    const request = { activitySubmissionReviewRequest: { reviewNote } };
    const options = { headers: csrfHeaders() };
    const response =
        action === "approve"
            ? await apiClient.activity.approveActivitySubmission(
                  { name: activityId, submissionId, ...request },
                  options,
              )
            : await apiClient.activity.rejectActivitySubmission(
                  { name: activityId, submissionId, ...request },
                  options,
              );

    return response.data as ActivitySubmission;
}

export type ContentKind = "activities" | "templates" | "works";

export type ContentReviewAction = "approve" | "archive" | "publish" | "reject" | "unpublish";

export async function changeContentStatus(kind: ContentKind, id: string, action: ContentReviewAction): Promise<void> {
    await axiosInstance.post(`${API_ROOT}/${kind}/${id}/${action}`, undefined, { headers: csrfHeaders() });
}

export type TemplateReviewInput = Pick<ApiTemplateReviewRequest, "reviewNote">;

export async function approveAndPublishTemplate(id: string): Promise<Template> {
    const response = await apiClient.creationContent.approveAndPublishTemplate(
        { name: id },
        { headers: csrfHeaders() },
    );

    return response.data as Template;
}

export async function rejectTemplate(id: string, input: TemplateReviewInput): Promise<Template> {
    const response = await apiClient.creationContent.rejectTemplate(
        { name: id, templateReviewRequest: input },
        { headers: csrfHeaders() },
    );

    return response.data as Template;
}

// 软删除作品，删除后从全部读取路径隐藏。
export async function deleteWork(id: string): Promise<void> {
    await axiosInstance.delete(`${API_ROOT}/works/${encodeURIComponent(id)}`, { headers: csrfHeaders() });
}

// 管理端音色列表包含归档和停用记录，供巡检与恢复使用。
export async function listAllVoices(limit = 100): Promise<VoiceProfilePage> {
    return (await axiosInstance.get<VoiceProfilePage>(`${API_ROOT}/voices/-/all`, { params: { limit } })).data;
}

// 我的音色单独查询，避免前端二次过滤与后端口径不一致。
export async function listMyVoices(limit = 100): Promise<VoiceProfilePage> {
    return (await axiosInstance.get<VoiceProfilePage>(`${API_ROOT}/voices/-/mine`, { params: { limit } })).data;
}

// 公开音色只含已发布可用记录，供创作页试听选择。
export async function listPublicVoices(limit = 100): Promise<VoiceProfilePage> {
    return (await axiosInstance.get<VoiceProfilePage>(`${API_ROOT}/voices/-/public`, { params: { limit } })).data;
}

export type VoicePreviewInput = {
    language?: string;
    text?: string;
};

type VoicePreviewResult = {
    url: string;
};

// 试听按需调用后端 TTS，返回有效期内的真实音频地址。
export async function previewVoice(id: string, input: VoicePreviewInput = {}): Promise<string> {
    return (await axiosInstance.post<VoicePreviewResult>(`${API_ROOT}/voices/${id}/preview`, input)).data.url;
}

export async function createVoice(input: VoiceProfileCreateInput): Promise<VoiceProfile> {
    return (await axiosInstance.post<VoiceProfile>(`${API_ROOT}/voices/-/create`, input)).data;
}

// 管理端编辑可越过 owner 限制，但仍受归档状态约束。
export async function updateManagedVoice(id: string, input: VoiceProfileUpdateInput): Promise<VoiceProfile> {
    return (await axiosInstance.put<VoiceProfile>(`${API_ROOT}/voices/${id}/manage`, input)).data;
}

// 普通用户只能编辑本人音色，后端仍会校验 owner。
export async function updateVoice(id: string, input: VoiceProfileUpdateInput): Promise<VoiceProfile> {
    return (await axiosInstance.put<VoiceProfile>(`${API_ROOT}/voices/${id}`, input)).data;
}

export async function publishVoice(id: string): Promise<VoiceProfile> {
    return (await axiosInstance.post<VoiceProfile>(`${API_ROOT}/voices/${id}/publish`)).data;
}

// 管理端归档用于违规下架，与用户自助归档分开审计。
export async function archiveManagedVoice(id: string): Promise<VoiceProfile> {
    return (await axiosInstance.post<VoiceProfile>(`${API_ROOT}/voices/${id}/manage/archive`)).data;
}

// 用户自助归档仅处理本人音色，与管理端违规下架分开审计。
export async function archiveVoice(id: string): Promise<VoiceProfile> {
    return (await axiosInstance.post<VoiceProfile>(`${API_ROOT}/voices/${id}/archive`)).data;
}

// 管理端物理删除已归档或已停用的非系统音色。
export async function deleteManagedVoice(id: string): Promise<void> {
    await axiosInstance.delete(`${API_ROOT}/voices/${id}/manage`);
}

// 用户物理删除本人已归档或已停用的非系统音色。
export async function deleteVoice(id: string): Promise<void> {
    await axiosInstance.delete(`${API_ROOT}/voices/${id}`);
}

// 停用只关闭试听和选择入口，不删除音色数据。
export async function disableVoice(id: string): Promise<VoiceProfile> {
    return (await axiosInstance.post<VoiceProfile>(`${API_ROOT}/voices/${id}/disable`)).data;
}
