"use client";

import { useEffect, useMemo, useRef } from "react";

import type { GenerationTaskEvent, GenerationTaskSummary } from "@pudans-dev/api-client";
import { type InfiniteData, type QueryClient, useQueryClient } from "@tanstack/react-query";

import { isActiveGenerationTaskStatus } from "@/modules/_workspace/_console/modules/dans/creation-tasks/composables/_task-status";
import {
    type WorkspaceAsset,
    type WorkspaceAssetPage,
    getWorkspaceAsset,
} from "@/modules/_workspace/_index/composables/_workspace-assets";

import { readServerSentEvents, serverSentEventErrorDetail, serverSentEventHeaders } from "../../../composables/_sse";
import {
    CREATE_GENERATION_FILE_URLS_QUERY_KEY,
    CREATE_GENERATION_RESULTS_QUERY_KEY,
    CREATE_RESULT_ASSETS_QUERY_KEY,
} from "./_create";

const API_ROOT = "/apis/api.pudans.tolim.cn/v1alpha1";
export const GENERATION_TASKS_QUERY_ROOT = ["index", "creation", "generation-tasks"] as const;
const TERMINAL_STATUSES = new Set(["succeeded", "failed", "cancelled"]);
const MAX_RECONNECT_ATTEMPTS = 6;

type GenerationTaskEventData = {
    errorCode?: unknown;
    errorMessage?: unknown;
    finishedAt?: unknown;
    resultAssetIds?: unknown;
    status?: unknown;
    taskId?: unknown;
};

type Subscription = {
    controller: AbortController;
    stopped: boolean;
};

async function subscribeGenerationTaskEvents(
    taskId: string,
    options: {
        lastEventId?: string;
        onEvent: (event: GenerationTaskEvent) => void | Promise<void>;
        onEventId?: (eventId: string) => void;
        signal?: AbortSignal;
    },
): Promise<void> {
    const response = await fetch(`${API_ROOT}/generationtasks/${encodeURIComponent(taskId)}/events`, {
        credentials: "include",
        headers: serverSentEventHeaders(options.lastEventId),
        signal: options.signal,
    });

    if (!response.ok) {
        const detail = await serverSentEventErrorDetail(response);
        throw new Error(detail || `任务事件流连接失败（${response.status}）。`);
    }

    await readServerSentEvents(response, async (message) => {
        const parsed = JSON.parse(message.data) as GenerationTaskEvent;
        const event = {
            ...parsed,
            type: parsed.type || message.event || undefined,
        };
        const eventId = event.eventId || message.id;

        if (eventId) {
            options.onEventId?.(eventId);
        }
        await options.onEvent(event);
    });
}

// 活跃任务仅订阅自身事件流，低频查询只用于断线兜底。
export function useGenerationTaskEvents(tasks: readonly GenerationTaskSummary[]) {
    const queryClient = useQueryClient();
    const subscriptions = useRef(new Map<string, Subscription>());
    const activeTaskIds = useMemo(
        () => tasks.flatMap((task) => (task.id && isActiveGenerationTaskStatus(task.status) ? [task.id] : [])),
        [tasks],
    );
    const activeKey = activeTaskIds.join(",");

    useEffect(() => {
        const active = new Set(activeTaskIds);

        for (const [taskId, subscription] of subscriptions.current.entries()) {
            if (!active.has(taskId)) {
                stop(subscriptions.current, taskId, subscription);
            }
        }

        for (const taskId of activeTaskIds) {
            if (!subscriptions.current.has(taskId)) {
                start(taskId, subscriptions.current, queryClient);
            }
        }
    }, [activeKey, activeTaskIds, queryClient]);

    useEffect(
        () => () => {
            for (const [taskId, subscription] of subscriptions.current.entries()) {
                stop(subscriptions.current, taskId, subscription);
            }
        },
        [],
    );
}

function start(taskId: string, subscriptions: Map<string, Subscription>, queryClient: QueryClient) {
    const controller = new AbortController();
    const subscription = { controller, stopped: false };
    subscriptions.set(taskId, subscription);
    let lastEventId: string | undefined;
    let attempt = 0;

    const connect = async () => {
        while (!subscription.stopped && !controller.signal.aborted) {
            try {
                await subscribeGenerationTaskEvents(taskId, {
                    lastEventId,
                    onEvent: async (event) => {
                        const terminal = applyGenerationTaskEvent(queryClient, event);

                        if (terminal) {
                            stop(subscriptions, taskId, subscription);
                        }
                    },
                    onEventId: (eventId) => {
                        lastEventId = eventId;
                    },
                    signal: controller.signal,
                });
            } catch {
                if (subscription.stopped || controller.signal.aborted) {
                    return;
                }
            }
            if (subscription.stopped || controller.signal.aborted) {
                return;
            }
            attempt = Math.min(attempt + 1, MAX_RECONNECT_ATTEMPTS);
            await delay(Math.min(30_000, 1_000 * 2 ** attempt), controller.signal);
        }
    };

    void connect();
}

function stop(subscriptions: Map<string, Subscription>, taskId: string, subscription: Subscription) {
    subscription.stopped = true;
    subscription.controller.abort();

    if (subscriptions.get(taskId) === subscription) {
        subscriptions.delete(taskId);
    }
}

function applyGenerationTaskEvent(queryClient: QueryClient, event: GenerationTaskEvent): boolean {
    const data = (event.data ?? {}) as GenerationTaskEventData;
    const taskId = text(data.taskId);
    const status = text(data.status);

    if (!taskId || !status) {
        return false;
    }

    const patch: Partial<GenerationTaskSummary> = {
        errorCode: text(data.errorCode),
        errorMessage: text(data.errorMessage),
        finishedAt: text(data.finishedAt),
        resultAssetIds: stringList(data.resultAssetIds),
        status: status as GenerationTaskSummary["status"],
    };
    queryClient.setQueriesData<unknown>({ queryKey: GENERATION_TASKS_QUERY_ROOT }, (data: unknown) => {
        if (Array.isArray(data)) {
            return patchTaskList(data as GenerationTaskSummary[], taskId, patch);
        }
        if (isTaskPageData(data)) {
            return {
                ...data,
                pages: data.pages.map((page) => ({
                    ...page,
                    items: page.items ? patchTaskList(page.items, taskId, patch) : page.items,
                })),
            };
        }

        return data;
    });

    if (!TERMINAL_STATUSES.has(status)) {
        return false;
    }

    void queryClient.invalidateQueries({ queryKey: CREATE_GENERATION_RESULTS_QUERY_KEY });
    void queryClient.invalidateQueries({ queryKey: CREATE_GENERATION_FILE_URLS_QUERY_KEY });
    void insertResultAssets(queryClient, patch.resultAssetIds ?? []);

    return true;
}

async function insertResultAssets(queryClient: QueryClient, assetIds: readonly string[]) {
    const current = queryClient.getQueryData<ResultAssetsCache>(CREATE_RESULT_ASSETS_QUERY_KEY);

    if (assetIds.length === 0) {
        return;
    }
    if (!current) {
        return;
    }

    const known = new Set(resultAssetItems(current).map((asset) => asset.id));
    const missing = [...new Set(assetIds.filter((assetId) => !known.has(assetId)))];

    if (missing.length === 0) {
        return;
    }

    const assets = (
        await Promise.all(missing.map((assetId) => getWorkspaceAsset(assetId).catch(() => undefined)))
    ).filter((asset): asset is WorkspaceAsset => Boolean(asset));

    if (assets.length === 0) {
        return;
    }

    queryClient.setQueryData<ResultAssetsCache>(CREATE_RESULT_ASSETS_QUERY_KEY, (data) => {
        if (!data) {
            return data;
        }

        const inserted = new Set(assets.map((asset) => asset.id));

        if (isInfiniteData(data)) {
            if (data.pages.length === 0) {
                return data;
            }
            const pages = data.pages.map((page) => ({
                ...page,
                items: page.items.filter((asset) => !inserted.has(asset.id)),
            }));
            pages[0] = { ...pages[0], items: [...assets, ...pages[0].items] };

            return { ...data, pages };
        }

        return {
            ...data,
            items: [...assets, ...data.items.filter((asset) => !inserted.has(asset.id))],
        };
    });
}

type ResultAssetsCache = WorkspaceAssetPage | InfiniteData<WorkspaceAssetPage>;

type GenerationTaskPageData = {
    items?: GenerationTaskSummary[];
    nextCursor?: string | null;
};

function patchTaskList(
    tasks: readonly GenerationTaskSummary[],
    taskId: string,
    patch: Partial<GenerationTaskSummary>,
): GenerationTaskSummary[] {
    return tasks.map((task) =>
        task.id === taskId
            ? {
                  ...task,
                  ...compactPatch(patch),
              }
            : task,
    );
}

function isTaskPageData(value: unknown): value is InfiniteData<GenerationTaskPageData> {
    if (typeof value !== "object" || value === null || !("pages" in value)) {
        return false;
    }

    return Array.isArray((value as { pages?: unknown }).pages);
}

function isInfiniteData(data: ResultAssetsCache): data is InfiniteData<WorkspaceAssetPage> {
    return "pages" in data;
}

function resultAssetItems(data: ResultAssetsCache): WorkspaceAsset[] {
    return isInfiniteData(data) ? data.pages.flatMap((page) => page.items) : data.items;
}

function compactPatch(patch: Partial<GenerationTaskSummary>): Partial<GenerationTaskSummary> {
    return Object.fromEntries(Object.entries(patch).filter(([, value]) => value !== undefined));
}

function text(value: unknown): string | undefined {
    return typeof value === "string" && value.trim() ? value.trim() : undefined;
}

function stringList(value: unknown): string[] | undefined {
    return Array.isArray(value)
        ? value.flatMap((item) => (typeof item === "string" && item.trim() ? [item.trim()] : []))
        : undefined;
}

function delay(ms: number, signal: AbortSignal): Promise<void> {
    return new Promise((resolve) => {
        if (signal.aborted) {
            resolve();
            return;
        }
        const timer = window.setTimeout(resolve, ms);

        signal.addEventListener(
            "abort",
            () => {
                window.clearTimeout(timer);
                resolve();
            },
            { once: true },
        );
    });
}
