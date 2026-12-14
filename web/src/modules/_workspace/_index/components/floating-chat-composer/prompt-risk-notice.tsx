"use client";

import { Button, Tag } from "tdesign-react";

import { PROMPT_RISK_CATEGORY_LABELS, type PromptRiskCheckResult } from "../../composables/_prompt-risk";
import styles from "../../styles/floating-chat-composer.module.css";

type PromptRiskNoticeProps = {
    onContinue: () => void;
    onEdit: () => void;
    result: PromptRiskCheckResult;
};

export function PromptRiskNotice({ onContinue, onEdit, result }: PromptRiskNoticeProps) {
    const categories = result.categories.map((category) => ({
        key: category,
        label: PROMPT_RISK_CATEGORY_LABELS[category] ?? category,
    }));
    const spans = result.spans.slice(0, 4);

    return (
        <section aria-live="polite" className={styles.promptRiskNotice} role="status">
            <div className={styles.promptRiskHeader}>
                <span className={styles.promptRiskTitle}>提示词风险预检</span>
                <span className={styles.promptRiskHint}>
                    该提示词可能被官方图片/视频服务拒绝，但不代表平台禁止。官方 API 是最终判定方。
                </span>
            </div>
            {categories.length > 0 ? (
                <div className={styles.promptRiskCategories}>
                    {categories.map((category) => (
                        <Tag key={category.key} size="small" theme="warning" variant="light">
                            {category.label}
                        </Tag>
                    ))}
                </div>
            ) : null}
            {spans.length > 0 ? (
                <div className={styles.promptRiskSpans}>
                    <span>命中片段：</span>
                    {spans.map((span) => (
                        <mark className={styles.promptRiskSpan} key={`${span.ruleId}-${span.start}-${span.end}`}>
                            {span.text}
                        </mark>
                    ))}
                </div>
            ) : null}
            {result.reasons.length > 0 ? <p className={styles.promptRiskReason}>{result.reasons.join("；")}</p> : null}
            <div className={styles.promptRiskActions}>
                <Button onClick={onEdit} size="small" variant="text">
                    修改提示词
                </Button>
                <Button onClick={onContinue} size="small" theme="primary" variant="outline">
                    继续生成
                </Button>
            </div>
        </section>
    );
}
