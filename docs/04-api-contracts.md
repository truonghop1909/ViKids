# 04. Đặc tả Giao kèo API (API Contracts)

Tài liệu đặc tả **đầy đủ, thống nhất** các nhóm API cho mạng xã hội an toàn dành cho trẻ em Việt Nam **ViKids**, bao gồm **Social API (Spring Boot `:8080`)**, kênh **Realtime SSE**, và giao kèo nội bộ tới **AI Service (Python FastAPI `:8000`)**. Mọi DTO ở Backend và TypeScript interface ở cả **Web Frontend (`frontend/`)** lẫn **Android Mobile App (`mobile/`)** **bắt buộc khớp chính xác tên trường (field names)** và dùng chung **100% bộ REST API này** (không tạo bộ API riêng cho Mobile).

---

## 1. Quy ước chung & Chuẩn JSON

- **Base URL (Social API):**
  - Web Frontend (`frontend/`): `NEXT_PUBLIC_API_BASE_URL=http://localhost:8080/api/v1`
  - Android Mobile App (`mobile/`): `EXPO_PUBLIC_API_BASE_URL` — dùng `http://10.0.2.2:8080/api/v1` trên **Android Emulator** và `http://<LAN_IP>:8080/api/v1` trên **máy Android thật** cùng mạng LAN/Wi-Fi.
- **Định dạng:** `application/json; charset=utf-8` (upload ảnh dùng `multipart/form-data`).
- **Quy ước đặt tên trường JSON:**
  - Social API (`:8080`): **`camelCase`**.
  - Internal AI Service (`:8000`): **`snake_case`**.
  - Enum & Status: **`UPPER_SNAKE_CASE`**.
- **Thời gian:** ISO-8601 UTC (ví dụ `"2026-12-16T09:40:00Z"`).
- **Xác thực người dùng:** `Authorization: Bearer <accessToken>` (JWT; trên Android lưu an toàn trong `expo-secure-store`, không dùng plain `AsyncStorage`).
- **Phạm vi truy cập theo nền tảng Client & Nguyên tắc Tách biệt Vai trò (Strict Role Separation — Không kế thừa RBAC):**
  - Web (`frontend/`) cung cấp 3 không gian làm việc tách biệt (không kế thừa): Social Web cho `Guest`/`USER` (Mục 3–6), Bàn làm việc Kiểm duyệt 24/7 cho `MODERATOR` (Mục 7.1) và Admin Panel cho `ADMIN` (Mục 7.2). Android (`mobile/`) **chỉ cho phép `USER` đăng nhập** (từ chối `MODERATOR`/`ADMIN`) và gọi các nhóm API của `USER` (Mục 3–6 và SSE Mục 8 khi foreground).
  - **Ràng buộc RBAC chuẩn hóa & fail-closed tại Backend (`roles` — `user_roles` — `permissions`, không kế thừa quyền giữa `USER`, `MODERATOR`, `ADMIN`):**
    - Quyền hạn được lưu chuẩn hóa trong 3 bảng `roles` — `user_roles` — `permissions (role_code, function_code, command_code)` (không dùng cột cứng trên bảng `users`). Mỗi tài khoản ViKids gắn **1 vai trò hiệu lực tại một thời điểm** (bảng `user_roles` sẵn sàng mở rộng multi-role về sau); mọi API có bảo vệ đều kiểm tra **fail-closed** theo 3 bước: **`401 UNAUTHORIZED`** (chưa đăng nhập / JWT bị thu hồi / `status != ACTIVE`) → **`403 FORBIDDEN`** (vai trò hiệu lực không có `(function_code, command_code)` tương ứng trong `permissions`) → **rào chắn phạm vi bản ghi** (chủ sở hữu, nhóm `PRIVATE`, `RULE-S07`, `BLOCKED`, `SUSPEND_USER`). Trường `"role"` trên JSON response của Auth/Admin giữ nguyên tên trường để bảo toàn 100% tương thích Client.
    - **Đồng bộ Cache quyền RBAC:** Spring Boot cache vai trò hiệu lực & tập `(function_code, command_code)` trên Spring Cache (`Caffeine` → `Redis 7`) và **evict ngay lập tức** mỗi khi có thay đổi trên `user_roles` (`PATCH /api/v1/admin/users/{userId}/role`) hoặc ma trận `permissions` (`POST`/`DELETE /api/v1/admin/roles/{roleCode}/permissions*`).
    - `Auth` *(cụm dùng chung tối thiểu cho cả 3 vai trò — `AUTH:READ/UPDATE/LOGOUT`)*: chỉ gồm `POST /api/v1/auth/logout`, `PATCH /api/v1/auth/password`, `GET /api/v1/auth/me` và SSE (`POST /api/v1/events/ticket`, `GET /api/v1/events/stream` — phân luồng đúng loại sự kiện theo vai trò).
    - `USER`: độc quyền toàn bộ API Mạng xã hội (`PROFILE`, `FEED`, `POST`, `COMMENT`, `MEDIA`, `FRIEND`, `CHAT`, `GROUP`, `REPORT`, `APPEAL`); `MODERATOR` và `ADMIN` gọi các API mạng xã hội sẽ nhận `403 FORBIDDEN`.
    - `MODERATOR`: độc quyền toàn bộ Mục 7.1 (`/api/v1/moderation/**` — `MODERATION_DUTY`, `MODERATION_QUEUE`, `MODERATION_DECISION`, `MODERATION_APPEAL`, `MODERATION_AUDIT`) và tải ảnh bằng chứng tại `GET /api/v1/media/{mediaId}` (`MEDIA_EVIDENCE:READ`); `USER` và `ADMIN` gọi `/api/v1/moderation/**` sẽ nhận `403 FORBIDDEN`.
    - `ADMIN`: độc quyền toàn bộ Mục 7.2 (`/api/v1/admin/**` — `ADMIN_USER`, `ADMIN_ROLE`, `ADMIN_PERMISSION`, `ADMIN_GROUP`, `ADMIN_SYSTEM`, `ADMIN_POLICY`, `ADMIN_AUDIT`) và `/actuator/metrics`; `USER` và `MODERATOR` gọi `/api/v1/admin/**` sẽ nhận `403 FORBIDDEN`.
- **Chống tạo trùng:** `POST /api/v1/posts`, `POST /api/v1/posts/{postId}/comments`, `POST /api/v1/conversations/{conversationId}/messages` chấp nhận header `Idempotency-Key: <UUIDv4>` (`<= 64` ký tự, sai định dạng trả `400 VALIDATION_ERROR`). Kiểm tra `Idempotency-Key` replay **trước** Lớp 2 chống lặp văn bản: trùng key + `request_hash` (SHA-256 JSON chuẩn hóa) trả `200 OK` + header `Idempotency-Replayed: true`; trùng key khác hash trả `409 IDEMPOTENCY_CONFLICT`.
- **Truy vết & Hiệu năng HTTP:** Mọi request/response hỗ trợ header `X-Request-Id` (Correlation ID truyền xuyên suốt Web/Mobile → Spring Boot MDC log → `moderation_jobs.request_id` → FastAPI); Backend bật nén phản hồi Gzip cho JSON (`server.compression.enabled=true`).
- **Giới hạn kích thước đầu vào (`@Size` Validation bắt buộc ở Backend):** `users.username` (`3–30` ký tự), `profiles.display_name <= 100` ký tự, `profiles.bio <= 500` ký tự, `profiles.interests` tối đa **`5` thẻ** preset (`UPPER_SNAKE_CASE`), `conversations.name` / `groups.name <= 120` ký tự, `posts.body <= 5000` ký tự, tối đa **`4` ảnh/bài viết** (`mediaIds.size() <= 4`), `comments.body <= 2000` ký tự, `direct_messages.body <= 2000` ký tự, `reports.reason` / `appeals.reason <= 1000` ký tự.

### 1.1. Chuẩn Phân trang (Pagination — áp dụng toàn bộ API danh sách)
Query params: `?page=1&size=20` (**`page` bắt đầu từ `1`**, `size` mặc định `20`, tối đa `50`).
```json
{
  "items": [],
  "page": 1,
  "size": 20,
  "totalItems": 124,
  "totalPages": 7,
  "hasNext": true
}
```

### 1.2. Chuẩn Phản hồi Lỗi (`GlobalExceptionHandler`)
```json
{
  "error": "VALIDATION_ERROR",
  "message": "Mô tả lỗi dễ hiểu bằng tiếng Việt, không lộ thông tin nhạy cảm",
  "timestamp": "2026-12-16T10:00:00Z"
}
```
Mã lỗi chuẩn (`error`): `VALIDATION_ERROR` (400), `UNAUTHORIZED` (401), `FORBIDDEN` (403), `NOT_FOUND` (404), `CONFLICT` / `IDEMPOTENCY_CONFLICT` / `CLAIM_CONFLICT` (409), `PAYLOAD_TOO_LARGE` (413), `TOO_MANY_REQUESTS` (429), `INTERNAL_ERROR` (500), `AI_SERVICE_UNAVAILABLE` (503).

> **Quy ước bắt buộc cho `429 TOO_MANY_REQUESTS` (Chống spam Lớp 1–3 trên Spring Cache):** Mọi phản hồi `429` bắt buộc trả kèm header **`Retry-After: <seconds>`** (không ghi DB, không tạo `ModerationJob`), áp dụng cho: (1) **Rate Limit phân tầng theo `(userId, actionType)` & tuổi tài khoản (`users.created_at < 24h`)**: `POST`/`PATCH /api/v1/posts` (`5/10p`, `<24h`: `2/10p`), `POST`/`PATCH /api/v1/.../comments` (`15/p`, `<24h`: `5/p`), `POST /api/v1/conversations/{conversationId}/messages` (`30/p`, `<24h`: `10/p`), `POST /api/v1/media/upload` (`10/10p`, `<24h`: `3/10p`), `POST /api/v1/reports` (`10/giờ`), `POST /api/v1/appeals` (`3/ngày`), cùng `login`/`register`/mời thành viên nhóm; (2) **Chặn lặp văn bản** (`dup:{userId}:{entityType}:{hash}` mặc định `>= 3 lần` trong `5 phút`, cấu hình `5–10p`); và (3) **Strike Cooldown** (`cooldown:{userId}` khóa tạm **đăng bài / bình luận / upload ảnh** `15 phút` khi `>= 3` lần `HIGH`/`CRITICAL`/`HIDE` trong `30 phút`, hoặc `2 giờ` + đẩy `users.review_status = 'QUEUED'` khi `>= 5` lần trong `24 giờ`; vẫn cho đọc Feed và nhắn tin văn bản bình thường).

### 1.3. Tài liệu API tương tác (Swagger UI / OpenAPI 3 — Chỉ `local`/`dev`)
- **URL truy cập cục bộ (`local`/`dev`):**
  - **Backend Swagger UI (`springdoc-openapi`):** `http://localhost:8080/swagger-ui/index.html` (chuyển hướng từ `/swagger-ui.html`, bật tại `application-local.yml` với `persist-authorization: true`, `tags-sorter: alpha`, `operations-sorter: method`).
  - **Backend OpenAPI 3 JSON:** `http://localhost:8080/v3/api-docs`.
  - **AI Service Swagger UI (FastAPI):** `http://localhost:8000/docs`.
- **Cách test nhanh API cần xác thực (nút Authorize):**
  - **Backend (`:8080`):** Gọi `POST /api/v1/auth/login` để lấy `accessToken`, bấm nút **Authorize** trên Swagger UI, chọn scheme `bearerAuth` (`HTTP` / `bearer` / `JWT`) và dán trực tiếp chuỗi JWT (không cần tự thêm tiền tố `Bearer `).
  - **AI Service (`:8000`):** Bấm nút **Authorize** trên `/docs` (`HTTPBearer`) và nhập giá trị `AI_SERVICE_TOKEN` để gọi thử các endpoint suy luận `/api/v1/moderate*`.
  - **Lưu ý khi `ai-service` chạy chế độ mTLS (`https://localhost:8000/docs`):** Trình duyệt cần nạp chứng chỉ Client (`backend-keystore.p12`) vào kho chứng chỉ cá nhân hoặc kiểm thử bằng `curl --cert certs/backend.crt --key certs/backend.key --cacert certs/ca.crt https://localhost:8000/...` (khi cần debug `/docs` nhanh ở local có thể tắt cờ mTLS tạm thời).
- **Nguyên tắc bảo mật (Fail-Closed):** Trên Backend, `application.yml` tắt mặc định (`springdoc.api-docs.enabled: false`, `springdoc.swagger-ui.enabled: false`), cấu hình `OpenApiConfig.java` gắn `@Profile({"local", "dev"})` và `SecurityConfig.java` chỉ `permitAll()` cho `/v3/api-docs`, `/v3/api-docs/**`, `/swagger-ui/**`, `/swagger-ui.html` ở nhánh `local`/`dev`. Trên mọi profile ngoài `local`/`dev` (production/staging), các đường dẫn này tắt mặc định và trả `401 UNAUTHORIZED`.
- **Quy ước đồng bộ với Controller:** Mọi endpoint mới bổ sung vào tài liệu này đều **bắt buộc** gắn đầy đủ annotation OpenAPI tương ứng trên Controller (`@Tag` trên `@RestController`, `@Operation` trên từng endpoint, `@SecurityRequirements` rỗng cho endpoint public không cần JWT, và `@io.swagger.v3.oas.annotations.parameters.RequestBody` kèm `@ExampleObject`/`@Schema` cho endpoint nhận `JsonNode` hoặc payload động).

---

## 2. Nhóm Health & Dev Preview (Đã có ở Base Project)

| Method | Endpoint | Quyền | Mô tả |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/v1/health` | Public | Trạng thái Backend, Database và kết nối Python AI Service *(Spring Boot Actuator chỉ mở công khai `/actuator/health`, khóa `/actuator/metrics` cho `ADMIN` hoặc mạng nội bộ)* |
| `POST` | `/api/v1/moderation/preview` | Dev / Mod | Gửi nội dung mẫu qua Spring Boot → AI Service kiểm chứng 3 tầng; **bắt buộc gắn `@Profile({"local", "dev"})`** (hoặc yêu cầu quyền `MODERATOR` ở môi trường kiểm thử nội bộ) để tuyệt đối không mở Public ở production tránh bị lợi dụng DoS sang AI Service |

---

## 3. Nhóm Xác thực & Hồ sơ (`Auth & Profile`)

| Method | Endpoint | Quyền | Mô tả |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/v1/auth/register` | Public | Đăng ký tài khoản mới giữ gọn nhẹ (`username`, `email`, `password`, `displayName` — **không** bắt nhập `coverUrl`/`gradeLevel`/`gender`/`interests`); Backend tự tạo đồng thời `users` + `profiles` + gán vai trò `USER` vào `user_roles` trong cùng 1 `@Transactional`, trả `201 Created` (cùng cấu trúc `accessToken` + `user` như `/login`) |
| `POST` | `/api/v1/auth/login` | Public | Đăng nhập bằng `usernameOrEmail` + `password`; **chống User Enumeration** (luôn trả thông báo lỗi chung *"Tên đăng nhập hoặc mật khẩu không chính xác"*) và **khóa tạm mặc định `15 phút`** (cấu hình `5–15p`) sau **`5` lần nhập sai liên tiếp** theo cặp `(usernameOrEmail, clientIp)` (tránh DoS khóa nick `admin`/`mod1`), trả `429 TOO_MANY_REQUESTS` + `Retry-After`. *(Lưu ý: `JwtAuthenticationFilter` luôn kiểm tra `user.status == ACTIVE` từ cache để vô hiệu hóa tức thì JWT khi tài khoản bị `SUSPENDED`.)* |
| `POST` | `/api/v1/auth/logout` | Auth | Đăng xuất phiên hiện tại: **thu hồi/blacklist JWT trong Cache** đến hết hạn *(nếu là `MODERATOR`: trong cùng `@Transactional` tự động cập nhật `moderator_duty_sessions.is_on_duty = false`, `duty_updated_at = NOW()` theo `user_id` và nhả toàn bộ `moderation_claims`)* |
| `PATCH` | `/api/v1/auth/password` | Auth | Đổi mật khẩu (`{ "currentPassword", "newPassword" }`, kiểm tra mật khẩu cũ bằng BCrypt và thu hồi JWT hiện tại) |
| `GET` | `/api/v1/auth/me` | Auth | Lấy thông tin tài khoản + hồ sơ đầy đủ của người dùng hiện tại (`displayName`, `bio`, `avatarUrl`, `coverUrl`, `gradeLevel`, `gender`, `interests`) *(với tài khoản `MODERATOR`/`ADMIN` không dùng MXH, các trường hồ sơ MXH mở rộng `bio`, `coverUrl`, `gradeLevel`, `gender`, `interests` mặc định `null`/`[]`)* |
| `GET` | `/api/v1/presets` | Public | Lấy danh mục preset tĩnh an toàn dùng chung cho Web & Android (`avatars`, `covers`, `groupAvatars`, `interests` — cacheable `Cache-Control: public, max-age=3600`) |
| `PATCH` | `/api/v1/users/me` | User | Cập nhật hồ sơ MXH trên `profiles` (`displayName`, `bio <= 500`, `avatarUrl`, `coverUrl`, `gradeLevel`, `gender`, `interests` — **chỉ dành cho vai trò `USER`**, `MODERATOR`/`ADMIN` nhận `403 FORBIDDEN`; **quy ước partial update:** trường không gửi giữ nguyên, gửi `null` xóa giá trị cột nullable; evict cache hồ sơ ngay lập tức): kiểm duyệt từ cấm **chỉ áp dụng cho `displayName` & `bio`**; **`avatarUrl` và `coverUrl` chỉ chấp nhận preset whitelist tĩnh an toàn** (không nhận URL ngoài, không lưu `media_files`); `gradeLevel` validate enum 4 mức (`PRIMARY`, `SECONDARY`, `HIGH_SCHOOL`, `UNIVERSITY` hoặc `null`); `gender` validate enum (`UNSPECIFIED`, `MALE`, `FEMALE` hoặc `null`); `interests` validate whitelist mã thẻ cố định (`UPPER_SNAKE_CASE`, tối đa 5 thẻ, không nhập tự do) |
| `GET` | `/api/v1/users/search?q=...&page=1&size=20` | User | Tìm kiếm người dùng (mang vai trò `USER` trong `user_roles`/`roles` và đang `ACTIVE`) theo `username` / `displayName` để phục vụ kết bạn — sử dụng **2 GIN index `pg_trgm` tách biệt** (`idx_users_username_trgm` trên `users(username)` và `idx_profiles_display_name_trgm` trên `profiles(display_name)`), **DTO Projection `LEFT JOIN profiles` chỉ nạp `id`, `username`, `displayName`, `avatarUrl`** (tuyệt đối không nạp `interests` JSONB, `bio` hay `coverUrl`), loại trừ tài khoản `MODERATOR`/`ADMIN`, tài khoản `SUSPENDED` và tài khoản đã chặn 2 chiều |
| `GET` | `/api/v1/users/{username}` | Guest / User | Xem hồ sơ công khai đầy đủ của tài khoản `USER` (`displayName`, `bio`, `avatarUrl`, `coverUrl`, `gradeLevel`, `gender`, `interests`) + trạng thái quan hệ bạn bè (`friendshipStatus`: `SELF` \| `NONE` \| `ACCEPTED` \| `PENDING_INCOMING` \| `PENDING_OUTGOING`, với Guest là `null`; xem hồ sơ khi bị chặn 2 chiều luôn trả `404 NOT_FOUND` để bảo vệ quyền riêng tư — người dùng quản lý/bỏ chặn qua `GET /api/v1/friends?status=BLOCKED`; `MODERATOR` xem hồ sơ kiểm duyệt qua `GET /api/v1/moderation/USER/{userId}`) |
| `GET` | `/api/v1/users/{username}/posts?page=1&size=20` | Guest / User | Danh sách bài viết trên trang cá nhân tác giả (dùng `idx_posts_author_created`, trả `PageResponse<PostResponse>`): ẩn bài nhóm `PRIVATE` nếu người xem không phải thành viên `APPROVED`, ẩn bài nhóm `SUSPENDED`, ẩn 2 chiều nếu `BLOCKED`, chỉ trả `PUBLISHED`/`PUBLISHED_FLAGGED` (chủ tài khoản thấy thêm bài của mình) |

**`POST /api/v1/auth/login` — Request & Response (`200 OK`):**
```json
// Request
{
  "usernameOrEmail": "user1",
  "password": "User1234!"
}

// Response
{
  "accessToken": "eyJhbGciOiJIUzI1NiJ9...",
  "tokenType": "Bearer",
  "expiresInSeconds": 86400,
  "user": {
    "id": "550e8400-e29b-41d4-a716-446655440001",
    "username": "user1",
    "email": "user1@vikids.local",
    "displayName": "Nguyễn Minh An",
    "avatarUrl": null,
    "role": "USER",
    "status": "ACTIVE"
  }
}
```

**`GET /api/v1/auth/me` & `GET /api/v1/users/{username}` — Response hồ sơ đầy đủ (`200 OK`):**
```json
{
  "id": "550e8400-e29b-41d4-a716-446655440001",
  "username": "user1",
  "displayName": "Nguyễn Minh An",
  "bio": "Mình thích vẽ tranh và đọc sách khoa học.",
  "avatarUrl": "/presets/avatars/cat-blue.png",
  "coverUrl": "/presets/covers/sky-pastel.png",
  "gradeLevel": "PRIMARY",
  "gender": "UNSPECIFIED",
  "interests": ["DRAWING", "READING", "SCIENCE"],
  "role": "USER",
  "status": "ACTIVE",
  "friendshipStatus": "NONE"
}
```
*(Ghi chú: `GET /api/v1/auth/me` trả thêm `email` và không trả `friendshipStatus`.)*

**`PATCH /api/v1/users/me` — Request (`200 OK` trả hồ sơ đã cập nhật):**
```json
{
  "displayName": "Nguyễn Minh An",
  "bio": "Mình thích vẽ tranh và đọc sách khoa học.",
  "avatarUrl": "/presets/avatars/cat-blue.png",
  "coverUrl": "/presets/covers/sky-pastel.png",
  "gradeLevel": "SECONDARY",
  "gender": "FEMALE",
  "interests": ["DRAWING", "READING", "SCIENCE"]
}
```
- **Enum `gradeLevel`:** `PRIMARY` | `SECONDARY` | `HIGH_SCHOOL` | `UNIVERSITY` | `null`.
- **Enum `gender`:** `UNSPECIFIED` | `MALE` | `FEMALE` | `null`.
- **Preset whitelist `interests` (tối đa 5 thẻ, không cho nhập tự do):** `DRAWING`, `READING`, `SCIENCE`, `SPORTS`, `MUSIC`, `CODING`, `NATURE`, `COOKING`.
- **Preset whitelist `avatarUrl` / `coverUrl` / `groupAvatars`:** chỉ chấp nhận đường dẫn preset tĩnh an toàn từ `ProfilePresets` (đồng bộ qua `GET /api/v1/presets`, ví dụ `/presets/avatars/...`, `/presets/covers/...`, `/presets/groups/...`), không nhận URL ngoài và không lưu `media_files`.

---

## 4. Nhóm Mạng xã hội: Bài viết, Ảnh, Bình luận, Like, Share

| Method | Endpoint | Quyền | Mô tả |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/v1/feed?page=1&size=20&tab=all\|friends&q=...` | Guest / User | Feed công khai (`PUBLISHED`, `PUBLISHED_FLAGGED`), chỉ trả bài ngoài nhóm (`group_id IS NULL`), bài nhóm `PUBLIC` và bài nhóm `PRIVATE` mà người gọi (`USER`) là thành viên `APPROVED` (Guest tuyệt đối không thấy bài nhóm `PRIVATE`); hỗ trợ lọc bài của bạn bè và tìm kiếm từ khóa tùy chọn `q`; **tự động ẩn bài viết 2 chiều (`BLOCKED`)** của người đã chặn hoặc người đã chặn mình (`MODERATOR`/`ADMIN` nhận `403 FORBIDDEN`) |
| `POST` | `/api/v1/posts` | User | Tạo bài viết mới, bài trong nhóm cộng đồng hoặc bài chia sẻ (`body <= 5000` ký tự, `mediaIds.size() <= 4`, `sharedPostId`, tùy chọn **`groupId: "uuid \| null"`** kiểm tra nhóm `ACTIVE` & tác giả là thành viên `APPROVED` của nhóm), header `Idempotency-Key`; bắt buộc có ít nhất 1 trong `body` không rỗng / `mediaIds` không rỗng / `sharedPostId != null`, và mỗi `mediaId` phải thuộc `uploader_id = currentUser` & chưa gắn vào bài/tin nhắn khác (`403`/`409`); **cấm chia sẻ (`sharedPostId`) bài viết từ nhóm `PRIVATE` ra ngoài (`403 FORBIDDEN`)**; **Publish-First** (trả ngay `visibilityStatus = PUBLISHED`) và đẩy job AI bất đồng bộ |
| `GET` | `/api/v1/posts/{postId}` | Guest / User | Xem chi tiết bài viết (kiểm soát hiển thị RBAC, **kiểm tra thành viên `APPROVED` nếu bài thuộc nhóm `PRIVATE`** và **chặn 2 chiều `BLOCKED`** giữa tác giả và người xem; `MODERATOR` xem chi tiết ca duyệt qua `GET /api/v1/moderation/POST/{postId}`) |
| `POST` | `/api/v1/posts/{postId}/view` | Guest / User | Ghi nhận lượt xem bài viết (**bắt buộc kiểm tra RBAC giống `GET /posts/{postId}`**, chỉ tăng với bài `PUBLISHED`/`PUBLISHED_FLAGGED` mà người gọi được xem; khử trùng theo `userId`/IP trong cửa sổ `10–15 phút` chống spam F5), cập nhật `viewCount` và tính lại `priorityScore` |
| `PATCH` | `/api/v1/posts/{postId}` | Owner | Sửa `body` bài viết (**chỉ cho phép khi `visibilityStatus IN ('PUBLISHED', 'PUBLISHED_FLAGGED')`** — cấm sửa khi `HELD_FOR_REVIEW`/`HIDDEN`/`DELETED_BY_AUTHOR` → trả `403`/`409` để không vượt khung mờ cứng; chịu Rate Limit Lớp 1; tăng `contentRevision`, giữ trạng thái hiện tại, evict cache và đẩy job AI mới; `canEdit = isAuthor && visibilityStatus IN ('PUBLISHED', 'PUBLISHED_FLAGGED')`; UI nạp form Sửa từ `rawBody` chưa qua `ProfanityMasker` để tránh ghi đè `***` vào DB) |
| `DELETE` | `/api/v1/posts/{postId}` | Owner / Group Owner | Xóa mềm (`DELETED_BY_AUTHOR` với tác giả — **cấm tác giả xóa khi đang `HELD_FOR_REVIEW`/`HIDDEN` → `403 FORBIDDEN`** để tránh kẹt `moderation_claims`/né strike; hoặc Chủ nhóm `OWNER` xóa bài vi phạm nội quy trong nhóm đặt `HIDDEN`, nhả `moderation_claims` nếu có, evict cache & ghi `audit_logs`) |
| `POST` / `DELETE` | `/api/v1/posts/{postId}/like` | User | Thả tim / Bỏ tim bài viết (idempotent) |
| `POST` | `/api/v1/media/upload` | User | Upload ảnh (`IMAGE`: `image/jpeg`, `image/png`, `image/webp`) kèm **nén tự động 2 lớp + xóa sạch EXIF/GPS cho 100% ảnh + trần DoS `20MB`**, trả `mediaId` — **dùng chung 100% cho bài viết (gồm bài trong nhóm) và tin nhắn (`DIRECT`/`GROUP`)**: Client tự nén/resize ảnh `> 5MB` (`<= 2048px`) trước khi gửi; Backend đặt trần cứng `spring.servlet.multipart.max-file-size=20MB` (chỉ trả `413 PAYLOAD_TOO_LARGE` khi `> 20MB`), kiểm tra magic bytes MIME thực tế, **luôn chạy `ImageCompressionService` chuẩn hóa hướng EXIF và xóa sạch toàn bộ siêu dữ liệu EXIF / GPS / thông tin thiết bị cho 100% ảnh (kể cả `<= 5MB`)** để bảo vệ vị trí nhà/trường học của trẻ em; nếu vẫn `> 5MB` mới nén/resize xuống `<= 5MB`, rồi mới tính `sha256_checksum` trên tệp cuối và lưu `media_files.file_size_bytes <= 5MB` |
| `GET` | `/api/v1/media/{mediaId}` | Guest / User / Mod | Tải/xem tệp ảnh kèm **kiểm tra toàn bộ RBAC TRƯỚC khi đánh giá `If-None-Match` (`304 Not Modified`)**, trả **`X-Content-Type-Options: nosniff`**, `Content-Type` chỉ trong whitelist (`image/jpeg`, `image/png`, `image/webp`), `ETag` dạng mã băm mờ (opaque hash) và `Cache-Control: private, must-revalidate`. Ảnh mới upload chưa gắn vào bài/tin nhắn (`post_id IS NULL` & chưa gắn DM) chỉ cho chính `uploader_id` xem trước. **Khóa chặt tải tệp ảnh:** trong suốt thời gian ảnh thuộc `posts` hoặc `direct_messages` ở trạng thái **`HELD_FOR_REVIEW`** hoặc **`HIDDEN`**, trả **`403 FORBIDDEN`** cho tác giả/thành viên chat và **`404 NOT_FOUND`** cho người ngoài/bị chặn/Guest, chỉ mở tải lại khi Moderator chốt **`APPROVE`** (`PUBLISHED`). Khi ảnh ở trạng thái `PUBLISHED`/`PUBLISHED_FLAGGED`: (1) nếu gắn vào `posts` → kiểm tra thành viên `APPROVED` với nhóm `PRIVATE`, ẩn khi nhóm `SUSPENDED` và chặn 2 chiều `BLOCKED`; (2) nếu gắn vào `direct_messages` (`DIRECT` & `GROUP`) → chỉ các thành viên hiện tại trong `conversation_participants` được tải (chặn nếu đã `BLOCKED` với người gửi), Guest & người ngoài luôn nhận `404`. **Chỉ `MODERATOR` (không phải `ADMIN`)** được tải ảnh bằng chứng khi `review_status IN ('QUEUED','UNDER_REVIEW','APPEALED','APPROVED','REJECTED','RESOLVED')` (bao gồm cả ca **ảnh chat `HIGH` do AI tự đẩy `QUEUED`** lẫn ca có `Report`/`Appeal`; nếu ảnh chat `CRITICAL` chưa có `Appeal` và `review_status = 'NOT_REQUIRED'` thì vẫn khóa; `ADMIN` nhận `403 FORBIDDEN`) |
| `GET` | `/api/v1/posts/{postId}/comments?page=1&size=50` | Guest / User | Danh sách bình luận & cây trả lời (`CommentResponse`) theo trình tự thời gian (**kiểm tra thành viên `APPROVED` nếu bài thuộc nhóm `PRIVATE`**; `MODERATOR` xem chuỗi bình luận qua `GET /api/v1/moderation/POST/{postId}`); `body` đi qua `ProfanityMasker` cho `USER`/`GUEST`, kèm trường tùy chọn `rawBody` (chỉ trả nguyên bản gốc chưa che khi `canEdit == true` phục vụ prefill form Sửa, ngược lại `null`/ẩn) |
| `POST` | `/api/v1/posts/{postId}/comments` | User | Tạo bình luận / trả lời (`body <= 2000` ký tự, `parentId`), header `Idempotency-Key`; **Publish-First** (`PUBLISHED`) và đẩy job AI bất đồng bộ |
| `PATCH` | `/api/v1/comments/{commentId}` | Owner | Sửa bình luận (**chỉ cho phép khi `visibilityStatus IN ('PUBLISHED', 'PUBLISHED_FLAGGED')`** — cấm sửa khi `HELD_FOR_REVIEW`/`HIDDEN`/`DELETED_BY_AUTHOR` → `403`/`409`; tăng `contentRevision`, giữ trạng thái hiện tại và đẩy job AI mới; UI prefill form Sửa từ `CommentResponse.rawBody` khi `canEdit == true` để tránh ghi đè `***` vào DB) |
| `DELETE` | `/api/v1/comments/{commentId}` | Owner / Group Owner | Xóa mềm bình luận (tác giả xóa khi `PUBLISHED`/`PUBLISHED_FLAGGED`, hoặc Chủ nhóm `OWNER` xóa bình luận vi phạm nội quy trong bài thuộc nhóm kèm `audit_logs`) |
| `POST` / `DELETE` | `/api/v1/comments/{commentId}/like` | User | Thả tim / Bỏ tim bình luận |
| `GET` | `/api/v1/me/moderation-items?visibilityStatus=&page=1&size=20` | User | Xem trạng thái kiểm duyệt tất cả **bài viết (gồm bài trong nhóm), bình luận và tin nhắn (`DIRECT_MESSAGE`, cả chat 1–1 & nhóm chat) của chính người gửi** (mặc định gồm `PUBLISHED_FLAGGED`, `HELD_FOR_REVIEW`, `HIDDEN`; hỗ trợ lọc `visibilityStatus`), trả kèm nội dung/caption tóm tắt và thời gian tạo để người gửi theo dõi và gửi kháng nghị (`POST /api/v1/appeals`) |

**`PostResponse` mẫu:**
```json
{
  "id": "post-uuid",
  "author": {
    "id": "user-uuid",
    "username": "user1",
    "displayName": "Nguyễn Minh An",
    "avatarUrl": null
  },
  "body": "Hôm nay trời đẹp quá mọi người ơi!",
  "rawBody": "Hôm nay trời đẹp quá mọi người ơi!",
  "group": null,
  "sharedPost": null,
  "media": [
    {
      "id": "media-uuid",
      "mediaType": "IMAGE",
      "mimeType": "image/jpeg",
      "url": "/api/v1/media/media-uuid"
    }
  ],
  "contentRevision": 1,
  "decisionVersion": 1,
  "visibilityStatus": "PUBLISHED",
  "reviewStatus": "NOT_REQUIRED",
  "riskTier": "LOW",
  "viewCount": 148,
  "likeCount": 12,
  "commentCount": 4,
  "shareCount": 2,
  "likedByMe": true,
  "canEdit": true,
  "canAppeal": false,
  "createdAt": "2026-12-16T08:00:00Z",
  "updatedAt": "2026-12-16T08:00:02Z"
}
```
*(Trường `"rawBody"` là trường tùy chọn trên cả `PostResponse` và `CommentResponse`: `"body"` đã qua `ProfanityMasker` khi trả cho `USER`/`GUEST`, còn `"rawBody"` chỉ trả nguyên bản gốc chưa che khi `canEdit == true` để prefill form Sửa mà không ghi đè `***` vào DB; ngược lại trả `null`/ẩn. Trường `"group"` có dạng `{ "id": "group-uuid", "name": "CLB Vẽ Tranh", "privacy": "PUBLIC" }` nếu bài viết thuộc nhóm cộng đồng, hoặc `null` nếu là bài cá nhân. **Quy ước `author` summary trên mọi API danh sách** — Feed, Bình luận, Nhóm, Chat, Tìm kiếm: dùng DTO Projection có `JOIN` tường minh và **chỉ nạp `id`, `username`, `displayName`, `avatarUrl`**, tuyệt đối không nạp `interests` JSONB, `bio` hay `coverUrl` để tránh N+1 theo `RULE-P01`.)*

---

## 5. Nhóm Kết bạn, Chặn, Nhắn tin (1–1 & Nhóm chat) & Nhóm cộng đồng

### 5.1. Kết bạn, Chặn, Nhắn tin 1–1 (`DIRECT`) & Nhóm chat (`GROUP` — không giới hạn thành viên)
| Method | Endpoint | Quyền | Mô tả |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/v1/friends?status=ACCEPTED\|PENDING_INCOMING\|PENDING_OUTGOING\|BLOCKED` | User | Danh sách bạn bè, lời mời đến/đi hoặc người đã chặn (mỗi phần tử gồm `{ user: { id, username, displayName, avatarUrl }, status, createdAt }`; các thao tác tiếp theo dùng `user.id` / `targetUserId` ánh xạ trực tiếp sang khóa chính cặp `(user_low_id, user_high_id)`) |
| `POST` | `/api/v1/friends/requests` | User | Gửi lời mời kết bạn (`{ "targetUserId": "uuid" }`) |
| `POST` | `/api/v1/friends/requests/{targetUserId}/accept` | User | Chấp nhận lời mời kết bạn từ `targetUserId` (tra cứu trực tiếp theo cặp khóa chính `(user_low_id, user_high_id)` chuẩn hóa `min/max`; evict cache `friendIds` của cả 2 phía) |
| `DELETE` | `/api/v1/friends/{targetUserId}` | User | Từ chối / Hủy lời mời / Hủy kết bạn (evict cache `friendIds` của cả 2 phía) |
| `POST` / `DELETE` | `/api/v1/users/{targetUserId}/block` | User | Chặn / Bỏ chặn người dùng (evict ngay cache `blockedUserIds`/`friendIds` của **cả 2 phía**; ngăn nhắn tin 1–1, kết bạn, mời vào nhóm, bình luận, ẩn bài 2 chiều; trong cùng nhóm chat ẩn nội dung tin của người bị chặn bằng placeholder & không đẩy SSE) |
| `GET` | `/api/v1/conversations?page=1&size=20` | User | Danh sách hội thoại (`DIRECT` & `GROUP`) sắp theo `lastMessageAt DESC`; **không trả toàn bộ mảng thành viên**, mỗi phần tử chỉ trả `id`, `type`, `name`, `avatarUrl`, `memberCount`, tối đa `3–4` `previewParticipants` (chỉ `{ id, username, displayName, avatarUrl }`), **`unreadCount`** (tính từ `conversation_participants.last_read_at`) và **`lastMessagePreview`** |
| `POST` | `/api/v1/conversations` | User | Mở hội thoại 1–1 (`{ "type": "DIRECT", "participantId": "uuid" }` — chỉ cho phép khi 2 người đã là bạn bè `ACCEPTED` và không chặn nhau, trả `403` nếu chưa kết bạn) **hoặc** tạo **Nhóm chat** (`{ "type": "GROUP", "name": "...", "avatarUrl": "...", "participantIds": [...] }` — **không giới hạn tổng số thành viên**, tối đa **`50` `userId`/lượt mời** kèm Rate Limiting `429`, mọi người được mời đều phải là bạn bè `ACCEPTED` và không chặn nhau; `name` kiểm duyệt từ cấm, `avatarUrl` preset whitelist; người tạo gắn `conversation_participants.role_code = 'OWNER'`, thành viên được mời gắn `'MEMBER'`) |
| `GET` | `/api/v1/conversations/{conversationId}/members?q=&page=1&size=20` | Participant (`CHAT_GROUP_MEMBER:READ`) | Danh sách đầy đủ thành viên hội thoại có phân trang (`PageResponse`) & **tìm kiếm thành viên theo `q`** (tái sử dụng **2 GIN index `pg_trgm` tách biệt** trên `users(username)` và `profiles(display_name)` — chỉ nạp `username`, `displayName`, `avatarUrl`) kèm trường JSON `role` (`OWNER` \| `MEMBER`, ánh xạ từ `conversation_participants.role_code`) & `joinedAt`; với Nhóm chat kiểm tra `CHAT_GROUP_MEMBER:READ` trong `conversation_role_permissions` (`OWNER`/`MEMBER`) |
| `PATCH` | `/api/v1/conversations/{conversationId}` | Group Owner (`CHAT_GROUP_INFO:UPDATE`) | Chủ nhóm chat (`OWNER`, kiểm tra `CHAT_GROUP_INFO:UPDATE` trong `conversation_role_permissions`) đổi tên nhóm (`name`, kiểm duyệt từ cấm) hoặc `avatarUrl` (preset whitelist an toàn) |
| `POST` | `/api/v1/conversations/{conversationId}/members` | Participant (`CHAT_GROUP_MEMBER:INVITE`) | Mời thêm bạn bè vào Nhóm chat (`{ "participantIds": [...] }` — kiểm tra `CHAT_GROUP_MEMBER:INVITE` trong `conversation_role_permissions` cho `OWNER`/`MEMBER`, tối đa **`50` `userId`/lượt** kèm Rate Limiting `429`, đều là bạn bè `ACCEPTED` và không chặn nhau `BLOCKED`) |
| `DELETE` | `/api/v1/conversations/{conversationId}/members/{userId}` | Self / Group Owner (`CHAT_GROUP_MEMBER:REMOVE`) | Tự rời nhóm chat (`Self`) hoặc `OWNER` gỡ thành viên khác (kiểm tra `CHAT_GROUP_MEMBER:REMOVE` trong `conversation_role_permissions`; khi `OWNER` rời nhóm mà vẫn còn người khác, tự động chuyển `role_code = 'OWNER'` cho thành viên tham gia sớm nhất `ORDER BY joined_at ASC`; nếu là người cuối cùng thì giữ lịch sử hội thoại rỗng) |
| `GET` | `/api/v1/conversations/{conversationId}/messages?page=1&size=30` | Participant (`CHAT_GROUP_MESSAGE:READ`) | Tải lịch sử tin nhắn (`DirectMessageResponse`) trong hội thoại (`DIRECT` & `GROUP`; với Nhóm chat kiểm tra `CHAT_GROUP_MESSAGE:READ` trong `conversation_role_permissions` cho `OWNER`/`MEMBER`): mỗi phần tử trả kèm `senderId` + object `sender` summary (`{ id, username, displayName, avatarUrl }`, tránh query N+1 trong nhóm chat `GROUP`) và `canAppeal`; với tin ở trạng thái `HELD_FOR_REVIEW`/`HIDDEN`, API trả **khung tối giản đã lược nội dung (redacted shell)**: `media: null`, `body: null`, chỉ giữ `id`, `senderId`, `sender`, `visibilityStatus`, `canAppeal`, `createdAt` để UI hiển thị `HardBlurPlaceholder` / thẻ vi phạm mà không rò rỉ dữ liệu; trong nhóm chat nếu người xem đã chặn người gửi (`BLOCKED`), API thay bằng placeholder (*"Tin nhắn từ người bạn đã chặn"*) và ẩn `media` |
| `POST` | `/api/v1/conversations/{conversationId}/messages` | Participant (`CHAT_GROUP_MESSAGE:SEND`) | Gửi tin nhắn mới (`{ "body": "... (<= 2000 ký tự)", "mediaId": "uuid \| null" }`, header `Idempotency-Key`; với `DIRECT` yêu cầu 2 bên vẫn là bạn bè `ACCEPTED` và không chặn nhau `BLOCKED`, với `GROUP` yêu cầu là thành viên hiện tại có quyền `CHAT_GROUP_MESSAGE:SEND` trong `conversation_role_permissions` cho `OWNER`/`MEMBER`); bắt buộc có `body` không rỗng hoặc `mediaId`; kiểm tra `mediaId` thuộc `uploader_id = currentUser` và chưa gắn vào bài viết/tin nhắn nào khác; bắn SSE chạy `@Async` ngoài `@Transactional` chỉ tới thành viên đang online (loại trừ người đã chặn người gửi) |
| `POST` | `/api/v1/conversations/{conversationId}/read` | Participant | Đánh dấu đã đọc tin nhắn mới nhất |

> *Ghi chú phân quyền Nhóm chat (`conversation_role_permissions` — 10 quyền):* Cột DB `conversation_participants.role_code` ánh xạ giữ nguyên sang trường JSON `"role"` (`"OWNER"` | `"MEMBER"`) để bảo toàn 100% contract Web/Mobile. Backend kiểm tra fail-closed (`403`) ở Lớp 3 theo ma trận `conversation_role_permissions` (`OWNER` 6 quyền: `CHAT_GROUP_MESSAGE:(READ, SEND)`, `CHAT_GROUP_MEMBER:(READ, INVITE, REMOVE)`, `CHAT_GROUP_INFO:UPDATE`; `MEMBER` 4 quyền: `CHAT_GROUP_MESSAGE:(READ, SEND)`, `CHAT_GROUP_MEMBER:(READ, INVITE)`).

**`POST /api/v1/conversations/{conversationId}/messages` — Request & Response (`201 Created`):**
```json
// Request (gửi ảnh kèm hoặc không kèm chữ; mediaId lấy từ POST /api/v1/media/upload)
{
  "body": "Xem tranh mình mới vẽ nè!",
  "mediaId": "media-uuid"
}

// Response (DirectMessageResponse — dùng cho POST/GET /messages; riêng SSE dm.message_received dùng DmMessageReceivedSsePayload rút gọn, không gửi senderId/riskTier/canAppeal)
{
  "id": "message-uuid",
  "conversationId": "conversation-uuid",
  "senderId": "user1-uuid",
  "sender": {
    "id": "user1-uuid",
    "username": "user1",
    "displayName": "Nguyễn Minh An",
    "avatarUrl": null
  },
  "body": "Xem tranh mình mới vẽ nè!",
  "media": {
    "id": "media-uuid",
    "mediaType": "IMAGE",
    "mimeType": "image/jpeg",
    "url": "/api/v1/media/media-uuid"
  },
  "visibilityStatus": "PUBLISHED",
  "riskTier": "UNKNOWN",
  "canAppeal": false,
  "createdAt": "2026-12-17T09:10:00Z"
}
```
*(Nếu là tin nhắn chỉ có văn bản thì `"media": null` — không quét AI tự động, giữ `PUBLISHED` + `NOT_REQUIRED`, chỉ quét AI & mở 10 tin ngữ cảnh khi có `Report`. Với tin nhắn có `mediaId` — cả `DIRECT` 1–1 & `GROUP` nhóm chat — AI quét bất đồng bộ cả **OCR + Visual Safety** và bắn SSE `moderation.updated` `@Async` tới các thành viên đang online: **`LOW`/`REVIEW`/`UNKNOWN`** giữ `PUBLISHED` + `NOT_REQUIRED` (Zero-Human-Eyes); **`HIGH` (Visual Safety `0.70–0.85` HOẶC OCR `0.70–0.90`)** chuyển ngay sang **`HELD_FOR_REVIEW`** — UI thay bằng **khung mờ cứng** *"Ảnh đang được kiểm duyệt viên ưu tiên kiểm tra"*, không có nút "Nhấn để xem", khóa tải `403`/`404` tại `GET /api/v1/media/{mediaId}` — đồng thời đặt **`review_status = QUEUED`** (`W_tier = 60`, `view_count = 0`, kích hoạt `ModerationAutoAssignService`), Moderator **chỉ xem được đúng 1 tin nhắn/ảnh bị gắn cờ đó và tuyệt đối KHÔNG mở cửa sổ 10 tin nhắn văn bản xung quanh** (10 tin ngữ cảnh chỉ mở khi có `Report` hoặc `Appeal`); **`CRITICAL` (`visual_nsfw >= 0.85` / `visual_violence >= 0.85` / `toxicity_score >= 0.90`)** tự động **xóa mềm ngay (`HIDDEN`)** và giữ **`review_status = NOT_REQUIRED`** — Zero-Human-Eyes, không đẩy Moderator trừ khi người gửi bấm `Appeal`.)*

### 5.2. Nhóm cộng đồng (`Community Groups` — không giới hạn thành viên)
| Method | Endpoint | Quyền | Mô tả |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/v1/groups?q=&filter=all\|joined&page=1&size=20` | Guest / User | **Tìm kiếm & khám phá nhóm cộng đồng đang `ACTIVE`** (dùng GIN `pg_trgm` trên `groups.name`, tự động ẩn nhóm `SUSPENDED`) hoặc lọc nhóm đã tham gia (`filter=joined`); trả cả nhóm `PUBLIC` và `PRIVATE`, nhưng nhóm `PRIVATE` **chỉ trả metadata cơ bản** (`id`, `name`, `description`, `avatarUrl`, `privacy`, `memberCount`, `membershipStatus`) để tìm và xin tham gia — tuyệt đối không lộ bài viết hay danh sách thành viên |
| `POST` | `/api/v1/groups` | User | Tạo nhóm cộng đồng mới (`{ "name", "description", "avatarUrl", "privacy": "PUBLIC" \| "PRIVATE" }`; `name` & `description` kiểm duyệt từ cấm trước khi lưu; `avatarUrl` validate preset whitelist an toàn; người tạo tự động gắn `group_members.role_code = 'OWNER'` / `status = 'APPROVED'`) |
| `GET` | `/api/v1/groups/{groupId}` | Guest / User | Chi tiết nhóm kèm `membershipStatus` (`NONE` \| `PENDING` \| `APPROVED`), `myRole` (`OWNER` \| `MEMBER` \| `null`, ánh xạ từ `group_members.role_code`) và `memberCount` |
| `PATCH` | `/api/v1/groups/{groupId}` | Group Owner (`GROUP_INFO:UPDATE`) | Chủ nhóm (`OWNER`, kiểm tra `GROUP_INFO:UPDATE` trong `group_role_permissions`) cập nhật `name`, `description` (kiểm duyệt từ cấm), `avatarUrl` (preset whitelist) hoặc `privacy` (`PUBLIC` \| `PRIVATE`) |
| `POST` | `/api/v1/groups/{groupId}/join` | User | Tham gia nhóm: vào ngay nếu `PUBLIC` (`APPROVED`), hoặc tạo đơn chờ duyệt nếu `PRIVATE` (`PENDING`) |
| `DELETE` | `/api/v1/groups/{groupId}/leave` | Member | Rời nhóm cộng đồng; nếu `OWNER` rời nhóm mà vẫn còn thành viên `APPROVED`, tự động chuyển `role_code = 'OWNER'` cho thành viên tham gia sớm nhất (`ORDER BY joined_at ASC`), nếu là người cuối cùng thì đánh dấu `groups.status = 'ARCHIVED'` |
| `GET` | `/api/v1/groups/{groupId}/members?status=APPROVED\|PENDING&q=&page=1&size=20` | User / Member / Group Owner (`GROUP_MEMBER:READ` / `READ_PENDING`) | Danh sách & **tìm kiếm thành viên trong nhóm theo `q`** (`username`/`displayName`, tái sử dụng **2 GIN index `pg_trgm` tách biệt** trên `users(username)` và `profiles(display_name)` — chỉ nạp `username`, `displayName`, `avatarUrl`, trường JSON `role` ánh xạ từ `group_members.role_code`) có phân trang (`PageResponse`; nhóm `PUBLIC` cho phép `USER` đã đăng nhập xem danh sách `APPROVED`; nhóm `PRIVATE` chỉ mở cho thành viên `APPROVED` kiểm tra `GROUP_MEMBER:READ`; lọc `status=PENDING` luôn chỉ dành cho `OWNER` kiểm tra `GROUP_MEMBER:READ_PENDING`) |
| `POST` | `/api/v1/groups/{groupId}/members` | Group Owner (`GROUP_MEMBER:INVITE`) | Chủ nhóm (`OWNER`, kiểm tra `GROUP_MEMBER:INVITE` trong `group_role_permissions`) mời bạn bè (`{ "userIds": [...] }` — tối đa **`50` `userId`/lượt** kèm Rate Limiting `429`, đều là bạn bè `ACCEPTED` và không chặn nhau `BLOCKED`) |
| `POST` | `/api/v1/groups/{groupId}/members/{userId}/approve` | Group Owner (`GROUP_MEMBER:APPROVE`) | Chủ nhóm (`OWNER`, kiểm tra `GROUP_MEMBER:APPROVE` trong `group_role_permissions`) duyệt đơn tham gia nhóm `PRIVATE` (`PENDING` → `APPROVED`) |
| `DELETE` | `/api/v1/groups/{groupId}/members/{userId}` | Group Owner (`GROUP_MEMBER:REMOVE`) | Chủ nhóm (`OWNER`, kiểm tra `GROUP_MEMBER:REMOVE` trong `group_role_permissions`) từ chối đơn `PENDING` hoặc gỡ thành viên khỏi nhóm |
| `GET` | `/api/v1/groups/{groupId}/posts?q=&page=1&size=20` | Guest / User (`GROUP_POST:READ`) | Bảng tin & **tìm kiếm bài viết trong nhóm theo `q`** (`posts.group_id = groupId`, tái sử dụng GIN `pg_trgm` trên `posts(body)`, với nhóm `PRIVATE` kiểm tra thành viên `APPROVED` & quyền `GROUP_POST:READ` trong `group_role_permissions` cho `OWNER`/`MEMBER`, ẩn toàn bộ bài/ảnh khi nhóm bị `SUSPENDED`, và loại trừ bài viết của tài khoản bị chặn 2 chiều `BLOCKED`). *(Lưu ý: mọi thao tác tạo/sửa/tham gia/duyệt thành viên/đăng bài/bình luận trên nhóm đang `SUSPENDED` đều trả `403 FORBIDDEN`.)* |

> *Ghi chú phân quyền Nhóm cộng đồng (`group_role_permissions` — 13 quyền):* Cột DB `group_members.role_code` ánh xạ giữ nguyên sang trường JSON `"myRole"` / `"role"` (`"OWNER"` | `"MEMBER"`) để bảo toàn 100% contract Web/Mobile. Ngoài các endpoint ở bảng trên, 3 cặp quyền còn lại trong `group_role_permissions` được đối chiếu fail-closed (`403`) ở Lớp 3 tại: `POST /api/v1/posts` có `groupId` (`GROUP_POST:CREATE` — `OWNER`/`MEMBER` đang `APPROVED`), `DELETE /api/v1/posts/{postId}` & `DELETE /api/v1/comments/{commentId}` khi Chủ nhóm xóa bài/bình luận vi phạm nội quy (`GROUP_POST:DELETE_ANY` — `OWNER`), và `POST /api/v1/appeals` với `entityType = "GROUP"` khi nhóm bị `SUSPENDED` (`GROUP_APPEAL:CREATE` — `OWNER`).

---

## 6. Nhóm Báo cáo & Kháng nghị (`Report & Appeal`)

| Method | Endpoint | Quyền | Mô tả |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/v1/reports` | User | Báo cáo nội dung, người dùng hoặc **nhóm cộng đồng** (`entityType`: `POST\|COMMENT\|DIRECT_MESSAGE\|USER\|GROUP`, `entityId`, `reason <= 1000` ký tự). Chặn tự báo cáo chính mình (`400 VALIDATION_ERROR`). **Tuyệt đối không tự ẩn nội dung, không tự khóa tài khoản hay tự đình chỉ nhóm** (chống triệt để **Report Bombing**): chỉ tăng `report_count`, đẩy `review_status = QUEUED` (nếu đang `NOT_REQUIRED`), tính lại `priority_score` với **trần chống Report Flood `min(25 * effective_report_count, 100)`** (`W_tier = 25` & `view_count = 0` với `USER`/`GROUP`, mốc `age_minutes = MIN(reports.created_at)` của báo cáo `OPEN`) và kích hoạt `ModerationAutoAssignService` chia bài cho Moderator 24/7; áp dụng Rate Limiting **`10 lần / giờ`** (`429` + `Retry-After`), **2 Partial Unique Index tách biệt** (`uq_reports_content_revision` và `uq_reports_entity_open`), kiểm tra tuổi tài khoản tối thiểu và **False Report tracking (`false_report:{reporterId}` trong Cache TTL `24h` — nếu `>= 5 lần / 24h` sau khi Moderator chốt `APPROVE` thì hạ trọng số báo cáo về `0` và giảm hạn mức gửi Report trong 24h)** |
| `POST` | `/api/v1/appeals` | Owner / Group Owner | Gửi kháng nghị (`entityType`: `POST\|COMMENT\|DIRECT_MESSAGE\|GROUP`, `entityId`, `reason <= 1000` ký tự; Rate Limit **`3 lần / ngày`**, vượt ngưỡng trả `429` + `Retry-After`): tác giả gửi cho nội dung `HIDDEN`/`HELD_FOR_REVIEW` (gồm cả ảnh bị tự xóa mềm ở mức `CRITICAL` hoặc tạm ẩn ở mức `HIGH`), hoặc **Chủ nhóm (`OWNER`) gửi cho Nhóm cộng đồng (`GROUP`) đang `SUSPENDED`** (`content_revision = 0`, `appealed_decision_version = groups.decision_version` [`>= 1`, bổ sung ở `V5` — tăng mỗi khi `MODERATOR` hoặc `ADMIN` đổi trạng thái nhóm để tránh lỗi `23514`/`23505`], đẩy `groups.review_status = 'APPEALED'` với `W_tier = 70`) |

---

## 7. Nhóm Kiểm duyệt viên 24/7 & Quản trị (`Moderation & Admin`)

### 7.1. Moderator 24/7 Operations *(Độc quyền `MODERATOR` — `USER` & `ADMIN` gọi nhận `403 FORBIDDEN`)*
| Method | Endpoint | Quyền | Mô tả |
| :--- | :--- | :--- | :--- |
| `PATCH` | `/api/v1/moderation/me/duty` | Mod | Bật/tắt trạng thái Đang trực (`{ "onDuty": true \| false }`) bằng upsert/cập nhật bảng `moderator_duty_sessions` theo `user_id` (`is_on_duty`, `duty_updated_at = NOW()`); khi tắt `false` lập tức xóa toàn bộ `moderation_claims` chưa hoàn thành trong cùng `@Transactional`, khôi phục `previous_review_status` và chạy chia lại |
| `GET` | `/api/v1/moderation/queue?riskTier=CRITICAL\|HIGH\|REVIEW\|UNKNOWN&reviewStatus=&entityType=POST\|COMMENT\|DIRECT_MESSAGE\|USER\|GROUP&assignedToMe=&page=1&size=20` | Mod | Hàng chờ ưu tiên theo tác động (**`ORDER BY priority_score DESC, created_at ASC`**); hỗ trợ lọc `entityType` (đủ 5 loại gồm **`USER`** & **`GROUP`**), `riskTier` (`CRITICAL`, `HIGH`, `REVIEW`, `UNKNOWN`) và `assignedToMe=true` cho tab *"Được giao cho tôi"* |
| `POST` | `/api/v1/moderation/queue/next` | Mod | Kéo ngay 1 mục có **`priority_score` cao nhất (`ORDER BY priority_score DESC, created_at ASC`)** kế tiếp vào hàng chờ cá nhân (`FOR UPDATE SKIP LOCKED`, không gặp `409 CLAIM_CONFLICT`); trả `200 OK` hoặc `204 No Content` nếu hàng chờ trống |
| `GET` | `/api/v1/moderation/{entityType}/{entityId}` | Mod | Chi tiết toàn cảnh: (1) `POST`/`COMMENT`: trả nội dung, chuỗi bình luận kéo dài, ảnh (OCR + `visualSafety`), `aiAnalyses`, `harassmentEvents`, `reports`, `appeals`, `auditLogs`; (2) **`GET /api/v1/moderation/DIRECT_MESSAGE/{id}`** áp dụng ranh giới riêng tư 2 cổng (`RULE-S07`): khi vào `QUEUED` do **AI tự đẩy ảnh chat mức `HIGH`** (chưa có `Report` và chưa có `Appeal`) thì **CHỈ trả đúng 1 tin nhắn/ảnh bị gắn cờ đó** kèm kết quả AI (**`contextMessages: []` — tuyệt đối KHÔNG mở cửa sổ 10 tin nhắn văn bản xung quanh**); **chỉ mở cửa sổ 10 tin nhắn ngữ cảnh** khi có thành viên gửi `Report` hoặc người gửi gửi `Appeal`; (3) **`GET /api/v1/moderation/USER/{userId}`**: trả toàn cảnh hồ sơ từ `users` + `profiles` (`username`, `displayName`, `bio`, `avatarUrl`, `coverUrl`, `gradeLevel`, `gender`, `interests`, `role`, `status`, `createdAt`), `reports`, thống kê nội dung từng bị `HIDDEN`, `harassmentEvents` (vai trò `actor_user_id`), `auditLogs`; (4) **`GET /api/v1/moderation/GROUP/{groupId}`**: trả toàn cảnh nhóm (`name`, `description`, `avatarUrl`, `privacy`, `status`, `createdBy`, `memberCount`, `createdAt`), `reports`, `appeals`, thống kê số bài trong nhóm từng bị `HIDDEN`/`HELD_FOR_REVIEW`, danh sách bài viết bị gắn cờ/ẩn gần đây trong nhóm và `auditLogs` *(`MODERATOR` được quyền xem cả nhóm `PRIVATE` khi có Report/Appeal)* |
| `POST` / `DELETE` | `/api/v1/moderation/{entityType}/{entityId}/claim` | Mod | Nhận / Nhả khóa duyệt mềm thủ công cho ca đặc biệt (`entityType`: `POST\|COMMENT\|DIRECT_MESSAGE\|USER\|GROUP`, `moderation_claims`, `leaseUntil = +10m`, trả `409 CLAIM_CONFLICT` nếu người khác đang giữ) |
| `POST` | `/api/v1/moderation/{entityType}/{entityId}/decision` | Mod | Chốt quyết định kiểm duyệt (bắt buộc `reason`; hỗ trợ Optimistic Locking `expectedDecisionVersion` / `expectedContentRevision` & kiểm tra lease `moderation_claims` còn hạn, lệch trả `409 CONFLICT`). (1) Với **nội dung (`POST`/`COMMENT`/`DIRECT_MESSAGE`)**, đặc biệt với ca **ảnh `HIGH` đang `HELD_FOR_REVIEW` (cả Bài viết & Chat)**: chốt **`APPROVE`** chuyển về `PUBLISHED`, đóng `OPEN` reports sang `'DISMISSED'`, mở lại quyền tải tại `GET /api/v1/media/{mediaId}`, evict cache (với `POST`), bắn SSE `moderation.updated` để UI gỡ **khung mờ cứng** và hiển thị lại ảnh gốc (đồng thời tăng `false_report:{reporterId}` TTL `24h` nếu có báo cáo `OPEN` — Lớp 5); chốt **`HIDE`** chuyển sang `HIDDEN`, đóng `OPEN` reports sang `'RESOLVED'`, giữ khóa tải `403`/`404`, evict cache (với `POST`), tăng `strike:{authorId}` (Lớp 3), bắn SSE `moderation.updated` đổi sang thẻ *"Ảnh đã bị ẩn do vi phạm tiêu chuẩn an toàn"* + nút **Gửi kháng nghị** cho tác giả/người gửi. (2) Với **`USER`**: `action` = **`SUSPEND_USER`** \| **`APPROVE`** (khóa hàng `users` `FOR UPDATE`, `content_revision = 0`, `decision_version = COUNT(*) + 1`, giữ `before_visibility = NULL, after_visibility = NULL`, lưu `beforeStatus`/`afterStatus` vào `audit_logs.details_json`; Moderator chỉ được `SUSPEND_USER` tài khoản **mang vai trò `USER` trong `user_roles`/`roles`**, cấm tự khóa mình hoặc tài khoản `MODERATOR`/`ADMIN` → `403 FORBIDDEN`; **`SUSPEND_USER` kèm xả hàng chờ hàng loạt — Lớp 4:** ngoài đặt `SUSPENDED`, evict cache, **đóng ngay kết nối SSE đang mở**, đóng `OPEN` reports sang `'RESOLVED'` & xóa `moderation_claims` của `USER`, Backend **tự động ẩn hàng loạt** toàn bộ bài viết, bình luận và tin nhắn (cả ảnh lẫn văn bản bị báo cáo) đang `QUEUED`/`UNDER_REVIEW`/`APPEALED` của `author_id` sang `visibility_status = 'HIDDEN'`, `review_status = 'RESOLVED'`, đóng các `reports` (`OPEN → RESOLVED`) và `appeals` đang `OPEN` sang `status = 'RESOLVED', outcome = 'REJECTED'` (kèm `resolved_by`, `resolved_at`, `resolution_reason`) gắn với các nội dung bị ẩn này trong cùng transaction, xóa toàn bộ `moderation_claims` liên quan, evict cache bài/Feed và ghi `audit_logs`; `APPROVE` đặt `users.review_status = 'RESOLVED'`, đóng `OPEN` reports sang `'DISMISSED'`, đặt lại `report_count = 0`, `priority_score = 0`, tăng `false_report:{reporterId}` TTL `24h` và xóa `moderation_claims`). (3) Với **`POST /api/v1/moderation/GROUP/{groupId}/decision`**: khóa hàng `groups` `FOR UPDATE`, `content_revision = 0`, `groups.decision_version = decision_version + 1` (tương ứng `V5`, ghi vào `moderation_decisions`), giữ `before_visibility = NULL, after_visibility = NULL` (lưu `beforeStatus`/`afterStatus` vào `audit_logs.details_json`), hỗ trợ 3 hành động: **`APPROVE`** (`groups.review_status = 'RESOLVED'`, đóng `OPEN` reports sang `'DISMISSED'`, đặt lại `groups.report_count = 0` & `priority_score = 0`, tăng `false_report:{reporterId}` TTL `24h`, xóa `moderation_claims`), **`SUSPEND_GROUP`** (`groups.status = 'SUSPENDED'`, `review_status = 'RESOLVED'`, đóng `OPEN` reports sang `'RESOLVED'`, xóa `moderation_claims`, evict cache nhóm & Feed công khai), **`RESTORE_GROUP`** (`groups.status = 'ACTIVE'`, `review_status = 'RESOLVED'`, đặt lại `groups.report_count = 0` & `priority_score = 0`, **tự đóng mọi `appeals` đang `OPEN` của nhóm sang `status = 'RESOLVED', outcome = 'UPHELD'` kèm `resolved_by`, `resolved_at`, `resolution_reason`**, xóa `moderation_claims` nếu có, evict cache) |
| `GET` | `/api/v1/moderation/appeals?status=OPEN&page=1&size=20` | Mod | Danh sách kháng nghị đang chờ xử lý (gồm 4 loại `POST`, `COMMENT`, `DIRECT_MESSAGE`, `GROUP`) |
| `POST` | `/api/v1/moderation/appeals/{appealId}/resolve` | Mod | Giải quyết kháng nghị (`outcome`: `UPHELD\|REJECTED`, `resolutionReason`): nếu `UPHELD` khôi phục `PUBLISHED` (nội dung) hoặc thực hiện `RESTORE_GROUP` đặt `groups.status = 'ACTIVE'` (nhóm), ghi `audit_logs` |
| `GET` | `/api/v1/moderation/queue/stats` | Mod | Thống kê hàng đợi phục vụ bàn làm việc Moderator *(đọc danh sách đang trực từ `moderator_duty_sessions`)*: `{ queuedCount, underReviewCount, appealedCount, aiErrorRate, oldestQueuedAt, onDutyModerators: [{ userId, username, displayName, activeClaimsCount, dutyUpdatedAt }] }` |
| `GET` | `/api/v1/moderation/audit-logs?entityType=&entityId=&page=1&size=30` | Mod | Tra cứu lịch sử kiểm toán **trong phạm vi kiểm duyệt** (`POST`, `COMMENT`, `DIRECT_MESSAGE`, `USER`, `GROUP` — không bao gồm nhật ký quản trị `POLICY`/`SYSTEM` của Admin) |

**`PATCH /api/v1/moderation/me/duty` — Request & Response (`200 OK`):**
```json
// Request
{
  "onDuty": true
}

// Response
{
  "userId": "mod1-uuid",
  "onDuty": true,
  "dutyUpdatedAt": "2026-12-17T08:00:00Z",
  "activeClaimsCount": 1,
  "maxConcurrentClaims": 3
}
```

**`GET /api/v1/moderation/queue` — Mẫu 1 phần tử trong `items[]`:**
```json
{
  "entityType": "POST",
  "entityId": "post-uuid",
  "contentRevision": 1,
  "visibilityStatus": "HELD_FOR_REVIEW",
  "reviewStatus": "QUEUED",
  "riskTier": "CRITICAL",
  "priorityScore": 152.4,
  "viewCount": 240,
  "reportCount": 2,
  "claimedByReviewerId": null,
  "leaseUntil": null,
  "createdAt": "2026-12-17T07:45:00Z"
}
```
*(Quy ước khi `entityType = "USER"` hoặc `"GROUP"`: `contentRevision: 0`, `visibilityStatus: null`, `riskTier: null`, `viewCount: 0`, `W_tier = 25` — hoặc `70` khi `APPEALED` **[chỉ áp dụng cho `GROUP`; `USER` không hỗ trợ bảng `appeals`]**, và `createdAt` là **`COALESCE(MIN(open_reports.created_at), entity.queued_at, NOW())`** (dùng `users.queued_at` / `groups.queued_at` bổ sung ở `V5` để không trả `null` khi user bị Lớp 3/Lớp 4 đẩy vào hàng chờ lúc có 0 report `OPEN` — tuyệt đối không dùng `users.created_at` hay `groups.created_at` để tính `age_minutes` hay tie-break).

**`POST /api/v1/moderation/{entityType}/{entityId}/decision` — Request:**
```json
{
  "expectedDecisionVersion": 1,
  "expectedContentRevision": 1,
  "action": "HIDE",
  "humanLabel": "HARASSMENT",
  "edgeCaseTags": ["sarcasm", "long_thread_context"],
  "reason": "Người dùng liên tục mỉa mai và công kích ngoại hình của tác giả qua 4 bình luận liên tiếp trong chuỗi hội thoại."
}
```
- `expectedDecisionVersion` *(tùy chọn nhưng khuyến nghị bắt buộc ở UI)* & `expectedContentRevision` *(cho nội dung)*: lệch phiên bản hoặc hết lease `moderation_claims` trả `409 CONFLICT`.
- `action`: `APPROVE` | `PUBLISH_FLAGGED` | `HIDE` | `RESTORE` *(với `POST`/`COMMENT`)*; `APPROVE` | `HIDE` | `RESTORE` *(với `DIRECT_MESSAGE` — không dùng `PUBLISH_FLAGGED`)*; `SUSPEND_USER` | `APPROVE` *(với `USER` — Moderator chỉ được `SUSPEND_USER` tài khoản mang vai trò `USER` trong `user_roles`/`roles`, trả `403 FORBIDDEN` nếu nhắm vào chính mình hoặc tài khoản `MODERATOR`/`ADMIN`)*; `APPROVE` | `SUSPEND_GROUP` | `RESTORE_GROUP` *(với `GROUP` — Nhóm cộng đồng)*
- `humanLabel`: `CLEAN` | `OFFENSIVE` | `HATE_SPEECH` | `HARASSMENT` | `SPAM` | `NSFW_SEXUAL` | `VIOLENCE_GORE` *(tùy chọn với `USER`/`GROUP`, bắt buộc với nội dung)*
- `edgeCaseTags`: mảng các thẻ chuẩn (đúng 8 thẻ): `sarcasm`, `slang_teencode`, `long_thread_context`, `coordinated_harassment`, `quote_or_defense`, `ocr_meme`, `visual_safety_borderline`, `false_positive_ai`

### 7.2. Admin System Management *(Độc quyền `ADMIN` — `USER` & `MODERATOR` gọi nhận `403 FORBIDDEN`; `ADMIN` không tham gia duyệt nội dung)*
| Method | Endpoint | Quyền | Mô tả |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/v1/admin/users?q=&role=&status=&onDuty=&page=1&size=20` | Admin | Tìm kiếm và quản lý tài khoản (`LEFT JOIN` bảng `moderator_duty_sessions` để đọc trạng thái `onDuty`, `dutyUpdatedAt` & đếm `activeClaimsCount` cho Moderator) |
| `POST` | `/api/v1/admin/users` | Admin | **Tạo trực tiếp tài khoản nội bộ** (chủ yếu tạo tài khoản `MODERATOR` riêng biệt mà không cần nâng cấp từ tài khoản học sinh `USER`): `{ "username", "email", "password", "displayName", "role": "MODERATOR", "reason": "..." }` — tạo đồng thời `users` + `profiles` + bản ghi `user_roles` (`assigned_by = adminId`) trong 1 `@Transactional`, băm mật khẩu BCrypt, bắt buộc `reason`, ghi `audit_logs`, trả `201 Created` |
| `GET` | `/api/v1/admin/groups?q=&status=ACTIVE\|SUSPENDED\|ARCHIVED&page=1&size=20` | Admin | Tìm kiếm và quản lý toàn bộ Nhóm cộng đồng (bao gồm cả nhóm `SUSPENDED`/`ARCHIVED`) |
| `PATCH` | `/api/v1/admin/groups/{groupId}/status` | Admin | **Đình chỉ hoặc khôi phục Nhóm cộng đồng ở cấp quản trị** (`{ "status": "SUSPENDED" \| "ACTIVE", "reason": "..." }`, độc lập với hàng chờ kiểm duyệt của Moderator) — bắt buộc `reason`, **tăng `groups.decision_version = decision_version + 1` (`V5` — nhưng `ADMIN` vẫn không ghi `moderation_decisions`, giữ chặt tách biệt vai trò)**, ghi `audit_logs`, evict cache nhóm & Feed công khai; nếu `SUSPENDED` đặt `groups.review_status = 'RESOLVED'`, đóng `OPEN` reports sang `'RESOLVED'` & xóa `moderation_claims` liên quan; nếu `ACTIVE` đặt `groups.review_status = 'RESOLVED'`, đặt lại `report_count = 0` & `priority_score = 0`, đóng mọi `appeals` đang `OPEN` của nhóm sang `status = 'RESOLVED'` (`outcome = 'UPHELD'`, ghi lý do Admin khôi phục) trong cùng transaction và xóa `moderation_claims` |
| `PATCH` | `/api/v1/admin/users/{userId}/role` | Admin | Cấp/chuyển vai trò (`{ "role": "USER" \| "MODERATOR", "reason": "..." }`, cấm tự đổi vai trò chính mình hoặc tác động lên tài khoản `ADMIN`) — **thay thế bản ghi trong `user_roles` trong cùng `@Transactional`** (mỗi tài khoản 1 vai trò hiệu lực tại một thời điểm, không cộng dồn quyền; bảng `user_roles` sẵn sàng mở rộng multi-role về sau), **evict ngay cache quyền RBAC & hồ sơ người dùng**, thu hồi JWT hiện tại và ghi `audit_logs`; nếu thu hồi `MODERATOR` tự cập nhật `moderator_duty_sessions.is_on_duty = false`, `duty_updated_at = NOW()` theo `user_id` và nhả toàn bộ `moderation_claims` trong cùng `@Transactional` |
| `PATCH` | `/api/v1/admin/users/{userId}/status` | Admin | Toàn quyền khóa/mở **mọi** tài khoản (`{ "status": "SUSPENDED" \| "ACTIVE", "reason": "..." }`, kể cả mở lại tài khoản do Moderator khóa nhầm) — ghi `audit_logs`, evict cache user; nếu `SUSPENDED` tự cập nhật `moderator_duty_sessions.is_on_duty = false`, `duty_updated_at = NOW()` theo `user_id` và nhả toàn bộ `moderation_claims` trong cùng `@Transactional`, **đóng ngay toàn bộ kết nối SSE đang mở** và *(với tài khoản đang mang vai trò `USER` trong `user_roles`/`roles`)* xả hàng chờ hàng loạt Lớp 4 (đóng kèm `reports` `RESOLVED` & `appeals` đang `OPEN` sang `status = 'RESOLVED', outcome = 'REJECTED'` kèm `resolved_by`, `resolved_at`, `resolution_reason`); nếu mở khóa `SUSPENDED → ACTIVE` đặt lại `users.report_count = 0` & `priority_score = 0` |
| `PATCH` | `/api/v1/admin/users/{userId}/duty` | Admin | Tắt cưỡng bức trạng thái trực của Moderator (`{ "onDuty": false, "reason": "..." }`) — **bắt buộc có `reason`**, cập nhật `moderator_duty_sessions.is_on_duty = false`, `duty_updated_at = NOW()` theo `user_id` trong cùng `@Transactional` với việc ghi `audit_logs` và giải phóng ngay toàn bộ `moderation_claims` |
| `GET` | `/api/v1/admin/roles` | Admin | Tra cứu danh sách vai trò trong bảng `roles` (`code`, `description`, `permissionCount`, `createdAt`) (`ADMIN_ROLE:READ`) |
| `GET` | `/api/v1/admin/roles/{roleCode}/permissions` | Admin | Tra cứu ma trận quyền `(functionCode, commandCode)` của một vai trò từ bảng `permissions` (`ADMIN_PERMISSION:READ`) |
| `POST` / `DELETE` | `/api/v1/admin/roles/{roleCode}/permissions` *(và `/{functionCode}/{commandCode}`)* | Admin | Gán thêm hoặc thu hồi cặp `(functionCode, commandCode)` cho vai trò trong `permissions` (`ADMIN_PERMISSION:CREATE` / `DELETE`, bắt buộc `reason`, ghi `audit_logs` và **evict ngay cache quyền RBAC** trên Spring Cache; cấm tự thu hồi nhóm quyền phiên `AUTH` hoặc quyền quản trị lõi của `ADMIN`) |
| `GET` | `/api/v1/admin/system/stats` | Admin | **Giám sát tổng quan hệ thống (chỉ đọc — tách riêng khỏi `/moderation/queue/stats`; lọc danh sách đang trực từ `moderator_duty_sessions` qua `idx_mod_duty_sessions_on_duty` kết hợp `user_roles` và `users.status = 'ACTIVE'`):** `{ queuedCount, underReviewCount, appealedCount, aiErrorRate, oldestQueuedAt, onDutyModerators: [{ userId, username, displayName, activeClaimsCount, dutyUpdatedAt }] }` |
| `GET` | `/api/v1/admin/policies` | Admin | Xem cấu hình `policy_version` hiện hành (ngưỡng 5 mức `LOW`/`REVIEW`/`HIGH`/`CRITICAL`/`UNKNOWN` và trọng số `priority_score`) |
| `PATCH` | `/api/v1/admin/policies/active` | Admin | Cập nhật tham số chính sách và tăng `policy_version` (ghi `audit_logs`) |
| `GET` | `/api/v1/admin/audit-logs?entityType=&entityId=&actorId=&page=1&size=30` | Admin | Tra cứu nhật ký kiểm toán toàn hệ thống |

**Quy ước chi tiết cụm quản trị ma trận quyền (`/api/v1/admin/roles*`):**
- **`POST /api/v1/admin/roles/{roleCode}/permissions`:** JSON body `{ "functionCode": "POST", "commandCode": "READ", "reason": "..." }` (bắt buộc `reason` không rỗng; trả `201 Created`; trùng cặp `(role_code, function_code, command_code)` trả `409 CONFLICT`).
- **`DELETE /api/v1/admin/roles/{roleCode}/permissions/{functionCode}/{commandCode}?reason=...`:** Truyền `reason` bắt buộc qua query param `?reason=...` (URL-encoded, không rỗng — tránh lệ thuộc body của phương thức `DELETE`); cấm thu hồi nhóm quyền phiên `AUTH` hoặc quyền quản trị lõi (`ADMIN_ROLE`, `ADMIN_PERMISSION`) của `ADMIN` → trả `400 VALIDATION_ERROR` hoặc `403 FORBIDDEN`.
- **Quy ước ghi `audit_logs`:** Dùng `entity_type = 'SYSTEM'`, `entity_id = UUID.nameUUIDFromBytes(("ROLE:" + roleCode).getBytes(StandardCharsets.UTF_8))` (UUID tất định từ mã vai trò, giữ `audit_logs.entity_id UUID NOT NULL`), lưu `{ "roleCode", "functionCode", "commandCode", "action" }` vào `details_json` (khớp đúng 7 giá trị trong `ck_audit_logs_entity_type`, không dùng `'ROLE'`).

> *Ghi chú đồng bộ cache quyền RBAC:* Mọi thay đổi trên `user_roles` hoặc `permissions` bắt buộc **evict cache quyền ngay sau commit** (`Caffeine` ở Chặng 2–7 / `Redis 7` ở Chặng 8) để các request kế tiếp phản ánh chính xác ma trận quyền mới mà không phá vỡ bất kỳ contract JSON hiện có nào của Auth/Feed/Moderation/Admin.

---

## 8. Kênh Realtime SSE (`Server-Sent Events`)

Áp dụng thống nhất cho **Web Frontend (`frontend/`)** và **Android Mobile App (`mobile/` — chạy khi ứng dụng đang mở / foreground)**:

1. Client gọi `POST /api/v1/events/ticket` (Bearer JWT) → nhận `{ "ticket": "one-time-uuid", "expiresInSeconds": 60 }`.
2. Client mở `GET /api/v1/events/stream?ticket=<ticket>`.
   - **Heartbeat, Giới hạn kết nối & Auto-Reconnect:** Backend gửi **SSE Heartbeat định kỳ mỗi `25–30 giây`** (`event: heartbeat` hoặc `: ping`) để tránh proxy/trình duyệt/mạng di động ngắt kết nối nhàn rỗi sau 60 giây gây rớt trực oan cho Moderator; giới hạn tối đa **`5` kết nối SSE đồng thời/user**; khi tài khoản bị khóa (`SUSPENDED` bởi Moderator hoặc Admin), Backend **đóng ngay toàn bộ kết nối SSE đang mở** của user đó. Client Web & Android (`useSseEvents.ts`) tự động kết nối lại theo **Exponential Backoff** (xin one-time ticket mới qua `POST /api/v1/events/ticket`).
3. Các loại sự kiện (`event:`):
   - `moderation.updated`:
     - **Với `POST` / `COMMENT`:** gửi cho tác giả nội dung và cập nhật realtime trên Feed/Nhóm/Thread khi: (i) nội dung **thuần văn bản** đạt mức `HIGH` (`PUBLISHED_FLAGGED`, `QUEUED`) hoặc `CRITICAL` (`HELD_FOR_REVIEW`, `QUEUED`); (ii) **ảnh bài viết đạt mức `HIGH` ở bất kỳ nhánh ảnh nào — Visual Safety (`0.70–0.85`) HOẶC OCR chữ trên ảnh (`0.70–0.90`)** → `HELD_FOR_REVIEW` + **`QUEUED`** (`W_tier = 60`, Auto-Dispatch), UI lập tức thay ảnh bằng **khung mờ cứng** (`HardBlurPlaceholder`: *"Ảnh đang được kiểm duyệt viên ưu tiên kiểm tra"*, tuyệt đối không có nút "Nhấn để xem", khóa tải `403`/`404`; khi người khác F5 bài ẩn hoàn toàn); (iii) **ảnh Visual Safety mức `CRITICAL` (`>= 0.85`)** → tự động xóa mềm ngay (`HIDDEN`, `NOT_REQUIRED`); (iv) sau khi Moderator chốt quyết định ca ảnh `HIGH`: **`APPROVE`** → `PUBLISHED` (gỡ khung mờ cứng hiển thị lại ảnh gốc), **`HIDE`** → `HIDDEN` (đổi sang thẻ *"Ảnh đã bị ẩn do vi phạm tiêu chuẩn an toàn"* + nút **Gửi kháng nghị** cho tác giả).
     - **Với `DIRECT_MESSAGE` có ảnh (dùng chung cho `DIRECT` & `GROUP`):** phát `@Async` ngoài `@Transactional` tới **các thành viên đang mở kết nối SSE trong `conversation_participants`** (Web & Android foreground, loại trừ người đã chặn người gửi) khi: (i) ảnh đạt mức **`HIGH` (Visual Safety `0.70–0.85` HOẶC OCR `0.70–0.90`)** → `HELD_FOR_REVIEW` + **`QUEUED`** (`W_tier = 60`, Auto-Dispatch; Moderator chỉ xem đúng 1 ảnh bị gắn cờ đó, không mở 10 tin văn bản xung quanh), UI thay ngay bằng **khung mờ cứng** (`HardBlurPlaceholder`: *"Ảnh đang được kiểm duyệt viên ưu tiên kiểm tra"*, tuyệt đối không có nút "Nhấn để xem", phía người nhận giữ nút **Báo cáo / Chặn**, khóa tải `403`/`404`); (ii) ảnh đạt mức **`CRITICAL`** → tự động xóa mềm ngay (`HIDDEN`) + giữ **`review_status = NOT_REQUIRED`** (Zero-Human-Eyes); (iii) sau khi Moderator chốt quyết định: **`APPROVE`** → `PUBLISHED` (gỡ khung mờ cứng hiển thị lại ảnh gốc), **`HIDE`** → `HIDDEN` (thẻ *"Ảnh đã bị ẩn do vi phạm tiêu chuẩn an toàn"* + nút **Gửi kháng nghị** cho người gửi).
     ```json
     {
       "entityType": "POST",
       "entityId": "post-uuid",
       "conversationId": null,
       "contentRevision": 1,
       "visibilityStatus": "HIDDEN",
       "reviewStatus": "NOT_REQUIRED",
       "riskTier": "CRITICAL",
       "updatedAt": "2026-12-18T09:40:01Z"
     }
     ```
     *(Khi `entityType = "DIRECT_MESSAGE"`, trường `conversationId` chứa UUID hội thoại để UI chat Web/Android định tuyến cập nhật tức thì.)*
   - `queue.item_updated` *(gửi cho `MODERATOR` để cập nhật hàng chờ; gửi bản tóm tắt chỉ số tối giản `AdminSystemStatsSummarySsePayload` cho `ADMIN` nếu đang mở dashboard `/admin/system` — tuyệt đối không chứa `entityId`, `claimedByReviewerId`, nội dung hay gửi `queue.item_assigned`/`dm.message_received` cho `ADMIN`)*: thông báo có mục mới vào hàng chờ hoặc trạng thái claim/decision vừa thay đổi:
     ```json
     // Payload cho MODERATOR
     {
       "entityType": "POST",
       "entityId": "post-uuid",
       "reviewStatus": "QUEUED",
       "riskTier": "HIGH",
       "priorityScore": 118.5,
       "claimedByReviewerId": null,
       "updatedAt": "2026-12-18T09:40:01Z"
     }
     ```
     ```json
     // Payload rút gọn cho ADMIN (AdminSystemStatsSummarySsePayload)
     {
       "entityType": "POST",
       "reviewStatus": "QUEUED",
       "riskTier": "HIGH",
       "updatedAt": "2026-12-18T09:40:01Z"
     }
     ```
   - `queue.item_assigned` *(gửi đích danh tới `MODERATOR` vừa được Auto-Dispatch giao bài)*:
     ```json
     {
       "entityType": "POST",
       "entityId": "post-uuid",
       "contentRevision": 1,
       "riskTier": "HIGH",
       "priorityScore": 118.5,
       "reviewStatus": "UNDER_REVIEW",
       "leaseUntil": "2026-12-17T08:10:00Z",
       "assignedAt": "2026-12-17T08:00:00Z"
     }
     ```
     *(Lưu ý chống treo bài: nếu kết nối SSE của Moderator đang `ON_DUTY` bị ngắt quá `2–3 phút` không nối lại, Backend tự cập nhật `moderator_duty_sessions.is_on_duty = false`, `duty_updated_at = NOW()` và nhả toàn bộ `moderation_claims` trong cùng `@Transactional`.)*
   - `dm.message_received` *(gửi `@Async` ngoài `@Transactional` tới các thành viên đang mở kết nối SSE trong hội thoại `DIRECT`/`GROUP`, loại trừ người gửi và người có chặn 2 chiều `BLOCKED` với người gửi; `body` đã đi qua `ProfanityMasker`; dùng `DmMessageReceivedSsePayload` rút gọn — không gửi `senderId`, `riskTier`, `canAppeal`)*:
     ```json
     {
       "id": "message-uuid",
       "conversationId": "conversation-uuid",
       "sender": { "id": "user1-uuid", "username": "user1", "displayName": "Nguyễn Minh An", "avatarUrl": null },
       "body": "Nội dung tin nhắn (đã qua ProfanityMasker nếu có từ thô tục nặng)",
       "media": null,
       "visibilityStatus": "PUBLISHED",
       "createdAt": "2026-12-18T09:40:01Z"
     }
     ```

---

## 9. Giao kèo nội bộ: Spring Boot ↔ Python AI Service (`:8000`)

- **Bảo mật đường truyền (`mTLS — TLS 1.3`, Internal CA):**
  - **Base URL:** Khi bật mTLS (`vikids.ai.mtls.enabled=true`), sử dụng `https://localhost:8000` (chạy local mTLS) hoặc `https://ai-service:8000` (Docker / Production).
  - **Phía Server AI Service (`:8000`):** Dùng chứng chỉ `ai-service.crt` (bắt buộc có SAN `DNS:ai-service, DNS:localhost, IP:127.0.0.1`) + `ai-service.key` do Internal CA (`ca.crt` + `ca.key`) ký, chạy Uvicorn với `--ssl-ca-certs` và `--ssl-cert-reqs 2` (`ssl.CERT_REQUIRED`) để bắt buộc xác thực Client Certificate từ Internal CA — mọi kết nối thiếu hoặc sai chứng chỉ bị từ chối ngay tại tầng TLS.
  - **Phía Client Backend (`:8080`):** Cấu hình qua `vikids.ai.mtls.*` (`enabled`, `key-store`, `key-store-password`, `trust-store`, `trust-store-password`), nạp `backend-keystore.p12` (`backend.crt` + `backend.key`, `KeyManagerFactory`) để xuất trình chứng chỉ Client và `truststore.p12` (`ca.crt`, `TrustManagerFactory`) để thẩm định SAN của `ai-service.crt` vào `SSLContext` trên `JdkClientHttpRequestFactory` (giữ nguyên HTTP Keep-Alive Pool; chỉ cho phép `enabled: false` ở unit test mock, còn kênh thật dùng `enabled: true` và có test tích hợp mTLS riêng).
  - **Bảo mật khóa:** Chỉ commit script sinh chứng chỉ (`scripts/generate-mtls-certs.ps1` / `.sh`), tuyệt đối đưa `certs/`, `*.key`, `*.p12`, `*.jks`, `*.srl` vào `.gitignore`.
- **Xác thực tầng ứng dụng song song (Defense in Depth) & Truy vết:** Bắt buộc giữ song song `Authorization: Bearer <AI_SERVICE_TOKEN>` (tối thiểu 32 ký tự, constant-time `hmac.compare_digest`, tuyệt đối không lộ ra Web Frontend `NEXT_PUBLIC_*` hay Android Mobile `EXPO_PUBLIC_*`) và header truy vết `X-Request-Id`.
- **Timeout khuyến nghị:** Connect `3s`, Read `15s–60s` (HTTP Keep-Alive Pool).

### 9.1. `GET /health`
Trả `{ "status": "ready", "service": "vikids-ai-service", "engine_mode": "visobert", "model_version": "visobert-v1.1", "lexicon_version": "vi-lexicon-v1", "threshold": 0.41 }`.

### 9.2. `POST /api/v1/moderate/text` *(và alias tương thích ngược `/api/v1/moderate`)*
**Request:**
```json
{
  "schema_version": "1.0",
  "request_id": "550e8400-e29b-41d4-a716-446655440000",
  "entity_type": "COMMENT",
  "content_id": "comment-uuid",
  "content_revision": 1,
  "text": "Nội dung bình luận cần kiểm tra",
  "author_id": "user-uuid",
  "parent_id": "parent-comment-uuid",
  "mentioned_user_ids": ["target-user-uuid"],
  "timestamp": "2026-12-16T09:40:00Z",
  "context": {
    "post_id": "post-uuid",
    "post_text": "Nội dung bài viết gốc",
    "recent_comments": [
      {
        "comment_id": "prev-comment-uuid",
        "author_id": "user-uuid",
        "parent_id": null,
        "text": "Bình luận trước đó trong chuỗi hội thoại",
        "timestamp": "2026-12-16T09:35:00Z"
      }
    ],
    "conversation_id": null,
    "recent_messages": [],
    "complete": true
  }
}
```
*(Khi `entity_type = "DIRECT_MESSAGE"` có `Report`/`Appeal`: `conversation_id` chứa UUID hội thoại và `recent_messages` chứa tối đa `10` tin nhắn ngữ cảnh dạng `{ message_id, sender_id, text, has_media, timestamp }`; với ảnh chat `HIGH` tự quét không có `Report`/`Appeal`, `recent_messages` để mảng rỗng `[]`.)*

### 9.3. `POST /api/v1/moderate/multimodal` *(Chặng 6 — Caption + OCR chữ trên ảnh/meme + Visual Safety NSFW/Bạo lực)*
**Request bổ sung mảng `media_items` (chỉ nhận `IMAGE`, kèm `sha256_checksum` để dedup/cache AI) và `context` tùy chọn:**
```json
{
  "schema_version": "1.0",
  "request_id": "req-uuid",
  "entity_type": "POST",
  "content_id": "post-uuid",
  "content_revision": 1,
  "text": "Caption bài viết",
  "author_id": "user-uuid",
  "context": null,
  "media_items": [
    {
      "media_id": "media-uuid",
      "media_type": "IMAGE",
      "sha256_checksum": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
      "local_path": "/shared/uploads/image-uuid.jpg"
    }
  ]
}
```

### 9.4. Response chuẩn (Advisory Output — dùng chung cho `/text` và `/multimodal`)
```json
{
  "schema_version": "1.0",
  "request_id": "550e8400-e29b-41d4-a716-446655440000",
  "content_id": "comment-uuid",
  "model_version": "visobert-v1.1",
  "lexicon_version": "vi-lexicon-v1",
  "threshold": 0.41,
  "toxicity_score": 0.82,
  "ai_label": "TOXIC",
  "suggested_action": "NEEDS_REVIEW",
  "decision_authority": "advisory",
  "target_evidence": {
    "target_user_id": "target-user-uuid",
    "method": "platform_mention",
    "confidence": "high"
  },
  "suspected_repeated_harassment": false,
  "evidence_comment_ids": [],
  "source_scores": {
    "caption_or_text": 0.82,
    "ocr": null,
    "visual_nsfw": null,
    "visual_violence": null
  },
  "extracted_media": [
    {
      "media_id": "media-uuid",
      "ocr_text": "",
      "ocr_boxes": [],
      "visual_safety": {
        "nsfw_score": 0.02,
        "violence_score": 0.05,
        "labels": [],
        "model_version": "clip-vit-b32"
      }
    }
  ],
  "signals": ["directed_insult_candidate", "slang_detected"],
  "note": "Kết quả mang tính khuyến nghị; kiểm duyệt viên người Việt ra quyết định cuối cùng.",
  "analyzed_at": "2026-12-16T09:40:01Z"
}
```
> *Ghi chú ánh xạ lưu trữ & enum chuẩn:* `source_scores` (object) lưu vào `ai_analyses.source_scores_json`; `signals` (array) lưu vào `ai_analyses.signals_json`. Giá trị `ai_label`: `CLEAN` | `TOXIC` | `HARASSMENT` | `NSFW` | `VIOLENCE` | `UNKNOWN`; `suggested_action`: `ALLOW` | `NEEDS_REVIEW` | `FLAG` | `HOLD` | `HIDE`; `signals` nhánh Hình ảnh: `ocr_toxic_detected`, `ocr_caption_conflict`, `ocr_low_confidence`, `nsfw_detected`, `violence_detected`, `visual_safety_borderline`.

---

## 10. Quy ước Hiển thị Trạng thái (UI Badge Mapping — Web Tailwind & Android NativeWind) & Tài khoản Seed Dev

| `visibilityStatus` | Nhãn tiếng Việt trên UI | Màu sắc chuẩn (Tailwind / NativeWind) |
| :--- | :--- | :--- |
| `PENDING_MODERATION` | Đang kiểm duyệt *(tương thích ngược enum, không dùng mặc định ở Publish-First)* | Xám / Xanh dương nhạt (`bg-slate-100 text-slate-700`) |
| `PUBLISHED` | Đã đăng | Xanh lá (`bg-emerald-100 text-emerald-800`) |
| `PUBLISHED_FLAGGED` | Đã đăng (Có cảnh báo) | Vàng hổ phách (`bg-amber-100 text-amber-800`) |
| `HELD_FOR_REVIEW` | Tạm giữ chờ kiểm duyệt | Cam (`bg-orange-100 text-orange-800`) |
| `HIDDEN` | Đã ẩn do vi phạm | Đỏ (`bg-rose-100 text-rose-800`) |
| `DELETED_BY_AUTHOR` | Đã xóa | Xám mờ (`bg-zinc-100 text-zinc-500`) |

**Tài khoản Seed mẫu (chỉ tạo ở profile `local` / `dev`, gán vai trò qua `user_roles` → `roles`):**
- Admin: `admin` / `admin@vikids.local` / `Admin123!` (vai trò `ADMIN`)
- Moderators *(2 tài khoản phục vụ test/demo trực đồng thời & Auto-Dispatch)*:
  - `mod1` / `mod1@vikids.local` / `Mod12345!` (vai trò `MODERATOR`)
  - `mod2` / `mod2@vikids.local` / `Mod12345!` (vai trò `MODERATOR`)
- Users: `user1` (`user1@vikids.local` / `User1234!`) và `user2` (`user2@vikids.local` / `User1234!`) (vai trò `USER`)
