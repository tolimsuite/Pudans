"use client";

import { useState } from "react";

import { useQueryClient } from "@tanstack/react-query";
import { AddIcon, SearchErrorIcon, UsercaseIcon } from "tdesign-icons-react";
import { Button } from "tdesign-react";

import { confirmGlobalDialog } from "@/components/ui";
import { useCopyToClipboard } from "@/hooks/ui/use-copy-to-clipboard";
import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { useDownload } from "@/hooks/utils/use-download";
import { consoleErrorMessage } from "@/modules/_workspace/_console/composables/_errors";
import { formatCount } from "@/modules/_workspace/_console/composables/_format";

import {
    ASSET_LIBRARY_QUERY_ROOT,
    type WorkspaceSubject,
    archiveWorkspaceSubject,
    createWorkspaceSubject,
    subjectKindLabel,
    subjectReferenceImages,
    updateWorkspaceSubject,
} from "../composables/_library-data";
import { useWorkspaceSubjectsQuery } from "../composables/_library-queries";
import styles from "../styles/assets-view.module.css";
import { LibraryEmptyState } from "./library-empty-state";
import { LibraryHeader } from "./library-header";
import { LibraryInlineError, LibraryLoadingState, LibraryPagination } from "./library-state";
import { type LibraryFilterOption, LibraryToolbar } from "./library-toolbar";
import { SubjectCard } from "./subject-card";
import { SubjectCreateDialog } from "./subject-create-dialog";

const SUBJECT_KINDS = ["character", "product", "scene", "style"] as const;

type SubjectKind = (typeof SUBJECT_KINDS)[number];
type SubjectKindFilter = SubjectKind | "all";

const SUBJECT_KIND_OPTIONS: readonly LibraryFilterOption[] = [
    { label: "全部", value: "all" },
    ...SUBJECT_KINDS.map((kind) => ({ label: subjectKindLabel(kind), value: kind })),
];

export function SubjectLibrary() {
    const prompt = useMessagePrompt();
    const { copy } = useCopyToClipboard();
    const { download } = useDownload();
    const queryClient = useQueryClient();
    const [kind, setKind] = useState<SubjectKindFilter>("all");
    const [keyword, setKeyword] = useState("");
    const [createOpen, setCreateOpen] = useState(false);
    const [editingSubject, setEditingSubject] = useState<WorkspaceSubject | null>(null);
    const [downloadingSubjectId, setDownloadingSubjectId] = useState<string | null>(null);
    const subjectsQuery = useWorkspaceSubjectsQuery();
    const subjects = subjectsQuery.data?.pages.flatMap((page) => page.items) ?? [];
    const needle = keyword.trim().toLowerCase();
    const matchedSubjects = subjects.filter(
        (subject) =>
            (kind === "all" || subject.kind === kind) && (needle.length === 0 || subjectMatches(subject, needle)),
    );
    const filtered = kind !== "all" || needle.length > 0;
    const errorMessage = subjectsQuery.isError
        ? consoleErrorMessage(subjectsQuery.error, "主体加载失败，请稍后重试。")
        : null;
    const resetFilters = () => {
        setKind("all");
        setKeyword("");
    };
    const refreshSubjects = async () => {
        await queryClient.invalidateQueries({ queryKey: ASSET_LIBRARY_QUERY_ROOT });
    };
    const createSubject = async (input: {
        description: string;
        kind: string;
        name: string;
        referenceImages: string[];
    }): Promise<boolean> => {
        try {
            await createWorkspaceSubject({
                description: input.description,
                kind: input.kind,
                metadata: subjectMetadata(input.referenceImages),
                name: input.name,
                visibility: "private",
            });
            await refreshSubjects();
            setKind("all");
            setKeyword("");
            prompt.success({ content: "主体已创建。" });
            return true;
        } catch (error) {
            prompt.error({ content: consoleErrorMessage(error, "创建主体失败，请稍后重试。") });
            return false;
        }
    };
    const updateSubject = async (input: {
        description: string;
        kind: string;
        name: string;
        referenceImages: string[];
    }): Promise<boolean> => {
        if (!editingSubject) {
            return false;
        }

        try {
            await updateWorkspaceSubject(editingSubject.id, {
                description: input.description,
                kind: input.kind,
                metadata: subjectMetadata(input.referenceImages, editingSubject.metadata),
                name: input.name,
                tags: editingSubject.tags ?? [],
                visibility: editingSubject.visibility === "public" ? "public" : "private",
            });
            await refreshSubjects();
            prompt.success({ content: "主体信息已更新。" });
            return true;
        } catch (error) {
            prompt.error({ content: consoleErrorMessage(error, "更新主体失败，请稍后重试。") });
            return false;
        }
    };
    const archiveSubject = async (subject: WorkspaceSubject) => {
        try {
            await archiveWorkspaceSubject(subject.id);
            await refreshSubjects();
            if (editingSubject?.id === subject.id) {
                setEditingSubject(null);
            }
            prompt.success({ content: "主体已归档。" });
        } catch (error) {
            prompt.error({ content: consoleErrorMessage(error, "归档主体失败，请稍后重试。") });
        }
    };
    const confirmArchiveSubject = (subject: WorkspaceSubject) => {
        confirmGlobalDialog({
            confirmText: "归档",
            content: `归档「${subject.name?.trim() || "未命名主体"}」后将从主体列表中隐藏，已有引用仍保留。`,
            danger: true,
            onConfirm: () => void archiveSubject(subject),
            title: "归档主体",
        });
    };
    const quoteSubject = async (subject: WorkspaceSubject) => {
        const title = subject.name?.trim() || "未命名主体";

        if (await copy(`@${title}`)) {
            prompt.success({ content: `已复制 @${title}，可在 DANS 中使用` });
            return;
        }
        prompt.error({ content: "复制主体引用失败，请重试。" });
    };
    const downloadSubjectImages = async (subject: WorkspaceSubject) => {
        const title = subject.name?.trim() || "未命名主体";
        const images = subjectReferenceImages(subject);

        if (images.length === 0) {
            prompt.warning({ content: `「${title}」没有可下载的参考图。` });
            return;
        }

        setDownloadingSubjectId(subject.id);
        try {
            const files = await Promise.all(
                images.map(async (image, index) => {
                    const response = await fetch(image);

                    if (!response.ok) {
                        throw new Error(`参考图 ${index + 1} 读取失败（${response.status}）`);
                    }

                    const blob = await response.blob();

                    return { blob, extension: imageExtension(blob.type) };
                }),
            );

            files.forEach((file, index) =>
                download(file.blob, `${safeFileName(title)}-参考图-${index + 1}.${file.extension}`),
            );
            prompt.success({ content: `已开始下载「${title}」的 ${files.length} 张参考图。` });
        } catch (error) {
            prompt.error({ content: consoleErrorMessage(error, "参考图下载失败，请稍后重试。") });
        } finally {
            setDownloadingSubjectId(null);
        }
    };

    return (
        <section aria-labelledby="subject-library-title" className={styles.library}>
            <LibraryHeader
                actions={
                    <Button
                        icon={<AddIcon />}
                        onClick={() => {
                            setEditingSubject(null);
                            setCreateOpen(true);
                        }}
                        size="small"
                        theme="primary"
                    >
                        新建主体
                    </Button>
                }
                description="查看当前工作区中的角色、商品、场景与风格主体。"
                icon={<UsercaseIcon size={20} />}
                id="subject-library-title"
                meta={subjectsQuery.data ? `已加载 ${formatCount(subjects.length)} 个` : undefined}
                title="主体库"
                tone="brand"
            />

            <LibraryToolbar
                filterGroups={[
                    {
                        label: "主体类型",
                        onChange: (value) => setKind(value as SubjectKindFilter),
                        options: SUBJECT_KIND_OPTIONS,
                        value: kind,
                    },
                ]}
                keyword={keyword}
                onKeywordChange={setKeyword}
                searchPlaceholder="搜索主体名称、描述或标签"
            />

            {errorMessage && subjects.length === 0 ? (
                <LibraryEmptyState
                    actionLabel="重试"
                    alert
                    description={errorMessage}
                    icon={<SearchErrorIcon size={28} />}
                    onAction={() => void subjectsQuery.refetch()}
                    title="主体加载失败"
                />
            ) : subjectsQuery.isPending ? (
                <LibraryLoadingState label="正在加载主体" />
            ) : subjects.length === 0 ? (
                <LibraryEmptyState
                    actionLabel={filtered ? "清空筛选" : undefined}
                    dashed
                    description={
                        filtered
                            ? "当前类型或关键词下还没有主体，清空筛选后再看看。"
                            : "当前工作区中的角色、商品、场景与风格主体会显示在这里。"
                    }
                    icon={filtered ? <SearchErrorIcon size={28} /> : <UsercaseIcon size={30} />}
                    onAction={filtered ? resetFilters : undefined}
                    title={filtered ? "没有找到匹配的主体" : "还没有主体"}
                />
            ) : (
                <>
                    {errorMessage ? (
                        <LibraryInlineError
                            message={errorMessage}
                            onRetry={() => void subjectsQuery.refetch()}
                            retrying={subjectsQuery.isFetching}
                        />
                    ) : null}
                    <p className={styles.listHint}>筛选与搜索只作用于已加载的主体，继续向下滚动可加载更多记录。</p>
                    {matchedSubjects.length === 0 ? (
                        <>
                            <LibraryEmptyState
                                actionLabel="清空筛选"
                                description="当前类型或关键词下还没有主体，清空筛选后再看看。"
                                icon={<SearchErrorIcon size={28} />}
                                onAction={resetFilters}
                                title="没有找到匹配的主体"
                            />
                            {subjectsQuery.hasNextPage ? (
                                <LibraryPagination
                                    hasNextPage
                                    loading={subjectsQuery.isFetchingNextPage}
                                    onLoadMore={() => void subjectsQuery.fetchNextPage()}
                                />
                            ) : null}
                        </>
                    ) : (
                        <>
                            <div className={styles.subjectGrid}>
                                {matchedSubjects.map((subject) => (
                                    <SubjectCard
                                        downloading={downloadingSubjectId === subject.id}
                                        key={subject.id}
                                        onArchive={confirmArchiveSubject}
                                        onDownload={(item) => void downloadSubjectImages(item)}
                                        onEdit={setEditingSubject}
                                        onQuote={(item) => void quoteSubject(item)}
                                        subject={subject}
                                    />
                                ))}
                            </div>
                            <LibraryPagination
                                hasNextPage={subjectsQuery.hasNextPage}
                                loading={subjectsQuery.isFetchingNextPage}
                                onLoadMore={() => void subjectsQuery.fetchNextPage()}
                            />
                        </>
                    )}
                </>
            )}
            {createOpen ? (
                <SubjectCreateDialog key="new-subject" onClose={() => setCreateOpen(false)} onSubmit={createSubject} />
            ) : null}
            {editingSubject ? (
                <SubjectCreateDialog
                    key={editingSubject.id}
                    onClose={() => setEditingSubject(null)}
                    onSubmit={updateSubject}
                    subject={editingSubject}
                />
            ) : null}
        </section>
    );
}

function subjectMetadata(referenceImages: string[], base?: Record<string, unknown>): Record<string, unknown> {
    const metadata = { ...(base ?? {}) };

    delete metadata.avatarUrl;
    delete metadata.referenceImages;
    metadata.referenceImages = referenceImages;

    if (referenceImages[0]) {
        metadata.avatarUrl = referenceImages[0];
    }

    return metadata;
}

function subjectMatches(subject: WorkspaceSubject, keyword: string): boolean {
    return [subject.name, subject.description, ...(subject.tags ?? [])].some((value) =>
        value ? value.toLowerCase().includes(keyword) : false,
    );
}

function imageExtension(contentType: string): string {
    const type = contentType.split(";")[0]?.trim().toLowerCase();
    const extensions: Record<string, string> = {
        "image/avif": "avif",
        "image/gif": "gif",
        "image/jpeg": "jpg",
        "image/png": "png",
        "image/svg+xml": "svg",
        "image/webp": "webp",
    };

    return (type ? extensions[type] : undefined) ?? "png";
}

function safeFileName(name: string): string {
    return name.replace(/[\\/:*?"<>|]/g, "-").trim() || "主体";
}
