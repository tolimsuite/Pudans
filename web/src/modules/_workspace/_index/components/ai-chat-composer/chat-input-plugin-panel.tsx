"use client";

import { ArrowUpRight, Plug } from "lucide-react";
import { Button, Empty, Switch } from "tdesign-react";

import styles from "../../styles/ai-chat-composer.module.css";

export type ChatInputPluginItem = {
    description?: string;
    enabled: boolean;
    key: string;
    label: string;
};

type ChatInputPluginPanelProps = {
    items: readonly ChatInputPluginItem[];
    onManage: () => void;
    onToggle: (key: string) => void;
};

export function ChatInputPluginPanel({ items, onManage, onToggle }: ChatInputPluginPanelProps) {
    return (
        <div className={styles.addPanel}>
            <div className={styles.addScroll}>
                <span className={styles.sectionLabel}>内置工具 ({items.length})</span>
                <p className={styles.pluginHint}>当前工作区可用的内置工具，不支持安装第三方插件。</p>
                {items.length === 0 ? (
                    <Empty className={styles.skillEmpty} description="当前工作区暂无可用内置工具" />
                ) : (
                    items.map((item) => (
                        <div className={styles.pluginRow} key={item.key}>
                            <span className={styles.itemIcon}>
                                <Plug size={18} strokeWidth={1.8} />
                            </span>
                            <span className={styles.pluginCopy}>
                                <span className={styles.itemTitle}>{item.label}</span>
                                {item.description ? (
                                    <span className={styles.pluginDescription}>{item.description}</span>
                                ) : null}
                            </span>
                            <Switch
                                aria-label={`${item.enabled ? "停用" : "启用"}${item.label}`}
                                onChange={() => onToggle(item.key)}
                                size="small"
                                value={item.enabled}
                            />
                        </div>
                    ))
                )}

                <div className={styles.pluginFooter}>
                    <Button className={styles.pluginFooterRow} onClick={onManage} type="button" variant="text">
                        管理 AI 工具
                        <ArrowUpRight size={14} strokeWidth={1.8} />
                    </Button>
                </div>
            </div>
        </div>
    );
}
