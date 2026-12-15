"use client";

import { type ReactNode, useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore } from "react";

import { useRouter } from "next/navigation";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ChevronLeftIcon, ChevronRightIcon } from "tdesign-icons-react";
import { Button } from "tdesign-react";

import { confirmGlobalDialog } from "@/components/ui";
import { localShareWarning, shareCountWarning, shareLink, shareSuccessMessage } from "@/composables/share";
import { useCopyToClipboard } from "@/hooks/ui/use-copy-to-clipboard";
import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { consoleErrorMessage } from "@/modules/_workspace/_console/composables/_errors";
import { useConsoleSession } from "@/modules/_workspace/_console/composables/_session";
import {
    canRetryGenerationTask,
    generationTaskCancelNotice,
    generationTaskErrorMessage,
    generationTaskProgress,
    isGenerationTaskCancellable,
    resolveTaskFailurePresentation,
} from "@/modules/_workspace/_console/modules/dans/creation-tasks/composables/_task-status";
import {
    type ComposerMediaMode,
    type ComposerModelOption,
    findComposerModelOption,
} from "@/modules/_workspace/_index/components/floating-chat-composer/composer-types";
import {
    WORK_VIEW_QUERY_KEY,
    type WorkDetail,
    type WorkRecord,
    deleteOwnWork,
    getWorkView,
    renameWork,
    setWorkLike,
    shareWork,
    unpublishWork,
} from "@/modules/_workspace/_index/composables/_work";
import type { WorkspaceAsset } from "@/modules/_workspace/_index/composables/_workspace-assets";
import { useWorkspaceAssetUrl } from "@/modules/_workspace/_index/modules/assets/composables/_asset-url";
import {
    deleteWorkspaceAsset,
    renameWorkspaceAsset,
} from "@/modules/_workspace/_index/modules/assets/composables/_library-data";
import {
    ExploreCard,
    type ExploreCardStatus,
} from "@/modules/_workspace/_index/modules/explore/components/explore-card";
import { ExploreDetailModal } from "@/modules/_workspace/_index/modules/explore/components/explore-detail-modal";
import { WorkRemixAvailabilityProvider } from "@/modules/_workspace/_index/modules/explore/components/work-detail-action-bar";
import { WorkRenameDialog } from "@/modules/_workspace/_index/modules/explore/components/work-rename-dialog";
import {
    EXPLORE_FEED_QUERY_KEY,
    type ExploreItem,
    exploreItemTitle,
} from "@/modules/_workspace/_index/modules/explore/composables/_explore";
import { canRemixItem, useWorkRemix } from "@/modules/_workspace/_index/modules/explore/composables/_remix";
import {
    INDEX_PAGE_KEYS,
    indexExploreWorkHref,
    indexGenerationHref,
    indexPageHref,
} from "@/routes/(_workspace)/(_index)/paths";

import {
    CREATE_MY_PUBLISHED_WORKS_QUERY_KEY,
    CREATE_PUBLIC_WORKS_QUERY_KEY,
    CREATE_RESULT_ASSETS_QUERY_KEY,
    type CreateMediaFilter,
} from "../composables/_create";
import {
    CREATION_TASKS_QUERY_KEY,
    cancelGenerationTask,
    invalidateGenerationTaskQueries,
    retryGenerationTask,
    selfPublishGeneratedWork,
} from "../composables/_generation";
import { groupCompletedShowcaseCards, showcaseCardIndex } from "../composables/_showcase-card-groups";
import { resolveWorkDetailCounters } from "../composables/_work-detail-counters";
import styles from "../styles/create-view.module.css";
import { ShareDialog } from "./share-dialog";
import { TemplatePublishDialog, type TemplatePublishSource } from "./template-publish-dialog";

type WorkTask = {
    createdAt?: string;
    errorCode?: string;
    errorMessage?: string;
    finishedAt?: string;
    id?: string;
    mediaType?: string;
    modelId?: string;
    modelName?: string;
    prompt?: string;
    resultAssetIds?: readonly string[];
    status?: string;
    templateId?: string;
};

type WorkCard = {
    errorCode?: string;
    errorMessage?: string;
    item: ExploreItem;
    key: string;
    progress?: number;
    resultAsset?: WorkspaceAsset;
    status: ExploreCardStatus;
    taskId?: string;
    taskStatus?: string;
};

type ComposerModelsByMediaMode = Partial<Record<ComposerMediaMode, readonly ComposerModelOption[]>>;

type CreateShowcaseFeedProps = {
    items: readonly ExploreItem[];
    mediaType: CreateMediaFilter;
    modelsByMediaMode: ComposerModelsByMediaMode;
    myPublishedWorkIds: ReadonlySet<string>;
    myPublishedWorks?: readonly WorkRecord[];
    resultAssets?: readonly WorkspaceAsset[];
    tasks?: readonly WorkTask[];
};

const TASK_TITLE_MAX_LENGTH = 22;

const GENERIC_MEDIA_NAME =
    /^(?:image|video|audio|output|result)[-_ ]?\d*\.(?:png|jpe?g|webp|gif|mp4|mov|webm|mp3|wav|m4a|aac)$/i;

const DISMISSED_TASKS_KEY = "pudans.index.create.dismissed-failed-tasks";

const EMPTY_DISMISSED_TASKS: readonly string[] = [];

const dismissedTaskListeners = new Set<() => void>();

let dismissedTaskSnapshot: readonly string[] | null = null;

// 失败任务只做本地隐藏，任务记录与资产保持原样。
function readDismissedTasks(): readonly string[] {
    try {
        const raw = window.localStorage.getItem(DISMISSED_TASKS_KEY);
        const parsed: unknown = raw ? JSON.parse(raw) : [];

        return Array.isArray(parsed) ? parsed.filter((value): value is string => typeof value === "string") : [];
    } catch {
        return EMPTY_DISMISSED_TASKS;
    }
}

function getDismissedTaskSnapshot(): readonly string[] {
    dismissedTaskSnapshot ??= readDismissedTasks();

    return dismissedTaskSnapshot;
}

function getServerDismissedTaskSnapshot(): readonly string[] {
    return EMPTY_DISMISSED_TASKS;
}

function subscribeDismissedTasks(listener: () => void): () => void {
    dismissedTaskListeners.add(listener);

    return () => {
        dismissedTaskListeners.delete(listener);
    };
}

function addDismissedTask(taskId: string): void {
    const current = getDismissedTaskSnapshot();

    if (current.includes(taskId)) {
        return;
    }

    dismissedTaskSnapshot = [...current, taskId];
    try {
        window.localStorage.setItem(DISMISSED_TASKS_KEY, JSON.stringify(dismissedTaskSnapshot));
    } catch {
        // 存储不可用时仅本次会话生效。
    }
    dismissedTaskListeners.forEach((listener) => listener());
}

// 其他标签页写入移除记录后，本页也同步隐藏卡片。
function refreshDismissedTasks(): void {
    dismissedTaskSnapshot = readDismissedTasks();
    dismissedTaskListeners.forEach((listener) => listener());
}

function mediaKind(task: WorkTask): "audio" | "image" | "video" {
    return task.mediaType === "audio" || task.mediaType === "video" ? task.mediaType : "image";
}

function cardStatus(status?: string): ExploreCardStatus {
    if (status === "failed") {
        return "failed";
    }
    if (status === "cancelled") {
        return "cancelled";
    }
    if (status === "queued" || status === "retry_queued") {
        return "queued";
    }
    if (status === "succeeded") {
        return "completed";
    }

    return "generating";
}

function taskTitle(prompt: string | undefined, fallback: string): string {
    const firstSentence = prompt
        ?.trim()
        .split(/[。！？!?；;\n]/)[0]
        ?.trim();

    if (!firstSentence) {
        return fallback;
    }

    return firstSentence.length > TASK_TITLE_MAX_LENGTH
        ? `${firstSentence.slice(0, TASK_TITLE_MAX_LENGTH)}…`
        : firstSentence;
}

function taskFallbackTitle(kind: "audio" | "image" | "video"): string {
    return kind === "audio" ? "新的音频任务" : kind === "video" ? "新的视频任务" : "新的图片任务";
}

function cardSharePath(card: WorkCard, workId?: string): string {
    const publicWorkId = workId ?? card.item.workId;

    if (publicWorkId) {
        return indexExploreWorkHref(publicWorkId);
    }
    if (card.taskId) {
        return indexGenerationHref(card.taskId);
    }

    return indexPageHref(INDEX_PAGE_KEYS.create);
}

// 优先使用任务返回的模型名，缺失时回查创作目录。
function taskModelLabel(task: WorkTask, modelsByMediaMode: ComposerModelsByMediaMode): string | undefined {
    const modelName = task.modelName?.trim();

    if (modelName) {
        return modelName;
    }

    const modelId = task.modelId?.trim();

    if (!modelId) {
        return undefined;
    }

    const option = findComposerModelOption(modelsByMediaMode[mediaKind(task)] ?? [], modelId);

    return option?.label ?? "未知模型";
}

function preferredAssetTitle(name: string | undefined): string | undefined {
    const trimmed = name?.trim();

    return trimmed && !GENERIC_MEDIA_NAME.test(trimmed) ? trimmed : undefined;
}

type TaskResultCardProps = {
    asset: WorkspaceAsset;
    coverOverlay?: ReactNode;
    item: ExploreItem;
    onOpen: (item: ExploreItem, trigger: HTMLButtonElement) => void;
    priority: boolean;
};

const ASPECT_RATIO_PATTERN = /^(\d+(?:\.\d+)?)\s*[:/]\s*(\d+(?:\.\d+)?)$/;

function taskResultCoverAspectRatio(item: ExploreItem): string | undefined {
    const match = item.aspectRatio?.trim().match(ASPECT_RATIO_PATTERN);

    if (match) {
        const width = Number(match[1]);
        const height = Number(match[2]);

        if (width > 0 && height > 0) {
            return `${width} / ${height}`;
        }
    }

    return item.width && item.height && item.width > 0 && item.height > 0
        ? `${item.width} / ${item.height}`
        : undefined;
}

// 每个结果卡片单独读取签名地址，避免在列表循环中调用 Hook。
function TaskResultCard({ asset, coverOverlay, item, onOpen, priority }: TaskResultCardProps) {
    const urlQuery = useWorkspaceAssetUrl(asset.storageFileId);
    const playbackUrl = urlQuery.data?.trim() || undefined;
    const resolvedItem: ExploreItem = {
        ...item,
        playbackUrl,
        thumbnailUrl: item.kind === "image" ? playbackUrl : undefined,
    };

    return (
        <ExploreCard
            coverOverlay={coverOverlay}
            coverAspectRatio={taskResultCoverAspectRatio(resolvedItem)}
            item={resolvedItem}
            onOpen={onOpen}
            priority={priority}
            status="completed"
        />
    );
}

type TaskResultCarouselProps = {
    cards: readonly WorkCard[];
    onOpen: (card: WorkCard, item: ExploreItem, trigger: HTMLButtonElement) => void;
    priority: boolean;
};

function TaskResultCarousel({ cards, onOpen, priority }: TaskResultCarouselProps) {
    const [activeKey, setActiveKey] = useState(cards[0]?.key ?? "");
    const activeIndex = showcaseCardIndex(cards, activeKey);
    const activeCard = cards[activeIndex];

    if (!activeCard) {
        return null;
    }

    const controls =
        cards.length > 1 ? (
            <div className={styles.resultCarouselControls}>
                <Button
                    aria-label="上一张结果"
                    className={`${styles.resultCarouselControl} ${styles.resultCarouselPrevious}`}
                    disabled={activeIndex === 0}
                    icon={<ChevronLeftIcon size={18} />}
                    onClick={() => setActiveKey(cards[activeIndex - 1]?.key ?? activeCard.key)}
                    shape="circle"
                    size="small"
                    type="button"
                    variant="text"
                />
                <span aria-live="polite" className={styles.resultCarouselCounter}>
                    {activeIndex + 1} / {cards.length}
                </span>
                <Button
                    aria-label="下一张结果"
                    className={`${styles.resultCarouselControl} ${styles.resultCarouselNext}`}
                    disabled={activeIndex === cards.length - 1}
                    icon={<ChevronRightIcon size={18} />}
                    onClick={() => setActiveKey(cards[activeIndex + 1]?.key ?? activeCard.key)}
                    shape="circle"
                    size="small"
                    type="button"
                    variant="text"
                />
            </div>
        ) : undefined;
    const openActiveCard = (item: ExploreItem, trigger: HTMLButtonElement) => onOpen(activeCard, item, trigger);

    if (!activeCard.resultAsset) {
        return (
            <ExploreCard
                coverOverlay={controls}
                item={activeCard.item}
                onOpen={openActiveCard}
                priority={priority}
                status="completed"
            />
        );
    }

    return (
        <TaskResultCard
            asset={activeCard.resultAsset}
            coverOverlay={controls}
            item={activeCard.item}
            onOpen={openActiveCard}
            priority={priority}
        />
    );
}

type TemplateAsset = {
    assetId: string;
    taskId: string;
};

function templateAssetOfWork(work: WorkRecord): TemplateAsset | null {
    const generationTaskId = work.metadata?.generationTaskId;
    const resultAssetId = work.metadata?.resultAssetId;
    const taskId = typeof generationTaskId === "string" ? generationTaskId.trim() : "";
    const assetId =
        typeof resultAssetId === "string" && resultAssetId.trim()
            ? resultAssetId.trim()
            : (work.primaryAssetId?.trim() ?? "");

    return taskId && assetId ? { assetId, taskId } : null;
}

function templateAssetOf(card: WorkCard, workTemplateAssets: ReadonlyMap<string, TemplateAsset>): TemplateAsset | null {
    const kind = card.resultAsset?.kind?.toLowerCase() ?? card.item.kind?.toLowerCase();

    if (kind !== "image" && kind !== "video") {
        return null;
    }

    const assetId = card.resultAsset?.id?.trim();
    const taskId = card.taskId?.trim();

    if (assetId && taskId) {
        return { assetId, taskId };
    }

    const workId = card.item.workId?.trim();
    const workTemplateAsset = workId ? workTemplateAssets.get(workId) : undefined;

    if (workTemplateAsset) {
        return workTemplateAsset;
    }

    const itemAssetId = card.item.assetId?.trim();

    return itemAssetId ? (workTemplateAssets.get(itemAssetId) ?? null) : null;
}

export function CreateShowcaseFeed({
    items,
    mediaType,
    modelsByMediaMode,
    myPublishedWorkIds,
    myPublishedWorks = [],
    resultAssets = [],
    tasks = [],
}: CreateShowcaseFeedProps) {
    // 作品与生成任务共用卡片网格，任务展示真实状态、取消与重试入口
    const { copy } = useCopyToClipboard();
    const [selectedDetail, setSelectedDetail] = useState<{ card: WorkCard; item: ExploreItem } | null>(null);
    const [templateSource, setTemplateSource] = useState<TemplatePublishSource | null>(null);
    const [privateShare, setPrivateShare] = useState<{
        resourceId: string;
        resourceType: "generation" | "work";
        title: string;
    } | null>(null);
    const [renaming, setRenaming] = useState<{ assetId?: string; title: string; workId?: string } | null>(null);
    const dismissedTaskIds = useSyncExternalStore(
        subscribeDismissedTasks,
        getDismissedTaskSnapshot,
        getServerDismissedTaskSnapshot,
    );
    const dismissedTaskIdSet = useMemo(() => new Set(dismissedTaskIds), [dismissedTaskIds]);
    useEffect(() => {
        const handleStorage = (event: StorageEvent) => {
            if (event.key === DISMISSED_TASKS_KEY || event.key === null) {
                refreshDismissedTasks();
            }
        };

        window.addEventListener("storage", handleStorage);

        return () => {
            window.removeEventListener("storage", handleStorage);
        };
    }, []);
    const [sharingKey, setSharingKey] = useState<string | null>(null);
    const triggerRef = useRef<HTMLButtonElement | null>(null);
    const prompt = useMessagePrompt();
    const sessionQuery = useConsoleSession();
    const queryClient = useQueryClient();
    const router = useRouter();
    const remix = useWorkRemix();
    // 发布后的作品可能只以结果资产出现在卡片上，按主资产反查才能拿到作品标识。
    const workIdByAssetId = useMemo(
        () =>
            new Map(
                myPublishedWorks.flatMap((work) =>
                    work.id && work.primaryAssetId ? [[work.primaryAssetId, work.id] as const] : [],
                ),
            ),
        [myPublishedWorks],
    );
    const workTemplateAssets = useMemo(() => {
        const map = new Map<string, TemplateAsset>();

        for (const work of myPublishedWorks) {
            const templateAsset = templateAssetOfWork(work);

            if (!templateAsset) {
                continue;
            }

            const workId = work.id?.trim();
            const primaryAssetId = work.primaryAssetId?.trim();

            if (workId) {
                map.set(workId, templateAsset);
            }
            if (primaryAssetId) {
                map.set(primaryAssetId, templateAsset);
            }
        }

        return map;
    }, [myPublishedWorks]);
    const currentAuthorName =
        sessionQuery.data?.username?.trim() || sessionQuery.data?.displayName?.trim() || "当前用户";
    const currentAuthorAvatar = sessionQuery.data?.avatar?.trim() || undefined;
    const currentAuthorAliases = useMemo(() => {
        const aliases = new Set<string>();
        const username = sessionQuery.data?.username?.trim();
        const displayName = sessionQuery.data?.displayName?.trim();

        if (username) {
            aliases.add(username);
        }
        if (displayName) {
            aliases.add(displayName);
        }

        return aliases;
    }, [sessionQuery.data?.displayName, sessionQuery.data?.username]);
    const retry = useMutation({
        mutationFn: retryGenerationTask,
        onError: (error) => prompt.error(consoleErrorMessage(error)),
        onSuccess: () => {
            prompt.success("已提交重新生成。");
            void queryClient.invalidateQueries({ queryKey: CREATION_TASKS_QUERY_KEY });
        },
    });
    const cancel = useMutation({
        mutationFn: cancelGenerationTask,
        onError: (error) => {
            prompt.error(consoleErrorMessage(error, "取消生成失败，请稍后重试。"));
            invalidateGenerationTaskQueries(queryClient);
        },
        onSuccess: (task) => {
            const notice = generationTaskCancelNotice(task);

            if (notice.tone === "warning") {
                prompt.warning(notice.message);
            } else {
                prompt.success(notice.message);
            }
            invalidateGenerationTaskQueries(queryClient);
        },
    });
    const publishMutation = useMutation({
        mutationFn: selfPublishGeneratedWork,
        onError: (error) => prompt.error(consoleErrorMessage(error)),
        onSuccess: () => {
            prompt.success("已发布到探索页。");
            void queryClient.invalidateQueries({ queryKey: CREATE_PUBLIC_WORKS_QUERY_KEY });
            void queryClient.invalidateQueries({ queryKey: CREATE_MY_PUBLISHED_WORKS_QUERY_KEY });
            void queryClient.invalidateQueries({ queryKey: CREATE_RESULT_ASSETS_QUERY_KEY });
            void queryClient.invalidateQueries({ queryKey: EXPLORE_FEED_QUERY_KEY });
        },
    });
    // 弹窗持有的是点击时的快照，重命名后需要就地更新标题。
    const applySelectedTitle = (nextTitle?: string | null) => {
        const title = nextTitle?.trim();

        if (title) {
            setSelectedDetail((current) => (current ? { ...current, item: { ...current.item, title } } : current));
        }
    };
    const renameAssetMutation = useMutation({
        mutationFn: (input: { assetId: string; name: string }) => renameWorkspaceAsset(input.assetId, input.name),
        onError: (error) => prompt.error(consoleErrorMessage(error, "重命名失败，请稍后重试。")),
        onSuccess: (updated) => {
            prompt.success("资产已重命名。");
            setRenaming(null);
            applySelectedTitle(updated.name);
            void queryClient.invalidateQueries({ queryKey: CREATE_RESULT_ASSETS_QUERY_KEY });
            void queryClient.invalidateQueries({ queryKey: CREATE_PUBLIC_WORKS_QUERY_KEY });
        },
    });
    const deleteAssetMutation = useMutation({
        mutationFn: (assetId: string) => deleteWorkspaceAsset(assetId),
        onError: (error) => prompt.error(consoleErrorMessage(error, "删除失败，请稍后重试。")),
        onSuccess: () => {
            prompt.success("资产已删除。");
            setSelectedDetail(null);
            void queryClient.invalidateQueries({ queryKey: CREATE_RESULT_ASSETS_QUERY_KEY });
            void queryClient.invalidateQueries({ queryKey: CREATE_PUBLIC_WORKS_QUERY_KEY });
            void queryClient.invalidateQueries({ queryKey: EXPLORE_FEED_QUERY_KEY });
        },
    });
    const renameMutation = useMutation({
        mutationFn: (input: { title: string; workId: string }) => renameWork(input.workId, input.title),
        onError: (error) => prompt.error(consoleErrorMessage(error, "重命名失败，请稍后重试。")),
        onSuccess: (updated) => {
            prompt.success("作品已重命名。");
            setRenaming(null);
            applySelectedTitle(updated.title);
            void queryClient.invalidateQueries({ queryKey: CREATE_PUBLIC_WORKS_QUERY_KEY });
            void queryClient.invalidateQueries({ queryKey: CREATE_MY_PUBLISHED_WORKS_QUERY_KEY });
            void queryClient.invalidateQueries({ queryKey: EXPLORE_FEED_QUERY_KEY });
        },
    });
    const deleteMutation = useMutation({
        mutationFn: (workId: string) => deleteOwnWork(workId),
        onError: (error) => prompt.error(consoleErrorMessage(error, "删除失败，请稍后重试。")),
        onSuccess: () => {
            prompt.success("作品已删除。");
            setSelectedDetail(null);
            void queryClient.invalidateQueries({ queryKey: CREATE_PUBLIC_WORKS_QUERY_KEY });
            void queryClient.invalidateQueries({ queryKey: CREATE_MY_PUBLISHED_WORKS_QUERY_KEY });
            void queryClient.invalidateQueries({ queryKey: CREATE_RESULT_ASSETS_QUERY_KEY });
            void queryClient.invalidateQueries({ queryKey: EXPLORE_FEED_QUERY_KEY });
        },
    });
    const shareMutation = useMutation({
        mutationFn: (workId: string) => shareWork(workId),
    });
    const unpublishMutation = useMutation({
        mutationFn: (input: { assetId?: string; workId: string }) => unpublishWork(input.workId),
        onError: (error) => prompt.error(consoleErrorMessage(error)),
        onSuccess: () => {
            prompt.success("作品已取消发布。");
            setSelectedDetail(null);
            void queryClient.invalidateQueries({ queryKey: CREATE_PUBLIC_WORKS_QUERY_KEY });
            void queryClient.invalidateQueries({ queryKey: CREATE_MY_PUBLISHED_WORKS_QUERY_KEY });
            void queryClient.invalidateQueries({ queryKey: CREATE_RESULT_ASSETS_QUERY_KEY });
            void queryClient.invalidateQueries({ queryKey: EXPLORE_FEED_QUERY_KEY });
        },
    });
    const likeMutation = useMutation({
        mutationFn: (input: { active: boolean; workId: string }) => setWorkLike(input.workId, input.active),
        onError: (error) => prompt.error(consoleErrorMessage(error, "点赞失败，请稍后重试。")),
        onSuccess: (result, variables) => {
            queryClient.setQueryData<WorkDetail>(WORK_VIEW_QUERY_KEY(variables.workId), (current) =>
                current ? { ...current, liked: result.active, likeCount: result.count } : current,
            );
            setSelectedDetail((current) =>
                current?.item.workId?.trim() === variables.workId
                    ? {
                          ...current,
                          item: { ...current.item, liked: result.active, likeCount: result.count },
                      }
                    : current,
            );
            void Promise.all([
                queryClient.invalidateQueries({ queryKey: CREATE_PUBLIC_WORKS_QUERY_KEY }),
                queryClient.invalidateQueries({ queryKey: CREATE_MY_PUBLISHED_WORKS_QUERY_KEY }),
                queryClient.invalidateQueries({ queryKey: EXPLORE_FEED_QUERY_KEY }),
            ]);
        },
    });
    const { isPending: cancelPending, mutate: cancelMutate, variables: cancelVariables } = cancel;
    const { isPending: retryPending, mutate: retryMutate, variables: retryVariables } = retry;
    const visibleItems = useMemo(
        () =>
            items
                .filter((item) => mediaType === "ALL" || item.kind?.toLowerCase() === mediaType.toLowerCase())
                .map((item) => {
                    const authorName = item.authorName?.trim();

                    return authorName && currentAuthorAliases.has(authorName)
                        ? {
                              ...item,
                              authorAvatar: currentAuthorAvatar ?? item.authorAvatar,
                              authorName: currentAuthorName,
                          }
                        : item;
                }),
        [currentAuthorAliases, currentAuthorAvatar, currentAuthorName, items, mediaType],
    );
    const assetsById = useMemo(() => new Map(resultAssets.map((asset) => [asset.id, asset])), [resultAssets]);
    const assetsByTaskId = useMemo(() => {
        const grouped = new Map<string, WorkspaceAsset[]>();

        for (const asset of resultAssets) {
            const taskId = asset.generationTaskId?.trim();

            if (!taskId) {
                continue;
            }

            const group = grouped.get(taskId);

            if (group) {
                group.push(asset);
            } else {
                grouped.set(taskId, [asset]);
            }
        }

        return grouped;
    }, [resultAssets]);
    const visibleTasks = useMemo<Array<WorkTask & { id: string }>>(
        () =>
            tasks.filter(
                (task): task is WorkTask & { id: string } =>
                    typeof task.id === "string" &&
                    task.status !== "succeeded" &&
                    !dismissedTaskIdSet.has(task.id) &&
                    (mediaType === "ALL" || task.mediaType?.toLowerCase() === mediaType.toLowerCase()),
            ),
        [dismissedTaskIdSet, mediaType, tasks],
    );
    const succeededTasks = useMemo<Array<WorkTask & { id: string }>>(
        () =>
            tasks.filter(
                (task): task is WorkTask & { id: string } =>
                    Boolean(task.id) &&
                    task.status === "succeeded" &&
                    (mediaType === "ALL" || task.mediaType?.toLowerCase() === mediaType.toLowerCase()),
            ),
        [mediaType, tasks],
    );
    const taskIdByResultAssetId = useMemo(() => {
        const taskIds = new Map<string, string>();

        for (const task of succeededTasks) {
            for (const assetId of task.resultAssetIds ?? []) {
                const id = assetId.trim();

                if (id && !taskIds.has(id)) {
                    taskIds.set(id, task.id);
                }
            }
        }

        return taskIds;
    }, [succeededTasks]);
    const completedCards = useMemo<WorkCard[]>(
        () =>
            visibleItems.map((item) => {
                const resultAsset = assetsById.get(item.assetId);
                const taskId =
                    resultAsset?.generationTaskId?.trim() ||
                    (item.workId ? workTemplateAssets.get(item.workId.trim())?.taskId : undefined) ||
                    taskIdByResultAssetId.get(item.assetId) ||
                    undefined;

                return {
                    item,
                    key: item.assetId,
                    resultAsset,
                    status: "completed",
                    taskId,
                };
            }),
        [assetsById, taskIdByResultAssetId, visibleItems, workTemplateAssets],
    );
    const completedTaskCards = useMemo<WorkCard[]>(() => {
        const seenAssetIds = new Set(visibleItems.map((item) => item.assetId));
        const cards: WorkCard[] = [];

        for (const task of succeededTasks) {
            const assets = new Map<string, WorkspaceAsset>();

            for (const assetId of task.resultAssetIds ?? []) {
                const asset = assetsById.get(assetId);

                if (asset) {
                    assets.set(asset.id, asset);
                }
            }
            for (const asset of assetsByTaskId.get(task.id) ?? []) {
                assets.set(asset.id, asset);
            }

            for (const asset of assets.values()) {
                if (seenAssetIds.has(asset.id)) {
                    continue;
                }

                seenAssetIds.add(asset.id);
                const kind = mediaKind(task);
                const prompt = task.prompt?.trim() || asset.prompt?.trim() || undefined;
                const assetName = asset.name?.trim();

                cards.push({
                    item: {
                        aspectRatio: asset.width && asset.height ? `${asset.width}:${asset.height}` : undefined,
                        assetId: asset.id,
                        authorAvatar: currentAuthorAvatar,
                        authorName: currentAuthorName,
                        createdAt: asset.createdAt ?? task.finishedAt ?? task.createdAt,
                        durationMs: asset.durationMs,
                        height: asset.height,
                        kind: asset.kind ?? kind,
                        model: taskModelLabel(task, modelsByMediaMode),
                        modelId: task.modelId,
                        ownerId: sessionQuery.data?.username,
                        prompt,
                        status: "completed",
                        title: taskTitle(prompt, preferredAssetTitle(assetName) ?? taskFallbackTitle(kind)),
                        width: asset.width,
                    },
                    key: `task-result-${asset.id}`,
                    resultAsset: asset,
                    status: "completed",
                    taskId: task.id,
                });
            }
        }

        return cards;
    }, [
        assetsById,
        assetsByTaskId,
        currentAuthorAvatar,
        currentAuthorName,
        modelsByMediaMode,
        sessionQuery.data?.username,
        succeededTasks,
        visibleItems,
    ]);
    const taskCards = useMemo<WorkCard[]>(
        () =>
            visibleTasks.map((task) => {
                const kind = mediaKind(task);
                const rawStatus = task.status;
                const status = cardStatus(rawStatus);

                return {
                    errorCode: task.errorCode,
                    errorMessage:
                        status === "failed" ? generationTaskErrorMessage(task.errorCode, task.errorMessage) : undefined,
                    item: {
                        assetId: `generation-${task.id}`,
                        authorAvatar: currentAuthorAvatar,
                        authorName: currentAuthorName,
                        kind,
                        model: taskModelLabel(task, modelsByMediaMode),
                        prompt: task.prompt?.trim() || undefined,
                        status,
                        title: taskTitle(task.prompt, taskFallbackTitle(kind)),
                    },
                    key: task.id,
                    progress: status === "generating" ? generationTaskProgress(rawStatus) : undefined,
                    status,
                    taskId: task.id,
                    taskStatus: rawStatus,
                };
            }),
        [currentAuthorAvatar, currentAuthorName, modelsByMediaMode, visibleTasks],
    );
    const cards = useMemo(() => {
        const completed = [...completedCards, ...completedTaskCards];
        const newestTaskId = tasks.find((task) => task.id)?.id;
        const pinnedTaskCard = newestTaskId
            ? [...taskCards, ...completedTaskCards].find((card) => card.taskId === newestTaskId)
            : undefined;

        const ordered = [
            ...completed.slice(0, 1),
            ...taskCards.filter((card) => card.status === "generating").slice(0, 1),
            ...taskCards.filter((card) => card.status === "queued"),
            ...taskCards.filter((card) => card.status === "failed"),
            ...taskCards.filter((card) => card.status === "cancelled"),
            ...taskCards.filter((card) => card.status === "generating").slice(1),
            ...completed.slice(1),
        ];

        // 最新任务固定置顶，避免被公开作品与旧任务挤到后面
        return pinnedTaskCard
            ? [pinnedTaskCard, ...ordered.filter((card) => card.key !== pinnedTaskCard.key)]
            : ordered;
    }, [completedCards, completedTaskCards, taskCards, tasks]);
    const cardGroups = useMemo(() => groupCompletedShowcaseCards(cards), [cards]);
    const selectedWorkId = selectedDetail?.item.workId?.trim() || undefined;
    const detailQuery = useQuery({
        enabled: Boolean(selectedDetail && selectedWorkId),
        queryFn: () => getWorkView(selectedWorkId as string),
        queryKey: WORK_VIEW_QUERY_KEY(selectedWorkId ?? ""),
    });
    const selectedOwner = Boolean(
        selectedDetail?.item.ownerId && selectedDetail.item.ownerId === sessionQuery.data?.username,
    );
    const selectedCounters = resolveWorkDetailCounters(detailQuery.data, selectedDetail?.item ?? {});
    const selectedLiking = Boolean(
        selectedWorkId && likeMutation.isPending && likeMutation.variables?.workId === selectedWorkId,
    );
    const selectedTemplateAsset = selectedDetail ? templateAssetOf(selectedDetail.card, workTemplateAssets) : null;
    const openTemplatePublish = () => {
        if (!selectedDetail || !selectedTemplateAsset) {
            return;
        }

        const card = selectedDetail.card;
        const item = selectedDetail.item;
        const task = tasks.find((candidate) => candidate.id === selectedTemplateAsset.taskId);
        const mediaType =
            card.resultAsset?.kind?.trim().toLowerCase() ||
            item.kind?.trim().toLowerCase() ||
            task?.mediaType?.trim().toLowerCase();
        const prompt = card.resultAsset?.prompt?.trim() || item.prompt?.trim() || task?.prompt?.trim();
        const model = item.model?.trim() || (task ? taskModelLabel(task, modelsByMediaMode) : undefined);
        const title = item.title?.trim() || (card.resultAsset ? preferredAssetTitle(card.resultAsset.name) : undefined);
        const thumbnailUrl =
            item.thumbnailUrl?.trim() || (mediaType === "image" ? item.playbackUrl?.trim() : undefined);
        const previewVideoUrl = mediaType === "video" ? item.playbackUrl?.trim() : undefined;
        const resultStorageFileId = card.resultAsset?.storageFileId?.trim();

        setSelectedDetail(null);
        setTemplateSource({
            ...(mediaType ? { mediaType } : {}),
            ...(model ? { model } : {}),
            ...(previewVideoUrl ? { previewVideoUrl } : {}),
            ...(prompt ? { prompt } : {}),
            ...(resultStorageFileId ? { resultStorageFileId } : {}),
            ...(thumbnailUrl ? { thumbnailUrl } : {}),
            ...(title ? { title } : {}),
            generationTaskId: selectedTemplateAsset.taskId,
            resultAssetId: selectedTemplateAsset.assetId,
        });
    };
    const openDetail = useCallback((card: WorkCard, item: ExploreItem, trigger: HTMLButtonElement) => {
        triggerRef.current = trigger;
        setSelectedDetail({ card, item });
    }, []);
    const closeDetail = useCallback(() => {
        setSelectedDetail(null);
        const trigger = triggerRef.current;

        window.requestAnimationFrame(() => trigger?.focus());
    }, []);
    const shareCard = async (card: WorkCard) => {
        const publicWorkId =
            card.item.workId ?? (card.resultAsset ? workIdByAssetId.get(card.resultAsset.id) : undefined);

        if (!publicWorkId) {
            const workId =
                card.item.workId ?? (card.resultAsset ? workIdByAssetId.get(card.resultAsset.id) : undefined);
            const resource =
                card.taskId && card.resultAsset
                    ? { resourceId: card.taskId, resourceType: "generation" as const }
                    : workId
                      ? { resourceId: workId, resourceType: "work" as const }
                      : null;

            if (!resource) {
                prompt.warning("该内容暂不支持分享。");
                return;
            }

            setSelectedDetail(null);
            setPrivateShare({
                ...resource,
                title: exploreItemTitle(card.item),
            });
            return;
        }

        if (sharingKey) {
            return;
        }

        setSharingKey(card.key);

        try {
            const { outcome, url: shareUrl } = await shareLink({
                copy,
                path: cardSharePath(card, publicWorkId),
                title: exploreItemTitle(card.item),
            });

            if (outcome === "cancelled") {
                return;
            }
            if (outcome === "local-only") {
                prompt.warning(localShareWarning(shareUrl));
                return;
            }
            if (outcome === "failed") {
                prompt.error({
                    content: <span className="text-sm break-all select-all">{shareUrl}</span>,
                    title: "复制失败，请手动复制链接",
                });
                return;
            }

            try {
                await shareMutation.mutateAsync(publicWorkId);
            } catch (error) {
                prompt.warning(shareCountWarning(outcome, consoleErrorMessage(error)));
                return;
            }

            prompt.success(shareSuccessMessage(outcome, "member"));
        } finally {
            setSharingKey(null);
        }
    };
    const requestPublish = (card: WorkCard) => {
        if (!card.taskId || !card.resultAsset) {
            return;
        }

        confirmGlobalDialog({
            title: "发布到探索",
            content: `将“${exploreItemTitle(card.item)}”发布到探索页后，拥有探索权限的已登录成员可以查看。`,
            confirmText: "发布",
            onConfirm: () => {
                publishMutation.mutate({
                    generationTaskId: card.taskId as string,
                    resultAssetId: card.resultAsset?.id as string,
                    templateId: tasks.find((task) => task.id === card.taskId)?.templateId,
                    title: card.item.title?.trim() || undefined,
                });
            },
        });
    };
    const ownedWorkId = useCallback(
        (card: WorkCard) =>
            card.item.workId ?? (card.resultAsset ? workIdByAssetId.get(card.resultAsset.id) : undefined),
        [workIdByAssetId],
    );
    const publishedWorkId = useCallback(
        (card: WorkCard) => {
            const workId = ownedWorkId(card);

            return workId && myPublishedWorkIds.has(workId) ? workId : undefined;
        },
        [myPublishedWorkIds, ownedWorkId],
    );
    const dismissTask = (taskId: string) => {
        confirmGlobalDialog({
            title: "移除失败任务",
            content: "仅从创作列表隐藏该卡片，任务记录与生成资产不受影响。",
            confirmText: "移除",
            onConfirm: () => {
                addDismissedTask(taskId);
                prompt.success("已将失败任务从列表移除。");
            },
        });
    };
    const requestCancel = (taskId: string) => {
        confirmGlobalDialog({
            title: "取消生成",
            content: "将停止接收本次生成结果；如果供应商已经生成完成，可能仍需等待供应商侧结束。",
            confirmText: "取消生成",
            onConfirm: () => cancelMutate(taskId),
        });
    };
    const requestDeleteAsset = (assetId: string) => {
        confirmGlobalDialog({
            title: "删除资产",
            content: "删除后该生成结果会从资产库移除，操作不可恢复。",
            confirmText: "删除",
            danger: true,
            onConfirm: () => deleteAssetMutation.mutate(assetId),
        });
    };
    const requestDelete = (workId: string) => {
        confirmGlobalDialog({
            title: "删除作品",
            content: "删除后作品不可恢复，互动与统计数据会一并归档。",
            confirmText: "删除",
            danger: true,
            onConfirm: () => deleteMutation.mutate(workId),
        });
    };
    const requestUnpublish = (workId: string, assetId?: string) => {
        confirmGlobalDialog({
            title: "取消发布",
            content: "下架后作品会从探索页移除，生成结果和作品记录仍会保留，可再次发布。",
            confirmText: "取消发布",
            danger: true,
            onConfirm: () => unpublishMutation.mutate({ assetId, workId }),
        });
    };

    return (
        <>
            <section className={styles.publicWorksSection} data-testid="creation-work-feed">
                <div
                    aria-live="polite"
                    className={styles.showcaseMasonry}
                    data-count={cardGroups.length}
                    data-testid="creation-work-grid"
                >
                    {cardGroups.map((group, index) => {
                        if (group.cards.length > 1) {
                            return (
                                <TaskResultCarousel
                                    cards={group.cards}
                                    key={group.key}
                                    onOpen={openDetail}
                                    priority={index < 4}
                                />
                            );
                        }

                        const card = group.cards[0];

                        if (card.resultAsset) {
                            return (
                                <TaskResultCard
                                    asset={card.resultAsset}
                                    item={card.item}
                                    key={group.key}
                                    onOpen={(item, trigger) => openDetail(card, item, trigger)}
                                    priority={index < 4}
                                />
                            );
                        }

                        const failure =
                            card.status === "failed"
                                ? resolveTaskFailurePresentation({
                                      errorCode: card.errorCode,
                                      errorMessage: card.errorMessage,
                                      status: "failed",
                                  })
                                : null;
                        const retryable =
                            card.status === "failed" && canRetryGenerationTask(card.errorCode, card.errorMessage);
                        const recreatable = card.status === "cancelled" || (card.status === "failed" && !retryable);
                        const cancellable = Boolean(card.taskId && isGenerationTaskCancellable(card.taskStatus));

                        return (
                            <ExploreCard
                                canceling={Boolean(card.taskId && cancelPending && cancelVariables === card.taskId)}
                                cancellable={cancellable}
                                errorMessage={card.errorMessage}
                                item={card.item}
                                key={group.key}
                                onCancel={cancellable ? () => requestCancel(card.taskId as string) : undefined}
                                onOpen={card.taskId ? undefined : (item, trigger) => openDetail(card, item, trigger)}
                                onDismiss={
                                    card.taskId && (card.status === "failed" || card.status === "cancelled")
                                        ? () => dismissTask(card.taskId as string)
                                        : undefined
                                }
                                onRecreate={
                                    card.taskId && recreatable
                                        ? () => router.push(indexPageHref(INDEX_PAGE_KEYS.create))
                                        : undefined
                                }
                                onRetry={
                                    card.taskId && retryable ? () => retryMutate(card.taskId as string) : undefined
                                }
                                priority={index < 4}
                                progress={card.progress}
                                recreateLabel={failure?.retryLabel || "重新创建"}
                                retrying={Boolean(card.taskId && retryPending && retryVariables === card.taskId)}
                                status={card.status}
                            />
                        );
                    })}
                </div>
            </section>
            {renaming ? (
                <WorkRenameDialog
                    initialTitle={renaming.title}
                    onClose={() => setRenaming(null)}
                    onSubmit={(title) => {
                        if (renaming.workId) {
                            renameMutation.mutate({ title, workId: renaming.workId });
                            return;
                        }
                        if (renaming.assetId) {
                            renameAssetMutation.mutate({ assetId: renaming.assetId, name: title });
                        }
                    }}
                    pending={renameMutation.isPending || renameAssetMutation.isPending}
                    dialogTitle={renaming.workId ? "重命名作品" : "重命名资产"}
                />
            ) : null}
            {templateSource ? (
                <TemplatePublishDialog onClose={() => setTemplateSource(null)} source={templateSource} />
            ) : null}
            {privateShare ? (
                <ShareDialog
                    onClose={() => setPrivateShare(null)}
                    resourceId={privateShare.resourceId}
                    resourceType={privateShare.resourceType}
                    title={privateShare.title}
                />
            ) : null}
            {selectedDetail ? (
                <WorkRemixAvailabilityProvider available={canRemixItem(selectedDetail.item)}>
                    <ExploreDetailModal
                        context="create"
                        isOwner={selectedOwner}
                        item={selectedDetail.item}
                        liked={selectedCounters.liked}
                        likeCount={selectedCounters.likeCount}
                        liking={selectedLiking}
                        onClose={closeDetail}
                        onDelete={
                            ownedWorkId(selectedDetail.card)
                                ? () => requestDelete(ownedWorkId(selectedDetail.card) as string)
                                : selectedDetail.card.resultAsset
                                  ? () => requestDeleteAsset(selectedDetail.card.resultAsset?.id as string)
                                  : undefined
                        }
                        onLike={
                            selectedWorkId && !selectedOwner
                                ? () =>
                                      likeMutation.mutate({
                                          active: !selectedCounters.liked,
                                          workId: selectedWorkId,
                                      })
                                : undefined
                        }
                        onRemix={() => remix(selectedDetail.item)}
                        onRename={
                            ownedWorkId(selectedDetail.card) || selectedDetail.card.resultAsset
                                ? () =>
                                      setRenaming({
                                          assetId: ownedWorkId(selectedDetail.card)
                                              ? undefined
                                              : selectedDetail.card.resultAsset?.id,
                                          title: exploreItemTitle(selectedDetail.item),
                                          workId: ownedWorkId(selectedDetail.card),
                                      })
                                : undefined
                        }
                        onPublish={
                            selectedDetail.card.taskId && selectedDetail.card.resultAsset
                                ? () => requestPublish(selectedDetail.card)
                                : undefined
                        }
                        onPublishTemplate={selectedTemplateAsset ? openTemplatePublish : undefined}
                        onShare={
                            selectedDetail.card.status === "completed"
                                ? () => void shareCard(selectedDetail.card)
                                : undefined
                        }
                        onUnpublish={
                            publishedWorkId(selectedDetail.card)
                                ? () =>
                                      requestUnpublish(
                                          publishedWorkId(selectedDetail.card) as string,
                                          selectedDetail.item.assetId,
                                      )
                                : undefined
                        }
                        published={Boolean(publishedWorkId(selectedDetail.card))}
                        publishing={
                            publishMutation.isPending &&
                            Boolean(selectedDetail.card.resultAsset) &&
                            publishMutation.variables?.resultAssetId === selectedDetail.card.resultAsset?.id
                        }
                        viewCount={selectedCounters.viewCount}
                        unpublishing={Boolean(
                            selectedDetail.item.workId &&
                            unpublishMutation.isPending &&
                            unpublishMutation.variables?.workId === selectedDetail.item.workId,
                        )}
                    />
                </WorkRemixAvailabilityProvider>
            ) : null}
        </>
    );
}
