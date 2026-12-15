"use client";

import { useState } from "react";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Alert, Button, Radio, Space, Tag } from "tdesign-react";

import { GlobalDialog } from "@/components/ui";
import { useCopyToClipboard } from "@/hooks/ui/use-copy-to-clipboard";
import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { consoleErrorMessage } from "@/modules/_workspace/_console/composables/_errors";
import { formatDateTime } from "@/modules/_workspace/_console/composables/_format";
import {
    type ShareResourceType,
    absoluteShareUrl,
    createShare,
    listMyShares,
    resolveSiteOrigin,
    revokeShare,
} from "@/modules/_workspace/_index/composables/_share";

const SHARE_LINKS_STORAGE_KEY = ["pudans", "private-share-links", "v1"].join(".");
const SHARE_QUERY_KEY = ["index", "shares", "mine"] as const;
const SHARE_TTL_OPTIONS = [
    { label: "1 天", value: 24 },
    { label: "7 天", value: 168 },
    { label: "30 天", value: 720 },
] as const;
const DEFAULT_TTL_HOURS = 168;

type CachedShareLink = {
    expiresAt: string;
    id: string;
    token: string;
    url: string;
};

type ShareDialogProps = {
    onClose: () => void;
    resourceId: string;
    resourceType: ShareResourceType;
    title: string;
};

// 私域链接可匿名访问，不改变作品的公开可见性和发布状态。
export function ShareDialog({ onClose, resourceId, resourceType, title }: ShareDialogProps) {
    const prompt = useMessagePrompt();
    const { copy } = useCopyToClipboard();
    const queryClient = useQueryClient();
    const [ttlHours, setTtlHours] = useState<number>(DEFAULT_TTL_HOURS);
    const resourceKey = `${resourceType}:${resourceId}`;
    const [cachedShare, setCachedShare] = useState<CachedShareLink | null>(() => readCachedShare(resourceKey));
    const [createdUrl, setCreatedUrl] = useState<string | null>(null);
    const sharesQuery = useQuery({
        queryFn: listMyShares,
        queryKey: SHARE_QUERY_KEY,
        staleTime: 0,
    });
    const originQuery = useQuery({
        queryFn: resolveSiteOrigin,
        queryKey: ["index", "shares", "site-origin"],
        staleTime: 60_000,
    });
    const activeShare = (sharesQuery.data ?? []).find(
        (share) =>
            share.resourceType === resourceType && share.resourceId === resourceId && !share.revoked && !share.expired,
    );
    const createMutation = useMutation({
        mutationFn: createShare,
        onError: (error) => prompt.error({ content: consoleErrorMessage(error, "创建分享链接失败。") }),
        onSuccess: async (created) => {
            const origin = await resolveSiteOrigin();
            const url = absoluteShareUrl(created.url, origin);
            const cached = {
                expiresAt: created.expiresAt,
                id: created.id,
                token: created.token,
                url,
            };

            saveCachedShare(resourceKey, cached);
            setCachedShare(cached);
            setCreatedUrl(url);
            const copied = await copy(url);

            if (copied) {
                prompt.success("私域分享链接已创建并复制。");
            } else {
                prompt.warning("私域分享链接已创建，但剪贴板不可用，请手动复制。");
            }
            await queryClient.invalidateQueries({ queryKey: SHARE_QUERY_KEY });
        },
    });
    const revokeMutation = useMutation({
        mutationFn: revokeShare,
        onError: (error) => prompt.error({ content: consoleErrorMessage(error, "撤销分享链接失败。") }),
        onSuccess: async () => {
            clearCachedShare(resourceKey);
            setCachedShare(null);
            setCreatedUrl(null);
            prompt.success("分享链接已撤销。");
            await queryClient.invalidateQueries({ queryKey: SHARE_QUERY_KEY });
        },
    });

    const pending = createMutation.isPending || revokeMutation.isPending;
    const existingButUnavailable = Boolean(activeShare && (!cachedShare || cachedShare.id !== activeShare.id));
    const shareUrl = createdUrl ?? (activeShare && cachedShare?.id === activeShare.id ? cachedShare.url : null);
    const displayedExpiresAt = cachedShare?.expiresAt ?? activeShare?.expiresAt;
    const revokableShareId = cachedShare?.id ?? activeShare?.id;
    const close = () => {
        if (!pending) {
            onClose();
        }
    };

    return (
        <GlobalDialog
            footer={
                <div className="flex justify-end">
                    <Button disabled={pending} onClick={close} variant="outline">
                        关闭
                    </Button>
                </div>
            }
            onClose={close}
            open
            title="私域分享"
            width={640}
        >
            <Space direction="vertical" size="medium" style={{ width: "100%" }}>
                <Alert message="私域链接可匿名查看，不进入探索页；链接撤销或过期后立即失效。" theme="info" />
                <div className="text-sm text-[var(--td-text-color-secondary)]">
                    分享内容：<strong className="text-[var(--td-text-color-primary)]">{title}</strong>
                </div>

                {shareUrl ? (
                    <div className="rounded-lg border border-[var(--td-component-border)] p-4">
                        <div className="mb-3 flex flex-wrap items-center gap-2">
                            <Tag theme="success" variant="light">
                                链接有效
                            </Tag>
                            {displayedExpiresAt ? <span>到期时间：{formatDateTime(displayedExpiresAt)}</span> : null}
                            {activeShare ? <span>访问 {activeShare.accessCount} 次</span> : null}
                        </div>
                        <div className="text-sm break-all">{shareUrl}</div>
                        <div className="mt-4 flex flex-wrap gap-2">
                            <Button onClick={() => void copy(shareUrl)} size="small" theme="primary">
                                复制链接
                            </Button>
                            {revokableShareId ? (
                                <Button
                                    disabled={pending}
                                    loading={revokeMutation.isPending}
                                    onClick={() => revokeMutation.mutate(revokableShareId)}
                                    size="small"
                                    theme="danger"
                                    variant="text"
                                >
                                    撤销链接
                                </Button>
                            ) : null}
                        </div>
                    </div>
                ) : null}

                {existingButUnavailable ? (
                    <Alert
                        message="该内容已有有效链接，但当前浏览器无法取回令牌。重新生成会创建一条新链接。"
                        theme="warning"
                    />
                ) : null}

                {!shareUrl ? (
                    <div className="rounded-lg border border-[var(--td-component-border)] p-4">
                        <div className="mb-3 text-sm font-medium">链接有效期</div>
                        <Radio.Group onChange={(value) => setTtlHours(Number(value))} value={ttlHours}>
                            {SHARE_TTL_OPTIONS.map((option) => (
                                <Radio key={option.value} value={option.value}>
                                    {option.label}
                                </Radio>
                            ))}
                        </Radio.Group>
                        <div className="mt-4">
                            <Button
                                disabled={pending || originQuery.isPending}
                                loading={createMutation.isPending}
                                onClick={() =>
                                    createMutation.mutate({
                                        resourceId,
                                        resourceType,
                                        ttlHours,
                                    })
                                }
                                theme="primary"
                            >
                                创建并复制链接
                            </Button>
                        </div>
                    </div>
                ) : (
                    <Button
                        disabled={pending}
                        onClick={() => {
                            setCreatedUrl(null);
                            clearCachedShare(resourceKey);
                            setCachedShare(null);
                        }}
                        variant="text"
                    >
                        生成新链接
                    </Button>
                )}
            </Space>
        </GlobalDialog>
    );
}

function readCachedShare(resourceKey: string): CachedShareLink | null {
    try {
        const raw = window.localStorage.getItem(SHARE_LINKS_STORAGE_KEY);
        const parsed: unknown = raw ? JSON.parse(raw) : {};

        if (typeof parsed !== "object" || parsed === null) {
            return null;
        }

        const value = (parsed as Record<string, unknown>)[resourceKey];

        return isCachedShareLink(value) && Date.parse(value.expiresAt) > Date.now() ? value : null;
    } catch {
        return null;
    }
}

function saveCachedShare(resourceKey: string, value: CachedShareLink): void {
    const current = readCachedShareMap();

    current[resourceKey] = value;
    try {
        window.localStorage.setItem(SHARE_LINKS_STORAGE_KEY, JSON.stringify(current));
    } catch {
        // 本地存储不可用时仅本次会话展示链接。
    }
}

function clearCachedShare(resourceKey: string): void {
    const current = readCachedShareMap();

    delete current[resourceKey];
    try {
        window.localStorage.setItem(SHARE_LINKS_STORAGE_KEY, JSON.stringify(current));
    } catch {
        // 本地存储不可用时无需清理。
    }
}

function readCachedShareMap(): Record<string, CachedShareLink> {
    try {
        const raw = window.localStorage.getItem(SHARE_LINKS_STORAGE_KEY);
        const parsed: unknown = raw ? JSON.parse(raw) : {};

        if (typeof parsed !== "object" || parsed === null) {
            return {};
        }

        return Object.fromEntries(
            Object.entries(parsed as Record<string, unknown>).filter((entry): entry is [string, CachedShareLink] =>
                isCachedShareLink(entry[1]),
            ),
        );
    } catch {
        return {};
    }
}

function isCachedShareLink(value: unknown): value is CachedShareLink {
    if (typeof value !== "object" || value === null) {
        return false;
    }

    const candidate = value as Partial<CachedShareLink>;

    return (
        typeof candidate.id === "string" &&
        typeof candidate.token === "string" &&
        typeof candidate.url === "string" &&
        typeof candidate.expiresAt === "string"
    );
}
