import { useCallback } from "react";

import { useRouter } from "next/navigation";

import { useQuery } from "@tanstack/react-query";

import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import type { ComposerTemplatePreset } from "@/modules/_workspace/_index/components/floating-chat-composer/composer-types";
import {
    creationModelLogicalId,
    safeCreationSettings,
} from "@/modules/_workspace/_index/composables/_creation-parameters";
import {
    CREATION_CATALOG_QUERY_KEY,
    getCreationCatalog,
} from "@/modules/_workspace/_index/modules/create/composables/_generation";
import { INDEX_PAGE_KEYS, indexPageHref } from "@/routes/(_workspace)/(_index)/paths";
import { setRemixPreset } from "@/stores/_workspace/remix-preset-store";

import type { ExploreItem } from "./_explore";

// 只有带提示词的图片或视频才能复用生成参数，音频暂不支持做同款。
function remixUnavailableReason(item: ExploreItem): string | undefined {
    if (item.kind !== "image" && item.kind !== "video") {
        return "该作品类型暂不支持一键做同款。";
    }
    if (!item.prompt?.trim()) {
        return "该作品未提供提示词，无法做同款。";
    }

    return undefined;
}

export function canRemixItem(item: ExploreItem): boolean {
    return !remixUnavailableReason(item);
}

// 预设只接受这四个键，其余参数由创作页按模型声明补齐。
function presetSettings(settings: Record<string, unknown>): ComposerTemplatePreset["settings"] {
    const result: NonNullable<ComposerTemplatePreset["settings"]> = {};

    if (typeof settings.background === "string") {
        result.background = settings.background;
    }
    if (typeof settings.duration === "number") {
        result.duration = settings.duration;
    }
    if (typeof settings.ratio === "string") {
        result.ratio = settings.ratio;
    }
    if (typeof settings.resolution === "string") {
        result.resolution = settings.resolution;
    }

    return result;
}

export function useWorkRemix() {
    const router = useRouter();
    const messagePrompt = useMessagePrompt();
    // 与创作页共用同一查询键，创作页已加载时不会重复请求。
    const catalogQuery = useQuery({ queryFn: getCreationCatalog, queryKey: CREATION_CATALOG_QUERY_KEY });

    return useCallback(
        (item: ExploreItem) => {
            const mediaMode = item.kind === "video" ? "video" : item.kind === "image" ? "image" : null;
            const prompt = item.prompt?.trim();

            if (!mediaMode || !prompt) {
                messagePrompt.warning(remixUnavailableReason(item) ?? "该作品暂不支持一键做同款。");
                return;
            }

            const ratio = item.aspectRatio?.trim();
            const resolution = item.resolution?.trim();
            const requested = {
                ...(ratio && ratio !== "—" ? { ratio } : {}),
                ...(resolution && resolution !== "—" ? { resolution } : {}),
                ...(mediaMode === "video" && item.durationMs && item.durationMs > 0
                    ? { duration: Math.max(1, Math.round(item.durationMs / 1000)) }
                    : {}),
            };
            const model = (catalogQuery.data?.mediaModes ?? [])
                .flatMap((mode) => mode.models ?? [])
                .find(
                    (candidate) =>
                        candidate.id === item.modelId ||
                        creationModelLogicalId(candidate) === item.modelId?.toLowerCase(),
                );
            // 原作者参数可能已越界或过期，回显前先按当前模型声明收敛，缺失时交由输入框兜底。
            const settings = model ? safeCreationSettings(model, mediaMode, requested) : requested;

            setRemixPreset({
                fallbackNotice: "原模型不可用，已改用当前默认模型。",
                key: crypto.randomUUID(),
                mediaMode,
                modelId: item.modelId ?? undefined,
                notice: "已载入同款参数，可直接生成。",
                prompt,
                settings: presetSettings(settings),
                settingsPolicy: "safe-fallback",
            });
            router.push(indexPageHref(INDEX_PAGE_KEYS.create));
        },
        [catalogQuery.data, messagePrompt, router],
    );
}
