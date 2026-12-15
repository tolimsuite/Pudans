"use client";

import type { ComponentType, ReactNode } from "react";
import { useEffect } from "react";

import { ThemeMenu, UserMenu } from "@/components/ui";
import { useMobile } from "@/hooks/ui/use-mobile";
import { useThemeSync } from "@/hooks/ui/use-theme-sync";

import { AppContainer } from "./app-container";
import { AppHeader } from "./app-header";
import type { AppShellGroup, AppShellItem, AppShellSidebarProps } from "./app-shell-types";
import { AppSidebar } from "./app-sidebar";

type AppShellProps = {
    actions?: ReactNode;
    activeGroup?: string;
    activeItem?: string;
    children: ReactNode;
    collapsed?: boolean;
    groups: AppShellGroup[];
    headerUtilities?: ReactNode;
    items: AppShellItem[];
    loading?: boolean;
    onCollapse?: (collapsed: boolean) => void;
    onNavigate: (href: string) => void;
    pageTitle?: string;
    sidebar?: ComponentType<AppShellSidebarProps>;
};

export function AppShell({
    actions,
    activeGroup,
    activeItem,
    children,
    collapsed = false,
    groups,
    headerUtilities,
    items,
    loading = false,
    onCollapse,
    onNavigate,
    pageTitle,
    sidebar: Sidebar,
}: AppShellProps) {
    const { isDark } = useThemeSync();
    const isCompact = useMobile();
    const menuCollapsed = isCompact ? !collapsed : collapsed;
    const onToggleSidebar = onCollapse ? () => onCollapse(!collapsed) : undefined;
    const headerActions = actions ?? (
        <div className="app-shell__actions">
            {headerUtilities}
            <ThemeMenu />
            <UserMenu />
        </div>
    );

    useEffect(() => {
        document.title = pageTitle ? `${pageTitle} - Pudans` : "Pudans";
    }, [pageTitle]);

    return (
        <div className={`app-shell${Sidebar ? "app-shell--immersive" : ""}`}>
            <AppHeader
                actions={headerActions}
                activeGroup={activeGroup}
                collapsed={menuCollapsed}
                groups={groups}
                isDark={isDark}
                onNavigate={onNavigate}
                onToggleSidebar={onToggleSidebar}
            />
            <div className="app-shell__body">
                {Sidebar ? (
                    <Sidebar
                        activeItem={activeItem}
                        collapsed={menuCollapsed}
                        isDark={isDark}
                        onNavigate={onNavigate}
                    />
                ) : (
                    <AppSidebar
                        activeItem={activeItem}
                        collapsed={menuCollapsed}
                        isDark={isDark}
                        items={items}
                        loading={loading}
                        onNavigate={onNavigate}
                    />
                )}
                <div className="app-shell__content">
                    <AppContainer>{children}</AppContainer>
                </div>
            </div>
        </div>
    );
}
