"use client";

import { useMemo, useState } from "react";

import { useInfiniteQuery, useMutation } from "@tanstack/react-query";
import { CheckCircleIcon, RefreshIcon } from "tdesign-icons-react";
import { Alert, Button, Tag, Textarea } from "tdesign-react";
import type { TableProps } from "tdesign-react";

import { GlobalDialog } from "@/components/ui";
import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { usePermission } from "@/hooks/utils/use-permission";

import { ConsoleTable } from "../../../components/console-table";
import { CopyableIdentifier } from "../../../components/copyable-identifier";
import { DescriptionGrid } from "../../../components/description-grid";
import { EmptyValue } from "../../../components/empty-value";
import { flattenCursorPages } from "../../../composables/_cursor-pages";
import { consoleErrorMessage } from "../../../composables/_errors";
import { formatDateTime } from "../../../composables/_format";
import { useConsoleSession } from "../../../composables/_session";
import { DansPage } from "../components/page";
import {
    type Template,
    type TemplateReviewInput,
    changeContentStatus,
    listTemplates,
    rejectTemplate,
} from "../composables/_dans";
import { TemplateCover } from "./components/template-cover";

const TEMPLATE_REVIEW_QUERY_KEY = ["dans", "creation", "template-review", "submitted"] as const;
const TEMPLATE_REVIEW_PAGE_SIZE = 50;

const MEDIA_TYPE_LABELS: Record<string, string> = {
    image: "图片",
    video: "视频",
};

type ReviewInput = TemplateReviewInput & {
    id: string;
};

// 只读取待审核模板，通过后自动上架，驳回必须填写理由。
export function TemplateReviewView() {
    const prompt = useMessagePrompt();
    const [selected, setSelected] = useState<Template>();
    const [rejecting, setRejecting] = useState<Template>();
    const sessionQuery = useConsoleSession();
    const { can } = usePermission({ permissions: sessionQuery.data?.uiPermissions }, "template-review:view");
    const canApprove = can("creation-content:approve") && can("creation-content:publish");
    const canReject = can("creation-content:reject");
    const reviewQuery = useInfiniteQuery({
        initialPageParam: null as string | null,
        queryFn: ({ pageParam }) => listTemplates(TEMPLATE_REVIEW_PAGE_SIZE, null, "submitted", pageParam),
        getNextPageParam: (lastPage) => lastPage.nextCursor ?? null,
        queryKey: TEMPLATE_REVIEW_QUERY_KEY,
    });
    const templates = useMemo(() => flattenCursorPages(reviewQuery.data?.pages ?? []), [reviewQuery.data]);
    const refresh = () => void reviewQuery.refetch();
    const approveMutation = useMutation({
        mutationFn: async (template: Template) => {
            await changeContentStatus("templates", template.id, "approve");
            await changeContentStatus("templates", template.id, "publish");
            return template;
        },
        onError: (error) => {
            prompt.error({ content: consoleErrorMessage(error, "模板审核失败，请稍后重试。") });
            void reviewQuery.refetch();
        },
        onSuccess: (template) => {
            prompt.success({ content: `模板“${templateTitle(template)}”已通过审核并上架。` });
            setSelected(undefined);
            void reviewQuery.refetch();
        },
    });
    const rejectMutation = useMutation({
        mutationFn: (input: ReviewInput) => rejectTemplate(input.id, { reviewNote: input.reviewNote }),
        onError: (error) => prompt.error({ content: consoleErrorMessage(error, "模板驳回失败，请稍后重试。") }),
        onSuccess: () => {
            prompt.success({ content: "模板已驳回。" });
            setRejecting(undefined);
            setSelected(undefined);
            void reviewQuery.refetch();
        },
    });
    const actionPending = approveMutation.isPending || rejectMutation.isPending;
    const columns: TableProps<Template>["columns"] = [
        {
            cell: ({ row }) => (
                <TemplateCover
                    alt={templateTitle(row)}
                    assetId={row.coverAssetId}
                    previewUrl={templatePreviewUrl(row, "previewUrl")}
                    previewVideoUrl={templatePreviewUrl(row, "previewVideoUrl")}
                    video={row.mediaType === "video"}
                />
            ),
            colKey: "coverAssetId",
            title: "封面",
            width: 120,
        },
        {
            cell: ({ row }) => (
                <div className="flex min-w-0 flex-col gap-1">
                    <span className="font-medium">{templateTitle(row)}</span>
                    <span className="line-clamp-2 text-xs text-[var(--td-text-color-secondary)]">
                        {row.description?.trim() || row.id}
                    </span>
                </div>
            ),
            colKey: "title",
            title: "标题",
        },
        {
            cell: ({ row }) => <CopyableIdentifier value={row.ownerId} />,
            colKey: "ownerId",
            title: "提交人",
        },
        {
            cell: ({ row }) => formatDateTime(row.updatedAt ?? row.createdAt),
            colKey: "updatedAt",
            title: "提交时间",
        },
        {
            cell: ({ row }) => (
                <Button disabled={actionPending} onClick={() => setSelected(row)} size="small" variant="outline">
                    查看
                </Button>
            ),
            colKey: "actions",
            title: "操作",
            width: 100,
        },
    ];

    return (
        <>
            <DansPage
                actions={
                    <Button icon={<RefreshIcon />} loading={reviewQuery.isFetching} onClick={refresh} variant="outline">
                        刷新
                    </Button>
                }
                description="审核公开发布的 AI 模板，通过后立即上架，驳回时需填写理由。"
                icon={<CheckCircleIcon size={22} />}
                metrics={[{ label: "待审核已加载", value: templates.length }]}
                section="创作"
                title="AI 模板审核"
            >
                {!canApprove || !canReject ? (
                    <Alert message="当前账号缺少模板审核操作权限，只能查看待审核模板。" theme="warning" />
                ) : null}
                <ConsoleTable
                    columns={columns}
                    data={templates}
                    error={reviewQuery.error}
                    loading={reviewQuery.isPending}
                    onRetry={refresh}
                    rowKey="id"
                    title="待审核模板"
                />
                {reviewQuery.hasNextPage ? (
                    <div className="mt-4 flex justify-center">
                        <Button
                            loading={reviewQuery.isFetchingNextPage}
                            onClick={() => void reviewQuery.fetchNextPage()}
                            size="small"
                            variant="outline"
                        >
                            加载更多
                        </Button>
                    </div>
                ) : null}
            </DansPage>
            {selected ? (
                <TemplateReviewDetailDialog
                    approvePending={approveMutation.isPending && approveMutation.variables?.id === selected.id}
                    canApprove={canApprove}
                    canReject={canReject}
                    onApprove={() => approveMutation.mutate(selected)}
                    onClose={() => {
                        if (!actionPending) {
                            setSelected(undefined);
                        }
                    }}
                    onReject={() => setRejecting(selected)}
                    pending={actionPending}
                    rejectPending={rejectMutation.isPending}
                    template={selected}
                />
            ) : null}
            {rejecting ? (
                <TemplateRejectDialog
                    onCancel={() => {
                        if (!rejectMutation.isPending) {
                            setRejecting(undefined);
                        }
                    }}
                    onConfirm={(reviewNote) => rejectMutation.mutate({ id: rejecting.id, reviewNote })}
                    pending={rejectMutation.isPending}
                    template={rejecting}
                />
            ) : null}
        </>
    );
}

function TemplateReviewDetailDialog({
    approvePending,
    canApprove,
    canReject,
    onApprove,
    onClose,
    onReject,
    pending,
    rejectPending,
    template,
}: {
    approvePending: boolean;
    canApprove: boolean;
    canReject: boolean;
    onApprove: () => void;
    onClose: () => void;
    onReject: () => void;
    pending: boolean;
    rejectPending: boolean;
    template: Template;
}) {
    const title = templateTitle(template);

    return (
        <GlobalDialog
            footer={
                <div className="flex flex-wrap items-center justify-end gap-2">
                    <Button disabled={pending} onClick={onClose} variant="outline">
                        关闭
                    </Button>
                    {canReject ? (
                        <Button
                            disabled={pending}
                            loading={rejectPending}
                            onClick={onReject}
                            theme="danger"
                            variant="outline"
                        >
                            驳回
                        </Button>
                    ) : null}
                    {canApprove ? (
                        <Button disabled={pending} loading={approvePending} onClick={onApprove} theme="primary">
                            通过
                        </Button>
                    ) : null}
                </div>
            }
            onClose={onClose}
            open
            title="模板审核详情"
            width={880}
        >
            <div className="flex min-w-0 flex-col gap-5">
                <TemplateCover
                    alt={title}
                    assetId={template.coverAssetId}
                    previewUrl={templatePreviewUrl(template, "previewUrl")}
                    previewVideoUrl={templatePreviewUrl(template, "previewVideoUrl")}
                    variant="detail"
                    video={template.mediaType === "video"}
                />
                <div className="flex min-w-0 flex-wrap items-center gap-2">
                    <span className="text-lg font-semibold break-words">{title}</span>
                    <Tag theme="warning" variant="light">
                        待审核
                    </Tag>
                    <Tag variant="light">{mediaTypeLabel(template.mediaType)}</Tag>
                </div>
                <p className="m-0 text-sm whitespace-pre-wrap text-[var(--td-text-color-secondary)]">
                    {template.description?.trim() || "未填写模板描述。"}
                </p>
                <DescriptionGrid
                    columns={3}
                    items={[
                        { label: "模板 ID", value: <CopyableIdentifier mask value={template.id} /> },
                        { label: "提交人", value: <CopyableIdentifier value={template.ownerId} /> },
                        { label: "提交时间", value: formatDateTime(template.updatedAt ?? template.createdAt) },
                        { label: "分类", value: template.categoryKey ?? <EmptyValue /> },
                        { label: "媒体类型", value: mediaTypeLabel(template.mediaType) },
                        { label: "发布时间", value: formatDateTime(template.publishedAt) },
                    ]}
                />
                <div className="flex min-w-0 flex-col gap-2">
                    <span className="text-sm font-medium">模板提示词</span>
                    <span className="rounded-lg border border-[var(--td-component-stroke)] p-3 text-sm break-words whitespace-pre-wrap">
                        {template.prompt?.trim() || "未填写"}
                    </span>
                </div>
                <div className="flex min-w-0 flex-col gap-2">
                    <span className="text-sm font-medium">标签</span>
                    <div className="flex flex-wrap gap-1">
                        {(template.tags ?? []).length > 0 ? (
                            template.tags?.map((tag) => (
                                <Tag key={tag} variant="light">
                                    {tag}
                                </Tag>
                            ))
                        ) : (
                            <EmptyValue />
                        )}
                    </div>
                </div>
                <Alert message="通过后模板会立即上架到公开探索；驳回后作者可修改并重新提交。" theme="info" />
            </div>
        </GlobalDialog>
    );
}

function TemplateRejectDialog({
    onCancel,
    onConfirm,
    pending,
    template,
}: {
    onCancel: () => void;
    onConfirm: (reviewNote: string) => void;
    pending: boolean;
    template: Template;
}) {
    const [reviewNote, setReviewNote] = useState("");
    const [error, setError] = useState<string>();
    const confirm = () => {
        const note = reviewNote.trim();
        if (!note) {
            setError("请填写驳回理由。");
            return;
        }
        onConfirm(note);
    };

    return (
        <GlobalDialog
            footer={
                <div className="flex flex-wrap items-center justify-end gap-2">
                    <Button disabled={pending} onClick={onCancel} variant="outline">
                        取消
                    </Button>
                    <Button disabled={pending} loading={pending} onClick={confirm} theme="danger">
                        确认驳回
                    </Button>
                </div>
            }
            onClose={onCancel}
            open
            title="驳回模板"
            width={560}
        >
            <div className="flex min-w-0 flex-col gap-3">
                <p className="m-0 text-sm text-[var(--td-text-color-secondary)]">
                    即将驳回「{templateTitle(template)}」，理由会展示给模板作者。
                </p>
                <Textarea
                    disabled={pending}
                    maxlength={2000}
                    onChange={(value) => {
                        setReviewNote(String(value));
                        setError(undefined);
                    }}
                    placeholder="请填写驳回理由"
                    value={reviewNote}
                />
                {error ? <span className="text-xs text-[var(--td-error-color)]">{error}</span> : null}
            </div>
        </GlobalDialog>
    );
}

function templateTitle(template: Template): string {
    return template.title?.trim() || template.name?.trim() || "未命名模板";
}

function templatePreviewUrl(template: Template, key: "previewUrl" | "previewVideoUrl"): string | undefined {
    const value = template.metadata?.[key];

    return typeof value === "string" && value.trim() ? value.trim() : undefined;
}

function mediaTypeLabel(mediaType?: string): string {
    return mediaType ? (MEDIA_TYPE_LABELS[mediaType] ?? mediaType) : "未知";
}
