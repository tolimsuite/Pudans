"use client";

import { useMemo, useState } from "react";

import { usePathname, useSearchParams } from "next/navigation";

import { config } from "@fortawesome/fontawesome-svg-core";
import { faFolder } from "@fortawesome/free-regular-svg-icons";
import { faEllipsis, faPlus } from "@fortawesome/free-solid-svg-icons";
import { FontAwesomeIcon } from "@fortawesome/react-fontawesome";
import { GraphicDesignTwo } from "@icon-park/react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { LayoutGridCirclesIcon, SparklesIcon } from "lucide-react";
import {
    ChartBubbleIcon,
    ChatBubbleHistoryIcon,
    ChatIcon,
    CheckRectangleIcon,
    CloseIcon,
    DeleteIcon,
    Edit1Icon,
    ExploreIcon,
    FileSettingIcon,
    LightbulbIcon,
    MoreIcon,
    PinFilledIcon,
    PinIcon,
    ServerIcon,
    ShareIcon,
    SoundIcon,
    TerminalIcon,
    VideoIcon,
} from "tdesign-icons-react";
import { Button, Checkbox, Drawer, Dropdown, type DropdownOption, Input, Menu, Skeleton, Tag } from "tdesign-react";

import type { AppShellSidebarProps } from "@/components/layouts";
import { SIDE_NAVIGATION_ID } from "@/components/layouts/app-shell-types";
import { GlobalDialog, confirmGlobalDialog } from "@/components/ui";
import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { consoleErrorMessage } from "@/modules/_workspace/_console/composables/_errors";
import {
    INDEX_ACTIVE_SESSION_PARAM,
    INDEX_LEGACY_PAGE_PARAM,
    INDEX_NAV_GROUP,
    INDEX_PAGE_KEYS,
    INDEX_SESSION_PARAM,
    indexPageHref,
    isIndexPageKey,
    resolveIndexPage,
} from "@/routes/(_workspace)/(_index)/paths";

import {
    CONVERSATION_PROJECTS_QUERY_KEY,
    CONVERSATION_SESSIONS_QUERY_KEY,
    CONVERSATION_SUMMARY_QUERY_KEY,
    type ConversationProject,
    type ConversationSession,
    conversationSessionQueryKey,
    deleteConversationSessionWithCache,
    deleteConversationSessions,
    getMyConversationSummary,
    listMyConversationProjects,
    listMyConversationSessions,
    removeConversationSessionsWithCache,
    renameConversationSession,
    setConversationSessionPinned,
} from "../composables/_conversation";
import { ShareDialog } from "../modules/create/components/share-dialog";
import { groupConversationSessions, sortConversationSessions } from "./conversation/conversation-history";
import { ConversationProjectDialog } from "./conversation/conversation-project-dialog";
import { conversationSidebarTime } from "./conversation/conversation-utils";

config.autoAddCss = false;

const { MenuItem, SubMenu } = Menu;
const SIDEBAR_WIDTH = "232px";
const SIDEBAR_COLLAPSED_WIDTH = "48px";
const SESSION_TITLE_MAX_LENGTH = 512;

export function IndexSidebar({ collapsed, isDark, onNavigate }: AppShellSidebarProps) {
    const queryClient = useQueryClient();
    const prompt = useMessagePrompt();
    const pathname = usePathname();
    const searchParams = useSearchParams();
    const activePage = resolveIndexPage(
        pathname,
        searchParams.get(INDEX_NAV_GROUP),
        searchParams.get(INDEX_LEGACY_PAGE_PARAM),
    );
    const openSessionIds = activePage === INDEX_PAGE_KEYS.conversation ? searchParams.getAll(INDEX_SESSION_PARAM) : [];
    const requestedActiveSessionId = searchParams.get(INDEX_ACTIVE_SESSION_PARAM);
    const activeSessionId =
        requestedActiveSessionId &&
        (activePage !== INDEX_PAGE_KEYS.conversation || openSessionIds.includes(requestedActiveSessionId))
            ? requestedActiveSessionId
            : openSessionIds[0];
    const sessionsQuery = useQuery({
        queryFn: () => listMyConversationSessions(100),
        queryKey: CONVERSATION_SESSIONS_QUERY_KEY,
    });
    const summaryQuery = useQuery({
        queryFn: getMyConversationSummary,
        queryKey: CONVERSATION_SUMMARY_QUERY_KEY,
    });
    const projectsQuery = useQuery({
        queryFn: () => listMyConversationProjects(100),
        queryKey: CONVERSATION_PROJECTS_QUERY_KEY,
    });
    // 会话按绑定项目分组，未绑定项目的回落到时间分组。
    const conversationGroups = useMemo(
        () => groupConversationSessions(sessionsQuery.data ?? [], projectsQuery.data ?? []),
        [projectsQuery.data, sessionsQuery.data],
    );
    const sessions = useMemo(() => conversationGroups.flatMap((group) => group.sessions), [conversationGroups]);
    const sessionCount = summaryQuery.data?.total ?? sessions.length;
    const [historyOpen, setHistoryOpen] = useState(false);
    const [isMultiSelectMode, setIsMultiSelectMode] = useState(false);
    const [selectedSessionIds, setSelectedSessionIds] = useState<Set<string>>(() => new Set());
    const [renameTargetId, setRenameTargetId] = useState<string | null>(null);
    const [renameValue, setRenameValue] = useState("");
    const [renameError, setRenameError] = useState<string | null>(null);
    const [renamePending, setRenamePending] = useState(false);
    const [batchPending, setBatchPending] = useState(false);
    const [batchPinPending, setBatchPinPending] = useState(false);
    const [pendingSessionId, setPendingSessionId] = useState<string | null>(null);
    const [openMenuSessionId, setOpenMenuSessionId] = useState<string | null>(null);
    const [projectDialogOpen, setProjectDialogOpen] = useState(false);
    const [shareTarget, setShareTarget] = useState<ConversationSession | null>(null);
    const allSessionsSelected = sessions.length > 0 && sessions.every((session) => selectedSessionIds.has(session.id));
    const selectedSessionCount = selectedSessionIds.size;
    const selectedSessions = sessions.filter((session) => selectedSessionIds.has(session.id));
    const selectedAllPinned =
        selectedSessions.length > 0 && selectedSessions.every((session) => Boolean(session.pinnedAt));
    const batchBusy = batchPending || batchPinPending;
    const loading = sessionsQuery.isPending;
    const loadError = sessionsQuery.error;

    const openConversation = (sessionId?: string) => {
        setHistoryOpen(false);
        const targetSessionId =
            sessionId ?? (activePage === INDEX_PAGE_KEYS.conversation ? activeSessionId : undefined);

        onNavigate(
            indexPageHref(
                INDEX_PAGE_KEYS.conversation,
                targetSessionId ? [targetSessionId] : [],
                undefined,
                targetSessionId,
            ),
        );
    };

    const openCreatedProjectSession = (_project: ConversationProject, session: ConversationSession) => {
        setProjectDialogOpen(false);
        onNavigate(indexPageHref(INDEX_PAGE_KEYS.conversation, [session.id], undefined, session.id));
    };

    const updateSessionCache = (updated: ConversationSession, reorder: boolean) => {
        queryClient.setQueryData<ConversationSession[]>(CONVERSATION_SESSIONS_QUERY_KEY, (current) => {
            if (!current) {
                return current;
            }

            const next = current.map((session) => (session.id === updated.id ? { ...session, ...updated } : session));

            return reorder ? sortConversationSessions(next) : next;
        });
        queryClient.setQueryData<ConversationSession>(conversationSessionQueryKey(updated.id), (current) =>
            current ? { ...current, ...updated } : current,
        );
    };

    const navigateAfterSessionRemoval = (sessionIds: readonly string[]) => {
        const removedIds = new Set(sessionIds);

        if (activeSessionId && removedIds.has(activeSessionId)) {
            setHistoryOpen(false);
            onNavigate(indexPageHref(INDEX_PAGE_KEYS.dans));
        }
    };

    const beginMultiSelect = () => {
        setIsMultiSelectMode(true);
        setSelectedSessionIds(new Set());
        setOpenMenuSessionId(null);
    };

    const endMultiSelect = () => {
        setIsMultiSelectMode(false);
        setSelectedSessionIds(new Set());
        setOpenMenuSessionId(null);
    };

    const toggleSessionSelection = (sessionId: string) => {
        setSelectedSessionIds((current) => {
            const next = new Set(current);

            if (next.has(sessionId)) {
                next.delete(sessionId);
            } else {
                next.add(sessionId);
            }

            return next;
        });
    };

    const selectAllSessions = () => {
        setSelectedSessionIds(new Set(sessions.map((session) => session.id)));
    };

    const clearSessionSelection = () => {
        setSelectedSessionIds(new Set());
    };

    const openRenameDialog = (session: ConversationSession) => {
        const title = session.title?.trim() || "未命名会话";

        setRenameTargetId(session.id);
        setRenameValue(title);
        setRenameError(null);
    };

    const closeRenameDialog = () => {
        if (renamePending) {
            return;
        }

        setRenameTargetId(null);
        setRenameError(null);
    };

    const submitRename = async () => {
        if (!renameTargetId || renamePending) {
            return;
        }

        const title = renameValue.trim();

        if (!title) {
            setRenameError("会话名称不能为空。");
            return;
        }
        if (title.length > SESSION_TITLE_MAX_LENGTH) {
            setRenameError(`会话名称不能超过 ${SESSION_TITLE_MAX_LENGTH} 个字符。`);
            return;
        }

        setRenamePending(true);
        setRenameError(null);
        try {
            const updated = await renameConversationSession(renameTargetId, title);

            updateSessionCache(updated, false);
            setRenameTargetId(null);
            prompt.success({ content: "会话名称已更新。" });
        } catch (error) {
            prompt.error({ content: consoleErrorMessage(error, "重命名失败，请稍后重试。") });
        } finally {
            setRenamePending(false);
        }
    };

    const togglePinnedSession = async (session: ConversationSession) => {
        if (pendingSessionId) {
            return;
        }

        const pinned = !session.pinnedAt;

        setPendingSessionId(session.id);
        try {
            const updated = await setConversationSessionPinned(session.id, pinned);

            updateSessionCache(updated, true);
            await queryClient.invalidateQueries({ queryKey: CONVERSATION_SESSIONS_QUERY_KEY });
            prompt.success({ content: pinned ? "会话已置顶。" : "已取消置顶。" });
        } catch (error) {
            prompt.error({
                content: consoleErrorMessage(error, pinned ? "置顶失败，请稍后重试。" : "取消置顶失败，请稍后重试。"),
            });
        } finally {
            setPendingSessionId(null);
        }
    };

    const deleteSession = async (session: ConversationSession) => {
        if (pendingSessionId) {
            return;
        }

        setPendingSessionId(session.id);
        try {
            await deleteConversationSessionWithCache(queryClient, session.id);
            navigateAfterSessionRemoval([session.id]);
            prompt.success({ content: "会话已删除。" });
        } catch (error) {
            prompt.error({ content: consoleErrorMessage(error, "删除会话失败，请稍后重试。") });
        } finally {
            setPendingSessionId(null);
        }
    };

    const confirmDeleteSession = (session: ConversationSession) => {
        confirmGlobalDialog({
            confirmText: "删除",
            content: "确定要删除该会话吗？删除后不可恢复。",
            danger: true,
            onConfirm: () => void deleteSession(session),
            title: "删除会话",
        });
    };

    const deleteSelectedSessions = async () => {
        const sessionIds = [...selectedSessionIds];

        if (sessionIds.length === 0 || batchBusy) {
            return;
        }

        setBatchPending(true);
        try {
            const result = await deleteConversationSessions(sessionIds);
            const deletedIds = result.items.filter((item) => item.deleted).map((item) => item.sessionId);
            const deletedIdSet = new Set(deletedIds);
            const failedIds = sessionIds.filter((sessionId) => !deletedIdSet.has(sessionId));

            if (deletedIds.length > 0) {
                await removeConversationSessionsWithCache(queryClient, deletedIds);
                navigateAfterSessionRemoval(deletedIds);
            }
            if (failedIds.length > 0) {
                setSelectedSessionIds(new Set(failedIds));
                const failure = result.items.find((item) => !item.deleted)?.message?.trim();

                prompt.warning({
                    content: `已删除 ${deletedIds.length} 个会话，${failedIds.length} 个未删除${
                        failure ? `：${failure}` : "。"
                    }`,
                });
            } else {
                setSelectedSessionIds(new Set());
                setIsMultiSelectMode(false);
                prompt.success({ content: `已删除 ${deletedIds.length} 个会话。` });
            }
        } catch (error) {
            prompt.error({ content: consoleErrorMessage(error, "批量删除失败，请稍后重试。") });
        } finally {
            setBatchPending(false);
        }
    };

    const confirmBatchDelete = () => {
        if (selectedSessionIds.size === 0 || batchBusy) {
            return;
        }

        confirmGlobalDialog({
            confirmText: "批量删除",
            content: `确定要删除这 ${selectedSessionIds.size} 个会话吗？删除后不可恢复。`,
            danger: true,
            onConfirm: () => void deleteSelectedSessions(),
            title: "批量删除会话",
        });
    };

    const toggleSelectedPinned = async () => {
        const targets = selectedSessions;

        if (targets.length === 0 || batchBusy) {
            return;
        }

        const pinned = !targets.every((session) => Boolean(session.pinnedAt));

        setBatchPinPending(true);
        try {
            const results = await Promise.allSettled(
                targets.map((session) => setConversationSessionPinned(session.id, pinned)),
            );
            const failedIds: string[] = [];
            let updatedCount = 0;

            results.forEach((result, index) => {
                if (result.status === "fulfilled") {
                    updatedCount += 1;
                    updateSessionCache(result.value, false);
                } else {
                    failedIds.push(targets[index].id);
                }
            });

            await queryClient.invalidateQueries({ queryKey: CONVERSATION_SESSIONS_QUERY_KEY });
            if (updatedCount > 0) {
                prompt.success({ content: `已${pinned ? "置顶" : "取消置顶"} ${updatedCount} 个会话。` });
            }
            if (failedIds.length > 0) {
                setSelectedSessionIds(new Set(failedIds));
                prompt.warning({ content: `${failedIds.length} 个会话未更新，请稍后重试。` });
            }
        } catch (error) {
            prompt.error({ content: consoleErrorMessage(error, "批量置顶失败，请稍后重试。") });
        } finally {
            setBatchPinPending(false);
        }
    };

    const handleSessionAction = (session: ConversationSession, item: DropdownOption) => {
        const action = String(item.value);

        if (action === "rename") {
            openRenameDialog(session);
        } else if (action === "pin") {
            void togglePinnedSession(session);
        } else if (action === "share") {
            setShareTarget(session);
        } else if (action === "multi") {
            beginMultiSelect();
        } else if (action === "delete") {
            confirmDeleteSession(session);
        }
    };

    const renderSession = (session: ConversationSession) => {
        const active = activeSessionId === session.id;
        const pinned = Boolean(session.pinnedAt);
        const selected = selectedSessionIds.has(session.id);
        const title = session.title?.trim() || "未命名会话";
        const menuOptions: DropdownOption[] = [
            {
                content: "重命名",
                prefixIcon: <Edit1Icon />,
                value: "rename",
            },
            {
                content: pinned ? "取消置顶" : "置顶",
                prefixIcon: pinned ? <PinFilledIcon /> : <PinIcon />,
                value: "pin",
            },
            {
                content: "分享",
                prefixIcon: <ShareIcon />,
                value: "share",
            },
            {
                content: "多选",
                prefixIcon: <CheckRectangleIcon />,
                value: "multi",
            },
            { divider: true, value: "session-divider" },
            {
                content: "删除",
                prefixIcon: <DeleteIcon />,
                theme: "error",
                value: "delete",
            },
        ];

        return (
            <div
                className={`index-sidebar__conversation-item ${
                    active ? "index-sidebar__conversation-item--active" : ""
                } ${pinned ? "index-sidebar__conversation-item--pinned" : ""} ${
                    openMenuSessionId === session.id ? "index-sidebar__conversation-item--menu-open" : ""
                } ${isMultiSelectMode ? "index-sidebar__conversation-item--multi" : ""}`}
                key={session.id}
            >
                {isMultiSelectMode ? (
                    <Checkbox
                        aria-label={`${selected ? "取消选择" : "选择"}${title}`}
                        checked={selected}
                        className="index-sidebar__conversation-checkbox"
                        onChange={() => toggleSessionSelection(session.id)}
                    />
                ) : null}
                <button
                    aria-current={!isMultiSelectMode && active ? "page" : undefined}
                    aria-pressed={isMultiSelectMode ? selected : undefined}
                    className="index-sidebar__conversation-main"
                    onClick={() => {
                        if (isMultiSelectMode) {
                            toggleSessionSelection(session.id);
                        } else {
                            openConversation(session.id);
                        }
                    }}
                    title={title}
                    type="button"
                >
                    <span className="index-sidebar__conversation-title">
                        {pinned ? (
                            <PinFilledIcon aria-label="已置顶" className="index-sidebar__conversation-pin" size={12} />
                        ) : null}
                        <span className="index-sidebar__conversation-title-text">{title}</span>
                        {session.lastRunStatus === "failed" ? (
                            <Tag
                                className="index-sidebar__conversation-badge"
                                size="small"
                                theme="danger"
                                variant="light"
                            >
                                生成失败
                            </Tag>
                        ) : null}
                    </span>
                    <span className="index-sidebar__conversation-meta">
                        {conversationSidebarTime(session.lastMessageAt ?? session.updatedAt)}
                    </span>
                </button>
                {isMultiSelectMode ? null : (
                    <span className="index-sidebar__conversation-menu">
                        <Dropdown
                            disabled={pendingSessionId === session.id}
                            maxColumnWidth={160}
                            minColumnWidth={148}
                            onClick={(item) => handleSessionAction(session, item)}
                            options={menuOptions}
                            placement="bottom-right"
                            popupProps={{
                                attach: "body",
                                overlayClassName: "index-sidebar__session-menu-popup",
                                onVisibleChange: (visible) => {
                                    setOpenMenuSessionId((current) => {
                                        if (visible) {
                                            return session.id;
                                        }

                                        return current === session.id ? null : current;
                                    });
                                },
                            }}
                            trigger="click"
                        >
                            <Button
                                aria-haspopup="menu"
                                aria-label={`${title} 的操作菜单`}
                                icon={<MoreIcon />}
                                shape="circle"
                                size="small"
                                variant="text"
                            />
                        </Dropdown>
                    </span>
                )}
            </div>
        );
    };

    const conversationPanel = (
        <>
            {isMultiSelectMode ? (
                <div aria-label="会话批量操作" className="index-sidebar__selection-header" role="toolbar">
                    <div className="index-sidebar__selection-summary">
                        <CheckRectangleIcon size={16} />
                        <span>
                            已选 {selectedSessionCount} / {sessions.length}
                        </span>
                    </div>
                    <button
                        aria-label="退出多选"
                        className="index-sidebar__selection-close"
                        disabled={batchBusy}
                        onClick={endMultiSelect}
                        title="退出多选"
                        type="button"
                    >
                        <CloseIcon size={16} />
                    </button>
                    <div className="index-sidebar__selection-actions">
                        <Button
                            disabled={allSessionsSelected || batchBusy || sessions.length === 0}
                            onClick={selectAllSessions}
                            size="small"
                            variant="text"
                        >
                            全选
                        </Button>
                        <Button
                            disabled={selectedSessionCount === 0 || batchBusy}
                            onClick={clearSessionSelection}
                            size="small"
                            variant="text"
                        >
                            取消全选
                        </Button>
                        <Button
                            disabled={selectedSessionCount === 0 || batchBusy}
                            icon={selectedAllPinned ? <PinFilledIcon /> : <PinIcon />}
                            loading={batchPinPending}
                            onClick={() => void toggleSelectedPinned()}
                            size="small"
                            variant="outline"
                        >
                            {selectedAllPinned ? "取消置顶" : "批量置顶"}
                        </Button>
                        <Button
                            disabled={selectedSessionCount === 0 || batchBusy}
                            icon={<DeleteIcon />}
                            loading={batchPending}
                            onClick={confirmBatchDelete}
                            size="small"
                            theme="danger"
                            variant="outline"
                        >
                            批量删除
                        </Button>
                    </div>
                </div>
            ) : (
                <div className="flex items-center justify-between gap-2 px-2">
                    <div className="flex min-w-0 items-center gap-2">
                        <button
                            aria-label="打开会话页"
                            className={`flex items-center gap-2 text-xs font-semibold ${
                                activePage === INDEX_PAGE_KEYS.conversation
                                    ? "text-[var(--td-brand-color)]"
                                    : "text-[var(--td-text-color-secondary)]"
                            }`}
                            onClick={() => openConversation()}
                            type="button"
                        >
                            <ChatIcon size={16} />
                            对话
                        </button>
                        <span className="text-xs text-[var(--td-text-color-placeholder)]">
                            {summaryQuery.isPending ? "…" : sessionCount}
                        </span>
                    </div>
                    <Dropdown
                        maxColumnWidth={160}
                        minColumnWidth={140}
                        onClick={(item) => {
                            if (item.value === "project") {
                                setHistoryOpen(false);
                                setProjectDialogOpen(true);
                                return;
                            }

                            setHistoryOpen(false);
                            onNavigate(indexPageHref(INDEX_PAGE_KEYS.dans));
                        }}
                        options={[
                            { content: "新建会话", value: "session" },
                            { content: "新建项目", value: "project" },
                        ]}
                        placement="bottom-right"
                        popupProps={{
                            attach: "body",
                            overlayClassName: "index-sidebar__session-menu-popup",
                        }}
                        trigger="click"
                    >
                        <button
                            aria-label="新建"
                            className="index-sidebar__conversation-add"
                            title="新建"
                            type="button"
                        >
                            <FontAwesomeIcon icon={faPlus} />
                        </button>
                    </Dropdown>
                </div>
            )}
            <div className="index-sidebar__conversation-scroll">
                {loading ? (
                    <div className="index-sidebar__conversation-list" aria-label="正在加载会话">
                        {[0, 1, 2].map((index) => (
                            <Skeleton key={index} animation="gradient" theme="text" />
                        ))}
                    </div>
                ) : (
                    <>
                        {loadError ? (
                            <div className="index-sidebar__conversation-error">
                                <span>{consoleErrorMessage(loadError)}</span>
                                <Button
                                    onClick={() => {
                                        void sessionsQuery.refetch();
                                    }}
                                    size="small"
                                    variant="text"
                                >
                                    重试
                                </Button>
                            </div>
                        ) : null}
                        {sessions.length === 0 ? (
                            loadError ? null : (
                                <div className="index-sidebar__conversation-empty">
                                    <ChatBubbleHistoryIcon
                                        className="text-[var(--td-text-color-placeholder)]"
                                        size={24}
                                    />
                                    <span className="mt-2 block text-sm text-[var(--td-text-color-secondary)]">
                                        暂无对话
                                    </span>
                                    <span className="mt-1 block text-xs text-[var(--td-text-color-placeholder)]">
                                        开始 AI 对话后会显示在这里
                                    </span>
                                </div>
                            )
                        ) : (
                            <div className="index-sidebar__conversation-list">
                                {conversationGroups.map((group) => (
                                    <section
                                        aria-label={group.label}
                                        className="index-sidebar__conversation-group"
                                        key={group.key}
                                    >
                                        <span
                                            className={`index-sidebar__conversation-section-label ${
                                                group.key === "pinned"
                                                    ? "index-sidebar__conversation-section-label--with-icon"
                                                    : ""
                                            }`}
                                        >
                                            {group.key === "pinned" ? <PinFilledIcon size={12} /> : null}
                                            {group.label}
                                        </span>
                                        {group.sessions.map(renderSession)}
                                    </section>
                                ))}
                            </div>
                        )}
                    </>
                )}
            </div>
        </>
    );

    return (
        <aside
            className="app-shell__aside index-sidebar"
            data-collapsed={collapsed ? "true" : "false"}
            id={SIDE_NAVIGATION_ID}
            style={{ width: collapsed ? SIDEBAR_COLLAPSED_WIDTH : SIDEBAR_WIDTH }}
        >
            <div className="index-sidebar__layout">
                <nav aria-label="DANS 导航" className="index-sidebar__navigation">
                    <Menu
                        collapsed={collapsed}
                        defaultExpanded={["more"]}
                        onChange={(value) => {
                            const page = String(value);

                            if (isIndexPageKey(page)) {
                                onNavigate(indexPageHref(page));
                            }
                        }}
                        theme={isDark ? "dark" : "light"}
                        value={activePage === INDEX_PAGE_KEYS.dans && activeSessionId ? "" : activePage}
                        width={[SIDEBAR_WIDTH, SIDEBAR_COLLAPSED_WIDTH]}
                    >
                        <MenuItem icon={<SparklesIcon className="t-icon" />} value={INDEX_PAGE_KEYS.create}>
                            创作
                        </MenuItem>
                        <MenuItem icon={<ExploreIcon />} value={INDEX_PAGE_KEYS.explore}>
                            探索
                        </MenuItem>
                        <MenuItem icon={<GraphicDesignTwo className="t-icon" size={20} />} value={INDEX_PAGE_KEYS.dans}>
                            DANS
                        </MenuItem>
                        <MenuItem icon={<LayoutGridCirclesIcon className="t-icon" />} value={INDEX_PAGE_KEYS.aiTools}>
                            AI 工具
                        </MenuItem>
                        <MenuItem
                            icon={<FontAwesomeIcon className="t-icon" icon={faFolder} />}
                            value={INDEX_PAGE_KEYS.assets}
                        >
                            资产和主体
                        </MenuItem>
                        <SubMenu
                            icon={<FontAwesomeIcon className="t-icon" icon={faEllipsis} />}
                            title="更多"
                            value="more"
                        >
                            <MenuItem icon={<LightbulbIcon />} value={INDEX_PAGE_KEYS.deepUnderstanding}>
                                深度理解
                            </MenuItem>
                            <MenuItem icon={<ChartBubbleIcon />} value={INDEX_PAGE_KEYS.modelPlaza}>
                                模型广场
                            </MenuItem>
                            <MenuItem icon={<FileSettingIcon />} value={INDEX_PAGE_KEYS.capabilities}>
                                能力目录
                            </MenuItem>
                            <MenuItem icon={<SoundIcon />} value={INDEX_PAGE_KEYS.voiceLibrary}>
                                音色库
                            </MenuItem>
                            <MenuItem icon={<VideoIcon />} value={INDEX_PAGE_KEYS.generationTasks}>
                                生成任务
                            </MenuItem>
                            <MenuItem icon={<TerminalIcon />} value={INDEX_PAGE_KEYS.agentSessions}>
                                Agent 会话
                            </MenuItem>
                            <MenuItem icon={<ServerIcon />} value={INDEX_PAGE_KEYS.agentSandboxes}>
                                Agent 沙箱
                            </MenuItem>
                        </SubMenu>
                    </Menu>
                </nav>

                {collapsed ? (
                    <div className="index-sidebar__rail">
                        <button
                            aria-label="打开对话历史"
                            className="index-sidebar__rail-button"
                            onClick={() => setHistoryOpen(true)}
                            title="对话历史"
                            type="button"
                        >
                            <ChatBubbleHistoryIcon size={20} />
                        </button>
                    </div>
                ) : (
                    <section aria-label="对话管理" className="index-sidebar__conversations">
                        {conversationPanel}
                    </section>
                )}
            </div>
            <Drawer
                footer={false}
                header="对话"
                onClose={() => setHistoryOpen(false)}
                placement="left"
                size="280px"
                visible={historyOpen}
            >
                <div className="index-sidebar__drawer">{conversationPanel}</div>
            </Drawer>
            {renameTargetId ? (
                <GlobalDialog
                    confirmLoading={renamePending}
                    confirmText="保存"
                    onClose={closeRenameDialog}
                    onConfirm={() => void submitRename()}
                    open
                    title="重命名会话"
                    width={460}
                >
                    <div className="index-sidebar__rename-dialog">
                        <p>修改后的名称仅影响对话历史中的显示。</p>
                        <label className="index-sidebar__rename-field">
                            <span>会话名称</span>
                            <Input
                                autofocus
                                maxlength={SESSION_TITLE_MAX_LENGTH}
                                onChange={(value) => {
                                    setRenameValue(String(value));
                                    setRenameError(null);
                                }}
                                placeholder="请输入会话名称"
                                value={renameValue}
                            />
                        </label>
                        {renameError ? (
                            <p className="index-sidebar__rename-error" role="alert">
                                {renameError}
                            </p>
                        ) : null}
                    </div>
                </GlobalDialog>
            ) : null}
            <ConversationProjectDialog
                key={projectDialogOpen ? "open" : "closed"}
                onClose={() => setProjectDialogOpen(false)}
                onCreated={openCreatedProjectSession}
                open={projectDialogOpen}
            />
            {shareTarget ? (
                <ShareDialog
                    onClose={() => setShareTarget(null)}
                    resourceId={shareTarget.id}
                    resourceType="agent-session"
                    title={shareTarget.title?.trim() || "未命名会话"}
                />
            ) : null}
        </aside>
    );
}
