export type PromptRiskDecision = "pass" | "warning";

export type PromptRiskSpan = {
    category: string;
    end: number;
    ruleId: string;
    start: number;
    text: string;
};

export type PromptRiskCheckResult = {
    categories: string[];
    checkId: string;
    decision: PromptRiskDecision;
    expiresAt: string;
    promptHash: string;
    reasons: string[];
    ruleVersion: string;
    spans: PromptRiskSpan[];
    suggestions: string[];
};

export type PromptRiskCheckInput = {
    mediaType: string;
    modelId?: string;
    operation: string;
    prompt: string;
    provider?: string;
};

export type PromptRiskRequest = (input: PromptRiskCheckInput, signal?: AbortSignal) => Promise<PromptRiskCheckResult>;

export const PROMPT_RISK_DEBOUNCE_MS = 420;

export const PROMPT_RISK_SUBMIT_WAIT_MS = 300;

export const PROMPT_RISK_CATEGORY_LABELS: Readonly<Record<string, string>> = {
    brand_ip: "品牌、IP、版权风险",
    illegal: "违法产品或危险行为",
    medical_claims: "医疗功效承诺、虚假宣传",
    minor: "未成年人相关风险",
    non_consensual: "非自愿、强迫、偷拍",
    other: "其他官方 API 常见内容限制",
    sexual: "露骨性内容、裸露、性暗示",
    violence: "严重暴力、血腥",
};

type CachedPromptRisk = {
    expiresAt: number;
    result: PromptRiskCheckResult;
};

type CurrentPromptRisk = {
    key: string;
    result: PromptRiskCheckResult;
};

export interface PromptRiskClientLike {
    check(input: PromptRiskCheckInput, signal?: AbortSignal): Promise<PromptRiskCheckResult>;
}

export interface PromptRiskMonitorLike {
    waitForResult(input: PromptRiskCheckInput, timeoutMs?: number): Promise<PromptRiskCheckResult | undefined>;
}

// 前后端使用同一套 UTF-8 SHA-256 提示词哈希作为缓存键。
export async function promptRiskHash(value: string): Promise<string> {
    const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value));

    return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

export function promptRiskCacheKey(input: PromptRiskCheckInput, promptHash: string): string {
    return [
        promptHash,
        input.mediaType.trim().toLowerCase(),
        input.operation.trim().toLowerCase(),
        input.modelId?.trim().toLowerCase() ?? "",
        input.provider?.trim().toLowerCase() ?? "",
    ].join("|");
}

export function shouldShowPromptRiskWarning(
    result: PromptRiskCheckResult | null | undefined,
): result is PromptRiskCheckResult {
    return result?.decision === "warning";
}

export class PromptRiskClient implements PromptRiskClientLike {
    private readonly cache = new Map<string, CachedPromptRisk>();

    private readonly inFlight = new Map<string, Promise<PromptRiskCheckResult>>();

    private readonly request: PromptRiskRequest;

    private readonly now: () => number;

    constructor(request: PromptRiskRequest, now: () => number = () => Date.now()) {
        this.request = request;
        this.now = now;
    }

    async check(input: PromptRiskCheckInput, signal?: AbortSignal): Promise<PromptRiskCheckResult> {
        const promptHash = await promptRiskHash(input.prompt.trim());
        const key = promptRiskCacheKey(input, promptHash);
        const cached = this.cache.get(key);

        if (cached && cached.expiresAt > this.now()) {
            return cached.result;
        }

        const running = this.inFlight.get(key);

        if (running) {
            return running;
        }

        const pending = this.request(input, signal)
            .then((result) => {
                const expiresAt = Date.parse(result.expiresAt);

                if (Number.isFinite(expiresAt)) {
                    this.cache.set(key, { expiresAt, result });
                }

                return result;
            })
            .finally(() => this.inFlight.delete(key));

        this.inFlight.set(key, pending);

        return pending;
    }
}

export class PromptRiskMonitor {
    private controller: AbortController | null = null;

    private current: CurrentPromptRisk | null = null;

    private timer: ReturnType<typeof setTimeout> | null = null;

    private version = 0;

    private readonly client: PromptRiskClientLike;

    private readonly onResult: (result: PromptRiskCheckResult | null) => void;

    private readonly debounceMs: number;

    constructor(
        client: PromptRiskClientLike,
        onResult: (result: PromptRiskCheckResult | null) => void,
        debounceMs = PROMPT_RISK_DEBOUNCE_MS,
    ) {
        this.client = client;
        this.onResult = onResult;
        this.debounceMs = debounceMs;
    }

    update(input: PromptRiskCheckInput | null): void {
        this.cancelPending();
        this.current = null;
        this.onResult(null);

        if (!input || !input.prompt.trim()) {
            return;
        }

        const version = this.version;

        this.timer = setTimeout(() => {
            this.timer = null;
            void this.run(input, version);
        }, this.debounceMs);
    }

    async waitForResult(
        input: PromptRiskCheckInput,
        timeoutMs = PROMPT_RISK_SUBMIT_WAIT_MS,
    ): Promise<PromptRiskCheckResult | undefined> {
        if (!input.prompt.trim()) {
            return undefined;
        }

        const promptHash = await promptRiskHash(input.prompt.trim());
        const key = promptRiskCacheKey(input, promptHash);

        if (this.current?.key === key) {
            return this.current.result;
        }

        this.clearTimer();
        const version = this.version + 1;
        this.version = version;
        const pending = this.run(input, version);

        return Promise.race([pending, sleep(timeoutMs).then(() => undefined)]);
    }

    destroy(): void {
        this.cancelPending();
        this.current = null;
    }

    private async run(input: PromptRiskCheckInput, version: number): Promise<PromptRiskCheckResult | undefined> {
        const controller = new AbortController();
        this.controller = controller;

        try {
            const result = await this.client.check(input, controller.signal);

            if (version !== this.version) {
                return undefined;
            }

            const promptHash = result.promptHash || (await promptRiskHash(input.prompt.trim()));
            this.current = { key: promptRiskCacheKey(input, promptHash), result };
            this.onResult(result);

            return result;
        } catch (error) {
            if (version === this.version && !isAbortError(error)) {
                this.onResult(null);
            }

            return undefined;
        } finally {
            if (this.controller === controller) {
                this.controller = null;
            }
        }
    }

    private clearTimer(): void {
        if (this.timer !== null) {
            clearTimeout(this.timer);
            this.timer = null;
        }
    }

    private cancelPending(): void {
        this.version += 1;
        this.clearTimer();
        this.controller?.abort();
        this.controller = null;
    }
}

export type PromptRiskSubmitDecision = { action: "submit" } | { action: "warn"; result: PromptRiskCheckResult };

export class PromptRiskSubmitGate {
    private readonly monitor: PromptRiskMonitorLike;

    constructor(monitor: PromptRiskMonitorLike) {
        this.monitor = monitor;
    }

    async beforeSubmit(input: PromptRiskCheckInput): Promise<PromptRiskSubmitDecision> {
        const result = await this.monitor.waitForResult(input, PROMPT_RISK_SUBMIT_WAIT_MS);

        return result?.decision === "warning" ? { action: "warn", result } : { action: "submit" };
    }

    // 用户确认继续后始终放行，预检不承担授权门禁职责。
    continueGeneration(): { action: "submit" } {
        return { action: "submit" };
    }
}

function sleep(milliseconds: number): Promise<void> {
    return new Promise((resolve) => setTimeout(resolve, milliseconds));
}

function isAbortError(error: unknown): boolean {
    return (
        (error instanceof Error && error.name === "AbortError") ||
        (typeof error === "object" && error !== null && "code" in error && error.code === "ERR_CANCELED")
    );
}
