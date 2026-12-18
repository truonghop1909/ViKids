# 02. Mô tả Luồng Nghiệp vụ, Vòng đời Nội dung & Quyết định Kỹ thuật

Tài liệu này mô tả chi tiết các luồng xử lý cốt lõi, State Machine, tham số cụ thể của **Policy Engine (`v1.0`)** và các quyết định kỹ thuật đã chốt (Auth, SSE, Media Storage, DM Privacy, Mobile Network) cho mạng xã hội an toàn dành cho trẻ em Việt Nam **ViKids**, nhằm triển khai đồng nhất giữa **Backend, AI Service, Web Frontend (`frontend/`) và Android Mobile App (`mobile/`)**.

---

## 1. Các Quyết định Kỹ thuật đã chốt (Architecture Decisions)

| Hạng mục | Quyết định đã chốt | Lý do & Cách triển khai |
| :--- | :--- | :--- |
| **Xác thực (Auth) & Thu hồi phiên** | **JWT Access Token** (HS256, thời hạn `24h` ở dev) trả về qua JSON khi đăng nhập, gửi qua header `Authorization: Bearer <token>`, kèm **JWT Revocation** (blacklist token tới hết hạn trong Cache khi `logout` hoặc đổi mật khẩu `PATCH /api/v1/auth/password`). Trên Android (`mobile/`), JWT bắt buộc lưu bằng `expo-secure-store` (không dùng plain `AsyncStorage`). | Đơn giản, dùng chung 100% giữa Web Next.js (`:3000`) và Android (`mobile/`) ↔ Spring Boot (`:8080`), vẫn đảm bảo đăng xuất/đổi mật khẩu vô hiệu hóa token cũ ngay lập tức. |
| **Xác thực SSE (`/events/stream`)** | **Short-lived SSE Ticket:** Client gọi `POST /api/v1/events/ticket` (dùng JWT Bearer) để nhận `ticket` dùng 1 lần (hết hạn sau `60 giây`), sau đó mở `GET /api/v1/events/stream?ticket=...`. Trên Android, SSE chỉ chạy khi ứng dụng đang mở (foreground). | Trình duyệt `EventSource` chuẩn không hỗ trợ gửi header `Authorization`, đồng thời tránh đưa JWT dài hạn lên URL query log; tái sử dụng thống nhất trên cả Web và Android. |
| **Cấu hình mạng Mobile Android (`mobile/`)** | Dùng biến môi trường `EXPO_PUBLIC_API_BASE_URL`: `http://10.0.2.2:8080/api/v1` cho Android Emulator và `http://<LAN_IP>:8080/api/v1` cho máy Android thật cùng mạng. | Cho phép `mobile/` kết nối trực tiếp Spring Boot (`:8080`) dùng chung bộ REST API với Web; tuyệt đối không kết nối PostgreSQL (`:5432`) hay Python AI (`:8000`). |
| **Lưu trữ Ảnh cục bộ, Xóa EXIF/GPS 100% & Dọn rác** | Tách interface `MediaStorageService` (mặc định lưu tại `${VIKIDS_STORAGE_DIR:../storage/uploads}` với tên file `<uuid>.<ext>`), dùng chung `POST /api/v1/media/upload` cho cả bài viết (kể cả bài trong nhóm cộng đồng) và tin nhắn (`DIRECT`/`GROUP`); `ImageCompressionService` đặt trần DoS `20MB`, kiểm tra magic bytes MIME, **xóa sạch 100% EXIF/GPS (kể cả `<= 5MB`)**, nén xuống `<= 5MB` nếu còn vượt ngưỡng; phục vụ qua `GET /api/v1/media/{mediaId}` (kiểm tra RBAC theo `posts` — gồm thành viên `APPROVED` nhóm `PRIVATE` — hoặc theo `conversation_participants` của `direct_messages`, trả kèm `X-Content-Type-Options: nosniff`, `ETag` và `Cache-Control: private, must-revalidate`). Chạy job `@Scheduled` hằng ngày dọn ảnh mồ côi (`post_id IS NULL` và chưa gắn chat quá `24h`). | Không lộ đường dẫn vật lý & tọa độ GPS của trẻ, tiết kiệm băng thông mà không rò rỉ RBAC, tránh rác ổ đĩa, dễ thay bằng S3/MinIO sau này. |
| **Chiến lược Cache, Tối ưu & Rate Limit** | Dùng lớp trừu tượng **Spring Cache** với **Caffeine** từ Chặng 2 (khử trùng `POST /posts/{id}/view` `10–15p`, JWT blacklist, hồ sơ user cơ bản, `friendIds`/`blockedUserIds`, `policy_version`, `queue/stats` TTL ngắn) và **nâng cấp sang Redis 7 ở Chặng 8** khi đo tải (không sửa code nghiệp vụ). **Tuyệt đối không cache DM/Group Chat, bài nhóm `PRIVATE` vào cache Feed công khai & hàng chờ kiểm duyệt; evict ngay khi `CRITICAL`/Moderator ẩn nội dung.** Bắn SSE nhóm chat chạy `@Async` ngoài `@Transactional` chỉ fan-out tới thành viên đang online; bật Gzip, tránh `N+1` bằng batch query/DTO Projection, cấu hình HikariCP + HTTP Keep-Alive Pool sang FastAPI, dedup kết quả AI theo `sha256_checksum` ảnh / hash text, Rate Limiting (`login`, `register`, `upload`, `create`, `reports`, mời thành viên nhóm tối đa `50` người/lượt), `X-Request-Id` xuyên suốt 3 tầng và Spring Boot Actuator. | Vừa tối ưu đúng chỗ từ nền móng (kể cả nhóm chat/nhóm cộng đồng đông người không giới hạn thành viên), vừa bảo toàn 100% tính nhất quán RBAC/DM Privacy và có số liệu đo đạc rõ ràng ở Chặng 8. |
| **Quyền riêng tư Tin nhắn (`DIRECT`/`GROUP`) & Cổng mở quyền Moderator (`RULE-S07`)** | Chỉ bạn bè (`ACCEPTED`) mới được nhắn tin 1–1 (`DIRECT`) hoặc được mời vào Nhóm chat (`GROUP` — không giới hạn thành viên, tối đa `50` người/lượt mời). Tin nhắn thuần văn bản (`media_id IS NULL`) không quét AI tự động (`PUBLISHED` + `NOT_REQUIRED`), chỉ qua AI & mở 10 tin ngữ cảnh khi bị `Report`. Ảnh chat (`media_id IS NOT NULL`) được AI quét OCR + Visual Safety: `LOW`/`REVIEW`/`UNKNOWN` giữ `PUBLISHED` + `NOT_REQUIRED`; mức `CRITICAL` tự xóa mềm `HIDDEN` + `NOT_REQUIRED` (Zero-Human-Eyes, chỉ mở 10 tin ngữ cảnh khi có `Appeal`); riêng mức **`HIGH` (Visual Safety hoặc OCR)** chuyển ngay **`HELD_FOR_REVIEW` + khung mờ cứng (không có nút nhấn xem, khóa tải `403/404` với mọi User/Guest) + `QUEUED`** (`W_tier = 60`, Auto-Dispatch) nhưng **Moderator chỉ xem đúng tin nhắn/ảnh bị gắn cờ `HIGH` đó — tuyệt đối không mở 10 tin nhắn văn bản xung quanh** (10 tin ngữ cảnh chỉ mở khi có `Report` hoặc `Appeal`). | Bảo vệ trẻ em nhất quán trên mọi ảnh `HIGH` (cả Feed lẫn Chat) bằng khung mờ cứng + duyệt ưu tiên nhanh mà vẫn bảo vệ tối đa quyền riêng tư hội thoại văn bản (`RULE-S07`). |
| **Chế độ chạy AI ở môi trường dev** | Cấu hình qua `AI_ENGINE_MODE` (`rule_baseline` / `tfidf_svm` / `visobert`). Mặc định khi dev/CI trên máy CPU chưa tải weights nặng có thể dùng `rule_baseline` hoặc `tfidf_svm`; khi chạy thực nghiệm/demo đầy đủ bật `visobert`. | Tránh làm treo máy khi chạy test tự động Chặng 2–3, vẫn giữ nguyên 100% schema JSON đầu ra. |
| **Giới hạn nhận bài tự động (`Auto-Dispatch`)** | Cấu hình `maxConcurrentClaims` (mặc định `3`) qua Backend application properties; lưu trạng thái trực trên 2 cột `users.is_on_duty` & `users.duty_updated_at` (Flyway `V5`, **không tạo bảng lịch trực mới**). | Gọn nhẹ, tái sử dụng trọn vẹn `review_claims` (`lease_until = +10 phút`) và kênh SSE sẵn có, giữ nguyên **20 bảng CSDL**. |

---

## 2. Luồng 1 — Đăng bài / Chia sẻ / Bình luận (100% Publish-First) & Kiểm duyệt AI bất đồng bộ

```mermaid
sequenceDiagram
    autonumber
    actor User as Người dùng (Web / Android)
    participant API as Social API (Spring Boot)
    participant DB as PostgreSQL
    participant Worker as Moderation Worker (Spring)
    participant AI as AI Service (Python FastAPI)
    participant Mod as Moderator 24/7 (Web Desktop)

    User->>API: POST /api/v1/posts (hoặc /comments) + Idempotency-Key
    API->>DB: BEGIN TX: Insert Post/Comment (PUBLISHED — Publish-First)<br/>+ Insert ModerationJob (QUEUED)<br/>+ Insert AuditLog (CREATE)
    DB-->>API: COMMIT OK
    API-->>User: 201 Created (ID + visibility_status=PUBLISHED — hiển thị ngay)

    loop Poll hàng đợi định kỳ
        Worker->>DB: SELECT ... FROM moderation_jobs WHERE status IN (QUEUED, RETRY_WAIT)<br/>FOR UPDATE SKIP LOCKED
        Worker->>DB: Update job -> PROCESSING (claim_token, lease_until)
        Worker->>DB: Gom ngữ cảnh (Post gốc, Comment cha, <=15 comment gần nhất, ảnh post_media)
        Worker->>AI: POST /api/v1/moderate/text (hoặc /multimodal) + Bearer Token
        AI-->>Worker: 200 OK (advisory: toxicity_score, ai_label, target, repeated_evidence, ocr, visual_safety)
        Worker->>DB: Kiểm tra khớp content_revision & expected_decision_version
        Worker->>DB: Policy Engine v1.0 (5 mức) + PriorityScoreService<br/>-> Update visibility/review/risk_tier/priority_score<br/>+ Insert ai_analyses + attack_events + AuditLog (AI_APPLIED)
        Worker-->>User: Đẩy SSE event moderation.updated (gỡ khỏi UI ngay nếu CRITICAL -> HELD_FOR_REVIEW)
        Worker-->>Mod: Đẩy SSE queue.item_updated / Auto-Dispatch (nếu REVIEW / HIGH / CRITICAL / UNKNOWN)
    end
```

### Quy tắc xử lý bất thường trong Luồng 1
1. **Chống tạo trùng (`Idempotency-Key`):** Cùng `(author_id, create_key)` và cùng `request_hash` → trả `200 OK` + header `Idempotency-Replayed: true`; cùng key nhưng khác `request_hash` → trả `409 Conflict`.
2. **Stale Revision Protection:** Tác giả sửa bài trong lúc AI đang chạy (`content_revision` tăng, vẫn giữ `PUBLISHED` khi lưu bản sửa) → job revision cũ đánh dấu `SUCCEEDED` với `outcome = 'STALE_IGNORED'`, **tuyệt đối không ghi đè**.
3. **Human Decision Protection:** Moderator đã chốt quyết định trước khi AI trả về (`decision_version` tăng) → Worker bỏ qua kết quả AI (`STALE_IGNORED`).
4. **Lỗi AI / Timeout:** Không làm mất nội dung và **không ẩn oan**; nội dung giữ `PUBLISHED`, job chuyển `RETRY_WAIT` với backoff `5s → 15s → 30s` (tối đa 3 lần). Hết retry → `FAILED_PERMANENTLY`, cập nhật `risk_tier = UNKNOWN`, `review_status = QUEUED`, tính lại `priority_score` để Moderator 24/7 xử lý thủ công.

> **Lớp che hiển thị nhanh `ProfanityMasker` (bảo vệ tức thì trong 1–3 giây Publish-First):** Khi dựng DTO trả về cho `USER` / `GUEST` (Feed, Chi tiết bài viết, Bình luận, Tin nhắn `DIRECT`/`GROUP` và payload SSE `dm.message_received`), `common/ProfanityMasker.java` (bật/tắt qua `ViKidsProperties` `vikids.profanity-mask.enabled: true`) che nhanh danh sách thu hẹp ~20–30 từ chửi thề thô tục nặng tuyệt đối thành `***` (so khớp theo `word boundary`, không phân biệt hoa/thường; **không** đưa các từ đa nghĩa/phụ thuộc ngữ cảnh như *chó, điên, chết, ngu...* để tránh che nhầm câu bình thường, nhường AI Chặng 4 xử lý). **Nguyên tắc lưu trữ bất biến:** **TUYỆT ĐỐI KHÔNG** ghi đè `***` khi lưu vào PostgreSQL (`posts.body`, `comments.body`, `direct_messages.body` luôn lưu nguyên bản gốc); mọi luồng gửi sang `ai-service` (`ModerationWorker`, `ContextBuilderService`) và mọi API dành cho `MODERATOR`/`ADMIN` (`/api/v1/moderation/**`, `/api/v1/admin/**`, `audit_logs`) **luôn giữ nguyên văn bản gốc chưa che** để không làm sai lệch mô hình AI và không mất bằng chứng kiểm duyệt/kháng nghị.

---

## 3. Luồng 2 — Bài đăng có Hình ảnh (Image OCR, Visual Safety NSFW/Bạo lực & Hợp nhất Caption)

1. Người dùng chọn/chụp ảnh (`IMAGE`: `image/jpeg`, `image/png`, `image/webp`) và tải lên `POST /api/v1/media/upload` theo **cơ chế nén ảnh tự động 2 lớp + trần cứng chống DoS `20MB`** (không báo lỗi làm gián đoạn trải nghiệm khi ảnh `> 5MB`):
   - **Lớp 1 (Client — Ưu tiên):** Web (`PostComposer.tsx`, `ChatWindow.tsx` dùng Canvas API / `browser-image-compression`) và Android (`expo-image-manipulator`) tự động nén/resize ảnh `> 5MB` xuống `<= 5MB` (cạnh dài tối đa `2048px`, chất lượng khởi điểm `0.85`, hạ dần `0.75`/`0.65`) trước khi gửi lên server.
   - **Lớp 2 (Backend — `ImageCompressionService`):** Đặt trần chống DoS `spring.servlet.multipart.max-file-size=20MB` (chỉ trả `413 PAYLOAD_TOO_LARGE` nếu tệp `> 20MB`). Với tệp `<= 20MB`, Spring Boot kiểm tra **magic bytes MIME thực tế** (`image/jpeg`, `image/png`, `image/webp`) trước; sau đó **luôn chạy bước chuẩn hóa hướng EXIF orientation và xóa sạch toàn bộ siêu dữ liệu EXIF / GPS / thông tin thiết bị cho 100% ảnh tải lên (kể cả ảnh `<= 5MB`)** để tuyệt đối không làm lộ tọa độ nhà/trường học của trẻ em; nếu sau bước này dung lượng vẫn `> 5MB` mới nén/resize (giữ tỷ lệ khung hình bằng `Thumbnailator` / `ImageIO`) xuống `<= 5MB`; cuối cùng mới tính `sha256_checksum` trên tệp đầu ra, lưu cục bộ theo UUID qua `MediaStorageService` (`post_media.file_size_bytes <= 5MB`) và tạo bản ghi `post_media`.
3. Khi tạo bài viết gắn `mediaIds`, bài được **hiển thị công khai ngay (`PUBLISHED`, 100% Publish-First)** và đẩy job bất đồng bộ. Worker gọi `POST /api/v1/moderate/multimodal` (connect timeout `3s`, read timeout `15s–60s`) chạy song song 3 phân tích:
   - **Nhánh Caption (`caption_or_text`):** Phân tích văn bản caption bài viết bằng bộ nhận diện văn bản tiếng Việt.
   - **Nhánh Chữ trên Ảnh (`ocr`):** Chạy `PaddleOCR` / `VietOCR` trên ảnh/meme/ảnh chụp màn hình → thu `ocr_text` + `ocr_boxes_json` → đưa `ocr_text` qua cùng bộ nhận diện văn bản độc hại tiếng Việt.
   - **Nhánh An toàn Thị giác (`visual_nsfw`, `visual_violence`):** Chạy mô hình pretrained (`CLIP`/`SigLIP` zero-shot hoặc kết hợp `Falconsai/nsfw_image_detection`/`NudeNet`) chấm điểm khả năng chứa nội dung **khiêu dâm (NSFW)** hoặc **bạo lực/máu me/vũ khí (Violence/Gore)**, lưu metadata vào `post_media.visual_safety_json`.
   - **Hợp nhất mức bài đăng theo 5 mức Policy `v1.0`:** Tổng hợp điểm và bằng chứng từ 4 nguồn (`caption_or_text`, `ocr`, `visual_nsfw`, `visual_violence`):
     - `0.35 <= score < 0.70` (hoặc caption–OCR mâu thuẫn / độ tin cậy OCR thấp) → `REVIEW`, giữ `PUBLISHED` + `QUEUED`.
     - **`HIGH`:**
       - Nếu là bài viết/bình luận **thuần văn bản** (`0.70 <= toxicity_score < 0.90` / repeated harassment, không dính ảnh mức `HIGH`) → `PUBLISHED_FLAGGED` + `QUEUED`.
       - **Nếu bất kỳ nhánh ảnh nào đạt `HIGH`** — gồm **Visual Safety (`0.70 <= visual_nsfw/visual_violence < 0.85`)** HOẶC **chữ OCR trên ảnh (`0.70 <= ocr/toxicity_score < 0.90`)** → chuyển ngay **`HELD_FOR_REVIEW` + `review_status = QUEUED`** (`W_tier = 60`, tính `priority_score` & kích hoạt ngay `ModerationAutoAssignService` chia bài cho Moderator đang `ON_DUTY`), khóa tải `403/404` tại `GET /api/v1/media/{mediaId}` với mọi User/Guest (kể cả tác giả mở qua DevTools), bắn SSE `moderation.updated` để UI thay bằng **khung mờ cứng** (*"Ảnh đang được kiểm duyệt viên ưu tiên kiểm tra"*, tuyệt đối không có nút "Nhấn để xem"; khi người khác F5 bài `HELD_FOR_REVIEW` ẩn hoàn toàn khỏi Feed/Nhóm theo `RULE-S02`). Sau khi Moderator ra quyết định: chốt **`APPROVE`** → chuyển `PUBLISHED`, mở lại tải ảnh, evict cache & bắn SSE gỡ khung mờ cứng hiển thị lại ảnh gốc; chốt **`HIDE`** → chuyển `HIDDEN`, giữ chặn `403/404`, evict cache & bắn SSE đổi sang thẻ *"Ảnh đã bị ẩn do vi phạm tiêu chuẩn an toàn"* kèm nút **Gửi kháng nghị** cho tác giả.
     - **`CRITICAL`:** nếu do văn bản thuần (hoặc OCR bài viết không chạm Visual Safety `>= 0.85`) đạt `toxicity_score >= 0.90` → rút tạm sang `HELD_FOR_REVIEW` + `QUEUED` (`W_tier = 75`) chờ Moderator xác nhận; **nếu do Hình ảnh Visual Safety (`visual_nsfw >= 0.85` hoặc `visual_violence >= 0.85`)** → Policy Engine **tự động xóa mềm ngay sang `HIDDEN` + `NOT_REQUIRED`** (ẩn hẳn khỏi Feed công khai tức thì qua SSE `moderation.updated`, chặn tải ảnh `403/404`, evict cache, **không đẩy lên hàng chờ bắt Mod duyệt lại**, chỉ giữ bằng chứng kín cho `audit_logs` và mở cho Mod khi tác giả gửi `Appeal` nếu AI nhận nhầm). Lớp **làm mờ mềm mặc định (blur + nút "Nhấn để xem")** chỉ áp dụng trên **UI Moderator** (`MediaEvidenceViewer`).

---

## 4. Luồng 3 — Tương tác Mạng xã hội (Like, Share, Kết bạn, Chặn, Nhắn tin 1–1, Nhóm chat & Nhóm cộng đồng)

### 4.1. Thả tim (Like) & Chia sẻ (Share)
- **Thả tim (`POST`/`DELETE /api/v1/posts/{id}/like` và `/comments/{id}/like`):** Chỉ thao tác được trên nội dung mà người dùng có quyền xem (`PUBLISHED`, `PUBLISHED_FLAGGED`); thao tác idempotent (bấm like lại không lỗi).
- **Chia sẻ (`POST /api/v1/posts` có `sharedPostId`):**
  - Chỉ cho phép chia sẻ bài gốc ở trạng thái `PUBLISHED` hoặc `PUBLISHED_FLAGGED` (và không cho share vòng tròn). **Tuyệt đối cấm chia sẻ (`sharedPostId`) bài viết từ nhóm cộng đồng kín (`groups.privacy = 'PRIVATE'`) ra ngoài (`403 FORBIDDEN`)**.
  - Nếu bài chia sẻ **có caption** → lưu ngay `PUBLISHED` (Publish-First) và đi qua luồng kiểm duyệt AI bất đồng bộ (`Worker` → `Policy Engine v1.0`). Nếu bài gốc về sau bị ẩn (`HIDDEN`), phần khung nhúng bài gốc trên bài chia sẻ hiển thị thông báo *"Nội dung gốc hiện không khả dụng"* (không rò rỉ nội dung bị ẩn).

### 4.2. Kết bạn & Chặn người dùng (Friendship & Block)
- Trạng thái quan hệ trong `friendships`: `PENDING` → `ACCEPTED` (hoặc hủy/từ chối xóa bản ghi), và trạng thái bảo vệ `BLOCKED`.
- Khi `A` chặn `B` (`BLOCKED` với `requester_id = A`):
  - Tự động chấm dứt quan hệ bạn bè nếu đang là `ACCEPTED`/`PENDING`.
  - Hai bên không gửi được tin nhắn 1–1 mới, không gửi được lời mời kết bạn hoặc mời vào nhóm, `B` không thể bình luận vào bài viết của `A`, và **`GET /api/v1/feed` cùng `GET /api/v1/posts/{postId}` tự động ẩn bài viết 2 chiều** của người đã chặn hoặc người đã chặn mình.
  - **Trong cùng Nhóm chat (`type = 'GROUP'`):** `B` không bị đá khỏi nhóm, nhưng API tự động ẩn nội dung tin nhắn của `B` đối với `A` bằng placeholder (*"Tin nhắn từ người bạn đã chặn"*) và không đẩy nội dung tin của `B` qua SSE cho `A` (đồng thời chặn `A` tải ảnh đính kèm của `B` tại `GET /api/v1/media/{mediaId}`).

### 4.3. Nhắn tin 1–1 (`DIRECT`), Nhóm chat (`GROUP` — không giới hạn thành viên), Gửi Ảnh & Quyền riêng tư (`RULE-S07`)
- **Bảo vệ trẻ em khỏi người lạ (Stranger DM Protection) & Quy tắc Nhóm chat (`GROUP`):**
  - **Hội thoại 1–1 (`type = 'DIRECT'`):** Chỉ **hai người dùng đã kết bạn (`friendships.status = 'ACCEPTED'`) và không chặn nhau** mới được mở/tạo hội thoại và gửi tin nhắn (trả `403 FORBIDDEN` nếu chưa kết bạn hoặc đã hủy kết bạn/chặn).
  - **Nhóm chat (`type = 'GROUP'` — không giới hạn tổng số thành viên):** Dùng chung `conversations`, `conversation_participants` (có `role = 'OWNER' | 'MEMBER'`) và `direct_messages` (giữ nguyên `entity_type = 'DIRECT_MESSAGE'`). Mỗi request mời/thêm thành viên chỉ nhận **tối đa `50` `userId`/lần** kèm Rate Limiting (`429`) chống nhồi payload; chỉ được mời **bạn bè đã `ACCEPTED`** và không chặn nhau; `name` kiểm duyệt từ cấm và `avatar_url` chọn từ bộ preset whitelist an toàn. Khi `OWNER` rời nhóm mà vẫn còn thành viên khác, tự động chuyển `OWNER` cho thành viên tham gia sớm nhất (`ORDER BY joined_at ASC`); nếu là thành viên cuối cùng thì giữ lịch sử hội thoại rỗng.
  - **Hiệu năng cho nhóm đông người:** `GET /api/v1/conversations` không trả toàn bộ mảng thành viên mà chỉ trả `type`, `name`, `avatarUrl`, `memberCount`, tối đa `3–4` `previewParticipants`, `unreadCount` và `lastMessagePreview`; danh sách thành viên đầy đủ phân trang và tìm kiếm theo từ khóa tại `GET /api/v1/conversations/{id}/members?q=&page=1&size=20` (tái sử dụng GIN index `pg_trgm` trên `users(username, display_name)`). Bắn SSE (`dm.message_received`, `moderation.updated`) chạy bất đồng bộ (**`@Async` ngoài `@Transactional`**), chỉ fan-out tới các `userId` thành viên đang mở kết nối SSE trong registry (loại trừ người đã chặn người gửi).
  - Tin nhắn gồm văn bản (`body <= 2000` ký tự) và/hoặc 1 ảnh đính kèm (`mediaId` từ `POST /api/v1/media/upload`, xóa EXIF/GPS 100% & nén 2 lớp từ trần DoS `20MB` xuống lưu trữ `IMAGE` ≤ `5MB`, bắt buộc có ít nhất `body` không rỗng hoặc `mediaId`).
- Hệ thống phân tách nghiêm ngặt **2 nhánh xử lý & 2 mức mở quyền Moderator (`RULE-S07`)** cho cả `DIRECT` và `GROUP`:
  1. **Tin nhắn chỉ có văn bản (`media_id IS NULL` — Zero-Human-Eyes):** Không quét AI tự động — hiển thị ngay cho thành viên hội thoại (`PUBLISHED`, `review_status = NOT_REQUIRED`), chỉ tạo `ModerationJob` và mở cửa sổ 10 tin nhắn gần nhất cho Moderator khi có thành viên bấm **Báo cáo (`Report`)**.
  2. **Tin nhắn có đính kèm ảnh (`media_id IS NOT NULL`):**
     - Gửi và hiển thị ngay cho thành viên (`PUBLISHED` — 100% Publish-First), đồng thời Backend **tự động tạo `ModerationJob`** (`entity_type = 'DIRECT_MESSAGE'`, `QUEUED`) đẩy qua `/api/v1/moderate/multimodal` (chạy song song **OCR chữ tiếng Việt trên ảnh/meme** + **Visual Safety NSFW/bạo lực** + văn bản đi kèm nếu có):
       - **`LOW` / `REVIEW` / `UNKNOWN` (AI lỗi):** Giữ `PUBLISHED`, **`review_status = NOT_REQUIRED`** (Zero-Human-Eyes, không đẩy lên hàng chờ Moderator).
       - **`HIGH` (Visual Safety `0.70 <= visual_nsfw/visual_violence < 0.85` HOẶC chữ OCR `0.70 <= ocr/toxicity_score < 0.90`):** Policy Engine chuyển ngay sang **`visibility_status = 'HELD_FOR_REVIEW'`** và **`review_status = 'QUEUED'`** (`W_tier = 60`, `view_count = 0`), kích hoạt ngay `ModerationAutoAssignService` chia bài cho Moderator đang `ON_DUTY`, **khóa tải `403/404` tại `GET /api/v1/media/{mediaId}` với mọi User/Guest (kể cả người gửi/người nhận mở qua DevTools)**, và bắn SSE `moderation.updated` (`@Async`) tới **các thành viên đang online** để UI thay bằng **khung mờ cứng** (*"Ảnh đang được kiểm duyệt viên ưu tiên kiểm tra"*, tuyệt đối không có nút "Nhấn để xem"; phía người nhận vẫn giữ nút nhanh **Báo cáo / Chặn**). Sau khi Moderator quyết định: chốt **`APPROVE`** → chuyển `PUBLISHED`, mở lại tải ảnh & bắn SSE gỡ khung mờ cứng hiển thị lại ảnh gốc; chốt **`HIDE`** → chuyển `HIDDEN`, giữ chặn `403/404` & bắn SSE đổi sang thẻ *"Ảnh đã bị ẩn do vi phạm tiêu chuẩn an toàn"* kèm nút **Gửi kháng nghị** cho người gửi.
       - **`CRITICAL` (`visual_nsfw >= 0.85` hoặc `visual_violence >= 0.85` hoặc `toxicity_score >= 0.90`):** Policy Engine **tự động xóa mềm ngay ảnh/tin nhắn sang `HIDDEN`** và bắn SSE `moderation.updated` (`@Async`) tới **các thành viên đang online** (khóa tải tệp `403/404`), giữ **`review_status = NOT_REQUIRED`** (Zero-Human-Eyes — chỉ lưu bằng chứng kín phục vụ `audit_logs`, tuyệt đối không đẩy lên Moderator trừ khi người gửi chủ động gửi `Appeal`).
  3. **Phân biệt 2 cổng mở quyền Kiểm duyệt viên (`RULE-S07`) & RBAC Media:**
     - **Cổng 1 — AI tự đẩy ảnh chat `HIGH` sang `QUEUED` (không có `Report`/`Appeal`):** Moderator tại `GET /api/v1/moderation/DIRECT_MESSAGE/{id}` **chỉ được xem đúng 1 tin nhắn/ảnh bị gắn cờ `HIGH` đó** (hiển thị làm mờ mềm mặc định trên `MediaEvidenceViewer`), **tuyệt đối KHÔNG mở cửa sổ 10 tin nhắn văn bản xung quanh**.
     - **Cổng 2 — Thành viên chủ động gửi `Report` hoặc người gửi chủ động gửi `Appeal`:** Mở đầy đủ **cửa sổ 10 tin nhắn ngữ cảnh gần nhất + ảnh** (làm mờ mềm mặc định trên UI Mod) để Moderator thẩm định toàn cảnh.
     - **Khóa chặt tại `GET /api/v1/media/{mediaId}`:** Trong suốt thời gian ảnh ở trạng thái `HELD_FOR_REVIEW` hoặc `HIDDEN`, Backend **bắt buộc trả `403/404`** cho **mọi User/Guest (kể cả người gửi/người nhận)**, chỉ mở tải lại cho thành viên hiện tại trong `conversation_participants` (không bị chặn 2 chiều `BLOCKED`) khi ở trạng thái `PUBLISHED`/`PUBLISHED_FLAGGED` (hoặc sau khi Moderator chốt `APPROVE`). Moderator/Admin chỉ được tải khi `review_status IN ('QUEUED','UNDER_REVIEW','APPEALED','APPROVED','REJECTED','RESOLVED')`.

### 4.4. Nhóm cộng đồng (`groups` — không giới hạn tổng số thành viên & đủ 3 phạm vi tìm kiếm)
- **Tạo & Tham gia nhóm:** Mọi người dùng (`USER`) có thể tạo nhóm (`privacy = 'PUBLIC' | 'PRIVATE'`), tham gia ngay nhóm `PUBLIC` (`APPROVED`) hoặc gửi yêu cầu tham gia nhóm `PRIVATE` (`PENDING`). `name` & `description` bắt buộc kiểm duyệt từ cấm trước khi lưu; `avatarUrl` validate theo whitelist preset an toàn.
- **Đủ 3 phạm vi tìm kiếm (không thêm bảng/index mới):**
  1. **Tìm kiếm nhóm cộng đồng (`GET /api/v1/groups?q=&filter=all|joined&page=1&size=20`):** dùng GIN `pg_trgm` trên `groups(name)`; trả cả nhóm `PUBLIC` và `PRIVATE`, nhưng nhóm `PRIVATE` **chỉ trả metadata cơ bản** (`id`, `name`, `description`, `avatarUrl`, `privacy`, `memberCount`, `membershipStatus`) để người dùng tìm thấy và xin tham gia — tuyệt đối không lộ bài viết hay danh sách thành viên.
  2. **Tìm kiếm bài viết trong nhóm (`GET /api/v1/groups/{groupId}/posts?q=&page=1&size=20`):** lọc theo từ khóa `q` tái sử dụng GIN `pg_trgm` trên `posts(body)`, kiểm tra RBAC chặt cho nhóm `PRIVATE` và loại trừ bài viết của tài khoản bị chặn 2 chiều (`BLOCKED`).
  3. **Tìm kiếm thành viên trong nhóm (`GET /api/v1/groups/{groupId}/members?status=APPROVED|PENDING&q=&page=1&size=20`):** lọc theo `username`/`displayName` tái sử dụng GIN `pg_trgm` trên `users(username, display_name)` giúp Chủ nhóm/thành viên dễ tìm trong nhóm đông người (chỉ `OWNER` xem `status=PENDING`, chỉ thành viên `APPROVED` xem danh sách thành viên nhóm `PRIVATE`).
- **Quyền Chủ nhóm (`OWNER`):** Duyệt/từ chối đơn vào nhóm `PRIVATE`, mời bạn bè (`ACCEPTED`, **tối đa `50` người/lượt** kèm Rate Limiting `429`) hoặc gỡ thành viên, sửa thông tin nhóm (`name`, `description`, `avatarUrl`, `privacy`), xóa bài viết vi phạm nội quy trong nhóm (**ghi `audit_logs`**). Khi `OWNER` rời nhóm, tự động chuyển `OWNER` cho thành viên `APPROVED` tham gia sớm nhất (`ORDER BY joined_at ASC`), hoặc đánh dấu `groups.status = 'ARCHIVED'` nếu là thành viên cuối cùng.
- **Tái sử dụng 100% kiểm duyệt AI + Mod 24/7:** Thành viên `APPROVED` đăng bài gắn `groupId` (`POST /api/v1/posts`); mọi bài viết (`posts.group_id IS NOT NULL`) và bình luận trong nhóm đều chạy **100% Publish-First, AI 3 trọng tâm, Policy Engine `v1.0` và Hàng chờ Moderator 24/7**.
- **Chặn rò rỉ nhóm kín (`RULE-S02` & `RULE-P01`) & Hiệu lực khi nhóm bị `SUSPENDED`:**
  - `GET /api/v1/feed` chỉ trả bài ngoài nhóm (`group_id IS NULL`), bài nhóm `PUBLIC` đang `ACTIVE` và bài nhóm `PRIVATE` đang `ACTIVE` mà người gọi là thành viên `APPROVED` (Guest tuyệt đối không thấy bài nhóm `PRIVATE`).
  - `GET /api/v1/posts/{postId}`, `GET /api/v1/posts/{postId}/comments`, `GET /api/v1/media/{mediaId}` bắt buộc kiểm tra tư cách `APPROVED` với bài thuộc nhóm `PRIVATE` (trừ Moderator/Admin khi bài hoặc nhóm vào hàng chờ kiểm duyệt).
  - **Cấm chia sẻ (`sharedPostId`)** bài viết từ nhóm `PRIVATE` ra ngoài (`403 FORBIDDEN`).
  - **Tuyệt đối không cache** nội dung bài nhóm `PRIVATE` vào cache Feed công khai.
  - **Khi nhóm cộng đồng bị Moderator/Admin đình chỉ (`groups.status = 'SUSPENDED'`):** ẩn khỏi `GET /api/v1/groups` (khám phá/tìm kiếm), chặn mọi thao tác mới trong nhóm (đăng bài, bình luận, tham gia/duyệt thành viên, sửa nhóm → `403 FORBIDDEN`), và ẩn toàn bộ bài viết & ảnh thuộc nhóm khỏi `GET /api/v1/feed`, `GET /api/v1/posts/{id}`, `GET /api/v1/groups/{id}/posts` và `GET /api/v1/media/{id}` đối với Guest/User. *(Lưu ý bất biến `RULE-S07`: cơ chế kiểm soát nhóm này **chỉ áp dụng cho Nhóm cộng đồng `groups`**; Moderator tuyệt đối không tự ý soi hay quản lý Nhóm chat `conversations.type = 'GROUP'`.)*

---

## 5. Vòng đời Trạng thái Nội dung (100% Publish-First), Policy Engine (`v1.0`) & Điểm Ưu tiên (`priority_score`)

> *Tương thích ngược DB:* Giá trị `PENDING_MODERATION` vẫn được giữ trong enum và `V1__init_schema.sql` (không sửa `V1`), nhưng **không còn dùng làm trạng thái mặc định** khi người dùng đăng mới hoặc sửa bài/bình luận.

```mermaid
stateDiagram-v2
    [*] --> PUBLISHED : User tạo mới / Sửa nội dung (100% Publish-First)
    PUBLISHED --> PUBLISHED_FLAGGED : Policy HIGH (chỉ thuần văn bản)
    PUBLISHED --> HELD_FOR_REVIEW : Policy HIGH (mọi ảnh Visual Safety / OCR) / Policy CRITICAL (văn bản) / Mod tạm giữ
    PUBLISHED --> HIDDEN : Policy CRITICAL (ảnh tự xóa mềm) / Moderator HIDE
    PUBLISHED --> DELETED_BY_AUTHOR : Tác giả xóa mềm
    PUBLISHED_FLAGGED --> PUBLISHED : Moderator APPROVE (xác nhận sạch)
    PUBLISHED_FLAGGED --> HELD_FOR_REVIEW : Policy CRITICAL / Moderator tạm giữ
    PUBLISHED_FLAGGED --> HIDDEN : Moderator HIDE (vi phạm)
    PUBLISHED_FLAGGED --> DELETED_BY_AUTHOR : Tác giả xóa mềm
    HELD_FOR_REVIEW --> PUBLISHED : Moderator APPROVE
    HELD_FOR_REVIEW --> HIDDEN : Moderator HIDE (vi phạm)
    HELD_FOR_REVIEW --> DELETED_BY_AUTHOR : Tác giả xóa mềm
    HIDDEN --> PUBLISHED : Appeal được chấp nhận (RESTORE)
    HIDDEN --> DELETED_BY_AUTHOR : Tác giả xóa mềm
```

### 5.1. Bảng tham số mặc định của Policy Engine (`policy_version = "v1.0"` — 5 mức `risk_tier`)

| Mức rủi ro (`risk_tier`) | Điều kiện kích hoạt cụ thể (từ Advisory AI Output) | `visibility_status` | `review_status` | Ghi chú vận hành |
| :--- | :--- | :--- | :--- | :--- |
| **`LOW`** | `toxicity_score < 0.35` **và** `visual_nsfw < 0.35` **và** `visual_violence < 0.35` **và** `ai_label = CLEAN` **và** không có `lexicon_hit` mức nặng **và** `suspected_repeated_harassment = false` | `PUBLISHED` *(giữ nguyên)* | `NOT_REQUIRED` | Công khai bình thường trên Feed / Thread |
| **`REVIEW`** *(Trung bình)* | `0.35 <= toxicity_score < 0.70` **hoặc** `0.35 <= visual_nsfw < 0.70` **hoặc** `0.35 <= visual_violence < 0.70` **hoặc** `context_conflict` (mỉa mai/ngữ cảnh mâu thuẫn) **hoặc** mâu thuẫn caption–OCR / độ tin cậy OCR thấp | `PUBLISHED` *(giữ nguyên — AI không rút)* | `QUEUED` | Vẫn hiển thị, đợi Kiểm duyệt viên người Việt thẩm định theo `priority_score` |
| **`HIGH`** *(Cao — Thuần văn bản)* | `0.70 <= toxicity_score < 0.90` **hoặc** `suspected_repeated_harassment = true` **hoặc** xúc phạm hướng đối tượng rõ ràng (chỉ bài viết/bình luận **thuần văn bản**, không có ảnh chạm mức `HIGH`) | `PUBLISHED_FLAGGED` *(cảnh báo nhẹ, AI không tự rút)* | `QUEUED` | Đợi Kiểm duyệt viên thẩm định theo `priority_score` |
| **`HIGH`** *(Cao — Mọi nhánh Ảnh: Visual Safety & OCR trên Bài viết & Chat)* | `0.70 <= visual_nsfw < 0.85` **hoặc** `0.70 <= visual_violence < 0.85` **hoặc** `0.70 <= ocr / toxicity_score < 0.90` trên ảnh `post_media` | `HELD_FOR_REVIEW` *(**khung mờ cứng**, tuyệt đối không có nút nhấn xem; khóa tải `403/404` với mọi User/Guest)* | `QUEUED` | Tính `priority_score` (`W_tier = 60`) & kích hoạt ngay Auto-Dispatch cho Moderator `ON_DUTY` (riêng ảnh chat `HIGH` không có `Report`/`Appeal` thì Mod chỉ xem đúng 1 ảnh đó, không mở 10 tin ngữ cảnh). Mod chốt `APPROVE` → `PUBLISHED` (gỡ khung mờ cứng); chốt `HIDE` → `HIDDEN` + thẻ vi phạm + nút Kháng nghị |
| **`CRITICAL`** *(Cực cao — Thuần văn bản / OCR bài viết)* | `toxicity_score >= 0.90` (trên bài viết/bình luận không chạm ảnh Visual Safety `>= 0.85`) | `HELD_FOR_REVIEW` *(Policy Engine tự động rút tạm tức thì)* | `QUEUED` | Ẩn ngay khỏi Feed/Thread công khai qua SSE `moderation.updated`, đẩy đầu hàng chờ (`W_tier = 75`) chờ Moderator xác nhận |
| **`CRITICAL`** *(Cực cao — Ảnh Bài viết & Chat)* | `visual_nsfw >= 0.85` **hoặc** `visual_violence >= 0.85` *(và `toxicity_score >= 0.90` với ảnh chat)* | `HIDDEN` *(Policy Engine **tự động xóa mềm ngay**)* | `NOT_REQUIRED` | Gỡ hẳn tức thì qua SSE `moderation.updated`, chặn tải ảnh (`403`/`404`), evict cache (với bài viết), ghi `audit_logs`, **không bắt Mod duyệt lại**; chỉ giữ bằng chứng kín để Mod mở xem khi tác giả/người gửi gửi `Appeal` nếu AI nhận nhầm |
| **`UNKNOWN`** | AI lỗi / hết 3 lần retry (`FAILED_PERMANENTLY`) | `PUBLISHED` *(giữ nguyên — không ẩn oan)* | `QUEUED` *(bài viết/cmt)* / `NOT_REQUIRED` *(ảnh chat)* | Bài viết/bình luận đưa vào hàng chờ Moderator xử lý thủ công; ảnh chat giữ `NOT_REQUIRED` |

> **Chống Report Bombing & Quy tắc xử lý Báo cáo cộng đồng:** Mọi báo cáo từ người dùng (`POST /api/v1/reports`) **tuyệt đối KHÔNG tự động ẩn (`HELD_FOR_REVIEW` / `HIDDEN`) nội dung, không tự khóa tài khoản hay tự đình chỉ nhóm**, nhằm loại bỏ hoàn toàn nguy cơ nhóm tài khoản cố tình báo cáo tập thể để hạ bài sạch. Mỗi báo cáo hợp lệ (qua Rate Limiting `10 lần / giờ`, 2 Partial Unique Index trên `reports`, kiểm tra tuổi tài khoản tối thiểu và loại trừ các `reporter_id` bị hạ trọng số về `0` do báo cáo sai `>= 5 lần / 24h`) sẽ tăng `report_count`, đẩy `review_status = QUEUED` (nếu đang `NOT_REQUIRED`), tính lại `priority_score` (`+ min(25 * effective_report_count, 100)`) để đưa mục đó lên đầu hàng chờ Moderator 24/7 (`ORDER BY priority_score DESC, created_at ASC`) và kích hoạt `ModerationAutoAssignService` chia bài ngay. Cơ chế tự động tạm ẩn/xóa mềm chỉ áp dụng cho **Policy Engine AI** (thuần văn bản `CRITICAL >= 0.90` → `HELD_FOR_REVIEW`; **mọi ảnh `HIGH` Visual Safety `0.70–0.85` hoặc OCR `0.70–0.90` trên cả Bài viết & Chat → `HELD_FOR_REVIEW` + khung mờ cứng + `QUEUED`**; ảnh `CRITICAL` hoặc ảnh trùng `sha256_checksum` đã từng `HIDE`/`CRITICAL` → `HIDDEN` + `NOT_REQUIRED`).

### 5.2. Chấm điểm Ưu tiên Hàng chờ theo Tác động (`priority_score` — `PriorityScoreService`)
Thay cho việc sắp xếp thuần theo thời gian, mọi truy vấn hàng chờ (`GET /api/v1/moderation/queue`, `POST /api/v1/moderation/queue/next` và `ModerationAutoAssignService`) dùng thống nhất **`ORDER BY priority_score DESC, created_at ASC`**:

```text
priority_score = W_tier + min(25 * effective_report_count, 100) + (10 * log2(view_count + 1)) + min(age_minutes * 0.2, 20)
```

- **Trần điểm báo cáo chống Report Flood (`min(25 * effective_report_count, 100)`):** `effective_report_count` là số báo cáo hợp lệ sau khi áp dụng kiểm tra tuổi tài khoản tối thiểu và **loại trừ các tài khoản đang có `false_report:{reporterId} >= 5` trong 24h** (trọng số báo cáo bị hạ về `0`); đồng thời đặt **trần tối đa `100` điểm** từ báo cáo để nhóm nick clone không thể đẩy một bài sạch vượt lên trên các ca `CRITICAL` thật.
- **Trọng số nền `W_tier`:** `CRITICAL = 75`, `APPEALED = 70`, `HIGH = 60`, `REVIEW = 25`, **`USER` bị báo cáo (`entityType = USER`) = `25`** & **`GROUP` bị báo cáo (`entityType = GROUP`) = `25`** *(ngang mức `REVIEW`; nếu đang `APPEALED` dùng `W_tier = 70`)*, `UNKNOWN = 15` *(khi một mục vừa có `review_status = APPEALED` vừa có `risk_tier`, lấy trọng số `W_tier` cao hơn)*.
- **Nguồn `view_count` & Mốc tính `age_minutes` / tie-break `created_at ASC`:**
  - `posts`: dùng `posts.view_count` (tăng qua `POST /api/v1/posts/{postId}/view`, khử trùng theo `userId`/IP trong cửa sổ 10–15 phút chống spam F5); `age_minutes` tính theo `posts.created_at`.
  - `comments`: kế thừa `view_count` của bài viết cha (`posts.view_count`); `age_minutes` tính theo `comments.created_at`.
  - `direct_messages` bị báo cáo: dùng `view_count = 0`; `age_minutes` tính theo `direct_messages.created_at` (hoặc thời điểm báo cáo `OPEN` sớm nhất).
  - **`users` bị báo cáo (`entityType = USER`) & `groups` bị báo cáo (`entityType = GROUP`):** dùng **`W_tier = 25`** (hoặc `70` khi `APPEALED`) và **`view_count = 0`** (`W_tier + min(25 * effective_report_count, 100) + min(age_minutes * 0.2, 20)`). **Chống bẫy `users.created_at` / `groups.created_at`:** mốc tính `age_minutes` và tie-break `created_at ASC` trong hàng chờ cho cả `USER` và `GROUP` **bắt buộc dùng `MIN(reports.created_at)` của các báo cáo đang `OPEN`** (tuyệt đối không lấy ngày tạo tài khoản `users.created_at` hay ngày tạo nhóm `groups.created_at`).
- **Thời điểm tính lại & chống "đóng băng" `age_minutes` (`PriorityScoreService`):**
  - Tính lại `priority_score` mỗi khi có sự kiện: cập nhật kết quả AI, nhận thêm báo cáo (`Report`), có kháng nghị (`Appeal`), hoặc `view_count` của bài viết tăng qua các ngưỡng mới.
  - Để các bài ít lượt xem/không phát sinh sự kiện mới không bị đóng băng điểm chờ `age_minutes`, chạy thêm 1 tác vụ nền `@Scheduled` nhẹ mỗi **`5 phút`** cập nhật lại phần `age_minutes` cho các mục đang ở trạng thái `QUEUED` / `APPEALED` *(hoặc cộng trực tiếp `LEAST(EXTRACT(EPOCH FROM (NOW() - created_at)) / 60 * 0.2, 20)` trong câu truy vấn `ORDER BY` hàng chờ)*.

### 5.3. Cơ chế Chống spam 5 lớp bảo vệ Hàng chờ Kiểm duyệt viên 24/7 (Spring Cache — 0 bảng mới)
Giữ nguyên **100% Publish-First**, **Advisory-Only AI** (khóa tạm `429` chỉ hạn chế tốc độ ngắn hạn trong Cache, còn khóa tài khoản thật `SUSPEND_USER` vẫn do Moderator/Admin quyết định) và **giữ nguyên 20 bảng CSDL** (toàn bộ bộ đếm chạy trên **Spring Cache: Caffeine Chặng 2 → Redis 7 Chặng 8**, chỉ thêm 1 index `post_media(sha256_checksum)` trong `V2`):
1. **Lớp 1 — Rate Limit phân tầng theo `(userId, actionType)` & tuổi tài khoản (`RateLimitFilter`):** Phân 2 mức trần dựa trên `users.created_at` (tài khoản mới `< 24h` bị siết chặt hơn):
   - Đăng bài (`POST /api/v1/posts`): `5 bài / 10 phút` (tài khoản `< 24h`: `2 bài / 10 phút`).
   - Bình luận (`POST /api/v1/posts/{id}/comments`): `15 lần / phút` (`< 24h`: `5 lần / phút`).
   - Upload ảnh (`POST /api/v1/media/upload`): `10 ảnh / 10 phút` (`< 24h`: `3 ảnh / 10 phút`).
   - Gửi Báo cáo (`POST /api/v1/reports`): `10 lần / giờ`.
   - Gửi Kháng nghị (`POST /api/v1/appeals`): `3 lần / ngày`.
   - Khi vượt ngưỡng → trả ngay **`429 TOO_MANY_REQUESTS` kèm header `Retry-After`** (không ghi DB, không tạo `ModerationJob`).
2. **Lớp 2 — Chống lặp văn bản & Chặn lại ảnh đã từng bị kết luận vi phạm:**
   - *Văn bản (`Post`/`Comment`):* Chuẩn hóa `body` (chữ thường, bỏ khoảng trắng thừa/ký tự lặp) → tính `SHA-256` và lưu Cache theo khóa `dup:{userId}:{entityType}:{hash}` (TTL `5–10 phút`). Nếu cùng `userId` gửi lặp y hệt `>= 2–3 lần` trong cửa sổ này → chặn ngay `429 TOO_MANY_REQUESTS` + `Retry-After`.
   - *Ảnh (`post_media.sha256_checksum`):* Dùng index `post_media(sha256_checksum)` (tạo ở `V2`). Khi `ModerationWorker` xử lý ảnh mới upload, tra cứu xem `sha256_checksum` đã từng gắn với ảnh bị Moderator chốt `HIDE` hoặc AI chốt `CRITICAL` hay chưa; nếu trùng → **bỏ qua không gọi AI Service**, tự động đặt `visibility_status = 'HIDDEN'`, `review_status = 'NOT_REQUIRED'`, ghi `audit_logs` và bắn SSE `moderation.updated` gỡ ngay (không đẩy lại lên hàng chờ Moderator).
3. **Lớp 3 — Phạt nguội tự động khi vi phạm liên tiếp (Strike Cooldown trong Cache):**
   - Tăng bộ đếm `strike:{userId}` trong Cache mỗi khi `PolicyEngine` chấm nội dung của `userId` ở mức `HIGH`/`CRITICAL` hoặc Moderator chốt `HIDE`:
     - Đạt **`>= 3 lần` trong `30 phút`**: đặt cờ `cooldown:{userId}` khóa tạm quyền **đăng bài / bình luận / upload ảnh** trong **`15 phút`** (trả `429 TOO_MANY_REQUESTS` + `Retry-After`; vẫn cho đọc Feed và nhắn tin văn bản bình thường).
     - Đạt **`>= 5 lần` trong `24 giờ`**: nâng thời gian khóa tạm lên **`2 giờ`**, đồng thời tự động đặt `users.review_status = 'QUEUED'`, tính lại `priority_score` và kích hoạt `ModerationAutoAssignService` để Moderator thẩm định tài khoản.
4. **Lớp 4 — Tự động gom ca về `USER` & Xả hàng chờ hàng loạt khi `SUSPEND_USER`:**
   - *Gom ca spam:* Khi một `userId` có **`>= 5` mục nội dung đang `QUEUED` cùng lúc**, tự động đẩy thực thể `USER` của người đó lên `QUEUED` (hoặc nâng `priority_score`) để Moderator xử lý tận gốc 1 lần.
   - *Xả hàng chờ hàng loạt khi `SUSPEND_USER`:* Xem chi tiết tại Mục 6.3 (`POST /api/v1/moderation/USER/{userId}/decision`).
5. **Lớp 5 — Chống Report Flood & False Report:**
   - Trần điểm báo cáo `min(25 * effective_report_count, 100)` tại Mục 5.2 kết hợp kiểm tra tuổi tài khoản tối thiểu.
   - Theo dõi `false_report:{reporterId}` trong Cache (TTL `24h`): mỗi khi Moderator chốt `APPROVE` (xác nhận nội dung/user/nhóm không vi phạm), tăng bộ đếm báo cáo sai cho các `reporter_id` của đợt đó; nếu **`>= 5 lần` trong `24 giờ`** → hạ trọng số báo cáo của tài khoản đó về `0` và giảm hạn mức gửi Report trong `24 giờ`.

---

## 6. Luồng 4 — Vận hành Kiểm duyệt viên người Việt 24/7 (Trạng thái Trực, Auto-Dispatch & Human-in-the-Loop)

### 6.1. Cơ chế kiểm soát trạng thái Đang trực (`ON_DUTY` / `OFF_DUTY`) 3 lớp (Chống treo bài)
1. **Lớp 1 — Kiểm duyệt viên (`MODERATOR`) chủ động bật/tắt:**
   - Gọi `PATCH /api/v1/moderation/me/duty` với `{ "onDuty": true | false }` (qua nút gạt `DutyToggle.tsx` trên thanh điều hướng Moderator).
   - Khi bật `true`: cập nhật `users.is_on_duty = true`, `duty_updated_at = NOW()` và kích hoạt ngay bộ chia bài tự động.
   - Khi tắt `false`: cập nhật `is_on_duty = false`, **lập tức xóa toàn bộ `review_claims` chưa hoàn thành** của người đó, khôi phục `review_status` của từng mục về `previous_review_status` và chạy chia lại cho các Moderator khác đang `ON_DUTY`.
2. **Lớp 2 — Backend tự động bảo vệ khi mất kết nối / bỏ máy:**
   - Khi gọi `POST /api/v1/auth/logout` → tự động đặt `is_on_duty = false` và giải phóng toàn bộ `review_claims`.
   - Tận dụng kết nối SSE đang mở: Backend gửi **SSE Heartbeat định kỳ mỗi `25–30 giây`** (`event: heartbeat` hoặc `: ping`) để tránh proxy/trình duyệt/mạng di động ngắt kết nối nhàn rỗi sau 60 giây gây rớt trực oan, đồng thời giới hạn tối đa **5 kết nối SSE đồng thời/user**; nếu kết nối SSE của Moderator bị ngắt quá **`2–3 phút`** không nối lại → tác vụ nền tự chuyển `is_on_duty = false` và nhả toàn bộ `review_claims` (khôi phục `previous_review_status`).
   - Giữ nguyên cơ chế khóa mềm `lease_until = +10 phút` trên `review_claims` để thu hồi các mục mở máy nhưng không thao tác.
3. **Lớp 3 — Quản trị viên (`ADMIN`) giám sát & can thiệp:**
   - Theo dõi danh sách Moderator đang `ON_DUTY` kèm số `review_claims` đang giữ trong `GET /api/v1/moderation/queue/stats` và màn hình quản trị người dùng (`/admin/users`).
   - Cho phép Admin **tắt cưỡng bức trạng thái trực** qua `PATCH /api/v1/admin/users/{userId}/duty` (`{ "onDuty": false, "reason": "..." }`) — **bắt buộc có `reason`**, ghi `audit_logs` và giải phóng ngay toàn bộ `review_claims`.
   - Khi Admin khóa tài khoản (`SUSPENDED`) hoặc thu hồi vai trò `MODERATOR` → tự động đặt `is_on_duty = false`, nhả toàn bộ `review_claims`, evict cache user và **đóng ngay toàn bộ kết nối SSE đang mở** của tài khoản bị khóa.

### 6.2. Thuật toán Tự động Chia bài (`ModerationAutoAssignService`) & Kéo nhanh (`queue/next`)
1. **Hàng chờ Ưu tiên theo Tác động (`GET /api/v1/moderation/queue`):** Sắp xếp thống nhất theo **`ORDER BY priority_score DESC, created_at ASC`** (ưu tiên mục có mức rủi ro cao, nhiều báo cáo, độ lan tỏa lượt xem lớn và chờ lâu); hỗ trợ lọc *"Được giao cho tôi"* (`assignedToMe=true`), lọc `entityType` (`POST`, `COMMENT`, `DIRECT_MESSAGE`, **`USER`**, **`GROUP`**) và lọc `riskTier` (`CRITICAL`, `HIGH`, `REVIEW`, `UNKNOWN`).
2. **Auto-Dispatch (`ModerationAutoAssignService`):** Tái sử dụng hoàn toàn bảng `review_claims` (`lease_until = +10 phút`), chạy định kỳ (`@Scheduled` mỗi **`10–15 giây`**) và kích hoạt ngay khi có mục mới vào `QUEUED` / `APPEALED` hoặc khi có Moderator mới bật `ON_DUTY`:
   - Lọc danh sách `MODERATOR` đang `ACTIVE`, `is_on_duty = true`, có số `review_claims` còn hạn **`< maxConcurrentClaims`** (mặc định `3`).
   - Chọn kiểm duyệt viên có số `review_claims` đang giữ ít nhất (**Least-Loaded**; nếu bằng nhau chọn người có mốc hoàn thành quyết định gần nhất lâu hơn — **Round-Robin**).
   - Khóa mục có **`priority_score` cao nhất (`ORDER BY priority_score DESC, created_at ASC`)** trong hàng chờ bằng **`FOR UPDATE SKIP LOCKED`** (tránh 2 luồng chia trùng cùng 1 bài), ghi bản ghi vào `review_claims`, chuyển `review_status = UNDER_REVIEW` và phát sự kiện SSE **`queue.item_assigned`** tới đích danh Moderator vừa được giao.
   - Nếu hệ thống tạm không có Moderator nào đang `ON_DUTY`, các mục vẫn nằm an toàn ở trạng thái `QUEUED` / `APPEALED` và tự được chia ngay khi có người bật trực.
3. **Kéo nhanh mục kế tiếp & Claim thủ công:**
   - **`POST /api/v1/moderation/queue/next`:** Cho phép Moderator kéo ngay 1 mục có **`priority_score` cao nhất (`ORDER BY priority_score DESC, created_at ASC`)** kế tiếp vào hàng chờ cá nhân (dùng `FOR UPDATE SKIP LOCKED`, không gặp lỗi `409 CLAIM_CONFLICT`).
   - **`POST /api/v1/moderation/{entityType}/{id}/claim`:** Vẫn giữ nguyên cơ chế claim thủ công (`lease_until = now + 10 phút`, trả `409 CLAIM_CONFLICT` nếu người khác đang giữ lease còn hạn) cho Admin/Moderator xử lý ca đặc biệt.

### 6.3. Thẩm định ngữ cảnh & Ra quyết định chuẩn hóa
1. **Thẩm định ngữ cảnh chuyên sâu:** Kiểm duyệt viên xem trọn bộ:
   - **Với nội dung (`POST`, `COMMENT`, `DIRECT_MESSAGE`):** Nội dung gốc + **chuỗi bình luận kéo dài / ngữ cảnh hội thoại** *(riêng `GET /api/v1/moderation/DIRECT_MESSAGE/{id}`: nếu ảnh chat mức `HIGH` do AI tự đẩy `QUEUED` mà chưa có `Report`/`Appeal` thì **chỉ trả đúng 1 tin nhắn/ảnh bị gắn cờ đó, tuyệt đối KHÔNG mở cửa sổ 10 tin nhắn văn bản xung quanh**; cửa sổ 10 tin ngữ cảnh chỉ mở khi có `Report` hoặc `Appeal`)*; ảnh đính kèm với lớp phủ khung chữ OCR (`ocr_text`, `ocr_boxes_json`), điểm an toàn thị giác (`visual_safety_json`) và **chế độ làm mờ mềm mặc định (blur + nút "Nhấn để xem")** chỉ dành cho UI Moderator; bảng điểm AI (`ai_analyses`), danh sách sự kiện công kích lặp lại (`attack_events`), lịch sử báo cáo (`reports`) và nhật ký kiểm toán (`audit_logs`).
   - **Với người dùng bị báo cáo (`GET /api/v1/moderation/USER/{userId}`):** Toàn cảnh hồ sơ (`username`, `displayName`, `bio`, `avatarUrl`, `role`, `status`, `createdAt`), danh sách báo cáo `reports`, thống kê số nội dung từng bị `HIDDEN`, lịch sử `attack_events` (vai trò `actor_user_id`) và `audit_logs`.
   - **Với nhóm cộng đồng bị báo cáo (`GET /api/v1/moderation/GROUP/{groupId}`):** Toàn cảnh thông tin nhóm (`name`, `description`, `avatarUrl`, `privacy`, `status`, `createdBy`, `memberCount`, `createdAt`), danh sách báo cáo `reports`, thống kê số bài viết trong nhóm từng bị `HIDDEN`/`HELD_FOR_REVIEW`, danh sách bài viết bị gắn cờ/ẩn gần đây trong nhóm và `audit_logs` *(Moderator/Admin được quyền xem cả nhóm `PRIVATE` khi có `Report`/`Appeal` để thẩm định)*.
2. **Ra quyết định chuẩn hóa (`POST /api/v1/moderation/{entityType}/{id}/decision`):**
   - **Với nội dung (`POST`, `COMMENT`, `DIRECT_MESSAGE`):** Chọn hành động (`APPROVE`, `PUBLISH_FLAGGED`, `HIDE`, `RESTORE`), nhãn chuẩn người duyệt (`human_label`: `CLEAN`, `OFFENSIVE`, `HATE_SPEECH`, `HARASSMENT`, `SPAM`, `NSFW_SEXUAL`, `VIOLENCE_GORE`, tách biệt hoàn toàn với `ai_label`), gắn thẻ ca khó (`edge_case_tags`, tùy chọn nhiều thẻ trong đúng 8 thẻ chuẩn: `sarcasm`, `slang_teencode`, `long_thread_context`, `coordinated_harassment`, `quote_or_defense`, `ocr_meme`, `visual_safety_borderline`, `false_positive_ai`) và **bắt buộc nhập lý do (`reason`) không rỗng**. Backend ghi `moderation_decisions`, tăng `decision_version`, cập nhật trạng thái, xóa `review_claims`, ghi `audit_logs` và bắn SSE *(khi chốt `HIDE` tăng bộ đếm `strike:{authorId}` theo Lớp 3; khi chốt `APPROVE` đóng `OPEN` reports và tăng `false_report:{reporterId}` trong Cache TTL 24h cho các `reporter_id` của đợt đó theo Lớp 5)*.
   - **Với người dùng (`POST /api/v1/moderation/USER/{userId}/decision`):** Chọn hành động **`SUSPEND_USER`** (khóa tài khoản vi phạm) hoặc **`APPROVE`** (không vi phạm / đóng báo cáo), **bắt buộc có `reason` không rỗng**. Khi ghi `moderation_decisions` & `audit_logs` cho `USER`, quy ước `content_revision = 0` và `decision_version = COUNT(*) + 1` theo `(entity_type, entity_id)` (cho phép lưu nhiều đợt xử lý không trùng phiên bản).
     - **Rào chắn bảo mật bắt buộc tại Backend:** Moderator **chỉ được thực hiện `SUSPEND_USER` đối với tài khoản có `role = 'USER'`** — tuyệt đối **cấm** tự khóa chính mình hoặc khóa tài khoản `MODERATOR` / `ADMIN` (trả `403 FORBIDDEN`).
     - **Khi chốt `SUSPEND_USER` (kèm xả hàng chờ hàng loạt — Lớp 4):** đặt `users.status = 'SUSPENDED'`, `users.review_status = 'RESOLVED'`, đóng toàn bộ `reports` đang `OPEN` sang `RESOLVED`, xóa `review_claims` của `USER`, **evict ngay cache hồ sơ user** (chặn mọi request tiếp theo lập tức tại `JwtAuthenticationFilter`), **đóng ngay toàn bộ kết nối SSE đang mở** của tài khoản vừa bị khóa; đồng thời **tự động cập nhật hàng loạt** toàn bộ bài viết, bình luận và tin nhắn ảnh đang ở trạng thái `QUEUED` / `UNDER_REVIEW` của `author_id` đó sang `visibility_status = 'HIDDEN'`, `review_status = 'RESOLVED'`, xóa toàn bộ `review_claims` liên quan, evict cache bài viết/Feed và ghi đầy đủ `moderation_decisions` (`before_visibility = 'ACTIVE'`, `after_visibility = 'SUSPENDED'`) + `audit_logs`. Admin vẫn giữ toàn quyền khóa/mở mọi tài khoản (kể cả mở lại tài khoản do Moderator khóa nhầm) qua `PATCH /api/v1/admin/users/{userId}/status`.
     - **Khi chốt `APPROVE` (không vi phạm):** đặt `users.review_status = 'RESOLVED'`, đóng toàn bộ `reports` đang `OPEN` của tài khoản đó sang `RESOLVED`, **đặt lại `users.report_count = 0` và `users.priority_score = 0`** (tránh cộng dồn điểm phạt cho đợt báo cáo sau nếu có), tăng `false_report:{reporterId}` (TTL 24h) cho các `reporter_id` của đợt đó (Lớp 5), xóa `review_claims`, và ghi `moderation_decisions` (`before_visibility = 'ACTIVE'`, `after_visibility = 'ACTIVE'` hoặc `NULL`) + `audit_logs`.
   - **Với nhóm cộng đồng (`POST /api/v1/moderation/GROUP/{groupId}/decision`):** Bắt buộc có **`reason` không rỗng**; ghi `content_revision = 0` và `decision_version = COUNT(*) + 1` theo `(entity_type, entity_id)`. Hỗ trợ 3 hành động:
     - **`APPROVE`** (nhóm không vi phạm): đặt `groups.review_status = 'RESOLVED'`, đóng toàn bộ `reports` đang `OPEN` sang `RESOLVED`, đặt lại **`groups.report_count = 0` và `groups.priority_score = 0`**, tăng `false_report:{reporterId}` (TTL 24h) cho các `reporter_id` của đợt đó (Lớp 5), xóa `review_claims`, ghi `moderation_decisions` (`before_visibility = 'ACTIVE'`, `after_visibility = 'ACTIVE'` hoặc `NULL`) + `audit_logs`.
     - **`SUSPEND_GROUP`** (đình chỉ nhóm vi phạm): đặt `groups.status = 'SUSPENDED'`, `groups.review_status = 'RESOLVED'`, đóng toàn bộ `reports` đang `OPEN` sang `RESOLVED`, xóa `review_claims`, **evict ngay cache nhóm & Feed công khai**, ghi `moderation_decisions` (`before_visibility = 'ACTIVE'`, `after_visibility = 'SUSPENDED'`) + `audit_logs`.
     - **`RESTORE_GROUP`** (mở lại nhóm — Moderator/Admin dùng khi mở khóa nhầm hoặc kháng nghị được chấp nhận): đặt `groups.status = 'ACTIVE'`, `groups.review_status = 'RESOLVED'`, xóa `review_claims` (nếu có), evict cache nhóm & Feed, ghi `moderation_decisions` (`before_visibility = 'SUSPENDED'`, `after_visibility = 'ACTIVE'`) + `audit_logs`.

---

## 7. Luồng 5 — Báo cáo (`Report`) & Kháng nghị (`Appeal`)

- **Báo cáo (`POST /api/v1/reports`):** Hỗ trợ đủ 5 loại `entityType`: **`POST`, `COMMENT`, `DIRECT_MESSAGE`, `USER`, `GROUP`**.
  - **Không tự động ẩn nội dung / không tự khóa tài khoản / không tự đình chỉ nhóm:** Mọi báo cáo hợp lệ **tuyệt đối không** đổi `visibility_status` sang `HELD_FOR_REVIEW`/`HIDDEN`, không tự đổi `users.status = 'SUSPENDED'` và không tự đổi `groups.status = 'SUSPENDED'` (chống triệt để **Report Bombing**). Thay vào đó, Backend tăng `report_count`, đẩy `review_status = 'QUEUED'` (nếu đang `NOT_REQUIRED`), tính lại `priority_score` (`+ min(25 * effective_report_count, 100)`) để đưa mục đó lên đầu hàng chờ Moderator 24/7 và kích hoạt `ModerationAutoAssignService` chia bài ngay.
  - **Chống spam, Report Flood & báo cáo trùng:** Áp dụng Rate Limiting (`10 lần / giờ`, vượt ngưỡng trả `429 TOO_MANY_REQUESTS` + `Retry-After`), kiểm tra tuổi tài khoản tối thiểu khi tính trọng số spam (cấu hình được qua properties, có thể tắt trong test/dev), theo dõi `false_report:{reporterId}` trong Cache (TTL `24h` — tăng mỗi khi Moderator chốt `APPROVE`; đạt `>= 5 lần / 24h` → hạ trọng số báo cáo về `0` và giảm hạn mức gửi Report trong 24h); **chặn tự báo cáo chính mình (`400 VALIDATION_ERROR`)**; tách **2 Partial Unique Index** trên bảng `reports`: (1) `uq_reports_content_revision` trên `(entity_type, entity_id, content_revision, reporter_id) WHERE entity_type NOT IN ('USER', 'GROUP')` cho nội dung, và (2) `uq_reports_entity_open` trên `(entity_type, entity_id, reporter_id) WHERE entity_type IN ('USER', 'GROUP') AND status = 'OPEN'` (lưu `content_revision = 0`, chống báo cáo trùng tài khoản/nhóm đang chờ duyệt nhưng **cho phép báo cáo lại** nếu tái phạm sau khi đợt cũ đã `RESOLVED` mà không dính lỗi `23505`).
  - Với `DIRECT_MESSAGE`: báo cáo mở quyền kiểm duyệt viên xem cửa sổ 10 tin ngữ cảnh + ảnh (nếu có) và tạo `ModerationJob` phân tích AI (`RULE-S07`).
- **Kháng nghị (`POST /api/v1/appeals`):**
  - Với nội dung (`POST`, `COMMENT`, `DIRECT_MESSAGE`): chỉ tác giả được gửi khi nội dung đang `HIDDEN` hoặc `HELD_FOR_REVIEW`; gắn `appealed_decision_version = current decision_version` (hỗ trợ cả các ca bị Policy Engine tự ẩn `HELD_FOR_REVIEW`/`HIDDEN` khi `decision_version = 1` mà **chưa có bản ghi `moderation_decisions`** của con người).
  - Với **Nhóm cộng đồng (`entityType = 'GROUP'`)**: chỉ **Chủ nhóm (`OWNER`)** được gửi khi `groups.status = 'SUSPENDED'`, lưu `content_revision = 0`, `appealed_decision_version` khớp lần quyết định gần nhất, đẩy `groups.review_status = 'APPEALED'` (`W_tier = 70`).
  - Ràng buộc chung `UNIQUE (entity_type, entity_id, content_revision, appealed_decision_version)` đẩy `review_status = APPEALED` lên đầu hàng chờ (`W_tier = 70`).
- **Giải quyết kháng nghị (`POST /api/v1/moderation/appeals/{appealId}/resolve`):** `UPHELD` (khôi phục `PUBLISHED` & tăng `decision_version` cho nội dung, hoặc thực hiện `RESTORE_GROUP` đặt `groups.status = 'ACTIVE'` cho nhóm) hoặc `REJECTED` (giữ nguyên trạng thái ẩn/đình chỉ), bắt buộc `resolution_reason` và ghi `audit_logs`.
