# ViKids Platform

**ViKids** là **mạng xã hội an toàn dành cho trẻ em Việt Nam** (đăng bài, ảnh, thả tim, bình luận đa cấp, chia sẻ, kết bạn/chặn, nhắn tin 1–1, **nhóm chat & nhóm cộng đồng không giới hạn thành viên**), bảo vệ trẻ em khỏi ngôn từ độc hại, bắt nạt mạng lặp lại, hình ảnh/meme chứa chữ phản cảm, nội dung NSFW & bạo lực nhờ tích hợp **AI kiểm duyệt đa phương thức theo ngữ cảnh** tập trung vào 3 trọng tâm (**Văn bản**, **Hình ảnh — OCR chữ trên ảnh/meme & Visual Safety nhận diện ảnh khiêu dâm/bạo lực**, và **Ngữ cảnh hội thoại & công kích lặp lại**) kết hợp **đội ngũ kiểm duyệt viên con người người Việt 24/7** xử lý các trường hợp ngữ cảnh phức tạp (mỉa mai, tiếng lóng, ảnh vùng xám, hội thoại kéo dài và chuỗi bình luận công kích).

- **Cơ chế 100% Publish-First, `ProfanityMasker` & Policy Engine `v1.0` (5 mức):** Bài viết (kể cả bài có ảnh, bài chia sẻ, bài trong nhóm cộng đồng) và bình luận được **hiển thị công khai ngay lập tức (`PUBLISHED`)** kèm lớp `ProfanityMasker` che nhanh từ thô tục nặng sang `***` ở tầng DTO cho `USER`/`GUEST` (DB, AI & Moderator luôn giữ nguyên bản gốc), AI hậu kiểm bất đồng bộ (`advisory-only`). Với nội dung **thuần văn bản**: `REVIEW` giữ `PUBLISHED` + `QUEUED`, `HIGH` (`0.70 <= caption_or_text < 0.90` / repeated harassment — gồm cả bài có ảnh sạch kèm caption chữ `HIGH`) chuyển `PUBLISHED_FLAGGED` + `QUEUED`, còn **văn bản thuần / caption & OCR bài viết** đạt `CRITICAL` (`>= 0.90`, khi Visual Safety `< 0.85`) tự rút tạm `HELD_FOR_REVIEW` + `QUEUED`. **Thống nhất cho TẤT CẢ ảnh người dùng upload (`media_files` — cả Bài viết lẫn Chat `DIRECT`/`GROUP`):** mức **`HIGH`** ở **bất kỳ nhánh ảnh nào** (Visual Safety `0.70–0.85` **hoặc** chữ OCR trên ảnh `0.70–0.90`) đều chuyển **`HELD_FOR_REVIEW` + khung mờ cứng** (*"Ảnh đang được kiểm duyệt viên ưu tiên kiểm tra"*, tuyệt đối không có nút nhấn xem, chặn tải `403/404` với mọi User/Guest) + **`review_status = QUEUED`** (`W_tier = 60`, Auto-Dispatch) để Moderator chốt `APPROVE` (gỡ khung mờ cứng) hay `HIDE` (xóa mềm); mức **`CRITICAL`** ảnh (`visual_nsfw >= 0.85` hoặc `visual_violence >= 0.85`, và `ocr >= 0.90` với ảnh chat) tự động **xóa mềm ngay (`HIDDEN`, `NOT_REQUIRED`)**, chỉ giữ bằng chứng kín cho `audit_logs` & `Appeal` nếu AI nhầm. **Báo cáo từ người dùng (`POST /api/v1/reports` — hỗ trợ đủ 5 loại `POST`, `COMMENT`, `DIRECT_MESSAGE`, `USER`, `GROUP`) tuyệt đối không tự ẩn bài, không tự khóa tài khoản hay tự đình chỉ nhóm** (chống triệt để Report Bombing), chỉ tăng `report_count`, đẩy `QUEUED` và nâng `priority_score` để Moderator 24/7 ưu tiên duyệt (Moderator được phép khóa trực tiếp tài khoản `USER` thường vi phạm `SUSPEND_USER` — cấm khóa `MODERATOR`/`ADMIN`/chính mình — và đình chỉ/khôi phục Nhóm cộng đồng vi phạm `SUSPEND_GROUP`/`RESTORE_GROUP` có lý do & Audit Log).
- **Bảo vệ ảnh trong Tin nhắn 1–1 / Nhóm chat (`RULE-S07`), Xóa EXIF/GPS 100% & Nén ảnh 2 lớp:** Chỉ bạn bè (`ACCEPTED`) mới được nhắn tin 1–1 (`DIRECT`) hoặc mời vào Nhóm chat (`GROUP` — không giới hạn thành viên, mời tối đa `50` người/lượt); giữ nguyên Preset whitelist tĩnh an toàn cho `avatarUrl`/`coverUrl`/`interests` (không lưu `media_files`), **100% ảnh tải lên (kể cả `<= 5MB`) được xóa sạch EXIF/GPS** và tự động nén 2 lớp từ trần DoS `20MB` xuống lưu trữ `IMAGE` ≤ `5MB`. Tin nhắn thuần văn bản không quét AI tự động (`PUBLISHED` + `NOT_REQUIRED`); ảnh chat `LOW`/`REVIEW`/`UNKNOWN` giữ `PUBLISHED` + `NOT_REQUIRED`, ảnh chat `CRITICAL` tự xóa mềm `HIDDEN` + `NOT_REQUIRED` (Zero-Human-Eyes); riêng ảnh chat **`HIGH`** (Visual Safety hoặc OCR) lập tức chuyển **`HELD_FOR_REVIEW` + khung mờ cứng + `QUEUED`** để Moderator duyệt ưu tiên nhưng **chỉ xem đúng ảnh bị gắn cờ đó — tuyệt đối không mở 10 tin nhắn văn bản xung quanh** (cửa sổ 10 tin ngữ cảnh chỉ mở khi có `Report` hoặc `Appeal`).
- **Hàng chờ Kiểm duyệt 24/7 ưu tiên theo tác động (`priority_score`), Chuẩn hóa RBAC hệ thống & Phân quyền nhóm Lớp 3, Chống spam 5 lớp:** Hàng chờ kiểm duyệt (`queue`, `queue/next`, Auto-Dispatch theo trạng thái trực `ON_DUTY`/`OFF_DUTY`) sắp xếp theo **`ORDER BY priority_score DESC, created_at ASC`** dựa trên mức rủi ro, **lượt báo cáo hợp lệ (`effective_report_count`, trần `<= 100` điểm)**, **lượt xem (`view_count`)** và thời gian chờ, kết hợp **Chống spam 5 lớp trên Spring Cache (`Caffeine` → `Redis 7`)**. Phân quyền hệ thống được chuẩn hóa qua cụm 3 bảng khóa tự nhiên **`roles (code PK)` — `user_roles (PK (user_id, role_code))` — `permissions (PK (role_code, function_code, command_code))`** (kiểm tra fail-closed tại Backend, mỗi tài khoản 1 vai trò hiệu lực tại một thời điểm, ba vai trò **`USER`**, **`MODERATOR`**, **`ADMIN`** tách biệt hoàn toàn theo `RULE-S01`, chỉ dùng chung cụm Xác thực phiên); đồng thời phân quyền nội bộ Lớp 3 cho **Nhóm chat & Nhóm cộng đồng** chuẩn hóa bằng cụm 4 bảng khóa tự nhiên ở `V3` (**`conversation_roles` / `conversation_role_permissions`** 10 quyền & **`group_roles` / `group_role_permissions`** 13 quyền, giữ nguyên `RULE-S07`).

> **Trạng thái hiện tại (Hoàn thành Chặng 1–3 — tag `v0.3.0-phase3`, sẵn sàng Chặng 4 `P4-00` mTLS & AI Text):** Đã hoàn thiện khung đa nền tảng (**Next.js 15 Web + Tailwind CSS + `StatusBadge` + Realtime SSE + `HardBlurPlaceholder`**, **Java Spring Boot 3.4.5** với Auth/JWT + RBAC + Social/Groups/Chat + Media strip EXIF/GPS + Async Moderation Worker + Policy Engine `v1.0` + `PriorityScoreService`, **Python FastAPI** stub, **PostgreSQL 16 Docker** với Flyway `V1`–`V3` đạt **27/29 bảng** — lộ trình **29 bảng** `V1`–`V5`: `V1` 6 → `V2` 15 → `V3` 27 → `V4` 28 → `V5` 29), thiết lập **GitHub Actions CI (`CI Gate`)**, **Dependabot (`monthly`)** và **Pytest nền** cho `ai-service`, cùng đặc tả đầy đủ cho **Ứng dụng Android (`mobile/`, React Native / Expo — Chặng 7)**. Xem chi tiết tiến độ tại [docs/08-progress-log.md](docs/08-progress-log.md).

## 1. Kiến trúc tổng thể

```text
[ Web: Next.js 15 + Tailwind CSS (:3000) ]       [ Android: React Native / Expo (mobile/) ]
  • Social Web (Feed, Post, Nhóm, Chat 1–1/Nhóm)   • Social Mobile App (USER role only)
  • Moderation 24/7 Dashboard & Admin Panel        • Feed, Post, Nhóm, Chat 1–1/Nhóm, Report/Appeal
                       │                                            │
                       └───────────┬────────────────────────────────┘
                                   │ REST API (JSON + JWT) & Realtime SSE (One-time Ticket)
                                   ▼
[ Java 21 + Spring Boot 3.4.5 Social API (:8080) ] ──────► [ PostgreSQL 16 (:5432) — 29 bảng ]
  • Auth/RBAC (roles/user_roles/permissions), Publish-First    └──► [ Spring Cache (Caffeine → Redis 7) ]
  • Policy Engine v1.0 (5 mức), Chống spam 5 lớp, Audit Logs         • Rate Limit, Cooldown, JWT Blacklist, RBAC Cache, SSE Ticket
  • Moderation Worker, PriorityScoreService, Auto-Dispatch (ON_DUTY)
            │ Internal HTTPS / mTLS (TLS 1.3, P4-00) + Bearer Token + X-Request-Id (Advisory-Only)
            ▼
[ Python 3.12 + FastAPI AI Service (:8000) ]
  ├── Văn bản (Text): Baseline TF-IDF+SVM / ViSoBERT / PhoBERT + Lexicon từ cấm/tiếng lóng
  ├── Hình ảnh (OCR & Visual Safety): OCR chữ tiếng Việt (PaddleOCR / VietOCR) + Kiểm duyệt ảnh khiêu dâm (NSFW) & bạo lực (CLIP / SigLIP / ViT pretrained)
  └── Ngữ cảnh & Bắt nạt (Context): Context-aware + Target Identification + Repeated Harassment
```

## 2. Bộ tài liệu Dự án (`docs/` & `AGENTS.md`)

- [AGENTS.md](AGENTS.md) — Quy tắc bắt buộc cho lập trình viên & AI Coding Agent
- [docs/architecture.md](docs/architecture.md) — Kiến trúc tổng thể, AI Text / Image (OCR & Visual Safety) / Context & Kiểm duyệt viên 24/7
- [docs/01-srs-and-use-cases.md](docs/01-srs-and-use-cases.md) — Đặc tả yêu cầu (SRS), Use Cases (Social + AI + Mod 24/7) & Ma trận RBAC
- [docs/02-business-flows.md](docs/02-business-flows.md) — Luồng nghiệp vụ (100% Publish-First), State Machine, Policy `v1.0` (5 mức), `priority_score` & Auto-Dispatch 24/7
- [docs/03-database-design.md](docs/03-database-design.md) — Thiết kế cơ sở dữ liệu PostgreSQL 16 (29 bảng, ERD, Index & Flyway `V1`–`V5`)
- [docs/04-api-contracts.md](docs/04-api-contracts.md) — Đặc tả giao kèo REST API (đủ JSON), Admin, SSE & Internal AI Contract
- [docs/05-project-rules.md](docs/05-project-rules.md) — Quy tắc kiến trúc, bảo mật, chuẩn code, thực nghiệm AI & DoD
- [docs/06-project-structure.md](docs/06-project-structure.md) — Cây thư mục hiện tại và cấu trúc đích đầy đủ của dự án
- [docs/07-implementation-tasks.md](docs/07-implementation-tasks.md) — Danh sách task triển khai chi tiết theo 8 chặng & tiêu chí nghiệm thu
- [docs/08-progress-log.md](docs/08-progress-log.md) — Nhật ký tiến độ tích lũy (cập nhật sau mỗi task hoàn thành)
- [docs/git-workflow.md](docs/git-workflow.md) — Quy trình Git chuẩn công ty (3 nhịp độ làm việc, PR, Release & Backup/Rollback)

## 3. Cấu trúc thư mục chính

- `backend/` — Dịch vụ nghiệp vụ mạng xã hội & kiểm duyệt (Java 21, Spring Boot 3.4.5, JPA, Flyway, PostgreSQL).
- `ai-service/` — Dịch vụ suy luận AI độc lập `advisory-only` và mã nguồn huấn luyện/đánh giá (Python 3.12, FastAPI, Pydantic v2).
- `frontend/` — Giao diện Social Web & Bàn làm việc Kiểm duyệt viên 24/7 / Admin (Next.js 15 App Router, TypeScript, Tailwind CSS).
- `mobile/` — Ứng dụng di động Android cho người dùng cuối (React Native, Expo, Expo Router, TypeScript, NativeWind — triển khai ở Chặng 7).
- `docs/` — Toàn bộ tài liệu thiết kế, quy chuẩn, kế hoạch triển khai và nhật ký tiến độ.
- `.github/` — Mẫu PR, GitHub Actions CI (`workflows/ci.yml` kèm Guardrails & `CI Gate`) và cấu hình Dependabot (`dependabot.yml`).
- `docker-compose.yml` — Khởi chạy PostgreSQL 16 và Adminer (quản trị DB qua web tại cổng `8081`).

## 4. Hướng dẫn chạy nhanh (Local)

### Bước 1: Khởi chạy PostgreSQL 16 (Docker — Bắt buộc từ Chặng 2)
```powershell
docker compose up -d
```
*(Lưu ý: Từ **Chặng 2 trở đi**, các migration `V2`–`V5` dùng tính năng đặc thù PostgreSQL như `pg_trgm`, Partial Index `WHERE ...`, `JSONB` và `FOR UPDATE SKIP LOCKED`, nên cả cấu hình mặc định lẫn `application-local.yml` đều kết nối trực tiếp **PostgreSQL 16 Docker** — không dùng H2.)*

### Bước 2: Chạy Python AI Service (cổng `8000`)
```powershell
cd ai-service
python -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install -r requirements.txt
uvicorn app.main:app --reload --port 8000
```
*(Swagger UI của AI Service sẵn có tại `http://localhost:8000/docs` — hỗ trợ nút **Authorize** bằng `AI_SERVICE_TOKEN`. Khi chạy kiểm thử/lint cục bộ, cài thêm công cụ dev bằng `pip install -r requirements-dev.txt`, sau đó chạy `ruff check app tests` và `python -m pytest -v`.)*

**Chạy chế độ mTLS (từ Chặng 4 — `P4-00`, kênh nội bộ TLS 1.3 + Internal CA):**
1. Từ thư mục gốc dự án, sinh bộ chứng chỉ Internal CA cục bộ vào thư mục `certs/` *(đã nằm trong `.gitignore`, không commit)*:
   ```powershell
   .\scripts\generate-mtls-certs.ps1
   ```
2. Khởi chạy AI Service ở chế độ mTLS (`--ssl-cert-reqs 2` tương đương `ssl.CERT_REQUIRED`):
   ```powershell
   cd ai-service
   uvicorn app.main:app --port 8000 --ssl-keyfile ../certs/ai-service.key --ssl-certfile ../certs/ai-service.crt --ssl-ca-certs ../certs/ca.crt --ssl-cert-reqs 2
   ```
   Đồng thời bật `vikids.ai.mtls.enabled=true` (và trỏ `vikids.ai.base-url=https://localhost:8000` kèm cấu hình `key-store` / `trust-store`) ở phía Backend (`:8080`).

### Bước 3: Chạy Java Spring Boot Backend (cổng `8080`)
```powershell
cd backend
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local"
```
*(Chạy với profile `local` để dùng chung PostgreSQL 16 Docker, tự seed 5 tài khoản mẫu và **bật Swagger UI** tại `http://localhost:8080/swagger-ui/index.html` cùng OpenAPI JSON tại `http://localhost:8080/v3/api-docs`. Nếu chạy mặc định `.\mvnw.cmd spring-boot:run` không gắn `local`/`dev`, Swagger/OpenAPI tắt theo cơ chế fail-closed và trả `401 UNAUTHORIZED`.)*

### Bước 4: Chạy Next.js Frontend (cổng `3000`)
```powershell
cd frontend
npm install
npm run dev
```

**Các URL truy cập nhanh khi chạy local:**
- **Web App (Next.js):** `http://localhost:3000`
- **Backend Swagger UI (chỉ khi chạy profile `local`/`dev`):** `http://localhost:8080/swagger-ui/index.html` *(OpenAPI JSON: `http://localhost:8080/v3/api-docs`)*
- **AI Service Swagger UI (FastAPI):** `http://localhost:8000/docs`
- **Adminer (PostgreSQL 16 Web UI):** `http://localhost:8081`

### Bước 5: Chạy Ứng dụng Android — Mobile (`mobile/`, từ Chặng 7)
```powershell
cd mobile
npm install
npx expo start --android
```
*(Cấu hình `EXPO_PUBLIC_API_BASE_URL=http://10.0.2.2:8080/api/v1` cho Android Emulator hoặc `http://<LAN_IP>:8080/api/v1` cho máy Android thật cùng mạng Wi-Fi.)*
