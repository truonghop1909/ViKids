# 03. Thiết kế Cơ sở Dữ liệu (PostgreSQL 16 & ERD)

Tài liệu mô tả mô hình dữ liệu đầy đủ của **ViKids** (Mạng xã hội an toàn dành cho trẻ em Việt Nam) gồm **29 bảng** trên **PostgreSQL 16** (gồm **17 bảng cốt lõi phân quyền RBAC, kiểm duyệt, hồ sơ & bài viết** + **12 bảng tương tác mạng xã hội, phân quyền & thành viên nhóm chat / nhóm cộng đồng**: lộ trình Flyway `V1` có `6` bảng → `V2` (+`9`) tổng `15` bảng → **`V3` (+`12`) tổng `27` bảng** → `V4` (+`1`) nâng tổng lên `28` → **`V5` thêm `1` bảng `moderator_duty_sessions` → đủ `29` bảng**), quản lý phiên bản hoàn toàn bằng **Flyway**. Toàn bộ cơ sở dữ liệu do **Core Backend (`backend/`, Spring Boot)** sở hữu duy nhất để phục vụ đồng thời cả **Web Frontend (`frontend/`)** và **Android Mobile App (`mobile/`)** qua REST API (cả Client Web, Client Android và AI Service tuyệt đối không kết nối trực tiếp PostgreSQL).

---

## 1. Sơ đồ Thực thể Quan hệ (ERD)

```mermaid
erDiagram
    USERS ||--o{ USER_ROLES : assigned
    USERS |o--o{ USER_ROLES : assigns
    ROLES ||--o{ USER_ROLES : granted_to
    ROLES ||--o{ PERMISSIONS : has
    USERS ||--|| PROFILES : has_profile
    USERS ||--o{ POSTS : writes
    USERS ||--o{ COMMENTS : writes
    USERS ||--o{ MEDIA_FILES : uploads
    USERS ||--o{ POST_LIKES : likes
    USERS ||--o{ COMMENT_LIKES : likes
    USERS ||--o{ FRIENDSHIPS : "low/high/requester"
    USERS |o--o{ CONVERSATIONS : creates
    USERS ||--o{ CONVERSATION_PARTICIPANTS : joins
    USERS ||--o{ DIRECT_MESSAGES : sends
    USERS ||--o{ GROUPS : creates
    USERS ||--o{ GROUP_MEMBERS : joins
    USERS ||--o{ REPORTS : submits
    USERS ||--o{ APPEALS : submits
    USERS |o--o{ APPEALS : resolves
    USERS ||--o{ MODERATION_DECISIONS : decides
    USERS ||--o{ MODERATION_CLAIMS : claims
    USERS ||--o| MODERATOR_DUTY_SESSIONS : duty_status
    USERS |o--o{ AUDIT_LOGS : acts

    GROUPS ||--o{ GROUP_MEMBERS : has
    GROUPS |o--o{ POSTS : contains
    GROUP_ROLES ||--o{ GROUP_MEMBERS : assigned_in
    GROUP_ROLES ||--o{ GROUP_ROLE_PERMISSIONS : has
    POSTS |o--o{ POSTS : shares
    POSTS |o--o{ MEDIA_FILES : has
    POSTS ||--o{ POST_LIKES : receives
    POSTS ||--o{ COMMENTS : contains
    COMMENTS |o--o{ COMMENTS : replies_to
    COMMENTS ||--o{ COMMENT_LIKES : receives

    CONVERSATIONS ||--o{ CONVERSATION_PARTICIPANTS : has
    CONVERSATIONS ||--o{ DIRECT_MESSAGES : contains
    CONVERSATION_ROLES ||--o{ CONVERSATION_PARTICIPANTS : assigned_in
    CONVERSATION_ROLES ||--o{ CONVERSATION_ROLE_PERMISSIONS : has
    MEDIA_FILES |o--o| DIRECT_MESSAGES : attached_to

    MODERATION_JOBS ||--o| AI_ANALYSES : produces
    AI_ANALYSES ||--o{ HARASSMENT_EVENTS : extracts

    USERS {
        uuid id PK
        varchar username UK
        varchar email UK
        varchar password_hash
        varchar status
        varchar review_status
        int report_count
        double priority_score
        timestamptz queued_at
        timestamptz created_at
    }

    ROLES {
        varchar code PK
        varchar description
        timestamptz created_at
    }

    USER_ROLES {
        uuid user_id PK,FK
        varchar role_code PK,FK
        uuid assigned_by FK
        timestamptz assigned_at
    }

    PERMISSIONS {
        varchar role_code PK,FK
        varchar function_code PK
        varchar command_code PK
    }

    PROFILES {
        uuid user_id PK,FK
        varchar display_name
        varchar bio
        varchar avatar_url
        varchar cover_url
        varchar grade_level
        varchar gender
        jsonb interests
        timestamptz updated_at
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

    MEDIA_FILES {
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
        uuid post_id PK,FK
        uuid user_id PK,FK
        timestamptz created_at
    }

    COMMENT_LIKES {
        uuid comment_id PK,FK
        uuid user_id PK,FK
        timestamptz created_at
    }

    FRIENDSHIPS {
        uuid user_low_id PK,FK
        uuid user_high_id PK,FK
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

    CONVERSATION_ROLES {
        varchar code PK
        varchar description
        timestamptz created_at
    }

    CONVERSATION_ROLE_PERMISSIONS {
        varchar role_code PK,FK
        varchar function_code PK
        varchar command_code PK
    }

    CONVERSATION_PARTICIPANTS {
        uuid conversation_id PK,FK
        uuid user_id PK,FK
        varchar role_code FK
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
        int decision_version
        int report_count
        double priority_score
        timestamptz queued_at
        timestamptz created_at
        timestamptz updated_at
    }

    GROUP_ROLES {
        varchar code PK
        varchar description
        timestamptz created_at
    }

    GROUP_ROLE_PERMISSIONS {
        varchar role_code PK,FK
        varchar function_code PK
        varchar command_code PK
    }

    GROUP_MEMBERS {
        uuid group_id PK,FK
        uuid user_id PK,FK
        varchar role_code FK
        varchar status
        timestamptz joined_at
    }

    DIRECT_MESSAGES {
        uuid id PK
        uuid conversation_id FK
        uuid sender_id FK
        uuid media_id FK,UK
        text body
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
        uuid job_id FK,UK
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
        jsonb source_scores_json
        jsonb signals_json
        timestamptz analyzed_at
    }

    HARASSMENT_EVENTS {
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

    MODERATION_CLAIMS {
        varchar entity_type PK
        uuid entity_id PK
        int content_revision
        uuid reviewer_id FK
        varchar previous_review_status
        timestamptz lease_until
    }

    MODERATOR_DUTY_SESSIONS {
        uuid user_id PK,FK
        boolean is_on_duty
        timestamptz duty_updated_at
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

### 2.1. Nhóm Tài khoản, Phân quyền RBAC, Hồ sơ, Nội dung & Hình ảnh (OCR + Visual Safety) (8 bảng)
1. **`users`**: Chỉ giữ thông tin xác thực, trạng thái tài khoản và hàng chờ kiểm duyệt báo cáo tài khoản (`review_status`, `report_count`, `priority_score`); **không trộn trạng thái trực ca 24/7 của `MODERATOR`** (đã chuẩn hóa 3NF tách sang bảng riêng `moderator_duty_sessions` ở `V5`). Cột `role` từ `V1` đã được **backfill an toàn và tách sang cụm RBAC (`roles`, `user_roles`, `permissions`) ở `V2`** (đã `DROP COLUMN role`), đồng thời các trường hồ sơ cá nhân (`display_name`, `bio`, `avatar_url`, `cover_url`, `grade_level`, `gender`, `interests`) đã được **tách 1–1 sang bảng `profiles`** để giữ gọn bảng xác thực và tránh nạp dữ liệu `JSONB` không cần thiết ở API danh sách.
   - Ràng buộc: `username` (`UNIQUE`, 3–30 ký tự), `email` (`UNIQUE`), `status IN ('ACTIVE','SUSPENDED')`, `review_status VARCHAR(32) NOT NULL DEFAULT 'NOT_REQUIRED' CHECK (review_status IN ('NOT_REQUIRED','QUEUED','UNDER_REVIEW','APPROVED','REJECTED','RESOLVED'))`, `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0`, `queued_at TIMESTAMPTZ NULL` *(bổ sung ở `V5`: lưu mốc vào hàng chờ `QUEUED` để tính `age_minutes` và tie-break khi 0 báo cáo `OPEN` — không bao giờ dùng `users.created_at`)*.
   - *(Ghi chú gọn nhẹ: không sửa `V1__init_schema.sql`; tách chuẩn hóa cụm RBAC ở `V2`, bổ sung cụm phân quyền nhóm chat & nhóm cộng đồng ở `V3`, tách trạng thái trực ca 24/7 sang `moderator_duty_sessions` ở `V5`, không tạo thêm bảng lịch sử ca trực hay bảng báo cáo user riêng; tổng số **29 bảng**; giới hạn số mục tối đa mỗi kiểm duyệt viên giữ cùng lúc `maxConcurrentClaims` mặc định `3` lưu ở cấu hình ứng dụng Backend properties.)*
2. **`roles`** *(mới trong `V2`)*: Danh mục vai trò chuẩn hệ thống dùng khóa chính tự nhiên `code`.
   - Các cột: `code VARCHAR(32) PRIMARY KEY`, `description VARCHAR(255) NULL`, `created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`.
   - Seed sẵn 3 vai trò độc lập (Strict Role Separation — không kế thừa RBAC): `USER`, `MODERATOR`, `ADMIN`.
3. **`user_roles`** *(mới trong `V2`)*: Bảng liên kết gán vai trò cho tài khoản, hỗ trợ truy vết người gán (`assigned_by`) và thời điểm gán (`assigned_at`).
   - Các cột: `user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE`, `role_code VARCHAR(32) NOT NULL REFERENCES roles(code) ON DELETE RESTRICT`, `assigned_by UUID NULL REFERENCES users(id)`, `assigned_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`, `PRIMARY KEY (user_id, role_code)`.
   - `V2` tự động backfill trực tiếp toàn bộ dữ liệu từ cột `users.role` cũ sang `user_roles (user_id, role_code)` không cần `JOIN roles` (`ON CONFLICT (user_id, role_code) DO NOTHING`) trước khi gỡ `ck_users_role` và `ALTER TABLE users DROP COLUMN role;`.
4. **`permissions`** *(mới trong `V2`)*: Ma trận phân quyền chi tiết theo cặp `(function_code, command_code)` gắn với từng vai trò.
   - Các cột: `role_code VARCHAR(32) NOT NULL REFERENCES roles(code) ON DELETE CASCADE`, `function_code VARCHAR(64) NOT NULL`, `command_code VARCHAR(32) NOT NULL`, `PRIMARY KEY (role_code, function_code, command_code)` *(không có cột `id` hay `created_at`, không cần unique constraint phụ hay chỉ mục phụ vì khóa chính 3 cột đã đảm bảo duy nhất và phủ tiền tố trái `role_code`)*.
   - Seed 60 dòng ma trận quyền tách biệt tuyệt đối theo `RULE-S01` (chỉ dùng chung duy nhất cụm phiên `AUTH`): `USER` (`PROFILE`, `FEED`, `POST`, `COMMENT`, `MEDIA`, `FRIEND`, `CHAT`, `GROUP`, `REPORT`, `APPEAL`), `MODERATOR` (`MODERATION_DUTY`, `MODERATION_QUEUE`, `MODERATION_DECISION`, `MODERATION_APPEAL`, `MODERATION_AUDIT`, `MEDIA_EVIDENCE`), `ADMIN` (`ADMIN_USER`, `ADMIN_ROLE`, `ADMIN_PERMISSION`, `ADMIN_GROUP`, `ADMIN_SYSTEM`, `ADMIN_POLICY`, `ADMIN_AUDIT`).
5. **`profiles`** *(mới trong `V2` — quan hệ 1–1 với `users`, đủ **9 cột**)*:
   - `user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE`
   - `display_name VARCHAR(100) NULL` *(tìm kiếm bằng GIN index `idx_profiles_display_name_trgm`)*
   - `bio VARCHAR(500) NULL`
   - `avatar_url VARCHAR(500) NULL` *(preset whitelist tĩnh ở Backend, không nhận URL ngoài, không lưu `media_files`)*
   - `cover_url VARCHAR(500) NULL` *(cho phép `NULL`; dùng chung cơ chế preset whitelist tĩnh cho ảnh bìa/màu nền an toàn, không nhận URL ngoài, không lưu `media_files`)*
   - `grade_level VARCHAR(20) NULL` *(`CHECK (grade_level IS NULL OR grade_level IN ('PRIMARY', 'SECONDARY', 'HIGH_SCHOOL', 'UNIVERSITY'))`)*
   - `gender VARCHAR(20) NULL` *(`CHECK (gender IS NULL OR gender IN ('UNSPECIFIED', 'MALE', 'FEMALE'))`)*
   - `interests JSONB NOT NULL DEFAULT '[]'::jsonb` *(`CHECK (jsonb_typeof(interests) = 'array')`; Backend validate whitelist thẻ sở thích cố định không cho nhập tự do, vd: `DRAWING`, `READING`, `SCIENCE`, `SPORTS`, `MUSIC`, `CODING`, `NATURE`, `COOKING`, tối đa 5 thẻ)*
   - `updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`
   - *(Hiệu năng `RULE-P01` & Toàn vẹn 1–1: `V2` tự động backfill dòng `profiles` cho mọi `users` đã tồn tại từ `V1`, đồng thời `AuthService`/`DevDataSeeder` luôn tạo `users` + `profiles` trong cùng `@Transactional`. Các API danh sách — Feed, Bình luận, Nhóm, Chat, Tìm kiếm — dùng DTO Projection `LEFT JOIN profiles` tường minh và **chỉ nạp `username`, `display_name`, `avatar_url`**, tuyệt đối không nạp `interests` JSONB, `bio` hay `cover_url`. Không tạo GIN index trên `interests` để tránh phình chi phí ghi.)*
6. **`posts`**: Bài đăng chính, bài chia sẻ (`shared_post_id NULL REFERENCES posts(id)`, `CHECK (shared_post_id <> id)`) và bài đăng trong nhóm cộng đồng (`group_id UUID NULL REFERENCES groups(id)` — bổ sung ngay trong `V3` sau khi tạo bảng `groups`, KHÔNG tạo FK sang `groups` ở `V2`).
   - Phiên bản hóa: `content_revision`, `decision_version`, `policy_version`.
   - Tác động & Ưu tiên hàng chờ: `view_count BIGINT NOT NULL DEFAULT 0`, `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0`.
   - Idempotency: `UNIQUE (author_id, create_key)` (khi `create_key IS NOT NULL`) + `request_hash`.
   - Trạng thái (100% Publish-First — tạo mới/sửa bài đặt ngay `visibility_status = 'PUBLISHED'`; giữ `'PENDING_MODERATION'` trong CHECK constraint để tương thích ngược `V1`):
     - `visibility_status IN ('PENDING_MODERATION','PUBLISHED','PUBLISHED_FLAGGED','HELD_FOR_REVIEW','HIDDEN','DELETED_BY_AUTHOR')`
     - `review_status IN ('NOT_REQUIRED','QUEUED','UNDER_REVIEW','APPROVED','REJECTED','APPEALED','RESOLVED')`
     - `risk_tier IN ('LOW','REVIEW','HIGH','CRITICAL','UNKNOWN')` *(5 mức — bắt buộc drop & tạo lại CHECK constraint ở `V2` để hỗ trợ `'CRITICAL'`; lưu ý bài mới tạo chưa quét AI có mặc định `'UNKNOWN'`, nên mọi truy vấn lọc ca lỗi AI/hàng chờ `UNKNOWN` **bắt buộc** kết hợp điều kiện `review_status IN ('QUEUED','UNDER_REVIEW','APPEALED')`)*
7. **`media_files`**: Lưu tệp ảnh đính kèm cho cả **bài viết (`posts`, gồm bài trong nhóm cộng đồng)** và **tin nhắn (`direct_messages.media_id`, dùng chung `DIRECT` 1–1 & `GROUP` nhóm chat)**, cùng dữ liệu chữ trích xuất bằng OCR và điểm an toàn thị giác (NSFW/bạo lực) — tái sử dụng hoàn toàn, không tạo bảng media riêng cho chat/nhóm (giữ gọn **29 bảng**).
   - Các cột chuẩn (12 cột): `id`, `post_id` (**cho phép `NULL`** khi vừa upload hoặc khi ảnh gắn vào `direct_messages`), `uploader_id`, `media_type` (`CHECK (media_type IN ('IMAGE'))`, mặc định `'IMAGE'`), `storage_path`, `mime_type` (`image/jpeg`, `image/png`, `image/webp`), `file_size_bytes` (**giữ nguyên bất biến `<= 5MB`** sau khi `ImageCompressionService` kiểm tra trần DoS `20MB` + magic bytes MIME, **luôn chuẩn hóa hướng EXIF và xóa sạch toàn bộ siêu dữ liệu EXIF / GPS / thông tin thiết bị cho 100% ảnh kể cả `<= 5MB`** để bảo vệ tọa độ nhà/trường học của trẻ em, và nén/resize nếu vẫn `> 5MB` xuống `<= 5MB`), `sha256_checksum` *(tính trên tệp cuối sau khi strip EXIF/nén; gắn index `media_files(sha256_checksum)` ở `V2` để `ModerationWorker` tra cứu và chặn ngay ảnh tải lại thuộc thực thể **hiện vẫn đang `visibility_status = 'HIDDEN'`** — không chặn oan ảnh đã `Appeal UPHELD`/`RESTORE` — mà không gọi AI Service — Lớp 2 chống spam)*, `ocr_text`, `ocr_boxes_json` (tọa độ vùng chữ trên ảnh/meme/ảnh chụp màn hình), `visual_safety_json` (điểm `nsfw_score`, `violence_score`, `labels`, `model_version` từ nhánh Visual Safety), `created_at`.
   - Quyền xem tệp (`GET /api/v1/media/{mediaId}`) kiểm tra chặt theo `posts.visibility_status` (kèm kiểm tra thành viên `APPROVED` nếu bài thuộc nhóm `PRIVATE`) hoặc theo `conversation_participants` & `RULE-S07` (nếu gắn vào `direct_messages`).
8. **`comments`**: Bình luận & cây trả lời nhiều cấp.
   - `post_id FK`, `parent_id FK` (`parent_id <> id`, cùng `post_id`, `depth BETWEEN 0 AND 32`), versioning, idempotency, 5 mức `risk_tier` (`'CRITICAL'` ở `V2`) và cột ưu tiên `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0` (kế thừa `posts.view_count` khi tính `priority_score`).

### 2.2. Nhóm Tương tác Mạng xã hội, Nhóm chat & Nhóm cộng đồng (12 bảng)
9. **`post_likes`** & 10. **`comment_likes`**: Khóa chính tổng hợp `(post_id, user_id)` và `(comment_id, user_id)` — đảm bảo mỗi người thả tim tối đa 1 lần, toggle idempotent.
11. **`friendships`**: Quản lý kết bạn và chặn người dùng.
   - Khóa chính tổng hợp `PRIMARY KEY (user_low_id, user_high_id)` kèm ràng buộc chuẩn hóa cặp `CHECK (user_low_id < user_high_id)` để không bao giờ phát sinh 2 dòng ngược chiều giữa cùng 2 người (không dùng cột `id` surrogate và không tạo `UNIQUE` trùng lặp).
   - `requester_id`: người gửi lời mời hoặc người thực hiện chặn (`CHECK (requester_id = user_low_id OR requester_id = user_high_id)`); `status IN ('PENDING','ACCEPTED','BLOCKED')`.
12. **`conversations`**: Hỗ trợ cả **Hội thoại 1–1 (`DIRECT`)** lẫn **Nhóm chat (`GROUP` — không giới hạn thành viên)**.
   - Các cột: `type VARCHAR(16) NOT NULL CHECK (type IN ('DIRECT', 'GROUP'))`, `name VARCHAR(120) NULL` kèm `CHECK (type = 'DIRECT' OR NULLIF(BTRIM(name), '') IS NOT NULL)`, `avatar_url VARCHAR(500) NULL` (chọn từ bộ Avatar preset an toàn whitelist), `created_by UUID NULL REFERENCES users(id)`, `last_message_at`, `created_at`.
13. **`conversation_roles`** *(mới trong `V3` — chuẩn hóa khóa tự nhiên đồng nhất với `roles` ở `V2`)*: Danh mục vai trò thành viên trong Nhóm chat (`conversations.type = 'GROUP'`).
   - Các cột: `code VARCHAR(16) PRIMARY KEY`, `description VARCHAR(255) NULL`, `created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`.
   - Seed 2 vai trò: `OWNER`, `MEMBER`.
14. **`conversation_role_permissions`** *(mới trong `V3` — chuẩn hóa khóa tự nhiên đồng nhất với `permissions` ở `V2`)*: Ma trận quyền chi tiết theo cặp `(function_code, command_code)` cho từng vai trò Nhóm chat.
   - Các cột: `role_code VARCHAR(16) NOT NULL REFERENCES conversation_roles(code) ON DELETE CASCADE`, `function_code VARCHAR(64) NOT NULL`, `command_code VARCHAR(32) NOT NULL`, `PRIMARY KEY (role_code, function_code, command_code)` *(không có cột `id`/`created_at`, không cần chỉ mục phụ vì PK 3 cột đã đảm bảo duy nhất và phủ tiền tố trái `role_code`)*.
   - Seed **10 dòng quyền**:
     - `OWNER` (6): `CHAT_GROUP_MESSAGE:(READ, SEND)`, `CHAT_GROUP_MEMBER:(READ, INVITE, REMOVE)`, `CHAT_GROUP_INFO:UPDATE`.
     - `MEMBER` (4): `CHAT_GROUP_MESSAGE:(READ, SEND)`, `CHAT_GROUP_MEMBER:(READ, INVITE)`.
15. **`conversation_participants`**: Thành viên hội thoại 1–1 (`DIRECT`) và Nhóm chat (`GROUP`).
   - PK `(conversation_id, user_id)`, `role_code VARCHAR(16) NOT NULL DEFAULT 'MEMBER' REFERENCES conversation_roles(code) ON DELETE RESTRICT`, `last_read_at`, `joined_at` (bổ sung index `(user_id, conversation_id)` và `(conversation_id, joined_at ASC)` phục vụ phân trang, tìm kiếm thành viên kết hợp 2 GIN `pg_trgm` trên `users(username)` & `profiles(display_name)` & tự động chuyển `OWNER`).
16. **`direct_messages`**: Tin nhắn dùng chung cho cả **hội thoại 1–1 (`DIRECT`)** và **Nhóm chat (`GROUP`)** (giữ nguyên `entity_type = 'DIRECT_MESSAGE'` trên toàn bộ hệ thống kiểm duyệt; hỗ trợ văn bản và/hoặc 1 ảnh `IMAGE` ≤ `5MB`).
    - Bổ sung 1 cột `media_id UUID NULL REFERENCES media_files(id)` (kèm partial `UNIQUE` index `WHERE media_id IS NOT NULL` chống gắn trùng 1 ảnh vào nhiều tin nhắn); cho phép `body` rỗng/`NULL` nếu có ảnh, kèm ràng buộc **`CHECK (NULLIF(BTRIM(body), '') IS NOT NULL OR media_id IS NOT NULL)`**.
    - Mặc định `visibility_status = 'PUBLISHED'`, `review_status = 'NOT_REQUIRED'`, hỗ trợ 5 mức `risk_tier IN ('LOW','REVIEW','HIGH','CRITICAL','UNKNOWN')`, `policy_version VARCHAR(32) NULL`, cùng `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0` (`view_count = 0` khi tính điểm ưu tiên) và Partial Unique Index Idempotency `uq_dm_sender_create_key` trên `(sender_id, create_key) WHERE create_key IS NOT NULL`.
    - Với tin nhắn có `media_id` (cả `DIRECT` & `GROUP`), AI quét tự động OCR + Visual Safety: `LOW`/`REVIEW`/`UNKNOWN` giữ `PUBLISHED` + `NOT_REQUIRED`; mức **`CRITICAL`** tự xóa mềm `HIDDEN` + `NOT_REQUIRED` (Zero-Human-Eyes, chỉ mở kèm 10 tin ngữ cảnh khi có `Appeal`); riêng mức **`HIGH` (Visual Safety hoặc OCR)** chuyển ngay **`HELD_FOR_REVIEW` + khung mờ cứng (không có nút nhấn xem, khóa tải `403/404` với mọi User/Guest) + `review_status = 'QUEUED'`** (`W_tier = 60`, Auto-Dispatch) — nhưng Moderator **chỉ được xem đúng 1 tin nhắn/ảnh bị gắn cờ `HIGH` đó, tuyệt đối KHÔNG mở cửa sổ 10 tin nhắn văn bản xung quanh** (cửa sổ 10 tin ngữ cảnh chỉ mở khi có `Report` hoặc `Appeal` theo `RULE-S07`).
17. **`groups`** *(mới trong `V3`)*: Nhóm cộng đồng (không giới hạn tổng số thành viên).
    - Các cột: `id UUID PK`, `name VARCHAR(120) NOT NULL`, `description TEXT`, `avatar_url VARCHAR(500)` (preset whitelist an toàn), `privacy VARCHAR(16) NOT NULL DEFAULT 'PUBLIC' CHECK (privacy IN ('PUBLIC', 'PRIVATE'))`, `created_by UUID NOT NULL REFERENCES users(id)`, `status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'ARCHIVED', 'SUSPENDED'))` (`ARCHIVED` = thành viên cuối rời nhóm; `SUSPENDED` = bị Moderator/Admin đình chỉ do vi phạm), `review_status VARCHAR(32) NOT NULL DEFAULT 'NOT_REQUIRED' CHECK (review_status IN ('NOT_REQUIRED','QUEUED','UNDER_REVIEW','APPROVED','REJECTED','APPEALED','RESOLVED'))`, `decision_version INT NOT NULL DEFAULT 0` *(bổ sung ở `V5`: tăng khi `MODERATOR` hoặc `ADMIN` đổi trạng thái nhóm, khớp `appeals.appealed_decision_version` mà không bắt `ADMIN` ghi `moderation_decisions`)*, `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0`, `queued_at TIMESTAMPTZ NULL` *(bổ sung ở `V5`: mốc vào hàng chờ `QUEUED`)*, `created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`, `updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`.
    - Chỉ mục: GIN `pg_trgm` (`gin_trgm_ops`) trên `groups(name)` phục vụ tìm kiếm nhóm nhanh, và partial index `idx_groups_moderation_queue` (`(review_status, priority_score DESC, created_at ASC)` ở `V3`; **nâng cấp trong `V5` sang `(review_status, priority_score DESC, queued_at ASC)`**) `WHERE review_status IN ('QUEUED','UNDER_REVIEW','APPEALED')` phục vụ hàng chờ Moderator 24/7.
18. **`group_roles`** *(mới trong `V3` — chuẩn hóa khóa tự nhiên đồng nhất với `roles` ở `V2`)*: Danh mục vai trò thành viên trong Nhóm cộng đồng (`groups`).
    - Các cột: `code VARCHAR(16) PRIMARY KEY`, `description VARCHAR(255) NULL`, `created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`.
    - Seed 2 vai trò: `OWNER`, `MEMBER`.
19. **`group_role_permissions`** *(mới trong `V3` — chuẩn hóa khóa tự nhiên đồng nhất với `permissions` ở `V2`)*: Ma trận quyền chi tiết theo cặp `(function_code, command_code)` cho từng vai trò Nhóm cộng đồng.
    - Các cột: `role_code VARCHAR(16) NOT NULL REFERENCES group_roles(code) ON DELETE CASCADE`, `function_code VARCHAR(64) NOT NULL`, `command_code VARCHAR(32) NOT NULL`, `PRIMARY KEY (role_code, function_code, command_code)` *(không có cột `id`/`created_at`, không cần chỉ mục phụ vì PK 3 cột đã đảm bảo duy nhất và phủ tiền tố trái `role_code`)*.
    - Seed **13 dòng quyền**:
      - `OWNER` (10): `GROUP_POST:(READ, CREATE, DELETE_ANY)`, `GROUP_MEMBER:(READ, READ_PENDING, INVITE, APPROVE, REMOVE)`, `GROUP_INFO:UPDATE`, `GROUP_APPEAL:CREATE`.
      - `MEMBER` (3): `GROUP_POST:(READ, CREATE)`, `GROUP_MEMBER:READ`.
20. **`group_members`** *(mới trong `V3`)*: Thành viên nhóm cộng đồng.
    - PK `(group_id, user_id)`, `role_code VARCHAR(16) NOT NULL DEFAULT 'MEMBER' REFERENCES group_roles(code) ON DELETE RESTRICT`, `status VARCHAR(16) NOT NULL DEFAULT 'APPROVED' CHECK (status IN ('PENDING', 'APPROVED'))`, `joined_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`.
    - Index `(user_id, status)` và `(group_id, status, joined_at DESC)` phục vụ kiểm tra quyền thành viên nhóm `PRIVATE`, lọc Feed và phân trang danh sách thành viên.

### 2.3. Nhóm Hàng đợi & Phân tích AI (3 bảng)
21. **`moderation_jobs`**: Hàng đợi bền vững (`FOR UPDATE SKIP LOCKED`).
    - `entity_type IN ('POST','COMMENT','DIRECT_MESSAGE')`.
    - Partial Unique Index **`UNIQUE (entity_type, entity_id, content_revision) WHERE status IN ('QUEUED','PROCESSING','RETRY_WAIT')`** (`uq_jobs_active_revision`) — chống 2 job chạy song song cho cùng revision nhưng vẫn cho phép tạo job mới khi tin nhắn DM/nhóm chat có ảnh đã quét xong sau đó bị `Report` (cần quét lại kèm 10 tin ngữ cảnh) hoặc khi retry thủ công sau lỗi.
    - `status IN ('QUEUED','PROCESSING','SUCCEEDED','RETRY_WAIT','FAILED_PERMANENTLY')`, `outcome IN ('APPLIED','STALE_IGNORED','FAILED')`, `claim_token`, `lease_until`, `attempts`, `next_retry_at`, `last_error`.
22. **`ai_analyses`** *(append-only)*: Lưu kết quả khuyến nghị từ Python AI (`job_id` có `UNIQUE INDEX uq_ai_analyses_job_id` đảm bảo quan hệ 1–0..1, `model_version`, `lexicon_version`, `threshold`, `toxicity_score BETWEEN 0 AND 1`, `ai_label`, `suggested_action`, `decision_authority = 'advisory'`, **`source_scores_json` JSONB** lưu 4 nguồn `caption_or_text`, `ocr`, `visual_nsfw`, `visual_violence`, và **`signals_json` JSONB array** lưu danh sách nhãn tín hiệu giải thích).
23. **`harassment_events`**: Lưu bằng chứng công kích hướng đối tượng và chuỗi lặp lại (`actor_user_id`, `target_user_id`, `target_method`, `target_confidence`, `signal_type`, `is_repeated_part`, `evidence_comment_ids`, `event_timestamp`).

### 2.4. Nhóm Kiểm duyệt Con người 24/7, Báo cáo, Kháng nghị & Kiểm toán (6 bảng)
24. **`moderation_decisions`** *(append-only)*: Quyết định độc lập của kiểm duyệt viên (`entity_type IN ('POST','COMMENT','DIRECT_MESSAGE','USER','GROUP')`, `action` gồm `APPROVE`, `PUBLISH_FLAGGED`, `HIDE`, `RESTORE`, `SUSPEND_USER`, `SUSPEND_GROUP`, `RESTORE_GROUP`, `human_label` cho phép `NULL` vì tùy chọn khi quyết định `USER`/`GROUP`, với nội dung gồm `CLEAN`, `OFFENSIVE`, `HATE_SPEECH`, `HARASSMENT`, `SPAM`, `NSFW_SEXUAL`, `VIOLENCE_GORE`, `edge_case_tags_json` dạng JSONB array gồm 8 thẻ chuẩn, `reason VARCHAR(1000)` bắt buộc không rỗng, `before_visibility` và `after_visibility` cho phép `NULL` — **riêng với `USER` và `GROUP` luôn giữ `NULL` để không chồng kiểu `VisibilityStatus`, lưu `beforeStatus`/`afterStatus` vào `audit_logs.details_json`**). Ràng buộc **`UNIQUE (entity_type, entity_id, decision_version)`** (`uq_mod_decisions_entity_version`) chống race condition ghi trùng phiên bản; với `entity_type IN ('USER','GROUP')` khóa hàng bằng `SELECT ... FOR UPDATE`, ghi `content_revision = 0` và `decision_version = COUNT(*) + 1`.
25. **`moderation_claims`**: Khóa mềm `(entity_type, entity_id)` (`entity_type IN ('POST','COMMENT','DIRECT_MESSAGE','USER','GROUP')`) có `lease_until` (10 phút) chống 2 kiểm duyệt viên xử lý trùng nhau.
26. **`moderator_duty_sessions`** *(mới trong `V5` — chuẩn hóa 3NF, quan hệ `1–0..1` với `users`)*: Lưu trạng thái trực ca 24/7 của kiểm duyệt viên, chỉ áp dụng cho tài khoản có vai trò `MODERATOR` trong `user_roles` (tách khỏi bảng `users` để không phát sinh giá trị thừa trên các tài khoản `USER` và `ADMIN`).
    - Các cột:
      - `user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE`
      - `is_on_duty BOOLEAN NOT NULL DEFAULT FALSE`
      - `duty_updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`
    - Chỉ mục: Partial index `idx_mod_duty_sessions_on_duty` trên `moderator_duty_sessions (duty_updated_at) WHERE is_on_duty = TRUE` (kết hợp lọc `user_roles.role_code = 'MODERATOR'` qua `idx_user_roles_role_code` và `users.status = 'ACTIVE'`).
    - *(Giới hạn số mục tối đa mỗi kiểm duyệt viên giữ cùng lúc `maxConcurrentClaims` mặc định `3` vẫn lưu ở cấu hình ứng dụng Backend properties.)*
27. **`reports`**: Báo cáo từ người dùng cho đủ 5 loại **`POST`, `COMMENT`, `DIRECT_MESSAGE`, `USER`, `GROUP`** — **KHÔNG dùng** ràng buộc `UNIQUE (entity_type, entity_id, content_revision, reporter_id)` toàn bảng không điều kiện (tránh xung đột `23505` khi `USER`/`GROUP` tái phạm ở đợt sau), mà tách thành đúng **2 Partial Unique Index**:
    - `uq_reports_content_revision` trên `(entity_type, entity_id, content_revision, reporter_id) WHERE entity_type NOT IN ('USER', 'GROUP')` (chống báo cáo trùng trên cùng `content_revision` với `POST`, `COMMENT`, `DIRECT_MESSAGE`).
    - `uq_reports_entity_open` trên `(entity_type, entity_id, reporter_id) WHERE entity_type IN ('USER', 'GROUP') AND status = 'OPEN'` (lưu `content_revision = 0`, chặn báo cáo trùng một tài khoản hoặc nhóm cộng đồng đang chờ duyệt nhưng **cho phép báo cáo lại** nếu tái phạm sau khi đợt cũ đã `RESOLVED`).
28. **`appeals`**: Kháng nghị của tác giả nội dung (`POST`, `COMMENT`, `DIRECT_MESSAGE`) hoặc Chủ nhóm `OWNER` khi nhóm bị đình chỉ (`GROUP`, `content_revision = 0`), hỗ trợ đúng 4 loại `entity_type IN ('POST','COMMENT','DIRECT_MESSAGE','GROUP')`, ràng buộc `UNIQUE (entity_type, entity_id, content_revision, appealed_decision_version)` và CHECK `ck_appeals_resolved_complete` (khi `status = 'RESOLVED'` bắt buộc đủ `outcome`, `resolved_by`, `resolved_at`, `resolution_reason` không rỗng).
29. **`audit_logs`** *(append-only)*: Nhật ký kiểm toán toàn hệ thống (`entity_type` hỗ trợ đủ 7 loại `'POST'`, `'COMMENT'`, `'DIRECT_MESSAGE'`, `'USER'`, `'GROUP'`, `'POLICY'`, `'SYSTEM'`; `reason` nới lên `VARCHAR(1000)` không rỗng khớp `moderation_decisions`/`reports`/`appeals`) cho mọi thay đổi `visibility_status`, quyết định kiểm duyệt, giải quyết kháng nghị, xóa bài vi phạm nội quy của chủ nhóm, đình chỉ/khôi phục nhóm và thao tác quản trị/khóa tài khoản.

---

## 3. Chiến lược Chỉ mục (Indexes) quan trọng

| Bảng | Chỉ mục đề xuất | Mục đích truy vấn |
| :--- | :--- | :--- |
| `users` | Partial index `idx_users_moderation_queue` (`(review_status, priority_score DESC, created_at ASC)` ở `V2`; **nâng cấp ở `V5` sang `(review_status, priority_score DESC, queued_at ASC)`**) `WHERE review_status IN ('QUEUED','UNDER_REVIEW')`; GIN `pg_trgm` `idx_users_username_trgm` trên `(username gin_trgm_ops)` | Lọc nhanh hàng chờ tài khoản `USER` bị báo cáo & tối ưu tìm kiếm theo `username` |
| `roles` | `PRIMARY KEY (code)` | Tra cứu nhanh mã vai trò (`USER`, `MODERATOR`, `ADMIN`) khi cấp vai trò và kiểm tra ràng buộc FK |
| `user_roles` | `PRIMARY KEY (user_id, role_code)`, `idx_user_roles_role_code (role_code)` và Partial FK index `idx_user_roles_assigned_by (assigned_by) WHERE assigned_by IS NOT NULL` | Nạp vai trò theo `user_id`, lọc nhanh `ur.role_code = 'MODERATOR'` kết hợp trạng thái trực (không cần `JOIN roles`) & truy vết người gán vai trò |
| `permissions` | `PRIMARY KEY (role_code, function_code, command_code)` *(không cần chỉ mục phụ)* | Chống gán trùng quyền trên cùng vai trò & phủ tiền tố trái `role_code` giúp tăng tốc nạp/xóa quyền theo `role_code` |
| `profiles` | `PRIMARY KEY (user_id)` (FK → `users(id) ON DELETE CASCADE`, tự động có B-tree index `profiles_pkey`); GIN `pg_trgm` `idx_profiles_display_name_trgm` trên `(display_name gin_trgm_ops)` | JOIN 1–1 nhanh với `users` & tối ưu tìm kiếm theo `display_name` (không đánh GIN trên `interests` JSONB) |
| `posts` | `(visibility_status, created_at DESC, id DESC)`, Partial `UNIQUE (author_id, create_key) WHERE create_key IS NOT NULL` (`uq_posts_author_create_key`), `(review_status, priority_score DESC, created_at ASC)`, FK index `(author_id, created_at DESC)`, Partial FK index `(shared_post_id) WHERE shared_post_id IS NOT NULL`, Partial index `(group_id, visibility_status, created_at DESC) WHERE group_id IS NOT NULL` *(tạo ở `V3`)*, và GIN `pg_trgm` (`gin_trgm_ops`) trên `(body)` | Tải Feed công khai, chống tạo trùng Idempotency, bảng tin trong nhóm cộng đồng, sắp xếp hàng chờ `priority_score`, trang cá nhân tác giả, đếm/truy vết bài chia sẻ & tối ưu tìm kiếm `GET /api/v1/feed?q=...` |
| `media_files` | FK index `idx_media_files_post_id (post_id)`, FK index `idx_media_files_uploader_id (uploader_id)`, index `idx_media_files_sha256 (sha256_checksum)` và Partial index `idx_media_files_orphan_created_at (created_at) WHERE post_id IS NULL` | Nạp ảnh theo bài viết/người tải, **tra cứu & chặn tức thì ảnh tải lại trùng `sha256_checksum` với ảnh hiện đang `HIDDEN` không cần gọi AI (Lớp 2 chống spam)** & tối ưu `OrphanMediaCleanupJob` *(bắt buộc kèm `NOT EXISTS (SELECT 1 FROM direct_messages dm WHERE dm.media_id = media_files.id)` để không xóa nhầm ảnh chat)* |
| `comments` | `(post_id, created_at ASC, id ASC)`, Partial `UNIQUE (author_id, create_key) WHERE create_key IS NOT NULL` (`uq_comments_author_create_key`), Partial FK index `(parent_id) WHERE parent_id IS NOT NULL`, `(author_id)` và `(review_status, priority_score DESC, created_at ASC)` | Tải luồng hội thoại, chống tạo trùng Idempotency, dựng cây reply, lọc theo tác giả & sắp xếp hàng chờ kiểm duyệt theo `priority_score` |
| `post_likes` | `PRIMARY KEY (post_id, user_id)` *(tự động tạo B-tree index phủ tra cứu `post_id`)* | Đảm bảo mỗi user thả tim tối đa 1 lần & kiểm tra trạng thái đã thích bài viết |
| `comment_likes` | `PRIMARY KEY (comment_id, user_id)` *(tự động tạo B-tree index phủ tra cứu `comment_id`)* | Đảm bảo mỗi user thả tim tối đa 1 lần & kiểm tra trạng thái đã thích bình luận |
| `conversations` | `PRIMARY KEY (id)` *(danh sách hội thoại của user truy vấn qua `conversation_participants (user_id, conversation_id)`)* | Tra cứu nhanh metadata hội thoại `DIRECT`/`GROUP` theo UUID |
| `conversation_roles` | `PRIMARY KEY (code)` | Tra cứu nhanh mã vai trò nhóm chat (`OWNER`, `MEMBER`) & kiểm tra ràng buộc FK từ `conversation_participants` |
| `conversation_role_permissions` | `PRIMARY KEY (role_code, function_code, command_code)` *(không cần chỉ mục phụ)* | Chống gán trùng quyền trên cùng vai trò nhóm chat & phủ tiền tố trái `role_code` giúp tăng tốc nạp/xóa quyền theo `role_code` |
| `conversation_participants` | `(user_id, conversation_id)` và `(conversation_id, joined_at ASC)` | Lấy danh sách hội thoại của user, phân trang & tìm kiếm thành viên nhóm chat (kết hợp `idx_users_username_trgm` & `idx_profiles_display_name_trgm`) & tìm thành viên tham gia sớm nhất khi chuyển `OWNER` |
| `direct_messages` | `(conversation_id, created_at DESC, id DESC)`, `(review_status, priority_score DESC, created_at ASC)`, partial `UNIQUE (media_id) WHERE media_id IS NOT NULL` và partial `UNIQUE (sender_id, create_key) WHERE create_key IS NOT NULL` (`uq_dm_sender_create_key`) | Tải lịch sử tin nhắn 1–1 / nhóm chat, ưu tiên tin bị báo cáo/kháng nghị theo `priority_score`, chống gắn trùng ảnh chat & chống gửi trùng Idempotency |
| `groups` | GIN `pg_trgm` (`gin_trgm_ops`) trên `(name)` và Partial index `idx_groups_moderation_queue` (`(review_status, priority_score DESC, created_at ASC)` ở `V3`; **nâng cấp ở `V5` sang `(review_status, priority_score DESC, queued_at ASC)`**) `WHERE review_status IN ('QUEUED','UNDER_REVIEW','APPEALED')` | Tối ưu tìm kiếm/khám phá nhóm cộng đồng `GET /api/v1/groups?q=...` & sắp xếp nhóm bị báo cáo/kháng nghị trên hàng chờ ưu tiên |
| `group_roles` | `PRIMARY KEY (code)` | Tra cứu nhanh mã vai trò nhóm cộng đồng (`OWNER`, `MEMBER`) & kiểm tra ràng buộc FK từ `group_members` |
| `group_role_permissions` | `PRIMARY KEY (role_code, function_code, command_code)` *(không cần chỉ mục phụ)* | Chống gán trùng quyền trên cùng vai trò nhóm cộng đồng & phủ tiền tố trái `role_code` giúp tăng tốc nạp/xóa quyền theo `role_code` |
| `group_members` | `(user_id, status)` và `(group_id, status, joined_at DESC)` | Kiểm tra quyền thành viên nhóm `PRIVATE` trên Feed/Post/Media, danh sách nhóm đã tham gia, phân trang & tìm kiếm thành viên nhóm (kết hợp `idx_users_username_trgm` & `idx_profiles_display_name_trgm`) |
| `friendships` | `PRIMARY KEY (user_low_id, user_high_id)`, `(user_low_id, status)` và `(user_high_id, status)` | Đảm bảo duy nhất mỗi cặp người dùng, tra cứu danh sách bạn bè và kiểm tra trạng thái chặn nhanh |
| `moderation_jobs` | `UNIQUE (request_id)` (`uq_jobs_request_id`), Partial `UNIQUE (entity_type, entity_id, content_revision) WHERE status IN ('QUEUED','PROCESSING','RETRY_WAIT')` (`uq_jobs_active_revision`), `(status, next_retry_at, created_at)` (`idx_jobs_worker_poll`, thay thế & xóa `idx_jobs_status` từ `V1`) và Partial index `(lease_until) WHERE status = 'PROCESSING'` | Truy vết `request_id`, chống 2 job đang chạy trùng revision, Worker lấy job sẵn sàng nhanh với `FOR UPDATE SKIP LOCKED` & thu hồi lease quá hạn |
| `ai_analyses` | `UNIQUE (job_id)` (`uq_ai_analyses_job_id`) và `(entity_type, entity_id, analyzed_at DESC)` | Bảo toàn quan hệ 1–0..1 với `moderation_jobs` & truy vấn lịch sử AI theo thực thể |
| `moderation_decisions` | `UNIQUE (entity_type, entity_id, decision_version)` (`uq_mod_decisions_entity_version`), `(entity_type, entity_id, decided_at DESC)` (`idx_mod_decisions_entity`) và `(reviewer_id)` (`idx_mod_decisions_reviewer_id`) | Chống race condition ghi trùng `decision_version`, truy xuất lịch sử quyết định kiểm duyệt theo thực thể & thống kê hiệu suất kiểm duyệt viên |
| `moderation_claims` | `(reviewer_id)` (`idx_moderation_claims_reviewer_id`) và `(lease_until)` (`idx_moderation_claims_lease_until`) | Đếm nhanh số mục đang giữ cho Auto-Dispatch / nhả claim khi `OFF_DUTY` & thu hồi các lease đã hết hạn |
| `moderator_duty_sessions` | `PRIMARY KEY (user_id)` (FK → `users(id) ON DELETE CASCADE`) và Partial index `idx_mod_duty_sessions_on_duty (duty_updated_at) WHERE is_on_duty = TRUE` *(tạo ở `V5`, kết hợp lọc `user_roles.role_code = 'MODERATOR'` qua `idx_user_roles_role_code` và `users.status = 'ACTIVE'`)* | Tra cứu/cập nhật trạng thái trực ca theo Moderator & lọc nhanh danh sách Moderator đang `ON_DUTY` cho Auto-Dispatch 24/7 |
| `reports` | `(entity_type, entity_id, status, created_at ASC)`, `(reporter_id)` (`idx_reports_reporter_id`), Partial Unique `uq_reports_content_revision` (`WHERE entity_type NOT IN ('USER', 'GROUP')`), và Partial Unique `uq_reports_entity_open` (`WHERE entity_type IN ('USER', 'GROUP') AND status = 'OPEN'`) | Đếm/lọc nhanh báo cáo `OPEN`, tra cứu lịch sử báo cáo theo người gửi, tính `MIN(reports.created_at)` cho `USER`/`GROUP` theo index-only & chống báo cáo trùng |
| `appeals` | `UNIQUE (entity_type, entity_id, content_revision, appealed_decision_version)` (`uq_appeals_entity_decision`), `(status, created_at ASC)` (`idx_appeals_status_created`), `(author_id)` (`idx_appeals_author_id`) và Partial index `(resolved_by) WHERE resolved_by IS NOT NULL` (`idx_appeals_resolved_by`) | Chống gửi kháng nghị trùng phiên bản quyết định, lọc hàng chờ kháng nghị theo thứ tự thời gian, xem lịch sử kháng nghị của tác giả & truy vết người giải quyết |
| `harassment_events` | `(post_id, actor_user_id, target_user_id, event_timestamp)` | Gom bằng chứng công kích lặp lại trong chuỗi comment |
| `audit_logs` | `(entity_type, entity_id, created_at DESC)` và Partial index `(actor_id) WHERE actor_id IS NOT NULL` (`idx_audit_logs_actor_id`) | Truy xuất timeline kiểm duyệt của một mục cụ thể & tra cứu nhật ký thao tác theo diễn viên |

---

## 4. Kế hoạch Flyway Migration (Triển khai tăng dần & Lưu ý kỹ thuật)

- **`V1__init_schema.sql` (Đã tạo ở Base Project — KHÔNG CHỈNH SỬA — 6 bảng):** 6 bảng nền (`users`, `posts`, `comments`, `moderation_jobs`, `ai_analyses`, `audit_logs`).
- **`V2__social_moderation_core.sql` (Chặng 2 — thêm 9 bảng, tổng 15 bảng sau V2, KHÔNG tạo FK sang `groups` ở V2):**
  - Bật extension tìm kiếm văn bản tiếng Việt: `CREATE EXTENSION IF NOT EXISTS pg_trgm;` *(kèm `unaccent` nếu hỗ trợ tìm không dấu)*.
  - Chuẩn hóa cụm RBAC khóa tự nhiên với **3 bảng mới**: `roles` (`code VARCHAR(32) PRIMARY KEY`), `user_roles` (`PRIMARY KEY (user_id, role_code)`, kèm `idx_user_roles_role_code` và `idx_user_roles_assigned_by`), `permissions` (`PRIMARY KEY (role_code, function_code, command_code)`, bỏ `id`/`created_at` và không cần chỉ mục phụ); seed 3 vai trò `USER`, `MODERATOR`, `ADMIN`; backfill trực tiếp dữ liệu từ `users.role` sang `user_roles (user_id, role_code)` không cần `JOIN roles` (`ON CONFLICT (user_id, role_code) DO NOTHING`); seed 60 dòng ma trận `permissions (role_code, function_code, command_code)` theo Strict Role Separation; sau đó gỡ `ck_users_role` và chạy `ALTER TABLE users DROP COLUMN role;`.
  - Bổ sung hàng chờ kiểm duyệt báo cáo tài khoản cho `users` (**không** thêm `display_name`, `bio`, `avatar_url` vào `users`): `review_status VARCHAR(32) NOT NULL DEFAULT 'NOT_REQUIRED'` (`CHECK (review_status IN ('NOT_REQUIRED','QUEUED','UNDER_REVIEW','APPROVED','REJECTED','RESOLVED'))`), `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0`, cùng partial index `(review_status, priority_score DESC, created_at ASC) WHERE review_status IN ('QUEUED','UNDER_REVIEW')`.
  - Tạo **2 GIN index (`gin_trgm_ops`) riêng biệt** thay cho index gộp cũ: `idx_users_username_trgm` trên `users(username gin_trgm_ops)` và `idx_profiles_display_name_trgm` trên `profiles(display_name gin_trgm_ops)`.
  - Nâng cấp `posts` (`shared_post_id`, `decision_version`, `policy_version`, `view_count BIGINT NOT NULL DEFAULT 0`, `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0`, `create_key`, `request_hash`, unique index idempotency; **`ALTER COLUMN body DROP NOT NULL`** để hỗ trợ bài chỉ có ảnh hoặc bài chia sẻ không caption; đổi `DEFAULT` sang `visibility_status = 'PUBLISHED'`, `review_status = 'NOT_REQUIRED'`) và `comments` (`depth`, `decision_version`, `policy_version`, `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0`, `create_key`, `request_hash`, unique index idempotency; đổi `DEFAULT` sang `visibility_status = 'PUBLISHED'`, `review_status = 'NOT_REQUIRED'`).
  - Nâng cấp `ai_analyses` (bổ sung 5 cột thiếu từ `V1`: `entity_type VARCHAR(32)`, `entity_id UUID`, `content_revision INT`, `lexicon_version VARCHAR(64)`, `threshold DOUBLE PRECISION`, bổ sung **`source_scores_json JSONB NOT NULL DEFAULT '{}'::jsonb`**, nới `ai_label` lên `VARCHAR(32)`, chuyển `signals_json` sang `JSONB` bằng `USING signals_json::jsonb`, thêm CHECK `decision_authority = 'advisory'`, `toxicity_score` trong `[0,1]`, `signals_json` là array và `UNIQUE INDEX uq_ai_analyses_job_id`) và `audit_logs` (**`ALTER COLUMN reason TYPE VARCHAR(1000)`** + CHECK không rỗng, **`ALTER COLUMN after_visibility DROP NOT NULL`**, nới `entity_type` lên `VARCHAR(32)` hỗ trợ đủ 7 loại `'POST','COMMENT','DIRECT_MESSAGE','USER','GROUP','POLICY','SYSTEM'`, bổ sung 4 cột `content_revision INT`, `decision_version INT`, `policy_version VARCHAR(32)`, `details_json JSONB NOT NULL DEFAULT '{}'::jsonb`).
  - **Bắt buộc cập nhật CHECK constraints & Index (không sửa `V1`):**
    - `ALTER TABLE moderation_jobs DROP CONSTRAINT ck_jobs_status;` trước khi `UPDATE` mọi dòng `'FAILED'` sang `'FAILED_PERMANENTLY'` (tránh lỗi PostgreSQL `23514`), sau đó tạo lại `ck_jobs_status` chấp nhận `'FAILED_PERMANENTLY'`, mở rộng `ck_jobs_entity` hỗ trợ `'DIRECT_MESSAGE'`, dọn index dư `DROP INDEX IF EXISTS idx_jobs_status` trước khi tạo `idx_jobs_worker_poll`, tạo Partial Unique Index `uq_jobs_active_revision ON moderation_jobs (entity_type, entity_id, content_revision) WHERE status IN ('QUEUED','PROCESSING','RETRY_WAIT')` và `idx_jobs_processing_lease` (`WHERE status = 'PROCESSING'`).
    - **DROP (nếu tồn tại) và tạo lại CHECK constraint `risk_tier`** trên `posts` và `comments` để chấp nhận 5 mức `IN ('LOW','REVIEW','HIGH','CRITICAL','UNKNOWN')`.
  - Tạo đầy đủ index hàng chờ ưu tiên, index Khóa ngoại, chống spam ảnh & `pg_trgm`: tạo lại `idx_posts_feed (visibility_status, created_at DESC, id DESC)` & `idx_comments_post (post_id, created_at ASC, id ASC)`, `(review_status, priority_score DESC, created_at ASC)` trên `posts` & `comments`, `posts(author_id, created_at DESC)`, `posts(shared_post_id) WHERE shared_post_id IS NOT NULL`, GIN `gin_trgm_ops` trên `posts(body)`, `media_files(post_id)` (`idx_media_files_post_id`), `media_files(uploader_id)` (`idx_media_files_uploader_id`), **`media_files(sha256_checksum)`** (`idx_media_files_sha256`) *(chặn lại ảnh hiện đang `HIDDEN` mà không gọi AI — giữ nguyên **29 bảng**, không tạo bảng mới cho chống spam vì toàn bộ bộ đếm Rate Limit, hash lặp văn bản, Strike Cooldown & False Report chạy trên Spring Cache)*, `media_files(created_at) WHERE post_id IS NULL` (`idx_media_files_orphan_created_at`), `moderation_claims(reviewer_id)` (`idx_moderation_claims_reviewer_id`), `moderation_claims(lease_until)` (`idx_moderation_claims_lease_until`), và `reports(entity_type, entity_id, status, created_at ASC)`.
  - Nâng cấp `moderation_jobs` (`request_id`, `expected_decision_version`, `policy_version`, `outcome`, `claim_token`, `lease_until`, `next_retry_at`).
  - Tạo mới **9 bảng** (tổng **15 bảng** sau `V2`): **`roles`**, **`user_roles`**, **`permissions`**, **`profiles`** (đủ 9 cột kèm backfill an toàn từ `users`), `media_files` (`post_id` cho phép `NULL` để dùng chung cho bài viết và tin nhắn `DIRECT`/`GROUP`, `media_type` chỉ nhận `'IMAGE'`, `file_size_bytes <= 5MB` sau strip EXIF/GPS & nén trung gian, kèm `ocr_text`, `ocr_boxes_json`, `visual_safety_json`), `moderation_decisions` (`entity_type` gồm đủ 5 loại `'POST','COMMENT','DIRECT_MESSAGE','USER','GROUP'`, ràng buộc **`UNIQUE (entity_type, entity_id, decision_version)`**, cho phép `NULL` ở `human_label`, `before_visibility`, `after_visibility`, có `edge_case_tags_json` dạng JSONB array; với `USER`/`GROUP` lưu `content_revision = 0`, `decision_version = COUNT(*) + 1`), `moderation_claims` (`entity_type` gồm đủ 5 loại `'POST','COMMENT','DIRECT_MESSAGE','USER','GROUP'`), `reports` (`entity_type` gồm đủ 5 loại `'POST','COMMENT','DIRECT_MESSAGE','USER','GROUP'`; dùng **2 Partial Unique Index tách biệt**: `uq_reports_content_revision` và `uq_reports_entity_open` với `content_revision = 0`), `appeals` (`entity_type` hỗ trợ 4 loại `'POST','COMMENT','DIRECT_MESSAGE','GROUP'` kèm CHECK `ck_appeals_resolved_complete`).
  - **Lưu ý môi trường thực thi Migration (`V2`–`V5`):** Do sử dụng các tính năng đặc thù PostgreSQL (`Partial Index WHERE ...`, `JSONB`, `FOR UPDATE SKIP LOCKED`, `pg_trgm`), từ Chặng 2 trở đi bắt buộc chạy local & kiểm thử tự động trên **PostgreSQL 16 Docker / Testcontainers PostgreSQL** (không chạy migration `V2`–`V5` trên H2).
- **`V3__social_interactions_and_chat.sql` (Chặng 2 — thêm 12 bảng, tổng 27 bảng trước `V4`):**
  - Tạo 4 bảng tương tác & khung hội thoại: `post_likes`, `comment_likes`, `friendships` (`PRIMARY KEY (user_low_id, user_high_id)`, không có cột `id` surrogate, `CHECK (user_low_id < user_high_id)`, index `(user_low_id, status)` và `(user_high_id, status)`), `conversations` (`type IN ('DIRECT','GROUP')`, `name VARCHAR(120) NULL` + `CHECK (type = 'DIRECT' OR NULLIF(BTRIM(name), '') IS NOT NULL)`, `avatar_url VARCHAR(500) NULL`, `created_by UUID NULL REFERENCES users(id)`).
  - Tạo cụm 2 bảng phân quyền Nhóm chat **trước** `conversation_participants`:
    - `conversation_roles` (`code VARCHAR(16) PRIMARY KEY`, `description VARCHAR(255) NULL`, `created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`; seed 2 vai trò `OWNER`, `MEMBER`).
    - `conversation_role_permissions` (`role_code VARCHAR(16) NOT NULL REFERENCES conversation_roles(code) ON DELETE CASCADE`, `function_code VARCHAR(64) NOT NULL`, `command_code VARCHAR(32) NOT NULL`, `PRIMARY KEY (role_code, function_code, command_code)` — không có `id`/`created_at`, không thêm chỉ mục phụ; seed **10 dòng quyền**: `OWNER` 6 dòng `CHAT_GROUP_MESSAGE:(READ, SEND)`, `CHAT_GROUP_MEMBER:(READ, INVITE, REMOVE)`, `CHAT_GROUP_INFO:UPDATE`; `MEMBER` 4 dòng `CHAT_GROUP_MESSAGE:(READ, SEND)`, `CHAT_GROUP_MEMBER:(READ, INVITE)`).
  - Tạo 2 bảng thành viên hội thoại & tin nhắn: `conversation_participants` (PK `(conversation_id, user_id)`, `role_code VARCHAR(16) NOT NULL DEFAULT 'MEMBER' REFERENCES conversation_roles(code) ON DELETE RESTRICT`, `last_read_at`, `joined_at`, index `(user_id, conversation_id)` và `(conversation_id, joined_at ASC)`), `direct_messages` (dùng chung cho `DIRECT` & `GROUP`, bổ sung `media_id UUID NULL REFERENCES media_files(id)` + partial `UNIQUE` index `WHERE media_id IS NOT NULL`, `policy_version VARCHAR(32) NULL`, partial `UNIQUE` index `uq_dm_sender_create_key` trên `(sender_id, create_key) WHERE create_key IS NOT NULL`, cho phép `body` rỗng/`NULL` kèm `CHECK (NULLIF(BTRIM(body), '') IS NOT NULL OR media_id IS NOT NULL)`, `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0`, `risk_tier IN ('LOW','REVIEW','HIGH','CRITICAL','UNKNOWN')` và index `(review_status, priority_score DESC, created_at ASC)`).
  - Tạo bảng Nhóm cộng đồng `groups` (`id`, `name`, `description`, `avatar_url VARCHAR(500)`, `privacy IN ('PUBLIC','PRIVATE')`, `created_by`, `status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','ARCHIVED','SUSPENDED'))`, `review_status VARCHAR(32) NOT NULL DEFAULT 'NOT_REQUIRED' CHECK (review_status IN ('NOT_REQUIRED','QUEUED','UNDER_REVIEW','APPROVED','REJECTED','APPEALED','RESOLVED'))`, `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0`, `created_at`, `updated_at` + GIN index `pg_trgm` trên `groups(name)` + partial index `(review_status, priority_score DESC, created_at ASC) WHERE review_status IN ('QUEUED','UNDER_REVIEW','APPEALED')`).
  - Tạo cụm 2 bảng phân quyền Nhóm cộng đồng **trước** `group_members`:
    - `group_roles` (`code VARCHAR(16) PRIMARY KEY`, `description VARCHAR(255) NULL`, `created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`; seed 2 vai trò `OWNER`, `MEMBER`).
    - `group_role_permissions` (`role_code VARCHAR(16) NOT NULL REFERENCES group_roles(code) ON DELETE CASCADE`, `function_code VARCHAR(64) NOT NULL`, `command_code VARCHAR(32) NOT NULL`, `PRIMARY KEY (role_code, function_code, command_code)` — không có `id`/`created_at`, không thêm chỉ mục phụ; seed **13 dòng quyền**: `OWNER` 10 dòng `GROUP_POST:(READ, CREATE, DELETE_ANY)`, `GROUP_MEMBER:(READ, READ_PENDING, INVITE, APPROVE, REMOVE)`, `GROUP_INFO:UPDATE`, `GROUP_APPEAL:CREATE`; `MEMBER` 3 dòng `GROUP_POST:(READ, CREATE)`, `GROUP_MEMBER:READ`).
  - Tạo bảng thành viên Nhóm cộng đồng `group_members` (PK `(group_id, user_id)`, `role_code VARCHAR(16) NOT NULL DEFAULT 'MEMBER' REFERENCES group_roles(code) ON DELETE RESTRICT`, `status IN ('PENDING','APPROVED')`, `joined_at` + index `(user_id, status)` và `(group_id, status, joined_at DESC)`).
  - Liên kết bài viết với nhóm cộng đồng (chạy ngay trong `V3` **sau** lệnh tạo bảng `groups`): `ALTER TABLE posts ADD COLUMN group_id UUID NULL REFERENCES groups(id);` và tạo partial index `(group_id, visibility_status, created_at DESC) WHERE group_id IS NOT NULL`.
- **`V4__harassment_events.sql` (Chặng 4 — thêm 1 bảng, nâng tổng lên 28 trước `V5`):** Tạo bảng `harassment_events` và các chỉ mục cho phân tích lặp lại & chuỗi hội thoại dài.
- **`V5__moderator_duty_status.sql` (Chặng 5 — KHÔNG sửa `V1`–`V4`, thêm 1 bảng `moderator_duty_sessions`, đủ 29 bảng):**
  - `CREATE TABLE moderator_duty_sessions` chuẩn hóa 3NF (quan hệ `1–0..1` với `users`, chỉ áp dụng cho tài khoản có vai trò `MODERATOR` trong `user_roles`):
    - `user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE`
    - `is_on_duty BOOLEAN NOT NULL DEFAULT FALSE`
    - `duty_updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`
  - Tạo partial index `idx_mod_duty_sessions_on_duty` trên `moderator_duty_sessions (duty_updated_at) WHERE is_on_duty = TRUE` (kết hợp lọc `user_roles.role_code = 'MODERATOR'` qua `idx_user_roles_role_code` và `users.status = 'ACTIVE'`) để Backend lọc nhanh danh sách kiểm duyệt viên đang trực cho Auto-Dispatch 24/7.
  - **Bổ sung cột & nâng cấp index phục vụ kháng nghị `GROUP` (`QĐ-2`) và `age_minutes`/tie-break hàng chờ (`QĐ-3`) — không sửa `V1`–`V4`, giữ nguyên tổng 29 bảng:**
    - `ALTER TABLE groups ADD COLUMN decision_version INT NOT NULL DEFAULT 0;` *(tăng mỗi khi `MODERATOR` hoặc `ADMIN` đổi trạng thái nhóm `SUSPENDED`/`ACTIVE`; `POST /api/v1/appeals` cho `GROUP` lấy `appealed_decision_version = groups.decision_version >= 1`, còn `ADMIN` vẫn không ghi `moderation_decisions`)*.
    - `ALTER TABLE users ADD COLUMN queued_at TIMESTAMP WITH TIME ZONE NULL;` và `ALTER TABLE groups ADD COLUMN queued_at TIMESTAMP WITH TIME ZONE NULL;` *(ghi `COALESCE(queued_at, NOW())` khi chuyển vào `QUEUED`, đặt `NULL` khi rời hàng chờ)*.
    - `DROP INDEX IF EXISTS idx_users_moderation_queue;` → tạo lại `idx_users_moderation_queue ON users (review_status, priority_score DESC, queued_at ASC) WHERE review_status IN ('QUEUED','UNDER_REVIEW');`.
    - `DROP INDEX IF EXISTS idx_groups_moderation_queue;` → tạo lại `idx_groups_moderation_queue ON groups (review_status, priority_score DESC, queued_at ASC) WHERE review_status IN ('QUEUED','UNDER_REVIEW','APPEALED');`.
  - *(Ghi chú: giới hạn số mục tối đa mỗi kiểm duyệt viên giữ cùng lúc `maxConcurrentClaims` mặc định `3` vẫn lưu ở cấu hình ứng dụng Backend properties, không lưu trong CSDL.)*
