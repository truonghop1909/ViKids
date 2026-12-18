# 01. Đặc tả Yêu cầu Hệ thống & Phân quyền (SRS & Use Cases)

Tài liệu đặc tả phạm vi chức năng, vai trò người dùng và yêu cầu phi chức năng cho nền tảng **ViKids** — **mạng xã hội an toàn dành cho trẻ em Việt Nam** có kiểm duyệt AI đa phương thức theo ngữ cảnh và đội ngũ Kiểm duyệt viên 24/7 (**Next.js 15 Web + React Native/Expo Android + Java Spring Boot 3.4.5 + Python FastAPI AI + PostgreSQL 16**).

---

## 1. Mục tiêu và nguyên tắc thiết kế cốt lõi

1. **Mạng xã hội an toàn dành cho trẻ em Việt Nam phục vụ bài toán kiểm duyệt thực tế:**
   - Cung cấp trải nghiệm mạng xã hội thân thiện, quen thuộc cho trẻ em Việt Nam: đăng bài (văn bản và hình ảnh), thả tim, bình luận đa cấp, chia sẻ bài viết, kết bạn/chặn và nhắn tin riêng tư 1–1, bảo vệ trẻ khỏi ngôn từ độc hại, bắt nạt mạng lặp lại, ảnh/meme chứa chữ phản cảm, nội dung NSFW & bạo lực.
2. **AI kiểm duyệt 3 trọng tâm (Text, Image OCR & Visual Safety, Context — Advisory-Only):**
   - **Văn bản (Text):** Quét caption bài viết, caption bài chia sẻ, bình luận và tin nhắn bị báo cáo để dò từ cấm, chửi thề, xúc phạm.
   - **Hình ảnh (OCR & Visual Safety):** Trích xuất chữ tiếng Việt trên ảnh, meme, ảnh chụp màn hình (`PaddleOCR` / `VietOCR`) đưa qua bộ nhận diện văn bản độc hại, đồng thời chạy bộ phân loại an toàn thị giác pretrained (`CLIP` / `SigLIP` / `ViT NSFW`) phát hiện **ảnh khiêu dâm (NSFW)** và **ảnh bạo lực/máu me/vũ khí (Violence/Gore)** rồi hợp nhất với caption.
   - **Ngữ cảnh hội thoại (Context & Repeated Harassment):** Phân tích bài gốc, bình luận cha, chuỗi bình luận gần nhất để xác định đối tượng (`target`), giảm báo động giả (trích dẫn/can ngăn/xin lỗi) và phát hiện hành vi công kích lặp lại.
   - AI chỉ trả tín hiệu tham khảo (`decision_authority = "advisory"`), **không truy cập PostgreSQL** và **không tự động xóa bài hay khóa tài khoản**.
3. **Kiểm duyệt viên con người người Việt 24/7 xử lý ca ngữ cảnh phức tạp:**
   - Hỗ trợ kiểm duyệt viên người Việt giải quyết nhanh các ca AI dễ nhầm: **mỉa mai (sarcasm), tiếng lóng/teencode, chơi chữ, ảnh meme chứa chữ ẩn ý, ảnh vùng xám nhạy cảm/bạo lực (nghệ thuật, y tế, phim/game), cuộc hội thoại kéo dài hoặc chuỗi bình luận công kích có hệ thống**.
4. **Trải nghiệm mượt mà 100% Publish-First (Async Moderation):**
   - Thao tác đăng/sửa bài viết (kể cả bài có ảnh, bài chia sẻ) và bình luận **hiển thị công khai ngay (`PUBLISHED`)** mà không treo chờ duyệt; AI chạy bất đồng bộ qua hàng đợi có timeout, retry, idempotency và chống ghi đè kết quả cũ. Cơ chế tự động rút tạm/xóa mềm **chỉ áp dụng cho Policy Engine AI**: với văn bản/OCR, mức `CRITICAL` (`>= 0.90`) tự rút tạm sang `HELD_FOR_REVIEW` (`QUEUED`); **riêng ảnh Visual Safety (NSFW/bạo lực — không làm mờ cho trẻ bấm xem)**, mức `HIGH` (`0.70–0.85`) tạm ẩn ngay sang `HELD_FOR_REVIEW` (`QUEUED`) và mức `CRITICAL` (`>= 0.85`) tự động xóa mềm ngay sang `HIDDEN` (`NOT_REQUIRED`). **Mọi báo cáo từ người dùng (`Report`) tuyệt đối không tự động ẩn nội dung hay tự khóa tài khoản** (chống triệt để Report Bombing) mà chỉ tăng `report_count` và đẩy `priority_score` lên đầu hàng chờ Moderator 24/7.

---

## 2. Vai trò người dùng & Ma trận phân quyền (RBAC)

| Nhóm chức năng | Guest | User | Moderator | Admin |
| :--- | :---: | :---: | :---: | :---: |
| Xem Feed & bình luận công khai (`PUBLISHED`, `PUBLISHED_FLAGGED`) | ✓ | ✓ | ✓ | ✓ |
| Đăng ký / Đăng nhập / Quản lý hồ sơ & phiên cá nhân | ✓ (đăng ký/nhập) | ✓ | ✓ | ✓ |
| Đăng bài (văn bản + ảnh), sửa/xóa mềm nội dung của mình | ✗ | ✓ | ✓ | ✓ |
| Bình luận đa cấp (`parent_id`), thả tim bài viết/bình luận, chia sẻ bài viết | ✗ | ✓ | ✓ | ✓ |
| Gửi/chấp nhận lời mời kết bạn, hủy kết bạn, chặn người dùng (`Block`) | ✗ | ✓ | ✓ | ✓ |
| Nhắn tin riêng tư 1–1 (`Direct Message`: văn bản & ảnh `IMAGE` ≤ 5MB) với bạn bè (`ACCEPTED`) | ✗ | ✓ | ✓ | ✓ |
| Xem trạng thái kiểm duyệt nội dung **của chính mình** (`PUBLISHED`, `PUBLISHED_FLAGGED`, `HELD_FOR_REVIEW`, `HIDDEN`) | ✗ | ✓ | ✓ | ✓ |
| Báo cáo (`Report`) bài viết, bình luận, tin nhắn hoặc **người dùng (`USER`)** vi phạm | ✗ | ✓ | ✓ | ✓ |
| Gửi kháng nghị (`Appeal`) đối với nội dung của mình bị ẩn/tạm giữ | ✗ | ✓ | ✓ | ✓ |
| Xem hàng chờ kiểm duyệt 24/7, xem toàn cảnh chuỗi hội thoại, hồ sơ người dùng bị báo cáo, ảnh/OCR & bằng chứng AI | ✗ | ✗ | ✓ | ✓ |
| Bật/tắt trạng thái Đang trực (`ON_DUTY`/`OFF_DUTY`), nhận chia bài tự động (Auto-Dispatch), kéo nhanh mục kế tiếp (`queue/next`), nhận duyệt (`Claim`), gắn nhãn & `edge_case_tags`, quyết định Ẩn/Khôi phục, **khóa tài khoản `USER` thường (`SUSPEND_USER`) qua quy trình xử lý báo cáo có lý do & Audit Log (cấm khóa chính mình/`MODERATOR`/`ADMIN`)**, giải quyết Kháng nghị | ✗ | ✗ | ✓ | ✓ |
| Xem lịch sử kiểm toán (`Audit Logs`) | ✗ | ✗ | ✓ (phạm vi duyệt) | ✓ |
| Quản lý toàn bộ vai trò (`MODERATOR`), khóa/mở **mọi** tài khoản (kể cả mở lại tài khoản do Moderator khóa nhầm), giám sát & tắt cưỡng bức trạng thái trực, cấu hình `policy_version` | ✗ | ✗ | ✗ | ✓ |

> **Quy tắc kiểm soát hiển thị tại API (Bắt buộc):**
> - Mọi nội dung ở trạng thái `PENDING_MODERATION`, `HELD_FOR_REVIEW`, `HIDDEN`, `DELETED_BY_AUTHOR` **không bao giờ được trả về** cho Guest hoặc User khác (kể cả qua API chia sẻ hay tải ảnh).
> - Tin nhắn riêng tư (`direct_messages`, gồm cả ảnh đính kèm `media_id`) chỉ 2 người tham gia hội thoại xem được; ảnh trong DM có lá chắn **Zero-Human-Eyes Shield** (AI tự **tạm ẩn `HELD_FOR_REVIEW` khi `HIGH`** và **tự xóa mềm `HIDDEN` khi `CRITICAL`** — không làm mờ cho trẻ bấm xem, nhưng luôn giữ `review_status = NOT_REQUIRED` — **không bao giờ tự đẩy lên hàng chờ Moderator**). Moderator chỉ được phép xem đoạn tin nhắn + ảnh (làm mờ mặc định trên UI Mod) **kèm ngữ cảnh tối thiểu (10 tin gần nhất) khi có người tham gia chủ động gửi `Report` hoặc người gửi gửi `Appeal`** (`RULE-S07`).

---

## 3. Yêu cầu chức năng chi tiết

### 3.1. Phân hệ Mạng xã hội Người dùng (Web `frontend/`, Android `mobile/` & Social API)
- **Phân vai giữa 2 ứng dụng Client:**
  - **Web Frontend (`frontend/`):** Hỗ trợ đầy đủ cả trải nghiệm người dùng cuối (`UC-01`–`UC-05`) lẫn toàn bộ khu vực vận hành Kiểm duyệt viên 24/7 (`UC-10`–`UC-12`) và Quản trị hệ thống (`UC-13`).
  - **Android Mobile App (`mobile/`, React Native + Expo):** Chuyên trải nghiệm người dùng cuối (`USER` role — bao phủ toàn bộ `UC-01`–`UC-05`), lưu JWT an toàn bằng `expo-secure-store`, chọn/chụp ảnh (tự nén/resize qua `expo-image-manipulator` xuống ≤ `5MB` trước khi upload) và cập nhật trạng thái kiểm duyệt/tin nhắn realtime qua SSE khi mở ứng dụng (foreground). **Không xây dựng** màn hình Moderator 24/7 Dashboard hay Admin Panel trên Android.
- **UC-01 — Xác thực, Tìm kiếm & Hồ sơ cá nhân:** Đăng ký, đăng nhập (JWT), đăng xuất (thu hồi/blacklist JWT ngay lập tức), đổi mật khẩu (`PATCH /api/v1/auth/password`), tìm kiếm người dùng để kết bạn (`GET /api/v1/users/search?q=...`), xem/cập nhật hồ sơ cơ bản (`displayName`, `bio` có kiểm duyệt từ cấm/an toàn hồ sơ; **`avatarUrl` chọn từ bộ Avatar preset an toàn của hệ thống**, validate whitelist ở Backend, không cho nhập URL ảnh ngoài tự do); mật khẩu băm bằng BCrypt.
- **UC-02 — Bài viết & Hình ảnh (`IMAGE`):** Tạo bài viết văn bản (giới hạn `body <= 5000` ký tự, hỗ trợ `Idempotency-Key`), đính kèm tối đa **`4` ảnh/bài viết** (`image/jpeg`, `image/png`, `image/webp`); áp dụng **nén ảnh tự động 2 lớp + xóa sạch EXIF/GPS cho 100% ảnh** (Client tự nén/resize ảnh `> 5MB` xuống `<= 5MB`, cạnh dài tối đa `2048px`; Backend `ImageCompressionService` đặt trần DoS `20MB`, kiểm tra magic bytes MIME thực tế, **luôn chuẩn hóa hướng EXIF orientation và xóa sạch toàn bộ siêu dữ liệu EXIF / GPS / thông tin thiết bị cho 100% ảnh kể cả `<= 5MB`** để bảo vệ tọa độ nhà/trường học của trẻ em, chỉ nén/resize tiếp nếu sau khi strip EXIF vẫn `> 5MB` xuống `<= 5MB`, cuối cùng tính `sha256_checksum` và lưu trữ `post_media.file_size_bytes <= 5MB`, chỉ báo `413` nếu tệp vượt `20MB`); sửa bài (tăng `content_revision`), xóa mềm (`DELETED_BY_AUTHOR`).
- **UC-03 — Bình luận đa cấp & Tương tác (Like, Share):**
  - Bình luận gốc hoặc trả lời lồng nhau (`parent_id`, `depth <= 32`), giữ đúng trình tự thời gian của cuộc hội thoại kéo dài.
  - Thả tim / bỏ tim (`Like`) bài viết và bình luận (hiển thị tổng số tim và trạng thái đã tim).
  - Chia sẻ (`Share`) bài viết công khai kèm caption cá nhân (caption chia sẻ cũng đi qua hàng đợi kiểm duyệt AI như một bài viết mới gắn `shared_post_id`).
- **UC-04 — Kết bạn, Chặn & Nhắn tin riêng tư (Friendship & Direct Messaging):**
  - Gửi lời mời kết bạn, chấp nhận, từ chối, hủy kết bạn, xem danh sách bạn bè & lời mời đang chờ.
  - **Chặn người dùng 2 chiều (`BLOCKED`):** Khi A chặn B, hai bên không thể nhắn tin, không thể gửi lời mời kết bạn, B không thể bình luận/trả lời vào bài của A, và **`GET /api/v1/feed` cùng `GET /api/v1/posts/{postId}` tự động ẩn bài viết 2 chiều** của người đã chặn hoặc người đã chặn mình (biện pháp bảo vệ chủ động chống quấy rối).
  - Nhắn tin 1–1 realtime (SSE) & **Bảo vệ khỏi người lạ (Stranger DM Protection):** Chỉ **hai người dùng đã kết bạn (`ACCEPTED`) và không chặn nhau** mới được mở hội thoại và gửi/nhận **tin nhắn văn bản và/hoặc hình ảnh (`IMAGE` dùng chung `POST /api/v1/media/upload`, tự động nén 2 lớp từ tối đa `20MB` xuống lưu trữ `<= 5MB`)**, đánh dấu đã đọc, và cho phép **Báo cáo tin nhắn quấy rối** (khi đó cửa sổ 10 tin nhắn gần nhất + ảnh nếu có được đưa vào hàng chờ Moderator kèm phân tích AI). Riêng tin nhắn có đính kèm ảnh được kích hoạt tự động **Zero-Human-Eyes Shield** (AI quét OCR + Visual Safety để **tạm ẩn ngay `HELD_FOR_REVIEW` khi `HIGH`** hoặc **tự động xóa mềm `HIDDEN` khi `CRITICAL`** — không làm mờ cho trẻ bấm xem — nhưng vẫn giữ `review_status = NOT_REQUIRED`, tuyệt đối không mở cho Moderator khi chưa có `Report`/`Appeal`).
- **UC-05 — Theo dõi kiểm duyệt cá nhân, Báo cáo & Kháng nghị:**
  - Xem bảng trạng thái kiểm duyệt nội dung của chính mình (`/me/moderation`).
  - Gửi `Report` cho **bài viết (`POST`), bình luận (`COMMENT`), tin nhắn (`DIRECT_MESSAGE`) hoặc người dùng (`USER`)** (chặn tự báo cáo chính mình `400 VALIDATION_ERROR`; chống báo cáo trùng trên cùng `content_revision` đối với nội dung hoặc khi báo cáo `USER` trước đó đang `OPEN`). Mọi báo cáo **không tự ẩn nội dung hay tự khóa tài khoản** mà tăng `report_count`, đẩy `QUEUED` và nâng `priority_score` cho Moderator 24/7 xử lý.
  - Gửi `Appeal` kèm lý do đối với nội dung của mình bị `HIDDEN` hoặc `HELD_FOR_REVIEW`.

### 3.2. Phân hệ AI Kiểm duyệt Text, Image (OCR & Visual Safety) & Context (Worker + Python AI Service)
- **UC-06 — Lập lịch & Gom ngữ cảnh hội thoại kéo dài:** Mỗi lần tạo/sửa bài viết (kể cả bài share có caption), bình luận, **tin nhắn 1–1 có đính kèm ảnh** (chế độ Zero-Human-Eyes) hoặc tin nhắn bị báo cáo, Backend tạo 1 `ModerationJob` gắn `(entity_type, entity_id, content_revision, expected_decision_version)`. Worker gom ngữ cảnh gồm bài đăng gốc, bình luận cha và cửa sổ tối đa `N` (mặc định 15 bình luận hoặc 10 tin nhắn) gần nhất.
- **UC-07 — AI Nhận diện Văn bản, Tiếng lóng & Bắt nạt lặp lại:**
  - Chấm điểm `toxicity_score` (ViSoBERT / PhoBERT / Baseline TF-IDF+SVM), quét từ điển từ cấm/chửi thề/teencode có phiên bản (`lexicon_version`).
  - Xác định `target_user_id` (hoặc `UNKNOWN`), đánh giá tín hiệu ngữ cảnh giảm nhẹ (trích dẫn/can ngăn/xin lỗi) và phát hiện `repeated_harassment` trên chuỗi bình luận kéo dài kèm `evidence_comment_ids`.
- **UC-08 — Kiểm duyệt Hình ảnh (Image OCR & Visual Safety: Khiêu dâm / Bạo lực):**
  - **OCR tiếng Việt:** Trích xuất `ocr_text` + tọa độ `ocr_boxes_json` từ ảnh đính kèm bài viết bằng `PaddleOCR` / `VietOCR`, đưa `ocr_text` qua cùng bộ nhận diện văn bản độc hại.
  - **Visual Safety (Pretrained):** Chấm điểm `visual_nsfw` (khiêu dâm/khỏa thân) và `visual_violence` (bạo lực/máu me/vũ khí) lưu vào `visual_safety_json`.
  - **Hợp nhất theo Policy 5 mức (`LOW`, `REVIEW`, `HIGH`, `CRITICAL`, `UNKNOWN`):** Ghi rõ điểm từng nguồn (`caption_or_text`, `ocr`, `visual_nsfw`, `visual_violence`); ở mức `REVIEW` (`0.35–0.70`, hoặc caption–OCR mâu thuẫn / độ tin cậy OCR thấp) giữ `PUBLISHED` + `QUEUED`; mức `HIGH` văn bản/OCR (`0.70–0.90`) chuyển `PUBLISHED_FLAGGED` + `QUEUED`; **riêng ảnh Visual Safety mức `HIGH` (`0.70–0.85`) tạm ẩn ngay khỏi Feed (`HELD_FOR_REVIEW`, không làm mờ cho trẻ bấm xem) + `QUEUED`** để Moderator quyết định xóa (`HIDE`) hay khôi phục (`APPROVE`); **ảnh Visual Safety mức `CRITICAL` (`visual_nsfw >= 0.85` hoặc `visual_violence >= 0.85`) tự động xóa mềm ngay (`HIDDEN` + `NOT_REQUIRED`)** khỏi trẻ em (không bắt Mod duyệt lại, chỉ lưu bằng chứng cho `audit_logs` & `Appeal` nếu AI nhận nhầm); văn bản `CRITICAL` (`toxicity_score >= 0.90`) rút tạm `HELD_FOR_REVIEW` + `QUEUED`. Làm mờ mặc định chỉ áp dụng trên UI Moderator (`MediaEvidenceViewer`).
- **UC-09 — Policy Engine, Tính điểm Ưu tiên (`priority_score`) & Cập nhật Realtime:** Backend áp dụng `policy_version = "v1.0"` (5 mức `risk_tier`), tính `priority_score` theo tác động (`W_tier`, `report_count`, `view_count`, `age_minutes`), lưu `ai_analyses` + `attack_events` + `audit_logs`, và phát sự kiện SSE (gỡ bài ngay trên UI nếu rút tạm do `CRITICAL`).

### 3.3. Phân hệ Kiểm duyệt viên người Việt 24/7 & Quản trị (Moderator / Admin)
- **UC-10 — Hàng chờ ưu tiên theo tác động (`priority_score`), Trạng thái Đang trực (`ON_DUTY`/`OFF_DUTY`) & Tự động Chia bài / Claim chống đụng độ:**
  - Lọc hàng chờ theo `risk_tier` (`CRITICAL`, `HIGH`, `REVIEW`, `UNKNOWN`), `review_status` (`APPEALED`, `QUEUED`, `UNDER_REVIEW`), loại mục (`POST`, `COMMENT`, `DIRECT_MESSAGE`, **`USER`**), bộ lọc *"Được giao cho tôi"* (`assignedToMe`), và sắp xếp thống nhất theo **`ORDER BY priority_score DESC, created_at ASC`** dựa trên mức độ rủi ro, số lượt báo cáo, lượt xem và thời gian chờ.
  - **Quản lý trạng thái Đang trực 3 lớp (chống treo bài):** Kiểm duyệt viên chủ động bật/tắt `ON_DUTY`/`OFF_DUTY` (`PATCH /api/v1/moderation/me/duty`); hệ thống tự động tắt trực và nhả toàn bộ `review_claims` khi đăng xuất (`POST /api/v1/auth/logout`) hoặc mất kết nối SSE quá `2–3 phút`, đồng thời giữ khóa mềm `lease_until = 10 phút` để thu hồi bài mở nhưng không thao tác.
  - **Tự động Chia bài (Auto-Dispatch) & Kéo mục kế tiếp:** Backend tự động phân phối mục có `priority_score` cao nhất bằng `FOR UPDATE SKIP LOCKED` theo thuật toán **Least-Loaded / Round-Robin** (tối đa `maxConcurrentClaims`, mặc định `3` mục/người) tới các Moderator đang `ON_DUTY` và đẩy thông báo realtime qua SSE `queue.item_assigned`; hỗ trợ nút *"Nhận mục tiếp theo"* (`POST /api/v1/moderation/queue/next`) không gặp `409 CLAIM_CONFLICT`, song song vẫn giữ `POST /claim` thủ công cho ca đặc biệt.
- **UC-11 — Xem toàn cảnh chuỗi hội thoại, Hồ sơ bị báo cáo, OCR, Ảnh nhạy cảm & Ra quyết định chuyên sâu:**
  - Với nội dung (`POST`, `COMMENT`, `DIRECT_MESSAGE`): xem đầy đủ nội dung gốc, **toàn bộ chuỗi hội thoại kéo dài / cây bình luận**, ảnh kèm lớp phủ khung chữ OCR (`ocr_text`, `ocr_boxes_json`) và **lớp làm mờ mặc định (blur) kèm nút mở xem** nếu bị gắn cờ NSFW/bạo lực (`visual_safety_json`), điểm AI, danh sách `attack_events` lặp lại và các `reports`. Chọn quyết định (`APPROVE`, `PUBLISH_FLAGGED`, `HIDE`, `RESTORE`), nhãn chuẩn (`human_label`: `CLEAN`, `OFFENSIVE`, `HATE_SPEECH`, `HARASSMENT`, `SPAM`, `NSFW_SEXUAL`, `VIOLENCE_GORE`), gắn thẻ ca khó (`edge_case_tags`: `sarcasm`, `slang_teencode`, `long_thread_context`, `coordinated_harassment`, `quote_or_defense`, `ocr_meme`, `visual_safety_borderline`, `false_positive_ai`) và **bắt buộc nhập lý do**.
  - Với **người dùng bị báo cáo (`entityType = USER`)**: xem toàn cảnh hồ sơ (`username`, `displayName`, `bio`, `avatarUrl`, `role`, `status`, `createdAt`), danh sách `reports`, thống kê nội dung từng bị `HIDDEN`, lịch sử `attack_events` (vai trò `actor_user_id`) và `audit_logs`; chọn quyết định **`SUSPEND_USER`** (khóa tài khoản vi phạm — **Backend bắt buộc chỉ cho phép Moderator khóa tài khoản có `role = 'USER'`, trả `403 FORBIDDEN` nếu nhắm vào chính mình hoặc `MODERATOR`/`ADMIN`**; evict cache hồ sơ user và **đóng ngay toàn bộ kết nối SSE đang mở** của tài khoản bị khóa) hoặc **`APPROVE`** (không vi phạm / đóng toàn bộ báo cáo `OPEN`, đặt `users.review_status = 'RESOLVED'`, **đặt lại `users.report_count = 0` và `users.priority_score = 0`**), **bắt buộc nhập lý do**, xóa `review_claims` và ghi `moderation_decisions` + `audit_logs`.
- **UC-12 — Giải quyết Kháng nghị (`Appeals`):** Xem lại quyết định cũ, lý do tác giả và bằng chứng mới, chấp nhận (`UPHELD` → khôi phục `PUBLISHED`) hoặc bác bỏ (`REJECTED`) kèm `resolution_reason`.
- **UC-13 — Quản trị Hệ thống (`Admin`):** Quản lý toàn bộ người dùng, cấp/thu hồi vai trò `MODERATOR`, giữ **toàn quyền khóa/mở mọi tài khoản** (kể cả mở lại tài khoản do Moderator khóa nhầm) có xác nhận + lý do; **giám sát danh sách Moderator đang `ON_DUTY` & số mục đang giữ** trong `queue/stats` và trang quản trị; **tắt cưỡng bức trạng thái trực** (`PATCH /api/v1/admin/users/{userId}/duty`, bắt buộc `reason`, ghi `audit_logs`, nhả ngay toàn bộ `review_claims`; tự động tắt trực & nhả `review_claims` khi khóa tài khoản `SUSPENDED` hoặc thu hồi vai trò `MODERATOR`); giám sát sức khỏe hàng đợi (SLA, tỷ lệ lỗi AI) và quản lý cấu hình `policy_version`.

---

## 4. Yêu cầu phi chức năng (NFR)

| Hạng mục | Yêu cầu cụ thể |
| :--- | :--- |
| **Hiệu năng, Cache & Bất đồng bộ** | API tạo bài/bình luận/share/tin nhắn không chờ AI suy luận; Worker xử lý độc lập có connect timeout `3s`, read timeout `15s–60s`, retry backoff tối đa 3 lần. Áp dụng chiến lược tối ưu phân tầng: **Spring Cache + Caffeine** từ Chặng 2 (khử trùng `view_count`, JWT blacklist, profile/friend/block list, policy config, `queue/stats`; tuyệt đối không cache DM & hàng chờ kiểm duyệt; evict ngay khi `CRITICAL`/Moderator ẩn nội dung), sẵn sàng nâng cấp **Redis 7** ở Chặng 8; tránh `N+1`, bật Gzip, `ETag` cho media (giữ chặt RBAC), dedup kết quả AI theo `sha256_checksum` ảnh/hash text, dọn ảnh mồ côi sau `24h`, `X-Request-Id` xuyên suốt 3 tầng và Spring Boot Actuator. |
| **Toàn vẹn & Chống tranh chấp** | Ghi nội dung + tạo `ModerationJob` + ghi `AuditLog` trong 1 `@Transactional`. Chống ghi đè bằng `content_revision` và `decision_version`; khóa job bằng `FOR UPDATE SKIP LOCKED`; khóa duyệt bằng `review_claims`. |
| **An toàn, Chống lạm dụng & Quyền riêng tư** | Kiểm tra RBAC bắt buộc ở Spring Boot (bao gồm rào chắn Moderator chỉ được khóa tài khoản `role = 'USER'`, cấm khóa chính mình/`MODERATOR`/`ADMIN`; khi khóa tài khoản evict cache và đóng ngay toàn bộ kết nối SSE đang mở); kênh nội bộ dùng `Authorization: Bearer <AI_SERVICE_TOKEN>` (constant-time); **chỉ bạn bè (`ACCEPTED`) mới được nhắn tin 1–1**, tin nhắn riêng tư chỉ mở cho Moderator khi có `Report`/`Appeal`; upload ảnh áp dụng **nén tự động 2 lớp + xóa sạch toàn bộ EXIF/GPS/thông tin thiết bị cho 100% ảnh tải lên (kể cả `<= 5MB`)** (Client nén `<= 5MB`, Backend trần DoS `20MB` + magic bytes + strip EXIF/GPS + nén xuống lưu trữ `<= 5MB`, phục vụ kèm `X-Content-Type-Options: nosniff`); JWT revocation khi logout/đổi mật khẩu; chống User Enumeration + khóa tạm 5–15 phút trong Cache sau 5–10 lần đăng nhập sai liên tiếp; Rate Limiting, giới hạn `@Size` đầu vào (tối đa `4` ảnh/bài) và chống **Report Bombing** (báo cáo không bao giờ tự ẩn bài hay tự khóa tài khoản, kết hợp 2 Partial Unique Index trên `reports` + Rate Limiting + kiểm tra tuổi tài khoản tối thiểu khi tính trọng số spam). |
| **Truy vết & Dữ liệu cải tiến AI** | `ai_analyses`, `moderation_decisions`, `audit_logs` là append-only; tách `ai_label` khỏi `human_label` + lưu `edge_case_tags` để làm tập dữ liệu đánh giá sai số AI trên tiếng lóng/mỉa mai/ảnh meme OCR. |
| **Trải nghiệm & Đa nền tảng** | Giao diện Web (Next.js + Tailwind CSS) responsive mượt trên Desktop (`>= 1280px`) & Mobile (`375px`); ứng dụng Android (`mobile/`, React Native + Expo + NativeWind) tối ưu thao tác cảm ứng, không cắt cụt bình luận dài hoặc vỡ cây hội thoại lồng nhau. |

---

## 5. Ngoài phạm vi / Hướng phát triển tương lai
- Kiểm duyệt và gửi tệp **Audio, Video (kể cả trong tin nhắn 1–1), Phụ đề (Subtitles) và Chuyển giọng nói thành văn bản (ASR / Speech-to-Text)** nằm ngoài phạm vi triển khai hiện tại và là hướng mở rộng cho các phiên bản sau của hệ thống.
- **Thông báo lưu trữ (Persistent Notifications trong DB)** nằm ngoài phạm vi hiện tại để giữ kiến trúc gọn ở **18 bảng CSDL** (người dùng nhận cập nhật realtime qua SSE và theo dõi kiểm duyệt cá nhân tại `/me/moderation`).
- **Xác minh độ tuổi & Tài khoản Phụ huynh (Age Gate / Parental Control)**, **Hệ thống Cảnh cáo leo thang tự động (Graduated Strike System)**, **Quên mật khẩu qua Email/SMS OTP** và **Lưu trữ tệp phân tán S3/MinIO** (đã tách sẵn `MediaStorageService` interface) thuộc định hướng mở rộng sau đồ án.
- **Push Notification chạy nền (FCM)**, phiên bản ứng dụng **iOS** và màn hình **Moderator/Admin trên thiết bị di động** nằm ngoài phạm vi hiện tại (ứng dụng `mobile/` tập trung Android với SSE foreground cho người dùng cuối `USER`; Moderator 24/7 & Admin vận hành trên Web Desktop).
- **Bảo mật & Mã hóa dữ liệu nhạy cảm (Định hướng nâng cấp Production):**
  - **Mã hóa dữ liệu lưu trữ (Encryption at Rest — AES-256-GCM + KMS/Vault):** Áp dụng mã hóa ở tầng ứng dụng (Application-level Encryption) cho dữ liệu định danh nhạy cảm (PII như `users.email`) và nội dung tin nhắn riêng tư (`direct_messages.body`), kết hợp Server-Side Encryption (`SSE-KMS`) cho tệp ảnh khi chuyển sang S3/MinIO kèm chính sách xoay vòng khóa (Key Rotation).
  - **Mã hóa trên đường truyền (Encryption in Transit):** Triển khai HTTPS / TLS 1.3 cho toàn bộ lưu lượng Client ↔ Backend và mTLS cho kênh nội bộ Backend ↔ AI Service trên môi trường production.
  - **Lộ trình cân bằng Mã hóa đầu-cuối (E2EE) với An toàn trẻ em:** E2EE thuần túy khiến Server không thể đọc ảnh để chạy **Zero-Human-Eyes Shield**; do đó ưu tiên **Encryption at Rest (AES-256-GCM + KMS)** ở giai đoạn mở rộng gần (chống rò rỉ dữ liệu từ CSDL/backup mà vẫn giữ nguyên kiểm duyệt an toàn + Report/Appeal), và định hướng dài hạn nghiên cứu kết hợp **E2EE + Kiểm duyệt trên thiết bị (On-device Safety Scanning)**.
