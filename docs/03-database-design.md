# 03. Thiết kế Cơ sở Dữ liệu (PostgreSQL 16 & ERD)

Tài liệu mô tả mô hình dữ liệu đầy đủ của **ViKids** (Mạng xã hội an toàn dành cho trẻ em Việt Nam) gồm **20 bảng** trên **PostgreSQL 16** (gồm **12 bảng cốt lõi kiểm duyệt & bài viết** + **8 bảng tương tác mạng xã hội, nhóm chat & nhóm cộng đồng**: `V1` có `6` bảng, `V2` có `5` bảng, `V3` có `8` bảng, `V4` có `1` bảng, `V5` chỉ `ALTER TABLE users`), quản lý phiên bản hoàn toàn bằng **Flyway**. Toàn bộ cơ sở dữ liệu do **Core Backend (`backend/`, Spring Boot)** sở hữu duy nhất để phục vụ đồng thời cả **Web Frontend (`frontend/`)** và **Android Mobile App (`mobile/`)** qua REST API (cả Client Web, Client Android và AI Service tuyệt đối không kết nối trực tiếp PostgreSQL).

---

## 1. Sơ đồ Thực thể Quan hệ (ERD)

```mermaid
erDiagram
    USERS ||--o{ POSTS : writes
    USERS ||--o{ COMMENTS : writes
    USERS ||--o{ POST_MEDIA : uploads
    USERS ||--o{ POST_LIKES : likes
    USERS ||--o{ COMMENT_LIKES : likes
    USERS ||--o{ FRIENDSHIPS : requests
    USERS ||--o{ CONVERSATIONS : creates
    USERS ||--o{ CONVERSATION_PARTICIPANTS : joins
    USERS ||--o{ DIRECT_MESSAGES : sends
    USERS ||--o{ GROUPS : creates
    USERS ||--o{ GROUP_MEMBERS : joins
    USERS ||--o{ REPORTS : submits
    USERS ||--o{ APPEALS : submits
    USERS ||--o{ MODERATION_DECISIONS : decides
    USERS ||--o{ REVIEW_CLAIMS : claims
    USERS ||--o{ AUDIT_LOGS : acts

    GROUPS ||--o{ GROUP_MEMBERS : has
    GROUPS |o--o{ POSTS : contains
    POSTS ||--o{ POSTS : shares
    POSTS ||--o{ POST_MEDIA : has
    POSTS ||--o{ POST_LIKES : receives
    POSTS ||--o{ COMMENTS : contains
    COMMENTS ||--o{ COMMENTS : replies_to
    COMMENTS ||--o{ COMMENT_LIKES : receives

    CONVERSATIONS ||--o{ CONVERSATION_PARTICIPANTS : has
    CONVERSATIONS ||--o{ DIRECT_MESSAGES : contains
    POST_MEDIA |o--o| DIRECT_MESSAGES : attached_to

    MODERATION_JOBS ||--o| AI_ANALYSES : produces
    AI_ANALYSES ||--o{ ATTACK_EVENTS : extracts

    USERS {
        uuid id PK
        varchar username UK
        varchar email UK
        varchar display_name
        text bio
        varchar avatar_url
        varchar password_hash
        varchar role
        varchar status
        varchar review_status
        int report_count
        double priority_score
        boolean is_on_duty
        timestamptz duty_updated_at
        timestamptz created_at
    }

    POSTS {
        uuid id PK
        uuid author_id FK
        uuid shared_post_id FK
        uuid group_id FK
        text body
        int content_revision
        int decision_version
        varchar visibility_status
        varchar review_status
        varchar risk_tier
        varchar policy_version
        bigint view_count
        int report_count
        double priority_score
        varchar create_key
        varchar request_hash
        timestamptz created_at
        timestamptz updated_at
    }

    POST_MEDIA {
        uuid id PK
        uuid post_id FK
        uuid uploader_id FK
        varchar media_type
        varchar storage_path
        varchar mime_type
        bigint file_size_bytes
        varchar sha256_checksum
        text ocr_text
        jsonb ocr_boxes_json
        jsonb visual_safety_json
        timestamptz created_at
    }

    COMMENTS {
        uuid id PK
        uuid post_id FK
        uuid parent_id FK
        uuid author_id FK
        text body
        int depth
        int content_revision
        int decision_version
        varchar visibility_status
        varchar review_status
        varchar risk_tier
        varchar policy_version
        int report_count
        double priority_score
        varchar create_key
        varchar request_hash
        timestamptz created_at
        timestamptz updated_at
    }

    POST_LIKES {
        uuid post_id PK
        uuid user_id PK
        timestamptz created_at
    }

    COMMENT_LIKES {
        uuid comment_id PK
        uuid user_id PK
        timestamptz created_at
    }

    FRIENDSHIPS {
        uuid id PK
        uuid user_low_id FK
        uuid user_high_id FK
        uuid requester_id FK
        varchar status
        timestamptz created_at
        timestamptz updated_at
    }

    CONVERSATIONS {
        uuid id PK
        varchar type
        varchar name
        varchar avatar_url
        uuid created_by FK
        timestamptz last_message_at
        timestamptz created_at
    }

    CONVERSATION_PARTICIPANTS {
        uuid conversation_id PK
        uuid user_id PK
        varchar role
        timestamptz last_read_at
        timestamptz joined_at
    }

    GROUPS {
        uuid id PK
        varchar name
        text description
        varchar avatar_url
        varchar privacy
        uuid created_by FK
        varchar status
        varchar review_status
        int report_count
        double priority_score
        timestamptz created_at
        timestamptz updated_at
    }

    GROUP_MEMBERS {
        uuid group_id PK
        uuid user_id PK
        varchar role
        varchar status
        timestamptz joined_at
    }

    DIRECT_MESSAGES {
        uuid id PK
        uuid conversation_id FK
        uuid sender_id FK
        uuid media_id FK
        text body
        int content_revision
        int decision_version
        varchar visibility_status
        varchar review_status
        varchar risk_tier
        int report_count
        double priority_score
        varchar create_key
        varchar request_hash
        timestamptz created_at
    }

    MODERATION_JOBS {
        uuid id PK
        uuid request_id UK
        varchar entity_type
        uuid entity_id
        int content_revision
        int expected_decision_version
        varchar policy_version
        varchar status
        varchar outcome
        int attempts
        uuid claim_token
        timestamptz lease_until
        timestamptz next_retry_at
        varchar last_error
        timestamptz created_at
        timestamptz updated_at
    }

    AI_ANALYSES {
        uuid id PK
        uuid job_id FK
        varchar entity_type
        uuid entity_id
        int content_revision
        varchar model_version
        varchar lexicon_version
        double threshold
        double toxicity_score
        varchar ai_label
        varchar suggested_action
        varchar decision_authority
        jsonb signals_json
        timestamptz analyzed_at
    }

    ATTACK_EVENTS {
        uuid id PK
        uuid ai_analysis_id FK
        uuid post_id
        uuid source_comment_id
        uuid actor_user_id
        uuid target_user_id
        varchar target_method
        varchar target_confidence
        varchar signal_type
        boolean is_repeated_part
        jsonb evidence_comment_ids
        timestamptz event_timestamp
    }

    MODERATION_DECISIONS {
        uuid id PK
        varchar entity_type
        uuid entity_id
        int content_revision
        int decision_version
        uuid reviewer_id FK
        varchar action
        varchar human_label
        jsonb edge_case_tags_json
        varchar reason
        varchar before_visibility
        varchar after_visibility
        timestamptz decided_at
    }

    REVIEW_CLAIMS {
        varchar entity_type PK
        uuid entity_id PK
        int content_revision
        uuid reviewer_id FK
        varchar previous_review_status
        timestamptz lease_until
    }

    REPORTS {
        uuid id PK
        varchar entity_type
        uuid entity_id
        int content_revision
        uuid reporter_id FK
        varchar reason
        varchar status
        timestamptz created_at
    }

    APPEALS {
        uuid id PK
        varchar entity_type
        uuid entity_id
        int content_revision
        int appealed_decision_version
        uuid author_id FK
        varchar reason
        varchar status
        varchar outcome
        varchar resolution_reason
        uuid resolved_by FK
        timestamptz resolved_at
        timestamptz created_at
    }

    AUDIT_LOGS {
        uuid id PK
        varchar entity_type
        uuid entity_id
        int content_revision
        int decision_version
        uuid actor_id FK
        varchar actor_role
        varchar event_type
        varchar reason
        varchar before_visibility
        varchar after_visibility
        varchar policy_version
        jsonb details_json
        timestamptz created_at
    }
```

---

## 2. Đặc tả chi tiết các nhóm bảng

### 2.1. Nhóm Tài khoản, Nội dung & Hình ảnh (OCR + Visual Safety) (4 bảng)
1. **`users`**: Tài khoản, hồ sơ (`display_name`, `bio`, `avatar_url`), phân quyền, hàng chờ kiểm duyệt tài khoản bị báo cáo (`review_status`, `report_count`, `priority_score`) và trạng thái trực kiểm duyệt (`is_on_duty`, `duty_updated_at`).
   - Ràng buộc: `username` (`UNIQUE`, 3–30 ký tự), `email` (`UNIQUE`), `role IN ('USER','MODERATOR','ADMIN')`, `status IN ('ACTIVE','SUSPENDED')`, `review_status VARCHAR(32) NOT NULL DEFAULT 'NOT_REQUIRED' CHECK (review_status IN ('NOT_REQUIRED','QUEUED','UNDER_REVIEW','APPROVED','REJECTED','RESOLVED'))`, `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0`, `is_on_duty BOOLEAN NOT NULL DEFAULT FALSE`, `duty_updated_at TIMESTAMPTZ`.
   - *(Ghi chú gọn nhẹ: không tạo thêm bảng lịch trực hay bảng báo cáo user riêng — giữ gọn ở tổng số **20 bảng**; giới hạn số mục tối đa mỗi kiểm duyệt viên giữ cùng lúc `maxConcurrentClaims` mặc định `3` lưu ở cấu hình ứng dụng Backend properties.)*
2. **`posts`**: Bài đăng chính, bài chia sẻ (`shared_post_id NULL REFERENCES posts(id)`, `CHECK (shared_post_id <> id)`) và bài đăng trong nhóm cộng đồng (`group_id UUID NULL REFERENCES groups(id)` — bổ sung ngay trong `V3` sau khi tạo bảng `groups`, KHÔNG tạo FK sang `groups` ở `V2`).
   - Phiên bản hóa: `content_revision`, `decision_version`, `policy_version`.
   - Tác động & Ưu tiên hàng chờ: `view_count BIGINT NOT NULL DEFAULT 0`, `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0`.
   - Idempotency: `UNIQUE (author_id, create_key)` (khi `create_key IS NOT NULL`) + `request_hash`.
   - Trạng thái (100% Publish-First — tạo mới/sửa bài đặt ngay `visibility_status = 'PUBLISHED'`; giữ `'PENDING_MODERATION'` trong CHECK constraint để tương thích ngược `V1`):
     - `visibility_status IN ('PENDING_MODERATION','PUBLISHED','PUBLISHED_FLAGGED','HELD_FOR_REVIEW','HIDDEN','DELETED_BY_AUTHOR')`
     - `review_status IN ('NOT_REQUIRED','QUEUED','UNDER_REVIEW','APPROVED','REJECTED','APPEALED','RESOLVED')`
     - `risk_tier IN ('LOW','REVIEW','HIGH','CRITICAL','UNKNOWN')` *(5 mức — bắt buộc drop & tạo lại CHECK constraint ở `V2` để hỗ trợ `'CRITICAL'`)*
3. **`post_media`**: Lưu tệp ảnh đính kèm cho cả **bài viết (`posts`, gồm bài trong nhóm cộng đồng)** và **tin nhắn (`direct_messages.media_id`, dùng chung `DIRECT` 1–1 & `GROUP` nhóm chat)**, cùng dữ liệu chữ trích xuất bằng OCR và điểm an toàn thị giác (NSFW/bạo lực) — tái sử dụng hoàn toàn, không tạo bảng media riêng cho chat/nhóm (giữ gọn **20 bảng**).
   - Các cột chuẩn (12 cột): `id`, `post_id` (**cho phép `NULL`** khi vừa upload hoặc khi ảnh gắn vào `direct_messages`), `uploader_id`, `media_type` (`CHECK (media_type IN ('IMAGE'))`, mặc định `'IMAGE'`), `storage_path`, `mime_type` (`image/jpeg`, `image/png`, `image/webp`), `file_size_bytes` (**giữ nguyên bất biến `<= 5MB`** sau khi `ImageCompressionService` kiểm tra trần DoS `20MB` + magic bytes MIME, **luôn chuẩn hóa hướng EXIF và xóa sạch toàn bộ siêu dữ liệu EXIF / GPS / thông tin thiết bị cho 100% ảnh kể cả `<= 5MB`** để bảo vệ tọa độ nhà/trường học của trẻ em, và nén/resize nếu vẫn `> 5MB` xuống `<= 5MB`), `sha256_checksum` *(tính trên tệp cuối sau khi strip EXIF/nén; gắn index `post_media(sha256_checksum)` ở `V2` để `ModerationWorker` tra cứu và chặn ngay ảnh tải lại từng bị `HIDE`/`CRITICAL` mà không gọi AI Service — Lớp 2 chống spam)*, `ocr_text`, `ocr_boxes_json` (tọa độ vùng chữ trên ảnh/meme/ảnh chụp màn hình), `visual_safety_json` (điểm `nsfw_score`, `violence_score`, `labels`, `model_version` từ nhánh Visual Safety), `created_at`.
   - Quyền xem tệp (`GET /api/v1/media/{mediaId}`) kiểm tra chặt theo `posts.visibility_status` (kèm kiểm tra thành viên `APPROVED` nếu bài thuộc nhóm `PRIVATE`) hoặc theo `conversation_participants` & `RULE-S07` (nếu gắn vào `direct_messages`).
4. **`comments`**: Bình luận & cây trả lời nhiều cấp.
   - `post_id FK`, `parent_id FK` (`parent_id <> id`, cùng `post_id`, `depth BETWEEN 0 AND 32`), versioning, idempotency, 5 mức `risk_tier` (`'CRITICAL'` ở `V2`) và cột ưu tiên `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0` (kế thừa `posts.view_count` khi tính `priority_score`).

### 2.2. Nhóm Tương tác Mạng xã hội, Nhóm chat & Nhóm cộng đồng (8 bảng)
5. **`post_likes`** & 6. **`comment_likes`**: Khóa chính tổng hợp `(post_id, user_id)` và `(comment_id, user_id)` — đảm bảo mỗi người thả tim tối đa 1 lần, toggle idempotent.
7. **`friendships`**: Quản lý kết bạn và chặn người dùng.
   - Chuẩn hóa cặp `user_low_id < user_high_id` kèm `UNIQUE (user_low_id, user_high_id)` để không bao giờ phát sinh 2 dòng ngược chiều giữa cùng 2 người.
   - `requester_id`: người gửi lời mời hoặc người thực hiện chặn; `status IN ('PENDING','ACCEPTED','BLOCKED')`.
8. **`conversations`** & 9. **`conversation_participants`**: Hỗ trợ cả **Hội thoại 1–1 (`DIRECT`)** lẫn **Nhóm chat (`GROUP` — không giới hạn thành viên, 0 bảng mới)**:
   - `conversations`: `type VARCHAR(16) NOT NULL CHECK (type IN ('DIRECT', 'GROUP'))`, `name VARCHAR(120) NULL` kèm `CHECK (type = 'DIRECT' OR NULLIF(BTRIM(name), '') IS NOT NULL)`, `avatar_url VARCHAR(255) NULL` (chọn từ bộ Avatar preset an toàn whitelist), `created_by UUID NULL REFERENCES users(id)`, `last_message_at`, `created_at`.
   - `conversation_participants`: PK `(conversation_id, user_id)`, `role VARCHAR(16) NOT NULL DEFAULT 'MEMBER' CHECK (role IN ('OWNER', 'MEMBER'))`, `last_read_at`, `joined_at` (bổ sung index `(user_id, conversation_id)` và `(conversation_id, joined_at ASC)` phục vụ phân trang, tìm kiếm thành viên kết hợp GIN `pg_trgm` trên `users` & tự động chuyển `OWNER`).
10. **`direct_messages`**: Tin nhắn dùng chung cho cả **hội thoại 1–1 (`DIRECT`)** và **Nhóm chat (`GROUP`)** (giữ nguyên `entity_type = 'DIRECT_MESSAGE'` trên toàn bộ hệ thống kiểm duyệt; hỗ trợ văn bản và/hoặc 1 ảnh `IMAGE` ≤ `5MB`).
    - Bổ sung 1 cột `media_id UUID NULL REFERENCES post_media(id)` (kèm partial `UNIQUE` index `WHERE media_id IS NOT NULL` chống gắn trùng 1 ảnh vào nhiều tin nhắn); cho phép `body` rỗng/`NULL` nếu có ảnh, kèm ràng buộc **`CHECK (NULLIF(BTRIM(body), '') IS NOT NULL OR media_id IS NOT NULL)`**.
    - Mặc định `visibility_status = 'PUBLISHED'`, `review_status = 'NOT_REQUIRED'`, hỗ trợ 5 mức `risk_tier IN ('LOW','REVIEW','HIGH','CRITICAL','UNKNOWN')` cùng `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0` (`view_count = 0` khi tính điểm ưu tiên).
    - Với tin nhắn có `media_id` (cả `DIRECT` & `GROUP`), AI quét tự động OCR + Visual Safety: `LOW`/`REVIEW`/`UNKNOWN` giữ `PUBLISHED` + `NOT_REQUIRED`; mức **`CRITICAL`** tự xóa mềm `HIDDEN` + `NOT_REQUIRED` (Zero-Human-Eyes, chỉ mở kèm 10 tin ngữ cảnh khi có `Appeal`); riêng mức **`HIGH` (Visual Safety hoặc OCR)** chuyển ngay **`HELD_FOR_REVIEW` + khung mờ cứng (không có nút nhấn xem, khóa tải `403/404` với mọi User/Guest) + `review_status = 'QUEUED'`** (`W_tier = 60`, Auto-Dispatch) — nhưng Moderator **chỉ được xem đúng 1 tin nhắn/ảnh bị gắn cờ `HIGH` đó, tuyệt đối KHÔNG mở cửa sổ 10 tin nhắn văn bản xung quanh** (cửa sổ 10 tin ngữ cảnh chỉ mở khi có `Report` hoặc `Appeal` theo `RULE-S07`).
11. **`groups`** *(mới trong `V3`)*: Nhóm cộng đồng (không giới hạn tổng số thành viên).
    - Các cột: `id UUID PK`, `name VARCHAR(120) NOT NULL`, `description TEXT`, `avatar_url VARCHAR(255)` (preset whitelist an toàn), `privacy VARCHAR(16) NOT NULL DEFAULT 'PUBLIC' CHECK (privacy IN ('PUBLIC', 'PRIVATE'))`, `created_by UUID NOT NULL REFERENCES users(id)`, `status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'ARCHIVED', 'SUSPENDED'))` (`ARCHIVED` = thành viên cuối rời nhóm; `SUSPENDED` = bị Moderator/Admin đình chỉ do vi phạm), `review_status VARCHAR(32) NOT NULL DEFAULT 'NOT_REQUIRED' CHECK (review_status IN ('NOT_REQUIRED','QUEUED','UNDER_REVIEW','APPROVED','REJECTED','APPEALED','RESOLVED'))`, `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0`, `created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`, `updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`.
    - Chỉ mục: GIN `pg_trgm` (`gin_trgm_ops`) trên `groups(name)` phục vụ tìm kiếm nhóm nhanh, và partial index `(review_status, priority_score DESC, created_at ASC) WHERE review_status IN ('QUEUED','UNDER_REVIEW','APPEALED')` phục vụ hàng chờ Moderator 24/7.
12. **`group_members`** *(mới trong `V3`)*: Thành viên nhóm cộng đồng.
    - PK `(group_id, user_id)`, `role VARCHAR(16) NOT NULL DEFAULT 'MEMBER' CHECK (role IN ('OWNER', 'MEMBER'))`, `status VARCHAR(16) NOT NULL DEFAULT 'APPROVED' CHECK (status IN ('PENDING', 'APPROVED'))`, `joined_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`.
    - Index `(user_id, status)` và `(group_id, status, joined_at DESC)` phục vụ kiểm tra quyền thành viên nhóm `PRIVATE`, lọc Feed và phân trang danh sách thành viên.

### 2.3. Nhóm Hàng đợi & Phân tích AI (3 bảng)
13. **`moderation_jobs`**: Hàng đợi bền vững (`FOR UPDATE SKIP LOCKED`).
    - `entity_type IN ('POST','COMMENT','DIRECT_MESSAGE')`.
    - Partial Unique Index **`UNIQUE (entity_type, entity_id, content_revision) WHERE status IN ('QUEUED','PROCESSING','RETRY_WAIT')`** (`uq_jobs_active_revision`) — chống 2 job chạy song song cho cùng revision nhưng vẫn cho phép tạo job mới khi tin nhắn DM/nhóm chat có ảnh đã quét xong sau đó bị `Report` (cần quét lại kèm 10 tin ngữ cảnh) hoặc khi retry thủ công sau lỗi.
    - `status IN ('QUEUED','PROCESSING','SUCCEEDED','RETRY_WAIT','FAILED_PERMANENTLY')`, `outcome IN ('APPLIED','STALE_IGNORED','FAILED')`, `claim_token`, `lease_until`, `attempts`, `next_retry_at`, `last_error`.
14. **`ai_analyses`** *(append-only)*: Lưu kết quả khuyến nghị từ Python AI (`model_version`, `lexicon_version`, `threshold`, `toxicity_score`, `ai_label`, `suggested_action`, `decision_authority = 'advisory'`, `signals_json` gồm cả các nguồn `caption_or_text`, `ocr`, `visual_nsfw`, `visual_violence`).
15. **`attack_events`**: Lưu bằng chứng công kích hướng đối tượng và chuỗi lặp lại (`actor_user_id`, `target_user_id`, `target_method`, `target_confidence`, `signal_type`, `is_repeated_part`, `evidence_comment_ids`, `event_timestamp`).

### 2.4. Nhóm Kiểm duyệt Con người 24/7, Báo cáo, Kháng nghị & Kiểm toán (5 bảng)
16. **`moderation_decisions`** *(append-only)*: Quyết định độc lập của kiểm duyệt viên (`entity_type IN ('POST','COMMENT','DIRECT_MESSAGE','USER','GROUP')`, `action` gồm `APPROVE`, `PUBLISH_FLAGGED`, `HIDE`, `RESTORE`, `SUSPEND_USER`, `SUSPEND_GROUP`, `RESTORE_GROUP`, `human_label` cho phép `NULL` vì tùy chọn khi quyết định `USER`/`GROUP`, với nội dung gồm `CLEAN`, `OFFENSIVE`, `HATE_SPEECH`, `HARASSMENT`, `SPAM`, `NSFW_SEXUAL`, `VIOLENCE_GORE`, `edge_case_tags_json` gồm 8 thẻ chuẩn cho mỉa mai/tiếng lóng/chuỗi comment dài/ảnh meme OCR/ảnh vùng xám NSFW-bạo lực, `reason`, `before_visibility` và `after_visibility` cho phép `NULL` — riêng với `USER` và `GROUP` ghi `'ACTIVE'`/`'SUSPENDED'` để dễ đọc audit hoặc `NULL` nếu không đổi). Quy ước khi ghi `moderation_decisions` & `audit_logs` cho `entity_type IN ('USER','GROUP')`: `content_revision = 0` và `decision_version = COUNT(*) + 1` theo `(entity_type, entity_id)` để lưu nhiều quyết định qua nhiều đợt báo cáo không trùng phiên bản.
17. **`review_claims`**: Khóa mềm `(entity_type, entity_id)` (`entity_type IN ('POST','COMMENT','DIRECT_MESSAGE','USER','GROUP')`) có `lease_until` (10 phút) chống 2 kiểm duyệt viên xử lý trùng nhau.
18. **`reports`**: Báo cáo từ người dùng cho đủ 5 loại **`POST`, `COMMENT`, `DIRECT_MESSAGE`, `USER`, `GROUP`** — **KHÔNG dùng** ràng buộc `UNIQUE (entity_type, entity_id, content_revision, reporter_id)` toàn bảng không điều kiện (tránh xung đột `23505` khi `USER`/`GROUP` tái phạm ở đợt sau), mà tách thành đúng **2 Partial Unique Index**:
    - `uq_reports_content_revision` trên `(entity_type, entity_id, content_revision, reporter_id) WHERE entity_type NOT IN ('USER', 'GROUP')` (chống báo cáo trùng trên cùng `content_revision` với `POST`, `COMMENT`, `DIRECT_MESSAGE`).
    - `uq_reports_entity_open` trên `(entity_type, entity_id, reporter_id) WHERE entity_type IN ('USER', 'GROUP') AND status = 'OPEN'` (lưu `content_revision = 0`, chặn báo cáo trùng một tài khoản hoặc nhóm cộng đồng đang chờ duyệt nhưng **cho phép báo cáo lại** nếu tái phạm sau khi đợt cũ đã `RESOLVED`).
19. **`appeals`**: Kháng nghị của tác giả nội dung (`POST`, `COMMENT`, `DIRECT_MESSAGE`) hoặc Chủ nhóm `OWNER` khi nhóm bị đình chỉ (`GROUP`, `content_revision = 0`), hỗ trợ `entity_type IN ('POST','COMMENT','DIRECT_MESSAGE','USER','GROUP')`, với `UNIQUE (entity_type, entity_id, content_revision, appealed_decision_version)`.
20. **`audit_logs`** *(append-only)*: Nhật ký kiểm toán toàn hệ thống (`entity_type` hỗ trợ đủ 5 loại `'POST'`, `'COMMENT'`, `'DIRECT_MESSAGE'`, `'USER'`, `'GROUP'` và các thực thể quản trị) cho mọi thay đổi `visibility_status`, quyết định kiểm duyệt, giải quyết kháng nghị, xóa bài vi phạm nội quy của chủ nhóm, đình chỉ/khôi phục nhóm và thao tác quản trị/khóa tài khoản.

---

## 3. Chiến lược Chỉ mục (Indexes) quan trọng

| Bảng | Chỉ mục đề xuất | Mục đích truy vấn |
| :--- | :--- | :--- |
| `users` | Partial index `(is_on_duty, duty_updated_at) WHERE role = 'MODERATOR' AND status = 'ACTIVE'`; Partial index `(review_status, priority_score DESC, created_at ASC) WHERE review_status IN ('QUEUED','UNDER_REVIEW')`; GIN `pg_trgm` trên `(username)` & `(display_name)` *(hoặc biểu thức nối `username \|\| ' ' \|\| COALESCE(display_name, '')` với `gin_trgm_ops`)* | Lọc nhanh Moderator đang `ON_DUTY`, hàng chờ tài khoản `USER` bị báo cáo & tối ưu tìm kiếm người dùng `GET /api/v1/users/search?q=...` |
| `posts` | `(visibility_status, created_at DESC, id DESC)`, `(review_status, priority_score DESC, created_at ASC)`, FK index `(author_id, created_at DESC)`, Partial FK index `(shared_post_id) WHERE shared_post_id IS NOT NULL`, Partial index `(group_id, visibility_status, created_at DESC) WHERE group_id IS NOT NULL` *(tạo ở `V3`)*, và GIN `pg_trgm` (`gin_trgm_ops`) trên `(body)` | Tải Feed công khai, bảng tin trong nhóm cộng đồng, sắp xếp hàng chờ `priority_score`, trang cá nhân tác giả, đếm/truy vết bài chia sẻ & tối ưu tìm kiếm `GET /api/v1/feed?q=...` |
| `post_media` | FK index `(post_id)`, FK index `(uploader_id)`, index `(sha256_checksum)` và Partial index `(created_at) WHERE post_id IS NULL` | Nạp ảnh theo bài viết/người tải, **tra cứu & chặn tức thì ảnh tải lại trùng `sha256_checksum` với ảnh từng bị `HIDE`/`CRITICAL` không cần gọi AI (Lớp 2 chống spam)** & tối ưu `OrphanMediaCleanupJob` dọn ảnh mồ côi sau `24h` |
| `comments` | `(post_id, created_at ASC, id ASC)`, `(parent_id)` và `(review_status, priority_score DESC, created_at ASC)` | Tải luồng hội thoại, dựng cây reply & sắp xếp hàng chờ kiểm duyệt theo `priority_score` |
| `conversation_participants` | `(user_id, conversation_id)` và `(conversation_id, joined_at ASC)` | Lấy danh sách hội thoại của user, phân trang & tìm kiếm thành viên nhóm chat (kết hợp `pg_trgm` trên `users`) & tìm thành viên tham gia sớm nhất khi chuyển `OWNER` |
| `direct_messages` | `(conversation_id, created_at DESC, id DESC)`, `(review_status, priority_score DESC, created_at ASC)` và partial `UNIQUE (media_id) WHERE media_id IS NOT NULL` | Tải lịch sử tin nhắn 1–1 / nhóm chat, ưu tiên tin bị báo cáo/kháng nghị theo `priority_score` & chống gắn trùng ảnh chat |
| `groups` | GIN `pg_trgm` (`gin_trgm_ops`) trên `(name)` và Partial index `(review_status, priority_score DESC, created_at ASC) WHERE review_status IN ('QUEUED','UNDER_REVIEW','APPEALED')` | Tối ưu tìm kiếm/khám phá nhóm cộng đồng `GET /api/v1/groups?q=...` & sắp xếp nhóm bị báo cáo/kháng nghị trên hàng chờ ưu tiên |
| `group_members` | `(user_id, status)` và `(group_id, status, joined_at DESC)` | Kiểm tra quyền thành viên nhóm `PRIVATE` trên Feed/Post/Media, danh sách nhóm đã tham gia, phân trang & tìm kiếm thành viên nhóm (kết hợp `pg_trgm` trên `users`) |
| `friendships` | `(user_low_id, status)` và `(user_high_id, status)` | Tra cứu danh sách bạn bè và kiểm tra trạng thái chặn nhanh |
| `moderation_jobs` | `(status, next_retry_at, created_at)` | Worker lấy job sẵn sàng nhanh với `FOR UPDATE SKIP LOCKED` |
| `reports` | `(entity_type, entity_id, status)`, Partial Unique `uq_reports_content_revision` (`WHERE entity_type NOT IN ('USER', 'GROUP')`), và Partial Unique `uq_reports_entity_open` (`WHERE entity_type IN ('USER', 'GROUP') AND status = 'OPEN'`) | Đếm/lọc nhanh báo cáo `OPEN` (kể cả `MIN(reports.created_at)` cho `USER`/`GROUP`) & chống báo cáo trùng không xung đột khi `USER`/`GROUP` tái phạm |
| `attack_events` | `(post_id, actor_user_id, target_user_id, event_timestamp)` | Gom bằng chứng công kích lặp lại trong chuỗi comment |
| `audit_logs` | `(entity_type, entity_id, created_at DESC)` | Truy xuất timeline kiểm duyệt của một mục cụ thể |

---

## 4. Kế hoạch Flyway Migration (Triển khai tăng dần & Lưu ý kỹ thuật)

- **`V1__init_schema.sql` (Đã tạo ở Base Project — KHÔNG CHỈNH SỬA — 6 bảng):** 6 bảng nền (`users`, `posts`, `comments`, `moderation_jobs`, `ai_analyses`, `audit_logs`).
- **`V2__social_moderation_core.sql` (Chặng 2 — thêm 5 bảng, KHÔNG tạo FK sang `groups` ở V2):**
  - Bật extension tìm kiếm văn bản tiếng Việt: `CREATE EXTENSION IF NOT EXISTS pg_trgm;` *(kèm `unaccent` nếu hỗ trợ tìm không dấu)*.
  - Bổ sung hồ sơ & hàng chờ kiểm duyệt báo cáo tài khoản cho `users`: `display_name`, `bio`, `avatar_url`, `review_status VARCHAR(32) NOT NULL DEFAULT 'NOT_REQUIRED'` (`CHECK (review_status IN ('NOT_REQUIRED','QUEUED','UNDER_REVIEW','APPROVED','REJECTED','RESOLVED'))`), `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0`, cùng partial index `(review_status, priority_score DESC, created_at ASC) WHERE review_status IN ('QUEUED','UNDER_REVIEW')` và GIN index `gin_trgm_ops` trên `users(username, display_name)`.
  - Nâng cấp `posts` (`shared_post_id`, `decision_version`, `policy_version`, `view_count BIGINT NOT NULL DEFAULT 0`, `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0`, `create_key`, `request_hash`, unique index idempotency; **`ALTER COLUMN body DROP NOT NULL`** để hỗ trợ bài chỉ có ảnh hoặc bài chia sẻ không caption; đổi `DEFAULT` sang `visibility_status = 'PUBLISHED'`, `review_status = 'NOT_REQUIRED'`) và `comments` (`depth`, `decision_version`, `policy_version`, `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0`, `create_key`, `request_hash`, unique index idempotency; đổi `DEFAULT` sang `visibility_status = 'PUBLISHED'`, `review_status = 'NOT_REQUIRED'`).
  - Nâng cấp `ai_analyses` (bổ sung 5 cột thiếu từ `V1`: `entity_type VARCHAR(32)`, `entity_id UUID`, `content_revision INT`, `lexicon_version VARCHAR(64)`, `threshold DOUBLE PRECISION`; nới `ai_label` lên `VARCHAR(32)` và chuyển `signals_json` sang `JSONB` bằng `USING signals_json::jsonb`) và `audit_logs` (**`ALTER COLUMN after_visibility DROP NOT NULL`** để ghi log cho các thao tác Admin/Mod không gắn trạng thái hiển thị như khóa user/đình chỉ nhóm/đổi quyền/tắt trực/đổi policy, và nới `entity_type` lên `VARCHAR(32)` hỗ trợ đủ 5 loại `'POST','COMMENT','DIRECT_MESSAGE','USER','GROUP'`).
  - **Bắt buộc cập nhật CHECK constraints & Index (không sửa `V1`):**
    - `ALTER TABLE moderation_jobs DROP CONSTRAINT ck_jobs_status;` và tạo lại chấp nhận `'FAILED_PERMANENTLY'` (thay `'FAILED'`), mở rộng `ck_jobs_entity` hỗ trợ `'DIRECT_MESSAGE'`, và tạo Partial Unique Index `uq_jobs_active_revision ON moderation_jobs (entity_type, entity_id, content_revision) WHERE status IN ('QUEUED','PROCESSING','RETRY_WAIT')`.
    - **DROP (nếu tồn tại) và tạo lại CHECK constraint `risk_tier`** trên `posts` và `comments` để chấp nhận 5 mức `IN ('LOW','REVIEW','HIGH','CRITICAL','UNKNOWN')`.
  - Tạo đầy đủ index hàng chờ ưu tiên, index Khóa ngoại, chống spam ảnh & `pg_trgm`: `(review_status, priority_score DESC, created_at ASC)` trên `posts` & `comments`, `posts(author_id, created_at DESC)`, `posts(shared_post_id) WHERE shared_post_id IS NOT NULL`, GIN `gin_trgm_ops` trên `posts(body)`, `post_media(post_id)`, `post_media(uploader_id)`, **`post_media(sha256_checksum)`** *(chặn lại ảnh từng bị `HIDE`/`CRITICAL` mà không gọi AI — giữ nguyên **20 bảng**, không tạo bảng mới cho chống spam vì toàn bộ bộ đếm Rate Limit, hash lặp văn bản, Strike Cooldown & False Report chạy trên Spring Cache)*, `post_media(created_at) WHERE post_id IS NULL`, và `reports(entity_type, entity_id, status)`.
  - Nâng cấp `moderation_jobs` (`request_id`, `expected_decision_version`, `policy_version`, `outcome`, `claim_token`, `lease_until`, `next_retry_at`).
  - Tạo mới 5 bảng: `post_media` (`post_id` cho phép `NULL` để dùng chung cho bài viết và tin nhắn `DIRECT`/`GROUP`, `media_type` chỉ nhận `'IMAGE'`, `file_size_bytes <= 5MB` sau strip EXIF/GPS & nén trung gian, kèm `ocr_text`, `ocr_boxes_json`, `visual_safety_json`), `moderation_decisions` (`entity_type` gồm đủ 5 loại `'POST','COMMENT','DIRECT_MESSAGE','USER','GROUP'`, cho phép `NULL` ở `human_label`, `before_visibility`, `after_visibility`, có `edge_case_tags_json`; với `USER`/`GROUP` lưu `content_revision = 0`, `decision_version = COUNT(*) + 1`), `review_claims` (`entity_type` gồm đủ 5 loại `'POST','COMMENT','DIRECT_MESSAGE','USER','GROUP'`), `reports` (`entity_type` gồm đủ 5 loại `'POST','COMMENT','DIRECT_MESSAGE','USER','GROUP'`; **không** tạo `UNIQUE` toàn bảng không điều kiện mà dùng **2 Partial Unique Index tách biệt**: `uq_reports_content_revision` trên `(entity_type, entity_id, content_revision, reporter_id) WHERE entity_type NOT IN ('USER', 'GROUP')` và `uq_reports_entity_open` trên `(entity_type, entity_id, reporter_id) WHERE entity_type IN ('USER', 'GROUP') AND status = 'OPEN'` với `content_revision = 0`), `appeals` (`entity_type` hỗ trợ đủ 5 loại gồm `'GROUP'`).
  - **Lưu ý môi trường thực thi Migration (`V2`–`V5`):** Do sử dụng các tính năng đặc thù PostgreSQL (`Partial Index WHERE ...`, `JSONB`, `FOR UPDATE SKIP LOCKED`, `pg_trgm`), từ Chặng 2 trở đi bắt buộc chạy local & kiểm thử tự động trên **PostgreSQL 16 Docker / Testcontainers PostgreSQL** (không chạy migration `V2`–`V5` trên H2).
- **`V3__social_interactions_and_chat.sql` (Chặng 2 — thêm 8 bảng, tổng 19 bảng trước `V4`):**
  - Tạo 6 bảng tương tác & chat: `post_likes`, `comment_likes`, `friendships`, `conversations` (`type IN ('DIRECT','GROUP')`, `name VARCHAR(120) NULL` + `CHECK (type = 'DIRECT' OR NULLIF(BTRIM(name), '') IS NOT NULL)`, `avatar_url VARCHAR(255) NULL`, `created_by UUID NULL REFERENCES users(id)`), `conversation_participants` (thêm `role VARCHAR(16) NOT NULL DEFAULT 'MEMBER' CHECK (role IN ('OWNER','MEMBER'))`, index `(user_id, conversation_id)` và `(conversation_id, joined_at ASC)`), `direct_messages` (dùng chung cho `DIRECT` & `GROUP`, bổ sung `media_id UUID NULL REFERENCES post_media(id)` + partial `UNIQUE` index `WHERE media_id IS NOT NULL`, cho phép `body` rỗng/`NULL` kèm `CHECK (NULLIF(BTRIM(body), '') IS NOT NULL OR media_id IS NOT NULL)`, `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0`, `risk_tier IN ('LOW','REVIEW','HIGH','CRITICAL','UNKNOWN')` và index `(review_status, priority_score DESC, created_at ASC)`).
  - Tạo mới 2 bảng Nhóm cộng đồng: `groups` (`id`, `name`, `description`, `avatar_url`, `privacy IN ('PUBLIC','PRIVATE')`, `created_by`, `status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','ARCHIVED','SUSPENDED'))`, `review_status VARCHAR(32) NOT NULL DEFAULT 'NOT_REQUIRED' CHECK (review_status IN ('NOT_REQUIRED','QUEUED','UNDER_REVIEW','APPROVED','REJECTED','APPEALED','RESOLVED'))`, `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0`, `created_at`, `updated_at` + GIN index `pg_trgm` trên `groups(name)` + partial index `(review_status, priority_score DESC, created_at ASC) WHERE review_status IN ('QUEUED','UNDER_REVIEW','APPEALED')`) và `group_members` (PK `(group_id, user_id)`, `role IN ('OWNER','MEMBER')`, `status IN ('PENDING','APPROVED')`, `joined_at` + index `(user_id, status)` và `(group_id, status, joined_at DESC)`).
  - Liên kết bài viết với nhóm cộng đồng (chạy ngay trong `V3` **sau** lệnh tạo bảng `groups`): `ALTER TABLE posts ADD COLUMN group_id UUID NULL REFERENCES groups(id);` và tạo partial index `(group_id, visibility_status, created_at DESC) WHERE group_id IS NOT NULL`.
- **`V4__harassment_events.sql` (Chặng 4 — thêm 1 bảng, đủ 20 bảng):** Tạo bảng `attack_events` và các chỉ mục cho phân tích lặp lại & chuỗi hội thoại dài.
- **`V5__moderator_duty_status.sql` (Chặng 5 — KHÔNG sửa `V1`–`V4`, KHÔNG tạo bảng mới, giữ nguyên 20 bảng):**
  - `ALTER TABLE users` bổ sung 2 cột: `is_on_duty BOOLEAN NOT NULL DEFAULT FALSE` và `duty_updated_at TIMESTAMPTZ`.
  - Tạo partial index trên `users (is_on_duty, duty_updated_at) WHERE role = 'MODERATOR' AND status = 'ACTIVE'` để Backend lọc nhanh danh sách kiểm duyệt viên đang trực cho Auto-Dispatch.
