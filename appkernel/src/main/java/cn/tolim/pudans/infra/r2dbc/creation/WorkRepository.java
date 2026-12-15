package cn.tolim.pudans.infra.r2dbc.creation;

import cn.tolim.pudans.contract.creation.CreationValues;
import cn.tolim.pudans.contract.creation.Work;
import io.r2dbc.spi.Row;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Mono;

@Repository
@RequiredArgsConstructor
public class WorkRepository {

    private static final String INSERT_SQL = """
            INSERT INTO works (
                id, owner_id, workspace_id, title, description, category_key, cover_asset_id,
                primary_asset_id, template_id, activity_id, remixed_from_work_id,
                tags_jsonb, metadata_jsonb, status, visibility, view_count,
                like_count, favorite_count, share_count, remix_count, published_at,
                created_at, updated_at)
            VALUES (
                :id, :ownerId, :workspaceId, :title, :description,
                :categoryKey,
                CAST(:coverAssetId AS uuid), CAST(:primaryAssetId AS uuid),
                CAST(:templateId AS uuid), CAST(:activityId AS uuid),
                CAST(:remixedFromWorkId AS uuid), CAST(:tags AS jsonb),
                CAST(:metadata AS jsonb), :status, :visibility, :viewCount,
                :likeCount, :favoriteCount, :shareCount, :remixCount,
                CAST(:publishedAt AS timestamptz), :createdAt, :updatedAt)
            RETURNING id, owner_id, workspace_id, title, description, category_key, cover_asset_id,
                primary_asset_id, template_id, activity_id, remixed_from_work_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, view_count,
                like_count, favorite_count, share_count, remix_count, published_at,
                created_at, updated_at
            """;

    private static final String FIND_SQL = """
            SELECT id, owner_id, workspace_id, title, description, category_key, cover_asset_id,
                primary_asset_id, template_id, activity_id, remixed_from_work_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, view_count,
                like_count, favorite_count, share_count, remix_count, published_at,
                created_at, updated_at
            FROM works
            WHERE id = :id
                AND deleted_at IS NULL
            """;

    private static final String FIND_BY_PRIMARY_ASSET_SQL = """
            SELECT id, owner_id, workspace_id, title, description, category_key, cover_asset_id,
                primary_asset_id, template_id, activity_id, remixed_from_work_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, view_count,
                like_count, favorite_count, share_count, remix_count, published_at,
                created_at, updated_at
            FROM works
            WHERE primary_asset_id = :primaryAssetId
                AND owner_id = :ownerId
                AND workspace_id = :workspaceId
                AND deleted_at IS NULL
            ORDER BY created_at DESC, id DESC
            LIMIT 1
            """;

    private static final String UPDATE_STATUS_SQL = """
            UPDATE works
               SET status = :status,
                   visibility = :visibility,
                   published_at = CAST(:publishedAt AS timestamptz),
                   unpublished_at = CASE
                       WHEN :status = :publishedStatus THEN NULL
                       WHEN status = :publishedStatus
                         AND :status = :approvedStatus
                         AND :visibility = :privateVisibility THEN :updatedAt
                       ELSE unpublished_at
                   END,
                   updated_at = :updatedAt
             WHERE id = :id
               AND deleted_at IS NULL
            RETURNING id, owner_id, workspace_id, title, description, category_key, cover_asset_id,
                primary_asset_id, template_id, activity_id, remixed_from_work_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, view_count,
                like_count, favorite_count, share_count, remix_count, published_at,
                created_at, updated_at
            """;

    private static final String UPDATE_TITLE_SQL = """
            UPDATE works
               SET title = :title,
                   updated_at = :updatedAt
             WHERE id = :id
               AND deleted_at IS NULL
            RETURNING id, owner_id, workspace_id, title, description, category_key, cover_asset_id,
                primary_asset_id, template_id, activity_id, remixed_from_work_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, view_count,
                like_count, favorite_count, share_count, remix_count, published_at,
                created_at, updated_at
            """;

    private static final String UPDATE_CATEGORY_SQL = """
            UPDATE works
               SET category_key = :categoryKey,
                   updated_at = :updatedAt
             WHERE id = :id
               AND deleted_at IS NULL
            RETURNING id, owner_id, workspace_id, title, description, category_key, cover_asset_id,
                primary_asset_id, template_id, activity_id, remixed_from_work_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, view_count,
                like_count, favorite_count, share_count, remix_count, published_at,
                created_at, updated_at
            """;

    private static final String UPDATE_TEMPLATE_SQL = """
            UPDATE works
               SET template_id = COALESCE(CAST(:templateId AS uuid), template_id),
                   updated_at = :updatedAt
             WHERE id = :id
               AND deleted_at IS NULL
               AND (template_id IS NULL OR template_id = CAST(:templateId AS uuid))
            RETURNING id, owner_id, workspace_id, title, description, category_key, cover_asset_id,
                primary_asset_id, template_id, activity_id, remixed_from_work_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, view_count,
                like_count, favorite_count, share_count, remix_count, published_at,
                created_at, updated_at
            """;

    private static final String ALL_SQL = """
            SELECT id, owner_id, workspace_id, title, description, category_key, cover_asset_id,
                primary_asset_id, template_id, activity_id, remixed_from_work_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, view_count,
                like_count, favorite_count, share_count, remix_count, published_at,
                created_at, updated_at
            FROM works
            WHERE deleted_at IS NULL
                AND (CAST(:q AS varchar) IS NULL
                    OR COALESCE(title, '') ILIKE :q ESCAPE '!'
                    OR COALESCE(description, '') ILIKE :q ESCAPE '!')
                AND (CAST(:templateId AS uuid) IS NULL OR template_id = :templateId)
                AND (CAST(:activityId AS uuid) IS NULL
                    OR EXISTS (
                        SELECT 1
                        FROM activity_submissions submission
                        WHERE submission.work_id = works.id
                            AND submission.activity_id = :activityId
                            AND submission.status = :approvedSubmissionStatus))
                AND (CAST(:creator AS varchar) IS NULL OR owner_id = :creator)
                AND (CAST(:categoryKey AS varchar) IS NULL OR category_key = :categoryKey)
                AND (CAST(:cursorTime AS timestamptz) IS NULL
                    OR (updated_at, id) < (CAST(:cursorTime AS timestamptz), CAST(:cursorId AS uuid)))
            ORDER BY updated_at DESC, id DESC
            LIMIT :fetchLimit
            """;

    private static final String OWNED_PUBLISHED_SQL = """
            SELECT id, owner_id, workspace_id, title, description, category_key, cover_asset_id,
                primary_asset_id, template_id, activity_id, remixed_from_work_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, view_count,
                like_count, favorite_count, share_count, remix_count, published_at,
                created_at, updated_at
            FROM works
            WHERE deleted_at IS NULL
                AND owner_id = :ownerId
                AND workspace_id = :workspaceId
                AND status = :publishedStatus
                AND visibility = :publicVisibility
                AND published_at IS NOT NULL
                AND (CAST(:q AS varchar) IS NULL
                    OR COALESCE(title, '') ILIKE :q ESCAPE '!'
                    OR COALESCE(description, '') ILIKE :q ESCAPE '!')
                AND (CAST(:cursorTime AS timestamptz) IS NULL
                    OR (published_at, id) <
                       (CAST(:cursorTime AS timestamptz), CAST(:cursorId AS uuid)))
            ORDER BY published_at DESC, id DESC
            LIMIT :fetchLimit
            """;

    private static final String PUBLIC_BY_ACTIVITY_SQL = """
            SELECT w.id, w.owner_id, w.workspace_id, w.title, w.description, w.category_key,
                w.cover_asset_id, w.primary_asset_id, w.template_id, w.activity_id,
                w.remixed_from_work_id,
                w.tags_jsonb::text AS tags_json, w.metadata_jsonb::text AS metadata_json,
                w.status, w.visibility, w.view_count,
                w.like_count, w.favorite_count, w.share_count, w.remix_count, w.published_at,
                w.created_at, w.updated_at
            FROM works w
            JOIN activity_submissions s
              ON s.work_id = w.id
             AND s.activity_id = :activityId
             AND s.status = :approvedStatus
             AND s.owner_id = w.owner_id
             AND s.workspace_id = w.workspace_id
            WHERE w.deleted_at IS NULL
              AND w.status = :publishedStatus
              AND w.visibility = :publicVisibility
              AND w.published_at IS NOT NULL
              AND (CAST(:cursorTime AS timestamptz) IS NULL
                OR (w.published_at, w.id) <
                   (CAST(:cursorTime AS timestamptz), CAST(:cursorId AS uuid)))
            ORDER BY w.published_at DESC, w.id DESC
            LIMIT :fetchLimit
            """;

    private static final String RELATED_SQL = """
            SELECT id, owner_id, workspace_id, title, description, category_key, cover_asset_id,
                primary_asset_id, template_id, activity_id, remixed_from_work_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, view_count,
                like_count, favorite_count, share_count, remix_count, published_at,
                created_at, updated_at
            FROM works
            WHERE deleted_at IS NULL
                AND id <> :sourceId
                AND status = :publishedStatus
                AND visibility = :publicVisibility
                AND published_at IS NOT NULL
                AND (
                    owner_id = :ownerId
                    OR (CAST(:templateId AS uuid) IS NOT NULL AND template_id = :templateId)
                    OR EXISTS (
                        SELECT 1
                        FROM activity_submissions source_submission
                        JOIN activity_submissions related_submission
                          ON related_submission.activity_id = source_submission.activity_id
                        WHERE source_submission.work_id = :sourceId
                            AND source_submission.status = :approvedSubmissionStatus
                            AND related_submission.work_id = works.id
                            AND related_submission.status = :approvedSubmissionStatus)
                )
            ORDER BY published_at DESC, id DESC
            LIMIT :fetchLimit
            """;

    private static final String SOFT_DELETE_SQL = """
            UPDATE works
               SET status = :archivedStatus,
                   visibility = :privateVisibility,
                   published_at = NULL,
                   deleted_at = :deletedAt,
                   updated_at = :deletedAt
             WHERE id = :id
               AND deleted_at IS NULL
            RETURNING id
            """;

    private final DatabaseClient databaseClient;

    // 作品行的主资产与作者信息由调用方补齐后一次写入。
    public Mono<Work> insert(Work work) {
        var spec = databaseClient
                .sql(INSERT_SQL)
                .bind("id", work.id())
                .bind("ownerId", work.ownerId())
                .bind("workspaceId", work.workspaceId())
                .bind("title", work.title());
        spec = bindNullable(spec, "description", work.description(), String.class);
        spec = bindNullable(spec, "categoryKey", work.categoryKey(), String.class);
        spec = bindNullable(spec, "coverAssetId", work.coverAssetId(), UUID.class);
        spec = bindNullable(spec, "primaryAssetId", work.primaryAssetId(), UUID.class);
        spec = bindNullable(spec, "templateId", work.templateId(), UUID.class);
        spec = bindNullable(spec, "activityId", work.activityId(), UUID.class);
        spec = bindNullable(spec, "remixedFromWorkId", work.remixedFromWorkId(), UUID.class);
        spec = spec.bind("tags", CreationRows.jsonList(work.tags()));
        spec = spec.bind("metadata", CreationRows.jsonObject(work.metadata()));
        spec = spec.bind("status", work.status())
                .bind("visibility", work.visibility())
                .bind("viewCount", work.viewCount())
                .bind("likeCount", work.likeCount())
                .bind("favoriteCount", work.favoriteCount())
                .bind("shareCount", work.shareCount())
                .bind("remixCount", work.remixCount());
        spec = bindNullable(spec, "publishedAt", CreationRows.offset(work.publishedAt()), OffsetDateTime.class);
        spec = spec.bind("createdAt", CreationRows.offset(work.createdAt()))
                .bind("updatedAt", CreationRows.offset(work.updatedAt()));
        return spec.map((row, metadata) -> map(row)).one();
    }

    public Mono<Work> findById(UUID id) {
        return databaseClient
                .sql(FIND_SQL)
                .bind("id", id)
                .map((row, metadata) -> map(row))
                .one();
    }

    // 同一结果资产在归属范围内只取最新作品，供重复发布幂等判断。
    public Mono<Work> findByPrimaryAssetId(
            UUID primaryAssetId, String ownerId, String workspaceId) {
        return databaseClient
                .sql(FIND_BY_PRIMARY_ASSET_SQL)
                .bind("primaryAssetId", primaryAssetId)
                .bind("ownerId", ownerId)
                .bind("workspaceId", workspaceId)
                .map((row, metadata) -> map(row))
                .one();
    }

    // 发布与下架共用同一状态入口，时间戳由调用方给出。
    public Mono<Work> updateStatus(
            UUID id, String status, String visibility, Instant publishedAt, Instant updatedAt) {
        var spec = databaseClient
                .sql(UPDATE_STATUS_SQL)
                .bind("id", id)
                .bind("status", status)
                .bind("visibility", visibility)
                .bind("publishedStatus", CreationValues.CONTENT_STATUS_PUBLISHED)
                .bind("approvedStatus", CreationValues.CONTENT_STATUS_APPROVED)
                .bind("privateVisibility", CreationValues.VISIBILITY_PRIVATE);
        spec = bindNullable(
                spec, "publishedAt", CreationRows.offset(publishedAt), OffsetDateTime.class);
        return spec.bind("updatedAt", CreationRows.offset(updatedAt))
                .map((row, metadata) -> map(row))
                .one();
    }

    // 发布已有作品时补齐模板归因，已有不同归因不会被覆盖。
    public Mono<Work> updateTemplate(UUID id, UUID templateId, Instant updatedAt) {
        return databaseClient
                .sql(UPDATE_TEMPLATE_SQL)
                .bind("id", id)
                .bind("templateId", templateId)
                .bind("updatedAt", CreationRows.offset(updatedAt))
                .map((row, metadata) -> map(row))
                .one();
    }

    // 分类调整不改变作品状态与发布时间。
    public Mono<Work> updateTitle(UUID id, String title, Instant updatedAt) {
        return databaseClient
                .sql(UPDATE_TITLE_SQL)
                .bind("id", id)
                .bind("title", title)
                .bind("updatedAt", CreationRows.offset(updatedAt))
                .map((row, metadata) -> map(row))
                .one();
    }

    public Mono<Work> updateCategory(UUID id, String categoryKey, Instant updatedAt) {
        return databaseClient
                .sql(UPDATE_CATEGORY_SQL)
                .bind("id", id)
                .bind("categoryKey", categoryKey)
                .bind("updatedAt", CreationRows.offset(updatedAt))
                .map((row, metadata) -> map(row))
                .one();
    }

    // 管理端列表含未发布与已下架作品，用于运营巡检。
    public Mono<List<Work>> allFeed(
            String q,
            UUID templateId,
            UUID activityId,
            String creator,
            String categoryKey,
            CreationCursor.Position cursor,
            int fetchLimit) {
        var spec = databaseClient.sql(ALL_SQL);
        spec = bindNullable(spec, "q", CreationRows.likePattern(q), String.class);
        spec = bindNullable(spec, "templateId", templateId, UUID.class);
        spec = bindNullable(spec, "activityId", activityId, UUID.class);
        spec = spec.bind("approvedSubmissionStatus", CreationValues.SUBMISSION_STATUS_APPROVED);
        spec = bindNullable(
                spec, "creator", StringUtils.hasText(creator) ? creator.trim() : null, String.class);
        spec = bindNullable(spec, "categoryKey", categoryKey, String.class);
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

    // 个人候选只返回本人空间内已发布的公开作品。
    public Mono<List<Work>> ownedPublishedFeed(
            String ownerId,
            String workspaceId,
            CreationCursor.Position cursor,
            int fetchLimit) {
        return ownedPublishedFeed(ownerId, workspaceId, null, cursor, fetchLimit);
    }

    public Mono<List<Work>> ownedPublishedFeed(
            String ownerId,
            String workspaceId,
            String q,
            CreationCursor.Position cursor,
            int fetchLimit) {
        var spec = databaseClient
                .sql(OWNED_PUBLISHED_SQL)
                .bind("ownerId", ownerId)
                .bind("workspaceId", workspaceId)
                .bind("publishedStatus", CreationValues.CONTENT_STATUS_PUBLISHED)
                .bind("publicVisibility", CreationValues.VISIBILITY_PUBLIC);
        spec = bindNullable(spec, "q", CreationRows.likePattern(q), String.class);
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

    // 活动页只返回已发布且公开的作品。
    public Mono<List<Work>> publicByActivity(
            UUID activityId, CreationCursor.Position cursor, int fetchLimit) {
        var spec = databaseClient
                .sql(PUBLIC_BY_ACTIVITY_SQL)
                .bind("activityId", activityId)
                .bind("approvedStatus", CreationValues.SUBMISSION_STATUS_APPROVED)
                .bind("publishedStatus", CreationValues.CONTENT_STATUS_PUBLISHED)
                .bind("publicVisibility", CreationValues.VISIBILITY_PUBLIC);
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

    public Mono<List<Work>> related(Work source, int fetchLimit) {
        var spec = databaseClient
                .sql(RELATED_SQL)
                .bind("sourceId", source.id())
                .bind("ownerId", source.ownerId())
                .bind("publishedStatus", CreationValues.CONTENT_STATUS_PUBLISHED)
                .bind("publicVisibility", CreationValues.VISIBILITY_PUBLIC)
                .bind("approvedSubmissionStatus", CreationValues.SUBMISSION_STATUS_APPROVED);
        spec = bindNullable(spec, "templateId", source.templateId(), UUID.class);
        return spec.bind("fetchLimit", fetchLimit)
                .map((row, metadata) -> map(row))
                .all()
                .collectList();
    }

    // 软删保留作品行，互动与统计仍可追溯。
    public Mono<Boolean> softDelete(UUID id, Instant deletedAt) {
        return databaseClient
                .sql(SOFT_DELETE_SQL)
                .bind("id", id)
                .bind("archivedStatus", CreationValues.CONTENT_STATUS_ARCHIVED)
                .bind("privateVisibility", CreationValues.VISIBILITY_PRIVATE)
                .bind("deletedAt", CreationRows.offset(deletedAt))
                .map((row, metadata) -> true)
                .one()
                .defaultIfEmpty(false);
    }

    // 行映射集中处理可空字段，保持与查询列一致。
    private static Work map(Row row) {
        return new Work(
                CreationRows.uuid(row, "id"),
                row.get("owner_id", String.class),
                row.get("workspace_id", String.class),
                row.get("title", String.class),
                row.get("description", String.class),
                row.get("category_key", String.class),
                CreationRows.uuid(row, "cover_asset_id"),
                CreationRows.uuid(row, "primary_asset_id"),
                CreationRows.uuid(row, "template_id"),
                CreationRows.uuid(row, "activity_id"),
                CreationRows.uuid(row, "remixed_from_work_id"),
                CreationRows.stringList(row.get("tags_json", String.class)),
                CreationRows.objectMap(row.get("metadata_json", String.class)),
                row.get("status", String.class),
                row.get("visibility", String.class),
                row.get("view_count", Long.class),
                row.get("like_count", Long.class),
                row.get("favorite_count", Long.class),
                row.get("share_count", Long.class),
                row.get("remix_count", Long.class),
                CreationRows.instant(row, "published_at"),
                CreationRows.instant(row, "created_at"),
                CreationRows.instant(row, "updated_at"));
    }

    private static DatabaseClient.GenericExecuteSpec bindNullable(
            DatabaseClient.GenericExecuteSpec spec, String name, Object value, Class<?> type) {
        return value == null ? spec.bindNull(name, type) : spec.bind(name, value);
    }
}
