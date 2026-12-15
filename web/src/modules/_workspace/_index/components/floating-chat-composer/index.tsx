"use client";

import { type ChangeEvent, startTransition, useEffect, useMemo, useRef, useState } from "react";

import { QueryClientProvider, useQueryClient } from "@tanstack/react-query";
import { type TdChatSenderParams } from "@tdesign-react/chat";
import { type Transition, motion } from "motion/react";

import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { createPreviewUrl, revokePreviewUrl } from "@/hooks/utils/use-object-url";
import type { CreationReference } from "@/stores/_workspace/creation-reference-store";

import {
    type PromptRiskCheckResult,
    PromptRiskClient,
    PromptRiskMonitor,
    PromptRiskSubmitGate,
    shouldShowPromptRiskWarning,
} from "../../composables/_prompt-risk";
import styles from "../../styles/floating-chat-composer.module.css";
import { ChatSenderWithSlots } from "../chat-sender-with-slots";
import { ComposerCollapsedBar } from "./composer-collapsed-bar";
import { ComposerFrameUpload } from "./composer-frame-upload";
import { ComposerModeBar } from "./composer-mode-bar";
import { ComposerMotionUpload } from "./composer-motion-upload";
import { ComposerSingleVideoUpload } from "./composer-single-video-upload";
import { ComposerToolbar } from "./composer-toolbar";
import {
    COMPOSER_AUDIO_TAGS,
    type ComposerAudioSettingsValue,
    type ComposerMediaMode,
    type ComposerModelOption,
    type ComposerModelValue,
    type ComposerPromptRiskCheck,
    type ComposerSettingsValue,
    type ComposerSubmission,
    type ComposerTemplatePreset,
    type ComposerToolMode,
    DEFAULT_COMPOSER_AUDIO_SETTINGS,
    DEFAULT_COMPOSER_MEDIA_MODE,
    composerDefaultSettings,
    composerInputHint,
    composerModelsForToolMode,
    composerRemixSettings,
    composerTemplateAudioSettings,
    composerTemplateBoolean,
    composerTemplateFrameRole,
    composerTemplateNotice,
    composerTemplateNumber,
    composerToolModeForTemplate,
    getComposerToolModes,
    getDefaultComposerToolMode,
    normalizeComposerQuantity,
    normalizeComposerSettings,
    preferredComposerModelOption,
} from "./composer-types";
import { ComposerUpload } from "./composer-upload";
import { PromptRiskNotice } from "./prompt-risk-notice";

const IMAGE_MAX_PROMPT_LENGTH = 20000;
const VIDEO_MAX_PROMPT_LENGTH = 5000;
const AUDIO_MAX_PROMPT_LENGTH = 5000;
const VIDEO_TEXT_PLACEHOLDER = "上传参考图片并输入文字，让 DANS 生成视频";
const IMAGE_DEFAULT_PLACEHOLDER = "描述您想让 DANS 创作的图片，例如：一张具有高级感的香水产品海报";
const REFERENCE_PLACEHOLDER =
    "上传参考图片、视频或音频，使用 DANS 创作或编辑视频，例如：将 @video1 中的人物替换为 @image1";
const FRAME_PLACEHOLDER = "描述您想让 DANS 在首帧和尾帧之间创作的内容";
const EDIT_VIDEO_PLACEHOLDER =
    "描述您想让 DANS 如何编辑这段视频，可附加参考图片或音频。输入 @ 可选择元素、图片或模式。";
const CONTINUE_PLACEHOLDER = "描述您想让 DANS 如何续写这段视频";
const MOTION_PLACEHOLDER = "上传角色图片和动作视频，让 DANS 为角色制作动画";
const AUDIO_PLACEHOLDER = "输入要转换为语音的文字，例如：欢迎使用 DANS 创作";
const AUDIO_TAG_PATTERN = /^【([^】]+)】/;
const COMPOSER_MODE_BAR_HEIGHT = 48;
const COMPOSER_HEIGHT_TRANSITION: Transition = { type: "spring", stiffness: 440, damping: 38, mass: 0.85 };
const DEFAULT_AVAILABLE_MEDIA_MODES: readonly ComposerMediaMode[] = ["video", "image"];
const EMPTY_MODEL_OPTIONS: readonly ComposerModelOption[] = [];
const EMPTY_MODELS_BY_MEDIA_MODE: Partial<Record<ComposerMediaMode, readonly ComposerModelOption[]>> = {};

type ChatAttachment = NonNullable<TdChatSenderParams["attachments"]>[number];

type FloatingChatComposerProps = {
    availableMediaModes?: readonly ComposerMediaMode[];
    creationReference?: CreationReference | null;
    defaultMediaMode?: ComposerMediaMode;
    modelsByMediaMode?: Partial<Record<ComposerMediaMode, readonly ComposerModelOption[]>>;
    modelsLoading?: boolean;
    onCheckPromptRisk?: ComposerPromptRiskCheck;
    onCreationReferenceApplied?: (key: string) => void;
    onSend?: (submission: ComposerSubmission) => Promise<void>;
    onTemplatePresetApplied?: (key: string) => void;
    placeholder?: string;
    placeholderOverride?: string;
    templatePreset?: ComposerTemplatePreset | null;
};

function composerPromptOperation(mediaMode: "image" | "video", toolMode: ComposerToolMode, hasInput: boolean): string {
    if (toolMode === "default" || (toolMode === "text" && hasInput)) {
        if (mediaMode === "image") {
            return hasInput ? "edit" : "text";
        }

        return hasInput ? "reference" : "text";
    }

    return toolMode;
}

function toAttachment(file: File): ChatAttachment {
    return {
        key: crypto.randomUUID(),
        name: file.name,
        raw: file,
        size: file.size,
        status: "success",
        type: file.type,
    };
}

function toPreviewAttachment(file: File): ChatAttachment {
    return { ...toAttachment(file), url: createPreviewUrl(file) };
}

function splitLeadingAudioTags(value: string): { content: string; tags: string[] } {
    const tags: string[] = [];
    let content = value;

    while (true) {
        const match = AUDIO_TAG_PATTERN.exec(content);
        const tag = match?.[1];

        if (!tag || !(COMPOSER_AUDIO_TAGS as readonly string[]).includes(tag)) {
            break;
        }

        tags.push(tag);
        content = content.slice(match[0].length);
    }

    return { content, tags };
}

function replaceLeadingAudioTags(value: string, tags: readonly string[]): string {
    const { content } = splitLeadingAudioTags(value);
    const prefix = tags.map((tag) => `【${tag}】`).join("");

    return `${prefix}${content}`;
}

function focusComposerInput(sender: HTMLElement | null): void {
    // TDesign 输入框位于两层 Shadow DOM 内，宿主的 focus 不会转发到真正的 textarea
    const textarea = sender?.shadowRoot
        ?.querySelector<HTMLElement>("t-textarea")
        ?.shadowRoot?.querySelector<HTMLTextAreaElement>("textarea");

    if (!textarea) {
        return;
    }

    textarea.focus({ preventScroll: true });
    textarea.setSelectionRange(textarea.value.length, textarea.value.length);
}

export function FloatingChatComposer({
    availableMediaModes = DEFAULT_AVAILABLE_MEDIA_MODES,
    creationReference = null,
    defaultMediaMode = DEFAULT_COMPOSER_MEDIA_MODE,
    modelsByMediaMode = EMPTY_MODELS_BY_MEDIA_MODE,
    modelsLoading = false,
    onCheckPromptRisk,
    onCreationReferenceApplied,
    onSend,
    onTemplatePresetApplied,
    placeholder = "上传参考素材并描述你想生成的内容",
    placeholderOverride,
    templatePreset = null,
}: FloatingChatComposerProps) {
    const initialMediaMode = availableMediaModes.includes(defaultMediaMode)
        ? defaultMediaMode
        : (availableMediaModes[0] ?? DEFAULT_COMPOSER_MEDIA_MODE);
    const initialToolMode = getDefaultComposerToolMode(initialMediaMode);
    const initialModelOption = preferredComposerModelOption(
        composerModelsForToolMode(
            modelsByMediaMode[initialMediaMode] ?? EMPTY_MODEL_OPTIONS,
            initialMediaMode,
            initialToolMode,
        ),
    );
    const initialModel = initialModelOption?.id ?? "";
    const queryClient = useQueryClient();
    const messagePrompt = useMessagePrompt();
    const [value, setValue] = useState("");
    const [attachments, setAttachments] = useState<ChatAttachment[]>([]);
    const [singleVideo, setSingleVideo] = useState<File | null>(null);
    const [firstFrame, setFirstFrame] = useState<File | null>(null);
    const [lastFrame, setLastFrame] = useState<File | null>(null);
    const [motionImage, setMotionImage] = useState<File | null>(null);
    const [motionVideo, setMotionVideo] = useState<File | null>(null);
    const [mediaMode, setMediaMode] = useState<ComposerMediaMode>(initialMediaMode);
    const [toolMode, setToolMode] = useState<ComposerToolMode>(initialToolMode);
    const [settings, setSettings] = useState<ComposerSettingsValue>(() =>
        composerDefaultSettings(initialMediaMode, initialModelOption, initialToolMode),
    );
    const [audioEnabled, setAudioEnabled] = useState(true);
    const [audioSettings, setAudioSettings] = useState<ComposerAudioSettingsValue>(DEFAULT_COMPOSER_AUDIO_SETTINGS);
    const [audioTags, setAudioTags] = useState<string[]>([]);
    const [multiCamera, setMultiCamera] = useState(false);
    const [model, setModel] = useState<ComposerModelValue>(initialModel);
    const [quantity, setQuantity] = useState(() =>
        normalizeComposerQuantity(initialModelOption, initialMediaMode, undefined),
    );
    const [promptRiskWarning, setPromptRiskWarning] = useState<PromptRiskCheckResult | null>(null);
    const [templateFrameRole, setTemplateFrameRole] = useState<"first" | "last" | undefined>();
    const [templateId, setTemplateId] = useState<string | undefined>();
    const [submitting, setSubmitting] = useState(false);
    const submittingRef = useRef(false);
    const [collapsed, setCollapsed] = useState(true);
    const appliedTemplateKeyRef = useRef<string | null>(null);
    const appliedCreationReferenceKeyRef = useRef<string | null>(null);
    const previousAttachmentsRef = useRef<ChatAttachment[]>([]);
    const [collapsedHeight, setCollapsedHeight] = useState(0);
    const [expandedHeight, setExpandedHeight] = useState(0);
    const collapsedLayerRef = useRef<HTMLDivElement>(null);
    const expandedLayerRef = useRef<HTMLDivElement>(null);
    const focusComposerOnExpandRef = useRef(false);
    const senderRef = useRef<HTMLElement>(null);
    const imageInputRef = useRef<HTMLInputElement>(null);
    const firstFrameInputRef = useRef<HTMLInputElement>(null);
    const lastFrameInputRef = useRef<HTMLInputElement>(null);
    const motionImageInputRef = useRef<HTMLInputElement>(null);
    const motionVideoInputRef = useRef<HTMLInputElement>(null);
    const referenceInputRef = useRef<HTMLInputElement>(null);
    const singleVideoInputRef = useRef<HTMLInputElement>(null);
    const videoInputRef = useRef<HTMLInputElement>(null);
    const promptRiskClient = useMemo(
        () =>
            new PromptRiskClient((input, signal) => {
                return onCheckPromptRisk
                    ? onCheckPromptRisk(input, signal)
                    : Promise.reject(new Error("提示词风险预检未配置。"));
            }),
        [onCheckPromptRisk],
    );
    const promptRiskMonitor = useMemo(
        () =>
            new PromptRiskMonitor(promptRiskClient, (result) => {
                setPromptRiskWarning(shouldShowPromptRiskWarning(result) ? result : null);
            }),
        [promptRiskClient],
    );
    const promptRiskGate = useMemo(() => new PromptRiskSubmitGate(promptRiskMonitor), [promptRiskMonitor]);

    useEffect(() => {
        const collapsedLayer = collapsedLayerRef.current;
        const expandedLayer = expandedLayerRef.current;

        if (!collapsedLayer || !expandedLayer) {
            return;
        }

        const updateHeights = () => {
            setCollapsedHeight(collapsedLayer.offsetHeight);
            setExpandedHeight(expandedLayer.offsetHeight);
        };
        const frame = requestAnimationFrame(updateHeights);
        const observer = new ResizeObserver(updateHeights);

        observer.observe(collapsedLayer);
        observer.observe(expandedLayer);

        return () => {
            cancelAnimationFrame(frame);
            observer.disconnect();
        };
    }, []);

    useEffect(() => {
        if (collapsed || !focusComposerOnExpandRef.current) {
            return;
        }

        focusComposerOnExpandRef.current = false;
        const frame = requestAnimationFrame(() => focusComposerInput(senderRef.current));

        return () => cancelAnimationFrame(frame);
    }, [collapsed]);

    useEffect(() => () => promptRiskMonitor.destroy(), [promptRiskMonitor]);

    useEffect(() => {
        if (!templatePreset || appliedTemplateKeyRef.current === templatePreset.key) {
            return;
        }

        if (!availableMediaModes.includes(templatePreset.mediaMode)) {
            return;
        }

        const presetToolMode = composerToolModeForTemplate(
            templatePreset.mediaMode,
            templatePreset.operation,
            templatePreset.toolMode,
        );
        const options = composerModelsForToolMode(
            modelsByMediaMode[templatePreset.mediaMode] ?? EMPTY_MODEL_OPTIONS,
            templatePreset.mediaMode,
            presetToolMode,
        );

        if (options.length === 0) {
            return;
        }

        const requestedModelId = templatePreset.modelId?.trim();
        const requestedModel = requestedModelId?.toLowerCase();
        const matchedOption = requestedModelId
            ? options.find(
                  (option) =>
                      option.id === requestedModelId ||
                      option.requestId === requestedModelId ||
                      option.id.toLowerCase() === requestedModel ||
                      option.requestId?.toLowerCase() === requestedModel,
              )
            : undefined;
        const modelMatched = requestedModelId
            ? Boolean(matchedOption)
            : templatePreset.settingsPolicy !== "safe-fallback";
        const presetOption = matchedOption ?? preferredComposerModelOption(options);
        const presetModel = presetOption?.id ?? "";
        const presetDefaults = composerDefaultSettings(templatePreset.mediaMode, presetOption, presetToolMode);
        const rawSettings = templatePreset.settings ?? {};
        const typedSettings = rawSettings as Partial<ComposerSettingsValue>;
        const presetSettings =
            templatePreset.settingsPolicy === "safe-fallback"
                ? composerRemixSettings(templatePreset.mediaMode, presetOption, typedSettings, presetToolMode)
                : normalizeComposerSettings(
                      templatePreset.mediaMode,
                      presetOption,
                      {
                          ...presetDefaults,
                          ...typedSettings,
                          previewMode: false,
                      },
                      presetToolMode,
                  );
        const presetQuantity = normalizeComposerQuantity(
            presetOption,
            templatePreset.mediaMode,
            composerTemplateNumber(rawSettings.quantity ?? rawSettings.n),
        );
        const presetAudioSettings = composerTemplateAudioSettings(rawSettings);
        const presetAudioEnabled = composerTemplateBoolean(rawSettings.audio) ?? templatePreset.audioEnabled ?? true;
        const presetMultiCamera = composerTemplateBoolean(rawSettings.multiCamera) ?? false;
        const presetFrameRole = composerTemplateFrameRole(rawSettings.frameRole ?? templatePreset.frameRole);

        appliedTemplateKeyRef.current = templatePreset.key;
        const focusImmediately = !collapsed;

        focusComposerOnExpandRef.current = !focusImmediately;

        startTransition(() => {
            setValue(templatePreset.prompt);
            setAttachments([]);
            setSingleVideo(null);
            setFirstFrame(null);
            setLastFrame(null);
            setMotionImage(null);
            setMotionVideo(null);
            setMediaMode(templatePreset.mediaMode);
            setToolMode(presetToolMode);
            setAudioEnabled(presetAudioEnabled);
            setAudioSettings(presetAudioSettings);
            setAudioTags([]);
            setMultiCamera(presetMultiCamera);
            setQuantity(presetQuantity);
            setSettings(presetSettings);
            setModel(presetModel);
            setTemplateFrameRole(presetFrameRole);
            setTemplateId(templatePreset.templateId);
            setCollapsed(false);
        });

        const templateNotice = composerTemplateNotice(templatePreset, !modelMatched);

        if (templateNotice?.tone === "success") {
            messagePrompt.success(templateNotice.content);
        } else if (templateNotice) {
            messagePrompt.warning(templateNotice.content);
        }

        const frame = requestAnimationFrame(() => {
            if (focusImmediately) {
                focusComposerInput(senderRef.current);
            }
            onTemplatePresetApplied?.(templatePreset.key);
        });

        return () => cancelAnimationFrame(frame);
    }, [availableMediaModes, collapsed, messagePrompt, modelsByMediaMode, onTemplatePresetApplied, templatePreset]);

    useEffect(() => {
        if (!creationReference || appliedCreationReferenceKeyRef.current === creationReference.key) {
            return;
        }

        const mediaMode = creationReference.kind;

        if (!availableMediaModes.includes(mediaMode)) {
            return;
        }

        const referenceToolMode: ComposerToolMode = mediaMode === "video" ? "reference" : "default";
        const options = composerModelsForToolMode(
            modelsByMediaMode[mediaMode] ?? EMPTY_MODEL_OPTIONS,
            mediaMode,
            referenceToolMode,
        );

        if (options.length === 0) {
            return;
        }

        const requestedModelId = creationReference.modelId?.trim();
        const requestedModel = requestedModelId?.toLowerCase();
        const matchedOption = requestedModelId
            ? options.find(
                  (option) =>
                      option.id === requestedModelId ||
                      option.requestId === requestedModelId ||
                      option.id.toLowerCase() === requestedModel ||
                      option.requestId?.toLowerCase() === requestedModel,
              )
            : undefined;
        const referenceOption = matchedOption ?? preferredComposerModelOption(options);
        const referenceModel = referenceOption?.id ?? "";
        const referenceSettings = composerRemixSettings(
            mediaMode,
            referenceOption,
            creationReference.settings ?? {},
            referenceToolMode,
        );

        appliedCreationReferenceKeyRef.current = creationReference.key;
        const focusImmediately = !collapsed;

        focusComposerOnExpandRef.current = !focusImmediately;

        startTransition(() => {
            setValue((current) => creationReference.prompt ?? current);
            setAttachments((current) => [...current, toPreviewAttachment(creationReference.file)]);
            setSingleVideo(null);
            setFirstFrame(null);
            setLastFrame(null);
            setMotionImage(null);
            setMotionVideo(null);
            setMediaMode(mediaMode);
            setToolMode(referenceToolMode);
            setAudioEnabled(creationReference.audioEnabled ?? true);
            setAudioSettings(DEFAULT_COMPOSER_AUDIO_SETTINGS);
            setAudioTags([]);
            setMultiCamera(false);
            setQuantity(normalizeComposerQuantity(referenceOption, mediaMode, undefined));
            setSettings(referenceSettings);
            setModel(referenceModel);
            setCollapsed(false);
        });

        if (requestedModelId && !matchedOption) {
            messagePrompt.warning("原模型当前不可用，已改用当前默认模型。");
        }

        const frame = requestAnimationFrame(() => {
            if (focusImmediately) {
                focusComposerInput(senderRef.current);
            }
            onCreationReferenceApplied?.(creationReference.key);
        });

        return () => cancelAnimationFrame(frame);
    }, [
        availableMediaModes,
        collapsed,
        creationReference,
        messagePrompt,
        modelsByMediaMode,
        onCreationReferenceApplied,
    ]);

    useEffect(() => {
        const options = composerModelsForToolMode(
            modelsByMediaMode[mediaMode] ?? EMPTY_MODEL_OPTIONS,
            mediaMode,
            toolMode,
        );
        const nextModel = options.some((option) => option.id === model)
            ? model
            : (preferredComposerModelOption(options)?.id ?? "");
        const nextModelOption = options.find((option) => option.id === nextModel);

        if (nextModel !== model) {
            startTransition(() => setModel(nextModel));
            return;
        }

        if (mediaMode === "image" || mediaMode === "video") {
            const normalized = normalizeComposerSettings(mediaMode, nextModelOption, settings, toolMode);

            if (
                normalized.duration !== settings.duration ||
                normalized.ratio !== settings.ratio ||
                normalized.resolution !== settings.resolution
            ) {
                startTransition(() => setSettings(normalized));
                return;
            }
        }

        const nextQuantity = normalizeComposerQuantity(nextModelOption, mediaMode, quantity);

        if (nextQuantity !== quantity) {
            startTransition(() => setQuantity(nextQuantity));
        }
    }, [mediaMode, model, modelsByMediaMode, quantity, settings, toolMode]);

    const imageCount = attachments.filter((attachment) => attachment.type?.startsWith("image/")).length;
    const videoCount = attachments.filter((attachment) => attachment.type?.startsWith("video/")).length;

    useEffect(() => {
        const currentUrls = new Set(attachments.flatMap((attachment) => (attachment.url ? [attachment.url] : [])));

        previousAttachmentsRef.current.forEach((attachment) => {
            if (attachment.url && !currentUrls.has(attachment.url)) {
                revokePreviewUrl(attachment.url);
            }
        });

        previousAttachmentsRef.current = attachments;
    }, [attachments]);

    useEffect(
        () => () => {
            previousAttachmentsRef.current.forEach((attachment) => {
                if (attachment.url) {
                    revokePreviewUrl(attachment.url);
                }
            });
        },
        [],
    );

    const isImageMode = mediaMode === "image";
    const isAudioMode = mediaMode === "audio";
    const modelOptions = composerModelsForToolMode(
        modelsByMediaMode[mediaMode] ?? EMPTY_MODEL_OPTIONS,
        mediaMode,
        toolMode,
    );
    const selectedModel = modelOptions.some((option) => option.id === model)
        ? model
        : (preferredComposerModelOption(modelOptions)?.id ?? "");
    const selectedModelOption = modelOptions.find((option) => option.id === selectedModel);
    const isReferenceMode = toolMode === "reference";
    const isFrameMode = toolMode === "frame";
    const isEditVideoMode = mediaMode === "video" && toolMode === "edit";
    const isContinueMode = mediaMode === "video" && toolMode === "continue";
    const isMotionMode = mediaMode === "video" && toolMode === "motion";
    const isSingleVideoMode = isEditVideoMode || isContinueMode;
    const maxPromptLength = isAudioMode
        ? AUDIO_MAX_PROMPT_LENGTH
        : isImageMode
          ? IMAGE_MAX_PROMPT_LENGTH
          : VIDEO_MAX_PROMPT_LENGTH;
    const showVideoUpload =
        mediaMode === "video" &&
        toolMode !== "text" &&
        !isReferenceMode &&
        !isFrameMode &&
        !isSingleVideoMode &&
        !isMotionMode;
    const basePlaceholder =
        placeholderOverride ??
        (isAudioMode
            ? AUDIO_PLACEHOLDER
            : isEditVideoMode
              ? EDIT_VIDEO_PLACEHOLDER
              : isContinueMode
                ? CONTINUE_PLACEHOLDER
                : isMotionMode
                  ? MOTION_PLACEHOLDER
                  : isFrameMode
                    ? FRAME_PLACEHOLDER
                    : isImageMode
                      ? IMAGE_DEFAULT_PLACEHOLDER
                      : toolMode === "text"
                        ? VIDEO_TEXT_PLACEHOLDER
                        : isReferenceMode
                          ? REFERENCE_PLACEHOLDER
                          : placeholder);
    const inputHint = placeholderOverride ? undefined : composerInputHint(selectedModelOption, mediaMode, toolMode);
    const resolvedPlaceholder = inputHint ? `${basePlaceholder} ${inputHint}` : basePlaceholder;
    const hasPromptRiskInput = isFrameMode
        ? Boolean(firstFrame || lastFrame)
        : isMotionMode
          ? Boolean(motionImage && motionVideo)
          : isEditVideoMode
            ? Boolean(singleVideo || attachments.length > 0)
            : isContinueMode
              ? Boolean(singleVideo)
              : attachments.length > 0;

    useEffect(() => {
        if (!onCheckPromptRisk || mediaMode === "audio" || !selectedModel || !value.trim()) {
            promptRiskMonitor.update(null);
            return;
        }

        promptRiskMonitor.update({
            mediaType: mediaMode,
            modelId: selectedModelOption?.requestId ?? selectedModel,
            operation: composerPromptOperation(mediaMode, toolMode, hasPromptRiskInput),
            prompt: value,
            provider: selectedModelOption?.provider,
        });
    }, [
        hasPromptRiskInput,
        mediaMode,
        onCheckPromptRisk,
        promptRiskMonitor,
        selectedModel,
        selectedModelOption?.provider,
        selectedModelOption?.requestId,
        toolMode,
        value,
    ]);

    const handleFileChange = (event: ChangeEvent<HTMLInputElement>) => {
        const files = Array.from(event.currentTarget.files ?? []);

        if (files.length === 0) {
            return;
        }

        setAttachments((current) => [...current, ...files.map(toPreviewAttachment)]);

        if (mediaMode === "video" && toolMode === "text") {
            setToolMode("reference");
        }

        event.currentTarget.value = "";
    };

    const handleFrameFileChange = (position: "first" | "last", event: ChangeEvent<HTMLInputElement>) => {
        const file = event.currentTarget.files?.[0];

        if (!file) {
            return;
        }

        if (position === "first") {
            setFirstFrame(file);
        } else {
            setLastFrame(file);
        }

        event.currentTarget.value = "";
    };

    const handleSingleVideoChange = (event: ChangeEvent<HTMLInputElement>) => {
        const file = event.currentTarget.files?.[0];

        if (file) {
            setSingleVideo(file);
        }

        event.currentTarget.value = "";
    };

    const handleMotionFileChange = (position: "image" | "video", event: ChangeEvent<HTMLInputElement>) => {
        const file = event.currentTarget.files?.[0];

        if (file) {
            if (position === "image") {
                setMotionImage(file);
            } else {
                setMotionVideo(file);
            }
        }

        event.currentTarget.value = "";
    };

    const resolvePromptAttachments = () => {
        if (isAudioMode) {
            return [];
        }

        if (isEditVideoMode) {
            return [...(singleVideo ? [toAttachment(singleVideo)] : []), ...attachments];
        }

        if (isSingleVideoMode) {
            return singleVideo ? [toAttachment(singleVideo)] : [];
        }

        if (isMotionMode) {
            return [motionImage, motionVideo].flatMap((file) => (file ? [toAttachment(file)] : []));
        }

        if (!isFrameMode) {
            return attachments;
        }

        return [firstFrame, lastFrame].flatMap((file) => (file ? [toAttachment(file)] : []));
    };

    const clearComposerInput = () => {
        setPromptRiskWarning(null);
        setValue("");
        setAudioTags([]);
        setAttachments([]);
        setSingleVideo(null);
        setFirstFrame(null);
        setLastFrame(null);
        setMotionImage(null);
        setMotionVideo(null);
    };

    const submitPrompt = async (promptValue: string, promptAttachments?: ChatAttachment[], skipPromptRisk = false) => {
        const prompt = promptValue.trim();
        const resolvedAttachments = promptAttachments ?? resolvePromptAttachments();
        const files = resolvedAttachments.flatMap((attachment) => (attachment.raw ? [attachment.raw] : []));

        if (submittingRef.current || !onSend) {
            return;
        }
        if (!prompt) {
            messagePrompt.warning("请先输入生成提示词。");
            return;
        }
        if (!selectedModel) {
            messagePrompt.warning("请选择可用的生成模型。");
            return;
        }
        if (isSingleVideoMode && !singleVideo) {
            messagePrompt.warning("请先上传视频素材。");
            return;
        }
        if (isMotionMode && (!motionImage || !motionVideo)) {
            messagePrompt.warning("请同时上传运动参考图片和视频。");
            return;
        }
        if (isFrameMode && (!firstFrame || !lastFrame)) {
            messagePrompt.warning("首尾帧模式需要同时上传首帧和尾帧。");
            return;
        }
        if (isReferenceMode && resolvedAttachments.length === 0) {
            messagePrompt.warning("参考模式需要至少上传一个参考素材。");
            return;
        }
        const effectiveSettings = normalizeComposerSettings(mediaMode, selectedModelOption, settings, toolMode);
        const effectiveQuantity = normalizeComposerQuantity(selectedModelOption, mediaMode, quantity);

        submittingRef.current = true;
        setSubmitting(true);
        try {
            if (!skipPromptRisk && onCheckPromptRisk && mediaMode !== "audio") {
                const decision = await promptRiskGate.beforeSubmit({
                    mediaType: mediaMode,
                    modelId: selectedModelOption?.requestId ?? selectedModel,
                    operation: composerPromptOperation(mediaMode, toolMode, files.length > 0),
                    prompt,
                    provider: selectedModelOption?.provider,
                });

                if (decision.action === "warn") {
                    setPromptRiskWarning(decision.result);
                    setCollapsed(false);
                    return;
                }
            }
            await onSend({
                audioEnabled,
                audioSettings,
                files,
                frameRole: isFrameMode
                    ? (templateFrameRole ?? (!firstFrame && lastFrame ? "last" : undefined))
                    : undefined,
                mediaMode,
                modelId: selectedModel,
                multiCamera,
                parameterKeys: selectedModelOption?.parameterKeys,
                prompt,
                quantity: effectiveQuantity,
                requestId: selectedModelOption?.requestId,
                settings: effectiveSettings,
                templateId,
                toolMode,
            });
            clearComposerInput();
        } catch {
            return;
        } finally {
            submittingRef.current = false;
            setSubmitting(false);
        }
    };

    const handleSend = (event: CustomEvent<TdChatSenderParams>) => {
        void submitPrompt(event.detail.value, resolvePromptAttachments());
    };

    const continueGeneration = () => {
        setPromptRiskWarning(null);
        void submitPrompt(value, resolvePromptAttachments(), true);
    };

    const editPromptFromRisk = () => {
        setPromptRiskWarning(null);
        setCollapsed(false);
        requestAnimationFrame(() => focusComposerInput(senderRef.current));
    };

    const updateSettings = (next: Partial<ComposerSettingsValue>) => {
        setSettings((current) =>
            normalizeComposerSettings(mediaMode, selectedModelOption, { ...current, ...next }, toolMode),
        );
    };

    const changeModel = (nextModel: ComposerModelValue) => {
        setModel(nextModel);
        const nextModelOption = modelOptions.find((option) => option.id === nextModel);

        if (mediaMode !== "audio") {
            setSettings((current) => normalizeComposerSettings(mediaMode, nextModelOption, current, toolMode));
        } else {
            setAudioSettings((current) => ({
                ...current,
                language: undefined,
                voiceId: undefined,
                voiceName: undefined,
            }));
        }

        setQuantity((current) => normalizeComposerQuantity(nextModelOption, mediaMode, current));
    };

    const changeMediaMode = (nextMediaMode: ComposerMediaMode) => {
        if (mediaMode === "audio" && nextMediaMode !== "audio") {
            setValue((current) => splitLeadingAudioTags(current).content);
            setAudioTags([]);
        }

        setMediaMode(nextMediaMode);

        let nextToolMode = getComposerToolModes(nextMediaMode).some((mode) => mode === toolMode)
            ? toolMode
            : getDefaultComposerToolMode(nextMediaMode);

        if (nextMediaMode === "video" && nextToolMode === "text" && attachments.length > 0) {
            nextToolMode = "reference";
        }

        setToolMode(nextToolMode);
        const nextModelOption = preferredComposerModelOption(
            composerModelsForToolMode(
                modelsByMediaMode[nextMediaMode] ?? EMPTY_MODEL_OPTIONS,
                nextMediaMode,
                nextToolMode,
            ),
        );
        const nextModel = nextModelOption?.id ?? "";

        setModel(nextModel);
        setSettings(composerDefaultSettings(nextMediaMode, nextModelOption, nextToolMode));
        setQuantity(normalizeComposerQuantity(nextModelOption, nextMediaMode, undefined));

        if (nextToolMode !== "frame") {
            setFirstFrame(null);
            setLastFrame(null);
        }

        if (nextMediaMode !== "video" || (nextToolMode !== "edit" && nextToolMode !== "continue")) {
            setSingleVideo(null);
        }

        if (nextMediaMode !== "video" || nextToolMode !== "motion") {
            setMotionImage(null);
            setMotionVideo(null);
        }

        if (nextMediaMode === "image" || nextToolMode === "text") {
            setAttachments((current) =>
                current.filter(
                    (attachment) => !attachment.type?.startsWith("video/") && !attachment.type?.startsWith("audio/"),
                ),
            );
        }

        if (nextMediaMode === "audio") {
            setAttachments([]);
            setFirstFrame(null);
            setLastFrame(null);
            setSingleVideo(null);
            setMotionImage(null);
            setMotionVideo(null);
        }
    };

    const changeToolMode = (nextToolMode: ComposerToolMode) => {
        setToolMode(nextToolMode);

        const nextOptions = composerModelsForToolMode(
            modelsByMediaMode[mediaMode] ?? EMPTY_MODEL_OPTIONS,
            mediaMode,
            nextToolMode,
        );

        if (!nextOptions.some((option) => option.id === model)) {
            const nextModelOption = preferredComposerModelOption(nextOptions);
            const nextModel = nextModelOption?.id ?? "";

            setModel(nextModel);
            setSettings((current) => normalizeComposerSettings(mediaMode, nextModelOption, current, nextToolMode));
            setQuantity(normalizeComposerQuantity(nextModelOption, mediaMode, undefined));
        }

        if (nextToolMode !== toolMode) {
            setSingleVideo(null);
        }

        if (
            nextToolMode === "text" ||
            nextToolMode === "frame" ||
            nextToolMode === "edit" ||
            nextToolMode === "motion" ||
            nextToolMode === "continue"
        ) {
            setAttachments([]);
        } else {
            setFirstFrame(null);
            setLastFrame(null);
        }

        if (nextToolMode !== "motion") {
            setMotionImage(null);
            setMotionVideo(null);
        }

        if (nextToolMode === "text") {
            setAttachments((current) =>
                current.filter(
                    (attachment) => !attachment.type?.startsWith("video/") && !attachment.type?.startsWith("audio/"),
                ),
            );
        }
    };

    const changeComposerValue = (nextValue: string) => {
        setPromptRiskWarning(null);
        setValue(nextValue);

        if (isAudioMode) {
            setAudioTags(splitLeadingAudioTags(nextValue).tags);
        }
    };

    const toggleAudioTag = (tag: string) => {
        const nextTags = audioTags.includes(tag) ? audioTags.filter((item) => item !== tag) : [...audioTags, tag];

        setAudioTags(nextTags);
        setValue((current) => replaceLeadingAudioTags(current, nextTags));
    };

    const expandComposer = () => {
        focusComposerOnExpandRef.current = true;
        setCollapsed(false);
    };

    const collapseComposer = () => {
        senderRef.current?.blur();
        setCollapsed(true);
    };

    const collapsedContentOffset = Math.max(0, expandedHeight - collapsedHeight - COMPOSER_MODE_BAR_HEIGHT);

    return (
        <section aria-label="浮动对话输入框" className={`${styles.composer} ${styles.theme}`}>
            <input accept="image/*" hidden multiple onChange={handleFileChange} ref={imageInputRef} type="file" />
            {isSingleVideoMode ? (
                <input
                    accept="video/*"
                    hidden
                    onChange={handleSingleVideoChange}
                    ref={singleVideoInputRef}
                    type="file"
                />
            ) : null}
            {isMotionMode ? (
                <>
                    <input
                        accept="image/*"
                        hidden
                        onChange={(event) => handleMotionFileChange("image", event)}
                        ref={motionImageInputRef}
                        type="file"
                    />
                    <input
                        accept="video/*"
                        hidden
                        onChange={(event) => handleMotionFileChange("video", event)}
                        ref={motionVideoInputRef}
                        type="file"
                    />
                </>
            ) : null}
            <input
                accept="image/*"
                hidden
                onChange={(event) => handleFrameFileChange("first", event)}
                ref={firstFrameInputRef}
                type="file"
            />
            <input
                accept="image/*"
                hidden
                onChange={(event) => handleFrameFileChange("last", event)}
                ref={lastFrameInputRef}
                type="file"
            />
            {isReferenceMode || isEditVideoMode ? (
                <input
                    accept={isReferenceMode ? "image/*,video/*,audio/*" : "image/*,audio/*"}
                    hidden
                    multiple
                    onChange={handleFileChange}
                    ref={referenceInputRef}
                    type="file"
                />
            ) : null}
            {showVideoUpload ? (
                <input accept="video/*" hidden multiple onChange={handleFileChange} ref={videoInputRef} type="file" />
            ) : null}
            <motion.div
                animate={collapsedHeight ? { height: collapsed ? collapsedHeight : expandedHeight } : undefined}
                className={`${styles.composerStage} ${collapsed ? styles.composerStageCollapsed : styles.composerStageExpanded}`}
                initial={false}
                transition={COMPOSER_HEIGHT_TRANSITION}
            >
                <motion.div
                    animate={{ y: collapsed ? collapsedContentOffset : 0 }}
                    className={`${styles.composerLayer} ${styles.composerExpandedLayer}`}
                    inert={collapsed}
                    initial={false}
                    ref={expandedLayerRef}
                    transition={{ ...COMPOSER_HEIGHT_TRANSITION, delay: collapsed ? 0 : 0.05 }}
                >
                    <ChatSenderWithSlots
                        actions={false}
                        attachmentsProps={{ items: attachments }}
                        autosize={{ maxRows: 8, minRows: 3 }}
                        className={styles.sender}
                        ref={senderRef}
                        footerPrefix={
                            <QueryClientProvider client={queryClient}>
                                <ComposerToolbar
                                    audioEnabled={audioEnabled}
                                    audioSettings={audioSettings}
                                    canSubmit={
                                        value.trim().length > 0 &&
                                        Boolean(onSend) &&
                                        Boolean(selectedModel) &&
                                        !submitting &&
                                        (!isSingleVideoMode || singleVideo !== null) &&
                                        (!isMotionMode || (motionImage !== null && motionVideo !== null))
                                    }
                                    characterCount={value.length}
                                    maxLength={maxPromptLength}
                                    mediaMode={mediaMode}
                                    model={selectedModel}
                                    models={modelOptions}
                                    modelsLoading={modelsLoading}
                                    multiCamera={multiCamera}
                                    onChangeAudioEnabled={setAudioEnabled}
                                    onChangeAudioSettings={(next) =>
                                        setAudioSettings((current) => ({ ...current, ...next }))
                                    }
                                    onChangeModel={changeModel}
                                    onChangeMultiCamera={setMultiCamera}
                                    onChangeQuantity={setQuantity}
                                    onChangeSettings={updateSettings}
                                    onSubmit={() => void submitPrompt(value, resolvePromptAttachments())}
                                    quantity={quantity}
                                    selectedAudioTags={audioTags}
                                    settings={settings}
                                    submitting={submitting}
                                    toolMode={toolMode}
                                    onToggleAudioTag={toggleAudioTag}
                                />
                            </QueryClientProvider>
                        }
                        innerHeader={
                            <motion.div
                                animate={{ opacity: collapsed ? 0 : 1 }}
                                initial={false}
                                transition={{ duration: collapsed ? 0.08 : 0.12, delay: collapsed ? 0 : 0.18 }}
                            >
                                <ComposerModeBar
                                    activeMode={toolMode}
                                    mediaModes={availableMediaModes}
                                    mediaMode={mediaMode}
                                    onChangeMediaMode={changeMediaMode}
                                    onChangeMode={changeToolMode}
                                    onCollapse={collapseComposer}
                                    onReset={clearComposerInput}
                                />
                            </motion.div>
                        }
                        inputPrefix={
                            isAudioMode ? (
                                <span aria-hidden />
                            ) : isSingleVideoMode ? (
                                <ComposerSingleVideoUpload
                                    file={singleVideo}
                                    onSelect={() => singleVideoInputRef.current?.click()}
                                    onSelectReference={() => referenceInputRef.current?.click()}
                                    referenceCount={isEditVideoMode ? attachments.length : 0}
                                    showReference={isEditVideoMode}
                                />
                            ) : isMotionMode ? (
                                <ComposerMotionUpload
                                    image={motionImage}
                                    onSelectImage={() => motionImageInputRef.current?.click()}
                                    onSelectVideo={() => motionVideoInputRef.current?.click()}
                                    video={motionVideo}
                                />
                            ) : isFrameMode ? (
                                <ComposerFrameUpload
                                    firstFrame={firstFrame}
                                    lastFrame={lastFrame}
                                    onSelectFirst={() => firstFrameInputRef.current?.click()}
                                    onSelectLast={() => lastFrameInputRef.current?.click()}
                                />
                            ) : (
                                <ComposerUpload
                                    imageCount={imageCount}
                                    onSelectImage={() => imageInputRef.current?.click()}
                                    onSelectReference={() => referenceInputRef.current?.click()}
                                    onSelectVideo={() => videoInputRef.current?.click()}
                                    referenceCount={attachments.length}
                                    showReference={isReferenceMode}
                                    showVideo={showVideoUpload}
                                    videoCount={videoCount}
                                />
                            )
                        }
                        onFileRemove={(event) => setAttachments(event.detail)}
                        onChange={(event) => changeComposerValue(event.detail)}
                        onSend={handleSend}
                        placeholder={resolvedPlaceholder}
                        textareaProps={{ maxlength: maxPromptLength }}
                        value={value}
                    />
                    {promptRiskWarning && !collapsed ? (
                        <PromptRiskNotice
                            onContinue={continueGeneration}
                            onEdit={editPromptFromRisk}
                            result={promptRiskWarning}
                        />
                    ) : null}
                </motion.div>
                <motion.div
                    animate={{ opacity: collapsed ? 1 : 0 }}
                    className={`${styles.composerLayer} ${styles.composerCollapsedLayer}`}
                    inert={!collapsed}
                    initial={false}
                    ref={collapsedLayerRef}
                    transition={{ duration: collapsed ? 0.16 : 0.05, delay: collapsed ? 0.14 : 0 }}
                >
                    <ComposerCollapsedBar
                        characterCount={value.length}
                        maxLength={maxPromptLength}
                        mediaMode={mediaMode}
                        onExpand={expandComposer}
                        placeholder={resolvedPlaceholder}
                        toolMode={toolMode}
                        value={value}
                    />
                </motion.div>
            </motion.div>
        </section>
    );
}
