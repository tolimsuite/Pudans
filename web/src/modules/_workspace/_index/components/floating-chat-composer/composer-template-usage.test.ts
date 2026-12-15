import assert from "node:assert/strict";
import test from "node:test";

import type { Template } from "@/modules/_workspace/_console/modules/dans/composables/_dans";

const templateModule = import(new URL("./composer-template.ts", import.meta.url).href) as Promise<
    typeof import("./composer-template")
>;

test("available template returns a ready preset", async () => {
    const { resolveTemplateUsage } = await templateModule;
    const result = resolveTemplateUsage(
        {
            id: "template-1",
            mediaType: "video",
            operation: "reference",
            prompt: "一段最小提示词",
            settings: { modelId: "model-1" },
        } as unknown as Template,
        { video: [{ id: "model-1", supportedModes: ["reference"] }] },
    );

    assert.equal(result.status, "ready");
    if (result.status !== "ready") {
        return;
    }
    assert.equal(result.preset.mediaMode, "video");
    assert.equal(result.preset.modelId, "model-1");
    assert.equal(result.preset.operation, "reference");
    assert.equal(result.preset.prompt, "一段最小提示词");
    assert.equal(result.preset.templateId, "template-1");
    assert.equal(result.preset.toolMode, "reference");
    assert.equal(typeof result.preset.key, "string");
    assert.ok(result.preset.key.length > 0);
});

test("template without a prompt returns missing-prompt", async () => {
    const { resolveTemplateUsage } = await templateModule;

    assert.deepEqual(
        resolveTemplateUsage({ id: "template-2", mediaType: "image", prompt: "   " } as Template, {
            image: [{ id: "model-1" }],
        }),
        { status: "missing-prompt" },
    );
});

test("template without an available model returns unavailable-model", async () => {
    const { resolveTemplateUsage } = await templateModule;

    assert.deepEqual(
        resolveTemplateUsage({ id: "template-3", mediaType: "video", prompt: "一段最小提示词" } as Template, {
            video: [],
        }),
        { status: "unavailable-model" },
    );
    assert.deepEqual(
        resolveTemplateUsage(
            {
                id: "template-3",
                mediaType: "video",
                operation: "reference",
                prompt: "一段最小提示词",
            } as Template,
            { video: [{ id: "model-1", supportedModes: ["text"] }] },
        ),
        { status: "unavailable-model" },
    );
});

test("template preset keeps the original template parameters", async () => {
    const { resolveTemplateUsage } = await templateModule;
    const settings = {
        duration: 5,
        modelId: "model-2",
        quantity: 3,
        ratio: "16:9",
        resolution: "1080p",
    };
    const result = resolveTemplateUsage(
        { id: "template-4", mediaType: "image", prompt: "一段最小提示词", settings } as unknown as Template,
        { image: [{ id: "model-2" }] },
    );

    assert.equal(result.status, "ready");
    if (result.status !== "ready") {
        return;
    }
    assert.deepEqual(result.preset.settings, settings);
});

test("template without a supported media type returns unsupported-media", async () => {
    const { composerTemplateUsageStatus } = await templateModule;

    assert.equal(
        composerTemplateUsageStatus({ id: "template-5", mediaType: "audio", prompt: "一段最小提示词" } as Template, {}),
        "unsupported-media",
    );
});

test("template notices keep the shared wording", async () => {
    const { TEMPLATE_APPLIED_NOTICE, TEMPLATE_FALLBACK_NOTICE, TEMPLATE_RESULT_DISCLAIMER } = await templateModule;

    assert.equal(TEMPLATE_APPLIED_NOTICE, "模板参数已填入，实际生成结果可能因模型随机性而不同。");
    assert.equal(
        TEMPLATE_FALLBACK_NOTICE,
        "模板原模型不可用，已切换为当前可用模型；生成参数会按新模型调整，结果可能与模板不同。",
    );
    assert.equal(TEMPLATE_RESULT_DISCLAIMER, "模板复用提示词、模型和参数，不保证与原封面或示例作品一致。");
});

test("template preset carries the applied and fallback notices", async () => {
    const { composerTemplatePreset } = await templateModule;
    const preset = composerTemplatePreset({
        id: "template-6",
        mediaType: "image",
        prompt: "一段最小提示词",
    } as Template);

    assert.equal(preset?.notice, "模板参数已填入，实际生成结果可能因模型随机性而不同。");
    assert.equal(
        preset?.fallbackNotice,
        "模板原模型不可用，已切换为当前可用模型；生成参数会按新模型调整，结果可能与模板不同。",
    );
});

test("template notice selection uses a warning only when the model falls back", async () => {
    const { composerTemplateNotice } = await templateModule;
    const preset = {
        fallbackNotice: "模板原模型不可用，已切换为当前可用模型；生成参数会按新模型调整，结果可能与模板不同。",
        notice: "模板参数已填入，实际生成结果可能因模型随机性而不同。",
    };

    assert.deepEqual(composerTemplateNotice(preset, false), {
        content: "模板参数已填入，实际生成结果可能因模型随机性而不同。",
        tone: "success",
    });
    assert.deepEqual(composerTemplateNotice(preset, true), {
        content: "模板原模型不可用，已切换为当前可用模型；生成参数会按新模型调整，结果可能与模板不同。",
        tone: "warning",
    });
});

test("template usage falls back when another operation-capable model is available", async () => {
    const { resolveTemplateUsage } = await templateModule;
    const result = resolveTemplateUsage(
        {
            id: "template-7",
            mediaType: "video",
            operation: "reference",
            prompt: "一段最小提示词",
            settings: { modelId: "original-model" },
        } as unknown as Template,
        { video: [{ id: "fallback-model", supportedModes: ["reference"] }] },
    );

    assert.equal(result.status, "ready");
    if (result.status === "ready") {
        assert.equal(result.preset.modelId, "original-model");
        assert.equal(result.preset.operation, "reference");
    }
});
