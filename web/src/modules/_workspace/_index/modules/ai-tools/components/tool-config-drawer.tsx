"use client";

import { useEffect, useMemo, useRef, useState } from "react";

import type { AgentRun, GenerationTaskSummary } from "@pudans-dev/api-client";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { UploadIcon } from "tdesign-icons-react";
import {
    Alert,
    Button,
    Drawer,
    Form,
    InputNumber,
    Loading,
    Progress,
    Select,
    Slider,
    Tag,
    Textarea,
    Upload,
} from "tdesign-react";

import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { consoleErrorMessage } from "@/modules/_workspace/_console/composables/_errors";
import {
    type VoiceProfile,
    listMyVoices,
    listPublicVoices,
} from "@/modules/_workspace/_console/modules/dans/composables/_dans";
import {
    DANS_AGENT_SESSIONS_KEY,
    DANS_AGENT_SESSION_SUMMARY_KEY,
    DANS_CREATION_ASSETS_KEY,
    DANS_CREATION_ASSET_FACETS_KEY,
    DANS_CREATION_TASKS_KEY,
    DANS_VOICE_MINE_KEY,
    DANS_VOICE_PUBLIC_KEY,
} from "@/modules/_workspace/_console/modules/dans/composables/_query-keys";
import {
    generationTaskErrorMessage,
    generationTaskProgress,
    generationTaskStatusLabel,
    generationTaskStatusTheme,
    isActiveGenerationTaskStatus,
    isGenerationTaskSensitiveError,
} from "@/modules/_workspace/_console/modules/dans/creation-tasks/composables/_task-status";
import {
    conversationMessageFromAgent,
    conversationTitleFromPrompt,
    messageText,
} from "@/modules/_workspace/_index/components/conversation/conversation-utils";
import {
    composerDurationBounds,
    composerQuantityLimit,
    composerRatioOptions,
    composerResolutionOptions,
    normalizeComposerQuantity,
} from "@/modules/_workspace/_index/components/floating-chat-composer/composer-types";
import {
    CONVERSATION_SESSIONS_QUERY_KEY,
    CONVERSATION_SUMMARY_QUERY_KEY,
    conversationMessagesQueryKey,
    createConversationSession,
    getConversationRunStatus,
    listConversationMessages,
    startConversationRun,
} from "@/modules/_workspace/_index/composables/_conversation";
import { ASSET_LIBRARY_QUERY_ROOT } from "@/modules/_workspace/_index/modules/assets/composables/_library-data";
import { CREATE_PUBLIC_WORKS_QUERY_KEY } from "@/modules/_workspace/_index/modules/create/composables/_create";
import {
    CREATION_TASKS_QUERY_KEY,
    getGenerationTaskStatus,
    isActiveGenerationTask,
    startCreationGeneration,
} from "@/modules/_workspace/_index/modules/create/composables/_generation";
import {
    beginTaskSubmission,
    markTaskSubmissionFailed,
    markTaskSubmitted,
    reconcileGenerationTasks,
} from "@/stores/_workspace/task-store";

import type { AiToolDefinition, AiToolModel } from "../composables/_tool-catalog";
import {
    costSafeToolSettings,
    toolComposerMode,
    toolDefaultSettings,
    toolModelOption,
} from "../composables/_tool-defaults";
import styles from "../styles/ai-tools.module.css";
import { AiToolIcon } from "./ai-tool-icon";

type ToolConfigDrawerProps = {
    onClose: () => void;
    tool: AiToolDefinition;
};

type ToolFormValues = {
    duration?: number;
    modelId?: string;
    prompt?: string;
    quantity?: number;
    ratio?: string;
    resolution?: string;
    speed?: number;
    temperature?: number;
    voiceId?: string;
    volume?: number;
};

const TEXT_TEMPERATURE_DEFAULT = 0.7;
const TTS_SPEED_DEFAULT = 1;
const TTS_VOLUME_DEFAULT = 50;

const TEXT_ACTIVE_STATUSES = new Set(["pending", "queued", "running", "streaming", "waiting_approval"]);
const TEXT_STATUS_LABELS: Record<string, string> = {
    cancelled: "已取消",
    completed: "已完成",
    failed: "失败",
    pending: "排队中",
    queued: "排队中",
    running: "生成中",
    streaming: "生成中",
    waiting_approval: "等待确认",
};

// 工具参数全部收敛到表单模型，提交前再由保底函数做二次校验。
export function ToolConfigDrawer({ onClose, tool }: ToolConfigDrawerProps) {
    const prompt = useMessagePrompt();
    const queryClient = useQueryClient();
    const [form] = Form.useForm();
    const [selectedModelId, setSelectedModelId] = useState(tool.models[0]?.id ?? "");
    const [editFile, setEditFile] = useState<File>();
    const [submitting, setSubmitting] = useState(false);
    const [submitError, setSubmitError] = useState<string>();
    const [mediaTask, setMediaTask] = useState<GenerationTaskSummary>();
    const [textRun, setTextRun] = useState<AgentRun>();
    const [textSessionId, setTextSessionId] = useState<string>();
    const [textOutput, setTextOutput] = useState<string>();
    const terminalTaskRef = useRef<string | undefined>(undefined);
    const terminalRunRef = useRef<string | undefined>(undefined);

    const selectedModel = useMemo(
        () => tool.models.find((model) => model.id === selectedModelId) ?? tool.models[0],
        [selectedModelId, tool.models],
    );
    const modelOption = useMemo(() => toolModelOption(tool, selectedModel), [selectedModel, tool]);
    const initialValues = useMemo(() => initialToolValues(tool, selectedModel), [selectedModel, tool]);
    const taskId = mediaTask?.id;
    const runId = textRun?.id;

    const publicVoicesQuery = useQuery({
        enabled: tool.key === "generate_tts",
        queryFn: () => listPublicVoices(100),
        queryKey: DANS_VOICE_PUBLIC_KEY,
    });
    const mineVoicesQuery = useQuery({
        enabled: tool.key === "generate_tts",
        queryFn: () => listMyVoices(100),
        queryKey: DANS_VOICE_MINE_KEY,
    });
    const voices = useMemo(() => {
        const byId = new Map<string, VoiceProfile>();

        for (const voice of [...(publicVoicesQuery.data?.items ?? []), ...(mineVoicesQuery.data?.items ?? [])]) {
            if (voice.id && voice.status === "ACTIVE") {
                byId.set(voice.id, voice);
            }
        }

        return [...byId.values()];
    }, [mineVoicesQuery.data?.items, publicVoicesQuery.data?.items]);
    const compatibleVoices = useMemo(
        () => voices.filter((voice) => voiceSupportsModel(voice, selectedModel?.logicalId)),
        [selectedModel?.logicalId, voices],
    );
    const voiceLoading = (publicVoicesQuery.isPending || mineVoicesQuery.isPending) && voices.length === 0;
    const voiceError =
        compatibleVoices.length === 0 && (publicVoicesQuery.error ?? mineVoicesQuery.error)
            ? consoleErrorMessage(publicVoicesQuery.error ?? mineVoicesQuery.error, "音色列表加载失败。")
            : undefined;

    const taskStatusQuery = useQuery({
        enabled: Boolean(taskId),
        queryFn: () => getGenerationTaskStatus(taskId ?? ""),
        queryKey: ["index", "creation", "generation-status", taskId],
        refetchInterval: (query) => (isActiveGenerationTask(query.state.data?.task ?? {}) ? 2500 : false),
    });
    const runStatusQuery = useQuery({
        enabled: Boolean(runId),
        queryFn: () => getConversationRunStatus(runId ?? ""),
        queryKey: ["index", "ai-tools", "conversation-run-status", runId],
        refetchInterval: (query) => (isActiveTextRun(query.state.data?.status) ? 2500 : false),
    });
    const task = taskStatusQuery.data?.task ?? mediaTask;
    const run = runStatusQuery.data ?? textRun;
    const taskStatus = task?.status;
    const runStatus = run?.status;
    const taskTerminal = isTerminalTaskStatus(taskStatus);
    const runTerminal = isTerminalRunStatus(runStatus);
    const taskLocked =
        Boolean(taskId) &&
        (taskStatusQuery.isPending ||
            taskStatusQuery.isError ||
            (!taskTerminal && (isActiveGenerationTaskStatus(taskStatus) || !taskStatus)));
    const runLocked =
        Boolean(runId) &&
        (runStatusQuery.isPending ||
            runStatusQuery.isError ||
            (!runTerminal && (isActiveTextRun(runStatus) || !runStatus)));
    const busy = submitting || taskLocked || runLocked;

    const resolutionOptions = useMemo(
        () =>
            tool.mediaType === "image" || tool.mediaType === "video"
                ? composerResolutionOptions(modelOption ?? undefined, tool.mediaType)
                : [],
        [modelOption, tool.mediaType],
    );
    const ratioOptions = useMemo(
        () =>
            tool.mediaType === "image"
                ? composerRatioOptions(modelOption ?? undefined, "image", toolComposerMode(tool))
                : [],
        [modelOption, tool],
    );
    const durationBounds = useMemo(
        () =>
            tool.mediaType === "video"
                ? composerDurationBounds(modelOption ?? undefined, "video")
                : { defaultValue: 1, max: 10, min: 1, step: 1 },
        [modelOption, tool.mediaType],
    );
    const quantityLimit = useMemo(
        () => (tool.key === "edit_image" ? 1 : composerQuantityLimit(modelOption ?? undefined, "image")),
        [modelOption, tool.key],
    );
    const voiceDeclared = modelOption?.parameterKeys?.includes("voiceId") === true;
    const speedDeclared = modelOption?.parameterKeys?.includes("rate") === true;
    const volumeDeclared = modelOption?.parameterKeys?.includes("volume") === true;

    useEffect(() => {
        if (tool.key !== "generate_tts") {
            return;
        }
        if (compatibleVoices.length === 0) {
            form.setFieldsValue({ voiceId: undefined });
            return;
        }

        const current = typeof form.getFieldValue === "function" ? form.getFieldValue("voiceId") : undefined;

        if (typeof current === "string" && compatibleVoices.some((voice) => voice.id === current)) {
            return;
        }

        form.setFieldsValue({ voiceId: compatibleVoices[0].id });
    }, [compatibleVoices, form, tool.key]);

    useEffect(() => {
        if (!task?.id || !taskStatus || terminalTaskRef.current === `${task.id}:${taskStatus}`) {
            return;
        }

        if (taskStatus === "succeeded") {
            terminalTaskRef.current = `${task.id}:${taskStatus}`;
            void prompt.success("已保存至个人资产");
            reconcileGenerationTasks([task], queryClient);
            void Promise.all([
                queryClient.invalidateQueries({ queryKey: ASSET_LIBRARY_QUERY_ROOT }),
                queryClient.invalidateQueries({ queryKey: DANS_CREATION_ASSETS_KEY }),
                queryClient.invalidateQueries({ queryKey: DANS_CREATION_ASSET_FACETS_KEY }),
                queryClient.invalidateQueries({ queryKey: DANS_CREATION_TASKS_KEY }),
                queryClient.invalidateQueries({ queryKey: CREATION_TASKS_QUERY_KEY }),
                queryClient.invalidateQueries({ queryKey: CREATE_PUBLIC_WORKS_QUERY_KEY }),
            ]);
            return;
        }
        if (taskStatus === "failed") {
            terminalTaskRef.current = `${task.id}:${taskStatus}`;
            void prompt.error({
                content: generationTaskErrorMessage(task.errorCode, task.errorMessage),
                title: isGenerationTaskSensitiveError(task.errorCode, task.errorMessage)
                    ? "输入包含敏感内容"
                    : "生成失败",
            });
            return;
        }
        if (taskStatus === "cancelled") {
            terminalTaskRef.current = `${task.id}:${taskStatus}`;
            void prompt.warning(task.errorMessage?.trim() || "生成任务已取消。");
        }
    }, [prompt, queryClient, task, taskStatus]);

    useEffect(() => {
        if (!run?.id || !runStatus || terminalRunRef.current === `${run.id}:${runStatus}`) {
            return;
        }

        if (runStatus === "completed") {
            terminalRunRef.current = `${run.id}:${runStatus}`;
            void prompt.success("文本已生成并保存到新会话");
            void Promise.all([
                queryClient.invalidateQueries({ queryKey: CONVERSATION_SESSIONS_QUERY_KEY }),
                queryClient.invalidateQueries({ queryKey: CONVERSATION_SUMMARY_QUERY_KEY }),
                queryClient.invalidateQueries({ queryKey: DANS_AGENT_SESSIONS_KEY }),
                queryClient.invalidateQueries({ queryKey: DANS_AGENT_SESSION_SUMMARY_KEY }),
            ]);
            void loadTextResult(run, textSessionId, queryClient).then(
                (output) => {
                    setTextOutput(output || "运行已完成，但未返回可展示的文本内容。");
                },
                (error) => {
                    setTextOutput(undefined);
                    void prompt.warning(consoleErrorMessage(error, "文本已生成，但读取会话内容失败。"));
                },
            );
            return;
        }
        if (runStatus === "failed") {
            terminalRunRef.current = `${run.id}:${runStatus}`;
            void prompt.error(run.errorMessage?.trim() || "文本生成失败，请稍后重试。");
            return;
        }
        if (runStatus === "cancelled") {
            terminalRunRef.current = `${run.id}:${runStatus}`;
            void prompt.warning(run.errorMessage?.trim() || "文本生成已取消。");
        }
    }, [prompt, queryClient, run, runStatus, textSessionId]);

    const changeModel = (value: unknown) => {
        const modelId = typeof value === "string" ? value : "";
        const model = tool.models.find((item) => item.id === modelId);

        setSelectedModelId(modelId);
        if (!model) {
            return;
        }
        if (tool.mediaType === "text") {
            return;
        }

        const nextValues = initialToolValues(tool, model);

        form.setFieldsValue({
            duration: nextValues.duration,
            modelId,
            quantity: nextValues.quantity,
            ratio: nextValues.ratio,
            resolution: nextValues.resolution,
            speed: nextValues.speed,
            voiceId: undefined,
            volume: nextValues.volume,
        });
    };

    const retryVoices = () => {
        void Promise.all([publicVoicesQuery.refetch(), mineVoicesQuery.refetch()]);
    };

    const selectEditFile = (files: File[]) => {
        const file = files[0];

        if (!file) {
            setEditFile(undefined);
            return;
        }
        if (!file.type.startsWith("image/")) {
            setEditFile(undefined);
            void prompt.warning("仅支持上传图片文件。");
            return;
        }

        setEditFile(file);
        setSubmitError(undefined);
    };

    const submit = async (values: ToolFormValues) => {
        const promptText = values.prompt?.trim();
        const model = tool.models.find((item) => item.id === values.modelId) ?? selectedModel;

        setSubmitError(undefined);
        if (!model) {
            rejectSubmit("当前工具没有可用模型，请刷新后重试。");
            return;
        }
        if (!promptText) {
            rejectSubmit(tool.key === "generate_tts" ? "请输入要朗读的文本。" : "请输入提示词。");
            return;
        }
        if (tool.key === "edit_image" && !editFile) {
            rejectSubmit("请先上传要编辑的图片。");
            return;
        }
        if (tool.key === "generate_tts") {
            if (!voiceDeclared) {
                rejectSubmit("当前语音模型未声明音色参数，无法提交合成。");
                return;
            }
            if (!compatibleVoices.some((voice) => voice.id === values.voiceId)) {
                rejectSubmit("请选择与当前模型兼容的可用音色。");
                return;
            }
        }

        let submission;

        try {
            submission = costSafeToolSettings({
                duration: values.duration,
                filesCount: editFile ? 1 : 0,
                model,
                quantity: values.quantity,
                ratio: values.ratio,
                resolution: values.resolution,
                speed: values.speed,
                temperature: values.temperature,
                tool,
                voiceId: values.voiceId,
                volume: values.volume,
            });
        } catch (error) {
            rejectSubmit(consoleErrorMessage(error, error instanceof Error ? error.message : undefined));
            return;
        }

        setSubmitting(true);
        setMediaTask(undefined);
        setTextRun(undefined);
        setTextOutput(undefined);
        terminalTaskRef.current = undefined;
        terminalRunRef.current = undefined;

        try {
            if (submission.kind === "text") {
                const session = await createConversationSession(
                    conversationTitleFromPrompt(promptText),
                    undefined,
                    submission.modelId,
                );
                const nextRun = await startConversationRun({
                    content: promptText,
                    maxOutputTokens: submission.maxOutputTokens,
                    modelId: submission.modelId,
                    sessionId: session.id,
                    temperature: submission.temperature,
                });

                setTextSessionId(session.id);
                setTextRun(nextRun);
                void queryClient.invalidateQueries({ queryKey: CONVERSATION_SESSIONS_QUERY_KEY });
                void queryClient.invalidateQueries({ queryKey: DANS_AGENT_SESSIONS_KEY });
                void prompt.info("文本生成任务已提交，正在跟踪运行进度。");
                return;
            }

            beginTaskSubmission();
            const nextTask = await startCreationGeneration({
                files: tool.key === "edit_image" && editFile ? [editFile] : [],
                mediaMode: submission.mediaMode,
                modelId: submission.modelId,
                operation: submission.operation,
                prompt: promptText,
                settings: submission.settings,
            });

            markTaskSubmitted(nextTask, queryClient);
            setMediaTask(nextTask);
            void prompt.info("生成任务已提交，正在跟踪任务进度。");
        } catch (error) {
            markTaskSubmissionFailed();
            const message = consoleErrorMessage(
                error,
                error instanceof Error ? error.message : "提交失败，请稍后重试。",
            );

            setSubmitError(message);
            void prompt.error(message);
        } finally {
            setSubmitting(false);
        }
    };

    const rejectSubmit = (message: string) => {
        setSubmitError(message);
        void prompt.warning(message);
    };

    const closeDrawer = () => {
        if (submitting) {
            return;
        }

        onClose();
    };

    return (
        <Drawer
            attach="body"
            closeBtn={!submitting}
            closeOnEscKeydown={!submitting}
            closeOnOverlayClick={!submitting}
            destroyOnClose
            footer={false}
            header={`${tool.label} · 参数配置`}
            onClose={submitting ? undefined : closeDrawer}
            size="min(720px, 100vw)"
            visible
        >
            <div className={styles.drawerBody}>
                <div className={styles.drawerToolHeader}>
                    <span aria-hidden className={styles.drawerToolIcon}>
                        <AiToolIcon size={22} toolKey={tool.key} />
                    </span>
                    <div className={styles.drawerToolText}>
                        <div className={styles.drawerToolTitleRow}>
                            <span className={styles.drawerToolTitle}>{tool.label}</span>
                            <Tag size="small" variant="outline">
                                {tool.key}
                            </Tag>
                            {tool.badge ? (
                                <Tag size="small" theme={tool.badge === "HOT" ? "danger" : "success"} variant="light">
                                    {tool.badge}
                                </Tag>
                            ) : null}
                        </div>
                        <span className={styles.drawerToolDescription}>{tool.description}</span>
                    </div>
                </div>

                <Form
                    className={styles.drawerForm}
                    disabled={busy}
                    form={form}
                    initialData={initialValues}
                    labelAlign="top"
                    layout="vertical"
                    onSubmit={({ validateResult }) => {
                        if (validateResult === true) {
                            void submit(form.getFieldsValue(true) as ToolFormValues);
                        }
                    }}
                    requiredMark
                >
                    <Form.FormItem
                        label="模型"
                        name="modelId"
                        rules={[{ message: "请选择可用模型。", required: true }]}
                    >
                        <Select
                            filterable
                            onChange={changeModel}
                            options={tool.models.map((model) => ({
                                label: model.label,
                                value: model.id,
                            }))}
                            placeholder="请选择模型"
                        />
                    </Form.FormItem>

                    {tool.mediaType === "text" ? (
                        <Form.FormItem help="温度越高，输出越发散；默认 0.7。" label="温度" name="temperature">
                            <Slider
                                inputNumberProps={{ max: 2, min: 0, step: 0.1, theme: "normal" }}
                                max={2}
                                min={0}
                                step={0.1}
                            />
                        </Form.FormItem>
                    ) : null}

                    {tool.mediaType === "video" ? (
                        <div className={styles.formGrid}>
                            {resolutionOptions.length > 0 ? (
                                <Form.FormItem
                                    help="默认不低于 720P，模型不支持时会落到最近的安全档。"
                                    label="分辨率"
                                    name="resolution"
                                >
                                    <Select
                                        options={resolutionOptions.map((option) => ({
                                            label: option,
                                            value: option,
                                        }))}
                                    />
                                </Form.FormItem>
                            ) : null}
                            <Form.FormItem
                                help={`默认 4 秒，可选 ${durationBounds.min}–${durationBounds.max} 秒。`}
                                label="时长"
                                name="duration"
                                rules={[{ message: "请填写有效时长。", required: true }]}
                            >
                                <InputNumber
                                    max={durationBounds.max}
                                    min={durationBounds.min}
                                    step={durationBounds.step}
                                    suffix="秒"
                                    theme="normal"
                                />
                            </Form.FormItem>
                        </div>
                    ) : null}

                    {tool.mediaType === "image" ? (
                        <div className={styles.formGrid}>
                            {ratioOptions.length > 0 ? (
                                <Form.FormItem label="比例" name="ratio">
                                    <Select
                                        options={ratioOptions.map((option) => ({
                                            label: option,
                                            value: option,
                                        }))}
                                    />
                                </Form.FormItem>
                            ) : null}
                            {resolutionOptions.length > 0 ? (
                                <Form.FormItem label="分辨率" name="resolution">
                                    <Select
                                        options={resolutionOptions.map((option) => ({
                                            label: option.replace("*", " × "),
                                            value: option,
                                        }))}
                                    />
                                </Form.FormItem>
                            ) : null}
                            {tool.key === "generate_image" && quantityLimit > 1 ? (
                                <Form.FormItem label="数量" name="quantity">
                                    <InputNumber max={quantityLimit} min={1} theme="normal" />
                                </Form.FormItem>
                            ) : null}
                        </div>
                    ) : null}

                    {tool.key === "generate_tts" ? (
                        <Form.FormItem
                            help="音色来自公开音色库和我的音色，只展示当前模型兼容的可用项。"
                            label="音色"
                            name="voiceId"
                            rules={[{ message: "请选择可用音色。", required: true }]}
                        >
                            {voiceLoading ? (
                                <div className={styles.voiceState}>
                                    <Loading loading size="small" />
                                    <span>正在读取可用音色</span>
                                </div>
                            ) : voiceError ? (
                                <Alert
                                    message={voiceError}
                                    operation={
                                        <Button onClick={retryVoices} size="small" variant="text">
                                            重试
                                        </Button>
                                    }
                                    theme="error"
                                />
                            ) : compatibleVoices.length === 0 ? (
                                <Alert message="当前模型暂无兼容音色，暂时无法提交合成。" theme="warning" />
                            ) : (
                                <Select
                                    filterable
                                    options={compatibleVoices.map((voice) => ({
                                        label: voiceLabel(voice),
                                        value: voice.id,
                                    }))}
                                    placeholder="请选择音色"
                                />
                            )}
                        </Form.FormItem>
                    ) : null}

                    {tool.key === "generate_tts" ? (
                        <div className={styles.formGrid}>
                            <Form.FormItem
                                help={speedDeclared ? "语速范围 0.5–2 倍。" : "当前模型未声明语速参数。"}
                                label="语速"
                                name="speed"
                            >
                                <Slider
                                    disabled={!speedDeclared}
                                    inputNumberProps={{ max: 2, min: 0.5, step: 0.1, theme: "normal" }}
                                    max={2}
                                    min={0.5}
                                    step={0.1}
                                />
                            </Form.FormItem>
                            {volumeDeclared ? (
                                <Form.FormItem help="音量范围 0–100。" label="音量" name="volume">
                                    <Slider
                                        inputNumberProps={{ max: 100, min: 0, step: 1, theme: "normal" }}
                                        max={100}
                                        min={0}
                                        step={1}
                                    />
                                </Form.FormItem>
                            ) : null}
                        </div>
                    ) : null}

                    {tool.key === "edit_image" ? (
                        <Form.FormItem label="待编辑图片" requiredMark>
                            <Upload
                                accept="image/*"
                                autoUpload={false}
                                disabled={busy}
                                fileListDisplay={() => null}
                                max={1}
                                onSelectChange={selectEditFile}
                                theme="custom"
                            >
                                <div className={styles.uploadBox}>
                                    <span className={styles.uploadIcon}>
                                        <UploadIcon size={20} />
                                    </span>
                                    <div className={styles.uploadText}>
                                        <span className={styles.uploadTitle}>
                                            {editFile ? "重新选择图片" : "点击上传图片"}
                                        </span>
                                        <span className={styles.uploadCopy}>图片会作为本次编辑的输入资产上传。</span>
                                    </div>
                                </div>
                            </Upload>
                            {editFile ? (
                                <div className={styles.uploadFile}>
                                    <span className={styles.uploadFileName} title={editFile.name}>
                                        {editFile.name}
                                    </span>
                                    <Button onClick={() => setEditFile(undefined)} size="small" variant="text">
                                        移除
                                    </Button>
                                </div>
                            ) : null}
                        </Form.FormItem>
                    ) : null}

                    <Form.FormItem
                        help={tool.key === "generate_tts" ? "文本会按所选音色和语速合成音频。" : undefined}
                        label={
                            tool.key === "generate_tts" ? "朗读文本" : tool.key === "edit_image" ? "编辑要求" : "提示词"
                        }
                        name="prompt"
                        rules={[{ message: "请输入内容。", required: true, whitespace: true }]}
                    >
                        <Textarea
                            autosize={{ maxRows: 8, minRows: 4 }}
                            placeholder={
                                tool.key === "generate_tts"
                                    ? "输入需要转换为语音的文本"
                                    : tool.key === "edit_image"
                                      ? "描述希望如何修改这张图片"
                                      : "描述希望生成的内容"
                            }
                        />
                    </Form.FormItem>

                    {submitError ? <Alert message={submitError} theme="error" /> : null}
                    {taskStatusQuery.error ? (
                        <Alert
                            message={`任务状态读取失败：${consoleErrorMessage(taskStatusQuery.error)}`}
                            operation={
                                <Button onClick={() => void taskStatusQuery.refetch()} size="small" variant="text">
                                    重试
                                </Button>
                            }
                            theme="error"
                        />
                    ) : null}
                    {runStatusQuery.error ? (
                        <Alert
                            message={`文本运行状态读取失败：${consoleErrorMessage(runStatusQuery.error)}`}
                            operation={
                                <Button onClick={() => void runStatusQuery.refetch()} size="small" variant="text">
                                    重试
                                </Button>
                            }
                            theme="error"
                        />
                    ) : null}

                    {taskId ? (
                        <div className={styles.progressPanel}>
                            <div className={styles.progressHeader}>
                                <span className={styles.progressTitle}>任务进度</span>
                                <Tag theme={generationTaskStatusTheme(taskStatus ?? "queued")} variant="light">
                                    {generationTaskStatusLabel(taskStatus ?? "queued")}
                                </Tag>
                            </div>
                            <Progress
                                percentage={progressValue(
                                    taskStatusQuery.isPending ? 10 : generationTaskProgress(taskStatus),
                                )}
                                status={progressStatus(taskStatus)}
                                theme="line"
                            />
                            <span className={styles.progressHint}>
                                进度来自后台任务状态，依次经过排队、生成、下载和归档。
                            </span>
                            {taskStatus === "succeeded" ? (
                                <div className={styles.resultPanel}>
                                    <Tag theme="success" variant="light">
                                        已完成
                                    </Tag>
                                    <span>
                                        {task?.resultAssetIds?.length
                                            ? `已归档 ${task.resultAssetIds.length} 个资产，可在个人资产中查看。`
                                            : "任务已完成，资产归档信息稍后同步。"}
                                    </span>
                                </div>
                            ) : null}
                        </div>
                    ) : null}

                    {runId ? (
                        <div className={styles.progressPanel}>
                            <div className={styles.progressHeader}>
                                <span className={styles.progressTitle}>文本生成进度</span>
                                <Tag theme={textStatusTheme(runStatus)} variant="light">
                                    {textStatusLabel(runStatus)}
                                </Tag>
                            </div>
                            <Progress
                                percentage={progressValue(runStatusQuery.isPending ? 10 : textProgress(runStatus))}
                                status={progressStatus(runStatus)}
                                theme="line"
                            />
                            <span className={styles.progressHint}>运行完成后会保存到新会话，并同步刷新会话列表。</span>
                            {textOutput ? (
                                <div className={styles.resultPanel}>
                                    <div className={styles.resultHeader}>生成结果</div>
                                    <pre className={styles.resultText}>{textOutput}</pre>
                                </div>
                            ) : null}
                        </div>
                    ) : null}

                    <div className={styles.drawerActions}>
                        <Button onClick={closeDrawer} disabled={submitting} variant="outline">
                            关闭
                        </Button>
                        <Button
                            disabled={busy || !selectedModel}
                            loading={submitting}
                            onClick={() => form.submit()}
                            theme="primary"
                            type="button"
                        >
                            {busy ? "生成中..." : "立即生成"}
                        </Button>
                    </div>
                </Form>
            </div>
        </Drawer>
    );
}

function initialToolValues(tool: AiToolDefinition, model: AiToolModel | undefined): ToolFormValues {
    const values: ToolFormValues = {
        modelId: model?.id,
        prompt: "",
    };

    if (tool.mediaType === "text") {
        return { ...values, temperature: TEXT_TEMPERATURE_DEFAULT };
    }

    const option = toolModelOption(tool, model);
    const settings = toolDefaultSettings(tool, model);
    const quantity = tool.key === "edit_image" ? 1 : normalizeComposerQuantity(option ?? undefined, "image", undefined);

    return {
        ...values,
        duration: settings?.duration,
        quantity,
        ratio: settings?.ratio,
        resolution: settings?.resolution,
        speed: TTS_SPEED_DEFAULT,
        volume: TTS_VOLUME_DEFAULT,
    };
}

async function loadTextResult(
    run: AgentRun,
    sessionId: string | undefined,
    queryClient: ReturnType<typeof useQueryClient>,
): Promise<string | undefined> {
    if (!sessionId) {
        throw new Error("文本运行缺少会话标识。");
    }

    const page = await listConversationMessages(sessionId, { limit: 50 });
    const messages = page.items ?? [];
    const target =
        messages.find((message) => message.id === run.outputMessageId) ??
        [...messages].reverse().find((message) => message.role === "assistant");

    await queryClient.invalidateQueries({ queryKey: conversationMessagesQueryKey(sessionId) });

    return target ? messageText(conversationMessageFromAgent(target)) : undefined;
}

function voiceLabel(voice: VoiceProfile): string {
    const name = voice.name?.trim() || voice.id;
    const suffix = voice.visibility === "PRIVATE" ? "（我的）" : "";

    return `${name}${suffix}`;
}

function voiceSupportsModel(voice: VoiceProfile, modelId: string | undefined): boolean {
    const providerModel = voice.providerModelId?.trim().toLowerCase();
    const target = modelId?.trim().toLowerCase();

    if (!providerModel || !target) {
        return true;
    }

    const modelName = providerModel.split("/").pop() || providerModel;

    return providerModel === target || modelName === target;
}

function isActiveTextRun(status: string | undefined): boolean {
    return TEXT_ACTIVE_STATUSES.has(status ?? "");
}

function isTerminalRunStatus(status: string | undefined): boolean {
    return status === "completed" || status === "failed" || status === "cancelled";
}

function isTerminalTaskStatus(status: string | undefined): boolean {
    return status === "succeeded" || status === "failed" || status === "cancelled";
}

function textStatusLabel(status: string | undefined): string {
    return status ? (TEXT_STATUS_LABELS[status] ?? status) : "排队中";
}

function textStatusTheme(status: string | undefined): "danger" | "default" | "success" | "warning" {
    if (status === "failed") {
        return "danger";
    }
    if (status === "cancelled") {
        return "warning";
    }
    if (status === "waiting_approval") {
        return "warning";
    }
    if (status === "completed") {
        return "success";
    }

    return "default";
}

function textProgress(status: string | undefined): number {
    if (status === "queued" || status === "pending") {
        return 10;
    }
    if (status === "running" || status === "streaming") {
        return 50;
    }
    if (status === "waiting_approval") {
        return 60;
    }
    if (isTerminalRunStatus(status)) {
        return 100;
    }

    return 0;
}

function progressValue(value: number): number {
    return Math.max(0, Math.min(100, value));
}

function progressStatus(status: string | undefined): "active" | "error" | "success" | "warning" | undefined {
    if (status === "failed") {
        return "error";
    }
    if (status === "cancelled") {
        return "warning";
    }
    if (status === "succeeded" || status === "completed") {
        return "success";
    }
    if (status) {
        return "active";
    }

    return undefined;
}
