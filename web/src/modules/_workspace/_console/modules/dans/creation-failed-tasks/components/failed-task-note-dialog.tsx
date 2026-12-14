"use client";

import { useState } from "react";

import { Checkbox, Form, Textarea } from "tdesign-react";

import { GlobalDialog, confirmGlobalDialog } from "@/components/ui";
import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { consoleErrorMessage } from "@/modules/_workspace/_console/composables/_errors";
import { formatDateTime } from "@/modules/_workspace/_console/composables/_format";
import { IdentityDialogFooter } from "@/modules/_workspace/_console/modules/identity/components/identity-dialog-footer";

import { type FailedGenerationTask, updateGenerationTaskNote } from "../../composables/_dans";
import { generationTaskErrorLabel, generationTaskErrorMessage } from "../../creation-tasks/composables/_task-status";
import {
    canSyncFailedTaskNote,
    failedTaskNoteSourceLabel,
    failedTaskNoteSubmitLabel,
    requiresSameErrorNoteClearConfirmation,
} from "../composables/_failed-tasks";

const NOTE_MAX_LENGTH = 2000;

type FailedTaskNoteDialogProps = {
    onClose: () => void;
    onSaved: () => void;
    task: FailedGenerationTask;
};

type NoteFormValues = {
    note?: string;
};

// 备注留空保存即清除，同类错误模板清空需要额外确认。
export function FailedTaskNoteDialog({ onClose, onSaved, task }: FailedTaskNoteDialogProps) {
    const prompt = useMessagePrompt();
    const [form] = Form.useForm();
    const [pending, setPending] = useState(false);
    const errorCode = task.errorCode?.trim() ?? "";
    const canSync = canSyncFailedTaskNote(errorCode);
    const [applyToSameError, setApplyToSameError] = useState(canSync);
    const failureReason = generationTaskErrorMessage(task.errorCode, task.errorMessage);
    const sourceLabel = failedTaskNoteSourceLabel(task.adminNoteSource);

    const save = async (note: string, syncSameError: boolean) => {
        setPending(true);
        try {
            const saved = await updateGenerationTaskNote(task.id, note, syncSameError);
            const content = note
                ? syncSameError
                    ? "排查备注已保存，并同步到相同错误码的失败任务。"
                    : "本任务排查备注已保存。"
                : syncSameError
                  ? "同类错误备注已清除，相关任务将不再继承该备注。"
                  : saved.adminNote
                    ? "本任务备注已清除，当前任务继续使用同类错误备注。"
                    : "本任务排查备注已清除。";
            prompt.success({ content });
            onSaved();
            onClose();
        } catch (error) {
            prompt.error({ content: consoleErrorMessage(error, "排查备注保存失败。") });
        } finally {
            setPending(false);
        }
    };

    const submit = (values: NoteFormValues) => {
        const note = values.note?.trim() ?? "";
        const syncSameError = applyToSameError && canSync;
        if (requiresSameErrorNoteClearConfirmation(note, syncSameError)) {
            confirmGlobalDialog({
                cancelText: "取消",
                confirmText: "清除并同步",
                content: `该操作会清除错误码“${errorCode}”的同类错误备注，所有继承该备注的任务将同时失去排查说明。`,
                danger: true,
                onConfirm: () => void save(note, syncSameError),
                title: "清除同类错误备注",
            });
            return;
        }
        void save(note, syncSameError);
    };

    const close = () => {
        if (!pending) {
            onClose();
        }
    };

    return (
        <GlobalDialog
            footer={
                <IdentityDialogFooter
                    onCancel={close}
                    onSubmit={() => form.submit()}
                    pending={pending}
                    submitLabel={failedTaskNoteSubmitLabel(applyToSameError, errorCode)}
                />
            }
            onClose={close}
            open
            title="排查备注"
            width={640}
        >
            <div className="flex min-w-0 flex-col gap-3">
                <div className="flex min-w-0 flex-col gap-2 rounded-lg bg-[var(--td-bg-color-secondarycontainer)] p-3">
                    <span className="line-clamp-2 text-sm font-medium">{task.prompt || task.id}</span>
                    <span className="truncate font-mono text-xs text-[var(--td-text-color-secondary)]">{task.id}</span>
                    <div className="flex min-w-0 flex-col gap-1 text-xs text-[var(--td-text-color-secondary)]">
                        <span className="truncate">
                            错误码：
                            {errorCode
                                ? `${generationTaskErrorLabel(errorCode)} · ${errorCode}`
                                : "无（不能同步同类错误备注）"}
                        </span>
                        <span className="line-clamp-2">失败原因：{failureReason}</span>
                        {sourceLabel ? <span>当前备注来源：{sourceLabel}</span> : null}
                    </div>
                </div>
                <div className="flex min-w-0 flex-col gap-1 rounded-lg border border-[var(--td-component-border)] p-3">
                    <Checkbox
                        checked={applyToSameError}
                        disabled={!canSync}
                        onChange={(checked) => setApplyToSameError(Boolean(checked))}
                    >
                        同步为同类错误备注，应用于所有相同错误的任务
                    </Checkbox>
                    <span className="text-xs text-[var(--td-text-color-placeholder)]">
                        {canSync
                            ? "保存后会更新所有相同错误码的失败任务；当前任务级备注会被移除。"
                            : "当前任务没有错误码，不能同步为同类错误备注。"}
                    </span>
                </div>
                <Form
                    form={form}
                    initialData={{ note: task.adminNote ?? "" }}
                    labelAlign="top"
                    layout="vertical"
                    onSubmit={({ validateResult }) => {
                        if (validateResult === true) {
                            submit(form.getFieldsValue(true) as NoteFormValues);
                        }
                    }}
                >
                    <Form.FormItem
                        help="记录错误现象、供应商反馈和处置进展，留空保存将清除备注。"
                        label="备注内容"
                        name="note"
                        rules={[{ message: `备注不能超过 ${NOTE_MAX_LENGTH} 个字符。`, max: NOTE_MAX_LENGTH }]}
                    >
                        <Textarea
                            autosize={{ maxRows: 10, minRows: 5 }}
                            count
                            maxlength={NOTE_MAX_LENGTH}
                            placeholder="例如：供应商持续返回 429，等待平台恢复后重试。"
                        />
                    </Form.FormItem>
                </Form>
                {task.adminNoteUpdatedAt ? (
                    <span className="text-xs text-[var(--td-text-color-placeholder)]">
                        上次更新：{formatDateTime(task.adminNoteUpdatedAt)}
                        {task.adminNoteUpdatedBy ? ` · ${task.adminNoteUpdatedBy}` : ""}
                    </span>
                ) : null}
            </div>
        </GlobalDialog>
    );
}
