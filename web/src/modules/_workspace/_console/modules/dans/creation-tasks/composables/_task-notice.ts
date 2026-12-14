"use client";

import { useEffect } from "react";

import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";

import { GENERATION_SENSITIVE_MESSAGE, isGenerationTaskSensitiveError } from "./_task-status";

type GenerationTaskNoticeSource = {
    attempts?: readonly { errorCode?: string | null; errorMessage?: string | null }[];
    errorCode?: string | null;
    errorMessage?: string | null;
    finishedAt?: string | null;
    id?: string | null;
    status?: string | null;
};

const NOTIFIED_TASKS = new Set<string>();

const RECENT_FAILURE_WINDOW_MS = 10 * 60 * 1000;

// 只在最近失败的任务上弹提示，避免进入页面时重放大量历史失败记录。
function recentlyFailed(task: GenerationTaskNoticeSource): boolean {
    if (!task.finishedAt) {
        return true;
    }

    const finishedAt = Date.parse(task.finishedAt);

    return !Number.isFinite(finishedAt) || Date.now() - finishedAt <= RECENT_FAILURE_WINDOW_MS;
}

function hasSensitiveError(task: GenerationTaskNoticeSource): boolean {
    if (isGenerationTaskSensitiveError(task.errorCode, task.errorMessage)) {
        return true;
    }

    return (task.attempts ?? []).some((attempt) =>
        isGenerationTaskSensitiveError(attempt.errorCode, attempt.errorMessage),
    );
}

export function useGenerationSensitiveNotice(tasks: readonly GenerationTaskNoticeSource[]): void {
    const prompt = useMessagePrompt();

    useEffect(() => {
        for (const task of tasks) {
            if (!task.id || task.status !== "failed" || !recentlyFailed(task) || !hasSensitiveError(task)) {
                continue;
            }

            const key = `${task.id}:${task.errorCode ?? ""}:${task.errorMessage ?? ""}`;

            if (NOTIFIED_TASKS.has(key)) {
                continue;
            }

            NOTIFIED_TASKS.add(key);
            prompt.error({
                content: GENERATION_SENSITIVE_MESSAGE,
                title: "输入包含敏感内容",
            });
        }
    }, [prompt, tasks]);
}
