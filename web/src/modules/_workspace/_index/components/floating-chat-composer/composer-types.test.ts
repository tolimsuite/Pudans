import assert from "node:assert/strict";
import test from "node:test";

const composerTypes = import(new URL("./composer-template.ts", import.meta.url).href) as Promise<
    typeof import("./composer-template")
>;

test("template operation selects the video composer mode", async () => {
    const { composerToolModeForTemplate } = await composerTypes;

    assert.equal(composerToolModeForTemplate("video", "reference", "text"), "reference");
});

test("legacy templates without operation fall back to their composer mode", async () => {
    const { composerToolModeForTemplate } = await composerTypes;

    assert.equal(composerToolModeForTemplate("video", undefined, "continue"), "continue");
    assert.equal(composerToolModeForTemplate("video", undefined, undefined), "text");
});

test("image templates always use the image composer mode", async () => {
    const { composerTemplateAudioSettings, composerTemplateFrameRole, composerToolModeForTemplate } =
        await composerTypes;

    assert.equal(composerToolModeForTemplate("image", "edit", "default"), "default");
    assert.equal(composerTemplateFrameRole("last"), "last");
    assert.deepEqual(
        composerTemplateAudioSettings({
            audioSpeed: 1.2,
            audioVolume: 70,
            language: "zh",
            voiceId: "voice-1",
        }),
        {
            backgroundPrompt: undefined,
            language: "zh",
            speed: 1.2,
            voiceId: "voice-1",
            voiceName: undefined,
            volume: 70,
        },
    );
});

test("template objects produce a reusable composer preset with attribution", async () => {
    const { composerTemplatePreset } = await composerTypes;
    const preset = composerTemplatePreset({
        id: "template-1",
        mediaType: "video",
        metadata: { modelId: "model-1" },
        operation: "frame",
        prompt: "Use the reference frame",
        settings: { duration: 5, frameRole: "last" },
        toolMode: "frame",
    } as never);

    assert.equal(preset?.mediaMode, "video");
    assert.equal(preset?.operation, "frame");
    assert.equal(preset?.templateId, "template-1");
    assert.equal(preset?.notice, "模板参数已填入，实际生成结果可能因模型随机性而不同。");
    assert.equal(
        preset?.fallbackNotice,
        "模板原模型不可用，已切换为当前可用模型；生成参数会按新模型调整，结果可能与模板不同。",
    );
    assert.deepEqual(preset?.settings, { duration: 5, frameRole: "last" });
});
