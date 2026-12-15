import type { GenerationTaskSummary } from "@pudans-dev/api-client";
import type { QueryClient } from "@tanstack/react-query";

import { creationModelsForFeature, resolveCreationModel } from "../components/ai-chat-composer/chat-input-catalog";
import type { AiChatComposerFeatureKind, AiChatComposerRequest } from "../components/ai-chat-composer/chat-input-types";
import { resolveCreationOperation } from "../modules/create/composables/_create";
import {
    CREATION_CATALOG_QUERY_KEY,
    creationSettings,
    getCreationCatalog,
    startCreationGeneration,
} from "../modules/create/composables/_generation";
import { creationModelDefaultSettings, safeCreationSettings } from "./_creation-parameters";

type CreationMediaMode = "audio" | "image" | "video";

// 对话与工作区共用同一条真实生成链路，只替换会话标识。
export async function startComposerGeneration(
    queryClient: QueryClient,
    sessionId: string,
    request: AiChatComposerRequest,
    mediaMode: CreationMediaMode,
    capsuleKind: AiChatComposerFeatureKind,
): Promise<GenerationTaskSummary & { id: string }> {
    const catalog = await queryClient.fetchQuery({
        queryKey: CREATION_CATALOG_QUERY_KEY,
        queryFn: getCreationCatalog,
        staleTime: 60_000,
    });
    const mode = catalog.mediaModes?.find((item) => item.id === mediaMode);

    if (!mode) {
        throw new Error("当前工作区未配置该生成类型。");
    }

    const model = resolveCreationModel(creationModelsForFeature(catalog, capsuleKind), request.params)?.model;

    if (!model?.id) {
        throw new Error("未找到可用的生成模型，请刷新后重试。");
    }

    const hasInput = request.files.length > 0;
    const toolMode = mediaMode === "video" ? (hasInput ? "reference" : "text") : "default";
    const operation = resolveCreationOperation(mediaMode, toolMode, hasInput, model.supportedModes);

    if (!operation) {
        throw new Error("当前生成方式不在模型的可用操作范围内。");
    }

    const parameterKeys = (model.params ?? []).flatMap((parameter) =>
        typeof parameter.key === "string" ? [parameter.key] : [],
    );
    const defaults = creationModelDefaultSettings(model, mediaMode === "audio" ? "podcast" : capsuleKind);
    const duration = Number.parseInt(request.params.duration ?? "", 10);
    const settings = safeCreationSettings(
        model,
        mediaMode === "audio" ? "podcast" : capsuleKind,
        creationSettings({
            audioEnabled: request.params.audio ?? (typeof defaults.audio === "boolean" ? defaults.audio : true),
            audioSettings: {
                backgroundPrompt: undefined,
                language: undefined,
                speed: typeof defaults.rate === "number" ? defaults.rate : 1,
                voiceId: request.params.voice,
                volume: typeof defaults.volume === "number" ? defaults.volume : 50,
            },
            mediaMode,
            multiCamera: false,
            operation,
            parameterKeys,
            provider: model.provider,
            quantity: request.params.quantity ?? (typeof defaults.quantity === "number" ? defaults.quantity : 1),
            settings: {
                background:
                    request.params.background ?? (typeof defaults.background === "string" ? defaults.background : ""),
                duration:
                    Number.isFinite(duration) && duration > 0
                        ? duration
                        : typeof defaults.duration === "number"
                          ? defaults.duration
                          : 0,
                previewMode:
                    request.params.previewMode ??
                    (typeof defaults.previewMode === "boolean" ? defaults.previewMode : false),
                ratio: request.params.ratio ?? (typeof defaults.ratio === "string" ? defaults.ratio : ""),
                resolution:
                    request.params.resolution ?? (typeof defaults.resolution === "string" ? defaults.resolution : ""),
                size: request.params.size,
            },
        }),
    );
    const task = await startCreationGeneration({
        files: request.files,
        mediaMode,
        modelId: model.id,
        operation,
        prompt: request.prompt,
        sessionId,
        settings,
    });

    if (!task.id) {
        throw new Error("生成任务响应缺少任务标识。");
    }

    return { ...task, id: task.id };
}
