export const CREATE_SECTIONS = {
    activities: "activities",
    discover: "discover",
    templates: "templates",
} as const;

export const CREATE_PAGE_SIZE = 24;

export type CreateSection = (typeof CREATE_SECTIONS)[keyof typeof CREATE_SECTIONS];

const CREATE_SECTION_VALUES: readonly string[] = Object.values(CREATE_SECTIONS);

export const CREATE_CATEGORY_QUERY_KEY = ["index", "creation", "categories"] as const;

export const CREATE_PUBLIC_WORKS_QUERY_KEY = ["index", "creation", "public-works"] as const;

export const CREATE_MY_PUBLISHED_WORKS_QUERY_KEY = ["index", "creation", "my-published-works"] as const;

export const CREATE_RESULT_ASSETS_QUERY_KEY = ["index", "assets", "creation-results"] as const;

export const CREATE_GENERATION_RESULTS_QUERY_KEY = ["index", "creation", "generation-results-batch"] as const;

export const CREATE_GENERATION_FILE_URLS_QUERY_KEY = ["index", "creation", "generation-file-urls-batch"] as const;

export const CREATE_TEMPLATES_QUERY_ROOT = ["index", "creation", "templates"] as const;

export const CREATE_MY_TEMPLATES_QUERY_KEY = [...CREATE_TEMPLATES_QUERY_ROOT, "mine"] as const;

export const CREATE_MEDIA_FILTERS = [
    { key: "ALL", label: "全部" },
    { key: "VIDEO", label: "视频" },
    { key: "IMAGE", label: "图片" },
    { key: "AUDIO", label: "音频" },
] as const;

export type CreateMediaFilter = (typeof CREATE_MEDIA_FILTERS)[number]["key"];

const SUPPORTED_OPERATIONS = new Set([
    "text",
    "reference",
    "frame",
    "edit",
    "motion",
    "continue",
    "upscale",
    "watermark",
    "lip_sync",
    "sound_effect",
    "depth_map",
    "speech",
]);

export function visibleCreateMediaFilters(
    mediaModes: readonly string[],
): readonly (typeof CREATE_MEDIA_FILTERS)[number][] {
    const available = new Set(mediaModes);

    return CREATE_MEDIA_FILTERS.filter((filter) => filter.key === "ALL" || available.has(filter.key.toLowerCase()));
}

export function resolveCreationOperation(
    mediaMode: "audio" | "image" | "video",
    toolMode: string,
    hasInput: boolean,
    modelSupportedModes?: readonly string[],
): string | null {
    const supported = new Set(modelSupportedModes ?? []);

    if (supported.size === 0) {
        return null;
    }
    if (mediaMode === "audio") {
        return toolMode === "default" && !hasInput && supported.has("speech") ? "speech" : null;
    }
    if (toolMode !== "default" && !SUPPORTED_OPERATIONS.has(toolMode)) {
        return null;
    }

    const defaultOperation = mediaMode === "image" ? (hasInput ? "edit" : "text") : hasInput ? "reference" : "text";
    const textWithInput = toolMode === "text" && hasInput;
    const operation = toolMode === "default" || textWithInput ? defaultOperation : toolMode;

    return supported.has(operation) ? operation : null;
}

export function isCreateSection(value: string): value is CreateSection {
    return CREATE_SECTION_VALUES.includes(value);
}
