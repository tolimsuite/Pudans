import type { AgentMessage } from "@pudans-dev/api-client";
import type { AIMessageContent, ToolCall } from "@tdesign-react/chat";

import type { ConversationLiveRun } from "../../composables/_conversation-run";
import type { ConversationContextSummary, ConversationTimelineMessage } from "./conversation-types";

export function conversationMessageFromAgent(message: AgentMessage): ConversationTimelineMessage {
    const role = normalizeRole(message.role);
    const contextSummary = summaryContent(message.content);
    const contents = contextSummary ? [] : contentMapToContents(message.content, role);
    const toolCalls = toolCallsToContents(message.toolCalls);
    const assetIds = (message.assetIds ?? []).filter(Boolean);

    return {
        assetIds,
        contextSummary,
        contents: [...contents, ...toolCalls],
        createdAt: message.createdAt,
        id: message.id ?? crypto.randomUUID(),
        persisted: message,
        role,
        status: "complete",
    };
}

export function conversationMessageFromLive(run: ConversationLiveRun): ConversationTimelineMessage {
    return {
        assetIds: [],
        contents: run.contents,
        errorMessage: run.errorMessage,
        id: run.id,
        notice: run.notice,
        outputMessageId: run.outputMessageId,
        role: "assistant",
        status: run.status,
    };
}

export function conversationTitleFromPrompt(prompt: string): string {
    const title = prompt.replace(/\s+/g, " ").trim();

    return title.length > 30 ? `${title.slice(0, 30)}…` : title;
}

export function conversationTimeLabel(value?: string): string {
    if (!value) {
        return "";
    }

    const date = new Date(value);

    if (Number.isNaN(date.getTime())) {
        return "";
    }

    return new Intl.DateTimeFormat("zh-CN", {
        day: "2-digit",
        hour: "2-digit",
        minute: "2-digit",
        month: "2-digit",
    }).format(date);
}

export function conversationSidebarTime(value?: string): string {
    if (!value) {
        return "";
    }

    const date = new Date(value);

    if (Number.isNaN(date.getTime())) {
        return "";
    }

    const today = new Date();
    const startOfToday = new Date(today.getFullYear(), today.getMonth(), today.getDate()).getTime();
    const startOfDate = new Date(date.getFullYear(), date.getMonth(), date.getDate()).getTime();
    const dayDifference = Math.round((startOfToday - startOfDate) / 86_400_000);

    if (dayDifference <= 0) {
        return new Intl.DateTimeFormat("zh-CN", {
            hour: "2-digit",
            minute: "2-digit",
        }).format(date);
    }
    if (dayDifference === 1) {
        return "昨天";
    }
    if (dayDifference === 2) {
        return "前天";
    }
    if (dayDifference < 7) {
        return `${dayDifference}天前`;
    }
    if (date.getFullYear() === today.getFullYear()) {
        return `${date.getMonth() + 1}月${date.getDate()}日`;
    }

    return `${date.getFullYear()}年${date.getMonth() + 1}月${date.getDate()}日`;
}

export function messageText(message: ConversationTimelineMessage): string {
    return message.contents
        .flatMap((content) => {
            if (content.type === "markdown" || content.type === "text") {
                return [content.data];
            }
            return [];
        })
        .join("\n\n")
        .trim();
}

export function formatConversationTokens(value?: number | null): string {
    if (!value || value <= 0) {
        return "0";
    }
    if (value < 1_000) {
        return String(Math.round(value));
    }
    if (value < 1_000_000) {
        return `${(value / 1_000).toFixed(value < 10_000 ? 1 : 0)}K`;
    }

    return `${(value / 1_000_000).toFixed(1)}M`;
}

function contentMapToContents(
    content: { [key: string]: object } | undefined,
    role: ConversationTimelineMessage["role"],
): AIMessageContent[] {
    if (!content) {
        return [];
    }

    const blocks = Array.isArray(content.blocks) ? content.blocks : null;

    if (blocks) {
        return blocks.flatMap((block) => blockToContent(block, role));
    }

    return blockToContent(content, role);
}

function blockToContent(value: unknown, role: ConversationTimelineMessage["role"]): AIMessageContent[] {
    const block = objectValue(value);
    const type = textValue(block.type);
    const thinking = objectValue(block.thinking);
    const contents: AIMessageContent[] = [];

    if (Object.keys(thinking).length > 0) {
        contents.push({
            data: {
                text: textValue(thinking.text),
                title: historyThinkingTitle(thinking.title),
            },
            status: "complete",
            type: "thinking",
        });
    }

    if (type === "thinking" || type === "reasoning") {
        contents.push({
            data: {
                text: textValue(block.text),
                title: historyThinkingTitle(block.title, "思考过程"),
            },
            status: "complete",
            type: "thinking",
        });
        return contents;
    }

    if (type === "search") {
        contents.push({
            data: {
                references: arrayValue(block.references).flatMap(referenceValue),
                title: textValue(block.title) || "搜索结果",
            },
            type: "search",
        });
        return contents;
    }

    if (type === "suggestion") {
        const suggestions = arrayValue(block.suggestions ?? block.items).flatMap((item) => {
            const suggestion = objectValue(item);
            const title = textValue(suggestion.title);

            return title
                ? [
                      {
                          prompt: textValue(suggestion.prompt) || title,
                          title,
                      },
                  ]
                : [];
        });

        if (suggestions.length > 0) {
            contents.push({ data: suggestions, type: "suggestion" });
        }
        return contents;
    }

    if (type === "attachment") {
        return contents;
    }

    if (type === "image") {
        const url = textValue(block.url);

        if (url) {
            contents.push({
                data: {
                    height: numberValue(block.height),
                    name: textValue(block.name),
                    url,
                    width: numberValue(block.width),
                },
                type: "image",
            });
        }
        return contents;
    }

    if (type === "toolcall") {
        const toolCall = toolCallValue(block);

        if (toolCall) {
            contents.push({
                data: toolCall,
                ext: toolCallExt(block),
                id: toolCall.toolCallId,
                status: "complete",
                type: "toolcall",
            });
        }
        return contents;
    }

    if (type === "activity") {
        const activityType = textValue(block.activityType);
        const activityContent = objectValue(block.content);

        if (activityType) {
            contents.push({
                data: {
                    activityType,
                    content: activityContent,
                    messageId: textValue(block.messageId),
                },
                type: "activity",
            });
        }
        return contents;
    }

    const body = textValue(block.text) || textValue(block.content);

    if (body) {
        contents.push({
            data: body,
            status: "complete",
            type: role === "assistant" ? "markdown" : "text",
        });
    }

    return contents;
}

function toolCallsToContents(toolCalls: Array<{ [key: string]: object }> | undefined): AIMessageContent[] {
    return (toolCalls ?? []).flatMap((value) => {
        const toolCall = toolCallValue(value);

        return toolCall
            ? [
                  {
                      data: toolCall,
                      ext: toolCallExt(value),
                      id: toolCall.toolCallId,
                      status: "complete" as const,
                      type: "toolcall" as const,
                  },
              ]
            : [];
    });
}

function toolCallValue(value: unknown): ToolCall | null {
    const toolCall = objectValue(value);
    const toolCallId = textValue(toolCall.toolCallId) || textValue(toolCall.id);
    const toolCallName = textValue(toolCall.toolCallName) || textValue(toolCall.toolName) || textValue(toolCall.name);

    if (!toolCallId) {
        return null;
    }

    return {
        args: jsonText(toolCall.args ?? toolCall.input),
        result: jsonText(toolCall.result),
        toolCallId,
        toolCallName,
    };
}

function toolCallExt(value: unknown): Record<string, unknown> {
    const toolCall = objectValue(value);
    const ext = { ...objectValue(toolCall.ext) };

    for (const key of ["durationMs", "error", "startedAt"]) {
        if (toolCall[key] !== undefined) {
            ext[key] = toolCall[key];
        }
    }

    return ext;
}

function summaryContent(value: unknown): ConversationContextSummary | undefined {
    const content = objectValue(value);
    const blocks = Array.isArray(content.blocks) ? content.blocks : null;
    const block = blocks
        ? blocks.map((item) => objectValue(item)).find((item) => textValue(item.type) === "summary")
        : content;
    if (!block || textValue(block.type) !== "summary") {
        return undefined;
    }

    const compaction = objectValue(block.compaction);
    const messageIds = arrayValue(compaction.messageIds).flatMap((item) => (typeof item === "string" ? [item] : []));

    return {
        createdAt: textValue(compaction.createdAt) || undefined,
        messageIds,
        modelId: textValue(compaction.modelId) || undefined,
        text: textValue(block.text),
        tokensAfter: numberValue(compaction.tokensAfter) ?? 0,
        tokensBefore: numberValue(compaction.tokensBefore) ?? 0,
    };
}

function referenceValue(value: unknown) {
    const reference = objectValue(value);
    const title = textValue(reference.title);

    return title
        ? [
              {
                  content: textValue(reference.content),
                  date: textValue(reference.date),
                  icon: textValue(reference.icon),
                  site: textValue(reference.site),
                  title,
                  type: textValue(reference.type),
                  url: textValue(reference.url),
              },
          ]
        : [];
}

export function attachmentFileType(
    fileType: string,
    name: string,
): "audio" | "doc" | "image" | "pdf" | "ppt" | "txt" | "video" {
    const normalized = fileType.toLowerCase();
    const extension = name.split(".").pop()?.toLowerCase() ?? "";

    if (normalized === "image" || ["gif", "jpeg", "jpg", "png", "webp"].includes(extension)) {
        return "image";
    }
    if (normalized === "video" || ["m4v", "mov", "mp4", "webm"].includes(extension)) {
        return "video";
    }
    if (normalized === "audio" || ["m4a", "mp3", "wav"].includes(extension)) {
        return "audio";
    }
    if (normalized === "pdf" || extension === "pdf") {
        return "pdf";
    }
    if (normalized === "ppt" || ["ppt", "pptx"].includes(extension)) {
        return "ppt";
    }
    if (normalized === "txt" || ["csv", "md", "txt"].includes(extension)) {
        return "txt";
    }

    return "doc";
}

const PREVIEWABLE_ATTACHMENT_EXTENSIONS = new Set(["csv", "docx", "md", "pdf", "txt", "xls", "xlsx"]);

const PREVIEWABLE_ATTACHMENT_CONTENT_TYPES = new Set([
    "application/csv",
    "application/pdf",
    "application/vnd.ms-excel",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "text/csv",
    "text/markdown",
    "text/plain",
    "text/x-markdown",
]);

export function attachmentSupportsPreview(asset?: {
    contentType?: string | null;
    kind?: string | null;
    name?: string | null;
}): boolean {
    if (!asset) {
        return false;
    }
    if (asset.kind === "document") {
        return true;
    }

    const name = asset.name?.trim().toLowerCase() ?? "";
    const extension = name.includes(".") ? name.slice(name.lastIndexOf(".") + 1) : "";
    if (PREVIEWABLE_ATTACHMENT_EXTENSIONS.has(extension)) {
        return true;
    }

    const contentType = asset.contentType?.split(";")[0]?.trim().toLowerCase() ?? "";

    return PREVIEWABLE_ATTACHMENT_CONTENT_TYPES.has(contentType);
}

function normalizeRole(role: string | undefined): ConversationTimelineMessage["role"] {
    if (role === "user" || role === "system") {
        return role;
    }

    return "assistant";
}

function objectValue(value: unknown): Record<string, unknown> {
    return value && typeof value === "object" && !Array.isArray(value) ? (value as Record<string, unknown>) : {};
}

function textValue(value: unknown): string {
    return typeof value === "string" ? value : "";
}

function historyThinkingTitle(value: unknown, fallback = "已完成思考"): string {
    const title = textValue(value).trim();
    return !title || title === "正在思考" ? fallback : title;
}

function numberValue(value: unknown): number | undefined {
    return typeof value === "number" ? value : undefined;
}

function arrayValue(value: unknown): unknown[] {
    return Array.isArray(value) ? value : [];
}

function jsonText(value: unknown): string | undefined {
    if (value === undefined || value === null) {
        return undefined;
    }
    if (typeof value === "string") {
        return value;
    }

    return JSON.stringify(value);
}
