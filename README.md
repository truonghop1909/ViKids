# ShieldVI Platform

Nền tảng mạng xã hội tiếng Việt tích hợp **AI kiểm duyệt nội dung độc hại, hình ảnh vi phạm tiêu chuẩn cộng đồng & bắt nạt trực tuyến** tập trung vào 3 trọng tâm (**Văn bản**, **Hình ảnh — OCR chữ trên ảnh/meme & Visual Safety nhận diện ảnh khiêu dâm/bạo lực**, và **Ngữ cảnh hội thoại & công kích lặp lại**) kết hợp **đội ngũ kiểm duyệt viên con người người Việt 24/7** xử lý các trường hợp ngữ cảnh phức tạp (mỉa mai, tiếng lóng, ảnh vùng xám, hội thoại kéo dài và chuỗi bình luận công kích).

> **Trạng thái hiện tại (Giai đoạn 1 — Base Project & Đồng bộ Tài liệu):** Đã khởi tạo kiến trúc khung 3 tầng (**Next.js 15**, **Java Spring Boot 3.4.5**, **Python FastAPI**, **PostgreSQL 16 Docker**) kèm bộ tài liệu thiết kế đồng bộ sẵn sàng triển khai từ Chặng 2. Xem chi tiết tiến độ tại [docs/08-progress-log.md](docs/08-progress-log.md).

## 1. Kiến trúc tổng thể

```text
[ Next.js 15 + Tailwind CSS Frontend (:3000) ]
  • Social Web: Feed, Post + Ảnh, Like, Comment Tree, Share, Friends/Block, Chat 1–1
  • Moderation 24/7 Dashboard & Admin Panel
            │ REST API (JSON + JWT) & Realtime SSE (One-time Ticket)
            ▼
[ Java 21 + Spring Boot 3.4.5 Social API (:8080) ] ──────► [ PostgreSQL 16 (:5432) ]
  • Auth/RBAC, Social Core, Policy Engine v1.0, Moderation Worker, Audit Logs
            │ Internal REST (Bearer Token, Advisory-Only)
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
- [docs/02-business-flows.md](docs/02-business-flows.md) — Luồng nghiệp vụ, State Machine, Policy `v1.0` & Quyết định kỹ thuật
- [docs/03-database-design.md](docs/03-database-design.md) — Thiết kế cơ sở dữ liệu PostgreSQL 16 (18 bảng, ERD, Index & Flyway `V1`–`V4`)
- [docs/api-contracts.md](docs/api-contracts.md) — Đặc tả giao kèo REST API (đủ JSON), Admin, SSE & Internal AI Contract
- [docs/05-project-rules.md](docs/05-project-rules.md) — Quy tắc kiến trúc, bảo mật, chuẩn code, thực nghiệm AI & DoD
- [docs/06-project-structure.md](docs/06-project-structure.md) — Cây thư mục hiện tại và cấu trúc đích đầy đủ của dự án
- [docs/07-implementation-tasks.md](docs/07-implementation-tasks.md) — Danh sách task triển khai chi tiết theo 7 chặng & tiêu chí nghiệm thu
- [docs/08-progress-log.md](docs/08-progress-log.md) — Nhật ký tiến độ tích lũy (cập nhật sau mỗi task hoàn thành)
- [docs/git-workflow.md](docs/git-workflow.md) — Quy trình Git chuẩn công ty (3 nhịp độ làm việc, PR, Release & Backup/Rollback)

## 3. Cấu trúc thư mục chính

- `backend/` — Dịch vụ nghiệp vụ mạng xã hội & kiểm duyệt (Java 21, Spring Boot 3.4.5, JPA, Flyway, PostgreSQL).
- `ai-service/` — Dịch vụ suy luận AI độc lập `advisory-only` và mã nguồn huấn luyện/đánh giá (Python 3.12, FastAPI, Pydantic v2).
- `frontend/` — Giao diện Social Web & Bàn làm việc Kiểm duyệt viên 24/7 (Next.js 15 App Router, TypeScript, Tailwind CSS).
- `docs/` — Toàn bộ tài liệu thiết kế, quy chuẩn, kế hoạch triển khai và nhật ký tiến độ.
- `docker-compose.yml` — Khởi chạy PostgreSQL 16 và Adminer (quản trị DB qua web tại cổng `8081`).

## 4. Hướng dẫn chạy nhanh (Local)

### Bước 1: Khởi chạy PostgreSQL (Docker)
```powershell
docker compose up -d
```
*(Nếu chưa bật Docker, có thể chạy Backend với profile `local` dùng H2 ở Bước 3.)*

### Bước 2: Chạy Python AI Service (cổng `8000`)
```powershell
cd ai-service
python -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install -r requirements.txt
uvicorn app.main:app --reload --port 8000
```

### Bước 3: Chạy Java Spring Boot Backend (cổng `8080`)
- **Với PostgreSQL (Docker):**
```powershell
cd backend
.\mvnw.cmd spring-boot:run
```
- **Hoặc chạy nhanh không cần Docker (profile `local`):**
```powershell
cd backend
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local"
```

### Bước 4: Chạy Next.js Frontend (cổng `3000`)
```powershell
cd frontend
npm install
npm run dev
```

Mở trình duyệt tại `http://localhost:3000`.
