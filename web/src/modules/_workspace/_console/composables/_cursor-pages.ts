export function flattenCursorPages<T extends { id?: string }>(pages: readonly { items?: T[] }[]): T[] {
    const unique = new Map<string, T>();

    for (const page of pages) {
        for (const item of page.items ?? []) {
            if (item.id && !unique.has(item.id)) {
                unique.set(item.id, item);
            }
        }
    }

    return [...unique.values()];
}
