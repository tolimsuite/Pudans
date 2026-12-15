"use client";

import { useDeferredValue, useMemo, useState } from "react";

import { useSearchParams } from "next/navigation";

import { useInfiniteQuery, useMutation, useQueryClient } from "@tanstack/react-query";
import { AddIcon, DeleteIcon, EditIcon, FileIcon, MoreIcon, RefreshIcon } from "tdesign-icons-react";
import { Alert, Button, Dropdown, Input, Select, Tabs, Tag } from "tdesign-react";
import type { TableProps } from "tdesign-react";

import { confirmGlobalDialog } from "@/components/ui";
import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { usePermission } from "@/hooks/utils/use-permission";

import { ConsoleTable } from "../../../components/console-table";
import { EmptyValue } from "../../../components/empty-value";
import { flattenCursorPages } from "../../../composables/_cursor-pages";
import { consoleErrorMessage } from "../../../composables/_errors";
import { formatCountOrDash, formatDateTime } from "../../../composables/_format";
import { useConsoleSession } from "../../../composables/_session";
import { DansPage } from "../components/page";
import {
    type Activity,
    type ContentKind,
    type ContentReviewAction,
    type Template,
    type Work,
    changeContentStatus,
    deleteWork,
    listActivities,
    listExploreWorks,
    listTemplates,
} from "../composables/_dans";
import { ActivityCreateDialog } from "./components/activity-create-dialog";
import { ActivitySubmissionDrawer } from "./components/activity-submission-drawer";
import { TemplateEditDialog } from "./components/template-edit-dialog";
import { isEditableContentStatus } from "./composables/_content-status";
import { useExploreCategoryOptions } from "./composables/_explore-categories";

const TABS = [
    { label: "作品", value: "works" },
    { label: "模板", value: "templates" },
    { label: "活动", value: "activities" },
] as const;

const CONTENT_PAGE_SIZE = 50;

const CONTENT_PAGE_SIZES = [20, 50, 100] as const;

const TEMPLATE_STATUS_FILTERS = [
    { label: "全部状态", value: "ALL" },
    { label: "草稿", value: "draft" },
    { label: "待审核", value: "submitted" },
    { label: "审核通过", value: "approved" },
    { label: "审核拒绝", value: "rejected" },
    { label: "已上架", value: "published" },
    { label: "已归档", value: "archived" },
] as const;

const TEMPLATE_MEDIA_FILTERS = [
    { label: "全部媒体", value: "ALL" },
    { label: "图片", value: "IMAGE" },
    { label: "视频", value: "VIDEO" },
] as const;

const ACTIVITY_STATUS_FILTERS = [
    { label: "全部状态", value: "ALL" },
    { label: "草稿", value: "draft" },
    { label: "审核通过", value: "approved" },
    { label: "审核拒绝", value: "rejected" },
    { label: "已上架", value: "published" },
    { label: "已归档", value: "archived" },
] as const;

const CONTENT_STATUS_LABELS: Record<string, string> = {
    approved: "审核通过",
    archived: "已归档",
    draft: "草稿",
    published: "已上架",
    rejected: "审核拒绝",
    submitted: "待审核",
};

const CONTENT_VISIBILITY_LABELS: Record<string, string> = {
    private: "私有",
    public: "公开",
    workspace: "工作区",
};

type ContentTab = (typeof TABS)[number]["value"];

const CONTENT_ACTION_PERMISSIONS: Record<ContentReviewAction, string> = {
    approve: "creation-content:approve",
    archive: "creation-content:archive",
    publish: "creation-content:publish",
    reject: "creation-content:reject",
    unpublish: "creation-content:unpublish",
};

function contentTabFromParam(value: string | null): ContentTab | undefined {
    return TABS.some((item) => item.value === value) ? (value as ContentTab) : undefined;
}

function contentActions(kind: ContentKind, status?: string): { content: string; value: ContentReviewAction }[] {
    if (status === "published") {
        return [{ content: "下架", value: "unpublish" }];
    }
    if (status === "archived") {
        return [];
    }
    if (kind === "templates") {
        if (status === "submitted") {
            return [
                { content: "审核通过", value: "approve" },
                { content: "审核拒绝", value: "reject" },
                { content: "归档", value: "archive" },
            ];
        }
        if (status === "approved") {
            return [
                { content: "上架", value: "publish" },
                { content: "归档", value: "archive" },
            ];
        }
        return status === "draft" || status === "rejected" ? [{ content: "归档", value: "archive" }] : [];
    }
    const actions: { content: string; value: ContentReviewAction }[] = [];
    if (status !== "approved") {
        actions.push({ content: "审核通过", value: "approve" });
    }
    if (status !== "rejected") {
        actions.push({ content: "审核拒绝", value: "reject" });
    }
    if (status === "approved") {
        actions.push({ content: "上架", value: "publish" });
    }
    actions.push({ content: "归档", value: "archive" });
    return actions;
}

// 集中管理平台作品、模板和活动的内容运营。
export function CreationContentView() {
    const searchParams = useSearchParams();
    const queryClient = useQueryClient();
    const deepLinkTab = contentTabFromParam(searchParams.get("tab"));
    const deepLinkId = searchParams.get("id") ?? undefined;
    const [tab, setTab] = useState<ContentTab>(deepLinkTab ?? "works");
    const [createOpen, setCreateOpen] = useState(false);
    const [templateCreateOpen, setTemplateCreateOpen] = useState(false);
    const [templateQuery, setTemplateQuery] = useState("");
    const [templateStatus, setTemplateStatus] = useState("ALL");
    const [templateMediaType, setTemplateMediaType] = useState("ALL");
    const [templatePageSize, setTemplatePageSize] = useState<number>(CONTENT_PAGE_SIZE);
    const [activityQuery, setActivityQuery] = useState("");
    const [activityStatus, setActivityStatus] = useState("ALL");
    const [activityCategory, setActivityCategory] = useState("ALL");
    const [activityPageSize, setActivityPageSize] = useState<number>(CONTENT_PAGE_SIZE);
    const [editingTemplate, setEditingTemplate] = useState<Template>();
    const [editingActivity, setEditingActivity] = useState<Activity>();
    const [dismissedTemplateId, setDismissedTemplateId] = useState<string>();
    const [dismissedActivityId, setDismissedActivityId] = useState<string>();
    const [selectedActivity, setSelectedActivity] = useState<Activity>();
    const prompt = useMessagePrompt();
    const deferredTemplateQuery = useDeferredValue(templateQuery.trim());
    const deferredActivityQuery = useDeferredValue(activityQuery.trim());
    const activityCategories = useExploreCategoryOptions();
    const sessionQuery = useConsoleSession();
    const { can } = usePermission({ permissions: sessionQuery.data?.uiPermissions }, "creation-content:view");
    const canEditContent = can("creation-content:edit");
    const canManageActivities = can("creation-content:manage-activities");
    const canReviewSubmissions = can("creation-content:review-submissions");
    const worksQuery = useInfiniteQuery({
        initialPageParam: null as string | null,
        queryFn: ({ pageParam }) => listExploreWorks(CONTENT_PAGE_SIZE, undefined, pageParam),
        getNextPageParam: (lastPage) => lastPage.nextCursor ?? null,
        queryKey: ["dans", "creation", "explore-feed"],
    });
    const templatesQuery = useInfiniteQuery({
        initialPageParam: null as string | null,
        queryFn: ({ pageParam }) =>
            listTemplates(
                templatePageSize,
                null,
                templateStatus === "ALL" ? undefined : templateStatus,
                pageParam,
                deferredTemplateQuery,
                templateMediaType,
            ),
        getNextPageParam: (lastPage) => lastPage.nextCursor ?? null,
        queryKey: [
            "dans",
            "creation",
            "template-feed",
            deferredTemplateQuery,
            templateStatus,
            templateMediaType,
            templatePageSize,
        ],
    });
    const activitiesQuery = useInfiniteQuery({
        initialPageParam: null as string | null,
        queryFn: ({ pageParam }) =>
            listActivities(
                activityPageSize,
                pageParam,
                deferredActivityQuery,
                activityStatus === "ALL" ? undefined : activityStatus,
                activityCategory === "ALL" ? undefined : activityCategory,
            ),
        getNextPageParam: (lastPage) => lastPage.nextCursor ?? null,
        queryKey: [
            "dans",
            "creation",
            "activity-feed",
            deferredActivityQuery,
            activityStatus,
            activityCategory,
            activityPageSize,
        ],
    });
    const works = useMemo(() => flattenCursorPages(worksQuery.data?.pages ?? []), [worksQuery.data]);
    const templates = useMemo(() => flattenCursorPages(templatesQuery.data?.pages ?? []), [templatesQuery.data]);
    const activities = useMemo(() => flattenCursorPages(activitiesQuery.data?.pages ?? []), [activitiesQuery.data]);
    const deepLinkTemplate =
        deepLinkId && deepLinkTab === "templates" && canEditContent && dismissedTemplateId !== deepLinkId
            ? templates.find((item) => item.id === deepLinkId && isEditableContentStatus(item.status))
            : undefined;
    const deepLinkActivity =
        deepLinkId && deepLinkTab === "activities" && canManageActivities && dismissedActivityId !== deepLinkId
            ? activities.find((item) => item.id === deepLinkId && isEditableContentStatus(item.status))
            : undefined;
    const activeTemplate = editingTemplate ?? deepLinkTemplate;
    const activeActivity = editingActivity ?? deepLinkActivity;

    const closeTemplateDialog = () => {
        setEditingTemplate(undefined);
        if (deepLinkId && deepLinkTab === "templates") {
            setDismissedTemplateId(deepLinkId);
        }
    };
    const closeActivityDialog = () => {
        setEditingActivity(undefined);
        if (deepLinkId && deepLinkTab === "activities") {
            setDismissedActivityId(deepLinkId);
        }
    };
    const handleActivitySaved = () => {
        void activitiesQuery.refetch();
        void queryClient.invalidateQueries({ queryKey: ["index", "creation", "activities"] });
    };

    const activeQuery = tab === "works" ? worksQuery : tab === "templates" ? templatesQuery : activitiesQuery;
    const activeHasNext =
        tab === "works"
            ? worksQuery.hasNextPage
            : tab === "templates"
              ? templatesQuery.hasNextPage
              : activitiesQuery.hasNextPage;
    const activeLoadingMore =
        tab === "works"
            ? worksQuery.isFetchingNextPage
            : tab === "templates"
              ? templatesQuery.isFetchingNextPage
              : activitiesQuery.isFetchingNextPage;
    const loadMore = () => {
        if (tab === "works" && worksQuery.hasNextPage) {
            void worksQuery.fetchNextPage();
        } else if (tab === "templates" && templatesQuery.hasNextPage) {
            void templatesQuery.fetchNextPage();
        } else if (tab === "activities" && activitiesQuery.hasNextPage) {
            void activitiesQuery.fetchNextPage();
        }
    };
    const refresh = () => {
        void worksQuery.refetch();
        void templatesQuery.refetch();
        void activitiesQuery.refetch();
    };
    const contentAction = useMutation({
        mutationFn: (input: { action: ContentReviewAction; id: string; kind: ContentKind }) =>
            changeContentStatus(input.kind, input.id, input.action),
        onError: (error) => prompt.error({ content: consoleErrorMessage(error) }),
        onSuccess: () => {
            prompt.success({ content: "内容状态已更新。" });
            refresh();
        },
    });
    const actionPending = (id: string) => contentAction.isPending && contentAction.variables?.id === id;
    const deleteWorkMutation = useMutation({
        mutationFn: deleteWork,
        onError: (error) => prompt.error({ content: consoleErrorMessage(error) }),
        onSuccess: () => {
            prompt.success({ content: "作品已删除。" });
            void worksQuery.refetch();
        },
    });
    const requestDeleteWork = (work: Work) =>
        confirmGlobalDialog({
            content: `删除后将从全部读取路径隐藏且不可恢复，确定删除作品“${work.title ?? work.id}”吗？`,
            danger: true,
            onConfirm: () => deleteWorkMutation.mutate(work.id),
            title: "删除作品",
        });
    const deletePending = (id: string) => deleteWorkMutation.isPending && deleteWorkMutation.variables === id;
    const workColumns: TableProps<Work>["columns"] = [
        {
            cell: ({ row }) => (
                <div className="flex min-w-0 flex-col gap-1">
                    <span className="font-medium">{row.title ?? "未命名作品"}</span>
                    <span className="truncate font-mono text-xs text-[var(--td-text-color-secondary)]">{row.id}</span>
                </div>
            ),
            colKey: "title",
            title: "作品",
        },
        {
            cell: ({ row }) => (
                <div className="flex flex-wrap gap-1">
                    <Tag theme={row.status === "published" ? "success" : "default"} variant="light">
                        {CONTENT_STATUS_LABELS[row.status ?? ""] ?? row.status ?? "未知"}
                    </Tag>
                    <Tag variant="light">
                        {CONTENT_VISIBILITY_LABELS[row.visibility ?? ""] ?? row.visibility ?? "—"}
                    </Tag>
                </div>
            ),
            colKey: "status",
            title: "状态 / 可见性",
        },
        {
            cell: ({ row }) => `${row.viewCount ?? 0} / ${row.likeCount ?? 0} / ${row.favoriteCount ?? 0}`,
            colKey: "viewCount",
            title: "浏览 / 点赞 / 收藏",
        },
        { cell: ({ row }) => row.ownerId ?? <EmptyValue />, colKey: "ownerId", title: "创作者" },
        { cell: ({ row }) => formatDateTime(row.publishedAt), colKey: "publishedAt", title: "发布时间" },
        {
            cell: ({ row }) => (
                <div className="flex items-center justify-end gap-1">
                    <ContentActions
                        action={(action) => contentAction.mutate({ action, id: row.id, kind: "works" })}
                        can={can}
                        disabled={actionPending(row.id)}
                        kind="works"
                        status={row.status}
                    />
                    {can("creation-content:delete-work") ? (
                        <Button
                            aria-label="删除作品"
                            disabled={deletePending(row.id)}
                            icon={<DeleteIcon />}
                            loading={deletePending(row.id)}
                            onClick={(event) => {
                                event.stopPropagation();
                                requestDeleteWork(row);
                            }}
                            shape="square"
                            size="small"
                            theme="danger"
                            variant="text"
                        />
                    ) : null}
                </div>
            ),
            colKey: "actions",
            title: "操作",
            width: 110,
        },
    ];
    const templateColumns: TableProps<Template>["columns"] = [
        {
            cell: ({ row }) => (
                <div className="flex min-w-0 flex-col gap-1">
                    <span className="font-medium">{row.title ?? row.name ?? "未命名模板"}</span>
                    <span className="line-clamp-2 text-xs text-[var(--td-text-color-secondary)]">
                        {row.description ?? row.id}
                    </span>
                </div>
            ),
            colKey: "title",
            title: "模板",
        },
        { cell: ({ row }) => row.mediaType ?? <EmptyValue />, colKey: "mediaType", title: "媒体类型" },
        {
            cell: ({ row }) => (
                <div className="flex flex-wrap gap-1">
                    <Tag theme={row.status === "published" ? "success" : "default"} variant="light">
                        {CONTENT_STATUS_LABELS[row.status ?? ""] ?? row.status ?? "未知"}
                    </Tag>
                    <Tag variant="light">
                        {CONTENT_VISIBILITY_LABELS[row.visibility ?? ""] ?? row.visibility ?? "—"}
                    </Tag>
                </div>
            ),
            colKey: "status",
            title: "状态 / 可见性",
        },
        { cell: ({ row }) => row.ownerId ?? <EmptyValue />, colKey: "ownerId", title: "创作者" },
        { cell: ({ row }) => formatDateTime(row.publishedAt), colKey: "publishedAt", title: "发布时间" },
        {
            cell: ({ row }) => (
                <div className="flex items-center justify-end gap-1">
                    {canEditContent && isEditableContentStatus(row.status) ? (
                        <Button
                            aria-label="编辑模板"
                            icon={<EditIcon />}
                            onClick={(event) => {
                                event.stopPropagation();
                                setTemplateCreateOpen(false);
                                setEditingTemplate(row);
                            }}
                            shape="square"
                            size="small"
                            variant="text"
                        />
                    ) : null}
                    <ContentActions
                        action={(action) => contentAction.mutate({ action, id: row.id, kind: "templates" })}
                        can={can}
                        disabled={actionPending(row.id)}
                        kind="templates"
                        status={row.status}
                    />
                </div>
            ),
            colKey: "actions",
            title: "操作",
            width: 110,
        },
    ];
    const activityColumns: TableProps<Activity>["columns"] = [
        {
            cell: ({ row }) => (
                <div className="flex min-w-0 flex-col gap-1">
                    <span className="font-medium">{row.title ?? "未命名活动"}</span>
                    <span className="line-clamp-2 text-xs text-[var(--td-text-color-secondary)]">
                        {row.description ?? row.id}
                    </span>
                    <span className="line-clamp-2 text-xs text-[var(--td-text-color-placeholder)]">
                        奖品：{row.prizes?.trim() || "暂未设置"}
                    </span>
                </div>
            ),
            colKey: "title",
            title: "活动",
        },
        {
            cell: ({ row }) => (
                <div className="flex flex-wrap gap-1">
                    <Tag theme={row.status === "published" ? "success" : "default"} variant="light">
                        {CONTENT_STATUS_LABELS[row.status ?? ""] ?? row.status ?? "未知"}
                    </Tag>
                    <Tag theme={row.official ? "primary" : "default"} variant="light">
                        {row.official ? "官方活动" : "普通活动"}
                    </Tag>
                    <Tag variant="light">
                        {CONTENT_VISIBILITY_LABELS[row.visibility ?? ""] ?? row.visibility ?? "—"}
                    </Tag>
                </div>
            ),
            colKey: "status",
            title: "状态 / 可见性",
        },
        {
            cell: ({ row }) => (
                <div className="flex flex-col gap-1 text-xs">
                    <span>起 {formatDateTime(row.startsAt)}</span>
                    <span>止 {formatDateTime(row.endsAt)}</span>
                </div>
            ),
            colKey: "startsAt",
            title: "活动周期",
        },
        { cell: ({ row }) => row.ownerId ?? <EmptyValue />, colKey: "ownerId", title: "创作者" },
        { cell: ({ row }) => formatDateTime(row.createdAt), colKey: "createdAt", title: "创建时间" },
        {
            cell: ({ row }) => (
                <div className="flex items-center justify-end gap-1">
                    {canManageActivities && isEditableContentStatus(row.status) ? (
                        <Button
                            aria-label="编辑活动"
                            icon={<EditIcon />}
                            onClick={(event) => {
                                event.stopPropagation();
                                setEditingActivity(row);
                            }}
                            shape="square"
                            size="small"
                            variant="text"
                        />
                    ) : null}
                    {canReviewSubmissions ? (
                        <Button
                            onClick={(event) => {
                                event.stopPropagation();
                                setSelectedActivity(row);
                            }}
                            size="small"
                            variant="text"
                        >
                            投稿队列
                        </Button>
                    ) : null}
                    <ContentActions
                        action={(action) => contentAction.mutate({ action, id: row.id, kind: "activities" })}
                        can={can}
                        disabled={actionPending(row.id)}
                        kind="activities"
                        status={row.status}
                    />
                </div>
            ),
            colKey: "actions",
            title: "操作",
            width: 230,
        },
    ];

    return (
        <>
            <DansPage
                actions={
                    <div className="flex flex-wrap items-center gap-2">
                        {tab === "activities" && canManageActivities ? (
                            <Button icon={<AddIcon />} onClick={() => setCreateOpen(true)} theme="primary">
                                新建活动
                            </Button>
                        ) : null}
                        {tab === "templates" && canEditContent ? (
                            <Button
                                icon={<AddIcon />}
                                onClick={() => {
                                    closeTemplateDialog();
                                    setTemplateCreateOpen(true);
                                }}
                                theme="primary"
                            >
                                新建模板
                            </Button>
                        ) : null}
                        <Button
                            icon={<RefreshIcon />}
                            loading={activeQuery.isFetching}
                            onClick={refresh}
                            variant="outline"
                        >
                            刷新
                        </Button>
                    </div>
                }
                description="内容运营展示平台作品、模板和创作活动，并支持审核与上下架。"
                icon={<FileIcon size={22} />}
                metrics={[
                    { label: "作品已加载", value: formatCountOrDash(works.length) },
                    { label: "模板已加载", value: formatCountOrDash(templates.length) },
                    { label: "活动已加载", value: formatCountOrDash(activities.length) },
                ]}
                section="创作"
                title="内容运营"
            >
                <Tabs
                    list={TABS.map((item) => ({ label: item.label, value: item.value }))}
                    onChange={(value) => setTab(String(value) as ContentTab)}
                    value={tab}
                />
                {tab === "templates" ? (
                    <div className="my-4 grid gap-3 sm:grid-cols-2 xl:grid-cols-[minmax(0,1fr)_150px_150px_140px]">
                        <Input
                            clearable
                            onChange={(value) => setTemplateQuery(String(value))}
                            placeholder="搜索模板标题、描述或提示词"
                            value={templateQuery}
                        />
                        <Select
                            onChange={(value) => setTemplateStatus(String(value))}
                            options={[...TEMPLATE_STATUS_FILTERS]}
                            value={templateStatus}
                        />
                        <Select
                            onChange={(value) => setTemplateMediaType(String(value))}
                            options={[...TEMPLATE_MEDIA_FILTERS]}
                            value={templateMediaType}
                        />
                        <Select
                            onChange={(value) => setTemplatePageSize(Number(value))}
                            options={CONTENT_PAGE_SIZES.map((size) => ({
                                label: `每页 ${size} 条`,
                                value: size,
                            }))}
                            value={templatePageSize}
                        />
                    </div>
                ) : null}
                {tab === "templates" ? (
                    <Alert
                        message="这里用于运营调整，采用“审核通过 → 上架”的分步操作；快速审核通过并上架请使用「AI 模板审核」页面。"
                        theme="info"
                    />
                ) : null}
                {tab === "activities" ? (
                    <div className="my-4 grid gap-3 sm:grid-cols-2 xl:grid-cols-[minmax(0,1fr)_150px_180px_140px]">
                        <Input
                            clearable
                            onChange={(value) => setActivityQuery(String(value))}
                            placeholder="搜索活动标题、描述或奖品"
                            value={activityQuery}
                        />
                        <Select
                            onChange={(value) => setActivityStatus(String(value))}
                            options={[...ACTIVITY_STATUS_FILTERS]}
                            value={activityStatus}
                        />
                        <Select
                            filterable
                            loading={activityCategories.isPending}
                            onChange={(value) => setActivityCategory(String(value))}
                            options={[
                                { label: "全部分类", value: "ALL" },
                                ...activityCategories.options.map((option) => ({
                                    label: option.label,
                                    value: option.value,
                                })),
                            ]}
                            placeholder="活动分类"
                            value={activityCategory}
                        />
                        <Select
                            onChange={(value) => setActivityPageSize(Number(value))}
                            options={CONTENT_PAGE_SIZES.map((size) => ({
                                label: `每页 ${size} 条`,
                                value: size,
                            }))}
                            value={activityPageSize}
                        />
                    </div>
                ) : null}
                {tab === "works" ? (
                    <ConsoleTable
                        columns={workColumns}
                        data={works}
                        error={worksQuery.error}
                        loading={worksQuery.isPending}
                        onRetry={() => void worksQuery.refetch()}
                        rowKey="id"
                        tableProps={{
                            rowClassName: ({ row }) =>
                                row.id === deepLinkId ? "bg-[var(--td-brand-color-light)]" : "",
                        }}
                        title="作品列表"
                    />
                ) : tab === "templates" ? (
                    <ConsoleTable
                        columns={templateColumns}
                        data={templates}
                        error={templatesQuery.error}
                        loading={templatesQuery.isPending}
                        onRetry={() => void templatesQuery.refetch()}
                        rowKey="id"
                        tableProps={{
                            rowClassName: ({ row }) =>
                                row.id === deepLinkId ? "bg-[var(--td-brand-color-light)]" : "",
                        }}
                        title="模板列表"
                    />
                ) : (
                    <ConsoleTable
                        columns={activityColumns}
                        data={activities}
                        error={activitiesQuery.error}
                        loading={activitiesQuery.isPending}
                        onRetry={() => void activitiesQuery.refetch()}
                        rowKey="id"
                        tableProps={{
                            rowClassName: ({ row }) =>
                                row.id === deepLinkId ? "bg-[var(--td-brand-color-light)]" : "",
                        }}
                        title="活动列表"
                    />
                )}
                {activeHasNext ? (
                    <div className="mt-4 flex justify-center">
                        <Button loading={activeLoadingMore} onClick={loadMore} size="small" variant="outline">
                            加载更多
                        </Button>
                    </div>
                ) : null}
            </DansPage>
            {createOpen ? (
                <ActivityCreateDialog onClose={() => setCreateOpen(false)} onSaved={handleActivitySaved} />
            ) : null}
            {activeTemplate ? (
                <TemplateEditDialog
                    key={activeTemplate.id}
                    onClose={closeTemplateDialog}
                    onSaved={() => void templatesQuery.refetch()}
                    template={activeTemplate}
                />
            ) : null}
            {templateCreateOpen && !activeTemplate ? (
                <TemplateEditDialog
                    onClose={() => setTemplateCreateOpen(false)}
                    onSaved={() => void templatesQuery.refetch()}
                />
            ) : null}
            {activeActivity ? (
                <ActivityCreateDialog
                    activity={activeActivity}
                    key={activeActivity.id}
                    onClose={closeActivityDialog}
                    onSaved={handleActivitySaved}
                />
            ) : null}
            {selectedActivity ? (
                <ActivitySubmissionDrawer
                    activity={selectedActivity}
                    key={selectedActivity.id}
                    onClose={() => setSelectedActivity(undefined)}
                />
            ) : null}
        </>
    );
}

function ContentActions({
    action,
    can,
    disabled,
    kind,
    status,
}: {
    action: (action: ContentReviewAction) => void;
    can: (permission: string) => boolean;
    disabled: boolean;
    kind: ContentKind;
    status?: string;
}) {
    const actions = contentActions(kind, status).filter((item) => can(CONTENT_ACTION_PERMISSIONS[item.value]));
    if (actions.length === 0) {
        return <EmptyValue />;
    }
    return (
        <Dropdown
            disabled={disabled}
            onClick={(item) => action(item.value as ContentReviewAction)}
            options={actions}
            trigger="click"
        >
            <Button aria-label="内容操作" icon={<MoreIcon />} shape="square" variant="text" />
        </Dropdown>
    );
}
