"use client";

import { type ReactNode, useState } from "react";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { DownloadIcon } from "tdesign-icons-react";
import { Alert, Button, Collapse, Drawer, Empty, Progress, Skeleton, Tag, Tooltip } from "tdesign-react";

import { useCopyToClipboard } from "@/hooks/ui/use-copy-to-clipboard";
import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { useDownload } from "@/hooks/utils/use-download";
import { usePermission } from "@/hooks/utils/use-permission";
import { useWorkspaceAssetUrl } from "@/modules/_workspace/_index/modules/assets/composables/_asset-url";

import { CopyableIdentifier } from "../../../../components/copyable-identifier";
import { DescriptionGrid } from "../../../../components/description-grid";
import { EmptyValue } from "../../../../components/empty-value";
import { ObjectDetails } from "../../../../components/object-details";
import { consoleErrorMessage } from "../../../../composables/_errors";
import {
    formatBytes,
    formatCount,
    formatDateTime,
    formatElapsedTime,
    maskIdentifier,
} from "../../../../composables/_format";
import { useConsoleSession } from "../../../../composables/_session";
import {
    type GenerationTask,
    type GenerationTaskArchivedFile,
    type GenerationTaskAttempt,
    getGenerationTaskResult,
    getGenerationTaskStatus,
    retryGenerationTask,
} from "../../composables/_dans";
import {
    DANS_CREATION_TASKS_KEY,
    DANS_FAILED_CREATION_TASKS_KEY,
    DANS_MY_CREATION_TASKS_KEY,
} from "../../composables/_query-keys";
import {
    type GenerationTaskFailurePresentation,
    generationTaskAttemptStatusLabel,
    generationTaskAttemptStatusTheme,
    generationTaskErrorLabel,
    generationTaskErrorMessage,
    generationTaskMediaTypeLabel,
    generationTaskOperationLabel,
    generationTaskProgress,
    generationTaskRegistrationStateLabel,
    generationTaskStatusLabel,
    generationTaskStatusTheme,
    resolveTaskFailurePresentation,
} from "../composables/_task-status";

type TaskDetailDrawerProps = {
    onClose: () => void;
    task: GenerationTask;
};

type DetailItem = {
    label: string;
    value?: ReactNode;
};

// 详情按业务模块分组，空值整行不渲染，避免满屏“未填写”。
export function TaskDetailDrawer({ onClose, task: taskProp }: TaskDetailDrawerProps) {
    const prompt = useMessagePrompt();
    const queryClient = useQueryClient();
    const sessionQuery = useConsoleSession();
    const { can } = usePermission({ permissions: sessionQuery.data?.uiPermissions }, "creation-tasks:view");
    const canViewDiagnostics = can("creation-failed-tasks:view");
    const statusQuery = useQuery({
        queryFn: () => getGenerationTaskStatus(taskProp.id),
        queryKey: ["dans", "creation", "generation-task-status", taskProp.id],
    });
    const task = statusQuery.data?.task ?? taskProp;
    const status = statusQuery.data;
    const attempts = status?.attempts ?? [];
    const presentation = resolveTaskFailurePresentation(task, attempts);
    const resultQuery = useQuery({
        enabled: presentation.showResult,
        queryFn: () => getGenerationTaskResult(taskProp.id),
        queryKey: ["dans", "creation", "generation-task-result", taskProp.id],
    });
    const result = resultQuery.data;
    const taskStatus = task.status?.trim() ?? "";
    const showFailed = taskStatus === "failed";
    const showCancelled = taskStatus === "cancelled";
    const showSucceeded = taskStatus === "succeeded";
    const showProgress = !showFailed && !showCancelled && !showSucceeded;
    const isOwner = Boolean(task.ownerId && sessionQuery.data?.username === task.ownerId);
    const showRetry = showFailed && presentation.canRetry && isOwner;
    const showOwnerRetryHint = showFailed && presentation.canRetry && sessionQuery.isSuccess && !isOwner;
    const lastErrorAttemptId = [...attempts]
        .reverse()
        .find((attempt) => Boolean(attempt.errorCode?.trim() || attempt.errorMessage?.trim()))?.id;
    const retry = useMutation({
        mutationFn: () => retryGenerationTask(task.id),
        onError: (error) => prompt.error({ content: consoleErrorMessage(error) }),
        onSuccess: () => {
            prompt.success({ content: "已提交重新生成。" });
            void statusQuery.refetch();
            void queryClient.invalidateQueries({ queryKey: DANS_CREATION_TASKS_KEY });
            void queryClient.invalidateQueries({ queryKey: DANS_MY_CREATION_TASKS_KEY });
            void queryClient.invalidateQueries({ queryKey: DANS_FAILED_CREATION_TASKS_KEY });
        },
    });

    return (
        <Drawer
            attach="body"
            closeBtn
            destroyOnClose
            footer={false}
            header="生成任务详情"
            onClose={onClose}
            size="min(760px, 100vw)"
            visible
        >
            <div className="flex min-w-0 flex-col gap-6">
                <DetailSection
                    items={[
                        { label: "任务标识", value: <CopyableTag value={task.id} /> },
                        { label: "状态", value: <TaskStatusTag status={task.status} /> },
                        {
                            label: "用户",
                            value: task.ownerId ? (
                                <NamedIdentifier name={task.ownerName} value={task.ownerId} />
                            ) : undefined,
                        },
                        {
                            label: "工作区",
                            value: task.workspaceId ? (
                                <NamedIdentifier name={task.workspaceName} value={task.workspaceId} />
                            ) : undefined,
                        },
                        dateItem("创建时间", task.createdAt),
                        dateItem("开始时间", task.startedAt),
                        dateItem("结束时间", task.finishedAt),
                        { label: "耗时", value: elapsedText(task) },
                        { label: "供应商请求", value: providerRequestText(task.providerRequestSent) },
                    ]}
                    title="基础信息"
                />

                <DetailSection
                    items={[
                        {
                            label: "媒体类型",
                            value: task.mediaType ? generationTaskMediaTypeLabel(task.mediaType) : undefined,
                        },
                        {
                            label: "生成方式",
                            value: task.operation
                                ? generationTaskOperationLabel(task.operation, task.mediaType)
                                : undefined,
                        },
                        {
                            label: "模型",
                            value: task.modelId ? (
                                <NamedIdentifier name={task.modelName} value={task.modelId} />
                            ) : undefined,
                        },
                    ]}
                    title="生成配置"
                />

                {task.prompt?.trim() ? (
                    <section className="flex min-w-0 flex-col gap-2">
                        <SectionHeading title="提示词" />
                        <pre className="m-0 max-h-[240px] overflow-auto rounded-lg border border-[var(--td-component-stroke)] bg-[var(--td-bg-color-secondarycontainer)] p-3 font-sans text-sm leading-6 break-words whitespace-pre-wrap">
                            {task.prompt}
                        </pre>
                    </section>
                ) : null}

                {statusQuery.isPending ? <Skeleton animation="gradient" theme="paragraph" /> : null}
                {status?.settings && Object.keys(status.settings).length > 0 ? (
                    <section className="flex min-w-0 flex-col gap-3">
                        <SectionHeading title="任务参数" />
                        <ObjectDetails value={status.settings} />
                    </section>
                ) : null}
                {status?.inputAssetIds?.length ? (
                    <section className="flex min-w-0 flex-col gap-3">
                        <SectionHeading title="输入资产" />
                        <IdentifierList ids={status.inputAssetIds} />
                    </section>
                ) : null}

                <DetailSection
                    items={[
                        {
                            label: "会话标识",
                            value: status?.sessionId ? <CopyableIdentifier mask value={status.sessionId} /> : undefined,
                        },
                        {
                            label: "运行标识",
                            value: status?.runId ? <CopyableIdentifier mask value={status.runId} /> : undefined,
                        },
                        {
                            label: "父任务",
                            value: status?.parentTaskId ? (
                                <NamedIdentifier name={status.parentTaskPrompt} value={status.parentTaskId} />
                            ) : undefined,
                        },
                        {
                            label: "父资产",
                            value: status?.parentAssetId ? (
                                <NamedIdentifier name={status.parentAssetName} value={status.parentAssetId} />
                            ) : undefined,
                        },
                    ]}
                    title="执行上下文"
                />

                {showFailed ? (
                    <FailureSummarySection
                        attempts={attempts}
                        pending={statusQuery.isPending}
                        presentation={presentation}
                    />
                ) : null}
                {showCancelled ? <CancelledSummarySection /> : null}
                {showProgress ? <ActiveSummarySection task={task} /> : null}
                {showFailed ? (
                    <RootCauseSection
                        allowRetry={showRetry}
                        onRetry={() => retry.mutate()}
                        presentation={presentation}
                        retrying={retry.isPending}
                        showOwnerRetryHint={showOwnerRetryHint}
                    />
                ) : null}

                <section className="flex min-w-0 flex-col gap-3">
                    <SectionHeading aside={`共 ${attempts.length} 次`} title="尝试记录" />
                    {statusQuery.isPending ? <Skeleton animation="gradient" theme="paragraph" /> : null}
                    {!statusQuery.isPending && !statusQuery.error && attempts.length === 0 ? (
                        <Empty description="暂无尝试记录" />
                    ) : null}
                    {attempts.length > 0 ? (
                        <div className="flex flex-col gap-3">
                            {attempts.map((attempt) => (
                                <AttemptCard
                                    attempt={attempt}
                                    emphasizeError={attempt.id === lastErrorAttemptId}
                                    key={attempt.id}
                                    modelName={task.modelName}
                                />
                            ))}
                        </div>
                    ) : null}
                </section>

                {statusQuery.error ? (
                    <Alert
                        message={`生成状态加载失败：${consoleErrorMessage(statusQuery.error)}`}
                        operation={
                            <Button onClick={() => void statusQuery.refetch()} size="small" variant="text">
                                重试状态
                            </Button>
                        }
                        theme="error"
                    />
                ) : null}

                {canViewDiagnostics ? (
                    <DiagnosticsPanel
                        attempts={attempts}
                        codes={presentation.diagnosticCodes}
                        runId={status?.runId}
                        task={task}
                    />
                ) : null}

                {presentation.showResult ? (
                    <section className="flex min-w-0 flex-col gap-3">
                        <SectionHeading title="执行结果" />
                        {resultQuery.error ? (
                            <Alert
                                message={`生成结果加载失败：${consoleErrorMessage(resultQuery.error)}`}
                                operation={
                                    <Button
                                        loading={resultQuery.isFetching}
                                        onClick={() => void resultQuery.refetch()}
                                        size="small"
                                        variant="text"
                                    >
                                        重试读取结果
                                    </Button>
                                }
                                theme="error"
                            />
                        ) : null}
                        {resultQuery.isPending ? <Skeleton animation="gradient" theme="paragraph" /> : null}
                        {result ? (
                            <>
                                <DescriptionGrid
                                    columns={2}
                                    items={visibleItems([
                                        {
                                            label: "结果状态",
                                            value: result.status ? <TaskStatusTag status={result.status} /> : undefined,
                                        },
                                        {
                                            label: "归档注册状态",
                                            value: result.registrationState
                                                ? generationTaskRegistrationStateLabel(result.registrationState)
                                                : undefined,
                                        },
                                        {
                                            label: "结果资产",
                                            value: `${formatCount(result.resultAssetIds?.length ?? 0)} 个`,
                                        },
                                        dateItem("完成时间", result.finishedAt),
                                    ])}
                                />
                                {result.message?.trim() ? (
                                    <span className="text-sm break-words whitespace-pre-wrap">{result.message}</span>
                                ) : null}
                                <IdentifierList ids={result.resultAssetIds} />
                                {result.storageFiles?.length ? (
                                    <div className="flex min-w-0 flex-col gap-3">
                                        {result.storageFiles.map((file, index) => (
                                            <ArchivedFileCard
                                                file={file}
                                                key={file.fileId ?? `${file.originalName ?? "file"}-${index}`}
                                            />
                                        ))}
                                    </div>
                                ) : (
                                    <EmptyValue text="暂无归档文件" />
                                )}
                            </>
                        ) : null}
                    </section>
                ) : null}
            </div>
        </Drawer>
    );
}

function FailureSummarySection({
    attempts,
    pending,
    presentation,
}: {
    attempts: readonly GenerationTaskAttempt[];
    pending: boolean;
    presentation: GenerationTaskFailurePresentation;
}) {
    return (
        <section className="flex min-w-0 flex-col gap-3">
            <SectionHeading title="失败摘要" />
            <Alert
                maxLine={4}
                message={attemptSummaryText(attempts, pending)}
                theme="error"
                title={presentation.summaryTitle}
            />
        </section>
    );
}

function CancelledSummarySection() {
    return (
        <section className="flex min-w-0 flex-col gap-3">
            <SectionHeading title="取消摘要" />
            <Alert maxLine={4} message="任务已取消，未生成可用结果。" theme="warning" title="任务已取消" />
        </section>
    );
}

function ActiveSummarySection({ task }: { task: GenerationTask }) {
    const progress = generationTaskProgress(task.status);
    const statusLabel = generationTaskStatusLabel(task.status);

    return (
        <section className="flex min-w-0 flex-col gap-3">
            <SectionHeading aside={statusLabel} title="执行进度" />
            <div className="flex min-w-0 flex-col gap-2 rounded-xl border border-[var(--td-component-stroke)] p-3">
                <Progress label={`${statusLabel} · ${progress}%`} percentage={progress} theme="line" />
                <span className="text-sm text-[var(--td-text-color-secondary)]">
                    任务正在处理中，结果将在完成后展示。
                </span>
            </div>
        </section>
    );
}

function RootCauseSection({
    allowRetry,
    onRetry,
    presentation,
    retrying,
    showOwnerRetryHint,
}: {
    allowRetry: boolean;
    onRetry: () => void;
    presentation: GenerationTaskFailurePresentation;
    retrying: boolean;
    showOwnerRetryHint: boolean;
}) {
    return (
        <section className="flex min-w-0 flex-col gap-3">
            <SectionHeading title="根因说明" />
            <div className="flex min-w-0 flex-col gap-3 rounded-xl border border-[var(--td-component-stroke)] p-3">
                <p className="m-0 text-sm leading-6 break-words">{presentation.summaryMessage}</p>
                {presentation.retryLabel ? (
                    <div className="flex min-w-0 flex-wrap items-center gap-2">
                        {allowRetry ? (
                            <Button loading={retrying} onClick={onRetry} size="small" theme="primary">
                                {presentation.retryLabel}
                            </Button>
                        ) : (
                            <span className="text-xs text-[var(--td-text-color-secondary)]">
                                {presentation.retryLabel}
                            </span>
                        )}
                        {showOwnerRetryHint ? (
                            <span className="text-xs text-[var(--td-text-color-placeholder)]">
                                需由任务发起人重新生成。
                            </span>
                        ) : null}
                    </div>
                ) : null}
            </div>
        </section>
    );
}

function DiagnosticsPanel({
    attempts,
    codes,
    runId,
    task,
}: {
    attempts: readonly GenerationTaskAttempt[];
    codes: string[];
    runId?: string;
    task: GenerationTask;
}) {
    const latestProviderAttempt = [...attempts]
        .reverse()
        .find((attempt) => attempt.providerRequestId?.trim() || attempt.providerTaskId?.trim());

    return (
        <Collapse defaultValue={[]} expandIconPlacement="right">
            <Collapse.Panel
                header="诊断信息"
                headerRightContent={
                    <span className="text-xs text-[var(--td-text-color-placeholder)]">
                        {codes.length ? `${codes.length} 个错误码` : "无错误码"}
                    </span>
                }
                value="diagnostics"
            >
                <div className="flex min-w-0 flex-col gap-3 pt-1">
                    <DescriptionGrid
                        columns={2}
                        items={visibleItems([
                            { label: "任务 ID", value: <CopyableIdentifier value={task.id} /> },
                            {
                                label: "运行 ID",
                                value: runId ? <CopyableIdentifier mask value={runId} /> : undefined,
                            },
                            {
                                label: "模型 ID",
                                value: task.modelId ? <CopyableIdentifier mask value={task.modelId} /> : undefined,
                            },
                            {
                                label: "供应商任务编号",
                                value: latestProviderAttempt?.providerTaskId ? (
                                    <CopyableIdentifier mask value={latestProviderAttempt.providerTaskId} />
                                ) : undefined,
                            },
                            {
                                label: "供应商请求编号",
                                value: latestProviderAttempt?.providerRequestId ? (
                                    <CopyableIdentifier mask value={latestProviderAttempt.providerRequestId} />
                                ) : undefined,
                            },
                        ])}
                    />
                    <div className="grid grid-cols-1 gap-2 rounded-xl bg-[var(--td-bg-color-secondarycontainer)] p-3 text-xs sm:grid-cols-[120px_minmax(0,1fr)]">
                        <span className="text-[var(--td-text-color-placeholder)]">任务错误码</span>
                        <span className="font-mono break-all">{task.errorCode?.trim() || "无"}</span>
                        <span className="text-[var(--td-text-color-placeholder)]">任务错误消息</span>
                        <span className="break-words whitespace-pre-wrap">{diagnosticText(task.errorMessage)}</span>
                    </div>
                    {codes.length ? (
                        <div className="flex flex-wrap items-center gap-1">
                            <span className="text-xs text-[var(--td-text-color-placeholder)]">错误码：</span>
                            {codes.map((code) => (
                                <Tag className="font-mono" key={code} size="small" variant="light">
                                    {code}
                                </Tag>
                            ))}
                        </div>
                    ) : null}
                    <div className="flex min-w-0 flex-col gap-1">
                        <span className="text-xs text-[var(--td-text-color-placeholder)]">尝试错误码</span>
                        {attempts.length ? (
                            attempts.map((attempt) => (
                                <div
                                    className="rounded-lg bg-[var(--td-bg-color-secondarycontainer)] p-2 text-xs"
                                    key={attempt.id}
                                >
                                    <span className="font-medium">第 {attempt.attemptNo ?? "未知"} 次</span>
                                    <span className="ml-2 font-mono break-all">
                                        {attempt.errorCode?.trim() || "无错误码"}
                                    </span>
                                    <span className="mt-1 block break-words whitespace-pre-wrap">
                                        {diagnosticText(attempt.errorMessage)}
                                    </span>
                                </div>
                            ))
                        ) : (
                            <span className="text-xs text-[var(--td-text-color-placeholder)]">暂无尝试记录</span>
                        )}
                    </div>
                </div>
            </Collapse.Panel>
        </Collapse>
    );
}

function attemptSummaryText(attempts: readonly GenerationTaskAttempt[], pending: boolean): string {
    if (pending) {
        return "正在读取尝试记录。";
    }
    if (attempts.length === 0) {
        return "任务执行失败，暂无尝试记录。";
    }

    const allFailed = attempts.every((attempt) => attempt.status === "failed" || attempt.status === "cancelled");

    return allFailed ? `已尝试 ${attempts.length} 次，全部失败。` : `已尝试 ${attempts.length} 次，请查看尝试记录。`;
}

function diagnosticText(message?: string | null): string {
    const trimmed = message?.trim();

    if (!trimmed) {
        return "无";
    }
    if (trimmed.includes("{") || trimmed.toLowerCase().includes('"error"')) {
        return "结构化供应商响应已隐藏。";
    }

    const redacted = trimmed
        .replace(/https?:\/\/\S+/gi, "[链接已隐藏]")
        .replace(/([?&](?:token|secret|signature|password|key)=)[^&\s]+/gi, "$1[已隐藏]")
        .replace(/\b(token|secret|signature|password|key)\s*[:=]\s*[^\s,;]+/gi, "$1=[已隐藏]")
        .replace(/\bBearer\s+[A-Za-z0-9._-]+/gi, "Bearer [已隐藏]");

    return redacted.length > 600 ? `${redacted.slice(0, 600)}…` : redacted;
}

// 值缺失的字段整行丢弃，只有真实数据才占位。
function visibleItems(items: DetailItem[]): Array<{ label: string; value: ReactNode }> {
    return items.filter(
        (item): item is { label: string; value: ReactNode } =>
            item.value !== undefined && item.value !== null && item.value !== "",
    );
}

function DetailSection({ columns = 2, items, title }: { columns?: 2 | 3 | 4; items: DetailItem[]; title: string }) {
    const visible = visibleItems(items);

    if (visible.length === 0) {
        return null;
    }

    return (
        <section className="flex min-w-0 flex-col gap-3">
            <SectionHeading title={title} />
            <DescriptionGrid columns={columns} items={visible} />
        </section>
    );
}

// 展示业务名称，UUID 只在悬浮提示里出现，排查时仍可复制。
function NamedIdentifier({ name, value }: { name?: string; value: string }) {
    return (
        <span className="inline-flex min-w-0 items-center gap-1">
            <span className="truncate">{name?.trim() || "名称不可用"}</span>
            <Tooltip content={value} placement="top">
                <span className="font-mono text-[11px] text-[var(--td-text-color-placeholder)]">
                    {maskIdentifier(value)}
                </span>
            </Tooltip>
        </span>
    );
}

function CopyableTag({ value }: { value: string }) {
    const prompt = useMessagePrompt();
    const { copy } = useCopyToClipboard();

    return (
        <Tag
            className="cursor-pointer font-mono text-xs"
            onClick={() => {
                void copy(value).then((copied) => {
                    if (copied) {
                        prompt.success("已复制任务标识");
                        return;
                    }
                    prompt.error("复制失败，请手动选择任务标识后复制。");
                });
            }}
            variant="outline"
        >
            {value}
        </Tag>
    );
}

function dateItem(label: string, value?: string): DetailItem {
    return { label, value: value ? formatDateTime(value) : undefined };
}

function elapsedText(task: GenerationTask): string | undefined {
    if (!task.startedAt || !task.finishedAt) {
        return undefined;
    }
    const duration = new Date(task.finishedAt).getTime() - new Date(task.startedAt).getTime();

    return Number.isFinite(duration) && duration > 0 ? formatElapsedTime(duration) : undefined;
}

function providerRequestText(sent?: boolean): string | undefined {
    if (sent === undefined) {
        return undefined;
    }

    return sent ? "已发送" : "未发送";
}

function AttemptCard({
    attempt,
    emphasizeError,
    modelName,
}: {
    attempt: GenerationTaskAttempt;
    emphasizeError: boolean;
    modelName?: string;
}) {
    return (
        <div className="flex min-w-0 flex-col gap-3 rounded-xl border border-[var(--td-component-stroke)] p-3">
            <div className="flex min-w-0 flex-wrap items-center justify-between gap-2">
                <div className="flex min-w-0 flex-wrap items-center gap-2">
                    <span className="text-sm font-medium">第 {attempt.attemptNo ?? "未知"} 次尝试</span>
                    <Tag theme={generationTaskAttemptStatusTheme(attempt.status)} variant="light">
                        {generationTaskAttemptStatusLabel(attempt.status)}
                    </Tag>
                </div>
                <span className="font-mono text-xs text-[var(--td-text-color-placeholder)]">{attempt.id}</span>
            </div>
            <DescriptionGrid
                columns={2}
                items={visibleItems([
                    { label: "渠道", value: <CopyableIdentifier mask value={attempt.channelId} /> },
                    {
                        label: "模型",
                        value: attempt.modelId ? (
                            <NamedIdentifier name={modelName} value={attempt.modelId} />
                        ) : undefined,
                    },
                    {
                        label: "供应商任务编号",
                        value: <CopyableIdentifier mask value={attempt.providerTaskId} />,
                    },
                    {
                        label: "供应商请求编号",
                        value: <CopyableIdentifier mask value={attempt.providerRequestId} />,
                    },
                    dateItem("开始时间", attempt.startedAt),
                    dateItem("结束时间", attempt.finishedAt),
                ])}
            />
            {attempt.errorCode || attempt.errorMessage ? (
                emphasizeError ? (
                    <Alert
                        maxLine={6}
                        message={attemptErrorMessage(attempt)}
                        theme="error"
                        title={attemptErrorLabel(attempt)}
                    />
                ) : (
                    <div className="rounded-lg bg-[var(--td-bg-color-secondarycontainer)] p-2">
                        <span className="text-xs font-medium">{attemptErrorLabel(attempt)}</span>
                        <span className="mt-1 block text-xs break-words whitespace-pre-wrap text-[var(--td-text-color-secondary)]">
                            {attemptErrorMessage(attempt)}
                        </span>
                    </div>
                )
            ) : null}
        </div>
    );
}

function attemptErrorLabel(attempt: GenerationTaskAttempt): string {
    const code = attempt.errorCode?.trim();

    if (!code) {
        return "尝试失败";
    }

    const label = generationTaskErrorLabel(code);

    return label === code ? "尝试失败" : label;
}

function attemptErrorMessage(attempt: GenerationTaskAttempt): string {
    const message = generationTaskErrorMessage(attempt.errorCode, attempt.errorMessage);

    if (message.includes("{") || message.toLowerCase().includes('"error"')) {
        return "尝试失败，请联系管理员排查。";
    }

    return message;
}

function ArchivedFileCard({ file }: { file: GenerationTaskArchivedFile }) {
    const urlQuery = useWorkspaceAssetUrl(file.fileId);
    const { download } = useDownload();
    const prompt = useMessagePrompt();
    const [downloading, setDownloading] = useState(false);

    // 内容接口按附件返回，直接导航会被浏览器当下载拦截，这里取回字节自行保存。
    const saveFile = async () => {
        if (!urlQuery.data) {
            return;
        }

        setDownloading(true);
        try {
            const response = await fetch(urlQuery.data);

            if (!response.ok) {
                throw new Error(`下载失败（HTTP ${response.status}）。`);
            }
            download(await response.blob(), file.originalName || file.fileId || "download");
        } catch (error) {
            prompt.error(`文件下载失败：${consoleErrorMessage(error)}`);
        } finally {
            setDownloading(false);
        }
    };

    return (
        <div className="flex min-w-0 flex-col gap-2 rounded-xl border border-[var(--td-component-stroke)] p-3">
            <div className="flex min-w-0 flex-wrap items-center justify-between gap-2">
                <span className="min-w-0 truncate text-sm font-medium">{file.originalName || "未命名文件"}</span>
                <Tag variant="light">{file.mediaType ? generationTaskMediaTypeLabel(file.mediaType) : "未知媒体"}</Tag>
            </div>
            <DescriptionGrid
                columns={2}
                items={visibleItems([
                    { label: "文件标识", value: <CopyableIdentifier mask value={file.fileId} /> },
                    { label: "内容类型", value: file.contentType },
                    { label: "大小", value: file.size === undefined ? undefined : formatBytes(file.size) },
                    {
                        label: "结果文件",
                        value: urlQuery.data ? (
                            <Button
                                icon={<DownloadIcon />}
                                loading={downloading}
                                onClick={() => void saveFile()}
                                size="small"
                                theme="primary"
                                variant="outline"
                            >
                                下载文件
                            </Button>
                        ) : undefined,
                    },
                ])}
            />
        </div>
    );
}

function TaskStatusTag({ status }: { status?: string }) {
    return (
        <Tag theme={generationTaskStatusTheme(status)} variant="light">
            {generationTaskStatusLabel(status)}
        </Tag>
    );
}

function IdentifierList({ ids }: { ids?: string[] }) {
    if (!ids?.length) {
        return null;
    }

    return (
        <div className="flex flex-col gap-1">
            {ids.map((id) => (
                <CopyableIdentifier key={id} mask value={id} />
            ))}
        </div>
    );
}

function SectionHeading({ aside, title }: { aside?: string; title: string }) {
    return (
        <div className="flex min-w-0 items-center justify-between gap-3">
            <span className="text-base font-semibold">{title}</span>
            {aside ? <span className="text-xs text-[var(--td-text-color-placeholder)]">{aside}</span> : null}
        </div>
    );
}
