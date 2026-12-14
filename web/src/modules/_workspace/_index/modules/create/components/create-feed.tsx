"use client";

import { type ReactNode, useEffect, useMemo, useRef, useState } from "react";

import Image from "next/image";
import { useRouter } from "next/navigation";

import type { GenerationTaskSummary } from "@pudans-dev/api-client";
import { useInfiniteQuery, useMutation, useQueryClient } from "@tanstack/react-query";
import { ArrowRightIcon, BrowseGalleryIcon, CalendarIcon, EditIcon, FileIcon } from "tdesign-icons-react";
import { Button, Loading, Tag } from "tdesign-react";

import { GlobalDialog, confirmGlobalDialog } from "@/components/ui";
import { CONSOLE_WORKSPACE_KEY } from "@/composables/workspace-navigation";
import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { useEventCallback } from "@/hooks/utils/use-event-callback";
import { useIntersectionObserver } from "@/hooks/utils/use-intersection-observer";
import { consoleErrorMessage } from "@/modules/_workspace/_console/composables/_errors";
import type { Activity, Template } from "@/modules/_workspace/_console/modules/dans/composables/_dans";
import { listMyPublishedWorks } from "@/modules/_workspace/_index/composables/_work";
import { listWorkspaceAssets } from "@/modules/_workspace/_index/composables/_workspace-assets";
import { ExploreKindIcon } from "@/modules/_workspace/_index/modules/explore/components/explore-kind-icon";
import { type ExploreItem, listExploreFeed } from "@/modules/_workspace/_index/modules/explore/composables/_explore";
import { indexActivityHref } from "@/routes/(_workspace)/(_index)/paths";
import { reconcileGenerationTasks } from "@/stores/_workspace/task-store";

import {
    type ComposerMediaMode,
    type ComposerModelOption,
    type ComposerTemplatePreset,
    composerBackgroundOptions,
    composerDurationBounds,
    composerRatioOptions,
    composerResolutionOptions,
    findComposerModelOption,
} from "../../../components/floating-chat-composer/composer-types";
import {
    CREATE_MY_PUBLISHED_WORKS_QUERY_KEY,
    CREATE_MY_TEMPLATES_QUERY_KEY,
    CREATE_PAGE_SIZE,
    CREATE_PUBLIC_WORKS_QUERY_KEY,
    CREATE_RESULT_ASSETS_QUERY_KEY,
    CREATE_SECTIONS,
    CREATE_TEMPLATES_QUERY_ROOT,
    type CreateMediaFilter,
    type CreateSection,
} from "../composables/_create";
import { useCreationTasks } from "../composables/_generation";
import {
    archiveOwnedTemplate,
    listMyTemplates,
    listPublicActivities,
    listPublicTemplates,
    submitOwnedTemplate,
} from "../composables/_public-content";
import styles from "../styles/create-view.module.css";
import { AssetCoverImage } from "./asset-cover-image";
import { CreateShowcaseFeed } from "./create-showcase-feed";
import { TemplateOwnerEditDialog } from "./template-owner-edit-dialog";

function FeedNotice({ error }: { error: unknown }) {
    // 错误提示复用统一解析，保留后端返回的可读文案。
    return <div className={styles.feedNotice}>{consoleErrorMessage(error)}</div>;
}

type ContentConsoleTab = "activities" | "templates";

function contentConsoleHref(tab: ContentConsoleTab, id: string): string {
    const params = new URLSearchParams({ dans: "creation-content", id, tab });

    return `/workspace/${CONSOLE_WORKSPACE_KEY}?${params.toString()}`;
}

type FeedStateProps = {
    copy: string;
    icon: ReactNode;
    title: string;
};

function FeedState({ copy, icon, title }: FeedStateProps) {
    // 空态与加载态共用布局，减少切换时的视觉跳变。
    return (
        <div className={styles.feedState}>
            <span aria-hidden className={styles.feedStateIcon}>
                {icon}
            </span>
            <span className={styles.feedStateTitle}>{title}</span>
            <span className={styles.feedStateCopy}>{copy}</span>
        </div>
    );
}

function DiscoverFeed({
    mediaType,
    modelsByMediaMode,
}: {
    mediaType: CreateMediaFilter;
    modelsByMediaMode: TemplateModels;
}) {
    // 公开作品与本人的生成任务共用同一个网格，状态卡片排在前列便于查看进度。
    const queryClient = useQueryClient();
    const worksQuery = useInfiniteQuery({
        queryFn: ({ pageParam }) => listExploreFeed(mediaType, pageParam, CREATE_PAGE_SIZE),
        initialPageParam: null as string | null,
        getNextPageParam: (lastPage) => lastPage.nextCursor ?? null,
        queryKey: [...CREATE_PUBLIC_WORKS_QUERY_KEY, mediaType],
    });
    const myPublishedWorksQuery = useInfiniteQuery({
        queryFn: ({ pageParam }) => listMyPublishedWorks(CREATE_PAGE_SIZE, pageParam),
        initialPageParam: null as string | null,
        getNextPageParam: (lastPage) => lastPage.nextCursor ?? null,
        queryKey: CREATE_MY_PUBLISHED_WORKS_QUERY_KEY,
    });
    const { query: tasksQuery, tasks: allTasks } = useCreationTasks(24);
    const resultAssetsQuery = useInfiniteQuery({
        queryFn: ({ pageParam }) => listWorkspaceAssets({ cursor: pageParam, limit: CREATE_PAGE_SIZE }),
        initialPageParam: null as string | null,
        getNextPageParam: (lastPage) => lastPage.nextCursor ?? null,
        queryKey: CREATE_RESULT_ASSETS_QUERY_KEY,
    });
    const normalizedMediaType = mediaType.toLowerCase();
    const works = useMemo(() => {
        const unique = new Map<string, ExploreItem>();

        worksQuery.data?.pages.forEach((page) => {
            page.items?.forEach((item) => {
                if (!unique.has(item.assetId)) {
                    unique.set(item.assetId, item);
                }
            });
        });

        return [...unique.values()].filter((item): item is ExploreItem & { workId: string } => Boolean(item.workId));
    }, [worksQuery.data]);
    const myPublishedWorks = useMemo(
        () => flattenPages(myPublishedWorksQuery.data?.pages ?? []),
        [myPublishedWorksQuery.data],
    );
    const resultAssets = useMemo(() => flattenPages(resultAssetsQuery.data?.pages ?? []), [resultAssetsQuery.data]);
    const myPublishedWorkIds = useMemo(
        () => new Set(myPublishedWorks.flatMap((work) => (work.id ? [work.id] : []))),
        [myPublishedWorks],
    );
    const tasks = allTasks.filter(
        (task: GenerationTaskSummary) => mediaType === "ALL" || task.mediaType?.toLowerCase() === normalizedMediaType,
    );
    const error = worksQuery.error ?? tasksQuery.error ?? myPublishedWorksQuery.error ?? resultAssetsQuery.error;
    const loading = worksQuery.isPending || (tasksQuery.isPending && works.length === 0);
    const hasContent = works.length > 0 || tasks.length > 0;
    const hasMore =
        worksQuery.hasNextPage ||
        myPublishedWorksQuery.hasNextPage ||
        resultAssetsQuery.hasNextPage ||
        tasksQuery.hasNextPage;
    const loadingMore =
        worksQuery.isFetchingNextPage ||
        myPublishedWorksQuery.isFetchingNextPage ||
        resultAssetsQuery.isFetchingNextPage ||
        tasksQuery.isFetchingNextPage;
    const loadMore = useEventCallback(() => {
        const requests: Promise<unknown>[] = [];

        if (worksQuery.hasNextPage) {
            requests.push(worksQuery.fetchNextPage());
        }
        if (myPublishedWorksQuery.hasNextPage) {
            requests.push(myPublishedWorksQuery.fetchNextPage());
        }
        if (resultAssetsQuery.hasNextPage) {
            requests.push(resultAssetsQuery.fetchNextPage());
        }
        if (tasksQuery.hasNextPage) {
            requests.push(tasksQuery.fetchNextPage());
        }
        void Promise.allSettled(requests);
    });
    const { ref: loadMoreRef, isIntersecting: loadMoreVisible } = useIntersectionObserver<HTMLDivElement>({
        rootMargin: "320px",
    });
    useEffect(() => {
        reconcileGenerationTasks(allTasks, queryClient);
    }, [allTasks, queryClient]);
    useEffect(() => {
        if (loadMoreVisible && hasMore && !loadingMore) {
            loadMore();
        }
    }, [hasMore, loadMore, loadMoreVisible, loadingMore]);

    return (
        <>
            {error ? <FeedNotice error={error} /> : null}
            {loading ? (
                <FeedState
                    copy="正在读取公开作品与你的生成任务。"
                    icon={<Loading loading size="18px" />}
                    title="正在加载创作内容"
                />
            ) : !hasContent ? (
                error ? null : (
                    <FeedState
                        copy="在下方输入框描述创意，生成的作品会出现在这里。"
                        icon={<BrowseGalleryIcon size={22} />}
                        title="还没有创作内容"
                    />
                )
            ) : (
                <>
                    <CreateShowcaseFeed
                        items={works}
                        mediaType={mediaType}
                        modelsByMediaMode={modelsByMediaMode}
                        myPublishedWorkIds={myPublishedWorkIds}
                        myPublishedWorks={myPublishedWorks}
                        resultAssets={resultAssets}
                        tasks={tasks}
                    />
                    <div aria-hidden className="h-px w-full" ref={loadMoreRef} />
                    {hasMore ? (
                        <div className="mt-4 flex justify-center">
                            <Button loading={loadingMore} onClick={loadMore} size="small" variant="outline">
                                加载更多
                            </Button>
                        </div>
                    ) : null}
                </>
            )}
        </>
    );
}

function flattenPages<T>(pages: readonly { items?: T[] }[]): T[] {
    const unique = new Map<string, T>();

    for (const page of pages) {
        for (const item of page.items ?? []) {
            const key = pageItemKey(item);

            if (key && !unique.has(key)) {
                unique.set(key, item);
            }
        }
    }

    return [...unique.values()];
}

function pageItemKey(item: unknown): string | undefined {
    if (typeof item !== "object" || item === null) {
        return undefined;
    }
    if ("assetId" in item && typeof item.assetId === "string") {
        return item.assetId;
    }
    if ("id" in item && typeof item.id === "string") {
        return item.id;
    }

    return undefined;
}

type TemplateModels = Partial<Record<ComposerMediaMode, readonly ComposerModelOption[]>>;

export type TemplateScope = "mine" | "public";

const TEMPLATE_STATUS_LABELS: Record<string, string> = {
    approved: "已通过",
    archived: "已归档",
    draft: "草稿",
    published: "已上架",
    rejected: "已驳回",
    submitted: "审核中",
};

type TemplateStatusTheme = "danger" | "default" | "primary" | "success" | "warning";

function templateStatusLabel(status?: string, visibility?: string): string {
    if (status === "published" && visibility === "private") {
        return "已保存";
    }

    return status ? (TEMPLATE_STATUS_LABELS[status] ?? status) : "未知";
}

function templateStatusTheme(status?: string, visibility?: string): TemplateStatusTheme {
    if (status === "published" && visibility === "private") {
        return "default";
    }
    if (status === "rejected") {
        return "danger";
    }
    if (status === "submitted") {
        return "warning";
    }
    if (status === "published") {
        return "success";
    }
    if (status === "approved") {
        return "primary";
    }

    return "default";
}

function templateReviewNote(template: Template): string | undefined {
    const reviewNote = template.metadata?.reviewNote;

    return typeof reviewNote === "string" && reviewNote.trim() ? reviewNote.trim() : undefined;
}

type TemplateParameter = {
    key: string;
    label: string;
    value: string;
};

function templateString(value: unknown): string | undefined {
    return typeof value === "string" && value.trim() ? value.trim() : undefined;
}

function templateNumber(value: unknown): number | undefined {
    return typeof value === "number" && Number.isFinite(value) ? value : undefined;
}

function templatePrompt(template: Template): string {
    return templateString(template.prompt) ?? "";
}

function templateModelId(template: Template): string | undefined {
    return templateString(template.settings?.modelId) ?? templateString(template.metadata?.modelId);
}

function templateModelLabel(template: Template, modelsByMediaMode: TemplateModels): string {
    const modelId = templateModelId(template);

    if (!modelId) {
        return "未标注";
    }

    const options = [...(modelsByMediaMode.image ?? []), ...(modelsByMediaMode.video ?? [])];

    return findComposerModelOption(options, modelId)?.label ?? "该模型暂不可用";
}

function templateParameters(template: Template): TemplateParameter[] {
    const settings = template.settings ?? {};
    const parameters: TemplateParameter[] = [];
    const duration = templateNumber(settings.duration);

    if (template.mediaType === "video" && duration) {
        parameters.push({ key: "duration", label: "时长", value: `${duration} 秒` });
    }

    const ratio = templateString(settings.ratio);

    if (ratio) {
        parameters.push({ key: "ratio", label: "比例", value: ratio });
    }

    const resolution = templateString(settings.resolution);

    if (resolution) {
        parameters.push({ key: "resolution", label: "分辨率", value: resolution });
    }

    const quantity = templateNumber(settings.quantity);

    if (quantity && quantity > 1) {
        parameters.push({ key: "quantity", label: "数量", value: `${quantity} 张` });
    }

    return parameters.slice(0, 4);
}

function templateMediaMode(template: Template): "image" | "video" | null {
    return template.mediaType === "image" || template.mediaType === "video" ? template.mediaType : null;
}

// 只带入目标模型声明过的比例、分辨率与时长，避免模板参数越界覆盖默认值。
function templateComposerSettings(
    template: Template,
    mediaMode: "image" | "video",
    modelsByMediaMode: TemplateModels,
): ComposerTemplatePreset["settings"] {
    const settings = template.settings ?? {};
    const modelId = templateModelId(template);
    const model = findComposerModelOption(modelsByMediaMode[mediaMode] ?? [], modelId) ?? modelId;
    const result: NonNullable<ComposerTemplatePreset["settings"]> = {};
    const ratio = templateString(settings.ratio);

    if (ratio && composerRatioOptions(model, mediaMode).includes(ratio)) {
        result.ratio = ratio;
    }

    const resolution = templateString(settings.resolution);

    if (resolution && composerResolutionOptions(model, mediaMode).includes(resolution)) {
        result.resolution = resolution;
    }

    if (mediaMode === "video") {
        const duration = templateNumber(settings.duration);
        const bounds = composerDurationBounds(model, mediaMode);

        if (duration && duration >= bounds.min && duration <= bounds.max) {
            result.duration = duration;
        }
    }

    const background = templateString(settings.background);

    if (background && composerBackgroundOptions(model, mediaMode).some((option) => option.value === background)) {
        result.background = background;
    }

    return result;
}

function canUseTemplate(template: Template, modelsByMediaMode: TemplateModels): boolean {
    const mediaMode = templateMediaMode(template);

    return Boolean(mediaMode && templatePrompt(template) && (modelsByMediaMode[mediaMode]?.length ?? 0) > 0);
}

function templatePresetOf(template: Template, modelsByMediaMode: TemplateModels): ComposerTemplatePreset | null {
    const mediaMode = templateMediaMode(template);
    const prompt = templatePrompt(template);

    if (!mediaMode || !prompt) {
        return null;
    }

    return {
        key: crypto.randomUUID(),
        mediaMode,
        modelId: templateModelId(template),
        prompt,
        settings: templateComposerSettings(template, mediaMode, modelsByMediaMode),
    };
}

const TEMPLATE_VIDEO_PREVIEW_SEEK_SECONDS = 0.1;

function TemplateCover({
    action,
    large = false,
    template,
    title,
}: {
    action?: boolean;
    large?: boolean;
    template: Template;
    title: string;
}) {
    const coverUrl = templateString(template.metadata?.previewUrl);
    const videoUrl = template.mediaType === "video" ? templateString(template.metadata?.previewVideoUrl) : undefined;
    const [failedUrl, setFailedUrl] = useState<string | null>(null);
    const [videoFailed, setVideoFailed] = useState(false);
    const failed = Boolean(coverUrl) && failedUrl === coverUrl;
    const showVideo = Boolean(videoUrl) && !videoFailed;
    const showCover = Boolean(coverUrl) && !failed;

    return (
        <span className={large ? styles.templatePreviewCover : styles.templateCover}>
            {showVideo ? (
                <video
                    aria-label={`${title} 视频预览`}
                    autoPlay={large}
                    className={styles.templateCoverVideo}
                    controls={large}
                    loop={large}
                    muted
                    onError={() => setVideoFailed(true)}
                    onLoadedMetadata={(event) => {
                        if (large) {
                            return;
                        }
                        const duration = event.currentTarget.duration;
                        if (Number.isFinite(duration)) {
                            event.currentTarget.currentTime = Math.min(TEMPLATE_VIDEO_PREVIEW_SEEK_SECONDS, duration);
                        }
                    }}
                    playsInline
                    poster={showCover ? coverUrl : undefined}
                    preload="metadata"
                    src={videoUrl}
                />
            ) : showCover ? (
                <Image
                    alt={`${title} 预览封面`}
                    className={styles.templateCoverImage}
                    fill
                    onError={() => setFailedUrl(coverUrl ?? null)}
                    sizes={large ? "min(960px, 100vw)" : "(max-width: 767px) 100vw, (max-width: 1279px) 50vw, 33vw"}
                    src={coverUrl as string}
                    unoptimized
                />
            ) : (
                <span aria-hidden className={styles.templateCoverFallback}>
                    <FileIcon size={large ? 42 : 30} />
                </span>
            )}
            <span aria-hidden className={styles.templateCoverShade} />
            <span className={styles.templateMediaBadge}>
                <ExploreKindIcon kind={template.mediaType} size={12} />
                {mediaTypeLabel(template.mediaType)}
            </span>
            {action ? (
                <span aria-hidden className={styles.templateHoverAction}>
                    <ArrowRightIcon size={15} />
                    使用此模板
                </span>
            ) : null}
        </span>
    );
}

function TemplatePreviewDialog({
    canUse,
    footer,
    modelsByMediaMode,
    onClose,
    open,
    showUseNotice = true,
    template,
}: {
    canUse: boolean;
    footer: ReactNode;
    modelsByMediaMode: TemplateModels;
    onClose: () => void;
    open: boolean;
    showUseNotice?: boolean;
    template: Template | null;
}) {
    return (
        <GlobalDialog
            footer={footer}
            onClose={onClose}
            open={open}
            title="模板预览"
            width="min(960px, calc(100vw - 32px))"
        >
            {template ? (
                <TemplatePreview
                    canUse={canUse}
                    modelsByMediaMode={modelsByMediaMode}
                    showUseNotice={showUseNotice}
                    template={template}
                />
            ) : null}
        </GlobalDialog>
    );
}

function TemplateFeed({
    category,
    isAdmin,
    modelsByMediaMode,
    onUseTemplate,
}: {
    category: string | null;
    isAdmin: boolean;
    modelsByMediaMode: TemplateModels;
    onUseTemplate: (preset: ComposerTemplatePreset) => void;
}) {
    // 分类进入查询键，切换分类立即命中独立缓存。
    const query = useInfiniteQuery({
        queryFn: ({ pageParam }) => listPublicTemplates({ category, cursor: pageParam, limit: CREATE_PAGE_SIZE }),
        initialPageParam: null as string | null,
        getNextPageParam: (lastPage) => lastPage.nextCursor ?? null,
        queryKey: [...CREATE_TEMPLATES_QUERY_ROOT, category],
    });
    const templates = useMemo(() => {
        const unique = new Map<string, Template>();

        query.data?.pages.forEach((page) => {
            page.items.forEach((template) => {
                if (!unique.has(template.id)) {
                    unique.set(template.id, template);
                }
            });
        });

        return [...unique.values()];
    }, [query.data]);
    const triggerRef = useRef<HTMLButtonElement | null>(null);
    const restoreFocusRef = useRef(true);
    const [selectedTemplate, setSelectedTemplate] = useState<Template | null>(null);
    const selectedTemplateCanUse = selectedTemplate ? canUseTemplate(selectedTemplate, modelsByMediaMode) : false;

    function openTemplate(template: Template, trigger: HTMLButtonElement) {
        triggerRef.current = trigger;
        restoreFocusRef.current = true;
        setSelectedTemplate(template);
    }

    function closeTemplate() {
        setSelectedTemplate(null);

        if (restoreFocusRef.current) {
            window.setTimeout(() => triggerRef.current?.focus(), 0);
        }
    }

    function applySelectedTemplate() {
        if (!selectedTemplate) {
            return;
        }

        const preset = templatePresetOf(selectedTemplate, modelsByMediaMode);

        if (!preset) {
            return;
        }

        restoreFocusRef.current = false;
        setSelectedTemplate(null);
        onUseTemplate(preset);
    }

    return (
        <>
            {query.isError ? <FeedNotice error={query.error} /> : null}
            {query.isPending && templates.length === 0 ? (
                <FeedState
                    copy="正在读取可用的创作模板。"
                    icon={<Loading loading size="18px" />}
                    title="正在加载模板"
                />
            ) : templates.length === 0 ? (
                query.isError ? null : (
                    <FeedState
                        copy={
                            category === null
                                ? "切到「发现」打开生成结果详情，在底部操作栏点击「发布为模板」。"
                                : "切换其他分类查看可用模板。"
                        }
                        icon={<FileIcon size={22} />}
                        title="暂无可用模板"
                    />
                )
            ) : (
                <>
                    <div className={`${styles.templateGrid} ${styles.contentMasonry}`}>
                        {templates.map((template) => (
                            <TemplateTile
                                isAdmin={isAdmin}
                                key={template.id}
                                modelsByMediaMode={modelsByMediaMode}
                                onOpen={openTemplate}
                                template={template}
                            />
                        ))}
                    </div>
                    {query.hasNextPage ? (
                        <div className="mt-4 flex justify-center">
                            <Button
                                loading={query.isFetchingNextPage}
                                onClick={() => void query.fetchNextPage()}
                                size="small"
                                variant="outline"
                            >
                                加载更多
                            </Button>
                        </div>
                    ) : null}
                </>
            )}
            <TemplatePreviewDialog
                canUse={selectedTemplateCanUse}
                footer={
                    <div className={styles.templateDialogFooter}>
                        <Button onClick={closeTemplate} size="large" variant="outline">
                            关闭
                        </Button>
                        <Button
                            disabled={!selectedTemplateCanUse}
                            onClick={applySelectedTemplate}
                            size="large"
                            theme="primary"
                        >
                            立即使用
                        </Button>
                    </div>
                }
                modelsByMediaMode={modelsByMediaMode}
                onClose={closeTemplate}
                open={selectedTemplate !== null}
                template={selectedTemplate}
            />
        </>
    );
}

function TemplateMineFeed({ modelsByMediaMode }: { modelsByMediaMode: TemplateModels }) {
    // 我的模板保留全部审核状态，失败信息直接复用后端返回内容。
    const queryClient = useQueryClient();
    const prompt = useMessagePrompt();
    const query = useInfiniteQuery({
        queryFn: ({ pageParam }) => listMyTemplates({ cursor: pageParam, limit: CREATE_PAGE_SIZE }),
        initialPageParam: null as string | null,
        getNextPageParam: (lastPage) => lastPage.nextCursor ?? null,
        queryKey: CREATE_MY_TEMPLATES_QUERY_KEY,
    });
    const templates = useMemo(() => {
        const unique = new Map<string, Template>();

        query.data?.pages.forEach((page) => {
            page.items.forEach((template) => {
                if (!unique.has(template.id)) {
                    unique.set(template.id, template);
                }
            });
        });

        return [...unique.values()];
    }, [query.data]);
    const triggerRef = useRef<HTMLButtonElement | null>(null);
    const restoreFocusRef = useRef(true);
    const [selectedTemplate, setSelectedTemplate] = useState<Template | null>(null);
    const [editingTemplate, setEditingTemplate] = useState<Template | null>(null);
    const refresh = () => void queryClient.invalidateQueries({ queryKey: CREATE_MY_TEMPLATES_QUERY_KEY });
    const submitMutation = useMutation({
        mutationFn: submitOwnedTemplate,
        onError: (error) => prompt.error({ content: consoleErrorMessage(error) }),
        onSuccess: () => {
            prompt.success("模板已提交审核。");
            refresh();
        },
    });
    const archiveMutation = useMutation({
        mutationFn: archiveOwnedTemplate,
        onError: (error) => prompt.error({ content: consoleErrorMessage(error) }),
        onSuccess: () => {
            prompt.success("模板已归档。");
            refresh();
        },
    });

    function openTemplate(template: Template, trigger: HTMLButtonElement) {
        triggerRef.current = trigger;
        restoreFocusRef.current = true;
        setSelectedTemplate(template);
    }

    function closeTemplate() {
        setSelectedTemplate(null);

        if (restoreFocusRef.current) {
            window.setTimeout(() => triggerRef.current?.focus(), 0);
        }
    }

    function requestArchive(template: Template) {
        confirmGlobalDialog({
            content: "归档后模板会保留在记录中，但不能再提交审核或上架。",
            confirmText: "归档",
            danger: true,
            onConfirm: () => archiveMutation.mutate(template.id),
            title: "归档模板",
        });
    }

    return (
        <>
            {query.isError ? <FeedNotice error={query.error} /> : null}
            {query.isPending && templates.length === 0 ? (
                <FeedState
                    copy="正在读取你的模板与审核状态。"
                    icon={<Loading loading size="18px" />}
                    title="正在加载我的模板"
                />
            ) : templates.length === 0 ? (
                query.isError ? null : (
                    <FeedState
                        copy="切到「发现」打开生成结果详情，再在底部操作栏点击「发布为模板」。"
                        icon={<FileIcon size={22} />}
                        title="暂无我的模板"
                    />
                )
            ) : (
                <>
                    <div className={`${styles.templateGrid} ${styles.contentMasonry}`}>
                        {templates.map((template) => {
                            const privatePublished =
                                template.status === "published" && template.visibility === "private";
                            const reviewNote =
                                template.status === "rejected" ? templateReviewNote(template) : undefined;
                            const editable =
                                template.status === "draft" || template.status === "rejected" || privatePublished;
                            const submittable = editable;
                            const archivable =
                                template.status !== "archived" &&
                                !(template.status === "published" && !privatePublished);
                            const submitPending = submitMutation.isPending && submitMutation.variables === template.id;
                            const archivePending =
                                archiveMutation.isPending && archiveMutation.variables === template.id;
                            const pending = submitPending || archivePending;

                            return (
                                <TemplateTile
                                    badge={
                                        <Tag
                                            size="small"
                                            theme={templateStatusTheme(template.status, template.visibility)}
                                            variant="light"
                                        >
                                            {templateStatusLabel(template.status, template.visibility)}
                                        </Tag>
                                    }
                                    footer={
                                        <>
                                            {reviewNote ? (
                                                <p className={styles.templateMineReviewNote}>审核意见：{reviewNote}</p>
                                            ) : null}
                                            <div className={styles.templateMineActions}>
                                                {editable ? (
                                                    <Button
                                                        disabled={pending}
                                                        onClick={(event) => {
                                                            event.stopPropagation();
                                                            setEditingTemplate(template);
                                                        }}
                                                        size="small"
                                                        variant="text"
                                                    >
                                                        编辑
                                                    </Button>
                                                ) : null}
                                                {submittable ? (
                                                    <Button
                                                        disabled={pending}
                                                        loading={submitPending}
                                                        onClick={(event) => {
                                                            event.stopPropagation();
                                                            submitMutation.mutate(template.id);
                                                        }}
                                                        size="small"
                                                        theme="primary"
                                                        variant="outline"
                                                    >
                                                        提交审核
                                                    </Button>
                                                ) : null}
                                                {archivable ? (
                                                    <Button
                                                        disabled={pending}
                                                        loading={archivePending}
                                                        onClick={(event) => {
                                                            event.stopPropagation();
                                                            requestArchive(template);
                                                        }}
                                                        size="small"
                                                        theme="danger"
                                                        variant="text"
                                                    >
                                                        归档
                                                    </Button>
                                                ) : null}
                                            </div>
                                        </>
                                    }
                                    isAdmin={false}
                                    key={template.id}
                                    modelsByMediaMode={modelsByMediaMode}
                                    onOpen={openTemplate}
                                    showAction={false}
                                    template={template}
                                />
                            );
                        })}
                    </div>
                    {query.hasNextPage ? (
                        <div className="mt-4 flex justify-center">
                            <Button
                                loading={query.isFetchingNextPage}
                                onClick={() => void query.fetchNextPage()}
                                size="small"
                                variant="outline"
                            >
                                加载更多
                            </Button>
                        </div>
                    ) : null}
                </>
            )}
            <TemplatePreviewDialog
                canUse={selectedTemplate ? canUseTemplate(selectedTemplate, modelsByMediaMode) : false}
                footer={
                    <div className={styles.templateDialogFooter}>
                        <Button onClick={closeTemplate} size="large" variant="outline">
                            关闭
                        </Button>
                    </div>
                }
                modelsByMediaMode={modelsByMediaMode}
                onClose={closeTemplate}
                open={selectedTemplate !== null}
                showUseNotice={false}
                template={selectedTemplate}
            />
            {editingTemplate ? (
                <TemplateOwnerEditDialog
                    onClose={() => setEditingTemplate(null)}
                    onSaved={() => {
                        refresh();
                        setEditingTemplate(null);
                    }}
                    template={editingTemplate}
                />
            ) : null}
        </>
    );
}

function TemplateTile({
    badge,
    footer,
    isAdmin,
    modelsByMediaMode,
    onOpen,
    showAction = true,
    template,
}: {
    badge?: ReactNode;
    footer?: ReactNode;
    isAdmin: boolean;
    modelsByMediaMode: TemplateModels;
    onOpen: (template: Template, trigger: HTMLButtonElement) => void;
    showAction?: boolean;
    template: Template;
}) {
    const router = useRouter();
    const title = template.title ?? template.name ?? "未命名模板";
    const description = template.description ?? "暂无描述";
    const parameters = templateParameters(template);

    return (
        <article className={styles.templateCard} data-testid="creation-template">
            <button
                aria-label={`预览模板 ${title}`}
                className={styles.templateCardLink}
                onClick={(event) => onOpen(template, event.currentTarget)}
                type="button"
            />
            <TemplateCover action={showAction} template={template} title={title} />
            {isAdmin ? (
                <Button
                    aria-label={`在 DANS 管控中编辑模板 ${title}`}
                    className={styles.cardAdminEdit}
                    icon={<EditIcon size={16} />}
                    onClick={(event) => {
                        event.preventDefault();
                        event.stopPropagation();
                        router.push(contentConsoleHref("templates", template.id));
                    }}
                    shape="square"
                    size="small"
                    type="button"
                    variant="text"
                />
            ) : null}
            <div className={styles.templateBody}>
                {badge}
                <h3 className={styles.templateTitle}>{title}</h3>
                <p className={styles.templateDescription}>{description}</p>
                {parameters.length > 0 ? (
                    <div aria-label="支持参数" className={styles.templateParameters}>
                        {parameters.map((parameter) => (
                            <span className={styles.templateParameter} key={parameter.key}>
                                <span>{parameter.label}</span>
                                <b>{parameter.value}</b>
                            </span>
                        ))}
                    </div>
                ) : null}
                <div className={styles.templateModel}>
                    <span>使用模型</span>
                    <b>{templateModelLabel(template, modelsByMediaMode)}</b>
                </div>
                {footer}
            </div>
        </article>
    );
}

function TemplatePreview({
    canUse,
    modelsByMediaMode,
    showUseNotice = true,
    template,
}: {
    canUse: boolean;
    modelsByMediaMode: TemplateModels;
    showUseNotice?: boolean;
    template: Template;
}) {
    // 预览展示封面、关键参数和原始 Prompt，确认后由输入框接管编辑。
    const title = template.title ?? template.name ?? "未命名模板";
    const prompt = templatePrompt(template);
    const parameters = templateParameters(template);
    const mediaMode = templateMediaMode(template);
    const hasAvailableModel = Boolean(mediaMode && (modelsByMediaMode[mediaMode]?.length ?? 0) > 0);

    return (
        <div className={styles.templatePreview}>
            <TemplateCover large template={template} title={title} />
            <div className={styles.templatePreviewHeading}>
                <div>
                    <h3 className={styles.templatePreviewTitle}>{title}</h3>
                    <p className={styles.templatePreviewDescription}>{template.description ?? "暂无描述"}</p>
                </div>
                <Tag size="small" theme="primary" variant="light">
                    {mediaTypeLabel(template.mediaType)}
                </Tag>
            </div>
            <dl className={styles.templatePreviewFacts}>
                <div>
                    <dt>使用模型</dt>
                    <dd>{templateModelLabel(template, modelsByMediaMode)}</dd>
                </div>
                <div>
                    <dt>支持参数</dt>
                    <dd>
                        {parameters.length > 0 ? (
                            <span className={styles.templatePreviewParameters}>
                                {parameters.map((parameter) => (
                                    <span className={styles.templatePreviewParameter} key={parameter.key}>
                                        {parameter.label} {parameter.value}
                                    </span>
                                ))}
                            </span>
                        ) : (
                            "未标注"
                        )}
                    </dd>
                </div>
            </dl>
            <div className={styles.templatePrompt}>
                <span>预设 Prompt</span>
                {prompt ? <pre>{prompt}</pre> : <p>该模板暂未提供预设 Prompt。</p>}
            </div>
            {showUseNotice && !canUse ? (
                <div className={styles.templatePreviewNotice}>
                    {prompt
                        ? hasAvailableModel
                            ? "该模板类型暂不支持一键使用。"
                            : "当前生成类型没有可用模型，无法一键使用。"
                        : "该模板暂未提供预设 Prompt，无法一键带入。"}
                </div>
            ) : null}
        </div>
    );
}

const MEDIA_TYPE_LABELS: Record<string, string> = {
    audio: "音频",
    image: "图片",
    text: "文本",
    video: "视频",
};

function mediaTypeLabel(mediaType?: string): string {
    return mediaType ? (MEDIA_TYPE_LABELS[mediaType] ?? mediaType) : "未填写";
}

function ActivityFeed({ isAdmin }: { isAdmin: boolean }) {
    // 活动列表按游标分批加载，首屏只读取一页。
    const query = useInfiniteQuery({
        queryFn: ({ pageParam }) => listPublicActivities({ cursor: pageParam, limit: CREATE_PAGE_SIZE }),
        initialPageParam: null as string | null,
        getNextPageParam: (lastPage) => lastPage.nextCursor ?? null,
        queryKey: ["index", "creation", "activities"],
    });
    const activities = useMemo(() => flattenPages(query.data?.pages ?? []), [query.data]);
    const [selectedActivity, setSelectedActivity] = useState<Activity | null>(null);
    const triggerRef = useRef<HTMLButtonElement | null>(null);
    const restoreFocusRef = useRef(true);

    function openActivity(activity: Activity, trigger: HTMLButtonElement) {
        triggerRef.current = trigger;
        restoreFocusRef.current = true;
        setSelectedActivity(activity);
    }

    function closeActivity() {
        setSelectedActivity(null);

        if (restoreFocusRef.current) {
            window.setTimeout(() => triggerRef.current?.focus(), 0);
        }
    }

    return (
        <>
            {query.isError ? <FeedNotice error={query.error} /> : null}
            {query.isPending ? (
                <FeedState
                    copy="正在读取已发布的创作活动。"
                    icon={<Loading loading size="18px" />}
                    title="正在加载创作活动"
                />
            ) : activities.length === 0 ? (
                query.isError ? null : (
                    <FeedState copy="活动发布后会出现在这里。" icon={<CalendarIcon size={22} />} title="暂无创作活动" />
                )
            ) : (
                <div className={`${styles.discoverMasonry} ${styles.contentMasonry} ${styles.activityMasonry}`}>
                    {activities.map((activity) => (
                        <ActivityTile activity={activity} isAdmin={isAdmin} key={activity.id} onOpen={openActivity} />
                    ))}
                </div>
            )}
            {query.hasNextPage ? (
                <div className="mt-4 flex justify-center">
                    <Button
                        loading={query.isFetchingNextPage}
                        onClick={() => void query.fetchNextPage()}
                        size="small"
                        variant="outline"
                    >
                        加载更多
                    </Button>
                </div>
            ) : null}
            <ActivityDialog activity={selectedActivity} onClose={closeActivity} />
        </>
    );
}

function ActivityTile({
    activity,
    isAdmin,
    onOpen,
}: {
    activity: Activity;
    isAdmin: boolean;
    onOpen: (activity: Activity, trigger: HTMLButtonElement) => void;
}) {
    const router = useRouter();
    const title = activity.title ?? "未命名活动";
    const ended = activityEnded(activity);
    const category = activity.categoryKey?.trim() || "主题征集";

    return (
        <article
            className={styles.activityCard}
            data-activity-state={ended ? "ended" : "ongoing"}
            data-testid="creation-activity"
        >
            <button
                aria-label={`查看活动 ${title}`}
                className={styles.activityCardButton}
                onClick={(event) => onOpen(activity, event.currentTarget)}
                type="button"
            >
                <span className={`${styles.activityPoster} ${ended ? styles.activityPosterEnded : ""}`}>
                    <AssetCoverImage
                        assetId={activity.coverAssetId}
                        className={styles.activityPosterImage}
                        fallback={
                            <span aria-hidden className={styles.activityPosterFallback}>
                                <CalendarIcon size={34} />
                            </span>
                        }
                        previewUrl={activity.coverUrl}
                        sizes="(max-width: 767px) 100vw, (max-width: 1279px) 50vw, 33vw"
                    />
                    <span aria-hidden className={styles.activityPosterShade} />
                    <span className={styles.activityPosterTopline}>
                        {activity.official ? <span className={styles.activityOfficialBadge}>官方活动</span> : null}
                        <Tag size="small" theme={ended ? "default" : "success"} variant="light">
                            {ended ? "已结束" : "进行中"}
                        </Tag>
                    </span>
                    <span className={styles.activityPosterTitle}>{title}</span>
                </span>
                <span className={styles.activityBody}>
                    <span className={styles.activityBodyMeta}>
                        <span>{category}</span>
                        <span>
                            {formatDate(activity.startsAt)} - {formatDate(activity.endsAt)}
                        </span>
                    </span>
                    <span className={styles.activityDescription}>{activity.description ?? "暂无描述"}</span>
                </span>
            </button>
            {isAdmin ? (
                <Button
                    aria-label={`在 DANS 管控中编辑活动 ${title}`}
                    className={`${styles.cardAdminEdit} ${styles.cardAdminEditStacked}`}
                    icon={<EditIcon size={16} />}
                    onClick={(event) => {
                        event.preventDefault();
                        event.stopPropagation();
                        router.push(contentConsoleHref("activities", activity.id));
                    }}
                    shape="square"
                    size="small"
                    type="button"
                    variant="text"
                />
            ) : null}
        </article>
    );
}

function activityEnded(activity: Activity): boolean {
    const endsAt = activity.endsAt ? Date.parse(activity.endsAt) : Number.NaN;

    return Number.isFinite(endsAt) && endsAt < Date.now();
}

function ActivityDialog({ activity, onClose }: { activity: Activity | null; onClose: () => void }) {
    // 详情沿用弹窗展示完整规则与奖品，结束后只关闭不允许参与。
    const ended = activity ? activityEnded(activity) : false;
    const title = activity?.title ?? "活动详情";

    return (
        <GlobalDialog
            footer={
                <div className={styles.activityDialogFooter}>
                    <Button onClick={onClose} size="large" variant="outline">
                        关闭
                    </Button>
                    {activity ? (
                        <Button href={indexActivityHref(activity.id)} size="large" tag="a" theme="primary">
                            查看活动详情
                        </Button>
                    ) : null}
                </div>
            }
            onClose={onClose}
            open={activity !== null}
            title={title}
            width="min(880px, calc(100vw - 32px))"
        >
            {activity ? (
                <div className={styles.activityDialog}>
                    <div className={styles.activityDialogHero}>
                        <AssetCoverImage
                            assetId={activity.coverAssetId}
                            className={`${styles.activityDialogHeroImage} ${
                                ended ? styles.activityDialogHeroImageEnded : ""
                            }`}
                            fallback={
                                <span aria-hidden className={styles.activityPosterFallback}>
                                    <CalendarIcon size={40} />
                                </span>
                            }
                            previewUrl={activity.coverUrl}
                            priority
                            sizes="min(880px, 100vw)"
                        />
                        <span aria-hidden className={styles.activityDialogHeroShade} />
                        <div className={styles.activityDialogHeroCopy}>
                            <span className={styles.activityDialogBadges}>
                                {activity.official ? (
                                    <span className={styles.activityOfficialBadge}>官方活动</span>
                                ) : null}
                                <Tag size="small" theme={ended ? "default" : "success"} variant="light">
                                    {ended ? "已结束" : "进行中"}
                                </Tag>
                            </span>
                            <h3>{title}</h3>
                            <p>{activity.description ?? "暂无描述"}</p>
                        </div>
                    </div>
                    <div className={styles.activityDialogMeta}>
                        <div>
                            <span>活动时间</span>
                            <b>
                                {formatDate(activity.startsAt)} - {formatDate(activity.endsAt)}
                            </b>
                        </div>
                        <div>
                            <span>活动类型</span>
                            <b>{activity.categoryKey?.trim() || "主题征集"}</b>
                        </div>
                    </div>
                    <section className={styles.activityDialogSection}>
                        <h4>活动规则</h4>
                        <p>{activity.rules ?? "活动规则正在补充中，请以主办方最新公告为准。"}</p>
                    </section>
                    <section className={styles.activityDialogSection}>
                        <h4>奖品设置</h4>
                        <p>{activity.prizes ?? "活动奖品将在评审结束后统一发放。"}</p>
                    </section>
                </div>
            ) : null}
        </GlobalDialog>
    );
}

function formatDate(value?: string): string {
    if (!value) {
        return "不限";
    }

    return new Intl.DateTimeFormat("zh-CN", {
        day: "2-digit",
        month: "2-digit",
        year: "numeric",
    }).format(new Date(value));
}

type CreateFeedProps = {
    category: string | null;
    isAdmin: boolean;
    mediaType: CreateMediaFilter;
    modelsByMediaMode: TemplateModels;
    onUseTemplate: (preset: ComposerTemplatePreset) => void;
    section: CreateSection;
    templateScope: TemplateScope;
};

export function CreateFeed({
    category,
    isAdmin,
    mediaType,
    modelsByMediaMode,
    onUseTemplate,
    section,
    templateScope,
}: CreateFeedProps) {
    // 分区决定数据源，模板与活动各自使用独立查询。
    if (section === CREATE_SECTIONS.templates) {
        if (templateScope === "mine") {
            return <TemplateMineFeed modelsByMediaMode={modelsByMediaMode} />;
        }

        return (
            <TemplateFeed
                category={category}
                isAdmin={isAdmin}
                modelsByMediaMode={modelsByMediaMode}
                onUseTemplate={onUseTemplate}
            />
        );
    }
    if (section === CREATE_SECTIONS.activities) {
        return <ActivityFeed isAdmin={isAdmin} />;
    }
    return <DiscoverFeed mediaType={mediaType} modelsByMediaMode={modelsByMediaMode} />;
}
