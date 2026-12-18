# Kiến trúc hệ thống & Lựa chọn công nghệ — ViKids

## 1. Tầm nhìn & Trọng tâm cốt lõi

**ViKids** là **mạng xã hội an toàn dành cho trẻ em Việt Nam** với đầy đủ tính năng tương tác quen thuộc (**đăng bài, đăng ảnh, thả tim, bình luận đa cấp, chia sẻ bài viết, kết bạn/chặn, nhắn tin 1–1, nhóm chat `GROUP` và nhóm cộng đồng `groups` không giới hạn thành viên**), tập trung bảo vệ trẻ em khỏi ngôn từ độc hại, bắt nạt mạng lặp lại, hình ảnh/meme chứa chữ phản cảm, nội dung NSFW & bạo lực. **Trọng tâm nghiên cứu và kỹ thuật** của nền tảng đặt vào **3 nhánh AI kiểm duyệt đa phương thức theo ngữ cảnh** kết hợp **Đội ngũ Kiểm duyệt viên con người người Việt 24/7**:

1. **Văn bản (Text):** Quét caption bài viết, caption bài chia sẻ, bình luận và tin nhắn bị báo cáo bằng mô hình ngôn ngữ tiếng Việt (`ViSoBERT` / `PhoBERT` đối chứng với `TF-IDF+SVM`) và từ điển từ cấm/chửi thề/teencode có phiên bản.
2. **Hình ảnh (OCR chữ trên ảnh/meme & Visual Safety phát hiện khiêu dâm/bạo lực):**
   - **OCR tiếng Việt:** Trích xuất chữ tiếng Việt từ ảnh đính kèm (`PaddleOCR` / `VietOCR` → `ocr_text` + `ocr_boxes_json`), đưa qua cùng bộ nhận diện văn bản độc hại.
   - **An toàn Thị giác (Visual Safety):** Sử dụng mô hình pretrained (không cần tự thu thập/train dataset nhạy cảm) để chấm điểm nội dung **khiêu dâm/nhạy cảm (`visual_nsfw`)** và **bạo lực/máu me/vũ khí (`visual_violence`)** (dùng `CLIP`/`SigLIP` zero-shot hoặc kết hợp `Falconsai/nsfw_image_detection` / `NudeNet`), rồi hợp nhất toàn diện với `caption_or_text` và `ocr`.
3. **Ngữ cảnh hội thoại (Context & Repeated Harassment):** Đọc bài đăng gốc, bình luận cha và cửa sổ lịch sử hội thoại để phân biệt công kích thật với trích dẫn/can ngăn/xin lỗi, xác định đối tượng bị nhắm tới (`target`) và phát hiện chuỗi bình luận công kích lặp lại (`attack_events`, `evidence_comment_ids`).
4. **Đội ngũ Kiểm duyệt viên con người người Việt 24/7 (Human-in-the-Loop Operations):** AI đóng vai trò **cố vấn ưu tiên hóa (`advisory-only`)**, không tự ý kết luận bắt nạt, xóa bài hay khóa tài khoản. Kiểm duyệt viên người Việt trực tiếp xử lý các ca AI dễ nhầm hoặc khó đoán ngữ cảnh: **mỉa mai (sarcasm), tiếng lóng/teencode, trích dẫn, ảnh vùng xám (nghệ thuật/y tế/game/phim hành động), cuộc hội thoại kéo dài hoặc cả chuỗi bình luận công kích tập thể**.

---

## 2. Kiến trúc 3 tầng tách biệt (Decoupled Architecture)

Thay vì gộp nghiệp vụ mạng xã hội và mô hình Deep Learning vào chung một tiến trình, ViKids tách rõ **Tầng Client (gồm 2 ứng dụng song song: Web & Android)**, **Core Backend**, **AI Service** và **Database**:

| Tầng | Công nghệ lựa chọn | Trách nhiệm chính |
| :--- | :--- | :--- |
| **Web Frontend (`frontend/`, `:3000`)** | Next.js 15 (App Router) + React 19 + TypeScript + Tailwind CSS | Giao diện Social Web (Feed, Post + Ảnh, Like, Comment Tree, Share, Friends, Nhóm cộng đồng, Chat 1–1 & Nhóm chat) và toàn bộ **Moderator 24/7 Dashboard & Admin Panel**. Chỉ gọi Spring Boot (`:8080`). |
| **Android Mobile (`mobile/`)** | React Native + Expo (Expo Router) + TypeScript + NativeWind | Ứng dụng di động Android ngang hàng với Web, chuyên trải nghiệm **Social người dùng cuối (`USER` role)**. Không xây Moderator/Admin Dashboard. Chỉ gọi Spring Boot (`:8080`), **cấm** kết nối PostgreSQL (`:5432`) hoặc gọi Python AI (`:8000`) hay chứa `AI_SERVICE_TOKEN`. |
| **Core Backend (`backend/`, `:8080`)** | Java 21 + Spring Boot 3.4.5 + Spring Security (JWT) + Spring Data JPA + Flyway + Spring Cache (Caffeine → Redis Chặng 8) + Actuator | Sở hữu duy nhất PostgreSQL (`:5432`), nghiệp vụ mạng xã hội, Auth/RBAC, Policy Engine (`policy_version`), Moderation Worker, Cache/Rate Limit, Audit Logs, `X-Request-Id` và kênh Realtime SSE dùng chung cho cả Web và Android. |
| **AI Service (`ai-service/`, `:8000`)** | Python 3.12 + FastAPI + Pydantic v2 + PyTorch / Transformers / OCR / CLIP | Dịch vụ suy luận AI độc lập (`advisory-only`): phân loại văn bản độc hại tiếng Việt, phân tích ngữ cảnh/target/lặp lại, OCR chữ tiếng Việt trên ảnh/meme và phân loại an toàn thị giác (NSFW/bạo lực), tối ưu `lifespan` warm-up, `torch.inference_mode()` và dedup/cache theo `sha256_checksum` ảnh / hash text. **Không truy cập PostgreSQL.** |
| **Database (`:5432`)** | PostgreSQL 16 | Lưu trữ ACID cho nghiệp vụ mạng xã hội, cây bình luận, `JSONB` cho tín hiệu AI/OCR và hàng đợi bền vững (`FOR UPDATE SKIP LOCKED`). |

---

## 3. Pipeline AI (Text + Image OCR & Visual Safety + Context) & Kiểm duyệt con người

```text
[ Nguồn nội dung cần kiểm duyệt ]
  ├── Văn bản: Caption bài viết / Caption bài chia sẻ / Bình luận / Tin nhắn bị báo cáo
  └── Hình ảnh: Ảnh / Meme / Ảnh chụp màn hình (bài viết kể cả trong nhóm cộng đồng & ảnh gửi trong chat 1–1 / nhóm chat)
        ├──► OCR tiếng Việt (PaddleOCR / VietOCR) ──► ocr_text + ocr_boxes
        └──► Visual Safety Pretrained (CLIP / SigLIP / ViT NSFW) ──► visual_nsfw + visual_violence
                                          │
                                          ▼
         [ Bộ chuẩn hóa tiếng Việt (Unicode, teencode, tiếng lóng, kéo dài ký tự) ]
                                          │
                 ┌────────────────────────┴────────────────────────┐
                 ▼                                                 ▼
  [ Phân loại Văn bản Độc hại ]                 [ Phân tích Ngữ cảnh & Bắt nạt ]
  • Baseline: TF-IDF + LogReg/SVM               • Context: phân biệt công kích vs trích dẫn/can ngăn/mỉa mai
  • Chính: ViSoBERT (uitnlp/visobert)           • Target: @mention, parent_author, context, UNKNOWN
  • Đối chứng: PhoBERT (phobert-base-v2)        • Repeated Harassment: chuỗi comment / nhiều người
  • Lexicon từ cấm / chửi thề / tiếng lóng        công kích 1 mục tiêu (evidence_comment_ids)
                 └────────────────────────┬────────────────────────┘
                                          ▼
    [ Hợp nhất tín hiệu caption_or_text + ocr + visual_nsfw + visual_violence (Advisory Output) ]
                                          │
                                          ▼
          [ Spring Boot Policy Engine (policy_version = v1.0) + Audit Logs ]
                                          │
                                          ▼
     [ Hàng chờ Kiểm duyệt viên 24/7 (Claim, Context Thread, OCR Overlay, Blur Ảnh Nhạy Cảm, Decision, Appeal) ]
```

### 3.1. Nhánh phân loại văn bản độc hại tiếng Việt (Text)
1. **Mô hình nền (Baseline):** `TF-IDF + Logistic Regression / Linear SVM` — nhanh, nhẹ, làm chuẩn đối chứng (Precision, Recall, Macro-F1) và fallback chạy nhẹ trên máy CPU khi dev.
2. **Mô hình chính (Transformer tiếng Việt):** `ViSoBERT` (`uitnlp/visobert`) — tiền huấn luyện chuyên sâu trên dữ liệu mạng xã hội tiếng Việt (Facebook, TikTok, YouTube — giàu teencode, viết tắt, tiếng lóng, bỏ dấu).
3. **Mô hình đối chứng:** `PhoBERT` (`vinai/phobert-base-v2`) để so sánh thực nghiệm bài bản.
4. **Lớp từ điển có phiên bản (`lexicon_version`):** Phát hiện nhanh từ cấm, chửi thề, biến thể lách luật để bổ sung tín hiệu giải thích (`signals`), **không dùng đơn lẻ để kết luận ẩn bài vĩnh viễn**.

### 3.2. Nhánh Hình ảnh: OCR chữ trên ảnh & Kiểm duyệt An toàn Thị giác (Visual Safety)
- **Trích xuất chữ (OCR tiếng Việt):** Dùng `PaddleOCR` / `VietOCR` trích xuất `ocr_text` + tọa độ vùng chữ `ocr_boxes_json` trên ảnh/meme/ảnh chụp màn hình, đưa `ocr_text` qua cùng bộ chuẩn hóa & phân loại văn bản độc hại tiếng Việt.
- **Phân loại An toàn Thị giác (NSFW & Bạo lực — Pretrained, không cần tự train):**
  - **Phương án gọn nhất (1 model):** `CLIP` (`openai/clip-vit-base-patch32`) hoặc `SigLIP` (`google/siglip-base-patch16-224`) theo chế độ zero-shot đối chiếu các nhóm mô tả chuẩn (ảnh bình thường vs. ảnh khiêu dâm/khỏa thân `visual_nsfw` vs. ảnh bạo lực/máu me/vũ khí `visual_violence`).
  - **Giảm nhận diện nhầm ngữ cảnh giáo dục (Educational Contrast Prompts trong `visual_safety.py`):** Khi chạy `CLIP`/`SigLIP` zero-shot, bắt buộc bổ sung nhóm prompt đối chứng mang tính giáo dục/an toàn (ví dụ: `"history textbook illustration ancient sword"`, `"museum artifact historical weapon"`, `"biology anatomy diagram textbook"`, `"medical chart human body educational"`) để phân biệt ảnh học tập (sách giáo khoa Lịch sử có vũ khí cổ/hiện vật bảo tàng, sách Sinh học có sơ đồ giải phẫu cơ thể người) với ảnh bạo lực/khiêu dâm thực tế, hạn chế `false_positive_ai` mà vẫn giữ nguyên các ngưỡng bảo vệ trẻ em (`LOW`/`REVIEW`/`HIGH`/`CRITICAL`/`UNKNOWN`) và cơ chế không làm mờ cho trẻ bấm xem.
  - **Phương án kết hợp chuyên sâu (tùy chọn cấu hình):** Dùng `Falconsai/nsfw_image_detection` (hoặc `NudeNet`) cho `visual_nsfw` và `CLIP/SigLIP` cho `visual_violence`.
- **Hợp nhất đa tín hiệu (`source_scores`):** Tổng hợp `caption_or_text`, `ocr`, `visual_nsfw`, `visual_violence` theo mô hình **100% Publish-First** và **5 mức `risk_tier` (`LOW`, `REVIEW`, `HIGH`, `CRITICAL`, `UNKNOWN`)**:
  - `0.35 <= score < 0.70` (`REVIEW`, kể cả caption/OCR mâu thuẫn hoặc độ tin cậy OCR thấp) → giữ `PUBLISHED`, đưa vào hàng chờ Kiểm duyệt viên (`QUEUED`).
  - `HIGH`: với văn bản/OCR đơn thuần (`0.70 <= toxicity_score < 0.90`) → chuyển `PUBLISHED_FLAGGED` + `QUEUED`; **riêng Hình ảnh Visual Safety (`0.70 <= visual_nsfw/visual_violence < 0.85`)** → **tạm ẩn ngay khỏi Feed (`HELD_FOR_REVIEW`, không làm mờ để trẻ bấm xem)** + SSE gỡ khỏi UI + đẩy vào hàng chờ `QUEUED` để **Moderator quyết định Xóa (`HIDE`) hay Khôi phục (`APPROVE`)**.
  - **`CRITICAL`:** với văn bản/OCR cực đoan (`toxicity_score >= 0.90`) → rút tạm sang `HELD_FOR_REVIEW` + `QUEUED` (`W_tier = 75`); **riêng Hình ảnh Visual Safety (`visual_nsfw >= 0.85` hoặc `visual_violence >= 0.85`)** → Policy Engine **tự động xóa mềm ngay sang `HIDDEN` + `NOT_REQUIRED`** (gỡ khỏi Feed công khai tức thì qua SSE `moderation.updated`, chặn tải ảnh `403/404`, **không đẩy hàng chờ bắt Mod duyệt lại**, chỉ giữ bằng chứng kín cho `audit_logs` và mở khi tác giả gửi `Appeal` nếu AI nhận nhầm). Lớp làm mờ mặc định (blur + nút mở xem) chỉ dùng trên **UI Moderator** (`MediaEvidenceViewer`) để bảo vệ mắt nhân viên kiểm duyệt.
  - **Bảo vệ ảnh trong Tin nhắn 1–1 & Nhóm chat không có mắt người (Zero-Human-Eyes Shield):** Ảnh gửi trong `direct_messages` (dùng chung cho cả `DIRECT` 1–1 và `GROUP` nhóm chat không giới hạn thành viên — chỉ mời bạn bè `ACCEPTED` tối đa `50` người/lượt, đẩy SSE `@Async` ngoài `@Transactional`) đi qua cùng nhánh OCR + Visual Safety (**không làm mờ cho trẻ bấm xem**) để tự động **tạm ẩn khỏi khung chat (`HIGH` → `HELD_FOR_REVIEW`)** hoặc **tự động xóa mềm ngay (`CRITICAL` → `HIDDEN`)**, nhưng **luôn giữ `review_status = NOT_REQUIRED`** (tuyệt đối không tự đẩy lên màn hình Kiểm duyệt viên); con người chỉ được xem kèm 10 tin ngữ cảnh khi có `Report` hoặc `Appeal` (`RULE-S07`). Mọi bài viết trong nhóm cộng đồng (`posts.group_id`) đều chạy 100% Publish-First & kiểm duyệt AI + Mod 24/7; nhóm `PRIVATE` khóa chặt RBAC tại Feed/Post/Comments/Media và cấm chia sẻ ra ngoài.

### 3.3. Nhánh ngữ cảnh hội thoại & hành vi bắt nạt trực tuyến (Context & Repeated Harassment)
- Một bình luận độc hại đơn lẻ **chưa đủ kết luận là bắt nạt trực tuyến**.
- Hệ thống kết hợp 3 lớp tín hiệu:
  1. **Context-aware:** Đọc bài đăng gốc, bình luận cha và cửa sổ lịch sử hội thoại gần nhất để phát hiện trích dẫn, can ngăn, xin lỗi hoặc dấu hiệu mỉa mai/mâu thuẫn ngữ cảnh.
  2. **Target Identification:** Xác định đối tượng bị nhắm tới (`platform_mention`, `reply_parent_author`, `context_inferred`); trả `UNKNOWN` khi thiếu căn cứ.
  3. **Repeated Harassment & Graph:** Theo dõi chuỗi bình luận công kích lặp lại cùng cặp `(actor -> target)` hoặc nhiều tài khoản cùng công kích 1 người trên chuỗi hội thoại dài.

### 3.4. Trọng tâm Vận hành Kiểm duyệt viên người Việt 24/7
- Mọi trường hợp cần kiểm duyệt (`CRITICAL`, `APPEALED`, `HIGH`, `REVIEW`, `UNKNOWN`) — gồm ảnh nghi ngờ khiêu dâm/bạo lực, mâu thuẫn caption–OCR, nghi ngờ **mỉa mai / tiếng lóng mới / hội thoại kéo dài / chuỗi bình luận công kích**, báo cáo nội dung (`POST`/`COMMENT`/`DIRECT_MESSAGE`), **báo cáo người dùng (`USER`)** hoặc lỗi AI — đều được xếp vào **Hàng chờ Ưu tiên theo Tác động (`ORDER BY priority_score DESC, created_at ASC`)**, kết hợp trọng số mức rủi ro (`W_tier`), số lượt báo cáo (`report_count`), độ lan tỏa qua lượt xem (`view_count`) và thời gian chờ (`age_minutes`). Báo cáo từ người dùng **tuyệt đối không tự động ẩn nội dung hay tự khóa tài khoản** (chống triệt để Report Bombing) mà chỉ tăng `priority_score` để Moderator 24/7 thẩm định.
- Kiểm duyệt viên nhận khóa mềm (`review_claims`) để không duyệt trùng, xem toàn cảnh **bài gốc + cây hội thoại kéo dài + ảnh kèm khung chữ OCR & cảnh báo làm mờ ảnh nhạy cảm + bằng chứng lặp lại** (hoặc hồ sơ người dùng bị báo cáo + thống kê nội dung `HIDDEN` + lịch sử `attack_events`), chọn hành động (`APPROVE`, `PUBLISH_FLAGGED`, `HIDE`, `RESTORE`, hoặc **`SUSPEND_USER` / `APPROVE`** cho `entityType = USER` với rào chắn chỉ khóa được tài khoản `role = 'USER'`, cấm khóa chính mình/`MODERATOR`/`ADMIN`), gắn nhãn chuẩn người duyệt (`human_label`), gắn thẻ ca khó (`edge_case_tags`) và bắt buộc nhập lý do.

---

## 4. Nguyên tắc an toàn & tách quyền quyết định (Advisory AI)
- Dịch vụ AI **không trực tiếp truy cập PostgreSQL** và **không tự ý xóa bài hay khóa tài khoản**.
- AI chỉ trả về điểm số, nhãn tham khảo, phiên bản mô hình và bằng chứng (`decision_authority = "advisory"`).
- Quyết định cuối cùng thuộc về **Policy Engine** ở Backend và **Moderator/Admin** kèm nhật ký kiểm toán bất biến (`audit_logs`) và cơ chế kháng nghị (`appeals`).

---

## 5. Ngoài phạm vi / Hướng phát triển tương lai
- Mở rộng kiểm duyệt đa phương tiện cho **Audio, Video (kể cả gửi Video/Audio trong tin nhắn 1–1 & nhóm chat), Phụ đề (Subtitles) và Chuyển giọng nói thành văn bản (ASR / Speech-to-Text)** không nằm trong phạm vi triển khai hiện tại và được định hướng cho các phiên bản phát triển tiếp theo sau đồ án.
- **Thông báo lưu trữ trong CSDL (Persistent Notifications)** (giữ gọn **20 bảng CSDL**, dùng SSE + `/me/moderation` + `unreadCount`), **Xác minh độ tuổi & Tài khoản Phụ huynh (Parental Control)**, **Cảnh cáo leo thang tự động (Strike System)**, **Quên mật khẩu qua Email/SMS OTP** và **Lưu trữ ảnh phân tán S3/MinIO** (đã tách sẵn interface `MediaStorageService`) nằm trong hướng phát triển tiếp theo.
- Mở rộng ứng dụng di động sang **Push Notification chạy nền (FCM)** và **phiên bản iOS** (hiện tại `mobile/` tập trung Android và nhận cập nhật realtime qua SSE khi ứng dụng đang mở — foreground; bàn làm việc Moderator 24/7 & Admin giữ tập trung trên Web Desktop).
- **Bảo mật & Mã hóa dữ liệu nhạy cảm (Định hướng nâng cấp Production):**
  - **Mã hóa dữ liệu lưu trữ (Encryption at Rest — AES-256-GCM + KMS/Vault):** Áp dụng mã hóa ở tầng ứng dụng (Application-level Encryption) cho dữ liệu định danh nhạy cảm (PII như `users.email`) và nội dung tin nhắn riêng tư (`direct_messages.body`), kết hợp Server-Side Encryption (`SSE-KMS`) cho tệp ảnh khi chuyển sang S3/MinIO kèm chính sách xoay vòng khóa (Key Rotation).
  - **Mã hóa trên đường truyền (Encryption in Transit):** Triển khai HTTPS / TLS 1.3 cho toàn bộ lưu lượng Client ↔ Backend và mTLS cho kênh nội bộ Backend ↔ AI Service trên môi trường production.
  - **Lộ trình cân bằng Mã hóa đầu-cuối (E2EE) với An toàn trẻ em:** E2EE thuần túy khiến Server không thể đọc ảnh để chạy **Zero-Human-Eyes Shield**; do đó ưu tiên **Encryption at Rest (AES-256-GCM + KMS)** ở giai đoạn mở rộng gần (chống rò rỉ dữ liệu từ CSDL/backup mà vẫn giữ nguyên kiểm duyệt an toàn + Report/Appeal), và định hướng dài hạn nghiên cứu kết hợp **E2EE + Kiểm duyệt trên thiết bị (On-device Safety Scanning)**.
