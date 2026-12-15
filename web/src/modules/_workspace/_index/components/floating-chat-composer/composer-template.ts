import type { Template } from "@/modules/_workspace/_console/modules/dans/composables/_dans";

import type { ComposerTemplatePreset } from "./composer-types";

export const VIDEO_TOOL_MODES = ["text", "reference", "frame", "edit", "motion", "continue"] as const;

export const TEMPLATE_APPLIED_NOTICE = "模板参数已填入，实际生成结果可能因模型随机性而不同。";

export const TEMPLATE_FALLBACK_NOTICE =
    "模板原模型不可用，已切换为当前可用模型；生成参数会按新模型调整，结果可能与模板不同。";

export const TEMPLATE_RESULT_DISCLAIMER = "模板复用提示词、模型和参数，不保证与原封面或示例作品一致。";

export type ComposerTemplateToolMode = (typeof VIDEO_TOOL_MODES)[number] | "default";

export type ComposerTemplateAudioSettings = {
    backgroundPrompt?: string;
    language?: string;
    speed: number;
    voiceId?: string;
    voiceName?: string;
    volume: number;
};

export type ComposerTemplateNotice = {
    content: string;
    tone: "success" | "warning";
};

const DEFAULT_AUDIO_SETTINGS = {
    speed: 1,
    volume: 50,
} as const;

export function composerToolModeForTemplate(
    mediaMode: "image" | "video",
    operation?: string,
    toolMode?: string,
): ComposerTemplateToolMode {
    if (mediaMode === "video") {
        const requested = operation?.trim().toLowerCase() || toolMode?.trim().toLowerCase();
        return requested && (VIDEO_TOOL_MODES as readonly string[]).includes(requested)
            ? (requested as ComposerTemplateToolMode)
            : "text";
    }

    return "default";
}

export function composerModelsForToolMode<T extends { supportedModes?: readonly string[] }>(
    models: readonly T[],
    mediaMode: "audio" | "image" | "video",
    toolMode: string,
): readonly T[] {
    if (mediaMode !== "video" || toolMode === "default") {
        return models;
    }

    return models.filter((option) => !option.supportedModes || option.supportedModes.includes(toolMode));
}

type ComposerTemplateSource = Template;

type ComposerTemplateModels = Partial<
    Record<"image" | "video", readonly { id?: string; supportedModes?: readonly string[] }[]>
>;

export type ComposerTemplateUsageStatus = "ready" | "missing-prompt" | "unsupported-media" | "unavailable-model";

type ComposerTemplateUsageResolution =
    { status: "ready"; preset: ComposerTemplatePreset } | { status: Exclude<ComposerTemplateUsageStatus, "ready"> };

export function composerTemplateMediaMode(template: ComposerTemplateSource): "image" | "video" | null {
    const mediaType = template.mediaType?.trim().toLowerCase();

    return mediaType === "image" || mediaType === "video" ? mediaType : null;
}

export function composerTemplatePrompt(template: ComposerTemplateSource): string {
    return composerTemplateText(template.prompt) ?? "";
}

export function composerTemplateModelId(template: ComposerTemplateSource): string | undefined {
    const settings = composerTemplateRecord(template.settings);
    const metadata = composerTemplateRecord(template.metadata);

    return composerTemplateText(settings.modelId) ?? composerTemplateText(metadata.modelId);
}

export function canUseTemplate(template: ComposerTemplateSource, modelsByMediaMode: ComposerTemplateModels): boolean {
    const mediaMode = composerTemplateMediaMode(template);

    if (!mediaMode || !composerTemplatePrompt(template)) {
        return false;
    }

    const toolMode = composerToolModeForTemplate(
        mediaMode,
        template.operation ?? undefined,
        template.toolMode ?? undefined,
    );

    return composerModelsForToolMode(modelsByMediaMode[mediaMode] ?? [], mediaMode, toolMode).length > 0;
}

export function composerTemplateUsageStatus(
    template: ComposerTemplateSource,
    modelsByMediaMode: ComposerTemplateModels,
): ComposerTemplateUsageStatus {
    if (!composerTemplatePrompt(template)) {
        return "missing-prompt";
    }
    if (!composerTemplateMediaMode(template)) {
        return "unsupported-media";
    }

    return canUseTemplate(template, modelsByMediaMode) ? "ready" : "unavailable-model";
}

export function resolveTemplateUsage(
    template: ComposerTemplateSource,
    modelsByMediaMode: ComposerTemplateModels,
): ComposerTemplateUsageResolution {
    const status = composerTemplateUsageStatus(template, modelsByMediaMode);

    if (status !== "ready") {
        return { status };
    }

    const preset = composerTemplatePreset(template);

    return preset ? { status: "ready", preset } : { status: "missing-prompt" };
}

export function composerTemplateNumber(value: unknown): number | undefined {
    const parsed = typeof value === "number" ? value : Number(value);

    return Number.isFinite(parsed) && parsed > 0 ? parsed : undefined;
}

export function composerTemplateBoolean(value: unknown): boolean | undefined {
    return typeof value === "boolean" ? value : undefined;
}

export function composerTemplateFrameRole(value: unknown): "first" | "last" | undefined {
    return value === "first" || value === "last" ? value : undefined;
}

export function composerTemplateAudioSettings(settings: Record<string, unknown>): ComposerTemplateAudioSettings {
    return {
        backgroundPrompt: composerTemplateText(settings.instruction ?? settings.backgroundPrompt),
        language: composerTemplateText(settings.language),
        speed: composerTemplateNumber(settings.audioSpeed ?? settings.rate) ?? DEFAULT_AUDIO_SETTINGS.speed,
        voiceId: composerTemplateText(settings.voiceId),
        voiceName: composerTemplateText(settings.voiceName),
        volume: composerTemplateNumber(settings.audioVolume ?? settings.volume) ?? DEFAULT_AUDIO_SETTINGS.volume,
    };
}

export function composerTemplateNotice(
    templatePreset: Pick<ComposerTemplatePreset, "fallbackNotice" | "notice">,
    usedFallbackModel: boolean,
): ComposerTemplateNotice | null {
    if (!templatePreset.notice) {
        return null;
    }

    return usedFallbackModel
        ? { content: templatePreset.fallbackNotice ?? templatePreset.notice, tone: "warning" }
        : { content: templatePreset.notice, tone: "success" };
}

export function composerTemplatePreset(template: Template): ComposerTemplatePreset | null {
    const mediaMode = composerTemplateMediaMode(template);
    const prompt = composerTemplatePrompt(template);

    if (!mediaMode || !prompt) {
        return null;
    }

    const settings = template.settings ?? {};

    return {
        fallbackNotice: TEMPLATE_FALLBACK_NOTICE,
        key: crypto.randomUUID(),
        mediaMode,
        modelId: composerTemplateModelId(template),
        notice: TEMPLATE_APPLIED_NOTICE,
        operation: template.operation,
        prompt,
        settings,
        templateId: template.id,
        toolMode: composerToolModeForTemplate(mediaMode, template.operation, template.toolMode),
    };
}

function composerTemplateRecord(value: unknown): Record<string, unknown> {
    return typeof value === "object" && value !== null ? (value as Record<string, unknown>) : {};
}

function composerTemplateText(value: unknown): string | undefined {
    return typeof value === "string" && value.trim() ? value.trim() : undefined;
}
