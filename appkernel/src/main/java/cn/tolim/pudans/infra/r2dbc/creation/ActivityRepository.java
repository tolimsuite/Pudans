package cn.tolim.pudans.infra.r2dbc.creation;

import cn.tolim.pudans.contract.creation.Activity;
import cn.tolim.pudans.contract.creation.CreationValues;
import io.r2dbc.spi.Row;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Mono;

@Repository
@RequiredArgsConstructor
public class ActivityRepository {
    // 活动写入集中在此，新增字段必须同步调整列与占位符。
    private static final String INSERT_SQL = """
            INSERT INTO activities (
                id, owner_id, workspace_id, title, description, category_key, rules, prizes,
                cover_asset_id, template_id, status, visibility, official, starts_at,
                ends_at, created_at, updated_at)
            VALUES (
                :id, :ownerId, :workspaceId, :title, :description, :categoryKey, :rules, :prizes,
                CAST(:coverAssetId AS uuid), CAST(:templateId AS uuid), :status,
                :visibility, :official, CAST(:startsAt AS timestamptz),
                CAST(:endsAt AS timestamptz), :createdAt, :updatedAt)
            RETURNING id, owner_id, workspace_id, title, description, category_key, rules, prizes,
                cover_asset_id, template_id, status, visibility, official, starts_at,
                ends_at, created_at, updated_at
            """;

    private static final String FIND_SQL = """
            SELECT id, owner_id, workspace_id, title, description, category_key, rules, prizes,
                cover_asset_id, template_id, status, visibility, official, starts_at,
                ends_at, created_at, updated_at
            FROM activities
            WHERE id = :id
            """;

    private static final String FEED_SQL = """
            SELECT id, owner_id, workspace_id, title, description, category_key, rules, prizes,
                cover_asset_id, template_id, status, visibility, official, starts_at,
                ends_at, created_at, updated_at
            FROM activities
            WHERE status = :publishedStatus
                AND visibility = :publicVisibility
                AND official = TRUE
                AND (CAST(:q AS varchar) IS NULL
                    OR COALESCE(title, '') ILIKE :q ESCAPE '!'
                    OR COALESCE(description, '') ILIKE :q ESCAPE '!'
                    OR COALESCE(prizes, '') ILIKE :q ESCAPE '!')
                AND (CAST(:categoryKey AS varchar) IS NULL OR category_key = :categoryKey)
                AND (CAST(:cursorTime AS timestamptz) IS NULL
                    OR (COALESCE(starts_at, created_at), id) <
                        (CAST(:cursorTime AS timestamptz), CAST(:cursorId AS uuid)))
            ORDER BY COALESCE(starts_at, created_at) DESC, id DESC
            LIMIT :fetchLimit
            """;

    private static final String UPDATE_CONTENT_SQL = """
            UPDATE activities
               SET title = :title,
                   description = :description,
                   category_key = :categoryKey,
                   rules = :rules,
                   prizes = :prizes,
                   cover_asset_id = CAST(:coverAssetId AS uuid),
                   template_id = CAST(:templateId AS uuid),
                   official = :official,
                   starts_at = CAST(:startsAt AS timestamptz),
                   ends_at = CAST(:endsAt AS timestamptz),
                   updated_at = :updatedAt
             WHERE id = :id
              AND status NOT IN (:publishedStatus, :approvedStatus, :archivedStatus)
            RETURNING id, owner_id, workspace_id, title, description, category_key, rules, prizes,
                cover_asset_id, template_id, status, visibility, official, starts_at,
                ends_at, created_at, updated_at
            """;

    private static final String UPDATE_STATUS_SQL = """
            UPDATE activities
               SET status = :status,
                   visibility = :visibility,
                   updated_at = :updatedAt
             WHERE id = :id
               AND status = :expectedStatus
            RETURNING id, owner_id, workspace_id, title, description, category_key, rules, prizes,
                cover_asset_id, template_id, status, visibility, official, starts_at,
                ends_at, created_at, updated_at
            """;

    private static final String ALL_SQL = """
            SELECT id, owner_id, workspace_id, title, description, category_key, rules, prizes,
                cover_asset_id, template_id, status, visibility, official, starts_at,
                ends_at, created_at, updated_at
            FROM activities
            WHERE (CAST(:q AS varchar) IS NULL
                    OR COALESCE(title, '') ILIKE :q ESCAPE '!'
                    OR COALESCE(description, '') ILIKE :q ESCAPE '!'
                    OR COALESCE(prizes, '') ILIKE :q ESCAPE '!')
                AND (CAST(:categoryKey AS varchar) IS NULL OR category_key = :categoryKey)
                AND (CAST(:status AS varchar) IS NULL OR status = :status)
                AND (CAST(:cursorTime AS timestamptz) IS NULL
                    OR (updated_at, id) < (CAST(:cursorTime AS timestamptz), CAST(:cursorId AS uuid)))
            ORDER BY updated_at DESC, id DESC
            LIMIT :fetchLimit
            """;

    private final DatabaseClient databaseClient;

    // 新建活动以提交后的整行返回，调用方可直接刷新列表。
    public Mono<Activity> insert(Activity activity) {
        var spec = databaseClient
                .sql(INSERT_SQL)
                .bind("id", activity.id())
                .bind("ownerId", activity.ownerId())
                .bind("workspaceId", activity.workspaceId())
                .bind("title", activity.title());
        spec = bindNullable(spec, "description", activity.description(), String.class);
        spec = bindNullable(spec, "categoryKey", activity.categoryKey(), String.class);
        spec = bindNullable(spec, "rules", activity.rules(), String.class);
        spec = bindNullable(spec, "prizes", activity.prizes(), String.class);
        spec = bindNullable(spec, "coverAssetId", activity.coverAssetId(), UUID.class);
        spec = bindNullable(spec, "templateId", activity.templateId(), UUID.class);
        spec = spec.bind("status", activity.status())
                .bind("visibility", activity.visibility())
                .bind("official", activity.official());
        spec = bindNullable(
                spec, "startsAt", CreationRows.offset(activity.startsAt()), OffsetDateTime.class);
        spec = bindNullable(
                spec, "endsAt", CreationRows.offset(activity.endsAt()), OffsetDateTime.class);
        return spec.bind("createdAt", CreationRows.offset(activity.createdAt()))
                .bind("updatedAt", CreationRows.offset(activity.updatedAt()))
                .map((row, metadata) -> map(row))
                .one();
    }

    // 内容更新不触碰状态，审核与上下架由独立操作控制。
    public Mono<Activity> updateContent(Activity activity, Instant updatedAt) {
        var spec = databaseClient
                .sql(UPDATE_CONTENT_SQL)
                .bind("id", activity.id())
                .bind("title", activity.title());
        spec = bindNullable(spec, "description", activity.description(), String.class);
        spec = bindNullable(spec, "categoryKey", activity.categoryKey(), String.class);
        spec = bindNullable(spec, "rules", activity.rules(), String.class);
        spec = bindNullable(spec, "prizes", activity.prizes(), String.class);
        spec = bindNullable(spec, "coverAssetId", activity.coverAssetId(), UUID.class);
        spec = bindNullable(spec, "templateId", activity.templateId(), UUID.class);
        spec = spec.bind("official", activity.official())
                .bind("publishedStatus", CreationValues.CONTENT_STATUS_PUBLISHED)
                .bind("approvedStatus", CreationValues.CONTENT_STATUS_APPROVED)
                .bind("archivedStatus", CreationValues.CONTENT_STATUS_ARCHIVED);
        spec = bindNullable(
                spec, "startsAt", CreationRows.offset(activity.startsAt()), OffsetDateTime.class);
        spec = bindNullable(
                spec, "endsAt", CreationRows.offset(activity.endsAt()), OffsetDateTime.class);
        return spec.bind("updatedAt", CreationRows.offset(updatedAt))
                .map((row, metadata) -> map(row))
                .one();
    }

    public Mono<Activity> findById(UUID id) {
        return databaseClient
                .sql(FIND_SQL)
                .bind("id", id)
                .map((row, metadata) -> map(row))
                .one();
    }

    // 公开活动流只取已发布记录，游标避免深分页。
    public Mono<List<Activity>> feed(
            String q, String categoryKey, CreationCursor.Position cursor, int fetchLimit) {
        var spec = databaseClient
                .sql(FEED_SQL)
                .bind("publishedStatus", CreationValues.CONTENT_STATUS_PUBLISHED)
                .bind("publicVisibility", CreationValues.VISIBILITY_PUBLIC);
        if (CreationRows.likePattern(q) == null) {
            spec = spec.bindNull("q", String.class);
        } else {
            spec = spec.bind("q", CreationRows.likePattern(q));
        }
        if (categoryKey == null) {
            spec = spec.bindNull("categoryKey", String.class);
        } else {
            spec = spec.bind("categoryKey", categoryKey);
        }
        if (cursor == null) {
            spec = spec.bindNull("cursorTime", OffsetDateTime.class).bindNull("cursorId", UUID.class);
        } else {
            spec = spec.bind("cursorTime", CreationRows.offset(cursor.sortTime()))
                    .bind("cursorId", cursor.id());
        }
        return spec.bind("fetchLimit", fetchLimit)
                .map((row, metadata) -> map(row))
                .all()
                .collectList();
    }

    public Mono<Activity> updateStatus(
            UUID id, String expectedStatus, String status, String visibility, Instant updatedAt) {
        return databaseClient
                .sql(UPDATE_STATUS_SQL)
                .bind("id", id)
                .bind("expectedStatus", expectedStatus)
                .bind("status", status)
                .bind("visibility", visibility)
                .bind("updatedAt", CreationRows.offset(updatedAt))
                .map((row, metadata) -> map(row))
                .one();
    }

    // 管理端全量视图不做状态过滤，便于审计历史。
    public Mono<List<Activity>> allFeed(
            String q,
            String categoryKey,
            String status,
            CreationCursor.Position cursor,
            int fetchLimit) {
        var spec = databaseClient.sql(ALL_SQL);
        var pattern = CreationRows.likePattern(q);
        spec = pattern == null ? spec.bindNull("q", String.class) : spec.bind("q", pattern);
        spec = categoryKey == null
                ? spec.bindNull("categoryKey", String.class)
                : spec.bind("categoryKey", categoryKey);
        spec = status == null
                ? spec.bindNull("status", String.class)
                : spec.bind("status", status);
        if (cursor == null) {
            spec = spec.bindNull("cursorTime", OffsetDateTime.class).bindNull("cursorId", UUID.class);
        } else {
            spec = spec.bind("cursorTime", CreationRows.offset(cursor.sortTime()))
                    .bind("cursorId", cursor.id());
        }
        return spec.bind("fetchLimit", fetchLimit)
                .map((row, metadata) -> map(row))
                .all()
                .collectList();
    }

    // 行映射集中处理可空字段，保持与写入列顺序一致。
    private static Activity map(Row row) {
        return new Activity(
                CreationRows.uuid(row, "id"),
                row.get("owner_id", String.class),
                row.get("workspace_id", String.class),
                row.get("title", String.class),
                row.get("description", String.class),
                row.get("category_key", String.class),
                row.get("rules", String.class),
                CreationRows.uuid(row, "cover_asset_id"),
                CreationRows.uuid(row, "template_id"),
                row.get("status", String.class),
                row.get("visibility", String.class),
                Boolean.TRUE.equals(row.get("official", Boolean.class)),
                CreationRows.instant(row, "starts_at"),
                CreationRows.instant(row, "ends_at"),
                CreationRows.instant(row, "created_at"),
                CreationRows.instant(row, "updated_at"),
                row.get("prizes", String.class),
                null);
    }

    // 统一绑定可空参数，避免 R2DBC 对 null 的类型推断失败。
    private static DatabaseClient.GenericExecuteSpec bindNullable(
            DatabaseClient.GenericExecuteSpec spec, String name, Object value, Class<?> type) {
        return value == null ? spec.bindNull(name, type) : spec.bind(name, value);
    }
}
