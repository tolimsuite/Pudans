"use client";

import { useMemo, useState } from "react";

import { useQuery } from "@tanstack/react-query";
import { Alert, Button, DatePicker, Form, Input, Select, Switch, Textarea } from "tdesign-react";

import { GlobalDialog } from "@/components/ui";
import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { consoleErrorMessage } from "@/modules/_workspace/_console/composables/_errors";
import { IdentityDialogFooter } from "@/modules/_workspace/_console/modules/identity/components/identity-dialog-footer";
import { listPublicTemplates } from "@/modules/_workspace/_index/modules/create/composables/_public-content";

import { dateTimeInputValue, instantValue } from "../../composables/_billing-meta";
import {
    type Activity,
    type ActivityUpsertInput,
    createActivity,
    listAssets,
    updateActivity,
} from "../../composables/_dans";
import { useExploreCategoryOptions } from "../composables/_explore-categories";
import { ExploreCategoryField } from "./explore-category-field";

type ActivityCreateDialogProps = {
    activity?: Activity;
    onClose: () => void;
    onSaved: () => void;
};

type ActivityCreateForm = {
    categoryKey?: string;
    coverAssetId?: string;
    description?: string;
    endsAt?: string;
    official?: boolean;
    prizes?: string;
    rules?: string;
    startsAt?: string;
    templateId?: string;
    title?: string;
};

// 创建或编辑活动草稿，并从平台分类目录选择分类。
export function ActivityCreateDialog({ activity, onClose, onSaved }: ActivityCreateDialogProps) {
    const prompt = useMessagePrompt();
    const [form] = Form.useForm();
    const [pending, setPending] = useState(false);
    const editing = Boolean(activity);
    const categoriesQuery = useExploreCategoryOptions();
    const coverAssetsQuery = useQuery({
        queryFn: () => listAssets(100, "image"),
        queryKey: ["dans", "creation", "activity-cover-assets"],
    });
    const templatesQuery = useQuery({
        queryFn: () => listPublicTemplates({ limit: 100 }),
        queryKey: ["dans", "creation", "activity-template-options"],
    });
    const coverOptions = useMemo(
        () =>
            (coverAssetsQuery.data?.items ?? []).flatMap((asset) =>
                asset.id ? [{ label: asset.name?.trim() || asset.id, value: asset.id }] : [],
            ),
        [coverAssetsQuery.data],
    );
    const templateOptions = useMemo(() => {
        const options = (templatesQuery.data?.items ?? []).flatMap((template) =>
            template.id ? [{ label: template.title?.trim() || template.name || template.id, value: template.id }] : [],
        );

        if (activity?.templateId && !options.some((option) => option.value === activity.templateId)) {
            options.unshift({ label: "当前模板", value: activity.templateId });
        }

        return options;
    }, [activity, templatesQuery.data]);

    const submit = async (values: ActivityCreateForm) => {
        const title = values.title?.trim();

        if (!title) {
            prompt.error({ content: "请输入活动标题。" });
            return;
        }

        const input: ActivityUpsertInput = {
            categoryKey: values.categoryKey || undefined,
            coverAssetId: values.coverAssetId || undefined,
            description: values.description?.trim() || undefined,
            endsAt: instantValue(values.endsAt),
            official: values.official ?? true,
            prizes: values.prizes?.trim() || undefined,
            rules: values.rules?.trim() || undefined,
            startsAt: instantValue(values.startsAt),
            templateId: values.templateId || undefined,
            title,
        };

        setPending(true);
        try {
            if (activity) {
                await updateActivity(activity.id, input);
                prompt.success({ content: "活动已更新。" });
            } else {
                await createActivity(input);
                prompt.success({ content: "活动已创建。" });
            }
            onSaved();
            onClose();
        } catch (error) {
            prompt.error({
                content: consoleErrorMessage(error, activity ? "活动更新失败。" : "活动创建失败。"),
            });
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
                    submitLabel={editing ? "保存" : "创建"}
                />
            }
            onClose={close}
            open
            title={editing ? "编辑活动" : "新建活动"}
            width={760}
        >
            <Form
                form={form}
                initialData={{
                    categoryKey: activity?.categoryKey,
                    coverAssetId: activity?.coverAssetId,
                    description: activity?.description ?? "",
                    endsAt: dateTimeInputValue(activity?.endsAt),
                    official: activity?.official ?? true,
                    prizes: activity?.prizes ?? "",
                    rules: activity?.rules ?? "",
                    startsAt: dateTimeInputValue(activity?.startsAt),
                    templateId: activity?.templateId,
                    title: activity?.title ?? "",
                }}
                labelAlign="top"
                layout="vertical"
                onSubmit={({ validateResult }) => {
                    if (validateResult === true) {
                        void submit(form.getFieldsValue(true) as ActivityCreateForm);
                    }
                }}
            >
                <Alert
                    className="mb-4"
                    message={
                        editing
                            ? "活动审核通过、上架或归档后不能编辑。"
                            : "新建活动先保存为私有草稿，审核通过并上架后公开。"
                    }
                    theme="info"
                />

                <Form.FormItem
                    label="活动标题"
                    name="title"
                    rules={[
                        { message: "请输入活动标题。", required: true, whitespace: true },
                        { max: 512, message: "活动标题不能超过 512 个字符。" },
                    ]}
                >
                    <Input maxlength={512} placeholder="请输入活动标题" />
                </Form.FormItem>

                <Form.FormItem label="官方活动" name="official">
                    <Switch />
                </Form.FormItem>

                <ExploreCategoryField
                    error={categoriesQuery.error}
                    help="分类来自平台的活动分类目录。"
                    label="活动分类"
                    loading={categoriesQuery.isPending}
                    onRetry={() => void categoriesQuery.refetch()}
                    options={categoriesQuery.options}
                    placeholder="可选，选择一个活动分类"
                />

                <Form.FormItem label="活动描述" name="description">
                    <Textarea autosize={{ maxRows: 5, minRows: 3 }} placeholder="说明活动主题和参与方式" />
                </Form.FormItem>

                <Form.FormItem label="活动规则" name="rules">
                    <Textarea autosize={{ maxRows: 8, minRows: 4 }} placeholder="填写投稿要求、评选规则等" />
                </Form.FormItem>

                <Form.FormItem label="奖品设置" name="prizes">
                    <Textarea autosize={{ maxRows: 6, minRows: 3 }} placeholder="填写奖品名称、数量或发放说明" />
                </Form.FormItem>

                <Form.FormItem help="可选，从平台资产库选择图片资产。" label="活动封面" name="coverAssetId">
                    <Select
                        clearable
                        filterable
                        loading={coverAssetsQuery.isPending}
                        options={coverOptions}
                        placeholder={coverAssetsQuery.isError ? "封面资产加载失败，可稍后重试" : "选择活动封面图片"}
                    />
                </Form.FormItem>
                {coverAssetsQuery.isError ? (
                    <Alert
                        className="mb-4"
                        message={`封面资产加载失败：${consoleErrorMessage(coverAssetsQuery.error)}`}
                        operation={
                            <Button onClick={() => void coverAssetsQuery.refetch()} size="small" variant="text">
                                重试
                            </Button>
                        }
                        theme="error"
                    />
                ) : null}

                <Form.FormItem help="可选，只会列出当前身份可见的公开模板。" label="活动模板" name="templateId">
                    <Select
                        clearable
                        filterable
                        loading={templatesQuery.isPending}
                        options={templateOptions}
                        placeholder={templatesQuery.isError ? "模板加载失败，可稍后重试" : "选择活动使用的模板"}
                    />
                </Form.FormItem>
                {templatesQuery.isError ? (
                    <Alert
                        className="mb-4"
                        message={`活动模板加载失败：${consoleErrorMessage(templatesQuery.error)}`}
                        operation={
                            <Button onClick={() => void templatesQuery.refetch()} size="small" variant="text">
                                重试
                            </Button>
                        }
                        theme="error"
                    />
                ) : null}

                <div className="grid gap-x-4 md:grid-cols-2">
                    <Form.FormItem
                        label="开始时间"
                        name="startsAt"
                        rules={[
                            {
                                validator: (value) => {
                                    const startsAt = timeMillis(value);
                                    const endsAt = timeMillis(form.getFieldValue("endsAt"));

                                    if (!Number.isFinite(startsAt) || !Number.isFinite(endsAt) || startsAt < endsAt) {
                                        return true;
                                    }

                                    return { message: "开始时间必须早于结束时间。", result: false };
                                },
                            },
                        ]}
                    >
                        <DatePicker
                            clearable
                            enableTimePicker
                            format="YYYY-MM-DD HH:mm:ss"
                            placeholder="请选择开始时间"
                            style={{ width: "100%" }}
                            valueType="YYYY-MM-DD HH:mm:ss"
                        />
                    </Form.FormItem>
                    <Form.FormItem
                        label="结束时间"
                        name="endsAt"
                        rules={[
                            {
                                validator: (value) => {
                                    const startsAt = timeMillis(form.getFieldValue("startsAt"));
                                    const endsAt = timeMillis(value);

                                    if (!Number.isFinite(startsAt) || !Number.isFinite(endsAt) || endsAt > startsAt) {
                                        return true;
                                    }

                                    return { message: "结束时间必须晚于开始时间。", result: false };
                                },
                            },
                        ]}
                    >
                        <DatePicker
                            clearable
                            enableTimePicker
                            format="YYYY-MM-DD HH:mm:ss"
                            placeholder="请选择结束时间"
                            style={{ width: "100%" }}
                            valueType="YYYY-MM-DD HH:mm:ss"
                        />
                    </Form.FormItem>
                </div>
            </Form>
        </GlobalDialog>
    );
}

// 统一把表单时间转为时间戳，空值按未设置处理以允许不设周期。
function timeMillis(value: unknown): number {
    const instant = instantValue(value as string | Date | null);

    return instant ? Date.parse(instant) : Number.NaN;
}
