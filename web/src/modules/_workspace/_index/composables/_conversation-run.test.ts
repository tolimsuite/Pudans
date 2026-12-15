import type { AgentMessage, AgentRun, AgentRunEvent } from "@pudans-dev/api-client";
import type { AIMessageContent } from "@tdesign-react/chat";
import assert from "node:assert/strict";
import test from "node:test";

const runModule = import(new URL("./_conversation-run.ts", import.meta.url).href) as Promise<
    typeof import("./_conversation-run")
>;
const utilsModule = import(
    new URL("../components/conversation/conversation-utils.ts", import.meta.url).href
) as Promise<typeof import("../components/conversation/conversation-utils")>;

test("run.failed stops visible thinking, text and unfinished tools", async () => {
    const { applyConversationRunEvent, createConversationLiveRun } = await runModule;
    let current = createConversationLiveRun({ answerMode: "work", id: "run-1", sessionId: "session-1" } as AgentRun);

    current = applyConversationRunEvent(current, event("reasoning.delta", { blockId: "thinking-1", delta: "分析中" }));
    current = applyConversationRunEvent(current, event("message.start", { blockId: "text-1" }));
    current = applyConversationRunEvent(current, event("message.delta", { blockId: "text-1", delta: "部分回答" }));
    current = applyConversationRunEvent(
        current,
        event("tool.start", {
            input: "{}",
            startedAt: "2026-12-12T00:00:00Z",
            toolCallId: "call-active",
            toolName: "web_search",
        }),
    );
    current = applyConversationRunEvent(
        current,
        event("tool.approval_required", {
            approvalId: "approval-1",
            toolCall: { id: "call-pending", input: "{}", name: "web_fetch", state: "pending" },
        }),
    );
    current = applyConversationRunEvent(
        current,
        event("tool.start", { input: "{}", toolCallId: "call-complete", toolName: "web_search" }),
    );
    current = applyConversationRunEvent(
        current,
        event("tool.result", {
            result: "完成",
            state: "succeeded",
            toolCallId: "call-complete",
            toolName: "web_search",
        }),
    );
    current = applyConversationRunEvent(
        current,
        event("run.failed", {
            errorCode: "agent-input-sensitive",
            errorMessage: "模型服务判定本轮输入内容包含敏感内容，已停止生成。",
        }),
    );

    assert.equal(current.status, "error");
    assert.equal(current.errorMessage, "模型服务判定本轮输入内容包含敏感内容，已停止生成。");
    assert.deepEqual(thinking(current, "thinking-1"), {
        status: "stop",
        title: "思考已停止",
    });
    assert.equal(content(current, "text-1").status, "stop");
    assert.equal(toolExt(current, "call-active").state, "failed");
    assert.equal(toolExt(current, "call-pending").state, "failed");
    assert.equal(content(current, "tool-call-active").status, "stop");
    assert.equal(toolExt(current, "call-complete").state, "succeeded");
    assert.equal(content(current, "tool-call-complete").status, "complete");
    assert.equal(toolExt(current, "call-complete").error, undefined);
});

test("cancelled and failed run status both terminate thinking", async () => {
    const {
        applyConversationRunCancellation,
        applyConversationRunEvent,
        applyConversationRunStatus,
        createConversationLiveRun,
    } = await runModule;
    const started = applyConversationRunEvent(
        applyConversationRunEvent(
            createConversationLiveRun({ answerMode: "chat", id: "run-2", sessionId: "session-2" } as AgentRun),
            event("tool.start", { input: "{}", toolCallId: "call-cancelled", toolName: "web_search" }),
        ),
        event("reasoning.delta", { blockId: "thinking-2", delta: "分析中" }),
    );

    const cancelled = applyConversationRunEvent(started, event("run.cancelled", {}));
    assert.equal(cancelled.status, "stop");
    assert.deepEqual(thinking(cancelled, "thinking-2"), {
        status: "stop",
        title: "思考已停止",
    });
    assert.equal(toolExt(cancelled, "call-cancelled").state, "failed");

    const manuallyStopped = applyConversationRunCancellation(started);
    assert.equal(manuallyStopped.status, "stop");
    assert.equal(toolExt(manuallyStopped, "call-cancelled").state, "failed");

    const failed = applyConversationRunStatus(started, {
        errorCode: "agent-input-sensitive",
        errorMessage: "本轮输入包含敏感内容。",
        id: "run-2",
        sessionId: "session-2",
        status: "failed",
    } as AgentRun);
    assert.equal(failed.status, "error");
    assert.deepEqual(thinking(failed, "thinking-2"), {
        status: "stop",
        title: "思考已停止",
    });
});

test("run.completed without visible text ends streaming and adds a notice", async () => {
    const { EMPTY_RESPONSE_NOTICE, applyConversationRunEvent, createConversationLiveRun } = await runModule;
    let current = createConversationLiveRun({
        answerMode: "chat",
        id: "run-empty",
        sessionId: "session-empty",
    } as AgentRun);

    current = applyConversationRunEvent(current, event("message.start", { blockId: "empty-text" }));
    current = applyConversationRunEvent(
        current,
        event("run.completed", { blockId: "empty-text", messageId: "message-empty", text: "" }),
    );

    assert.equal(current.status, "complete");
    assert.equal(current.notice, EMPTY_RESPONSE_NOTICE);
    assert.equal(current.contents.length, 0);
    assert.ok(current.contents.every((item) => item.status !== "pending" && item.status !== "streaming"));
});

test("run.completed with visible text keeps the answer and omits the empty notice", async () => {
    const { applyConversationRunEvent, createConversationLiveRun } = await runModule;
    let current = createConversationLiveRun({
        answerMode: "chat",
        id: "run-text",
        sessionId: "session-text",
    } as AgentRun);

    current = applyConversationRunEvent(
        current,
        event("message.delta", { blockId: "visible-text", delta: "正常回答" }),
    );
    current = applyConversationRunEvent(
        current,
        event("run.completed", { blockId: "visible-text", messageId: "message-visible", text: "" }),
    );

    assert.equal(current.status, "complete");
    assert.equal(current.notice, undefined);
    assert.equal(content(current, "visible-text").data, "正常回答");
});

test("completed status without visible text reconciles an empty run and preserves tools", async () => {
    const { EMPTY_RESPONSE_NOTICE, applyConversationRunEvent, applyConversationRunStatus, createConversationLiveRun } =
        await runModule;
    let current = createConversationLiveRun({
        answerMode: "work",
        id: "run-tool",
        sessionId: "session-tool",
    } as AgentRun);

    current = applyConversationRunEvent(
        current,
        event("tool.start", { input: "{}", toolCallId: "call-tool", toolName: "web_search" }),
    );
    current = applyConversationRunEvent(
        current,
        event("tool.result", {
            result: "完成",
            state: "succeeded",
            toolCallId: "call-tool",
            toolName: "web_search",
        }),
    );
    current = applyConversationRunStatus(current, {
        id: "run-tool",
        outputMessageId: "message-tool",
        sessionId: "session-tool",
        status: "completed",
    } as AgentRun);

    assert.equal(current.status, "complete");
    assert.equal(current.notice, EMPTY_RESPONSE_NOTICE);
    assert.equal(toolExt(current, "call-tool").state, "succeeded");
    assert.equal(content(current, "tool-call-tool").status, "complete");
});

test("keepalive pings do not count as run progress", async () => {
    const { isConversationRunProgressEvent } = await runModule;

    assert.equal(isConversationRunProgressEvent("ping"), false);
    assert.equal(isConversationRunProgressEvent(undefined), false);
    assert.equal(isConversationRunProgressEvent("message.delta"), true);
    assert.equal(isConversationRunProgressEvent("run.completed"), true);
});

test("terminal run states are not revived by late events or status responses", async () => {
    const {
        applyConversationRunCancellation,
        applyConversationRunEvent,
        applyConversationRunStatus,
        createConversationLiveRun,
    } = await runModule;
    const stopped = applyConversationRunCancellation(
        createConversationLiveRun({
            answerMode: "chat",
            id: "run-stopped",
            sessionId: "session-stopped",
        } as AgentRun),
    );

    const lateEvent = applyConversationRunEvent(
        stopped,
        event("message.delta", { blockId: "late-text", delta: "迟到内容" }),
    );
    const lateStatus = applyConversationRunStatus(stopped, {
        id: "run-stopped",
        sessionId: "session-stopped",
        status: "running",
    } as AgentRun);

    assert.equal(lateEvent.status, "stop");
    assert.equal(lateEvent.contents.length, 0);
    assert.equal(lateStatus.status, "stop");
});

test("history mapping never restores streaming states", async () => {
    const { withEmptyCompletionNotice } = await runModule;
    const { conversationMessageFromAgent } = await utilsModule;
    const message = {
        assetIds: [],
        content: {
            text: "部分回答",
            thinking: { text: "历史思考", title: "正在思考" },
            type: "text",
        },
        id: "message-1",
        role: "assistant",
        sessionId: "session-1",
        toolCalls: [{ ext: { state: "succeeded" }, result: "完成", toolCallId: "call-1", toolCallName: "web_search" }],
        usage: {},
    } as unknown as AgentMessage;

    const mapped = withEmptyCompletionNotice(conversationMessageFromAgent(message));
    const mappedThinking = mapped.contents.find((item) => item.type === "thinking");
    const mappedTool = mapped.contents.find((item) => item.type === "toolcall");

    assert.equal(mapped.status, "complete");
    assert.equal(mapped.notice, undefined);
    assert.equal(mappedThinking?.status, "complete");
    assert.equal(mappedThinking?.type === "thinking" ? mappedThinking.data.title : undefined, "已完成思考");
    assert.equal(mappedTool?.status, "complete");
    assert.ok(mapped.contents.every((item) => item.status !== "streaming" && item.status !== "pending"));
});

test("history mapping adds the empty notice for an assistant message without visible text", async () => {
    const { EMPTY_RESPONSE_NOTICE, withEmptyCompletionNotice } = await runModule;
    const { conversationMessageFromAgent } = await utilsModule;
    const message = {
        assetIds: [],
        content: {
            text: "   ",
            type: "text",
        },
        id: "message-empty",
        role: "assistant",
        sessionId: "session-empty",
        toolCalls: [],
        usage: {},
    } as unknown as AgentMessage;

    const mapped = withEmptyCompletionNotice(conversationMessageFromAgent(message));

    assert.equal(mapped.status, "complete");
    assert.equal(mapped.notice, EMPTY_RESPONSE_NOTICE);
    assert.ok(mapped.contents.every((item) => item.status !== "streaming" && item.status !== "pending"));
});

function event(type: string, data: unknown): AgentRunEvent {
    return { data, type } as AgentRunEvent;
}

function content(current: { contents: AIMessageContent[] }, id: string): AIMessageContent {
    const found = current.contents.find((item) => item.id === id);
    assert.ok(found, `missing content ${id}`);
    return found;
}

function thinking(current: { contents: AIMessageContent[] }, id: string): { status: string; title: string } {
    const found = content(current, id);
    assert.equal(found.type, "thinking");
    return {
        status: found.status ?? "",
        title: found.type === "thinking" ? (found.data.title ?? "") : "",
    };
}

function toolExt(current: { contents: AIMessageContent[] }, toolCallId: string): Record<string, unknown> {
    const found = current.contents.find((item) => item.type === "toolcall" && item.data.toolCallId === toolCallId);
    assert.ok(found);
    return (found.ext ?? {}) as Record<string, unknown>;
}
