import type { AgentMessage } from "@pudans-dev/api-client";
import type { AIMessageContent, ChatMessageStatus } from "@tdesign-react/chat";

export type ConversationContextSummary = {
    createdAt?: string;
    messageIds: string[];
    modelId?: string;
    text: string;
    tokensAfter: number;
    tokensBefore: number;
};

export type ConversationTimelineMessage = {
    assetIds: string[];
    contextSummary?: ConversationContextSummary;
    contents: AIMessageContent[];
    createdAt?: string;
    errorMessage?: string;
    id: string;
    notice?: string;
    outputMessageId?: string;
    persisted?: AgentMessage;
    role: "assistant" | "system" | "user";
    status: ChatMessageStatus;
};
