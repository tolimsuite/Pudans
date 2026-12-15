export type AiChatComposerAddAction = "upload";

export type AiChatComposerCapsule = {
    id: string;
    kind: AiChatComposerFeatureKind;
    label: string;
    skillId?: string;
};

export type AiChatComposerFeatureKind = "document" | "image" | "podcast" | "skill" | "video";

export type AiChatComposerFeatureParams = {
    audio?: boolean;
    background?: string;
    duration?: string;
    model?: string;
    modelId?: string;
    previewMode?: boolean;
    quantity?: number;
    ratio?: string;
    resolution?: string;
    size?: string;
    voice?: string;
};

export type AiChatComposerPanel = "add" | "plugins" | "project" | null;

export type AiChatComposerRequest = {
    answerMode?: "chat" | "work";
    capsule: AiChatComposerCapsule | null;
    files: File[];
    modelId?: string;
    params: AiChatComposerFeatureParams;
    projectId?: string;
    prompt: string;
    reasoning?: string;
    skillId?: string;
    skills: AiChatComposerCapsule[];
    toolIds?: string[];
};

export type AiChatComposerVariant = "chat" | "work";

export type AiChatComposerSkill = {
    capability?: string;
    description?: string;
    group?: "shortcut" | "skill";
    id: string;
    kind: AiChatComposerFeatureKind;
    label: string;
    skillId?: string;
};

export function capsuleFromSkill(skill: AiChatComposerSkill): AiChatComposerCapsule {
    const skillId = skill.kind === "skill" ? skill.skillId : undefined;

    return {
        id: skillId ?? skill.id,
        kind: skill.kind,
        label: skill.label,
        skillId,
    };
}

export type AiChatComposerTool = "audio" | "chat" | "image" | "project" | "video";

export const AI_CHAT_FEATURE_PLACEHOLDERS: Record<AiChatComposerFeatureKind, string> = {
    document: "描述你需要的文档，例如：产品需求文档",
    image: "描述你想要的图片",
    podcast: "输入播客主题或上传文稿",
    skill: "描述你的需求，选中的技能会按你的要求输出",
    video: "描述你想要的视频",
};

export const AI_CHAT_TOOL_FEATURE: Partial<Record<AiChatComposerFeatureKind, AiChatComposerTool>> = {
    image: "image",
    podcast: "audio",
    video: "video",
};

export const AI_CHAT_TOOL_LABELS: Record<AiChatComposerTool, string> = {
    audio: "音频生成",
    chat: "对话",
    image: "图片生成",
    project: "项目",
    video: "视频生成",
};

export const AI_CHAT_TOOL_PLACEHOLDERS: Record<AiChatComposerTool, string> = {
    audio: AI_CHAT_FEATURE_PLACEHOLDERS.podcast,
    chat: "发消息或按住空格说话...",
    image: AI_CHAT_FEATURE_PLACEHOLDERS.image,
    project: "输入项目需求，整理任务和资料",
    video: AI_CHAT_FEATURE_PLACEHOLDERS.video,
};

export function featureKindForTool(tool: AiChatComposerTool): AiChatComposerFeatureKind | null {
    if (tool === "audio") {
        return "podcast";
    }
    if (tool === "image" || tool === "video") {
        return tool;
    }

    return null;
}
