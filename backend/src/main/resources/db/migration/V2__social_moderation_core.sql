-- V2: Mo rong schema cot loi mang xa hoi & kiem duyet (Chặng 2 - P2-02)
-- Khong chinh sua V1__init_schema.sql (RULE-D02); khong tao bang groups hay FK posts.group_id (thuoc V3 - P2-03).
-- Tong so bang sau V2: 11 bang (6 bang V1 + 5 bang moi: post_media, moderation_decisions, review_claims, reports, appeals).

-- =============================================================================
-- 1. Extensions ho tro tim kiem tieng Viet (pg_trgm & unaccent)
-- =============================================================================
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE EXTENSION IF NOT EXISTS unaccent;

-- =============================================================================
-- 2. Mo rong 6 bang hien co tu V1
-- =============================================================================

-- 2.1. users: ho so co ban & hang cho kiem duyet tai khoan bi bao cao (is_on_duty thuoc V5)
ALTER TABLE users
    ADD COLUMN display_name   VARCHAR(100)     NULL,
    ADD COLUMN bio            TEXT             NULL,
    ADD COLUMN avatar_url     VARCHAR(255)     NULL,
    ADD COLUMN review_status  VARCHAR(32)      NOT NULL DEFAULT 'NOT_REQUIRED',
    ADD COLUMN report_count   INT              NOT NULL DEFAULT 0,
    ADD COLUMN priority_score DOUBLE PRECISION NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_users_review_status CHECK (
        review_status IN ('NOT_REQUIRED', 'QUEUED', 'UNDER_REVIEW', 'APPROVED', 'REJECTED', 'RESOLVED')
    ),
    ADD CONSTRAINT ck_users_counters CHECK (
        report_count >= 0 AND priority_score >= 0
    );

-- 2.2. posts: 100% Publish-First (RULE-A02), share, versioning, idempotency & priority_score
-- Cho phep body NULL de ho tro bai chi co anh hoac bai chia se khong caption
ALTER TABLE posts
    ALTER COLUMN body DROP NOT NULL,
    ALTER COLUMN visibility_status SET DEFAULT 'PUBLISHED',
    ALTER COLUMN review_status SET DEFAULT 'NOT_REQUIRED',
    ADD COLUMN shared_post_id   UUID             NULL REFERENCES posts(id),
    ADD COLUMN decision_version INT              NOT NULL DEFAULT 1,
    ADD COLUMN policy_version   VARCHAR(32)      NULL,
    ADD COLUMN view_count       BIGINT           NOT NULL DEFAULT 0,
    ADD COLUMN report_count     INT              NOT NULL DEFAULT 0,
    ADD COLUMN priority_score   DOUBLE PRECISION NOT NULL DEFAULT 0,
    ADD COLUMN create_key       VARCHAR(64)      NULL,
    ADD COLUMN request_hash     VARCHAR(64)      NULL;

-- Cap nhat CHECK risk_tier 5 muc bao gom CRITICAL (RULE-A05 / RULE-D02)
ALTER TABLE posts
    DROP CONSTRAINT IF EXISTS ck_posts_risk_tier,
    ADD CONSTRAINT ck_posts_risk_tier CHECK (
        risk_tier IN ('LOW', 'REVIEW', 'HIGH', 'CRITICAL', 'UNKNOWN')
    ),
    ADD CONSTRAINT ck_posts_review_status CHECK (
        review_status IN ('NOT_REQUIRED', 'QUEUED', 'UNDER_REVIEW', 'APPROVED', 'REJECTED', 'APPEALED', 'RESOLVED')
    ),
    ADD CONSTRAINT ck_posts_shared_not_self CHECK (
        shared_post_id IS NULL OR shared_post_id <> id
    ),
    ADD CONSTRAINT ck_posts_counters CHECK (
        view_count >= 0 AND report_count >= 0 AND priority_score >= 0
        AND content_revision >= 1 AND decision_version >= 1
    );

-- 2.3. comments: 100% Publish-First (RULE-A02), cay binh luan depth <= 32 (RULE-D05), idempotency & priority_score
ALTER TABLE comments
    ALTER COLUMN visibility_status SET DEFAULT 'PUBLISHED',
    ALTER COLUMN review_status SET DEFAULT 'NOT_REQUIRED',
    ADD COLUMN depth            INT              NOT NULL DEFAULT 0,
    ADD COLUMN decision_version INT              NOT NULL DEFAULT 1,
    ADD COLUMN policy_version   VARCHAR(32)      NULL,
    ADD COLUMN report_count     INT              NOT NULL DEFAULT 0,
    ADD COLUMN priority_score   DOUBLE PRECISION NOT NULL DEFAULT 0,
    ADD COLUMN create_key       VARCHAR(64)      NULL,
    ADD COLUMN request_hash     VARCHAR(64)      NULL;

ALTER TABLE comments
    DROP CONSTRAINT IF EXISTS ck_comments_risk_tier,
    ADD CONSTRAINT ck_comments_risk_tier CHECK (
        risk_tier IN ('LOW', 'REVIEW', 'HIGH', 'CRITICAL', 'UNKNOWN')
    ),
    ADD CONSTRAINT ck_comments_visibility CHECK (
        visibility_status IN ('PENDING_MODERATION', 'PUBLISHED', 'PUBLISHED_FLAGGED', 'HELD_FOR_REVIEW', 'HIDDEN', 'DELETED_BY_AUTHOR')
    ),
    ADD CONSTRAINT ck_comments_review_status CHECK (
        review_status IN ('NOT_REQUIRED', 'QUEUED', 'UNDER_REVIEW', 'APPROVED', 'REJECTED', 'APPEALED', 'RESOLVED')
    ),
    ADD CONSTRAINT ck_comments_parent_not_self CHECK (
        parent_id IS NULL OR parent_id <> id
    ),
    ADD CONSTRAINT ck_comments_depth CHECK (
        depth BETWEEN 0 AND 32
    ),
    ADD CONSTRAINT ck_comments_counters CHECK (
        report_count >= 0 AND priority_score >= 0
        AND content_revision >= 1 AND decision_version >= 1
    );

-- 2.4. moderation_jobs: lease/retry/outcome cho Worker FOR UPDATE SKIP LOCKED (RULE-D04) & guard phien ban (RULE-A03)
ALTER TABLE moderation_jobs
    ALTER COLUMN entity_type TYPE VARCHAR(32),
    ADD COLUMN request_id                UUID                     NULL CONSTRAINT uq_jobs_request_id UNIQUE,
    ADD COLUMN expected_decision_version INT                      NOT NULL DEFAULT 1,
    ADD COLUMN policy_version            VARCHAR(32)              NULL,
    ADD COLUMN outcome                   VARCHAR(24)              NULL,
    ADD COLUMN claim_token               UUID                     NULL,
    ADD COLUMN lease_until               TIMESTAMP WITH TIME ZONE NULL,
    ADD COLUMN next_retry_at             TIMESTAMP WITH TIME ZONE NULL;

-- Drop va tao lai constraints tu V1 de ho tro DIRECT_MESSAGE va FAILED_PERMANENTLY (RULE-D02)
ALTER TABLE moderation_jobs
    DROP CONSTRAINT ck_jobs_entity,
    ADD CONSTRAINT ck_jobs_entity CHECK (
        entity_type IN ('POST', 'COMMENT', 'DIRECT_MESSAGE')
    ),
    DROP CONSTRAINT ck_jobs_status,
    ADD CONSTRAINT ck_jobs_status CHECK (
        status IN ('QUEUED', 'PROCESSING', 'SUCCEEDED', 'RETRY_WAIT', 'FAILED_PERMANENTLY')
    ),
    ADD CONSTRAINT ck_jobs_outcome CHECK (
        outcome IS NULL OR outcome IN ('APPLIED', 'STALE_IGNORED', 'FAILED')
    );

-- 2.5. ai_analyses: bo sung 5 cot thieu tu V1, noi ai_label va chuyen signals_json sang JSONB
-- Phai DROP DEFAULT dang TEXT truoc khi ep kieu JSONB de tranh loi cast tu dong tren PostgreSQL
ALTER TABLE ai_analyses
    ADD COLUMN entity_type      VARCHAR(32)      NULL,
    ADD COLUMN entity_id        UUID             NULL,
    ADD COLUMN content_revision INT              NULL,
    ADD COLUMN lexicon_version  VARCHAR(64)      NULL,
    ADD COLUMN threshold        DOUBLE PRECISION NULL,
    ALTER COLUMN ai_label TYPE VARCHAR(32),
    ALTER COLUMN signals_json DROP DEFAULT,
    ALTER COLUMN signals_json TYPE JSONB USING signals_json::jsonb,
    ALTER COLUMN signals_json SET DEFAULT '[]'::jsonb,
    ADD CONSTRAINT ck_ai_analyses_entity_type CHECK (
        entity_type IS NULL OR entity_type IN ('POST', 'COMMENT', 'DIRECT_MESSAGE')
    );

-- 2.6. audit_logs: noi entity_type du 5 loai (+ thuc the quan tri) & cho phep after_visibility NULL cho thao tac Admin/Mod
ALTER TABLE audit_logs
    ALTER COLUMN entity_type TYPE VARCHAR(32),
    ALTER COLUMN after_visibility DROP NOT NULL,
    ADD COLUMN content_revision INT         NULL,
    ADD COLUMN decision_version INT         NULL,
    ADD COLUMN policy_version   VARCHAR(32) NULL,
    ADD COLUMN details_json     JSONB       NOT NULL DEFAULT '{}'::jsonb,
    ADD CONSTRAINT ck_audit_logs_entity_type CHECK (
        entity_type IN ('POST', 'COMMENT', 'DIRECT_MESSAGE', 'USER', 'GROUP', 'POLICY', 'SYSTEM')
    );

-- =============================================================================
-- 3. Tao moi 5 bang cot loi (nang tong CSDL tu 6 -> 11 bang)
-- =============================================================================

-- 3.1. post_media: dung chung cho bai viet (post_id) va tin nhan chat (post_id NULL), luon <= 5MB sau strip EXIF/nen (RULE-S05)
CREATE TABLE post_media (
    id                 UUID PRIMARY KEY,
    post_id            UUID         NULL REFERENCES posts(id),
    uploader_id        UUID         NOT NULL REFERENCES users(id),
    media_type         VARCHAR(16)  NOT NULL DEFAULT 'IMAGE',
    storage_path       VARCHAR(500) NOT NULL,
    mime_type          VARCHAR(64)  NOT NULL,
    file_size_bytes    BIGINT       NOT NULL,
    sha256_checksum    VARCHAR(64)  NOT NULL,
    ocr_text           TEXT         NULL,
    ocr_boxes_json     JSONB        NULL,
    visual_safety_json JSONB        NULL,
    created_at         TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_post_media_type CHECK (media_type IN ('IMAGE')),
    CONSTRAINT ck_post_media_mime CHECK (mime_type IN ('image/jpeg', 'image/png', 'image/webp')),
    CONSTRAINT ck_post_media_size CHECK (file_size_bytes > 0 AND file_size_bytes <= 5242880)
);

-- 3.2. moderation_decisions (append-only - RULE-A06): tach biet human_label & edge_case_tags_json voi AI (RULE-A04)
-- Cho phep human_label, before_visibility, after_visibility NULL vi tuy chon voi USER/GROUP (content_revision = 0)
CREATE TABLE moderation_decisions (
    id                  UUID PRIMARY KEY,
    entity_type         VARCHAR(32)   NOT NULL,
    entity_id           UUID          NOT NULL,
    content_revision    INT           NOT NULL,
    decision_version    INT           NOT NULL,
    reviewer_id         UUID          NOT NULL REFERENCES users(id),
    action              VARCHAR(32)   NOT NULL,
    human_label         VARCHAR(32)   NULL,
    edge_case_tags_json JSONB         NOT NULL DEFAULT '[]'::jsonb,
    reason              VARCHAR(1000) NOT NULL,
    before_visibility   VARCHAR(24)   NULL,
    after_visibility    VARCHAR(24)   NULL,
    decided_at          TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_mod_decisions_entity_type CHECK (
        entity_type IN ('POST', 'COMMENT', 'DIRECT_MESSAGE', 'USER', 'GROUP')
    ),
    CONSTRAINT ck_mod_decisions_action CHECK (
        action IN ('APPROVE', 'PUBLISH_FLAGGED', 'HIDE', 'RESTORE', 'SUSPEND_USER', 'SUSPEND_GROUP', 'RESTORE_GROUP')
    ),
    CONSTRAINT ck_mod_decisions_human_label CHECK (
        human_label IS NULL OR human_label IN (
            'CLEAN', 'OFFENSIVE', 'HATE_SPEECH', 'HARASSMENT', 'SPAM', 'NSFW_SEXUAL', 'VIOLENCE_GORE'
        )
    ),
    CONSTRAINT ck_mod_decisions_versions CHECK (
        content_revision >= 0 AND decision_version >= 1
    ),
    CONSTRAINT ck_mod_decisions_reason_not_blank CHECK (
        NULLIF(BTRIM(reason), '') IS NOT NULL
    )
);

-- 3.3. review_claims: khoa mem chong 2 kiem duyet vien xu ly trung mot muc (lease 10 phut)
CREATE TABLE review_claims (
    entity_type            VARCHAR(32) NOT NULL,
    entity_id              UUID        NOT NULL,
    content_revision       INT         NOT NULL,
    reviewer_id            UUID        NOT NULL REFERENCES users(id),
    previous_review_status VARCHAR(32) NOT NULL,
    lease_until            TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (entity_type, entity_id),
    CONSTRAINT ck_review_claims_entity_type CHECK (
        entity_type IN ('POST', 'COMMENT', 'DIRECT_MESSAGE', 'USER', 'GROUP')
    ),
    CONSTRAINT ck_review_claims_revision CHECK (content_revision >= 0)
);

-- 3.4. reports: ho tro du 5 loai; dung 2 Partial Unique Index tach biet thay cho UNIQUE toan bang (RULE-S06)
CREATE TABLE reports (
    id               UUID PRIMARY KEY,
    entity_type      VARCHAR(32)   NOT NULL,
    entity_id        UUID          NOT NULL,
    content_revision INT           NOT NULL DEFAULT 0,
    reporter_id      UUID          NOT NULL REFERENCES users(id),
    reason           VARCHAR(1000) NOT NULL,
    status           VARCHAR(24)   NOT NULL DEFAULT 'OPEN',
    created_at       TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_reports_entity_type CHECK (
        entity_type IN ('POST', 'COMMENT', 'DIRECT_MESSAGE', 'USER', 'GROUP')
    ),
    CONSTRAINT ck_reports_status CHECK (status IN ('OPEN', 'RESOLVED', 'DISMISSED')),
    CONSTRAINT ck_reports_revision CHECK (content_revision >= 0),
    CONSTRAINT ck_reports_reason_not_blank CHECK (NULLIF(BTRIM(reason), '') IS NOT NULL)
);

-- 3.5. appeals: khang nghi cho noi dung (POST/COMMENT/DIRECT_MESSAGE) & nhom bi dinh chi (GROUP)
CREATE TABLE appeals (
    id                        UUID PRIMARY KEY,
    entity_type               VARCHAR(32)   NOT NULL,
    entity_id                 UUID          NOT NULL,
    content_revision          INT           NOT NULL,
    appealed_decision_version INT           NOT NULL,
    author_id                 UUID          NOT NULL REFERENCES users(id),
    reason                    VARCHAR(1000) NOT NULL,
    status                    VARCHAR(24)   NOT NULL DEFAULT 'OPEN',
    outcome                   VARCHAR(24)   NULL,
    resolution_reason         VARCHAR(1000) NULL,
    resolved_by               UUID          NULL REFERENCES users(id),
    resolved_at               TIMESTAMP WITH TIME ZONE NULL,
    created_at                TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_appeals_entity_decision UNIQUE (entity_type, entity_id, content_revision, appealed_decision_version),
    CONSTRAINT ck_appeals_entity_type CHECK (
        entity_type IN ('POST', 'COMMENT', 'DIRECT_MESSAGE', 'USER', 'GROUP')
    ),
    CONSTRAINT ck_appeals_status CHECK (status IN ('OPEN', 'RESOLVED')),
    CONSTRAINT ck_appeals_outcome CHECK (outcome IS NULL OR outcome IN ('UPHELD', 'REJECTED')),
    CONSTRAINT ck_appeals_versions CHECK (content_revision >= 0 AND appealed_decision_version >= 1),
    CONSTRAINT ck_appeals_reason_not_blank CHECK (NULLIF(BTRIM(reason), '') IS NOT NULL)
);

-- =============================================================================
-- 4. Chi muc (Indexes): Hang cho uu tien, FK, Idempotency, Chong spam & pg_trgm
-- =============================================================================

-- users: hang cho bao cao tai khoan & tim kiem nguoi dung theo username/display_name
CREATE INDEX idx_users_moderation_queue
    ON users (review_status, priority_score DESC, created_at ASC)
    WHERE review_status IN ('QUEUED', 'UNDER_REVIEW');

CREATE INDEX idx_users_search_trgm
    ON users USING gin (username gin_trgm_ops, display_name gin_trgm_ops);

-- posts: idempotency, hang cho uu tien, FK author/shared_post & tim kiem body pg_trgm
CREATE UNIQUE INDEX uq_posts_author_create_key
    ON posts (author_id, create_key)
    WHERE create_key IS NOT NULL;

CREATE INDEX idx_posts_moderation_queue
    ON posts (review_status, priority_score DESC, created_at ASC);

CREATE INDEX idx_posts_author_created
    ON posts (author_id, created_at DESC);

CREATE INDEX idx_posts_shared_post_id
    ON posts (shared_post_id)
    WHERE shared_post_id IS NOT NULL;

CREATE INDEX idx_posts_body_trgm
    ON posts USING gin (body gin_trgm_ops);

-- comments: idempotency, hang cho uu tien & FK parent/author
CREATE UNIQUE INDEX uq_comments_author_create_key
    ON comments (author_id, create_key)
    WHERE create_key IS NOT NULL;

CREATE INDEX idx_comments_moderation_queue
    ON comments (review_status, priority_score DESC, created_at ASC);

CREATE INDEX idx_comments_parent_id
    ON comments (parent_id)
    WHERE parent_id IS NOT NULL;

CREATE INDEX idx_comments_author_id
    ON comments (author_id);

-- moderation_jobs: chong 2 job dang chay trung revision nhung van cho tao job moi khi DM bi Report hoac retry
CREATE UNIQUE INDEX uq_jobs_active_revision
    ON moderation_jobs (entity_type, entity_id, content_revision)
    WHERE status IN ('QUEUED', 'PROCESSING', 'RETRY_WAIT');

CREATE INDEX idx_jobs_worker_poll
    ON moderation_jobs (status, next_retry_at, created_at);

-- ai_analyses & audit_logs: FK va truy vet timeline theo thuc the
CREATE INDEX idx_ai_analyses_job_id
    ON ai_analyses (job_id);

CREATE INDEX idx_ai_analyses_entity
    ON ai_analyses (entity_type, entity_id, analyzed_at DESC);

CREATE INDEX idx_audit_logs_entity_created
    ON audit_logs (entity_type, entity_id, created_at DESC);

CREATE INDEX idx_audit_logs_actor_id
    ON audit_logs (actor_id)
    WHERE actor_id IS NOT NULL;

-- post_media: FK, chan lai anh trung sha256 da HIDE/CRITICAL khong goi AI (Lop 2 chong spam - RULE-S06) & don anh mo coi 24h
CREATE INDEX idx_post_media_post_id
    ON post_media (post_id);

CREATE INDEX idx_post_media_uploader_id
    ON post_media (uploader_id);

CREATE INDEX idx_post_media_sha256
    ON post_media (sha256_checksum);

CREATE INDEX idx_post_media_orphan_created
    ON post_media (created_at)
    WHERE post_id IS NULL;

-- moderation_decisions & review_claims
CREATE INDEX idx_mod_decisions_entity
    ON moderation_decisions (entity_type, entity_id, decided_at DESC);

CREATE INDEX idx_mod_decisions_reviewer_id
    ON moderation_decisions (reviewer_id);

CREATE INDEX idx_review_claims_reviewer_id
    ON review_claims (reviewer_id);

CREATE INDEX idx_review_claims_lease_until
    ON review_claims (lease_until);

-- reports: 2 Partial Unique Index tach biet tranh loi 23505 khi USER/GROUP tai pham sau RESOLVED (RULE-S06)
CREATE UNIQUE INDEX uq_reports_content_revision
    ON reports (entity_type, entity_id, content_revision, reporter_id)
    WHERE entity_type NOT IN ('USER', 'GROUP');

CREATE UNIQUE INDEX uq_reports_entity_open
    ON reports (entity_type, entity_id, reporter_id)
    WHERE entity_type IN ('USER', 'GROUP') AND status = 'OPEN';

CREATE INDEX idx_reports_entity_status
    ON reports (entity_type, entity_id, status);

CREATE INDEX idx_reports_reporter_id
    ON reports (reporter_id);

-- appeals
CREATE INDEX idx_appeals_status_created
    ON appeals (status, created_at ASC);

CREATE INDEX idx_appeals_author_id
    ON appeals (author_id);

CREATE INDEX idx_appeals_resolved_by
    ON appeals (resolved_by)
    WHERE resolved_by IS NOT NULL;
