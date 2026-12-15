"use client";

import { useState } from "react";

import Image from "next/image";
import { useRouter } from "next/navigation";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Alert, Button, Form, Input, Radio, Tag, TagInput, Textarea } from "tdesign-react";

import { GlobalDialog } from "@/components/ui";
import { CONSOLE_WORKSPACE_KEY } from "@/composables/workspace-navigation";
import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { useEffectiveUserRole } from "@/hooks/utils/use-effective-user-role";
import { consoleErrorMessage } from "@/modules/_workspace/_console/composables/_errors";
import { ExploreCategoryField } from "@/modules/_workspace/_console/modules/dans/creation-content/components/explore-category-field";
import { TEMPLATE_RESULT_DISCLAIMER } from "@/modules/_workspace/_index/components/floating-chat-composer/composer-template";
import { useWorkspaceAssetUrl } from "@/modules/_workspace/_index/modules/assets/composables/_asset-url";
import { exploreKindLabel } from "@/modules/_workspace/_index/modules/explore/composables/_explore";

import { CREATE_CATEGORY_QUERY_KEY, CREATE_TEMPLATES_QUERY_ROOT } from "../composables/_create";
import { type PublishTemplateInput, listPublicCategories, publishTemplate } from "../composables/_public-content";
import { resolveTemplatePublishPreview } from "../composables/_template-publish-preview";
import styles from "../styles/create-view.module.css";

const AI_CATALOG_MENU_GROUP = "dans";

const AI_CATALOG_MENU_KEY = "ai-catalog";

const PROMPT_SUMMARY_MAX_LENGTH = 120;

const TEMPLATE_PUBLISH_VIDEO_PREVIEW_SEEK_SECONDS = 0.1;

export type TemplatePublishSource = {
    generationTaskId: string;
    mediaType?: string;
    model?: string;
    previewVideoUrl?: string;
    prompt?: string;
    resultAssetId: string;
    resultStorageFileId?: string;
    thumbnailUrl?: string;
    title?: string;
};

type TemplatePublishDialogProps = {
    onClose: () => void;
    source: TemplatePublishSource;
};

type TemplatePublishForm = {
    categoryKey?: string;
    description?: string;
    tags?: (string | number)[];
    title?: string;
    visibility?: "private" | "public";
};

export function TemplatePublishDialog({ onClose, source }: TemplatePublishDialogProps) {
    const prompt = useMessagePrompt();
    const router = useRouter();
    const queryClient = useQueryClient();
    const [form] = Form.useForm();
    const [failedVideoSrc, setFailedVideoSrc] = useState<string | null>(null);
    const videoStorageFileId =
        source.mediaType?.trim().toLowerCase() === "video" &&
        !source.thumbnailUrl?.trim() &&
        !source.previewVideoUrl?.trim()
            ? source.resultStorageFileId?.trim()
            : undefined;
    const videoUrlQuery = useWorkspaceAssetUrl(videoStorageFileId);
    const preview = resolveTemplatePublishPreview({
        mediaType: source.mediaType,
        previewVideoUrl: source.previewVideoUrl?.trim() || videoUrlQuery.data?.trim(),
        thumbnailUrl: source.thumbnailUrl,
    });
    const videoPreviewFailed = preview?.kind === "video" && failedVideoSrc === preview.src;
    const { ready: roleReady, userRole } = useEffectiveUserRole();
    const isAdmin = roleReady && userRole === "admin";
    const visibility = Form.useWatch("visibility", form) as TemplatePublishForm["visibility"];
    const isPublic = visibility === "public";
    const categoriesQuery = useQuery({
        queryFn: listPublicCategories,
        queryKey: CREATE_CATEGORY_QUERY_KEY,
        refetchOnMount: "always",
    });
    const categories = (categoriesQuery.data ?? []).map((category) => ({
        label: category.label,
        value: category.key,
    }));
    const publishMutation = useMutation({
        mutationFn: (input: PublishTemplateInput) => publishTemplate(input),
        onError: (error) => prompt.error({ content: consoleErrorMessage(error, "模板发布失败，请稍后重试。") }),
        onSuccess: (template) => {
            if (template.status === "submitted") {
                prompt.success("模板已提交平台审核，可在「我的模板」查看进度。");
            } else if (template.visibility === "private") {
                prompt.success("私有模板已保存，可在「我的模板」查看。");
            } else {
                prompt.success("公开模板已发布，已提供给其他成员使用。");
            }
            void queryClient.invalidateQueries({ queryKey: CREATE_TEMPLATES_QUERY_ROOT });
            onClose();
        },
    });
    const title = source.title?.trim();
    const sourceTitle = title || "未命名生成结果";
    const sourceModel = source.model?.trim() || "未标注模型";
    const sourceMediaType = exploreKindLabel(source.mediaType);
    const publicLabel = isAdmin ? "公开发布（直接上架）" : "公开发布（提交审核）";
    const submitLabel = isPublic ? (isAdmin ? "发布公开模板" : "提交审核") : "保存为私有模板";
    const visibilityMessage = isPublic
        ? isAdmin
            ? "公开发布会直接上架；模板封面、标题、描述、提示词、模型和生成参数会提供给其他成员使用。"
            : "公开发布会提交平台审核；审核通过并上架后，模板封面、标题、描述、提示词、模型和生成参数会提供给其他成员使用。"
        : "私有模板仅自己可见，不进入公开探索；模板封面、标题、描述、提示词、模型和生成参数不会提供给其他成员。";
    const categoryHelp = isPublic
        ? "用于公开探索页筛选；不选仍可发布，但公开模板不会归入任何分类。"
        : "私有模板不会进入公开分类；公开上架后分类才会生效。";
    const categoryEmptyState =
        !categoriesQuery.isPending && !categoriesQuery.isError && categories.length === 0 ? (
            <Alert
                className="mb-4"
                message="平台暂未配置探索分类，可先不选择发布；管理员可在「管理控制台 → DANS 管控 → AI → 能力目录 → 目录项」创建探索分类。"
                operation={
                    isAdmin ? (
                        <Button onClick={() => router.push(aiCatalogPath())} size="small" variant="text">
                            前往能力目录
                        </Button>
                    ) : undefined
                }
                theme="warning"
            />
        ) : undefined;

    const submit = (values: TemplatePublishForm) => {
        const nextTitle = values.title?.trim();

        if (!nextTitle) {
            prompt.error({ content: "请输入模板标题。" });
            return;
        }

        publishMutation.mutate({
            categoryKey: values.categoryKey || undefined,
            description: values.description?.trim() || undefined,
            generationTaskId: source.generationTaskId,
            resultAssetId: source.resultAssetId,
            tags: normalizedTags(values.tags),
            title: nextTitle,
            visibility: values.visibility === "public" ? "public" : "private",
        });
    };

    const close = () => {
        if (!publishMutation.isPending) {
            onClose();
        }
    };

    return (
        <GlobalDialog
            confirmLoading={publishMutation.isPending}
            footer={
                <div style={{ display: "flex", justifyContent: "flex-end", gap: 8 }}>
                    <Button disabled={publishMutation.isPending} onClick={close} variant="outline">
                        取消
                    </Button>
                    <Button
                        disabled={publishMutation.isPending}
                        loading={publishMutation.isPending}
                        onClick={() => form.submit()}
                        theme="primary"
                    >
                        {submitLabel}
                    </Button>
                </div>
            }
            onClose={close}
            open
            title="发布为 AI 模板"
            width="min(680px, calc(100vw - 32px))"
        >
            <Form
                form={form}
                initialData={{ tags: [], title: title ?? "", visibility: "private" }}
                labelAlign="top"
                layout="vertical"
                onSubmit={({ validateResult }) => {
                    if (validateResult === true) {
                        submit(form.getFieldsValue(true) as TemplatePublishForm);
                    }
                }}
            >
                <section
                    aria-label="发布来源"
                    className="mb-4 rounded-lg border border-[var(--td-component-stroke)] bg-[var(--td-bg-color-secondarycontainer)] p-3"
                >
                    <div className="flex flex-col gap-3 sm:flex-row sm:items-start">
                        <div className="relative h-28 w-full shrink-0 overflow-hidden rounded-md bg-[var(--td-bg-color-container)] sm:h-20 sm:w-28">
                            {preview?.kind === "image" ? (
                                <Image
                                    alt={`${sourceTitle} 封面`}
                                    className="object-cover"
                                    fill
                                    sizes="112px"
                                    src={preview.src}
                                    unoptimized
                                />
                            ) : preview?.kind === "video" && !videoPreviewFailed ? (
                                <video
                                    aria-label={`${sourceTitle} 视频预览`}
                                    className="absolute inset-0 h-full w-full object-cover"
                                    muted
                                    onError={() => setFailedVideoSrc(preview.src)}
                                    onLoadedMetadata={(event) => {
                                        const duration = event.currentTarget.duration;

                                        if (Number.isFinite(duration)) {
                                            event.currentTarget.currentTime = Math.min(
                                                TEMPLATE_PUBLISH_VIDEO_PREVIEW_SEEK_SECONDS,
                                                duration,
                                            );
                                        }
                                    }}
                                    playsInline
                                    preload="metadata"
                                    src={`${preview.src}#t=${TEMPLATE_PUBLISH_VIDEO_PREVIEW_SEEK_SECONDS}`}
                                />
                            ) : (
                                <span className="flex h-full items-center justify-center text-xs text-[var(--td-text-color-placeholder)]">
                                    {sourceMediaType}
                                </span>
                            )}
                        </div>
                        <div className="min-w-0 flex-1">
                            <div className="flex flex-wrap items-center gap-2">
                                <Tag size="small" theme="primary" variant="light">
                                    {sourceMediaType}
                                </Tag>
                                <span className="line-clamp-2 min-w-0 text-sm font-medium break-words">
                                    {sourceTitle}
                                </span>
                            </div>
                            <p className="mt-1 text-xs text-[var(--td-text-color-secondary)]">模型：{sourceModel}</p>
                            <p className="mt-1 line-clamp-2 text-xs leading-5 break-words text-[var(--td-text-color-secondary)]">
                                提示词：{promptSummary(source.prompt)}
                            </p>
                        </div>
                    </div>
                </section>
                <div className={styles.visibilityDialog}>
                    <p className={styles.templateResultDisclaimer}>{TEMPLATE_RESULT_DISCLAIMER}</p>
                    <Alert message={visibilityMessage} theme={isPublic ? "warning" : "info"} />
                    <Form.FormItem
                        label="发布范围"
                        name="visibility"
                        rules={[{ message: "请选择发布范围。", required: true }]}
                    >
                        <Radio.Group>
                            <Radio value="private">仅个人可见</Radio>
                            <Radio value="public">{publicLabel}</Radio>
                        </Radio.Group>
                    </Form.FormItem>
                    <p className={styles.visibilityHint}>
                        {isPublic
                            ? "模板会沿用当前生成记录的提示词、模型和生成参数，并与封面、标题、描述一起随公开模板提供给其他成员使用。"
                            : "私有模板不会进入公开探索；分类将在公开上架后生效。"}
                    </p>
                </div>
                <Form.FormItem
                    label="模板标题"
                    name="title"
                    rules={[
                        { message: "请输入模板标题。", required: true, whitespace: true },
                        { max: 512, message: "模板标题不能超过 512 个字符。" },
                    ]}
                >
                    <Input maxlength={512} placeholder="请输入模板标题" />
                </Form.FormItem>
                <Form.FormItem label="模板描述" name="description">
                    <Textarea autosize={{ maxRows: 5, minRows: 3 }} placeholder="说明模板适用场景和效果" />
                </Form.FormItem>
                <ExploreCategoryField
                    emptyContent={categoryEmptyState}
                    error={categoriesQuery.error}
                    help={categoryHelp}
                    label="模板分类"
                    loading={categoriesQuery.isPending}
                    loadingText="正在加载平台探索分类"
                    onRetry={() => void categoriesQuery.refetch()}
                    options={categories}
                    placeholder={categories.length === 0 ? "暂无可用分类，可留空" : "可选，选择一个探索分类"}
                />
                <Form.FormItem help="输入标签后按回车添加，点击标签可移除。" label="模板标签" name="tags">
                    <TagInput placeholder="输入后回车添加" />
                </Form.FormItem>
            </Form>
        </GlobalDialog>
    );
}

function aiCatalogPath(): string {
    const params = new URLSearchParams({ [AI_CATALOG_MENU_GROUP]: AI_CATALOG_MENU_KEY });

    return `/workspace/${encodeURIComponent(CONSOLE_WORKSPACE_KEY)}?${params.toString()}`;
}

function promptSummary(value?: string): string {
    const text = value?.replace(/\s+/g, " ").trim();

    if (!text) {
        return "未提供提示词";
    }

    return text.length > PROMPT_SUMMARY_MAX_LENGTH ? `${text.slice(0, PROMPT_SUMMARY_MAX_LENGTH)}…` : text;
}

function normalizedTags(values?: (string | number)[]): string[] {
    const tags = (values ?? []).map((value) => String(value).trim()).filter(Boolean);

    return [...new Set(tags)];
}
