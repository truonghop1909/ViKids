-- V3: Tuong tac mang xa hoi, ket ban, chat 1-1 / nhom chat & nhom cong dong (Chang 2 - P2-03)
-- Khong chinh sua V1__init_schema.sql hay V2__social_moderation_core.sql (RULE-D02).
-- Them 8 bang moi: post_likes, comment_likes, friendships, conversations, conversation_participants, direct_messages, groups, group_members.
-- Tong so bang sau V3: 23 bang (15 bang sau V2 + 8 bang V3; V4 nang len 24; V5 du 25 bang).

-- =============================================================================
-- 1. Tuong tac tha tim bai viet & binh luan (2 bang)
-- =============================================================================

CREATE TABLE post_likes (
    post_id    UUID                     NOT NULL REFERENCES posts(id) ON DELETE CASCADE,
    user_id    UUID                     NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    PRIMARY KEY (post_id, user_id)
);

CREATE TABLE comment_likes (
    comment_id UUID                     NOT NULL REFERENCES comments(id) ON DELETE CASCADE,
    user_id    UUID                     NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    PRIMARY KEY (comment_id, user_id)
);

-- =============================================================================
-- 2. Ket ban & chan 2 chieu (1 bang)
-- =============================================================================

CREATE TABLE friendships (
    id           UUID                     PRIMARY KEY DEFAULT gen_random_uuid(),
    user_low_id  UUID                     NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    user_high_id UUID                     NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    requester_id UUID                     NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    status       VARCHAR(16)              NOT NULL,
    created_at   TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    updated_at   TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_friendships_pair UNIQUE (user_low_id, user_high_id),
    CONSTRAINT ck_friendships_order CHECK (user_low_id < user_high_id),
    CONSTRAINT ck_friendships_requester CHECK (requester_id = user_low_id OR requester_id = user_high_id),
    CONSTRAINT ck_friendships_status CHECK (status IN ('PENDING', 'ACCEPTED', 'BLOCKED'))
);

CREATE INDEX idx_friendships_low_status
    ON friendships (user_low_id, status);

CREATE INDEX idx_friendships_high_status
    ON friendships (user_high_id, status);

-- =============================================================================
-- 3. Hoi thoai 1-1 (DIRECT) & Nhom chat (GROUP) (3 bang)
-- =============================================================================

CREATE TABLE conversations (
    id              UUID                     PRIMARY KEY DEFAULT gen_random_uuid(),
    type            VARCHAR(16)              NOT NULL,
    name            VARCHAR(120)             NULL,
    avatar_url      VARCHAR(500)             NULL,
    created_by      UUID                     NULL REFERENCES users(id),
    last_message_at TIMESTAMP WITH TIME ZONE NULL,
    created_at      TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_conversations_type CHECK (type IN ('DIRECT', 'GROUP')),
    CONSTRAINT ck_conversations_group_name CHECK (
        type = 'DIRECT' OR NULLIF(BTRIM(name), '') IS NOT NULL
    )
);

CREATE TABLE conversation_participants (
    conversation_id UUID                     NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    user_id         UUID                     NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    role            VARCHAR(16)              NOT NULL DEFAULT 'MEMBER',
    last_read_at    TIMESTAMP WITH TIME ZONE NULL,
    joined_at       TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    PRIMARY KEY (conversation_id, user_id),
    CONSTRAINT ck_conv_part_role CHECK (role IN ('OWNER', 'MEMBER'))
);

CREATE INDEX idx_conv_part_user
    ON conversation_participants (user_id, conversation_id);

CREATE INDEX idx_conv_part_joined
    ON conversation_participants (conversation_id, joined_at ASC);

CREATE TABLE direct_messages (
    id                UUID                     PRIMARY KEY DEFAULT gen_random_uuid(),
    conversation_id   UUID                     NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    sender_id         UUID                     NOT NULL REFERENCES users(id),
    media_id          UUID                     NULL REFERENCES media_files(id),
    body              TEXT                     NULL,
    content_revision  INT                      NOT NULL DEFAULT 1,
    decision_version  INT                      NOT NULL DEFAULT 1,
    visibility_status VARCHAR(24)              NOT NULL DEFAULT 'PUBLISHED',
    review_status     VARCHAR(24)              NOT NULL DEFAULT 'NOT_REQUIRED',
    risk_tier         VARCHAR(16)              NOT NULL DEFAULT 'UNKNOWN',
    policy_version    VARCHAR(32)              NULL,
    report_count      INT                      NOT NULL DEFAULT 0,
    priority_score    DOUBLE PRECISION         NOT NULL DEFAULT 0,
    create_key        VARCHAR(64)              NULL,
    request_hash      VARCHAR(64)              NULL,
    created_at        TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_dm_body_or_media CHECK (
        NULLIF(BTRIM(body), '') IS NOT NULL OR media_id IS NOT NULL
    ),
    CONSTRAINT ck_dm_visibility CHECK (
        visibility_status IN ('PENDING_MODERATION', 'PUBLISHED', 'PUBLISHED_FLAGGED', 'HELD_FOR_REVIEW', 'HIDDEN', 'DELETED_BY_AUTHOR')
    ),
    CONSTRAINT ck_dm_review_status CHECK (
        review_status IN ('NOT_REQUIRED', 'QUEUED', 'UNDER_REVIEW', 'APPROVED', 'REJECTED', 'APPEALED', 'RESOLVED')
    ),
    CONSTRAINT ck_dm_risk_tier CHECK (
        risk_tier IN ('LOW', 'REVIEW', 'HIGH', 'CRITICAL', 'UNKNOWN')
    ),
    CONSTRAINT ck_dm_counters CHECK (
        report_count >= 0 AND priority_score >= 0
        AND content_revision >= 1 AND decision_version >= 1
    )
);

CREATE INDEX idx_dm_conversation_created
    ON direct_messages (conversation_id, created_at DESC, id DESC);

CREATE INDEX idx_dm_moderation_queue
    ON direct_messages (review_status, priority_score DESC, created_at ASC);

CREATE UNIQUE INDEX uq_dm_media_id
    ON direct_messages (media_id)
    WHERE media_id IS NOT NULL;

CREATE UNIQUE INDEX uq_dm_sender_create_key
    ON direct_messages (sender_id, create_key)
    WHERE create_key IS NOT NULL;

-- =============================================================================
-- 4. Nhom cong dong & thanh vien nhom (2 bang)
-- =============================================================================

CREATE TABLE groups (
    id             UUID                     PRIMARY KEY DEFAULT gen_random_uuid(),
    name           VARCHAR(120)             NOT NULL,
    description    TEXT                     NULL,
    avatar_url     VARCHAR(500)             NULL,
    privacy        VARCHAR(16)              NOT NULL DEFAULT 'PUBLIC',
    created_by     UUID                     NOT NULL REFERENCES users(id),
    status         VARCHAR(16)              NOT NULL DEFAULT 'ACTIVE',
    review_status  VARCHAR(32)              NOT NULL DEFAULT 'NOT_REQUIRED',
    report_count   INT                      NOT NULL DEFAULT 0,
    priority_score DOUBLE PRECISION         NOT NULL DEFAULT 0,
    created_at     TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_groups_name_not_blank CHECK (NULLIF(BTRIM(name), '') IS NOT NULL),
    CONSTRAINT ck_groups_privacy CHECK (privacy IN ('PUBLIC', 'PRIVATE')),
    CONSTRAINT ck_groups_status CHECK (status IN ('ACTIVE', 'ARCHIVED', 'SUSPENDED')),
    CONSTRAINT ck_groups_review_status CHECK (
        review_status IN ('NOT_REQUIRED', 'QUEUED', 'UNDER_REVIEW', 'APPROVED', 'REJECTED', 'APPEALED', 'RESOLVED')
    ),
    CONSTRAINT ck_groups_counters CHECK (
        report_count >= 0 AND priority_score >= 0
    )
);

CREATE INDEX idx_groups_name_trgm
    ON groups USING GIN (name gin_trgm_ops);

CREATE INDEX idx_groups_moderation_queue
    ON groups (review_status, priority_score DESC, created_at ASC)
    WHERE review_status IN ('QUEUED', 'UNDER_REVIEW', 'APPEALED');

CREATE TABLE group_members (
    group_id  UUID                     NOT NULL REFERENCES groups(id) ON DELETE CASCADE,
    user_id   UUID                     NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    role      VARCHAR(16)              NOT NULL DEFAULT 'MEMBER',
    status    VARCHAR(16)              NOT NULL DEFAULT 'APPROVED',
    joined_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    PRIMARY KEY (group_id, user_id),
    CONSTRAINT ck_group_members_role CHECK (role IN ('OWNER', 'MEMBER')),
    CONSTRAINT ck_group_members_status CHECK (status IN ('PENDING', 'APPROVED'))
);

CREATE INDEX idx_group_members_user_status
    ON group_members (user_id, status);

CREATE INDEX idx_group_members_group_status
    ON group_members (group_id, status, joined_at DESC);

-- =============================================================================
-- 5. Lien ket bai viet voi nhom cong dong (chay sau khi tao bang groups)
-- =============================================================================

ALTER TABLE posts
    ADD COLUMN group_id UUID NULL REFERENCES groups(id);

CREATE INDEX idx_posts_group_visibility_created
    ON posts (group_id, visibility_status, created_at DESC)
    WHERE group_id IS NOT NULL;
