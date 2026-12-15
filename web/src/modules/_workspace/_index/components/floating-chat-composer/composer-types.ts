import type { AiCreationModel } from "@pudans-dev/api-client";

import {
    type AiCreationParameterDefinition,
    SAFE_VIDEO_DURATION_SECONDS,
    creationParameterDefinitions,
    nearestNumber,
    safeVideoResolution,
} from "../../composables/_creation-parameters";
import type { PromptRiskCheckInput, PromptRiskCheckResult } from "../../composables/_prompt-risk";
import type { AiChatComposerFeatureKind } from "../ai-chat-composer/chat-input-types";
import {
    type ComposerTemplateAudioSettings,
    type ComposerTemplateUsageStatus,
    VIDEO_TOOL_MODES,
    canUseTemplate,
    composerModelsForToolMode,
    composerTemplateAudioSettings,
    composerTemplateBoolean,
    composerTemplateFrameRole,
    composerTemplateMediaMode,
    composerTemplateModelId,
    composerTemplateNotice,
    composerTemplateNumber,
    composerTemplatePrompt,
    composerTemplateUsageStatus,
    composerToolModeForTemplate,
    resolveTemplateUsage,
} from "./composer-template";

export {
    type ComposerTemplateUsageStatus,
    canUseTemplate,
    composerModelsForToolMode,
    composerTemplateAudioSettings,
    composerTemplateBoolean,
    composerTemplateFrameRole,
    composerTemplateMediaMode,
    composerTemplateModelId,
    composerTemplateNotice,
    composerTemplateNumber,
    composerTemplatePrompt,
    composerTemplateUsageStatus,
    composerToolModeForTemplate,
    resolveTemplateUsage,
};

export type ComposerMediaMode = "audio" | "image" | "video";

const IMAGE_TOOL_MODES = ["default"] as const;

const AUDIO_TOOL_MODES = ["default"] as const;

export type ComposerToolMode =
    (typeof VIDEO_TOOL_MODES)[number] | (typeof IMAGE_TOOL_MODES)[number] | (typeof AUDIO_TOOL_MODES)[number];

const BACKGROUND_LABELS: Readonly<Record<string, string>> = {
    auto: "自动",
    opaque: "不透明",
    transparent: "透明",
};

export type ComposerBackground = string;

export type ComposerSettingsValue = {
    background: ComposerBackground;
    duration: number;
    previewMode: boolean;
    ratio: string;
    resolution: string;
};

export type ComposerAudioSettingsValue = ComposerTemplateAudioSettings;

export type ComposerModelValue = string;

export type ComposerModelOption = {
    description?: string;
    id: string;
    isDefault?: boolean;
    label: string;
    model?: AiCreationModel;
    parameterKeys?: readonly string[];
    provider?: string;
    requestId?: string;
    supportedModes?: readonly string[];
};

export type ComposerModelReference = string | ComposerModelOption | undefined;

export type ComposerTemplatePreset = {
    audioEnabled?: boolean;
    frameRole?: "first" | "last";
    key: string;
    mediaMode: "image" | "video";
    modelId?: string;
    operation?: string;
    fallbackNotice?: string;
    notice?: string;
    prompt: string;
    settings?: Partial<ComposerSettingsValue> & Record<string, unknown>;
    settingsPolicy?: "default" | "safe-fallback";
    templateId?: string;
    toolMode?: ComposerToolMode;
};

export type ComposerSubmission = {
    audioEnabled: boolean;
    audioSettings: ComposerAudioSettingsValue;
    files: File[];
    frameRole?: "first" | "last";
    mediaMode: ComposerMediaMode;
    modelId: string;
    multiCamera: boolean;
    parameterKeys?: readonly string[];
    prompt: string;
    quantity: number;
    requestId?: string;
    settings: ComposerSettingsValue;
    templateId?: string;
    toolMode: ComposerToolMode;
};

export type ComposerPromptRiskCheck = (
    input: PromptRiskCheckInput,
    signal?: AbortSignal,
) => Promise<PromptRiskCheckResult>;

export const DEFAULT_COMPOSER_MEDIA_MODE: ComposerMediaMode = "video";
const DEFAULT_COMPOSER_TOOL_MODE: ComposerToolMode = "text";
const DEFAULT_COMPOSER_IMAGE_TOOL_MODE: ComposerToolMode = "default";
const FALLBACK_BACKGROUND: ComposerBackground = "auto";

const SAFE_IMAGE_AREA = 1024 * 1024;

export const DEFAULT_COMPOSER_AUDIO_SETTINGS: ComposerAudioSettingsValue = {
    speed: 1,
    volume: 50,
};

export const COMPOSER_AUDIO_EMOTION_TAGS = ["悲伤", "惊叹", "深沉大声呐喊", "颤抖", "愤怒", "兴奋"] as const;
export const COMPOSER_AUDIO_ACTION_TAGS = ["倒吸一口气", "叹息", "清嗓", "咯咯笑", "大笑", "咳嗽"] as const;
export const COMPOSER_AUDIO_TAGS = [...COMPOSER_AUDIO_EMOTION_TAGS, ...COMPOSER_AUDIO_ACTION_TAGS];

export function getComposerToolModes(mediaMode: ComposerMediaMode): readonly ComposerToolMode[] {
    if (mediaMode === "video") {
        return VIDEO_TOOL_MODES;
    }

    return mediaMode === "image" ? IMAGE_TOOL_MODES : AUDIO_TOOL_MODES;
}

export function getDefaultComposerToolMode(mediaMode: ComposerMediaMode): ComposerToolMode {
    return mediaMode === "video" ? DEFAULT_COMPOSER_TOOL_MODE : DEFAULT_COMPOSER_IMAGE_TOOL_MODE;
}

// 优先选中管理员配置的默认模型，缺失时回落到首个可用模型。
export function preferredComposerModelOption(models: readonly ComposerModelOption[]): ComposerModelOption | undefined {
    return models.find((option) => option.isDefault) ?? models[0];
}

export function findComposerModelOption(
    models: readonly ComposerModelOption[],
    modelId?: string | null,
): ComposerModelOption | undefined {
    const normalized = modelId?.trim().toLowerCase();

    if (!normalized) {
        return undefined;
    }

    return models.find(
        (model) => model.id.toLowerCase() === normalized || model.requestId?.trim().toLowerCase() === normalized,
    );
}

type ComposerReferenceLimits = {
    audios?: number;
    images?: number;
    total?: number;
    videos?: number;
};

export function composerInputHint(
    model: ComposerModelReference,
    mediaMode: ComposerMediaMode,
    toolMode: ComposerToolMode,
): string | undefined {
    if (mediaMode !== "video") {
        if (mediaMode === "image" && toolMode === "default") {
            const images = modelLimitMax(model, "referenceCount");
            return images ? `如需参考图，最多 ${images} 张。` : undefined;
        }
        return undefined;
    }
    if (toolMode === "text") {
        return "纯文本生成不携带输入素材；上传素材会自动切换到参考模式。";
    }
    if (toolMode === "frame") {
        return "首尾帧生成需要 1 到 2 张图片。";
    }
    if (toolMode === "motion") {
        return "动作模仿需要 1 张角色图片和 1 段动作视频。";
    }
    if (toolMode === "continue") {
        return "视频续写仅支持 1 段输入视频。";
    }
    const limits = composerVideoReferenceLimits(model);
    if (!limits) {
        return undefined;
    }
    if (toolMode === "edit") {
        return `主视频仅限 1 段。${formatReferenceLimits(model, limits)}`;
    }
    if (toolMode === "reference") {
        return formatReferenceLimits(model, limits);
    }
    return undefined;
}

function composerVideoReferenceLimits(model: ComposerModelReference): ComposerReferenceLimits | undefined {
    if (!model || typeof model === "string") {
        return undefined;
    }
    const logicalName = model.model?.logicalName?.toLowerCase() ?? "";
    if (logicalName.includes("happywan")) {
        return { audios: 10, images: 50, total: 70, videos: 10 };
    }
    if (logicalName.includes("minimax-h3")) {
        return { audios: 3, images: 9, total: 9, videos: 3 };
    }
    const total = modelLimitMax(model, "referenceCount");
    return total ? { total } : undefined;
}

function formatReferenceLimits(model: ComposerModelReference, limits: ComposerReferenceLimits): string {
    const label = model && typeof model !== "string" ? model.label?.trim() || "当前模型" : "当前模型";
    const parts: string[] = [];
    if (limits.total) {
        parts.push(`总素材最多 ${limits.total} 个`);
    }
    if (limits.images) {
        parts.push(`图片最多 ${limits.images} 张`);
    }
    if (limits.videos) {
        parts.push(`视频最多 ${limits.videos} 段`);
    }
    if (limits.audios) {
        parts.push(`音频最多 ${limits.audios} 段`);
    }
    return parts.length === 0 ? "" : `${label}：${parts.join("、")}。`;
}

function modelLimitMax(model: ComposerModelReference, key: string): number | undefined {
    if (!model || typeof model === "string") {
        return undefined;
    }
    const limit = model.model?.limits?.[key];
    if (!limit || typeof limit !== "object" || !("max" in limit)) {
        return undefined;
    }
    const max = (limit as { max?: unknown }).max;
    return typeof max === "number" ? max : undefined;
}

export function getComposerBackgroundLabel(background: ComposerBackground): string {
    return BACKGROUND_LABELS[background] ?? background;
}

function composerFeatureKind(mediaMode: ComposerMediaMode): AiChatComposerFeatureKind | null {
    if (mediaMode === "image" || mediaMode === "video") {
        return mediaMode;
    }
    if (mediaMode === "audio") {
        return "podcast";
    }

    return null;
}

function composerDefinitions(
    model: ComposerModelReference,
    mediaMode: ComposerMediaMode,
): readonly AiCreationParameterDefinition[] {
    if (!model || typeof model === "string" || !model.model) {
        return [];
    }

    return creationParameterDefinitions(model.model, composerFeatureKind(mediaMode));
}

function composerParameter(
    model: ComposerModelReference,
    mediaMode: ComposerMediaMode,
    key: string,
): AiCreationParameterDefinition | undefined {
    return composerDefinitions(model, mediaMode).find((parameter) => parameter.key === key);
}

function composerParameterOptionValues(parameter: AiCreationParameterDefinition | undefined): readonly string[] {
    return (parameter?.options ?? []).map((option) => option.value);
}

export function composerBackgroundOptions(
    model: ComposerModelReference,
    mediaMode: ComposerMediaMode,
): readonly { label: string; value: string }[] {
    return composerParameter(model, mediaMode, "background")?.options ?? [];
}

function composerParameterKeys(model: ComposerModelReference, mediaMode: ComposerMediaMode): readonly string[] {
    if (!model || typeof model === "string") {
        return [];
    }
    if (model.parameterKeys) {
        return model.parameterKeys;
    }

    return composerDefinitions(model, mediaMode).map((parameter) => parameter.key);
}

export function composerHasParameter(
    model: ComposerModelReference,
    mediaMode: ComposerMediaMode,
    key: string,
): boolean {
    return composerParameterKeys(model, mediaMode).includes(key);
}

export function composerResolutionKey(
    model: ComposerModelReference,
    mediaMode: ComposerMediaMode,
): "resolution" | "size" {
    return composerHasParameter(model, mediaMode, "size") ? "size" : "resolution";
}

export function composerHasSettings(model: ComposerModelReference, mediaMode: ComposerMediaMode): boolean {
    return ["resolution", "size", "ratio", "duration", "background", "previewMode"].some((key) =>
        composerHasParameter(model, mediaMode, key),
    );
}

export function composerResolutionOptions(
    model: ComposerModelReference,
    mediaMode: ComposerMediaMode,
): readonly string[] {
    const key = composerResolutionKey(model, mediaMode);

    return composerParameterOptionValues(composerParameter(model, mediaMode, key));
}

export function composerRatioOptions(
    model: ComposerModelReference,
    mediaMode: ComposerMediaMode,
    toolMode?: ComposerToolMode,
): readonly string[] {
    const options = composerParameterOptionValues(composerParameter(model, mediaMode, "ratio"));

    if (mediaMode === "video" && (toolMode === "text" || toolMode === "frame")) {
        return options.filter((option) => option !== "adaptive");
    }

    return options;
}

export function composerLanguageOptions(
    model: ComposerModelReference,
    mediaMode: ComposerMediaMode,
): readonly { label: string; value: string }[] {
    return composerParameter(model, mediaMode, "language")?.options ?? [];
}

export type ComposerNumberRange = {
    defaultValue: number;
    max: number;
    min: number;
    step: number;
};

export function composerDurationBounds(
    model: ComposerModelReference,
    mediaMode: ComposerMediaMode,
): ComposerNumberRange {
    const parameter = composerParameter(model, mediaMode, "duration");
    const declared = typeof parameter?.defaultValue === "number" ? parameter.defaultValue : undefined;
    const min = parameter?.min ?? declared ?? 1;
    const max = parameter?.max ?? declared ?? min;

    return {
        defaultValue: declared !== undefined && declared >= min && declared <= max ? declared : min,
        max: Math.max(min, max),
        min,
        step: parameter?.step && parameter.step > 0 ? parameter.step : 1,
    };
}

export function composerQuantityLimit(model: ComposerModelReference, mediaMode: ComposerMediaMode): number {
    if (mediaMode !== "image" || !composerHasParameter(model, mediaMode, "quantity")) {
        return 1;
    }

    const parameter = composerParameter(model, mediaMode, "quantity");

    return Math.max(1, parameter?.max ?? composerNumericOptionMax(parameter) ?? 1);
}

export function normalizeComposerQuantity(
    model: ComposerModelReference,
    mediaMode: ComposerMediaMode,
    quantity: number | undefined,
): number {
    if (mediaMode !== "image" || !composerHasParameter(model, mediaMode, "quantity")) {
        return 1;
    }

    const parameter = composerParameter(model, mediaMode, "quantity");
    const min = Math.max(1, parameter?.min ?? 1);
    const limit = composerQuantityLimit(model, mediaMode);
    const declared = typeof parameter?.defaultValue === "number" ? parameter.defaultValue : undefined;
    const fallback = declared !== undefined ? Math.min(limit, Math.max(min, declared)) : min;
    const parsed =
        typeof quantity === "number" && Number.isFinite(quantity) && quantity > 0 ? Math.round(quantity) : fallback;

    return Math.min(limit, Math.max(min, parsed));
}

export function composerDefaultSettings(
    mediaMode: ComposerMediaMode,
    model: ComposerModelReference,
    toolMode?: ComposerToolMode,
): ComposerSettingsValue {
    const backgroundParameter = composerParameter(model, mediaMode, "background");
    const ratioOptions = composerRatioOptions(model, mediaMode, toolMode);
    const ratioParameter = composerParameter(model, mediaMode, "ratio");
    const declaredRatio = textValue(ratioParameter?.defaultValue);
    const ratio =
        declaredRatio && ratioOptions.includes(declaredRatio)
            ? declaredRatio
            : ratioOptions.includes("16:9")
              ? "16:9"
              : (ratioOptions[0] ?? "");
    const resolutionOptions = composerResolutionOptions(model, mediaMode);
    const resolution =
        mediaMode === "video"
            ? safeVideoResolution(resolutionOptions, undefined)
            : safeImageResolution(resolutionOptions, undefined, ratio);
    const backgroundParameterValue = textValue(backgroundParameter?.defaultValue);

    return {
        background:
            backgroundParameterValue &&
            (backgroundParameter?.options ?? []).some((option) => option.value === backgroundParameterValue)
                ? backgroundParameterValue
                : (backgroundParameter?.options[0]?.value ?? FALLBACK_BACKGROUND),
        duration: normalizeComposerDuration(model, mediaMode, undefined),
        previewMode: false,
        ratio,
        resolution,
    };
}

export function normalizeComposerSettings(
    mediaMode: ComposerMediaMode,
    model: ComposerModelReference,
    value: ComposerSettingsValue,
    toolMode?: ComposerToolMode,
): ComposerSettingsValue {
    const defaults = composerDefaultSettings(mediaMode, model, toolMode);
    const resolutionOptions = composerResolutionOptions(model, mediaMode);
    const ratioOptions = composerRatioOptions(model, mediaMode, toolMode);
    const backgroundOptions = composerBackgroundOptions(model, mediaMode);

    return {
        background:
            backgroundOptions.length === 0
                ? defaults.background
                : backgroundOptions.some((option) => option.value === value.background)
                  ? value.background
                  : defaults.background,
        duration: normalizeComposerDuration(model, mediaMode, value.duration),
        previewMode: value.previewMode,
        ratio: ratioOptions.includes(value.ratio) ? value.ratio : defaults.ratio,
        resolution: resolutionOptions.includes(value.resolution) ? value.resolution : defaults.resolution,
    };
}

// 做同款只接受模型可用的参数，缺失分辨率时优先回落到低风险的 720P 档
export function composerRemixSettings(
    mediaMode: "image" | "video",
    model: ComposerModelReference,
    source: Partial<Pick<ComposerSettingsValue, "background" | "duration" | "ratio" | "resolution">>,
    toolMode?: ComposerToolMode,
): ComposerSettingsValue {
    const defaults = composerDefaultSettings(mediaMode, model, toolMode);
    const ratioOptions = composerRatioOptions(model, mediaMode, toolMode);
    const requestedRatio = normalizeComposerRatio(source.ratio);
    const ratio = requestedRatio && ratioOptions.includes(requestedRatio) ? requestedRatio : defaults.ratio;
    const resolutionOptions = composerResolutionOptions(model, mediaMode);
    const resolution =
        mediaMode === "video"
            ? safeVideoResolution(resolutionOptions, source.resolution)
            : safeImageResolution(resolutionOptions, source.resolution, ratio);
    const duration =
        mediaMode === "video" ? normalizeComposerDuration(model, mediaMode, source.duration) : defaults.duration;

    return normalizeComposerSettings(
        mediaMode,
        model,
        {
            background: source.background ?? defaults.background,
            duration,
            previewMode: false,
            ratio,
            resolution,
        },
        toolMode,
    );
}

function composerNumericOptionMax(parameter: AiCreationParameterDefinition | undefined): number | undefined {
    const values = (parameter?.options ?? []).flatMap((option) => {
        const parsed = Number(option.value);

        return Number.isFinite(parsed) ? [parsed] : [];
    });

    return values.length > 0 ? Math.max(...values) : undefined;
}

const IMAGE_RESOLUTION_RANK: Record<string, number> = {
    "1K": 0,
    "2K": 1,
    "4K": 2,
};

function normalizeComposerRatio(value: string | undefined): string | undefined {
    const normalized = value
        ?.trim()
        .replace("：", ":")
        .replace(/\s*\/\s*/g, ":")
        .replace(/\s*:\s*/g, ":");

    return normalized && (normalized.includes(":") || normalized === "auto" || normalized === "adaptive")
        ? normalized
        : undefined;
}

function normalizePixelSize(value: string | undefined): string | undefined {
    return value?.trim().replace(/[xX×]/g, "*").replace(/\s+/g, "");
}

function parsePixelArea(value: string): { height: number; width: number } | undefined {
    const [width, height] = value.split("*").map(Number);

    return Number.isFinite(width) && Number.isFinite(height) && width > 0 && height > 0 ? { height, width } : undefined;
}

function parseComposerRatio(value: string | undefined): { height: number; width: number } | undefined {
    const [width, height] = value?.split(":").map(Number) ?? [];

    return Number.isFinite(width) && Number.isFinite(height) && width > 0 && height > 0 ? { height, width } : undefined;
}

function safeImageResolution(options: readonly string[], requested: string | undefined, ratio: string): string {
    const normalized = normalizePixelSize(requested)?.toUpperCase();

    if (normalized) {
        const exact = options.find((option) => option.toUpperCase() === normalized);

        if (exact) {
            return exact;
        }
    }

    const pixelOptions = options.flatMap((option) => {
        const area = parsePixelArea(option);

        return area ? [{ area, option }] : [];
    });

    if (pixelOptions.length > 0) {
        const target = parseComposerRatio(ratio);
        const matching = target
            ? pixelOptions.filter(
                  ({ area }) => Math.abs(area.width / area.height - target.width / target.height) < 0.01,
              )
            : [];
        const candidates = matching.length > 0 ? matching : pixelOptions;
        const atLeastSafeArea = candidates.filter(({ area }) => area.width * area.height >= SAFE_IMAGE_AREA);

        if (atLeastSafeArea.length > 0) {
            return atLeastSafeArea.reduce((smallest, candidate) =>
                candidate.area.width * candidate.area.height < smallest.area.width * smallest.area.height
                    ? candidate
                    : smallest,
            ).option;
        }

        return candidates.reduce((largest, candidate) =>
            candidate.area.width * candidate.area.height > largest.area.width * largest.area.height
                ? candidate
                : largest,
        ).option;
    }

    const ranked = options.flatMap((option) => {
        const rank = IMAGE_RESOLUTION_RANK[option.toUpperCase()];

        return rank === undefined ? [] : [{ option, rank }];
    });
    const sorted = ranked.sort((left, right) => left.rank - right.rank);
    const floor = IMAGE_RESOLUTION_RANK["1K"];

    return sorted.find((entry) => entry.rank >= floor)?.option ?? sorted[sorted.length - 1]?.option ?? options[0] ?? "";
}

function composerDurationOptions(model: ComposerModelReference, mediaMode: ComposerMediaMode): readonly number[] {
    const parameter = composerParameter(model, mediaMode, "duration");
    const declared = (parameter?.options ?? []).flatMap((option) => {
        const parsed = Number(option.value);

        return Number.isFinite(parsed) ? [parsed] : [];
    });

    if (declared.length > 0) {
        return [...new Set(declared)].sort((left, right) => left - right);
    }

    const bounds = composerDurationBounds(model, mediaMode);

    return Array.from(
        { length: Math.floor((bounds.max - bounds.min) / bounds.step) + 1 },
        (_, index) => bounds.min + index * bounds.step,
    );
}

function normalizeComposerDuration(
    model: ComposerModelReference,
    mediaMode: ComposerMediaMode,
    duration: number | undefined,
): number {
    const bounds = composerDurationBounds(model, mediaMode);
    const options = composerDurationOptions(model, mediaMode);
    const preferred =
        mediaMode === "video"
            ? Math.min(bounds.max, Math.max(bounds.min, SAFE_VIDEO_DURATION_SECONDS))
            : bounds.defaultValue;
    const fallback = nearestNumber(preferred, options);
    const parsed =
        typeof duration === "number" && Number.isFinite(duration) && duration > 0 ? Math.round(duration) : fallback;
    const bounded = parsed < bounds.min || parsed > bounds.max ? fallback : parsed;

    return nearestNumber(bounded, options);
}

function textValue(value: unknown): string | undefined {
    if (typeof value === "string" && value.trim()) {
        return value.trim();
    }
    if (typeof value === "number" && Number.isFinite(value)) {
        return String(value);
    }

    return undefined;
}
