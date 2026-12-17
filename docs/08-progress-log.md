# 08. Nhật ký Tiến độ Dự án (Progress Log)

Tài liệu sống (living log) ghi nhận toàn bộ kết quả đã thực hiện qua từng phiên làm việc của dự án **ShieldVI**.

> **Quy tắc bắt buộc (`RULE-W01`):** Sau mỗi task / tính năng / bản sửa lỗi / thí nghiệm AI hoàn tất và kiểm thử xanh, **bắt buộc** thêm một mục mới lên đầu phần **Lịch sử Cập nhật** theo đúng mẫu chuẩn bên dưới (mới nhất ở trên cùng).

---

## Mẫu ghi nhận chuẩn (Template)

```markdown
### [YYYY-MM-DD HH:mm] — <Mã Task> — <Tiêu đề ngắn gọn>
- **Phạm vi / Tầng:** `BE` / `AI` / `FE` / `DB` / `ML` / `DOC` / `OPS`
- **Đã hoàn thành:**
  - Mô tả ngắn gọn các tính năng / thay đổi chính.
- **Tệp thay đổi chính:**
  - `đường/dẫn/tệp_1`
  - `đường/dẫn/tệp_2`
- **Kết quả kiểm thử / xác minh:**
  - VD: `mvnw test` (PASS), `pytest` (PASS), `npm run build` (PASS).
- **Bước tiếp theo:**
  - Mã task kế tiếp dự kiến thực hiện.
```

---

## Lịch sử Cập nhật

### [2026-12-17 10:12] — `P1-05` — Bổ sung Kiểm duyệt An toàn Hình ảnh (Visual Safety: NSFW & Bạo lực) & Đồng bộ 11 tài liệu
- **Phạm vi / Tầng:** `DOC`
- **Đã hoàn thành:**
  - Mở rộng nhánh Hình ảnh trong 3 trọng tâm AI thành **OCR chữ tiếng Việt + Visual Safety (NSFW khiêu dâm & Violence/Gore bạo lực/máu me)** dùng mô hình pretrained (`CLIP`/`SigLIP` zero-shot hoặc kết hợp `Falconsai/nsfw_image_detection`/`NudeNet`, không cần tự thu thập/train dataset nhạy cảm).
  - Bổ sung cột `visual_safety_json` (`JSONB`) vào bảng `post_media` (12 cột) để lưu `nsfw_score`, `violence_score`, `labels`, `model_version` ở Flyway `V2__social_moderation_core.sql`.
  - Mở rộng giao kèo `/api/v1/moderate/multimodal`: `source_scores` gồm 4 nguồn (`caption_or_text`, `ocr`, `visual_nsfw`, `visual_violence`), bổ sung `visual_safety` trong `extracted_media` và tín hiệu `nsfw_detected`, `violence_detected`, `visual_safety_borderline`.
  - Cập nhật **Policy Engine (`v1.0`)**: ảnh có `visual_nsfw >= 0.35` hoặc `visual_violence >= 0.35` luôn được tạm giữ `HELD_FOR_REVIEW` (không lộ lên Feed công khai) và đẩy vào Hàng chờ Kiểm duyệt 24/7; cập nhật `MediaEvidenceViewer` làm mờ ảnh mặc định (*blur + nhấn để xem*).
  - Mở rộng `humanLabel` thêm `NSFW_SEXUAL`, `VIOLENCE_GORE` và `edgeCaseTags` thành 8 thẻ chuẩn (thêm `visual_safety_borderline`); bổ sung `visual_safety.py` vào cây thư mục và tách task `P6-01`..`P6-05` ở Chặng 6 kèm quy tắc `RULE-M04` cấm lưu ảnh nhạy cảm thật vào repository.
- **Tệp thay đổi chính:**
  - `AGENTS.md`
  - `README.md`
  - `docs/architecture.md`
  - `docs/01-srs-and-use-cases.md`
  - `docs/02-business-flows.md`
  - `docs/03-database-design.md`
  - `docs/api-contracts.md`
  - `docs/05-project-rules.md`
  - `docs/06-project-structure.md`
  - `docs/07-implementation-tasks.md`
  - `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Đối chiếu chéo toàn bộ 11 tài liệu cho các từ khóa (`visual_safety`, `visual_nsfw`, `visual_violence`, `NSFW_SEXUAL`, `VIOLENCE_GORE`, `visual_safety_borderline`, `8 thẻ`, `12 cột`) — đồng bộ 100%, không còn sót mâu thuẫn.
- **Bước tiếp theo:**
  - Bắt đầu Chặng 2: `P2-01` (cài Tailwind CSS cho Frontend) và `P2-02` / `P2-03` (viết Flyway `V2__social_moderation_core.sql` có `visual_safety_json` & `V3__social_interactions_and_chat.sql`).

### [2026-12-16 08:30] — `P1-05` — Tinh gọn phạm vi AI về 3 trọng tâm (Text, Image OCR, Context) & Đồng bộ 11 tài liệu
- **Phạm vi / Tầng:** `DOC`
- **Đã hoàn thành:**
  - Thu gọn phạm vi kiểm duyệt AI hiện tại về đúng **3 trọng tâm cốt lõi**: **Văn bản (Text)**, **Hình ảnh (OCR chữ tiếng Việt trên ảnh/meme/ảnh chụp màn hình)** và **Ngữ cảnh hội thoại (Context & Repeated Harassment)** — kết hợp **Đội ngũ Kiểm duyệt viên con người người Việt 24/7**.
  - Đưa các nhánh đa phương tiện ngoài hình ảnh vào mục *"Ngoài phạm vi / Hướng phát triển tương lai"* ở `docs/01-srs-and-use-cases.md` và `docs/architecture.md`.
  - Chuẩn hóa bảng `post_media` còn đúng 11 cột (`media_type` chỉ nhận `'IMAGE'`, giữ `ocr_text`, `ocr_boxes_json`); chuẩn hóa `POST /api/v1/media/upload` chỉ nhận ảnh (`image/jpeg`, `image/png`, `image/webp` ≤ `5MB`); chuẩn hóa timeout đọc AI `15s–60s`.
  - Chuẩn hóa giao kèo `/api/v1/moderate/multimodal` chỉ nhận `IMAGE`, `source_scores` chỉ gồm 2 nguồn (`caption_or_text`, `ocr`), và `edge_case_tags` gồm đúng 7 thẻ chuẩn (`sarcasm`, `slang_teencode`, `long_thread_context`, `coordinated_harassment`, `quote_or_defense`, `ocr_meme`, `false_positive_ai`).
  - Tinh gọn `ai-service/app/pipelines/multimodal/` còn `ocr_extractor.py` và `multimodal_fusion.py`; cập nhật `MediaEvidenceViewer.tsx` và viết lại gọn gàng Chặng 6 (`P6-01`..`P6-04`) cùng `P7-02`, `P7-03`.
- **Tệp thay đổi chính:**
  - `AGENTS.md`
  - `README.md`
  - `docs/architecture.md`
  - `docs/01-srs-and-use-cases.md`
  - `docs/02-business-flows.md`
  - `docs/03-database-design.md`
  - `docs/api-contracts.md`
  - `docs/05-project-rules.md`
  - `docs/06-project-structure.md`
  - `docs/07-implementation-tasks.md`
  - `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Đã kiểm tra quét toàn văn (grep) trên cả 11 tệp đảm bảo không còn sót tham chiếu ngoài mục *"Ngoài phạm vi / Hướng phát triển tương lai"*.
- **Bước tiếp theo:**
  - Bắt đầu Chặng 2: `P2-01` (cài Tailwind CSS cho Frontend) và `P2-02` / `P2-03` (viết Flyway `V2__social_moderation_core.sql` & `V3__social_interactions_and_chat.sql`).

### [2026-12-16 00:20] — `P1-05` — Đồng bộ hóa bộ tài liệu thiết kế, bổ sung Social Core & Mod 24/7
- **Phạm vi / Tầng:** `DOC`
- **Đã hoàn thành:**
  - Đồng bộ hóa 100% tham chiếu tệp, package, 18 bảng CSDL và giao kèo API giữa `AGENTS.md`, `README.md` và toàn bộ thư mục `docs/`.
  - Bổ sung nhóm tính năng mạng xã hội: Thả tim (`post_likes`, `comment_likes`), Chia sẻ bài viết (`shared_post_id`), Kết bạn & Chặn bảo vệ (`friendships`), Nhắn tin riêng tư 1–1 (`conversations`, `direct_messages`) kèm quy tắc quyền riêng tư DM (`RULE-S07`).
  - Chốt đầy đủ quyết định kỹ thuật (JWT Auth, One-time SSE Ticket, Policy Engine `v1.0` định lượng, bảng API Admin, schema JSON Request/Response chuẩn, cài Tailwind CSS ở Chặng 2, sửa constraint `ck_jobs_status` ở `V2`, tài khoản seed dev).
  - Thiết lập quy tắc bắt buộc `RULE-W01` ghi nhật ký tiến độ vào `docs/08-progress-log.md` sau mỗi task hoàn thành.
- **Tệp thay đổi chính:**
  - `AGENTS.md`, `README.md`, `docs/architecture.md`, `docs/01-srs-and-use-cases.md`, `docs/02-business-flows.md`, `docs/03-database-design.md`, `docs/api-contracts.md`, `docs/05-project-rules.md`, `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md` (tạo mới).
- **Kết quả kiểm thử / xác minh:**
  - Đối chiếu chéo toàn bộ tham chiếu tệp, enum, tên bảng và tên endpoint giữa 11 tài liệu — không còn mâu thuẫn.
- **Bước tiếp theo:**
  - Tinh gọn phạm vi AI và triển khai Chặng 2.

### [2026-12-15] — `P1-01` .. `P1-04` — Khởi tạo Base Project 3 tầng (Giai đoạn 1)
- **Phạm vi / Tầng:** `OPS`, `BE`, `AI`, `FE`, `DB`
- **Đã hoàn thành:**
  - Khởi tạo `docker-compose.yml` chạy PostgreSQL 16 và Adminer.
  - Khởi tạo Core Backend Java 21 + Spring Boot 3.4.5 (`backend/`), Flyway `V1__init_schema.sql` (6 bảng nền), `GET /api/v1/health` và `POST /api/v1/moderation/preview`.
  - Khởi tạo Python 3.12 + FastAPI AI Service (`ai-service/`), xác thực Bearer Token constant-time (`hmac.compare_digest`), `GET /health`, `POST /api/v1/moderate` mẫu.
  - Khởi tạo Frontend Next.js 15 App Router + React 19 + TypeScript (`frontend/`) với màn hình kiểm tra kết nối 3 tầng và thử nghiệm kiểm duyệt mẫu.
- **Tệp thay đổi chính:**
  - `docker-compose.yml`, `backend/**`, `ai-service/**`, `frontend/**`.
- **Kết quả kiểm thử / xác minh:**
  - Khung dự án 3 tầng khởi chạy và kết nối thông suốt giữa Next.js (`:3000`) → Spring Boot (`:8080`) → FastAPI (`:8000`) & DB.
- **Bước tiếp theo:**
  - Hoàn thiện & đồng bộ bộ tài liệu thiết kế (`P1-05`).
