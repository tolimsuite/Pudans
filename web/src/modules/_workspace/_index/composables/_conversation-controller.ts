"use client";

import { useEffect, useMemo, useRef, useState } from "react";

import { useRouter, useSearchParams } from "next/navigation";

import type { AgentMessage, AgentRun } from "@pudans-dev/api-client";
import { infiniteQueryOptions, useInfiniteQuery, useQuery, useQueryClient } from "@tanstack/react-query";
import type { ActivityContent } from "@tdesign-react/chat";
import { MessagePlugin } from "tdesign-react";

import { consoleErrorMessage } from "@/modules/_workspace/_console/composables/_errors";
import {
    DANS_AGENT_SESSIONS_KEY,
    DANS_AGENT_SESSION_SUMMARY_KEY,
} from "@/modules/_workspace/_console/modules/dans/composables/_query-keys";
import {
    INDEX_ACTIVE_SESSION_PARAM,
    INDEX_PAGE_KEYS,
    INDEX_RUN_PARAM,
    INDEX_SESSION_PARAM,
    INDEX_VIEW_PARAM,
    indexPageHref,
} from "@/routes/(_workspace)/(_index)/paths";

import { creationModeForFeature } from "../components/ai-chat-composer/chat-input-catalog";
import type { AiChatComposerRequest } from "../components/ai-chat-composer/chat-input-types";
import { touchConversationSession, upsertConversationSession } from "../components/conversation/conversation-history";
import type { ConversationTimelineMessage } from "../components/conversation/conversation-types";
import {
    conversationMessageFromAgent,
    conversationMessageFromLive,
    conversationTitleFromPrompt,
} from "../components/conversation/conversation-utils";
import {
    CREATION_TASKS_QUERY_KEY,
    listGenerationTasks,
    useSessionGenerationTasks,
} from "../modules/create/composables/_generation";
import {
    CONVERSATION_PROJECTS_QUERY_KEY,
    CONVERSATION_SESSIONS_QUERY_KEY,
    CONVERSATION_SUMMARY_QUERY_KEY,
    type ConversationSession,
    ConversationStreamError,
    cancelConversationRun,
    conversationContextQueryKey,
    conversationMessagesQueryKey,
    conversationSessionQueryKey,
    createConversationSession,
    decideConversationApproval,
    deleteConversationMessage,
    deleteConversationSession,
    getConversationRunStatus,
    getConversationSession,
    listConversationMessages,
    removeConversationSessionsFromCache,
    renameConversationSession,
    startConversationRun,
    subscribeAgentRunEvents,
    updateConversationSessionModel,
    uploadConversationAssets,
} from "./_conversation";
import {
    type ConversationLiveRun,
    applyConversationApprovalDecision,
    applyConversationRunCancellation,
    applyConversationRunEvent,
    applyConversationRunFailure,
    applyConversationRunStatus,
    createConversationLiveRun,
    isConversationRunProgressEvent,
    withEmptyCompletionNotice,
} from "./_conversation-run";
import { startComposerGeneration } from "./_creation-generation";

const DEFAULT_SESSION_TITLE = "新会话";
const DRAFT_PHASE_KEY = "draft";
const TERMINAL_EVENT_TYPES = new Set(["run.completed", "run.failed", "run.cancelled"]);
const MAX_EVENT_RECONNECTS = 2;
const EVENT_RECONNECT_DELAY_MS = 600;
const RUN_STATUS_RECONCILE_TICK_MS = 1_000;
const RUN_STATUS_RECONCILE_IDLE_MS = 6_000;
const CONVERSATION_MESSAGE_PAGE_SIZE = 50;
const CONVERSATION_MESSAGES_STALE_TIME = 30_000;

export type ConversationSubmissionPhase = "creating" | "starting" | "uploading";

export type ConversationSendInput = {
    answerMode?: "chat" | "work";
    files: File[];
    modelId?: string;
    prompt: string;
    reasoning?: string;
    skillId?: string;
    toolIds?: string[];
};

export function useConversationController() {
    const router = useRouter();
    const searchParams = useSearchParams();
    const queryClient = useQueryClient();
    const openSessionIds = useMemo(() => unique(searchParams.getAll(INDEX_SESSION_PARAM)), [searchParams]);
    const requestedActiveSessionId = searchParams.get(INDEX_ACTIVE_SESSION_PARAM);
    const activeSessionId =
        requestedActiveSessionId && openSessionIds.includes(requestedActiveSessionId)
            ? requestedActiveSessionId
            : (openSessionIds[0] ?? null);
    const requestedRunId = searchParams.get(INDEX_RUN_PARAM);
    const requestedView = searchParams.get(INDEX_VIEW_PARAM) === "work" ? ("work" as const) : undefined;
    const activeSessionQuery = useQuery({
        enabled: Boolean(activeSessionId),
        queryFn: () => getConversationSession(activeSessionId ?? ""),
        queryKey: conversationSessionQueryKey(activeSessionId ?? "none"),
        staleTime: 30_000,
    });
    const messagesQuery = useInfiniteQuery({
        ...conversationMessagesQueryOptions(activeSessionId ?? "none"),
        enabled: Boolean(activeSessionId),
    });
    const generationTasksQuery = useSessionGenerationTasks(activeSessionId);
    const generationTasks = useMemo(
        () =>
            [...(generationTasksQuery.data ?? [])].sort((left, right) =>
                (left.createdAt ?? "").localeCompare(right.createdAt ?? ""),
            ),
        [generationTasksQuery.data],
    );
    const [liveRuns, setLiveRuns] = useState<Record<string, ConversationLiveRun>>({});
    const [submissionPhases, setSubmissionPhases] = useState<Record<string, ConversationSubmissionPhase>>({});
    const [submissionErrors, setSubmissionErrors] = useState<Record<string, string>>({});
    const subscriptionsRef = useRef(new Map<string, AbortController>());
    const restoredRunRef = useRef<string | null>(null);
    const watchRunRef = useRef<(run: ConversationLiveRun) => Promise<void>>(async () => undefined);
    const refreshSessionRef = useRef<(sessionId: string) => Promise<unknown>>(async () => undefined);
    const persistedMessages = useMemo(
        () => normalizeMessages(messagesQuery.data?.pages.flatMap((page) => page.items ?? []) ?? []),
        [messagesQuery.data],
    );
    const persistedIds = useMemo(
        () => new Set(persistedMessages.flatMap((message) => (message.id ? [message.id] : []))),
        [persistedMessages],
    );
    const persistedAssistantRunIds = useMemo(
        () =>
            new Set(
                persistedMessages.flatMap((message) =>
                    message.role === "assistant" && message.runId ? [message.runId] : [],
                ),
            ),
        [persistedMessages],
    );
    const activeLiveRun = activeSessionId ? liveRuns[activeSessionId] : undefined;
    const composerVariant = requestedView ?? activeLiveRun?.answerMode ?? "chat";
    const messages = useMemo(() => {
        const timeline = persistedMessages.map(conversationMessageFromAgent).map(withEmptyCompletionNotice);

        if (!activeLiveRun) {
            return timeline;
        }

        if (
            (activeLiveRun.outputMessageId && persistedIds.has(activeLiveRun.outputMessageId)) ||
            persistedAssistantRunIds.has(activeLiveRun.runId)
        ) {
            return timeline;
        }

        return [...timeline, conversationMessageFromLive(activeLiveRun)];
    }, [activeLiveRun, persistedAssistantRunIds, persistedIds, persistedMessages]);
    const latestActivity = useMemo(() => latestConversationActivity(messages), [messages]);
    const running = isActiveRun(activeLiveRun);
    const activePhase = submissionPhases[activeSessionId ?? DRAFT_PHASE_KEY];
    const activeSubmissionError = activeSessionId ? submissionErrors[activeSessionId] : undefined;
    const loadingSession = Boolean(activeSessionId) && activeSessionQuery.isPending;

    useEffect(() => {
        if (activeSessionId) {
            void queryClient.prefetchInfiniteQuery(conversationMessagesQueryOptions(activeSessionId));
        }
    }, [activeSessionId, queryClient]);

    useEffect(() => {
        if (openSessionIds.length > 1 && activeSessionId) {
            router.replace(
                indexPageHref(
                    INDEX_PAGE_KEYS.conversation,
                    [activeSessionId],
                    undefined,
                    activeSessionId,
                    requestedView,
                ),
                {
                    scroll: false,
                },
            );
        }
    }, [activeSessionId, openSessionIds.length, requestedView, router]);

    useEffect(
        () => () => {
            for (const controller of subscriptionsRef.current.values()) {
                controller.abort();
            }
            subscriptionsRef.current.clear();
        },
        [],
    );

    useEffect(() => {
        if (!requestedRunId || !activeSessionId || restoredRunRef.current === requestedRunId) {
            return;
        }

        restoredRunRef.current = requestedRunId;
        let cancelled = false;

        void (async () => {
            try {
                const run = await getConversationRunStatus(requestedRunId);

                if (cancelled || run.sessionId !== activeSessionId) {
                    return;
                }

                const liveRun = applyConversationRunStatus(createConversationLiveRun(run), run);

                setLiveRuns((current) => {
                    const existing = current[activeSessionId];

                    if (existing && existing.runId !== requestedRunId) {
                        return current;
                    }

                    return {
                        ...current,
                        [activeSessionId]: liveRun,
                    };
                });

                if (isActiveRun(liveRun)) {
                    void watchRunRef.current(liveRun);
                } else {
                    void refreshSessionRef.current(activeSessionId);
                }
            } catch (error) {
                if (cancelled) {
                    return;
                }

                setLiveRuns((current) => {
                    const existing = current[activeSessionId];

                    if (existing && existing.runId !== requestedRunId) {
                        return current;
                    }

                    return {
                        ...current,
                        [activeSessionId]: {
                            answerMode: "chat",
                            contents: [],
                            errorMessage:
                                error instanceof Error ? `无法恢复会话运行：${error.message}` : "无法恢复会话运行。",
                            id: `live-${requestedRunId}`,
                            runId: requestedRunId,
                            sessionId: activeSessionId,
                            status: "error",
                        },
                    };
                });
            }
        })();

        return () => {
            cancelled = true;
        };
    }, [activeSessionId, requestedRunId]);

    const navigateSession = (sessionId?: string | null) => {
        router.replace(
            indexPageHref(
                INDEX_PAGE_KEYS.conversation,
                sessionId ? [sessionId] : [],
                undefined,
                sessionId ?? undefined,
                requestedView,
            ),
            { scroll: false },
        );
    };

    const upsertSessionInList = (session: ConversationSession): void => {
        queryClient.setQueryData<ConversationSession[]>(CONVERSATION_SESSIONS_QUERY_KEY, (current) =>
            current ? upsertConversationSession(current, session) : current,
        );
    };

    const touchSessionInList = (sessionId: string): void => {
        queryClient.setQueryData<ConversationSession[]>(CONVERSATION_SESSIONS_QUERY_KEY, (current) => {
            if (!current) {
                return current;
            }

            const session = current.find((item) => item.id === sessionId);

            return session ? upsertConversationSession(current, touchConversationSession(session)) : current;
        });
    };

    const openCreatedSession = (session: ConversationSession): void => {
        queryClient.setQueryData(conversationSessionQueryKey(session.id), session);
        upsertSessionInList(session);
        navigateSession(session.id);
        void invalidateSessionLists();
    };

    const selectSession = (sessionId: string | null) => {
        if (sessionId === activeSessionId) {
            return;
        }

        navigateSession(sessionId);
    };

    const clearSubmissionError = (sessionId: string | null): void => {
        if (!sessionId) {
            return;
        }

        setSubmissionErrors((current) => {
            if (!(sessionId in current)) {
                return current;
            }

            const next = { ...current };

            delete next[sessionId];

            return next;
        });
    };

    const recordSubmissionError = (sessionId: string, error: unknown, fallback: string): void => {
        setSubmissionErrors((current) => ({
            ...current,
            [sessionId]: consoleErrorMessage(error, fallback),
        }));
    };

    const discardCreatedSession = async (sessionId: string): Promise<boolean> => {
        try {
            await deleteConversationSession(sessionId);
        } catch {
            return false;
        }

        removeConversationSessionsFromCache(queryClient, [sessionId]);
        queryClient.removeQueries({ queryKey: [...CREATION_TASKS_QUERY_KEY, "session", sessionId] });
        void invalidateSessionLists();
        return true;
    };

    const send = async ({
        answerMode,
        files,
        modelId,
        prompt,
        reasoning,
        skillId,
        toolIds,
    }: ConversationSendInput): Promise<void> => {
        const content = prompt.trim();

        if (!content) {
            throw new Error("消息内容不能为空。");
        }
        if (running) {
            throw new Error("当前会话仍在生成，请先停止后再发送。");
        }
        if (activePhase) {
            throw new Error("上一条消息仍在发送，请稍候。");
        }

        const previousSessionId = activeSessionId;
        let createdSessionId: string | null = null;
        let runAttempted = false;
        let runCreated = false;
        const initialPhaseKey = activeSessionId ?? DRAFT_PHASE_KEY;
        let phaseKey = initialPhaseKey;

        clearSubmissionError(activeSessionId);
        setSubmissionPhase(initialPhaseKey, "creating");

        try {
            let sessionId = activeSessionId;
            let session = activeSessionQuery.data;

            if (!sessionId) {
                const createdSession = await createConversationSession(
                    conversationTitleFromPrompt(content),
                    undefined,
                    modelId,
                );

                session = createdSession;
                sessionId = session.id;
                createdSessionId = session.id;
                phaseKey = sessionId;
                setSubmissionPhase(initialPhaseKey, undefined);
                setSubmissionPhase(sessionId, "uploading");
                openCreatedSession(createdSession);
            } else if (!session?.title || session.title.trim() === DEFAULT_SESSION_TITLE) {
                const title = conversationTitleFromPrompt(content);
                const renamed = await renameConversationSession(sessionId, title).catch(() => undefined);

                if (renamed) {
                    queryClient.setQueryData(conversationSessionQueryKey(sessionId), renamed);
                    upsertSessionInList(renamed);
                }
            }

            if (modelId && session?.defaultModelId !== modelId) {
                const updated = await updateConversationSessionModel(sessionId, modelId).catch(() => undefined);

                if (updated) {
                    session = updated;
                    queryClient.setQueryData(conversationSessionQueryKey(sessionId), updated);
                    upsertSessionInList(updated);
                }
            }

            setSubmissionPhase(sessionId, files.length > 0 ? "uploading" : "starting");
            const assetIds = files.length > 0 ? await uploadConversationAssets(files) : [];

            setSubmissionPhase(sessionId, "starting");
            runAttempted = true;
            const run = await startConversationRun({
                answerMode: answerMode ?? requestedView ?? "chat",
                assetIds,
                content,
                modelId,
                reasoning,
                sessionId,
                skillId,
                toolIds,
            });
            runCreated = true;
            const liveRun = createConversationLiveRun(run);

            setLiveRuns((current) => ({
                ...current,
                [liveRun.sessionId]: liveRun,
            }));
            setSubmissionPhase(sessionId, undefined);
            touchSessionInList(sessionId);
            void refreshSession(sessionId);
            void watchRun(liveRun);
        } catch (error) {
            if (!runCreated) {
                const failedSessionId = createdSessionId ?? activeSessionId;

                if (failedSessionId) {
                    recordSubmissionError(failedSessionId, error, "消息发送失败，请稍后重试。");
                }

                if (createdSessionId && !runAttempted) {
                    const discarded = await discardCreatedSession(createdSessionId);

                    if (discarded) {
                        clearSubmissionError(createdSessionId);
                        navigateSession(previousSessionId);
                    }
                }
            }

            throw error;
        } finally {
            setSubmissionPhase(initialPhaseKey, undefined);
            setSubmissionPhase(phaseKey, undefined);
        }
    };

    // 生成任务沿用当前会话，没有会话时才新建，避免每次生成都跳转到工作区。
    const startGeneration = async (request: AiChatComposerRequest): Promise<void> => {
        const capsule = request.capsule;
        const mediaMode = creationModeForFeature(capsule?.kind);

        if (!capsule || !mediaMode) {
            throw new Error("当前输入框仅支持图片、视频和音频生成。");
        }
        if (!request.prompt.trim()) {
            throw new Error("生成描述不能为空。");
        }
        if (running) {
            throw new Error("当前会话仍在生成，请先停止后再发送。");
        }
        if (activePhase) {
            throw new Error("上一条任务仍在提交，请稍候。");
        }

        let createdSession: ConversationSession | null = null;
        let taskCreated = false;
        const initialPhaseKey = activeSessionId ?? DRAFT_PHASE_KEY;
        let phaseKey = initialPhaseKey;

        clearSubmissionError(activeSessionId);
        setSubmissionPhase(initialPhaseKey, "creating");

        try {
            let sessionId = activeSessionId;

            if (!sessionId) {
                const session = await createConversationSession(conversationTitleFromPrompt(request.prompt));

                sessionId = session.id;
                createdSession = session;
                phaseKey = sessionId;
                setSubmissionPhase(sessionId, "starting");
            }

            const task = await startComposerGeneration(queryClient, sessionId, request, mediaMode, capsule.kind);
            taskCreated = true;

            if (createdSession) {
                openCreatedSession(createdSession);
            }
            void queryClient.invalidateQueries({
                exact: true,
                queryKey: [...CREATION_TASKS_QUERY_KEY, "session", sessionId],
            });
            void queryClient.invalidateQueries({ queryKey: CREATION_TASKS_QUERY_KEY });
            touchSessionInList(sessionId);
            void refreshSession(sessionId);
            void MessagePlugin.success(`生成任务已提交：${task.id}`);
        } catch (error) {
            if (!taskCreated) {
                const fallback = "生成任务提交失败，请稍后重试。";

                if (createdSession) {
                    const tasks = await listGenerationTasks(100, createdSession.id).catch(() => null);

                    if (tasks && tasks.length === 0) {
                        const discarded = await discardCreatedSession(createdSession.id);

                        if (!discarded) {
                            recordSubmissionError(createdSession.id, error, fallback);
                            openCreatedSession(createdSession);
                        }
                    } else {
                        const message =
                            tasks && tasks.length > 0
                                ? "提交结果未确认，请以会话中的生成记录为准。"
                                : consoleErrorMessage(error, fallback);

                        recordSubmissionError(createdSession.id, new Error(message), fallback);
                        openCreatedSession(createdSession);
                    }
                } else if (activeSessionId) {
                    recordSubmissionError(activeSessionId, error, fallback);
                }
            }

            throw error;
        } finally {
            setSubmissionPhase(initialPhaseKey, undefined);
            setSubmissionPhase(phaseKey, undefined);
        }
    };

    const stop = async (): Promise<void> => {
        if (!activeSessionId || !activeLiveRun || !isActiveRun(activeLiveRun)) {
            return;
        }

        await cancelConversationRun(activeLiveRun.runId);
        subscriptionsRef.current.get(activeLiveRun.runId)?.abort();
        setLiveRuns((current) => {
            const latest = current[activeSessionId];

            if (!latest || latest.runId !== activeLiveRun.runId) {
                return current;
            }

            return {
                ...current,
                [activeSessionId]: applyConversationRunCancellation(latest),
            };
        });
        void refreshSession(activeSessionId);
    };

    const decideApproval = async (
        approvalId: string,
        toolCallId: string,
        decision: "approve" | "reject",
    ): Promise<void> => {
        if (!activeSessionId || !activeLiveRun || !isActiveRun(activeLiveRun)) {
            throw new Error("当前会话没有等待处理的工具审批。");
        }

        await decideConversationApproval(activeLiveRun.runId, approvalId, decision);
        setLiveRuns((current) => {
            const latest = current[activeSessionId];

            if (!latest || latest.runId !== activeLiveRun.runId) {
                return current;
            }

            return {
                ...current,
                [activeSessionId]: applyConversationApprovalDecision(latest, toolCallId, decision),
            };
        });
    };

    const loadOlder = async () => {
        if (!messagesQuery.hasNextPage || messagesQuery.isFetchingNextPage) {
            return;
        }

        await messagesQuery.fetchNextPage();
    };

    const retryMessages = () => {
        void messagesQuery.refetch();
    };

    const applyRunStatusIfCurrent = (sessionId: string, runId: string, status: AgentRun) => {
        setLiveRuns((current) => {
            const latest = current[sessionId];

            if (!latest || latest.runId !== runId) {
                return current;
            }

            return {
                ...current,
                [sessionId]: applyConversationRunStatus(latest, status),
            };
        });
    };

    const failRun = (sessionId: string, runId: string, message: string) => {
        setLiveRuns((current) => {
            const latest = current[sessionId];

            if (!latest || latest.runId !== runId) {
                return current;
            }

            return {
                ...current,
                [sessionId]: applyConversationRunFailure(latest, message),
            };
        });
    };

    async function watchRun(run: ConversationLiveRun) {
        const sessionId = run.sessionId;
        let lastEventId: string | undefined;
        let finished = false;
        let watching = true;
        const watchController = new AbortController();
        let reconciliationTimer: ReturnType<typeof setInterval> | undefined;
        let reconciliationInFlight = false;
        let lastProgressAt = Date.now();
        let statusPromise: Promise<AgentRun> | undefined;

        const stopReconciliation = () => {
            if (reconciliationTimer !== undefined) {
                clearInterval(reconciliationTimer);
                reconciliationTimer = undefined;
            }
        };

        const readRunStatus = () => {
            if (!statusPromise) {
                statusPromise = getConversationRunStatus(run.runId).finally(() => {
                    statusPromise = undefined;
                });
            }

            return statusPromise;
        };

        const finish = () => {
            finished = true;
            stopReconciliation();
            watchController.abort();
        };

        const reconcileStatus = async () => {
            if (!watching || finished || reconciliationInFlight) {
                return;
            }
            if (Date.now() - lastProgressAt < RUN_STATUS_RECONCILE_IDLE_MS) {
                return;
            }

            reconciliationInFlight = true;
            try {
                const status = await readRunStatus();

                if (!watching || finished) {
                    return;
                }
                lastProgressAt = Date.now();
                if (isTerminalRunStatus(status.status)) {
                    applyRunStatusIfCurrent(sessionId, run.runId, status);
                    finish();
                }
            } catch {
                lastProgressAt = Date.now();
            } finally {
                reconciliationInFlight = false;
            }
        };

        const startReconciliation = () => {
            stopReconciliation();
            lastProgressAt = Date.now();
            reconciliationTimer = setInterval(() => {
                void reconcileStatus();
            }, RUN_STATUS_RECONCILE_TICK_MS);
        };

        const waitForTerminalStatus = async (initialStatus: AgentRun) => {
            let status = initialStatus;

            while (!finished && !watchController.signal.aborted) {
                if (isTerminalRunStatus(status.status)) {
                    applyRunStatusIfCurrent(sessionId, run.runId, status);
                    finish();
                    return;
                }

                await delay(RUN_STATUS_RECONCILE_IDLE_MS);
                if (finished || watchController.signal.aborted) {
                    return;
                }
                try {
                    status = await readRunStatus();
                } catch {
                    if (!finished && !watchController.signal.aborted) {
                        failRun(sessionId, run.runId, "无法查询运行状态，请刷新会话。");
                    }
                    return;
                }
            }
        };

        const settleAfterStreamFailure = async (error: unknown) => {
            stopReconciliation();
            try {
                const status = await readRunStatus();
                if (finished || watchController.signal.aborted) {
                    return;
                }
                await waitForTerminalStatus(status);
            } catch {
                if (!finished && !watchController.signal.aborted) {
                    const message =
                        error instanceof Error
                            ? `无法继续接收运行事件：${error.message}`
                            : "无法继续接收运行事件，请刷新会话。";
                    failRun(sessionId, run.runId, message);
                }
            }
        };

        subscriptionsRef.current.set(run.runId, watchController);
        watchController.signal.addEventListener("abort", () => {
            watching = false;
            stopReconciliation();
        });

        try {
            for (let attempt = 0; attempt <= MAX_EVENT_RECONNECTS; attempt += 1) {
                if (finished || watchController.signal.aborted) {
                    break;
                }
                let terminal = false;

                startReconciliation();
                try {
                    await subscribeAgentRunEvents(run.runId, {
                        lastEventId,
                        onEvent: (event) => {
                            if (finished) {
                                return;
                            }
                            if (isConversationRunProgressEvent(event.type)) {
                                lastProgressAt = Date.now();
                            }
                            if (event.type && TERMINAL_EVENT_TYPES.has(event.type)) {
                                terminal = true;
                            }
                            if (event.type === "context.compacted") {
                                void refreshSessionRef.current(sessionId);
                            }

                            setLiveRuns((current) => {
                                const latest = current[sessionId];

                                if (!latest || latest.runId !== run.runId) {
                                    return current;
                                }

                                return {
                                    ...current,
                                    [sessionId]: applyConversationRunEvent(latest, event),
                                };
                            });

                            if (terminal) {
                                finish();
                            }
                        },
                        onEventId: (eventId) => {
                            lastEventId = eventId;
                        },
                        signal: watchController.signal,
                    });
                } catch (error) {
                    if (watchController.signal.aborted) {
                        break;
                    }
                    if (isFatalStreamError(error)) {
                        failRun(sessionId, run.runId, error.message);
                        break;
                    }
                    if (attempt >= MAX_EVENT_RECONNECTS) {
                        await settleAfterStreamFailure(error);
                        break;
                    }
                    stopReconciliation();
                    await delay(EVENT_RECONNECT_DELAY_MS * (attempt + 1));
                    continue;
                }

                if (terminal) {
                    finished = true;
                    break;
                }

                stopReconciliation();
                let currentStatus: AgentRun | undefined;
                try {
                    currentStatus = await readRunStatus();

                    if (!finished && isTerminalRunStatus(currentStatus.status)) {
                        applyRunStatusIfCurrent(sessionId, run.runId, currentStatus);
                        finished = true;
                        break;
                    }
                } catch {
                    // 状态查询失败时继续按事件游标重连。
                }

                if (finished || watchController.signal.aborted) {
                    break;
                }
                if (attempt >= MAX_EVENT_RECONNECTS) {
                    if (currentStatus) {
                        await waitForTerminalStatus(currentStatus);
                    } else {
                        await settleAfterStreamFailure(new Error("运行事件流多次中断。"));
                    }
                    break;
                }
                await delay(EVENT_RECONNECT_DELAY_MS * (attempt + 1));
            }
        } finally {
            watching = false;
            stopReconciliation();
            if (subscriptionsRef.current.get(run.runId) === watchController) {
                subscriptionsRef.current.delete(run.runId);
            }
            watchController.abort();
        }

        if (finished) {
            void refreshSession(sessionId);
        }
    }

    const refreshSession = (sessionId: string) => {
        void queryClient.invalidateQueries({
            exact: true,
            queryKey: conversationMessagesQueryKey(sessionId),
        });
        void queryClient.invalidateQueries({
            exact: true,
            queryKey: conversationSessionQueryKey(sessionId),
        });
        void queryClient.invalidateQueries({
            exact: true,
            queryKey: conversationContextQueryKey(sessionId),
        });
        return invalidateSessionLists();
    };

    const invalidateSessionLists = () =>
        Promise.all([
            queryClient.invalidateQueries({ queryKey: CONVERSATION_PROJECTS_QUERY_KEY }),
            queryClient.invalidateQueries({ queryKey: CONVERSATION_SESSIONS_QUERY_KEY }),
            queryClient.invalidateQueries({ queryKey: CONVERSATION_SUMMARY_QUERY_KEY }),
            queryClient.invalidateQueries({ queryKey: DANS_AGENT_SESSIONS_KEY }),
            queryClient.invalidateQueries({ queryKey: DANS_AGENT_SESSION_SUMMARY_KEY }),
        ]);

    const setSubmissionPhase = (key: string, phase: ConversationSubmissionPhase | undefined) => {
        setSubmissionPhases((current) => {
            const next = { ...current };

            if (phase) {
                next[key] = phase;
            } else {
                delete next[key];
            }

            return next;
        });
    };

    watchRunRef.current = watchRun;
    refreshSessionRef.current = refreshSession;

    const deleteMessage = async (messageId: string): Promise<void> => {
        if (!activeSessionId) {
            throw new Error("会话尚未创建。");
        }

        await deleteConversationMessage(activeSessionId, messageId);
        refreshSession(activeSessionId);
    };

    return {
        activePhase,
        activeSession: activeSessionQuery.data,
        activeSessionError: activeSessionQuery.error,
        activeSessionId,
        composerVariant,
        decideApproval,
        deleteMessage,
        hasOlder: Boolean(messagesQuery.hasNextPage),
        generationTasks,
        isFetchingOlder: messagesQuery.isFetchingNextPage,
        isLoadingMessages: loadingSession || (Boolean(activeSessionId) && messagesQuery.isPending),
        loadOlder,
        messages,
        messagesError: messagesQuery.error,
        latestActivity,
        reloadMessages: retryMessages,
        running,
        selectSession,
        send,
        startGeneration,
        stop,
        submissionError: activeSubmissionError,
        submissionLabel: phaseLabel(activePhase),
    };
}

export type ConversationController = ReturnType<typeof useConversationController>;

function conversationMessagesQueryOptions(sessionId: string) {
    return infiniteQueryOptions({
        queryFn: ({ pageParam }) =>
            listConversationMessages(sessionId, {
                before: pageParam,
                limit: CONVERSATION_MESSAGE_PAGE_SIZE,
            }),
        getNextPageParam: (lastPage) => lastPage.nextCursor ?? undefined,
        initialPageParam: undefined as string | undefined,
        queryKey: conversationMessagesQueryKey(sessionId),
        staleTime: CONVERSATION_MESSAGES_STALE_TIME,
    });
}

function normalizeMessages(newestFirst: AgentMessage[]): AgentMessage[] {
    const seen = new Set<string>();
    const chronological = [...newestFirst].reverse();

    return chronological.filter((message) => {
        if (!message.id || seen.has(message.id)) {
            return false;
        }

        seen.add(message.id);
        return true;
    });
}

function latestConversationActivity(messages: ConversationTimelineMessage[]): ActivityContent | undefined {
    for (let messageIndex = messages.length - 1; messageIndex >= 0; messageIndex -= 1) {
        const contents = messages[messageIndex].contents;

        for (let contentIndex = contents.length - 1; contentIndex >= 0; contentIndex -= 1) {
            const content = contents[contentIndex];

            if (content.type === "activity") {
                return content;
            }
        }
    }

    return undefined;
}

function isActiveRun(run: ConversationLiveRun | undefined): boolean {
    return run?.status === "pending" || run?.status === "streaming";
}

function isTerminalRunStatus(status: string | undefined): boolean {
    return status === "completed" || status === "failed" || status === "cancelled";
}

function isFatalStreamError(error: unknown): error is ConversationStreamError {
    return error instanceof ConversationStreamError && error.status >= 400 && error.status < 500;
}

function phaseLabel(phase: ConversationSubmissionPhase | undefined): string | undefined {
    switch (phase) {
        case "creating":
            return "正在创建会话...";
        case "uploading":
            return "正在上传附件...";
        case "starting":
            return "正在启动运行...";
        default:
            return undefined;
    }
}

function unique(values: string[]): string[] {
    return [...new Set(values.filter(Boolean))];
}

function delay(milliseconds: number): Promise<void> {
    return new Promise((resolve) => {
        setTimeout(resolve, milliseconds);
    });
}
