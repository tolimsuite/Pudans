"use client";

import { useMemo, useState } from "react";

import dynamic from "next/dynamic";

import { useQueries } from "@tanstack/react-query";
import type { TdAttachmentItem } from "@tdesign-react/chat";
import { Skeleton } from "tdesign-react";

import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { useDownload } from "@/hooks/utils/use-download";

import {
    conversationAssetQueryKey,
    conversationDownloadUrlQueryKey,
    getConversationAsset,
    getConversationAssetDownloadUrl,
} from "../../composables/_conversation";
import type { WorkspaceAsset } from "../../composables/_workspace-assets";
import { FilePreviewDialog } from "../../modules/assets/components/file-preview-dialog";
import { fetchWorkspaceAssetFile } from "../../modules/assets/composables/_library-data";
import { attachmentFileType, attachmentSupportsPreview } from "./conversation-utils";
import styles from "./conversation.module.css";

const Attachments = dynamic(() => import("@tdesign-react/chat").then((module) => module.Attachments), { ssr: false });

const FILE_ADDRESS_UNAVAILABLE_MESSAGE = "文件地址不可用，请稍后重试或下载文件";
const FILE_ADDRESS_LOADING_MESSAGE = "正在获取文件地址，请稍候。";
const FILE_INFORMATION_UNAVAILABLE_MESSAGE = "文件信息不可用，请稍后重试。";

type ConversationAttachmentsProps = {
    assetIds: string[];
};

export function ConversationAttachments({ assetIds }: ConversationAttachmentsProps) {
    const prompt = useMessagePrompt();
    const { download } = useDownload();
    const [previewAsset, setPreviewAsset] = useState<WorkspaceAsset | null>(null);
    const [downloadingId, setDownloadingId] = useState<string | null>(null);
    const ids = useMemo(() => [...new Set(assetIds.filter(Boolean))], [assetIds]);
    const assetQueries = useQueries({
        queries: ids.map((assetId) => ({
            queryFn: () => getConversationAsset(assetId),
            queryKey: conversationAssetQueryKey(assetId),
            staleTime: 60_000,
        })),
    });
    const storageFileIds = assetQueries.map((query) => query.data?.asset.storageFileId ?? "");
    const urlQueries = useQueries({
        queries: storageFileIds.map((storageFileId) => ({
            enabled: Boolean(storageFileId),
            queryFn: () => getConversationAssetDownloadUrl(storageFileId),
            queryKey: conversationDownloadUrlQueryKey(storageFileId),
            staleTime: 4 * 60_000,
        })),
    });
    const loading = assetQueries.some((query) => query.isPending);

    const downloadAsset = async (asset: WorkspaceAsset) => {
        const name = asset.name?.trim() || "未命名文件";
        setDownloadingId(asset.id);

        try {
            download(await fetchWorkspaceAssetFile(asset), name);
            prompt.success({ content: `已开始下载「${name}」。` });
        } catch {
            prompt.error({ content: FILE_ADDRESS_UNAVAILABLE_MESSAGE });
        } finally {
            setDownloadingId(null);
        }
    };

    const openAttachment = (event: CustomEvent<TdAttachmentItem>) => {
        const assetId = event.detail.key ?? "";
        const assetIndex = ids.indexOf(assetId);
        const asset = assetIndex >= 0 ? assetQueries[assetIndex]?.data?.asset : undefined;

        if (!asset) {
            prompt.error({ content: FILE_INFORMATION_UNAVAILABLE_MESSAGE });
            return;
        }

        if (attachmentSupportsPreview(asset)) {
            if (!asset.storageFileId) {
                prompt.error({ content: FILE_ADDRESS_UNAVAILABLE_MESSAGE });
                return;
            }

            setPreviewAsset({ ...asset, id: asset.id ?? assetId });
            return;
        }

        if (event.detail.url) {
            window.open(event.detail.url, "_blank", "noopener,noreferrer");
            return;
        }

        if (assetIndex >= 0 && urlQueries[assetIndex]?.isPending) {
            prompt.info({ content: FILE_ADDRESS_LOADING_MESSAGE });
            return;
        }

        prompt.error({ content: FILE_ADDRESS_UNAVAILABLE_MESSAGE });
    };

    if (ids.length === 0) {
        return null;
    }
    if (loading) {
        return (
            <div className={styles.attachmentLoading}>
                <Skeleton animation="gradient" theme="text" />
            </div>
        );
    }

    const items: TdAttachmentItem[] = ids.map((assetId, index) => {
        const asset = assetQueries[index]?.data?.asset;
        const name = asset?.name?.trim() || assetId;
        const url = urlQueries[index]?.data ?? undefined;

        return {
            fileType: attachmentFileType(asset?.kind ?? "", name),
            key: assetId,
            name,
            size: asset?.size,
            url,
        };
    });

    return (
        <>
            <Attachments imageViewer items={items} onFileClick={openAttachment} overflow="wrap" removable={false} />
            {previewAsset ? (
                <FilePreviewDialog
                    asset={previewAsset}
                    downloading={downloadingId === previewAsset.id}
                    onClose={() => setPreviewAsset(null)}
                    onDownload={(asset) => void downloadAsset(asset)}
                />
            ) : null}
        </>
    );
}
