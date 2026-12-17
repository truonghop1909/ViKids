---
description: Quy tắc phát triển, kiến trúc và tiêu chuẩn mã nguồn cho dự án ShieldVI Platform.
---

# AGENTS.md — ShieldVI Platform Rules

Tài liệu này quy định các nguyên tắc bắt buộc khi phát triển, chỉnh sửa mã nguồn hoặc đề xuất kiến trúc trong workspace **ShieldVI Platform** — nền tảng mạng xã hội tiếng Việt (đăng bài, đăng ảnh, thả tim, bình luận đa cấp, chia sẻ, kết bạn/chặn, nhắn tin 1–1) với trọng tâm cốt lõi gồm **3 nhánh AI + Đội ngũ Kiểm duyệt viên con người người Việt 24/7**:
1. **AI nhận diện 3 trọng tâm:** **Văn bản (Text)** (caption bài viết, caption bài chia sẻ, bình luận, tin nhắn bị báo cáo), **Hình ảnh (OCR & Visual Safety)** (chữ tiếng Việt trên ảnh, meme, ảnh chụp màn hình **kèm phát hiện ảnh khiêu dâm/NSFW và ảnh bạo lực/máu me** bằng model pretrained) và **Ngữ cảnh hội thoại (Context & Repeated Harassment)** để dò từ cấm, chửi thề, xúc phạm, hình ảnh vi phạm tiêu chuẩn cộng đồng và hành vi bắt nạt lặp lại.
2. **Đội ngũ Kiểm duyệt viên con người người Việt 24/7:** xử lý các trường hợp AI dễ nhầm hoặc khó đoán ngữ cảnh (mỉa mai, tiếng lóng/teencode, trích dẫn, ảnh vùng xám nghệ thuật/phim/game, cuộc hội thoại kéo dài hoặc cả chuỗi bình luận).

> **Tham chiếu bộ tài liệu gốc trước khi thay đổi nghiệp vụ / schema / API (đồng bộ 100%):**
> - Kiến trúc & AI Text/OCR/Context: `docs/architecture.md`
> - SRS, Use Cases & RBAC: `docs/01-srs-and-use-cases.md`
> - Luồng nghiệp vụ, State Machine, Policy `v1.0` & Quyết định kỹ thuật: `docs/02-business-flows.md`
> - Thiết kế CSDL (18 bảng, Flyway `V1`–`V4`): `docs/03-database-design.md`
> - Giao kèo API chi tiết (JSON, Admin, SSE, Internal AI): `docs/api-contracts.md`
> - Quy tắc kỹ thuật & ML chi tiết: `docs/05-project-rules.md`
> - Cây thư mục chuẩn: `docs/06-project-structure.md`
> - Danh sách Task & Lộ trình 7 chặng: `docs/07-implementation-tasks.md`
> - Nhật ký tiến độ dự án (bắt buộc cập nhật sau mỗi task): `docs/08-progress-log.md`

---

## 1. Kiến trúc 3 tầng & Ranh giới dịch vụ (Bắt buộc)

Hệ thống tách biệt nghiêm ngặt 3 tiến trình và 1 CSDL:

1. **Frontend (`frontend/`, cổng `3000`):** Next.js 15 (App Router) + React 19 + TypeScript + Tailwind CSS.
   - Chỉ giao tiếp với **Spring Boot Social API (`:8080`)**.
   - **CẤM** gọi trực tiếp Python AI Service (`:8000`) hoặc chứa `AI_SERVICE_TOKEN`.
2. **Core Backend (`backend/`, cổng `8080`):** Java 21 + Spring Boot 3.4.5 + Spring Security (JWT) + Spring Data JPA + Flyway.
   - Sở hữu duy nhất PostgreSQL (`:5432`), nghiệp vụ mạng xã hội, Auth/RBAC, Policy Engine (`policy_version`), Moderation Worker, Audit Logs và kênh SSE.
3. **AI Service (`ai-service/`, cổng `8000`):** Python 3.12 + FastAPI + Pydantic v2 (+ PyTorch/Transformers/scikit-learn/OCR).
   - **CẤM** kết nối trực tiếp PostgreSQL.
   - **CẤM** tự động xóa bài, ẩn nội dung hay khóa tài khoản.

---

## 2. Nguyên tắc nghiệp vụ bất biến (Non-Negotiable Invariants)

### 2.1. Advisory-Only AI (Text, Image OCR & Visual Safety, Context)
- Python AI Service luôn trả `decision_authority = "advisory"` kèm `model_version`, `lexicon_version`, `threshold`, `toxicity_score`, `ai_label`, `suggested_action`, `source_scores` (`caption_or_text`, `ocr`, `visual_nsfw`, `visual_violence`), `signals` và `analyzed_at`.
- Một bình luận độc hại đơn lẻ **không đủ** để kết luận bắt nạt trực tuyến; khi thiếu căn cứ về đối tượng (`target`) hoặc tín hiệu mâu thuẫn (mỉa mai, ngữ cảnh dài, OCR lệch caption, độ tin cậy OCR thấp hoặc ảnh vùng xám NSFW/bạo lực), phải trả `UNKNOWN` / `NEEDS_REVIEW` để kiểm duyệt viên người Việt quyết định.
- Quyết định cuối cùng thuộc về **Policy Engine** (`policy_version = "v1.0"`) tại Spring Boot và **Moderator/Admin** (ảnh bị nghi ngờ NSFW/bạo lực luôn được tạm giữ `HELD_FOR_REVIEW` và mặc định làm mờ trên UI Moderator, không tự động xóa vĩnh viễn).

### 2.2. Kiểm soát hiển thị, RBAC & Quyền riêng tư DM
- Mọi kiểm tra xác thực, phân quyền (`USER`, `MODERATOR`, `ADMIN`) và trạng thái chặn (`BLOCKED`) phải thực hiện ở **Spring Boot Backend**.
- Nội dung có `visibility_status` thuộc `PENDING_MODERATION`, `HELD_FOR_REVIEW`, `HIDDEN`, `DELETED_BY_AUTHOR` **tuyệt đối không trả về** cho `Guest` hoặc `User` khác (kể cả qua bài chia sẻ `sharedPost` hay endpoint media `GET /api/v1/media/{mediaId}`).
- **Quyền riêng tư Tin nhắn (DM):** Tin nhắn 1–1 (`direct_messages`) chỉ 2 người tham gia xem được; Moderator chỉ được xem kèm cửa sổ 10 tin ngữ cảnh khi có người tham gia gửi `Report`.

### 2.3. Kiểm duyệt bất đồng bộ & An toàn đồng thời
- API tạo/sửa bài viết (kể cả bài share có caption) hoặc bình luận **không được block chờ AI**. Phải ghi nội dung (`PENDING_MODERATION`) + `moderation_jobs` (`QUEUED`) + `audit_logs` trong **cùng một `@Transactional`**.
- **Chống tạo trùng:** `POST /api/v1/posts`, `POST /api/v1/posts/{id}/comments`, `POST /api/v1/conversations/{id}/messages` hỗ trợ `Idempotency-Key` + `request_hash` (SHA-256). Trùng key + hash trả bản ghi cũ (`200 OK`, header `Idempotency-Replayed: true`); trùng key khác hash trả `409 Conflict`.
- **Chống ghi đè (Stale & Human Protection):** Sửa nội dung tăng `content_revision` và tạo job mới; quyết định Moderator/Admin tăng `decision_version`. Worker tuyệt đối không ghi đè khi revision hoặc `decision_version` đã thay đổi (`STALE_IGNORED`).
- **Hàng đợi Worker:** Lấy job bằng `FOR UPDATE SKIP LOCKED`, cấp `claim_token` + `lease_until`, có timeout (connect `3s`, read `15s–60s`) và retry backoff (`5s → 15s → 30s`, tối đa 3 lần). Hết retry chuyển `FAILED_PERMANENTLY` và đưa vào hàng chờ Moderator (`risk_tier = UNKNOWN`), không làm mất nội dung.
- **Chống duyệt trùng 24/7:** Moderator nhận duyệt phải lấy khóa mềm `review_claims` (`lease_until = +10m`); nếu người khác đang giữ lease còn hạn trả `409 CLAIM_CONFLICT`.

### 2.4. Minh bạch dữ liệu & Truy vết (Auditability)
- `ai_analyses`, `moderation_decisions` và `audit_logs` là bảng **append-only** (không update/delete).
- Tách bạch `ai_analyses.ai_label` với `moderation_decisions.human_label` và `edge_case_tags_json` (`sarcasm`, `slang_teencode`, `long_thread_context`, `coordinated_harassment`, `quote_or_defense`, `ocr_meme`, `visual_safety_borderline`, `false_positive_ai`).
- Mọi thay đổi `visibility_status` phải ghi `audit_logs`. Mọi quyết định của Moderator/Admin và giải quyết Appeal **bắt buộc có `reason` không rỗng**.

---

## 3. Quy tắc bảo mật (Security)

- Kênh nội bộ Spring Boot ↔ Python AI dùng `Authorization: Bearer <AI_SERVICE_TOKEN>` (≥ 32 ký tự, từ env, so sánh `hmac.compare_digest`).
- Mật khẩu băm bằng **BCrypt**, không bao giờ log hoặc trả `password_hash`.
- Kênh Realtime SSE xác thực bằng **short-lived one-time ticket** (`POST /api/v1/events/ticket` → `GET /api/v1/events/stream?ticket=...`), không đặt JWT trên URL.
- Upload ảnh (`POST /api/v1/media/upload`) chỉ chấp nhận `IMAGE` (`image/jpeg`, `image/png`, `image/webp` ≤ 5MB), kiểm tra magic bytes MIME thực tế, tính `sha256_checksum`, lưu bằng tên UUID (không dùng tên file gốc từ client).
- Không commit `.env`, dữ liệu thô, ảnh nhạy cảm/bạo lực thật hoặc trọng số mô hình (`.pt`, `.bin`, `.safetensors`).

---

## 4. Quy ước mã nguồn theo từng tầng

### 4.1. Backend (`backend/` — Java 21 / Spring Boot 3.4.5)
- **Package-by-feature** dưới `com.shieldvi.social.<feature>`: `auth`, `user`, `post`, `comment`, `media`, `friendship`, `chat`, `moderation` (`entity`, `repository`, `worker`, `policy`), `report`, `appeal`, `audit`, `admin`, `realtime`, `health`, `common`, `config`.
- Giữ `spring.jpa.hibernate.ddl-auto=validate` và `spring.jpa.open-in-view=false`. Không sửa `V1__init_schema.sql`; tạo mới `V2__...`, `V3__...`, `V4__...` (nhớ drop & tạo lại `ck_jobs_status` hỗ trợ `FAILED_PERMANENTLY` ở `V2`).
- Dùng Java `record` + Jakarta Validation cho DTO, Constructor Injection, `GlobalExceptionHandler` chuẩn `{ "error", "message", "timestamp" }` và phân trang chuẩn `PageResponse` (`items`, `page` bắt đầu từ `1`, `size`, `totalItems`, `totalPages`, `hasNext`).
- Cây bình luận luôn kiểm tra `parent_id != id`, cùng `post_id`, `depth <= 32`. `friendships` luôn chuẩn hóa `user_low_id < user_high_id`.

### 4.2. AI Service (`ai-service/` — Python 3.12 / FastAPI)
- Cấu hình qua `pydantic-settings` (`app/config.py`), hỗ trợ `AI_ENGINE_MODE` (`rule_baseline` / `tfidf_svm` / `visobert`), tách rõ `app/api/`, `app/schemas/`, `app/pipelines/{text,context,multimodal}/`, `app/services/`.
- Mọi endpoint suy luận (`/api/v1/moderate`, `/api/v1/moderate/text`, `/api/v1/moderate/multimodal`) bắt buộc gắn `verify_internal_token`.
- Tách mã huấn luyện/đánh giá (`training/`, `evaluation/`) khỏi `app/`. Nạp model Transformer/OCR một lần ở `lifespan`.

### 4.3. Frontend (`frontend/` — Next.js 15 / TypeScript / Tailwind CSS)
- Cài và dùng **Tailwind CSS** thống nhất, bật TypeScript `strict: true`, không dùng `any`, định nghĩa interface tại `src/lib/types/` khớp chính xác `docs/api-contracts.md`.
- Tập trung gọi REST API qua `src/lib/api-client.ts` & `src/lib/endpoints.ts` dùng `NEXT_PUBLIC_API_BASE_URL`, tự gắn Bearer token và `Idempotency-Key` (UUID v4); SSE qua `src/hooks/useSseEvents.ts`.
- Giao diện **responsive** tốt trên Desktop & Mobile, tách rõ khu vực người dùng (Feed, Post, Friends, Messages, `/me/moderation`) và khu vực quản trị (`/moderation/*`, `/admin/*`).

---

## 5. Quy trình làm việc, Nhật ký Tiến độ & Tiêu chí Hoàn thành (DoD)

1. **Trước khi code:** Đọc task tương ứng trong `docs/07-implementation-tasks.md` và đối chiếu `docs/02-business-flows.md`, `docs/03-database-design.md`, `docs/api-contracts.md`.
2. **Đặt file đúng vị trí:** Tuân thủ `docs/06-project-structure.md`. Khi thêm module mới, cập nhật lại `docs/06-project-structure.md`.
3. **Kiểm thử bắt buộc trước khi kết thúc task:**
   - Backend: `cd backend` → `.\mvnw.cmd test`
   - AI Service: `cd ai-service` → `pytest`
   - Frontend: `cd frontend` → `npm run build`
4. **Cập nhật trạng thái & Nhật ký Tiến độ (BẮT BUỘC — `RULE-W01`):**
   - Đánh dấu `[x]` vào `docs/07-implementation-tasks.md` chỉ khi đã code xong và kiểm thử xanh.
   - **Bắt buộc ghi thêm 1 mục mới vào đầu phần Lịch sử Cập nhật của `docs/08-progress-log.md`** (ngày giờ, mã task, nội dung đã làm, danh sách file thay đổi, kết quả kiểm thử và bước tiếp theo).
5. **Ngôn ngữ:** Giao diện người dùng và tài liệu dùng **tiếng Việt có dấu rõ ràng**; tên biến, bảng, endpoint, enum dùng **tiếng Anh chuẩn** (`UPPER_SNAKE_CASE` cho enum/status, `snake_case` cho SQL & Python/AI JSON, `camelCase` cho Java & Social API JSON).
