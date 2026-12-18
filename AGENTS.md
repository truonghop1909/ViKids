---
description: Quy tắc phát triển, kiến trúc và tiêu chuẩn mã nguồn cho dự án ViKids Platform — Mạng xã hội an toàn dành cho trẻ em Việt Nam.
---

# AGENTS.md — ViKids Platform Rules

Tài liệu này quy định các nguyên tắc bắt buộc khi phát triển, chỉnh sửa mã nguồn hoặc đề xuất kiến trúc trong workspace **ViKids Platform** — **mạng xã hội an toàn dành cho trẻ em Việt Nam** (đăng bài, đăng ảnh, thả tim, bình luận đa cấp, chia sẻ, kết bạn/chặn, nhắn tin 1–1, **nhóm chat `GROUP` & nhóm cộng đồng `groups` không giới hạn thành viên**), bảo vệ trẻ em khỏi ngôn từ độc hại, bắt nạt mạng lặp lại, hình ảnh/meme chứa chữ phản cảm, nội dung NSFW & bạo lực nhờ trọng tâm cốt lõi gồm **3 nhánh AI + Đội ngũ Kiểm duyệt viên con người người Việt 24/7**:
1. **AI nhận diện 3 trọng tâm:** **Văn bản (Text)** (caption bài viết, caption bài chia sẻ, bình luận, tin nhắn bị báo cáo), **Hình ảnh (OCR & Visual Safety)** (chữ tiếng Việt trên ảnh, meme, ảnh chụp màn hình **kèm phát hiện ảnh khiêu dâm/NSFW và ảnh bạo lực/máu me** bằng model pretrained) và **Ngữ cảnh hội thoại (Context & Repeated Harassment)** để dò từ cấm, chửi thề, xúc phạm, hình ảnh vi phạm tiêu chuẩn cộng đồng và hành vi bắt nạt lặp lại.
2. **Đội ngũ Kiểm duyệt viên con người người Việt 24/7:** xử lý các trường hợp AI dễ nhầm hoặc khó đoán ngữ cảnh (mỉa mai, tiếng lóng/teencode, trích dẫn, ảnh vùng xám nghệ thuật/phim/game, cuộc hội thoại kéo dài hoặc cả chuỗi bình luận).

> **Tham chiếu bộ tài liệu gốc trước khi thay đổi nghiệp vụ / schema / API (đồng bộ 100%):**
> - Kiến trúc & AI Text/OCR/Context: `docs/architecture.md`
> - SRS, Use Cases & RBAC: `docs/01-srs-and-use-cases.md`
> - Luồng nghiệp vụ, State Machine, Policy `v1.0` & Quyết định kỹ thuật: `docs/02-business-flows.md`
> - Thiết kế CSDL (20 bảng, Flyway `V1`–`V5`): `docs/03-database-design.md`
> - Giao kèo API chi tiết (JSON, Admin, SSE, Internal AI): `docs/04-api-contracts.md`
> - Quy tắc kỹ thuật & ML chi tiết: `docs/05-project-rules.md`
> - Cây thư mục chuẩn: `docs/06-project-structure.md`
> - Danh sách Task & Lộ trình 8 chặng: `docs/07-implementation-tasks.md`
> - Nhật ký tiến độ dự án (bắt buộc cập nhật sau mỗi task): `docs/08-progress-log.md`
> - Quy trình Git, PR & Release: `docs/git-workflow.md`

---

## 1. Kiến trúc 3 tầng & Ranh giới dịch vụ (Bắt buộc)

Hệ thống tách biệt nghiêm ngặt tầng Client (gồm 2 ứng dụng song song), Core Backend, AI Service và 1 CSDL:

1. **Tầng Client (2 ứng dụng ngang hàng):**
   - **Web Frontend (`frontend/`, cổng `3000`):** Next.js 15 (App Router) + React 19 + TypeScript + Tailwind CSS — phục vụ cả **Social Web** lẫn **Bàn làm việc Kiểm duyệt viên 24/7 (`/moderation/*`) & Admin Panel (`/admin/*`)**.
   - **Android Mobile App (`mobile/`):** React Native + Expo (Expo Router) + TypeScript (`strict: true`) + NativeWind — chuyên trải nghiệm **mạng xã hội cho người dùng cuối (`USER` role)** (không xây màn hình Moderator/Admin Dashboard trên Android).
   - **Ràng buộc bắt buộc cho cả `frontend/` và `mobile/`:** Chỉ giao tiếp với **Spring Boot Social API (`:8080`)** qua REST JSON + JWT Bearer & SSE. **CẤM** kết nối trực tiếp PostgreSQL (`:5432`), **CẤM** gọi trực tiếp Python AI Service (`:8000`) và **CẤM** chứa `AI_SERVICE_TOKEN`.
2. **Core Backend (`backend/`, cổng `8080`):** Java 21 + Spring Boot 3.4.5 + Spring Security (JWT) + Spring Data JPA + Flyway + Spring Cache (`Caffeine` từ Chặng 2 → `Redis 7` ở Chặng 8).
   - Sở hữu duy nhất PostgreSQL (`:5432`), nghiệp vụ mạng xã hội, Auth/RBAC, Policy Engine (`policy_version`), Moderation Worker, **Chống spam 5 lớp trên Spring Cache** (không thêm bảng DB), Audit Logs và kênh SSE.
3. **AI Service (`ai-service/`, cổng `8000`):** Python 3.12 + FastAPI + Pydantic v2 (+ PyTorch/Transformers/scikit-learn/OCR/Visual Safety).
   - **CẤM** kết nối trực tiếp PostgreSQL.
   - **CẤM** tự động xóa bài, ẩn nội dung hay khóa tài khoản.

---

## 2. Nguyên tắc nghiệp vụ bất biến (Non-Negotiable Invariants)

### 2.1. Advisory-Only AI (Text, Image OCR & Visual Safety, Context)
- Python AI Service luôn trả `decision_authority = "advisory"` kèm `model_version`, `lexicon_version`, `threshold`, `toxicity_score`, `ai_label`, `suggested_action`, `source_scores` (`caption_or_text`, `ocr`, `visual_nsfw`, `visual_violence`), `signals` và `analyzed_at`.
- Một bình luận độc hại đơn lẻ **không đủ** để kết luận bắt nạt trực tuyến; khi thiếu căn cứ về đối tượng (`target`) hoặc tín hiệu mâu thuẫn (mỉa mai, ngữ cảnh dài, OCR lệch caption, độ tin cậy OCR thấp hoặc ảnh vùng xám NSFW/bạo lực), phải trả `UNKNOWN` / `NEEDS_REVIEW` để kiểm duyệt viên người Việt quyết định.
- Quyết định cuối cùng thuộc về **Policy Engine** (`policy_version = "v1.0"`, 5 mức `risk_tier`: `LOW`, `REVIEW`, `HIGH`, `CRITICAL`, `UNKNOWN`) tại Spring Boot và **Moderator/Admin**: mức `REVIEW` giữ `PUBLISHED` + `QUEUED` (với bài viết/bình luận); **`PUBLISHED_FLAGGED` + `QUEUED` chỉ áp dụng cho bài viết/bình luận thuần văn bản đạt mức `HIGH`** (`0.70 <= toxicity_score < 0.90` / repeated harassment), còn văn bản thuần `CRITICAL` (`>= 0.90`) rút tạm `HELD_FOR_REVIEW` + `QUEUED`. **Thống nhất bảo vệ tuyệt đối cho TẤT CẢ ảnh người dùng upload (`post_media` — cả Bài viết Feed/Nhóm lẫn Chat `DIRECT`/`GROUP`):**
  - **Mức `HIGH` ở bất kỳ nhánh ảnh nào** (Visual Safety `0.70 <= visual_nsfw/visual_violence < 0.85` **HOẶC** chữ OCR trên ảnh `0.70 <= ocr/toxicity_score < 0.90`): đặt ngay **`visibility_status = 'HELD_FOR_REVIEW'`** + **`review_status = 'QUEUED'`**, tính `priority_score` (`W_tier = 60`, `view_count` theo bài viết với `POST`, `view_count = 0` với `DIRECT_MESSAGE`), kích hoạt ngay `ModerationAutoAssignService` chia bài cho Moderator đang `ON_DUTY`, **khóa tải `403/404` tại `GET /api/v1/media/{mediaId}` đối với mọi User/Guest (kể cả người gửi/người nhận mở trực tiếp qua DevTools)** và bắn SSE `moderation.updated` để UI (Web & Android) thay bằng **khung mờ cứng** (*"Ảnh đang được kiểm duyệt viên ưu tiên kiểm tra"* — **tuyệt đối không có nút "Nhấn để xem"**). Khi Moderator chốt `APPROVE` → khôi phục `PUBLISHED`, mở lại media & gỡ khung mờ cứng qua SSE; khi chốt `HIDE` → chuyển `HIDDEN`, giữ chặn `403/404` và hiện thẻ *"Ảnh đã bị ẩn do vi phạm tiêu chuẩn an toàn"* + nút **Gửi kháng nghị**.
  - **Mức `CRITICAL` ảnh:** trên Bài viết (Visual Safety `>= 0.85`) và trên Chat (`visual_nsfw >= 0.85` / `visual_violence >= 0.85` / `toxicity_score >= 0.90`) **tự động xóa mềm ngay (`HIDDEN`) + `NOT_REQUIRED`** (không đẩy hàng chờ bắt Mod duyệt lại, chỉ lưu bằng chứng kín cho `audit_logs` và mở khi tác giả/người gửi bấm `Appeal`). Chỉ dùng **làm mờ mềm mặc định (blur + nút "Nhấn để xem")** trên **UI Moderator** (`MediaEvidenceViewer`) để bảo vệ mắt nhân viên kiểm duyệt.

### 2.2. Kiểm soát hiển thị, RBAC & Quyền riêng tư DM
- Mọi kiểm tra xác thực, phân quyền (`USER`, `MODERATOR`, `ADMIN`) và trạng thái chặn (`BLOCKED`) phải thực hiện ở **Spring Boot Backend**. Moderator được phép khóa trực tiếp tài khoản **`USER` thường (`SUSPEND_USER`)** qua quy trình xử lý báo cáo người dùng (`entityType = USER`, bắt buộc `reason` + `audit_logs`, **tuyệt đối cấm** tự khóa chính mình hoặc khóa `MODERATOR`/`ADMIN` → `403 FORBIDDEN`; khi chốt `SUSPEND_USER`, ngoài đặt `SUSPENDED`, evict cache và đóng kết nối SSE đang mở, Backend tự động **xả hàng chờ hàng loạt**: ẩn toàn bộ bài viết, bình luận và tin nhắn ảnh đang `QUEUED`/`UNDER_REVIEW` của user đó sang `HIDDEN`, `review_status = 'RESOLVED'`, xóa `review_claims` liên quan và ghi `audit_logs`), và được phép **kiểm duyệt/ẩn bài trong mọi nhóm (gồm nhóm `PRIVATE` khi có bài vào hàng chờ) cũng như đình chỉ/khôi phục Nhóm cộng đồng vi phạm (`entityType = GROUP`: `SUSPEND_GROUP` / `RESTORE_GROUP`, bắt buộc `reason` + `audit_logs`)**; Admin giữ toàn quyền khóa/mở mọi tài khoản và nhóm.
- Nội dung có `visibility_status` thuộc `PENDING_MODERATION`, `HELD_FOR_REVIEW`, `HIDDEN`, `DELETED_BY_AUTHOR` **tuyệt đối không trả về** cho `Guest` hoặc `User` khác (kể cả qua bài chia sẻ `sharedPost` hay endpoint media `GET /api/v1/media/{mediaId}`). Với **Nhóm cộng đồng kín (`groups.privacy = 'PRIVATE'`)**: bài viết (`posts.group_id`), bình luận và media chỉ trả cho thành viên `APPROVED` (trừ Moderator/Admin khi bài hoặc nhóm vào hàng chờ kiểm duyệt); **cấm chia sẻ (`sharedPostId`)** bài nhóm `PRIVATE` ra ngoài (`403 FORBIDDEN`) và không cache bài nhóm `PRIVATE` vào cache Feed công khai. Khi nhóm cộng đồng bị **`SUSPENDED`**: ẩn khỏi `GET /api/v1/groups`, chặn mọi thao tác mới trong nhóm (`403 FORBIDDEN`) và ẩn toàn bộ bài viết/ảnh của nhóm khỏi Feed/Post/Group Posts/Media đối với Guest/User.
- **Quyền riêng tư Tin nhắn (`DIRECT` & Nhóm chat `GROUP`), Stranger DM Protection & Cổng mở quyền Moderator (`RULE-S07`):** Chỉ **hai người dùng đã kết bạn (`friendships.status = 'ACCEPTED'`) và không chặn nhau** mới được mở hội thoại 1–1 (`DIRECT`); với **Nhóm chat (`conversations.type = 'GROUP'` — không giới hạn tổng số thành viên)**, mỗi lượt mời chỉ nhận tối đa `50` `userId` (đều là bạn bè `ACCEPTED` và không chặn nhau, có Rate Limiting `429`), phân trang thành viên tại `/members`, và nếu A chặn (`BLOCKED`) B trong cùng nhóm thì API ẩn nội dung tin nhắn của B với A bằng placeholder (*"Tin nhắn từ người bạn đã chặn"*) & không đẩy SSE của B cho A. **Moderator không tự ý soi hay quản lý phòng chat nhóm (`conversations.type = 'GROUP'`)**. Tin nhắn (`direct_messages`, hỗ trợ văn bản và ảnh `IMAGE` ≤ 5MB qua `media_id -> post_media`) chỉ các thành viên hiện tại trong `conversation_participants` xem được. Tách rạch ròi 3 nhánh: (1) **Tin nhắn thuần văn bản (`media_id IS NULL`)**: không quét AI tự động, giữ `PUBLISHED` + `NOT_REQUIRED`, chỉ quét AI & mở cửa sổ 10 tin ngữ cảnh khi có `Report`; (2) **Ảnh chat mức `LOW`/`REVIEW`/`UNKNOWN`** giữ `PUBLISHED` + `NOT_REQUIRED`, còn **mức `CRITICAL`** tự động xóa mềm `HIDDEN` + `NOT_REQUIRED` (Zero-Human-Eyes, chỉ mở cho Moderator kèm 10 tin ngữ cảnh khi có `Appeal`); (3) **Ảnh chat mức `HIGH`** (Visual Safety `0.70–0.85` hoặc OCR `0.70–0.90`): tự động chuyển **`HELD_FOR_REVIEW` + khung mờ cứng không có nút nhấn xem + `review_status = QUEUED`** (`W_tier = 60`, Auto-Dispatch) và chặn tải `403/404` với mọi User/Guest, nhưng **Moderator chỉ được xem đúng tin nhắn/ảnh bị gắn cờ `HIGH` đó tại `GET /api/v1/moderation/DIRECT_MESSAGE/{id}` — tuyệt đối KHÔNG mở cửa sổ 10 tin nhắn văn bản xung quanh** (cửa sổ 10 tin ngữ cảnh chỉ mở khi có `Report` hoặc `Appeal`).
- **Che nhanh từ chửi tục nặng ở tầng DTO (`common/ProfanityMasker.java`):** Chỉ che thành `***` khi Backend dựng DTO trả về cho `USER` / `GUEST` (Feed, Chi tiết bài viết, Bình luận, Tin nhắn `DIRECT`/`GROUP` và payload SSE `dm.message_received`) với danh sách thu hẹp ~20–30 từ chửi thề thô tục nặng tuyệt đối (khớp `word boundary`, không phân biệt hoa/thường, không đưa từ đa nghĩa/theo ngữ cảnh như *chó, điên, chết, ngu...*), bật/tắt qua `vikids.profanity-mask.enabled: true`. **TUYỆT ĐỐI KHÔNG** ghi đè `***` vào PostgreSQL (`posts.body`, `comments.body`, `direct_messages.body` luôn lưu nguyên bản gốc) và **luôn giữ nguyên bản gốc chưa che** khi gửi sang `ai-service` (`ModerationWorker`, `ContextBuilderService`) cũng như trên mọi API `MODERATOR`/`ADMIN` (`/api/v1/moderation/**`, `/api/v1/admin/**`, `audit_logs`).

### 2.3. Kiểm duyệt bất đồng bộ (100% Publish-First) & An toàn đồng thời
- **100% Publish-First:** API tạo/sửa bài viết (kể cả bài có ảnh, bài share) hoặc bình luận **không được block chờ AI** và **lưu ngay `visibility_status = 'PUBLISHED'`** (công khai lập tức, không treo ở `PENDING_MODERATION`; giữ `PENDING_MODERATION` trong enum/DB để tương thích ngược) + `moderation_jobs` (`QUEUED`) + `audit_logs` trong **cùng một `@Transactional`**.
- **Chống tạo trùng:** `POST /api/v1/posts`, `POST /api/v1/posts/{id}/comments`, `POST /api/v1/conversations/{id}/messages` hỗ trợ `Idempotency-Key` + `request_hash` (SHA-256). Trùng key + hash trả bản ghi cũ (`200 OK`, header `Idempotency-Replayed: true`); trùng key khác hash trả `409 Conflict`.
- **Chống ghi đè (Stale & Human Protection):** Sửa nội dung tăng `content_revision` và tạo job mới; quyết định Moderator/Admin tăng `decision_version`. Worker tuyệt đối không ghi đè khi revision hoặc `decision_version` đã thay đổi (`STALE_IGNORED`).
- **Hàng đợi Worker:** Lấy job bằng `FOR UPDATE SKIP LOCKED`, cấp `claim_token` + `lease_until`, có timeout (connect `3s`, read `15s–60s`) và retry backoff (`5s → 15s → 30s`, tối đa 3 lần). Hết retry chuyển `FAILED_PERMANENTLY`, giữ nguyên `PUBLISHED` (không ẩn oan) và đưa vào hàng chờ Moderator (`risk_tier = UNKNOWN`), không làm mất nội dung.
- **Chống duyệt trùng, Ưu tiên theo tác động (`priority_score`) & Tự động chia bài 24/7:** Hàng chờ Moderator (`queue`, `queue/next`, `ModerationAutoAssignService`) sắp xếp thống nhất theo **`ORDER BY priority_score DESC, created_at ASC`** (`priority_score = W_tier + min(25*effective_report_count, 100) + 10*log2(view_count + 1) + min(age_minutes*0.2, 20)` với `W_tier`: `CRITICAL=75`, `APPEALED=70`, `HIGH=60`, `REVIEW=25`, `USER`/`GROUP` bị báo cáo `= 25`, `UNKNOWN=15`; đặt trần cứng `<= 100` điểm từ báo cáo để chống Report Flood). Moderator nhận duyệt (qua Auto-Dispatch `FOR UPDATE SKIP LOCKED` theo Least-Loaded/Round-Robin với `maxConcurrentClaims` mặc định `3`, `POST /api/v1/moderation/queue/next`, hoặc Claim thủ công) đều dùng khóa mềm `review_claims` (`lease_until = +10m`); nếu người khác đang giữ lease còn hạn trả `409 CLAIM_CONFLICT`. Khi Moderator tắt `OFF_DUTY`, đăng xuất, mất SSE quá `2–3 phút` hoặc bị Admin tắt cưỡng bức/khóa tài khoản, toàn bộ `review_claims` chưa hoàn thành được nhả ngay.

### 2.4. Minh bạch dữ liệu & Truy vết (Auditability)
- `ai_analyses`, `moderation_decisions` và `audit_logs` là bảng **append-only** (không update/delete).
- Tách bạch `ai_analyses.ai_label` với `moderation_decisions.human_label` và `edge_case_tags_json` (`sarcasm`, `slang_teencode`, `long_thread_context`, `coordinated_harassment`, `quote_or_defense`, `ocr_meme`, `visual_safety_borderline`, `false_positive_ai`).
- Mọi thay đổi `visibility_status` phải ghi `audit_logs`. Mọi quyết định của Moderator/Admin và giải quyết Appeal **bắt buộc có `reason` không rỗng**.

---

## 3. Quy tắc bảo mật (Security)

- Kênh nội bộ Spring Boot ↔ Python AI dùng `Authorization: Bearer <AI_SERVICE_TOKEN>` (≥ 32 ký tự, từ env, so sánh `hmac.compare_digest`), tuyệt đối không lộ vào `NEXT_PUBLIC_*` hay `EXPO_PUBLIC_*`.
- Mật khẩu băm bằng **BCrypt**, không bao giờ log hoặc trả `password_hash`; hỗ trợ đổi mật khẩu (`PATCH /api/v1/auth/password`) và **thu hồi/blacklist JWT trong Cache** khi `logout`/đổi mật khẩu. Chống User Enumeration tại `POST /api/v1/auth/login` (trả thông báo lỗi chung + khóa tạm 5–15 phút trong Cache sau 5–10 lần đăng nhập sai liên tiếp). CORS whitelist đúng origin từ env (cấm `*` kèm credentials) kèm Security Headers (`X-Frame-Options: DENY`, `Referrer-Policy`, CSP). Khóa `POST /api/v1/moderation/preview` (`@Profile({"local","dev"})` hoặc quyền `MODERATOR`/`ADMIN`) và chỉ mở công khai `/actuator/health` (khóa `/actuator/metrics` cho `ADMIN`/nội bộ). Trên Android (`mobile/`), JWT bắt buộc lưu bằng `expo-secure-store` (không dùng plain `AsyncStorage`).
- Kênh Realtime SSE xác thực bằng **short-lived one-time ticket** (`POST /api/v1/events/ticket` → `GET /api/v1/events/stream?ticket=...`), không đặt JWT trên URL; Backend gửi **SSE Heartbeat mỗi `25–30 giây`** và giới hạn tối đa **5 kết nối SSE đồng thời/user**; khi khóa tài khoản (`SUSPENDED`) đóng ngay toàn bộ kết nối SSE đang mở.
- Upload ảnh (`POST /api/v1/media/upload`) áp dụng **cơ chế nén ảnh tự động 2 lớp + xóa sạch EXIF/GPS cho 100% ảnh + trần chống DoS `20MB`** để vừa mượt mà khi ảnh `> 5MB`, vừa bảo vệ tuyệt đối tọa độ nhà/trường học của trẻ em: (1) Client (Web Canvas / `browser-image-compression`, Android `expo-image-manipulator`) tự nén/resize ảnh `> 5MB` xuống `<= 5MB` (cạnh dài tối đa `2048px`) trước khi gửi; (2) Backend (`ImageCompressionService`) đặt trần cứng chống DoS `spring.servlet.multipart.max-file-size=20MB` (chỉ trả `413 PAYLOAD_TOO_LARGE` khi `> 20MB`), kiểm tra magic bytes MIME thực tế (`image/jpeg`, `image/png`, `image/webp`), **luôn chuẩn hóa hướng EXIF orientation và xóa sạch toàn bộ siêu dữ liệu EXIF / GPS / thông tin thiết bị cho 100% ảnh tải lên (kể cả ảnh `<= 5MB`)**; nếu sau bước này dung lượng vẫn `> 5MB` mới nén/resize xuống `<= 5MB`, rồi mới tính `sha256_checksum` trên tệp cuối và lưu bằng tên UUID thông qua `MediaStorageService` interface (`post_media.file_size_bytes <= 5MB`, không dùng tên file gốc từ client), dùng chung cho cả bài viết (tối đa `4` ảnh/bài, gồm bài trong nhóm) và tin nhắn (`DIRECT`/`GROUP`; `GET /api/v1/media/{mediaId}` bắt buộc kiểm tra RBAC theo `posts` — gồm thành viên `APPROVED` của nhóm `PRIVATE` — hoặc theo `conversation_participants` của `direct_messages`, trả kèm `X-Content-Type-Options: nosniff`, `Content-Type` trong whitelist ảnh, `ETag` + `Cache-Control: private, must-revalidate`); chạy job `@Scheduled` dọn ảnh mồ côi sau `24h`.
- **Chống spam 5 lớp bảo vệ Hàng chờ Kiểm duyệt viên 24/7 (`RULE-S06` — chạy trên Spring Cache Caffeine → Redis 7, 0 bảng mới, giữ nguyên 100% Publish-First & Advisory-Only AI):**
  1. **Lớp 1 — Rate Limit phân tầng theo `(userId, actionType)` & tuổi tài khoản (`users.created_at < 24h`):** `POST /posts` `5 bài/10 phút` (`< 24h`: `2/10p`), `POST /comments` `15 lần/phút` (`< 24h`: `5/p`), `POST /media/upload` `10 ảnh/10 phút` (`< 24h`: `3/10p`), `POST /reports` `10 lần/giờ`, `POST /appeals` `3 lần/ngày`, kèm `login`/`register`/mời thành viên nhóm; vượt ngưỡng trả ngay `429 TOO_MANY_REQUESTS` kèm header `Retry-After` (không ghi DB, không tạo `ModerationJob`).
  2. **Lớp 2 — Chống lặp văn bản & Chặn lại ảnh đã kết luận vi phạm:** Chuẩn hóa `body` Post/Comment → `SHA-256` lưu `dup:{userId}:{entityType}:{hash}` (TTL `5–10p`), lặp y hệt `>= 2–3 lần` chặn ngay `429`; với ảnh, dùng index `post_media(sha256_checksum)` (tạo ở `V2`) — nếu trùng ảnh từng bị Moderator chốt `HIDE` hoặc AI chốt `CRITICAL`, `ModerationWorker` bỏ qua AI Service, đặt ngay `HIDDEN` + `NOT_REQUIRED` + `audit_logs` + SSE gỡ tức thì.
  3. **Lớp 3 — Strike Cooldown trong Cache (`strike:{userId}`):** Tăng khi `PolicyEngine` chấm `HIGH`/`CRITICAL` hoặc Moderator chốt `HIDE`: `>= 3 lần / 30 phút` → `cooldown:{userId}` khóa tạm đăng bài/bình luận/upload ảnh `15 phút` (`429` + `Retry-After`, vẫn đọc Feed & nhắn tin văn bản bình thường); `>= 5 lần / 24 giờ` → nâng lên `2 giờ` + tự đẩy `users.review_status = 'QUEUED'` + kích hoạt Auto-Dispatch cho Moderator thẩm định (khóa tài khoản thật `SUSPEND_USER` vẫn do Moderator/Admin quyết định).
  4. **Lớp 4 — Gom ca về `USER` & Xả hàng chờ hàng loạt khi `SUSPEND_USER`:** Khi 1 `userId` có `>= 5` mục đang `QUEUED` cùng lúc → tự đẩy thực thể `USER` lên `QUEUED` (hoặc nâng `priority_score`); khi chốt `SUSPEND_USER` → tự động ẩn hàng loạt toàn bộ bài/bình luận/tin nhắn ảnh đang `QUEUED`/`UNDER_REVIEW` của user đó sang `HIDDEN` + `RESOLVED` + xóa `review_claims` liên quan + `audit_logs`.
  5. **Lớp 5 — Chống Report Flood & False Report:** Dùng 2 Partial Unique Index trên `reports` (`uq_reports_content_revision` & `uq_reports_entity_open`), đặt trần `min(25 * effective_report_count, 100)` trong `priority_score` kết hợp kiểm tra tuổi tài khoản tối thiểu; đếm `false_report:{reporterId}` (TTL 24h) mỗi khi Moderator chốt `APPROVE`, đạt `>= 5 lần / 24h` → hạ trọng số báo cáo về `0` và giảm hạn mức gửi Report trong 24h. **Mọi báo cáo (`POST /api/v1/reports`) tuyệt đối không tự ẩn nội dung, không tự khóa tài khoản hay tự đình chỉ nhóm** (chống triệt để **Report Bombing**). Đồng thời kiểm duyệt từ cấm/an toàn hồ sơ tại `PATCH /users/me` và tên/mô tả nhóm.
- Không commit `.env`, dữ liệu thô, ảnh nhạy cảm/bạo lực thật hoặc trọng số mô hình (`.pt`, `.bin`, `.safetensors`).

---

## 4. Quy ước mã nguồn theo từng tầng

### 4.1. Backend (`backend/` — Java 21 / Spring Boot 3.4.5)
- **Package-by-feature** dưới `com.vikids.social.<feature>`: `auth`, `user`, `post`, `comment`, `media`, `friendship`, `chat`, `group`, `moderation` (`entity`, `repository`, `worker`, `policy`), `report`, `appeal`, `audit`, `admin`, `realtime`, `health`, `common`, `config`.
- Giữ `spring.jpa.hibernate.ddl-auto=validate` và `spring.jpa.open-in-view=false`. Không sửa `V1__init_schema.sql`; tạo mới `V2__...`, `V3__...`, `V4__...`, `V5__...` — tổng **20 bảng** (ở `V2`: drop & tạo lại `ck_jobs_status` hỗ trợ `FAILED_PERMANENTLY`, drop & tạo lại CHECK constraint `risk_tier` hỗ trợ `'CRITICAL'` trên `posts`/`comments`, thêm `view_count`, `report_count`, `priority_score`, bổ sung `review_status`, `report_count`, `priority_score` cho `users`, mở rộng `entity_type` hỗ trợ đủ 5 loại `'POST','COMMENT','DIRECT_MESSAGE','USER','GROUP'` trên `reports`/`review_claims`/`moderation_decisions`/`appeals`/`audit_logs` với **2 Partial Unique Index tách biệt** `uq_reports_content_revision` & `uq_reports_entity_open`, bổ sung index FK, index `post_media(sha256_checksum)` chặn lại ảnh vi phạm và `pg_trgm` GIN index; ở `V3`: tạo 8 bảng gồm `groups` với `status IN ('ACTIVE','ARCHIVED','SUSPENDED')` + `review_status`/`report_count`/`priority_score`, `group_members` và `ALTER TABLE posts ADD COLUMN group_id`, mở rộng `conversations`/`conversation_participants` hỗ trợ Nhóm chat `GROUP` không giới hạn thành viên; ở `V5`: bổ sung `is_on_duty`, `duty_updated_at` trên `users` mà không tạo bảng mới).
- Dùng Java `record` + Jakarta Validation cho DTO, Constructor Injection, `GlobalExceptionHandler` chuẩn `{ "error", "message", "timestamp" }` và phân trang chuẩn `PageResponse` (`items`, `page` bắt đầu từ `1`, `size`, `totalItems`, `totalPages`, `hasNext`).
- **Tối ưu & Cache (`RULE-P01`):** Dùng **Spring Cache + Caffeine** từ Chặng 2 (khử trùng `view_count`, JWT blacklist, hồ sơ user cơ bản, `friendIds`/`blockedUserIds`, `policy_version`, `queue/stats` TTL ngắn, và **toàn bộ bộ đếm Chống spam 5 lớp**: Rate Limit phân tầng, `dup:{userId}:{entityType}:{hash}`, `strike:{userId}` / `cooldown:{userId}`, `false_report:{reporterId}`) và nâng cấp **Redis 7** ở Chặng 8; tuyệt đối **không cache DM/Group Chat, bài nhóm `PRIVATE` vào cache Feed công khai & hàng chờ kiểm duyệt** và **evict ngay** khi `CRITICAL`/Moderator ẩn nội dung; bắn SSE nhóm chat chạy `@Async` ngoài `@Transactional` chỉ fan-out tới thành viên đang online; tránh `N+1` (batch query / DTO Projection), bật Gzip, `X-Request-Id` MDC log xuyên suốt 3 tầng và Spring Boot Actuator.
- Cây bình luận luôn kiểm tra `parent_id != id`, cùng `post_id`, `depth <= 32`. `friendships` luôn chuẩn hóa `user_low_id < user_high_id`.

### 4.2. AI Service (`ai-service/` — Python 3.12 / FastAPI)
- Cấu hình qua `pydantic-settings` (`app/config.py`), hỗ trợ `AI_ENGINE_MODE` (`rule_baseline` / `tfidf_svm` / `visobert`), tách rõ `app/api/`, `app/schemas/`, `app/pipelines/{text,context,multimodal}/`, `app/services/`.
- Mọi endpoint suy luận (`/api/v1/moderate`, `/api/v1/moderate/text`, `/api/v1/moderate/multimodal`) bắt buộc gắn `verify_internal_token`.
- Tách mã huấn luyện/đánh giá (`training/`, `evaluation/`) khỏi `app/`. Nạp model Transformer/OCR/Visual Safety một lần ở `lifespan`, dùng `torch.inference_mode()`, chạy song song OCR + Visual Safety và dedup/cache kết quả theo `(sha256_checksum, model_version)` / hash text ngắn.

### 4.3. Web Frontend (`frontend/` — Next.js 15 / TypeScript / Tailwind CSS)
- Cài và dùng **Tailwind CSS** thống nhất, bật TypeScript `strict: true`, không dùng `any`, định nghĩa interface tại `src/lib/types/` khớp chính xác `docs/04-api-contracts.md`.
- Tập trung gọi REST API qua `src/lib/api-client.ts` & `src/lib/endpoints.ts` dùng `NEXT_PUBLIC_API_BASE_URL`, tự gắn Bearer token và `Idempotency-Key` (UUID v4); SSE qua `src/hooks/useSseEvents.ts`.
- Giao diện **responsive** tốt trên Desktop & Mobile, tách rõ khu vực người dùng (Feed, Post, Friends, Messages, `/me/moderation`) và khu vực quản trị (`/moderation/*`, `/admin/*`).

### 4.4. Android Mobile App (`mobile/` — React Native / Expo / TypeScript / NativeWind)
- Dùng **Expo + Expo Router + TypeScript (`strict: true`, không dùng `any`) + NativeWind**, định nghĩa interface tại `mobile/src/lib/types/` khớp 100% `docs/04-api-contracts.md` và dùng chung 100% REST API hiện có (không tạo API riêng).
- Dùng `EXPO_PUBLIC_API_BASE_URL` (`http://10.0.2.2:8080/api/v1` cho Android Emulator; `http://<LAN_IP>:8080/api/v1` cho máy thật), lưu JWT trong `expo-secure-store` (`mobile/src/lib/storage.ts`), tự gắn `Authorization: Bearer <token>` và `Idempotency-Key` (UUID v4) trong `mobile/src/lib/api-client.ts`, dùng đồng bộ 6 màu `StatusBadge`.
- Chỉ triển khai trải nghiệm người dùng cuối (`USER` role) kèm SSE khi mở ứng dụng (foreground); **không xây** Moderator 24/7 Dashboard hay Admin Panel trên Android.

### 4.5. Quy tắc viết comment trong mã nguồn (`RULE-C01`)
- **Giải thích "Tại sao" (Why), không dịch lại "Cái gì" (What):** Không rải comment thừa cho dòng code hiển nhiên.
- **Bắt buộc chú thích (1–2 dòng, kèm mã quy tắc)** tại các chốt nghiệp vụ/bảo mật (`RULE-S07`, `RULE-S02`, `RULE-A03`, `RULE-S01`, cấm cache nhóm `PRIVATE`) và kỹ thuật CSDL/đồng thời không hiển nhiên (Partial Unique Index, `FOR UPDATE SKIP LOCKED`, `@Async` ngoài `@Transactional`, xóa EXIF/GPS & nén ảnh 2 lớp).
- **UI dài (`frontend/`, `mobile/`):** Chỉ chia khối lớn bằng comment ngắn (VD: `{/* Bảng hàng chờ kiểm duyệt */}`), không comment lặt vặt từng thẻ/class.
- **Ngôn ngữ & Đồng bộ:** Comment bằng **tiếng Việt ngắn gọn**, giữ nguyên thuật ngữ/mã quy tắc tiếng Anh; sửa/xóa logic phải cập nhật comment ngay trong cùng commit.

---

## 5. Quy trình làm việc, Nhật ký Tiến độ & Tiêu chí Hoàn thành (DoD)

1. **Trước khi code:** Đọc task tương ứng trong `docs/07-implementation-tasks.md` và đối chiếu `docs/02-business-flows.md`, `docs/03-database-design.md`, `docs/04-api-contracts.md`.
1.5. **Kiểm tra & Cài đặt Skill trước khi code (`RULE-W02` — Just-in-Time Skill Installation):**
   - Đối chiếu **Bảng ánh xạ Mốc Task → Skill bắt buộc** bên dưới trước khi bắt tay viết code:

   | Mốc Task kích hoạt | Tầng áp dụng | Tên thư mục đích (`.agents/skills/...`) | Nguồn GitHub & Phạm vi cài đặt |
   | :--- | :--- | :--- | :--- |
   | **`P2-01`** (Tailwind CSS & UI nền) | Frontend (`frontend/`) | `.agents/skills/ui-ux-pro-max/` | `nextlevelbuilder/ui-ux-pro-max-skill` (cài theo hướng dẫn Antigravity trong README) |
   | **`P2-02`** (Flyway `V2` & `V3`) | Database (`db/`) | `.agents/skills/postgres-best-practices/` | `neondatabase/postgres-skills` — chỉ lấy đúng thư mục `skills/postgres-best-practices` |
   | **`P2-04`** (Spring Security, JWT & API lõi) | Backend (`backend/`) | `.agents/skills/java-springboot/` | `github/awesome-copilot` — chỉ lấy đúng thư mục `skills/java-springboot` |
   | **`P4-06`** (FastAPI AI Runtime) | AI Service (`ai-service/`) | `.agents/skills/fastapi/` | `fastapi/fastapi` — chỉ lấy đúng thư mục `fastapi/.agents/skills/fastapi` |
   | **`P7-01`** (Khởi tạo Android `mobile/`) | Mobile (`mobile/`) | `.agents/skills/expo/` & `.agents/skills/react-native-skills/` | `expo/skills` (`plugins/expo` theo hướng dẫn Antigravity) và `vercel-labs/agent-skills` (chỉ lấy `skills/react-native-skills`) |

   - **Quy trình bắt buộc:** Kiểm tra file `.agents/skills/<tên-skill>/SKILL.md` đã tồn tại chưa. Nếu **chưa có** → tự động tải/cài đúng thư mục skill đó (không tải thừa cả kho chứa), xác nhận tồn tại `SKILL.md` rồi mới bắt đầu code task. Nếu **đã có** → đọc và tuân thủ luôn.
   - **Tái sử dụng trong cùng tầng:** Với các task nối tiếp trong cùng tầng (VD: `P2-06` dùng lại `java-springboot`, `P2-12` dùng lại `ui-ux-pro-max`, `P7-02`..`P7-05` dùng lại `expo` & `react-native-skills`), chỉ cần đảm bảo skill đã có sẵn tại `.agents/skills/` và áp dụng.
   - **Thứ tự ưu tiên (Override Rule):** Mọi nguyên tắc trong `AGENTS.md` và `docs/*` **luôn ưu tiên cao hơn** skill bên ngoài:
     - Giữ nguyên định dạng JSON lỗi `{ "error", "message", "timestamp" }` của `docs/04-api-contracts.md` (không đổi sang `ProblemDetail` RFC 7807).
     - Giữ nguyên 6 màu `StatusBadge` trong `docs/04-api-contracts.md`, cấu trúc thư mục `docs/06-project-structure.md`, và không sửa `V1__init_schema.sql`.
     - Giữ nguyên nguyên tắc `advisory-only` AI, DM Privacy (`RULE-S07`), và không gọi thẳng `:8000` hay DB (`:5432`) từ Frontend/Mobile.
2. **Đặt file đúng vị trí:** Tuân thủ `docs/06-project-structure.md`. Khi thêm module mới, cập nhật lại `docs/06-project-structure.md`.
3. **Kiểm thử bắt buộc trước khi kết thúc task:**
   - Backend: `cd backend` → `.\mvnw.cmd test`
   - AI Service: `cd ai-service` → `pytest`
   - Web Frontend: `cd frontend` → `npm run build`
   - Mobile Android: `cd mobile` → `npx tsc --noEmit` (và `npx expo export --platform android` khi kiểm tra đóng gói)
4. **Cập nhật trạng thái & Nhật ký Tiến độ (BẮT BUỘC — `RULE-W01`):**
   - Đánh dấu `[x]` vào `docs/07-implementation-tasks.md` chỉ khi đã code xong và kiểm thử xanh.
   - **Bắt buộc ghi thêm 1 mục mới vào đầu phần Lịch sử Cập nhật của `docs/08-progress-log.md`** (ngày giờ, mã task, nội dung đã làm, danh sách file thay đổi, kết quả kiểm thử và bước tiếp theo).
5. **Ngôn ngữ:** Giao diện người dùng và tài liệu dùng **tiếng Việt có dấu rõ ràng**; tên biến, bảng, endpoint, enum dùng **tiếng Anh chuẩn** (`UPPER_SNAKE_CASE` cho enum/status, `snake_case` cho SQL & Python/AI JSON, `camelCase` cho Java & Social API JSON).
