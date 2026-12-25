---
name: vikids-code-review
description: >-
  Perform an independent, read-only code review of git diff and newly created files
  for ViKids Platform tasks (P2-xx..P8-xx) in a fresh conversation against AGENTS.md
  and docs/02..08. Use when the user asks to review code, review git diff, audit a
  completed task, or run a pre-PR review on this repository.
---

# ViKids Independent Code Review Checklist

Dùng skill này trong **một conversation mới (tách biệt với phiên viết code)** để đánh giá khách quan toàn bộ thay đổi của một Task trước khi Push / mở Pull Request vào `dev`.

> **Nguyên tắc mặc định:** Phiên review là **chỉ đọc (read-only)** — không tự sửa mã nguồn, không chạy `git add`/`git commit` trừ khi người dùng yêu cầu rõ sau khi chốt báo cáo.

---

## Bước 1 — Thu thập đầy đủ thay đổi (không bỏ sót file mới)

1. Kiểm tra trạng thái nhánh và toàn bộ file sửa đổi/mới tạo (PowerShell 5.1):
   - `git branch --show-current`
   - `git status --short`
2. Lấy đầy đủ phần thay đổi theo trạng thái thực tế:
   - **Đã commit trên nhánh `feat/*` hoặc `fix/*`:** chạy `git diff origin/dev...HEAD` (fallback `git diff dev...HEAD` nếu chưa fetch) và chạy thêm `git diff` để không sót phần chưa commit.
   - **Chưa commit:** chạy `git diff` **và đọc trực tiếp toàn bộ file untracked (`??`)** liệt kê ở `git status --short` (vì `git diff` mặc định bỏ qua file mới chưa stage).
3. Kiểm tra nhanh nguy cơ rò rỉ file cấm commit (`.env`, `storage/uploads/`, file `.sql` dump, checkpoint `.pt`/`.bin`/`.safetensors`).

---

## Bước 2 — Đối chiếu phạm vi Task & Spec liên quan

1. Đọc đúng mục Task được yêu cầu (VD: `P2-04`) trong `docs/07-implementation-tasks.md` để xác minh không thiếu tiêu chí nào.
2. Chỉ mở các phần liên quan trực tiếp trong bộ tài liệu gốc tương ứng với file thay đổi (tránh đọc tràn lan gây loãng ngữ cảnh):
   - Luồng nghiệp vụ & Policy `v1.0`: `docs/02-business-flows.md`
   - Schema & Migration: `docs/03-database-design.md`
   - REST API, JSON lỗi, SSE, Internal AI: `docs/04-api-contracts.md`
   - Cây thư mục: `docs/06-project-structure.md`
3. Kiểm tra **tác động dây chuyền ngoài diff**:
   - Đổi DTO/Endpoint ở `backend/` → kiểm tra kiểu dữ liệu tương ứng ở `frontend/src/lib/types/` và `mobile/src/lib/types/` (nếu đã tồn tại).
   - Đổi Entity/Schema → kiểm tra Flyway migration và các repository/query gọi liên quan.

---

## Bước 3 — Checklist Kiểm định Đặc thù ViKids

Chỉ báo lỗi thực chất; **không sa đà nitpick format/tên biến** nếu không ảnh hưởng bảo trì hay bug.

### A. Kiến trúc 3 tầng & Bảo mật
- [ ] `frontend/` và `mobile/` chỉ gọi Spring Boot `:8080`; **không** gọi `:8000`, **không** kết nối DB `:5432`, **không** lộ `AI_SERVICE_TOKEN` vào `NEXT_PUBLIC_*` / `EXPO_PUBLIC_*`.
- [ ] `ai-service/` không kết nối PostgreSQL; mọi endpoint `/api/v1/moderate*` đều gắn `verify_internal_token` (so sánh constant-time `hmac.compare_digest`).
- [ ] Không log hoặc trả `password_hash`; JWT trên `mobile/` lưu bằng `expo-secure-store` (không dùng `AsyncStorage`).
- [ ] SSE dùng short-lived one-time ticket (`POST /api/v1/events/ticket`), không đặt JWT trên URL; đóng SSE khi khóa tài khoản (`SUSPENDED`).
- [ ] Upload ảnh kiểm tra magic bytes MIME, xóa sạch EXIF/GPS cho 100% ảnh, trần DoS `20MB`, lưu `<= 5MB` bằng tên UUID; `GET /api/v1/media/{mediaId}` kiểm tra toàn bộ RBAC **trước** `If-None-Match` (`304 Not Modified`), trả `ETag` dạng mã băm mờ (opaque hash, không lộ `visibility_status`) và `X-Content-Type-Options: nosniff`.
- [ ] RBAC kiểm tra **fail-closed** ở Backend dựa trên cụm 3 bảng chuẩn hóa khóa tự nhiên **`roles (code PK)` — `user_roles (PK (user_id, role_code))` — `permissions (PK (role_code, function_code, command_code), @EmbeddedId PermissionId)`** qua `PermissionGuard` (`401` chưa đăng nhập → `403` thiếu cặp `(function_code, command_code)` → rào chắn phạm vi bản ghi), **cấm thêm lại cột `role` trên bảng `users`**, đồng bộ endpoint `DELETE /api/v1/admin/roles/{roleCode}/permissions/{functionCode}/{commandCode}?reason=...` (ghi `audit_logs` với `entity_id` UUID tất định từ `ROLE:<roleCode>`), và **evict cache quyền RBAC ngay sau commit** khi thay đổi `user_roles`/`permissions`. Áp dụng **tách biệt tuyệt đối 3 vai trò (`USER`, `MODERATOR`, `ADMIN` — không kế thừa)**, chỉ dùng chung cụm Xác thực phiên (`/auth/login`, `/auth/logout`, `/auth/password`, `/auth/me`) và SSE theo phạm vi vai trò: `MODERATOR`/`ADMIN` gọi API MXH của `USER` trả `403`; `ADMIN`/`USER` gọi `/api/v1/moderation/**` (hoặc `ADMIN` tải ảnh bằng chứng) trả `403`; `MODERATOR`/`USER` gọi `/api/v1/admin/**` trả `403`; Moderator không tự khóa mình và không khóa `MODERATOR`/`ADMIN` (`403 FORBIDDEN`); chống User Enumeration ở đăng nhập.
- [ ] **Phân quyền Lớp 3 Nhóm chat & Nhóm cộng đồng:** Kiểm tra hành động trong nhóm qua `conversation_participants.role_code` → `conversation_role_permissions` (10 quyền) và `group_members.role_code` → `group_role_permissions` (13 quyền) nạp cache trên Spring Cache, **fail-closed `403 FORBIDDEN`**, **không hard-code** vai trò nhóm (như `if (role == OWNER)`) rải rác trong Controller/Service; giữ nguyên trường JSON `role`/`myRole` (`camelCase`).

### B. Invariants Nghiệp vụ & Quyền riêng tư
- [ ] **100% Publish-First:** Tạo/sửa bài viết/bình luận không block chờ AI; tạo mới lưu `PUBLISHED` + `moderation_jobs (QUEUED)` + `audit_logs` trong **cùng một `@Transactional`**; `PATCH` trên nội dung `PUBLISHED_FLAGGED` giữ nguyên `PUBLISHED_FLAGGED` (tăng `content_revision` + đẩy job AI mới), còn `PATCH` bị cấm (`403`/`409`) khi `HELD_FOR_REVIEW`/`HIDDEN`/`DELETED_BY_AUTHOR`.
- [ ] **Advisory-Only AI:** AI Service luôn trả `decision_authority = "advisory"` cùng đầy đủ metadata (`model_version`, `source_scores`, ...), không tự ẩn/xóa/khóa.
- [ ] **Visibility & Private/Suspended Group:** Nội dung `PENDING_MODERATION` / `HELD_FOR_REVIEW` / `HIDDEN` / `DELETED_BY_AUTHOR` tuyệt đối không lọt ra cho Guest/User khác (kể cả qua `sharedPost` hay endpoint media). Bài nhóm `PRIVATE` cấm share ra ngoài (`403`) và **không cache** vào Feed công khai.
- [ ] **Ảnh mức `HIGH` & `CRITICAL`:** Ảnh mức `HIGH` chuyển ngay `HELD_FOR_REVIEW` + `QUEUED`, khóa tải `403/404` với mọi User/Guest, UI hiện khung mờ cứng **không có nút nhấn xem**; ảnh `CRITICAL` tự xóa mềm `HIDDEN` + `NOT_REQUIRED`.
- [ ] **Quyền riêng tư DM & Nhóm chat (`RULE-S07`):** DM 1–1 chỉ giữa bạn bè `ACCEPTED` không chặn nhau; tin nhắn của người bị chặn trong nhóm chat bị ẩn với người chặn; ảnh chat `HIGH` khi vào hàng chờ **không mở cửa sổ 10 tin nhắn văn bản xung quanh** cho Moderator.
- [ ] **ProfanityMasker:** Chỉ che `***` ở tầng DTO trả về cho `USER`/`GUEST`; **không** ghi `***` vào PostgreSQL, **không** che trước khi gửi AI Service, **không** che trên API `MODERATOR`/`ADMIN`, và giữ nguyên bản gốc chưa che (`rawBody`) khi `canEdit == true` phục vụ prefill form Sửa của chính tác giả.
- [ ] **Audit & Append-only:** `ai_analyses`, `moderation_decisions`, `audit_logs` chỉ insert (không update/delete); mọi quyết định Mod/Admin và Appeal bắt buộc `reason` không rỗng; mọi `POST /api/v1/reports` không tự ẩn nội dung hay tự khóa tài khoản/nhóm.

### C. Đồng thời, CSDL, Hiệu năng & Hợp đồng API
- [ ] `POST /posts`, `/comments`, `/messages` xử lý `Idempotency-Key` + `request_hash` (`200` + `Idempotency-Replayed: true` khi trùng hash; `409 Conflict` khi khác hash).
- [ ] Chống ghi đè `content_revision` và `decision_version` (`STALE_IGNORED`); Worker & Auto-Dispatch dùng `FOR UPDATE SKIP LOCKED`; claim duyệt dùng `moderation_claims` lease (`409 CLAIM_CONFLICT`); trạng thái trực ca 24/7 của Moderator lưu chuẩn hóa 3NF tại bảng riêng `moderator_duty_sessions` (V5, lộ trình **29 bảng** — không thêm cột `is_on_duty` vào `users`) và cập nhật `is_on_duty = false` trong cùng `@Transactional` với việc nhả `moderation_claims` khi tắt trực/logout/rớt SSE/khóa/thu hồi `MODERATOR`.
- [ ] Giữ `ddl-auto=validate`, `open-in-view=false`; **không sửa file Flyway đã merge (`V1__init_schema.sql`, ...)**; `friendships` chuẩn hóa `user_low_id < user_high_id`; comment kiểm tra `parent_id != id`, cùng `post_id`, `depth <= 32`.
- [ ] Tránh `N+1` query; không cache DM/Group Chat/bài nhóm `PRIVATE`/hàng chờ kiểm duyệt; **evict ngay cache quyền RBAC** khi thay đổi `user_roles` hoặc `permissions`; bắn SSE chạy `@Async` ngoài `@Transactional`.
- [ ] Lỗi API giữ đúng định dạng `{ "error", "message", "timestamp" }` (không đổi sang RFC 7807 `ProblemDetail`); phân trang dùng `PageResponse` (`page` bắt đầu từ `1`); Frontend/Mobile bật TypeScript `strict: true` và không dùng `any`.
- [ ] Comment mã nguồn tuân thủ `RULE-C01` (tiếng Việt ngắn gọn giải thích *Tại sao* tại các chốt nghiệp vụ/bảo mật/đồng thời, không comment thừa).

### D. Kiểm chứng & Tiêu chí Hoàn thành (DoD)
- [ ] Nếu nghi ngờ lỗi biên dịch, logic hoặc hồi quy, chạy lệnh kiểm thử tầng tương ứng (`backend`: `.\mvnw.cmd test`, `ai-service`: `pytest`, `frontend`: `npm run build`, `mobile`: `npx tsc --noEmit`) để xác minh bằng kết quả thực tế.
- [ ] Kiểm tra trạng thái cập nhật tài liệu (nếu người dùng đã hoàn tất Task): đánh dấu `[x]` ở `docs/07-implementation-tasks.md`, mục mới trên đầu `docs/08-progress-log.md` (`RULE-W01`), và `docs/06-project-structure.md` khi có module mới.

---

## Bước 4 — Định dạng Báo cáo Review (Bắt buộc)

Trình bày ngắn gọn, đi thẳng vào bằng chứng theo đúng 5 mục sau:

1. **Phạm vi đã review:** Nhánh, dải diff (`origin/dev...HEAD` / working tree), số file sửa + file mới, Task đang đối chiếu, và lệnh test/build đã chạy (nếu có).
2. **🔴 Blocker (Bắt buộc sửa trước khi merge):** Lỗi bảo mật, vi phạm invariant ViKids, bug logic/concurrency, sai API/DB contract, thiếu yêu cầu lõi của Task. Mỗi mục ghi:
   - Vị trí: `[tên-file](file:///...)` kèm dòng cụ thể
   - Vấn đề & tác động
   - Hướng sửa ngắn gọn
3. **🟡 Nên sửa (Major / Edge case):** Edge case, thiếu validation/test, nguy cơ hiệu năng (`N+1`, quên evict cache), hoặc thiếu cập nhật DoD tài liệu.
4. **🟢 Gợi ý nhỏ (Tối đa 3 ý):** Cải thiện độ rõ ràng/bảo trì (bỏ qua nếu không có gì đáng kể).
5. **Kết luận:** Chọn 1 trong 3 trạng thái:
   - `PASS` — Đủ điều kiện commit/mở PR.
   - `PASS WITH MINOR FIXES` — Không có Blocker, nên xử lý các mục 🟡 trước khi merge.
   - `CHANGES REQUESTED` — Có Blocker, cần sửa (ở conversation gốc hoặc xác nhận để sửa tại chỗ) và review lại phần vừa vá.
