export type WorkDetailCounterSource = {
    liked?: boolean | null;
    likeCount?: number | null;
    viewCount?: number | null;
};

export type WorkDetailCounters = {
    liked: boolean;
    likeCount: number;
    viewCount: number;
};

export function resolveWorkDetailCounters(
    detail: WorkDetailCounterSource | undefined,
    item: WorkDetailCounterSource,
): WorkDetailCounters {
    return {
        liked: detail?.liked ?? item.liked ?? false,
        likeCount: detail?.likeCount ?? item.likeCount ?? 0,
        viewCount: detail?.viewCount ?? item.viewCount ?? 0,
    };
}
