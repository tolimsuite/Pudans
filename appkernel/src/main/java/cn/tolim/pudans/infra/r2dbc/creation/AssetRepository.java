package cn.tolim.pudans.infra.r2dbc.creation;

import cn.tolim.pudans.contract.creation.Asset;
import cn.tolim.pudans.contract.creation.CreationValues;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.contract.creation.dto.AssetFacetBucket;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import io.r2dbc.spi.Row;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Mono;

@Repository
@RequiredArgsConstructor
public class AssetRepository {

    private static final String ARTIFACT_STATUS = "artifactStatus";

    private static final String ARTIFACT_STATUS_DISPLAYABLE = "displayable";

    private static final String ARTIFACT_STATUS_HIDDEN = "hidden";

    private static final Set<String> DISPLAYABLE_ARTIFACT_KINDS = Set.of("image", "video", "audio");

    private static final String INSERT_SQL = """
            INSERT INTO assets (
                id, owner_id, workspace_id, kind, source, storage_file_id,
                generation_task_id, parent_asset_id, name, description, prompt,
                settings_jsonb, content_type, size, width, height, duration_ms,
                tags_jsonb, metadata_jsonb, status, created_at, updated_at)
            VALUES (
                :id, :ownerId, :workspaceId, :kind, :source, :storageFileId,
                CAST(:generationTaskId AS uuid), CAST(:parentAssetId AS uuid),
                :name, :description, :prompt, CAST(:settings AS jsonb),
                :contentType, :size, :width, :height, :durationMs,
                CAST(:tags AS jsonb), CAST(:metadata AS jsonb), :status,
                :createdAt, :updatedAt)
            RETURNING id, owner_id, workspace_id, kind, source, storage_file_id,
                generation_task_id, parent_asset_id, name, description, prompt,
                settings_jsonb::text AS settings_json, content_type, size, width, height,
                duration_ms, tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, created_at, updated_at
            """;

    private static final String FIND_OWNED_SQL = """
            SELECT id, owner_id, workspace_id, kind, source, storage_file_id,
                generation_task_id, parent_asset_id, name, description, prompt,
                settings_jsonb::text AS settings_json, content_type, size, width, height,
                duration_ms, tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, created_at, updated_at
            FROM assets
            WHERE id = :id AND owner_id = :ownerId AND workspace_id = :workspaceId
                AND status = :activeStatus
            """;

    private static final String FIND_SQL = """
            SELECT id, owner_id, workspace_id, kind, source, storage_file_id,
                generation_task_id, parent_asset_id, name, description, prompt,
                settings_jsonb::text AS settings_json, content_type, size, width, height,
                duration_ms, tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, created_at, updated_at
            FROM assets
            WHERE id = :id AND status = :activeStatus
            """;

    private static final String FIND_BY_STORAGE_FILE_SQL = """
            SELECT id, owner_id, workspace_id, kind, source, storage_file_id,
                generation_task_id, parent_asset_id, name, description, prompt,
                settings_jsonb::text AS settings_json, content_type, size, width, height,
                duration_ms, tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, created_at, updated_at
            FROM assets
            WHERE owner_id = :ownerId AND workspace_id = :workspaceId
                AND storage_file_id = :storageFileId
                AND generation_task_id IS NOT DISTINCT FROM CAST(:generationTaskId AS uuid)
                AND status = :activeStatus
            ORDER BY created_at ASC
            LIMIT 1
            """;

    private static final String ASSET_REFERENCE_SQL = """
            SELECT EXISTS (
                SELECT 1 FROM works
                WHERE primary_asset_id = :id OR cover_asset_id = :id
                UNION ALL
                SELECT 1 FROM creation_templates
                WHERE cover_asset_id = :id
                UNION ALL
                SELECT 1 FROM activities
                WHERE cover_asset_id = :id
                UNION ALL
                SELECT 1 FROM assets
                WHERE parent_asset_id = :id AND status = :activeStatus
            ) AS referenced
            """;

    private static final String RENAME_OWNED_SQL = """
            UPDATE assets
            SET name = :name, updated_at = :updatedAt
            WHERE id = :id AND owner_id = :ownerId AND workspace_id = :workspaceId
                AND status = :activeStatus
            RETURNING id, owner_id, workspace_id, kind, source, storage_file_id,
                generation_task_id, parent_asset_id, name, description, prompt,
                settings_jsonb::text AS settings_json, content_type, size, width, height,
                duration_ms, tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, created_at, updated_at
            """;

    private static final String SOFT_DELETE_OWNED_SQL = """
            UPDATE assets
            SET status = :deletedStatus, updated_at = :deletedAt
            WHERE id = :id AND owner_id = :ownerId AND workspace_id = :workspaceId
                AND status = :activeStatus
            RETURNING id
            """;

    // 会话生成的结果资产在查询时归类为对话来源。
    private static final String EFFECTIVE_ASSET_SOURCE_SQL = """
            CASE
                WHEN source = 'creation'
                    AND EXISTS (
                        SELECT 1
                        FROM generation_tasks task
                        WHERE task.id = assets.generation_task_id
                            AND task.session_id IS NOT NULL)
                THEN 'chat'
                ELSE source
            END""";

    private static final String LIST_SQL = """
            SELECT id, owner_id, workspace_id, kind, %s AS source, storage_file_id,
                generation_task_id, parent_asset_id, name, description, prompt,
                settings_jsonb::text AS settings_json, content_type, size, width, height,
                duration_ms, tags_jsonb::text AS tags_json, metadata_jsonb::text AS metadata_json,
                status, created_at, updated_at
            FROM assets
            WHERE (CAST(:ownerId AS varchar) IS NULL
                OR (owner_id = :ownerId AND workspace_id = :workspaceId))
                AND status = :activeStatus
                AND (CAST(:kind AS varchar) IS NULL OR kind = :kind)
                AND (CAST(:source AS varchar) IS NULL OR %s = :source)
                AND (CAST(:q AS varchar) IS NULL
                    OR COALESCE(name, '') ILIKE :q ESCAPE '!'
                    OR COALESCE(prompt, '') ILIKE :q ESCAPE '!'
                    OR COALESCE(description, '') ILIKE :q ESCAPE '!')
                AND (CAST(:cursorTime AS timestamptz) IS NULL
                    OR (updated_at, id) < (CAST(:cursorTime AS timestamptz), CAST(:cursorId AS uuid)))
            ORDER BY updated_at DESC, id DESC
            LIMIT :fetchLimit
            """.formatted(EFFECTIVE_ASSET_SOURCE_SQL, EFFECTIVE_ASSET_SOURCE_SQL);

    private static final String EXPLORE_SELECT = """
            SELECT a.id, a.owner_id, a.workspace_id, a.kind, a.name AS asset_name,
                a.width, a.height, a.duration_ms,
                a.created_at, a.storage_file_id, t.status AS task_status,
                COALESCE(NULLIF(btrim(a.prompt), ''), t.prompt) AS prompt,
                COALESCE(NULLIF(a.settings_jsonb, '{}'::jsonb), t.settings_jsonb)::text AS settings_json,
                t.model_id AS task_model_id,
                COALESCE(m.display_name, m.logical_name) AS model_label,
                w.id AS work_id, w.title AS work_title,
                w.status AS work_status, w.visibility AS work_visibility,
                w.published_at AS work_published_at, w.unpublished_at AS work_unpublished_at,
                w.view_count AS work_view_count, w.like_count AS work_like_count,
                cover.storage_file_id AS thumbnail_storage_file_id
            FROM assets a
            LEFT JOIN generation_tasks t
              ON t.id = a.generation_task_id
             AND t.owner_id = a.owner_id
             AND t.workspace_id = a.workspace_id
            LEFT JOIN ai_models m ON m.id = t.model_id
            """;

    // 历史资产缺少展示标记时按可展示处理，直接上传的创作媒体同样适用。
    private static final String EXPLORE_ASSET_FILTERS = """
            WHERE a.status = :activeStatus
              AND a.source = :creationSource
              AND a.kind IN ('image', 'video', 'audio')
              AND a.storage_file_id IS NOT NULL
              AND btrim(a.storage_file_id) <> ''
              AND COALESCE(a.metadata_jsonb ->> 'artifactStatus',
                  :displayableArtifactStatus) = :displayableArtifactStatus
              AND (a.content_type IS NULL
                OR btrim(a.content_type) = ''
                OR lower(btrim(a.content_type)) LIKE (a.kind || '/%'))
            """;

    private static final String EXPLORE_PUBLIC_SQL = EXPLORE_SELECT
            + """
                    LEFT JOIN LATERAL (
                        SELECT candidate.id, candidate.title, candidate.cover_asset_id,
                               candidate.status, candidate.visibility,
                               candidate.published_at, candidate.unpublished_at,
                               candidate.view_count, candidate.like_count
                        FROM works candidate
                        WHERE (candidate.primary_asset_id = a.id
                            OR candidate.cover_asset_id = a.id)
                          AND candidate.owner_id = a.owner_id
                          AND candidate.workspace_id = a.workspace_id
                          AND candidate.deleted_at IS NULL
                          AND candidate.status = :publishedStatus
                          AND candidate.visibility = :publicVisibility
                          AND candidate.published_at IS NOT NULL
                          AND candidate.unpublished_at IS NULL
                        ORDER BY candidate.published_at DESC, candidate.id DESC
                        LIMIT 1
                    ) w ON TRUE
                    LEFT JOIN assets cover
                      ON cover.id = w.cover_asset_id
                     AND cover.status = :activeStatus
                     AND cover.owner_id = a.owner_id
                     AND cover.workspace_id = a.workspace_id
                     AND cover.kind = 'image'
                     AND cover.storage_file_id IS NOT NULL
                     AND btrim(cover.storage_file_id) <> ''
                     AND COALESCE(cover.metadata_jsonb ->> 'artifactStatus',
                         :displayableArtifactStatus) = :displayableArtifactStatus
                    """
            + EXPLORE_ASSET_FILTERS
            + """
              AND (t.id IS NULL OR t.status = :succeededTaskStatus)
              AND w.id IS NOT NULL
              AND (CAST(:mediaType AS varchar) IS NULL OR a.kind = :mediaType)
              AND NOT EXISTS (
                  SELECT 1
                  FROM works blocked
                  WHERE (blocked.primary_asset_id = a.id
                      OR blocked.cover_asset_id = a.id)
                    AND blocked.owner_id = a.owner_id
                    AND blocked.workspace_id = a.workspace_id
                    AND (blocked.deleted_at IS NOT NULL
                      OR blocked.status = :archivedStatus
                      OR blocked.unpublished_at IS NOT NULL)
              )
              AND (CAST(:cursorTime AS timestamptz) IS NULL
                OR (a.created_at, a.id) <
                   (CAST(:cursorTime AS timestamptz), CAST(:cursorId AS uuid)))
                    ORDER BY a.created_at DESC, a.id DESC
                    LIMIT :fetchLimit
                    """;

    private static final String EXPLORE_OWNED_SQL = EXPLORE_SELECT
            + """
                    LEFT JOIN LATERAL (
                        SELECT candidate.id, candidate.title, candidate.cover_asset_id,
                               candidate.status, candidate.visibility,
                               candidate.published_at, candidate.unpublished_at,
                               candidate.view_count, candidate.like_count
                        FROM works candidate
                        WHERE (candidate.primary_asset_id = a.id
                            OR candidate.cover_asset_id = a.id)
                          AND candidate.owner_id = a.owner_id
                          AND candidate.workspace_id = a.workspace_id
                          AND candidate.deleted_at IS NULL
                        ORDER BY candidate.updated_at DESC, candidate.id DESC
                        LIMIT 1
                    ) w ON TRUE
                    LEFT JOIN assets cover
                      ON cover.id = w.cover_asset_id
                     AND cover.status = :activeStatus
                     AND cover.owner_id = a.owner_id
                     AND cover.workspace_id = a.workspace_id
                    """
            + EXPLORE_ASSET_FILTERS
            + """
                  AND a.owner_id = :ownerId
                  AND a.workspace_id = :workspaceId
                  AND (CAST(:mediaType AS varchar) IS NULL OR a.kind = :mediaType)
                  AND (CAST(:cursorTime AS timestamptz) IS NULL
                    OR (a.created_at, a.id) <
                       (CAST(:cursorTime AS timestamptz), CAST(:cursorId AS uuid)))
                    ORDER BY a.created_at DESC, a.id DESC
                    LIMIT :fetchLimit
                    """;

    private static final String KIND_FACETS_SQL = """
            SELECT kind AS facet_key, count(*) AS facet_count
            FROM assets
            WHERE (CAST(:ownerId AS varchar) IS NULL
                OR (owner_id = :ownerId AND workspace_id = :workspaceId))
                AND status = :activeStatus
            GROUP BY kind
            ORDER BY kind
            """;

    private static final String SOURCE_FACETS_SQL = """
            SELECT effective_source AS facet_key, count(*) AS facet_count
            FROM (
                SELECT %s AS effective_source
                FROM assets
                WHERE (CAST(:ownerId AS varchar) IS NULL
                    OR (owner_id = :ownerId AND workspace_id = :workspaceId))
                    AND status = :activeStatus
            ) scoped_assets
            GROUP BY effective_source
            ORDER BY effective_source
            """.formatted(EFFECTIVE_ASSET_SOURCE_SQL);

    private static final String COUNT_SQL = """
            SELECT count(*) AS facet_count
            FROM assets
            WHERE (CAST(:ownerId AS varchar) IS NULL
                OR (owner_id = :ownerId AND workspace_id = :workspaceId))
                AND status = :activeStatus
            """;

    private final DatabaseClient databaseClient;

    public record ExploreRow(
            UUID assetId,
            String ownerId,
            String workspaceId,
            String kind,
            String assetName,
            Integer width,
            Integer height,
            Long durationMs,
            Instant createdAt,
            String storageFileId,
            String taskStatus,
            UUID workId,
            String workTitle,
            String workStatus,
            String workVisibility,
            Instant workPublishedAt,
            Instant workUnpublishedAt,
            Long workViewCount,
            Long workLikeCount,
            String thumbnailStorageFileId,
            String prompt,
            Map<String, Object> settings,
            UUID modelId,
            String modelLabel) {}

    // 写入时补充可展示标记，列表和探索页无需重复计算。
    public Mono<Asset> insert(Asset asset) {
        var spec = databaseClient
                .sql(INSERT_SQL)
                .bind("id", asset.id())
                .bind("ownerId", asset.ownerId())
                .bind("workspaceId", asset.workspaceId())
                .bind("kind", asset.kind())
                .bind("source", asset.source());
        spec = bindNullable(spec, "storageFileId", asset.storageFileId(), String.class);
        spec = bindNullable(spec, "generationTaskId", asset.generationTaskId(), UUID.class);
        spec = bindNullable(spec, "parentAssetId", asset.parentAssetId(), UUID.class);
        spec = bindNullable(spec, "name", asset.name(), String.class);
        spec = bindNullable(spec, "description", asset.description(), String.class);
        spec = bindNullable(spec, "prompt", asset.prompt(), String.class);
        spec = spec.bind("settings", CreationRows.jsonObject(asset.settings()));
        spec = bindNullable(spec, "contentType", asset.contentType(), String.class);
        spec = bindNullable(spec, "size", asset.size(), Long.class);
        spec = bindNullable(spec, "width", asset.width(), Integer.class);
        spec = bindNullable(spec, "height", asset.height(), Integer.class);
        spec = bindNullable(spec, "durationMs", asset.durationMs(), Long.class);
        spec = spec.bind("tags", CreationRows.jsonList(asset.tags()));
        var metadata = new LinkedHashMap<String, Object>();
        if (asset.metadata() != null) {
            metadata.putAll(asset.metadata());
        }
        metadata.put(ARTIFACT_STATUS, artifactStatus(asset));
        spec = spec.bind("metadata", CreationRows.jsonObject(metadata));
        spec = spec.bind("status", asset.status());
        spec = spec.bind("createdAt", CreationRows.offset(asset.createdAt()));
        spec = spec.bind("updatedAt", CreationRows.offset(asset.updatedAt()));
        return spec.map((row, rowMetadata) -> map(row)).one();
    }

    public Mono<Asset> findOwned(UUID id, RequestIdentity identity) {
        return databaseClient
                .sql(FIND_OWNED_SQL)
                .bind("id", id)
                .bind("ownerId", identity.ownerId())
                .bind("workspaceId", identity.workspaceId())
                .bind("activeStatus", CreationValues.ASSET_STATUS_ACTIVE)
                .map((row, metadata) -> map(row))
                .one();
    }

    public Mono<Asset> findById(UUID id) {
        return databaseClient
                .sql(FIND_SQL)
                .bind("id", id)
                .bind("activeStatus", CreationValues.ASSET_STATUS_ACTIVE)
                .map((row, metadata) -> map(row))
                .one();
    }

    public Mono<Asset> findByStorageFile(
            String storageFileId, UUID generationTaskId, RequestIdentity identity) {
        var spec = databaseClient
                .sql(FIND_BY_STORAGE_FILE_SQL)
                .bind("ownerId", identity.ownerId())
                .bind("workspaceId", identity.workspaceId())
                .bind("storageFileId", storageFileId)
                .bind("activeStatus", CreationValues.ASSET_STATUS_ACTIVE);
        spec = bindNullable(spec, "generationTaskId", generationTaskId, UUID.class);
        return spec.map((row, metadata) -> map(row)).one();
    }

    public Mono<Asset> renameOwned(
            UUID id, RequestIdentity identity, String name, Instant updatedAt) {
        return databaseClient
                .sql(RENAME_OWNED_SQL)
                .bind("id", id)
                .bind("ownerId", identity.ownerId())
                .bind("workspaceId", identity.workspaceId())
                .bind("name", name)
                .bind("updatedAt", CreationRows.offset(updatedAt))
                .bind("activeStatus", CreationValues.ASSET_STATUS_ACTIVE)
                .map((row, metadata) -> map(row))
                .one();
    }

    public Mono<Boolean> softDeleteOwned(UUID id, RequestIdentity identity, Instant deletedAt) {
        return databaseClient
                .sql(SOFT_DELETE_OWNED_SQL)
                .bind("id", id)
                .bind("ownerId", identity.ownerId())
                .bind("workspaceId", identity.workspaceId())
                .bind("deletedStatus", CreationValues.ASSET_STATUS_DELETED)
                .bind("deletedAt", CreationRows.offset(deletedAt))
                .bind("activeStatus", CreationValues.ASSET_STATUS_ACTIVE)
                .map((row, metadata) -> true)
                .one()
                .defaultIfEmpty(false);
    }

    public Mono<Boolean> isReferenced(UUID id) {
        return databaseClient
                .sql(ASSET_REFERENCE_SQL)
                .bind("id", id)
                .bind("activeStatus", CreationValues.ASSET_STATUS_ACTIVE)
                .map((row, metadata) -> Boolean.TRUE.equals(row.get("referenced", Boolean.class)))
                .one()
                .defaultIfEmpty(false);
    }

    public Mono<List<Asset>> list(
            RequestIdentity identity,
            String kind,
            String source,
            String q,
            CreationCursor.Position cursor,
            int fetchLimit) {
        return list(
                identity.ownerId(), identity.workspaceId(), kind, source, q, cursor, fetchLimit);
    }

    public Mono<List<Asset>> listAll(
            String kind,
            String source,
            String q,
            CreationCursor.Position cursor,
            int fetchLimit) {
        return list(null, null, kind, source, q, cursor, fetchLimit);
    }

    // 探索页只返回已发布作品的公开资产，排除下架与删除作品。
    public Mono<List<ExploreRow>> explore(
            String mediaType,
            CreationCursor.Position cursor,
            int fetchLimit) {
        var spec = databaseClient.sql(EXPLORE_PUBLIC_SQL)
                .bind("activeStatus", CreationValues.ASSET_STATUS_ACTIVE)
                .bind("creationSource", "creation")
                .bind("publishedStatus", CreationValues.CONTENT_STATUS_PUBLISHED)
                .bind("publicVisibility", CreationValues.VISIBILITY_PUBLIC)
                .bind("archivedStatus", CreationValues.CONTENT_STATUS_ARCHIVED)
                .bind("succeededTaskStatus", GenerationTask.Status.SUCCEEDED.getCode())
                .bind("displayableArtifactStatus", ARTIFACT_STATUS_DISPLAYABLE);
        spec = bindNullable(spec, "mediaType", mediaType, String.class);
        if (cursor == null) {
            spec = spec.bindNull("cursorTime", OffsetDateTime.class).bindNull("cursorId", UUID.class);
        } else {
            spec = spec.bind("cursorTime", CreationRows.offset(cursor.sortTime()))
                    .bind("cursorId", cursor.id());
        }
        return spec.bind("fetchLimit", fetchLimit)
                .map((row, metadata) -> exploreRow(row))
                .all()
                .collectList();
    }

    // 作者视角包含未发布资产，但仍过滤隐藏产物。
    public Mono<List<ExploreRow>> exploreOwned(
            String ownerId,
            String workspaceId,
            String mediaType,
            CreationCursor.Position cursor,
            int fetchLimit) {
        var spec = databaseClient.sql(EXPLORE_OWNED_SQL)
                .bind("activeStatus", CreationValues.ASSET_STATUS_ACTIVE)
                .bind("creationSource", "creation")
                .bind("displayableArtifactStatus", ARTIFACT_STATUS_DISPLAYABLE);
        spec = spec.bind("ownerId", ownerId).bind("workspaceId", workspaceId);
        spec = bindNullable(spec, "mediaType", mediaType, String.class);
        if (cursor == null) {
            spec = spec.bindNull("cursorTime", OffsetDateTime.class).bindNull("cursorId", UUID.class);
        } else {
            spec = spec.bind("cursorTime", CreationRows.offset(cursor.sortTime()))
                    .bind("cursorId", cursor.id());
        }
        return spec.bind("fetchLimit", fetchLimit)
                .map((row, metadata) -> exploreRow(row))
                .all()
                .collectList();
    }

    private Mono<List<Asset>> list(
            String ownerId,
            String workspaceId,
            String kind,
            String source,
            String q,
            CreationCursor.Position cursor,
            int fetchLimit) {
        var spec = databaseClient.sql(LIST_SQL);
        spec = bindNullable(spec, "ownerId", ownerId, String.class);
        spec = bindNullable(spec, "workspaceId", workspaceId, String.class);
        spec = spec.bind("activeStatus", CreationValues.ASSET_STATUS_ACTIVE);
        spec = bindNullable(spec, "kind", StringUtils.hasText(kind) ? kind.trim() : null, String.class);
        spec = bindNullable(
                spec, "source", StringUtils.hasText(source) ? source.trim() : null, String.class);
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

    public Mono<List<AssetFacetBucket>> kindFacets(RequestIdentity identity) {
        return kindFacets(identity.ownerId(), identity.workspaceId());
    }

    public Mono<List<AssetFacetBucket>> kindFacetsAll() {
        return kindFacets(null, null);
    }

    private Mono<List<AssetFacetBucket>> kindFacets(String ownerId, String workspaceId) {
        var spec = databaseClient.sql(KIND_FACETS_SQL);
        spec = bindNullable(spec, "ownerId", ownerId, String.class);
        spec = bindNullable(spec, "workspaceId", workspaceId, String.class);
        return spec.bind("activeStatus", CreationValues.ASSET_STATUS_ACTIVE)
                .map((row, metadata) -> facet(row))
                .all()
                .collectList();
    }

    public Mono<List<AssetFacetBucket>> sourceFacets(RequestIdentity identity) {
        return sourceFacets(identity.ownerId(), identity.workspaceId());
    }

    public Mono<List<AssetFacetBucket>> sourceFacetsAll() {
        return sourceFacets(null, null);
    }

    private Mono<List<AssetFacetBucket>> sourceFacets(String ownerId, String workspaceId) {
        var spec = databaseClient.sql(SOURCE_FACETS_SQL);
        spec = bindNullable(spec, "ownerId", ownerId, String.class);
        spec = bindNullable(spec, "workspaceId", workspaceId, String.class);
        return spec.bind("activeStatus", CreationValues.ASSET_STATUS_ACTIVE)
                .map((row, metadata) -> facet(row))
                .all()
                .collectList();
    }

    public Mono<Long> count(RequestIdentity identity) {
        return count(identity.ownerId(), identity.workspaceId());
    }

    public Mono<Long> countAll() {
        return count(null, null);
    }

    private Mono<Long> count(String ownerId, String workspaceId) {
        var spec = databaseClient.sql(COUNT_SQL);
        spec = bindNullable(spec, "ownerId", ownerId, String.class);
        spec = bindNullable(spec, "workspaceId", workspaceId, String.class);
        return spec.bind("activeStatus", CreationValues.ASSET_STATUS_ACTIVE)
                .map((row, metadata) -> row.get("facet_count", Long.class))
                .one();
    }

    private static Asset map(Row row) {
        return new Asset(
                CreationRows.uuid(row, "id"),
                row.get("owner_id", String.class),
                row.get("workspace_id", String.class),
                row.get("kind", String.class),
                row.get("source", String.class),
                row.get("storage_file_id", String.class),
                CreationRows.uuid(row, "generation_task_id"),
                CreationRows.uuid(row, "parent_asset_id"),
                row.get("name", String.class),
                row.get("description", String.class),
                row.get("prompt", String.class),
                CreationRows.objectMap(row.get("settings_json", String.class)),
                row.get("content_type", String.class),
                CreationRows.longValue(row, "size"),
                CreationRows.integer(row, "width"),
                CreationRows.integer(row, "height"),
                CreationRows.longValue(row, "duration_ms"),
                CreationRows.stringList(row.get("tags_json", String.class)),
                CreationRows.objectMap(row.get("metadata_json", String.class)),
                row.get("status", String.class),
                CreationRows.instant(row, "created_at"),
                CreationRows.instant(row, "updated_at"));
    }

    private static AssetFacetBucket facet(Row row) {
        return new AssetFacetBucket(
                row.get("facet_key", String.class),
                row.get("facet_count", Long.class));
    }

    // 显式隐藏优先于默认可展示判断，允许作者主动下架产物。
    private static String artifactStatus(Asset asset) {
        if (isExplicitlyHidden(asset)) {
            return ARTIFACT_STATUS_HIDDEN;
        }
        return isDisplayableArtifact(asset) ? ARTIFACT_STATUS_DISPLAYABLE : ARTIFACT_STATUS_HIDDEN;
    }

    // 元数据标记为隐藏时不再参与探索页展示。
    private static boolean isExplicitlyHidden(Asset asset) {
        return asset.metadata() != null
                && ARTIFACT_STATUS_HIDDEN.equals(asset.metadata().get(ARTIFACT_STATUS));
    }

    // 只有创作来源且文件可用、类型匹配的资产才可展示。
    private static boolean isDisplayableArtifact(Asset asset) {
        return "creation".equals(asset.source())
                && DISPLAYABLE_ARTIFACT_KINDS.contains(asset.kind())
                && StringUtils.hasText(asset.storageFileId())
                && matchesArtifactKind(asset.kind(), asset.contentType());
    }

    // 内容类型缺失时放行，存在时必须与资产类型前缀一致。
    private static boolean matchesArtifactKind(String kind, String contentType) {
        return !StringUtils.hasText(contentType)
                || contentType.trim().toLowerCase(Locale.ROOT).startsWith(kind + "/");
    }

    // 探索行合并资产、任务与作品信息，供前台一次查询完成渲染。
    private static ExploreRow exploreRow(Row row) {
        return new ExploreRow(
                CreationRows.uuid(row, "id"),
                row.get("owner_id", String.class),
                row.get("workspace_id", String.class),
                row.get("kind", String.class),
                row.get("asset_name", String.class),
                CreationRows.integer(row, "width"),
                CreationRows.integer(row, "height"),
                CreationRows.longValue(row, "duration_ms"),
                CreationRows.instant(row, "created_at"),
                row.get("storage_file_id", String.class),
                row.get("task_status", String.class),
                CreationRows.uuid(row, "work_id"),
                row.get("work_title", String.class),
                row.get("work_status", String.class),
                row.get("work_visibility", String.class),
                CreationRows.instant(row, "work_published_at"),
                CreationRows.instant(row, "work_unpublished_at"),
                CreationRows.longValue(row, "work_view_count"),
                CreationRows.longValue(row, "work_like_count"),
                row.get("thumbnail_storage_file_id", String.class),
                row.get("prompt", String.class),
                CreationRows.objectMap(row.get("settings_json", String.class)),
                CreationRows.uuid(row, "task_model_id"),
                row.get("model_label", String.class));
    }

    private static DatabaseClient.GenericExecuteSpec bindNullable(
            DatabaseClient.GenericExecuteSpec spec, String name, Object value, Class<?> type) {
        return value == null ? spec.bindNull(name, type) : spec.bind(name, value);
    }
}
