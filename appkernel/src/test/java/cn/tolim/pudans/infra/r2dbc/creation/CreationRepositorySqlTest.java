package cn.tolim.pudans.infra.r2dbc.creation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import cn.tolim.pudans.contract.creation.Asset;
import cn.tolim.pudans.contract.creation.Activity;
import cn.tolim.pudans.contract.creation.ActivitySubmission;
import cn.tolim.pudans.contract.creation.CreationValues;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.contract.creation.Subject;
import cn.tolim.pudans.contract.creation.Template;
import cn.tolim.pudans.contract.creation.VoiceProfile;
import cn.tolim.pudans.contract.creation.Work;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import io.r2dbc.spi.Row;
import io.r2dbc.spi.RowMetadata;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.r2dbc.core.RowsFetchSpec;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@ExtendWith(MockitoExtension.class)
class CreationRepositorySqlTest {

    private static final RequestIdentity IDENTITY = new RequestIdentity("alice", "workspace-a");

    private static final Instant NOW = Instant.parse("2026-11-25T08:00:00Z");

    private static final String[] ASSET_JSON_ALIASES = {
        "settings_jsonb::text AS settings_json",
        "tags_jsonb::text AS tags_json",
        "metadata_jsonb::text AS metadata_json"
    };

    private static final String[] WORK_JSON_ALIASES = {
        "tags_jsonb::text AS tags_json", "metadata_jsonb::text AS metadata_json"
    };

    private static final String[] TEMPLATE_JSON_ALIASES = {
        "settings_jsonb::text AS settings_json",
        "parameter_schema_jsonb::text AS parameter_schema_json",
        "tags_jsonb::text AS tags_json",
        "metadata_jsonb::text AS metadata_json"
    };

    private static final String[] SUBJECT_JSON_ALIASES = {
        "tags_jsonb::text AS tags_json", "metadata_jsonb::text AS metadata_json"
    };

    @Mock
    DatabaseClient databaseClient;

    private final List<String> queries = new ArrayList<>();

    private DatabaseClient.GenericExecuteSpec lastSpec;

    @BeforeEach
    void setUp() {
        lenient().when(databaseClient.sql(anyString())).thenAnswer(invocation -> {
            queries.add(invocation.getArgument(0));
            lastSpec = executeSpec();
            return lastSpec;
        });
    }

    @Test
    void assetQueriesReadJsonbAsText() {
        var repository = new AssetRepository(databaseClient);
        var id = UUID.randomUUID();

        assertSql(() -> repository.insert(asset()), ASSET_JSON_ALIASES);
        assertSql(() -> repository.findOwned(id, IDENTITY), ASSET_JSON_ALIASES);
        assertSql(() -> repository.findById(id), ASSET_JSON_ALIASES);
        assertSql(() -> repository.findByStorageFile("file-1", null, IDENTITY), ASSET_JSON_ALIASES);
        assertSql(
                () -> repository.renameOwned(id, IDENTITY, "renamed", NOW),
                ASSET_JSON_ALIASES);
        assertThat(queries.getLast())
                .contains("UPDATE assets", "SET name = :name", "status = :activeStatus");
        assertSql(
                () -> repository.softDeleteOwned(id, IDENTITY, NOW),
                "UPDATE assets",
                "SET status = :deletedStatus",
                "status = :activeStatus",
                "RETURNING id");
        assertSql(() -> repository.list(IDENTITY, null, null, null, null, 20), ASSET_JSON_ALIASES);
    }

    @Test
    void assetSourceQueriesClassifySessionGenerationResultsAsChat() {
        var repository = new AssetRepository(databaseClient);

        assertSql(
                () -> repository.list(IDENTITY, null, "chat", null, null, 20),
                "CASE",
                "WHEN source = 'creation'",
                "FROM generation_tasks task",
                "task.id = assets.generation_task_id",
                "task.session_id IS NOT NULL",
                "THEN 'chat'",
                "ELSE source",
                "END AS source",
                "END = :source",
                "ORDER BY updated_at DESC, id DESC",
                "LIMIT :fetchLimit");
        verify(lastSpec).bind("source", "chat");

        assertSql(
                () -> repository.sourceFacets(IDENTITY),
                "SELECT effective_source AS facet_key",
                "CASE",
                "WHEN source = 'creation'",
                "FROM generation_tasks task",
                "task.id = assets.generation_task_id",
                "task.session_id IS NOT NULL",
                "THEN 'chat'",
                "GROUP BY effective_source",
                "ORDER BY effective_source");
        verify(lastSpec).bind("activeStatus", CreationValues.ASSET_STATUS_ACTIVE);
    }

    @Test
    void interactionEventQueriesAreIdempotentAndBatchStates() {
        var repository = new InteractionRepository(databaseClient);
        var workId = UUID.randomUUID();

        assertSql(
                () -> repository.share(
                        workId, IDENTITY.ownerId(), IDENTITY.workspaceId(), NOW),
                "INSERT INTO work_interactions",
                "share_count = share_count + (SELECT count(*) FROM changed)");
        assertSql(
                () -> repository.recordView(
                        workId, IDENTITY.ownerId(), IDENTITY.workspaceId(), NOW),
                "INSERT INTO work_interactions",
                "RETURNING 1",
                "view_count = view_count + (SELECT count(*) FROM changed)");
        assertSql(
                () -> repository.states(IDENTITY.ownerId(), List.of(workId)),
                "bool_or(interaction_type = :likeType)",
                "string_to_array(:workIds, ',')::uuid[]",
                "GROUP BY work_id");
    }

    @Test
    void workQueriesReadJsonbAsText() {
        var repository = new WorkRepository(databaseClient);
        var work = work();

        assertSql(() -> repository.insert(work), WORK_JSON_ALIASES);
        assertSql(() -> repository.findById(work.id()), WORK_JSON_ALIASES);
        assertThat(queries.getLast()).contains("deleted_at IS NULL");
        var assetId = UUID.randomUUID();
        assertSql(
                () -> repository.findByPrimaryAssetId(
                        assetId, IDENTITY.ownerId(), IDENTITY.workspaceId()),
                WORK_JSON_ALIASES);
        assertThat(queries.getLast())
                .contains(
                        "primary_asset_id = :primaryAssetId",
                        "owner_id = :ownerId",
                        "workspace_id = :workspaceId",
                        "deleted_at IS NULL",
                        "ORDER BY created_at DESC",
                        "LIMIT 1");
        assertSql(() -> repository.related(work, 12), WORK_JSON_ALIASES);
        assertSql(
                () -> repository.publicByActivity(work.id(), null, 12),
                WORK_JSON_ALIASES);
        assertSql(
                () -> repository.updateStatus(
                        work.id(),
                        CreationValues.CONTENT_STATUS_APPROVED,
                        CreationValues.VISIBILITY_PRIVATE,
                        null,
                        NOW),
                "deleted_at IS NULL");
        assertSql(
                () -> repository.updateCategory(work.id(), "image-design", NOW),
                "deleted_at IS NULL");
        assertSql(
                () -> repository.allFeed(null, null, null, null, null, null, 20),
                "deleted_at IS NULL");
        assertSql(() -> repository.softDelete(work.id(), NOW), "deleted_at = :deletedAt");
    }

    @Test
    void ownerPublishedWorkFeedScopesByOwnerWorkspaceAndPublishedVisibility() {
        var repository = new WorkRepository(databaseClient);

        assertSql(
                () -> repository.ownedPublishedFeed(
                        IDENTITY.ownerId(), IDENTITY.workspaceId(), null, 100),
                WORK_JSON_ALIASES);
        assertThat(queries.getLast())
                .contains(
                        "owner_id = :ownerId",
                        "workspace_id = :workspaceId",
                        "deleted_at IS NULL",
                        "status = :publishedStatus",
                        "visibility = :publicVisibility",
                        "published_at IS NOT NULL",
                        "ORDER BY published_at DESC, id DESC",
                        "LIMIT :fetchLimit");
    }

    @Test
    void publicExploreQueryRequiresPublishedPublicWorksAndBlocksArchivedWorks() {
        var repository = new AssetRepository(databaseClient);

        assertSql(
                () -> repository.explore(
                        "video",
                        new CreationCursor.Position(NOW, UUID.randomUUID()),
                        21),
                "FROM assets a",
                "a.name AS asset_name",
                "LEFT JOIN generation_tasks t",
                "t.owner_id = a.owner_id",
                "t.workspace_id = a.workspace_id",
                "LEFT JOIN LATERAL",
                "candidate.owner_id = a.owner_id",
                "candidate.workspace_id = a.workspace_id",
                "candidate.deleted_at IS NULL",
                "candidate.status = :publishedStatus",
                "candidate.visibility = :publicVisibility",
                "candidate.published_at IS NOT NULL",
                "candidate.unpublished_at IS NULL",
                "ORDER BY candidate.published_at DESC, candidate.id DESC",
                "cover.kind = 'image'",
                "cover.storage_file_id IS NOT NULL",
                "btrim(cover.storage_file_id) <> ''",
                "COALESCE(cover.metadata_jsonb ->> 'artifactStatus',",
                "a.status = :activeStatus",
                "a.source = :creationSource",
                "a.kind IN ('image', 'video', 'audio')",
                "a.storage_file_id IS NOT NULL",
                "btrim(a.storage_file_id) <> ''",
                "COALESCE(a.metadata_jsonb ->> 'artifactStatus',",
                ":displayableArtifactStatus) = :displayableArtifactStatus",
                "a.content_type IS NULL",
                "btrim(a.content_type) = ''",
                "lower(btrim(a.content_type)) LIKE (a.kind || '/%')",
                "NOT EXISTS",
                "FROM works blocked",
                "blocked.owner_id = a.owner_id",
                "blocked.workspace_id = a.workspace_id",
                "blocked.deleted_at IS NOT NULL",
                "blocked.status = :archivedStatus",
                "blocked.unpublished_at IS NOT NULL",
                "(CAST(:mediaType AS varchar) IS NULL OR a.kind = :mediaType)",
                "(a.created_at, a.id) <",
                "ORDER BY a.created_at DESC, a.id DESC",
                "LIMIT :fetchLimit");
        var query = queries.getLast();
        assertThat(query).doesNotContain("a.generation_task_id IS NOT NULL");
        assertThat(query).contains("AND w.id IS NOT NULL");
        assertThat(query).doesNotContain(":categoryKey");
        assertThat(query).doesNotContain("candidate.category_key");
        assertThat(query).doesNotContain("ORDER BY CASE");
        assertThat(query).doesNotContain(":ownerId");
        assertThat(query).doesNotContain(":workspaceId");
        assertThat(query).contains("(t.id IS NULL OR t.status = :succeededTaskStatus)");
        assertThat(query)
                .contains(
                        "COALESCE(NULLIF(btrim(a.prompt), ''), t.prompt) AS prompt",
                        "COALESCE(NULLIF(a.settings_jsonb, '{}'::jsonb), t.settings_jsonb)::text AS settings_json",
                        "t.model_id AS task_model_id",
                        "COALESCE(m.display_name, m.logical_name) AS model_label",
                        "LEFT JOIN ai_models m ON m.id = t.model_id");
        assertThat(query).doesNotContain("metadata_jsonb::text");
        assertThat(query).doesNotContain("AS metadata_json");
        assertThat(query).doesNotContain("storage_files");
        var lateral = query.substring(0, query.indexOf(") w ON TRUE"));
        assertThat(lateral)
                .contains("candidate.status = :publishedStatus")
                .contains("candidate.visibility = :publicVisibility")
                .contains("candidate.published_at IS NOT NULL")
                .contains("candidate.unpublished_at IS NULL");
        var assetVisibility = query.substring(query.indexOf(") w ON TRUE"));
        assertThat(assetVisibility)
                .contains("AND w.id IS NOT NULL")
                .contains("NOT EXISTS")
                .contains("blocked.status = :archivedStatus");
        assertThat(query.indexOf("AND w.id IS NOT NULL"))
                .isGreaterThan(query.indexOf("a.content_type IS NULL"))
                .isLessThan(query.indexOf("(CAST(:mediaType AS varchar) IS NULL OR a.kind = :mediaType)"));
        // 历史生成结果缺少标记时仍展示，直接上传的创作媒体同样按可展示处理。
        assertThat(query).containsPattern(
                "COALESCE\\(a\\.metadata_jsonb ->> 'artifactStatus',\\s+"
                        + ":displayableArtifactStatus\\)\\s+= :displayableArtifactStatus");
        verify(lastSpec).bind("publishedStatus", CreationValues.CONTENT_STATUS_PUBLISHED);
        verify(lastSpec).bind("publicVisibility", CreationValues.VISIBILITY_PUBLIC);
        verify(lastSpec).bind("archivedStatus", CreationValues.CONTENT_STATUS_ARCHIVED);
        verify(lastSpec).bind("mediaType", "video");
        verify(lastSpec).bind("displayableArtifactStatus", "displayable");
        verify(lastSpec).bind("activeStatus", CreationValues.ASSET_STATUS_ACTIVE);
        verify(lastSpec).bind("creationSource", "creation");
        verify(lastSpec).bind("succeededTaskStatus", GenerationTask.Status.SUCCEEDED.getCode());
        verify(lastSpec).bind("fetchLimit", 21);
        verify(lastSpec, never()).bind(eq("categoryKey"), any());
        verify(lastSpec, never()).bindNull("ownerId", String.class);
        verify(lastSpec, never()).bindNull("workspaceId", String.class);
    }

    @Test
    void ownedExploreFeedBindsOnlyTheResolvedOwnerAndWorkspaceBeforePagination() {
        var repository = new AssetRepository(databaseClient);
        var position = new CreationCursor.Position(NOW, UUID.randomUUID());

        assertSql(
                () -> repository.exploreOwned(
                        IDENTITY.ownerId(), IDENTITY.workspaceId(), "audio", position, 21),
                "a.owner_id = :ownerId",
                "a.workspace_id = :workspaceId",
                "LEFT JOIN LATERAL",
                "CAST(:cursorTime AS timestamptz) IS NULL",
                "ORDER BY a.created_at DESC, a.id DESC",
                "LIMIT :fetchLimit");
        var query = queries.getLast();
        assertThat(query).doesNotContain(":publishedStatus");
        assertThat(query).doesNotContain(":publicVisibility");
        assertThat(query).doesNotContain(":categoryKey");
        assertThat(query).doesNotContain(":archivedStatus");
        assertThat(query).doesNotContain("NOT EXISTS");
        assertThat(query).doesNotContain("a.generation_task_id IS NOT NULL");
        assertThat(query).doesNotContain("candidate.category_key");
        var lateralWhere = query.substring(
                query.indexOf("FROM works candidate"), query.indexOf("ORDER BY candidate.updated_at"));
        assertThat(lateralWhere)
                .contains("candidate.owner_id = a.owner_id")
                .contains("candidate.workspace_id = a.workspace_id")
                .contains("candidate.deleted_at IS NULL");
        assertThat(query.indexOf("a.owner_id = :ownerId"))
                .isLessThan(query.indexOf("(a.created_at, a.id) <"));
        assertThat(query.indexOf("a.owner_id = :ownerId"))
                .isLessThan(query.indexOf("ORDER BY a.created_at"));
        assertThat(query.indexOf("a.workspace_id = :workspaceId"))
                .isLessThan(query.indexOf("(a.created_at, a.id) <"));
        assertThat(query)
                .contains(
                        "COALESCE(NULLIF(btrim(a.prompt), ''), t.prompt) AS prompt",
                        "COALESCE(NULLIF(a.settings_jsonb, '{}'::jsonb), t.settings_jsonb)::text AS settings_json",
                        "t.model_id AS task_model_id",
                        "COALESCE(m.display_name, m.logical_name) AS model_label",
                        "LEFT JOIN ai_models m ON m.id = t.model_id");
        assertThat(query).doesNotContain("metadata_jsonb::text");
        assertThat(query).doesNotContain("AS metadata_json");
        verify(lastSpec).bind("ownerId", IDENTITY.ownerId());
        verify(lastSpec).bind("workspaceId", IDENTITY.workspaceId());
        verify(lastSpec).bind("mediaType", "audio");
        verify(lastSpec, never()).bind(eq("publishedStatus"), any());
        verify(lastSpec, never()).bind(eq("publicVisibility"), any());
        verify(lastSpec, never()).bind(eq("categoryKey"), any());
        verify(lastSpec, never()).bindNull("ownerId", String.class);
        verify(lastSpec, never()).bindNull("workspaceId", String.class);
    }

    @Test
    void assetInsertKeepsExplicitHiddenAndDerivesDisplayableArtifactStatusOnTheServer() {
        var repository = new AssetRepository(databaseClient);

        repository.insert(asset(
                UUID.randomUUID(),
                "file-1",
                "image",
                "image/png",
                Map.of("artifactStatus", "hidden", "modelId", "model-1")));
        assertThat(capturedMetadata())
                .contains("\"artifactStatus\":\"hidden\"")
                .contains("\"modelId\":\"model-1\"");

        repository.insert(asset(
                UUID.randomUUID(),
                "file-1",
                "image",
                "image/png",
                Map.of("artifactStatus", "displayable")));
        assertThat(capturedMetadata()).contains("\"artifactStatus\":\"displayable\"");

        repository.insert(asset(UUID.randomUUID(), "file-1", "image", "image/png", Map.of()));
        assertThat(capturedMetadata()).contains("\"artifactStatus\":\"displayable\"");

        repository.insert(asset(UUID.randomUUID(), "file-1", "image", null, Map.of()));
        assertThat(capturedMetadata()).contains("\"artifactStatus\":\"displayable\"");

        repository.insert(asset(null, "file-1", "image", "image/png", Map.of()));
        assertThat(capturedMetadata()).contains("\"artifactStatus\":\"displayable\"");

        repository.insert(asset(
                null,
                "file-1",
                "image",
                "image/png",
                Map.of("artifactStatus", "displayable")));
        assertThat(capturedMetadata()).contains("\"artifactStatus\":\"displayable\"");

        repository.insert(asset(null, null, "image", "image/png", Map.of()));
        assertThat(capturedMetadata()).contains("\"artifactStatus\":\"hidden\"");

        repository.insert(asset(UUID.randomUUID(), "file-1", "image", "application/json", Map.of()));
        assertThat(capturedMetadata()).contains("\"artifactStatus\":\"hidden\"");

        repository.insert(asset(UUID.randomUUID(), "file-1", "image", "video/mp4", Map.of()));
        assertThat(capturedMetadata()).contains("\"artifactStatus\":\"hidden\"");

        repository.insert(asset(UUID.randomUUID(), null, "video", "video/mp4", Map.of()));
        assertThat(capturedMetadata()).contains("\"artifactStatus\":\"hidden\"");

        repository.insert(asset(UUID.randomUUID(), "file-1", "document", "application/pdf", Map.of()));
        assertThat(capturedMetadata()).contains("\"artifactStatus\":\"hidden\"");
    }

    @Test
    void generationTaskRetryPersistsNormalizedSettings() {
        var repository = new GenerationTaskStore(databaseClient);

        repository.retry(
                UUID.randomUUID(),
                false,
                null,
                UUID.randomUUID(),
                Map.of("resolution", "720P"));

        assertThat(queries.getLast())
                .contains("settings_jsonb = CAST(:settingsJson AS jsonb)");
        verify(lastSpec).bind("settingsJson", "{\"resolution\":\"720P\"}");
    }

    @Test
    void generationTaskRetryAfterFailurePreservesUnknownProviderState() {
        var repository = new GenerationTaskStore(databaseClient);
        var taskId = UUID.randomUUID();
        var attemptId = UUID.randomUUID();

        repository.retryAfterFailure(
                taskId,
                attemptId,
                List.of(GenerationTask.Status.DISPATCHING),
                "generation-provider-timeout",
                "供应商请求超时。",
                true,
                true,
                "provider-task-1",
                NOW);

        assertThat(queries.getLast())
                .contains("provider_request_sent = :providerRequestSent")
                .contains("CASE WHEN :preserveProviderReference")
                .contains("COALESCE(:providerTaskId, provider_task_id)");
        verify(lastSpec).bind("providerRequestSent", true);
        verify(lastSpec).bind("preserveProviderReference", true);
        verify(lastSpec).bind("providerTaskId", "provider-task-1");
    }

    @Test
    void generationTaskListFiltersBySessionBeforePagination() {
        var repository = new GenerationTaskStore(databaseClient);
        var sessionId = UUID.randomUUID();

        assertSql(
                () -> repository.listMine(
                        IDENTITY.ownerId(), IDENTITY.workspaceId(), sessionId, null, 21),
                "CAST(:sessionId AS uuid) IS NULL",
                "session_id = CAST(:sessionId AS uuid)");
        var query = queries.getLast();
        assertThat(query.indexOf("session_id = CAST(:sessionId AS uuid)"))
                .isLessThan(query.indexOf("ORDER BY created_at DESC"))
                .isLessThan(query.indexOf("LIMIT :limit"));
        verify(lastSpec).bind("sessionId", sessionId);
    }

    @Test
    void generationTaskFailedListIncludesFailedAndCancelled() {
        var repository = new GenerationTaskStore(databaseClient);

        assertSql(
                () -> repository.listFailed(null, 21),
                "status IN (:status0,:status1)");
        verify(lastSpec).bind("status0", "failed");
        verify(lastSpec).bind("status1", "cancelled");
    }

    @Test
    void generationTaskActiveCountScopesByOwnerWorkspaceAndOpenStatuses() {
        var repository = new GenerationTaskStore(databaseClient);

        assertSql(
                () -> repository.countActiveByOwner("alice", "workspace-a"),
                "SELECT COUNT(*) AS active_count",
                "owner_id = :ownerId",
                "workspace_id = :workspaceId",
                "status IN ('queued', 'retry_queued', 'dispatching',",
                "'provider_running', 'downloading', 'archiving')");

        verify(lastSpec).bind("ownerId", "alice");
        verify(lastSpec).bind("workspaceId", "workspace-a");
    }

    @Test
    void generationTaskRecoveryCursorUsesKeysetAfterBoundary() {
        var repository = new GenerationTaskStore(databaseClient);
        var afterCreatedAt = NOW.minusSeconds(60);
        var afterId = UUID.randomUUID();

        assertSql(
                () -> repository.listRecoverableAfter(NOW, afterCreatedAt, afterId, 200),
                "WHERE status IN ('queued', 'retry_queued', 'dispatching',",
                "COALESCE(started_at, created_at) < CAST(:olderThan AS timestamptz)",
                "AND (created_at, id) > (CAST(:afterCreatedAt AS timestamptz), CAST(:afterId AS uuid))",
                "ORDER BY created_at, id",
                "LIMIT :limit");

        verify(lastSpec).bind("afterId", afterId);
        verify(lastSpec).bind("limit", 200);
    }

    @Test
    void generationErrorNotesUseErrorCodeAsTheSharedKey() {
        var repository = new GenerationTaskStore(databaseClient);

        assertSql(
                () -> repository.findErrorNotesByErrorCodes(List.of("generation-x")),
                "FROM generation_error_notes",
                "error_code IN (:errorCodes)");
        assertSql(
                () -> repository.upsertErrorNote("generation-x", "排查建议", "admin", NOW),
                "INSERT INTO generation_error_notes",
                "ON CONFLICT (error_code) DO UPDATE",
                "RETURNING",
                "error_code, note, updated_by, updated_at");
        assertSql(
                () -> repository.deleteErrorNote("generation-x"),
                "DELETE FROM generation_error_notes WHERE error_code = :errorCode");
        verify(lastSpec).bind("errorCode", "generation-x");
    }

    @Test
    void activityWorksRequireApprovedSubmissionsAndPublishedPublicWorks() {
        var repository = new WorkRepository(databaseClient);
        var activityId = UUID.randomUUID();

        assertSql(
                () -> repository.publicByActivity(
                        activityId, new CreationCursor.Position(NOW, UUID.randomUUID()), 21),
                "JOIN activity_submissions s",
                "s.work_id = w.id",
                "s.activity_id = :activityId",
                "s.status = :approvedStatus",
                "w.deleted_at IS NULL",
                "w.status = :publishedStatus",
                "w.visibility = :publicVisibility",
                "w.published_at IS NOT NULL",
                "(w.published_at, w.id) <",
                "ORDER BY w.published_at DESC, w.id DESC",
                "LIMIT :fetchLimit");
        assertThat(queries.getLast()).doesNotContain("w.activity_id = :activityId");
    }

    @Test
    void activityWritesCarryCategoryOfficialStateAndPrizes() {
        var repository = new ActivityRepository(databaseClient);
        var activity = activity();

        assertSql(
                () -> repository.insert(activity),
                "category_key",
                "official",
                "prizes",
                "RETURNING id, owner_id");
        assertSql(
                () -> repository.updateContent(activity, NOW),
                "UPDATE activities",
                "category_key = :categoryKey",
                "official = :official",
                "prizes = :prizes",
                "status NOT IN (:publishedStatus, :approvedStatus, :archivedStatus)");
    }

    @Test
    void activityStatusUpdateRequiresTheExpectedStatus() {
        var repository = new ActivityRepository(databaseClient);
        var activityId = UUID.randomUUID();

        assertSql(
                () -> repository.updateStatus(
                        activityId,
                        CreationValues.CONTENT_STATUS_DRAFT,
                        CreationValues.CONTENT_STATUS_APPROVED,
                        CreationValues.VISIBILITY_PRIVATE,
                        NOW),
                "WHERE id = :id",
                "status = :expectedStatus",
                "RETURNING id, owner_id");
        verify(lastSpec).bind("expectedStatus", CreationValues.CONTENT_STATUS_DRAFT);
    }

    @Test
    void activityFeedFiltersOfficialPublishedPublicActivitiesBeforePagination() {
        var repository = new ActivityRepository(databaseClient);

        assertSql(
                () -> repository.feed(null, null, null, 20),
                "FROM activities",
                "status = :publishedStatus",
                "visibility = :publicVisibility",
                "official = TRUE",
                "(CAST(:categoryKey AS varchar) IS NULL OR category_key = :categoryKey)",
                "(COALESCE(starts_at, created_at), id) <",
                "ORDER BY COALESCE(starts_at, created_at) DESC, id DESC",
                "LIMIT :fetchLimit");
        var query = queries.getLast();
        assertThat(query.indexOf("official = TRUE"))
                .isGreaterThan(query.indexOf("WHERE status = :publishedStatus"))
                .isLessThan(query.indexOf("ORDER BY COALESCE(starts_at, created_at)"));
        assertThat(query.indexOf("LIMIT :fetchLimit"))
                .isGreaterThan(query.indexOf("ORDER BY COALESCE(starts_at, created_at)"));
    }

    @Test
    void workActivityFiltersUseApprovedSubmissionsAsTheSingleSource() {
        var repository = new WorkRepository(databaseClient);
        var activityId = UUID.randomUUID();
        var work = work();

        assertSql(
                () -> repository.allFeed(null, null, activityId, null, null, null, 20),
                "EXISTS (",
                "FROM activity_submissions submission",
                "submission.status = :approvedSubmissionStatus");
        assertSql(
                () -> repository.related(work, 12),
                "JOIN activity_submissions related_submission",
                "source_submission.work_id = :sourceId",
                "related_submission.status = :approvedSubmissionStatus");
    }

    @Test
    void administrativeActivityFeedFiltersStatusBeforePagination() {
        var repository = new ActivityRepository(databaseClient);

        assertSql(
                () -> repository.allFeed(null, null, "draft", null, 20),
                "FROM activities",
                "(CAST(:status AS varchar) IS NULL OR status = :status)",
                "ORDER BY updated_at DESC, id DESC",
                "LIMIT :fetchLimit");
        var query = queries.getLast();
        assertThat(query.indexOf("status = :status"))
                .isLessThan(query.indexOf("ORDER BY updated_at"))
                .isLessThan(query.indexOf("LIMIT :fetchLimit"));
    }

    @Test
    void activitySubmissionQueueUsesCursorAndReviewIsConditional() {
        var repository = new ActivitySubmissionRepository(databaseClient);
        var activityId = UUID.randomUUID();
        var submissionId = UUID.randomUUID();

        assertSql(
                () -> repository.listAll(
                        activityId,
                        null,
                        CreationValues.SUBMISSION_STATUS_SUBMITTED,
                        new CreationCursor.Position(NOW, submissionId),
                        21),
                "submitted_at, id",
                "CAST(:status AS varchar) IS NULL",
                "CAST(:q AS varchar) IS NULL",
                "LIMIT :fetchLimit");
        assertSql(
                () -> repository.review(
                        activityId,
                        submissionId,
                        CreationValues.SUBMISSION_STATUS_APPROVED,
                        "通过",
                        NOW,
                        NOW),
                "status = :submittedStatus",
                "review_note = :reviewNote",
                "RETURNING id");
    }

    @Test
    void templateQueriesReadJsonbAsText() {
        var repository = new TemplateRepository(databaseClient);
        var template = template();

        assertSql(() -> repository.findById(template.id()), TEMPLATE_JSON_ALIASES);
        assertSql(() -> repository.feed(null, null, null, null, 20), TEMPLATE_JSON_ALIASES);
        assertSql(
                () -> repository.ownedFeed("alice", "workspace-a", null, null, null, 20),
                TEMPLATE_JSON_ALIASES);
    }

    @Test
    void ownedTemplateFeedScopesToOwnerAndWorkspaceBeforePagination() {
        var repository = new TemplateRepository(databaseClient);

        assertSql(
                () -> repository.ownedFeed(
                        "alice", "workspace-a", "video", "submitted", null, 20),
                "WHERE owner_id = :ownerId",
                "AND workspace_id = :workspaceId",
                "AND (CAST(:status AS varchar) IS NOT NULL OR status <> 'archived')",
                "AND (CAST(:status AS varchar) IS NULL OR status = :status)",
                "AND (CAST(:mediaType AS varchar) IS NULL OR media_type = :mediaType)",
                "ORDER BY updated_at DESC, id DESC",
                "LIMIT :fetchLimit");
        var query = queries.getLast();
        assertThat(query.indexOf("status <> 'archived'"))
                .isLessThan(query.indexOf("CAST(:cursorTime AS timestamptz)"));
        assertThat(query.indexOf("media_type = :mediaType"))
                .isLessThan(query.indexOf("ORDER BY updated_at"));
        assertThat(query.indexOf("status = :status"))
                .isLessThan(query.indexOf("LIMIT :fetchLimit"));
    }

    @Test
    void ownedTemplateFeedDefaultsToNonArchivedAndStillSupportsExplicitArchivedStatus() {
        var repository = new TemplateRepository(databaseClient);

        assertSql(
                () -> repository.ownedFeed("alice", "workspace-a", null, null, null, 20),
                "AND (CAST(:status AS varchar) IS NOT NULL OR status <> 'archived')",
                "AND (CAST(:status AS varchar) IS NULL OR status = :status)");
        verify(lastSpec).bindNull("status", String.class);

        assertSql(
                () -> repository.ownedFeed("alice", "workspace-a", null, "archived", null, 20),
                "AND (CAST(:status AS varchar) IS NOT NULL OR status <> 'archived')",
                "AND (CAST(:status AS varchar) IS NULL OR status = :status)");
        verify(lastSpec).bind("status", "archived");
    }

    @Test
    void templateFeedRequiresPublishedPublicTemplates() {
        var repository = new TemplateRepository(databaseClient);

        assertSql(
                () -> repository.feed(null, null, null, null, 20),
                "status = :publishedStatus",
                "visibility = :publicVisibility",
                "published_at IS NOT NULL");
        assertThat(queries.getLast()).doesNotContain("status <> 'archived'");
    }

    @Test
    void templateFeedsFilterMediaTypeBeforePagination() {
        var repository = new TemplateRepository(databaseClient);

        assertSql(
                () -> repository.feed(null, null, "audio", null, 20),
                "(CAST(:mediaType AS varchar) IS NULL OR media_type = :mediaType)",
                "LIMIT :fetchLimit");
        var publicQuery = queries.getLast();
        assertThat(publicQuery.indexOf("media_type = :mediaType"))
                .isLessThan(publicQuery.indexOf("ORDER BY published_at"))
                .isLessThan(publicQuery.indexOf("LIMIT :fetchLimit"));

        assertSql(
                () -> repository.allFeed(null, null, "video", null, null, 20),
                "(CAST(:mediaType AS varchar) IS NULL OR media_type = :mediaType)",
                "LIMIT :fetchLimit");
        var administrativeQuery = queries.getLast();
        assertThat(administrativeQuery).doesNotContain("status <> 'archived'");
        assertThat(administrativeQuery.indexOf("media_type = :mediaType"))
                .isLessThan(administrativeQuery.indexOf("ORDER BY updated_at"));
    }

    @Test
    void administrativeTemplateFeedFiltersStatusBeforePagination() {
        var repository = new TemplateRepository(databaseClient);

        assertSql(
                () -> repository.allFeed(null, null, null, "submitted", null, 20),
                "(CAST(:status AS varchar) IS NULL OR status = :status)");
        var query = queries.getLast();
        assertThat(query.indexOf("status = :status"))
                .isLessThan(query.indexOf("ORDER BY updated_at"))
                .isLessThan(query.indexOf("LIMIT :fetchLimit"));
    }

    @Test
    void templateRejectionPersistsTheReviewNoteAndRequiresSubmittedState() {
        var repository = new TemplateRepository(databaseClient);

        assertSql(
                () -> repository.reject(UUID.randomUUID(), "内容不合规", NOW),
                "status = :rejectedStatus",
                "visibility = :privateVisibility",
                "published_at = NULL",
                "metadata_jsonb = CASE",
                "COALESCE(metadata_jsonb, '{}'::jsonb) - 'reviewNote'",
                "jsonb_set(",
                "'{reviewNote}'",
                "to_jsonb(CAST(:reviewNote AS varchar))",
                "WHERE id = :id",
                "status = :submittedStatus",
                "RETURNING id");
    }

    @Test
    void templateStatusTransitionClearsTheReviewNote() {
        var repository = new TemplateRepository(databaseClient);

        assertSql(
                () -> repository.updateStatus(
                        UUID.randomUUID(),
                        CreationValues.CONTENT_STATUS_DRAFT,
                        CreationValues.CONTENT_STATUS_SUBMITTED,
                        CreationValues.VISIBILITY_PRIVATE,
                        null,
                        NOW),
                "UPDATE creation_templates",
                "SET status = :status",
                "visibility = :visibility",
                "metadata_jsonb = COALESCE(metadata_jsonb, '{}'::jsonb) - 'reviewNote'",
                "WHERE id = :id");
        verify(lastSpec).bind("status", CreationValues.CONTENT_STATUS_SUBMITTED);
        verify(lastSpec).bind("visibility", CreationValues.VISIBILITY_PRIVATE);
    }

    @Test
    void approveAndPublishUsesOneAtomicConditionalStatement() {
        var repository = new TemplateRepository(databaseClient);

        assertSql(
                () -> repository.approveAndPublish(UUID.randomUUID(), NOW),
                "UPDATE creation_templates",
                "status = :publishedStatus",
                "visibility = :publicVisibility",
                "WHERE id = :id",
                "status = :submittedStatus",
                "RETURNING id");

        assertThat(queries).hasSize(1);
        verify(lastSpec).bind("submittedStatus", CreationValues.CONTENT_STATUS_SUBMITTED);
        verify(lastSpec).bind("publishedStatus", CreationValues.CONTENT_STATUS_PUBLISHED);
    }

    @Test
    void publicTemplateFeedExcludesAudioLegacyRows() {
        var repository = new TemplateRepository(databaseClient);

        assertSql(
                () -> repository.feed(null, null, null, null, 20),
                "SELECT id, owner_id, workspace_id, name, title, description, media_type, operation, tool_mode",
                "media_type IN ('image', 'video')",
                "SELECT COUNT(*) FROM generation_tasks used_tasks",
                "ORDER BY published_at DESC, id DESC");
    }

    @Test
    void ownerTemplateUpdateRequiresOwnerWorkspaceAndEditableStatus() {
        var repository = new TemplateRepository(databaseClient);
        var template = template();

        assertSql(
                () -> repository.updateOwnedContent(template, NOW),
                TEMPLATE_JSON_ALIASES);
        var update = queries.getLast();
        assertThat(update)
                .contains(
                        "UPDATE creation_templates",
                        "SET title = :title",
                        "description = :description",
                        "category_key = :categoryKey",
                        "prompt = :prompt",
                        "settings_jsonb = CAST(:settings AS jsonb)",
                        "cover_asset_id = CAST(:coverAssetId AS uuid)",
                        "tags_jsonb = CAST(:tags AS jsonb)",
                        "WHERE id = :id",
                        "owner_id = :ownerId",
                        "workspace_id = :workspaceId",
                        "AND status = :expectedStatus",
                        "AND (status IN (:draftStatus, :rejectedStatus, :approvedStatus)",
                        "OR (status = :publishedStatus AND visibility = :privateVisibility))",
                        "updated_at = :updatedAt");
        assertThat(update).doesNotContain("media_type = :mediaType");
        assertThat(update).doesNotContain("parameter_schema_jsonb =");
        verify(lastSpec).bind("ownerId", IDENTITY.ownerId());
        verify(lastSpec).bind("workspaceId", IDENTITY.workspaceId());
        verify(lastSpec).bind("draftStatus", CreationValues.CONTENT_STATUS_DRAFT);
        verify(lastSpec).bind("rejectedStatus", CreationValues.CONTENT_STATUS_REJECTED);
        verify(lastSpec).bind("approvedStatus", CreationValues.CONTENT_STATUS_APPROVED);
        verify(lastSpec).bind("publishedStatus", CreationValues.CONTENT_STATUS_PUBLISHED);
        verify(lastSpec).bind("privateVisibility", CreationValues.VISIBILITY_PRIVATE);
    }

    @Test
    void administrativeTemplateUpdateAllowsOnlyPrivatelyPublishedTemplates() {
        var repository = new TemplateRepository(databaseClient);

        assertSql(
                () -> repository.updateContent(template(), NOW),
                "UPDATE creation_templates",
                "SET title = :title",
                "WHERE id = :id",
                "AND status = :expectedStatus",
                "AND (status NOT IN (:publishedStatus, :archivedStatus)",
                "OR (status = :publishedStatus AND visibility = :privateVisibility))",
                "RETURNING id");
        verify(lastSpec).bind("publishedStatus", CreationValues.CONTENT_STATUS_PUBLISHED);
        verify(lastSpec).bind("archivedStatus", CreationValues.CONTENT_STATUS_ARCHIVED);
        verify(lastSpec).bind("privateVisibility", CreationValues.VISIBILITY_PRIVATE);
    }

    @Test
    void subjectQueriesReadJsonbAsText() {
        var repository = new SubjectRepository(databaseClient);
        var subject = subject();

        assertSql(() -> repository.findById(subject.id()), SUBJECT_JSON_ALIASES);
        assertSql(
                () -> repository.listMine(
                        IDENTITY.ownerId(), IDENTITY.workspaceId(), null, 20),
                SUBJECT_JSON_ALIASES);
        assertSql(
                () -> repository.insert(subject),
                withSubjectAliases(
                        "INSERT INTO subjects",
                        "CAST(:avatarAssetId AS uuid)",
                        "CAST(:tags AS jsonb)"));
        assertSql(
                () -> repository.update(subject),
                withSubjectAliases(
                        "UPDATE subjects",
                        "WHERE id = :id",
                        "owner_id = :ownerId",
                        "workspace_id = :workspaceId",
                        "status <> :archivedStatus"));
        assertSql(
                () -> repository.archive(
                        subject.id(), IDENTITY.ownerId(), IDENTITY.workspaceId(), NOW),
                withSubjectAliases(
                        "SET status = :archivedStatus",
                        "owner_id = :ownerId",
                        "workspace_id = :workspaceId"));
    }

    @Test
    void interactionRemovalAlwaysReturnsAnInactiveState() {
        var repository = new InteractionRepository(databaseClient);
        var workId = UUID.randomUUID();

        assertSql(
                () -> repository.removeLike(workId, IDENTITY.ownerId(), NOW),
                "RETURNING like_count AS counter, FALSE AS active");
        assertThat(queries.getLast()).doesNotContain("EXISTS");
        verify(lastSpec).bind("workId", workId);
        verify(lastSpec).bind("ownerId", IDENTITY.ownerId());
        verify(lastSpec).bind("interactionType", CreationValues.INTERACTION_LIKE);
        verify(lastSpec, never()).bind(eq("id"), any());
        verify(lastSpec, never()).bind(eq("workspaceId"), any());
        verify(lastSpec, never()).bind(eq("metadata"), any());
        verify(lastSpec, never()).bind(eq("createdAt"), any());

        assertSql(
                () -> repository.removeFavorite(workId, IDENTITY.ownerId(), NOW),
                "RETURNING favorite_count AS counter, FALSE AS active");
        assertThat(queries.getLast()).doesNotContain("EXISTS");
        verify(lastSpec).bind("workId", workId);
        verify(lastSpec).bind("ownerId", IDENTITY.ownerId());
        verify(lastSpec).bind("interactionType", CreationValues.INTERACTION_FAVORITE);
        verify(lastSpec, never()).bind(eq("id"), any());
        verify(lastSpec, never()).bind(eq("workspaceId"), any());
        verify(lastSpec, never()).bind(eq("metadata"), any());
        verify(lastSpec, never()).bind(eq("createdAt"), any());
    }

    @Test
    void voiceDispatchesUseJsonbAliasesAndScopedOwnership() {
        var repository = new VoiceRepository(databaseClient);
        var voice = voice();

        assertSql(
                () -> repository.insert(voice),
                "INSERT INTO voice_profiles",
                "CAST(:sourceAssetId AS uuid)",
                "CAST(:metadata AS jsonb)",
                "metadata_jsonb::text AS metadata_json");
        assertSql(
                () -> repository.listMine(
                        IDENTITY.ownerId(), IDENTITY.workspaceId(), null, 21),
                "owner_id = :ownerId",
                "workspace_id = :workspaceId",
                "metadata_jsonb::text AS metadata_json",
                "LIMIT :fetchLimit");
        assertSql(
                () -> repository.listPublic(
                        new CreationCursor.Position(NOW, voice.id()), 21),
                "status = :activeStatus",
                "visibility = :publicVisibility",
                "updated_at DESC, id DESC",
                "LIMIT :fetchLimit");
        var publicQuery = queries.getLast();
        assertThat(publicQuery).doesNotContain("owner_id = :ownerId");
        assertThat(publicQuery).doesNotContain("workspace_id = :workspaceId");

        assertSql(
                () -> repository.listAll(null, 21),
                "FROM voice_profiles",
                "ORDER BY updated_at DESC, id DESC",
                "LIMIT :fetchLimit");
        assertThat(queries.getLast()).doesNotContain(":ownerId");
        assertThat(queries.getLast()).doesNotContain(":workspaceId");
    }

    @Test
    void voiceWritesKeepProviderIdentityImmutableAndDisableByStatus() {
        var repository = new VoiceRepository(databaseClient);
        var voice = voice();

        assertSql(
                () -> repository.updateContent(voice),
                "SET name = :name",
                "consent_reference = :consentReference",
                "design_prompt = :designPrompt",
                "metadata_jsonb = CAST(:metadata AS jsonb)",
                "WHERE id = :id",
                "owner_id = :ownerId",
                "workspace_id = :workspaceId",
                "status <> :disabledStatus");
        var update = queries.getLast();
        assertThat(update).doesNotContain("provider = :provider");
        assertThat(update).doesNotContain("provider_model_id =");
        assertThat(update).doesNotContain("provider_voice_id =");
        assertThat(update).doesNotContain("kind = :kind");
        assertThat(update).doesNotContain("visibility = :visibility");

        assertSql(
                () -> repository.archive(
                        voice.id(), IDENTITY.ownerId(), IDENTITY.workspaceId(), NOW),
                "UPDATE voice_profiles",
                "SET status = :archivedStatus",
                "visibility = :privateVisibility",
                "owner_id = :ownerId",
                "workspace_id = :workspaceId");
        assertThat(queries.getLast()).doesNotContain("DELETE FROM");

        assertSql(
                () -> repository.publish(voice.id(), NOW),
                "SET visibility = :publicVisibility",
                "status = :activeStatus");
        assertSql(
                () -> repository.disable(voice.id(), NOW),
                "SET status = :disabledStatus",
                "visibility = :privateVisibility");
        var disable = queries.getLast();
        assertThat(disable).doesNotContain("DELETE FROM");
        assertThat(disable).doesNotContain("owner_id = :ownerId");
    }

    @Test
    void voiceSchemaEnforcesProviderVisibilityAndLengthRules() throws Exception {
        var resource = new org.springframework.core.io.ClassPathResource("schema-postgresql.sql");
        String schema;
        try (var input = resource.getInputStream()) {
            schema = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertThat(schema)
                .contains("CREATE TABLE IF NOT EXISTS voice_profiles")
                .contains("CHECK (kind IN ('SYSTEM', 'CLONED', 'DESIGNED'))")
                .contains("CHECK (provider = 'qwen')")
                .contains("CHECK (status IN ('PENDING', 'ACTIVE', 'REJECTED', 'DISABLED', 'ARCHIVED'))")
                .contains("ALTER TABLE voice_profiles DROP CONSTRAINT IF EXISTS voice_profiles_status_check")
                .contains("CHECK (visibility IN ('private', 'public'))")
                .contains("UNIQUE (owner_id, workspace_id, name)")
                .contains("source_asset_id UUID REFERENCES assets (id)");
    }

    private void assertSql(Runnable operation, String... fragments) {
        var before = queries.size();
        operation.run();
        assertThat(queries).hasSize(before + 1);
        assertThat(queries.getLast()).contains(fragments);
    }

    private static String[] withSubjectAliases(String... fragments) {
        return Stream.concat(Arrays.stream(fragments), Arrays.stream(SUBJECT_JSON_ALIASES))
                .toArray(String[]::new);
    }

    private static DatabaseClient.GenericExecuteSpec executeSpec() {
        var spec = mock(DatabaseClient.GenericExecuteSpec.class);
        lenient().when(spec.bind(anyString(), any())).thenReturn(spec);
        lenient().when(spec.bindNull(anyString(), any(Class.class))).thenReturn(spec);
        lenient().when(spec.map(ArgumentMatchers.<BiFunction<Row, RowMetadata, Object>>any()))
                .thenReturn(new EmptyRows<>());
        return spec;
    }

    private record EmptyRows<T>() implements RowsFetchSpec<T> {

        @Override
        public Mono<T> one() {
            return Mono.empty();
        }

        @Override
        public Mono<T> first() {
            return Mono.empty();
        }

        @Override
        public Flux<T> all() {
            return Flux.empty();
        }
    }

    private String capturedMetadata() {
        var metadata = ArgumentCaptor.forClass(Object.class);
        verify(lastSpec).bind(eq("metadata"), metadata.capture());
        return (String) metadata.getValue();
    }

    private static Asset asset() {
        return asset(UUID.randomUUID(), "file-1", "image", "image/png", Map.of());
    }

    private static Asset asset(
            UUID generationTaskId,
            String storageFileId,
            String kind,
            String contentType,
            Map<String, Object> metadata) {
        return new Asset(
                UUID.randomUUID(),
                IDENTITY.ownerId(),
                IDENTITY.workspaceId(),
                kind,
                "creation",
                storageFileId,
                generationTaskId,
                null,
                "result",
                null,
                "prompt",
                Map.of(),
                contentType,
                42L,
                null,
                null,
                null,
                List.of(),
                metadata,
                CreationValues.ASSET_STATUS_ACTIVE,
                NOW,
                NOW);
    }

    private static Work work() {
        return new Work(
                UUID.randomUUID(),
                IDENTITY.ownerId(),
                IDENTITY.workspaceId(),
                "work",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                List.of(),
                Map.of(),
                CreationValues.CONTENT_STATUS_PUBLISHED,
                CreationValues.VISIBILITY_PUBLIC,
                0,
                0,
                0,
                0,
                0,
                NOW,
                NOW,
                NOW);
    }

    private static Activity activity() {
        return new Activity(
                UUID.randomUUID(),
                IDENTITY.ownerId(),
                IDENTITY.workspaceId(),
                "activity",
                "description",
                "image-design",
                "rules",
                null,
                null,
                CreationValues.CONTENT_STATUS_DRAFT,
                CreationValues.VISIBILITY_PRIVATE,
                true,
                NOW.plusSeconds(3600),
                NOW.plusSeconds(7200),
                NOW,
                NOW);
    }

    private static Template template() {
        return new Template(
                UUID.randomUUID(),
                IDENTITY.ownerId(),
                IDENTITY.workspaceId(),
                "template",
                "Template",
                null,
                "image",
                null,
                "prompt",
                Map.of(),
                Map.of(),
                null,
                List.of(),
                Map.of(),
                CreationValues.CONTENT_STATUS_PUBLISHED,
                CreationValues.VISIBILITY_PUBLIC,
                NOW,
                NOW,
                NOW);
    }

    private static Subject subject() {
        return new Subject(
                UUID.randomUUID(),
                IDENTITY.ownerId(),
                IDENTITY.workspaceId(),
                "subject",
                null,
                "character",
                null,
                List.of(),
                Map.of(),
                "active",
                CreationValues.VISIBILITY_PRIVATE,
                NOW,
                NOW);
    }

    private static VoiceProfile voice() {
        return new VoiceProfile(
                UUID.randomUUID(),
                IDENTITY.ownerId(),
                IDENTITY.workspaceId(),
                "voice",
                CreationValues.VOICE_KIND_CLONED,
                CreationValues.VOICE_PROVIDER_QWEN,
                "qwen-tts-model",
                "provider-voice",
                CreationValues.VOICE_STATUS_ACTIVE,
                CreationValues.VISIBILITY_PRIVATE,
                UUID.randomUUID(),
                "consent-1",
                null,
                Map.of(),
                NOW,
                NOW,
                NOW);
    }
}
