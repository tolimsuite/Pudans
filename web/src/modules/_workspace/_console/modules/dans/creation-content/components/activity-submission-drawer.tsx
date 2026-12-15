"use client";

import { useDeferredValue, useMemo, useState } from "react";

import Link from "next/link";

import { type InfiniteData, useInfiniteQuery, useMutation, useQueryClient } from "@tanstack/react-query";
import { Alert, Button, Drawer, Empty, Input, Select, Skeleton, Tag, Textarea } from "tdesign-react";

import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { consoleErrorMessage } from "@/modules/_workspace/_console/composables/_errors";
import { AssetCoverImage } from "@/modules/_workspace/_index/modules/create/components/asset-cover-image";
import {
    exploreStatusLabel,
    exploreStatusTheme,
    exploreWorkThumbnailUrl,
} from "@/modules/_workspace/_index/modules/explore/composables/_explore";
import { indexExploreWorkHref } from "@/routes/(_workspace)/(_index)/paths";

import { CopyableIdentifier } from "../../../../components/copyable-identifier";
import { DescriptionGrid } from "../../../../components/description-grid";
import { EmptyValue } from "../../../../components/empty-value";
import { formatDateTime } from "../../../../composables/_format";
import {
    type Activity,
    type ActivitySubmission,
    type ActivitySubmissionPage,
    listActivitySubmissions,
    reviewActivitySubmission,
} from "../../composables/_dans";

// 投稿状态覆盖待审核、通过和拒绝三个审核结果。
const SUBMISSION_STATUS_LABELS: Record<string, string> = {
    approved: "已通过",
    rejected: "已拒绝",
    submitted: "待审核",
};

type SubmissionStatusTheme = "danger" | "default" | "success" | "warning";

type ActivitySubmissionDrawerProps = {
    activity: Activity;
    onClose: () => void;
};

type ReviewInput = {
    action: "approve" | "reject";
    submissionId: string;
};

// 提供活动投稿队列和逐条审核入口。
export function ActivitySubmissionDrawer({ activity, onClose }: ActivitySubmissionDrawerProps) {
    const prompt = useMessagePrompt();
    const queryClient = useQueryClient();
    const [reviewNote, setReviewNote] = useState("");
    const [submissionQuery, setSubmissionQuery] = useState("");
    const [submissionStatus, setSubmissionStatus] = useState("ALL");
    const deferredSubmissionQuery = useDeferredValue(submissionQuery.trim());
    const submissionsQuery = useInfiniteQuery<
        ActivitySubmissionPage,
        Error,
        InfiniteData<ActivitySubmissionPage, string | null>,
        readonly ["dans", "creation", "activity-submissions", string, string, string],
        string | null
    >({
        queryFn: ({ pageParam }) =>
            listActivitySubmissions(activity.id, {
                cursor: pageParam,
                limit: 20,
                q: deferredSubmissionQuery,
                status: submissionStatus === "ALL" ? undefined : submissionStatus,
            }),
        initialPageParam: null as string | null,
        getNextPageParam: (lastPage) => lastPage.nextCursor ?? null,
        queryKey: ["dans", "creation", "activity-submissions", activity.id, deferredSubmissionQuery, submissionStatus],
    });
    const submissions = useMemo(
        () => submissionsQuery.data?.pages.flatMap((page) => page.items ?? []) ?? [],
        [submissionsQuery.data?.pages],
    );
    const reviewMutation = useMutation({
        mutationFn: (input: ReviewInput) =>
            reviewActivitySubmission(activity.id, input.submissionId, input.action, reviewNote.trim() || undefined),
        onError: (error) => prompt.error({ content: consoleErrorMessage(error, "投稿审核失败。") }),
        onSuccess: () => {
            prompt.success({ content: "投稿审核已完成。" });
            setReviewNote("");
            void queryClient.invalidateQueries({
                queryKey: ["dans", "creation", "activity-submissions", activity.id],
            });
            void queryClient.invalidateQueries({ queryKey: ["index", "activity"] });
            void queryClient.invalidateQueries({ queryKey: ["index", "creation", "activities"] });
        },
    });

    return (
        <Drawer
            attach="body"
            closeBtn
            destroyOnClose
            footer={false}
            header="投稿队列"
            onClose={onClose}
            size="min(760px, 100vw)"
            visible
        >
            <div className="flex min-w-0 flex-col gap-5">
                <div className="flex min-w-0 flex-wrap items-start justify-between gap-3">
                    <div className="flex min-w-0 flex-col gap-1">
                        <span className="text-base font-semibold break-words">{activity.title || "未命名活动"}</span>
                        <span className="text-xs text-[var(--td-text-color-placeholder)]">
                            平台范围的投稿会按状态进入审核队列。
                        </span>
                        <span className="text-xs text-[var(--td-text-color-secondary)]">
                            奖品：{activity.prizes?.trim() || "暂未设置"}
                        </span>
                    </div>
                    <Tag variant="light">共 {submissions.length} 条</Tag>
                </div>

                <div className="grid gap-2 sm:grid-cols-[minmax(0,1fr)_150px]">
                    <Input
                        clearable
                        onChange={(value) => setSubmissionQuery(String(value))}
                        placeholder="搜索作品标题、描述或作者"
                        value={submissionQuery}
                    />
                    <Select
                        onChange={(value) => setSubmissionStatus(String(value))}
                        options={[
                            { label: "全部状态", value: "ALL" },
                            { label: "待审核", value: "submitted" },
                            { label: "已通过", value: "approved" },
                            { label: "已拒绝", value: "rejected" },
                        ]}
                        value={submissionStatus}
                    />
                </div>

                <div className="flex min-w-0 flex-col gap-2">
                    <span className="text-sm font-medium">审核备注</span>
                    <Textarea
                        disabled={reviewMutation.isPending}
                        maxlength={2000}
                        onChange={(value) => setReviewNote(String(value))}
                        placeholder="通过或拒绝时附加给投稿者，可留空"
                        value={reviewNote}
                    />
                    <span className="text-xs text-[var(--td-text-color-placeholder)]">
                        备注会随本次审核操作提交，最多 2000 个字符。
                    </span>
                </div>

                {submissionsQuery.error ? (
                    <Alert
                        message={`投稿队列加载失败：${consoleErrorMessage(submissionsQuery.error, "投稿队列加载失败。")}`}
                        operation={
                            <Button onClick={() => void submissionsQuery.refetch()} size="small" variant="text">
                                重试
                            </Button>
                        }
                        theme="error"
                    />
                ) : null}
                {submissionsQuery.isPending ? <Skeleton animation="gradient" theme="paragraph" /> : null}
                {!submissionsQuery.isPending && !submissionsQuery.error && submissions.length === 0 ? (
                    <Empty description="暂无投稿" />
                ) : null}
                {submissions.length > 0 ? (
                    <div className="flex flex-col gap-3">
                        {submissions.map((submission) => {
                            const pending =
                                reviewMutation.isPending && reviewMutation.variables?.submissionId === submission.id;

                            return (
                                <SubmissionCard
                                    actionPending={pending}
                                    actionDisabled={reviewMutation.isPending}
                                    key={submission.id}
                                    onReview={(action) =>
                                        reviewMutation.mutate({ action, submissionId: submission.id })
                                    }
                                    pendingAction={pending ? reviewMutation.variables?.action : undefined}
                                    submission={submission}
                                />
                            );
                        })}
                    </div>
                ) : null}
                {submissionsQuery.hasNextPage ? (
                    <Button
                        loading={submissionsQuery.isFetchingNextPage}
                        onClick={() => void submissionsQuery.fetchNextPage()}
                        size="small"
                        variant="outline"
                    >
                        加载更多投稿
                    </Button>
                ) : null}
            </div>
        </Drawer>
    );
}

// 仅待审核投稿显示审核动作，避免重复处理已完结记录。
function SubmissionCard({
    actionDisabled,
    actionPending,
    onReview,
    pendingAction,
    submission,
}: {
    actionDisabled: boolean;
    actionPending: boolean;
    onReview: (action: ReviewInput["action"]) => void;
    pendingAction?: ReviewInput["action"];
    submission: ActivitySubmission;
}) {
    const submitted = submission.status === "submitted";
    const workTitle = submission.workTitle?.trim() || "未命名作品";

    return (
        <div className="flex min-w-0 flex-col gap-3 rounded-xl border border-[var(--td-component-stroke)] p-4">
            <div className="flex min-w-0 flex-wrap items-center justify-between gap-2">
                <div className="flex min-w-0 flex-wrap items-center gap-2">
                    <span className="text-sm font-medium">投稿 {submission.id}</span>
                    <Tag theme={submissionStatusTheme(submission.status)} variant="light">
                        {submissionStatusLabel(submission.status)}
                    </Tag>
                </div>
                {submitted ? (
                    <div className="flex items-center gap-2">
                        <Button
                            disabled={actionDisabled}
                            loading={actionPending && pendingAction === "approve"}
                            onClick={() => onReview("approve")}
                            size="small"
                            theme="primary"
                        >
                            通过
                        </Button>
                        <Button
                            disabled={actionDisabled}
                            loading={actionPending && pendingAction === "reject"}
                            onClick={() => onReview("reject")}
                            size="small"
                            theme="danger"
                        >
                            拒绝
                        </Button>
                    </div>
                ) : null}
            </div>

            <div className="flex min-w-0 gap-3">
                <div className="relative h-24 w-32 shrink-0 overflow-hidden rounded-lg bg-[var(--td-bg-color-secondarycontainer)]">
                    <AssetCoverImage
                        assetId={submission.workCoverAssetId}
                        className="h-full w-full object-cover"
                        fallback={<span className="block h-full w-full" />}
                        previewUrl={exploreWorkThumbnailUrl(submission.workId)}
                        sizes="128px"
                    />
                </div>
                <div className="flex min-w-0 flex-1 flex-col gap-1">
                    {submission.workId ? (
                        <Link
                            className="font-medium break-words text-[var(--td-brand-color)]"
                            href={indexExploreWorkHref(submission.workId)}
                        >
                            {workTitle}
                        </Link>
                    ) : (
                        <span className="font-medium break-words">{workTitle}</span>
                    )}
                    <span className="text-xs text-[var(--td-text-color-placeholder)]">
                        作者：{submission.ownerDisplayName?.trim() || submission.ownerId || "未标注"}
                    </span>
                    <span className="flex flex-wrap items-center gap-2 text-xs">
                        <Tag size="small" theme={exploreStatusTheme(submission.workStatus)} variant="light">
                            {exploreStatusLabel(submission.workStatus)}
                        </Tag>
                        <span className="text-[var(--td-text-color-placeholder)]">
                            作品 ID：
                            <CopyableIdentifier mask value={submission.workId} />
                        </span>
                    </span>
                </div>
            </div>

            <DescriptionGrid
                columns={2}
                items={[
                    { label: "所属账号", value: submission.ownerId ?? <EmptyValue /> },
                    { label: "工作区", value: submission.workspaceId ?? <EmptyValue /> },
                    { label: "提交时间", value: formatDateTime(submission.submittedAt) },
                    { label: "审核时间", value: formatDateTime(submission.reviewedAt) },
                ]}
            />

            <div className="flex min-w-0 flex-col gap-1">
                <span className="text-xs text-[var(--td-text-color-placeholder)]">审核备注</span>
                <span className="text-sm break-words whitespace-pre-wrap">
                    {submission.reviewNote?.trim() || "未填写"}
                </span>
            </div>
        </div>
    );
}

function submissionStatusLabel(status?: string): string {
    return status ? (SUBMISSION_STATUS_LABELS[status] ?? status) : "未知";
}

function submissionStatusTheme(status?: string): SubmissionStatusTheme {
    if (status === "approved") {
        return "success";
    }
    if (status === "rejected") {
        return "danger";
    }
    if (status === "submitted") {
        return "warning";
    }

    return "default";
}
