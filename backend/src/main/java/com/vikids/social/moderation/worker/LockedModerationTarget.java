package com.vikids.social.moderation.worker;

import com.vikids.social.chat.entity.DirectMessageEntity;
import com.vikids.social.comment.entity.CommentEntity;
import com.vikids.social.common.enums.EntityType;
import com.vikids.social.post.PostEntity;

import java.util.Objects;
import java.util.UUID;

// Đóng gói thực thể đích đã được khóa hàng FOR UPDATE tại Pha 3 để kiểm tra RULE-A03
// và truyền trực tiếp sang PolicyEngine (P3-05) / Fallback mà không truy vấn lại hay hở TOCTOU
public sealed interface LockedModerationTarget
        permits LockedModerationTarget.PostTarget,
                LockedModerationTarget.CommentTarget,
                LockedModerationTarget.DirectMessageTarget {

    EntityType entityType();

    UUID entityId();

    int contentRevision();

    int decisionVersion();

    String visibilityStatus();

    String reviewStatus();

    record PostTarget(PostEntity post) implements LockedModerationTarget {
        public PostTarget {
            Objects.requireNonNull(post, "post không được null");
        }

        @Override
        public EntityType entityType() {
            return EntityType.POST;
        }

        @Override
        public UUID entityId() {
            return post.getId();
        }

        @Override
        public int contentRevision() {
            return post.getContentRevision();
        }

        @Override
        public int decisionVersion() {
            return post.getDecisionVersion();
        }

        @Override
        public String visibilityStatus() {
            return post.getVisibilityStatus();
        }

        @Override
        public String reviewStatus() {
            return post.getReviewStatus();
        }
    }

    record CommentTarget(CommentEntity comment) implements LockedModerationTarget {
        public CommentTarget {
            Objects.requireNonNull(comment, "comment không được null");
        }

        @Override
        public EntityType entityType() {
            return EntityType.COMMENT;
        }

        @Override
        public UUID entityId() {
            return comment.getId();
        }

        @Override
        public int contentRevision() {
            return comment.getContentRevision();
        }

        @Override
        public int decisionVersion() {
            return comment.getDecisionVersion();
        }

        @Override
        public String visibilityStatus() {
            return comment.getVisibilityStatus();
        }

        @Override
        public String reviewStatus() {
            return comment.getReviewStatus();
        }
    }

    record DirectMessageTarget(DirectMessageEntity directMessage) implements LockedModerationTarget {
        public DirectMessageTarget {
            Objects.requireNonNull(directMessage, "directMessage không được null");
        }

        @Override
        public EntityType entityType() {
            return EntityType.DIRECT_MESSAGE;
        }

        @Override
        public UUID entityId() {
            return directMessage.getId();
        }

        @Override
        public int contentRevision() {
            return directMessage.getContentRevision();
        }

        @Override
        public int decisionVersion() {
            return directMessage.getDecisionVersion();
        }

        @Override
        public String visibilityStatus() {
            return directMessage.getVisibilityStatus();
        }

        @Override
        public String reviewStatus() {
            return directMessage.getReviewStatus();
        }
    }
}
