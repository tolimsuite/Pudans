export type TaskNoticeState = {
    dismissedTaskId: string | null;
    lastTaskId: string | null;
    submitting: boolean;
};

export function shouldShowTaskNotice(state: TaskNoticeState): boolean {
    return state.submitting || Boolean(state.lastTaskId && state.lastTaskId !== state.dismissedTaskId);
}
