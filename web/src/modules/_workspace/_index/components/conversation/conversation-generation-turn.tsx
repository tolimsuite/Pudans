"use client";

import Link from "next/link";

import type { GenerationTaskSummary } from "@pudans-dev/api-client";
import { LoaderCircle, Sparkles } from "lucide-react";
import { Avatar, Tag } from "tdesign-react";

import {
    generationTaskErrorMessage,
    generationTaskStatusLabel,
    generationTaskStatusTheme,
} from "@/modules/_workspace/_console/modules/dans/creation-tasks/composables/_task-status";
import { indexGenerationHref } from "@/routes/(_workspace)/(_index)/paths";

import { CreateGenerationTiles } from "../../modules/create/components/create-generation-results";
import { isActiveGenerationTask } from "../../modules/create/composables/_generation";
import { ConversationErrorNotice } from "./conversation-error-notice";
import styles from "./conversation.module.css";

type ConversationGenerationTurnProps = {
    task: GenerationTaskSummary;
};

export function ConversationGenerationTurn({ task }: ConversationGenerationTurnProps) {
    const succeeded = task.status === "succeeded";
    const active = isActiveGenerationTask(task);
    const errorMessage =
        task.errorCode || task.errorMessage ? generationTaskErrorMessage(task.errorCode, task.errorMessage) : undefined;

    return (
        <article className={styles.generationTurn}>
            <div className={styles.generationPrompt}>{task.prompt?.trim() || "未填写生成提示"}</div>
            <div className={styles.generationCard}>
                <div className={styles.generationHeader}>
                    <span className={styles.generationHeading}>
                        <Avatar
                            className={styles.assistantAvatar}
                            icon={<Sparkles size={16} />}
                            shape="circle"
                            size="small"
                        />
                        {succeeded ? "生成结果" : "生成任务"}
                    </span>
                    <Tag size="small" theme={generationTaskStatusTheme(task.status)} variant="light">
                        {generationTaskStatusLabel(task.status)}
                    </Tag>
                </div>
                <p className={styles.generationMeta}>任务 {task.id}</p>
                {errorMessage ? <ConversationErrorNotice>{errorMessage}</ConversationErrorNotice> : null}
                {succeeded && task.id ? (
                    <div className={styles.generationResult}>
                        <CreateGenerationTiles tasks={[task]} />
                    </div>
                ) : active ? (
                    <div className={styles.generationRunning}>
                        <LoaderCircle aria-hidden size={16} />
                        <span>正在生成，结果返回后会自动显示。</span>
                    </div>
                ) : null}
                {task.id ? (
                    <Link className={styles.generationLink} href={indexGenerationHref(task.id)}>
                        查看生成详情
                    </Link>
                ) : null}
            </div>
        </article>
    );
}
