"use client";

import { type ReactNode, useDeferredValue, useMemo, useState } from "react";

import Link from "next/link";
import { useRouter } from "next/navigation";

import { type InfiniteData, useInfiniteQuery, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import {
    CalendarIcon,
    CheckCircleIcon,
    ChevronLeftIcon,
    ErrorCircleIcon,
    ImageIcon,
    TimeIcon,
} from "tdesign-icons-react";
import { Button, Input, Loading, Tag } from "tdesign-react";

import { GlobalDialog } from "@/components/ui";
import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { consoleErrorMessage } from "@/modules/_workspace/_console/composables/_errors";
import { formatDateTime } from "@/modules/_workspace/_console/composables/_format";
import { useConsoleSession } from "@/modules/_workspace/_console/composables/_session";
import { type WorkRecord } from "@/modules/_workspace/_index/composables/_work";
import {
    exploreStatusLabel,
    exploreStatusTheme,
    exploreWorkThumbnailUrl,
} from "@/modules/_workspace/_index/modules/explore/composables/_explore";
import { INDEX_PAGE_KEYS, indexExploreWorkHref, indexPageHref } from "@/routes/(_workspace)/(_index)/paths";
import { setRemixPreset } from "@/stores/_workspace/remix-preset-store";

import { composerTemplatePreset } from "../../../../components/floating-chat-composer/composer-template";
import { AssetCoverImage } from "../../components/asset-cover-image";
import { viewPublicTemplate } from "../../composables/_public-content";
import {
    type ActivityWorkPage,
    activityCandidateWorksQueryKey,
    activityPhase,
    activityPhaseLabel,
    activityPhaseTheme,
    activityQueryKey,
    activitySubmissionNotice,
    activitySubmissionsQueryKey,
    activityVisibilityLabel,
    activityWorkTitle,
    activityWorksQueryKey,
    getActivityView,
    isSubmissionEligible,
    listActivityWorks,
    listMyActivitySubmissions,
    listSubmissionCandidates,
    submitActivityWork,
} from "./composables/_activity-detail";
import styles from "./styles/activity-detail-view.module.css";

const HERO_SIZES = "(max-width: 1023px) 100vw, 70vw";
const WORK_THUMB_SIZES = "(max-width: 767px) 42vw, (max-width: 1279px) 28vw, 18vw";

type ActivityErrorPanelProps = {
    action?: ReactNode;
    copy: string;
    icon?: ReactNode;
    title: string;
};

function ActivityErrorPanel({ action, copy, icon, title }: ActivityErrorPanelProps) {
    return (
        <div className={styles.statePanel} role="alert">
            <span aria-hidden className={styles.stateIcon}>
                {icon ?? <ErrorCircleIcon size={24} />}
            </span>
            <span className={styles.stateTitle}>{title}</span>
            <span className={styles.stateCopy}>{copy}</span>
            {action}
        </div>
    );
}

type ActivityWorkCardProps = {
    ownerLabel: string;
    work: WorkRecord;
};

function ActivityWorkCard({ ownerLabel, work }: ActivityWorkCardProps) {
    const title = activityWorkTitle(work);

    return (
        <article className={styles.workCard}>
            {work.id ? (
                <Link
                    aria-label={`打开作品 ${title}`}
                    className={styles.workCardLink}
                    href={indexExploreWorkHref(work.id)}
                />
            ) : null}
            <div className={styles.workThumb}>
                <AssetCoverImage
                    assetId={work.coverAssetId ?? work.primaryAssetId}
                    className={styles.workThumbImage}
                    fallback={
                        <span aria-hidden className={styles.workThumbFallback}>
                            <ImageIcon size={26} />
                        </span>
                    }
                    previewUrl={exploreWorkThumbnailUrl(work.id)}
                    sizes={WORK_THUMB_SIZES}
                />
            </div>
            <div className={styles.workCardBody}>
                <h3 className={styles.workCardTitle} title={title}>
                    {title}
                </h3>
                <span className={styles.workCardOwner} title={ownerLabel}>
                    {ownerLabel}
                </span>
                <span className={styles.workCardMeta}>
                    <span className={styles.workCardTime}>
                        {work.publishedAt ? formatDateTime(work.publishedAt) : "发布时间未知"}
                    </span>
                    <Tag size="small" theme={exploreStatusTheme(work.status)} variant="light">
                        {exploreStatusLabel(work.status)}
                    </Tag>
                </span>
            </div>
        </article>
    );
}

type SubmitWorkDialogProps = {
    activityName: string;
    onClose: () => void;
    onSubmitted: () => void;
};

function SubmitWorkDialog({ activityName, onClose, onSubmitted }: SubmitWorkDialogProps) {
    const prompt = useMessagePrompt();
    const queryClient = useQueryClient();
    const sessionQuery = useConsoleSession();
    const [selectedWorkId, setSelectedWorkId] = useState("");
    const [workQuery, setWorkQuery] = useState("");
    const deferredWorkQuery = useDeferredValue(workQuery.trim());
    const creator = sessionQuery.data?.username?.trim() ?? "";
    const candidatesQuery = useInfiniteQuery({
        enabled: Boolean(creator),
        initialPageParam: null as string | null,
        queryFn: ({ pageParam }) => listSubmissionCandidates({ cursor: pageParam, q: deferredWorkQuery }),
        getNextPageParam: (lastPage) => lastPage.nextCursor ?? null,
        queryKey: [...activityCandidateWorksQueryKey(creator), deferredWorkQuery],
        retry: false,
        staleTime: 60_000,
    });
    const candidates = useMemo(
        () =>
            (candidatesQuery.data?.pages.flatMap((page) => page.items ?? []) ?? []).filter(
                (work): work is WorkRecord & { id: string } => work.ownerId === creator && isSubmissionEligible(work),
            ),
        [candidatesQuery.data?.pages, creator],
    );
    const submitMutation = useMutation({
        mutationFn: () => submitActivityWork(activityName, selectedWorkId),
        onSuccess: () => {
            prompt.success("作品已提交，等待审核。");
            void queryClient.invalidateQueries({ queryKey: activitySubmissionsQueryKey(activityName) });
            onSubmitted();
        },
    });
    const submitError = submitMutation.isError
        ? consoleErrorMessage(submitMutation.error, "投稿失败，请稍后重试。")
        : null;

    const handleClose = () => {
        if (submitMutation.isPending) {
            return;
        }
        onClose();
    };

    return (
        <GlobalDialog
            confirmLoading={submitMutation.isPending}
            footer={
                <div className={styles.dialogFooter}>
                    <Button disabled={submitMutation.isPending} onClick={handleClose} variant="outline">
                        取消
                    </Button>
                    <Button
                        disabled={!selectedWorkId || submitMutation.isPending}
                        loading={submitMutation.isPending}
                        onClick={() => submitMutation.mutate()}
                    >
                        提交投稿
                    </Button>
                </div>
            }
            onClose={handleClose}
            open
            title="投稿作品"
        >
            <div className={styles.dialogBody}>
                <p className={styles.dialogHint}>仅显示当前账号已发布的公开作品</p>
                <Input
                    clearable
                    onChange={(value) => setWorkQuery(String(value))}
                    placeholder="搜索作品标题或描述"
                    value={workQuery}
                />
                {submitError ? (
                    <div className={styles.dialogError} role="alert">
                        {submitError}
                    </div>
                ) : null}
                {sessionQuery.isPending ? (
                    <div className={styles.dialogState}>
                        <Loading loading size="18px" />
                        <span>正在读取当前账号…</span>
                    </div>
                ) : !creator ? (
                    <div className={styles.dialogState} role="alert">
                        <span>
                            {sessionQuery.error
                                ? consoleErrorMessage(sessionQuery.error, "登录信息不可用，暂时无法筛选你的作品。")
                                : "登录信息不可用，暂时无法筛选你的作品。"}
                        </span>
                    </div>
                ) : candidatesQuery.isPending ? (
                    <div className={styles.dialogState}>
                        <Loading loading size="18px" />
                        <span>正在加载可投稿作品…</span>
                    </div>
                ) : candidatesQuery.isError ? (
                    <div className={styles.dialogState} role="alert">
                        <span>{consoleErrorMessage(candidatesQuery.error, "可投稿作品加载失败。")}</span>
                        <Button onClick={() => void candidatesQuery.refetch()} size="small" variant="outline">
                            重试
                        </Button>
                    </div>
                ) : candidates.length === 0 ? (
                    <div className={styles.dialogState}>
                        <span>当前已加载的作品中没有可投稿作品。</span>
                    </div>
                ) : (
                    <div aria-label="选择要投稿的作品" className={styles.candidateList} role="radiogroup">
                        {candidates.map((work) => {
                            const title = activityWorkTitle(work);

                            return (
                                <label className={styles.candidateRow} key={work.id}>
                                    <input
                                        checked={selectedWorkId === work.id}
                                        className={styles.candidateRadio}
                                        name="activity-submission-work"
                                        onChange={() => {
                                            setSelectedWorkId(work.id);
                                            submitMutation.reset();
                                        }}
                                        type="radio"
                                        value={work.id}
                                    />
                                    <span className={styles.candidateCopy}>
                                        <span className={styles.candidateTitle} title={title}>
                                            {title}
                                        </span>
                                        <span className={styles.candidateMeta}>
                                            {work.publishedAt ? formatDateTime(work.publishedAt) : "发布时间未知"}
                                        </span>
                                    </span>
                                    <Tag size="small" theme={exploreStatusTheme(work.status)} variant="light">
                                        {exploreStatusLabel(work.status)}
                                    </Tag>
                                </label>
                            );
                        })}
                    </div>
                )}
                {candidatesQuery.hasNextPage && !candidatesQuery.isPending ? (
                    <Button
                        loading={candidatesQuery.isFetchingNextPage}
                        onClick={() => void candidatesQuery.fetchNextPage()}
                        size="small"
                        variant="outline"
                    >
                        加载更多作品
                    </Button>
                ) : null}
            </div>
        </GlobalDialog>
    );
}

function backToCreate(router: ReturnType<typeof useRouter>) {
    if (window.history.length > 1) {
        router.back();
        return;
    }

    router.push(indexPageHref(INDEX_PAGE_KEYS.create));
}

type ActivityDetailViewProps = {
    name: string;
};

// 活动名同时作为接口路径和查询键，进入页面后并行读取活动、作品和我的投稿。
export function ActivityDetailView({ name }: ActivityDetailViewProps) {
    const router = useRouter();
    const prompt = useMessagePrompt();
    const [dialogOpen, setDialogOpen] = useState(false);
    const activityQuery = useQuery({
        queryFn: () => getActivityView(name),
        queryKey: activityQueryKey(name),
        retry: 1,
        staleTime: 5 * 60 * 1000,
    });
    const activity = activityQuery.data;
    const worksQuery = useInfiniteQuery<
        ActivityWorkPage,
        Error,
        InfiniteData<ActivityWorkPage, string | null>,
        readonly ["index", "activity", "works", string],
        string | null
    >({
        queryKey: activityWorksQueryKey(name),
        queryFn: ({ pageParam }) => listActivityWorks(name, pageParam),
        initialPageParam: null,
        getNextPageParam: (lastPage) => lastPage.nextCursor ?? null,
        enabled: activityQuery.isSuccess,
    });
    const submissionsQuery = useQuery({
        enabled: activityQuery.isSuccess,
        queryFn: () => listMyActivitySubmissions(name),
        queryKey: activitySubmissionsQueryKey(name),
        retry: false,
    });
    const works = useMemo(() => worksQuery.data?.pages.flatMap((page) => page.items ?? []) ?? [], [worksQuery.data]);
    const submissions = submissionsQuery.data?.items ?? [];
    const workTitleMap = useMemo(() => {
        const map = new Map<string, string>();

        works.forEach((work) => {
            if (work.id && work.title?.trim()) {
                map.set(work.id, work.title.trim());
            }
        });

        return map;
    }, [works]);
    const title = activity?.title?.trim() || "创作活动";
    const phase = activity ? activityPhase(activity) : undefined;
    const visibilityLabel = activityVisibilityLabel(activity?.visibility);
    const submissionNotice = activitySubmissionNotice(activity);
    const submissionOpen = Boolean(activity) && !submissionNotice;
    const worksEmptyState = worksQuery.data?.pages[0]?.emptyState ?? "该活动还没有公开作品。";
    const submissionsEmptyState = submissionsQuery.data?.emptyState ?? "你还没有投稿该活动。";
    const liveMessage = activityQuery.isPending
        ? "正在加载活动详情。"
        : !activity
          ? ""
          : worksQuery.isFetchingNextPage
            ? "正在加载更多活动作品。"
            : worksQuery.isPending
              ? "正在加载活动作品。"
              : submissionsQuery.isPending
                ? "正在加载我的投稿。"
                : "";

    const applyActivityTemplate = async () => {
        const templateId = activity?.templateId;

        if (!templateId) {
            return;
        }

        try {
            const template = await viewPublicTemplate(templateId);
            const preset = composerTemplatePreset(template);

            if (!preset) {
                throw new Error("该活动模板当前不可使用。");
            }

            setRemixPreset(preset);
            router.push(indexPageHref(INDEX_PAGE_KEYS.create));
        } catch (error) {
            prompt.error({
                content: consoleErrorMessage(error, "活动模板暂不可用，请稍后重试。"),
            });
        }
    };

    return (
        <section aria-labelledby="activity-detail-title" className={styles.page} data-activity-id={name}>
            <span aria-live="polite" className={styles.liveRegion} role="status">
                {liveMessage}
            </span>
            <div className={styles.scroller}>
                <div className={styles.topBar}>
                    <button
                        aria-label="返回创作页"
                        className={styles.backButton}
                        onClick={() => backToCreate(router)}
                        type="button"
                    >
                        <ChevronLeftIcon size={22} />
                    </button>
                    <div className={styles.titleGroup}>
                        <h1 className={styles.pageTitle} id="activity-detail-title">
                            {title}
                        </h1>
                        {activity ? (
                            <div className={styles.badgeRow}>
                                {activity.official === true ? (
                                    <Tag size="small" theme="primary" variant="light">
                                        官方活动
                                    </Tag>
                                ) : null}
                                <Tag size="small" theme={exploreStatusTheme(activity.status)} variant="light">
                                    {exploreStatusLabel(activity.status)}
                                </Tag>
                                {phase ? (
                                    <Tag size="small" theme={activityPhaseTheme(phase)} variant="light">
                                        {activityPhaseLabel(phase)}
                                    </Tag>
                                ) : null}
                                {visibilityLabel ? (
                                    <Tag size="small" theme="default" variant="light">
                                        {visibilityLabel}
                                    </Tag>
                                ) : null}
                            </div>
                        ) : null}
                    </div>
                </div>

                {activityQuery.isPending ? (
                    <div className={styles.statePanel}>
                        <Loading loading size="24px" />
                        <span className={styles.stateCopy}>正在加载活动详情…</span>
                    </div>
                ) : activityQuery.isError || !activity ? (
                    <ActivityErrorPanel
                        action={
                            <Button onClick={() => void activityQuery.refetch()} size="small" variant="outline">
                                重试
                            </Button>
                        }
                        copy={
                            activityQuery.error
                                ? consoleErrorMessage(activityQuery.error, "活动不存在或暂不可见。")
                                : "活动不存在或暂不可见。"
                        }
                        title="活动加载失败"
                    />
                ) : (
                    <>
                        <div className={styles.hero}>
                            <AssetCoverImage
                                assetId={activity.coverAssetId}
                                className={styles.heroImage}
                                fallback={
                                    <span aria-hidden className={styles.heroFallback}>
                                        <CalendarIcon size={40} />
                                    </span>
                                }
                                priority
                                previewUrl={activity.coverUrl}
                                sizes={HERO_SIZES}
                            />
                        </div>

                        <div className={styles.layout}>
                            <div className={styles.mainColumn}>
                                <section aria-labelledby="activity-intro-heading" className={styles.panel}>
                                    <div className={styles.panelHeader}>
                                        <h2 id="activity-intro-heading">活动介绍</h2>
                                    </div>
                                    {activity.description?.trim() ? (
                                        <p className={styles.introCopy}>{activity.description}</p>
                                    ) : (
                                        <p className={styles.sectionHint}>活动暂未填写介绍。</p>
                                    )}
                                    {activity.rules?.trim() ? (
                                        <div className={styles.rulesBlock}>
                                            <h3>参与规则</h3>
                                            <p className={styles.rulesCopy}>{activity.rules}</p>
                                        </div>
                                    ) : null}
                                    <div className={styles.rulesBlock}>
                                        <h3>奖品设置</h3>
                                        {activity.prizes?.trim() ? (
                                            <p className={styles.rulesCopy}>{activity.prizes}</p>
                                        ) : (
                                            <p className={styles.sectionHint}>活动暂未设置奖品。</p>
                                        )}
                                    </div>
                                </section>

                                <section aria-labelledby="activity-works-heading" className={styles.panel}>
                                    <div className={styles.panelHeader}>
                                        <h2 id="activity-works-heading">活动作品</h2>
                                        {works.length > 0 ? (
                                            <span className={styles.sectionHint}>已加载 {works.length} 件</span>
                                        ) : null}
                                    </div>
                                    {worksQuery.isError && works.length === 0 ? (
                                        <ActivityErrorPanel
                                            action={
                                                <Button
                                                    onClick={() => void worksQuery.refetch()}
                                                    size="small"
                                                    variant="outline"
                                                >
                                                    重试
                                                </Button>
                                            }
                                            copy={consoleErrorMessage(worksQuery.error, "活动作品加载失败。")}
                                            icon={<ErrorCircleIcon size={22} />}
                                            title="活动作品加载失败"
                                        />
                                    ) : worksQuery.isPending ? (
                                        <div className={styles.inlineState}>
                                            <Loading loading size="18px" />
                                            <span>正在加载活动作品…</span>
                                        </div>
                                    ) : works.length === 0 ? (
                                        <p className={styles.sectionHint}>{worksEmptyState}</p>
                                    ) : (
                                        <>
                                            <div className={styles.worksGrid}>
                                                {works.map((work, index) => (
                                                    <ActivityWorkCard
                                                        key={work.id ?? `activity-work-${index}`}
                                                        ownerLabel={work.ownerId?.trim() || "未标注作者"}
                                                        work={work}
                                                    />
                                                ))}
                                            </div>
                                            {worksQuery.isError ? (
                                                <div className={styles.errorNotice} role="alert">
                                                    <span>
                                                        {consoleErrorMessage(worksQuery.error, "后续作品加载失败。")}
                                                    </span>
                                                    <Button
                                                        onClick={() => void worksQuery.fetchNextPage()}
                                                        size="small"
                                                        variant="outline"
                                                    >
                                                        重试
                                                    </Button>
                                                </div>
                                            ) : null}
                                            {worksQuery.hasNextPage && !worksQuery.isError ? (
                                                <div className={styles.loadMore}>
                                                    <Button
                                                        loading={worksQuery.isFetchingNextPage}
                                                        onClick={() => void worksQuery.fetchNextPage()}
                                                        size="small"
                                                        variant="outline"
                                                    >
                                                        加载更多
                                                    </Button>
                                                </div>
                                            ) : !worksQuery.isError ? (
                                                <div className={styles.endState}>已展示全部作品</div>
                                            ) : null}
                                        </>
                                    )}
                                </section>
                            </div>

                            <aside aria-label="活动信息" className={styles.sideColumn}>
                                <section aria-labelledby="activity-info-heading" className={styles.panel}>
                                    <div className={styles.panelHeader}>
                                        <h2 id="activity-info-heading">活动信息</h2>
                                    </div>
                                    <div className={styles.infoList}>
                                        <div className={styles.infoRow}>
                                            <CalendarIcon aria-hidden size={17} />
                                            <span>活动开始</span>
                                            <span className={styles.infoValue}>
                                                {activity.startsAt ? formatDateTime(activity.startsAt) : "未设置"}
                                            </span>
                                        </div>
                                        <div className={styles.infoRow}>
                                            <TimeIcon aria-hidden size={17} />
                                            <span>活动结束</span>
                                            <span className={styles.infoValue}>
                                                {activity.endsAt ? formatDateTime(activity.endsAt) : "未设置"}
                                            </span>
                                        </div>
                                        {activity.categoryKey?.trim() ? (
                                            <div className={styles.infoRow}>
                                                <span>活动分类</span>
                                                <span className={styles.infoValue}>{activity.categoryKey}</span>
                                            </div>
                                        ) : null}
                                    </div>
                                    {submissionNotice ? <p className={styles.sectionHint}>{submissionNotice}</p> : null}
                                    <button
                                        className={styles.actionButton}
                                        disabled={!submissionOpen}
                                        onClick={() => setDialogOpen(true)}
                                        type="button"
                                    >
                                        <CheckCircleIcon aria-hidden size={17} />
                                        投稿作品
                                    </button>
                                    {activity.templateId ? (
                                        <button
                                            className={styles.actionButton}
                                            onClick={() => void applyActivityTemplate()}
                                            type="button"
                                        >
                                            <ImageIcon aria-hidden size={17} />
                                            用模板创作 / 参与活动
                                        </button>
                                    ) : null}
                                </section>

                                <section aria-labelledby="activity-submissions-heading" className={styles.panel}>
                                    <div className={styles.panelHeader}>
                                        <h2 id="activity-submissions-heading">我的投稿</h2>
                                        {submissions.length > 0 ? (
                                            <span className={styles.sectionHint}>{submissions.length} 条</span>
                                        ) : null}
                                    </div>
                                    {submissionsQuery.isPending ? (
                                        <div className={styles.inlineState}>
                                            <Loading loading size="18px" />
                                            <span>正在加载我的投稿…</span>
                                        </div>
                                    ) : submissionsQuery.isError ? (
                                        <ActivityErrorPanel
                                            action={
                                                <Button
                                                    onClick={() => void submissionsQuery.refetch()}
                                                    size="small"
                                                    variant="outline"
                                                >
                                                    重试
                                                </Button>
                                            }
                                            copy={consoleErrorMessage(submissionsQuery.error, "我的投稿加载失败。")}
                                            icon={<ErrorCircleIcon size={22} />}
                                            title="我的投稿加载失败"
                                        />
                                    ) : submissions.length === 0 ? (
                                        <p className={styles.sectionHint}>{submissionsEmptyState}</p>
                                    ) : (
                                        <ul className={styles.submissionsList}>
                                            {submissions.map((submission) => {
                                                const workTitle =
                                                    submission.workTitle?.trim() ||
                                                    workTitleMap.get(submission.workId) ||
                                                    `作品 ${submission.workId.slice(0, 8)}`;

                                                return (
                                                    <li className={styles.submissionRow} key={submission.id}>
                                                        <span className={styles.submissionCopy}>
                                                            <Link
                                                                className={styles.submissionTitle}
                                                                href={indexExploreWorkHref(submission.workId)}
                                                            >
                                                                {workTitle}
                                                            </Link>
                                                            <span className={styles.submissionMeta}>
                                                                {(submission.ownerDisplayName?.trim() ||
                                                                    submission.ownerId?.trim() ||
                                                                    "未标注作者") + " · "}
                                                                {submission.submittedAt
                                                                    ? `提交于 ${formatDateTime(submission.submittedAt)}`
                                                                    : "提交时间未知"}
                                                                {submission.reviewedAt
                                                                    ? ` · 审核于 ${formatDateTime(submission.reviewedAt)}`
                                                                    : ""}
                                                            </span>
                                                            {submission.reviewNote?.trim() ? (
                                                                <span className={styles.submissionNote}>
                                                                    审核说明：{submission.reviewNote.trim()}
                                                                </span>
                                                            ) : null}
                                                        </span>
                                                        <Tag
                                                            size="small"
                                                            theme={exploreStatusTheme(submission.status)}
                                                            variant="light"
                                                        >
                                                            {exploreStatusLabel(submission.status)}
                                                        </Tag>
                                                    </li>
                                                );
                                            })}
                                        </ul>
                                    )}
                                </section>
                            </aside>
                        </div>
                    </>
                )}
            </div>

            {dialogOpen ? (
                <SubmitWorkDialog
                    activityName={name}
                    onClose={() => setDialogOpen(false)}
                    onSubmitted={() => setDialogOpen(false)}
                />
            ) : null}
        </section>
    );
}
