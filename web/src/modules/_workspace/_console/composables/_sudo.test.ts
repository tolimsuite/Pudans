import assert from "node:assert/strict";
import { mock, test } from "node:test";

mock.module("@pudans-dev/api-client", {
    namedExports: {
        axiosInstance: {
            get: async () => ({ data: {} }),
            post: async () => ({}),
        },
    },
});

const sudoModule = import(new URL("./_sudo.ts", import.meta.url).href) as Promise<typeof import("./_sudo")>;

const SUDO_REQUIRED_TYPE = "https://pudans.tolim.cn/probs/sudo-required";

function sudoRequiredError(methods: string[]) {
    return {
        isAxiosError: true,
        response: {
            data: { methods, type: SUDO_REQUIRED_TYPE },
            status: 403,
        },
    };
}

test("runs a normal action once without confirmation", async () => {
    const { withSudoRetry } = await sudoModule;
    let actionCalls = 0;
    let confirmCalls = 0;

    const result = await withSudoRetry(
        async () => {
            actionCalls += 1;

            return "saved";
        },
        async () => {
            confirmCalls += 1;

            return true;
        },
    );

    assert.equal(result, "saved");
    assert.equal(actionCalls, 1);
    assert.equal(confirmCalls, 0);
});

test("confirms a sudo-required 403 and retries the action", async () => {
    const { withSudoRetry } = await sudoModule;
    const methods = ["password", "totp"];
    let actionCalls = 0;
    let confirmedMethods: string[] = [];

    const result = await withSudoRetry(
        async () => {
            actionCalls += 1;
            if (actionCalls === 1) {
                throw sudoRequiredError(methods);
            }

            return "saved";
        },
        async (required) => {
            confirmedMethods = required;

            return true;
        },
    );

    assert.equal(result, "saved");
    assert.equal(actionCalls, 2);
    assert.deepEqual(confirmedMethods, methods);
});

test("throws SudoCancelledError without retrying when confirmation is declined", async () => {
    const { SudoCancelledError, withSudoRetry } = await sudoModule;
    let actionCalls = 0;
    let confirmCalls = 0;

    await assert.rejects(
        withSudoRetry(
            async () => {
                actionCalls += 1;
                throw sudoRequiredError(["password"]);
            },
            async () => {
                confirmCalls += 1;

                return false;
            },
        ),
        SudoCancelledError,
    );

    assert.equal(actionCalls, 1);
    assert.equal(confirmCalls, 1);
});

test("rethrows a non-sudo 403 without confirmation", async () => {
    const { withSudoRetry } = await sudoModule;
    const error = {
        isAxiosError: true,
        response: {
            data: { type: "https://pudans.tolim.cn/probs/access-denied" },
            status: 403,
        },
    };
    let actionCalls = 0;
    let confirmCalls = 0;

    await assert.rejects(
        withSudoRetry(
            async () => {
                actionCalls += 1;
                throw error;
            },
            async () => {
                confirmCalls += 1;

                return true;
            },
        ),
        (thrown) => thrown === error,
    );

    assert.equal(actionCalls, 1);
    assert.equal(confirmCalls, 0);
});
