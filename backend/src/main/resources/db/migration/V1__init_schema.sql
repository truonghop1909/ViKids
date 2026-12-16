-- V1: Khoi tao schema cot loi theo De cuong ShieldVI
-- Gom: users, posts, comments, moderation_jobs, ai_analyses, audit_logs

CREATE TABLE users (
    id            UUID PRIMARY KEY,
    username      VARCHAR(30)  NOT NULL UNIQUE,
    email         VARCHAR(254) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    role          VARCHAR(16)  NOT NULL DEFAULT 'USER',
    status        VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
    created_at    TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_users_role   CHECK (role IN ('USER', 'MODERATOR', 'ADMIN')),
    CONSTRAINT ck_users_status CHECK (status IN ('ACTIVE', 'SUSPENDED'))
);

CREATE TABLE posts (
    id                UUID PRIMARY KEY,
    author_id         UUID NOT NULL REFERENCES users(id),
    body              TEXT NOT NULL,
    content_revision  INT  NOT NULL DEFAULT 1,
    visibility_status VARCHAR(24) NOT NULL DEFAULT 'PENDING_MODERATION',
    review_status     VARCHAR(24) NOT NULL DEFAULT 'QUEUED',
    risk_tier         VARCHAR(16) NOT NULL DEFAULT 'UNKNOWN',
    created_at        TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_posts_visibility CHECK (
        visibility_status IN ('PENDING_MODERATION', 'PUBLISHED', 'PUBLISHED_FLAGGED', 'HELD_FOR_REVIEW', 'HIDDEN', 'DELETED_BY_AUTHOR')
    )
);

CREATE TABLE comments (
    id                UUID PRIMARY KEY,
    post_id           UUID NOT NULL REFERENCES posts(id),
    parent_id         UUID NULL REFERENCES comments(id),
    author_id         UUID NOT NULL REFERENCES users(id),
    body              TEXT NOT NULL,
    content_revision  INT  NOT NULL DEFAULT 1,
    visibility_status VARCHAR(24) NOT NULL DEFAULT 'PENDING_MODERATION',
    review_status     VARCHAR(24) NOT NULL DEFAULT 'QUEUED',
    risk_tier         VARCHAR(16) NOT NULL DEFAULT 'UNKNOWN',
    created_at        TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE moderation_jobs (
    id               UUID PRIMARY KEY,
    entity_type      VARCHAR(16) NOT NULL,
    entity_id        UUID        NOT NULL,
    content_revision INT         NOT NULL,
    status           VARCHAR(24) NOT NULL DEFAULT 'QUEUED',
    attempts         INT         NOT NULL DEFAULT 0,
    last_error       VARCHAR(255) NULL,
    created_at       TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at       TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_jobs_entity CHECK (entity_type IN ('POST', 'COMMENT')),
    CONSTRAINT ck_jobs_status CHECK (status IN ('QUEUED', 'PROCESSING', 'SUCCEEDED', 'RETRY_WAIT', 'FAILED'))
);

CREATE TABLE ai_analyses (
    id                 UUID PRIMARY KEY,
    job_id             UUID NOT NULL REFERENCES moderation_jobs(id),
    model_version      VARCHAR(100) NOT NULL,
    toxicity_score     DOUBLE PRECISION NOT NULL,
    ai_label           VARCHAR(16)  NOT NULL,
    suggested_action   VARCHAR(24)  NOT NULL,
    decision_authority VARCHAR(16)  NOT NULL DEFAULT 'advisory',
    signals_json       TEXT         NOT NULL DEFAULT '[]',
    analyzed_at        TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE audit_logs (
    id                UUID PRIMARY KEY,
    entity_type       VARCHAR(16) NOT NULL,
    entity_id         UUID        NOT NULL,
    actor_id          UUID        NULL REFERENCES users(id),
    actor_role        VARCHAR(16) NOT NULL,
    event_type        VARCHAR(32) NOT NULL,
    reason            VARCHAR(500) NOT NULL,
    before_visibility VARCHAR(24) NULL,
    after_visibility  VARCHAR(24) NOT NULL,
    created_at        TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_posts_feed ON posts (visibility_status, created_at DESC);
CREATE INDEX idx_comments_post ON comments (post_id, created_at ASC);
CREATE INDEX idx_jobs_status ON moderation_jobs (status, created_at ASC);
