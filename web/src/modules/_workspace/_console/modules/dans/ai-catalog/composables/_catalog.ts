import type { CatalogEntry } from "../../composables/_dans";

export const CATALOG_KIND_OPTIONS = [
    { label: "全部目录", value: "all" },
    { label: "创作媒体模式", value: "creation_media_mode" },
    { label: "创作操作", value: "creation_operation" },
    { label: "创作参数", value: "creation_parameter_option" },
    { label: "理解维度", value: "understanding_dimension" },
    { label: "记忆类型", value: "memory_type" },
    { label: "记忆层级", value: "memory_layer" },
    { label: "资产类型", value: "asset_kind" },
    { label: "资产来源", value: "asset_source" },
    { label: "沙箱提供商", value: "sandbox_provider" },
    { label: "沙箱环境镜像", value: "sandbox_template" },
    { label: "沙箱资源规格", value: "sandbox_resource_profile" },
    { label: "聊天回答模式", value: "chat_answer_mode" },
    { label: "聊天推理等级", value: "chat_reasoning_level" },
    { label: "探索分类", value: "explore_category" },
    { label: "探索筛选", value: "explore_filter" },
] as const;

const SYSTEM_MANAGED_CATALOG_KINDS = [
    "creation_media_mode",
    "creation_operation",
    "creation_parameter_option",
] as const;

export const CATALOG_MANAGEABLE_KIND_OPTIONS = CATALOG_KIND_OPTIONS.filter(
    (option) => option.value !== "all" && !(SYSTEM_MANAGED_CATALOG_KINDS as readonly string[]).includes(option.value),
);

export const CATALOG_STATUS_OPTIONS = [
    { label: "全部状态", value: "all" },
    { label: "启用", value: "enabled" },
    { label: "停用", value: "disabled" },
] as const;

export type CatalogEntryState = "active" | "disabled" | "expired" | "pending";

type CatalogEntryStateInput = Pick<CatalogEntry, "enabled" | "validFrom" | "validTo">;

export const SYSTEM_MANAGED_CATALOG_NOTICE = "系统能力自动生成，不支持后台维护";

export const CATALOG_ENTRY_RISK_NOTICE = "停用或移除展示后，可能影响相关功能入口或分类筛选；不会删除底层业务数据。";

export const CATALOG_ENTRY_LAST_USABLE_NOTICE = "该目录类型至少需要保留一个可用项，无法停用或移除最后一项。";

export function isSystemManagedCatalogKind(kind?: string): boolean {
    return (SYSTEM_MANAGED_CATALOG_KINDS as readonly string[]).includes(kind ?? "");
}

export function catalogDisableActionLabel(kind?: string): "停用" | "移除展示" {
    return kind === "explore_category" ? "移除展示" : "停用";
}

export function catalogKindLabel(kind?: string): string {
    return CATALOG_KIND_OPTIONS.find((item) => item.value === kind)?.label ?? kind ?? "未设置";
}

export function catalogEntryState(entry: CatalogEntryStateInput, now = Date.now()): CatalogEntryState {
    if (entry.enabled === false) {
        return "disabled";
    }

    const validFrom = entry.validFrom ? Date.parse(entry.validFrom) : Number.NaN;
    if (Number.isFinite(validFrom) && validFrom > now) {
        return "pending";
    }

    const validTo = entry.validTo ? Date.parse(entry.validTo) : Number.NaN;
    if (Number.isFinite(validTo) && validTo <= now) {
        return "expired";
    }

    return "active";
}

export function catalogUpdateWouldRemoveLastUsableEntry(
    entries: readonly CatalogEntry[],
    entry: CatalogEntry,
    next: CatalogEntryStateInput,
    now = Date.now(),
): boolean {
    if (catalogEntryState(entry, now) !== "active" || catalogEntryState(next, now) === "active") {
        return false;
    }

    return !entries.some(
        (other) =>
            other.id !== entry.id &&
            other.catalogKind === entry.catalogKind &&
            catalogEntryState(other, now) === "active",
    );
}

export function catalogUpdateShortensValidity(entry: CatalogEntryStateInput, next: CatalogEntryStateInput): boolean {
    const currentEnd = entry.validTo ? Date.parse(entry.validTo) : Number.POSITIVE_INFINITY;
    const nextEnd = next.validTo ? Date.parse(next.validTo) : Number.POSITIVE_INFINITY;

    return Number.isFinite(nextEnd) && nextEnd < currentEnd;
}

export function catalogEntryStateLabel(state: CatalogEntryState): string {
    if (state === "disabled") {
        return "停用";
    }
    if (state === "pending") {
        return "待生效";
    }
    if (state === "expired") {
        return "已失效";
    }

    return "启用";
}
