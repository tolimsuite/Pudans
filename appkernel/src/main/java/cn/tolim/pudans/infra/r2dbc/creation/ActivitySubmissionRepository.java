package cn.tolim.pudans.infra.r2dbc.creation;

import cn.tolim.pudans.contract.creation.CreationValues;
import cn.tolim.pudans.contract.creation.ActivitySubmission;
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
public class ActivitySubmissionRepository {

    private static final String INSERT_SQL = """
            INSERT INTO activity_submissions (
                id, activity_id, work_id, owner_id, workspace_id, status,
                review_note, submitted_at, reviewed_at, created_at, updated_at)
            VALUES (
                :id, :activityId, :workId, :ownerId, :workspaceId, :status,
                :reviewNote, :submittedAt, :reviewedAt, :createdAt, :updatedAt)
            RETURNING id, activity_id, work_id, owner_id, workspace_id, status,
                review_note, submitted_at, reviewed_at, created_at, updated_at
            """;

    private static final String FIND_SQL = """
            SELECT id, activity_id, work_id, owner_id, workspace_id, status,
                review_note, submitted_at, reviewed_at, created_at, updated_at
            FROM activity_submissions
            WHERE activity_id = :activityId AND work_id = :workId
            """;

    private static final String LIST_MINE_SQL = """
            SELECT id, activity_id, work_id, owner_id, workspace_id, status,
                review_note, submitted_at, reviewed_at, created_at, updated_at
            FROM activity_submissions
            WHERE activity_id = :activityId
                AND owner_id = :ownerId AND workspace_id = :workspaceId
            ORDER BY submitted_at DESC, id DESC
            """;

    private static final String FIND_ONE_SQL = """
            SELECT id, activity_id, work_id, owner_id, workspace_id, status,
                review_note, submitted_at, reviewed_at, created_at, updated_at
            FROM activity_submissions
            WHERE activity_id = :activityId AND id = :id
            """;

    private static final String LIST_ALL_SQL = """
            SELECT id, activity_id, work_id, owner_id, workspace_id, status,
                review_note, submitted_at, reviewed_at, created_at, updated_at
            FROM activity_submissions
            WHERE activity_id = :activityId
                AND (CAST(:status AS varchar) IS NULL OR status = :status)
                AND (CAST(:q AS varchar) IS NULL
                    OR EXISTS (
                        SELECT 1
                        FROM works work
                        WHERE work.id = activity_submissions.work_id
                            AND (COALESCE(work.title, '') ILIKE :q ESCAPE '!'
                                OR COALESCE(work.description, '') ILIKE :q ESCAPE '!'
                                OR COALESCE(activity_submissions.owner_id, '') ILIKE :q ESCAPE '!')))
                AND (CAST(:cursorTime AS timestamptz) IS NULL
                    OR (submitted_at, id) <
                        (CAST(:cursorTime AS timestamptz), CAST(:cursorId AS uuid)))
            ORDER BY submitted_at DESC, id DESC
            LIMIT :fetchLimit
            """;

    private static final String REVIEW_SQL = """
            UPDATE activity_submissions
               SET status = :status,
                   review_note = :reviewNote,
                   reviewed_at = :reviewedAt,
                   updated_at = :updatedAt
             WHERE activity_id = :activityId
               AND id = :id
               AND status = :submittedStatus
            RETURNING id, activity_id, work_id, owner_id, workspace_id, status,
                review_note, submitted_at, reviewed_at, created_at, updated_at
            """;

    private static final String RESUBMIT_SQL = """
            UPDATE activity_submissions
               SET status = :submittedStatus,
                   review_note = NULL,
                   reviewed_at = NULL,
                   submitted_at = :submittedAt,
                   updated_at = :updatedAt
             WHERE activity_id = :activityId
               AND id = :id
               AND status = :rejectedStatus
            RETURNING id, activity_id, work_id, owner_id, workspace_id, status,
                review_note, submitted_at, reviewed_at, created_at, updated_at
            """;

    private final DatabaseClient databaseClient;

    public Mono<ActivitySubmission> insert(ActivitySubmission submission) {
        var spec = databaseClient
                .sql(INSERT_SQL)
                .bind("id", submission.id())
                .bind("activityId", submission.activityId())
                .bind("workId", submission.workId())
                .bind("ownerId", submission.ownerId())
                .bind("workspaceId", submission.workspaceId())
                .bind("status", submission.status())
                .bind("submittedAt", CreationRows.offset(submission.submittedAt()))
                .bind("createdAt", CreationRows.offset(submission.createdAt()))
                .bind("updatedAt", CreationRows.offset(submission.updatedAt()));
        spec = bindNullable(spec, "reviewNote", submission.reviewNote(), String.class);
        spec = bindNullable(
                spec, "reviewedAt", CreationRows.offset(submission.reviewedAt()), OffsetDateTime.class);
        return spec
                .map((row, metadata) -> map(row))
                .one();
    }

    public Mono<ActivitySubmission> find(UUID activityId, UUID workId) {
        return databaseClient
                .sql(FIND_SQL)
                .bind("activityId", activityId)
                .bind("workId", workId)
                .map((row, metadata) -> map(row))
                .one();
    }

    public Mono<List<ActivitySubmission>> listMine(
            UUID activityId, String ownerId, String workspaceId) {
        return databaseClient
                .sql(LIST_MINE_SQL)
                .bind("activityId", activityId)
                .bind("ownerId", ownerId)
                .bind("workspaceId", workspaceId)
                .map((row, metadata) -> map(row))
                .all()
                .collectList();
    }

    // 审核详情需限定活动，防止跨活动读取他人投稿。
    public Mono<ActivitySubmission> findById(UUID activityId, UUID id) {
        return databaseClient
                .sql(FIND_ONE_SQL)
                .bind("activityId", activityId)
                .bind("id", id)
                .map((row, metadata) -> map(row))
                .one();
    }

    // 管理端按活动汇总全部投稿，可按状态筛选。
    public Mono<List<ActivitySubmission>> listAll(
            UUID activityId,
            String status,
            CreationCursor.Position cursor,
            int fetchLimit) {
        return listAll(activityId, null, status, cursor, fetchLimit);
    }

    public Mono<List<ActivitySubmission>> listAll(
            UUID activityId,
            String q,
            String status,
            CreationCursor.Position cursor,
            int fetchLimit) {
        var spec = databaseClient.sql(LIST_ALL_SQL).bind("activityId", activityId);
        spec = q == null || q.isBlank()
                ? spec.bindNull("q", String.class)
                : spec.bind("q", CreationRows.likePattern(q));
        spec = bindNullable(spec, "status", status, String.class);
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

    // 审核一次性写入结论与备注，状态只允许从待审推进。
    public Mono<ActivitySubmission> review(
            UUID activityId,
            UUID id,
            String status,
            String reviewNote,
            Instant reviewedAt,
            Instant updatedAt) {
        var spec = databaseClient
                .sql(REVIEW_SQL)
                .bind("activityId", activityId)
                .bind("id", id)
                .bind("status", status)
                .bind("submittedStatus", CreationValues.SUBMISSION_STATUS_SUBMITTED)
                .bind("reviewedAt", CreationRows.offset(reviewedAt))
                .bind("updatedAt", CreationRows.offset(updatedAt));
        spec = bindNullable(spec, "reviewNote", reviewNote, String.class);
        return spec.map((row, metadata) -> map(row)).one();
    }

    // 被拒绝的投稿重新进入待审队列，保留原记录与创建时间。
    public Mono<ActivitySubmission> resubmit(
            UUID activityId, UUID id, Instant submittedAt, Instant updatedAt) {
        return databaseClient
                .sql(RESUBMIT_SQL)
                .bind("activityId", activityId)
                .bind("id", id)
                .bind("submittedStatus", CreationValues.SUBMISSION_STATUS_SUBMITTED)
                .bind("rejectedStatus", CreationValues.SUBMISSION_STATUS_REJECTED)
                .bind("submittedAt", CreationRows.offset(submittedAt))
                .bind("updatedAt", CreationRows.offset(updatedAt))
                .map((row, metadata) -> map(row))
                .one();
    }

    private static ActivitySubmission map(Row row) {
        return new ActivitySubmission(
                CreationRows.uuid(row, "id"),
                CreationRows.uuid(row, "activity_id"),
                CreationRows.uuid(row, "work_id"),
                row.get("owner_id", String.class),
                row.get("workspace_id", String.class),
                row.get("status", String.class),
                row.get("review_note", String.class),
                CreationRows.instant(row, "submitted_at"),
                CreationRows.instant(row, "reviewed_at"),
                CreationRows.instant(row, "created_at"),
                CreationRows.instant(row, "updated_at"));
    }

    private static DatabaseClient.GenericExecuteSpec bindNullable(
            DatabaseClient.GenericExecuteSpec spec, String name, Object value, Class<?> type) {
        return value == null ? spec.bindNull(name, type) : spec.bind(name, value);
    }
}
