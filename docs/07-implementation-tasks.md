# 07. Danh sách Task Thực hiện (Implementation Task List)

Tài liệu này chia lộ trình xây dựng **ViKids** — **mạng xã hội an toàn dành cho trẻ em Việt Nam** — thành **8 Chặng (Phases)** rõ ràng. Trọng tâm kỹ thuật xuyên suốt là **3 nhánh AI kiểm duyệt — Văn bản (Text), Hình ảnh (OCR chữ trên ảnh/meme & Visual Safety nhận diện ảnh khiêu dâm/bạo lực) và Ngữ cảnh hội thoại (Context & Repeated Harassment)** kết hợp **Kiểm duyệt viên người Việt 24/7** xử lý các ca mỉa mai, tiếng lóng, ảnh vùng xám và chuỗi hội thoại kéo dài, bảo vệ trẻ em Việt Nam trên nền tảng mạng xã hội đa nền tảng (**Web Next.js + Ứng dụng Android React Native/Expo**: đăng bài, đăng ảnh, thả tim, bình luận, chia sẻ, kết bạn/chặn và nhắn tin 1–1).

> **Quy tắc cập nhật bắt buộc (`RULE-W01`):** Sau khi hoàn thành và kiểm thử xanh bất kỳ task nào bên dưới, đánh dấu `[x]` tại đây **và ghi 1 mục nhật ký tương ứng vào [docs/08-progress-log.md](08-progress-log.md)**.

---

## Tổng quan Tiến độ các Chặng

| Chặng | Tên chặng | Mục tiêu chính | Trạng thái |
| :--- | :--- | :--- | :---: |
| **Chặng 1** | Base Project & Bộ tài liệu đồng bộ | Khung Next.js + Spring Boot + FastAPI + PostgreSQL + Bộ docs đồng bộ (gồm đặc tả Android `mobile/`) | ✅ Hoàn thành |
| **Chặng 2** | Auth, RBAC, Mạng xã hội Lõi & Tương tác | Auth/JWT, Bài viết + Ảnh, Bình luận đa cấp, Like, Share, Kết bạn/Chặn & Chat 1–1 | ⏳ Chưa bắt đầu |
| **Chặng 3** | Async Moderation Worker, Policy Engine & SSE | Hàng đợi bền vững, chống ghi đè, Policy `v1.0`, SSE ticket & cập nhật realtime | ⏳ Chưa bắt đầu |
| **Chặng 4** | AI Nhận diện Văn bản tiếng Việt & Ngữ cảnh/Bắt nạt | Baseline TF-IDF+SVM, ViSoBERT vs PhoBERT, từ cấm/tiếng lóng, Target & chuỗi hội thoại | ⏳ Chưa bắt đầu |
| **Chặng 5** | Kiểm duyệt viên 24/7, Report, Appeal & Admin | Trạng thái Đang trực (`ON_DUTY`/`OFF_DUTY`), Auto-Dispatch (`V5`), Hàng chờ SLA, Claim/`queue/next`, `edge_case_tags`, Appeal & Admin | ⏳ Chưa bắt đầu |
| **Chặng 6** | AI Hình ảnh Đa tín hiệu (OCR, NSFW/Bạo lực & Caption) | OCR chữ tiếng Việt trên ảnh/meme + Visual Safety pretrained (NSFW/bạo lực) + Hợp nhất Caption & Blur UI Mod | ⏳ Chưa bắt đầu |
| **Chặng 7** | Ứng dụng Di động Android (React Native / Expo) | Client Android (`mobile/`) ngang hàng Web cho người dùng cuối (`USER` role): Feed, Post + Ảnh, Chat, Friends, Report/Appeal & SSE foreground | ⏳ Chưa bắt đầu |
| **Chặng 8** | Kiểm thử Toàn diện, Đóng gói & Báo cáo Đồ án | Test tự động toàn stack (BE, AI, Web, Android), Dockerize, báo cáo thực nghiệm & kịch bản demo bảo vệ | ⏳ Chưa bắt đầu |

---

## Bảng ánh xạ Mốc Task → Agent Skill bắt buộc (`RULE-W02` — Just-in-Time Skill Installation)

> Trước khi code các task kích hoạt bên dưới, AI Agent kiểm tra `.agents/skills/<tên-skill>/SKILL.md`: nếu chưa có thì tự động cài đúng thư mục skill (không tải thừa cả kho chứa), nếu đã có thì nạp và áp dụng ngay. Mọi quy chuẩn trong `AGENTS.md` và `docs/*` luôn ưu tiên cao hơn skill bên ngoài.

| Mốc Task kích hoạt | Tầng áp dụng | Tên thư mục đích (`.agents/skills/...`) | Nguồn GitHub & Phạm vi cài đặt |
| :--- | :--- | :--- | :--- |
| **`P2-01`** (Tailwind CSS & UI nền) | Frontend (`frontend/`) | `.agents/skills/ui-ux-pro-max/` | `nextlevelbuilder/ui-ux-pro-max-skill` (cài theo hướng dẫn Antigravity trong README) |
| **`P2-02`** (Flyway `V2` & `V3`) | Database (`db/`) | `.agents/skills/postgres-best-practices/` | `neondatabase/postgres-skills` — chỉ lấy đúng thư mục `skills/postgres-best-practices` |
| **`P2-04`** (Spring Security, JWT & API lõi) | Backend (`backend/`) | `.agents/skills/java-springboot/` | `github/awesome-copilot` — chỉ lấy đúng thư mục `skills/java-springboot` |
| **`P4-06`** (FastAPI AI Runtime) | AI Service (`ai-service/`) | `.agents/skills/fastapi/` | `fastapi/fastapi` — chỉ lấy đúng thư mục `fastapi/.agents/skills/fastapi` |
| **`P7-01`** (Khởi tạo Android `mobile/`) | Mobile (`mobile/`) | `.agents/skills/expo/` & `.agents/skills/react-native-skills/` | `expo/skills` (`plugins/expo` theo hướng dẫn Antigravity) và `vercel-labs/agent-skills` (chỉ lấy `skills/react-native-skills`) |

---

## Chặng 1 — Base Project & Bộ tài liệu đồng bộ *(Đã hoàn thành)*

- [x] `P1-01` `[OPS]` Khởi tạo `docker-compose.yml` chạy PostgreSQL 16 + Adminer.
- [x] `P1-02` `[BE]` Khởi tạo Spring Boot 3.4.5 (Java 21), JPA, Flyway (`V1__init_schema.sql`), `GET /api/v1/health`, `POST /api/v1/moderation/preview`.
- [x] `P1-03` `[AI]` Khởi tạo FastAPI (`ai-service`), xác thực Bearer Token constant-time, `GET /health`, `POST /api/v1/moderate` mẫu.
- [x] `P1-04` `[FE]` Khởi tạo Next.js 15 App Router + TypeScript, trang kiểm thử kết nối 3 tầng.
- [x] `P1-05` `[DOC]` Đồng bộ hóa toàn bộ bộ tài liệu (`AGENTS.md`, `README.md`, `architecture.md`, `01`–`08`, `api-contracts.md`, `git-workflow.md`) theo phạm vi 3 trọng tâm AI (Text + Image OCR & Visual Safety + Context), Mod 24/7 và Client đa nền tảng (Web + Android `mobile/`).

---

## Chặng 2 — Auth, RBAC, Mạng xã hội Lõi & Tương tác (Like, Share, Friends, Chat)

> **Mục tiêu:** Xây dựng nền tảng mạng xã hội hoàn chỉnh (đăng nhập, đăng bài/ảnh, thả tim, bình luận đa cấp, chia sẻ, kết bạn/chặn, nhắn tin 1–1) tuân thủ tuyệt đối RBAC và chuẩn hóa Tailwind CSS ở Frontend.

### 2.1. Hạ tầng Frontend & Cơ sở dữ liệu
- [ ] `P2-01` `[FE]` **(P0)** Cài đặt và cấu hình **Tailwind CSS** vào `frontend/` (`package.json`, `globals.css`) cùng bộ `StatusBadge` màu chuẩn theo [docs/api-contracts.md](api-contracts.md). *(Auto-install skill nếu chưa có: `ui-ux-pro-max` tại `.agents/skills/ui-ux-pro-max/`)*
- [ ] `P2-02` `[DB]` **(P0)** Viết Flyway `V2__social_moderation_core.sql` *(Auto-install skill nếu chưa có: `postgres-best-practices` tại `.agents/skills/postgres-best-practices/`; từ Chặng 2 chạy local/test trực tiếp trên **PostgreSQL 16 Docker / Testcontainers PostgreSQL**, không dùng H2 do `V2`–`V5` dùng Partial Index & `JSONB`)*:
  - Mở rộng `users` (`display_name`, `bio`, `avatar_url`), `posts` (`shared_post_id`, versioning, idempotency, `view_count BIGINT NOT NULL DEFAULT 0`, `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0`, **`ALTER COLUMN body DROP NOT NULL`**, đổi `DEFAULT` sang `visibility_status = 'PUBLISHED'` & `review_status = 'NOT_REQUIRED'`), `comments` (`depth`, versioning, idempotency, `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0`, đổi `DEFAULT` sang `visibility_status = 'PUBLISHED'` & `review_status = 'NOT_REQUIRED'`), `moderation_jobs` (`request_id`, `expected_decision_version`, `policy_version`, `outcome`, `claim_token`, `lease_until`, `next_retry_at`).
  - Nâng cấp `ai_analyses` (bổ sung 5 cột thiếu từ `V1`: `entity_type`, `entity_id`, `content_revision`, `lexicon_version`, `threshold`; nới `ai_label` lên `VARCHAR(32)` và chuyển `signals_json` sang `JSONB`) và `audit_logs` (**`ALTER COLUMN after_visibility DROP NOT NULL`** cho thao tác Admin khóa user/đổi quyền/tắt trực/đổi policy, nới `entity_type` lên `VARCHAR(32)`).
  - **Sửa constraints & Index từ V1 (không sửa `V1__init_schema.sql`):** `DROP CONSTRAINT ck_jobs_status` và tạo lại hỗ trợ `'FAILED_PERMANENTLY'`; mở rộng `ck_jobs_entity` hỗ trợ `'DIRECT_MESSAGE'`; tạo Partial Unique Index `uq_jobs_active_revision ON moderation_jobs (entity_type, entity_id, content_revision) WHERE status IN ('QUEUED','PROCESSING','RETRY_WAIT')` (chống trùng job đang chạy nhưng vẫn cho phép tạo job mới khi DM có ảnh bị `Report` sau đó hoặc retry); **DROP (nếu có) và tạo lại CHECK constraint `risk_tier` trên `posts` và `comments` chấp nhận 5 mức `('LOW','REVIEW','HIGH','CRITICAL','UNKNOWN')`**.
  - Tạo index hàng chờ ưu tiên `(review_status, priority_score DESC, created_at ASC)` trên `posts` và `comments`.
  - Tạo 5 bảng: `post_media` (`post_id` cho phép `NULL` để dùng chung cho bài viết và tin nhắn 1–1, `media_type` chỉ nhận `'IMAGE'`, kèm `storage_path`, `mime_type`, `file_size_bytes`, `sha256_checksum`, `ocr_text`, `ocr_boxes_json`, `visual_safety_json`), `moderation_decisions` (có `edge_case_tags_json`), `review_claims`, `reports`, `appeals`.
- [ ] `P2-03` `[DB]` **(P0)** Viết Flyway `V3__social_interactions_and_chat.sql`: tạo 6 bảng `post_likes`, `comment_likes`, `friendships` (`user_low_id < user_high_id`), `conversations`, `conversation_participants`, `direct_messages` (bổ sung `media_id UUID NULL REFERENCES post_media(id)` + partial `UNIQUE` index `WHERE media_id IS NOT NULL`, cho phép `body` rỗng/`NULL` kèm `CHECK (NULLIF(BTRIM(body), '') IS NOT NULL OR media_id IS NOT NULL)`, `report_count INT NOT NULL DEFAULT 0`, `priority_score DOUBLE PRECISION NOT NULL DEFAULT 0`, `risk_tier IN ('LOW','REVIEW','HIGH','CRITICAL','UNKNOWN')` và index `(review_status, priority_score DESC, created_at ASC)`).

### 2.2. Backend — Auth, RBAC & Profile
- [ ] `P2-04` `[BE]` **(P0)** Tích hợp Spring Security + JWT (HS256, `BCryptPasswordEncoder`, `JwtAuthenticationFilter`), triển khai `register`, `login`, `logout` (**thu hồi/blacklist JWT trong Cache** tới hết hạn), đổi mật khẩu (`PATCH /api/v1/auth/password`), `me`, cập nhật hồ sơ (`PATCH /users/me`: kiểm duyệt từ cấm/an toàn hồ sơ cho `displayName`/`bio`, và **validate `avatarUrl` theo whitelist bộ Avatar preset an toàn của hệ thống**, không nhận URL ngoài và không gắn vào `post_media`), tìm kiếm người dùng (`GET /api/v1/users/search?q=...`) và xem hồ sơ (`GET /users/{username}`); di chuyển/gộp `domain/UserEntity.java` sang `user/UserEntity.java` theo package-by-feature; cấu hình **Spring Cache + Caffeine** (`CacheConfig`), `RequestIdFilter` (`X-Request-Id` + MDC log), `RateLimitFilter` (`login`/`register`/`upload`/`create`/`reports`), Gzip (`server.compression.enabled=true`) và Spring Boot Actuator. *(Auto-install skill nếu chưa có: `java-springboot` tại `.agents/skills/java-springboot/`)*
- [ ] `P2-05` `[BE]` **(P0)** Cấu hình RBAC (`Guest`, `USER`, `MODERATOR`, `ADMIN`), chặn tài khoản `SUSPENDED`, và viết `DevDataSeeder` tạo sẵn 5 tài khoản mẫu (`admin`, `mod1`, `mod2`, `user1`, `user2`) ở profile `local/dev` (có 2 Moderator để kiểm thử & demo trực đồng thời ở Chặng 5).

### 2.3. Backend — Bài viết, Ảnh, Bình luận, Like, Share
- [ ] `P2-06` `[BE]` **(P0)** Di chuyển/gộp `domain/PostEntity.java` sang `post/PostEntity.java` (xóa package `domain/` cũ của Chặng 1) và triển khai CRUD Bài viết (**100% Publish-First**: tạo/sửa lưu ngay `visibility_status = 'PUBLISHED'`), Feed (`tab=all|friends`, hỗ trợ lọc từ khóa tùy chọn `q`, tránh `N+1` bằng batch query / DTO Projection không kéo cột `JSONB` nặng), ghi nhận lượt xem (`POST /api/v1/posts/{postId}/view` ở Chặng 2 dùng **Caffeine Cache** khử trùng theo `userId`/IP trong `10–15 phút` chống spam F5, tăng nguyên tử `view_count` và trả `viewCount` trong `PostResponse`; việc nối `PriorityScoreService` để tự động tính lại `priority_score` khi tăng lượt xem sẽ hoàn thiện tại `P3-05`), Chia sẻ bài viết (`sharedPostId`) và Thả tim (`POST`/`DELETE /posts/{id}/like`):
  - Gắn `@Cacheable`/`@CacheEvict` (profile cơ bản, `friendIds`/`blockedUserIds`, chi tiết bài công khai) với quy tắc **evict ngay** khi sửa/xóa/ẩn bài.
  - Hỗ trợ `Idempotency-Key` + `request_hash` (`200 OK` + `Idempotency-Replayed: true` hoặc `409 IDEMPOTENCY_CONFLICT`).
  - Lọc hiển thị chặt theo RBAC (kể cả ẩn nội dung bài gốc trên bài share nếu bài gốc đã bị `HELD_FOR_REVIEW`/`HIDDEN`).
- [ ] `P2-07` `[BE]` **(P1)** Triển khai Upload & phục vụ Ảnh (`POST /api/v1/media/upload`, `GET /api/v1/media/{mediaId}`): tách interface `MediaStorageService` (`LocalMediaStorageService`, sẵn sàng chuyển S3/MinIO), chỉ chấp nhận `IMAGE` (`image/jpeg`, `image/png`, `image/webp` ≤ 5MB), kiểm tra magic bytes MIME thực tế, tính `sha256_checksum`, lưu UUID cục bộ, dùng chung cho cả bài viết và tin nhắn 1–1; trả `ETag` (theo `sha256_checksum` + `visibility_status`) + `Cache-Control: private, must-revalidate` (`304 Not Modified`), chạy `OrphanMediaCleanupJob` (`@Scheduled` hằng ngày dọn ảnh mồ côi `post_id IS NULL` chưa gắn DM quá `24h`); bổ sung đầy đủ RBAC tại `GET /api/v1/media/{mediaId}` cho cả nhánh `posts` (theo `posts.visibility_status`) lẫn nhánh `direct_messages` (chỉ 2 thành viên hội thoại khi `PUBLISHED`/`PUBLISHED_FLAGGED`, chặn người nhận khi `HELD_FOR_REVIEW`/`HIDDEN`, Guest/User thứ 3 nhận `403`/`404`, Moderator/Admin chỉ tải khi tin nhắn đã có `Report`/`Appeal`).
- [ ] `P2-08` `[BE]` **(P0)** Triển khai Bình luận đa cấp (`POST/GET/PATCH/DELETE`, `parent_id`, `depth <= 32`, `Idempotency-Key`), Thả tim bình luận (`/comments/{id}/like`) và `GET /api/v1/me/moderation-items` (trả trạng thái kiểm duyệt tất cả **bài viết, bình luận và tin nhắn 1–1 `DIRECT_MESSAGE` của chính người gửi** bị `HELD_FOR_REVIEW`/`HIDDEN`, kèm nội dung/caption tóm tắt và thời gian tạo để người gửi nhận diện và gửi kháng nghị).

### 2.4. Backend — Kết bạn, Chặn & Nhắn tin 1–1
- [ ] `P2-09` `[BE]` **(P1)** Triển khai `FriendshipController`/`Service`: gửi lời mời, chấp nhận, hủy/từ chối, danh sách bạn bè và **Chặn/Bỏ chặn (`BLOCKED`)** (ngăn nhắn tin, kết bạn và bình luận vào bài của người chặn).
- [ ] `P2-10` `[BE]` **(P1)** Triển khai `ChatController`/`Service`: mở hội thoại 1–1 (**Stranger DM Protection:** chỉ cho phép khi 2 người đã là bạn bè `ACCEPTED` và không chặn nhau, trả `403` nếu chưa kết bạn), tải lịch sử tin nhắn, gửi tin nhắn văn bản và/hoặc ảnh (`{ "body", "mediaId" }`, `Idempotency-Key`; kiểm tra `mediaId` thuộc `uploader_id = currentUser` và chưa gắn trùng; trả thêm `media`, `visibilityStatus`, `riskTier`) và đánh dấu đã đọc — tuân thủ `RULE-S07` về quyền riêng tư (không cache nội dung DM).

### 2.5. Frontend — Social Web Hoàn chỉnh
- [ ] `P2-11` `[FE]` **(P0)** Xây dựng `src/lib/api-client.ts`, `endpoints.ts`, `types/*`, `useAuth`, `Navbar`, trang Đăng nhập / Đăng ký.
- [ ] `P2-12` `[FE]` **(P0)** Xây dựng Social Feed (`/` kèm thanh tìm kiếm từ khóa `?q=`), `PostComposer` (text + ảnh + `Idempotency-Key`), `PostCard` (Like, Comment count, Share modal) và trang Chi tiết bài viết (`/posts/[postId]`) kèm `CommentTree` responsive.
- [ ] `P2-13` `[FE]` **(P1)** Xây dựng trang Hồ sơ (`/profile/[username]`, đổi mật khẩu & cập nhật hồ sơ), Kết bạn, Tìm kiếm người dùng (`/users/search`) & Chặn (`/friends`), Nhắn tin 1–1 (`/messages` & `ChatWindow.tsx` chỉ mở chat với bạn bè, hỗ trợ chọn/chụp/gửi ảnh `IMAGE` ≤ 5MB qua `/api/v1/media/upload`) và Nội dung của tôi (`/me/moderation`).

**Tiêu chí nghiệm thu Chặng 2:**
- Đăng ký/đăng nhập, đăng bài/ảnh (hiển thị ngay `PUBLISHED` theo Publish-First), ghi nhận lượt xem (`POST /posts/{id}/view` không tăng khi F5 liên tục trong 10–15 phút), thả tim, chia sẻ, bình luận nhiều cấp, kết bạn/chặn và nhắn tin 1–1 hoạt động thông suốt.
- Guest/User khác không thể đọc bài ở trạng thái `HELD_FOR_REVIEW`/`HIDDEN`/`DELETED_BY_AUTHOR` (kể cả qua bài share hoặc link ảnh).
- Gửi trùng `Idempotency-Key` không tạo trùng bài/bình luận/tin nhắn.

---

## Chặng 3 — Async Moderation Worker, Policy Engine (`v1.0` — 5 mức) & Realtime SSE

> **Mục tiêu:** Mọi bài viết (kể cả có ảnh, bài chia sẻ), bình luận và tin nhắn bị báo cáo đều hiển thị tức thì (100% Publish-First), được kiểm duyệt bất đồng bộ an toàn, tính điểm ưu tiên theo tác động (`priority_score`) và cập nhật trạng thái gần thời gian thực.

- [ ] `P3-01` `[BE]` **(P0)** Bảo đảm tạo/sửa `Post` và `Comment` lưu ngay `visibility_status = 'PUBLISHED'` (100% Publish-First, không treo ở `PENDING_MODERATION`) đồng thời tạo `ModerationJob (QUEUED)` + `AuditLog` trong cùng 1 `@Transactional`.
- [ ] `P3-02` `[BE]` **(P0)** Xây dựng `ContextBuilderService`: gom bài đăng gốc, bình luận cha, `@mention`, cửa sổ tối đa 15 bình luận gần nhất (hoặc 10 tin nhắn gần nhất nếu là `DIRECT_MESSAGE` bị báo cáo) và danh sách ảnh `post_media`.
- [ ] `P3-03` `[BE]` **(P0)** Xây dựng `ModerationWorker`:
  - Lấy job bằng `FOR UPDATE SKIP LOCKED`, quản lý `claim_token`, `lease_until` và tác vụ thu hồi job bị kẹt quá lease.
  - Gọi `AiModerationClient` ngoài DB transaction (HTTP Keep-Alive Pool, truyền `X-Request-Id`, connect timeout `3s`, read timeout `15s–60s`; cấu hình HikariCP để Worker không chiếm hết connection DB của API người dùng).
  - Retry backoff (`5s → 15s → 30s`, tối đa 3 lần); hết lượt chuyển `FAILED_PERMANENTLY`, **giữ nguyên `PUBLISHED` (không ẩn oan)**, đặt `risk_tier = UNKNOWN`, `review_status = QUEUED` và tính lại `priority_score`.
- [ ] `P3-04` `[BE]` **(P0)** Triển khai **Stale Revision & Human Decision Guard**: lệch `content_revision` hoặc `expected_decision_version` → đánh dấu `outcome = STALE_IGNORED`, tuyệt đối không ghi đè.
- [ ] `P3-05` `[BE]` **(P0)** Xây dựng `PolicyEngine` (`policy_version = "v1.0"`, 5 mức `risk_tier`) và **`PriorityScoreService`** tại `moderation/policy/`:
  - `LOW` (`< 0.35`) → giữ `PUBLISHED`, `NOT_REQUIRED`; `REVIEW` (`0.35–0.70` / mâu thuẫn ngữ cảnh / OCR) → giữ `PUBLISHED`, `QUEUED`; `HIGH` văn bản/OCR (`0.70–0.90` / repeated harassment) → chuyển `PUBLISHED_FLAGGED`, `QUEUED`; **`HIGH` ảnh Visual Safety (`0.70 <= visual_nsfw/visual_violence < 0.85`)** → **tạm ẩn ngay khỏi Feed (`HELD_FOR_REVIEW`, không làm mờ cho trẻ bấm xem) + `QUEUED` + SSE gỡ khỏi UI** để Moderator quyết định xóa (`HIDE`) hay khôi phục (`APPROVE`); **`CRITICAL` văn bản (`toxicity_score >= 0.90`)** → rút tạm `HELD_FOR_REVIEW` + `QUEUED` + SSE gỡ khỏi UI; **`CRITICAL` ảnh Visual Safety (`visual_nsfw >= 0.85` hoặc `visual_violence >= 0.85`)** → **tự động xóa mềm ngay (`HIDDEN`, `NOT_REQUIRED`)** + SSE gỡ khỏi UI + evict cache (không bắt Mod duyệt lại, chỉ lưu bằng chứng kín cho `audit_logs` & `Appeal` nếu AI nhầm); `UNKNOWN` → giữ `PUBLISHED`, `QUEUED`.
  - Tính `priority_score = W_tier + (25 * report_count) + (10 * log2(view_count + 1)) + min(age_minutes * 0.2, 20)` (`W_tier`: `CRITICAL=75`, `APPEALED=70`, `HIGH=60`, `REVIEW=25`, `UNKNOWN=15`; `comments` kế thừa `posts.view_count`; `direct_messages` dùng `view_count = 0`), nối `PriorityScoreService` vào `POST /api/v1/posts/{postId}/view` (từ `P2-06`) để tự động tính lại `priority_score` khi `view_count` tăng, và chống "đóng băng" `age_minutes` bằng 1 job `@Scheduled` nhẹ mỗi `5 phút` cập nhật lại các mục `QUEUED`/`APPEALED` *(hoặc cộng trực tiếp `LEAST(EXTRACT(EPOCH FROM (NOW() - created_at)) / 60 * 0.2, 20)` trong truy vấn sắp xếp hàng chờ)*; lưu `ai_analyses` & `audit_logs`.
- [ ] `P3-06` `[BE]` **(P0)** Triển khai kênh Realtime SSE với **One-time SSE Ticket** (`POST /api/v1/events/ticket`, `GET /api/v1/events/stream?ticket=...`) phát các sự kiện `moderation.updated`, `queue.item_updated`, `dm.message_received`.
- [ ] `P3-07` `[FE]` **(P1)** Tích hợp `useSseEvents` cập nhật realtime badge trạng thái trên Feed / `/me/moderation` (gỡ bài ngay khỏi Feed công khai nếu Policy `CRITICAL` rút sang `HELD_FOR_REVIEW`) và nhận tin nhắn chat mới không cần tải lại trang.

**Tiêu chí nghiệm thu Chặng 3:**
- Tắt `ai-service` → đăng bài vẫn hiển thị ngay (`PUBLISHED`, < 300ms), job tự retry rồi chuyển `FAILED_PERMANENTLY` / `UNKNOWN` (vẫn giữ `PUBLISHED`, không ẩn oan) và vào hàng chờ Moderator với `priority_score` tính đúng.
- Sửa bài trong lúc AI đang chạy → kết quả revision cũ bị `STALE_IGNORED`.
- Bật `ai-service` → bài `LOW` giữ `PUBLISHED`, bài `HIGH` chuyển `PUBLISHED_FLAGGED`, bài `CRITICAL` tự rút tạm sang `HELD_FOR_REVIEW` và gỡ khỏi Feed công khai realtime qua SSE `moderation.updated`.

---

## Chặng 4 — AI Nhận diện Văn bản tiếng Việt, Từ cấm/Tiếng lóng & Chuỗi Hội thoại

> **Mục tiêu:** Huấn luyện, đối chứng khoa học các mô hình NLP tiếng Việt và tích hợp đầy đủ phân tích ngữ cảnh, xác định đối tượng (`target`) và phát hiện bắt nạt lặp lại trên chuỗi bình luận kéo dài.

### 4.1. Chuẩn bị Dữ liệu & Huấn luyện Mô hình Văn bản
- [ ] `P4-01` `[ML]` **(P0)** Thu thập và chuẩn hóa tập dữ liệu văn bản độc hại mạng xã hội tiếng Việt (ViHSD + mẫu bổ sung tiếng lóng/teencode/mỉa mai); xây dựng `normalizer.py` và từ điển `lexicons/vi_toxic_lexicon_v1.json` (từ cấm, chửi thề, biến thể lách luật).
- [ ] `P4-02` `[ML]` **(P0)** Viết `preprocess_dataset.py` chia `train / val / test` chống data leakage (seed `42`, ghi rõ mapping nhãn `CLEAN` / `TOXIC`).
- [ ] `P4-03` `[ML]` **(P0)** Huấn luyện & đánh giá **Baseline** `TF-IDF + Logistic Regression / Linear SVM` (`train_baseline.py`).
- [ ] `P4-04` `[ML]` **(P0)** Fine-tune **Mô hình chính `ViSoBERT` (`uitnlp/visobert`)** và **Mô hình đối chứng `PhoBERT` (`vinai/phobert-base-v2`)** (`train_transformer.py`).
- [ ] `P4-05` `[ML]` **(P0)** Chạy `tune_threshold.py`, `evaluate_models.py`, `benchmark_latency.py` và `error_analysis.py` (phân tích nhóm lỗi teencode, mỉa mai, trích dẫn, phủ định); xuất báo cáo vào `docs/09-ml-evaluation-report.md`.

### 4.2. Tích hợp Suy luận, Ngữ cảnh kéo dài, Target & Repeated Harassment
- [ ] `P4-06` `[AI]` **(P0)** Tái cấu trúc `ai-service/app/` theo [docs/06-project-structure.md](06-project-structure.md); nạp model 1 lần trong `lifespan`, dùng `torch.inference_mode()`, hỗ trợ dedup/cache kết quả theo `(normalized_text_hash, model_version, lexicon_version)`, ghi log kèm `X-Request-Id`, hỗ trợ chuyển `AI_ENGINE_MODE` (`rule_baseline` / `tfidf_svm` / `visobert`), triển khai `POST /api/v1/moderate/text`. *(Auto-install skill nếu chưa có: `fastapi` tại `.agents/skills/fastapi/`)*
- [ ] `P4-07` `[AI]` **(P0)** Xây dựng `target_resolver.py` (`platform_mention` → `reply_parent_author` → `context_inferred` → `undetermined`/`UNKNOWN`) và `context_analyzer.py` (nhận diện trích dẫn, can ngăn, xin lỗi và cờ nghi ngờ mỉa mai/mâu thuẫn ngữ cảnh để chuyển kiểm duyệt viên người Việt).
- [ ] `P4-08` `[AI]` **(P0)** Xây dựng `harassment_detector.py`: quét chuỗi bình luận kéo dài theo cặp `(actor -> target)` và công kích tập thể nhiều người vào 1 mục tiêu, trả `suspected_repeated_harassment` + `evidence_comment_ids`.
- [ ] `P4-09` `[DB]` **(P0)** Viết Flyway `V4__harassment_events.sql` tạo bảng `attack_events` và các index truy vấn lịch sử cặp `(post_id, actor_user_id, target_user_id, event_timestamp)`.
- [ ] `P4-10` `[BE]` **(P0)** Cập nhật `ModerationWorker` & `PolicyEngine` lưu `attack_events` từ kết quả AI và tổng hợp lịch sử tấn công lặp lại nhiều lần trong DB để nâng mức cảnh báo `HIGH`.

**Tiêu chí nghiệm thu Chặng 4:**
- Có bảng so sánh thực nghiệm đầy đủ `TF-IDF+SVM` vs `PhoBERT` vs `ViSoBERT` trên cùng tập test (Precision, Recall, Macro-F1, Latency) và phân tích lỗi tiếng lóng/mỉa mai.
- Chuỗi bình luận công kích lặp lại cùng 1 nạn nhân sinh ra `attack_events` có `is_repeated_part = true` + `evidence_comment_ids`.

---

## Chặng 5 — Vận hành Kiểm duyệt viên người Việt 24/7, Report, Appeal & Admin

> **Mục tiêu:** Hoàn thiện bàn làm việc cho đội ngũ kiểm duyệt viên người Việt xử lý các ca khó (mỉa mai, tiếng lóng, ảnh meme OCR, chuỗi bình luận kéo dài, tin nhắn bị báo cáo) kèm hệ thống Báo cáo, Kháng nghị và Quản trị.

- [ ] `P5-01` `[BE]` **(P0)** Triển khai `POST /api/v1/reports` (hỗ trợ `POST`, `COMMENT`, `DIRECT_MESSAGE`; chống báo cáo trùng; áp dụng Rate Limiting & kiểm tra tuổi tài khoản tối thiểu chống **Report Bombing**; tăng `report_count`, tính lại `priority_score` qua `PriorityScoreService`, tự đẩy `QUEUED`; `>= 3` báo cáo hợp lệ trên bài công khai tự rút tạm sang `HELD_FOR_REVIEW` và evict cache bài/feed ngay; báo cáo DM kích hoạt `ModerationJob` kèm 10 tin nhắn ngữ cảnh).
- [ ] `P5-02` `[BE]` **(P0)** Triển khai `POST /api/v1/appeals` (gắn `appealed_decision_version = current decision_version`, hỗ trợ cả các ca bị Policy Engine tự ẩn `HELD_FOR_REVIEW`/`HIDDEN` với `decision_version = 1` mà chưa có bản ghi `moderation_decisions`, tính lại `priority_score` với trọng số `APPEALED = 70`), `GET /api/v1/moderation/appeals` và `POST /api/v1/moderation/appeals/{appealId}/resolve` (`UPHELD` khôi phục `PUBLISHED` hoặc `REJECTED`, bắt buộc `resolutionReason`, ghi `audit_logs`).
- [ ] `P5-03` `[BE]` **(P0)** Triển khai Hàng chờ Kiểm duyệt 24/7 theo tác động (`priority_score`):
  - `GET /api/v1/moderation/queue` (sắp xếp thống nhất **`ORDER BY priority_score DESC, created_at ASC`**; trả thêm `priorityScore`, `viewCount`, `reportCount`; hỗ trợ lọc `riskTier=CRITICAL|HIGH|REVIEW|UNKNOWN` và `assignedToMe=true` cho tab *"Được giao cho tôi"*).
  - `POST /api/v1/moderation/queue/next` (kéo ngay 1 mục có `priority_score` cao nhất kế tiếp vào hàng chờ cá nhân bằng `FOR UPDATE SKIP LOCKED`, không gặp `409 CLAIM_CONFLICT`).
  - `GET /api/v1/moderation/{entityType}/{entityId}` (trả toàn văn + **toàn bộ chuỗi bình luận/hội thoại kéo dài** + ảnh/OCR + `aiAnalyses` + `attackEvents` + `reports` + `auditLogs`).
  - `POST`/`DELETE /claim` (`review_claims` lease 10 phút, trả `409 CLAIM_CONFLICT` khi đụng độ — giữ nguyên cho ca đặc biệt).
  - `POST /decision` (bắt buộc `reason`, lưu `humanLabel` tách biệt `aiLabel` gồm cả `NSFW_SEXUAL`/`VIOLENCE_GORE`, lưu `edgeCaseTags`: 8 thẻ chuẩn `sarcasm`, `slang_teencode`, `long_thread_context`, `coordinated_harassment`, `quote_or_defense`, `ocr_meme`, `visual_safety_borderline`, `false_positive_ai`).
  - `GET /api/v1/moderation/queue/stats` (số tồn đọng, tỷ lệ lỗi AI, tuổi mục chờ lâu nhất và **danh sách Moderator đang `ON_DUTY` kèm số `review_claims` đang giữ**).
- [ ] `P5-08` `[DB]` `[BE]` **(P0)** Triển khai **Trạng thái Đang trực (`ON_DUTY`/`OFF_DUTY`) 3 lớp & Tự động Chia bài (`ModerationAutoAssignService`)**:
  - Viết Flyway `V5__moderator_duty_status.sql` (không sửa `V1`–`V4`, không tạo bảng mới — giữ nguyên **18 bảng**): `ALTER TABLE users` thêm `is_on_duty BOOLEAN NOT NULL DEFAULT FALSE`, `duty_updated_at TIMESTAMPTZ` và partial index `(is_on_duty, duty_updated_at) WHERE role = 'MODERATOR' AND status = 'ACTIVE'`.
  - Triển khai `PATCH /api/v1/moderation/me/duty` (`{ "onDuty": true | false }`): bật để nhận chia bài tự động; tắt lập tức xóa toàn bộ `review_claims` chưa hoàn thành, khôi phục `previous_review_status` và chạy chia lại cho Moderator khác đang trực.
  - Bảo vệ tự động Lớp 2: tự đặt `is_on_duty = false` + nhả toàn bộ `review_claims` khi gọi `POST /api/v1/auth/logout` hoặc khi kết nối SSE của Moderator ngắt quá `2–3 phút` không nối lại; giữ cơ chế hết hạn `lease_until = +10 phút`.
  - Xây dựng `ModerationAutoAssignService` (`@Scheduled` mỗi `10–15 giây` + kích hoạt ngay khi có mục mới vào `QUEUED`/`APPEALED` hoặc Moderator bật `ON_DUTY`, giới hạn `maxConcurrentClaims` mặc định `3` từ properties): chọn Moderator `ACTIVE` + `is_on_duty = true` theo **Least-Loaded / Round-Robin**, khóa mục có **`priority_score` cao nhất (`ORDER BY priority_score DESC, created_at ASC`)** bằng `FOR UPDATE SKIP LOCKED`, ghi `review_claims` (`UNDER_REVIEW`) và bắn SSE **`queue.item_assigned`** tới đích danh Moderator được giao.
- [ ] `P5-04` `[BE]` **(P1)** Triển khai `AdminController`/`Service`: `/api/v1/admin/users` (kèm trạng thái `onDuty` & số mục đang giữ), cấp/thu hồi `MODERATOR`, khóa/mở tài khoản có lý do + `audit_logs`, **`PATCH /api/v1/admin/users/{userId}/duty`** (tắt cưỡng bức trạng thái trực bắt buộc `reason`, ghi `audit_logs` & nhả ngay toàn bộ `review_claims`; tự động tắt trực & nhả `review_claims` khi `SUSPENDED` hoặc thu hồi vai trò `MODERATOR`), xem/cập nhật cấu hình `policy_version`, tra cứu `audit-logs`.
- [ ] `P5-05` `[FE]` **(P0)** Xây dựng `ReportModal` (trên bài viết, bình luận và tin nhắn chat) và `AppealModal` (trên `/me/moderation`).
- [ ] `P5-06` `[FE]` **(P0)** Xây dựng **Bàn làm việc Kiểm duyệt viên 24/7** (`/moderation/layout.tsx`, `/moderation/queue`, `/moderation/items/[entityType]/[id]`, `/moderation/appeals`):
  - Nút gạt **Đang trực / Nghỉ trực** (`DutyToggle.tsx`) trên layout Moderator, tab/bộ lọc **"Được giao cho tôi"** cập nhật realtime qua SSE `queue.item_assigned`, nút **"Nhận mục tiếp theo"** (`POST /api/v1/moderation/queue/next`), bộ lọc `riskTier` (`CRITICAL`, `HIGH`, `REVIEW`, `UNKNOWN`)/trạng thái/loại nội dung + hiển thị `priorityScore`, `viewCount`, `reportCount`, thời gian chờ SLA và người đang Claim.
  - Màn hình thẩm định toàn cảnh: chuỗi hội thoại kéo dài được highlight bằng chứng `evidence_comment_ids`, `AiEvidencePanel`, `MediaEvidenceViewer` (làm mờ mặc định ảnh bị gắn cờ NSFW/bạo lực), chọn `humanLabel`, tick nhanh 8 thẻ `edgeCaseTags`, ô nhập lý do bắt buộc và `AuditTimeline`.
- [ ] `P5-07` `[FE]` **(P1)** Xây dựng màn hình **Admin** (`/admin/users`, `/admin/system`) quản lý phân quyền, giám sát danh sách Moderator đang `ON_DUTY` (kèm số mục đang giữ) + nút tắt trực cưỡng bức có lý do, giám sát SLA/Queue Stats và cấu hình `policy_version`.

**Tiêu chí nghiệm thu Chặng 5:**
- Hàng chờ (`queue`, `queue/next`, `ModerationAutoAssignService`) sắp xếp chính xác theo **`ORDER BY priority_score DESC, created_at ASC`**: bài có nhiều báo cáo / lượt xem lớn hoặc mức `CRITICAL` luôn nổi lên đầu hàng chờ; bình luận kế thừa `posts.view_count` của bài viết cha.
- Hai Moderator (`mod1`, `mod2`) cùng bật `ON_DUTY` → khi có nhiều bài vào `QUEUED`/`APPEALED`, `ModerationAutoAssignService` tự động chia đều theo `priority_score DESC` (Least-Loaded/Round-Robin, không vượt `maxConcurrentClaims = 3`), mỗi người nhận thông báo realtime qua SSE `queue.item_assigned` và không bao giờ trùng mục.
- Khi 1 Moderator tắt `OFF_DUTY`, đăng xuất (`logout`), bị ngắt SSE quá `2–3 phút`, hoặc bị Admin tắt trực cưỡng bức (`PATCH /admin/users/{id}/duty`, kèm `reason` & `audit_logs`) → toàn bộ `review_claims` chưa hoàn thành được giải phóng ngay, khôi phục `previous_review_status` và tự chia lại cho Moderator đang trực còn lại; khi không có ai `ON_DUTY`, bài nằm an toàn ở `QUEUED`/`APPEALED`.
- Bấm *"Nhận mục tiếp theo"* (`POST /api/v1/moderation/queue/next`) kéo ngay mục ưu tiên cao nhất mà không gặp `409 CLAIM_CONFLICT`; hai Moderator cùng bấm Claim thủ công 1 mục → người thứ hai nhận `409 CLAIM_CONFLICT`.
- Moderator ẩn bài/bình luận có chọn `edgeCaseTags` + `reason` → biến mất khỏi Feed ngay lập tức, ghi đủ `moderation_decisions` & `audit_logs`.
- Báo cáo tin nhắn DM quấy rối → tin nhắn kèm 10 tin ngữ cảnh xuất hiện trên hàng chờ Moderator (nhưng tin nhắn bình thường không báo cáo tuyệt đối không lộ).
- Kháng nghị được chấp nhận (`UPHELD`) → khôi phục `PUBLISHED` và cập nhật realtime cho tác giả.

---

## Chặng 6 — AI Hình ảnh Đa tín hiệu (OCR chữ trên ảnh, Visual Safety NSFW/Bạo lực & Caption)

> **Mục tiêu:** Phát hiện đồng thời (1) từ cấm, chửi thề và xúc phạm ẩn trong chữ trên ảnh, meme, ảnh chụp màn hình bằng OCR tiếng Việt (`PaddleOCR` / `VietOCR`) và (2) hình ảnh vi phạm tiêu chuẩn cộng đồng gồm **khiêu dâm (NSFW)** và **bạo lực/máu me/vũ khí (Violence/Gore)** bằng mô hình pretrained (`CLIP`/`SigLIP` zero-shot hoặc kết hợp `Falconsai/nsfw_image_detection`/`NudeNet`, không cần tự train), rồi hợp nhất với caption bài viết.

- [ ] `P6-01` `[AI]` **(P0)** Xây dựng `ocr_extractor.py` (`PaddleOCR` / `VietOCR`) trích xuất `ocr_text` + tọa độ `ocr_boxes_json` từ ảnh/meme/ảnh chụp màn hình; bắt buộc **tự động chuẩn hóa hướng ảnh theo EXIF orientation** trước khi OCR (tránh ảnh điện thoại xoay góc sinh ký tự rác) và hỗ trợ cờ cấu hình **`ENABLE_OCR`** (tương tự `ENABLE_VISUAL_SAFETY`) cho môi trường CPU/CI tài nguyên thấp.
- [ ] `P6-02` `[AI]` **(P0)** Xây dựng `visual_safety.py` dùng mô hình pretrained (`CLIP`/`SigLIP` zero-shot hoặc kết hợp `Falconsai/nsfw_image_detection`/`NudeNet`, có cờ `ENABLE_VISUAL_SAFETY` cho môi trường CPU/test) trả `nsfw_score`, `violence_score`, `labels` (`nsfw_detected`, `violence_detected`, `visual_safety_borderline`) và `model_version`; bổ sung nhóm prompt đối chứng mang tính giáo dục/an toàn (sách giáo khoa Lịch sử có vũ khí cổ, hiện vật bảo tàng, sơ đồ giải phẫu Sinh học/y tế như `"history textbook illustration ancient sword"`, `"museum artifact historical weapon"`, `"biology anatomy diagram textbook"`, `"medical chart human body educational"`) vào prompt của `CLIP`/`SigLIP` để phân biệt với ảnh bạo lực/khiêu dâm thực tế và hạn chế bắt nhầm (`false_positive_ai`).
- [ ] `P6-03` `[AI]` **(P0)** Xây dựng `multimodal_fusion.py` và endpoint `POST /api/v1/moderate/multimodal`: chạy **song song** OCR và Visual Safety, hỗ trợ **dedup/cache theo `(sha256_checksum, model_version)`** cho ảnh trùng lặp, kết hợp `caption_or_text`, `ocr`, `visual_nsfw` và `visual_violence` vào `source_scores` & `extracted_media`; gắn `NEEDS_REVIEW` khi các nhánh mâu thuẫn, OCR độ tin cậy thấp hoặc ảnh thuộc vùng xám NSFW/bạo lực — đặc biệt khi `visual_safety` nằm ở vùng xám nhưng `caption_or_text` hoặc `ocr_text` mang ngữ cảnh học thuật/giáo dục (không độc hại) thì gắn cờ `visual_safety_borderline` kèm `suggested_action = NEEDS_REVIEW` để Policy Engine đẩy vào hàng chờ Kiểm duyệt viên xác nhận (`QUEUED` / tạm ẩn `HELD_FOR_REVIEW` nếu ở ngưỡng `HIGH`, giữ nguyên ngưỡng bảo vệ trẻ em và không làm mờ cho trẻ bấm xem).
- [ ] `P6-04` `[BE]` **(P0)** Cập nhật `ModerationWorker` gọi `/api/v1/moderate/multimodal` cho cả:
  - Bài viết có ảnh `post_media`: lưu `ocr_text`, `ocr_boxes_json`, `visual_safety_json` vào `post_media`, áp dụng Policy `v1.0` 5 mức + `PriorityScoreService` (`0.35–0.70` → `REVIEW` giữ `PUBLISHED` + `QUEUED`; **`0.70–0.85` ảnh Visual Safety → `HIGH` tạm ẩn ngay `HELD_FOR_REVIEW` + `QUEUED` + SSE gỡ khỏi Feed (không làm mờ cho trẻ bấm xem)** để Moderator quyết định xóa `HIDE` hoặc khôi phục `APPROVE`; **`visual_nsfw >= 0.85` hoặc `visual_violence >= 0.85` → `CRITICAL` tự động xóa mềm ngay `HIDDEN` + `NOT_REQUIRED` + SSE gỡ khỏi Feed + evict cache**, chỉ giữ bằng chứng kín cho `audit_logs` & `Appeal` nếu AI nhận nhầm).
  - **Tin nhắn DM có `media_id` (Zero-Human-Eyes Shield):** tự động tạo `ModerationJob` (`entity_type = 'DIRECT_MESSAGE'`) gọi `/api/v1/moderate/multimodal`; áp dụng Policy bảo vệ tự động (**không làm mờ cho trẻ bấm xem**: `LOW`/`REVIEW`/`UNKNOWN` giữ `PUBLISHED`; **`HIGH` → tạm ẩn ngay `HELD_FOR_REVIEW`**; **`CRITICAL` → tự động xóa mềm ngay `HIDDEN`**), **luôn giữ `review_status = NOT_REQUIRED`** (tuyệt đối không tự đẩy lên hàng chờ Moderator khi chưa có `Report`/`Appeal`), và phát SSE `moderation.updated` tới **cả 2 thành viên hội thoại**.
- [ ] `P6-05` `[FE]` **(P1)** Xây dựng `MediaEvidenceViewer` (hiển thị ảnh kèm lớp phủ khung chữ OCR `ocr_boxes_json`, tô sáng đoạn chữ OCR vi phạm, điểm `visual_nsfw`/`visual_violence`, và **làm mờ mặc định (blur + nút "Nhấn để xem ảnh nhạy cảm") chỉ dành cho UI Moderator**) **và** cập nhật `ChatWindow.tsx` & Feed (khi ảnh chuyển sang `HELD_FOR_REVIEW`/`HIDDEN`, hiển thị **thẻ thông báo giữ chỗ (placeholder)** thay cho ảnh — tuyệt đối không hiển thị ảnh gốc, không làm mờ cho trẻ bấm xem, tránh hiểu lầm gửi lỗi:
  - *Phía người gửi (chủ bài/tin nhắn):* thẻ trạng thái rõ ràng (*"Ảnh đã được gửi và đang tạm giữ kiểm tra an toàn"* khi `HELD_FOR_REVIEW`, hoặc *"Ảnh đã bị ẩn do vi phạm tiêu chuẩn an toàn"* khi `HIDDEN`) kèm nút **Gửi kháng nghị** trực tiếp.
  - *Phía người nhận/người xem:* thẻ *"Hình ảnh tạm thời bị ẩn để đảm bảo an toàn"* kèm nút **Báo cáo / Chặn** nhanh (trong chat), đồng thời Backend vẫn chặn tải ảnh gốc `403`/`404`).

**Tiêu chí nghiệm thu Chặng 6:**
- Đăng bài có caption sạch nhưng ảnh meme/ảnh chụp màn hình chứa chữ xúc phạm tiếng Việt → bài hiển thị ngay (`PUBLISHED`, Publish-First), OCR trích xuất đúng `ocr_text` + `ocr_boxes_json`, AI phát hiện điểm độc hại ở nguồn `ocr`, cập nhật `risk_tier` (`REVIEW`/`HIGH`/`CRITICAL`) và hiển thị khung chữ OCR tô sáng cho Moderator thẩm định.
- Đăng bài có ảnh bị nhánh `visual_safety` chấm `CRITICAL` (`visual_nsfw >= 0.85` hoặc `visual_violence >= 0.85`) → Policy Engine **tự động xóa mềm ngay sang `HIDDEN` + `NOT_REQUIRED`** (gỡ khỏi Feed công khai qua SSE `moderation.updated`, chặn tải ảnh `403/404`, **không** đẩy vào hàng chờ bắt Mod duyệt lại; chỉ mở cho Mod trên `MediaEvidenceViewer` với lớp làm mờ mặc định khi tác giả gửi `Appeal`); ảnh mức `HIGH` (`0.70–0.85`) **tạm ẩn ngay khỏi Feed (`HELD_FOR_REVIEW`, không làm mờ cho trẻ bấm xem)** và đẩy lên hàng chờ `QUEUED` để Moderator quyết định Xóa (`HIDE`) hay Khôi phục (`APPROVE`); ảnh mức `REVIEW` (`0.35–0.70`) giữ `PUBLISHED` + `QUEUED`.
- Gửi ảnh trong tin nhắn 1–1 (`direct_messages.media_id`) bị AI chấm `HIGH` hoặc `CRITICAL` → giao diện chat 2 bên tự động **tạm ẩn ngay (`HELD_FOR_REVIEW` ở mức `HIGH`)** hoặc **tự động xóa mềm (`HIDDEN` ở mức `CRITICAL`)** qua SSE `moderation.updated` (**không làm mờ để trẻ bấm xem**, chặn người nhận tải lại ảnh), nhưng tin nhắn **giữ `review_status = NOT_REQUIRED` và tuyệt đối không xuất hiện trên Hàng chờ Moderator**; chỉ khi người nhận bấm **Báo cáo** hoặc người gửi bấm **Kháng nghị** thì mới vào hàng chờ Moderator kèm 10 tin ngữ cảnh (`RULE-S07`).
- Khi caption và OCR mâu thuẫn, ảnh mờ/độ tin cậy OCR thấp hoặc ảnh thuộc vùng xám (`0.35–0.70`) → giữ `PUBLISHED` (không ẩn oan) và đẩy `QUEUED` để kiểm duyệt viên người Việt quyết định.

---

## Chặng 7 — Ứng dụng Di động Android (React Native / Expo)

> **Mục tiêu:** Xây dựng ứng dụng di động Android (`mobile/`) ngang hàng với Web Next.js, kết nối chung vào **Spring Boot Social API (`:8080`)**, chuyên trải nghiệm mạng xã hội cho người dùng cuối (`USER` role — không xây Moderator/Admin Dashboard trên Android).

- [ ] `P7-01` `[MOB]` **(P0)** Khởi tạo dự án **Expo + Expo Router + TypeScript (`strict: true`) + NativeWind** tại `mobile/`, cấu hình `EXPO_PUBLIC_API_BASE_URL` (`10.0.2.2:8080` cho Emulator / `<LAN_IP>:8080` cho máy thật), xây dựng `api-client.ts`, `endpoints.ts`, `types/*` khớp 100% `docs/api-contracts.md`, lưu JWT an toàn qua `expo-secure-store` (`storage.ts`) và bộ `StatusBadge` 6 màu đồng bộ. *(Auto-install skill nếu chưa có: `expo` tại `.agents/skills/expo/` & `react-native-skills` tại `.agents/skills/react-native-skills/`)*
- [ ] `P7-02` `[MOB]` **(P0)** Xây dựng luồng Auth (Đăng nhập / Đăng ký / Đăng xuất), Hồ sơ cá nhân (`(tabs)/profile.tsx`, `profile/[username].tsx`) và Social Feed (`(tabs)/index.tsx` hỗ trợ tab `Tất cả` / `Bạn bè`).
- [ ] `P7-03` `[MOB]` **(P0)** Xây dựng Đăng bài (văn bản + chọn/chụp ảnh qua `expo-image-picker` ≤ `5MB` + `Idempotency-Key`), Chi tiết bài viết (`posts/[postId].tsx`), Bình luận đa cấp (`depth <= 32`), Thả tim bài viết/bình luận & Chia sẻ bài viết.
- [ ] `P7-04` `[MOB]` **(P1)** Xây dựng Kết bạn & Chặn (`(tabs)/friends.tsx`), Nhắn tin riêng tư 1–1 (`(tabs)/messages.tsx`, `chat/[conversationId].tsx` chỉ mở chat với bạn bè `ACCEPTED`, hỗ trợ chọn/chụp ảnh qua `expo-image-picker` ≤ `5MB` dùng `/api/v1/media/upload` kèm nút Báo cáo/Chặn nhanh) và kết nối SSE foreground (`useSseEvents.ts` dùng `/api/v1/events/ticket`) cập nhật realtime tin nhắn, trạng thái kiểm duyệt và tự động thay ảnh bằng **thẻ thông báo giữ chỗ (placeholder)** khi tạm ẩn (`HELD_FOR_REVIEW` mức `HIGH`) hoặc tự xóa mềm (`HIDDEN` mức `CRITICAL`) — không hiển thị ảnh gốc, không làm mờ cho trẻ bấm xem: phía người gửi hiện thẻ trạng thái (*"Ảnh đã được gửi và đang tạm giữ kiểm tra an toàn"* / *"Ảnh đã bị ẩn do vi phạm tiêu chuẩn an toàn"*) kèm nút **Gửi kháng nghị** trực tiếp; phía người nhận hiện thẻ *"Hình ảnh tạm thời bị ẩn để đảm bảo an toàn"* kèm nút **Báo cáo / Chặn** nhanh (Backend chặn tải ảnh gốc `403`/`404`).
- [ ] `P7-05` `[MOB]` **(P1)** Xây dựng màn hình Theo dõi kiểm duyệt cá nhân (`me/moderation.tsx`), gửi Báo cáo (`ReportModal`) và Kháng nghị (`AppealModal`); chạy `npx tsc --noEmit`, `npx expo export --platform android` và kiểm thử end-to-end trên Android Emulator / máy thật.

**Tiêu chí nghiệm thu Chặng 7:**
- Đăng ký/đăng nhập (lưu JWT trong `expo-secure-store`), đăng bài kèm ảnh ≤ `5MB`, bình luận đa cấp, thả tim, chia sẻ, kết bạn/chặn, nhắn tin 1–1, báo cáo và kháng nghị hoạt động thông suốt trên Android Emulator / máy Android thật.
- Cập nhật realtime trạng thái bài viết (`Đã đăng` → `Có cảnh báo` khi `HIGH`, hoặc tự rút `Tạm giữ` khi `CRITICAL` / bị Moderator ẩn) và tin nhắn chat mới khi ứng dụng đang mở (foreground) qua SSE.
- `mobile/` tuyệt đối không gọi trực tiếp Python AI (`:8000`) hay PostgreSQL (`:5432`), không chứa `AI_SERVICE_TOKEN` và không có màn hình Moderator/Admin.

---

## Chặng 8 — Kiểm thử Toàn diện, Đóng gói & Hoàn thiện Báo cáo Đồ án

- [ ] `P8-01` `[BE]` **(P0)** Viết bộ Unit & Integration Tests (JUnit 5 + Testcontainers PostgreSQL + Mock AI): kiểm chứng RBAC leak (kể cả RBAC ảnh DM chặn Guest/User thứ 3 và chặn người nhận khi `HELD_FOR_REVIEW`/`HIDDEN`), **Stranger DM Protection** (người chưa kết bạn nhận `403`), **JWT Revocation** khi logout/đổi mật khẩu, Rate Limiting (`429`) & chống Report Bombing, Cache eviction tức thì khi `CRITICAL`/Moderator ẩn bài, Idempotency, Stale Revision, Human Decision guard, chính sách ảnh Visual Safety (**ảnh `HIGH` tạm ẩn `HELD_FOR_REVIEW` + `QUEUED` chờ Mod xóa/duyệt; ảnh `CRITICAL` tự động xóa mềm `HIDDEN` + `NOT_REQUIRED` không bắt Mod duyệt lại, mở lại qua `Appeal`**), cơ chế **Zero-Human-Eyes** cho ảnh DM (ảnh DM `HIGH` → `HELD_FOR_REVIEW`, `CRITICAL` → `HIDDEN` nhưng **không** lọt vào hàng chờ Moderator khi chưa có `Report`/`Appeal`), sắp xếp hàng chờ theo `priority_score DESC`, cơ chế `ON_DUTY` / Auto-Dispatch, Retry/Timeout, Review Claim 409, DM Privacy, Report/Appeal uniqueness.
- [ ] `P8-02` `[AI]` **(P0)** Viết bộ `pytest`: xác thực token 401, schema contract `/text` & `/multimodal`, fallback `UNKNOWN` target, phát hiện chuỗi lặp lại, test nhánh Image OCR (`ocr_extractor`) và Visual Safety (`visual_safety` + `multimodal_fusion` dùng ảnh minh họa an toàn/mock, không lưu ảnh nhạy cảm thật trong repo).
- [ ] `P8-03` `[FE]` `[MOB]` **(P1)** Kiểm thử E2E toàn luồng đa nền tảng: (1) Web Responsive Desktop/Mobile (đăng bài text + ảnh OCR/Visual Safety với ảnh `HIGH` tạm ẩn chờ Mod xóa và ảnh `CRITICAL` tự xóa mềm ngay, bình luận dài, chat 1–1 văn bản + ảnh Zero-Human-Eyes tự ẩn/xóa mềm không làm mờ cho bấm xem, báo cáo → AI phân tích Text/Image/Context → Moderator duyệt & mở mờ ảnh nhạy cảm trên `MediaEvidenceViewer` → Kháng nghị) và (2) luồng **Android (`mobile/`) ↔ Spring Boot Backend** (gồm gửi ảnh trong chat 1–1 & nhận tạm ẩn/xóa mềm realtime qua SSE foreground) đồng bộ với Web & Moderator Dashboard.
- [ ] `P8-04` `[OPS]` **(P1)** Nâng cấp provider **Spring Cache từ Caffeine sang Redis 7** (bổ sung Redis 7 vào `docker-compose.yml`), viết `Dockerfile` cho `backend`, `ai-service`, `frontend`, tạo **GitHub Actions CI** (`.github/workflows/ci.yml` chạy `mvnw test`, `pytest`, `npm run build`), hoàn thiện `scripts/smoke-test.ps1` và chạy **đo lường hiệu năng Trước/Sau** (`EXPLAIN ANALYZE` các truy vấn nóng, đếm SQL query/request, P95 latency & Cache Hit Ratio từ Spring Boot Actuator).
- [ ] `P8-05` `[DOC]` **(P0)** Hoàn thiện báo cáo thực nghiệm (`docs/09-ml-evaluation-report.md`), tổng hợp tiến độ từ `docs/08-progress-log.md` và hoàn thiện kịch bản demo bảo vệ đồ án (gồm demo Web + Moderator 24/7 + Android App).
