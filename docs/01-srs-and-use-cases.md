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
   - Thao tác đăng/sửa bài viết (kể cả bài có ảnh, bài chia sẻ) và bình luận **hiển thị công khai ngay (`PUBLISHED`)** mà không treo chờ duyệt; AI chạy bất đồng bộ qua hàng đợi có timeout, retry, idempotency và chống ghi đè kết quả cũ. Chỉ trường hợp vi phạm cực cao (`CRITICAL`) hoặc nhận `>= 3` báo cáo hợp lệ mới tự động rút tạm sang `HELD_FOR_REVIEW`.

---

## 2. Vai trò người dùng & Ma trận phân quyền (RBAC)

| Nhóm chức năng | Guest | User | Moderator | Admin |
| :--- | :---: | :---: | :---: | :---: |
| Xem Feed & bình luận công khai (`PUBLISHED`, `PUBLISHED_FLAGGED`) | ✓ | ✓ | ✓ | ✓ |
| Đăng ký / Đăng nhập / Quản lý hồ sơ & phiên cá nhân | ✓ (đăng ký/nhập) | ✓ | ✓ | ✓ |
| Đăng bài (văn bản + ảnh), sửa/xóa mềm nội dung của mình | ✗ | ✓ | ✓ | ✓ |
| Bình luận đa cấp (`parent_id`), thả tim bài viết/bình luận, chia sẻ bài viết | ✗ | ✓ | ✓ | ✓ |
| Gửi/chấp nhận lời mời kết bạn, hủy kết bạn, chặn người dùng (`Block`) | ✗ | ✓ | ✓ | ✓ |
| Nhắn tin riêng tư 1–1 (`Direct Message`: văn bản & ảnh `IMAGE` ≤ 5MB) với người không bị chặn | ✗ | ✓ | ✓ | ✓ |
| Xem trạng thái kiểm duyệt nội dung **của chính mình** (`PUBLISHED`, `PUBLISHED_FLAGGED`, `HELD_FOR_REVIEW`, `HIDDEN`) | ✗ | ✓ | ✓ | ✓ |
| Báo cáo (`Report`) bài viết, bình luận hoặc tin nhắn vi phạm | ✗ | ✓ | ✓ | ✓ |
| Gửi kháng nghị (`Appeal`) đối với nội dung của mình bị ẩn/tạm giữ | ✗ | ✓ | ✓ | ✓ |
| Xem hàng chờ kiểm duyệt 24/7, xem toàn cảnh chuỗi hội thoại, ảnh/OCR & bằng chứng AI | ✗ | ✗ | ✓ | ✓ |
| Bật/tắt trạng thái Đang trực (`ON_DUTY`/`OFF_DUTY`), nhận chia bài tự động (Auto-Dispatch), kéo nhanh mục kế tiếp (`queue/next`), nhận duyệt (`Claim`), gắn nhãn & `edge_case_tags`, quyết định Ẩn/Khôi phục, giải quyết Kháng nghị | ✗ | ✗ | ✓ | ✓ |
| Xem lịch sử kiểm toán (`Audit Logs`) | ✗ | ✗ | ✓ (phạm vi duyệt) | ✓ |
| Quản lý tài khoản, phân quyền (`MODERATOR`), khóa/mở tài khoản, giám sát & tắt cưỡng bức trạng thái trực, cấu hình `policy_version` | ✗ | ✗ | ✗ | ✓ |

> **Quy tắc kiểm soát hiển thị tại API (Bắt buộc):**
> - Mọi nội dung ở trạng thái `PENDING_MODERATION`, `HELD_FOR_REVIEW`, `HIDDEN`, `DELETED_BY_AUTHOR` **không bao giờ được trả về** cho Guest hoặc User khác (kể cả qua API chia sẻ hay tải ảnh).
> - Tin nhắn riêng tư (`direct_messages`, gồm cả ảnh đính kèm `media_id`) chỉ 2 người tham gia hội thoại xem được; ảnh trong DM có lá chắn **Zero-Human-Eyes Shield** (AI tự làm mờ khi `HIGH`, tự ẩn khi `CRITICAL`, nhưng luôn giữ `review_status = NOT_REQUIRED` — **không bao giờ tự đẩy lên hàng chờ Moderator**). Moderator chỉ được phép xem đoạn tin nhắn + ảnh (làm mờ mặc định) **kèm ngữ cảnh tối thiểu (10 tin gần nhất) khi có người tham gia chủ động gửi `Report` hoặc người gửi gửi `Appeal`** (`RULE-S07`).

---

## 3. Yêu cầu chức năng chi tiết

### 3.1. Phân hệ Mạng xã hội Người dùng (Web `frontend/`, Android `mobile/` & Social API)
- **Phân vai giữa 2 ứng dụng Client:**
  - **Web Frontend (`frontend/`):** Hỗ trợ đầy đủ cả trải nghiệm người dùng cuối (`UC-01`–`UC-05`) lẫn toàn bộ khu vực vận hành Kiểm duyệt viên 24/7 (`UC-10`–`UC-12`) và Quản trị hệ thống (`UC-13`).
  - **Android Mobile App (`mobile/`, React Native + Expo):** Chuyên trải nghiệm người dùng cuối (`USER` role — bao phủ toàn bộ `UC-01`–`UC-05`), lưu JWT an toàn bằng `expo-secure-store`, chọn/chụp ảnh upload ≤ `5MB` và cập nhật trạng thái kiểm duyệt/tin nhắn realtime qua SSE khi mở ứng dụng (foreground). **Không xây dựng** màn hình Moderator 24/7 Dashboard hay Admin Panel trên Android.
- **UC-01 — Xác thực & Hồ sơ cá nhân:** Đăng ký, đăng nhập (JWT), đăng xuất, xem/cập nhật hồ sơ cơ bản (`displayName`, `bio`, `avatarUrl`); mật khẩu băm bằng BCrypt.
- **UC-02 — Bài viết & Hình ảnh (`IMAGE`):** Tạo bài viết văn bản (hỗ trợ `Idempotency-Key`), đính kèm ảnh (`image/jpeg`, `image/png`, `image/webp` ≤ 5MB); kiểm tra magic bytes MIME thực tế, dung lượng tối đa, SHA-256 checksum; sửa bài (tăng `content_revision`), xóa mềm (`DELETED_BY_AUTHOR`).
- **UC-03 — Bình luận đa cấp & Tương tác (Like, Share):**
  - Bình luận gốc hoặc trả lời lồng nhau (`parent_id`, `depth <= 32`), giữ đúng trình tự thời gian của cuộc hội thoại kéo dài.
  - Thả tim / bỏ tim (`Like`) bài viết và bình luận (hiển thị tổng số tim và trạng thái đã tim).
  - Chia sẻ (`Share`) bài viết công khai kèm caption cá nhân (caption chia sẻ cũng đi qua hàng đợi kiểm duyệt AI như một bài viết mới gắn `shared_post_id`).
- **UC-04 — Kết bạn, Chặn & Nhắn tin riêng tư (Friendship & Direct Messaging):**
  - Gửi lời mời kết bạn, chấp nhận, từ chối, hủy kết bạn, xem danh sách bạn bè & lời mời đang chờ.
  - **Chặn người dùng (`BLOCKED`):** Khi A chặn B, hai bên không thể nhắn tin, không thể gửi lời mời kết bạn, và B không thể bình luận/trả lời vào bài của A (biện pháp bảo vệ chủ động chống quấy rối).
  - Nhắn tin 1–1 realtime (SSE): tạo/mở cuộc hội thoại giữa 2 người dùng, gửi/nhận **tin nhắn văn bản và/hoặc hình ảnh (`IMAGE` ≤ `5MB` dùng chung `POST /api/v1/media/upload`)**, đánh dấu đã đọc, và cho phép **Báo cáo tin nhắn quấy rối** (khi đó cửa sổ 10 tin nhắn gần nhất + ảnh nếu có được đưa vào hàng chờ Moderator kèm phân tích AI). Riêng tin nhắn có đính kèm ảnh được kích hoạt tự động **Zero-Human-Eyes Shield** (AI quét OCR + Visual Safety để tự làm mờ cảnh báo `HIGH` hoặc tự rút `CRITICAL` bảo vệ trẻ em mà vẫn giữ `review_status = NOT_REQUIRED`, tuyệt đối không mở cho Moderator khi chưa có `Report`/`Appeal`).
- **UC-05 — Theo dõi kiểm duyệt cá nhân, Báo cáo & Kháng nghị:**
  - Xem bảng trạng thái kiểm duyệt nội dung của chính mình (`/me/moderation`).
  - Gửi `Report` cho bài viết, bình luận hoặc tin nhắn (chống báo cáo trùng trên cùng `content_revision`).
  - Gửi `Appeal` kèm lý do đối với nội dung của mình bị `HIDDEN` hoặc `HELD_FOR_REVIEW`.

### 3.2. Phân hệ AI Kiểm duyệt Text, Image (OCR & Visual Safety) & Context (Worker + Python AI Service)
- **UC-06 — Lập lịch & Gom ngữ cảnh hội thoại kéo dài:** Mỗi lần tạo/sửa bài viết (kể cả bài share có caption), bình luận, **tin nhắn 1–1 có đính kèm ảnh** (chế độ Zero-Human-Eyes) hoặc tin nhắn bị báo cáo, Backend tạo 1 `ModerationJob` gắn `(entity_type, entity_id, content_revision, expected_decision_version)`. Worker gom ngữ cảnh gồm bài đăng gốc, bình luận cha và cửa sổ tối đa `N` (mặc định 15 bình luận hoặc 10 tin nhắn) gần nhất.
- **UC-07 — AI Nhận diện Văn bản, Tiếng lóng & Bắt nạt lặp lại:**
  - Chấm điểm `toxicity_score` (ViSoBERT / PhoBERT / Baseline TF-IDF+SVM), quét từ điển từ cấm/chửi thề/teencode có phiên bản (`lexicon_version`).
  - Xác định `target_user_id` (hoặc `UNKNOWN`), đánh giá tín hiệu ngữ cảnh giảm nhẹ (trích dẫn/can ngăn/xin lỗi) và phát hiện `repeated_harassment` trên chuỗi bình luận kéo dài kèm `evidence_comment_ids`.
- **UC-08 — Kiểm duyệt Hình ảnh (Image OCR & Visual Safety: Khiêu dâm / Bạo lực):**
  - **OCR tiếng Việt:** Trích xuất `ocr_text` + tọa độ `ocr_boxes_json` từ ảnh đính kèm bài viết bằng `PaddleOCR` / `VietOCR`, đưa `ocr_text` qua cùng bộ nhận diện văn bản độc hại.
  - **Visual Safety (Pretrained):** Chấm điểm `visual_nsfw` (khiêu dâm/khỏa thân) và `visual_violence` (bạo lực/máu me/vũ khí) lưu vào `visual_safety_json`.
  - **Hợp nhất theo Policy 5 mức (`LOW`, `REVIEW`, `HIGH`, `CRITICAL`, `UNKNOWN`):** Ghi rõ điểm từng nguồn (`caption_or_text`, `ocr`, `visual_nsfw`, `visual_violence`); ở mức `REVIEW` (`0.35–0.70`, hoặc caption–OCR mâu thuẫn / độ tin cậy OCR thấp) giữ `PUBLISHED` + `QUEUED`, mức `HIGH` (`0.70–0.85` ảnh / `0.70–0.90` văn bản) chuyển `PUBLISHED_FLAGGED` + `QUEUED`, chỉ khi chạm ngưỡng **`CRITICAL`** (`visual_nsfw >= 0.85` hoặc `visual_violence >= 0.85` hoặc `toxicity_score >= 0.90`) Policy Engine mới tự động rút tạm sang `HELD_FOR_REVIEW` + `QUEUED` (làm mờ ảnh mặc định trên UI Moderator).
- **UC-09 — Policy Engine, Tính điểm Ưu tiên (`priority_score`) & Cập nhật Realtime:** Backend áp dụng `policy_version = "v1.0"` (5 mức `risk_tier`), tính `priority_score` theo tác động (`W_tier`, `report_count`, `view_count`, `age_minutes`), lưu `ai_analyses` + `attack_events` + `audit_logs`, và phát sự kiện SSE (gỡ bài ngay trên UI nếu rút tạm do `CRITICAL`).

### 3.3. Phân hệ Kiểm duyệt viên người Việt 24/7 & Quản trị (Moderator / Admin)
- **UC-10 — Hàng chờ ưu tiên theo tác động (`priority_score`), Trạng thái Đang trực (`ON_DUTY`/`OFF_DUTY`) & Tự động Chia bài / Claim chống đụng độ:**
  - Lọc hàng chờ theo `risk_tier` (`CRITICAL`, `HIGH`, `REVIEW`, `UNKNOWN`), `review_status` (`APPEALED`, `QUEUED`, `UNDER_REVIEW`), loại nội dung (`POST`, `COMMENT`, `DIRECT_MESSAGE`), bộ lọc *"Được giao cho tôi"* (`assignedToMe`), và sắp xếp thống nhất theo **`ORDER BY priority_score DESC, created_at ASC`** dựa trên mức độ rủi ro, số lượt báo cáo, lượt xem và thời gian chờ.
  - **Quản lý trạng thái Đang trực 3 lớp (chống treo bài):** Kiểm duyệt viên chủ động bật/tắt `ON_DUTY`/`OFF_DUTY` (`PATCH /api/v1/moderation/me/duty`); hệ thống tự động tắt trực và nhả toàn bộ `review_claims` khi đăng xuất (`POST /api/v1/auth/logout`) hoặc mất kết nối SSE quá `2–3 phút`, đồng thời giữ khóa mềm `lease_until = 10 phút` để thu hồi bài mở nhưng không thao tác.
  - **Tự động Chia bài (Auto-Dispatch) & Kéo mục kế tiếp:** Backend tự động phân phối mục có `priority_score` cao nhất bằng `FOR UPDATE SKIP LOCKED` theo thuật toán **Least-Loaded / Round-Robin** (tối đa `maxConcurrentClaims`, mặc định `3` mục/người) tới các Moderator đang `ON_DUTY` và đẩy thông báo realtime qua SSE `queue.item_assigned`; hỗ trợ nút *"Nhận mục tiếp theo"* (`POST /api/v1/moderation/queue/next`) không gặp `409 CLAIM_CONFLICT`, song song vẫn giữ `POST /claim` thủ công cho ca đặc biệt.
- **UC-11 — Xem toàn cảnh chuỗi hội thoại, OCR, Ảnh nhạy cảm & Ra quyết định chuyên sâu:**
  - Xem đầy đủ: nội dung gốc, **toàn bộ chuỗi hội thoại kéo dài / cây bình luận**, ảnh kèm lớp phủ khung chữ OCR (`ocr_text`, `ocr_boxes_json`) và **lớp làm mờ mặc định (blur) kèm nút mở xem** nếu bị gắn cờ NSFW/bạo lực (`visual_safety_json`), điểm AI, danh sách `attack_events` lặp lại và các `reports`.
  - Chọn quyết định (`APPROVE`, `PUBLISH_FLAGGED`, `HIDE`, `RESTORE`), chọn nhãn chuẩn người duyệt (`human_label`: `CLEAN`, `OFFENSIVE`, `HATE_SPEECH`, `HARASSMENT`, `SPAM`, `NSFW_SEXUAL`, `VIOLENCE_GORE`), gắn thẻ ca khó (`edge_case_tags`: `sarcasm`, `slang_teencode`, `long_thread_context`, `coordinated_harassment`, `quote_or_defense`, `ocr_meme`, `visual_safety_borderline`, `false_positive_ai`) và **bắt buộc nhập lý do**.
- **UC-12 — Giải quyết Kháng nghị (`Appeals`):** Xem lại quyết định cũ, lý do tác giả và bằng chứng mới, chấp nhận (`UPHELD` → khôi phục `PUBLISHED`) hoặc bác bỏ (`REJECTED`) kèm `resolution_reason`.
- **UC-13 — Quản trị Hệ thống (`Admin`):** Quản lý người dùng, cấp/thu hồi vai trò `MODERATOR`, khóa/mở tài khoản vi phạm lặp lại có xác nhận + lý do; **giám sát danh sách Moderator đang `ON_DUTY` & số mục đang giữ** trong `queue/stats` và trang quản trị; **tắt cưỡng bức trạng thái trực** (`PATCH /api/v1/admin/users/{userId}/duty`, bắt buộc `reason`, ghi `audit_logs`, nhả ngay toàn bộ `review_claims`; tự động tắt trực & nhả `review_claims` khi khóa tài khoản `SUSPENDED` hoặc thu hồi vai trò `MODERATOR`); giám sát sức khỏe hàng đợi (SLA, tỷ lệ lỗi AI) và quản lý cấu hình `policy_version`.

---

## 4. Yêu cầu phi chức năng (NFR)

| Hạng mục | Yêu cầu cụ thể |
| :--- | :--- |
| **Hiệu năng & Bất đồng bộ** | API tạo bài/bình luận/share/tin nhắn không chờ AI suy luận; Worker xử lý độc lập có connect timeout `3s`, read timeout `15s–60s`, retry backoff tối đa 3 lần. |
| **Toàn vẹn & Chống tranh chấp** | Ghi nội dung + tạo `ModerationJob` + ghi `AuditLog` trong 1 `@Transactional`. Chống ghi đè bằng `content_revision` và `decision_version`; khóa job bằng `FOR UPDATE SKIP LOCKED`; khóa duyệt bằng `review_claims`. |
| **An toàn & Quyền riêng tư** | Kiểm tra RBAC bắt buộc ở Spring Boot; kênh nội bộ dùng `Authorization: Bearer <AI_SERVICE_TOKEN>` (constant-time); tin nhắn riêng tư chỉ mở cho Moderator khi có `Report`; upload ảnh kiểm tra magic bytes + giới hạn `5MB`. |
| **Truy vết & Dữ liệu cải tiến AI** | `ai_analyses`, `moderation_decisions`, `audit_logs` là append-only; tách `ai_label` khỏi `human_label` + lưu `edge_case_tags` để làm tập dữ liệu đánh giá sai số AI trên tiếng lóng/mỉa mai/ảnh meme OCR. |
| **Trải nghiệm & Đa nền tảng** | Giao diện Web (Next.js + Tailwind CSS) responsive mượt trên Desktop (`>= 1280px`) & Mobile (`375px`); ứng dụng Android (`mobile/`, React Native + Expo + NativeWind) tối ưu thao tác cảm ứng, không cắt cụt bình luận dài hoặc vỡ cây hội thoại lồng nhau. |

---

## 5. Ngoài phạm vi / Hướng phát triển tương lai
- Kiểm duyệt và gửi tệp **Audio, Video (kể cả trong tin nhắn 1–1), Phụ đề (Subtitles) và Chuyển giọng nói thành văn bản (ASR / Speech-to-Text)** nằm ngoài phạm vi triển khai hiện tại và là hướng mở rộng cho các phiên bản sau của hệ thống.
- **Push Notification chạy nền (FCM)**, phiên bản ứng dụng **iOS** và màn hình **Moderator/Admin trên thiết bị di động** nằm ngoài phạm vi hiện tại (ứng dụng `mobile/` tập trung Android với SSE foreground cho người dùng cuối `USER`; Moderator 24/7 & Admin vận hành trên Web Desktop).
