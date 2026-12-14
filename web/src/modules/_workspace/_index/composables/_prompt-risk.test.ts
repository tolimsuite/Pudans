import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import test from "node:test";

import type { PromptRiskCheckResult } from "./_prompt-risk";

const promptRiskModule = import(new URL("./_prompt-risk.ts", import.meta.url).href) as Promise<
    typeof import("./_prompt-risk")
>;

function input(prompt: string) {
    return {
        mediaType: "image",
        modelId: "model-1",
        operation: "text",
        prompt,
        provider: "dashscope",
    };
}

function result(overrides: Partial<PromptRiskCheckResult> = {}): PromptRiskCheckResult {
    return {
        categories: [],
        checkId: "check-1",
        decision: "pass",
        expiresAt: new Date(Date.now() + 60_000).toISOString(),
        promptHash: "hash",
        reasons: [],
        ruleVersion: "2026.12.14.1",
        spans: [],
        suggestions: [],
        ...overrides,
    };
}

function sleep(milliseconds: number): Promise<void> {
    return new Promise((resolve) => setTimeout(resolve, milliseconds));
}

test("hashes prompts with the same UTF-8 SHA-256 as the backend", async () => {
    const { promptRiskHash } = await promptRiskModule;

    assert.equal(await promptRiskHash("abc"), createHash("sha256").update("abc", "utf8").digest("hex"));
});

test("debounces input and cancels the previous prompt version", async () => {
    const { PromptRiskMonitor } = await promptRiskModule;
    const checked: string[] = [];
    const results: PromptRiskCheckResult[] = [];
    const client = {
        check: async (value: ReturnType<typeof input>) => {
            checked.push(value.prompt);

            return result({ promptHash: `hash-${value.prompt}` });
        },
    };
    const monitor = new PromptRiskMonitor(
        client,
        (value) => {
            if (value) {
                results.push(value);
            }
        },
        10,
    );

    monitor.update(input("旧提示词"));
    monitor.update(input("新提示词"));
    await sleep(40);

    assert.deepEqual(checked, ["新提示词"]);
    assert.equal(results.at(-1)?.promptHash, "hash-新提示词");
});

test("ignores a stale result when the prompt version changed", async () => {
    const { PromptRiskMonitor } = await promptRiskModule;
    let resolveOld: (value: PromptRiskCheckResult) => void = () => undefined;
    let oldSignal: AbortSignal | undefined;
    const oldResult = new Promise<PromptRiskCheckResult>((resolve) => {
        resolveOld = resolve;
    });
    const results: PromptRiskCheckResult[] = [];
    const client = {
        check: (value: ReturnType<typeof input>, signal?: AbortSignal) => {
            if (value.prompt === "旧提示词") {
                oldSignal = signal;

                return oldResult;
            }

            return Promise.resolve(result({ promptHash: "hash-新提示词" }));
        },
    };
    const monitor = new PromptRiskMonitor(
        client,
        (value) => {
            if (value) {
                results.push(value);
            }
        },
        0,
    );

    monitor.update(input("旧提示词"));
    await sleep(5);
    monitor.update(input("新提示词"));
    await sleep(10);
    assert.equal(oldSignal?.aborted, true);
    resolveOld(result({ decision: "warning", promptHash: "hash-旧提示词" }));
    await sleep(10);

    assert.equal(results.at(-1)?.promptHash, "hash-新提示词");
});

test("reuses the frontend cache until the result expires", async () => {
    const { PromptRiskClient } = await promptRiskModule;
    let calls = 0;
    let now = Date.parse("2026-12-14T08:00:00Z");
    const client = new PromptRiskClient(
        async () => {
            calls += 1;

            return result({ expiresAt: new Date(now + 5_000).toISOString() });
        },
        () => now,
    );

    await client.check(input("提示词"));
    await client.check(input("提示词"));
    assert.equal(calls, 1);

    now += 6_000;
    await client.check(input("提示词"));
    assert.equal(calls, 2);
});

test("does not reuse a cached result for another prompt version", async () => {
    const { PromptRiskClient } = await promptRiskModule;
    let calls = 0;
    const client = new PromptRiskClient(async () => {
        calls += 1;

        return result();
    });

    await client.check(input("旧提示词"));
    await client.check(input("新提示词"));

    assert.equal(calls, 2);
});

test("cache key includes the prompt hash and generation context", async () => {
    const { promptRiskCacheKey } = await promptRiskModule;
    const base = promptRiskCacheKey(input("提示词"), "hash-1");

    assert.notEqual(promptRiskCacheKey(input("提示词"), "hash-2"), base);
    assert.notEqual(promptRiskCacheKey({ ...input("提示词"), mediaType: "video" }, "hash-1"), base);
    assert.notEqual(promptRiskCacheKey({ ...input("提示词"), modelId: "model-2" }, "hash-1"), base);
});

test("submit gate warns without blocking, and continue always submits", async () => {
    const { PromptRiskSubmitGate } = await promptRiskModule;
    const warning = result({ decision: "warning" });
    const warningGate = new PromptRiskSubmitGate({
        waitForResult: async () => warning,
    });
    const passGate = new PromptRiskSubmitGate({
        waitForResult: async () => result({ decision: "pass" }),
    });

    assert.deepEqual(await warningGate.beforeSubmit(input("提示词")), { action: "warn", result: warning });
    assert.deepEqual(await passGate.beforeSubmit(input("提示词")), { action: "submit" });
    assert.deepEqual(warningGate.continueGeneration(), { action: "submit" });
});

test("submit waits no longer than the configured timeout", async () => {
    const { PromptRiskMonitor } = await promptRiskModule;
    const monitor = new PromptRiskMonitor(
        {
            check: () => new Promise<PromptRiskCheckResult>(() => undefined),
        },
        () => undefined,
        0,
    );
    const started = Date.now();
    const value = await monitor.waitForResult(input("提示词"), 40);

    assert.equal(value, undefined);
    assert.ok(Date.now() - started < 500);
});

test("pass does not show the warning while warning does", async () => {
    const { shouldShowPromptRiskWarning } = await promptRiskModule;

    assert.equal(shouldShowPromptRiskWarning(result({ decision: "pass" })), false);
    assert.equal(shouldShowPromptRiskWarning(result({ decision: "warning" })), true);
    assert.equal(shouldShowPromptRiskWarning(null), false);
});
