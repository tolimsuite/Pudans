"use client";

import { useState } from "react";

import Image from "next/image";

import { useQuery } from "@tanstack/react-query";
import {
    CartIcon,
    CopyIcon,
    DeleteIcon,
    DownloadIcon,
    Edit1Icon,
    MapCollectionIcon,
    PaletteIcon,
    UserAvatarIcon,
    UsercaseIcon,
} from "tdesign-icons-react";
import { Button, Loading, Space, Tag } from "tdesign-react";

import { formatDateTime } from "@/modules/_workspace/_console/composables/_format";
import { conversationAssetQueryKey, getConversationAsset } from "@/modules/_workspace/_index/composables/_conversation";

import { useWorkspaceAssetUrl } from "../composables/_asset-url";
import {
    type WorkspaceSubject,
    assetMetadataText,
    subjectKindLabel,
    subjectStatusLabel,
    subjectVisibilityLabel,
} from "../composables/_library-data";
import styles from "../styles/assets-view.module.css";

type SubjectCardProps = {
    downloading?: boolean;
    onArchive: (subject: WorkspaceSubject) => void;
    onDownload: (subject: WorkspaceSubject) => void;
    onEdit: (subject: WorkspaceSubject) => void;
    onQuote: (subject: WorkspaceSubject) => void;
    subject: WorkspaceSubject;
};

export function SubjectCard({
    downloading = false,
    onArchive,
    onDownload,
    onEdit,
    onQuote,
    subject,
}: SubjectCardProps) {
    const avatarQuery = useQuery({
        enabled: Boolean(subject.avatarAssetId),
        queryFn: () => {
            if (!subject.avatarAssetId) {
                throw new Error("主体没有头像资源。");
            }

            return getConversationAsset(subject.avatarAssetId);
        },
        queryKey: conversationAssetQueryKey(subject.avatarAssetId ?? "unavailable"),
        staleTime: 60_000,
    });
    const avatarUrl = useWorkspaceAssetUrl(avatarQuery.data?.asset.storageFileId);
    const [failedUrl, setFailedUrl] = useState<string | null>(null);
    const title = subject.name?.trim() || "未命名主体";
    const tags = subject.tags ?? [];
    const metadataAvatarUrl = assetMetadataText(subject, "avatarUrl");
    const signedAvatarUrl = avatarUrl.data;
    const avatarUrlToShow = metadataAvatarUrl ?? signedAvatarUrl ?? null;
    const avatarFailed = Boolean(avatarUrlToShow) && failedUrl === avatarUrlToShow;

    return (
        <article className={styles.subjectCard}>
            <div className={styles.subjectHeading}>
                <div className={styles.subjectAvatar}>
                    {avatarUrlToShow && !avatarFailed ? (
                        <Image
                            alt=""
                            className={styles.subjectAvatarImage}
                            fill
                            onError={() => setFailedUrl(avatarUrlToShow)}
                            sizes="72px"
                            src={avatarUrlToShow}
                            unoptimized
                        />
                    ) : avatarQuery.isPending && subject.avatarAssetId ? (
                        <Loading loading size="18px" />
                    ) : (
                        <SubjectKindIcon kind={subject.kind} size={26} />
                    )}
                </div>
                <div className={styles.subjectHeadingCopy}>
                    <h3 className={styles.subjectTitle} title={title}>
                        {title}
                    </h3>
                    <span className={styles.subjectKind}>{subjectKindLabel(subject.kind)}</span>
                </div>
                {subject.status ? (
                    <Tag size="small" theme={subject.status === "active" ? "success" : "default"} variant="light">
                        {subjectStatusLabel(subject.status)}
                    </Tag>
                ) : null}
            </div>

            {subject.description?.trim() ? (
                <p className={styles.subjectDescription}>{subject.description.trim()}</p>
            ) : null}

            <div className={styles.subjectMeta}>
                {subject.visibility ? <span>{subjectVisibilityLabel(subject.visibility)}</span> : null}
                <span>更新于 {formatDateTime(subject.updatedAt ?? subject.createdAt)}</span>
            </div>

            {tags.length > 0 ? (
                <div className={styles.tagList}>
                    {tags.slice(0, 5).map((tag) => (
                        <Tag key={tag} size="small" variant="light">
                            {tag}
                        </Tag>
                    ))}
                    {tags.length > 5 ? <span className={styles.tagOverflow}>另有 {tags.length - 5} 个标签</span> : null}
                </div>
            ) : null}

            <Space breakLine className={styles.subjectActions} size="small">
                <Button
                    icon={<DownloadIcon />}
                    loading={downloading}
                    onClick={() => onDownload(subject)}
                    size="small"
                    variant="outline"
                >
                    下载参考图
                </Button>
                <Button
                    icon={<CopyIcon />}
                    onClick={() => onQuote(subject)}
                    size="small"
                    theme="primary"
                    variant="outline"
                >
                    引用此主体
                </Button>
                <Button icon={<Edit1Icon />} onClick={() => onEdit(subject)} size="small" variant="outline">
                    编辑基本信息
                </Button>
                <Button
                    icon={<DeleteIcon />}
                    onClick={() => onArchive(subject)}
                    size="small"
                    theme="danger"
                    variant="outline"
                >
                    归档
                </Button>
            </Space>
        </article>
    );
}

function SubjectKindIcon({ kind, size }: { kind?: string; size: number }) {
    if (kind === "character") {
        return <UserAvatarIcon size={size} />;
    }
    if (kind === "product") {
        return <CartIcon size={size} />;
    }
    if (kind === "scene") {
        return <MapCollectionIcon size={size} />;
    }
    if (kind === "style") {
        return <PaletteIcon size={size} />;
    }

    return <UsercaseIcon size={size} />;
}
