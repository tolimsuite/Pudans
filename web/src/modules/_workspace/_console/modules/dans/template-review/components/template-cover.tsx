"use client";

import { useState } from "react";

import Image from "next/image";

import { useQuery } from "@tanstack/react-query";
import { Loading } from "tdesign-react";

import { useWorkspaceAssetUrl } from "@/modules/_workspace/_index/modules/assets/composables/_asset-url";

import { getAsset } from "../../composables/_dans";

type TemplateCoverProps = {
    alt: string;
    assetId?: string;
    previewUrl?: string;
    previewVideoUrl?: string;
    variant?: "detail" | "thumbnail";
    video?: boolean;
};

const SIZE_CLASSES = {
    detail: "h-[360px] w-full",
    thumbnail: "h-16 w-24",
} as const;

// 模板封面按真实资产读取签名地址，视频模板继续使用视频封面。
export function TemplateCover({
    alt,
    assetId,
    previewUrl,
    previewVideoUrl,
    variant = "thumbnail",
    video = false,
}: TemplateCoverProps) {
    const [failedUrl, setFailedUrl] = useState<string>();
    const explicitImageUrl = previewUrl?.trim();
    const explicitVideoUrl = previewVideoUrl?.trim();
    const hasExplicitPreview = Boolean(explicitImageUrl || explicitVideoUrl);
    const assetQuery = useQuery({
        enabled: Boolean(assetId) && !hasExplicitPreview,
        queryFn: () => {
            if (!assetId) {
                throw new Error("模板封面不存在。");
            }
            return getAsset(assetId);
        },
        queryKey: ["dans", "creation", "template-cover-asset", assetId],
        staleTime: 60_000,
    });
    const urlQuery = useWorkspaceAssetUrl(assetQuery.data?.storageFileId);
    const url = explicitVideoUrl || explicitImageUrl || urlQuery.data?.trim();
    const mediaIsVideo = video || Boolean(explicitVideoUrl) || assetQuery.data?.kind === "video";
    const className = [
        "relative shrink-0 overflow-hidden rounded-lg border border-[var(--td-component-stroke)]",
        "bg-[var(--td-bg-color-secondarycontainer)]",
        SIZE_CLASSES[variant],
    ].join(" ");

    if (!assetId && !hasExplicitPreview) {
        return <CoverState className={className} text="暂无封面" />;
    }
    if (!hasExplicitPreview && assetQuery.isPending) {
        return (
            <span className={`${className} flex items-center justify-center`}>
                <Loading loading size="20px" />
            </span>
        );
    }
    if (!hasExplicitPreview && (assetQuery.error || !assetQuery.data?.storageFileId)) {
        return <CoverState className={className} text="封面无法加载" />;
    }
    if (!hasExplicitPreview && urlQuery.isPending) {
        return (
            <span className={`${className} flex items-center justify-center`}>
                <Loading loading size="20px" />
            </span>
        );
    }
    if ((!hasExplicitPreview && urlQuery.error) || !url || failedUrl === url) {
        return <CoverState className={className} text="封面无法加载" />;
    }
    if (mediaIsVideo) {
        return (
            <div className={className}>
                <video
                    className="size-full object-cover"
                    controls={variant === "detail"}
                    muted
                    onError={() => setFailedUrl(url)}
                    playsInline
                    preload="metadata"
                    src={url}
                />
            </div>
        );
    }

    return (
        <div className={className}>
            <Image
                alt={alt}
                className="object-cover"
                fill
                onError={() => setFailedUrl(url)}
                sizes={variant === "detail" ? "(max-width: 767px) 100vw, 880px" : "96px"}
                src={url}
                unoptimized
            />
        </div>
    );
}

function CoverState({ className, text }: { className: string; text: string }) {
    return (
        <span
            className={`${className} flex items-center justify-center px-2 text-center text-xs text-[var(--td-text-color-placeholder)]`}
        >
            {text}
        </span>
    );
}
