"use client";

import { useState } from "react";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { AddIcon, FileSettingIcon, RefreshIcon } from "tdesign-icons-react";
import { Button, RadioGroup } from "tdesign-react";

import { confirmGlobalDialog } from "@/components/ui";
import { useMessagePrompt } from "@/hooks/ui/use-message-prompt";
import { usePermission } from "@/hooks/utils/use-permission";

import { consoleErrorMessage } from "../../../composables/_errors";
import { useConsoleSession } from "../../../composables/_session";
import { DansPage } from "../components/page";
import {
    type CatalogEntry,
    deleteCatalogEntry,
    listAiCapabilities,
    listAiTools,
    listCatalogEntries,
} from "../composables/_dans";
import { AI_CAPABILITIES_KEY, AI_CATALOG_ENTRIES_KEY, AI_CATALOG_TOOLS_KEY } from "../composables/_query-keys";
import { CapabilityGrid } from "./components/capability-grid";
import { CatalogEntryDialog } from "./components/catalog-entry-dialog";
import { CatalogEntryGrid } from "./components/catalog-entry-grid";
import { CatalogTools } from "./components/catalog-tools";
import {
    CATALOG_ENTRY_LAST_USABLE_NOTICE,
    CATALOG_ENTRY_RISK_NOTICE,
    SYSTEM_MANAGED_CATALOG_NOTICE,
    catalogDisableActionLabel,
    catalogUpdateWouldRemoveLastUsableEntry,
    isSystemManagedCatalogKind,
} from "./composables/_catalog";

const TABS = [
    { label: "能力", value: "capabilities" },
    { label: "目录项", value: "entries" },
    { label: "AI 工具", value: "tools" },
] as const;

const READ_ONLY_TABS = [
    { label: "能力", value: "capabilities" },
    { label: "AI 工具", value: "tools" },
] as const;

type CatalogTab = (typeof TABS)[number]["value"];

// 普通用户只读能力与工具，不请求目录项管理接口。
export function AiCatalogView({ readOnly = false }: { readOnly?: boolean }) {
    const [tab, setTab] = useState<CatalogTab>("capabilities");
    const [dialogOpen, setDialogOpen] = useState(false);
    const [editing, setEditing] = useState<CatalogEntry>();
    const prompt = useMessagePrompt();
    const queryClient = useQueryClient();
    const sessionQuery = useConsoleSession();
    const { allowed: canManagePermission } = usePermission(
        { permissions: sessionQuery.data?.uiPermissions },
        "ai-catalog:manage",
    );
    const canManage = !readOnly && canManagePermission;
    const capabilitiesQuery = useQuery({
        queryFn: listAiCapabilities,
        queryKey: AI_CAPABILITIES_KEY,
    });
    const entriesQuery = useQuery({
        enabled: !readOnly,
        queryFn: () => listCatalogEntries(),
        queryKey: AI_CATALOG_ENTRIES_KEY,
    });
    const toolsQuery = useQuery({
        queryFn: listAiTools,
        queryKey: AI_CATALOG_TOOLS_KEY,
    });
    const invalidateEntries = () => void queryClient.invalidateQueries({ queryKey: AI_CATALOG_ENTRIES_KEY });
    const disableMutation = useMutation({
        mutationFn: deleteCatalogEntry,
        onError: (error) => prompt.error({ content: consoleErrorMessage(error) }),
        onSuccess: () => {
            invalidateEntries();
            prompt.success({ content: "目录项已停用并从展示中移除。" });
        },
    });
    const refresh = () => {
        void capabilitiesQuery.refetch();
        if (!readOnly) {
            void entriesQuery.refetch();
        }
        void toolsQuery.refetch();
    };
    const openCreate = () => {
        setEditing(undefined);
        setDialogOpen(true);
    };
    const openEdit = (entry: CatalogEntry) => {
        if (isSystemManagedCatalogKind(entry.catalogKind)) {
            prompt.warning({ content: SYSTEM_MANAGED_CATALOG_NOTICE });
            return;
        }
        setEditing(entry);
        setDialogOpen(true);
    };
    const confirmDisable = (entry: CatalogEntry) => {
        if (isSystemManagedCatalogKind(entry.catalogKind)) {
            prompt.warning({ content: SYSTEM_MANAGED_CATALOG_NOTICE });
            return;
        }
        if (
            catalogUpdateWouldRemoveLastUsableEntry(entriesQuery.data ?? [], entry, {
                ...entry,
                enabled: false,
            })
        ) {
            prompt.warning({ content: CATALOG_ENTRY_LAST_USABLE_NOTICE });
            return;
        }

        const action = catalogDisableActionLabel(entry.catalogKind);
        confirmGlobalDialog({
            confirmText: action,
            content: `${CATALOG_ENTRY_RISK_NOTICE} 确定${action}目录项“${entry.label ?? entry.entryKey ?? entry.id}”吗？`,
            onConfirm: () => disableMutation.mutate(entry.id),
            title: `${action}目录项`,
        });
    };

    return (
        <DansPage
            actions={
                <div className="flex flex-wrap items-center justify-end gap-2">
                    {tab === "entries" && canManage ? (
                        <Button icon={<AddIcon />} onClick={openCreate} theme="primary">
                            新建目录项
                        </Button>
                    ) : null}
                    <Button
                        icon={<RefreshIcon />}
                        loading={
                            capabilitiesQuery.isFetching ||
                            (!readOnly && entriesQuery.isFetching) ||
                            toolsQuery.isFetching
                        }
                        onClick={refresh}
                        variant="outline"
                    >
                        刷新
                    </Button>
                </div>
            }
            breadcrumbParents={readOnly ? ["AI"] : undefined}
            icon={<FileSettingIcon size={22} />}
            section="AI"
            showOverview={false}
            title="能力目录"
        >
            <RadioGroup
                className="w-fit"
                onChange={(value) => setTab(String(value) as CatalogTab)}
                options={(readOnly ? READ_ONLY_TABS : TABS).map((item) => ({
                    label: item.label,
                    value: item.value,
                }))}
                theme="button"
                value={tab}
                variant="default-filled"
            />
            {tab === "capabilities" ? (
                <CapabilityGrid
                    canManage={canManage}
                    capabilities={capabilitiesQuery.data ?? []}
                    error={capabilitiesQuery.error}
                    loading={capabilitiesQuery.isPending}
                    onRetry={() => void capabilitiesQuery.refetch()}
                />
            ) : tab === "entries" ? (
                <CatalogEntryGrid
                    entries={entriesQuery.data ?? []}
                    error={entriesQuery.error}
                    loading={entriesQuery.isPending}
                    onCreate={canManage ? openCreate : undefined}
                    onDisable={canManage ? confirmDisable : undefined}
                    onEdit={canManage ? openEdit : undefined}
                    onRetry={() => void entriesQuery.refetch()}
                />
            ) : (
                <CatalogTools
                    error={toolsQuery.error}
                    loading={toolsQuery.isPending}
                    onRetry={() => void toolsQuery.refetch()}
                    tools={toolsQuery.data ?? []}
                />
            )}
            {dialogOpen ? (
                <CatalogEntryDialog
                    entries={entriesQuery.data ?? []}
                    entry={editing}
                    onClose={() => setDialogOpen(false)}
                    onSaved={invalidateEntries}
                />
            ) : null}
        </DansPage>
    );
}
