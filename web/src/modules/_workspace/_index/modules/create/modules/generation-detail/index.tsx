"use client";

import { useState } from "react";
import type { CSSProperties, ReactNode } from "react";

import Image from "next/image";
import Link from "next/link";
import { useRouter } from "next/navigation";

import type { AiCreationCatalog, AiCreationModel, ArchivedResult } from "@pudans-dev/api-client";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { AiImageIcon, ChevronLeftIcon, CloseCircleIcon, DownloadIcon, ShareIcon, SoundIcon } from "tdesign-icons-react";
import { Loading } from "tdesign-react";

import { confirmGlobalDialog } from "@/components/ui";
import { localShareWarning, shareLink, shareSuccessMessage } from "@/composables/share";
import { useCopyToClipboard } from "@/hooks/ui/use-copy-to-clipboard";
import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { DescriptionGrid } from "@/modules/_workspace/_console/components/description-grid";
import { consoleErrorMessage } from "@/modules/_workspace/_console/composables/_errors";
import { formatDateTime } from "@/modules/_workspace/_console/composables/_format";
import { useConsoleSession } from "@/modules/_workspace/_console/composables/_session";
import {
    generationTaskCancelNotice,
    generationTaskStatusLabel,
    isActiveGenerationTaskStatus,
    isGenerationTaskCancellable,
} from "@/modules/_workspace/_console/modules/dans/creation-tasks/composables/_task-status";
import { UserAvatar } from "@/modules/_workspace/_console/modules/identity/users/components/user-avatar";
import {
    type ComposerBackground,
    getComposerBackgroundLabel,
} from "@/modules/_workspace/_index/components/floating-chat-composer/composer-types";
import { useWorkspaceAssetUrl } from "@/modules/_workspace/_index/modules/assets/composables/_asset-url";
import { INDEX_PAGE_KEYS, indexGenerationHref, indexPageHref } from "@/routes/(_workspace)/(_index)/paths";
import { setRemixPreset } from "@/stores/_workspace/remix-preset-store";

import {
    CREATION_CATALOG_QUERY_KEY,
    CREATION_GENERATION_RESULT_QUERY_ROOT,
    CREATION_GENERATION_STATUS_QUERY_ROOT,
    cancelGenerationTask,
    getCreationCatalog,
    getGenerationTaskResult,
    getGenerationTaskStatus,
    invalidateGenerationTaskQueries,
    resolveGenerationAspectRatio,
} from "../../composables/_generation";
import styles from "../work-detail/styles/work-detail-view.module.css";

const DETAIL_IMAGE_SIZES = "(max-width: 767px) 100vw, 70vw";
const OPERATION_LABELS: Record<string, string> = {
    continue: "视频续写",
    depth_map: "深度图",
    edit: "视频编辑",
    frame: "首尾帧",
    lip_sync: "口型同步",
    motion: "动作迁移",
    reference: "参考生成",
    sound_effect: "音效生成",
    text: "文生内容",
    upscale: "画质增强",
    watermark: "移除水印",
};
const PARAMETER_LABELS: Record<string, string> = {
    audio: "生成音频",
    audioSpeed: "语速",
    audioVolume: "音量",
    background: "背景",
    duration: "时长",
    multiCamera: "多机位",
    previewMode: "预览模式",
    quantity: "生成数量",
    ratio: "画面比例",
    resolution: "分辨率",
    seed: "随机种子",
    stagger: "交错生成",
};
const PARAMETER_ORDER = [
    "duration",
    "ratio",
    "resolution",
    "quantity",
    "background",
    "seed",
    "audio",
    "audioSpeed",
    "audioVolume",
    "multiCamera",
    "stagger",
    "previewMode",
];
const BOOLEAN_PARAMETERS = new Set(["audio", "multiCamera", "previewMode", "stagger"]);
const BACKGROUND_VALUES = new Set<ComposerBackground>(["auto", "opaque", "transparent"]);

type GenerationDetailViewProps = {
    name: string;
};

type GenerationResultFile = ArchivedResult & { fileId: string };

// 详情以任务名重新拉取状态与结果，分享链接仅本人登录后可访问。
export function GenerationDetailView({ name }: GenerationDetailViewProps) {
    const router = useRouter();
    const prompt = useMessagePrompt();
    const { copy } = useCopyToClipboard();
    const queryClient = useQueryClient();
    const statusQuery = useQuery({
        queryFn: () => getGenerationTaskStatus(name),
        queryKey: [...CREATION_GENERATION_STATUS_QUERY_ROOT, name],
    });
    const task = statusQuery.data?.task;
    const resultEnabled = task?.status === "succeeded";
    const resultQuery = useQuery({
        enabled: resultEnabled,
        queryFn: () => getGenerationTaskResult(name),
        queryKey: [...CREATION_GENERATION_RESULT_QUERY_ROOT, name],
    });
    const catalogQuery = useQuery({
        queryFn: getCreationCatalog,
        queryKey: CREATION_CATALOG_QUERY_KEY,
    });
    const sessionQuery = useConsoleSession();
    const settings = statusQuery.data?.settings;
    const resultFiles = (resultQuery.data?.storageFiles ?? []).filter((file): file is GenerationResultFile =>
        Boolean(file.fileId),
    );
    const [activeFileId, setActiveFileId] = useState<string>();
    const activeFile = resultFiles.find((file) => file.fileId === activeFileId) ?? resultFiles[0];
    const activeUrlQuery = useWorkspaceAssetUrl(activeFile?.fileId);
    const activeDownloadUrl = activeUrlQuery.data;
    const error = statusQuery.error ?? (resultEnabled ? resultQuery.error : undefined);
    const loading = statusQuery.isPending || (resultEnabled && resultQuery.isPending);
    const [mediaDimensions, setMediaDimensions] = useState<{
        fileId: string;
        height: number;
        taskId: string;
        width: number;
    }>();

    const copyText = async (value: string, successMessage: string) => {
        if (await copy(value)) {
            prompt.success(successMessage);
            return;
        }
        prompt.error("复制失败，请手动选择内容后复制。");
    };
    const shareDetail = async () => {
        const { outcome, url } = await shareLink({ copy, path: indexGenerationHref(name), title: "生成详情" });

        if (outcome === "local-only") {
            prompt.warning(localShareWarning(url));
            return;
        }
        if (outcome === "failed") {
            prompt.error("复制分享链接失败，请手动复制浏览器地址。");
            return;
        }
        if (outcome === "cancelled") {
            return;
        }

        prompt.success(shareSuccessMessage(outcome, "restricted"));
    };
    const cancelMutation = useMutation({
        mutationFn: cancelGenerationTask,
        onError: (error) => {
            prompt.error(consoleErrorMessage(error, "取消生成失败，请稍后重试。"));
            invalidateGenerationTaskQueries(queryClient);
        },
        onSuccess: (task) => {
            const notice = generationTaskCancelNotice(task);

            if (notice.tone === "warning") {
                prompt.warning(notice.message);
            } else {
                prompt.success(notice.message);
            }
            invalidateGenerationTaskQueries(queryClient);
        },
    });
    const cancellable = isGenerationTaskCancellable(task?.status);
    const canceling = cancelMutation.isPending;
    const requestCancel = () => {
        if (!cancellable || canceling) {
            return;
        }

        confirmGlobalDialog({
            title: "取消生成",
            content: "将停止接收本次生成结果；如果供应商已经生成完成，可能仍需等待供应商侧结束。",
            confirmText: "取消生成",
            onConfirm: () => cancelMutation.mutate(name),
        });
    };

    if (loading) {
        return (
            <section aria-labelledby="generation-detail-title" className={styles.page}>
                <h1 className="sr-only" id="generation-detail-title">
                    生成详情
                </h1>
                <div className={styles.scroller}>
                    <div className={styles.detailState}>
                        <Loading loading />
                    </div>
                </div>
            </section>
        );
    }
    if (error || !task) {
        return (
            <section aria-labelledby="generation-detail-title" className={styles.page}>
                <h1 className="sr-only" id="generation-detail-title">
                    生成详情
                </h1>
                <div className={styles.scroller}>
                    <div className={styles.topBar}>
                        <BackLink />
                    </div>
                    <div className={styles.detailState}>
                        <span>{error ? consoleErrorMessage(error) : "生成任务不可用。"}</span>
                    </div>
                </div>
            </section>
        );
    }

    const image = activeFile ? isImageResult(activeFile.contentType, activeFile.mediaType) : false;
    const video = activeFile ? isVideoResult(activeFile.contentType, activeFile.mediaType) : false;
    const audio = activeFile ? isAudioResult(activeFile.contentType, activeFile.mediaType) : false;
    const fileName = activeFile?.originalName ?? activeFile?.fileId ?? "生成结果";
    const model = findCreationModel(catalogQuery.data, task.modelId);
    const modelName = model?.label?.trim() || model?.logicalName?.trim() || task.modelName?.trim() || "未知模型";
    const modelKey =
        model?.logicalName?.trim() && model.logicalName.trim() !== modelName ? model.logicalName.trim() : undefined;
    const creatorName = sessionQuery.data?.username || sessionQuery.data?.displayName || "当前用户";
    const creatorMeta = [
        sessionQuery.data?.username ? `@${sessionQuery.data.username}` : null,
        formatDateTime(task.finishedAt ?? task.createdAt),
    ]
        .filter(Boolean)
        .join(" · ");
    const parameterItems = generationParameterItems(settings, task.mediaType, task.operation);
    const measuredDimensions =
        activeFile?.fileId && mediaDimensions?.taskId === name && mediaDimensions.fileId === activeFile.fileId
            ? mediaDimensions
            : undefined;
    const configuredRatio = resolveGenerationAspectRatio(settings, task.mediaType);
    const mediaRatio = measuredDimensions
        ? measuredDimensions.width / measuredDimensions.height
        : configuredRatio.width / configuredRatio.height;
    const mediaFrameStyle = { "--generation-media-ratio": mediaRatio } as CSSProperties;
    const remixableMode = task.mediaType === "image" || task.mediaType === "video" ? task.mediaType : null;
    const remixablePrompt = task.prompt?.trim();
    const remixBackground = taskSettingText(settings, "background");
    const remixDuration = taskSettingNumber(settings, "duration");
    const remixRatio = taskSettingText(settings, "ratio");
    const remixResolution = taskSettingText(settings, "resolution");
    const remixAudioEnabled = taskSettingBoolean(settings, "audio");
    const handleRemix = () => {
        if (!remixableMode || !remixablePrompt) {
            return;
        }

        setRemixPreset({
            audioEnabled: remixAudioEnabled,
            fallbackNotice: "原模型不可用，已改用当前默认模型。",
            key: crypto.randomUUID(),
            mediaMode: remixableMode,
            modelId: task.modelId,
            notice: "已载入同款参数，可直接生成。",
            prompt: remixablePrompt,
            settings: {
                ...(remixBackground ? { background: remixBackground } : {}),
                ...(remixableMode === "video" && remixDuration ? { duration: remixDuration } : {}),
                ...(remixRatio ? { ratio: remixRatio } : {}),
                ...(remixResolution ? { resolution: remixResolution } : {}),
            },
            settingsPolicy: "safe-fallback",
        });
        router.push(indexPageHref(INDEX_PAGE_KEYS.create));
    };

    return (
        <section aria-labelledby="generation-detail-title" className={styles.page}>
            <h1 className="sr-only" id="generation-detail-title">
                生成详情
            </h1>
            <div className={styles.scroller}>
                <div className={`${styles.topBar} ${styles.generationTopBar}`}>
                    <BackLink />
                    <div className={`${styles.creatorRow} ${styles.generationCreatorRow}`}>
                        <UserAvatar name={creatorName} size={42} src={sessionQuery.data?.avatar} />
                        <span className={styles.creatorCopy}>
                            <span className={styles.creatorName}>{creatorName}</span>
                            <span className={styles.creatorMeta}>{creatorMeta}</span>
                        </span>
                        <span className={styles.aiBadge}>
                            <AiImageIcon size={14} />
                            AI 生成
                        </span>
                    </div>
                </div>

                <div className={styles.generationLayout}>
                    <div aria-label="生成操作" className={styles.generationActionRail} role="group">
                        {activeFile ? (
                            <>
                                {activeDownloadUrl ? (
                                    <a
                                        aria-label="下载"
                                        className={`${styles.reactionButton} ${styles.reactionLink}`}
                                        download={fileName}
                                        href={activeDownloadUrl}
                                        title="下载"
                                    >
                                        <DownloadIcon size={17} />
                                    </a>
                                ) : (
                                    <button
                                        aria-label="下载"
                                        className={`${styles.reactionButton} ${styles.reactionLink}`}
                                        disabled
                                        title="结果地址加载中"
                                        type="button"
                                    >
                                        <DownloadIcon size={17} />
                                    </button>
                                )}
                                <button
                                    aria-label="复制本页链接"
                                    className={`${styles.reactionButton} ${styles.reactionLink}`}
                                    onClick={() => void shareDetail()}
                                    title="复制本页链接（仅本人或管理员可访问）"
                                    type="button"
                                >
                                    <ShareIcon size={17} />
                                </button>
                                {remixableMode ? (
                                    <button
                                        aria-label="做同款"
                                        className={`${styles.reactionButton} ${styles.reactionLink} ${styles.reactionPrimary}`}
                                        disabled={!remixablePrompt}
                                        onClick={handleRemix}
                                        title={remixablePrompt ? "做同款" : "该生成记录未提供提示词，无法做同款"}
                                        type="button"
                                    >
                                        <AiImageIcon size={17} />
                                    </button>
                                ) : null}
                            </>
                        ) : null}
                        {cancellable ? (
                            <button
                                aria-label="取消生成"
                                className={`${styles.reactionButton} ${styles.reactionLink} ${styles.reactionDanger}`}
                                disabled={canceling}
                                onClick={requestCancel}
                                title={canceling ? "正在提交取消请求" : "取消生成"}
                                type="button"
                            >
                                {canceling ? <Loading loading size="16px" /> : <CloseCircleIcon size={17} />}
                            </button>
                        ) : null}
                    </div>

                    <div
                        className={`${styles.primaryColumn} ${styles.generationPrimaryColumn}`}
                        style={mediaFrameStyle}
                    >
                        <div className={styles.generationMediaFrame}>
                            {activeFile ? (
                                <>
                                    {activeUrlQuery.isPending ? (
                                        <span className={styles.generationMediaState}>
                                            <Loading loading size="24px" />
                                            <span>正在获取结果地址</span>
                                        </span>
                                    ) : null}
                                    {activeUrlQuery.isError || (!activeDownloadUrl && !activeUrlQuery.isPending) ? (
                                        <span className={styles.generationMediaState}>
                                            {activeUrlQuery.isError
                                                ? consoleErrorMessage(activeUrlQuery.error)
                                                : "结果地址不可用。"}
                                        </span>
                                    ) : null}
                                    {activeDownloadUrl && image ? (
                                        <Image
                                            alt=""
                                            className={styles.generationMediaImage}
                                            fill
                                            onLoad={(event) => {
                                                const { naturalHeight, naturalWidth } = event.currentTarget;

                                                if (naturalWidth > 0 && naturalHeight > 0) {
                                                    setMediaDimensions({
                                                        fileId: activeFile.fileId,
                                                        height: naturalHeight,
                                                        taskId: name,
                                                        width: naturalWidth,
                                                    });
                                                }
                                            }}
                                            sizes={DETAIL_IMAGE_SIZES}
                                            src={activeDownloadUrl}
                                            unoptimized
                                        />
                                    ) : null}
                                    {activeDownloadUrl && video ? (
                                        <video
                                            className={styles.generationMediaVideo}
                                            controls
                                            onLoadedMetadata={(event) => {
                                                const { videoHeight, videoWidth } = event.currentTarget;

                                                if (videoWidth > 0 && videoHeight > 0) {
                                                    setMediaDimensions({
                                                        fileId: activeFile.fileId,
                                                        height: videoHeight,
                                                        taskId: name,
                                                        width: videoWidth,
                                                    });
                                                }
                                            }}
                                            playsInline
                                            preload="metadata"
                                            src={activeDownloadUrl}
                                        />
                                    ) : null}
                                    {activeDownloadUrl && audio ? (
                                        <div className={styles.generationAudioStage}>
                                            <span aria-hidden className={styles.generationAudioIcon}>
                                                <SoundIcon size={34} />
                                            </span>
                                            <strong className={styles.generationAudioTitle}>{fileName}</strong>
                                            <audio
                                                aria-label={`${fileName} 音频播放器`}
                                                className={styles.generationAudioPlayer}
                                                controls
                                                preload="metadata"
                                                src={activeDownloadUrl}
                                            />
                                        </div>
                                    ) : null}
                                    {activeDownloadUrl && !image && !video && !audio ? (
                                        <span className={styles.generationMediaState}>该文件暂不支持在线预览。</span>
                                    ) : null}
                                </>
                            ) : (
                                <span className={styles.generationMediaState}>
                                    {isActiveGenerationTaskStatus(task.status) ? <Loading loading size="24px" /> : null}
                                    <span>
                                        {task.status === "succeeded"
                                            ? "生成结果尚未归档。"
                                            : generationTaskStatusLabel(task.status)}
                                    </span>
                                </span>
                            )}
                        </div>
                        {activeFile && resultFiles.length > 1 ? (
                            <div className={styles.generationResultStrip}>
                                <span className={styles.generationResultCount}>共 {resultFiles.length} 个结果</span>
                                <div aria-label="生成结果列表" className={styles.generationResultThumbs} role="group">
                                    {resultFiles.map((file, index) => (
                                        <button
                                            aria-label={file.originalName ?? `结果 ${index + 1}`}
                                            aria-pressed={file.fileId === activeFile.fileId}
                                            className={styles.generationResultThumb}
                                            data-active={file.fileId === activeFile.fileId}
                                            key={file.fileId}
                                            onClick={() => setActiveFileId(file.fileId)}
                                            type="button"
                                        >
                                            <GenerationResultThumbnail file={file} />
                                            <span className={styles.generationResultThumbIndex}>{index + 1}</span>
                                        </button>
                                    ))}
                                </div>
                            </div>
                        ) : null}
                    </div>

                    <aside aria-label="生成信息" className={`${styles.infoColumn} ${styles.generationInfoColumn}`}>
                        <section aria-label="使用模型" className={styles.modelCard}>
                            <span className={styles.modelCardIcon}>
                                <AiImageIcon size={18} />
                            </span>
                            <span className={styles.modelCardCopy}>
                                <span className={styles.modelCardCaption}>使用模型</span>
                                <strong className={styles.modelCardName}>{modelName}</strong>
                                {modelKey ? <span className={styles.modelCardKey}>{modelKey}</span> : null}
                            </span>
                        </section>

                        <section className={styles.promptCard}>
                            <div className={styles.promptHeader}>
                                <strong>提示词</strong>
                                <button
                                    className={`${styles.copyButton} ${styles.copyButtonInteractive}`}
                                    onClick={() => void copyText(task.prompt ?? "", "提示词已复制")}
                                    type="button"
                                >
                                    复制
                                </button>
                            </div>
                            <p className={styles.promptText}>{task.prompt || "未填写提示词"}</p>
                        </section>

                        <section className={styles.parameterCard}>
                            <div className={styles.promptHeader}>
                                <strong>生成参数</strong>
                            </div>
                            <DescriptionGrid className={styles.parameterGrid} columns={2} items={parameterItems} />
                        </section>
                    </aside>
                </div>
            </div>
        </section>
    );
}

function findCreationModel(catalog: AiCreationCatalog | undefined, modelId?: string): AiCreationModel | undefined {
    if (!catalog || !modelId) {
        return undefined;
    }

    for (const mediaMode of catalog.mediaModes ?? []) {
        const model = mediaMode.models?.find((item) => item.id === modelId);

        if (model) {
            return model;
        }
    }

    return undefined;
}

function GenerationResultThumbnail({ file }: { file: GenerationResultFile }) {
    const urlQuery = useWorkspaceAssetUrl(file.fileId);
    const url = urlQuery.data;
    const audio = isAudioResult(file.contentType, file.mediaType);

    if (!url) {
        return (
            <span className={styles.generationResultThumbState}>
                {audio ? <SoundIcon size={20} /> : <AiImageIcon size={20} />}
            </span>
        );
    }
    if (isImageResult(file.contentType, file.mediaType)) {
        return <Image alt="" className={styles.generationResultThumbMedia} fill sizes="96px" src={url} unoptimized />;
    }
    if (isVideoResult(file.contentType, file.mediaType)) {
        return (
            <video
                aria-hidden
                className={styles.generationResultThumbMedia}
                muted
                playsInline
                preload="metadata"
                src={url}
            />
        );
    }

    return (
        <span className={styles.generationResultThumbState}>
            {audio ? <SoundIcon size={20} /> : <AiImageIcon size={20} />}
        </span>
    );
}

// 任务设置来自接口自由结构，只提取可交给创作框的原始值。
function taskSettingText(settings: Record<string, object> | undefined, key: string): string | undefined {
    const value: unknown = settings?.[key];

    return typeof value === "string" && value.trim() ? value.trim() : undefined;
}

function taskSettingNumber(settings: Record<string, object> | undefined, key: string): number | undefined {
    const value: unknown = settings?.[key];

    return typeof value === "number" && Number.isFinite(value) && value > 0 ? value : undefined;
}

function taskSettingBoolean(settings: Record<string, object> | undefined, key: string): boolean | undefined {
    const value: unknown = settings?.[key];

    return typeof value === "boolean" ? value : undefined;
}

function generationParameterItems(
    settings: Record<string, object> | undefined,
    mediaType: string | undefined,
    operation: string | undefined,
): Array<{ label: string; value: ReactNode }> {
    const entries: Record<string, unknown> = settings ?? {};
    const orderedKeys = PARAMETER_ORDER.filter((key) => key in entries);
    const extraKeys = Object.keys(entries).filter((key) => !PARAMETER_ORDER.includes(key));

    return [
        {
            label: "生成方式",
            value: operationLabel(operation, mediaType),
        },
        { label: "输出类型", value: mediaTypeLabel(mediaType) },
        ...orderedKeys.map((key) => ({
            label: PARAMETER_LABELS[key] ?? key,
            value: formatParameterValue(key, entries[key], mediaType),
        })),
        ...extraKeys.map((key) => ({
            label: PARAMETER_LABELS[key] ?? key,
            value: formatParameterValue(key, entries[key], mediaType),
        })),
    ];
}

function operationLabel(operation: string | undefined, mediaType: string | undefined): string {
    if (operation === "text") {
        return mediaType === "video" ? "文生视频" : "文生图";
    }

    const label = OPERATION_LABELS[operation ?? ""];

    if (label) {
        return label;
    }
    if (mediaType === "video") {
        return "视频生成";
    }
    if (mediaType === "audio") {
        return "音频生成";
    }

    return "图片生成";
}

function mediaTypeLabel(mediaType: string | undefined): string {
    if (mediaType === "video") {
        return "视频";
    }
    if (mediaType === "audio") {
        return "音频";
    }

    return "图片";
}

function formatParameterValue(key: string, value: unknown, mediaType: string | undefined): ReactNode {
    if (key === "background" && typeof value === "string" && BACKGROUND_VALUES.has(value as ComposerBackground)) {
        return getComposerBackgroundLabel(value as ComposerBackground);
    }
    if (key === "duration" && typeof value === "number") {
        return `${value} 秒`;
    }
    if (key === "quantity" && typeof value === "number") {
        return `${value} ${mediaType === "video" ? "段" : "张"}`;
    }
    if (key === "seed") {
        return Number(value) > 0 ? String(value) : "随机";
    }
    if (key === "audioSpeed" && typeof value === "number") {
        return `${value}×`;
    }
    if (key === "audioVolume" && typeof value === "number") {
        return `${value}%`;
    }
    if (BOOLEAN_PARAMETERS.has(key)) {
        return value === true ? "开启" : "关闭";
    }
    if (typeof value === "object") {
        return JSON.stringify(value) ?? String(value);
    }

    return String(value);
}

function BackLink() {
    const router = useRouter();

    return (
        <Link
            aria-label="返回上一页"
            className={styles.backButton}
            href={indexPageHref(INDEX_PAGE_KEYS.create)}
            onClick={(event) => {
                if (window.history.length > 1) {
                    event.preventDefault();
                    router.back();
                }
            }}
            title="返回上一页"
        >
            <ChevronLeftIcon size={22} />
        </Link>
    );
}

function isImageResult(contentType: string | undefined, mediaType: string | undefined): boolean {
    return contentType?.startsWith("image/") === true || mediaType === "image";
}

function isVideoResult(contentType: string | undefined, mediaType: string | undefined): boolean {
    return contentType?.startsWith("video/") === true || mediaType === "video";
}

function isAudioResult(contentType: string | undefined, mediaType: string | undefined): boolean {
    return contentType?.startsWith("audio/") === true || mediaType === "audio";
}
