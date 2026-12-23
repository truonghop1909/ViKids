-- V2: Mo rong schema cot loi RBAC, mang xa hoi & kiem duyet (Chặng 2 - P2-02)
-- Khong chinh sua V1__init_schema.sql (RULE-D02); khong tao bang groups hay FK posts.group_id (thuoc V3 - P2-03).
-- Tong so bang sau V2: 15 bang (6 bang V1 + 9 bang moi: roles, user_roles, permissions, profiles, media_files, moderation_decisions, moderation_claims, reports, appeals).

-- =============================================================================
-- 1. Extensions ho tro tim kiem tieng Viet (pg_trgm & unaccent)
-- =============================================================================
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE EXTENSION IF NOT EXISTS unaccent;

-- =============================================================================
-- 2. Mo rong 6 bang hien co tu V1
-- =============================================================================

-- 2.1. users: hang cho kiem duyet tai khoan bi bao cao (cot ho so da tach sang profiles; is_on_duty thuoc V5)
ALTER TABLE users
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

-- Drop ck_jobs_status truoc khi UPDATE FAILED -> FAILED_PERMANENTLY de tranh loi PostgreSQL 23514 (RULE-D02)
ALTER TABLE moderation_jobs
    DROP CONSTRAINT ck_jobs_status;

UPDATE moderation_jobs
SET status = 'FAILED_PERMANENTLY'
WHERE status = 'FAILED';

ALTER TABLE moderation_jobs
    DROP CONSTRAINT ck_jobs_entity,
    ADD CONSTRAINT ck_jobs_entity CHECK (
        entity_type IN ('POST', 'COMMENT', 'DIRECT_MESSAGE')
    ),
    ADD CONSTRAINT ck_jobs_status CHECK (
        status IN ('QUEUED', 'PROCESSING', 'SUCCEEDED', 'RETRY_WAIT', 'FAILED_PERMANENTLY')
    ),
    ADD CONSTRAINT ck_jobs_outcome CHECK (
        outcome IS NULL OR outcome IN ('APPLIED', 'STALE_IGNORED', 'FAILED')
    ),
    ADD CONSTRAINT ck_jobs_counters CHECK (
        attempts >= 0 AND content_revision >= 1 AND expected_decision_version >= 1
    );

-- 2.5. ai_analyses: bo sung 5 cot thieu tu V1, source_scores_json, noi ai_label va chuyen signals_json sang JSONB
-- Phai DROP DEFAULT dang TEXT truoc khi ep kieu JSONB de tranh loi cast tu dong tren PostgreSQL
ALTER TABLE ai_analyses
    ADD COLUMN entity_type        VARCHAR(32)      NULL,
    ADD COLUMN entity_id          UUID             NULL,
    ADD COLUMN content_revision   INT              NULL,
    ADD COLUMN lexicon_version    VARCHAR(64)      NULL,
    ADD COLUMN threshold          DOUBLE PRECISION NULL,
    ADD COLUMN source_scores_json JSONB            NOT NULL DEFAULT '{}'::jsonb,
    ALTER COLUMN ai_label TYPE VARCHAR(32),
    ALTER COLUMN signals_json DROP DEFAULT,
    ALTER COLUMN signals_json TYPE JSONB USING signals_json::jsonb,
    ALTER COLUMN signals_json SET DEFAULT '[]'::jsonb,
    ADD CONSTRAINT ck_ai_analyses_entity_type CHECK (
        entity_type IS NULL OR entity_type IN ('POST', 'COMMENT', 'DIRECT_MESSAGE')
    ),
    ADD CONSTRAINT ck_ai_analyses_authority CHECK (
        decision_authority = 'advisory'
    ),
    ADD CONSTRAINT ck_ai_analyses_toxicity CHECK (
        toxicity_score >= 0.0 AND toxicity_score <= 1.0
    ),
    ADD CONSTRAINT ck_ai_analyses_signals_array CHECK (
        jsonb_typeof(signals_json) = 'array'
    );

-- 2.6. audit_logs: noi entity_type du 7 loai, noi reason len VARCHAR(1000) khop moderation_decisions/reports/appeals & cho phep after_visibility NULL
ALTER TABLE audit_logs
    ALTER COLUMN entity_type TYPE VARCHAR(32),
    ALTER COLUMN reason TYPE VARCHAR(1000),
    ALTER COLUMN after_visibility DROP NOT NULL,
    ADD COLUMN content_revision INT         NULL,
    ADD COLUMN decision_version INT         NULL,
    ADD COLUMN policy_version   VARCHAR(32) NULL,
    ADD COLUMN details_json     JSONB       NOT NULL DEFAULT '{}'::jsonb,
    ADD CONSTRAINT ck_audit_logs_entity_type CHECK (
        entity_type IN ('POST', 'COMMENT', 'DIRECT_MESSAGE', 'USER', 'GROUP', 'POLICY', 'SYSTEM')
    ),
    ADD CONSTRAINT ck_audit_logs_reason_not_blank CHECK (
        NULLIF(BTRIM(reason), '') IS NOT NULL
    );

-- =============================================================================
-- 3. Tao moi 9 bang cot loi (nang tong CSDL tu 6 -> 15 bang)
-- =============================================================================

-- 3.1. Cum RBAC chuan hoa (roles, user_roles, permissions) - Strict Role Separation (RULE-S01)
CREATE TABLE roles (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    code        VARCHAR(32)  NOT NULL UNIQUE,
    description VARCHAR(255) NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_roles_code_not_blank CHECK (NULLIF(BTRIM(code), '') IS NOT NULL)
);

CREATE TABLE user_roles (
    user_id     UUID        NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    role_id     UUID        NOT NULL REFERENCES roles(id) ON DELETE RESTRICT,
    assigned_by UUID        NULL REFERENCES users(id),
    assigned_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, role_id)
);

CREATE TABLE permissions (
    id            UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    role_id       UUID        NOT NULL REFERENCES roles(id) ON DELETE CASCADE,
    function_code VARCHAR(64) NOT NULL,
    command_code  VARCHAR(32) NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_permissions_role_func_cmd UNIQUE (role_id, function_code, command_code),
    CONSTRAINT ck_permissions_func_not_blank CHECK (NULLIF(BTRIM(function_code), '') IS NOT NULL),
    CONSTRAINT ck_permissions_cmd_not_blank CHECK (NULLIF(BTRIM(command_code), '') IS NOT NULL)
);

-- Seed 3 vai tro doc lap (khong ke thua RBAC - RULE-S01)
INSERT INTO roles (code, description) VALUES
    ('USER',      'Người dùng cuối độc quyền phân hệ Mạng xã hội ViKids'),
    ('MODERATOR', 'Kiểm duyệt viên 24/7 độc quyền phân hệ Kiểm duyệt nội dung, báo cáo và kháng nghị'),
    ('ADMIN',     'Quản trị viên hệ thống độc quyền quản trị tài khoản, phân quyền, nhóm và chính sách')
ON CONFLICT (code) DO NOTHING;

-- Backfill an toan vai tro tu cot users.role (V1) sang user_roles truoc khi go cot cu
INSERT INTO user_roles (user_id, role_id)
SELECT u.id, r.id
FROM users u
JOIN roles r ON r.code = u.role
ON CONFLICT (user_id, role_id) DO NOTHING;

-- Seed ma tran permissions (role_id, function_code, command_code) theo Strict Role Separation:
-- Chi dung chung duy nhat cum phien AUTH; tach biet hoan toan USER / MODERATOR / ADMIN (RULE-S01)
INSERT INTO permissions (role_id, function_code, command_code)
SELECT r.id, p.function_code, p.command_code
FROM roles r
JOIN (
    VALUES
        -- === USER: Phien xac thuc & Doc quyen Mang xa hoi ===
        ('USER',      'AUTH',                'READ'),
        ('USER',      'AUTH',                'UPDATE'),
        ('USER',      'AUTH',                'LOGOUT'),
        ('USER',      'PROFILE',             'READ'),
        ('USER',      'PROFILE',             'UPDATE'),
        ('USER',      'FEED',                'READ'),
        ('USER',      'POST',                'READ'),
        ('USER',      'POST',                'CREATE'),
        ('USER',      'POST',                'UPDATE'),
        ('USER',      'POST',                'DELETE'),
        ('USER',      'COMMENT',             'READ'),
        ('USER',      'COMMENT',             'CREATE'),
        ('USER',      'COMMENT',             'UPDATE'),
        ('USER',      'COMMENT',             'DELETE'),
        ('USER',      'MEDIA',               'READ'),
        ('USER',      'MEDIA',               'CREATE'),
        ('USER',      'FRIEND',              'READ'),
        ('USER',      'FRIEND',              'CREATE'),
        ('USER',      'FRIEND',              'UPDATE'),
        ('USER',      'FRIEND',              'DELETE'),
        ('USER',      'CHAT',                'READ'),
        ('USER',      'CHAT',                'CREATE'),
        ('USER',      'CHAT',                'UPDATE'),
        ('USER',      'CHAT',                'DELETE'),
        ('USER',      'GROUP',               'READ'),
        ('USER',      'GROUP',               'CREATE'),
        ('USER',      'GROUP',               'UPDATE'),
        ('USER',      'GROUP',               'DELETE'),
        ('USER',      'REPORT',              'CREATE'),
        ('USER',      'APPEAL',              'READ'),
        ('USER',      'APPEAL',              'CREATE'),

        -- === MODERATOR: Phien xac thuc & Doc quyen Kiem duyet 24/7 ===
        ('MODERATOR', 'AUTH',                'READ'),
        ('MODERATOR', 'AUTH',                'UPDATE'),
        ('MODERATOR', 'AUTH',                'LOGOUT'),
        ('MODERATOR', 'MODERATION_DUTY',     'READ'),
        ('MODERATOR', 'MODERATION_DUTY',     'UPDATE'),
        ('MODERATOR', 'MODERATION_QUEUE',    'READ'),
        ('MODERATOR', 'MODERATION_QUEUE',    'CLAIM'),
        ('MODERATOR', 'MODERATION_DECISION', 'CREATE'),
        ('MODERATOR', 'MODERATION_APPEAL',   'READ'),
        ('MODERATOR', 'MODERATION_APPEAL',   'RESOLVE'),
        ('MODERATOR', 'MODERATION_AUDIT',    'READ'),
        ('MODERATOR', 'MEDIA_EVIDENCE',      'READ'),

        -- === ADMIN: Phien xac thuc & Doc quyen Quan tri he thong ===
        ('ADMIN',     'AUTH',                'READ'),
        ('ADMIN',     'AUTH',                'UPDATE'),
        ('ADMIN',     'AUTH',                'LOGOUT'),
        ('ADMIN',     'ADMIN_USER',          'READ'),
        ('ADMIN',     'ADMIN_USER',          'CREATE'),
        ('ADMIN',     'ADMIN_USER',          'UPDATE'),
        ('ADMIN',     'ADMIN_ROLE',          'READ'),
        ('ADMIN',     'ADMIN_ROLE',          'UPDATE'),
        ('ADMIN',     'ADMIN_PERMISSION',    'READ'),
        ('ADMIN',     'ADMIN_PERMISSION',    'CREATE'),
        ('ADMIN',     'ADMIN_PERMISSION',    'DELETE'),
        ('ADMIN',     'ADMIN_GROUP',         'READ'),
        ('ADMIN',     'ADMIN_GROUP',         'UPDATE'),
        ('ADMIN',     'ADMIN_SYSTEM',        'READ'),
        ('ADMIN',     'ADMIN_POLICY',        'READ'),
        ('ADMIN',     'ADMIN_POLICY',        'UPDATE'),
        ('ADMIN',     'ADMIN_AUDIT',         'READ')
) AS p(role_code, function_code, command_code)
    ON r.code = p.role_code
ON CONFLICT (role_id, function_code, command_code) DO NOTHING;

-- Go constraint cu va xoa cot users.role sau khi da backfill an toan sang user_roles (RULE-D02)
ALTER TABLE users
    DROP CONSTRAINT IF EXISTS ck_users_role,
    DROP COLUMN role;

-- 3.2. profiles: tach ho so ca nhan 1-1 khoi users (giu gon bang xac thuc & tranh nap JSONB o API danh sach - RULE-P01)
CREATE TABLE profiles (
    user_id      UUID         PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    display_name VARCHAR(100) NULL,
    bio          VARCHAR(500) NULL,
    avatar_url   VARCHAR(500) NULL,
    cover_url    VARCHAR(500) NULL,
    grade_level  VARCHAR(20)  NULL,
    gender       VARCHAR(20)  NULL,
    interests    JSONB        NOT NULL DEFAULT '[]'::jsonb,
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_profiles_grade_level CHECK (
        grade_level IS NULL OR grade_level IN ('PRIMARY', 'SECONDARY', 'HIGH_SCHOOL', 'UNIVERSITY')
    ),
    CONSTRAINT ck_profiles_gender CHECK (
        gender IS NULL OR gender IN ('UNSPECIFIED', 'MALE', 'FEMALE')
    ),
    CONSTRAINT ck_profiles_interests_array CHECK (
        jsonb_typeof(interests) = 'array'
    )
);

-- Backfill an toan cho cac tai khoan da ton tai tu V1 tranh mat dong khi JOIN profiles
INSERT INTO profiles (user_id)
SELECT id FROM users
ON CONFLICT (user_id) DO NOTHING;

-- 3.3. media_files: dung chung cho bai viet (post_id) va tin nhan chat (post_id NULL), luon <= 5MB sau strip EXIF/nen (RULE-S05)
CREATE TABLE media_files (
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
    CONSTRAINT ck_media_files_type CHECK (media_type IN ('IMAGE')),
    CONSTRAINT ck_media_files_mime CHECK (mime_type IN ('image/jpeg', 'image/png', 'image/webp')),
    CONSTRAINT ck_media_files_size CHECK (file_size_bytes > 0 AND file_size_bytes <= 5242880)
);

-- 3.4. moderation_decisions (append-only - RULE-A06): tach biet human_label & edge_case_tags_json voi AI (RULE-A04)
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
    CONSTRAINT uq_mod_decisions_entity_version UNIQUE (entity_type, entity_id, decision_version),
    CONSTRAINT ck_mod_decisions_tags_array CHECK (
        jsonb_typeof(edge_case_tags_json) = 'array'
    ),
    CONSTRAINT ck_mod_decisions_reason_not_blank CHECK (
        NULLIF(BTRIM(reason), '') IS NOT NULL
    )
);

-- 3.5. moderation_claims: khoa mem chong 2 kiem duyet vien xu ly trung mot muc (lease 10 phut)
CREATE TABLE moderation_claims (
    entity_type            VARCHAR(32) NOT NULL,
    entity_id              UUID        NOT NULL,
    content_revision       INT         NOT NULL,
    reviewer_id            UUID        NOT NULL REFERENCES users(id),
    previous_review_status VARCHAR(32) NOT NULL,
    lease_until            TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (entity_type, entity_id),
    CONSTRAINT ck_moderation_claims_entity_type CHECK (
        entity_type IN ('POST', 'COMMENT', 'DIRECT_MESSAGE', 'USER', 'GROUP')
    ),
    CONSTRAINT ck_moderation_claims_revision CHECK (content_revision >= 0)
);

-- 3.6. reports: ho tro du 5 loai; dung 2 Partial Unique Index tach biet thay cho UNIQUE toan bang (RULE-S06)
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

-- 3.7. appeals: khang nghi cho noi dung (POST/COMMENT/DIRECT_MESSAGE) & nhom bi dinh chi (GROUP)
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
        entity_type IN ('POST', 'COMMENT', 'DIRECT_MESSAGE', 'GROUP')
    ),
    CONSTRAINT ck_appeals_status CHECK (status IN ('OPEN', 'RESOLVED')),
    CONSTRAINT ck_appeals_outcome CHECK (outcome IS NULL OR outcome IN ('UPHELD', 'REJECTED')),
    CONSTRAINT ck_appeals_versions CHECK (content_revision >= 0 AND appealed_decision_version >= 1),
    CONSTRAINT ck_appeals_reason_not_blank CHECK (NULLIF(BTRIM(reason), '') IS NOT NULL),
    CONSTRAINT ck_appeals_resolved_complete CHECK (
        status = 'OPEN'
        OR (
            outcome IS NOT NULL
            AND resolved_by IS NOT NULL
            AND resolved_at IS NOT NULL
            AND NULLIF(BTRIM(resolution_reason), '') IS NOT NULL
        )
    )
);

-- =============================================================================
-- 4. Chi muc (Indexes): RBAC, Hang cho uu tien, FK, Idempotency, Chong spam & pg_trgm
-- =============================================================================

-- user_roles & permissions: index FK phuc vu truy van vai tro, loc Moderator & nap ma tran quyen
CREATE INDEX idx_user_roles_role_id
    ON user_roles (role_id);

CREATE INDEX idx_user_roles_assigned_by
    ON user_roles (assigned_by)
    WHERE assigned_by IS NOT NULL;

CREATE INDEX idx_permissions_role_id
    ON permissions (role_id);

-- users & profiles: hang cho bao cao tai khoan & 2 GIN index pg_trgm tach biet phuc vu tim kiem nguoi dung
CREATE INDEX idx_users_moderation_queue
    ON users (review_status, priority_score DESC, created_at ASC)
    WHERE review_status IN ('QUEUED', 'UNDER_REVIEW');

CREATE INDEX idx_users_username_trgm
    ON users USING gin (username gin_trgm_ops);

CREATE INDEX idx_profiles_display_name_trgm
    ON profiles USING gin (display_name gin_trgm_ops);

-- posts: tao lai idx_posts_feed kem tie-breaker id DESC, idempotency, hang cho uu tien, FK author/shared_post & tim kiem body pg_trgm
DROP INDEX IF EXISTS idx_posts_feed;
CREATE INDEX idx_posts_feed
    ON posts (visibility_status, created_at DESC, id DESC);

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

-- comments: tao lai idx_comments_post kem tie-breaker id ASC, idempotency, hang cho uu tien & FK parent/author
DROP INDEX IF EXISTS idx_comments_post;
CREATE INDEX idx_comments_post
    ON comments (post_id, created_at ASC, id ASC);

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

DROP INDEX IF EXISTS idx_jobs_status;
CREATE INDEX idx_jobs_worker_poll
    ON moderation_jobs (status, next_retry_at, created_at);

CREATE INDEX idx_jobs_processing_lease
    ON moderation_jobs (lease_until)
    WHERE status = 'PROCESSING';

-- ai_analyses & audit_logs: 1-0..1 unique job_id va truy vet timeline theo thuc the
CREATE UNIQUE INDEX uq_ai_analyses_job_id
    ON ai_analyses (job_id);

CREATE INDEX idx_ai_analyses_entity
    ON ai_analyses (entity_type, entity_id, analyzed_at DESC);

CREATE INDEX idx_audit_logs_entity_created
    ON audit_logs (entity_type, entity_id, created_at DESC);

CREATE INDEX idx_audit_logs_actor_id
    ON audit_logs (actor_id)
    WHERE actor_id IS NOT NULL;

-- media_files: FK, chan lai anh trung sha256 hien van dang HIDDEN khong goi AI (Lop 2 chong spam - RULE-S06) & don anh mo coi 24h
CREATE INDEX idx_media_files_post_id
    ON media_files (post_id);

CREATE INDEX idx_media_files_uploader_id
    ON media_files (uploader_id);

CREATE INDEX idx_media_files_sha256
    ON media_files (sha256_checksum);

CREATE INDEX idx_media_files_orphan_created_at
    ON media_files (created_at)
    WHERE post_id IS NULL;

-- moderation_decisions & moderation_claims
CREATE INDEX idx_mod_decisions_entity
    ON moderation_decisions (entity_type, entity_id, decided_at DESC);

CREATE INDEX idx_mod_decisions_reviewer_id
    ON moderation_decisions (reviewer_id);

CREATE INDEX idx_moderation_claims_reviewer_id
    ON moderation_claims (reviewer_id);

CREATE INDEX idx_moderation_claims_lease_until
    ON moderation_claims (lease_until);

-- reports: 2 Partial Unique Index tach biet tranh loi 23505 khi USER/GROUP tai pham sau RESOLVED (RULE-S06)
CREATE UNIQUE INDEX uq_reports_content_revision
    ON reports (entity_type, entity_id, content_revision, reporter_id)
    WHERE entity_type NOT IN ('USER', 'GROUP');

CREATE UNIQUE INDEX uq_reports_entity_open
    ON reports (entity_type, entity_id, reporter_id)
    WHERE entity_type IN ('USER', 'GROUP') AND status = 'OPEN';

CREATE INDEX idx_reports_entity_status
    ON reports (entity_type, entity_id, status, created_at ASC);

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
