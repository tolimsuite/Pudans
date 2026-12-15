package cn.tolim.pudans.infra.r2dbc.creation;

import cn.tolim.pudans.contract.creation.CreationValues;
import cn.tolim.pudans.contract.creation.Template;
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
public class TemplateRepository {

    private static final String FIND_SQL = """
            SELECT id, owner_id, workspace_id, name, title, description, media_type, operation, tool_mode,
                category_key,
                prompt, settings_jsonb::text AS settings_json,
                parameter_schema_jsonb::text AS parameter_schema_json, cover_asset_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, published_at,
                created_at, updated_at,
                (SELECT COUNT(*) FROM generation_tasks used_tasks
                    WHERE used_tasks.template_id = creation_templates.id) AS usage_count
            FROM creation_templates
            WHERE id = :id
            """;

    private static final String FEED_SQL = """
            SELECT id, owner_id, workspace_id, name, title, description, media_type, operation, tool_mode,
                category_key,
                prompt, settings_jsonb::text AS settings_json,
                parameter_schema_jsonb::text AS parameter_schema_json, cover_asset_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, published_at,
                created_at, updated_at,
                (SELECT COUNT(*) FROM generation_tasks used_tasks
                    WHERE used_tasks.template_id = creation_templates.id) AS usage_count
            FROM creation_templates
            WHERE status = :publishedStatus
                AND visibility = :publicVisibility
                AND published_at IS NOT NULL
                AND media_type IN ('image', 'video')
                AND (CAST(:q AS varchar) IS NULL
                    OR COALESCE(title, '') ILIKE :q ESCAPE '!'
                    OR COALESCE(description, '') ILIKE :q ESCAPE '!'
                    OR COALESCE(prompt, '') ILIKE :q ESCAPE '!'
                    OR COALESCE(name, '') ILIKE :q ESCAPE '!')
                AND (CAST(:cursorTime AS timestamptz) IS NULL
                    OR (published_at, id) < (CAST(:cursorTime AS timestamptz), CAST(:cursorId AS uuid)))
                AND (CAST(:categoryKey AS varchar) IS NULL OR category_key = :categoryKey)
                AND (CAST(:mediaType AS varchar) IS NULL OR media_type = :mediaType)
            ORDER BY published_at DESC, id DESC
            LIMIT :fetchLimit
            """;

    private static final String UPDATE_STATUS_SQL = """
            UPDATE creation_templates
               SET status = :status,
                   visibility = :visibility,
                   published_at = CAST(:publishedAt AS timestamptz),
                   metadata_jsonb = COALESCE(metadata_jsonb, '{}'::jsonb) - 'reviewNote',
                   updated_at = :updatedAt
             WHERE id = :id
               AND status = :expectedStatus
            RETURNING id, owner_id, workspace_id, name, title, description, media_type, category_key,
                operation, tool_mode,
                prompt, settings_jsonb::text AS settings_json,
                parameter_schema_jsonb::text AS parameter_schema_json, cover_asset_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, published_at,
                created_at, updated_at
            """;

    private static final String REJECT_SQL = """
            UPDATE creation_templates
               SET status = :rejectedStatus,
                   visibility = :privateVisibility,
                   published_at = NULL,
                   metadata_jsonb = CASE
                       WHEN CAST(:reviewNote AS varchar) IS NULL
                       THEN COALESCE(metadata_jsonb, '{}'::jsonb) - 'reviewNote'
                       ELSE jsonb_set(
                           COALESCE(metadata_jsonb, '{}'::jsonb),
                           '{reviewNote}',
                           to_jsonb(CAST(:reviewNote AS varchar)),
                           true)
                   END,
                   updated_at = :updatedAt
             WHERE id = :id
               AND status = :submittedStatus
            RETURNING id, owner_id, workspace_id, name, title, description, media_type, category_key,
                operation, tool_mode,
                prompt, settings_jsonb::text AS settings_json,
                parameter_schema_jsonb::text AS parameter_schema_json, cover_asset_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, published_at,
                created_at, updated_at
            """;

    private static final String ALL_SQL = """
            SELECT id, owner_id, workspace_id, name, title, description, media_type, operation, tool_mode,
                category_key,
                prompt, settings_jsonb::text AS settings_json,
                parameter_schema_jsonb::text AS parameter_schema_json, cover_asset_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, published_at,
                created_at, updated_at,
                (SELECT COUNT(*) FROM generation_tasks used_tasks
                    WHERE used_tasks.template_id = creation_templates.id) AS usage_count
            FROM creation_templates
            WHERE (CAST(:q AS varchar) IS NULL
                    OR COALESCE(title, '') ILIKE :q ESCAPE '!'
                    OR COALESCE(description, '') ILIKE :q ESCAPE '!'
                    OR COALESCE(prompt, '') ILIKE :q ESCAPE '!'
                    OR COALESCE(name, '') ILIKE :q ESCAPE '!')
                AND (CAST(:status AS varchar) IS NULL OR status = :status)
                AND (CAST(:cursorTime AS timestamptz) IS NULL
                    OR (updated_at, id) < (CAST(:cursorTime AS timestamptz), CAST(:cursorId AS uuid)))
                AND (CAST(:categoryKey AS varchar) IS NULL OR category_key = :categoryKey)
                AND (CAST(:mediaType AS varchar) IS NULL OR media_type = :mediaType)
            ORDER BY updated_at DESC, id DESC
            LIMIT :fetchLimit
            """;

    private static final String OWNED_SQL = """
            SELECT id, owner_id, workspace_id, name, title, description, media_type, operation, tool_mode,
                category_key,
                prompt, settings_jsonb::text AS settings_json,
                parameter_schema_jsonb::text AS parameter_schema_json, cover_asset_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, published_at,
                created_at, updated_at,
                (SELECT COUNT(*) FROM generation_tasks used_tasks
                    WHERE used_tasks.template_id = creation_templates.id) AS usage_count
            FROM creation_templates
            WHERE owner_id = :ownerId
                AND workspace_id = :workspaceId
                AND (CAST(:status AS varchar) IS NOT NULL OR status <> 'archived')
                AND (CAST(:status AS varchar) IS NULL OR status = :status)
                AND (CAST(:cursorTime AS timestamptz) IS NULL
                    OR (updated_at, id) < (CAST(:cursorTime AS timestamptz), CAST(:cursorId AS uuid)))
                AND (CAST(:mediaType AS varchar) IS NULL OR media_type = :mediaType)
            ORDER BY updated_at DESC, id DESC
            LIMIT :fetchLimit
            """;

    private static final String INSERT_SQL = """
            INSERT INTO creation_templates (
                id, owner_id, workspace_id, name, title, description, media_type, operation, tool_mode,
                category_key, prompt, settings_jsonb, parameter_schema_jsonb, cover_asset_id,
                tags_jsonb, metadata_jsonb, status, visibility, published_at,
                created_at, updated_at)
            VALUES (
                :id, :ownerId, :workspaceId, :name, :title, :description, :mediaType,
                :operation, :toolMode,
                :categoryKey, :prompt, CAST(:settings AS jsonb), CAST(:parameterSchema AS jsonb),
                CAST(:coverAssetId AS uuid), CAST(:tags AS jsonb), CAST(:metadata AS jsonb),
                :status, :visibility, CAST(:publishedAt AS timestamptz), :createdAt, :updatedAt)
            RETURNING id, owner_id, workspace_id, name, title, description, media_type, operation, tool_mode,
                category_key,
                prompt, settings_jsonb::text AS settings_json,
                parameter_schema_jsonb::text AS parameter_schema_json, cover_asset_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, published_at,
                created_at, updated_at
            """;

    private static final String UPDATE_CATEGORY_SQL = """
            UPDATE creation_templates
               SET category_key = :categoryKey,
                   updated_at = :updatedAt
             WHERE id = :id
            RETURNING id, owner_id, workspace_id, name, title, description, media_type, operation, tool_mode,
                category_key,
                prompt, settings_jsonb::text AS settings_json,
                parameter_schema_jsonb::text AS parameter_schema_json, cover_asset_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, published_at,
                created_at, updated_at
            """;

    private static final String UPDATE_CONTENT_SQL = """
            UPDATE creation_templates
               SET title = :title,
                   description = :description,
                   operation = :operation,
                   tool_mode = :toolMode,
                   category_key = :categoryKey,
                   prompt = :prompt,
                   settings_jsonb = CAST(:settings AS jsonb),
                   parameter_schema_jsonb = CAST(:parameterSchema AS jsonb),
                   cover_asset_id = CAST(:coverAssetId AS uuid),
                   tags_jsonb = CAST(:tags AS jsonb),
                   updated_at = :updatedAt
             WHERE id = :id
               AND status = :expectedStatus
               AND (status NOT IN (:publishedStatus, :archivedStatus)
                    OR (status = :publishedStatus AND visibility = :privateVisibility))
            RETURNING id, owner_id, workspace_id, name, title, description, media_type, operation, tool_mode,
                category_key,
                prompt, settings_jsonb::text AS settings_json,
                parameter_schema_jsonb::text AS parameter_schema_json, cover_asset_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, published_at,
                created_at, updated_at
            """;

    private static final String UPDATE_OWNED_CONTENT_SQL = """
            UPDATE creation_templates
               SET title = :title,
                   description = :description,
                   operation = :operation,
                   tool_mode = :toolMode,
                   category_key = :categoryKey,
                   prompt = :prompt,
                   settings_jsonb = CAST(:settings AS jsonb),
                   cover_asset_id = CAST(:coverAssetId AS uuid),
                   tags_jsonb = CAST(:tags AS jsonb),
                   updated_at = :updatedAt
             WHERE id = :id
               AND owner_id = :ownerId
               AND workspace_id = :workspaceId
               AND status = :expectedStatus
               AND (status IN (:draftStatus, :rejectedStatus, :approvedStatus)
                    OR (status = :publishedStatus AND visibility = :privateVisibility))
            RETURNING id, owner_id, workspace_id, name, title, description, media_type, operation, tool_mode,
                category_key,
                prompt, settings_jsonb::text AS settings_json,
                parameter_schema_jsonb::text AS parameter_schema_json, cover_asset_id,
                tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, visibility, published_at,
                created_at, updated_at
            """;

    private final DatabaseClient databaseClient;

    public Mono<Template> findById(UUID id) {
        return databaseClient
                .sql(FIND_SQL)
                .bind("id", id)
                .map((row, metadata) -> map(row))
                .one();
    }

    // 公开模板流只展示审核通过且启用的模板。
    public Mono<List<Template>> feed(
            String q,
            String categoryKey,
            String mediaType,
            CreationCursor.Position cursor,
            int fetchLimit) {
        var spec = databaseClient
                .sql(FEED_SQL)
                .bind("publishedStatus", CreationValues.CONTENT_STATUS_PUBLISHED)
                .bind("publicVisibility", CreationValues.VISIBILITY_PUBLIC);
        if (CreationRows.likePattern(q) == null) {
            spec = spec.bindNull("q", String.class);
        } else {
            spec = spec.bind("q", CreationRows.likePattern(q));
        }
        if (cursor == null) {
            spec = spec.bindNull("cursorTime", OffsetDateTime.class).bindNull("cursorId", UUID.class);
        } else {
            spec = spec.bind("cursorTime", CreationRows.offset(cursor.sortTime()))
                    .bind("cursorId", cursor.id());
        }
        spec = bindNullable(spec, "categoryKey", categoryKey, String.class);
        spec = bindNullable(spec, "mediaType", mediaType, String.class);
        return spec.bind("fetchLimit", fetchLimit)
                .map((row, metadata) -> map(row))
                .all()
                .collectList();
    }

    public Mono<Template> updateStatus(
            UUID id,
            String expectedStatus,
            String status,
            String visibility,
            Instant publishedAt,
            Instant updatedAt) {
        var spec = databaseClient
                .sql(UPDATE_STATUS_SQL)
                .bind("id", id)
                .bind("expectedStatus", expectedStatus)
                .bind("status", status)
                .bind("visibility", visibility);
        spec = bindNullable(
                spec, "publishedAt", CreationRows.offset(publishedAt), OffsetDateTime.class);
        return spec.bind("updatedAt", CreationRows.offset(updatedAt))
                .map((row, metadata) -> map(row))
                .one();
    }

    // 审核通过与上架共用一条更新语句，避免并发下留下已通过未上架的中间状态。
    public Mono<Template> approveAndPublish(UUID id, Instant publishedAt) {
        return databaseClient
                .sql("""
                        UPDATE creation_templates
                           SET status = :publishedStatus,
                               visibility = :publicVisibility,
                               published_at = :publishedAt,
                               metadata_jsonb = COALESCE(metadata_jsonb, '{}'::jsonb) - 'reviewNote',
                               updated_at = :publishedAt
                         WHERE id = :id
                           AND status = :submittedStatus
                        RETURNING id, owner_id, workspace_id, name, title, description, media_type, operation,
                            tool_mode, category_key, prompt, settings_jsonb::text AS settings_json,
                            parameter_schema_jsonb::text AS parameter_schema_json, cover_asset_id,
                            tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                            status, visibility, published_at, created_at, updated_at
                        """)
                .bind("id", id)
                .bind("publishedStatus", CreationValues.CONTENT_STATUS_PUBLISHED)
                .bind("publicVisibility", CreationValues.VISIBILITY_PUBLIC)
                .bind("submittedStatus", CreationValues.CONTENT_STATUS_SUBMITTED)
                .bind("publishedAt", CreationRows.offset(publishedAt))
                .map((row, metadata) -> map(row))
                .one();
    }

    // 驳回写入审核意见并保留模板内容，便于作者修改后重提。
    public Mono<Template> reject(UUID id, String reviewNote, Instant updatedAt) {
        var spec = databaseClient
                .sql(REJECT_SQL)
                .bind("id", id)
                .bind("rejectedStatus", CreationValues.CONTENT_STATUS_REJECTED)
                .bind("privateVisibility", CreationValues.VISIBILITY_PRIVATE)
                .bind("submittedStatus", CreationValues.CONTENT_STATUS_SUBMITTED);
        spec = bindNullable(spec, "reviewNote", reviewNote, String.class);
        return spec.bind("updatedAt", CreationRows.offset(updatedAt))
                .map((row, metadata) -> map(row))
                .one();
    }

    // 管理端全量视图包含待审与已驳回模板。
    public Mono<List<Template>> allFeed(
            String q,
            String categoryKey,
            String mediaType,
            String status,
            CreationCursor.Position cursor,
            int fetchLimit) {
        var spec = databaseClient.sql(ALL_SQL);
        var pattern = CreationRows.likePattern(q);
        spec = pattern == null ? spec.bindNull("q", String.class) : spec.bind("q", pattern);
        if (cursor == null) {
            spec = spec.bindNull("cursorTime", OffsetDateTime.class).bindNull("cursorId", UUID.class);
        } else {
            spec = spec.bind("cursorTime", CreationRows.offset(cursor.sortTime()))
                    .bind("cursorId", cursor.id());
        }
        spec = bindNullable(spec, "categoryKey", categoryKey, String.class);
        spec = bindNullable(spec, "mediaType", mediaType, String.class);
        spec = bindNullable(spec, "status", status, String.class);
        return spec.bind("fetchLimit", fetchLimit)
                .map((row, metadata) -> map(row))
                .all()
                .collectList();
    }

    // 作者视图只返回自己创建的模板。
    public Mono<List<Template>> ownedFeed(
            String ownerId,
            String workspaceId,
            String mediaType,
            String status,
            CreationCursor.Position cursor,
            int fetchLimit) {
        var spec = databaseClient
                .sql(OWNED_SQL)
                .bind("ownerId", ownerId)
                .bind("workspaceId", workspaceId);
        if (cursor == null) {
            spec = spec.bindNull("cursorTime", OffsetDateTime.class).bindNull("cursorId", UUID.class);
        } else {
            spec = spec.bind("cursorTime", CreationRows.offset(cursor.sortTime()))
                    .bind("cursorId", cursor.id());
        }
        spec = bindNullable(spec, "mediaType", mediaType, String.class);
        spec = bindNullable(spec, "status", status, String.class);
        return spec.bind("fetchLimit", fetchLimit)
                .map((row, metadata) -> map(row))
                .all()
                .collectList();
    }

    // 新建模板默认进入待审状态，由管理端推进。
    public Mono<Template> insert(Template template) {
        var spec = databaseClient
                .sql(INSERT_SQL)
                .bind("id", template.id())
                .bind("ownerId", template.ownerId())
                .bind("workspaceId", template.workspaceId())
                .bind("name", template.name())
                .bind("title", template.title());
        spec = bindNullable(spec, "description", template.description(), String.class);
        spec = spec.bind("mediaType", template.mediaType());
        spec = spec.bind("operation", template.operation());
        spec = spec.bind("toolMode", template.toolMode());
        spec = bindNullable(spec, "categoryKey", template.categoryKey(), String.class);
        spec = bindNullable(spec, "prompt", template.prompt(), String.class)
                .bind("settings", CreationRows.jsonObject(template.settings()))
                .bind("parameterSchema", CreationRows.jsonObject(template.parameterSchema()));
        spec = bindNullable(spec, "coverAssetId", template.coverAssetId(), UUID.class);
        spec = spec.bind("tags", CreationRows.jsonList(template.tags()))
                .bind("metadata", CreationRows.jsonObject(template.metadata()))
                .bind("status", template.status())
                .bind("visibility", template.visibility());
        spec = bindNullable(
                spec, "publishedAt", CreationRows.offset(template.publishedAt()), OffsetDateTime.class);
        return spec.bind("createdAt", CreationRows.offset(template.createdAt()))
                .bind("updatedAt", CreationRows.offset(template.updatedAt()))
                .map((row, metadata) -> map(row))
                .one();
    }

    // 分类调整不影响审核状态。
    public Mono<Template> updateCategory(UUID id, String categoryKey, Instant updatedAt) {
        var spec = databaseClient
                .sql(UPDATE_CATEGORY_SQL)
                .bind("id", id);
        spec = bindNullable(spec, "categoryKey", categoryKey, String.class);
        return spec.bind("updatedAt", CreationRows.offset(updatedAt))
                .map((row, metadata) -> map(row))
                .one();
    }

    // 内容更新不触碰状态，审核与上下架由独立操作控制。
    public Mono<Template> updateContent(Template template, Instant updatedAt) {
        var spec = databaseClient
                .sql(UPDATE_CONTENT_SQL)
                .bind("id", template.id())
                .bind("title", template.title());
        spec = bindNullable(spec, "prompt", template.prompt(), String.class);
        spec = spec.bind("operation", template.operation())
                .bind("toolMode", template.toolMode())
                .bind("expectedStatus", template.status());
        spec = spec.bind("settings", CreationRows.jsonObject(template.settings()))
                .bind("parameterSchema", CreationRows.jsonObject(template.parameterSchema()));
        spec = bindNullable(spec, "coverAssetId", template.coverAssetId(), UUID.class);
        spec = bindNullable(spec, "description", template.description(), String.class);
        spec = bindNullable(spec, "categoryKey", template.categoryKey(), String.class);
        spec = spec.bind("tags", CreationRows.jsonList(template.tags()))
                .bind("publishedStatus", CreationValues.CONTENT_STATUS_PUBLISHED)
                .bind("archivedStatus", CreationValues.CONTENT_STATUS_ARCHIVED)
                .bind("privateVisibility", CreationValues.VISIBILITY_PRIVATE);
        return spec.bind("updatedAt", CreationRows.offset(updatedAt))
                .map((row, metadata) -> map(row))
                .one();
    }

    // 作者编辑同时约束归属与可编辑状态，避免并发状态变化被覆盖。
    public Mono<Template> updateOwnedContent(Template template, Instant updatedAt) {
        var spec = databaseClient
                .sql(UPDATE_OWNED_CONTENT_SQL)
                .bind("id", template.id())
                .bind("ownerId", template.ownerId())
                .bind("workspaceId", template.workspaceId())
                .bind("title", template.title())
                .bind("prompt", template.prompt())
                .bind("operation", template.operation())
                .bind("toolMode", template.toolMode())
                .bind("expectedStatus", template.status())
                .bind("settings", CreationRows.jsonObject(template.settings()))
                .bind("tags", CreationRows.jsonList(template.tags()))
                .bind("draftStatus", CreationValues.CONTENT_STATUS_DRAFT)
                .bind("rejectedStatus", CreationValues.CONTENT_STATUS_REJECTED)
                .bind("approvedStatus", CreationValues.CONTENT_STATUS_APPROVED)
                .bind("publishedStatus", CreationValues.CONTENT_STATUS_PUBLISHED)
                .bind("privateVisibility", CreationValues.VISIBILITY_PRIVATE);
        spec = bindNullable(spec, "description", template.description(), String.class);
        spec = bindNullable(spec, "categoryKey", template.categoryKey(), String.class);
        spec = bindNullable(spec, "coverAssetId", template.coverAssetId(), UUID.class);
        return spec.bind("updatedAt", CreationRows.offset(updatedAt))
                .map((row, metadata) -> map(row))
                .one();
    }

    private static DatabaseClient.GenericExecuteSpec bindNullable(
            DatabaseClient.GenericExecuteSpec spec, String name, Object value, Class<?> type) {
        return value == null ? spec.bindNull(name, type) : spec.bind(name, value);
    }

    // 行映射集中处理可空字段，保持与查询列一致。
    private static Template map(Row row) {
        return new Template(
                CreationRows.uuid(row, "id"),
                row.get("owner_id", String.class),
                row.get("workspace_id", String.class),
                row.get("name", String.class),
                row.get("title", String.class),
                row.get("description", String.class),
                row.get("media_type", String.class),
                row.get("operation", String.class),
                row.get("tool_mode", String.class),
                row.get("category_key", String.class),
                row.get("prompt", String.class),
                CreationRows.objectMap(row.get("settings_json", String.class)),
                CreationRows.objectMap(row.get("parameter_schema_json", String.class)),
                CreationRows.uuid(row, "cover_asset_id"),
                CreationRows.stringList(row.get("tags_json", String.class)),
                CreationRows.objectMap(row.get("metadata_json", String.class)),
                row.get("status", String.class),
                row.get("visibility", String.class),
                CreationRows.instant(row, "published_at"),
                CreationRows.instant(row, "created_at"),
                CreationRows.instant(row, "updated_at"),
                row.getMetadata().contains("usage_count")
                        ? row.get("usage_count", Long.class)
                        : 0L);
    }
}
