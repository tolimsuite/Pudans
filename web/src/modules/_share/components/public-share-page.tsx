"use client";

import Image from "next/image";

import { useQuery } from "@tanstack/react-query";
import { isAxiosError } from "axios";
import { Button, Loading, Tag } from "tdesign-react";

import { formatDateTime } from "@/modules/_workspace/_console/composables/_format";
import { type PublicShare, getPublicShare } from "@/modules/_workspace/_index/composables/_share";

import styles from "../styles/public-share.module.css";

const PARAMETER_LABELS: Record<string, string> = {
    background: "背景",
    duration: "时长",
    durationMs: "时长",
    quantity: "数量",
    ratio: "画面比例",
    resolution: "分辨率",
    size: "尺寸",
};

type PublicSharePageProps = {
    token: string;
};

export function PublicSharePage({ token }: PublicSharePageProps) {
    const query = useQuery({
        queryFn: () => getPublicShare(token),
        queryKey: ["public-share", token],
        retry: false,
    });
    const status = publicShareErrorStatus(query.error);
    const expired = status === 410;
    const unavailable = status === 404 || status === 410;

    return (
        <main className={styles.page}>
            <header className={styles.header}>
                <span className={styles.brand}>Pudans</span>
                <span className={styles.kicker}>私域分享</span>
            </header>

            {query.isPending ? (
                <section className={styles.stateCard} role="status">
                    <Loading loading size="24px" />
                    <span>正在加载分享内容</span>
                </section>
            ) : query.isError ? (
                <section className={styles.stateCard} role="alert">
                    <strong>{expired ? "链接已过期" : "链接不可用"}</strong>
                    <span>
                        {expired
                            ? "链接已过期，请联系分享者重新分享。"
                            : unavailable
                              ? "分享链接无效或已被撤销。"
                              : "分享内容加载失败，请稍后重试。"}
                    </span>
                    {unavailable ? null : (
                        <Button onClick={() => void query.refetch()} theme="primary" variant="outline">
                            重试
                        </Button>
                    )}
                </section>
            ) : (
                <PublicShareContent share={query.data} />
            )}
        </main>
    );
}

function PublicShareContent({ share }: { share: PublicShare }) {
    if (share.resourceType === "agent-session") {
        return <AgentSessionShareContent share={share} />;
    }

    const parameters = publicParameters(share.parameters);

    return (
        <div className={styles.layout}>
            <section aria-label="分享媒体" className={styles.mediaColumn}>
                <PublicMedia share={share} />
            </section>

            <aside aria-label="分享信息" className={styles.infoColumn}>
                <div className={styles.badgeRow}>
                    <Tag size="small" theme="primary" variant="light">
                        {mediaKindLabel(share.kind)}
                    </Tag>
                    <span className={styles.readOnly}>只读分享</span>
                </div>
                <h1 className={styles.title}>{share.title}</h1>
                {share.authorName?.trim() ? <p className={styles.author}>由 {share.authorName.trim()} 分享</p> : null}
                {share.prompt?.trim() ? (
                    <section className={styles.section}>
                        <h2 className={styles.sectionTitle}>提示词 · PROMPT</h2>
                        <p className={styles.prompt}>{share.prompt.trim()}</p>
                    </section>
                ) : null}
                {parameters.length > 0 ? (
                    <section className={styles.section}>
                        <h2 className={styles.sectionTitle}>生成参数</h2>
                        <dl className={styles.parameters}>
                            {parameters.map((parameter) => (
                                <div className={styles.parameter} key={parameter.key}>
                                    <dt>{parameter.label}</dt>
                                    <dd>{parameter.value}</dd>
                                </div>
                            ))}
                        </dl>
                    </section>
                ) : null}
                {share.modelName?.trim() ? (
                    <p className={styles.meta}>
                        <span>生成模型</span>
                        <strong>{share.modelName.trim()}</strong>
                    </p>
                ) : null}
                {share.createdAt ? (
                    <p className={styles.meta}>
                        <span>创建时间</span>
                        <strong>{formatDateTime(share.createdAt)}</strong>
                    </p>
                ) : null}
            </aside>
        </div>
    );
}

function AgentSessionShareContent({ share }: { share: PublicShare }) {
    const messages = share.messages ?? [];

    return (
        <div className={styles.layout}>
            <section aria-label="分享的会话内容" className={styles.transcriptColumn}>
                <div className={styles.badgeRow}>
                    <Tag size="small" theme="primary" variant="light">
                        会话
                    </Tag>
                    <span className={styles.readOnly}>只读分享</span>
                </div>
                <h1 className={styles.title}>{share.title}</h1>
                {share.authorName?.trim() ? <p className={styles.author}>由 {share.authorName.trim()} 分享</p> : null}
                {messages.length === 0 ? (
                    <p className={styles.transcriptEmpty}>分享的会话暂无可见消息。</p>
                ) : (
                    <div className={styles.transcriptList}>
                        {messages.map((message) => (
                            <article
                                className={`${styles.transcriptMessage} ${
                                    message.role === "user" ? styles.transcriptMessageUser : ""
                                }`}
                                key={message.id}
                            >
                                <div className={styles.transcriptMeta}>
                                    <strong>{message.role === "user" ? "用户" : "Pudans AI"}</strong>
                                    <span>{formatDateTime(message.createdAt)}</span>
                                </div>
                                <p className={styles.transcriptText}>{message.text}</p>
                            </article>
                        ))}
                    </div>
                )}
            </section>

            <aside aria-label="分享信息" className={styles.infoColumn}>
                <div className={styles.badgeRow}>
                    <Tag size="small" theme="primary" variant="light">
                        会话分享
                    </Tag>
                    <span className={styles.readOnly}>只读</span>
                </div>
                <h2 className={styles.sessionInfoTitle}>{share.title}</h2>
                {share.createdAt ? (
                    <p className={styles.meta}>
                        <span>创建时间</span>
                        <strong>{formatDateTime(share.createdAt)}</strong>
                    </p>
                ) : null}
                {share.expiresAt ? (
                    <p className={styles.meta}>
                        <span>链接有效期至</span>
                        <strong>{formatDateTime(share.expiresAt)}</strong>
                    </p>
                ) : null}
                <p className={styles.sessionNotice}>分享链接过期或撤销后将立即失效，页面不会保留旧内容。</p>
            </aside>
        </div>
    );
}

function PublicMedia({ share }: { share: PublicShare }) {
    const url = share.media?.url?.trim();
    const kind = share.kind?.toLowerCase();

    if (!url) {
        return <div className={styles.mediaFallback}>分享媒体暂不可用。</div>;
    }
    if (kind === "video") {
        return (
            <video
                aria-label={`${share.title} 视频`}
                className={styles.video}
                controls
                playsInline
                preload="metadata"
                src={url}
            />
        );
    }
    if (kind === "audio") {
        return (
            <div className={styles.audioStage}>
                <span className={styles.audioTitle}>{share.title}</span>
                <audio
                    aria-label={`${share.title} 音频`}
                    className={styles.audio}
                    controls
                    preload="metadata"
                    src={url}
                />
            </div>
        );
    }
    if (kind === "image") {
        return (
            <span className={styles.imageStage}>
                <Image
                    alt={share.title}
                    className={styles.image}
                    fill
                    sizes="(max-width: 1023px) 100vw, 70vw"
                    src={url}
                    unoptimized
                />
            </span>
        );
    }

    return <div className={styles.mediaFallback}>该文件暂不支持在线预览。</div>;
}

function publicParameters(value: Record<string, unknown> | null | undefined) {
    if (!value) {
        return [];
    }

    return Object.entries(value).flatMap(([key, raw]) => {
        const label = PARAMETER_LABELS[key];

        if (!label || raw === null || raw === undefined || raw === "") {
            return [];
        }
        const text = parameterValue(key, raw);

        return text ? [{ key, label, value: text }] : [];
    });
}

function parameterValue(key: string, value: unknown): string | undefined {
    if (typeof value === "number" && Number.isFinite(value)) {
        return key === "duration"
            ? `${value} 秒`
            : key === "durationMs"
              ? `${Math.round(value / 1000)} 秒`
              : String(value);
    }
    if (typeof value === "string" && value.trim()) {
        return value.trim();
    }
    if (typeof value === "boolean") {
        return value ? "是" : "否";
    }

    return undefined;
}

function mediaKindLabel(kind: string): string {
    return kind === "video" ? "视频" : kind === "audio" ? "音频" : kind === "image" ? "图片" : "文件";
}

function publicShareErrorStatus(error: unknown): number | undefined {
    return isAxiosError(error) ? error.response?.status : undefined;
}
