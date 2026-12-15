"use client";

import { useState } from "react";

import type { ActivityContent } from "@tdesign-react/chat";
import { ShareIcon } from "tdesign-icons-react";
import { Button, MessagePlugin } from "tdesign-react";

import { confirmGlobalDialog } from "@/components/ui/global-dialog";
import { consoleErrorMessage } from "@/modules/_workspace/_console/composables/_errors";
import { useConsoleSession } from "@/modules/_workspace/_console/composables/_session";

import type { ConversationController } from "../../composables/_conversation-controller";
import { ShareDialog } from "../../modules/create/components/share-dialog";
import { AiChatComposer } from "../ai-chat-composer";
import type { AiChatComposerRequest } from "../ai-chat-composer/chat-input-types";
import { ConversationActivityPanel } from "./conversation-activity-panel";
import { ConversationContextIndicator } from "./conversation-context-indicator";
import { ConversationHistoryMenu } from "./conversation-history-menu";
import { ConversationThread } from "./conversation-thread";
import styles from "./conversation.module.css";

type ConversationShellProps = {
    controller: ConversationController;
};

export function ConversationShell({ controller }: ConversationShellProps) {
    const sessionQuery = useConsoleSession();
    // 运行记录保留工作态，从历史入口恢复旧会话时仍显示工作工具栏。
    const composerVariant = controller.composerVariant;
    const viewerName = sessionQuery.data?.username || sessionQuery.data?.displayName || "当前用户";
    const [selectedActivity, setSelectedActivity] = useState<{
        content: ActivityContent;
        sessionId: string | null;
    } | null>(null);
    const [dismissedActivity, setDismissedActivity] = useState<string | null>(null);
    const [shareOpen, setShareOpen] = useState(false);
    const latestActivity = controller.latestActivity;
    const activityKey = latestActivity ? activityIdentity(latestActivity) : null;
    const manuallySelectedActivity =
        selectedActivity?.sessionId === controller.activeSessionId ? selectedActivity.content : null;
    const activity =
        manuallySelectedActivity ?? (latestActivity && activityKey !== dismissedActivity ? latestActivity : null);
    const messagesError =
        controller.messages.length === 0 ? (controller.messagesError ?? controller.activeSessionError) : undefined;
    const activeTitle =
        controller.activeSession?.title?.trim() || (controller.activeSessionId ? "未命名会话" : "新对话");

    const sendPrompt = (prompt: string) => {
        void controller.send({ files: [], prompt }).catch((error: unknown) => {
            MessagePlugin.error(consoleErrorMessage(error, error instanceof Error ? error.message : "消息发送失败。"));
        });
    };

    const requestDeleteMessage = (messageId: string) => {
        confirmGlobalDialog({
            confirmText: "删除",
            content: "删除后该消息会从会话记录中移除，操作不可恢复。",
            danger: true,
            onConfirm: () => {
                void controller.deleteMessage(messageId).catch((error: unknown) => {
                    MessagePlugin.error(
                        consoleErrorMessage(error, error instanceof Error ? error.message : "删除消息失败。"),
                    );
                });
            },
            title: "删除消息",
        });
    };

    const submitComposer = async (request: AiChatComposerRequest) => {
        try {
            if (request.capsule && request.capsule.kind !== "skill") {
                await controller.startGeneration(request);
                return;
            }

            await controller.send({
                answerMode: request.answerMode ?? composerVariant,
                files: request.files,
                modelId: request.modelId,
                prompt: request.prompt,
                reasoning: request.reasoning,
                skillId: request.skillId,
                toolIds: request.toolIds,
            });
        } catch (error) {
            MessagePlugin.error(
                consoleErrorMessage(error, error instanceof Error ? error.message : "提交失败，请稍后重试。"),
            );
            throw error;
        }
    };

    const decideApproval = async (approvalId: string, toolCallId: string, decision: "approve" | "reject") => {
        try {
            await controller.decideApproval(approvalId, toolCallId, decision);
        } catch (error) {
            MessagePlugin.error(consoleErrorMessage(error, error instanceof Error ? error.message : "工具审批失败。"));
        }
    };

    return (
        <section aria-labelledby="conversation-title" className={styles.page}>
            <header className={styles.header}>
                <div className={styles.headerIdentity}>
                    <ConversationHistoryMenu
                        activeSessionId={controller.activeSessionId}
                        onSelect={controller.selectSession}
                        title={activeTitle}
                    />
                </div>
                <div className={styles.headerActions}>
                    <ConversationContextIndicator
                        onCompacted={() => {
                            void controller.reloadMessages();
                        }}
                        running={controller.running}
                        sessionId={controller.activeSessionId}
                    />
                    {controller.activeSession ? (
                        <Button
                            aria-label="分享会话"
                            className={styles.shareButton}
                            icon={<ShareIcon size={18} />}
                            onClick={() => setShareOpen(true)}
                            title="分享会话"
                            variant="text"
                        />
                    ) : null}
                </div>
            </header>

            <div className={styles.body}>
                <div className={styles.main}>
                    <ConversationThread
                        activeSessionId={controller.activeSessionId}
                        errorMessage={messagesError ? consoleErrorMessage(messagesError) : undefined}
                        generationTasks={controller.generationTasks}
                        hasOlder={controller.hasOlder}
                        isFetchingOlder={controller.isFetchingOlder}
                        isLoading={controller.isLoadingMessages}
                        messages={controller.messages}
                        onApproval={decideApproval}
                        onDeleteMessage={requestDeleteMessage}
                        onLoadOlder={controller.loadOlder}
                        onOpenActivity={(content) => {
                            setDismissedActivity(null);
                            setSelectedActivity({
                                content,
                                sessionId: controller.activeSessionId,
                            });
                        }}
                        onReplay={(prompt) => {
                            void controller.send({ files: [], prompt }).catch((error: unknown) => {
                                MessagePlugin.error(
                                    consoleErrorMessage(
                                        error,
                                        error instanceof Error ? error.message : "重新生成失败。",
                                    ),
                                );
                            });
                        }}
                        onRetry={controller.reloadMessages}
                        onSendPrompt={sendPrompt}
                        sessionFailure={controller.activeSession?.lastRunStatus === "failed"}
                        submissionError={controller.submissionError}
                        viewer={{
                            avatar: sessionQuery.data?.avatar,
                            name: viewerName,
                        }}
                    />
                    <div className={styles.composerDock}>
                        <div className={styles.composerInner}>
                            <AiChatComposer
                                disabled={Boolean(controller.activePhase)}
                                initialModelId={controller.activeSession?.defaultModelId}
                                key={controller.activeSessionId ?? "draft"}
                                onSubmit={submitComposer}
                                onStop={controller.stop}
                                running={controller.running}
                                submittingLabel={controller.submissionLabel}
                                variant={composerVariant}
                            />
                            <p className={styles.disclaimer}>内容由 AI 生成，请仔细甄别</p>
                        </div>
                    </div>
                </div>
                {activity ? (
                    <ConversationActivityPanel
                        activity={activity}
                        onClose={() => {
                            setDismissedActivity(activityKey);
                            setSelectedActivity(null);
                        }}
                    />
                ) : null}
            </div>
            {shareOpen && controller.activeSessionId && controller.activeSession ? (
                <ShareDialog
                    onClose={() => setShareOpen(false)}
                    resourceId={controller.activeSessionId}
                    resourceType="agent-session"
                    title={activeTitle}
                />
            ) : null}
        </section>
    );
}

function activityIdentity(activity: ActivityContent): string {
    return `${activity.data.activityType}:${activity.data.messageId ?? "current"}`;
}
