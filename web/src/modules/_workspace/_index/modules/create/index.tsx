"use client";

import { useDeferredValue, useEffect, useMemo, useRef, useState } from "react";

import dynamic from "next/dynamic";

import type { AiCreationCatalog, AiCreationMediaMode } from "@pudans-dev/api-client";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { CloseIcon } from "tdesign-icons-react";
import { Button, Input, Tabs, Tag } from "tdesign-react";

import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { useEffectiveUserRole } from "@/hooks/utils/use-effective-user-role";
import {
    generationTaskStatusLabel,
    generationTaskStatusTheme,
} from "@/modules/_workspace/_console/modules/dans/creation-tasks/composables/_task-status";
import { clearCreationReference, useCreationReference } from "@/stores/_workspace/creation-reference-store";
import { clearRemixPreset, useRemixPreset } from "@/stores/_workspace/remix-preset-store";
import {
    beginTaskSubmission,
    dismissTaskNotice,
    markTaskSubmissionFailed,
    markTaskSubmitted,
    useTaskStore,
} from "@/stores/_workspace/task-store";

import { consoleErrorMessage } from "../../../_console/composables/_errors";
import type {
    ComposerMediaMode,
    ComposerModelOption,
    ComposerSubmission,
    ComposerTemplatePreset,
} from "../../components/floating-chat-composer/composer-types";
import {
    normalizeComposerQuantity,
    normalizeComposerSettings,
} from "../../components/floating-chat-composer/composer-types";
import {
    creationModelLogicalId,
    creationParameterDefinitions,
    safeCreationSettings,
} from "../../composables/_creation-parameters";
import { CreateFeed, type TemplateScope } from "./components/create-feed";
import {
    CREATE_CATEGORY_QUERY_KEY,
    CREATE_SECTIONS,
    type CreateMediaFilter,
    type CreateSection,
    isCreateSection,
    resolveCreationOperation,
    visibleCreateMediaFilters,
} from "./composables/_create";
import {
    CREATION_CATALOG_QUERY_KEY,
    checkPromptRisk,
    creationSettings,
    getCreationCatalog,
    startCreationGeneration,
} from "./composables/_generation";
import { listPublicCategories } from "./composables/_public-content";
import { shouldShowTaskNotice } from "./composables/_task-notice";
import styles from "./styles/create-view.module.css";

const FloatingChatComposer = dynamic(
    () => import("../../components/floating-chat-composer").then((module) => module.FloatingChatComposer),
    {
        loading: () => <div aria-hidden className={styles.composerPlaceholder} />,
        ssr: false,
    },
);

const CREATION_MEDIA_MODES: readonly ("audio" | "image" | "video")[] = ["video", "image", "audio"];

function isCreationMediaMode(value: string): value is "audio" | "image" | "video" {
    return value === "image" || value === "video" || value === "audio";
}

function mediaFilterFor(mediaMode: ComposerMediaMode): CreateMediaFilter {
    if (mediaMode === "video") {
        return "VIDEO";
    }

    return mediaMode === "audio" ? "AUDIO" : "IMAGE";
}

function catalogModels(
    catalog: AiCreationCatalog | undefined,
): Partial<Record<ComposerMediaMode, readonly ComposerModelOption[]>> {
    const result: Partial<Record<ComposerMediaMode, readonly ComposerModelOption[]>> = {
        audio: [],
        image: [],
        video: [],
    };

    for (const mode of catalog?.mediaModes ?? []) {
        if (!mode.id || !isCreationMediaMode(mode.id)) {
            continue;
        }

        const mediaMode = mode.id;

        result[mediaMode] = (mode.models ?? []).flatMap((model) => {
            const logicalId = creationModelLogicalId(model);

            if (!model.id || !logicalId || model.enabled === false) {
                return [];
            }

            return [
                {
                    id: logicalId,
                    isDefault: model.id === mode.defaultModelId,
                    label: model.label?.trim() || model.logicalName?.trim() || logicalId,
                    model,
                    parameterKeys: creationParameterDefinitions(
                        model,
                        mediaMode === "audio" ? "podcast" : mediaMode,
                    ).map((parameter) => parameter.key),
                    provider: model.provider?.trim() || undefined,
                    requestId: model.id,
                    supportedModes: model.supportedModes ?? undefined,
                },
            ];
        });
    }

    return result;
}

function availableMediaModes(
    modesByMediaMode: Partial<Record<ComposerMediaMode, readonly ComposerModelOption[]>>,
): readonly ComposerMediaMode[] {
    return CREATION_MEDIA_MODES.filter((mode) => (modesByMediaMode[mode]?.length ?? 0) > 0);
}

export function CreateView() {
    const queryClient = useQueryClient();
    const [activeSection, setActiveSection] = useState<CreateSection>(CREATE_SECTIONS.discover);
    const [activityCategory, setActivityCategory] = useState<string | null>(null);
    const [activeMediaType, setActiveMediaType] = useState<CreateMediaFilter>("ALL");
    const [activityQuery, setActivityQuery] = useState("");
    const [templateMediaFilter, setTemplateMediaFilter] = useState<CreateMediaFilter>("ALL");
    const [templateQuery, setTemplateQuery] = useState("");
    const deferredTemplateQuery = useDeferredValue(templateQuery.trim());
    const deferredActivityQuery = useDeferredValue(activityQuery.trim());
    const [templateScope, setTemplateScope] = useState<TemplateScope>("public");
    const [templatePreset, setTemplatePreset] = useState<ComposerTemplatePreset | null>(null);
    const remixPreset = useRemixPreset();
    const creationReference = useCreationReference();
    const prompt = useMessagePrompt();
    const taskSync = useTaskStore();
    const showTaskNotice = shouldShowTaskNotice(taskSync);
    const { ready, userRole } = useEffectiveUserRole();
    const isAdmin = ready && userRole === "admin";
    const creationCatalog = useQuery({
        queryKey: CREATION_CATALOG_QUERY_KEY,
        queryFn: getCreationCatalog,
    });
    const activityCategoriesQuery = useQuery({
        enabled: activeSection === CREATE_SECTIONS.activities,
        queryFn: listPublicCategories,
        queryKey: CREATE_CATEGORY_QUERY_KEY,
    });
    const activityCategories = useMemo(() => activityCategoriesQuery.data ?? [], [activityCategoriesQuery.data]);
    const activeActivityCategory =
        activityCategory === null ||
        activityCategoriesQuery.isPending ||
        activityCategories.some((category) => category.key === activityCategory)
            ? activityCategory
            : null;
    const activityCategoryNotice = activityCategoriesQuery.isError
        ? `活动分类加载失败：${consoleErrorMessage(activityCategoriesQuery.error)}`
        : null;
    const catalog = creationCatalog.data;
    const catalogLoading = creationCatalog.isLoading;
    const modelsByMediaMode = useMemo(() => catalogModels(catalog), [catalog]);
    const mediaModes = useMemo(() => availableMediaModes(modelsByMediaMode), [modelsByMediaMode]);
    const mediaFilters = useMemo(() => visibleCreateMediaFilters(mediaModes), [mediaModes]);
    const templateMediaFilters = useMemo(() => mediaFilters.filter((filter) => filter.key !== "AUDIO"), [mediaFilters]);
    const activeAvailableMediaType = mediaFilters.some((filter) => filter.key === activeMediaType)
        ? activeMediaType
        : "ALL";
    const activeAvailableTemplateMediaType = templateMediaFilters.some((filter) => filter.key === templateMediaFilter)
        ? templateMediaFilter
        : "ALL";
    const modelCount = CREATION_MEDIA_MODES.reduce((count, mode) => count + (modelsByMediaMode[mode]?.length ?? 0), 0);
    const catalogNotice = creationCatalog.isError
        ? `创作目录加载失败：${consoleErrorMessage(creationCatalog.error)}`
        : !creationCatalog.isLoading && catalog && modelCount === 0
          ? "还没有可用的创作模型，请先在「AI 服务商」中启用模型并绑定渠道。"
          : null;

    const warnedActivityCategoryRef = useRef<string | null>(null);

    useEffect(() => {
        if (
            activeSection !== CREATE_SECTIONS.activities ||
            activityCategory === null ||
            activityCategoriesQuery.isPending
        ) {
            return;
        }
        if (!activityCategories.some((category) => category.key === activityCategory)) {
            if (warnedActivityCategoryRef.current !== activityCategory) {
                warnedActivityCategoryRef.current = activityCategory;
                prompt.warning("当前分类已停用，已切换到全部");
            }
        } else {
            warnedActivityCategoryRef.current = null;
        }
    }, [activeSection, activityCategory, activityCategories, activityCategoriesQuery.isPending, prompt]);

    const sectionTabs = [
        {
            label: "发现",
            value: CREATE_SECTIONS.discover,
        },
        {
            label: "AI 模板",
            value: CREATE_SECTIONS.templates,
        },
        {
            label: "创作活动",
            value: CREATE_SECTIONS.activities,
        },
    ];

    // 提交前按当前模型声明的参数收敛，避免发送未声明或越界的设置
    const normalizeSubmission = (submission: ComposerSubmission): ComposerSubmission => {
        const modelOption = modelsByMediaMode[submission.mediaMode]?.find(
            (option) => option.id === submission.modelId || option.requestId === submission.modelId,
        );

        if (!modelOption) {
            throw new Error("当前生成类型没有可用模型。");
        }

        return {
            ...submission,
            modelId: modelOption.id,
            parameterKeys: modelOption.parameterKeys ?? submission.parameterKeys,
            quantity: normalizeComposerQuantity(modelOption, submission.mediaMode, submission.quantity),
            requestId: modelOption.requestId ?? submission.requestId,
            settings: normalizeComposerSettings(
                submission.mediaMode,
                modelOption,
                submission.settings,
                submission.toolMode,
            ),
        };
    };

    const handleSend = async (submission: ComposerSubmission) => {
        if (taskSync.submitting) {
            return;
        }

        beginTaskSubmission();

        try {
            const effectiveSubmission = normalizeSubmission(submission);

            if (effectiveSubmission.mediaMode === "audio" && !effectiveSubmission.audioSettings.voiceId?.trim()) {
                throw new Error("请先在音色库选择音色。");
            }

            const mode: AiCreationMediaMode | undefined = catalog?.mediaModes?.find(
                (item) => item.id === effectiveSubmission.mediaMode,
            );

            if (!mode) {
                throw new Error("当前工作区未配置该生成类型。");
            }

            const selectedModel = mode.models?.find(
                (model) =>
                    creationModelLogicalId(model) === effectiveSubmission.modelId ||
                    model.id === effectiveSubmission.modelId,
            );

            if (!selectedModel) {
                throw new Error("未找到可用的生成模型，请刷新后重试。");
            }

            const operation = resolveCreationOperation(
                effectiveSubmission.mediaMode,
                effectiveSubmission.toolMode,
                effectiveSubmission.files.length > 0,
                selectedModel.supportedModes,
            );

            if (!operation) {
                throw new Error("当前生成方式不在模型的可用操作范围内。");
            }

            const parameterKeys =
                effectiveSubmission.parameterKeys ??
                (selectedModel.params ?? []).flatMap((parameter) =>
                    typeof parameter.key === "string" ? [parameter.key] : [],
                );
            const settings = safeCreationSettings(
                selectedModel,
                effectiveSubmission.mediaMode === "audio" ? "podcast" : effectiveSubmission.mediaMode,
                creationSettings({
                    ...effectiveSubmission,
                    mediaMode: effectiveSubmission.mediaMode,
                    operation,
                    parameterKeys,
                    provider: selectedModel.provider,
                }),
            );
            const task = await startCreationGeneration({
                files: effectiveSubmission.files,
                mediaMode: effectiveSubmission.mediaMode,
                modelId: effectiveSubmission.requestId ?? selectedModel.id ?? effectiveSubmission.modelId,
                operation,
                prompt: effectiveSubmission.prompt,
                settings,
                templateId: effectiveSubmission.templateId,
            });
            markTaskSubmitted(task, queryClient);
            setActiveSection(CREATE_SECTIONS.discover);
            setActiveMediaType(mediaFilterFor(effectiveSubmission.mediaMode));
            prompt.success("生成任务已提交。");
        } catch (error) {
            markTaskSubmissionFailed();
            const message = consoleErrorMessage(error, error instanceof Error ? error.message : undefined);

            prompt.error({
                content: message,
                title: "生成失败",
            });
            throw error;
        }
    };

    return (
        <section aria-labelledby="create-page-title" className={styles.page}>
            <h1 className="sr-only" id="create-page-title">
                创作
            </h1>
            <div className={styles.scroller}>
                <div className={styles.tabBar}>
                    <Tabs
                        list={sectionTabs}
                        onChange={(value) => {
                            const section = String(value);

                            if (isCreateSection(section)) {
                                setActiveSection(section);
                                setActiveMediaType("ALL");
                                setTemplateMediaFilter("ALL");
                                setTemplateQuery("");
                                setTemplateScope("public");
                            }
                        }}
                        value={activeSection}
                    />
                </div>
                {activeSection === CREATE_SECTIONS.discover ? (
                    <div aria-label="媒体类型" className={styles.filters} role="group">
                        {mediaFilters.map((filter) => (
                            <Button
                                aria-pressed={activeAvailableMediaType === filter.key}
                                className={`${styles.filter} ${
                                    activeAvailableMediaType === filter.key ? styles.filterActive : ""
                                }`}
                                key={filter.key}
                                onClick={() => setActiveMediaType(filter.key)}
                                shape="round"
                                size="small"
                                variant="text"
                            >
                                {filter.label}
                            </Button>
                        ))}
                    </div>
                ) : null}
                {activeSection === CREATE_SECTIONS.templates ? (
                    <div aria-label="模板范围" className={styles.filters} role="group">
                        <Button
                            aria-pressed={templateScope === "public"}
                            className={`${styles.filter} ${templateScope === "public" ? styles.filterActive : ""}`}
                            onClick={() => setTemplateScope("public")}
                            shape="round"
                            size="small"
                            variant="text"
                        >
                            公开模板
                        </Button>
                        <Button
                            aria-pressed={templateScope === "mine"}
                            className={`${styles.filter} ${templateScope === "mine" ? styles.filterActive : ""}`}
                            onClick={() => setTemplateScope("mine")}
                            shape="round"
                            size="small"
                            variant="text"
                        >
                            我的模板
                        </Button>
                    </div>
                ) : null}
                {activeSection === CREATE_SECTIONS.templates ? (
                    <div aria-label="模板筛选" className={styles.filters} role="group">
                        <Input
                            clearable
                            onChange={(value) => setTemplateQuery(String(value))}
                            placeholder="搜索模板标题、描述或提示词"
                            style={{ maxWidth: 320, minWidth: 220 }}
                            value={templateQuery}
                        />
                        {templateMediaFilters.map((filter) => (
                            <Button
                                aria-pressed={activeAvailableTemplateMediaType === filter.key}
                                className={`${styles.filter} ${
                                    activeAvailableTemplateMediaType === filter.key ? styles.filterActive : ""
                                }`}
                                key={filter.key}
                                onClick={() => setTemplateMediaFilter(filter.key)}
                                shape="round"
                                size="small"
                                variant="text"
                            >
                                {filter.label}
                            </Button>
                        ))}
                    </div>
                ) : null}
                {activeSection === CREATE_SECTIONS.activities ? (
                    <>
                        <div aria-label="活动筛选" className={styles.filters} role="group">
                            <Input
                                clearable
                                onChange={(value) => setActivityQuery(String(value))}
                                placeholder="搜索活动标题、描述或奖品"
                                style={{ maxWidth: 320, minWidth: 220 }}
                                value={activityQuery}
                            />
                        </div>
                        {activityCategories.length > 0 ? (
                            <div aria-label="活动分类" className={styles.filters} role="group">
                                <Button
                                    aria-pressed={activeActivityCategory === null}
                                    className={`${styles.filter} ${
                                        activeActivityCategory === null ? styles.filterActive : ""
                                    }`}
                                    onClick={() => setActivityCategory(null)}
                                    shape="round"
                                    size="small"
                                    variant="text"
                                >
                                    全部
                                </Button>
                                {activityCategories.map((category) => (
                                    <Button
                                        aria-pressed={activeActivityCategory === category.key}
                                        className={`${styles.filter} ${
                                            activeActivityCategory === category.key ? styles.filterActive : ""
                                        }`}
                                        key={category.key}
                                        onClick={() => setActivityCategory(category.key)}
                                        shape="round"
                                        size="small"
                                        variant="text"
                                    >
                                        {category.label}
                                    </Button>
                                ))}
                            </div>
                        ) : null}
                        {activityCategoryNotice ? (
                            <div className={styles.categoryNotice} role="status">
                                {activityCategoryNotice}
                            </div>
                        ) : null}
                    </>
                ) : null}
                <div className={styles.feed}>
                    <CreateFeed
                        activityCategory={activeActivityCategory}
                        activityQuery={deferredActivityQuery}
                        isAdmin={isAdmin}
                        mediaType={activeAvailableMediaType}
                        modelsByMediaMode={modelsByMediaMode}
                        onUseTemplate={setTemplatePreset}
                        section={activeSection}
                        templateMediaType={activeAvailableTemplateMediaType}
                        templateQuery={deferredTemplateQuery}
                        templateScope={templateScope}
                    />
                </div>
            </div>

            <div className={styles.composerDock}>
                {showTaskNotice ? (
                    <div className={styles.composerNotice} role="status">
                        {taskSync.submitting ? (
                            <span className={styles.composerNoticeContent}>正在提交生成任务…</span>
                        ) : (
                            <>
                                <span className={styles.composerNoticeContent}>
                                    <span>最近任务 {taskSync.lastTaskId?.slice(0, 8)}</span>
                                    <Tag
                                        size="small"
                                        theme={generationTaskStatusTheme(taskSync.lastTaskStatus)}
                                        variant="light"
                                    >
                                        {generationTaskStatusLabel(taskSync.lastTaskStatus)}
                                    </Tag>
                                </span>
                                <Button
                                    aria-label="关闭最近任务提示"
                                    className={styles.composerNoticeClose}
                                    icon={<CloseIcon size={16} />}
                                    onClick={() => dismissTaskNotice(taskSync.lastTaskId)}
                                    size="small"
                                    title="关闭最近任务提示"
                                    type="button"
                                    variant="text"
                                />
                            </>
                        )}
                    </div>
                ) : null}
                {catalogNotice ? (
                    <div className={styles.composerNotice} role="status">
                        <span className={styles.composerNoticeContent}>{catalogNotice}</span>
                    </div>
                ) : null}
                {catalogLoading ? (
                    <div aria-hidden className={styles.composerPlaceholder} />
                ) : mediaModes.length > 0 ? (
                    <FloatingChatComposer
                        availableMediaModes={mediaModes}
                        creationReference={creationReference}
                        defaultMediaMode={mediaModes[0]}
                        modelsByMediaMode={modelsByMediaMode}
                        modelsLoading={catalogLoading}
                        onCheckPromptRisk={checkPromptRisk}
                        onCreationReferenceApplied={clearCreationReference}
                        onSend={handleSend}
                        onTemplatePresetApplied={clearRemixPreset}
                        placeholderOverride={
                            activeSection === CREATE_SECTIONS.activities ? "分享你对活动的想法..." : undefined
                        }
                        templatePreset={remixPreset ?? templatePreset}
                    />
                ) : null}
            </div>
        </section>
    );
}
