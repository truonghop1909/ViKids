package com.vikids.social.moderation.service;

import com.vikids.social.chat.entity.DirectMessageEntity;
import com.vikids.social.comment.entity.CommentEntity;
import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.ModerationJobStatus;
import com.vikids.social.config.RequestIdFilter;
import com.vikids.social.moderation.entity.ModerationJobEntity;
import com.vikids.social.moderation.repository.ModerationJobRepository;
import com.vikids.social.post.PostEntity;
import jakarta.persistence.EntityManager;
import org.hibernate.Session;
import org.slf4j.MDC;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

// Chuẩn hóa enqueue & supersede ModerationJob dùng chung cho POST, COMMENT và DIRECT_MESSAGE có ảnh (RULE-A02 / RULE-A03)
@Service
public class ModerationJobEnqueueService {

    private static final String SQLSTATE_UNIQUE_VIOLATION = "23505";
    private static final String CONSTRAINT_JOB_REQUEST_ID = "uq_jobs_request_id";
    private static final String CONSTRAINT_JOB_ACTIVE_REVISION = "uq_jobs_active_revision";
    private static final String INSERT_JOB_SQL = """
            INSERT INTO moderation_jobs (
                id,
                request_id,
                entity_type,
                entity_id,
                content_revision,
                expected_decision_version,
                policy_version,
                status,
                attempts,
                created_at,
                updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    private enum InsertOutcome {
        INSERTED,
        ACTIVE_REVISION_CONFLICT,
        OTHER_ERROR
    }

    private record InsertResult(InsertOutcome outcome, UUID jobId, SQLException error) {}

    private final ModerationJobRepository moderationJobRepository;
    private final EntityManager entityManager;

    public ModerationJobEnqueueService(
            ModerationJobRepository moderationJobRepository,
            EntityManager entityManager
    ) {
        this.moderationJobRepository = moderationJobRepository;
        this.entityManager = entityManager;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public ModerationJobEntity enqueueForPost(PostEntity post, OffsetDateTime now) {
        Objects.requireNonNull(post, "post không được null");
        return enqueueForContent(
                EntityType.POST,
                post.getId(),
                post.getContentRevision(),
                post.getDecisionVersion(),
                post.getPolicyVersion(),
                now
        );
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public ModerationJobEntity enqueueForComment(CommentEntity comment, OffsetDateTime now) {
        Objects.requireNonNull(comment, "comment không được null");
        return enqueueForContent(
                EntityType.COMMENT,
                comment.getId(),
                comment.getContentRevision(),
                comment.getDecisionVersion(),
                comment.getPolicyVersion(),
                now
        );
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public ModerationJobEntity enqueueForDirectMessage(DirectMessageEntity message, OffsetDateTime now) {
        Objects.requireNonNull(message, "message không được null");
        return enqueueForContent(
                EntityType.DIRECT_MESSAGE,
                message.getId(),
                message.getContentRevision(),
                message.getDecisionVersion(),
                message.getPolicyVersion(),
                now
        );
    }

    // Dọn các job QUEUED/RETRY_WAIT khi bài viết hoặc bình luận bị xóa mềm/ẩn trong cùng transaction (RULE-A03)
    @Transactional(propagation = Propagation.MANDATORY)
    public int supersedePendingJobsForRemovedContent(
            EntityType entityType,
            UUID entityId,
            int currentRevision,
            OffsetDateTime now
    ) {
        validateContentTarget(entityType, entityId, currentRevision);
        OffsetDateTime effectiveNow = now != null ? now : OffsetDateTime.now(ZoneOffset.UTC);
        return moderationJobRepository.supersedePendingJobsUpToRevision(
                entityType.name(),
                entityId,
                currentRevision,
                effectiveNow
        );
    }

    // Bắt buộc tham gia transaction hiện có của nghiệp vụ gọi để bảo đảm tính nguyên tử 3 bảng (RULE-A02)
    @Transactional(propagation = Propagation.MANDATORY)
    public ModerationJobEntity enqueueForContent(
            EntityType entityType,
            UUID entityId,
            int contentRevision,
            int expectedDecisionVersion,
            String policyVersion,
            OffsetDateTime now
    ) {
        validateContentTarget(entityType, entityId, contentRevision);
        if (expectedDecisionVersion < 1) {
            throw new IllegalArgumentException("contentRevision và expectedDecisionVersion phải >= 1");
        }

        OffsetDateTime effectiveNow = now != null ? now : OffsetDateTime.now(ZoneOffset.UTC);

        // Khi tạo revision mới từ PATCH, tự động đánh dấu STALE_IGNORED cho các job cũ còn QUEUED/RETRY_WAIT
        // (tuyệt đối không chạm PROCESSING để P3-04 Stale Guard xử lý an toàn)
        if (contentRevision > 1) {
            moderationJobRepository.supersedePendingJobsForOlderRevisions(
                    entityType.name(),
                    entityId,
                    contentRevision,
                    effectiveNow
            );
        }

        // Bảo vệ idempotent theo partial unique index uq_jobs_active_revision
        Optional<ModerationJobEntity> existingActive = moderationJobRepository.findActiveJobForRevision(
                entityType.name(),
                entityId,
                contentRevision
        );
        if (existingActive.isPresent()) {
            return existingActive.get();
        }

        // Đẩy toàn bộ thay đổi JPA hiện có xuống DB trước khi mở JDBC SAVEPOINT trên cùng kết nối transaction
        entityManager.flush();

        UUID initialRequestId = resolveUniqueJobRequestId();
        InsertResult result = insertJobWithSavepointRetry(
                entityType,
                entityId,
                contentRevision,
                expectedDecisionVersion,
                policyVersion,
                effectiveNow,
                initialRequestId
        );

        if (result.outcome() == InsertOutcome.INSERTED) {
            return moderationJobRepository.findById(result.jobId())
                    .orElseThrow(() -> new IllegalStateException("Không tìm thấy ModerationJob vừa tạo: " + result.jobId()));
        }

        if (result.outcome() == InsertOutcome.ACTIVE_REVISION_CONFLICT) {
            return moderationJobRepository.findActiveJobForRevision(entityType.name(), entityId, contentRevision)
                    .orElseThrow(() -> new DataIntegrityViolationException(
                            "Vi phạm ràng buộc uq_jobs_active_revision khi tạo ModerationJob",
                            result.error()
                    ));
        }

        SQLException error = result.error();
        if (error != null && error.getSQLState() != null && error.getSQLState().startsWith("23")) {
            throw new DataIntegrityViolationException("Lỗi ràng buộc dữ liệu khi tạo ModerationJob", error);
        }
        throw new UncategorizedSQLException("enqueueForContent", INSERT_JOB_SQL, error);
    }

    // Bọc INSERT bằng JDBC SAVEPOINT ngay trên kết nối của transaction hiện tại để chống TOCTOU uq_jobs_request_id
    // mà không làm hỏng Hibernate PersistenceContext hay cơ chế rollback của transaction ngoài
    private InsertResult insertJobWithSavepointRetry(
            EntityType entityType,
            UUID entityId,
            int contentRevision,
            int expectedDecisionVersion,
            String policyVersion,
            OffsetDateTime effectiveNow,
            UUID initialRequestId
    ) {
        Session session = entityManager.unwrap(Session.class);
        return session.doReturningWork(connection -> {
            UUID jobId = UUID.randomUUID();
            UUID candidateRequestId = initialRequestId;

            for (int attempt = 0; attempt < 2; attempt++) {
                Savepoint savepoint = connection.setSavepoint("sp_mod_job_" + attempt);
                try {
                    executeInsertJob(
                            connection,
                            jobId,
                            candidateRequestId,
                            entityType.name(),
                            entityId,
                            contentRevision,
                            expectedDecisionVersion,
                            policyVersion,
                            effectiveNow
                    );
                    connection.releaseSavepoint(savepoint);
                    return new InsertResult(InsertOutcome.INSERTED, jobId, null);
                } catch (SQLException ex) {
                    if (attempt == 0 && isUniqueConstraintViolation(ex, CONSTRAINT_JOB_REQUEST_ID)) {
                        rollbackAndReleaseSavepoint(connection, savepoint);
                        candidateRequestId = UUID.randomUUID();
                        continue;
                    }
                    if (isUniqueConstraintViolation(ex, CONSTRAINT_JOB_ACTIVE_REVISION)) {
                        rollbackAndReleaseSavepoint(connection, savepoint);
                        return new InsertResult(InsertOutcome.ACTIVE_REVISION_CONFLICT, null, ex);
                    }
                    return new InsertResult(InsertOutcome.OTHER_ERROR, null, ex);
                }
            }

            return new InsertResult(
                    InsertOutcome.OTHER_ERROR,
                    null,
                    new SQLException("Không thể tạo ModerationJob sau khi thử lại request_id")
            );
        });
    }

    private void executeInsertJob(
            Connection connection,
            UUID jobId,
            UUID requestId,
            String entityType,
            UUID entityId,
            int contentRevision,
            int expectedDecisionVersion,
            String policyVersion,
            OffsetDateTime effectiveNow
    ) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(INSERT_JOB_SQL)) {
            ps.setObject(1, jobId);
            ps.setObject(2, requestId);
            ps.setString(3, entityType);
            ps.setObject(4, entityId);
            ps.setInt(5, contentRevision);
            ps.setInt(6, expectedDecisionVersion);
            if (policyVersion == null) {
                ps.setNull(7, Types.VARCHAR);
            } else {
                ps.setString(7, policyVersion);
            }
            ps.setString(8, ModerationJobStatus.QUEUED.name());
            ps.setInt(9, 0);
            ps.setObject(10, effectiveNow);
            ps.setObject(11, effectiveNow);
            ps.executeUpdate();
        }
    }

    private void rollbackAndReleaseSavepoint(Connection connection, Savepoint savepoint) throws SQLException {
        connection.rollback(savepoint);
        connection.releaseSavepoint(savepoint);
    }

    private boolean isUniqueConstraintViolation(SQLException ex, String constraintName) {
        String needle = constraintName.toLowerCase(Locale.ROOT);
        for (SQLException current = ex; current != null; current = current.getNextException()) {
            if (SQLSTATE_UNIQUE_VIOLATION.equals(current.getSQLState())) {
                String message = current.getMessage();
                if (message != null && message.toLowerCase(Locale.ROOT).contains(needle)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void validateContentTarget(EntityType entityType, UUID entityId, int contentRevision) {
        if (entityType == null
                || (entityType != EntityType.POST
                        && entityType != EntityType.COMMENT
                        && entityType != EntityType.DIRECT_MESSAGE)) {
            throw new IllegalArgumentException(
                    "ModerationJob chỉ hỗ trợ POST, COMMENT hoặc DIRECT_MESSAGE: " + entityType
            );
        }
        if (entityId == null) {
            throw new IllegalArgumentException("entityId không được null");
        }
        if (contentRevision < 1) {
            throw new IllegalArgumentException("contentRevision và expectedDecisionVersion phải >= 1");
        }
    }

    private UUID resolveUniqueJobRequestId() {
        String mdcRequestId = MDC.get(RequestIdFilter.MDC_KEY);
        if (mdcRequestId != null && !mdcRequestId.isBlank()) {
            try {
                UUID parsed = UUID.fromString(mdcRequestId.trim());
                if (!moderationJobRepository.existsByRequestId(parsed)) {
                    return parsed;
                }
            } catch (IllegalArgumentException ignored) {
                // X-Request-Id không phải UUID -> fallback sinh UUID mới cho cột request_id
            }
        }
        return UUID.randomUUID();
    }
}
