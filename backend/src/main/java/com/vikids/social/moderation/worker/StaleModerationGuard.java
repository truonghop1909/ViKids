package com.vikids.social.moderation.worker;

import com.vikids.social.chat.repository.DirectMessageRepository;
import com.vikids.social.comment.repository.CommentRepository;
import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.VisibilityStatus;
import com.vikids.social.moderation.ModerationDtos.StaleReason;
import com.vikids.social.moderation.entity.ModerationJobEntity;
import com.vikids.social.moderation.worker.LockedModerationTarget.CommentTarget;
import com.vikids.social.moderation.worker.LockedModerationTarget.DirectMessageTarget;
import com.vikids.social.moderation.worker.LockedModerationTarget.PostTarget;
import com.vikids.social.post.PostRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.Optional;

// Bộ kiểm tra Stale Revision & Human Decision Guard dùng chung cho Pha 2 & Pha 3 (RULE-A03).
// Tại Pha 3, khóa hàng thực thể đích đúng 1 lần bằng FOR UPDATE để chống TOCTOU và truyền thẳng cho P3-05 / Fallback.
// Bất biến chống deadlock (RULE-C01): Pha 3 luôn khóa moderation_jobs (status = 'PROCESSING') trước rồi mới khóa thực thể đích
// (FOR UPDATE), nên mọi luồng khóa thực thể đích trước (PATCH/DELETE/Moderator decision/SUSPEND_USER) tuyệt đối chỉ được
// cập nhật moderation_jobs ở trạng thái QUEUED/RETRY_WAIT, cấm khóa hoặc cập nhật dòng PROCESSING.
@Component
public class StaleModerationGuard {

    public record StaleGuardResult(
            LockedModerationTarget target,
            StaleReason staleReason,
            Integer currentContentRevision,
            Integer currentDecisionVersion,
            String currentVisibilityStatus
    ) {
        public boolean isStale() {
            return staleReason != null;
        }

        public static StaleGuardResult fresh(LockedModerationTarget target) {
            Objects.requireNonNull(target, "target không được null khi kết quả hợp lệ");
            return new StaleGuardResult(
                    target,
                    null,
                    target.contentRevision(),
                    target.decisionVersion(),
                    target.visibilityStatus()
            );
        }

        public static StaleGuardResult stale(
                StaleReason reason,
                Integer currentContentRevision,
                Integer currentDecisionVersion,
                String currentVisibilityStatus
        ) {
            Objects.requireNonNull(reason, "reason không được null khi kết quả stale");
            return new StaleGuardResult(
                    null,
                    reason,
                    currentContentRevision,
                    currentDecisionVersion,
                    currentVisibilityStatus
            );
        }
    }

    private final PostRepository postRepository;
    private final CommentRepository commentRepository;
    private final DirectMessageRepository directMessageRepository;

    public StaleModerationGuard(
            PostRepository postRepository,
            CommentRepository commentRepository,
            DirectMessageRepository directMessageRepository
    ) {
        this.postRepository = postRepository;
        this.commentRepository = commentRepository;
        this.directMessageRepository = directMessageRepository;
    }

    // Bắt buộc chạy bên trong Short TX của ModerationJobProcessor (sau khi đã khóa dòng moderation_jobs PROCESSING)
    @Transactional(propagation = Propagation.MANDATORY)
    public StaleGuardResult lockAndEvaluate(ModerationJobEntity job) {
        if (job == null || job.getEntityId() == null || job.getEntityType() == null) {
            return StaleGuardResult.stale(StaleReason.DELETED_OR_MISSING, null, null, null);
        }

        EntityType entityType = parseEntityType(job.getEntityType());
        if (entityType == null) {
            return StaleGuardResult.stale(StaleReason.DELETED_OR_MISSING, null, null, null);
        }

        Optional<LockedModerationTarget> lockedOpt = switch (entityType) {
            case POST -> postRepository.findByIdForUpdate(job.getEntityId()).map(PostTarget::new);
            case COMMENT -> commentRepository.findByIdForUpdate(job.getEntityId()).map(CommentTarget::new);
            case DIRECT_MESSAGE -> directMessageRepository.findByIdForUpdate(job.getEntityId())
                    .map(DirectMessageTarget::new);
            default -> Optional.empty();
        };

        if (lockedOpt.isEmpty()) {
            return StaleGuardResult.stale(StaleReason.DELETED_OR_MISSING, null, null, null);
        }

        LockedModerationTarget target = lockedOpt.get();
        StaleReason reason = evaluateStaleReason(
                target.visibilityStatus(),
                target.contentRevision(),
                target.decisionVersion(),
                job
        );
        if (reason != null) {
            return StaleGuardResult.stale(
                    reason,
                    target.contentRevision(),
                    target.decisionVersion(),
                    target.visibilityStatus()
            );
        }
        return StaleGuardResult.fresh(target);
    }

    // Nguồn chân lý duy nhất đánh giá 3 bất biến RULE-A03 theo thứ tự ưu tiên:
    // DELETED_BY_AUTHOR -> lệch decision_version (Human Decision Guard) -> lệch content_revision (Stale Revision Guard)
    public static StaleReason evaluateStaleReason(
            String currentVisibilityStatus,
            int currentContentRevision,
            int currentDecisionVersion,
            ModerationJobEntity job
    ) {
        if (VisibilityStatus.DELETED_BY_AUTHOR.name().equals(currentVisibilityStatus)) {
            return StaleReason.DELETED_OR_MISSING;
        }
        if (currentDecisionVersion != job.getExpectedDecisionVersion()) {
            return StaleReason.HUMAN_DECISION_OVERRIDDEN;
        }
        if (currentContentRevision != job.getContentRevision()) {
            return StaleReason.REVISION_MISMATCH;
        }
        return null;
    }

    private static EntityType parseEntityType(String raw) {
        try {
            return EntityType.valueOf(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
