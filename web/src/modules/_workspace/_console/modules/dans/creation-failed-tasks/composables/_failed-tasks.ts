import type { FailedGenerationTask, GenerationTaskNoteSource } from "../../composables/_dans";

export type CreationTaskTab = "all" | "failed";

// URL 请求失败页签但没有权限时回退到全部任务。
export function resolveCreationTaskTab(requested: string | null, canViewFailed: boolean): CreationTaskTab {
    return requested === "failed" && canViewFailed ? "failed" : "all";
}

// 备注来源标签帮助管理员区分单任务结论和同类错误模板。
export function failedTaskNoteSourceLabel(source?: GenerationTaskNoteSource | null): string {
    if (source === "task") {
        return "本任务";
    }
    if (source === "error-code") {
        return "同类错误";
    }

    return "";
}

// 没有错误码时无法定位共享备注模板。
export function canSyncFailedTaskNote(errorCode?: string | null): boolean {
    return Boolean(errorCode?.trim());
}

// 保存按钮直接反映本次操作是否会扩散到同类任务。
export function failedTaskNoteSubmitLabel(applyToSameError: boolean, errorCode?: string | null): string {
    return applyToSameError && canSyncFailedTaskNote(errorCode) ? "保存并同步同类错误" : "保存备注";
}

// 清空共享备注会影响全部继承任务，提交前必须二次确认。
export function requiresSameErrorNoteClearConfirmation(note: string, applyToSameError: boolean): boolean {
    return applyToSameError && !note.trim();
}

// 搜索范围覆盖失败列表的全部关键列与排查备注。
export function failedTaskMatchesKeyword(
    task: FailedGenerationTask,
    keyword: string,
    displayValues: readonly (string | undefined)[] = [],
): boolean {
    const normalized = keyword.trim().toLowerCase();

    if (!normalized) {
        return true;
    }

    return [
        task.id,
        task.prompt,
        task.ownerId,
        task.ownerName,
        task.modelId,
        task.modelName,
        task.errorCode,
        task.adminNote,
        task.adminNoteUpdatedBy,
        ...displayValues,
    ].some((value) => value?.toLowerCase().includes(normalized));
}
