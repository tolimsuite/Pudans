"use client";

import { useMemo } from "react";

import { useQuery } from "@tanstack/react-query";

import { listCatalogEntries } from "../../composables/_dans";

const EXPLORE_CATEGORY_QUERY_KEY = ["dans", "creation", "explore-categories"] as const;

// 模板与活动共用平台探索分类选项，避免各表单重复过滤与排序。
export function useExploreCategoryOptions() {
    const query = useQuery({
        queryFn: () => listCatalogEntries("explore_category"),
        queryKey: EXPLORE_CATEGORY_QUERY_KEY,
    });
    const options = useMemo(
        () =>
            (query.data ?? [])
                .filter((entry) => Boolean(entry.entryKey) && entry.enabled !== false)
                .sort((left, right) => {
                    const order =
                        (left.sortOrder ?? Number.MAX_SAFE_INTEGER) - (right.sortOrder ?? Number.MAX_SAFE_INTEGER);

                    if (order !== 0) {
                        return order;
                    }

                    return (left.label ?? left.entryKey ?? "").localeCompare(
                        right.label ?? right.entryKey ?? "",
                        "zh-CN",
                    );
                })
                .map((entry) => ({
                    label: entry.label ?? entry.entryKey ?? "未命名分类",
                    value: entry.entryKey ?? "",
                })),
        [query.data],
    );

    return {
        error: query.error,
        isPending: query.isPending,
        options,
        refetch: query.refetch,
    };
}
