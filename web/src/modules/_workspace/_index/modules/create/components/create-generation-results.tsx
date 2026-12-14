"use client";

import { useMemo, useRef, useState } from "react";

import Image from "next/image";
import Link from "next/link";

import type { ArchivedResult, GenerationTaskSummary } from "@pudans-dev/api-client";
import { useQuery } from "@tanstack/react-query";
import { Button, Loading } from "tdesign-react";

import { consoleErrorMessage } from "@/modules/_workspace/_console/composables/_errors";
import { createStorageFileDownloadUrls } from "@/modules/_workspace/_console/composables/_storage";
import { indexGenerationHref } from "@/routes/(_workspace)/(_index)/paths";

import { CREATE_GENERATION_FILE_URLS_QUERY_KEY, CREATE_GENERATION_RESULTS_QUERY_KEY } from "../composables/_create";
import { getGenerationTaskResults } from "../composables/_generation";
import styles from "../styles/create-view.module.css";
import { ShareDialog } from "./share-dialog";

const DOWNLOAD_URL_STALE_TIME = 4 * 60 * 1000;
const PREVIEW_IMAGE_SIZES = "(max-width: 767px) 50vw, (max-width: 1279px) 33vw, 25vw";
const DEFAULT_MEDIA_ASPECT_RATIO = "3 / 4";

type StoredResult = ArchivedResult & { fileId: string };
type CompletedTask = GenerationTaskSummary & { id: string };

type CreateGenerationTilesProps = {
    tasks: GenerationTaskSummary[];
};

export function CreateGenerationTiles({ tasks }: CreateGenerationTilesProps) {
    const completedTasks = useMemo(() => tasks.filter(isCompletedTask), [tasks]);
    const taskIds = useMemo(
        () => [...new Set(completedTasks.flatMap((task) => (task.id ? [task.id] : [])))].slice(0, 50),
        [completedTasks],
    );
    const resultQuery = useQuery({
        enabled: taskIds.length > 0,
        queryFn: () => getGenerationTaskResults(taskIds),
        queryKey: [...CREATE_GENERATION_RESULTS_QUERY_KEY, taskIds.join(",")],
        staleTime: 30_000,
    });
    const resultsByTask = useMemo(
        () =>
            new Map(
                (resultQuery.data ?? []).flatMap((result) => (result.taskId ? [[result.taskId, result] as const] : [])),
            ),
        [resultQuery.data],
    );
    const fileIds = useMemo(
        () =>
            [
                ...new Set(
                    [...resultsByTask.values()].flatMap((result) =>
                        (result.storageFiles ?? []).flatMap((file) => (file.fileId ? [file.fileId] : [])),
                    ),
                ),
            ].slice(0, 100),
        [resultsByTask],
    );
    const urlsQuery = useQuery({
        enabled: fileIds.length > 0,
        queryFn: () => createStorageFileDownloadUrls(fileIds),
        queryKey: [...CREATE_GENERATION_FILE_URLS_QUERY_KEY, fileIds.join(",")],
        staleTime: DOWNLOAD_URL_STALE_TIME,
    });

    return (
        <>
            {completedTasks.map((task) => {
                if (resultQuery.isPending) {
                    return <GenerationTilePlaceholder key={task.id} />;
                }
                if (resultQuery.isError) {
                    return (
                        <GenerationTileState
                            key={task.id}
                            message={consoleErrorMessage(resultQuery.error)}
                            onRetry={() => void resultQuery.refetch()}
                        />
                    );
                }

                const result = resultsByTask.get(task.id);
                const files = (result?.storageFiles ?? []).flatMap((file) =>
                    file.fileId ? [file as StoredResult] : [],
                );

                if (!result || files.length === 0) {
                    return (
                        <GenerationTileState
                            key={task.id}
                            message="结果文件尚未归档。"
                            onRetry={() => void resultQuery.refetch()}
                        />
                    );
                }

                return files.map((file) => (
                    <GenerationMediaTile
                        file={file}
                        key={`${task.id}:${file.fileId}`}
                        onRetryUrl={() => void urlsQuery.refetch()}
                        taskId={task.id}
                        url={urlsQuery.data?.[file.fileId]?.url}
                        urlError={urlsQuery.isError}
                        urlPending={urlsQuery.isPending}
                    />
                ));
            })}
        </>
    );
}
function GenerationMediaTile({
    file,
    onRetryUrl,
    taskId,
    url,
    urlError,
    urlPending,
}: {
    file: StoredResult;
    onRetryUrl: () => void;
    taskId: string;
    url?: string;
    urlError: boolean;
    urlPending: boolean;
}) {
    const videoRef = useRef<HTMLVideoElement>(null);
    const [aspectRatio, setAspectRatio] = useState(DEFAULT_MEDIA_ASPECT_RATIO);
    const [failedAudioUrl, setFailedAudioUrl] = useState<string | null>(null);
    const [shareOpen, setShareOpen] = useState(false);

    if (urlPending) {
        return <GenerationTilePlaceholder />;
    }
    if (urlError || !url) {
        return <GenerationTileState message="结果地址读取失败。" onRetry={onRetryUrl} />;
    }

    const href = indexGenerationHref(taskId);
    const image = isImageResult(file);
    const video = isVideoResult(file);
    const audio = isAudioResult(file);
    const audioFailed = audio && failedAudioUrl === url;
    const applyNaturalSize = (width: number, height: number) => {
        if (width > 0 && height > 0) {
            setAspectRatio(`${width} / ${height}`);
        }
    };
    const startPreview = () => {
        const videoElement = videoRef.current;

        if (!videoElement) {
            return;
        }

        void videoElement.play().catch(() => undefined);
    };
    const stopPreview = () => {
        videoRef.current?.pause();
    };

    return (
        <>
            <div
                className={`${styles.feedTile} ${styles.generationTile}`}
                onBlurCapture={stopPreview}
                onFocusCapture={startPreview}
                onMouseEnter={startPreview}
                onMouseLeave={stopPreview}
                style={{ aspectRatio }}
            >
                {image ? (
                    <Image
                        alt=""
                        className={styles.generationTileMedia}
                        fill
                        onLoad={(event) =>
                            applyNaturalSize(event.currentTarget.naturalWidth, event.currentTarget.naturalHeight)
                        }
                        sizes={PREVIEW_IMAGE_SIZES}
                        src={url}
                        unoptimized
                    />
                ) : null}
                {video ? (
                    <video
                        aria-hidden
                        className={styles.generationTileMedia}
                        loop
                        muted
                        onLoadedMetadata={(event) =>
                            applyNaturalSize(event.currentTarget.videoWidth, event.currentTarget.videoHeight)
                        }
                        playsInline
                        preload="metadata"
                        ref={videoRef}
                        src={url}
                    />
                ) : null}
                {audio ? (
                    <>
                        <div className={`${styles.generationTileFallback} ${styles.generationTileAudio}`} />
                        {audioFailed ? (
                            <div
                                className={styles.generationTileState}
                                style={{ pointerEvents: "none", position: "relative", zIndex: 2 }}
                            >
                                <span>音频加载失败。</span>
                                <Button
                                    onClick={() => setFailedAudioUrl(null)}
                                    size="small"
                                    style={{ pointerEvents: "auto" }}
                                    variant="outline"
                                >
                                    重试
                                </Button>
                            </div>
                        ) : (
                            <div
                                className={styles.generationTileState}
                                style={{ pointerEvents: "none", position: "relative", zIndex: 2 }}
                            >
                                <audio
                                    aria-label={file.originalName ?? "音频生成结果"}
                                    controls
                                    onError={() => setFailedAudioUrl(url)}
                                    preload="metadata"
                                    src={url}
                                    style={{ pointerEvents: "auto", width: "100%" }}
                                />
                            </div>
                        )}
                    </>
                ) : null}
                {!image && !video && !audio ? <div aria-hidden className={styles.generationTileFallback} /> : null}
                <Link aria-label="打开生成详情" className={styles.templateCardLink} href={href} />
                <div
                    className={styles.generationTileHover}
                    style={{ flexWrap: "wrap", gap: 8, padding: "0 10px", zIndex: 2 }}
                >
                    <Link className={styles.generationTileAction} href={href}>
                        做同款
                    </Link>
                    <Button onClick={() => setShareOpen(true)} size="small" variant="outline">
                        分享
                    </Button>
                </div>
            </div>
            {shareOpen ? (
                <ShareDialog
                    onClose={() => setShareOpen(false)}
                    resourceId={taskId}
                    resourceType="generation"
                    title={file.originalName ?? "生成结果"}
                />
            ) : null}
        </>
    );
}

function GenerationTilePlaceholder() {
    return (
        <div className={`${styles.feedTile} ${styles.generationTile}`}>
            <div className={styles.generationTileState}>
                <Loading loading size="small" />
            </div>
        </div>
    );
}

function GenerationTileState({ message, onRetry }: { message: string; onRetry?: () => void }) {
    return (
        <div className={`${styles.feedTile} ${styles.generationTile}`}>
            <div className={styles.generationTileState}>
                <span>{message}</span>
                {onRetry ? (
                    <Button onClick={onRetry} size="small" variant="outline">
                        重试
                    </Button>
                ) : null}
            </div>
        </div>
    );
}

function isImageResult(file: StoredResult): boolean {
    return file.contentType?.startsWith("image/") === true || file.mediaType === "image";
}

function isVideoResult(file: StoredResult): boolean {
    return file.contentType?.startsWith("video/") === true || file.mediaType === "video";
}

function isAudioResult(file: StoredResult): boolean {
    return file.contentType?.startsWith("audio/") === true || file.mediaType === "audio";
}

function isCompletedTask(task: GenerationTaskSummary): task is CompletedTask {
    return task.status === "succeeded" && Boolean(task.id);
}
