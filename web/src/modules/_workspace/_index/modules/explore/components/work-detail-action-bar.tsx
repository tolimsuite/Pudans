"use client";

import { type ReactNode, createContext, useContext } from "react";

import {
    BrowseIcon,
    DeleteIcon,
    EditIcon,
    FileIcon,
    HeartIcon,
    ImageIcon,
    ShareIcon,
    UploadIcon,
} from "tdesign-icons-react";
import { Button, Space } from "tdesign-react";

import { formatCount } from "@/modules/_workspace/_console/composables/_format";

export type WorkActionContext = "assets" | "create" | "explore";

const WorkRemixAvailabilityContext = createContext<boolean | null>(null);

export function WorkRemixAvailabilityProvider({ available, children }: { available: boolean; children: ReactNode }) {
    return <WorkRemixAvailabilityContext.Provider value={available}>{children}</WorkRemixAvailabilityContext.Provider>;
}

type WorkDetailActionBarProps = {
    context: WorkActionContext;
    isAdmin: boolean;
    isOwner: boolean;
    liked?: boolean;
    likeCount?: number;
    liking?: boolean;
    onDelete?: () => void;
    onLike?: () => void;
    onPublish?: () => void;
    onPublishTemplate?: () => void;
    onRemix?: () => void;
    onRename?: () => void;
    onShare?: () => void;
    onTakedown?: () => void;
    onUnpublish?: () => void;
    published: boolean;
    publishing?: boolean;
    unpublishing?: boolean;
    viewCount?: number;
};

export function WorkDetailActionBar({
    context,
    isAdmin,
    isOwner,
    liked = false,
    likeCount = 0,
    liking = false,
    onDelete,
    onLike,
    onPublish,
    onPublishTemplate,
    onRemix,
    onRename,
    onShare,
    onTakedown,
    onUnpublish,
    published,
    publishing = false,
    unpublishing = false,
    viewCount = 0,
}: WorkDetailActionBarProps) {
    // 探索页是公共场景，即使作者本人也不出现管理动作；红线：非作者任何上下文都不出现。
    const manage = isOwner && context !== "explore";
    const remixAvailable = useContext(WorkRemixAvailabilityContext) ?? true;

    return (
        <div className="flex min-w-0 flex-1 flex-wrap items-center justify-between gap-3">
            <Space align="center" size="small">
                {isOwner || !onLike ? (
                    <span className="inline-flex items-center gap-1 text-sm text-[var(--td-text-color-secondary)]">
                        <HeartIcon size={16} />
                        {formatCount(likeCount)} 点赞
                    </span>
                ) : (
                    <Button
                        aria-label={liked ? "取消点赞" : "点赞"}
                        aria-pressed={liked}
                        disabled={liking}
                        icon={<HeartIcon size={16} />}
                        loading={liking}
                        onClick={onLike}
                        theme={liked ? "danger" : "default"}
                        variant="text"
                    >
                        {formatCount(likeCount)} 点赞
                    </Button>
                )}
                <span className="inline-flex items-center gap-1 text-sm text-[var(--td-text-color-secondary)]">
                    <BrowseIcon size={16} />
                    {formatCount(viewCount)} 浏览
                </span>
            </Space>

            <div className="flex flex-wrap items-center gap-3">
                {manage ? (
                    <>
                        {published
                            ? onUnpublish && (
                                  <Button
                                      loading={unpublishing}
                                      onClick={onUnpublish}
                                      theme="default"
                                      variant="outline"
                                  >
                                      取消发布
                                  </Button>
                              )
                            : onPublish && (
                                  <Button
                                      icon={<UploadIcon />}
                                      loading={publishing}
                                      onClick={onPublish}
                                      theme="primary"
                                  >
                                      发布到探索
                                  </Button>
                              )}
                        {/* 没有对应处理器就不渲染入口，避免出现点了没反应的死按钮。 */}
                        {onRename ? (
                            <Button icon={<EditIcon />} onClick={onRename} theme="default" variant="outline">
                                重命名
                            </Button>
                        ) : null}
                        {onShare ? (
                            <Button icon={<ShareIcon />} onClick={onShare} theme="default" variant="outline">
                                分享
                            </Button>
                        ) : null}
                        {onPublishTemplate ? (
                            <Button icon={<FileIcon />} onClick={onPublishTemplate} theme="default" variant="outline">
                                发布为模板
                            </Button>
                        ) : null}
                        {onDelete ? (
                            <Button icon={<DeleteIcon />} onClick={onDelete} theme="danger" variant="outline">
                                删除
                            </Button>
                        ) : null}
                    </>
                ) : (
                    <>
                        {remixAvailable && onRemix ? (
                            <Button icon={<ImageIcon />} onClick={onRemix} theme="primary">
                                一键做同款
                            </Button>
                        ) : null}
                        {/* 下架/违规处理只用于治理他人作品，作者本人用自己的取消发布。 */}
                        {isAdmin && !isOwner && onTakedown ? (
                            <Button onClick={onTakedown} theme="danger" variant="text">
                                下架/违规处理
                            </Button>
                        ) : null}
                    </>
                )}
            </div>
        </div>
    );
}
