type ShowcaseCardIdentity = {
    key: string;
    status: string;
    taskId?: string;
};

type ShowcaseCardGroup<TCard> = {
    cards: readonly TCard[];
    key: string;
    taskId?: string;
};

type MutableShowcaseCardGroup<TCard> = {
    cards: TCard[];
    key: string;
    taskId?: string;
};

export function groupCompletedShowcaseCards<TCard extends ShowcaseCardIdentity>(
    cards: readonly TCard[],
): readonly ShowcaseCardGroup<TCard>[] {
    const groups: MutableShowcaseCardGroup<TCard>[] = [];
    const taskGroups = new Map<string, MutableShowcaseCardGroup<TCard>>();

    for (const card of cards) {
        const taskId = card.status === "completed" ? card.taskId?.trim() : undefined;

        if (!taskId) {
            groups.push({ cards: [card], key: card.key });
            continue;
        }

        const existing = taskGroups.get(taskId);

        if (existing) {
            existing.cards.push(card);
            continue;
        }

        const group = { cards: [card], key: taskId, taskId };

        taskGroups.set(taskId, group);
        groups.push(group);
    }

    return groups;
}

export function showcaseCardIndex<TCard extends { key: string }>(cards: readonly TCard[], activeKey: string): number {
    const index = cards.findIndex((card) => card.key === activeKey);

    return index >= 0 ? index : 0;
}
