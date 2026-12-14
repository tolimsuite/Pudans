"use client";

import { useMemo, useState } from "react";

import { useQuery } from "@tanstack/react-query";
import { RefreshIcon, SearchIcon } from "tdesign-icons-react";
import { Button, Empty, Input, Tag, Tooltip } from "tdesign-react";
import type { TableProps } from "tdesign-react";

import { usePermission } from "@/hooks/utils/use-permission";

import { ConsoleTable } from "../../../components/console-table";
import { EmptyValue } from "../../../components/empty-value";
import { formatDateTime } from "../../../composables/_format";
import { useConsoleSession } from "../../../composables/_session";
import { type FailedGenerationTask, listFailedGenerationTasks } from "../composables/_dans";
import { DANS_FAILED_CREATION_TASKS_KEY } from "../composables/_query-keys";
import { TaskDetailDrawer } from "../creation-tasks/components/task-detail-drawer";
import {
    generationTaskErrorLabel,
    generationTaskErrorMessage,
    generationTaskMediaTypeLabel,
    generationTaskOperationLabel,
    generationTaskStatusLabel,
} from "../creation-tasks/composables/_task-status";
import { FailedTaskNoteDialog } from "./components/failed-task-note-dialog";
import { failedTaskMatchesKeyword, failedTaskNoteSourceLabel } from "./composables/_failed-tasks";

// 失败任务作为生成任务页的子页签，集中收敛平台失败记录并提供排查备注。
export function CreationFailedTasksPanel() {
    const [keyword, setKeyword] = useState("");
    const [selectedTask, setSelectedTask] = useState<FailedGenerationTask>();
    const [editingNoteTask, setEditingNoteTask] = useState<FailedGenerationTask>();
    const sessionQuery = useConsoleSession();
    const { can } = usePermission({ permissions: sessionQuery.data?.uiPermissions }, "creation-failed-tasks:view");
    const canEditNote = can("creation-failed-tasks:edit-note");
    const tasksQuery = useQuery({
        queryFn: () => listFailedGenerationTasks(100),
        queryKey: DANS_FAILED_CREATION_TASKS_KEY,
        refetchInterval: 15000,
    });
    const tasks = useMemo(() => tasksQuery.data?.items ?? [], [tasksQuery.data?.items]);
    const filteredTasks = useMemo(
        () =>
            tasks.filter((task) =>
                failedTaskMatchesKeyword(task, keyword, [
                    generationTaskStatusLabel(task.status),
                    generationTaskMediaTypeLabel(task.mediaType),
                    generationTaskOperationLabel(task.operation, task.mediaType),
                    generationTaskErrorLabel(task.errorCode),
                    task.errorCode || task.errorMessage
                        ? generationTaskErrorMessage(task.errorCode, task.errorMessage)
                        : undefined,
                ]),
            ),
        [keyword, tasks],
    );
    const columns: TableProps<FailedGenerationTask>["columns"] = [
        {
            cell: ({ row }) => (
                <div className="flex min-w-0 flex-col gap-1">
                    <span className="line-clamp-2 max-w-[320px]">{row.prompt ?? <EmptyValue />}</span>
                    <Tooltip content={row.id} placement="top-left">
                        <span className="truncate font-mono text-xs text-[var(--td-text-color-secondary)]">
                            {row.id}
                        </span>
                    </Tooltip>
                </div>
            ),
            colKey: "prompt",
            title: "任务",
        },
        {
            cell: ({ row }) => {
                const ownerName = row.ownerName?.trim();
                return (
                    <div className="flex min-w-0 flex-col gap-1">
                        <span className="line-clamp-2 max-w-[160px]">{ownerName || row.ownerId || <EmptyValue />}</span>
                        {ownerName && row.ownerId ? (
                            <Tooltip content={row.ownerId} placement="top-left">
                                <span className="truncate font-mono text-xs text-[var(--td-text-color-secondary)]">
                                    {row.ownerId}
                                </span>
                            </Tooltip>
                        ) : null}
                    </div>
                );
            },
            colKey: "ownerName",
            title: "用户",
        },
        {
            cell: ({ row }) => {
                const modelName = row.modelName?.trim();
                return (
                    <div className="flex min-w-0 flex-col gap-1">
                        <span className="line-clamp-2 max-w-[180px]">{modelName || row.modelId || <EmptyValue />}</span>
                        <span className="truncate text-xs text-[var(--td-text-color-secondary)]">
                            {generationTaskMediaTypeLabel(row.mediaType)} ·{" "}
                            {generationTaskOperationLabel(row.operation, row.mediaType)}
                        </span>
                    </div>
                );
            },
            colKey: "modelName",
            title: "模型 / 方式",
        },
        {
            cell: ({ row }) => {
                if (!row.errorCode && !row.errorMessage) {
                    return row.status === "cancelled" ? (
                        <Tag theme="danger" variant="light">
                            已取消
                        </Tag>
                    ) : (
                        <EmptyValue />
                    );
                }
                const errorCode = row.errorCode?.trim();
                const errorText = generationTaskErrorMessage(errorCode, row.errorMessage);

                return (
                    <Tooltip content={errorText} placement="top-left">
                        <div className="flex min-w-0 flex-col gap-1">
                            <span className="text-xs font-medium">
                                {errorCode
                                    ? generationTaskErrorLabel(errorCode)
                                    : row.status === "cancelled"
                                      ? "任务已取消"
                                      : "生成失败"}
                            </span>
                            <span className="line-clamp-2 max-w-[260px] text-xs text-[var(--td-text-color-secondary)]">
                                {errorText}
                            </span>
                        </div>
                    </Tooltip>
                );
            },
            colKey: "errorCode",
            title: "失败原因",
        },
        {
            cell: ({ row }) => {
                const note = row.adminNote?.trim();
                if (!note) {
                    return (
                        <Tag theme="warning" variant="light">
                            待备注
                        </Tag>
                    );
                }
                const sourceLabel = failedTaskNoteSourceLabel(row.adminNoteSource);

                return (
                    <div className="flex min-w-0 flex-col gap-1">
                        <div className="flex min-w-0 items-start justify-between gap-2">
                            <Tooltip content={note} placement="top-left">
                                <span className="line-clamp-2 max-w-[280px] whitespace-pre-wrap">{note}</span>
                            </Tooltip>
                            {sourceLabel ? (
                                <Tag
                                    size="small"
                                    theme={row.adminNoteSource === "task" ? "primary" : "success"}
                                    variant="light"
                                >
                                    {sourceLabel}
                                </Tag>
                            ) : null}
                        </div>
                        <span className="truncate text-xs text-[var(--td-text-color-placeholder)]">
                            {formatDateTime(row.adminNoteUpdatedAt)}
                            {row.adminNoteUpdatedBy ? ` · ${row.adminNoteUpdatedBy}` : ""}
                        </span>
                    </div>
                );
            },
            colKey: "adminNote",
            title: "排查备注",
        },
        { cell: ({ row }) => formatDateTime(row.finishedAt), colKey: "finishedAt", title: "结束时间" },
        {
            align: "right",
            cell: ({ row }) => (
                <div className="flex items-center justify-end gap-1">
                    <Button
                        onClick={(event) => {
                            event.stopPropagation();
                            setSelectedTask(row);
                        }}
                        size="small"
                        variant="text"
                    >
                        详情
                    </Button>
                    {canEditNote ? (
                        <Button
                            onClick={(event) => {
                                event.stopPropagation();
                                setEditingNoteTask(row);
                            }}
                            size="small"
                            variant="text"
                        >
                            备注
                        </Button>
                    ) : null}
                </div>
            ),
            colKey: "actions",
            title: "操作",
            width: 128,
        },
    ];

    return (
        <>
            <ConsoleTable
                columns={columns}
                data={filteredTasks}
                empty={<Empty description={keyword ? "没有匹配的失败或取消任务。" : "暂无失败或取消任务。"} />}
                error={tasksQuery.error}
                extra={
                    <Button
                        icon={<RefreshIcon />}
                        loading={tasksQuery.isFetching}
                        onClick={() => void tasksQuery.refetch()}
                        size="small"
                        variant="outline"
                    >
                        刷新
                    </Button>
                }
                loading={tasksQuery.isPending}
                onRetry={() => void tasksQuery.refetch()}
                rowKey="id"
                tableProps={{ onRowClick: ({ row }) => setSelectedTask(row) }}
                title="失败任务列表"
                toolbar={
                    <div className="flex min-w-0 flex-wrap items-center gap-3">
                        <div className="w-full min-w-0 sm:w-[360px]">
                            <Input
                                clearable
                                onChange={(value) => setKeyword(value)}
                                placeholder="搜索任务、用户、模型、失败原因或备注"
                                prefixIcon={<SearchIcon />}
                                value={keyword}
                            />
                        </div>
                        <span className="text-xs text-[var(--td-text-color-secondary)]">
                            {keyword
                                ? `筛选出 ${filteredTasks.length} / ${tasks.length} 条`
                                : `共 ${tasks.length} 条失败或取消任务`}
                        </span>
                    </div>
                }
            />
            {selectedTask ? (
                <TaskDetailDrawer
                    key={selectedTask.id}
                    onClose={() => setSelectedTask(undefined)}
                    task={selectedTask}
                />
            ) : null}
            {editingNoteTask ? (
                <FailedTaskNoteDialog
                    key={editingNoteTask.id}
                    onClose={() => setEditingNoteTask(undefined)}
                    onSaved={() => void tasksQuery.refetch()}
                    task={editingNoteTask}
                />
            ) : null}
        </>
    );
}
