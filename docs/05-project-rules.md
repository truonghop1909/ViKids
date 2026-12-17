# 05. Quy tắc & Tiêu chuẩn Kỹ thuật Dự án (Project Rules)

Tài liệu này là **quy chuẩn kỹ thuật chi tiết** đồng bộ trực tiếp với [AGENTS.md](../AGENTS.md) ở thư mục gốc. Mọi tính năng, bản vá, migration hoặc thí nghiệm AI trong dự án **ViKids** (Mạng xã hội an toàn dành cho trẻ em Việt Nam) đều phải tuân thủ các quy tắc dưới đây.

---

## 1. Các Nguyên tắc Bất biến về Kiến trúc (Architecture Invariants)

| Mã | Quy tắc | Giải thích & Cách áp dụng |
| :--- | :--- | :--- |
| **RULE-A01** | **Advisory-Only AI** | Python AI Service (`ai-service`) **không được kết nối PostgreSQL**, **không tự ý ẩn/xóa bài** và **không tự ý khóa tài khoản**. Mọi phản hồi AI phải gắn `decision_authority = "advisory"`. Quyết định cuối cùng thuộc về **Policy Engine (Spring Boot)** và **Kiểm duyệt viên con người người Việt 24/7**. |
| **RULE-A02** | **100% Publish-First & Async Moderation** | API tạo/sửa bài viết (kể cả bài có ảnh, bài chia sẻ) hoặc bình luận **tuyệt đối không block chờ AI** và **lưu ngay `visibility_status = 'PUBLISHED'`** (công khai lập tức, không treo ở `PENDING_MODERATION`; giữ giá trị `PENDING_MODERATION` trong enum/DB để tương thích ngược) + `moderation_jobs` (`QUEUED`) + `audit_logs` trong cùng một `@Transactional`. |
| **RULE-A03** | **Chống ghi đè phiên bản (Revision & Decision Guard)** | Trước khi áp dụng kết quả AI, Worker bắt buộc kiểm tra khớp `content_revision` và `expected_decision_version`. Nếu tác giả đã sửa bài hoặc Moderator đã duyệt trước → đánh dấu `STALE_IGNORED` và **không ghi đè**. |
| **RULE-A04** | **Tách bạch trạng thái & nhãn** | Không gộp `visibility_status` với `review_status`. Tách biệt `ai_analyses.ai_label` với `moderation_decisions.human_label` (`CLEAN`, `OFFENSIVE`, `HATE_SPEECH`, `HARASSMENT`, `SPAM`, `NSFW_SEXUAL`, `VIOLENCE_GORE`) và `edge_case_tags_json` (mỉa mai, tiếng lóng, chuỗi hội thoại dài, ảnh meme OCR, ảnh vùng xám NSFW/bạo lực) để làm dữ liệu đánh giá sai số AI. |
| **RULE-A05** | **Bảo toàn ngữ cảnh, 5 mức rủi ro & chống ẩn oan** | Một bình luận độc hại đơn lẻ **không đủ** kết luận bắt nạt trực tuyến. Khi thiếu căn cứ về đối tượng, bắt buộc trả `target_user_id = null`, `method = "undetermined"` (`UNKNOWN`). Ở Policy `v1.0`, mức `REVIEW` giữ `PUBLISHED`, mức `HIGH` chuyển `PUBLISHED_FLAGGED` (AI không tự rút), mức `UNKNOWN` (lỗi AI) giữ `PUBLISHED`; **chỉ mức `CRITICAL`** (`toxicity_score >= 0.90` hoặc `visual_nsfw >= 0.85` hoặc `visual_violence >= 0.85`) hoặc nhận `>= 3` báo cáo hợp lệ mới tự động rút tạm sang `HELD_FOR_REVIEW` chờ Kiểm duyệt viên xác nhận (ảnh bị gắn cờ NSFW/bạo lực luôn làm mờ mặc định trên UI Moderator). |
| **RULE-A06** | **Truy vết bất biến (Append-Only)** | `ai_analyses`, `moderation_decisions`, `audit_logs` chỉ cho phép `INSERT`, không `UPDATE`/`DELETE`. Mọi thay đổi `visibility_status` đều phải ghi `audit_logs`. |

---

## 2. Quy tắc Bảo mật, RBAC & Quyền riêng tư (Security & Privacy Rules)

1. **RULE-S01 — Backend là nguồn kiểm tra quyền duy nhất:** Cả Web (`frontend/`) và Android (`mobile/`) chỉ ẩn/hiện UI; mọi kiểm tra đăng nhập, vai trò (`USER`, `MODERATOR`, `ADMIN`), quyền sở hữu và trạng thái chặn (`BLOCKED`) bắt buộc thực thi tại Spring Boot. Cả `frontend/` và `mobile/` **tuyệt đối không kết nối trực tiếp PostgreSQL (`:5432`) hoặc gọi Python AI (`:8000`)**.
2. **RULE-S02 — Chống rò rỉ nội dung chưa công khai & RBAC Media:** Nội dung có `visibility_status` thuộc `PENDING_MODERATION`, `HELD_FOR_REVIEW`, `HIDDEN`, `DELETED_BY_AUTHOR` tuyệt đối không trả về cho Guest/User khác qua Feed, Post Detail, Comments, Share Embed hoặc Media endpoint. Với `GET /api/v1/media/{mediaId}`: nếu ảnh gắn với `direct_messages`, chỉ 2 thành viên hội thoại được tải khi `PUBLISHED`/`PUBLISHED_FLAGGED` (chặn người nhận khi `HELD_FOR_REVIEW`/`HIDDEN`), Guest và User thứ 3 luôn nhận `403`/`404`, còn Moderator/Admin chỉ được tải khi tin nhắn đã có `Report` hoặc `Appeal` (`review_status IN ('QUEUED','UNDER_REVIEW','APPEALED','APPROVED','REJECTED','RESOLVED')`).
3. **RULE-S03 — Bảo vệ kênh nội bộ Backend ↔ AI Service:** Mọi endpoint suy luận trên `ai-service` bắt buộc kiểm tra `Authorization: Bearer <AI_SERVICE_TOKEN>` (tối thiểu 32 ký tự, constant-time `hmac.compare_digest`). Không bao giờ đưa token này ra Web Frontend (`NEXT_PUBLIC_*`) hay Android Mobile (`EXPO_PUBLIC_*`).
4. **RULE-S04 — Xác thực người dùng & SSE an toàn:** Mật khẩu băm bằng BCrypt (cost >= 10). Không commit `.env`, không log mật khẩu/JWT. Trên Android (`mobile/`), JWT **bắt buộc lưu trong `expo-secure-store`** (không lưu ở plain `AsyncStorage`). Kênh SSE bắt buộc dùng **short-lived one-time ticket** (`POST /api/v1/events/ticket` → `/events/stream?ticket=...`), không đưa JWT lên URL query.
5. **RULE-S05 — Upload Ảnh an toàn (`post_media`):** Chỉ chấp nhận ảnh `IMAGE` (`image/jpeg`, `image/png`, `image/webp` ≤ `5MB`), kiểm tra magic bytes MIME thực tế, tính `sha256_checksum`, lưu bằng tên UUID vào thư mục cấu hình ngoài repo (`storage/uploads/`), không dùng tên file gốc từ client. Tái sử dụng 100% `POST /api/v1/media/upload` cho cả bài viết và tin nhắn 1–1; khi đính kèm `mediaId` vào `direct_messages` bắt buộc kiểm tra `uploader_id = currentUser` và ảnh chưa gắn vào bài viết/tin nhắn nào khác.
6. **RULE-S06 — Idempotency & Chống spam:** `POST /posts`, `POST /posts/{id}/comments`, `POST /conversations/{id}/messages` hỗ trợ `Idempotency-Key` + `request_hash` (SHA-256). `reports`, `appeals`, `post_likes`, `comment_likes`, `friendships` có ràng buộc `UNIQUE` ở DB.
7. **RULE-S07 — Bảo vệ quyền riêng tư Tin nhắn (DM Privacy) & Lá chắn Zero-Human-Eyes Shield:** Tin nhắn riêng tư 1–1 (`direct_messages`, gồm văn bản và ảnh `media_id`) chỉ 2 người tham gia xem được. Tin nhắn chỉ có văn bản chỉ kích hoạt AI & Moderator khi bị `Report`. Tin nhắn có đính kèm ảnh (`media_id IS NOT NULL`) được AI tự động quét OCR + Visual Safety ở chế độ **Zero-Human-Eyes** (tự làm mờ cảnh báo khi `HIGH` → `PUBLISHED_FLAGGED`, tự rút khỏi khung chat khi `CRITICAL` → `HELD_FOR_REVIEW`) nhưng **luôn giữ `review_status = NOT_REQUIRED`** — **tuyệt đối không tự đẩy lên hàng chờ Moderator**. Con người (Moderator 24/7) chỉ được xem cửa sổ 10 tin ngữ cảnh + ảnh (làm mờ mặc định) khi người tham gia chủ động gửi `Report` hoặc người gửi chủ động gửi `Appeal`.

---

## 3. Quy tắc Cơ sở Dữ liệu & Flyway (Database Rules)

1. **RULE-D01 — Quản lý Schema hoàn toàn bằng Flyway:** Luôn giữ `spring.jpa.hibernate.ddl-auto=validate` và `spring.jpa.open-in-view=false`. Mọi thay đổi schema tạo file mới `V{n}__{mo_ta}.sql` trong `backend/src/main/resources/db/migration/`.
2. **RULE-D02 — Không sửa migration đã áp dụng:** Không chỉnh sửa `V1__init_schema.sql`. Khi cần sửa constraint cũ (ví dụ mở rộng `ck_jobs_status` từ `FAILED` sang `FAILED_PERMANENTLY`, hoặc drop & tạo lại CHECK constraint `risk_tier` chấp nhận `'CRITICAL'` trên `posts`/`comments`), thực hiện `DROP CONSTRAINT` + `ADD CONSTRAINT` trong `V2__social_moderation_core.sql`.
3. **RULE-D03 — Quy ước đặt tên & kiểu dữ liệu:** Bảng & cột dùng `snake_case`, bảng số nhiều, PK `UUID`, thời gian `TIMESTAMP WITH TIME ZONE`, dữ liệu bán cấu trúc dùng `JSONB` trên PostgreSQL.
4. **RULE-D04 — Hàng đợi an toàn đồng thời:** Worker lấy job bằng `FOR UPDATE SKIP LOCKED` kèm `claim_token` + `lease_until` và có cơ chế thu hồi job quá hạn lease.
5. **RULE-D05 — Toàn vẹn cây hội thoại & quan hệ bạn bè:** Bình luận kiểm tra `parent_id != id`, cùng `post_id`, `depth BETWEEN 0 AND 32`. `friendships` luôn chuẩn hóa `user_low_id < user_high_id`.

---

## 4. Quy chuẩn Lập trình theo Từng Tầng (Coding Standards)

### 4.1. Core Backend — Java 21 + Spring Boot 3.4.5 (`backend/`)
- Tổ chức **package-by-feature** dưới `com.vikids.social.<feature>` theo đúng cây thư mục tại [docs/06-project-structure.md](06-project-structure.md).
- Phân tầng rõ `Controller -> Service -> Repository`; dùng Java `record` cho DTO + Jakarta Validation (`@Valid`, `@NotBlank`...); **không** trả JPA Entity trực tiếp từ Controller.
- Dùng **Constructor Injection**, chuẩn hóa mọi lỗi qua `GlobalExceptionHandler` theo [docs/api-contracts.md](api-contracts.md).
- Không giữ `@Transactional` DB trong lúc đang gọi HTTP sang Python `ai-service` (connect timeout `3s`, read timeout `15s–60s`).

### 4.2. AI Service — Python 3.12 + FastAPI (`ai-service/`)
- Type hints chuẩn Python 3.12 (`str | None`, `list[str]`), `Pydantic v2`, `pydantic-settings`.
- Tách tuyệt đối `app/` (runtime suy luận) khỏi `training/` và `evaluation/` (offline ML).
- Nạp model (ViSoBERT, OCR, Visual Safety pretrained) một lần khi khởi động trong FastAPI `lifespan`, hỗ trợ chuyển `AI_ENGINE_MODE` (`rule_baseline` / `tfidf_svm` / `visobert`) và bật/tắt `ENABLE_VISUAL_SAFETY` qua biến môi trường để dev/test nhanh trên CPU.
- Xử lý an toàn văn bản rỗng, ký tự đặc biệt, chuỗi quá dài và ảnh lỗi/không đọc được chữ (không làm crash server).

### 4.3. Web Frontend — Next.js 15 + TypeScript + Tailwind CSS (`frontend/`)
- Bật TypeScript `strict: true`, không dùng `any`; định nghĩa interface tại `src/lib/types/` khớp chính xác `camelCase` trong [docs/api-contracts.md](api-contracts.md).
- Cài đặt và sử dụng **Tailwind CSS** thống nhất (không trộn inline style tùy tiện), dùng bảng màu badge chuẩn trong `docs/api-contracts.md`.
- Tập trung toàn bộ gọi API vào `src/lib/api-client.ts` & `src/lib/endpoints.ts` dùng `NEXT_PUBLIC_API_BASE_URL`, tự gắn Bearer token và `Idempotency-Key` (UUID v4).
- Đủ 4 trạng thái UI (`loading`, `empty`, `error`, `success`) và **responsive** trên cả Desktop & Mobile (không vỡ cây bình luận lồng nhau hoặc khung chat).

### 4.4. Mobile Android — React Native + Expo + TypeScript + NativeWind (`mobile/`)
- Sử dụng **Expo + Expo Router + TypeScript (`strict: true`, không dùng `any`) + NativeWind**; định nghĩa interface tại `mobile/src/lib/types/` khớp 100% [docs/api-contracts.md](api-contracts.md) và dùng chung 100% REST API hiện có với Web (không tạo bộ API riêng).
- Đọc URL API từ `EXPO_PUBLIC_API_BASE_URL` (`http://10.0.2.2:8080/api/v1` cho Android Emulator; `http://<LAN_IP>:8080/api/v1` cho máy thật). Tuyệt đối **cấm** kết nối PostgreSQL (`:5432`), **cấm** gọi Python AI (`:8000`) và **cấm** chứa `AI_SERVICE_TOKEN`.
- Tập trung toàn bộ lời gọi API tại `mobile/src/lib/api-client.ts` & `endpoints.ts`, lưu JWT an toàn qua `expo-secure-store` (`mobile/src/lib/storage.ts`, không dùng plain `AsyncStorage`), tự gắn `Authorization: Bearer <token>` và `Idempotency-Key` (UUID v4).
- Dùng đồng bộ bảng 6 màu `StatusBadge` từ [docs/api-contracts.md](api-contracts.md), đủ 4 trạng thái UI (`loading`, `empty`, `error`, `success`), kết nối SSE khi ứng dụng đang mở (foreground) qua `mobile/src/hooks/useSseEvents.ts`.
- Chỉ triển khai màn hình cho vai trò người dùng cuối (`USER`); **không xây dựng** Moderator 24/7 Dashboard hay Admin Panel trên Android.

---

## 5. Quy tắc Thực nghiệm & Dữ liệu AI (ML Experiment & Data Rules)

1. **RULE-M01 — Chống Data Leakage:** Chia `train / val / test` cố định seed (`42`) theo nhóm hội thoại/bài đăng (nếu có); chỉ `fit` vectorizer/scaler trên `train`.
2. **RULE-M02 — Đối chứng công bằng & Mapping nhãn rõ ràng:** Ghi rõ quy tắc gộp nhãn dataset (ví dụ ViHSD: `CLEAN -> CLEAN`, `OFFENSIVE + HATE -> TOXIC`) và đánh giá cùng tập test giữa `TF-IDF + LogReg/SVM`, `PhoBERT` và `ViSoBERT` (Precision, Recall, Macro-F1, Confusion Matrix, Latency p50/p95).
3. **RULE-M03 — Phân tích lỗi trọng tâm tiếng Việt & An toàn hình ảnh:** Bắt buộc chạy error analysis trên các nhóm: **teencode/tiếng lóng, bỏ dấu, mỉa mai (sarcasm), trích dẫn/can ngăn, phủ định, nhiễu OCR trên ảnh meme/ảnh chụp màn hình**, và rà soát ngưỡng cảnh báo giả trên ảnh vùng xám (`visual_safety_borderline`).
4. **RULE-M04 — Không commit dữ liệu nặng, ảnh nhạy cảm thật & model weights:** `ai-service/data/`, `ai-service/artifacts/` (`.pt`, `.bin`, `.safetensors`) phải nằm trong `.gitignore`. **Tuyệt đối không lưu ảnh khiêu dâm hoặc bạo lực/máu me thật vào repository**; dùng ảnh minh họa an toàn hoặc mock response cho kiểm thử tự động và demo.

---

## 6. Quy trình Làm việc, Ghi Nhật ký Tiến độ & Tiêu chí Hoàn thành (DoD)

### 6.1. Quy tắc Bắt buộc Ghi Nhật ký Tiến độ (`RULE-W01`)
> **Mỗi khi hoàn thành một task, tính năng, bản sửa lỗi lớn hoặc thí nghiệm AI**, lập trình viên / AI **BẮT BUỘC** cập nhật thêm một mục mới (có ngày giờ, mã task, tóm tắt công việc đã làm, danh sách file thay đổi chính và kết quả kiểm thử) vào tài liệu **[docs/08-progress-log.md](08-progress-log.md)**, đồng thời đánh dấu `[x]` tương ứng trong **[docs/07-implementation-tasks.md](07-implementation-tasks.md)**.

### 6.2. Quy tắc Tự động Cài đặt & Ưu tiên Chuẩn Dự án cho Agent Skills (`RULE-W02`)
> Áp dụng cơ chế **Just-in-Time Skill Installation** đồng bộ 100% với [AGENTS.md](../AGENTS.md) và [docs/07-implementation-tasks.md](07-implementation-tasks.md):
1. **Kiểm tra trước khi code:** Khi bắt đầu một task kích hoạt (`P2-01` → `.agents/skills/ui-ux-pro-max/`, `P2-02` → `.agents/skills/postgres-best-practices/`, `P2-04` → `.agents/skills/java-springboot/`, `P4-06` → `.agents/skills/fastapi/`, `P7-01` → `.agents/skills/expo/` & `.agents/skills/react-native-skills/`), AI Agent bắt buộc kiểm tra sự tồn tại của `.agents/skills/<tên-skill>/SKILL.md`.
   - Nếu **chưa có**: tự động tải/cài đúng thư mục skill theo nguồn GitHub quy định (không kéo thừa toàn bộ kho chứa), xác nhận tồn tại `SKILL.md` rồi mới viết code.
   - Nếu **đã có** (hoặc ở các task nối tiếp cùng tầng như `P2-06`, `P2-12`, `P7-02`..`P7-05`): đọc và áp dụng trực tiếp.
2. **Không làm nhiễu Git/PR:** Thư mục `.agents/skills/` đã được đưa vào `.gitignore` để không commit lẫn skill tải từ repo ngoài vào các nhánh `feat/*`.
3. **Thứ tự ưu tiên (Override Rule):** Mọi quy chuẩn trong [AGENTS.md](../AGENTS.md) và `docs/*` **luôn ưu tiên cao hơn** khuyến nghị của skill bên ngoài:
   - Giữ nguyên định dạng JSON lỗi `{ "error", "message", "timestamp" }` của [docs/api-contracts.md](api-contracts.md) (không đổi sang `ProblemDetail` RFC 7807).
   - Giữ nguyên bảng 6 màu `StatusBadge` trong [docs/api-contracts.md](api-contracts.md), cây thư mục [docs/06-project-structure.md](06-project-structure.md), và không chỉnh sửa `V1__init_schema.sql`.
   - Giữ nguyên nguyên tắc `advisory-only` AI (`RULE-A01`), DM Privacy (`RULE-S07`), và ranh giới cấm Frontend/Mobile gọi thẳng Python AI (`:8000`) hay PostgreSQL (`:5432`).

### 6.3. Quy ước Nhánh & Commit
- Nhánh: `main` (ổn định), `dev`, `feat/<tầng>-<tên>`, `fix/<tầng>-<tên>`, `ml/<thí-nghiệm>`, `docs/<chủ-đề>`.
- Commit (Conventional Commits): `<type>(<scope>): <mô tả>` với `scope` gồm `backend`, `frontend`, `mobile`, `ai`, `db`, `docs`, `ops` (VD: `feat(backend): add post like and share endpoints`, `feat(mobile): setup Expo Router and NativeWind (P7-01)`).

### 6.4. Tiêu chí Hoàn thành (Definition of Done — DoD)
Một task chỉ được đánh dấu `[x]` khi đạt đủ:
1. Kiểm thử tự động xanh:
   - Backend: `cd backend` → `.\mvnw.cmd test`
   - AI Service: `cd ai-service` → `pytest`
   - Web Frontend: `cd frontend` → `npm run build`
   - Mobile Android: `cd mobile` → `npx tsc --noEmit` (và `npx expo export --platform android` khi kiểm tra đóng gói)
2. Không vi phạm các quy tắc Mục 1–5 (đặc biệt RBAC, Advisory AI, DM Privacy, Audit Log, Secrets).
3. Nếu thay đổi schema/API/cấu trúc thư mục → cập nhật đồng bộ `03-database-design.md`, `api-contracts.md`, `06-project-structure.md`.
4. **Đã ghi nhật ký tiến độ vào [docs/08-progress-log.md](08-progress-log.md)** và đánh dấu `[x]` vào [docs/07-implementation-tasks.md](07-implementation-tasks.md).
