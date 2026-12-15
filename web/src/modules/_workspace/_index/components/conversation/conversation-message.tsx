"use client";

import dynamic from "next/dynamic";

import type { ActivityContent, TdChatMessageActionHandlers } from "@tdesign-react/chat";
import { Sparkles } from "lucide-react";
import { Alert, Avatar, Loading } from "tdesign-react";

import { ConversationActivityInline } from "./conversation-activity-inline";
import { ConversationAttachments } from "./conversation-attachments";
import { ConversationContextSummary } from "./conversation-context-summary";
import { ConversationMessageActions } from "./conversation-message-actions";
import { ConversationToolCall } from "./conversation-tool-call";
import type { ConversationTimelineMessage } from "./conversation-types";
import { conversationTimeLabel, messageText } from "./conversation-utils";
import styles from "./conversation.module.css";

const ChatMessage = dynamic(() => import("@tdesign-react/chat").then((module) => module.ChatMessage), { ssr: false });

export type ConversationViewer = {
    avatar?: string;
    name: string;
};

type ConversationMessageProps = {
    canReplay: boolean;
    message: ConversationTimelineMessage;
    onApproval: (approvalId: string, toolCallId: string, decision: "approve" | "reject") => Promise<void>;
    onDelete: () => void;
    onOpenActivity: (content: ActivityContent) => void;
    onReplay: () => void;
    onSendPrompt: (prompt: string) => void;
    viewer: ConversationViewer;
};

export function ConversationMessage({
    canReplay,
    message,
    onApproval,
    onDelete,
    onOpenActivity,
    onReplay,
    onSendPrompt,
    viewer,
}: ConversationMessageProps) {
    if (message.contextSummary) {
        return <ConversationContextSummary summary={message.contextSummary} />;
    }

    const assistant = message.role === "assistant";
    const user = message.role === "user";
    const copyText = messageText(message);
    const showActions =
        Boolean(copyText) && (assistant ? message.status === "complete" || message.status === "stop" : user);
    const displayContents = message.contents;
    const streaming = message.status === "pending" || message.status === "streaming";
    const hasResponseText = message.contents.some(
        (content) => (content.type === "markdown" || content.type === "text") && content.data.trim().length > 0,
    );
    const activeToolIndex = streaming && !hasResponseText ? lastStartedToolIndex(message.contents) : -1;
    const handleActions: TdChatMessageActionHandlers = {
        searchItem: (data) => {
            if (data.content.url) {
                window.open(data.content.url, "_blank", "noopener,noreferrer");
            }
        },
        suggestion: (data) => {
            onSendPrompt(data.content.prompt || data.content.title);
        },
    };

    return (
        <div
            className={`${styles.message} ${assistant ? styles.messageAssistant : ""} ${
                user ? styles.messageUser : ""
            }`}
        >
            <ChatMessage
                actions={false}
                animation="moving"
                avatar={
                    assistant ? (
                        <Avatar
                            className={styles.assistantAvatar}
                            icon={<Sparkles size={16} />}
                            shape="circle"
                            size="small"
                        />
                    ) : user ? (
                        viewer.avatar
                    ) : undefined
                }
                chatContentProps={{
                    search: { collapsed: false, useCollapse: true },
                    suggestion: { directSend: false },
                    thinking: { animation: "moving", collapsed: true, layout: "block", maxHeight: 220 },
                }}
                content={displayContents}
                datetime={conversationTimeLabel(message.createdAt)}
                handleActions={handleActions}
                id={message.id}
                name={assistant ? "Pudans AI" : user ? viewer.name : undefined}
                placement={user ? "right" : "left"}
                role={message.role}
                status={message.status}
                variant={user ? "base" : "text"}
            >
                {assistant
                    ? message.contents.map((content, index) => {
                          if (content.type === "toolcall") {
                              if (index === activeToolIndex) {
                                  return (
                                      <div
                                          className={styles.toolLoading}
                                          key={`${message.id}-tool-${index}`}
                                          slot={`toolcall-${index}`}
                                      >
                                          <Loading
                                              size="small"
                                              text={`正在调用工具：${toolLabel(content.data.toolCallName)}...`}
                                          />
                                      </div>
                                  );
                              }

                              return (
                                  <div key={`${message.id}-tool-${index}`} slot={`toolcall-${index}`}>
                                      <ConversationToolCall content={content} onApproval={onApproval} />
                                  </div>
                              );
                          }

                          if (content.type === "activity") {
                              return (
                                  <div key={`${message.id}-activity-${index}`} slot={`activity-${index}`}>
                                      <ConversationActivityInline
                                          content={content}
                                          onOpen={() => onOpenActivity(content)}
                                      />
                                  </div>
                              );
                          }

                          return null;
                      })
                    : null}
                {showActions ? (
                    <div className={user ? styles.userMessageActions : undefined} slot="actionbar">
                        <ConversationMessageActions
                            canReplay={assistant && canReplay}
                            onDelete={assistant ? onDelete : undefined}
                            onReplay={assistant ? onReplay : undefined}
                            text={copyText}
                        />
                    </div>
                ) : null}
            </ChatMessage>
            {message.assetIds.length > 0 ? (
                <div className={`${styles.attachmentBlock} ${user ? styles.attachmentBlockUser : ""}`}>
                    <ConversationAttachments assetIds={message.assetIds} />
                </div>
            ) : null}
            {message.status === "error" && message.errorMessage ? (
                <Alert className={styles.messageAlert} message={message.errorMessage} theme="error" />
            ) : null}
            {message.notice ? <Alert className={styles.messageAlert} message={message.notice} theme="warning" /> : null}
        </div>
    );
}

const TOOL_LABELS: Record<string, string> = {
    generate_media: "生成内容",
    web_fetch: "读取网页",
    web_search: "联网搜索",
};

function toolLabel(name: string | undefined): string {
    if (!name) {
        return "工具";
    }

    return TOOL_LABELS[name] ?? name;
}

function lastStartedToolIndex(contents: ConversationTimelineMessage["contents"]): number {
    for (let index = contents.length - 1; index >= 0; index -= 1) {
        const content = contents[index];

        if (content.type !== "toolcall") {
            continue;
        }
        const ext = content.ext as { state?: string } | undefined;

        if (ext?.state === "started" || ext?.state === "approved") {
            return index;
        }
    }

    return -1;
}
