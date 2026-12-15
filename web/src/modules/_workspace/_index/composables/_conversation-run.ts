import type { AgentRun, AgentRunEvent } from "@pudans-dev/api-client";
import type { AIMessageContent, ChatMessageStatus, ToolCall } from "@tdesign-react/chat";

import type { ConversationTimelineMessage } from "../components/conversation/conversation-types";

export const EMPTY_RESPONSE_NOTICE = "模型未返回可见内容，请重试或切换模型。";

export type ConversationLiveRun = {
    answerMode: "chat" | "work";
    contents: AIMessageContent[];
    errorMessage?: string;
    id: string;
    notice?: string;
    outputMessageId?: string;
    runId: string;
    sessionId: string;
    status: ChatMessageStatus;
};

export function createConversationLiveRun(run: AgentRun): ConversationLiveRun {
    if (!run.id || !run.sessionId) {
        throw new Error("运行响应缺少会话或运行标识。");
    }

    return {
        answerMode: run.answerMode === "work" ? "work" : "chat",
        contents: [],
        id: `live-${run.id}`,
        runId: run.id,
        sessionId: run.sessionId,
        status: "pending",
    };
}

export function applyConversationRunEvent(current: ConversationLiveRun, event: AgentRunEvent): ConversationLiveRun {
    if (isTerminalConversationRunStatus(current.status)) {
        return current;
    }

    const data = eventData(event);

    switch (event.type) {
        case "run.started":
            return { ...current, status: "streaming" };
        case "message.start":
            return {
                ...current,
                contents: ensureTextBlock(current.contents, text(data.blockId)),
                status: "streaming",
            };
        case "message.delta":
            return {
                ...current,
                contents: appendText(current.contents, text(data.blockId), text(data.delta)),
                status: "streaming",
            };
        case "reasoning.delta":
            return {
                ...current,
                contents: appendThinking(current.contents, text(data.blockId), text(data.delta)),
                status: "streaming",
            };
        case "tool.start":
            return {
                ...current,
                contents: upsertToolCall(current.contents, {
                    args: text(data.input) || undefined,
                    ext: {
                        startedAt: text(data.startedAt) || undefined,
                    },
                    state: "started",
                    toolCallId: text(data.toolCallId),
                    toolCallName: text(data.toolName),
                }),
                status: "streaming",
            };
        case "tool.approval_required":
            return {
                ...current,
                contents: upsertToolCall(current.contents, approvalToolCall(data)),
                status: "streaming",
            };
        case "tool.result":
            return {
                ...current,
                contents: updateToolCall(current.contents, text(data.toolCallId), {
                    ext: {
                        error: text(data.error) || undefined,
                        durationMs: numberValue(data.durationMs),
                    },
                    result: text(data.result) || text(data.state),
                    toolCallName: text(data.toolName),
                    state: text(data.state),
                }),
                status: "streaming",
            };
        case "context.compacted":
            return current;
        case "run.completed":
            return completedConversationRun(
                current,
                completeContents(ensureCompletedText(current.contents, text(data.blockId), text(data.text))),
                text(data.messageId) || undefined,
            );
        case "run.failed":
            return applyConversationRunFailure(current, text(data.errorMessage) || "Agent 运行失败。");
        case "run.cancelled":
            return applyConversationRunCancellation(current);
        default:
            return current;
    }
}

export function applyConversationRunFailure(current: ConversationLiveRun, errorMessage: string): ConversationLiveRun {
    return {
        ...current,
        contents: interruptedContents(current.contents, "Agent 运行失败，工具调用已终止。"),
        errorMessage,
        notice: undefined,
        status: "error",
    };
}

export function applyConversationRunCancellation(current: ConversationLiveRun): ConversationLiveRun {
    return {
        ...current,
        contents: stopContents(current.contents),
        notice: undefined,
        status: "stop",
    };
}

export function applyConversationRunStatus(current: ConversationLiveRun, run: AgentRun): ConversationLiveRun {
    if (isTerminalConversationRunStatus(current.status)) {
        return current;
    }

    switch (run.status) {
        case "completed":
            return completedConversationRun(
                current,
                completeContents(current.contents),
                run.outputMessageId ?? current.outputMessageId,
            );
        case "failed":
            return applyConversationRunFailure(current, run.errorMessage || "Agent 运行失败。");
        case "cancelled":
            return applyConversationRunCancellation(current);
        default:
            return { ...current, status: "streaming" };
    }
}

export function hasVisibleConversationContent(contents: AIMessageContent[]): boolean {
    return contents.some(
        (content) => (content.type === "markdown" || content.type === "text") && content.data.trim().length > 0,
    );
}

export function withEmptyCompletionNotice(message: ConversationTimelineMessage): ConversationTimelineMessage {
    if (
        message.role !== "assistant" ||
        message.status !== "complete" ||
        message.notice ||
        hasVisibleConversationContent(message.contents)
    ) {
        return message;
    }

    return {
        ...message,
        notice: EMPTY_RESPONSE_NOTICE,
    };
}

export function isConversationRunProgressEvent(type: string | undefined): boolean {
    return Boolean(type) && type !== "ping";
}

export function isTerminalConversationRunStatus(status: ChatMessageStatus): boolean {
    return status === "complete" || status === "error" || status === "stop";
}

export function applyConversationApprovalDecision(
    current: ConversationLiveRun,
    toolCallId: string,
    decision: "approve" | "reject",
): ConversationLiveRun {
    return {
        ...current,
        contents: current.contents.map((content) =>
            content.type === "toolcall" &&
            content.data.toolCallId === toolCallId &&
            objectValue(content.ext).state === "pending"
                ? {
                      ...content,
                      ext: {
                          ...content.ext,
                          state: decision === "approve" ? "approved" : "rejected",
                      },
                  }
                : content,
        ),
    };
}

function ensureTextBlock(contents: AIMessageContent[], blockId: string): AIMessageContent[] {
    if (!blockId || contents.some((content) => content.id === blockId)) {
        return contents;
    }

    return [
        ...contents,
        {
            data: "",
            id: blockId,
            status: "streaming",
            type: "markdown",
        },
    ];
}

function appendText(contents: AIMessageContent[], blockId: string, delta: string): AIMessageContent[] {
    if (!delta) {
        return contents;
    }

    const prepared = ensureTextBlock(contents, blockId);
    const index = prepared.findIndex((content) => content.id === blockId);

    return prepared.map((content, contentIndex) =>
        contentIndex === index && content.type === "markdown"
            ? {
                  ...content,
                  data: `${content.data}${delta}`,
                  status: "streaming",
              }
            : content,
    );
}

function appendThinking(contents: AIMessageContent[], blockId: string, delta: string): AIMessageContent[] {
    if (!delta) {
        return contents;
    }

    const index = contents.findIndex((content) => content.id === blockId);

    if (index < 0) {
        return [
            ...contents,
            {
                data: { text: delta, title: "正在思考" },
                id: blockId,
                status: "streaming",
                type: "thinking",
            },
        ];
    }

    return contents.map((content, contentIndex) =>
        contentIndex === index && content.type === "thinking"
            ? {
                  ...content,
                  data: {
                      ...content.data,
                      text: `${content.data.text ?? ""}${delta}`,
                  },
                  status: "streaming",
              }
            : content,
    );
}

type ToolCallExtPatch = Record<string, string | number | undefined>;

type ToolCallInput = Partial<ToolCall> & {
    approvalId?: string;
    ext?: ToolCallExtPatch;
    state?: string;
};

function upsertToolCall(contents: AIMessageContent[], input: ToolCallInput): AIMessageContent[] {
    const toolCallId = input.toolCallId ?? "";

    if (!toolCallId) {
        return contents;
    }

    const index = contents.findIndex(
        (content) => content.type === "toolcall" && content.data.toolCallId === toolCallId,
    );
    const { approvalId, ext, state, ...toolCallInput } = input;
    const toolCall: ToolCall = {
        toolCallId,
        toolCallName: input.toolCallName ?? "",
        ...toolCallInput,
    };

    if (index < 0) {
        return [
            ...contents,
            {
                data: toolCall,
                ext: {
                    ...toolCallExt(approvalId, state),
                    ...ext,
                },
                id: `tool-${toolCallId}`,
                status: "streaming",
                type: "toolcall",
            },
        ];
    }

    return contents.map((content, contentIndex) =>
        contentIndex === index && content.type === "toolcall"
            ? {
                  ...content,
                  data: { ...content.data, ...toolCall },
                  ext: {
                      ...content.ext,
                      ...toolCallExt(approvalId, state),
                      ...ext,
                  },
                  status: "streaming",
              }
            : content,
    );
}

function updateToolCall(
    contents: AIMessageContent[],
    toolCallId: string,
    patch: Partial<ToolCall> & { ext?: ToolCallExtPatch; state?: string },
): AIMessageContent[] {
    if (!toolCallId) {
        return contents;
    }

    const { ext, state, ...toolPatch } = patch;

    return contents.map((content) =>
        content.type === "toolcall" && content.data.toolCallId === toolCallId
            ? {
                  ...content,
                  data: { ...content.data, ...toolPatch },
                  ext: {
                      ...content.ext,
                      ...(state ? { state } : {}),
                      ...ext,
                  },
                  status: "complete",
              }
            : content,
    );
}

function approvalToolCall(value: unknown): ToolCallInput {
    const data = objectValue(value);
    const toolCall = objectValue(data.toolCall);

    return {
        approvalId: text(data.approvalId),
        args: jsonValue(toolCall.input),
        state: text(toolCall.state) || "pending",
        toolCallId: text(toolCall.id),
        toolCallName: text(toolCall.name),
    };
}

function ensureCompletedText(contents: AIMessageContent[], blockId: string, fallbackText: string): AIMessageContent[] {
    if (hasVisibleConversationContent(contents) || !fallbackText.trim()) {
        return contents;
    }

    return [
        ...contents,
        {
            data: fallbackText,
            id: blockId || "completed-text",
            status: "complete",
            type: "markdown",
        },
    ];
}

function completedConversationRun(
    current: ConversationLiveRun,
    contents: AIMessageContent[],
    outputMessageId: string | undefined,
): ConversationLiveRun {
    return {
        ...current,
        contents,
        notice: hasVisibleConversationContent(contents) ? undefined : EMPTY_RESPONSE_NOTICE,
        outputMessageId: outputMessageId ?? current.outputMessageId,
        status: "complete",
    };
}

function toolCallExt(approvalId?: string, state?: string): Record<string, string> | undefined {
    const ext: Record<string, string> = {};

    if (approvalId) {
        ext.approvalId = approvalId;
    }
    if (state) {
        ext.state = state;
    }

    return Object.keys(ext).length > 0 ? ext : undefined;
}

function completeContents(contents: AIMessageContent[]): AIMessageContent[] {
    return contents
        .filter(
            (content) =>
                !((content.type === "markdown" || content.type === "text") && content.data.trim().length === 0),
        )
        .map((content) => {
            if (content.type === "thinking") {
                return {
                    ...content,
                    data: { ...content.data, title: "已完成思考" },
                    status: "complete" as const,
                };
            }
            return { ...content, status: "complete" as const };
        });
}

function stopContents(contents: AIMessageContent[]): AIMessageContent[] {
    return interruptedContents(contents, "Agent 运行已取消，工具调用已停止。");
}

function interruptedContents(contents: AIMessageContent[], toolError: string): AIMessageContent[] {
    return contents.map((content) => {
        if (content.type === "thinking") {
            return {
                ...content,
                data: { ...content.data, title: "思考已停止" },
                status: "stop" as const,
            };
        }
        if (content.type === "toolcall") {
            const ext = objectValue(content.ext);
            const state = text(ext.state);
            if (
                content.status === "complete" ||
                state === "complete" ||
                state === "denied" ||
                state === "failed" ||
                state === "rejected" ||
                state === "succeeded"
            ) {
                return content;
            }
            return {
                ...content,
                ext: {
                    ...content.ext,
                    error: text(ext.error) || toolError,
                    state: "failed",
                },
                status: "stop" as const,
            };
        }
        if (content.status === "streaming" || content.status === "pending") {
            return { ...content, status: "stop" as const };
        }
        return content;
    });
}

function eventData(event: AgentRunEvent): Record<string, unknown> {
    return objectValue(event.data);
}

function objectValue(value: unknown): Record<string, unknown> {
    return value && typeof value === "object" && !Array.isArray(value) ? (value as Record<string, unknown>) : {};
}

function text(value: unknown): string {
    return typeof value === "string" ? value : "";
}

function numberValue(value: unknown): number | undefined {
    return typeof value === "number" && Number.isFinite(value) ? value : undefined;
}

function jsonValue(value: unknown): string | undefined {
    return value === undefined ? undefined : JSON.stringify(value);
}
