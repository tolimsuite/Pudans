"use client";

import { useMemo, useState } from "react";

import Image from "next/image";
import Link from "next/link";
import { useRouter } from "next/navigation";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import {
    AiImageIcon,
    ChevronLeftIcon,
    CloseCircleIcon,
    DownloadIcon,
    ErrorCircleIcon,
    FlagIcon,
    HeartIcon,
    RefreshIcon,
    ShareIcon,
    StarIcon,
} from "tdesign-icons-react";
import { Loading, Tag } from "tdesign-react";

import { confirmGlobalDialog } from "@/components/ui";
import { localShareWarning, shareCountWarning, shareLink, shareSuccessMessage } from "@/composables/share";
import { useCopyToClipboard } from "@/hooks/ui/use-copy-to-clipboard";
import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { consoleErrorMessage } from "@/modules/_workspace/_console/composables/_errors";
import { formatCount, formatDateTime } from "@/modules/_workspace/_console/composables/_format";
import { useConsoleSession } from "@/modules/_workspace/_console/composables/_session";
import { UserAvatar } from "@/modules/_workspace/_console/modules/identity/users/components/user-avatar";
import {
    DOWNLOAD_URL_STALE_TIME,
    WORK_VIEW_QUERY_KEY,
    type WorkDetail,
    type WorkRecord,
    followCreator,
    getRelatedWorks,
    getWorkPlay,
    getWorkView,
    isWorkPlayNotReady,
    resolveWorkKind,
    setWorkFavorite,
    setWorkLike,
    shareWork,
    unpublishWork,
} from "@/modules/_workspace/_index/composables/_work";
import { ExploreKindIcon } from "@/modules/_workspace/_index/modules/explore/components/explore-kind-icon";
import {
    EXPLORE_FEED_QUERY_KEY,
    type ExploreItem,
    exploreKindLabel,
    exploreStatusLabel,
    exploreStatusTheme,
} from "@/modules/_workspace/_index/modules/explore/composables/_explore";
import { useWorkRemix } from "@/modules/_workspace/_index/modules/explore/composables/_remix";
import {
    collectCachedExploreItems,
    findCachedExploreItem,
    findExploreItemByWorkId,
} from "@/modules/_workspace/_index/modules/explore/modules/explore-player/composables/_explore-player";
import { INDEX_PAGE_KEYS, indexPageHref, indexWorkHref } from "@/routes/(_workspace)/(_index)/paths";

import { CREATE_PUBLIC_WORKS_QUERY_KEY, CREATE_RESULT_ASSETS_QUERY_KEY } from "../../composables/_create";
import { ReportWorkDialog } from "./components/report-work-dialog";
import { hasAiGenerationEvidence, resolveWorkPrompt, workVisibilityLabel } from "./composables/_work-detail";
import styles from "./styles/work-detail-view.module.css";

const DETAIL_IMAGE_SIZES = "(max-width: 1023px) 100vw, 70vw";
const RELATED_IMAGE_SIZES = "72px";

type WorkDetailViewProps = {
    name: string;
};

function backToCreate(router: ReturnType<typeof useRouter>) {
    if (window.history.length > 1) {
        router.back();
        return;
    }

    router.push(indexPageHref(INDEX_PAGE_KEYS.create));
}

// 作品详情始终按路由名请求，避免使用列表中的旧数据展示过期审核状态。
export function WorkDetailView({ name }: WorkDetailViewProps) {
    const router = useRouter();
    const queryClient = useQueryClient();
    const prompt = useMessagePrompt();
    const remix = useWorkRemix();
    const sessionQuery = useConsoleSession();
    const { copy } = useCopyToClipboard();
    const [reportOpen, setReportOpen] = useState(false);
    const [sharing, setSharing] = useState(false);

    const viewQuery = useQuery({
        queryFn: () => getWorkView(name),
        queryKey: WORK_VIEW_QUERY_KEY(name),
        retry: 1,
        staleTime: 30 * 1000,
    });
    const detail = viewQuery.data;
    const work = detail?.work;
    const cachedFeedItem = work?.id ? findCachedExploreItem(queryClient, work.id) : undefined;
    const feedItemQuery = useQuery({
        enabled: Boolean(work?.id) && !cachedFeedItem,
        queryFn: () => findExploreItemByWorkId(work?.id ?? name),
        queryKey: ["index", "explore", "work-feed-item", work?.id ?? name],
        staleTime: Infinity,
    });
    const feedItem = cachedFeedItem ?? feedItemQuery.data ?? undefined;
    const playQuery = useQuery({
        enabled: viewQuery.isSuccess,
        queryFn: () => getWorkPlay(name),
        queryKey: ["index", "work", "play", name],
        retry: false,
        staleTime: DOWNLOAD_URL_STALE_TIME,
    });
    const relatedQuery = useQuery({
        enabled: viewQuery.isSuccess,
        queryFn: () => getRelatedWorks(name),
        queryKey: ["index", "work", "related", name],
        staleTime: 60 * 1000,
    });
    const relatedFeedMap = useMemo(() => {
        const map = new Map<string, ExploreItem>();
        const relatedIds = new Set((relatedQuery.data?.items ?? []).map((item) => item.id).filter(Boolean));

        collectCachedExploreItems(queryClient).forEach((item) => {
            if (item.workId && relatedIds.has(item.workId)) {
                map.set(item.workId, item);
            }
        });

        return map;
    }, [queryClient, relatedQuery.data]);

    const likeMutation = useMutation({
        mutationFn: (active: boolean) => setWorkLike(name, active),
        onMutate: async (active) => {
            const queryKey = WORK_VIEW_QUERY_KEY(name);
            await queryClient.cancelQueries({ queryKey });
            const previous = queryClient.getQueryData<WorkDetail>(queryKey);

            if (previous) {
                queryClient.setQueryData<WorkDetail>(queryKey, {
                    ...previous,
                    liked: active,
                    likeCount: Math.max(0, previous.likeCount + (active ? 1 : -1)),
                });
            }

            return previous;
        },
        onError: (error, _active, previous) => {
            if (previous) {
                queryClient.setQueryData<WorkDetail>(WORK_VIEW_QUERY_KEY(name), (current) =>
                    current ? { ...current, liked: previous.liked, likeCount: previous.likeCount } : previous,
                );
            }
            prompt.error({ content: consoleErrorMessage(error, "点赞失败，请稍后重试。") });
        },
        onSuccess: (result) => {
            const queryKey = WORK_VIEW_QUERY_KEY(name);
            queryClient.setQueryData<WorkDetail>(queryKey, (current) =>
                current ? { ...current, liked: result.active, likeCount: result.count } : current,
            );
        },
    });
    const favoriteMutation = useMutation({
        mutationFn: (active: boolean) => setWorkFavorite(name, active),
        onMutate: async (active) => {
            const queryKey = WORK_VIEW_QUERY_KEY(name);
            await queryClient.cancelQueries({ queryKey });
            const previous = queryClient.getQueryData<WorkDetail>(queryKey);

            if (previous) {
                queryClient.setQueryData<WorkDetail>(queryKey, {
                    ...previous,
                    favorited: active,
                    favoriteCount: Math.max(0, previous.favoriteCount + (active ? 1 : -1)),
                });
            }

            return previous;
        },
        onError: (error, _active, previous) => {
            if (previous) {
                queryClient.setQueryData<WorkDetail>(WORK_VIEW_QUERY_KEY(name), (current) =>
                    current
                        ? { ...current, favorited: previous.favorited, favoriteCount: previous.favoriteCount }
                        : previous,
                );
            }
            prompt.error({ content: consoleErrorMessage(error, "收藏失败，请稍后重试。") });
        },
        onSuccess: (result) => {
            const queryKey = WORK_VIEW_QUERY_KEY(name);
            queryClient.setQueryData<WorkDetail>(queryKey, (current) =>
                current ? { ...current, favorited: result.active, favoriteCount: result.count } : current,
            );
        },
    });
    const shareMutation = useMutation({
        mutationFn: () => shareWork(name),
        onSuccess: (result) => {
            queryClient.setQueryData<WorkDetail>(WORK_VIEW_QUERY_KEY(name), (current) =>
                current ? { ...current, shareCount: result.shareCount } : current,
            );
        },
    });
    const followMutation = useMutation({
        mutationFn: (creatorId: string) => followCreator(creatorId),
        onError: (error) => prompt.error({ content: consoleErrorMessage(error, "关注失败，请稍后重试。") }),
        onSuccess: (result) => {
            queryClient.setQueryData<WorkDetail>(WORK_VIEW_QUERY_KEY(name), (current) =>
                current ? { ...current, creatorFollowed: result.following } : current,
            );
            prompt.success("已关注创作者。");
        },
    });
    const unpublishMutation = useMutation({
        mutationFn: () => unpublishWork(name),
        onError: (error) => prompt.error({ content: consoleErrorMessage(error, "下架失败，请稍后重试。") }),
        onSuccess: (updatedWork) => {
            queryClient.setQueryData<WorkDetail>(WORK_VIEW_QUERY_KEY(name), (current) =>
                current ? { ...current, work: updatedWork } : current,
            );
            prompt.success("作品已下架。");
            void queryClient.invalidateQueries({ queryKey: CREATE_PUBLIC_WORKS_QUERY_KEY });
            void queryClient.invalidateQueries({ queryKey: CREATE_RESULT_ASSETS_QUERY_KEY });
            void queryClient.invalidateQueries({ queryKey: EXPLORE_FEED_QUERY_KEY });
        },
    });

    const liked = detail?.liked ?? false;
    const likeCount = detail?.likeCount ?? work?.likeCount ?? 0;
    const favorited = detail?.favorited ?? false;
    const favoriteCount = detail?.favoriteCount ?? work?.favoriteCount ?? 0;
    const shareCount = detail?.shareCount ?? work?.shareCount ?? 0;
    const remixCount = detail?.remixCount ?? work?.remixCount ?? 0;
    const following = detail?.creatorFollowed ?? false;
    const ownWork = Boolean(sessionQuery.data?.username && work?.ownerId === sessionQuery.data.username);
    const kind = work ? resolveWorkKind(work, feedItem?.kind ?? undefined, playQuery.data?.downloadUrl) : undefined;
    const title = work?.title?.trim() || "未命名作品";
    const authorName = ownWork
        ? sessionQuery.data?.username || sessionQuery.data?.displayName || "创作者"
        : feedItem?.authorName?.trim() || "创作者";
    const authorMeta = "创作者";
    const promptText = work ? resolveWorkPrompt(work.metadata) : undefined;
    const aiGenerated = work ? hasAiGenerationEvidence(work.metadata) : false;
    const description = work?.description?.trim() || "暂无作品简介。";
    const downloadUrl = playQuery.data?.downloadUrl;
    const publiclyPublishedWork = work?.status === "published" && work?.visibility === "public";

    const copyPrompt = async () => {
        if (!promptText) {
            return;
        }

        const copied = await copy(promptText);

        if (copied) {
            prompt.success("提示词已复制。");
        } else {
            prompt.error("复制失败，请手动选择内容后复制。");
        }
    };

    const handleShare = async () => {
        if (sharing) {
            return;
        }

        setSharing(true);

        try {
            const { outcome, url } = await shareLink({ copy, path: indexWorkHref(name), title });

            if (outcome === "cancelled") {
                return;
            }
            if (outcome === "local-only") {
                prompt.warning(localShareWarning(url));
                return;
            }
            if (outcome === "failed") {
                prompt.error("复制分享链接失败，请手动复制浏览器地址。");
                return;
            }
            try {
                await shareMutation.mutateAsync();
                prompt.success(shareSuccessMessage(outcome, publiclyPublishedWork ? "member" : "restricted"));
            } catch (error) {
                prompt.warning(shareCountWarning(outcome, consoleErrorMessage(error)));
            }
        } finally {
            setSharing(false);
        }
    };

    const handleRemix = () => {
        // 做同款只把参数回显到创作页输入框，不再创建草稿作品。
        if (!promptText || (kind !== "image" && kind !== "video")) {
            prompt.warning("该作品暂无可复用的生成参数。");
            return;
        }

        const metadataModelId = work?.metadata?.modelId;

        remix({
            ...(feedItem ?? {}),
            assetId: feedItem?.assetId ?? work?.primaryAssetId ?? name,
            kind,
            modelId: feedItem?.modelId ?? (typeof metadataModelId === "string" ? metadataModelId : null),
            prompt: promptText,
            workId: feedItem?.workId ?? work?.id ?? null,
        });
    };
    const requestUnpublish = () => {
        confirmGlobalDialog({
            title: "下架作品",
            content: "下架后作品会从探索页移除，生成结果和作品记录仍会保留，可再次发布。",
            confirmText: "下架",
            danger: true,
            onConfirm: () => unpublishMutation.mutate(),
        });
    };

    if (viewQuery.isPending) {
        return (
            <section aria-labelledby="work-detail-title" className={styles.page}>
                <h1 className="sr-only" id="work-detail-title">
                    作品播放页
                </h1>
                <div className={styles.topBar}>
                    <button
                        aria-label="返回创作页"
                        className={styles.backButton}
                        onClick={() => backToCreate(router)}
                        type="button"
                    >
                        <ChevronLeftIcon size={20} />
                    </button>
                    <span className={styles.topBarName}>作品</span>
                </div>
                <div className={styles.detailState} role="status">
                    <Loading loading size="24px" />
                    <span>正在加载作品…</span>
                </div>
            </section>
        );
    }

    if (viewQuery.isError || !work) {
        return (
            <section aria-labelledby="work-detail-title" className={styles.page}>
                <h1 className="sr-only" id="work-detail-title">
                    作品播放页
                </h1>
                <div className={styles.topBar}>
                    <button
                        aria-label="返回创作页"
                        className={styles.backButton}
                        onClick={() => backToCreate(router)}
                        type="button"
                    >
                        <ChevronLeftIcon size={20} />
                    </button>
                    <span className={styles.topBarName}>作品</span>
                </div>
                <div className={styles.detailState} role="alert">
                    <span aria-hidden className={styles.mediaIcon}>
                        <ErrorCircleIcon size={26} />
                    </span>
                    <strong className={styles.mediaStateTitle}>作品加载失败</strong>
                    <span>{viewQuery.error ? consoleErrorMessage(viewQuery.error) : "作品不存在或暂不可见。"}</span>
                    <button className={styles.mediaStateButton} onClick={() => void viewQuery.refetch()} type="button">
                        <RefreshIcon size={16} />
                        重试
                    </button>
                </div>
            </section>
        );
    }

    return (
        <section aria-labelledby="work-detail-title" className={styles.page} data-work-id={name}>
            <div className={styles.scroller}>
                <header className={styles.topBar}>
                    <button
                        aria-label="返回创作页"
                        className={styles.backButton}
                        onClick={() => backToCreate(router)}
                        type="button"
                    >
                        <ChevronLeftIcon size={20} />
                    </button>
                    <span className={styles.topBarTitle}>
                        <span className={styles.topBarKicker}>作品</span>
                        <span className={styles.topBarName}>{title}</span>
                    </span>
                    <div className={styles.topBarActions}>
                        {ownWork && work.status === "published" ? (
                            <button
                                aria-label="下架作品"
                                className={styles.reactionButton}
                                disabled={unpublishMutation.isPending}
                                onClick={requestUnpublish}
                                type="button"
                            >
                                <CloseCircleIcon size={17} />
                                <span>{unpublishMutation.isPending ? "下架中…" : "下架"}</span>
                            </button>
                        ) : null}
                        {downloadUrl ? (
                            <a
                                aria-label="下载作品文件"
                                className={`${styles.reactionButton} ${styles.reactionLink}`}
                                download={title}
                                href={downloadUrl}
                            >
                                <DownloadIcon size={17} />
                                <span className={styles.downloadText}>下载</span>
                            </a>
                        ) : null}
                    </div>
                </header>

                <div className={styles.layout}>
                    <div className={styles.primaryColumn}>
                        <div
                            aria-label="作品播放区域"
                            className={styles.mediaStage}
                            data-kind={kind ?? "unknown"}
                            role="region"
                        >
                            {playQuery.isPending ? (
                                <div className={styles.mediaState} role="status">
                                    <Loading loading size="22px" />
                                    <span>正在加载播放文件…</span>
                                </div>
                            ) : playQuery.isError ? (
                                <div className={styles.mediaState} role="alert">
                                    <span aria-hidden className={styles.mediaIcon}>
                                        <ErrorCircleIcon size={28} />
                                    </span>
                                    <strong className={styles.mediaStateTitle}>暂时无法播放</strong>
                                    <span>
                                        {isWorkPlayNotReady(playQuery.error)
                                            ? "作品暂无可播放的文件。"
                                            : consoleErrorMessage(playQuery.error, "播放文件加载失败，请稍后重试。")}
                                    </span>
                                    <button
                                        className={styles.mediaStateButton}
                                        onClick={() => void playQuery.refetch()}
                                        type="button"
                                    >
                                        <RefreshIcon size={16} />
                                        重试
                                    </button>
                                </div>
                            ) : downloadUrl ? (
                                kind === "video" ? (
                                    <video
                                        aria-label={`${title} 视频播放器`}
                                        className={styles.mediaVideo}
                                        controls
                                        playsInline
                                        poster={feedItem?.thumbnailUrl?.trim() || undefined}
                                        preload="metadata"
                                        src={downloadUrl}
                                    />
                                ) : kind === "image" ? (
                                    <Image
                                        alt={title}
                                        className={styles.mediaImage}
                                        fill
                                        sizes={DETAIL_IMAGE_SIZES}
                                        src={downloadUrl}
                                        unoptimized
                                    />
                                ) : kind === "audio" ? (
                                    <div className={styles.audioStage}>
                                        <span aria-hidden className={styles.audioIcon}>
                                            <ExploreKindIcon kind="audio" size={40} />
                                        </span>
                                        <div className={styles.audioCopy}>
                                            <strong>{title}</strong>
                                            <span>{authorName}</span>
                                        </div>
                                        <audio
                                            aria-label={`${title} 音频播放器`}
                                            className={styles.audioPlayer}
                                            controls
                                            preload="metadata"
                                            src={downloadUrl}
                                        />
                                    </div>
                                ) : (
                                    <div className={styles.mediaState}>
                                        <span aria-hidden className={styles.mediaIcon}>
                                            <ExploreKindIcon kind={kind} size={30} />
                                        </span>
                                        <strong className={styles.mediaStateTitle}>暂不支持在线预览</strong>
                                        <span>该作品类型无法在浏览器中直接播放，可下载文件后查看。</span>
                                        <a className={styles.mediaStateButton} download={title} href={downloadUrl}>
                                            <DownloadIcon size={16} />
                                            下载文件
                                        </a>
                                    </div>
                                )
                            ) : (
                                <div className={styles.mediaState}>
                                    <span aria-hidden className={styles.mediaIcon}>
                                        <ExploreKindIcon kind={kind} size={30} />
                                    </span>
                                    <strong className={styles.mediaStateTitle}>暂无可播放文件</strong>
                                    <span>作品没有可用的播放文件。</span>
                                </div>
                            )}
                        </div>

                        <div aria-label="作品互动" className={styles.reactionBar} role="group">
                            <button
                                aria-label={liked ? "取消点赞" : "点赞"}
                                aria-pressed={liked}
                                className={`${styles.reactionButton} ${liked ? styles.reactionActive : ""}`}
                                disabled={likeMutation.isPending}
                                onClick={() => likeMutation.mutate(!liked)}
                                type="button"
                            >
                                <HeartIcon size={18} />
                                <span>点赞</span>
                                <span className={styles.reactionCount}>{formatCount(likeCount)}</span>
                            </button>
                            <button
                                aria-label={favorited ? "取消收藏" : "收藏"}
                                aria-pressed={favorited}
                                className={`${styles.reactionButton} ${favorited ? styles.reactionActive : ""}`}
                                disabled={favoriteMutation.isPending}
                                onClick={() => favoriteMutation.mutate(!favorited)}
                                type="button"
                            >
                                <StarIcon size={18} />
                                <span>收藏</span>
                                <span className={styles.reactionCount}>{formatCount(favoriteCount)}</span>
                            </button>
                            <button
                                aria-label="分享作品"
                                className={styles.reactionButton}
                                disabled={sharing || shareMutation.isPending}
                                onClick={() => void handleShare()}
                                type="button"
                            >
                                <ShareIcon size={18} />
                                <span>分享</span>
                                <span className={styles.reactionCount}>{formatCount(shareCount)}</span>
                            </button>
                            <button
                                aria-label="做同款"
                                className={styles.reactionButton}
                                disabled={!promptText || (kind !== "image" && kind !== "video")}
                                onClick={handleRemix}
                                title={
                                    promptText && (kind === "image" || kind === "video")
                                        ? undefined
                                        : "该作品暂无可复用的生成参数。"
                                }
                                type="button"
                            >
                                <RefreshIcon size={18} />
                                <span>做同款</span>
                                <span className={styles.reactionCount}>{formatCount(remixCount)}</span>
                            </button>
                            <button
                                aria-label="举报作品"
                                className={`${styles.reactionButton} ${styles.reactionDanger}`}
                                onClick={() => setReportOpen(true)}
                                type="button"
                            >
                                <FlagIcon size={18} />
                                <span>举报</span>
                            </button>
                        </div>
                    </div>

                    <aside aria-label="作品信息" className={styles.infoColumn}>
                        <div className={styles.detailHeader}>
                            <div className={styles.badgeRow}>
                                {kind ? (
                                    <Tag size="small" theme="default" variant="light">
                                        <span className={styles.kindTag}>
                                            <ExploreKindIcon kind={kind} size={13} />
                                            {exploreKindLabel(kind)}
                                        </span>
                                    </Tag>
                                ) : null}
                                <Tag size="small" theme={exploreStatusTheme(work.status)} variant="light">
                                    {exploreStatusLabel(work.status)}
                                </Tag>
                                {work.visibility ? (
                                    <Tag size="small" theme="default" variant="light">
                                        {workVisibilityLabel(work.visibility)}
                                    </Tag>
                                ) : null}
                            </div>
                            <h1 className={styles.workTitle} id="work-detail-title">
                                {title}
                            </h1>
                            <p className={styles.workDescription}>{description}</p>
                        </div>

                        <div className={styles.creatorRow}>
                            <UserAvatar name={authorName} size={40} />
                            <span className={styles.creatorCopy}>
                                <span className={styles.creatorName}>{authorName}</span>
                                <span className={styles.creatorMeta}>{authorMeta}</span>
                            </span>
                            <span className={styles.creatorActions}>
                                {aiGenerated ? (
                                    <span className={styles.aiBadge}>
                                        <AiImageIcon size={14} />
                                        AI 生成
                                    </span>
                                ) : null}
                                {ownWork ? (
                                    <span className={styles.ownBadge}>我的作品</span>
                                ) : work.ownerId ? (
                                    following ? (
                                        <span className={styles.followingBadge}>已关注</span>
                                    ) : (
                                        <button
                                            className={styles.followButton}
                                            disabled={followMutation.isPending}
                                            onClick={() => followMutation.mutate(work.ownerId ?? "")}
                                            type="button"
                                        >
                                            关注
                                        </button>
                                    )
                                ) : null}
                            </span>
                        </div>

                        <dl className={styles.stats}>
                            <div className={styles.statItem}>
                                <dt>浏览</dt>
                                <dd>{formatCount(detail?.viewCount ?? work.viewCount ?? 0)}</dd>
                            </div>
                            <div className={styles.statItem}>
                                <dt>点赞</dt>
                                <dd>{formatCount(likeCount)}</dd>
                            </div>
                            <div className={styles.statItem}>
                                <dt>收藏</dt>
                                <dd>{formatCount(favoriteCount)}</dd>
                            </div>
                            <div className={styles.statItem}>
                                <dt>分享</dt>
                                <dd>{formatCount(shareCount)}</dd>
                            </div>
                            <div className={styles.statItem}>
                                <dt>二创</dt>
                                <dd>{formatCount(remixCount)}</dd>
                            </div>
                        </dl>

                        <dl className={styles.metaList}>
                            <div>
                                <dt>发布时间</dt>
                                <dd>{formatDateTime(work.publishedAt ?? work.createdAt)}</dd>
                            </div>
                            <div>
                                <dt>作品编号</dt>
                                <dd className={styles.mono}>{work.id ?? "—"}</dd>
                            </div>
                        </dl>

                        {promptText ? (
                            <section className={styles.promptCard}>
                                <div className={styles.promptHeader}>
                                    <strong>提示词</strong>
                                    <button
                                        className={`${styles.copyButton} ${styles.copyButtonInteractive}`}
                                        onClick={() => void copyPrompt()}
                                        type="button"
                                    >
                                        复制
                                    </button>
                                </div>
                                <p className={styles.promptText}>{promptText}</p>
                            </section>
                        ) : null}

                        <section aria-label="相关作品" className={styles.relatedRail}>
                            <div className={styles.relatedHeader}>
                                <strong>相关作品</strong>
                                <span>{relatedQuery.data?.items?.length ?? 0} 个</span>
                            </div>
                            {relatedQuery.isPending ? (
                                <div className={styles.relatedState} role="status">
                                    <Loading loading size="16px" />
                                    正在加载相关作品…
                                </div>
                            ) : relatedQuery.isError ? (
                                <div className={styles.relatedState} role="alert">
                                    <span>{consoleErrorMessage(relatedQuery.error, "相关作品加载失败。")}</span>
                                    <button
                                        className={styles.relatedRetry}
                                        onClick={() => void relatedQuery.refetch()}
                                        type="button"
                                    >
                                        重试
                                    </button>
                                </div>
                            ) : (relatedQuery.data?.items?.length ?? 0) === 0 ? (
                                <div className={styles.relatedState}>
                                    {relatedQuery.data?.emptyState || "暂无相关作品。"}
                                </div>
                            ) : (
                                <div className={styles.relatedList}>
                                    {(relatedQuery.data?.items ?? []).map((item) =>
                                        item.id ? (
                                            <RelatedWork
                                                feedItem={relatedFeedMap.get(item.id)}
                                                key={item.id}
                                                work={item}
                                            />
                                        ) : null,
                                    )}
                                </div>
                            )}
                        </section>
                    </aside>
                </div>
            </div>

            <ReportWorkDialog name={name} onClose={() => setReportOpen(false)} open={reportOpen} />
        </section>
    );
}

function RelatedWork({ feedItem, work }: { feedItem?: ExploreItem; work: WorkRecord }) {
    const title = work.title?.trim() || "未命名作品";
    const thumbnailUrl =
        feedItem?.thumbnailUrl?.trim() || (feedItem?.kind === "image" ? feedItem.playbackUrl?.trim() : undefined);
    const kind = resolveWorkKind(work, feedItem?.kind ?? undefined);

    return (
        <Link aria-label={`打开相关作品 ${title}`} className={styles.relatedItem} href={indexWorkHref(work.id ?? "")}>
            <span className={styles.relatedThumb}>
                {thumbnailUrl ? (
                    <Image
                        alt=""
                        className={styles.relatedImage}
                        fill
                        sizes={RELATED_IMAGE_SIZES}
                        src={thumbnailUrl}
                        unoptimized
                    />
                ) : (
                    <ExploreKindIcon kind={kind} size={18} />
                )}
            </span>
            <span className={styles.relatedCopy}>
                <span className={styles.relatedTitle}>{title}</span>
                <span className={styles.relatedMeta}>{kind ? exploreKindLabel(kind) : "素材"}</span>
            </span>
        </Link>
    );
}
