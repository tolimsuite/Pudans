"use client";

import { useState } from "react";

import Image from "next/image";
import { useRouter } from "next/navigation";

import { PlayCircleIcon, SoundIcon } from "tdesign-icons-react";
import { Button } from "tdesign-react";

import { GlobalDialog } from "@/components/ui";
import { formatDateTime } from "@/modules/_workspace/_console/composables/_format";
import { indexExploreWorkHref } from "@/routes/(_workspace)/(_index)/paths";

import {
    type ExploreItem,
    exploreItemCoverUrl,
    exploreItemTitle,
    exploreKindLabel,
    formatExploreMediaDuration,
} from "../composables/_explore";
import styles from "../styles/explore-view.module.css";
import { ExploreKindIcon } from "./explore-kind-icon";
import { ExploreWaveform } from "./explore-waveform";
import { type WorkActionContext, WorkDetailActionBar } from "./work-detail-action-bar";

const DETAIL_TITLE_ID = "explore-detail-title";

type ExploreDetailModalProps = {
    context: WorkActionContext;
    isAdmin?: boolean;
    isOwner?: boolean;
    item: ExploreItem;
    liked?: boolean;
    likeCount?: number;
    liking?: boolean;
    onClose: () => void;
    onDelete?: () => void;
    onLike?: () => void;
    onPublish?: () => void;
    onPublishTemplate?: () => void;
    onRemix: () => void;
    onRename?: () => void;
    onShare?: () => void;
    onTakedown?: () => void;
    onUnpublish?: () => void;
    published?: boolean;
    publishing?: boolean;
    unpublishing?: boolean;
    viewCount?: number;
};

export function ExploreDetailModal({
    context,
    isAdmin = false,
    isOwner = false,
    item,
    liked = false,
    likeCount,
    liking = false,
    onClose,
    onDelete,
    onLike,
    onPublish,
    onPublishTemplate,
    onRemix,
    onRename,
    onShare,
    onTakedown,
    onUnpublish,
    published = false,
    publishing = false,
    unpublishing = false,
    viewCount,
}: ExploreDetailModalProps) {
    const router = useRouter();
    const [audioPlaying, setAudioPlaying] = useState(false);

    const title = exploreItemTitle(item);
    const kindLabel = exploreKindLabel(item.kind);
    const coverUrl = exploreItemCoverUrl(item);
    const duration = formatExploreMediaDuration(item.durationMs);
    const authorName = item.authorName?.trim() || "创作者信息不可用";
    const detailHref = item.workId ? indexExploreWorkHref(item.workId) : null;
    const modelLabel = item.model?.trim() || item.modelId?.trim() || null;

    return (
        <GlobalDialog
            className={styles.modalDialog}
            footer={false}
            onClose={onClose}
            open
            style={{ maxHeight: "calc(100dvh - 32px)" }}
            title={false}
            width="min(1180px, calc(100vw - 32px))"
        >
            <div
                aria-labelledby={DETAIL_TITLE_ID}
                aria-modal="true"
                className={styles.modalPanel}
                data-kind={item.kind ?? "unknown"}
                role="dialog"
            >
                <div className={styles.modalStage}>
                    {item.kind === "video" ? (
                        <VideoStage item={item} title={title} />
                    ) : item.kind === "audio" ? (
                        <AudioStage
                            coverUrl={coverUrl}
                            onPlayingChange={setAudioPlaying}
                            playing={audioPlaying}
                            item={item}
                            title={title}
                        />
                    ) : (
                        <ImageStage coverUrl={coverUrl} item={item} title={title} />
                    )}
                </div>

                <aside aria-label="作品信息与参数" className={styles.modalInfo}>
                    <div className={styles.modalInfoScroll}>
                        <div className={styles.modalBadgeRow}>
                            <span className={styles.modalKind}>
                                <ExploreKindIcon kind={item.kind} size={14} />
                                {kindLabel}
                            </span>
                            {modelLabel ? <span className={styles.modalModel}>{modelLabel}</span> : null}
                        </div>

                        <h2 className={styles.modalTitle} id={DETAIL_TITLE_ID}>
                            {title}
                        </h2>

                        <div className={styles.modalAuthor}>
                            {item.authorAvatar ? (
                                <Image
                                    alt=""
                                    aria-hidden
                                    className={styles.modalAvatar}
                                    height={44}
                                    src={item.authorAvatar}
                                    unoptimized
                                    width={44}
                                />
                            ) : (
                                <span aria-hidden className={styles.modalAvatarFallback}>
                                    {authorName.slice(0, 1)}
                                </span>
                            )}
                            <span className={styles.modalAuthorCopy}>
                                <strong>{authorName}</strong>
                                <span>{item.authorHandle || "全站创作者"}</span>
                            </span>
                        </div>
                        {item.authorBio ? <p className={styles.modalAuthorBio}>{item.authorBio}</p> : null}

                        <section className={styles.modalSection}>
                            <span className={styles.modalSectionLabel}>提示词 · PROMPT</span>
                            <p className={styles.modalPrompt}>{item.prompt || "创作者未填写提示词。"}</p>
                        </section>

                        <dl className={styles.paramGrid}>
                            {modelLabel ? (
                                <div>
                                    <dt>生成模型</dt>
                                    <dd>{modelLabel}</dd>
                                </div>
                            ) : null}
                            <div>
                                <dt>画面比例</dt>
                                <dd>{item.aspectRatio || "—"}</dd>
                            </div>
                            <div>
                                <dt>分辨率</dt>
                                <dd>
                                    {item.resolution ||
                                        (item.width && item.height ? `${item.width} × ${item.height}` : "—")}
                                </dd>
                            </div>
                            {duration ? (
                                <div>
                                    <dt>时长</dt>
                                    <dd>{duration}</dd>
                                </div>
                            ) : null}
                            <div>
                                <dt>发布时间</dt>
                                <dd>{formatDateTime(item.createdAt)}</dd>
                            </div>
                        </dl>

                        {item.transcription ? (
                            <section className={styles.modalSection}>
                                <span className={styles.modalSectionLabel}>转写文案 · TRANSCRIPT</span>
                                <p className={styles.modalTranscript}>{item.transcription}</p>
                            </section>
                        ) : null}

                        {item.tags?.length ? (
                            <div aria-label="作品标签" className={styles.tagRow}>
                                {item.tags.map((tag) => (
                                    <span className={styles.tag} key={tag}>
                                        #{tag}
                                    </span>
                                ))}
                            </div>
                        ) : null}
                    </div>
                </aside>

                <div className={styles.modalFooter}>
                    <WorkDetailActionBar
                        context={context}
                        isAdmin={isAdmin}
                        isOwner={isOwner}
                        liked={liked}
                        likeCount={likeCount ?? item.likeCount ?? 0}
                        liking={liking}
                        onDelete={onDelete}
                        onLike={onLike}
                        onPublish={onPublish}
                        onPublishTemplate={onPublishTemplate}
                        onRemix={onRemix}
                        onRename={onRename}
                        onShare={onShare}
                        onTakedown={onTakedown}
                        onUnpublish={onUnpublish}
                        published={published}
                        publishing={publishing}
                        unpublishing={unpublishing}
                        viewCount={viewCount ?? item.viewCount ?? 0}
                    />
                    {detailHref ? (
                        <Button
                            className={styles.detailLink}
                            href={detailHref}
                            onClick={(event) => {
                                // 保留修饰键打开新标签页，普通点击走站内跳转
                                if (
                                    event.defaultPrevented ||
                                    event.metaKey ||
                                    event.ctrlKey ||
                                    event.shiftKey ||
                                    event.altKey
                                ) {
                                    return;
                                }
                                event.preventDefault();
                                router.push(detailHref);
                            }}
                            size="small"
                            tag="a"
                            variant="text"
                        >
                            打开完整详情
                        </Button>
                    ) : null}
                </div>
            </div>
        </GlobalDialog>
    );
}

function VideoStage({ item, title }: { item: ExploreItem; title: string }) {
    // 视频保留原生控制条，封面同时作为海报展示
    const coverUrl = exploreItemCoverUrl(item);
    const videoUrl = item.playbackUrl?.trim();

    return (
        <div className={styles.videoStage}>
            {videoUrl ? (
                <video
                    aria-label={`${title} 视频播放器`}
                    className={styles.videoElement}
                    controls
                    playsInline
                    poster={coverUrl}
                    preload="metadata"
                    src={videoUrl}
                />
            ) : coverUrl ? (
                <span className={styles.videoPosterFallback}>
                    <Image
                        alt={title}
                        className={styles.videoPosterImage}
                        fill
                        sizes="70vw"
                        src={coverUrl}
                        unoptimized
                    />
                    <span aria-hidden className={styles.playBadgeLarge}>
                        <PlayCircleIcon size={40} />
                    </span>
                </span>
            ) : null}
        </div>
    );
}

function ImageStage({ coverUrl, item, title }: { coverUrl: string | undefined; item: ExploreItem; title: string }) {
    // 图片详情用 contain 展示完整构图，避免裁掉作品边缘
    const imageUrl = item.playbackUrl?.trim() || coverUrl;

    if (!imageUrl) {
        return <StageFallback kind={item.kind} title={title} />;
    }

    return (
        <span className={styles.imageStage}>
            <Image
                alt={title}
                className={styles.imageStageMedia}
                fill
                loading="eager"
                sizes="(max-width: 1023px) 100vw, 70vw"
                src={imageUrl}
                unoptimized
            />
        </span>
    );
}

function AudioStage({
    coverUrl,
    item,
    onPlayingChange,
    playing,
    title,
}: {
    coverUrl: string | undefined;
    item: ExploreItem;
    onPlayingChange: (playing: boolean) => void;
    playing: boolean;
    title: string;
}) {
    // 音频用封面叠加波形，播放状态直接驱动波形动画
    const audioUrl = item.playbackUrl?.trim();

    return (
        <span className={styles.audioStage}>
            {coverUrl ? (
                <Image
                    alt=""
                    aria-hidden
                    className={styles.audioCover}
                    fill
                    loading="eager"
                    sizes="70vw"
                    src={coverUrl}
                    unoptimized
                />
            ) : null}
            <span aria-hidden className={styles.audioShade} />
            <span className={styles.audioContent}>
                <span aria-hidden className={styles.audioGlyph}>
                    <SoundIcon size={28} />
                </span>
                <strong className={styles.audioTitle}>{title}</strong>
                <ExploreWaveform active={playing} seed={item.waveformSeed} />
                {audioUrl ? (
                    <audio
                        aria-label={`${title} 音频播放器`}
                        className={styles.audioElement}
                        controls
                        onEnded={() => onPlayingChange(false)}
                        onPause={() => onPlayingChange(false)}
                        onPlay={() => onPlayingChange(true)}
                        preload="metadata"
                        src={audioUrl}
                    />
                ) : null}
            </span>
        </span>
    );
}

function StageFallback({ kind, title }: { kind?: string | null; title: string }) {
    // 缺少播放地址时仍保留舞台与作品标题
    return (
        <span className={styles.stageFallback}>
            <ExploreKindIcon kind={kind} size={40} />
            <strong>{title}</strong>
            <span>暂无可用预览</span>
        </span>
    );
}
