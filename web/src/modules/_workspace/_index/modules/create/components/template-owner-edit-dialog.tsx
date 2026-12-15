"use client";

import { useMemo, useState } from "react";

import { useQuery } from "@tanstack/react-query";
import { Alert, Button, Form, Input, Select, TagInput, Textarea } from "tdesign-react";

import { GlobalDialog } from "@/components/ui";
import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { consoleErrorMessage } from "@/modules/_workspace/_console/composables/_errors";
import type { Template } from "@/modules/_workspace/_console/modules/dans/composables/_dans";
import { IdentityDialogFooter } from "@/modules/_workspace/_console/modules/identity/components/identity-dialog-footer";
import { listWorkspaceAssets } from "@/modules/_workspace/_index/composables/_workspace-assets";

import { CREATE_CATEGORY_QUERY_KEY } from "../composables/_create";
import { editOwnedTemplate, listPublicCategories } from "../composables/_public-content";

type TemplateOwnerEditDialogProps = {
    onClose: () => void;
    onSaved: () => void;
    template: Template;
};

type TemplateOwnerEditForm = {
    categoryKey?: string;
    coverAssetId?: string;
    description?: string;
    prompt?: string;
    settingsJson?: string;
    tags?: (string | number)[];
    title?: string;
};

const COVER_LIMIT = 100;

// 草稿与驳回模板允许作者调整可复用内容，媒体类型与参数结构仍由原模板决定。
export function TemplateOwnerEditDialog({ onClose, onSaved, template }: TemplateOwnerEditDialogProps) {
    const prompt = useMessagePrompt();
    const [form] = Form.useForm();
    const [pending, setPending] = useState(false);
    const mediaType = template.mediaType === "image" || template.mediaType === "video" ? template.mediaType : null;
    const mediaTypeLabel = mediaType === "video" ? "视频" : mediaType === "image" ? "图片" : "未知类型";
    const categoriesQuery = useQuery({
        queryFn: listPublicCategories,
        queryKey: CREATE_CATEGORY_QUERY_KEY,
    });
    const coversQuery = useQuery({
        enabled: mediaType !== null,
        queryFn: () => listWorkspaceAssets({ kind: mediaType ?? undefined, limit: COVER_LIMIT }),
        queryKey: ["index", "creation", "template-owner-covers", mediaType],
    });
    const categoryOptions = useMemo(
        () => (categoriesQuery.data ?? []).map((category) => ({ label: category.label, value: category.key })),
        [categoriesQuery.data],
    );
    const coverOptions = useMemo(() => {
        const options = (coversQuery.data?.items ?? []).flatMap((asset) =>
            asset.id ? [{ label: asset.name?.trim() || asset.id, value: asset.id }] : [],
        );

        if (template.coverAssetId && !options.some((option) => option.value === template.coverAssetId)) {
            options.unshift({ label: "当前封面", value: template.coverAssetId });
        }

        return options;
    }, [coversQuery.data?.items, template.coverAssetId]);

    const submit = async (values: TemplateOwnerEditForm) => {
        const title = values.title?.trim();
        const promptText = values.prompt?.trim();

        if (!title || !promptText) {
            prompt.error({ content: "模板标题和预设提示词不能为空。" });
            return;
        }

        let settings: Record<string, unknown>;

        try {
            settings = parseSettings(values.settingsJson);
        } catch (error) {
            prompt.error({
                content: error instanceof Error ? error.message : "生成参数必须是 JSON 对象。",
            });
            return;
        }

        setPending(true);
        try {
            await editOwnedTemplate(template.id, {
                categoryKey: values.categoryKey?.trim() ?? "",
                coverAssetId: values.coverAssetId || undefined,
                description: values.description?.trim() ?? "",
                operation: template.operation,
                prompt: promptText,
                settings,
                tags: normalizedTags(values.tags),
                title,
                toolMode: template.toolMode,
            });
            prompt.success({ content: "模板已更新。" });
            onSaved();
        } catch (error) {
            prompt.error({ content: consoleErrorMessage(error, "模板更新失败。") });
        } finally {
            setPending(false);
        }
    };

    const close = () => {
        if (!pending) {
            onClose();
        }
    };

    return (
        <GlobalDialog
            confirmLoading={pending}
            footer={
                <IdentityDialogFooter
                    onCancel={close}
                    onSubmit={() => form.submit()}
                    pending={pending}
                    submitLabel="保存"
                />
            }
            onClose={close}
            open
            title="编辑模板"
            width={760}
        >
            <Form
                form={form}
                initialData={{
                    categoryKey: template.categoryKey,
                    coverAssetId: template.coverAssetId,
                    description: template.description ?? "",
                    prompt: template.prompt ?? "",
                    settingsJson: JSON.stringify(template.settings ?? {}, null, 2),
                    tags: template.tags ?? [],
                    title: template.title ?? template.name ?? "",
                }}
                labelAlign="top"
                layout="vertical"
                onSubmit={({ validateResult }) => {
                    if (validateResult === true) {
                        void submit(form.getFieldsValue(true) as TemplateOwnerEditForm);
                    }
                }}
            >
                <Alert
                    className="mb-4"
                    message={`当前模板类型为${mediaTypeLabel}，媒体类型与参数结构不支持在此修改。`}
                    theme="info"
                />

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

                <Form.FormItem label="模板分类" name="categoryKey">
                    <Select
                        clearable
                        filterable
                        loading={categoriesQuery.isPending}
                        options={categoryOptions}
                        placeholder="可选，选择一个探索分类"
                    />
                </Form.FormItem>
                {categoriesQuery.isError ? (
                    <Alert
                        className="mb-4"
                        message={`分类加载失败：${consoleErrorMessage(categoriesQuery.error)}。仍可不选分类保存。`}
                        operation={
                            <Button onClick={() => void categoriesQuery.refetch()} size="small" variant="text">
                                重试
                            </Button>
                        }
                        theme="error"
                    />
                ) : null}

                <Form.FormItem
                    help={`候选封面来自当前账号最近 ${COVER_LIMIT} 个${mediaTypeLabel}资产。`}
                    label="模板封面"
                    name="coverAssetId"
                    rules={[{ message: "请选择模板封面。", required: true }]}
                >
                    <Select
                        filterable
                        loading={coversQuery.isPending}
                        options={coverOptions}
                        placeholder="选择当前账号下的封面资产"
                    />
                </Form.FormItem>
                {coversQuery.isError ? (
                    <Alert
                        className="mb-4"
                        message={`封面资产加载失败：${consoleErrorMessage(coversQuery.error)}。`}
                        operation={
                            <Button onClick={() => void coversQuery.refetch()} size="small" variant="text">
                                重试
                            </Button>
                        }
                        theme="error"
                    />
                ) : null}

                <Form.FormItem
                    label="预设提示词"
                    name="prompt"
                    rules={[{ message: "请输入预设提示词。", required: true, whitespace: true }]}
                >
                    <Textarea autosize={{ maxRows: 8, minRows: 4 }} placeholder="用户套用模板时带入的提示词" />
                </Form.FormItem>

                <Form.FormItem help="必须是 JSON 对象；留空表示不预设生成参数。" label="生成参数" name="settingsJson">
                    <Textarea autosize={{ maxRows: 8, minRows: 3 }} placeholder="{}" />
                </Form.FormItem>

                <Form.FormItem label="模板描述" name="description">
                    <Textarea autosize={{ maxRows: 5, minRows: 3 }} placeholder="说明模板适用场景和效果" />
                </Form.FormItem>

                <Form.FormItem help="输入标签后按回车添加，点击标签可移除。" label="模板标签" name="tags">
                    <TagInput placeholder="输入后回车添加" />
                </Form.FormItem>
            </Form>
        </GlobalDialog>
    );
}

function parseSettings(value?: string): Record<string, unknown> {
    const trimmed = value?.trim();

    if (!trimmed) {
        return {};
    }

    let parsed: unknown;

    try {
        parsed = JSON.parse(trimmed);
    } catch {
        throw new Error("生成参数必须是有效的 JSON 对象。");
    }

    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
        throw new Error("生成参数必须是 JSON 对象。");
    }

    return parsed as Record<string, unknown>;
}

// 标签输入允许数字，统一转成去重后的字符串数组提交。
function normalizedTags(values?: (string | number)[]): string[] {
    const tags = (values ?? []).map((value) => String(value).trim()).filter(Boolean);

    return [...new Set(tags)];
}
