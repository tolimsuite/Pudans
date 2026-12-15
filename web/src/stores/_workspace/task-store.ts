import type { GenerationTaskSummary } from "@pudans-dev/api-client";
import type { QueryClient } from "@tanstack/react-query";

import {
    DANS_CREATION_ASSETS_KEY,
    DANS_CREATION_ASSET_FACETS_KEY,
    DANS_CREATION_TASKS_KEY,
} from "@/modules/_workspace/_console/modules/dans/composables/_query-keys";
import { CREATE_PUBLIC_WORKS_QUERY_KEY } from "@/modules/_workspace/_index/modules/create/composables/_create";
import { CREATION_TASKS_QUERY_KEY } from "@/modules/_workspace/_index/modules/create/composables/_generation";

import { createStore } from "../create-store";
import { useStore } from "../use-store";
import { markAssetSynced } from "./asset-store";

type TaskSyncState = {
    submitting: boolean;
    lastTaskId: string | null;
    lastTaskStatus: string | null;
    lastSubmittedAt: string | null;
    lastCompletedTaskId: string | null;
    lastCompletedAssetId: string | null;
    dismissedTaskId: string | null;
};

const taskStore = createStore<TaskSyncState>({
    submitting: false,
    lastTaskId: null,
    lastTaskStatus: null,
    lastSubmittedAt: null,
    lastCompletedTaskId: null,
    lastCompletedAssetId: null,
    dismissedTaskId: null,
});

export function useTaskStore(): TaskSyncState {
    return useStore(taskStore);
}

export function dismissTaskNotice(taskId?: string | null): void {
    if (!taskId) {
        return;
    }

    taskStore.setState((state) => (state.dismissedTaskId === taskId ? state : { ...state, dismissedTaskId: taskId }));
}

export function beginTaskSubmission(): void {
    taskStore.setState((state) => ({ ...state, submitting: true }));
}

export function markTaskSubmissionFailed(): void {
    taskStore.setState((state) => (state.submitting ? { ...state, submitting: false } : state));
}

// 提交成功后同时失效前台任务和个人、平台任务列表，后台无需等待手动刷新。
export function markTaskSubmitted(task: GenerationTaskSummary, queryClient: QueryClient): void {
    const taskId = task.id;

    if (!taskId) {
        markTaskSubmissionFailed();
        return;
    }

    taskStore.setState((state) => ({
        ...state,
        lastCompletedTaskId: task.status === "succeeded" ? taskId : state.lastCompletedTaskId,
        lastSubmittedAt: new Date().toISOString(),
        lastTaskId: taskId,
        lastTaskStatus: task.status ?? "queued",
        dismissedTaskId: null,
        submitting: false,
    }));
    void Promise.all([
        queryClient.invalidateQueries({ queryKey: CREATION_TASKS_QUERY_KEY }),
        queryClient.invalidateQueries({ queryKey: DANS_CREATION_TASKS_KEY }),
    ]);
}

// 任务进入成功终态时刷新资产、统计与公开作品，完成前台到后台的资产沉淀。
export function reconcileGenerationTasks(tasks: readonly GenerationTaskSummary[], queryClient: QueryClient): void {
    const state = taskStore.getState();
    const tracked = state.lastTaskId ? tasks.find((task) => task.id === state.lastTaskId) : undefined;
    const latestSucceeded = tasks
        .filter((task) => task.status === "succeeded")
        .sort((left, right) => timestamp(right.finishedAt) - timestamp(left.finishedAt))[0];
    const nextStatus = tracked?.status ?? state.lastTaskStatus;
    const latestSucceededId = latestSucceeded?.id;
    const newlyCompleted = Boolean(latestSucceededId && latestSucceededId !== state.lastCompletedTaskId);

    if (nextStatus === state.lastTaskStatus && !newlyCompleted) {
        return;
    }

    taskStore.setState((current) => ({
        ...current,
        lastCompletedAssetId:
            latestSucceededId && newlyCompleted
                ? (latestSucceeded?.resultAssetIds?.[0] ?? current.lastCompletedAssetId)
                : current.lastCompletedAssetId,
        lastCompletedTaskId: latestSucceededId ?? current.lastCompletedTaskId,
        lastTaskStatus: nextStatus ?? current.lastTaskStatus,
    }));

    if (!newlyCompleted || !latestSucceededId) {
        return;
    }

    markAssetSynced(latestSucceeded?.resultAssetIds?.[0]);
    void Promise.all([
        queryClient.invalidateQueries({ queryKey: CREATION_TASKS_QUERY_KEY }),
        queryClient.invalidateQueries({ queryKey: CREATE_PUBLIC_WORKS_QUERY_KEY }),
        queryClient.invalidateQueries({ queryKey: DANS_CREATION_TASKS_KEY }),
        queryClient.invalidateQueries({ queryKey: DANS_CREATION_ASSETS_KEY }),
        queryClient.invalidateQueries({ queryKey: DANS_CREATION_ASSET_FACETS_KEY }),
    ]);
}

function timestamp(value: string | undefined): number {
    const parsed = value ? Date.parse(value) : Number.NaN;

    return Number.isFinite(parsed) ? parsed : 0;
}
