# 08. Nhật ký Tiến độ Dự án (Progress Log)

Tài liệu sống (living log) ghi nhận toàn bộ kết quả đã thực hiện qua từng phiên làm việc của dự án **ViKids** (Mạng xã hội an toàn dành cho trẻ em Việt Nam).

> **Quy tắc bắt buộc (`RULE-W01`):** Sau mỗi task / tính năng / bản sửa lỗi / thí nghiệm AI hoàn tất và kiểm thử xanh, **bắt buộc** thêm một mục mới lên đầu phần **Lịch sử Cập nhật** theo đúng mẫu chuẩn bên dưới (mới nhất ở trên cùng).

---

## Mẫu ghi nhận chuẩn (Template)

```markdown
### [YYYY-MM-DD HH:mm] — <Mã Task> — <Tiêu đề ngắn gọn>
- **Phạm vi / Tầng:** `BE` / `AI` / `FE` / `MOB` / `DB` / `ML` / `DOC` / `OPS`
- **Đã hoàn thành:**
  - Mô tả ngắn gọn các tính năng / thay đổi chính.
- **Tệp thay đổi chính:**
  - `đường/dẫn/tệp_1`
  - `đường/dẫn/tệp_2`
- **Kết quả kiểm thử / xác minh:**
  - VD: `mvnw test` (PASS), `pytest` (PASS), `npm run build` (PASS), `npx tsc --noEmit` (PASS).
- **Bước tiếp theo:**
  - Mã task kế tiếp dự kiến thực hiện.
```

---

## Lịch sử Cập nhật

### [2026-12-30 15:07] — `P3-01` (`BE`) — Chuẩn hóa 100% Publish-First, `ModerationJobEnqueueService`, khóa `PESSIMISTIC_WRITE` & Kiểm chứng nguyên tử 3 bảng
- **Phạm vi / Tầng:** `BE` / `DOC`
- **Đã hoàn thành:**
  - **Chuẩn hóa enqueue & supersede bất đồng bộ tại `moderation/service/ModerationJobEnqueueService.java` & mở rộng `ModerationJobRepository.java`:**
    - Triển khai `enqueueForContent(entityType, entityId, contentRevision, expectedDecisionVersion, policyVersion, now)` cùng các hàm tiện ích `enqueueForPost`, `enqueueForComment`, `enqueueForDirectMessage` và `supersedePendingJobsForRemovedContent(...)` gắn `@Transactional(propagation = Propagation.MANDATORY)` (bắt buộc tham gia transaction hiện có của nghiệp vụ gọi để bảo toàn tính nguyên tử 3 bảng theo `RULE-A02`).
    - Khi `contentRevision > 1` (từ `PATCH`), tự động gọi `supersedePendingJobsForOlderRevisions(...)` chuyển các job cũ còn `QUEUED`/`RETRY_WAIT` sang `status = 'SUCCEEDED'`, `outcome = 'STALE_IGNORED'`, `claim_token = NULL`, `lease_until = NULL`, `next_retry_at = NULL` (dọn phòng vệ dấu vết lease cũ từ `RETRY_WAIT`, tuyệt đối không chạm `status = 'PROCESSING'` để `P3-04` Stale Guard xử lý an toàn).
    - Bổ sung `supersedePendingJobsUpToRevision(...)` (`contentRevision <= :currentRevision`, giữ nguyên `PROCESSING`) được gọi qua `ModerationJobEnqueueService.supersedePendingJobsForRemovedContent(...)` ngay trong cùng `@Transactional` của `PostService.deletePost` và `CommentService.deleteComment` (cả nhánh tác giả xóa mềm `DELETED_BY_AUTHOR` lẫn chủ nhóm ẩn `HIDDEN`) để Worker không tốn lượt gọi AI cho nội dung đã xóa/ẩn.
    - Bảo vệ idempotent theo partial unique index `uq_jobs_active_revision` qua `findActiveJobForRevision(...)`, ánh xạ an toàn `X-Request-Id` từ `MDC` sang `moderation_jobs.request_id` và **bọc thao tác `INSERT INTO moderation_jobs` bằng JDBC `SAVEPOINT`** trên cùng kết nối transaction hiện tại để chống TOCTOU khi 2 request song song gửi trùng UUID `X-Request-Id` (nếu vấp riêng `uq_jobs_request_id` thì rollback về savepoint và thử lại đúng 1 lần với `UUID.randomUUID()` mới; vẫn giữ nguyên hành vi trả job cũ với `uq_jobs_active_revision`, không nuốt lỗi khác và bảo toàn rollback của transaction ngoài).
    - Refactor `PostService`, `CommentService` và `ChatService` (nhánh `DIRECT_MESSAGE` có ảnh ở cả `DIRECT` & `GROUP`; tin nhắn thuần văn bản tiếp tục không tạo job/audit theo `RULE-S07`) dùng chung `ModerationJobEnqueueService`, loại bỏ hoàn toàn code lặp `resolveUniqueJobRequestId()`.
  - **Gia cố đồng thời `PESSIMISTIC_WRITE` cho `PATCH` & `DELETE`:**
    - Bổ sung `findByIdForUpdate` (`@Lock(LockModeType.PESSIMISTIC_WRITE)`) vào `PostRepository` và `CommentRepository`, áp dụng cho cả `updatePost`/`deletePost` (`PostService`) và `updateComment`/`deleteComment` (`CommentService`) để tuần tự hóa ghi đồng thời (chống lost update giữa `PATCH`/`PATCH` và `PATCH`/`DELETE`, tránh đụng `uq_jobs_active_revision`) và đồng bộ thứ tự khóa với `ModerationWorker` ở `P3-03`.
    - Xác minh 100% đường tạo mới `Post` & `Comment` lưu ngay `visibility_status = PUBLISHED` (không còn đường nào dùng `PENDING_MODERATION`), `PATCH` giữ nguyên `PUBLISHED` hoặc `PUBLISHED_FLAGGED` (chặn `HELD_FOR_REVIEW`/`HIDDEN`/`DELETED_BY_AUTHOR` bằng `409`), và ghi đồng thời thực thể + `ModerationJob (QUEUED)` + `AuditLog` trong cùng 1 transaction.
  - **Bổ sung bộ Integration Test `PublishFirstTransactionIntegrationTest.java` (10 kịch bản):** Phủ đủ tạo `Post` (thường, ảnh, chia sẻ, nhóm), tạo `Comment` (gốc & reply), đối chiếu `DIRECT_MESSAGE` cho cả `DIRECT` lẫn `GROUP` (text thuần 0 job / 0 audit vs ảnh tạo đủ job `QUEUED` + audit), `PATCH` trên `PUBLISHED_FLAGGED` khớp `expected_decision_version` & cấm `PATCH` (`409`) trên `HELD_FOR_REVIEW`/`HIDDEN`/`DELETED_BY_AUTHOR`, supersede `QUEUED`/`RETRY_WAIT` (dọn sạch `claim_token`/`lease_until`/`next_retry_at`) & giữ nguyên `PROCESSING` cho cả `PATCH` lẫn `DELETE` (tác giả xóa mềm + chủ nhóm ẩn), fallback/tránh trùng `X-Request-Id` tuần tự & **2 request song song gửi trùng `X-Request-Id` phục hồi qua `SAVEPOINT`** (`201` cả hai, sinh 2 `request_id` khác nhau), `uq_jobs_active_revision` + `Propagation.MANDATORY`, rollback nguyên tử 3 bảng khi `AuditService`/`ModerationJobEnqueueService` lỗi (gồm gửi lại `dmMediaId` thành công sau rollback và rollback `deletePost`/`deleteComment` giữ nguyên job `QUEUED`), và 2 request `PATCH` song song tuần tự hóa bằng `PESSIMISTIC_WRITE` kèm đủ 2 bản ghi `audit_logs` (`rev = 2, 3`).
  - **Cập nhật tài liệu & tách nhánh Git:** Đồng bộ `docs/06-project-structure.md`, đánh dấu `[x] P3-01` & chuyển Chặng 3 sang `🚧 Đang thực hiện` trong `docs/07-implementation-tasks.md`, tách nhánh công việc `feat/be-p3-01-publish-first-enqueue` từ `dev`.
- **Tệp thay đổi chính:**
  - `backend/src/main/java/com/vikids/social/moderation/service/ModerationJobEnqueueService.java` *(mới)*
  - `backend/src/main/java/com/vikids/social/moderation/repository/ModerationJobRepository.java`
  - `backend/src/main/java/com/vikids/social/post/PostRepository.java`, `backend/src/main/java/com/vikids/social/post/PostService.java`
  - `backend/src/main/java/com/vikids/social/comment/repository/CommentRepository.java`, `backend/src/main/java/com/vikids/social/comment/service/CommentService.java`
  - `backend/src/main/java/com/vikids/social/chat/service/ChatService.java`
  - `backend/src/test/java/com/vikids/social/moderation/PublishFirstTransactionIntegrationTest.java` *(mới)*
  - `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `.\mvnw.cmd clean test` tại `backend/` (PostgreSQL 16 Docker): **PASS (`116/116` tests, 0 failures, 0 errors, 0 skipped — tăng +10 test mới từ `PublishFirstTransactionIntegrationTest`)**.
- **Bước tiếp theo:**
  - `P3-02` `[BE]` — Xây dựng `ContextBuilderService` (gom bài viết gốc, bình luận cha, `@mention`, cửa sổ tối đa 15 bình luận gần nhất / 10 tin nhắn gần nhất cho DM bị báo cáo và danh sách ảnh `media_files`).

### [2026-12-30 12:40] — `P2-ACCEPTANCE` (`BE` / `FE` / `AI` / `DB` / `DOC`) — Nghiệm thu Chặng 2 (PASS)
- **Phạm vi / Tầng:** `BE` / `FE` / `AI` / `DB` / `DOC`
- **Đã hoàn thành:**
  - **Phiên 1 — Xác minh Build/Test 3 tầng & Live API E2E (Backend `:8080`, profile `local`, 5 tài khoản `DevDataSeeder`):**
    - **Tiêu chí 1 (Luồng nghiệp vụ thông suốt — PASS):** Đăng ký tài khoản mới + đăng nhập `user1`, `user2`, `mod1`, `admin`; upload ảnh & đăng bài kèm ảnh hiển thị ngay `visibilityStatus = PUBLISHED` (100% Publish-First) đồng thời tạo `moderation_jobs` trạng thái `QUEUED`; gọi `POST /api/v1/posts/{id}/view` 3 lần liên tiếp từ cùng user chỉ tăng `viewCount` đúng `1` (`[1, 1, 1]`, khử trùng chống spam F5); thả tim bài viết, chia sẻ bài công khai, bình luận đa cấp 5 tầng (`depth = 0..4`), thả tim bình luận; kết bạn (`send → accept`), chat 1–1 (`DIRECT`), nhóm chat (`GROUP`) gửi tin văn bản + ảnh; nhóm cộng đồng (`PUBLIC` & `PRIVATE`), tham gia/duyệt đơn `PENDING → APPROVED`, đăng bài/ảnh/bình luận trong nhóm và xác nhận đủ 6 endpoint tìm kiếm `?q=` (Feed, Users, Groups, Group Posts, Group Members, Chat Members).
    - **Tiêu chí 2 (Ranh giới Bảo mật, Nhóm `PRIVATE` & Chặn 2 chiều — PASS):** Đổi 3 bài sang `HELD_FOR_REVIEW`, `HIDDEN`, `DELETED_BY_AUTHOR` → cả `Guest` & `USER` khác bị chặn hoàn toàn trên Feed, `GET /posts/{id}`, bài chia sẻ (`sharedPost.available = false`), `GET /media/{mediaId}` kể cả khi gửi lại `If-None-Match` bằng `ETag` cũ (không trả `304`), và tác giả bị khóa `403` với ảnh `HELD_FOR_REVIEW`/`HIDDEN`; nhóm `PRIVATE` khóa chặt với `Guest` & người ngoài trên Feed, Post, Comments, Group Posts, Media và chặn chia sẻ `sharedPostId` trả `403 FORBIDDEN` cho cả thành viên lẫn người ngoài; chặn 2 chiều trong nhóm chat `GROUP` thay toàn bộ tin văn bản & ảnh của người bị chặn thành placeholder *"Tin nhắn từ người bạn đã chặn"* và `media = null`; Strict Role Separation chặn `403 FORBIDDEN` toàn bộ 15/15 lời gọi chéo vai trò từ `mod1` (`MODERATOR`) và `admin` (`ADMIN`) vào API MXH.
    - **Tiêu chí 3 (Chống tạo trùng `Idempotency-Key` — PASS):** Cả 3 endpoint `POST /api/v1/posts`, `POST /api/v1/posts/{id}/comments`, `POST /api/v1/conversations/{id}/messages` trả `200 OK` + header `Idempotency-Replayed: true` (giữ nguyên `id`, DB chỉ có `1` bản ghi) khi trùng key + payload, và trả `409 Conflict` (`error: "IDEMPOTENCY_CONFLICT"`) khi trùng key khác payload.
  - **Phiên 2 — Khởi động đồng thời Backend `:8080` + Frontend `:3000`:** Cả 2 dịch vụ khởi động thành công không lỗi (`Tomcat :8080` + `Next.js 15.2.4 :3000`); lưu ý bước tự động hóa trình duyệt Chrome bị chặn môi trường do máy cục bộ chưa bật `chrome://inspect/#remote-debugging` (`DevToolsActivePort ENOENT`), chưa phát hiện lỗi mã nguồn.
  - **Phiên 3 — Dọn sạch môi trường dev & Rà soát kho mã nguồn:** Tắt sạch server tạm (`PORT_8080_CLOSED`, `PORT_3000_CLOSED`), xóa toàn bộ dữ liệu test phát sinh trong PostgreSQL dev (`0` dòng dữ liệu test, giữ nguyên 5 tài khoản mẫu `DevDataSeeder` cùng bảng `roles`/`permissions`) và dọn trống `storage/uploads/`.
- **Tệp thay đổi chính:**
  - `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Backend (`backend/`): `.\mvnw.cmd clean test` trên PostgreSQL 16 Docker — **PASS (`106/106` tests, 0 failures/errors/skipped)**.
  - Frontend (`frontend/`): `npx tsc --noEmit` & `npm run build` — **PASS (`0` lỗi, 14/14 routes)**.
  - AI Service (`ai-service/`): `uv run --no-project --python 3.12 --with-requirements requirements-dev.txt pytest -v` — **PASS (`4/4` tests)**.
  - Live API E2E (`:8080`, profile `local`): **PASS (`14/14` hạng mục trên cả 3 tiêu chí nghiệm thu Chặng 2)**.
- **Bước tiếp theo:**
  - Khởi động **Chặng 3 (`P3-01` `[BE]`)** — Async Moderation Worker, Policy Engine (`v1.0` — 5 mức) & Realtime SSE.

### [2026-12-30 12:16] — `P2-15` (`FE`) — Giao diện Nhóm cộng đồng (`/groups`, `/groups/[groupId]`, `src/features/groups/`) — Hoàn tất Chặng 2
- **Phạm vi / Tầng:** `FE` / `DOC`
- **Đã hoàn thành:**
  - **Đồng bộ kiểu & API Nhóm cộng đồng:** Bổ sung kiểu `GroupListFilter = "all" | "joined"` tại `frontend/src/lib/types/group.ts` và áp dụng trong `groupApi.listGroups` tại `frontend/src/lib/endpoints.ts`, rà soát khớp 100% 11 endpoint Backend `P2-14`.
  - **Khám phá & tạo/sửa Nhóm cộng đồng (`/groups`, `GroupCard`, `CreateGroupModal`, `EditGroupModal`):**
    - `GroupCard.tsx`: hiển thị avatar preset qua `PresetAvatar`, tên nhóm gắn link `/groups/[groupId]`, mô tả `line-clamp-2`, badge `Công khai` / `Riêng tư`, `memberCount`, nhãn vai trò/trạng thái tham gia (`Chủ nhóm` / `Đã tham gia` / `Đang chờ duyệt`) và nút thao tác nhanh ngay trên thẻ (`Tham gia` / `Gửi đơn tham gia` / `Hủy đơn` / `Vào nhóm`) cho `USER`.
    - `CreateGroupModal.tsx`: tạo nhóm mới (`name <= 120`, `description <= 2000`, `privacy: PUBLIC | PRIVATE`, chọn avatar nhóm từ preset whitelist an toàn `userApi.getPresets()` / `FALLBACK_PRESETS.groupAvatars` — không cho nhập URL ngoài theo `RULE-S05`), hiển thị lỗi `ApiError` tiếng Việt (kể cả lỗi từ cấm).
    - `EditGroupModal.tsx`: hỗ trợ **partial update** cho `OWNER` (chỉ gửi trường thay đổi, cho phép gửi `null` để xóa mô tả/avatar preset về mặc định) kèm cảnh báo ngữ cảnh rõ ràng khi đổi `PUBLIC ↔ PRIVATE` (tự động duyệt đơn `PENDING` khi chuyển `PRIVATE → PUBLIC`).
    - `src/app/groups/page.tsx`: bọc `<RoleGuard allowedRoles={["USER"]} allowGuest>`, thanh tìm kiếm nhóm `?q=` Debounce `350ms` + nút xóa nhanh, tab lọc `Tất cả` / `Đã tham gia` (ẩn `Đã tham gia` & nút tạo nhóm với `Guest`), chống race condition bằng `requestSeqRef`, Skeleton Loader 6 thẻ, `EmptyState` và `Pagination`.
  - **Chi tiết Nhóm cộng đồng, Bảng tin nhóm & Quản trị thành viên (`/groups/[groupId]`, `GroupFeed`, `GroupMemberPanel`):**
    - Tinh chỉnh nhẹ `PostCard.tsx` cho prop `canDeleteAsGroupOwner`: giới hạn kích hoạt khi bài đang `PUBLISHED`/`PUBLISHED_FLAGGED` và hiển thị tiêu đề/mô tả xác nhận riêng (*"Xóa bài viết vi phạm nội quy nhóm?"*) khi `OWNER` gỡ bài của thành viên khác.
    - `GroupFeed.tsx`: hiển thị `PostComposer` gắn `groupId` & `groupName` khi nhóm `ACTIVE` và là thành viên `APPROVED` (100% Publish-First chèn bài mới lên đầu), thanh tìm kiếm bài viết `?q=` Debounce `350ms` reset `page = 1`, `PostCard` (tự ẩn nút Chia sẻ với nhóm `PRIVATE` theo `RULE-S02` và bật `canDeleteAsGroupOwner` cho `OWNER`), Skeleton Loader, `EmptyState` & `Pagination`.
    - `GroupMemberPanel.tsx`: phân trang + thanh tìm kiếm thành viên `?q=` Debounce `350ms`; riêng `OWNER` có thêm tab `Đơn chờ duyệt (PENDING)` (nút **Duyệt** `approveMember` / **Từ chối** `removeMember`), nút **Gỡ khỏi nhóm** có modal xác nhận trên tab `APPROVED`, và modal **Mời bạn bè `ACCEPTED`** tối đa `50` bạn/lượt (`groupApi.inviteMembers`, hiển thị lỗi `429` thân thiện).
    - `src/app/groups/[groupId]/page.tsx`: bọc `<RoleGuard allowedRoles={["USER"]} allowGuest>`, header metadata & cụm nút theo vai trò (`Tham gia` / `Gửi đơn` / `Hủy đơn` / `Chỉnh sửa nhóm` / `Rời nhóm` có cảnh báo chuyển `OWNER` hoặc lưu trữ `ARCHIVED` nếu là người cuối / `Báo cáo nhóm` nối hook `ReportModal` Chặng 5); **chặn hoàn toàn gọi thừa `listGroupPosts`/`listMembers`** khi nhóm `SUSPENDED` (hiện banner cảnh báo đình chỉ + nút **Gửi kháng nghị nhóm** nối hook `AppealModal` Chặng 5), khi nhóm `PRIVATE` chưa `APPROVED` (hiện khung khóa riêng tư) và ẩn tab Thành viên với `Guest`; xử lý đẹp trạng thái `404` kèm nút quay về `/groups`.
  - **Chốt DoD & Hoàn tất Chặng 2:** Cập nhật `docs/06-project-structure.md`, đánh dấu `[x] P2-15` và chuyển trạng thái **Chặng 2** sang `✅ Hoàn thành` trong `docs/07-implementation-tasks.md`.
- **Tệp thay đổi chính:**
  - `frontend/src/lib/types/group.ts`, `frontend/src/lib/endpoints.ts`, `frontend/src/features/feed/PostCard.tsx`
  - `frontend/src/features/groups/{GroupCard,CreateGroupModal,EditGroupModal,GroupFeed,GroupMemberPanel}.tsx`
  - `frontend/src/app/groups/page.tsx`, `frontend/src/app/groups/[groupId]/page.tsx`
  - `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `npx tsc --noEmit` tại `frontend/`: **PASS (`0` lỗi, `strict: true`)**.
  - `npm run build` (`next build`, Next.js 15.2.4) tại `frontend/`: **PASS (`0` lỗi, prerender 14/14 trang tĩnh + route `/groups` & dynamic route `/groups/[groupId]`)**.
  - Quét guardrail trong `frontend/src/` (`: any`, `as any`, `<any>`, `:8000`, `:5432`, `AI_SERVICE_TOKEN`): **PASS (`0` vi phạm)**.
- **Bước tiếp theo:**
  - Chuyển sang **Chặng 3** (`P3-01` `[BE]` — Publish-First + tạo `ModerationJob` + `AuditLog` trong cùng transaction, `ContextBuilderService`, `ModerationWorker`, `PolicyEngine v1.0` & SSE).

### [2026-12-30 11:55] — `P2-13` (`FE`) — Trang Hồ sơ (`/profile/[username]`), Kết bạn & Tìm kiếm (`/friends`), Nhắn tin 1–1 & Nhóm chat (`/messages`) kèm Optimistic UI & Kiểm duyệt của tôi (`/me/moderation`)
- **Phạm vi / Tầng:** `FE` / `DOC`
- **Đã hoàn thành:**
  - **Hiển thị Preset an toàn & Cải thiện UX chung:**
    - Tạo `frontend/src/components/ui/PresetVisual.tsx` (`PresetAvatar`, `PresetCover`, `getPresetLabel`): ánh xạ toàn bộ preset `avatars`, `covers`, `groupAvatars` trong `FALLBACK_PRESETS` thành huy hiệu/banner pastel kèm biểu tượng Lucide thân thiện trẻ em, không phát sinh lỗi `404` broken `<img>`; cập nhật `AuthorAvatar` trong `PostCard.tsx` và nút hồ sơ trong `Navbar.tsx` dùng chung `PresetAvatar`.
    - Nâng cấp `Modal.tsx` di chuyển focus vào hộp thoại khi mở và khôi phục focus về nút kích hoạt khi đóng (ổn định theo trạng thái `open`, không cướp focus khi nhập form).
  - **Kết bạn, Tìm kiếm người dùng & Danh sách chặn (`/friends`):**
    - `FriendActionButtons.tsx`: hỗ trợ đầy đủ thao tác theo `friendshipStatus` (`NONE`, `PENDING_OUTGOING`, `PENDING_INCOMING`, `ACCEPTED` kèm nút *Nhắn tin* mở hội thoại `DIRECT` sang `/messages?conversationId=...` theo Stranger DM Protection `RULE-S07`, và *Chặn / Bỏ chặn* có `Modal` xác nhận).
    - `FriendList.tsx` & `src/app/friends/page.tsx`: bọc `<RoleGuard allowedRoles={["USER"]}>`, khu vực tìm kiếm `userApi.searchUsers` dùng `useDebounce(350ms)` + nút Kết bạn nhanh, và 4 tab `ACCEPTED` / `PENDING_INCOMING` / `PENDING_OUTGOING` / `BLOCKED` kèm Skeleton Loader, `EmptyState` & `Pagination`.
  - **Trang Hồ sơ cá nhân, Chỉnh sửa hồ sơ & Đổi mật khẩu (`/profile/[username]`):**
    - `EditProfileModal.tsx`: tải danh mục preset từ `userApi.getPresets()` (fallback `FALLBACK_PRESETS`), gửi **partial update** tới `userApi.updateMyProfile` (chỉ gửi trường thay đổi, gửi `null` khi xóa cột nullable, `displayName <= 100`, `bio <= 500`, tối đa `5` sở thích whitelist) và gọi `refreshMe()` sau khi lưu.
    - `ChangePasswordModal.tsx`: gọi `authApi.changePassword`, thông báo rõ và tự `logout()` về `/login` do Backend thu hồi JWT cũ ngay lập tức (`RULE-S04`).
    - `src/app/profile/[username]/page.tsx`: bọc `<RoleGuard allowedRoles={["USER"]} allowGuest>`, hiển thị đầy đủ ảnh bìa/avatar preset, `bio`, `gradeLevel`, `gender`, `interests`, danh sách bài viết tác giả (`userApi.getUserPosts` + `PostCard` + `Pagination`), xử lý đẹp `404` (không tồn tại / bị chặn 2 chiều), nút chỉnh sửa/đổi mật khẩu/Kiểm duyệt của tôi cho chính chủ và `FriendActionButtons` + nút **Báo cáo người dùng** (hook nối `ReportModal` Chặng 5) cho người khác.
  - **Nhắn tin 1–1 (`DIRECT`) & Nhóm chat (`GROUP`) (`/messages`) + Đồng bộ `unreadCount` lên `Navbar`:**
    - `unread-messages.ts` & `Navbar.tsx`: đồng bộ nhẹ tổng `unreadCount` qua custom browser event `vikids:unread-updated` (`set` / `delta` / `refresh`) và fetch 1 lần từ `chatApi.listConversations({ page: 1, size: 50 })` **chỉ khi `user?.role === "USER"`** (tuyệt đối không gọi cho `Guest`, `MODERATOR`, `ADMIN`).
    - `ConversationList.tsx`: hiển thị hội thoại `DIRECT` & `GROUP` với `lastMessagePreview`, `unreadCount`, `memberCount`, Skeleton Loader, `EmptyState`, `Pagination`, nút **Tạo nhóm chat** và modal **Nhắn tin mới** chỉ chọn bạn bè `ACCEPTED`.
    - `CreateGroupChatModal.tsx` & `GroupChatSettingsModal.tsx`: tạo nhóm chat (`<= 120` ký tự, avatar preset nhóm, tối đa `50` bạn bè `ACCEPTED`/lượt), đổi tên/avatar nhóm cho `OWNER`, danh sách thành viên phân trang + tìm kiếm `?q=` debounce `350ms` + gỡ thành viên cho `OWNER`, mời thêm bạn bè và xác nhận tự rời nhóm (nhắc cơ chế tự chuyển quyền `OWNER`).
    - `ChatWindow.tsx` & `src/app/messages/page.tsx`: bố cục 2 cột responsive đọc `?conversationId=`, tự gọi `chatApi.markConversationRead` khi mở phòng có `unreadCount > 0` và cập nhật giảm `unreadMessagesCount` ngay trên `ConversationList` & `Navbar`; **Optimistic UI gửi tin** (`Đang gửi → Đã gửi → Lỗi, chạm thử lại`) hỗ trợ nén ảnh tự động `<= 5MB` (`compressImageIfNeeded`), giữ nguyên `Idempotency-Key` và `uploadedMediaId` khi thử lại chống tạo trùng (`RULE-S06`), thu hồi đầy đủ `URL.revokeObjectURL`; hiển thị ảnh chat bằng `ProtectedMediaImage(requiresAuth=true)` + lightbox, khung mờ cứng `HELD_FOR_REVIEW` không nút *"Nhấn để xem"*, thẻ `HIDDEN` + lối vào `/me/moderation`, placeholder *"Tin nhắn từ người bạn đã chặn"* và nút **Báo cáo tin nhắn** (hook nối `ReportModal` Chặng 5).
  - **Trang Nội dung & Kiểm duyệt của tôi (`/me/moderation`):**
    - `src/app/me/moderation/page.tsx`: bọc `<RoleGuard allowedRoles={["USER"]}>`, tải `moderationApi.getMyModerationItems`, bộ lọc trực quan theo `visibilityStatus`, hiển thị loại nội dung (Bài viết / Trong nhóm / Bình luận / Tin nhắn), `StatusBadge`, `reviewStatus`, `riskTier`, `contentPreview`, liên kết mở nguồn nội dung, Skeleton Loader, `EmptyState`, `Pagination` và nút **Gửi kháng nghị** khi `canAppeal === true` (hook nối `AppealModal` Chặng 5).
  - **Gia cố hậu Review độc lập (`GroupChatSettingsModal.tsx`, `ChatWindow.tsx`, `app/messages/page.tsx`, `FriendList.tsx`, `app/me/moderation/page.tsx`, `app/profile/[username]/page.tsx`, `PostComposer.tsx`, `CommentTree.tsx`, `Navbar.tsx`):**
    - Sửa 2 lỗi `[Blocker]` ở `GroupChatSettingsModal.tsx`: bỏ `membersData` khỏi dependency array của `useEffect` tab `"members"` (chặn vòng lặp gọi API vô hạn), tách nạp thành viên 1 lần cho tab `"invite"` bằng `inviteMembersLoadedForConvRef` theo `conversation.id`; thu gọn dependency reset state về `[open, conversation.id, user?.id]` kèm `conversationRef` để không bị đá về tab `"info"`, không xóa mất `infoSuccess`/`inviteFeedback` và không gọi lại `userApi.getPresets()` mỗi khi `onConversationUpdated` chạy.
    - Khóa race condition nén ảnh bất đồng bộ & dọn `ObjectURL` thuần khiết trong `ChatWindow.tsx`: thêm `isMountedRef` + chụp `targetConvId = conversation.id` trước `await compressImageIfNeeded(file)` (bỏ qua nếu unmount hoặc đổi phòng, không tạo `URL.createObjectURL` thừa), tách side-effect `revokeObjectUrlSafe` ra khỏi state updater bằng `pendingImageRef`/`updatePendingImage` để an toàn dưới React Strict Mode; đồng thời bổ sung nhánh fallback gọn cho `PENDING_MODERATION` và `DELETED_BY_AUTHOR`.
    - Sửa kẹt màn hình Mobile khi deep-link `?conversationId=` ở trang sau trong `app/messages/page.tsx`: chỉ ẩn danh sách hội thoại trên Mobile khi `mobileShowChat && selectedConversation !== null`, tự đặt lại `mobileShowChat = false` khi tải xong mà không thấy `selectedConversation` và thêm nút *"Xem danh sách hội thoại"* trên `EmptyState` bản Mobile.
    - Chống race condition đổi tab/lọc nhanh & gọi API thừa ở `page > 1`: bổ sung `requestSeqRef` cho `FriendList.loadTabData`, `GroupChatSettingsModal.loadMembers`, `MyModerationContent.loadItems` và `ProfileContent.loadProfile`/`loadPosts`; gộp kiểm tra reset `page = 1` vào đầu effect fetch theo mẫu `FeedList.tsx` (`debouncedQuery` ở `FriendList`, `debouncedMemberQuery` ở `GroupChatSettingsModal`, `username` ở `ProfileContent`); tự lùi về `tabPage - 1` trong `FriendList.handleRelationChanged` khi gỡ mục cuối cùng ở `tabPage > 1`.
    - Polish đồng bộ UI & phiên đăng nhập: thay `<img src={avatarUrl}>` tại `PostComposer.tsx` và `CommentTree.tsx` sang `PresetAvatar` (tránh 404 console với avatar preset), và thêm `isSocialUserRef` tại `Navbar.tsx` để bỏ qua `setSyncedUnreadCount` nếu người dùng vừa đăng xuất trong lúc `chatApi.listConversations` đang chạy.
- **Tệp thay đổi chính:**
  - `frontend/src/components/ui/PresetVisual.tsx`, `frontend/src/components/ui/Modal.tsx`, `frontend/src/components/layout/Navbar.tsx`, `frontend/src/lib/unread-messages.ts`, `frontend/src/features/feed/{PostCard,PostComposer}.tsx`, `frontend/src/features/comments/CommentTree.tsx`
  - `frontend/src/features/friends/{FriendActionButtons,FriendList}.tsx`, `frontend/src/app/friends/page.tsx`
  - `frontend/src/features/profile/{EditProfileModal,ChangePasswordModal}.tsx`, `frontend/src/app/profile/[username]/page.tsx`
  - `frontend/src/features/chat/{ConversationList,CreateGroupChatModal,GroupChatSettingsModal,ChatWindow}.tsx`, `frontend/src/app/messages/page.tsx`
  - `frontend/src/app/me/moderation/page.tsx`
  - `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `npx tsc --noEmit` tại `frontend/`: **PASS (`0` lỗi, `strict: true`)**.
  - `npm run build` (`next build`, Next.js 15.2.4) tại `frontend/`: **PASS (`0` lỗi, prerender 13/13 trang tĩnh & các route động `/posts/[postId]`, `/profile/[username]`)**.
  - Quét guardrail trong `frontend/src/` (`: any`, `as any`, `<any>`, `:8000`, `:5432`, `AI_SERVICE_TOKEN`): **0 vi phạm**; mọi `URL.createObjectURL` đều có `URL.revokeObjectURL` tương ứng.
- **Bước tiếp theo:**
  - Triển khai `P2-15` (`FE`) — Giao diện Nhóm cộng đồng (`/groups`, `/groups/[groupId]`, `src/features/groups/`).

### [2026-12-30 11:28] — `P2-12` (`FE`) — Social Feed (`/`), `PostComposer` (nén ảnh Canvas <= 5MB), `PostCard`, `SharePostModal` & Chi tiết bài viết (`/posts/[postId]`) kèm `CommentTree` responsive
- **Phạm vi / Tầng:** `FE` / `DOC`
- **Đã hoàn thành:**
  - **Tiện ích dùng chung tái sử dụng cho `P2-13` & `P2-15`:**
    - Tạo `frontend/src/hooks/useDebounce.ts` (`useDebounce<T>(value, delayMs = 350)`).
    - Tạo `frontend/src/lib/image-compression.ts` (`RULE-S05`): kiểm tra MIME (`image/jpeg`, `image/png`, `image/webp`) & trần DoS `20MB`, tự nén/resize ảnh `> 5MB` hoặc cạnh dài `> 2048px` xuống `<= 5MB` bằng HTML5 Canvas API thuần (giữ tỷ lệ khung hình, hạ chất lượng từng bước, tự chuyển PNG nặng sang JPEG nền trắng), giữ nguyên tệp gốc nếu đã đạt chuẩn để Backend luôn thực hiện xóa 100% EXIF/GPS.
    - Tạo `frontend/src/components/ui/ProtectedMediaImage.tsx` (`RULE-S02`): tải ảnh `GET /api/v1/media/{id}` kèm `Authorization: Bearer` khi `requiresAuth = true` (nhóm `PRIVATE`, ảnh chat, v.v.), tự quản lý `URL.createObjectURL` / `URL.revokeObjectURL` tránh rò rỉ bộ nhớ, giữ tỷ lệ khung cố định chống nhảy layout và hiển thị khung thay thế gọn khi gặp `403`/`404`.
  - **Bộ soạn, hiển thị, chia sẻ bài viết & Social Feed (`src/features/feed/` & `src/app/page.tsx`):**
    - `PostComposer.tsx`: hỗ trợ tùy chọn `groupId`/`groupName` (tái sử dụng cho `GroupFeed` ở `P2-15`), nhập `body <= 5000` ký tự kèm bộ đếm, chọn tối đa `4` ảnh (preview thumbnail, gỡ từng ảnh, nén/upload `mediaApi.uploadImage`, nút thử lại riêng khi ảnh lỗi), dùng `useIdempotencyKey()` giữ nguyên key khi retry và `resetKey()` khi sửa nội dung/ảnh/nhóm hoặc sau khi đăng thành công (100% Publish-First).
    - `SharePostModal.tsx`: tái sử dụng `Modal.tsx`, nhập caption tùy chọn `<= 5000` ký tự, xem trước bài viết gốc, chặn chia sẻ bài nhóm `PRIVATE` (`RULE-S02`), gọi `postApi.createPost` kèm `sharedPostId` & `Idempotency-Key`.
    - `PostCard.tsx`: hiển thị tác giả (avatar preset + fallback chữ cái đầu), badge nhóm `PUBLIC`/`PRIVATE` link `/groups/[groupId]`, `StatusBadge` (6 màu chuẩn Mục 10), lưới `1`–`4` ảnh + lightbox `Modal`, khung `sharedPost` (kể cả `available === false` không rò rỉ dữ liệu ẩn), **Optimistic UI Thả tim** khóa re-entry + rollback chính xác khi lỗi API, **ẩn tuyệt đối nút Chia sẻ với nhóm `PRIVATE` / bài không công khai / Guest**, Sửa bài chỉ khi `canEdit === true` **prefill từ `rawBody ?? body`** (`RULE-A06` tránh ghi đè `***` vào DB), Xóa bài có xác nhận `Modal`, và khung bảo vệ an toàn cho `HELD_FOR_REVIEW` (không có nút *"Nhấn để xem"*) & `HIDDEN`.
    - `FeedList.tsx` & `src/app/page.tsx`: bọc `<RoleGuard allowedRoles={["USER"]} allowGuest>`, tab `Tất cả` / `Bạn bè`, thanh tìm kiếm `?q=` debounce `350ms` kèm nút xóa nhanh & reset `page = 1`, Skeleton Loader 3 thẻ, `EmptyState`, trạng thái lỗi có nút Thử tải lại và `Pagination`.
  - **Bình luận đa cấp responsive & trang Chi tiết bài viết (`src/features/comments/` & `src/app/posts/[postId]/page.tsx`):**
    - `CommentForm.tsx`: nhập bình luận gốc hoặc phản hồi (`parentId`, badge *"Đang trả lời @username"* + nút Hủy), validate `<= 2000` ký tự, dùng `useIdempotencyKey()` + `commentApi.createComment`.
    - `CommentTree.tsx`: dựng cây từ mảng phẳng `CommentResponse[]` theo `parentId` (giữ thứ tự thời gian, tự nâng nhánh con khi bình luận cha bị ẩn/xóa không làm mất phản hồi), giới hạn thụt lề trực quan `visualDepth = min(depth, 3)` (`ml-0`, `ml-4 sm:ml-6`, `ml-8 sm:ml-12`, `ml-10 sm:ml-16` xếp ngang hàng không cộng dồn margin) kèm thẻ `@parentAuthorUsername` ở cấp sâu hơn, nút *"Xem thêm X phản hồi"* / *"Thu gọn phản hồi"*, Optimistic Like có rollback, ẩn nút Trả lời khi `depth >= 32`, Sửa từ `rawBody` (`canEdit === true`) và Xóa có `Modal` xác nhận.
    - `src/app/posts/[postId]/page.tsx`: bọc `<RoleGuard allowedRoles={["USER"]} allowGuest>`, tải `postApi.getPostById` + `commentApi.getPostComments` (`size = 50`), tự động gọi `postApi.recordView(postId)` đúng 1 lần mỗi lần mở bài (chống gọi thừa bằng `useRef`), xử lý đẹp `403`/`404` kèm nút quay lại `/`, đồng bộ `commentCount` và phân trang bình luận.
  - **Gia cố hậu Review độc lập (`PostCard.tsx`, `FeedList.tsx`, `app/posts/[postId]/page.tsx`, `CommentTree.tsx`, `PostComposer.tsx`):**
    - Sửa lỗi cộng đúp `shareCount` (+2): giữ duy nhất một điểm cộng `shareCount + 1` qua `onUpdated` trong `PostCard.handlePostShared`; bỏ bước tự cộng `shareCount` trong `FeedList.handlePostShared` (chỉ chèn `newPost` lên đầu Feed khi `tab === "all" && page === 1 && !debouncedQuery`) và bỏ `onShared` cộng trùng tại `PostDetailPage`.
    - Chặn gọi chéo vai trò trên `/posts/[postId]` (`RULE-S01`): tách toàn bộ state và `useEffect` tải `getPostById` / `recordView` / `getPostComments` vào component con `PostDetailContent` bên trong `<RoleGuard allowedRoles={["USER"]} allowGuest>`, ngăn `MODERATOR`/`ADMIN` bắn request MXH trước khi chuyển hướng.
    - Khử stale closure khi Optimistic Like (resolve & rollback) ở `PostCard` và `CommentTree`: chuyển `onUpdated` / `onCommentUpdated` sang nhận `(id, updater)` dạng functional update để chỉ vá `{ likedByMe, likeCount }` trên bản ghi mới nhất (không ghi đè ngược `viewCount`/`commentCount`/`body`/`contentRevision`), đồng thời giữ trạng thái like lạc quan khi đồng bộ prop `post` lúc `likeInFlightRef.current === true` để tránh nhấp nháy.
    - Sửa `recordView` tại `PostDetailContent` dưới `reactStrictMode: true` và khi `post` đổi reference: thu gọn dependency của `useEffect` còn `[currentPostId, currentPostVisibility]` và dùng `isMountedRef` cấp component thay cờ cleanup cục bộ.
    - Chống gọi API thừa trong `FeedList`: gộp kiểm tra `lastFetchedQueryRef.current !== debouncedQuery` vào đầu effect fetch (khi `page !== 1` gọi `setPage(1)` và `return` sớm, chỉ cập nhật ref khi thực sự fetch ở `page === 1`), đồng thời dùng `latestTrimmedSearchRef` và bỏ `setReloadNonce` thừa trong `handlePostCreated` để không bắn thêm request với query cũ khi vừa đăng bài lúc đang lọc `?q=`.
    - Polish: đồng bộ hiển thị `user.avatarUrl` kèm `onError` fallback chữ cái viết tắt trong `PostComposer.tsx`, và chỉ cộng `post.commentCount + 1` trong `PostDetailContent.handleCommentCreated` khi `created.id` chưa tồn tại trong `commentsData.items` (tránh cộng thừa khi replay `Idempotency-Key`).
- **Tệp thay đổi chính:**
  - `frontend/src/hooks/useDebounce.ts`, `frontend/src/lib/image-compression.ts`, `frontend/src/components/ui/ProtectedMediaImage.tsx`
  - `frontend/src/features/feed/{PostComposer,SharePostModal,PostCard,FeedList}.tsx`
  - `frontend/src/features/comments/{CommentForm,CommentTree}.tsx`
  - `frontend/src/app/page.tsx`, `frontend/src/app/posts/[postId]/page.tsx`
  - `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `npx tsc --noEmit` tại `frontend/`: **PASS (`0` lỗi, `strict: true`)**.
  - `npm run build` (`next build`, Next.js 15.2.4) tại `frontend/`: **PASS (`0` lỗi, prerender 10/10 trang tĩnh & route động `/posts/[postId]`)**.
  - Quét guardrail trong `frontend/src/` (`:8000`, `:5432`, `AI_SERVICE_TOKEN`, `any`): **0 vi phạm**.
- **Bước tiếp theo:**
  - Triển khai `P2-13` (`FE`) — Hồ sơ cá nhân (`/profile/[username]`), Kết bạn & Tìm kiếm người dùng (`/friends`), Nhắn tin 1–1 & Nhóm chat (`/messages`) và Nội dung của tôi (`/me/moderation`).

### [2026-12-30 11:05] — `P2-11` (`FE`) — Hạ tầng API Client, Types, Auth/RBAC tách biệt vai trò, Login/Register & CSP
- **Phạm vi / Tầng:** `FE` / `DOC`
- **Đã hoàn thành:**
  - **Cấu hình Security Headers & CSP (`frontend/next.config.ts`, `RULE-S04`):**
    - Thiết lập `Content-Security-Policy` đọc origin Social API động từ `NEXT_PUBLIC_API_BASE_URL` (mặc định `http://localhost:8080` & `http://127.0.0.1:8080`, chỉ mở `'unsafe-eval'` và `ws: wss:` ở môi trường non-production cho Next.js HMR; tuyệt đối không mở cổng AI Service hay lộ token nội bộ), cùng `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: strict-origin-when-cross-origin` và `Permissions-Policy`.
  - **Kiểu dữ liệu TypeScript (`strict: true`, 0 `any`) & Tầng gọi API (`src/lib/` + `src/hooks/useIdempotencyKey.ts`):**
    - Tạo đủ 6 file interface khớp 100% Backend DTO `camelCase` và `docs/04-api-contracts.md` (`types/{auth,content,social,group,moderation,events}.ts`), đồng bộ `VisibilityStatus` với `StatusBadge.tsx`.
    - Xây dựng `api-client.ts` (chuẩn hóa `API_ORIGIN`/`API_V1_BASE` dù có hay không có `/api/v1`, hỗ trợ JSON & `FormData`, tự gắn `Authorization: Bearer`, `X-Request-Id`, `Idempotency-Key`, parse `{ error, message, timestamp }` & header `Retry-After` cho `429`, lớp `ApiError`, bảng Việt hóa toàn bộ mã lỗi thân thiện học sinh, và hook `registerUnauthorizedHandler` tự dọn phiên khi `401` ngoài `/auth/login`).
    - Tạo `endpoints.ts` phủ toàn bộ nhóm API (`healthApi`, `authApi`, `userApi`, `feedApi`, `postApi`, `mediaApi`, `commentApi`, `friendApi`, `chatApi`, `groupApi`, `moderationApi`, `eventsApi`), cùng `presets.ts` (đồng bộ `ProfilePresets.java`), `formatters.ts` (`vi-VN`) và `useIdempotencyKey.ts`.
  - **Quản lý phiên, Bảo vệ tuyến đường không kế thừa (`RULE-S01`) & Thanh điều hướng:**
    - Tạo `AuthProvider.tsx` & `useAuth.ts`: tự xác thực phiên qua `GET /api/v1/auth/me` khi khởi động (tự dọn phiên sạch khi `401`/`403` hoặc `status !== "ACTIVE"`), đăng ký auto-logout `401`, đồng bộ đăng xuất/đổi phiên đa tab qua sự kiện `storage`, và gọi best-effort `POST /api/v1/auth/logout` trước khi dọn storage.
    - Tạo `RoleGuard.tsx`: tách biệt tuyệt đối 3 vai trò không kế thừa (`USER` → `/`, `MODERATOR` → `/moderation/queue`, `ADMIN` → `/admin/users`), hỗ trợ `allowGuest` cho trang đọc công khai (vẫn tự điều hướng `MODERATOR`/`ADMIN` về khu vực riêng), chống Open Redirect qua `sanitizeNextPath`.
    - Nâng cấp `Navbar.tsx` giữ nhận diện ViKids, responsive mobile menu và ẩn hoàn toàn menu chéo vai trò (chừa sẵn slot `unreadMessagesCount` cho `P2-13`), bọc `AuthProvider` tại `app/layout.tsx`, bọc `<RoleGuard allowedRoles={["USER"]} allowGuest>` tại `app/page.tsx`, và dựng 2 trang đích tối thiểu `/moderation/queue` & `/admin/users` tránh 404 sau đăng nhập `mod1`/`mod2`/`admin`.
  - **Giao diện Đăng nhập & Đăng ký thân thiện học sinh (`features/auth/` & `app/(auth)/`):**
    - Xây dựng `LoginForm.tsx` + `(auth)/login/page.tsx` (bọc `<Suspense>` chuẩn Next.js 15, hiện/ẩn mật khẩu, đếm ngược `429 Retry-After`, giữ nguyên input khi lỗi, chỉ redirect `next` khi an toàn và khớp đúng khu vực vai trò vừa đăng nhập, kèm hộp điền nhanh 5 tài khoản mẫu chỉ hiện ở `NODE_ENV === "development"`).
    - Xây dựng `RegisterForm.tsx` + `(auth)/register/page.tsx` gọn nhẹ đúng hợp đồng (`displayName`, `username`, `email`, `password`, `confirmPassword`), validate client tiếng Việt (chặn tên hệ thống `me`/`search`) và điều hướng ngay sang `/` sau khi đăng ký thành công.
  - **Gia cố hậu Review độc lập (`LoginForm.tsx`, `AuthProvider.tsx`, `RoleGuard.tsx`, `api-client.ts`, `next.config.ts`, `endpoints.ts`):**
    - Giữ nguyên tham số `next` hợp lệ sau đăng nhập bằng cách dùng chung `resolvePostLoginRoute` trong `useEffect` (thêm `rawNext` vào deps) kết hợp `redirectingAfterLoginRef` chống gọi trùng 2 lần `router.replace`.
    - Ngăn nuốt lỗi tài khoản `SUSPENDED` trong `AuthProvider.establishSession` (kiểm tra `summary.status !== "ACTIVE"` trước khi lưu token, chỉ bọc riêng `authApi.getMe(accessToken)` trong `try/catch`, kiểm tra `me.status !== "ACTIVE"` sau `try/catch` để `clearLocalSession()` và `throw`) đồng thời bỏ reset `handlingUnauthorizedRef` sớm bằng `queueMicrotask` (chỉ reset khi ở `/login` hoặc thiết lập phiên mới).
    - Gia cố chống Open Redirect và vượt kiểm tra khu vực vai trò cho `next`: `sanitizeNextPath` chặn ký tự điều khiển ASCII (`[\u0000-\u001F\u007F]`) & `\`, chuẩn hóa qua `new URL(..., "https://vikids.invalid")` kiểm tra `origin`, decode an toàn `pathname` chặn `\`/`..`/`//` và `/login*`/`/register*`; `isPathAllowedForRole` parse WHATWG URL + decode + lowercase `pathname` trước khi so sánh `/moderation` và `/admin` (chặn bypass qua `#hash`, `..`, `%61dmin`).
    - Giữ thông báo tài khoản bị tạm khóa tại `/auth/login` trong `buildFriendlyErrorMessage` (vẫn giữ câu lỗi chung chống User Enumeration khi sai tên đăng nhập/mật khẩu), xác thực scheme `http:`/`https:` trong `resolveApiOrigins` của `next.config.ts`, và tự sinh mặc định `Idempotency-Key` (`generateUuidV4()`) cho `postApi.createPost`, `commentApi.createComment`, `chatApi.sendMessage`.
- **Tệp thay đổi chính:**
  - `frontend/next.config.ts`, `frontend/src/app/layout.tsx`, `frontend/src/app/page.tsx`
  - `frontend/src/lib/types/{auth,content,social,group,moderation,events}.ts`
  - `frontend/src/lib/{api-client,endpoints,presets,formatters}.ts`
  - `frontend/src/hooks/{useAuth,useIdempotencyKey}.ts`
  - `frontend/src/components/providers/AuthProvider.tsx`, `frontend/src/components/layout/{Navbar,RoleGuard}.tsx`, `frontend/src/components/ui/StatusBadge.tsx`
  - `frontend/src/features/auth/{LoginForm,RegisterForm}.tsx`, `frontend/src/app/(auth)/{login,register}/page.tsx`, `frontend/src/app/moderation/queue/page.tsx`, `frontend/src/app/admin/users/page.tsx`
  - `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `npx tsc --noEmit` tại `frontend/`: **PASS (`0` lỗi)**.
  - `npm run build` (`next build`, Next.js 15.2.4) tại `frontend/`: **PASS (`0` lỗi, prerender thành công 10/10 route gồm `/`, `/login`, `/register`, `/moderation/queue`, `/admin/users`)**.
  - Quét guardrail CI (`any`, token nội bộ, cổng AI/DB trong `frontend/`): **0 vi phạm**.
- **Bước tiếp theo:**
  - Triển khai `P2-12` (`FE`) — Social Feed (`/`), `PostComposer` (text + tối đa 4 ảnh tự nén `<= 5MB`), `PostCard` (Optimistic Like, Share modal) và trang Chi tiết bài viết (`/posts/[postId]`) kèm `CommentTree` responsive.

### [2026-12-30 10:17] — `P2-14` (`BE`) — Nhóm cộng đồng (`groups`), Phân quyền Lớp 3 `group_role_permissions` & Đủ 3 Phạm vi Tìm kiếm `?q=`
- **Phạm vi / Tầng:** `BE` / `DOC`
- **Đã hoàn thành:**
  - **Phân quyền Lớp 3 Nhóm cộng đồng (`GroupPermissionGuard` — 13 quyền `group_role_permissions` trên Spring Cache `groupRolePermissions`):**
    - Mở rộng `GroupPermissionGuard` với đầy đủ hằng số và phương thức kiểm tra **fail-closed `403 FORBIDDEN`** cho toàn bộ 13 quyền Lớp 3 (`GROUP_POST:(READ, CREATE, DELETE_ANY)`, `GROUP_MEMBER:(READ, READ_PENDING, INVITE, APPROVE, REMOVE)`, `GROUP_INFO:UPDATE`, `GROUP_APPEAL:CREATE`), tuyệt đối không hard-code `if (role == OWNER)` và giữ nguyên tên trường JSON `myRole`/`role` (`OWNER` | `MEMBER`).
  - **11 REST Endpoints Nhóm cộng đồng (`GroupController`, `GroupService`, `GroupDtos` — đầy đủ OpenAPI `@Tag`/`@Operation`/`@Schema`/`@ExampleObject` & `@PreAuthorize` khớp `SecurityConfig`):**
    - `GET /api/v1/groups?q=&filter=all|joined&page=1&size=20` (`Guest`/`USER` `GROUP:READ`): tách nhánh không có `q` / có `q` khai thác GIN `idx_groups_name_trgm` trên `groups(name)`, chỉ trả nhóm `status = 'ACTIVE'` (ẩn hoàn toàn `SUSPENDED` & `ARCHIVED`), trả metadata cơ bản cho cả `PUBLIC` & `PRIVATE`, Guest với `filter=joined` trả trang rỗng, batch đếm `memberCount` (`APPROVED`) và nạp trạng thái tham gia chống N+1.
    - `POST /api/v1/groups` (`GROUP:CREATE`): kiểm duyệt từ cấm (`ProfilePresets.containsForbiddenTerms`) cho `name` (`<= 120`) & `description` (`<= 2000`), validate preset whitelist `ProfilePresets.isValidGroupAvatar`, validate `privacy` (`PUBLIC` | `PRIVATE`); tạo `groups` + `group_members (OWNER, APPROVED)` + `audit_logs` trong cùng `@Transactional` (`201 Created`).
    - `GET /api/v1/groups/{groupId}` (`Guest`/`USER` `GROUP:READ`): trả chi tiết metadata kèm `memberCount`, `membershipStatus` (`NONE` | `PENDING` | `APPROVED`), `myRole` (`OWNER` | `MEMBER` | `null`); ẩn nhóm `ARCHIVED` (`404`) và ẩn nhóm `SUSPENDED` với Guest/người ngoài (`404`, chỉ chủ nhóm có quyền `GROUP_APPEAL:CREATE` xem được trạng thái `SUSPENDED` để gửi kháng nghị).
    - `PATCH /api/v1/groups/{groupId}` (`GROUP:UPDATE` + `GROUP_INFO:UPDATE`): khóa hàng `FOR UPDATE`, chặn `403` khi `SUSPENDED`/`ARCHIVED`, hỗ trợ partial update (`JsonNode`), chỉ cập nhật `updatedAt` và ghi `GROUP_UPDATED` vào `audit_logs` khi thực sự có trường thay đổi (bỏ qua no-op), tự động duyệt đơn `PENDING` của tài khoản `ACTIVE` khi đổi `PRIVATE -> PUBLIC`, và gọi `PostCacheService.evictAllPostDetails()` trong `afterCommit` khi đổi `name` hoặc `privacy` (đảm bảo bài nhóm `PRIVATE` & khung nhúng `sharedPost` không sót trong cache chi tiết bài công khai).
    - `POST /api/v1/groups/{groupId}/join` (`GROUP:CREATE`): chặn `403` khi `SUSPENDED`/`ARCHIVED`, trả `409 CONFLICT` nếu đã `APPROVED`/`PENDING`, `PUBLIC` → `APPROVED` ngay, `PRIVATE` → `PENDING`.
    - `DELETE /api/v1/groups/{groupId}/leave` (`GROUP:DELETE`): khóa hàng nhóm `FOR UPDATE` và thao tác O(1) (chỉ nạp đúng 1 dòng của người gọi bằng PK, không tải toàn bộ thành viên vào RAM cho nhóm không giới hạn thành viên); cho phép tự hủy đơn `PENDING`; siết chốt chặn `OWNER` (hoặc có `GROUP_APPEAL:CREATE`) rời nhóm `SUSPENDED` (`403`, thành viên thường nhận `204`); tách rõ trạng thái sở hữu `GroupRoleCode.OWNER` khỏi chốt phân quyền `GROUP_INFO:UPDATE` (đồng bộ với `ChatService`) và dùng 2 truy vấn O(1) (`findEarliestActiveApprovedMemberForUpdate` `LIMIT 1 FOR UPDATE`, `existsActiveApprovedOwner`) để bàn giao `OWNER` cho thành viên `APPROVED`/`ACTIVE` tham gia sớm nhất (ghi `GROUP_OWNER_TRANSFERRED`) hoặc chuyển `groups.status = 'ARCHIVED'` + dọn đơn `PENDING` còn sót + ghi `GROUP_ARCHIVED` + `evictAllPostDetails` sau commit khi không còn thành viên `ACTIVE` nào.
    - `GET /api/v1/groups/{groupId}/members?status=APPROVED|PENDING&q=&page=1&size=20` (`GROUP:READ`): ẩn nhóm `SUSPENDED`/`ARCHIVED` (`404`), đối chiếu `GROUP_MEMBER:READ_PENDING` (`status=PENDING`) & `GROUP_MEMBER:READ` (nhóm `PRIVATE` `status=APPROVED`), tìm kiếm `?q=` bằng CTE `UNION` tái sử dụng 2 GIN index `pg_trgm` tách biệt (`idx_users_username_trgm` & `idx_profiles_display_name_trgm`) + DTO Projection 4 cột user (không nạp `interests` JSONB).
    - `POST /api/v1/groups/{groupId}/members` (`GROUP:CREATE` + `GROUP_MEMBER:INVITE`): chặn `403` khi `SUSPENDED`/`ARCHIVED`, tối đa `50` `userId`/lượt (`400`), xác thực batch bạn bè `ACCEPTED` đang `ACTIVE` không `BLOCKED` (`403`), duyệt thẳng đơn `PENDING` & idempotent với thành viên đã `APPROVED`, kết hợp Rate Limit `429` từ `RateLimitFilter`.
    - `POST /api/v1/groups/{groupId}/members/{userId}/approve` (`GROUP:UPDATE` + `GROUP_MEMBER:APPROVE`) & `DELETE /api/v1/groups/{groupId}/members/{userId}` (`GROUP:DELETE` + `GROUP_MEMBER:REMOVE`): chặn `403` khi `SUSPENDED`/`ARCHIVED`, duyệt `PENDING -> APPROVED` (`joined_at = NOW()`), từ chối `PENDING` hoặc gỡ thành viên `APPROVED` (cấm tự gỡ chính mình `400`, cấm gỡ chủ nhóm khác `403`).
    - `GET /api/v1/groups/{groupId}/posts?q=&page=1&size=20` (`Guest`/`USER` `GROUP:READ` + `GROUP_POST:READ` cho `PRIVATE`): ẩn hoàn toàn bài viết của nhóm `SUSPENDED`/`ARCHIVED` (`404` không ghi đè `posts.visibility_status`), tách 4 truy vấn trong `PostRepository` dùng `idx_posts_group_visibility_created` & GIN `pg_trgm` trên `posts(body)` kèm loại trừ chặn 2 chiều `BLOCKED`, tái sử dụng `PostService.getPostsForActiveGroup` (chống N+1, `ProfanityMasker`, `rawBody`, `sharedPost`, `media`).
  - **Gia cố hậu Review độc lập (`GroupService`, `GroupMemberRepository`, `PostService`, `GroupIntegrationTest`):**
    - Tối ưu `leaveGroup` từ O(N) xuống O(1) cho nhóm không giới hạn thành viên (`[M1]`): thay 2 truy vấn tải toàn bộ thành viên bằng `findEarliestActiveApprovedMemberForUpdate` (`LIMIT 1 FOR UPDATE`) và `existsActiveApprovedOwner` (`SELECT EXISTS`), chỉ nạp đúng 1 dòng của người gọi bằng PK dưới khóa `groups FOR UPDATE`, đồng thời tách chuyển trạng thái sở hữu `OWNER` khỏi kiểm tra `GROUP_INFO:UPDATE` và chỉ xét thành viên `APPROVED`/`ACTIVE`.
    - Siết chốt `OWNER` trên nhóm `SUSPENDED` (`[G1]`): chặn `GroupRoleCode.OWNER` hoặc `canAppealGroup(...)` trong `leaveGroup` để kể cả khi `GROUP_APPEAL:CREATE` bị thu hồi tạm thì chủ nhóm cũng không bỏ trống nhóm bị đình chỉ.
    - Bảo vệ chiều sâu (`defense-in-depth`) tại `PostService.getPostsForActiveGroup(...)` (`[G2]`): tự kiểm tra fail-closed trạng thái nhóm `ACTIVE` (`404`) và quyền `GROUP_POST:READ` khi `privacy == PRIVATE` (`403`) ngay trong phương thức `public` của `PostService`.
    - Đồng bộ lọc `users.status = 'ACTIVE'` cho cả `countApprovedMembersByGroupIds`, `countActiveApprovedMembersByGroupId` (khớp 100% `GroupResponse.memberCount` với `GET /groups/{id}/members`) và `approveAllPendingByGroupId` (không tự duyệt tài khoản `SUSPENDED` khi đổi `PRIVATE -> PUBLIC`).
    - Bỏ qua cập nhật `updatedAt` và tránh ghi `audit_logs` (`GROUP_UPDATED`) thừa khi `PATCH /api/v1/groups/{groupId}` là no-op.
  - **Kiểm thử tích hợp (`GroupIntegrationTest` — 11 kịch bản tích hợp toàn diện trên PostgreSQL 16):**
    - Phủ tạo/validation/tìm kiếm `?q=&filter=all|joined` + ẩn `SUSPENDED`/`ARCHIVED`; partial update `PATCH` + evict cache `postDetails` khi `PUBLIC -> PRIVATE` (kèm end-to-end ẩn khung nhúng `sharedPost.available == false` với người ngoài) + tránh ghi `audit_logs` thừa khi no-op + tự duyệt `PENDING` bỏ qua tài khoản `SUSPENDED` khi `PRIVATE -> PUBLIC` + chặn `SUSPENDED`; `join`/`approve`/`remove` + tìm kiếm thành viên 2 GIN `pg_trgm`; `invite` tối đa `50` bạn bè `ACCEPTED` + chặn người lạ chưa kết bạn/`BLOCKED`/`MEMBER`/`SUSPENDED` + kiểm chứng Rate Limit `429` + `Retry-After`; `leave` chuyển `OWNER` sớm nhất bỏ qua `SUSPENDED` (độc lập với `GROUP_INFO:UPDATE`) + đồng bộ `memberCount` lọc `ACTIVE` + `ARCHIVED` dọn `PENDING` khi hết thành viên `ACTIVE` + `DELETE /leave` trên nhóm `SUSPENDED` (`OWNER 403`/`MEMBER 204`) & tự hủy `PENDING` (`204`); nhóm `ARCHIVED` chặn ghi (`403`) & ẩn `GET /posts` (`404`); thu hồi động `GROUP_INFO:UPDATE`, `GROUP_POST:READ` & `GROUP_MEMBER:READ` trong DB chứng minh Lớp 3 fail-closed không hard-code vai trò; bảng tin nhóm `PUBLIC`/`PRIVATE`/`SUSPENDED` + tìm kiếm `?q=` + chặn 2 chiều `BLOCKED` + `ProfanityMasker`/`rawBody`; và Strict Role Separation (`MODERATOR`/`ADMIN` → `403` trên đủ 11 endpoint, Guest → `401` trên endpoint yêu cầu đăng nhập).
- **Tệp thay đổi chính:**
  - `backend/src/main/java/com/vikids/social/group/{controller/GroupController,dto/GroupDtos,entity/GroupMemberEntity,repository/GroupRepository,repository/GroupMemberRepository,security/GroupPermissionGuard,service/GroupService}.java`
  - `backend/src/main/java/com/vikids/social/post/{PostRepository,PostService}.java`
  - `backend/src/test/java/com/vikids/social/group/GroupIntegrationTest.java`
  - `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `.\mvnw.cmd clean test` tại `backend/` (PostgreSQL 16.16 Docker): **`Tests run: 106, Failures: 0, Errors: 0, Skipped: 0 — BUILD SUCCESS`** (`AuthIntegrationTest`: 11, `NonDevProfileSecurityIntegrationTest`: 1, `RbacStrictSeparationIntegrationTest`: 10, `ChatIntegrationTest`: 8, `CommentIntegrationTest`: 9, `ProfanityMaskerTest`: 5, `FriendshipIntegrationTest`: 6, `GroupIntegrationTest`: 11, `ImageCompressionServiceTest`: 13, `MediaIntegrationTest`: 10, `MediaServiceTest`: 3, `OrphanMediaCleanupJobTest`: 3, `PostIntegrationTest`: 14, `ViKidsApplicationTests`: 2).
- **Bước tiếp theo:**
  - Hoàn tất toàn bộ Backend Chặng 2 (`P2-02` → `P2-10`, `P2-14`); chuyển sang Frontend Chặng 2 (`P2-11` `FE` — `api-client`, `endpoints`, `types`, `useAuth`, `Navbar`, `RoleGuard`, Login/Register & CSP).

### [2026-12-30 06:52] — `P2-10` (`BE`) — Nhắn tin 1–1 (`DIRECT`) & Nhóm chat (`GROUP`), Phân quyền Lớp 3 `conversation_role_permissions`, `RULE-S07` & Hook `@Async` Realtime
- **Phạm vi / Tầng:** `BE` / `DOC`
- **Đã hoàn thành:**
  - **Tầng dữ liệu & Hybrid package `com.vikids.social.chat` (18 file trong `chat/` theo `controller/`, `dto/`, `entity/`, `repository/`, `security/`, `service/`, khớp 100% `ddl-auto=validate` với `V3`, không sửa `V1`–`V3`):**
    - Bổ sung 2 enum `ConversationType` (`DIRECT`, `GROUP`) và `ConversationRoleCode` (`OWNER`, `MEMBER`) vào `common/enums/`.
    - Cấu hình duy nhất cache ma trận quyền tĩnh `CACHE_CONVERSATION_ROLE_PERMISSIONS = "conversationRolePermissions"` (maxSize `100`, TTL `30m`) trong `CacheConfig` — tuyệt đối **không** cache danh sách hội thoại hay nội dung tin nhắn (`RULE-S07` / `RULE-P01`).
    - Bật `@EnableAsync` trên `config/AsyncSchedulingConfig.java` (tách riêng khỏi `@SpringBootApplication` bảo vệ slice tests) kèm bounded `ThreadPoolTaskExecutor` (`"chatEventExecutor"`, core `2`, max `8`, queue `512`, tự lan truyền MDC `requestId`).
    - Tạo đầy đủ 7 entity/key (`ConversationEntity`, `ConversationRoleEntity`, `ConversationRolePermissionEntity`/`ConversationRolePermissionId`, `ConversationParticipantEntity`/`ConversationParticipantId`, `DirectMessageEntity`) và 5 repositories (`ConversationRepository`, `ConversationRoleRepository`, `ConversationRolePermissionRepository`, `ConversationParticipantRepository`, `DirectMessageRepository`) cùng truy vấn batch `FriendshipRepository.findActiveAcceptedSocialFriendIdsIn`.
  - **Phân quyền Lớp 3 Nhóm chat (`ConversationPermissionService` + `ConversationPermissionGuard`):**
    - Tách bean `ConversationPermissionService` nạp & cache 10 quyền của `conversation_role_permissions` (`OWNER` 6 quyền, `MEMBER` 4 quyền) trên Spring Cache.
    - `ConversationPermissionGuard` kiểm tra **fail-closed `403 FORBIDDEN`** theo `(conversation_participants.role_code, function_code, command_code)` cho đủ 6 mã quyền (`CHAT_GROUP_MESSAGE:(READ, SEND)`, `CHAT_GROUP_MEMBER:(READ, INVITE, REMOVE)`, `CHAT_GROUP_INFO:UPDATE`), tuyệt đối không hard-code `if (role == OWNER)` và giữ nguyên trường JSON `role` / `myRole` (`OWNER` | `MEMBER`).
  - **9 REST Endpoints (`ChatService`, `ChatController`, `ChatDtos` — đầy đủ OpenAPI `@Tag`/`@Operation`/`@Schema`/`@ExampleObject` & `@PreAuthorize`):**
    - `GET /api/v1/conversations?page=1&size=20` (`CHAT:READ`): sắp theo `COALESCE(last_message_at, created_at) DESC, id DESC`, batch-load 0 N+1 cho `memberCount`, tối đa `4` `previewParticipants` (chỉ 4 cột user summary, không nạp `interests` JSONB), `unreadCount` (từ `last_read_at`, chỉ đếm tin `PUBLISHED`/`PUBLISHED_FLAGGED` của người khác không bị `BLOCKED` 2 chiều), và `lastMessagePreview` (qua `ProfanityMasker`, redacted cho `HELD_FOR_REVIEW`/`HIDDEN`, placeholder `"Tin nhắn từ người bạn đã chặn"` khi `BLOCKED`, `"[Hình ảnh]"` khi chỉ có ảnh).
    - `POST /api/v1/conversations` (`CHAT:CREATE`): nhánh `DIRECT` thực thi **Stranger DM Protection** (chỉ bạn bè `ACCEPTED` đang `ACTIVE` và không `BLOCKED` → `403`, khóa `pg_advisory_xact_lock` theo cặp UUID chuẩn hóa tái sử dụng phòng cũ `200 OK` hoặc tạo mới `201 Created`); nhánh `GROUP` kiểm duyệt từ cấm `name` (`ProfilePresets.containsForbiddenTerms`), validate `avatarUrl` (`ProfilePresets.isValidGroupAvatar`), mời tối đa `50` bạn bè `ACCEPTED`/lượt, gắn người tạo `OWNER` và thành viên được mời `MEMBER`.
    - `GET /api/v1/conversations/{conversationId}/members?q=&page=1&size=20` (`CHAT:READ`): kiểm tra `CHAT_GROUP_MEMBER:READ` cho `GROUP` (participant cho `DIRECT`), tìm kiếm bằng CTE `UNION` tách biệt 2 GIN index `pg_trgm` (`idx_users_username_trgm` & `idx_profiles_display_name_trgm`) + DTO Projection 4 cột.
    - `PATCH /api/v1/conversations/{conversationId}` (`CHAT:UPDATE` + `CHAT_GROUP_INFO:UPDATE`), `POST /api/v1/conversations/{conversationId}/members` (`CHAT:CREATE` + `CHAT_GROUP_MEMBER:INVITE`, tối đa `50` bạn bè `ACCEPTED`/lượt, idempotent), `DELETE /api/v1/conversations/{conversationId}/members/{userId}` (`CHAT:DELETE`: tự rời nhóm tự động khóa `FOR UPDATE` chuyển `role_code = 'OWNER'` theo `ORDER BY joined_at ASC, user_id ASC`; gỡ thành viên khác đối chiếu `CHAT_GROUP_MEMBER:REMOVE`).
    - `GET /api/v1/conversations/{conversationId}/messages?page=1&size=30` (`CHAT:READ` + `CHAT_GROUP_MESSAGE:READ`): truy vấn `idx_dm_conversation_created`, áp dụng 3 tầng bảo vệ DTO (`BLOCKED` 2 chiều trong `GROUP` → `"Tin nhắn từ người bạn đã chặn"` + `media = null`; `HELD_FOR_REVIEW`/`HIDDEN`/`PENDING_MODERATION`/`DELETED_BY_AUTHOR` → redacted shell `body = null, media = null` kèm `canAppeal`; `PUBLISHED`/`PUBLISHED_FLAGGED` → `ProfanityMasker` chỉ trên DTO).
    - `POST /api/v1/conversations/{conversationId}/messages` (`CHAT:CREATE` + `CHAT_GROUP_MESSAGE:SEND` / kiểm tra bạn bè `ACCEPTED` với `DIRECT`): hỗ trợ `Idempotency-Key` + `HashUtils.canonicalJsonSha256` (`200 OK + Idempotency-Replayed: true` / `409 IDEMPOTENCY_CONFLICT`); phân tách rõ **tin thuần văn bản** (lưu nguyên bản gốc, **KHÔNG tạo `moderation_jobs`** — Zero-Human-Eyes `RULE-S07`) vs **tin có `mediaId`** (khóa `FOR UPDATE` single-use trên `media_files` + tạo `moderation_jobs (DIRECT_MESSAGE, QUEUED)` + `AuditLog` cùng `@Transactional`); cập nhật `last_message_at` & `last_read_at` cho người gửi; phát `DmMessageCreatedEvent` sang `ChatRealtimeDispatcher` chạy `@Async("chatEventExecutor")` sau `AFTER_COMMIT` ngoài `@Transactional` (sẵn sàng cho `P3-06` nối SSE `dm.message_received`).
    - `POST /api/v1/conversations/{conversationId}/read` (`CHAT:UPDATE`): kiểm tra participant hiện tại và cập nhật `last_read_at`.
  - **Gia cố Minor/Edge-case hậu Review (`ChatService`, `ConversationPermissionGuard`, `ChatIntegrationTest`):**
    - Chống race condition `Idempotency-Key` + `mediaId` trong `ChatService.sendMessageInTransaction` / `validateAndLockAttachableChatMedia`: sau khi khóa `FOR UPDATE` trên `media_files` phát hiện `mediaId` đã gắn vào `direct_messages`, kiểm tra lại `resolveMessageIdempotencyReplayOrConflict` khi `createKey != null` trước khi ném `409 CONFLICT` (cùng key + cùng payload trả `200 OK` + `Idempotency-Replayed: true`; khác payload vẫn trả `409 IDEMPOTENCY_CONFLICT`).
    - Đồng nhất hiển thị tin nhắn của người đã `BLOCKED` 2 chiều trong `ChatService.assembleMessageResponses` cho cả `GROUP` lẫn `DIRECT` (khớp `toLastMessagePreview` và `MediaService.authorizeDirectMessageMedia`, không trả URL ảnh bị `404`).
    - Bảo vệ trạng thái `OWNER` trong `ChatService.leaveOrRemoveGroupMember` ở cả nhánh tự rời nhóm lẫn nhánh gỡ thành viên khác (`CHAT_GROUP_MEMBER:REMOVE`) bằng helper dùng chung `removeParticipantAndTransferOwnerIfNeeded` (`ORDER BY joined_at ASC, user_id ASC`), đảm bảo nhóm còn thành viên không bao giờ mất `OWNER`.
    - Bổ sung overload nhận sẵn `ConversationParticipantEntity` cho 6 phương thức `requireCan*` trong `ConversationPermissionGuard` để tập trung toàn bộ thông báo lỗi `403` về một nơi.
    - Đóng rò `riskTier` trên tin nhắn của người đã `BLOCKED` trong `ChatService.assembleMessageResponses`: nhánh placeholder `"Tin nhắn từ người bạn đã chặn"` trả `RiskTier.UNKNOWN.name()` thay vì `row.getRiskTier()`.
    - Đồng bộ phân quyền Lớp 3 `CHAT_GROUP_MESSAGE:READ` tại `MediaService.authorizeDirectMessageMedia` & `MediaFileRepository.findDirectMessageContextByMediaId` (JOIN `conversations` lấy `conversation_type`; khi `GROUP` kiểm tra fail-closed qua `ConversationPermissionGuard.hasPermission(..., FUNC_CHAT_GROUP_MESSAGE, CMD_READ)` → `404` khi thiếu quyền).
  - **Kiểm thử tích hợp (`ChatIntegrationTest` — 8 kịch bản tích hợp toàn diện trên PostgreSQL 16):**
    - Phủ Stranger DM Protection & chống trùng phòng `DIRECT` + khóa gửi tin sau unfriend/block; Nhóm chat `GROUP` + validation tên/avatar/trần 50 người + phân quyền Lớp 3 + chứng minh thu hồi động quyền `CHAT_GROUP_MEMBER:INVITE` trong DB không hard-code vai trò + chuyển `OWNER` khi rời nhóm; `previewParticipants <= 4` + `unreadCount` + `POST /read`; phân tách Text (0 job, DB nguyên bản, DTO che `***`) vs Image (`moderation_jobs` `QUEUED`, single-use `403`/`409`) + `Idempotency-Key` + xác minh luồng `chat-event-*` `@Async` ngoài `@Transactional`; redacted shell `HELD_FOR_REVIEW`/`HIDDEN` (`canAppeal = true` → `false` khi đã có appeal `OPEN` hoặc `RESOLVED` trùng `content_revision` + `appealed_decision_version`), `lastMessagePreview` redacted (`hasMedia = false`) cho `HELD_FOR_REVIEW`/`HIDDEN`, đồng nhất placeholder `BLOCKED` 2 chiều trên cả `GROUP` lẫn `DIRECT` (kèm đóng rò `riskTier = "UNKNOWN"` dù DB là `HIGH`/`CRITICAL`), chặn `400 VALIDATION_ERROR` khi gọi `PATCH`/`POST members`/`DELETE members` trên phòng `DIRECT`, thành viên cuối (`OWNER`) tự rời nhóm giữ bản ghi `conversations` rỗng, chuyển `OWNER` khi gỡ `OWNER`, race condition 2 luồng gửi ảnh đồng thời cùng `Idempotency-Key`, đồng bộ thu hồi động `CHAT_GROUP_MESSAGE:READ` chặn `GET /api/v1/media/{mediaId}` (`404`) trên ảnh nhóm `GROUP`, kiểm chứng `429 TOO_MANY_REQUESTS` kèm header `Retry-After` cho `POST /members` & `POST /messages`, và Strict Role Separation (`401`/`403` cho `Guest`, `MODERATOR`, `ADMIN`).
- **Tệp thay đổi chính:**
  - `backend/src/main/java/com/vikids/social/common/enums/{ConversationType,ConversationRoleCode}.java`
  - `backend/src/main/java/com/vikids/social/config/{CacheConfig,AsyncSchedulingConfig}.java`
  - `backend/src/main/java/com/vikids/social/friendship/FriendshipRepository.java`
  - `backend/src/main/java/com/vikids/social/chat/{entity/*,repository/*,security/ConversationPermissionGuard,dto/ChatDtos,service/ConversationPermissionService,service/ChatRealtimeDispatcher,service/ChatService,controller/ChatController}.java`
  - `backend/src/main/java/com/vikids/social/media/{repository/MediaFileRepository,service/MediaService}.java`
  - `backend/src/test/java/com/vikids/social/chat/ChatIntegrationTest.java`, `backend/src/test/java/com/vikids/social/media/MediaServiceTest.java`
  - `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `.\mvnw.cmd clean test` tại `backend/` (PostgreSQL 16.16 Docker): **`Tests run: 95, Failures: 0, Errors: 0, Skipped: 0 — BUILD SUCCESS`** (`AuthIntegrationTest`: 11, `NonDevProfileSecurityIntegrationTest`: 1, `RbacStrictSeparationIntegrationTest`: 10, `ChatIntegrationTest`: 8, `CommentIntegrationTest`: 9, `ProfanityMaskerTest`: 5, `FriendshipIntegrationTest`: 6, `ImageCompressionServiceTest`: 13, `MediaIntegrationTest`: 10, `MediaServiceTest`: 3, `OrphanMediaCleanupJobTest`: 3, `PostIntegrationTest`: 14, `ViKidsApplicationTests`: 2).
- **Bước tiếp theo:**
  - `P2-14` (`BE`): Triển khai `GroupController`/`GroupService` cho Nhóm cộng đồng (`PUBLIC`/`PRIVATE`, phân quyền Lớp 3 `group_role_permissions`, đủ 3 phạm vi tìm kiếm `?q=` cho nhóm, thành viên và bài viết trong nhóm).

### [2026-12-30 00:46] — `P2-09` (`BE`) — Kết bạn, Lời mời Kết bạn & Chặn 2 chiều (`BLOCKED`) với `FriendshipId` chuẩn hóa Unsigned & Evict Cache 2 phía
- **Phạm vi / Tầng:** `BE` / `DOC`
- **Đã hoàn thành:**
  - **Tầng dữ liệu phẳng `com.vikids.social.friendship` (6 file, khớp `docs/06` & `ddl-auto=validate`, không sửa `V1`–`V3`):**
    - `FriendshipId` (`@Embeddable`, `Serializable`): khóa chính tổ hợp `(user_low_id, user_high_id)` với factory `FriendshipId.of(UUID a, UUID b)` chuẩn hóa theo thứ tự chuỗi RFC 4122 (`a.toString().compareTo(b.toString()) < 0`, khớp 100% thứ tự unsigned `uuid` / `ck_friendships_order` / `LEAST`-`GREATEST` của PostgreSQL, tránh sai lệch signed `long` của `UUID.compareTo()`), ném `BadRequestException` (`400`) nếu `null` hoặc tự thao tác với chính mình (`a.equals(b)`).
    - `FriendshipEntity` (`@EmbeddedId`, cài `Persistable<FriendshipId>`): ánh xạ chính xác bảng `friendships` (`requester_id`, `status`, `created_at`, `updated_at`).
    - `FriendshipRepository` & `FriendshipDtos`: khóa hàng `PESSIMISTIC_WRITE` (`findByPairForUpdate`), native atomic `INSERT ... ON CONFLICT DO NOTHING` (`insertPendingIfAbsent`), `INSERT ... ON CONFLICT DO UPDATE ... WHERE friendships.status <> 'BLOCKED'` (`upsertBlockPreservingExistingBlocker` — tuyệt đối không ghi đè `requester_id` nếu đối phương đã chặn trước đó), xóa bảo vệ tầng SQL (`deleteNonBlockedByPair`, `deleteBlockedByRequester`), và 4 truy vấn phân trang DTO Projection `UNION ALL` khai thác trực tiếp `idx_friendships_low_status` & `idx_friendships_high_status` (`LEFT JOIN users + profiles` chỉ nạp `id, username, display_name, avatar_url`, không nạp `interests` JSONB/`bio`/`cover_url`).
  - **6 REST Endpoints (`FriendshipService`, `FriendshipController`, gắn đầy đủ OpenAPI `@Tag`/`@Operation` & `@PreAuthorize` khớp `SecurityConfig`):**
    - `GET /api/v1/friends?status=ACCEPTED|PENDING_INCOMING|PENDING_OUTGOING|BLOCKED&page=1&size=20` (`FRIEND:READ`): mặc định `ACCEPTED`, chặn giá trị `status` lạ (`400`); lọc đối phương `USER` + `ACTIVE` cho `ACCEPTED`/`PENDING_*`, và lọc đúng `requester_id = currentUserId` cho `BLOCKED` (tuyệt đối không lộ ai đang chặn mình, vẫn giữ người bị `SUSPENDED` trong danh sách `BLOCKED` để bỏ chặn).
    - `POST /api/v1/friends/requests` (`FRIEND:CREATE`), `POST /api/v1/friends/requests/{targetUserId}/accept` (`FRIEND:UPDATE`), `DELETE /api/v1/friends/{targetUserId}` (`FRIEND:DELETE`): chặn tự kết bạn (`400`), kiểm tra đối phương `USER` + `ACTIVE`, chặn `BLOCKED` 2 chiều (`403`), chặn trùng `PENDING`/`ACCEPTED` (`409`), cấm người gửi tự accept (`403`), tuyệt đối cấm xóa bản ghi `BLOCKED` qua `DELETE /friends`.
    - `POST /api/v1/users/{targetUserId}/block` (`FRIEND:UPDATE`) & `DELETE /api/v1/users/{targetUserId}/block` (`FRIEND:DELETE`): chặn tự chặn (`400`), chỉ cho chặn `USER` tồn tại (cấm chặn `MODERATOR`/`ADMIN`), tự cắt quan hệ `ACCEPTED`/`PENDING`, idempotent khi chặn lặp lại, bảo vệ không ghi đè `requester_id` của đối phương, và chỉ cho đúng `requester_id == currentUserId` gỡ chặn (`DELETE /block`).
  - **Đồng bộ Cache 2 phía sau commit (`afterCommit`) & rà soát toàn bộ `post/` / `comment/` / `user/` / `media/`:**
    - Evict `friendIds` (khi `accept`/`unfriend`) và evict đồng thời `blockedUserIds` + `friendIds` (khi `block`/`unblock`) cho **cả 2 phía** qua `PostCacheService` trong `TransactionSynchronization.afterCommit()`.
    - Xác minh không có điểm cache lệch nào trên `PostService`, `PostCacheService`, `CommentService`, `UserService` và `MediaService`.
  - **Kiểm thử tích hợp (`FriendshipIntegrationTest` — 6 kịch bản tích hợp trên PostgreSQL 16):**
    - Phủ vòng đời kết bạn đầy đủ + đồng bộ Feed `tab=friends`, hủy/từ chối/gửi lại lời mời, chuẩn hóa UUID unsigned vượt ranh giới bit dấu MSB/LSB (`f...` vs `1...`, `8000...` vs `7fff...`) đối chiếu trực tiếp `LEAST`/`GREATEST` PostgreSQL, validation/RBAC (`400`/`401`/`403`/`404`/`409`), chặn/bỏ chặn + chống bypass + kiểm chứng liên thông 2 chiều tức thì qua HTTP không clear cache thủ công (`Feed`, `Post Detail`, `Profile`, `User Search`, `Comments`), và phân trang kèm tài khoản `SUSPENDED`.
- **Tệp thay đổi chính:**
  - `backend/src/main/java/com/vikids/social/friendship/{FriendshipId,FriendshipEntity,FriendshipDtos,FriendshipRepository,FriendshipService,FriendshipController}.java`
  - `backend/src/test/java/com/vikids/social/friendship/FriendshipIntegrationTest.java`
  - `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `.\mvnw.cmd clean test` tại `backend/` (PostgreSQL 16.16 Docker): **`Tests run: 87, Failures: 0, Errors: 0, Skipped: 0 — BUILD SUCCESS`** (`AuthIntegrationTest`: 11, `NonDevProfileSecurityIntegrationTest`: 1, `RbacStrictSeparationIntegrationTest`: 10, `CommentIntegrationTest`: 9, `ProfanityMaskerTest`: 5, `FriendshipIntegrationTest`: 6, `ImageCompressionServiceTest`: 13, `MediaIntegrationTest`: 10, `MediaServiceTest`: 3, `OrphanMediaCleanupJobTest`: 3, `PostIntegrationTest`: 14, `ViKidsApplicationTests`: 2).
- **Bước tiếp theo:**
  - `P2-10` (`BE`): Triển khai `ChatController`/`Service` (nhắn tin 1–1 `DIRECT` & Nhóm chat `GROUP` không giới hạn thành viên, phân quyền Lớp 3 `conversation_role_permissions`, phân trang/tìm kiếm thành viên, placeholder khi `BLOCKED`, gửi ảnh chat & `RULE-S07`).

### [2026-12-29 22:50] — `P2-08` (`BE`) — Bình luận Đa cấp (`depth <= 32`), Thả tim Bình luận & Theo dõi Kiểm duyệt Cá nhân (`/api/v1/me/moderation-items`)
- **Phạm vi / Tầng:** `BE` / `DOC`
- **Đã hoàn thành:**
  - **Tầng dữ liệu & Hybrid package `comment/` (`>= 8` file, khớp 100% `ddl-auto=validate` với `V1`–`V3`):**
    - Tạo `CommentEntity` (`Persistable<UUID>`, ánh xạ đủ 18 cột `comments` với mặc định Publish-First `PUBLISHED` / `NOT_REQUIRED`), `CommentLikeEntity`/`CommentLikeId`, `CommentRepository` (DTO Projection `LEFT JOIN users + profiles` chỉ nạp `id, username, display_name, avatar_url` + `authorStatus`, không nạp `interests` JSONB/bio/coverUrl), `CommentLikeRepository` (idempotent `ON CONFLICT DO NOTHING` & batch count/liked chống N+1) và `CommentDtos`.
  - **Luồng Ghi & Đọc Bình luận (`CommentService`, `CommentController`, đầy đủ OpenAPI annotations):**
    - `POST /api/v1/posts/{postId}/comments` (`USER` + `COMMENT:CREATE`): 100% Publish-First (`PUBLISHED`, lưu `body` nguyên bản gốc không `***` / không trim để đồng bộ `RateLimitFilter`), tạo `moderation_jobs (QUEUED)` + `audit_logs (COMMENT_CREATED)` cùng `@Transactional`; validate `body` (`@NotBlank`, `<= 2000`), kiểm tra cây bình luận (`parent_id != id`, cùng `post_id`, `parent` đang `PUBLISHED`/`PUBLISHED_FLAGGED` & không `BLOCKED` 2 chiều, `depth = parent.depth + 1 <= 32`), hỗ trợ `Idempotency-Key` + `HashUtils.canonicalJsonSha256` khớp cả `post_id` & `request_hash` (`200 OK` + `Idempotency-Replayed: true` hoặc `409 IDEMPOTENCY_CONFLICT`, xử lý race condition unique index), kiểm tra RBAC bài viết/nhóm `PRIVATE` (`GROUP_POST:READ` + `APPROVED` qua `GroupPermissionGuard`)/nhóm `SUSPENDED` (`403`)/`BLOCKED` 2 chiều, và evict cache `postDetails` sau commit để đồng bộ `commentCount`.
    - `GET /api/v1/posts/{postId}/comments?page=1&size=50` (`Guest` / `USER` `COMMENT:READ`; `MODERATOR`/`ADMIN` → `403`): kiểm tra RBAC bài viết giống `GET /posts/{postId}`, truy vấn theo `idx_comments_post (post_id, created_at ASC, id ASC)`, chỉ trả bình luận `PUBLISHED`/`PUBLISHED_FLAGGED`, loại trừ tác giả bị `BLOCKED` 2 chiều, batch-load `likeCount`/`likedByMe` chống N+1, áp dụng `ProfanityMasker` chỉ ở tầng DTO (`body` che `***`, `rawBody` chỉ trả khi `canEdit == true`).
    - `PATCH /api/v1/comments/{commentId}` (`COMMENT:UPDATE`): chỉ tác giả, cấm sửa khi `HELD_FOR_REVIEW`/`HIDDEN`/`DELETED_BY_AUTHOR` (`409`), chặn khi nhóm `SUSPENDED` (`403`), giữ trạng thái `PUBLISHED`/`PUBLISHED_FLAGGED`, tăng `content_revision`, lưu `body` nguyên bản, tạo job mới + `audit_logs`.
    - `DELETE /api/v1/comments/{commentId}` (`COMMENT:DELETE`): tác giả xóa mềm sang `DELETED_BY_AUTHOR` (cấm xóa khi `HELD_FOR_REVIEW`/`HIDDEN` → `403`), hoặc Chủ nhóm có `GROUP_POST:DELETE_ANY` đặt `HIDDEN` + xóa `moderation_claims` + `audit_logs`, evict cache `postDetails`.
    - `POST` & `DELETE /api/v1/comments/{commentId}/like` (`COMMENT:UPDATE`): idempotent, kiểm tra đầy đủ RBAC bài viết/bình luận/nhóm `PRIVATE`/`SUSPENDED` và chặn 2 chiều `BLOCKED`.
  - **Endpoint Theo dõi Kiểm duyệt Cá nhân (`GET /api/v1/me/moderation-items` trong `moderation/`):**
    - Tạo `MyModerationDtos`, `MyModerationRepository` (`NamedParameterJdbcTemplate` truy vấn `UNION ALL` trên `posts` gồm bài nhóm, `comments` và `direct_messages` gồm `DIRECT` & `GROUP` của chính `currentUser`, sắp xếp `ORDER BY created_at DESC, entity_id DESC`), `MyModerationService` và `MyModerationController` (`USER` + `APPEAL:READ`, `Guest` → `401`, `MODERATOR`/`ADMIN` → `403`).
    - Lọc mặc định `('PUBLISHED_FLAGGED', 'HELD_FOR_REVIEW', 'HIDDEN')`, hỗ trợ lọc nhiều trạng thái `?visibilityStatus=` có validate enum `VisibilityStatus` (`400 VALIDATION_ERROR` nếu sai hoặc rỗng quanh dấu phẩy), tóm tắt `contentPreview` qua `ProfanityMasker` trước khi cắt `"..."` (`<= 200` ký tự; trả `"[Hình ảnh]"` cho bài/tin nhắn chỉ có ảnh, `"[Bài viết chia sẻ]"` cho bài chỉ chia sẻ), và tính `canAppeal` khớp ràng buộc `uq_appeals_entity_decision` và quy tắc ẩn theo nội quy nhóm.
  - **Bản vá gia cố hậu Review (`[B1]`, `[M1]`, `[M2]`, `[M3]`, `[M4]`):**
    - `[B1]` Khớp chính xác logic `canAppeal` với ràng buộc DB `uq_appeals_entity_decision` (`V2`) và quy tắc ẩn theo nội quy nhóm (`docs/02` Mục 4.4) tại `MyModerationRepository`/`MyModerationService` và `CommentRepository`/`CommentService`: đổi `has_open_appeal` → `has_blocking_appeal` (`status = 'OPEN'` hoặc trùng `(content_revision, appealed_decision_version)`), bổ sung `hidden_by_group_owner` (`GROUP_OWNER_POST_HIDDEN`/`GROUP_OWNER_COMMENT_HIDDEN` ở `decision_version` hiện tại), đồng thời đẩy kiểm tra `EXISTS` trên `media_files` của nhánh `POST` (cùng 2 kiểm tra `EXISTS` khác) lên `SELECT` ngoài sau `ORDER BY ... LIMIT :limit OFFSET :offset`.
    - `[M1]` Chặn existence oracle và rò rỉ trạng thái nhóm trong `CommentService`: `validateAndLoadParentComment` kiểm tra `parent` đang `PUBLISHED`/`PUBLISHED_FLAGGED`, `parentAuthor` `ACTIVE` và không `BLOCKED` 2 chiều trước khi so sánh `parent.getPostId() != postId`, và chỉ trả `400 VALIDATION_ERROR` khi bài viết chứa `parent` đọc được bởi `currentUser` (ngược lại trả `404 NOT_FOUND`); `deleteComment` kiểm tra `groupPermissionGuard.canDeleteAnyGroupPost(...)` trước khi kiểm tra `group.getStatus()`.
    - `[M2]` Đổi `rawParam.split(",")` sang `rawParam.split(",", -1)` trong `MyModerationService.parseVisibilityStatuses` để mọi chuỗi rỗng như `?visibilityStatus=,` và `?visibilityStatus=HIDDEN,` đều trả nhất quán `400 VALIDATION_ERROR`.
    - `[M3]` Truyền `postInteractable = isPubliclyVisibleStatus(snapshot.visibilityStatus())` vào `CommentService.assembleCommentResponses` để tính `canEdit = isAuthor && postInteractable && isPubliclyVisibleStatus(row.getVisibilityStatus())`, đồng nhất `canEdit`/`rawBody` với `PATCH` khi bài viết gốc đang `HELD_FOR_REVIEW`/`HIDDEN`.
  - **Kiểm thử tích hợp toàn diện (`CommentIntegrationTest` — 9 test tích hợp trên PostgreSQL 16, bổ sung `[M4]`):**
    - Phủ Publish-First, cây đa cấp đến biên `depth = 32` và chặn `depth > 32`, validation, đồng bộ `commentCount` + evict `postDetails`, `Idempotency-Key` replay/conflict/khác `postId` + tương thích `RateLimitFilter`, `PATCH`/`DELETE` & `GROUP_POST:DELETE_ANY` + xóa `moderation_claims`, RBAC đọc/ghi (`PRIVATE`/`SUSPENDED`/`BLOCKED` 2 chiều/`ProfanityMasker`/Strict Role Separation), Like/Unlike idempotent, và `GET /api/v1/me/moderation-items` đủ 3 loại + lọc + phân trang + `canAppeal`.
    - Bổ sung độ phủ `[M4]`: `appeals` `RESOLVED/REJECTED` cùng `(content_revision, decision_version)` (`canAppeal = false`), `appeals` cũ `RESOLVED/UPHELD` ở `v1` rồi bị ẩn lại ở `v2` (`canAppeal = true`), bài viết/bình luận bị Chủ nhóm ẩn (`canAppeal = false`), lọc nhiều trạng thái & tham số lỗi dấu phẩy (`400`), preview bài chỉ có ảnh / chỉ chia sẻ / chuỗi `> 200` ký tự che `***` trước khi cắt `"..."`, phản hồi vào `parentId` `HIDDEN`/`HELD_FOR_REVIEW`/`DELETED_BY_AUTHOR`/`BLOCKED`/`SUSPENDED`, chặn existence oracle `parentId` nhóm `PRIVATE` hoặc bài khác (`404`), người ngoài `DELETE` bình luận nhóm `PRIVATE` `SUSPENDED` (`403` thông báo chung), `canEdit = false` & `rawBody = null` khi chủ bài viết xem bình luận trên bài `HELD_FOR_REVIEW`/`HIDDEN`, `PATCH` từ thô tục nặng (DB nguyên bản, DTO che `***`, `rawBody` nguyên bản) & validation biên (`""`, `"   "`, `> 2000`), và tác giả tự `DELETE` bình luận `PUBLISHED_FLAGGED` đang có `moderation_claims`.
- **Tệp thay đổi chính:**
  - `backend/src/main/java/com/vikids/social/comment/{entity/CommentEntity,entity/CommentLikeEntity,entity/CommentLikeId,repository/CommentRepository,repository/CommentLikeRepository,dto/CommentDtos,service/CommentService,controller/CommentController}.java`
  - `backend/src/main/java/com/vikids/social/moderation/{dto/MyModerationDtos,repository/MyModerationRepository,service/MyModerationService,controller/MyModerationController}.java`
  - `backend/src/test/java/com/vikids/social/comment/CommentIntegrationTest.java`
  - `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `.\mvnw.cmd clean test` tại `backend/` (PostgreSQL 16.16 Docker): **`Tests run: 81, Failures: 0, Errors: 0, Skipped: 0 — BUILD SUCCESS`** (`AuthIntegrationTest`: 11, `NonDevProfileSecurityIntegrationTest`: 1, `RbacStrictSeparationIntegrationTest`: 10, `CommentIntegrationTest`: 9, `ProfanityMaskerTest`: 5, `ImageCompressionServiceTest`: 13, `MediaIntegrationTest`: 10, `MediaServiceTest`: 3, `OrphanMediaCleanupJobTest`: 3, `PostIntegrationTest`: 14, `ViKidsApplicationTests`: 2).
- **Bước tiếp theo:**
  - `P2-09` (`BE`): Triển khai `FriendshipController`/`Service` (kết bạn, chấp nhận, từ chối/hủy kết bạn, chặn/bỏ chặn 2 chiều `BLOCKED` dùng khóa tổ hợp `FriendshipId (user_low_id, user_high_id)` chuẩn hóa `min/max` & evict cache 2 phía).

### [2026-12-29 17:15] — `P2-07` (`BE`) — Upload & Phục vụ Ảnh An toàn (Xóa EXIF/GPS 100%, Nén <= 5MB, RBAC 4 nhánh, ETag & Dọn ảnh mồ côi)
- **Phạm vi / Tầng:** `BE` / `DOC`
- **Đã hoàn thành:**
  - **Cấu hình & tổ chức Hybrid package `media/` (`>= 8` file):**
    - Bổ sung `net.coobird:thumbnailator:0.4.20` và `org.sejda.imageio:webp-imageio:0.1.6` (đọc/ghi `image/webp` cho `ImageIO`) vào `backend/pom.xml`; cấu hình `spring.servlet.multipart.max-file-size=20MB`, `max-request-size=22MB` và nhóm `vikids.media.*` trong `application.yml` / `ViKidsProperties.java`; tạo `config/AsyncSchedulingConfig.java` (`@EnableScheduling` tách riêng khỏi `ViKidsApplication`).
    - Tách `media/` theo chuẩn Hybrid (`controller/`, `dto/`, `entity/`, `repository/`, `service/`), bổ sung `HashUtils.sha256Hex(byte[])` và xử lý `MissingServletRequestPartException`/`MultipartException` (`400 VALIDATION_ERROR`) tại `GlobalExceptionHandler`.
  - **Xử lý ảnh & lưu trữ cục bộ (`ImageCompressionService`, `MediaStorageService`, `LocalMediaStorageService`, `OrphanMediaCleanupJob`):**
    - `ImageCompressionService`: kiểm tra file rỗng / vượt trần DoS `20MB` (`413 PAYLOAD_TOO_LARGE`), xác thực magic bytes thực tế (`image/jpeg`, `image/png`, `image/webp`), chặn Image Bomb qua `ImageReader` trước khi decode pixel, **luôn chuẩn hóa hướng EXIF orientation và re-encode xóa sạch 100% EXIF/GPS/metadata cho mọi ảnh (kể cả `<= 5MB`)**, tự động nén/resize giữ tỷ lệ xuống `<= 5MB` khi vượt ngưỡng rồi tính `sha256_checksum` trên tệp cuối.
    - `MediaStorageService` / `LocalMediaStorageService`: lưu theo `<uuid>.<ext>` (ghi tạm + atomic move), chống Path Traversal (`resolved.startsWith(rootDir)`), hỗ trợ dọn tệp bù tự động khi transaction DB rollback.
    - `OrphanMediaCleanupJob` (`@Scheduled` hằng ngày): tận dụng partial index `idx_media_files_orphan_created_at` kèm `NOT EXISTS` trên `direct_messages`, xóa DB có điều kiện chống TOCTOU theo lô `200` rồi mới xóa tệp vật lý sau commit.
  - **API Upload & Phục vụ ảnh (`MediaService`, `MediaController`, `MediaDtos`):**
    - `POST /api/v1/media/upload` (`USER` + `MEDIA:CREATE`): trả `201 Created` gồm `id`, `mediaType`, `mimeType`, `fileSizeBytes`, `url`, `createdAt`.
    - `GET /api/v1/media/{mediaId}` (`Guest` / `USER` `MEDIA:READ` / `MODERATOR` `MEDIA_EVIDENCE:READ`; `ADMIN` → `403`): kiểm tra **100% RBAC 4 nhánh TRƯỚC khi đánh giá `If-None-Match` (`304`)** (ảnh chưa gắn chỉ cho `uploader_id`; nhánh `posts` khóa `HELD_FOR_REVIEW`/`HIDDEN` trả `403` cho tác giả / `404` cho người ngoài, kiểm tra nhóm `PRIVATE` qua `GroupPermissionGuard`, nhóm `SUSPENDED` & chặn 2 chiều `BLOCKED`; nhánh `direct_messages` `DIRECT`/`GROUP` kiểm tra `conversation_participants` & `BLOCKED`; nhánh `MODERATOR` chỉ tải khi `review_status != NOT_REQUIRED`), trả `ETag` dạng mã băm mờ (opaque hash), `X-Content-Type-Options: nosniff`, `Cache-Control: private, must-revalidate` và `Content-Type` trong whitelist ảnh.
  - **Bản vá gia cố sau Review (`MediaService`, `LocalMediaStorageService`, `OrphanMediaCleanupJob`, `ImageCompressionService`):**
    - Tách xử lý ảnh & ghi đĩa hoàn toàn khỏi DB transaction trong `MediaService.upload` (bỏ `@Transactional`, dùng `TransactionTemplate` chỉ bọc `mediaFileRepository.saveAndFlush(entity)` để không giữ kết nối HikariCP khi giải mã/nén ảnh 20MB và ghi đĩa; xóa tệp vật lý bù ngay trong `catch` nếu lưu DB lỗi/rollback).
    - Siết bảo vệ Path Traversal / Symlink tại `LocalMediaStorageService`: lưu `realRootDir = rootDir.toRealPath()`, bắt `InvalidPathException` → `BadRequestException` trong `resolveSafePath(...)`, kiểm tra `!Files.isSymbolicLink(resolved)` + `LinkOption.NOFOLLOW_LINKS` và xác minh `resolved.toRealPath().startsWith(realRootDir)` tại cả `loadAsResource(...)` và `deleteIfExists(...)`.
    - Chống rollback cả batch `200` khi đụng race FK ở `OrphanMediaCleanupJob`: đưa truy vấn chọn ứng viên vào trong transaction từng lô kèm `FOR UPDATE OF mf SKIP LOCKED` (`MediaFileRepository.findOrphanMediaBefore`) và `DELETE` có điều kiện chống TOCTOU, sau commit mới xóa tệp vật lý từng cái trong `try/catch`.
    - Bỏ lượt encode PNG thừa tại `ImageCompressionService.compressToFit(...)`: chỉ thử `encodeClean(..., PNG, 0.90f)` khi `working != source` (ảnh PNG thực sự đã được resize nhỏ hơn `2048px`), nếu chưa resize thì chuyển thẳng sang `JPEG`.
  - **Kiểm thử toàn diện (29 test mới riêng cho cụm `media/`):**
    - `ImageCompressionServiceTest` (13 unit test): JPEG EXIF Orientation/GPS, PNG `tEXt`, WebP thường, WebP `VP8X` + chunk `EXIF`/GPS, WebP kênh trong suốt (`TYPE_INT_ARGB`), file giả mạo magic bytes, vượt trần `20MB`, Image Bomb PNG & JPEG header (`SOF0`), ảnh JPEG/PNG bị cắt cụt/hỏng, nén ảnh > `5MB`, và `LocalMediaStorageService` (lưu/đọc/xóa, chặn `../`, ký tự `\0` → `BadRequestException`, chặn symlink / directory junction trỏ ra ngoài `rootDir`).
    - `MediaServiceTest` (3 unit test): xác minh xóa tệp vật lý bù khi `saveAndFlush` lỗi hoặc `commit` rollback, và xác minh thứ tự `InOrder` xử lý ảnh + ghi đĩa hoàn tất trước khi mở DB transaction.
    - `OrphanMediaCleanupJobTest` (3 unit test): xác minh dọn ảnh mồ côi theo lô, bỏ qua xóa đĩa khi gặp race TOCTOU và chịu lỗi I/O đơn lẻ.
    - `MediaIntegrationTest` (10 integration test trên PostgreSQL 16 với thư mục tạm tự dọn sạch): upload JPEG/PNG/WebP + RBAC upload, nén > `5MB` / magic bytes / `413`, ảnh mồ côi chưa gắn, RBAC bài viết (`PUBLIC`/`PRIVATE`/`SUSPENDED`/`BLOCKED`/`HELD_FOR_REVIEW`/`HIDDEN`), `MODERATOR` tải bằng chứng bài `QUEUED` trong nhóm `PRIVATE` & `SUSPENDED` (`ADMIN` → `403`), RBAC ảnh DM `DIRECT`/`GROUP`, `If-None-Match` (`304` vs `403`/`404`) trên cả bài viết lẫn DM `GROUP` (sau khóa kiểm duyệt và sau khi rời nhóm chat), validate thiếu part `file` (`400`), tệp `0 byte` (`400`) và `RateLimitFilter` vượt ngưỡng upload (`429 TOO_MANY_REQUESTS` + `Retry-After`), cùng `OrphanMediaCleanupJob` trên DB thật.
- **Tệp thay đổi chính:**
  - `backend/pom.xml`, `backend/src/main/resources/application.yml`, `backend/.env.example`
  - `backend/src/main/java/com/vikids/social/config/{AsyncSchedulingConfig,ViKidsProperties}.java`
  - `backend/src/main/java/com/vikids/social/common/{HashUtils,GlobalExceptionHandler}.java`
  - `backend/src/main/java/com/vikids/social/media/{controller/MediaController,dto/MediaDtos,entity/MediaFileEntity,repository/MediaFileRepository,service/ImageCompressionService,service/MediaStorageService,service/LocalMediaStorageService,service/MediaService,service/OrphanMediaCleanupJob}.java`
  - `backend/src/test/java/com/vikids/social/media/{ImageCompressionServiceTest,MediaServiceTest,OrphanMediaCleanupJobTest,MediaIntegrationTest}.java`
  - `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `.\mvnw.cmd clean test` tại `backend/` (PostgreSQL 16 Docker): **`Tests run: 72, Failures: 0, Errors: 0, Skipped: 0 — BUILD SUCCESS`** (`AuthIntegrationTest`: 11, `NonDevProfileSecurityIntegrationTest`: 1, `RbacStrictSeparationIntegrationTest`: 10, `ProfanityMaskerTest`: 5, `ImageCompressionServiceTest`: 13, `MediaIntegrationTest`: 10, `MediaServiceTest`: 3, `OrphanMediaCleanupJobTest`: 3, `PostIntegrationTest`: 14, `ViKidsApplicationTests`: 2).
- **Bước tiếp theo:**
  - `P2-08` (`BE`): Triển khai Bình luận đa cấp (`depth <= 32`, Like bình luận, `Idempotency-Key`) & `GET /api/v1/me/moderation-items`.

### [2026-12-28 17:30] — `P2-06` (`BE`) — CRUD Bài viết 100% Publish-First, Feed, Share, Like, View Count, Cache & `ProfanityMasker`
- **Phạm vi / Tầng:** `BE` / `DOC`
- **Đã hoàn thành:**
  - **Dọn sạch package `domain/` cũ & dựng tầng dữ liệu dùng chung (`post/`, `group/`, `media/`, `audit/`, `moderation/`):**
    - Xóa hoàn toàn `domain/PostEntity.java` và chuyển sang `post/PostEntity.java` ánh xạ đầy đủ 18 cột sau `V1`–`V3` (mặc định Publish-First `PUBLISHED` / `NOT_REQUIRED`), kèm `PostLikeEntity`/`PostLikeId`, `PostRepository` (DTO Projection `LEFT JOIN users + profiles` chỉ nạp `id, username, display_name, avatar_url` + `authorStatus`, không nạp `profiles.interests` JSONB/bio/coverUrl), `PostLikeRepository`, `PostDtos`.
    - Bổ sung 10 enum trong `common/enums/` (`VisibilityStatus`, `RiskTier`, `EntityType`, `GroupPrivacy`, `GroupStatus`, `GroupMemberStatus`, `GroupRoleCode`, `ModerationJobStatus`, `ModerationJobOutcome`, `MediaType`).
    - Xây dựng phần nền `group/` dùng chung với `P2-14` (`GroupEntity`, `GroupRoleEntity`, `GroupRolePermissionEntity`/`GroupRolePermissionId`, `GroupMemberEntity`/`GroupMemberId`, 4 repositories, `GroupPermissionService` cache `groupRolePermissions` trên Spring Cache, và `GroupPermissionGuard` kiểm tra Lớp 3 fail-closed `403` cho `GROUP_POST:READ`, `GROUP_POST:CREATE`, `GROUP_POST:DELETE_ANY` — không hard-code `if (role == OWNER)`).
    - Tạo tầng truy vấn tối thiểu cho `media/` (`MediaFileEntity`, `MediaFileRepository`), `audit/` (`AuditLogEntity`, `AuditLogRepository`, `AuditService`), và `moderation/` (`ModerationJobEntity`, `ModerationClaimEntity`/`ModerationClaimId`, `ModerationJobRepository`, `ModerationClaimRepository`, di chuyển `AiModerationClient` vào `moderation/worker/`).
  - **Luồng ghi (Write Flows) & `Idempotency-Key` đồng bộ `RateLimitFilter`:**
    - Tách `HashUtils.canonicalJsonSha256(...)` dùng chung giữa `RateLimitFilter` và `PostService` để hash `request_hash` khớp 100% trên raw `JsonNode`.
    - `POST /api/v1/posts`: 100% Publish-First (lưu `body` nguyên bản gốc, tạo `moderation_jobs (QUEUED)` + `audit_logs` cùng `@Transactional`), validate `@Size` (`body <= 5000`, `mediaIds <= 4`, tối thiểu 1 trong 3 trường), kiểm tra sở hữu & single-use `mediaIds` (chưa gắn post/DM), `Idempotency-Key` (`200 OK + Idempotency-Replayed: true` / `409 IDEMPOTENCY_CONFLICT` / `400 VALIDATION_ERROR`), kiểm tra `groupId` (`ACTIVE` + `GROUP_POST:CREATE`) và `sharedPostId` (**cấm chia sẻ bài nhóm `PRIVATE` ra ngoài `403 FORBIDDEN`**).
    - `PATCH /api/v1/posts/{postId}`: chỉ tác giả, cấm sửa khi `HELD_FOR_REVIEW`/`HIDDEN`/`DELETED_BY_AUTHOR` (`409`), giữ `PUBLISHED`/`PUBLISHED_FLAGGED`, tăng `content_revision`, đẩy job mới + `audit_logs`, evict cache.
    - `DELETE /api/v1/posts/{postId}`: tác giả xóa mềm sang `DELETED_BY_AUTHOR` (cấm xóa khi `HELD_FOR_REVIEW`/`HIDDEN` → `403`); Chủ nhóm có `GROUP_POST:DELETE_ANY` ẩn bài vi phạm trong nhóm → `HIDDEN` + xóa `moderation_claims` + `audit_logs` + evict cache.
    - `POST`/`DELETE /api/v1/posts/{postId}/like`: idempotent, kiểm tra đầy đủ RBAC và evict cache `postDetails` sau commit.
  - **Luồng đọc (Read Flows), Lượt xem, Cache & `ProfanityMasker`:**
    - `GET /api/v1/feed` (`tab=all|friends`, `?q=` dùng GIN `pg_trgm`), `GET /api/v1/posts/{postId}`, `GET /api/v1/users/{username}/posts`, `POST /api/v1/posts/{postId}/view` (khử trùng nguyên tử 15 phút trên `postViewDedup` theo `userId`/IP, ghi chú hook `TODO(P3-05)` nối `PriorityScoreService`), kèm đầy đủ OpenAPI `@Tag`/`@Operation`/`@Schema`/`@ExampleObject`.
    - Bổ sung 4 vùng cache (`postDetails`, `friendIds`, `blockedUserIds`, `groupRolePermissions`) tại `CacheConfig` và `PostCacheService` (`@Cacheable` với `unless = "!#result.cacheablePublic()"` — tuyệt đối không cache bài nhóm `PRIVATE`, nhóm `SUSPENDED` hay bài chưa công khai).
    - Xây dựng `common/ProfanityMasker.java` kèm cờ `vikids.profanity-mask.enabled: true` (danh sách thu hẹp 29 từ/cụm tục tĩu nặng tuyệt đối, chuẩn hóa Unicode NFC trước khi match regex với word boundary tiếng Việt có dấu, không đưa từ đa nghĩa như *chó, điên, chết, ngu...*): che `***` chỉ ở tầng DTO `USER`/`GUEST`, giữ nguyên bản gốc trong DB và trả `rawBody` chỉ khi `canEdit == true`.
  - **Bản vá sau Code Review độc lập (`[B1]`, `[B2]`, Major Cache/TOCTOU/N+1/Oracle & Unicode NFC):**
    - Vá `[B1]` tại `PostService.deletePost`: tăng `decision_version` ở cả 2 nhánh (tác giả xóa mềm `DELETED_BY_AUTHOR` & chủ nhóm ẩn bài `GROUP_POST:DELETE_ANY` → `HIDDEN`) để chống `ModerationWorker` ghi đè hồi sinh bài (`RULE-A03`); đồng bộ chặn nhóm không `ACTIVE` (`SUSPENDED`/`ARCHIVED`) ở nhánh tác giả; chuyển `review_status` (`QUEUED`/`UNDER_REVIEW` → `RESOLVED`) trước khi xóa `moderation_claims`; từ chối `409 CONFLICT` khi chủ nhóm ẩn bài đã `HIDDEN` (bảo vệ claim của ca `APPEALED` và tránh ghi `audit_logs` giả).
    - Vá `[B2]` chống rò rỉ RBAC nhóm `PRIVATE` cho cựu thành viên (`RULE-S01`, `RULE-S02`): bổ sung `groupPermissionGuard.requireCanCreateGroupPost(...)` trong `PostService.updatePost`, và bổ sung điều kiện lọc thành viên `APPROVED` của nhóm `PRIVATE` trong `PostRepository.findSelfProfilePosts` (cả `value` và `countQuery`).
    - Vá nhóm Major: evict cache `postDetails` cho `sharedPostId` khi tạo và xóa bài chia sẻ (cả 2 nhánh `deletePost`); khóa hàng `ORDER BY id FOR UPDATE` (`MediaFileRepository.findAllByIdInOrderByIdForUpdate`) kết hợp `UPDATE` có điều kiện single-use (`attachToPostIfAvailable`) chống TOCTOU cho `mediaIds` (`RULE-S05`); loại bỏ nguy cơ `N+1` trong `assemblePostResponses` bằng batch query `GroupMemberRepository.findByIdGroupIdInAndIdUserIdAndStatus` + `GroupPermissionGuard.findGroupIdsWithApprovedPermission` tính sẵn `viewableSharedPostIds` 1 lần (`RULE-P01`); vá Existence Oracle (`404` cho bài gốc `HELD_FOR_REVIEW`/`HIDDEN`/`SUSPENDED`/`BLOCKED`/nhóm không `ACTIVE` với người khác, giữ `403` cho nhóm `PRIVATE` `ACTIVE` và tác giả tự chia sẻ bài không công khai) tại `validateSharedPost`; chuẩn hóa Unicode NFC trong `ProfanityMasker` (không lọt tiếng Việt tổ hợp NFD từ macOS/iOS) và chỉnh comment đúng `29` từ.
  - **Kiểm thử toàn diện:** Viết `ProfanityMaskerTest` (5 unit test, gồm Unicode NFD + word boundary) và `PostIntegrationTest` (14 integration test trên PostgreSQL 16 phủ Publish-First, validation, media ownership/single-use & concurrent TOCTOU, Idempotency + RateLimitFilter, PATCH/DELETE/Group Owner + claims + `[B1]`/`[B2]`, Share/Like RBAC/Existence Oracle/evict cache `sharedPostId`/redacted `sharedPost` khi `BLOCKED` hoặc nhóm đổi `PUBLIC → PRIVATE`, Feed/Post Detail/User Posts + Strict Role Separation, View dedup, và `ProfanityMasker` trên Detail/Feed/`sharedPost`).
- **Tệp thay đổi chính:**
  - `backend/src/main/java/com/vikids/social/post/{PostEntity,PostLikeId,PostLikeEntity,PostRepository,PostLikeRepository,PostDtos,PostCacheService,PostService,PostController}.java`
  - `backend/src/main/java/com/vikids/social/group/{entity/*,repository/*,service/GroupPermissionService,security/GroupPermissionGuard}.java`
  - `backend/src/main/java/com/vikids/social/media/{MediaFileEntity,MediaFileRepository}.java`
  - `backend/src/main/java/com/vikids/social/audit/{AuditLogEntity,AuditLogRepository,AuditService}.java`
  - `backend/src/main/java/com/vikids/social/moderation/{entity/*,repository/*,worker/AiModerationClient}.java`
  - `backend/src/main/java/com/vikids/social/common/{ProfanityMasker,HashUtils,enums/*}.java`
  - `backend/src/main/java/com/vikids/social/config/{CacheConfig,ViKidsProperties,RateLimitFilter}.java`, `backend/src/main/resources/application.yml`
  - `backend/src/test/java/com/vikids/social/{common/ProfanityMaskerTest,post/PostIntegrationTest,auth/AuthIntegrationTest,auth/RbacStrictSeparationIntegrationTest}.java`
  - Xóa `backend/src/main/java/com/vikids/social/domain/PostEntity.java` (xóa sạch package `domain/`)
  - `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `.\mvnw.cmd clean test` (PostgreSQL 16.16 Docker): **BUILD SUCCESS — `43/43` tests passed (`0` failures, `0` errors, `0` skipped)**: `AuthIntegrationTest` (11), `NonDevProfileSecurityIntegrationTest` (1), `RbacStrictSeparationIntegrationTest` (10), `ProfanityMaskerTest` (5), `PostIntegrationTest` (14), `ViKidsApplicationTests` (2).
  - Xác minh Flyway 3 migration (`V1`–`V3` giữ nguyên bất biến) và Hibernate `ddl-auto=validate` thành công với toàn bộ 15 JPA Repository.
- **Bước tiếp theo:**
  - Triển khai **`P2-07`** (Upload & phục vụ Ảnh: `POST /api/v1/media/upload`, `GET /api/v1/media/{mediaId}`, `ImageCompressionService` xóa sạch 100% EXIF/GPS & nén 20MB → ≤ 5MB, `MediaStorageService`, RBAC khóa chặt `HELD_FOR_REVIEW`/`HIDDEN`, `OrphanMediaCleanupJob`).

### [2026-12-28 16:40] — `OPS` / `BE` / `AI` / `DOC` — Tích hợp Swagger / OpenAPI 3 (fail-closed ngoài `local`/`dev`) & Đồng bộ toàn bộ tài liệu
- **Phạm vi / Tầng:** `BE` / `AI` / `DOC`
- **Đã hoàn thành:**
  - **Tích hợp Springdoc OpenAPI 3 / Swagger UI cho Backend (`backend/`):**
    - Bổ sung dependency `org.springdoc:springdoc-openapi-starter-webmvc-ui:2.8.6` (`backend/pom.xml`, tương thích Spring Boot 3.4.5).
    - Tạo `OpenApiConfig.java` gắn `@Profile({"local", "dev"})`, khai báo `SecurityScheme` tên `bearerAuth` (`HTTP` / `bearer` / `JWT`).
    - Áp dụng bảo mật fail-closed theo profile: tắt mặc định trong `application.yml` (`springdoc.api-docs.enabled: false`, `springdoc.swagger-ui.enabled: false`), bật Swagger UI trong `application-local.yml` (`/swagger-ui.html`, `persist-authorization: true`, `tags-sorter: alpha`, `operations-sorter: method`), và chỉ `permitAll()` cho `GET /v3/api-docs`, `/v3/api-docs/**`, `/swagger-ui/**`, `/swagger-ui.html` ở nhánh `local`/`dev` trong `SecurityConfig.java` (ngoài `local`/`dev` trả `401 UNAUTHORIZED`).
    - Gắn đầy đủ OpenAPI annotations (`@Tag`, `@Operation`, `@SecurityRequirements`, `@ExampleObject`/`@Schema`) trên các Controller hiện có (`AuthController`, `UserController`, `HealthController`, `ModerationPreviewController`) và bổ sung kiểm thử trong `ViKidsApplicationTests` & `NonDevProfileSecurityIntegrationTest`.
  - **Nâng cấp Swagger UI (`/docs`) cho AI Service (`ai-service/`):**
    - Cập nhật `ai-service/app/main.py` sử dụng `HTTPBearer(auto_error=False)` trong `verify_internal_token` (giữ nguyên so sánh constant-time `hmac.compare_digest` và trả `401`) để hiển thị nút **Authorize** trên `http://localhost:8000/docs`.
  - **Đồng bộ hóa toàn bộ bộ tài liệu dự án:**
    - Cập nhật quy tắc bảo mật fail-closed, quy chuẩn annotation Controller/AI Service và tiêu chí DoD tại `AGENTS.md` và `docs/05-project-rules.md` (`RULE-S04`, Mục 4, Mục 6.4).
    - Bổ sung Mục `1.3` hướng dẫn Swagger UI / Authorize / fail-closed tại `docs/04-api-contracts.md`, thêm `OpenApiConfig.java` vào cây thư mục & hướng dẫn đặt file tại `docs/06-project-structure.md`, cập nhật lệnh chạy profile `local` & danh sách URL Swagger UI tại `README.md`, và thêm lưu ý OpenAPI annotations tại `docs/07-implementation-tasks.md`.
- **Tệp thay đổi chính:**
  - `backend/pom.xml`, `backend/src/main/resources/{application.yml,application-local.yml}`
  - `backend/src/main/java/com/vikids/social/config/{OpenApiConfig,SecurityConfig}.java`
  - `backend/src/main/java/com/vikids/social/auth/controller/AuthController.java`
  - `backend/src/main/java/com/vikids/social/user/UserController.java`
  - `backend/src/main/java/com/vikids/social/health/HealthController.java`
  - `backend/src/main/java/com/vikids/social/moderation/ModerationPreviewController.java`
  - `backend/src/test/java/com/vikids/social/{ViKidsApplicationTests,auth/NonDevProfileSecurityIntegrationTest}.java`
  - `ai-service/app/main.py`
  - `AGENTS.md`, `README.md`, `docs/{04-api-contracts,05-project-rules,06-project-structure,07-implementation-tasks,08-progress-log}.md`
- **Kết quả kiểm thử / xác minh:**
  - `backend`: `.\mvnw.cmd test` — **BUILD SUCCESS (`24/24` tests passed)**, gồm xác minh Swagger/OpenAPI hoạt động ở `local` và fail-closed `401 UNAUTHORIZED` ngoài `local`/`dev`.
  - `ai-service`: Đã xác minh `app.openapi()` sinh schema `HTTPBearer` hợp lệ và `verify_internal_token` giữ nguyên `hmac.compare_digest` + trả `401` khi thiếu/sai token.
  - Tài liệu: Kiểm tra chéo 100% khớp giữa `AGENTS.md`, `docs/04..08`, `README.md` và mã nguồn thực tế (`OpenApiConfig.java`, `SecurityConfig.java`, `pom.xml`, `application*.yml`, `ai-service/app/main.py`).
- **Bước tiếp theo:**
  - Triển khai **`P2-06`** (CRUD Bài viết Publish-First, Feed, Share, Like, ghi nhận lượt xem, `ProfanityMasker` & di chuyển `domain/PostEntity.java` sang `post/PostEntity.java`, kèm đầy đủ OpenAPI annotations trên `PostController`).

### [2026-12-28 15:48] — `P2-05` (`BE`) — RBAC tách biệt tuyệt đối (Strict Role Separation), chặn `SUSPENDED` fail-closed & `DevDataSeeder` 5 tài khoản mẫu
- **Phạm vi / Tầng:** `BE` / `DOC`
- **Đã hoàn thành:**
  - **Phân tuyến URL-level fail-closed & Method-level Guard (`SecurityConfig`, `PermissionGuard`, `UserController`):**
    - Cấu hình đầy đủ ma trận RBAC tách biệt tuyệt đối (không kế thừa) theo đồng thời `ROLE_<CODE>` và `PERM_<FUNCTION>:<COMMAND>` từ bảng `permissions`: chỉ dùng chung cụm `AUTH` (`/api/v1/auth/logout`, `/password`, `/me`) & SSE (`/api/v1/events/ticket`, `/events/stream`); `USER` độc quyền toàn bộ phân hệ MXH (`/users/**`, `/feed/**`, `/posts/**`, `/comments/**`, `/media/upload`, `/me/**`, `/friends/**`, `/conversations/**`, `/groups/**`, `/reports/**`, `/appeals/**`, giữ đúng nhóm đọc công khai cho `Guest` nhưng chặn `MODERATOR`/`ADMIN` ngay `403 FORBIDDEN`; riêng `GET /api/v1/media/{mediaId}` cho `Guest` / `USER` (`MEDIA:READ`) / `MODERATOR` (`MEDIA_EVIDENCE:READ`) và chặn `ADMIN` `403 FORBIDDEN`); `MODERATOR` độc quyền `/api/v1/moderation/**` (giữ ngoại lệ `POST /api/v1/moderation/preview` chỉ khi active profile là `local`/`dev`, các profile khác tự rơi vào rule `/moderation/**`); `ADMIN` độc quyền `/api/v1/admin/**` & `/actuator/metrics/**`.
    - Bổ sung `hasRoleAndPermission`, `isGuestOrHasRoleAndPermission`, `isGuestOrCanReadMedia` trên `PermissionGuard` và đồng bộ `@PreAuthorize` trên `UserController`.
  - **Ràng buộc 1 vai trò hiệu lực & chặn tài khoản `SUSPENDED` (`RbacPermissionService`, `AuthService`, `JwtAuthenticationFilter`, `UserService`, `UserRepository`):**
    - Siết `resolveSingleEffectiveRole` fail-closed khi tài khoản có `0` hoặc `> 1` bản ghi trong `user_roles`; bổ sung `replaceEffectiveRole(...)` nguyên tử (kiểm tra tồn tại `users` trả `ResourceNotFoundException` trước khi ghi → xóa cũ → ghi 1 dòng mới → chỉ evict cache & thu hồi JWT cũ trong `afterCommit()` khi có transaction để tránh thu hồi nhầm khi rollback).
    - Tại `JwtAuthenticationFilter`: fail-closed trả ngay `401 UNAUTHORIZED` (`{ "error", "message", "timestamp" }`) và ngắt chuỗi cho mọi request có `Authorization: Bearer ...` (ngoài nhóm bootstrap công khai) khi JWT không hợp lệ, đã bị blacklist/thu hồi, tài khoản `SUSPENDED` hoặc lệch/lỗi vai trò (tuyệt đối không hạ cấp âm thầm xuống `Guest` trên endpoint đọc công khai).
  - **Triển khai `DevDataSeeder` (`@Profile({"local", "dev"})`, idempotent):**
    - Tự động seed nguyên tử đủ 3 bảng `users` (BCrypt), `profiles` (preset hợp lệ từ `ProfilePresets`) và `user_roles` (đúng 1 vai trò) cho **5 tài khoản mẫu dev** (chạy lặp lại không lỗi, không tạo trùng, không ghi đè dữ liệu đã sửa, tự bù bản ghi thiếu và evict cache `userProfiles` khi khôi phục `profiles` bị thiếu):
      - `admin` (`admin@vikids.local` / `Admin123!`) — vai trò `ADMIN`
      - `mod1` (`mod1@vikids.local` / `Mod12345!`) — vai trò `MODERATOR`
      - `mod2` (`mod2@vikids.local` / `Mod12345!`) — vai trò `MODERATOR` *(phục vụ demo 2 kiểm duyệt viên trực đồng thời ở Chặng 5)*
      - `user1` (`user1@vikids.local` / `User1234!`) — vai trò `USER`
      - `user2` (`user2@vikids.local` / `User1234!`) — vai trò `USER`
  - **Bản vá sau Code Review độc lập (`[B1]`, `[M1]`, `[G1]`, `[M2]`):**
    - Vá `[B1]` tại `JwtAuthenticationFilter`: chặn `401 UNAUTHORIZED` trực tiếp cho JWT sai/hỏng/blacklisted/revoked thay vì cho đi tiếp `filterChain.doFilter(...)`.
    - Vá `[M1]` tại `RbacPermissionService.replaceEffectiveRole`: kiểm tra tồn tại `userId` (`ResourceNotFoundException`) trước khi `deleteByIdUserId`/`save` và hoãn evict cache + thu hồi JWT vào `afterCommit()` khi có transaction đang hoạt động.
    - Vá `[G1]` tại `DevDataSeeder.seedSingleAccount`: evict thêm cache `userProfiles` theo `username.toLowerCase(Locale.ROOT)` ở nhánh tự khôi phục `profiles` bị thiếu.
    - Vá `[M2]` bổ sung test tích hợp phủ JWT thu hồi/hỏng/`SUSPENDED` + revoked trên endpoint đọc công khai (`/users/user1`, `/feed`, `/media/{id}`), `MODERATOR`/`ADMIN` bị `SUSPENDED` trên `/moderation/queue`, `/admin/users`, `/actuator/metrics`, `replaceEffectiveRole` với `userId` không tồn tại & rollback, và `MODERATOR` gọi `POST /api/v1/moderation/preview` trả `404 NOT_FOUND` ngoài `local`/`dev`.
  - **Bộ kiểm thử tích hợp toàn diện:** Viết `RbacStrictSeparationIntegrationTest` (10 test phủ ma trận gọi chéo 4 vai trò, thu hồi quyền động trong `permissions` + evict cache, `SUSPENDED` cho cả 3 vai trò tại login & JWT filter, JWT thu hồi/hỏng fail-closed `401` trên endpoint đọc công khai, ràng buộc 1 vai trò hiệu lực & rollback/not-found, `DevDataSeeder` 5 tài khoản, idempotent & evict `userProfiles`) và `NonDevProfileSecurityIntegrationTest` (xác minh ở profile ngoài `local`/`dev` không nạp `DevDataSeeder`/`ModerationPreviewController`, chặn Guest `401`, USER/ADMIN `403`, và MODERATOR `404` trên `/api/v1/moderation/preview`).
- **Tệp thay đổi chính:**
  - `backend/src/main/java/com/vikids/social/config/{SecurityConfig,DevDataSeeder}.java`
  - `backend/src/main/java/com/vikids/social/auth/security/{JwtAuthenticationFilter,PermissionGuard}.java`
  - `backend/src/main/java/com/vikids/social/auth/service/{AuthService,RbacPermissionService}.java`
  - `backend/src/main/java/com/vikids/social/user/{UserController,UserService,UserRepository}.java`
  - `backend/src/test/java/com/vikids/social/auth/{RbacStrictSeparationIntegrationTest,NonDevProfileSecurityIntegrationTest}.java`
  - `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `.\mvnw.cmd clean test` (trên PostgreSQL 16.16 Docker): **BUILD SUCCESS** (`Tests run: 23, Failures: 0, Errors: 0, Skipped: 0` — gồm `AuthIntegrationTest` 11, `RbacStrictSeparationIntegrationTest` 10, `NonDevProfileSecurityIntegrationTest` 1, `ViKidsApplicationTests` 1).
- **Bước tiếp theo:**
  - Triển khai **`P2-06`** (CRUD Bài viết Publish-First, Feed, Share, Like, ghi nhận lượt xem, `ProfanityMasker` & di chuyển `domain/PostEntity.java` sang `post/PostEntity.java`).

### [2026-12-28 11:27] — `OPS` *(Khởi tạo sớm CI từ `P8-04`)* — Thiết lập GitHub Actions CI, ViKids Guardrails, Dependabot & khung Pytest AI Service
- **Phạm vi / Tầng:** `OPS` / `AI` / `DOC`
- **Đã hoàn thành:**
  - Thiết lập workflow **ViKids CI** (`.github/workflows/ci.yml`) kích hoạt trên `pull_request`/`push` vào `dev`, `main` và `workflow_dispatch`:
    - Dùng `dorny/paths-filter` nhận diện tầng thay đổi (`backend/`, `frontend/`, `ai-service/`, `mobile/`) kèm job gác cổng **`ci-gate`** (`CI Gate`) phục vụ Branch Protection mà không treo trạng thái khi job bị skip.
    - Bổ sung job **`guardrails`** kiểm tra tự động: chặn track file `.env`/private key/checkpoint model/uploads, kiểm tra ranh giới 3 tầng (chặn `AI_SERVICE_TOKEN` hoặc `:8000`/`:5432` trong `NEXT_PUBLIC_*`/`EXPO_PUBLIC_*`) và bảo vệ tính bất biến của Flyway migration (`RULE-D02`) trên PR.
    - Bổ sung job **`pr-title`** kiểm tra tiêu đề PR theo chuẩn Conventional Commits (`docs/git-workflow.md`).
    - Cấu hình job **`backend`** (Java 21 Temurin + cache Maven + service `postgres:16-alpine` chạy `chmod +x mvnw && ./mvnw -B test` và upload Surefire report khi lỗi), **`frontend`** (Node 22 + `npm ci` + `npx tsc --noEmit` + `npm run build`), **`ai-service`** (Python 3.12 + `ruff check` + `python -m pytest -v` với cờ `ENABLE_OCR=false`, `ENABLE_VISUAL_SAFETY=false`) và nối sẵn job **`mobile`** (tự kích hoạt từ Chặng 7 khi có `mobile/package.json`).
  - Thiết lập `.github/dependabot.yml` tự động mở PR cập nhật phiên bản/bảo mật dependencies hàng tuần vào nhánh `dev` cho Maven (`/backend`), npm (`/frontend`), pip (`/ai-service`) và GitHub Actions với tiền tố `chore(deps):` / `chore(deps-dev):`.
  - Khởi tạo khung kiểm thử cho `ai-service`: `requirements-dev.txt` (`pytest`, `httpx`, `ruff`), `pyproject.toml` (`pythonpath = ["."]`, Ruff `line-length = 100`) và `tests/test_main.py` (`/health`, từ chối token sai/thiếu `401`, kiểm chứng `CLEAN`/`TOXIC` và `decision_authority == "advisory"`).
  - Bổ sung `*.tsbuildinfo` vào `.gitignore` và đồng bộ tài liệu (`docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/git-workflow.md`, `docs/08-progress-log.md`, `README.md`).
- **Tệp thay đổi chính:**
  - `.github/workflows/ci.yml`, `.github/dependabot.yml`, `.gitignore`
  - `ai-service/pyproject.toml`, `ai-service/requirements-dev.txt`, `ai-service/tests/test_main.py`
  - `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/git-workflow.md`, `docs/08-progress-log.md`, `README.md`
- **Kết quả kiểm thử / xác minh:**
  - Xác thực cú pháp YAML `.github/workflows/ci.yml` & `.github/dependabot.yml`: **PASS (`YAML_OK`)**.
  - Kiểm tra cục bộ các luật Guardrails (file cấm & ranh giới 3 tầng): **PASS (`0` vi phạm)**.
  - `frontend`: `npx tsc --noEmit` & `npm run build`: **PASS**.
  - `ai-service`: `py_compile`, độ dài dòng `<= 100` & smoke test logic `health()`/`moderate()`: **PASS (`AI_SMOKE_OK`)**.
- **Bước tiếp theo:**
  - Bật Branch Protection yêu cầu check **`CI Gate`** trên GitHub (nếu chưa bật), sau đó tiếp tục triển khai **`P2-05`** (`Strict Role Separation` toàn phân hệ & `DevDataSeeder`).

### [2026-12-26 19:48] — `P2-04` (`BE`) — Hoàn thiện sửa lỗi sau Code Review (Phiên 1/2 & 2/2): Bảo mật RateLimit, GIN `pg_trgm`, Partial Update, Lockout & MVC Exception Handlers
- **Phạm vi / Tầng:** `BE` / `DOC`
- **Đã hoàn thành:**
  - **Phiên 1/2 — Bảo mật & Đồng thời (`RateLimitFilter`, `SecurityConfig`):**
    - Chặn bypass Rate Limit **Lớp 1** qua `Idempotency-Key` (luôn đếm Lớp 1 trước, không miễn trừ); ở **Lớp 2** validate `Idempotency-Key <= 64` ký tự và chỉ miễn đếm khi `create_key` tồn tại và khớp cả `body`, `post_id` (với `COMMENT`) và `request_hash` (SHA-256 JSON chuẩn hóa).
    - Loại bỏ `readAllBytes()` không giới hạn ở `CachedBodyHttpServletRequest`; kiểm tra `Content-Length > 64KB` trước và đọc stream bằng vòng lặp có trần cứng `64KB + 1` bytes, trả `413 PAYLOAD_TOO_LARGE` đúng chuẩn JSON `{ "error", "message", "timestamp" }`.
    - Đặt `RateLimitFilter` chạy sau `AuthorizationFilter` trong `SecurityConfig`; chỉ áp dụng nhánh `ip:` cho endpoint public (`login`/`register`), bỏ qua `RateLimitFilter` khi chưa đăng nhập hoặc khác vai trò `USER` để fail-closed `401`/`403`; đảo Lớp 1 chạy trước khi đọc body và ghi nhận Lớp 2.
    - Thêm rule Rate Limit `CONVERSATION_CREATE` cho `POST /api/v1/conversations` (`10/10p`, `<24h`: `5/10p`) và thay `synchronized (key.intern())` bằng cập nhật nguyên tử `ConcurrentMap.compute(...)` trên native cache của Caffeine.
  - **Phiên 2/2 — Tối ưu Truy vấn, Validation, RBAC & Ngoại lệ (`user/`, `auth/`, `common/`):**
    - Tách 2 phương thức tìm kiếm trong `UserRepository` (`searchActiveUsersWithoutQuery` & `searchActiveUsersByPattern` dùng CTE `UNION` theo `user_id`, bỏ `COALESCE`) để PostgreSQL Planner dùng được đồng thời 2 GIN index `idx_users_username_trgm` và `idx_profiles_display_name_trgm`, giữ nguyên DTO Projection 4 cột không nạp `interests` JSONB.
    - Sửa `parseNullableString` trong `UserService`: chỉ trả `null` khi gửi `null`, từ chối chuỗi rỗng/toàn khoảng trắng (`400 VALIDATION_ERROR`) và xóa dead code; thay kiểm tra hard-code role ở `getPublicProfile` bằng `permissionGuard.hasPermission("PROFILE", "READ")`.
    - Gỡ 4 từ không dấu dễ chặn oan tiếng Việt (`lon`, `cac`, `buoi`, `deo`) khỏi `ProfilePresets.FORBIDDEN_TERMS`.
    - Cập nhật nguyên tử `AuthService.recordLoginFailure` qua Caffeine `asMap().compute(...)` kèm reset `failedAttempts = 1` sau khi kỳ khóa cũ hết hạn; chặn đăng ký reserved username (`search`, `me`) trả `400 VALIDATION_ERROR`.
    - Bổ sung handler chuẩn `{ "error", "message", "timestamp" }` trong `GlobalExceptionHandler` cho `NoResourceFoundException` (`404`), `HttpRequestMethodNotSupportedException` (`405`), `HttpMediaTypeNotSupportedException` (`415`), `MissingServletRequestParameterException` (`400`), `MaxUploadSizeExceededException` (`413`) và `DataIntegrityViolationException` (`409`).
    - Mở rộng `AuthIntegrationTest` thêm 4 test mới phủ toàn bộ ca biên bảo mật, `413`, `Idempotency-Key`, tìm kiếm không có `q`, chuỗi trắng, bio lành mạnh, reserved username, route `404` và thu hồi quyền `PROFILE:READ`.
- **Tệp thay đổi chính:**
  - `backend/src/main/java/com/vikids/social/config/{RateLimitFilter,SecurityConfig}.java`
  - `backend/src/main/java/com/vikids/social/user/{UserRepository,UserService}.java`
  - `backend/src/main/java/com/vikids/social/common/{ProfilePresets,GlobalExceptionHandler}.java`
  - `backend/src/main/java/com/vikids/social/auth/dto/AuthDtos.java`
  - `backend/src/main/java/com/vikids/social/auth/service/AuthService.java`
  - `backend/src/test/java/com/vikids/social/auth/AuthIntegrationTest.java`
  - `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `.\backend\mvnw.cmd -f backend\pom.xml clean test`: **BUILD SUCCESS** (`Tests run: 12, Failures: 0, Errors: 0, Skipped: 0`).
- **Bước tiếp theo:**
  - Triển khai **`P2-05`** (Strict Role Separation toàn phân hệ & `DevDataSeeder` tạo sẵn 5 tài khoản mẫu `admin`, `mod1`, `mod2`, `user1`, `user2` ở profile `local/dev`).

### [2026-12-26 19:11] — `P2-04` (`BE`) — Refactor gói `auth/` sang 6 sub-package theo quy chuẩn Hybrid (`>= 8` file)
- **Phạm vi / Tầng:** `BE` / `DOC`
- **Đã hoàn thành:**
  - Tổ chức lại 16 tệp của gói `com.vikids.social.auth` sang 6 sub-package chuẩn Hybrid trong `AGENTS.md` & `docs/06-project-structure.md`: `controller/` (`AuthController`), `dto/` (`AuthDtos`), `entity/` (`PermissionEntity`, `PermissionId`, `RoleEntity`, `UserRoleEntity`, `UserRoleId`), `repository/` (`PermissionRepository`, `RoleRepository`, `UserRoleRepository`), `security/` (`JwtAuthenticationFilter`, `JwtTokenProvider`, `PermissionGuard`) và `service/` (`AuthService`, `RbacPermissionService`, `TokenBlacklistService`); giữ phẳng gói `user/` (`7` tệp `< 8` file).
  - Cập nhật đồng bộ toàn bộ `package`/`import` liên quan ở `config/` (`SecurityConfig`, `RateLimitFilter`), `user/` (`UserController`, `UserService`), `AuthIntegrationTest` và Mục 1 của `docs/06-project-structure.md`.
- **Tệp thay đổi chính:**
  - `backend/src/main/java/com/vikids/social/auth/{controller,dto,entity,repository,security,service}/*`
  - `backend/src/main/java/com/vikids/social/config/{SecurityConfig,RateLimitFilter}.java`
  - `backend/src/main/java/com/vikids/social/user/{UserController,UserService}.java`
  - `backend/src/test/java/com/vikids/social/auth/AuthIntegrationTest.java`
  - `docs/06-project-structure.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `.\backend\mvnw.cmd -f backend\pom.xml clean test`: **BUILD SUCCESS** (`Tests run: 8, Failures: 0, Errors: 0`).
- **Bước tiếp theo:**
  - Triển khai **`P2-05`** (Strict Role Separation toàn phân hệ & `DevDataSeeder` tạo sẵn 5 tài khoản mẫu `admin`, `mod1`, `mod2`, `user1`, `user2` ở profile `local/dev`).

### [2026-12-26 19:02] — `DOC` — Cập nhật quy chuẩn Hybrid cấu trúc thư mục Backend (`package-by-feature` + sub-package cho feature `>= 8` file)
- **Phạm vi / Tầng:** `DOC`
- **Đã hoàn thành:**
  - Chuẩn hóa quy ước tổ chức thư mục Backend theo hướng **Hybrid**: giữ nguyên `package-by-feature` dưới `com.vikids.social.<feature>`, feature nhỏ (`< 8` file) giữ phẳng, feature lớn (`>= 8` file) bắt buộc gom vào các sub-package theo tầng vai trò (`controller/`, `dto/`, `entity/`, `repository/`, `service/`, tùy chọn `security/`, giữ nguyên `worker/`, `policy/` và không tạo thư mục rỗng), áp dụng bắt đầu từ `auth/`.
  - Cập nhật cây thư mục `auth/` sang cấu trúc sub-package kèm ghi chú quy chuẩn tại Mục `2.2` của `docs/06-project-structure.md`, mở rộng Mục `4.1` của `docs/05-project-rules.md` và bổ sung 1 dòng nhắc ngắn tại Mục `4.1` của `AGENTS.md`.
- **Tệp thay đổi chính:**
  - `docs/06-project-structure.md`
  - `docs/05-project-rules.md`
  - `AGENTS.md`
  - `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `git diff --stat` xác nhận chỉ đúng 4 tệp tài liệu trên thay đổi; không chỉnh sửa mã nguồn, SQL migration hay tài liệu khác.
- **Bước tiếp theo:**
  - Áp dụng cấu trúc sub-package mới cho `auth/` và các feature Backend `>= 8` file khi triển khai `P2-05` trở đi.

### [2026-12-26 18:38] — `P2-04` (kèm đồng bộ `V3` 29 bảng) — Spring Security, JWT, RBAC 3 bảng, Profile 1–1, Caffeine Cache & RateLimitFilter
- **Phạm vi / Tầng:** `BE` / `DB`
- **Đã hoàn thành:**
  - **Đồng bộ `V3__social_interactions_and_chat.sql` lên chuẩn 27 bảng (lộ trình 29 bảng):** Bổ sung 4 bảng phân quyền nhóm khóa tự nhiên (`conversation_roles`, `conversation_role_permissions` seed 10 quyền, `group_roles`, `group_role_permissions` seed 13 quyền), chuyển cột `role` sang `role_code` FK `ON DELETE RESTRICT` trên `conversation_participants` và `group_members`; reset PostgreSQL 16 Docker và xác minh qua `psql` (`27` bảng nghiệp vụ, `10` quyền nhóm chat, `13` quyền nhóm cộng đồng).
  - **Cài đặt skill `RULE-W02`:** Cài đúng thư mục `.agents/skills/java-springboot/` (gitignored) từ `github/awesome-copilot` và áp dụng tuân thủ Override Rule của dự án.
  - **Xác thực, JWT & Cụm RBAC 3 bảng fail-closed (`auth/`):**
    - Triển khai `RoleEntity`, `UserRoleEntity`/`UserRoleId`, `PermissionEntity`/`PermissionId`, 3 repositories, `RbacPermissionService` (nạp & cache `UserAuthSnapshot` và ma trận `(function_code, command_code)` trên Caffeine) và `PermissionGuard` (fail-closed `401` → `403` thiếu cặp quyền).
    - Triển khai `JwtTokenProvider` (HS256 kèm `jti` & `iatMs`), `TokenBlacklistService` (thu hồi JWT theo `jti` và theo mốc đổi mật khẩu/vai trò trên Cache), `JwtAuthenticationFilter` (kiểm tra blacklist + trạng thái `ACTIVE` từ cache vô hiệu hóa tức thì khi bị `SUSPENDED`), `AuthService` & `AuthController`: `register` (tạo đồng thời `users` + `profiles` + `user_roles('USER')` trong 1 `@Transactional`), `login` (chống User Enumeration + khóa tạm `15 phút` sau `5` lần sai theo `(usernameOrEmail, clientIp)` trả `429` + `Retry-After`), `logout`, `PATCH /auth/password`, `GET /auth/me`.
  - **Hồ sơ 1–1 (`user/`), Preset Whitelist & Tiện ích dùng chung (`common/`):**
    - Di chuyển `domain/UserEntity.java` → `user/UserEntity.java` (triển khai `Persistable<UUID>` cùng `ProfileEntity` `@OneToOne`/`@MapsId` JSONB `interests` khớp `V2`), tạo `ProfileRepository`, `UserRepository` (tận dụng 2 GIN index `pg_trgm` tách biệt trên `users(username)` & `profiles(display_name)` + DTO Projection 4 cột không nạp `interests` JSONB, loại trừ `MODERATOR`/`ADMIN`/`SUSPENDED`/`BLOCKED` 2 chiều).
    - Triển khai `GET /api/v1/presets` (`ProfilePresets`, `Cache-Control: public, max-age=3600`), `PATCH /api/v1/users/me` (chỉ `USER`, partial update chuẩn `null` xóa cột nullable, kiểm duyệt từ cấm `displayName`/`bio`, validate preset whitelist `avatarUrl`/`coverUrl`/`interests <= 5` & enum `gradeLevel`/`gender`, evict cache hồ sơ), `GET /api/v1/users/search` và `GET /api/v1/users/{username}` (trả `friendshipStatus`, trả `404` khi `BLOCKED` 2 chiều, chặn `MODERATOR`/`ADMIN` trả `403`).
    - Bổ sung `common/enums/*`, `common/exception/*`, `PageResponse`, `HashUtils`, `ProfilePresets` và hoàn thiện `GlobalExceptionHandler` chuẩn `{ "error", "message", "timestamp" }` kèm header `Retry-After` cho `429`.
  - **Cache, Chống spam Lớp 1–3, Bảo mật & Hạ tầng (`config/`):**
    - Cấu hình `CacheConfig` (`@EnableCaching` tách riêng với Caffeine TTL + `maximumSize` + `recordStats`), `RequestIdFilter` (`X-Request-Id` + MDC), `RateLimitFilter` (Lớp 1 phân tầng theo `(userId, actionType)` & tuổi tài khoản `< 24h`, Lớp 2 chống lặp văn bản `SHA-256` bỏ qua `Idempotency-Key` replay, kiểm tra Lớp 3 `cooldown:{userId}`), `SecurityConfig` (stateless JWT, Security Headers `X-Frame-Options: DENY` & `Referrer-Policy`, tắt auto-registration thừa cho security filters, khóa `/actuator/metrics` chỉ cho `ADMIN` và mở công khai `/actuator/health`), `WebConfig` (CORS whitelist chặt từ env), khóa `ModerationPreviewController` bằng `@Profile({"local", "dev"})` và bật Gzip + `server.shutdown=graceful`.
- **Tệp thay đổi chính:**
  - `backend/src/main/resources/db/migration/V3__social_interactions_and_chat.sql`
  - `backend/pom.xml`, `backend/src/main/resources/application.yml`, `backend/.env.example`
  - `backend/src/main/java/com/vikids/social/ViKidsApplication.java`
  - `backend/src/main/java/com/vikids/social/common/{GlobalExceptionHandler,PageResponse,HashUtils,ProfilePresets}.java`, `common/enums/*`, `common/exception/*`
  - `backend/src/main/java/com/vikids/social/config/{ViKidsProperties,WebConfig,CacheConfig,SecurityConfig,RequestIdFilter,RateLimitFilter}.java`
  - `backend/src/main/java/com/vikids/social/auth/{RoleEntity,UserRoleId,UserRoleEntity,PermissionId,PermissionEntity,RoleRepository,UserRoleRepository,PermissionRepository,RbacPermissionService,PermissionGuard,TokenBlacklistService,JwtTokenProvider,JwtAuthenticationFilter,AuthDtos,AuthService,AuthController}.java`
  - `backend/src/main/java/com/vikids/social/user/{UserEntity,ProfileEntity,UserRepository,ProfileRepository,UserDtos,UserService,UserController}.java` *(xóa `domain/UserEntity.java`)*
  - `backend/src/main/java/com/vikids/social/moderation/ModerationPreviewController.java`
  - `backend/src/test/java/com/vikids/social/auth/AuthIntegrationTest.java`
  - `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `.\backend\mvnw.cmd -f backend\pom.xml test`: **BUILD SUCCESS** (`Tests run: 8, Failures: 0, Errors: 0`, gồm `ViKidsApplicationTests` 1/1 + `AuthIntegrationTest` 7/7 trên PostgreSQL 16.16 với Flyway `V1`–`V3` & Hibernate `ddl-auto=validate`).
- **Bước tiếp theo:**
  - Triển khai **`P2-05`** (hoàn thiện kiểm chứng Strict Role Separation trên toàn bộ phân hệ & `DevDataSeeder` tạo sẵn 5 tài khoản mẫu `admin`, `mod1`, `mod2`, `user1`, `user2` kèm `profiles` & `user_roles` ở profile `local/dev`).

### [2026-12-25 18:00] — `DOC` — Chuẩn hóa phân quyền Lớp 3 Nhóm chat & Nhóm cộng đồng theo Phương án 2 (25 → 29 bảng, Phiên 1–4/4)
- **Phạm vi / Tầng:** `DOC`
- **Đã hoàn thành:**
  - **Phiên 1/4 — Nguồn chân lý CSDL (`docs/03-database-design.md`):**
    - Cập nhật lộ trình số bảng từ `25` → **29 bảng** (`V1`: 6 → `V2`: +9 = 15 → **`V3`: +12 = 27** → `V4`: +1 = 28 → `V5`: +1 = 29; Nhóm 2 từ 8 → **12 bảng**).
    - Bổ sung đặc tả 4 bảng khóa tự nhiên thuộc `V3__social_interactions_and_chat.sql`: `conversation_roles` (`OWNER`, `MEMBER`), `conversation_role_permissions` (PK 3 cột, không chỉ mục phụ, seed **10 quyền**: `OWNER` 6, `MEMBER` 4), `group_roles` (`OWNER`, `MEMBER`), `group_role_permissions` (PK 3 cột, không chỉ mục phụ, seed **13 quyền**: `OWNER` 10, `MEMBER` 3).
    - Đổi cột `role` sang `role_code VARCHAR(16) NOT NULL DEFAULT 'MEMBER' REFERENCES ... ON DELETE RESTRICT` trên `conversation_participants` & `group_members`, cập nhật Mermaid `erDiagram` (29 thực thể), bảng chỉ mục và thứ tự tạo bảng trong `V3`.
  - **Phiên 2/4 — Đồng bộ tài liệu Nghiệp vụ, API & Quy chuẩn (`docs/01`, `02`, `04`, `05`):**
    - Cập nhật `docs/01-srs-and-use-cases.md` (29 bảng hiện tại; `V6` tương lai `29 → 30 bảng`; bổ sung ma trận quyền nhóm 10 & 13 dòng tách biệt với RBAC hệ thống ở `V2`), `docs/02-business-flows.md` (Mục 4.3 & 4.4 dùng `role_code` + cache ma trận quyền nhóm trên Spring Cache), `docs/04-api-contracts.md` (giữ nguyên 100% 78 endpoint URL và 17 khối JSON `camelCase` `role`/`myRole`, bổ sung đối chiếu `(function_code, command_code)` tại Mục 5.1 & 5.2), và `docs/05-project-rules.md` (`RULE-S01`, `RULE-D01`, `RULE-D03`, `RULE-P01`).
  - **Phiên 3/4 — Đồng bộ Tổng quan, Kiến trúc, Cây thư mục, Danh sách Task & Skill Code Review:**
    - Cập nhật `AGENTS.md`, `README.md`, `docs/architecture.md` (29 bảng `V1`–`V5`, `V6` `29 → 30` bảng, mô tả ngắn phân quyền Lớp 3 cho nhóm giữ nguyên `RULE-S01` & `RULE-S07`), `docs/06-project-structure.md` (đổi `vikids-erd-25-tables.dbml` → `vikids-erd-29-tables.dbml`, cập nhật `V3`–`V5` và bổ sung các Entity/Id/Repository/Guard vào gói `chat` & `group`), `docs/07-implementation-tasks.md` (`P2-03`, `P2-10`, `P2-14`, `P5-08`, giữ nguyên toàn bộ mã task & trạng thái `[x]`/`[ ]`) và `.agents/skills/vikids-code-review/SKILL.md`.
  - **Phiên 4/4 — Đồng bộ bộ sơ đồ CSDL & Kiến trúc (`docs/diagrams/`, giữ nguyên 100% form, màu sắc & bố cục):**
    - Đổi tên bằng `git mv`: `docs/diagrams/Database/vikids-erd-25-tables.dbml` → `docs/diagrams/Database/vikids-erd-29-tables.dbml`, bổ sung 4 `Table` (`conversation_roles`, `conversation_role_permissions`, `group_roles`, `group_role_permissions`), đổi `role` → `role_code` + `Ref:` tương ứng trên `conversation_participants` & `group_members`.
    - Cập nhật `erd-00-overview.puml` (29 thực thể, Cụm 2: 10 bảng, V3 +12 bảng), `erd-01-social-and-groups.puml` (20 thực thể, Cụm 2: 10 bảng) và `system-architecture-deployment.puml` (`29 bảng`); giữ nguyên các sơ đồ Sequence, Use Case và `erd-02-moderation-ai-audit.puml`.
- **Tệp thay đổi chính:**
  - `docs/03-database-design.md`
  - `docs/01-srs-and-use-cases.md`, `docs/02-business-flows.md`, `docs/04-api-contracts.md`, `docs/05-project-rules.md`
  - `AGENTS.md`, `README.md`, `docs/architecture.md`, `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `.agents/skills/vikids-code-review/SKILL.md`, `docs/08-progress-log.md`
  - `docs/diagrams/Database/vikids-erd-29-tables.dbml` *(đổi tên từ `vikids-erd-25-tables.dbml`)*
  - `docs/diagrams/Database/erd-00-overview.puml`, `docs/diagrams/Database/erd-01-social-and-groups.puml`, `docs/diagrams/Architecture/system-architecture-deployment.puml`
- **Kết quả kiểm thử / xác minh:**
  - DBML `docs/diagrams/Database/vikids-erd-29-tables.dbml`: đủ **29** định nghĩa `Table`, cân bằng ngoặc `{}` (`60/60`) và `[]` (`340/340`) — **PASS**.
  - PlantUML (`erd-00-overview.puml`: 29 entity, block `{}` `38/38`; `erd-01-social-and-groups.puml`: 20 entity, block `{}` `27/27`; `system-architecture-deployment.puml`: block `{}` `10/10`, đủ `@startuml`/`@enduml`) — **PASS**.
  - Quét toàn văn `docs/` (trừ lịch sử cũ trong `docs/08-progress-log.md`), `AGENTS.md`, `README.md`, `.agents/skills/vikids-code-review/SKILL.md`: **0** chuỗi sót `25 bảng`, `25 Tables`, `vikids-erd-25-tables.dbml`, `23 bảng`, `25 → 26` hay cột `role` cũ trên `conversation_participants` / `group_members` — **PASS**.
  - `docs/04-api-contracts.md` không thay đổi bất kỳ endpoint URL (78/78) hay khối JSON (17/17) nào; `git status --short` xác nhận không sửa `V1`–`V3` hay mã nguồn `backend/`/`frontend/`/`ai-service/`.
- **Bước tiếp theo:**
  - Đồng bộ `backend/src/main/resources/db/migration/V3__social_interactions_and_chat.sql` theo đặc tả 29 bảng mới (chạy `mvnw test` xác minh Flyway `V1`–`V3` khi bật Docker PostgreSQL 16), sau đó tiếp tục triển khai **`P2-04`**.

### [2026-12-25 15:31] — `P2-03` (`DB / DOC`) — Chuyển khóa chính bảng `friendships` sang PK tổ hợp `(user_low_id, user_high_id)` (bỏ `id` thừa), giữ nguyên 25 bảng (V1–V5)
- **Phạm vi / Tầng:** `DB` / `DOC`
- **Đã hoàn thành:**
  - **Phiên 1/2 — Migration & Bộ tài liệu đặc tả:**
    - Cập nhật `V3__social_interactions_and_chat.sql`: bỏ cột `id UUID PRIMARY KEY` và ràng buộc `UNIQUE uq_friendships_pair` dư thừa trên bảng `friendships`, đặt `PRIMARY KEY (user_low_id, user_high_id)`, giữ nguyên các cột còn lại, `CHECK (user_low_id < user_high_id)`, `CHECK (requester_id = user_low_id OR requester_id = user_high_id)`, `CHECK (status IN ('PENDING','ACCEPTED','BLOCKED'))`, 2 index `(user_low_id, status)` / `(user_high_id, status)` và tổng số **25 bảng (V1–V5)** (không sửa `V1`, `V2` hay bảng khác).
    - Đồng bộ bộ tài liệu đặc tả: `docs/03-database-design.md` (ERD Mermaid, đặc tả bảng, bảng chỉ mục, mô tả `V3`), `docs/04-api-contracts.md` (bỏ `friendshipId`, đổi endpoint chấp nhận lời mời sang `POST /api/v1/friends/requests/{targetUserId}/accept`), `docs/05-project-rules.md` (`RULE-D03`, `RULE-S06`), `docs/06-project-structure.md` (bổ sung `FriendshipId.java` `@Embeddable`), và `docs/07-implementation-tasks.md` (`P2-03`, `P2-09`).
  - **Phiên 2/2 — Sơ đồ Database & Kiểm tra chéo toàn văn:**
    - Cập nhật tối thiểu bên trong khối `friendships` trên `vikids-erd-25-tables.dbml`, `erd-00-overview.puml` và `erd-01-social-and-groups.puml` sang PK tổ hợp `(user_low_id, user_high_id)` (giữ nguyên màu sắc, bố cục và 24 bảng còn lại).
    - Xác minh cú pháp tất cả tệp `.puml`, đếm đủ **25** `Table` và cân bằng ngoặc `{}`/`[]` trong `vikids-erd-25-tables.dbml`, đồng thời quét toàn văn xác nhận không còn sót `friendships.id`, `uq_friendships_pair`, `friendshipId` hay `PK: id` trong `friendships`.
- **Tệp thay đổi chính:**
  - `backend/src/main/resources/db/migration/V3__social_interactions_and_chat.sql`
  - `docs/03-database-design.md`
  - `docs/04-api-contracts.md`
  - `docs/05-project-rules.md`
  - `docs/06-project-structure.md`
  - `docs/07-implementation-tasks.md`
  - `docs/diagrams/Database/vikids-erd-25-tables.dbml`
  - `docs/diagrams/Database/erd-00-overview.puml`
  - `docs/diagrams/Database/erd-01-social-and-groups.puml`
  - `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Kiểm tra cú pháp PlantUML (toàn bộ `docs/diagrams/**/*.puml`: `@startuml`/`@enduml`, cân bằng ngoặc `{}`): **PASS**.
  - Kiểm tra cú pháp DBML (`docs/diagrams/Database/vikids-erd-25-tables.dbml`: đủ **25** `Table`, cân bằng `{}` và `[]`): **PASS**.
  - Quét toàn văn `AGENTS.md`, `README.md`, `docs/*.md` (trừ lịch sử cũ trong `docs/08-progress-log.md`), `docs/diagrams/**` và `V3`: **0** tham chiếu sót `friendships.id` / `uq_friendships_pair` / `friendshipId` / `PK: id` trong bảng `friendships`.
  - Lưu ý môi trường: Docker Desktop / PostgreSQL 16 (`localhost:5432`) hiện đang tắt nên sẽ reset DB dev và chạy `cd backend; .\mvnw.cmd test` khi bật lại Docker để xác nhận Flyway migrate sạch `V1`–`V3`.
- **Bước tiếp theo:**
  - Bật Docker PostgreSQL 16, reset DB dev chạy `mvnw test` xác minh Flyway `V1`–`V3`, sau đó tiếp tục triển khai **`P2-04`**.

### [2026-12-25 09:23] — `P2-03` — Viết Flyway `V3__social_interactions_and_chat.sql` (8 bảng tương tác, chat & nhóm cộng đồng; tổng 23 bảng sau V3)
- **Phạm vi / Tầng:** `DB` / `DOC`
- **Đã hoàn thành:**
  - Tạo Flyway migration `backend/src/main/resources/db/migration/V3__social_interactions_and_chat.sql` (không chỉnh sửa `V1` hay `V2`), nâng tổng số bảng trong schema `public` từ `15` lên **`23` bảng**:
    - 6 bảng tương tác & chat: `post_likes`, `comment_likes`, `friendships` (`user_low_id < user_high_id`, `uq_friendships_pair`, `idx_friendships_low_status`, `idx_friendships_high_status`), `conversations` (`type IN ('DIRECT','GROUP')`, `CHECK (type = 'DIRECT' OR NULLIF(BTRIM(name), '') IS NOT NULL)`), `conversation_participants` (`role IN ('OWNER','MEMBER')`, `idx_conv_part_user`, `idx_conv_part_joined`), và `direct_messages` (dùng chung `DIRECT` & `GROUP`, bổ sung `media_id` + partial unique `uq_dm_media_id`, `policy_version`, partial unique `uq_dm_sender_create_key`, `CHECK (NULLIF(BTRIM(body), '') IS NOT NULL OR media_id IS NOT NULL)`, `report_count`, `priority_score`, 5 mức `risk_tier`, `idx_dm_conversation_created`, `idx_dm_moderation_queue`).
    - 2 bảng Nhóm cộng đồng: `groups` (`privacy`, `status IN ('ACTIVE','ARCHIVED','SUSPENDED')`, `review_status`, `report_count`, `priority_score`, GIN `pg_trgm` `idx_groups_name_trgm`, partial index `idx_groups_moderation_queue`) và `group_members` (`PK (group_id, user_id)`, `role`, `status`, `idx_group_members_user_status`, `idx_group_members_group_status`).
    - Liên kết bài viết với nhóm cộng đồng ngay sau khi tạo `groups`: `ALTER TABLE posts ADD COLUMN group_id UUID NULL REFERENCES groups(id);` và partial index `idx_posts_group_visibility_created` (`WHERE group_id IS NOT NULL`).
  - Đánh dấu hoàn thành `P2-03` trong `docs/07-implementation-tasks.md`.
- **Tệp thay đổi chính:**
  - `backend/src/main/resources/db/migration/V3__social_interactions_and_chat.sql`
  - `docs/07-implementation-tasks.md`
  - `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `cd backend; .\mvnw.cmd test`: **BUILD SUCCESS** (`Tests run: 1, Failures: 0, Errors: 0`), Flyway validate 3 migrations và migrate sạch lên `v3` trên PostgreSQL 16.16, Hibernate `ddl-auto=validate` PASS.
  - Truy vấn `psql` xác nhận đúng **23 bảng** trong `public` (không tính `flyway_schema_history`) và cột `posts.group_id` kiểu `uuid` cho phép `NULL`.
- **Bước tiếp theo:**
  - Tiếp tục triển khai **`P2-04`** (Spring Security + JWT + RBAC 3 bảng + Profile + Spring Cache/Caffeine + `RateLimitFilter` + `WebConfig`).

### [2026-12-24 15:30] — `DB / DOC` — Chuẩn hóa 3NF bảng `moderator_duty_sessions` (tách trạng thái trực ca 24/7 khỏi `users`, nâng lộ trình CSDL từ 24 → 25 bảng, Phiên 1–4/4)
- **Phạm vi / Tầng:** `DB` / `DOC`
- **Đã hoàn thành:**
  - **Phiên 1/4 — Nguồn chân lý CSDL (`docs/03-database-design.md`):**
    - Tách 2 cột `is_on_duty` và `duty_updated_at` khỏi bảng `users` (ERD Mermaid, Nhóm 1, bảng chỉ mục); `users` chỉ giữ xác thực, trạng thái tài khoản và hàng chờ báo cáo tài khoản.
    - Bổ sung bảng chuẩn hóa 3NF **`moderator_duty_sessions`** vào Nhóm 4 (nâng Nhóm 4 từ 5 → 6 bảng; quan hệ `1–0..1` với `users`, chỉ áp dụng cho tài khoản `MODERATOR`): `user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE`, `is_on_duty BOOLEAN NOT NULL DEFAULT FALSE`, `duty_updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()` kèm partial index `idx_mod_duty_sessions_on_duty (duty_updated_at) WHERE is_on_duty = TRUE`.
    - Cập nhật lộ trình Flyway `V1` (6) → `V2` (15) → `V3` (23) → `V4` (24) → **`V5__moderator_duty_status.sql` (`CREATE TABLE moderator_duty_sessions` → đủ 25 bảng)**; giữ nguyên `V1__init_schema.sql`, `V2__social_moderation_core.sql` và `maxConcurrentClaims = 3` trong Backend properties.
  - **Phiên 2/4 — Đồng bộ 4 tài liệu nghiệp vụ, API và quy chuẩn (`docs/01`, `02`, `04`, `05`):**
    - Cập nhật Luồng 4 Mục 6.1 & 6.2 (`docs/02-business-flows.md`) và các endpoint trực ca/quản trị (`PATCH /moderation/me/duty`, `POST /auth/logout`, `GET /moderation/queue/stats`, `GET /admin/users`, `PATCH /admin/users/{userId}/role|status|duty`, `GET /admin/system/stats` trong `docs/04-api-contracts.md`) từ `users.is_on_duty` sang đọc/ghi `moderator_duty_sessions` trong cùng `@Transactional` với việc nhả `moderation_claims` (bảo toàn 100% URL, HTTP method, mã lỗi và JSON camelCase `onDuty`, `dutyUpdatedAt`, `activeClaimsCount`, `maxConcurrentClaims`).
    - Cập nhật `docs/01-srs-and-use-cases.md` (25 bảng hiện tại; hướng phát triển `V6__user_verification.sql` tăng từ **25 → 26 bảng**) và `RULE-D01` trong `docs/05-project-rules.md`.
  - **Phiên 3/4 — Đồng bộ tổng quan, kiến trúc, cấu trúc dự án, danh sách task & checklist review:**
    - Cập nhật `AGENTS.md`, `README.md`, `docs/architecture.md` (25 bảng `V1`–`V5`; `V6` tăng 25 → 26 bảng), `docs/06-project-structure.md` (bổ sung `ModeratorDutySessionEntity.java`, `ModeratorDutySessionRepository.java`, cập nhật `V5` và đổi tên sơ đồ `vikids-erd-25-tables.dbml`), `docs/07-implementation-tasks.md` (`P5-08` & `P5-04`) và `.agents/skills/vikids-code-review/SKILL.md`.
  - **Phiên 4/4 — Đồng bộ bộ sơ đồ CSDL & Kiến trúc (`docs/diagrams/`):**
    - Đổi tên `docs/diagrams/Database/vikids-erd-24-tables.dbml` → `vikids-erd-25-tables.dbml` (xóa tệp cũ), gỡ `is_on_duty`/`duty_updated_at` & index cũ khỏi `users`, bổ sung `moderator_duty_sessions` + `idx_mod_duty_sessions_on_duty` + `Ref: moderator_duty_sessions.user_id - users.id [delete: cascade]`.
    - Cập nhật `erd-00-overview.puml`, `erd-01-social-and-groups.puml`, `erd-02-moderation-ai-audit.puml` và `docs/diagrams/Architecture/system-architecture-deployment.puml` (25 bảng); rà soát `docs/diagrams/Sequences/seq-04-moderator-247.puml` (không có tham chiếu `users.is_on_duty`, giữ nguyên toàn bộ luồng).
- **Tệp thay đổi chính:**
  - `docs/03-database-design.md`
  - `docs/01-srs-and-use-cases.md`, `docs/02-business-flows.md`, `docs/04-api-contracts.md`, `docs/05-project-rules.md`
  - `AGENTS.md`, `README.md`, `docs/architecture.md`, `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `.agents/skills/vikids-code-review/SKILL.md`, `docs/08-progress-log.md`
  - `docs/diagrams/Database/vikids-erd-25-tables.dbml` *(đổi tên từ `vikids-erd-24-tables.dbml`)*
  - `docs/diagrams/Database/erd-00-overview.puml`, `docs/diagrams/Database/erd-01-social-and-groups.puml`, `docs/diagrams/Database/erd-02-moderation-ai-audit.puml`
  - `docs/diagrams/Architecture/system-architecture-deployment.puml`
- **Kết quả kiểm thử / xác minh:**
  - Grep toàn văn `docs/` (trừ lịch sử cũ trong `docs/08-progress-log.md`), `AGENTS.md`, `README.md`, `.agents/skills/vikids-code-review/SKILL.md`: **0 kết quả** cho `24 bảng`, `24 Tables`, `vikids-erd-24-tables.dbml`, `users.is_on_duty`, `users.duty_updated_at` và `V4–V5`.
  - Kiểm tra cú pháp PlantUML (`@startuml`/`@enduml` & cặp ngoặc khối) cho toàn bộ tệp `.puml` đã sửa: **PASS**.
  - Kiểm tra cú pháp `vikids-erd-25-tables.dbml`: đủ **25** định nghĩa `Table`, cân bằng ngoặc `{}` (`54/54`) và `[]` (`321/321`) — **PASS**.
  - `git status --short`: xác nhận không sửa `V1__init_schema.sql`, `V2__social_moderation_core.sql` hay mã nguồn Backend/Frontend/AI.
- **Bước tiếp theo:**
  - Commit đợt tài liệu chuẩn hóa 3NF bảng `moderator_duty_sessions` (25 bảng), sau đó tiếp tục triển khai **`P2-03`** (`V3__social_interactions_and_chat.sql`).

### [2026-12-24 09:25] — `P2-02 / RBAC / DOC` — Tối ưu hóa khóa tự nhiên cho cụm RBAC (`roles.code PK`, `user_roles(user_id, role_code)`, `permissions(role_code, function_code, command_code)`) trên `V2` và đồng bộ toàn bộ tài liệu
- **Phạm vi / Tầng:** `DB` / `DOC`
- **Đã hoàn thành:**
  - **Chuẩn hóa khóa tự nhiên RBAC trong `V2__social_moderation_core.sql` (Phiên 1/4, giữ nguyên 100% `V1__init_schema.sql`):**
    - `roles`: bỏ `id UUID`, dùng khóa chính tự nhiên `code VARCHAR(32) PRIMARY KEY`, giữ `description` và `created_at`.
    - `user_roles`: đổi `role_id` → `role_code VARCHAR(32) NOT NULL REFERENCES roles(code) ON DELETE RESTRICT`, `PRIMARY KEY (user_id, role_code)`, đổi `idx_user_roles_role_id` → `idx_user_roles_role_code` (giữ `idx_user_roles_assigned_by`), backfill trực tiếp từ `users.role` sang `user_roles (user_id, role_code)` không cần `JOIN roles`.
    - `permissions`: bỏ `id` và `created_at`, đổi `role_id` → `role_code VARCHAR(32) NOT NULL REFERENCES roles(code) ON DELETE CASCADE`, dùng `PRIMARY KEY (role_code, function_code, command_code)` (bỏ `uq_permissions_role_func_cmd` và bỏ chỉ mục phụ vì PK 3 cột đã đảm bảo duy nhất và phủ tiền tố trái `role_code`), seed trực tiếp đủ **60 dòng** quyền tách biệt (Strict Role Separation).
  - **Đồng bộ API & tài liệu kiến trúc, nghiệp vụ, cấu trúc, task, sơ đồ và checklist review (Phiên 1–4/4):**
    - Cập nhật `GET /api/v1/admin/roles` (bỏ `id`, trả `code`, `description`, `permissionCount`, `createdAt`), đổi endpoint thu hồi quyền sang `DELETE /api/v1/admin/roles/{roleCode}/permissions/{functionCode}/{commandCode}?reason=...`, quy ước `audit_logs.entity_id = UUID.nameUUIDFromBytes(("ROLE:" + roleCode).getBytes(StandardCharsets.UTF_8))` (UUID tất định giữ `entity_id UUID NOT NULL`).
    - Đồng bộ bộ tài liệu nguồn: `docs/03-database-design.md`, `docs/04-api-contracts.md`, `docs/01-srs-and-use-cases.md`, `docs/02-business-flows.md`, `docs/05-project-rules.md`, `AGENTS.md`, `README.md`, `docs/architecture.md`, `docs/06-project-structure.md` (bổ sung `PermissionId.java`), `docs/07-implementation-tasks.md` (`P2-02`, `P2-04`, `P5-04`, `P5-07`, `P5-08`, `P8-01`) và `.agents/skills/vikids-code-review/SKILL.md`.
    - Đồng bộ bộ sơ đồ CSDL (`erd-00-overview.puml`, `erd-01-social-and-groups.puml`, `vikids-erd-24-tables.dbml`) theo khóa tự nhiên RBAC (`roles.code PK`, `user_roles (user_id, role_code)`, `permissions (role_code, function_code, command_code)`).
- **Tệp thay đổi chính:**
  - `backend/src/main/resources/db/migration/V2__social_moderation_core.sql`
  - `docs/03-database-design.md`
  - `docs/04-api-contracts.md`, `docs/01-srs-and-use-cases.md`, `docs/02-business-flows.md`, `docs/05-project-rules.md`
  - `AGENTS.md`, `README.md`, `docs/architecture.md`, `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `.agents/skills/vikids-code-review/SKILL.md`, `docs/08-progress-log.md`
  - `docs/diagrams/Database/erd-00-overview.puml`, `docs/diagrams/Database/erd-01-social-and-groups.puml`, `docs/diagrams/Database/vikids-erd-24-tables.dbml`
- **Kết quả kiểm thử / xác minh:**
  - Reset PostgreSQL 16 Docker sạch (`docker compose down -v; docker compose up -d --wait`) & chạy `cd backend; .\mvnw.cmd test`: **BUILD SUCCESS** (`Tests run: 1, Failures: 0, Errors: 0`), Flyway `V1 + V2` và Hibernate `ddl-auto=validate` PASS.
  - Kiểm chứng `psql`: đủ **15 bảng** trong `public`, `roles` (3 cột, PK `code`, 3 dòng), `user_roles` (4 cột, PK `(user_id, role_code)`, `idx_user_roles_role_code`), `permissions` (3 cột, PK 3 cột, không có `id`/`created_at`/index phụ, đủ 60 dòng); kiểm chứng backfill `V1 → V2` trên schema tạm PASS và đã dọn sạch schema tạm.
  - Grep toàn văn các tệp tài liệu & skill (trừ lịch sử cũ trong `08-progress-log.md`): **0** kết quả cho `role_id`, `role.id`, `permissionId`, `idx_user_roles_role_id`, `idx_permissions_role_id`, `uq_permissions_role_func_cmd`.
- **Bước tiếp theo:**
  - Commit đợt chuẩn hóa khóa tự nhiên RBAC (24 bảng), sau đó tiếp tục triển khai P2-03 (V3__social_interactions_and_chat.sql) và P2-04.

### [2026-12-23 09:46] — `P2-02 / RBAC / DOC` — Đồng bộ chuẩn hóa RBAC (`roles`, `user_roles`, `permissions`) & đổi tên 4 bảng (`profiles`, `media_files`, `moderation_claims`, `harassment_events`) trên `V2` và toàn bộ tài liệu (21 → 24 bảng)
- **Phạm vi / Tầng:** `DB` / `DOC`
- **Đã hoàn thành:**
  - **Cập nhật Flyway `V2__social_moderation_core.sql` (giữ nguyên 100% `V1__init_schema.sql`):**
    - Đổi tên 3 bảng mới trong `V2` kèm toàn bộ CHECK constraint, backfill, comment và chỉ mục: `user_profiles` → `profiles` (`idx_profiles_display_name_trgm`), `post_media` → `media_files` (`idx_media_files_post_id`, `idx_media_files_uploader_id`, `idx_media_files_sha256`, `idx_media_files_orphan_created_at`), `review_claims` → `moderation_claims` (`idx_moderation_claims_reviewer_id`, `idx_moderation_claims_lease_until`).
    - Hoàn thiện cụm 3 bảng RBAC chuẩn hóa (`roles`, `user_roles`, `permissions`), seed 3 vai trò (`USER`, `MODERATOR`, `ADMIN`), backfill `users.role` → `user_roles`, seed **60 quyền** tách biệt (Strict Role Separation), gỡ `ck_users_role` + `DROP COLUMN role` và bổ sung `idx_permissions_role_id` trên `permissions(role_id)`.
  - **Đồng bộ toàn bộ bộ tài liệu nguồn, checklist review & bộ sơ đồ (Phiên 2–5, tổng 21 → 24 bảng):**
    - Cập nhật nguồn chân lý CSDL `docs/03-database-design.md` (ERD Mermaid, đặc tả 24 bảng, bảng chỉ mục, kế hoạch `V2`–`V5` gồm `harassment_events` ở `V4` và partial index `is_on_duty` kết hợp `user_roles` ở `V5`).
    - Đồng bộ bộ tài liệu nghiệp vụ, API và quy chuẩn (`docs/01-srs-and-use-cases.md`, `docs/02-business-flows.md`, `docs/04-api-contracts.md`, `docs/05-project-rules.md`) — bảo toàn 100% URL endpoint, cấu trúc JSON `camelCase`, Publish-First, Advisory-Only AI, `RULE-S07` và chống spam 5 lớp.
    - Đồng bộ tài liệu tổng quan, cây thư mục, danh sách task và checklist review (`AGENTS.md`, `README.md`, `docs/architecture.md`, `docs/06-project-structure.md` với `ProfileEntity`/`ProfileRepository`, `MediaFileEntity`/`MediaFileRepository`, `ModerationClaimEntity`/`ModerationClaimRepository`, `HarassmentEventEntity`/`HarassmentEventRepository`, `ModerationClaimConflictTest`, `vikids-erd-24-tables.dbml`, `docs/07-implementation-tasks.md` và `.agents/skills/vikids-code-review/SKILL.md`).
    - Đồng bộ bộ sơ đồ CSDL & Sequence (`docs/diagrams/Database/erd-00-overview.puml`, `erd-01-social-and-groups.puml`, `erd-02-moderation-ai-audit.puml`, `vikids-erd-24-tables.dbml`, `docs/diagrams/Sequences/seq-01-publish-first-upload.puml`, `seq-02-async-ai-moderation.puml`, `seq-04-moderator-247.puml`).
- **Tệp thay đổi chính:**
  - `backend/src/main/resources/db/migration/V2__social_moderation_core.sql`
  - `docs/03-database-design.md`
  - `docs/01-srs-and-use-cases.md`, `docs/02-business-flows.md`, `docs/04-api-contracts.md`, `docs/05-project-rules.md`
  - `AGENTS.md`, `README.md`, `docs/architecture.md`, `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`, `.agents/skills/vikids-code-review/SKILL.md`
  - `docs/diagrams/Database/erd-00-overview.puml`, `docs/diagrams/Database/erd-01-social-and-groups.puml`, `docs/diagrams/Database/erd-02-moderation-ai-audit.puml`, `docs/diagrams/Database/vikids-erd-24-tables.dbml`
  - `docs/diagrams/Sequences/seq-01-publish-first-upload.puml`, `docs/diagrams/Sequences/seq-02-async-ai-moderation.puml`, `docs/diagrams/Sequences/seq-04-moderator-247.puml`
- **Kết quả kiểm thử / xác minh:**
  - Reset PostgreSQL 16.16 Docker sạch (`docker compose down -v` → `docker compose up -d`) & chạy `.\backend\mvnw.cmd -f backend\pom.xml test`: **PASS** (`Tests run: 1, Failures: 0, Errors: 0`, Flyway `V1` + `V2` áp dụng sạch lên `v2`, Hibernate `ddl-auto=validate` PASS).
  - Truy vấn `psql`: đúng **15 bảng** trong `public` sau `V2` (`users`, `profiles`, `roles`, `user_roles`, `permissions`, `posts`, `comments`, `media_files`, `moderation_jobs`, `ai_analyses`, `moderation_decisions`, `moderation_claims`, `reports`, `appeals`, `audit_logs`), `users` không còn cột `role`, `roles` đủ 3 dòng, `permissions` đủ 60 dòng và đủ 9 chỉ mục mục tiêu (`idx_profiles_*`, `idx_media_files_*`, `idx_moderation_claims_*`, `idx_user_roles_role_id`, `idx_permissions_role_id`).
  - Quét toàn văn các tệp tài liệu, skill và sơ đồ hoạt động (trừ lịch sử cũ trong `08-progress-log.md`): **0** điểm sót tên bảng cũ (`user_profiles`, `post_media`, `review_claims`, `attack_events`) hay `21 bảng`.
- **Bước tiếp theo:**
  - Commit đợt chuẩn hóa RBAC 3 bảng & đổi tên 4 bảng (24 bảng), sau đó tiếp tục triển khai `P2-03` (`V3__social_interactions_and_chat.sql`) và `P2-04`.

### [2026-12-23 09:00] — `P2-02 / RBAC / DOC` — Chuẩn hóa cụm RBAC 3 bảng (`roles` — `user_roles` — `permissions`) trong Flyway `V2` & đồng bộ toàn bộ tài liệu (21 → 24 bảng)
- **Phạm vi / Tầng:** `DB` / `BE` / `DOC`
- **Đã hoàn thành:**
  - **Chuẩn hóa cụm RBAC trong `V2__social_moderation_core.sql` & đồng bộ `UserEntity` (giữ nguyên 100% `V1__init_schema.sql`):**
    - Tạo mới 3 bảng `UUID` (`DEFAULT gen_random_uuid()`, `TIMESTAMPTZ`): `roles`, `user_roles` (`PK (user_id, role_id)`, `idx_user_roles_role_id`, `idx_user_roles_assigned_by`) và `permissions` (`UNIQUE (role_id, function_code, command_code)` — `uq_permissions_role_func_cmd` đã phủ tiền tố `role_id`, đã dọn chỉ mục dư trùng tiền tố trên `permissions`), nâng số bảng sau `V2` lên **15 bảng** và tổng lộ trình `V1`–`V5` từ **21 → 24 bảng** (`V1`: 6 → `V2`: 15 → `V3`: 23 → `V4–V5`: 24).
    - Seed 3 vai trò độc lập (`USER`, `MODERATOR`, `ADMIN`), backfill an toàn dữ liệu từ cột `role` cũ của `users` sang `user_roles` (`ON CONFLICT DO NOTHING`), seed ma trận **60 dòng** `permissions (role_id, function_code, command_code)` theo **Strict Role Separation** (`USER`: 31, `MODERATOR`: 12, `ADMIN`: 17 — chỉ dùng chung cụm phiên `AUTH`), sau đó gỡ constraint cũ `ck_users_role` và chạy `ALTER TABLE users DROP COLUMN role;`.
    - Cập nhật `backend/src/main/java/com/vikids/social/domain/UserEntity.java` (gỡ field `role` khớp schema `users` sau `V2` để vượt qua `Hibernate ddl-auto=validate`).
  - **Đồng bộ toàn bộ bộ tài liệu thiết kế, API, quy chuẩn & skill review (Phiên 1–2):**
    - Cập nhật `docs/03-database-design.md` (ERD Mermaid, đặc tả 24 bảng, bảng chỉ mục đã bỏ chỉ mục dư trên `permissions`, lộ trình `V2`–`V5` gồm đổi partial index `V5` sang `WHERE is_on_duty = TRUE AND status = 'ACTIVE'` kết hợp `user_roles`/`roles`).
    - Đồng bộ mô hình RBAC fail-closed 3 lớp (`401` → `403` thiếu `(function_code, command_code)` → rào chắn bản ghi), quy ước 1 vai trò hiệu lực (sẵn sàng mở rộng multi-role), cache/eviction quyền RBAC (bổ sung cả bảng NFR `docs/01-srs-and-use-cases.md`) và API quản trị ma trận quyền (`/api/v1/admin/roles*` kèm quy ước JSON body `POST`, query param `?reason=...` cho `DELETE`, và ghi `audit_logs` với `entity_type = 'SYSTEM'`, `entity_id = role.id`) vào `docs/01-srs-and-use-cases.md`, `docs/02-business-flows.md`, `docs/04-api-contracts.md`, `docs/05-project-rules.md`.
    - Đồng bộ tổng quan, cây thư mục Backend RBAC (`RoleEntity`, `UserRoleEntity`, `UserRoleId`, `PermissionEntity`, repositories, `RbacPermissionService`, `PermissionGuard`, ghi chú `UserEntity.java` không còn cột `role`, bổ sung Web UI `frontend/src/app/admin/roles/page.tsx`), danh sách task (`P2-02`, `P5-03` đổi sang `PermissionGuard (MODERATION_*)`, `P5-07` bổ sung `/admin/roles`) và checklist review `.agents/skills/vikids-code-review/SKILL.md` (Mục 3A & 3C).
- **Tệp thay đổi chính:**
  - `backend/src/main/resources/db/migration/V2__social_moderation_core.sql`, `backend/src/main/java/com/vikids/social/domain/UserEntity.java`
  - `AGENTS.md`, `README.md`, `docs/architecture.md`, `.agents/skills/vikids-code-review/SKILL.md`
  - `docs/01-srs-and-use-cases.md`, `docs/02-business-flows.md`, `docs/03-database-design.md`, `docs/04-api-contracts.md`, `docs/05-project-rules.md`, `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Reset DB dev (`docker compose down -v; docker compose up -d`) & chạy `cd backend; .\mvnw.cmd test`: **PASS** (`BUILD SUCCESS`, Flyway `V1` + `V2` áp dụng sạch trên **PostgreSQL 16.16**, `Hibernate ddl-auto=validate` PASS sau khi gỡ `role` khỏi `UserEntity.java`).
  - Kiểm chứng `psql`: đúng **15 bảng** trong `public`, `roles` đủ 3 dòng (`USER`, `MODERATOR`, `ADMIN`), `permissions` đủ **60 dòng**, bảng `users` không còn cột `role`, đã dọn chỉ mục dư trên `permissions` (giữ `uq_permissions_role_func_cmd`); kiểm chứng backfill `V1 → V2` trên schema tạm `verify_backfill` (đã dọn sạch): **PASS** (`3/3` user backfill đúng vai trò và `user_profiles`).
  - Quét toàn văn các tài liệu ngoài `docs/diagrams/`: **0** tham chiếu cũ `21 bảng`, kiểm tra vai trò cứng kiểu cũ ở `P5-03`, chỉ mục dư trên `permissions` hay broken Markdown links; `V1__init_schema.sql` không thay đổi.
- **Bước tiếp theo:**
  - Commit đợt nâng cấp RBAC 3 bảng (24 bảng) và tiếp tục triển khai `P2-03` (`V3__social_interactions_and_chat.sql`) và `P2-04`/`P2-05` *(bộ sơ đồ `docs/diagrams/` sẽ cập nhật riêng sau khi hoàn tất dự án)*.

### [2026-12-22 14:25] — `DOC / RBAC` — Tách biệt hoàn toàn 3 vai trò `USER`, `MODERATOR`, `ADMIN` (Strict Role Separation — Không kế thừa RBAC) trên toàn bộ đặc tả & sơ đồ
- **Phạm vi / Tầng:** `DOC`
- **Đã hoàn thành:**
  - **Chốt nguyên tắc tách biệt vai trò tuyệt đối (Không kế thừa RBAC):** `USER`, `MODERATOR` và `ADMIN` sở hữu tập chức năng nghiệp vụ tách biệt hoàn toàn (`USER` độc quyền phân hệ Mạng xã hội; `MODERATOR` độc quyền phân hệ Kiểm duyệt 24/7 `/api/v1/moderation/**` & tải ảnh bằng chứng; `ADMIN` độc quyền phân hệ Quản trị Hệ thống `/api/v1/admin/**` — không trực ca, không claim, không duyệt nội dung, không giải quyết kháng nghị). Ba vai trò chỉ dùng chung duy nhất **cụm Xác thực phiên** (`POST /api/v1/auth/login`, `POST /api/v1/auth/logout`, `PATCH /api/v1/auth/password`, `GET /api/v1/auth/me`) và kết nối SSE theo đúng loại sự kiện của từng vai trò; mọi lời gọi chéo phân hệ trả `403 FORBIDDEN`.
  - **Bổ sung API tách bạch cho `ADMIN` và `MODERATOR` (không thêm bảng DB, giữ nguyên 21 bảng `V1`–`V5`):**
    - `POST /api/v1/admin/users`: Admin tạo trực tiếp tài khoản `MODERATOR` nội bộ (tạo đồng thời `users` + `user_profiles`, bắt buộc `reason` & `audit_logs`, không cần nâng cấp từ tài khoản học sinh `USER`); đồng thời giữ `PATCH /api/v1/admin/users/{userId}/role` theo cơ chế chuyển hẳn vai trò (không cộng dồn quyền, thu hồi JWT cũ ngay).
    - `PATCH /api/v1/admin/groups/{groupId}/status`: Admin đình chỉ/khôi phục Nhóm cộng đồng ở cấp quản trị độc lập với hàng chờ Moderator.
    - `GET /api/v1/admin/system/stats`: Admin giám sát sức khỏe hệ thống/hàng chờ/AI & danh sách Moderator đang `ON_DUTY` (chỉ đọc, tách riêng khỏi `GET /api/v1/moderation/queue/stats` của Moderator).
    - `GET /api/v1/moderation/audit-logs`: Moderator tra cứu lịch sử kiểm toán trong phạm vi kiểm duyệt (tách riêng khỏi `GET /api/v1/admin/audit-logs` toàn hệ thống của Admin).
  - **Đồng bộ Client Web & Android:** Web (`frontend/`) dùng `RoleGuard.tsx` khóa tuyệt đối 3 khu vực và điều hướng theo vai trò sau đăng nhập (`USER` → `/`, `MODERATOR` → `/moderation/queue`, `ADMIN` → `/admin/users`); Android (`mobile/`) kiểm tra bắt buộc `role === "USER"`, từ chối `MODERATOR`/`ADMIN`.
  - **Cập nhật bộ sơ đồ PlantUML:** Gỡ bỏ chú thích `Kế thừa RBAC: USER ⊂ MODERATOR ⊂ ADMIN` trong `usecase-overview.puml` và thay bằng chú thích tách biệt vai trò độc lập (bảo toàn 100% bố cục 4 cột sạch không đường chéo); bổ sung use case xác thực phiên độc lập vào `usecase-user.puml`, `usecase-moderator.puml`, `usecase-admin.puml`; cập nhật thêm use case tạo tài khoản Moderator & quản lý nhóm cộng đồng cho `usecase-admin.puml` và ghi chú ranh giới RBAC trong `system-architecture-deployment.puml`.
  - **Hoàn tất rà soát & vá đồng bộ (Phiên 1–2):** chuẩn hóa quyền `Guest / User` trên 3 API xem nhóm công khai, bổ sung cập nhật `groups.review_status = 'RESOLVED'` & đóng `OPEN` appeals khi Admin đình chỉ nhóm qua `PATCH /api/v1/admin/groups/{groupId}/status`, bổ sung trang `/moderation/audit-logs`, làm rõ phân luồng SSE theo 3 vai trò, sửa chú thích `posts.decision_version` trong `vikids-erd-21-tables.dbml` và thêm `legend bottom` gọn trong `usecase-overview.puml`.
- **Tệp thay đổi chính:**
  - `AGENTS.md`, `README.md`, `.agents/skills/vikids-code-review/SKILL.md`
  - `docs/architecture.md`, `docs/01-srs-and-use-cases.md`, `docs/02-business-flows.md`, `docs/04-api-contracts.md`, `docs/05-project-rules.md`, `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
  - `docs/diagrams/Database/vikids-erd-21-tables.dbml`, `docs/diagrams/Use Case/usecase-overview.puml`, `docs/diagrams/Use Case/usecase-user.puml`, `docs/diagrams/Use Case/usecase-moderator.puml`, `docs/diagrams/Use Case/usecase-admin.puml`, `docs/diagrams/Architecture/system-architecture-deployment.puml`
- **Kết quả kiểm thử / xác minh:**
  - Quét toàn bộ bộ tài liệu & sơ đồ: **0** tham chiếu cũ `Kế thừa RBAC` / `USER ⊂ MODERATOR ⊂ ADMIN` / `Public / User` còn sót lại.
  - Kiểm tra cú pháp `@startuml`/`@enduml`, khối `rectangle`/`legend` trên toàn bộ `14/14` tệp `.puml`: **PASS**.
  - Kiểm tra `git diff --stat`: chỉ thay đổi đúng bộ tài liệu & sơ đồ, không ảnh hưởng `V1`/`V2` hay mã nguồn hiện hành.
- **Bước tiếp theo:**
  - Tiếp tục triển khai `P2-03` (`V3__social_interactions_and_chat.sql`) và `P2-04`/`P2-05` (Spring Security & RBAC tách biệt tuyệt đối không kế thừa).

### [2026-12-22 14:10] — `P2-02 / DOC` — Khắc phục toàn bộ kết quả kiểm toán lần 2 (Phiên 1–4): `V2`, bộ tài liệu `.md` & sơ đồ `docs/diagrams/`
- **Phạm vi / Tầng:** `DB` / `DOC`
- **Đã hoàn thành:**
  - **Phiên 1 (`V2__social_moderation_core.sql`):** Sửa thứ tự `DROP CONSTRAINT ck_jobs_status` trước lệnh `UPDATE moderation_jobs SET status = 'FAILED_PERMANENTLY'` để tránh lỗi PostgreSQL `23514` khi nâng cấp trên dữ liệu sẵn có, và bổ sung `DROP INDEX IF EXISTS idx_jobs_status` trước khi tạo `idx_jobs_worker_poll` (giữ nguyên 100% `V1__init_schema.sql`).
  - **Phiên 2–3 (Đồng bộ bộ đặc tả `docs/01`–`07`, `docs/architecture.md`, `AGENTS.md`, `.github/pull_request_template.md`, `.agents/skills/vikids-code-review/SKILL.md`):** Chuẩn hóa nhất quán toàn bộ chi tiết kiến trúc (sơ đồ ASCII `architecture.md`), Policy `v1.0` (tách nhánh OCR ảnh `0.70 <= ocr < 0.90` khỏi ảnh sạch + caption `HIGH`, quy tắc sửa `PUBLISHED_FLAGGED`), schema `V1`–`V5` (đủ index & cột `audit_logs`, Lớp 2 `sha256` chỉ khớp thực thể hiện đang `HIDDEN`), hợp đồng API `/api/v1/*` (`rawBody` khi `canEdit == true`, `DirectMessageResponse`, `ETag` mã băm mờ + RBAC trước `304`, `COALESCE` cho `USER`/`GROUP`/DM), xả hàng chờ Lớp 4 đóng `reports`/`appeals`, reset `report_count`/`priority_score` khi `RESTORE_GROUP` & Admin mở khóa `USER`, chống spam 5 lớp và quy trình review `SKILL.md`.
  - **Phiên 4 (Đồng bộ tối giản `docs/diagrams/` — giữ nguyên 100% layout, `<style>` và cấu trúc thư mục):**
    - *Database:* thêm `type: gin` cho `idx_users_username_trgm` và `idx_user_profiles_display_name_trgm` trong `vikids-erd-21-tables.dbml`; cập nhật `job_id <<FK,UK>>` (`erd-00`, `erd-02`), `direct_messages.media_id <<FK,UK>>` (`erd-02`), nhãn `friendships` (`low / high / requester`), `<<FK,UK1>>` khóa duy nhất tổ hợp trong `erd-01`, và chú thích đa hình `USER` trong `erd-02`.
    - *Sequence:* tách `App B` khỏi `Mod Web (Cổng 1)` và phân nhánh đầy đủ `HIGH` / `CRITICAL` / `LOW|REVIEW|UNKNOWN` chuẩn `RULE-S07` trong `seq-03`; bổ sung `/api/v1/`, `audit_logs` (Lớp 2), `Revision/Decision Guard`, tách mũi tên `Auto-Dispatch` về `DB` và `SSE` trong `seq-02`; chuẩn hóa `/api/v1/`, `200 OK`, `201 Created` (Appeal) và luồng `Mod → ModWeb → BE` trong `seq-04`/`seq-05`.
    - *Use Case:* bổ sung `legend bottom` nêu rõ kế thừa RBAC (`USER ⊂ MODERATOR ⊂ ADMIN`) trong `usecase-overview.puml` (bảo toàn 100% bố cục 4 cột sạch không đường chéo), chuẩn hóa nhãn `M_Log` trong `usecase-moderator.puml` và `U7` trong `usecase-user.puml`.
- **Tệp thay đổi chính:**
  - `backend/src/main/resources/db/migration/V2__social_moderation_core.sql`
  - `AGENTS.md`, `.github/pull_request_template.md`, `.agents/skills/vikids-code-review/SKILL.md`, `docs/architecture.md`, `docs/01-srs-and-use-cases.md` .. `docs/08-progress-log.md`
  - `docs/diagrams/Database/vikids-erd-21-tables.dbml`, `docs/diagrams/Database/erd-00..02.puml`, `docs/diagrams/Sequences/seq-02..05.puml`, `docs/diagrams/Use Case/usecase-overview.puml`, `docs/diagrams/Use Case/usecase-moderator.puml`, `docs/diagrams/Use Case/usecase-user.puml`
- **Kết quả kiểm thử / xác minh:**
  - `docker compose down -v; docker compose up -d --wait`: **PASS** (`vikids-postgres` healthy).
  - `cd backend; .\mvnw.cmd test`: **PASS** (`BUILD SUCCESS`, Flyway áp dụng sạch `V1` + `V2` trên PostgreSQL 16.16 trong `0.349s`, Hibernate `ddl-auto=validate` thành công, `ViKidsApplicationTests` 1/1 PASS).
  - Kiểm tra trực tiếp `psql`: đúng `12` bảng nghiệp vụ sau `V2`, `idx_jobs_status` đã bị xóa và thay bằng `idx_jobs_worker_poll`, `ck_jobs_status` hỗ trợ `FAILED_PERMANENTLY`.
  - Kiểm tra tự động toàn bộ tài liệu & sơ đồ: `V1__init_schema.sql` không đổi, `0` mẫu cũ sót lại, `0` broken Markdown links, `14/14` tệp `.puml` PASS cú pháp, `vikids-erd-21-tables.dbml` cân bằng (`47/47` `{}`, `300/300` `[]`), `git diff --stat -- docs/diagrams/`: `11 files changed, 50 insertions(+), 27 deletions(-)`.
- **Bước tiếp theo:**
  - Commit đợt chuẩn hóa kiểm toán lần 2 và tiếp tục `P2-03` (`V3__social_interactions_and_chat.sql`).

### [2026-12-22 10:25] — `P2-02 / DOC` — Khắc phục toàn bộ kết quả kiểm toán tài liệu, gia cố `V2` & đồng bộ sơ đồ `docs/diagrams/`
- **Phạm vi / Tầng:** `DB` / `DOC`
- **Đã hoàn thành:**
  - **Gia cố `V2__social_moderation_core.sql` (giữ nguyên 100% `V1__init_schema.sql`):**
    - Bổ sung `ai_analyses.source_scores_json` (`JSONB NOT NULL DEFAULT '{}'`), thay `idx_ai_analyses_job_id` bằng `UNIQUE INDEX uq_ai_analyses_job_id`, thêm CHECK `ck_ai_analyses_authority` / `ck_ai_analyses_toxicity` / `ck_ai_analyses_signals_array`.
    - Nới `audit_logs.reason` lên `VARCHAR(1000)` + `ck_audit_logs_reason_not_blank`; thêm `uq_mod_decisions_entity_version` và `ck_mod_decisions_tags_array` trên `moderation_decisions`.
    - Chuẩn hóa `ck_appeals_entity_type` về đúng 4 loại (`POST`, `COMMENT`, `DIRECT_MESSAGE`, `GROUP`) + `ck_appeals_resolved_complete`; thêm `ck_jobs_counters`, `idx_jobs_processing_lease`, bước backfill idempotent `user_profiles`, tie-breaker `id` trên `idx_posts_feed` / `idx_comments_post`, và `created_at` trên `idx_reports_entity_status`.
  - **Đồng bộ 100% bộ đặc tả (`AGENTS.md`, `README.md`, `docs/01`–`07`, `docs/architecture.md`, `.gitignore`):**
    - Khớp Schema 21 bảng (`user_profiles`), ERD Mermaid (nullable FK `|o--o{`, composite PK `,FK`), kế hoạch `V2`/`V3` (`conversations`/`groups.avatar_url VARCHAR(500)`, 7 loại `audit_logs.entity_type`, `uq_dm_sender_create_key`, `direct_messages.policy_version`, `OrphanMediaCleanupJob` loại trừ `direct_messages`).
    - Đồng bộ Policy v1.0 & luồng nghiệp vụ (`02-business-flows.md`, `01`, `05`, `architecture.md`): bổ sung ma trận Cache Eviction, sửa sơ đồ Sequence/State Machine (loại `"Mod tạm giữ"`, không đẩy ảnh `CRITICAL` vào hàng chờ Mod, thêm nhánh `PUBLISH_FLAGGED`/`RESTORE`/Lớp 2/4), khóa `PATCH`/`DELETE` khi `HELD_FOR_REVIEW`/`HIDDEN`, làm rõ OCR bài viết `>= 0.90` → `HELD_FOR_REVIEW`, Lớp 2 `sha256` chỉ khớp nội dung đang `HIDDEN`, DM rate limit (`30/p`, `<24h: 10/p`), worst-tier nhiều ảnh, Group Owner/privacy/`SUSPEND_GROUP` và xả hàng chờ Lớp 4 (`APPEALED`, text DM, Admin `SUSPENDED`).
    - Đồng bộ Giao kèo API (`04-api-contracts.md`): thêm `AI_SERVICE_UNAVAILABLE (503)`, `GET /api/v1/presets`, `GET /api/v1/users/{username}/posts`, `GET /api/v1/admin/groups`, chuẩn hóa `?q=`, `@Size`, lockout đăng nhập, RBAC-trước-ETag trên `/media/{id}`, Optimistic Locking (`expectedDecisionVersion`/`expectedContentRevision`) trên `/decision`, payload SSE `queue.item_updated`/`dm.message_received` và hợp đồng Internal AI.
    - Cập nhật `.gitignore` (whitelist `.agents/skills/vikids-code-review/`), `docs/06-project-structure.md`, `README.md` và `docs/07-implementation-tasks.md` (đánh dấu `[x] P2-02`, sắp xếp `P5-08` lên đầu Chặng 5).
  - **Đồng bộ dữ kiện trong `docs/diagrams/` (giữ nguyên 100% bố cục, trình bày, độ gọn và cấu trúc thư mục):** đổi tên `vikids-erd-20-tables.dbml` → `vikids-erd-21-tables.dbml` và cập nhật chính xác số bảng (`21 bảng`), cột/index mới và nhánh luồng trong `erd-00..02`, `system-architecture-deployment.puml`, `seq-01/02/04`.
- **Tệp thay đổi chính:**
  - `backend/src/main/resources/db/migration/V2__social_moderation_core.sql`
  - `.gitignore`, `AGENTS.md`, `README.md`, `docs/architecture.md`
  - `docs/01-srs-and-use-cases.md`, `docs/02-business-flows.md`, `docs/03-database-design.md`, `docs/04-api-contracts.md`, `docs/05-project-rules.md`, `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
  - `docs/diagrams/Database/vikids-erd-21-tables.dbml` (đổi tên từ `vikids-erd-20-tables.dbml`), `docs/diagrams/Database/erd-00..02.puml`, `docs/diagrams/Architecture/system-architecture-deployment.puml`, `docs/diagrams/Sequences/seq-01/02/04.puml`
- **Kết quả kiểm thử / xác minh:**
  - `docker compose down -v; docker compose up -d`: **PASS** (`vikids-postgres` healthy).
  - `cd backend; .\mvnw.cmd test`: **PASS** (`BUILD SUCCESS`, Flyway áp dụng `V1` + `V2` trên PostgreSQL 16.16 trong `0.362s`, Hibernate `ddl-auto=validate` thành công, `ViKidsApplicationTests` 1/1 PASS).
  - Kiểm tra trực tiếp `psql`: đúng `12` bảng nghiệp vụ sau `V2`, đầy đủ cột `ai_analyses.source_scores_json` (`jsonb`), `audit_logs.reason` (`varchar(1000)`), 9 constraint mới/cập nhật và 5 index mới/cập nhật.
  - Kiểm tra tự động tài liệu & liên kết: `0` broken Markdown links, `0` mẫu cũ sót lại, 5/5 tệp Sequence `.puml` cân bằng cú pháp, `V1__init_schema.sql` không đổi (`git diff` rỗng).
- **Bước tiếp theo:**
  - Tiếp tục `P2-03` (`V3__social_interactions_and_chat.sql` — 8 bảng, tổng 20 bảng sau `V3`) và `P2-04` (Spring Security, JWT, `UserEntity` + `UserProfileEntity`).

### [2026-12-22 09:42] — `P2-02 (Refactor)` — Tách bảng `user_profiles` (1–1) khỏi `users` kèm 4 trường hồ sơ mới & đồng bộ tài liệu 21 bảng
- **Phạm vi / Tầng:** `DB` / `DOC`
- **Đã hoàn thành:**
  - Tạo nhánh mới `refactor/split-user-profiles-v2` từ `dev` (bảo toàn 10 tệp `.puml` đã chỉnh sửa trước đó và **tuyệt đối không sửa `V1__init_schema.sql`**).
  - Cập nhật `backend/src/main/resources/db/migration/V2__social_moderation_core.sql` theo **Cách 1** (reset DB local) và chuẩn `.agents/skills/postgres-best-practices/`:
    - Xóa `display_name`, `bio`, `avatar_url` khỏi lệnh `ALTER TABLE users` (giữ gọn `users` với thông tin tài khoản, xác thực, RBAC và hàng chờ kiểm duyệt `review_status`, `report_count`, `priority_score`). *Lưu ý: giữ nguyên 7 cột từ `V1__init_schema.sql` (`users` không có `updated_at` ở `V1`, `updated_at` đặt ở `user_profiles`).*
    - Tạo mới bảng `user_profiles` (quan hệ 1–1, đủ **9 cột**: `user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE`, `display_name VARCHAR(100)`, `bio VARCHAR(500)`, `avatar_url VARCHAR(500)`, `cover_url VARCHAR(500)`, `grade_level VARCHAR(20)` CHECK 4 mức `PRIMARY`/`SECONDARY`/`HIGH_SCHOOL`/`UNIVERSITY`, `gender VARCHAR(20)` CHECK `UNSPECIFIED`/`MALE`/`FEMALE`, `interests JSONB NOT NULL DEFAULT '[]'::jsonb` CHECK `jsonb_typeof(interests) = 'array'`, `updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()`), nâng tổng sau `V2` từ 11 → **12 bảng** (tổng toàn hệ thống **21 bảng** sau `V4`/`V5`).
    - Xóa index gộp `idx_users_search_trgm` và thay bằng **2 GIN index `pg_trgm` tách biệt**: `idx_users_username_trgm` trên `users(username gin_trgm_ops)` và `idx_user_profiles_display_name_trgm` trên `user_profiles(display_name gin_trgm_ops)`.
  - Rà soát `backend/src/` (`main` & `test`): chưa có code `user/` hay test assert `11` bảng; không code vượt sang `P2-04`.
  - Đồng bộ toàn bộ 10 tài liệu thiết kế/quy tắc (`20` → `21 bảng`, thêm đặc tả `user_profiles`, preset whitelist cho `coverUrl`/`interests`, `gradeLevel` 4 mức, `gender`, giữ gọn `POST /api/v1/auth/register`, và quy định DTO Projection `JOIN` tường minh chỉ nạp `username`/`display_name`/`avatar_url` ở API danh sách tránh N+1 theo `RULE-P01`).
- **Tệp thay đổi chính:**
  - `backend/src/main/resources/db/migration/V2__social_moderation_core.sql`
  - `AGENTS.md`, `README.md`, `docs/architecture.md`, `docs/01-srs-and-use-cases.md`, `docs/02-business-flows.md`, `docs/03-database-design.md`, `docs/04-api-contracts.md`, `docs/05-project-rules.md`, `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `docker compose down -v; docker compose up -d`: **PASS** (`vikids-postgres` trạng thái `healthy`).
  - `cd backend; .\mvnw.cmd test`: **PASS** (`BUILD SUCCESS`, Flyway áp dụng sạch `V1` + `V2` trên PostgreSQL 16.16 trong `0.337s`, Hibernate `ddl-auto=validate` thành công, `ViKidsApplicationTests` 1/1 PASS).
  - Kiểm tra trực tiếp bằng `psql`:
    - `flyway_schema_history`: `version 1` (`init schema`, `t`), `version 2` (`social moderation core`, `t`).
    - Tổng số bảng nghiệp vụ (`public`, loại trừ `flyway_schema_history`): đúng **12 bảng** (`ai_analyses`, `appeals`, `audit_logs`, `comments`, `moderation_decisions`, `moderation_jobs`, `post_media`, `posts`, `reports`, `review_claims`, `user_profiles`, `users`).
    - `\d+ users`: không còn `display_name`/`bio`/`avatar_url`/`idx_users_search_trgm`; có đủ `review_status`, `report_count`, `priority_score`, `idx_users_moderation_queue`, `idx_users_username_trgm`.
    - `\d+ user_profiles`: đủ **9 cột**, PK `user_profiles_pkey`, FK `ON DELETE CASCADE` → `users(id)`, 3 CHECK constraints (`ck_user_profiles_grade_level`, `ck_user_profiles_gender`, `ck_user_profiles_interests_array`) và GIN index `idx_user_profiles_display_name_trgm`.
  - `git diff backend/src/main/resources/db/migration/V1__init_schema.sql`: rỗng (bảo toàn 100%).
  - Rà soát tham chiếu cũ trên 10 tài liệu (`11 bảng`, `idx_users_search_trgm`, `users.bio`, `users(username, display_name)`): **0** lỗi sót lại.
- **Bước tiếp theo:**
  - Tiếp tục `P2-03` (`V3__social_interactions_and_chat.sql` — 8 bảng, tổng 20 bảng sau `V3`) và `P2-04` (Spring Security, JWT, `UserEntity` + `UserProfileEntity` `@OneToOne`/`@MapsId`).

### [2026-12-18 15:52] — `P2-01` — Cài đặt Tailwind CSS, Design Tokens nền ViKids, UI dùng chung & `StatusBadge` 6 màu chuẩn
- **Phạm vi / Tầng:** `FE`
- **Đã hoàn thành:**
  - Xác nhận skill `ui-ux-pro-max` đã sẵn sàng tại `.agents/skills/ui-ux-pro-max/SKILL.md` và áp dụng định hướng giao diện sáng sủa, thân thiện, độ tương phản cao (`>= 4.5:1`) cho trẻ em/học sinh Việt Nam (ưu tiên tuyệt đối quy chuẩn `AGENTS.md` và `docs/*`).
  - Cài đặt **Tailwind CSS v4** (`tailwindcss`, `@tailwindcss/postcss`, `postcss`) cùng `lucide-react` vào `frontend/package.json` và cấu hình `frontend/postcss.config.mjs`.
  - Thiết lập bộ design tokens nền ViKids (màu chủ đạo Learning Blue `#2563eb`, nền xanh sáng `#f4f8ff`, điểm nhấn vàng/hồng thân thiện, font ưu tiên hiển thị rõ dấu tiếng Việt, focus-visible và `prefers-reduced-motion`) trong `frontend/src/app/globals.css`.
  - Xây dựng bộ component UI dùng chung theo đúng cây thư mục `docs/06-project-structure.md`:
    - `frontend/src/components/ui/StatusBadge.tsx`: đủ **6 trạng thái & 6 màu chuẩn** khớp 100% bảng Mục 10 `docs/04-api-contracts.md` (`PENDING_MODERATION`, `PUBLISHED`, `PUBLISHED_FLAGGED`, `HELD_FOR_REVIEW`, `HIDDEN`, `DELETED_BY_AUTHOR`).
    - `frontend/src/components/ui/Modal.tsx`, `EmptyState.tsx`, `Pagination.tsx` (khớp chuẩn `PageResponse` có `page` bắt đầu từ `1`).
    - `frontend/src/components/layout/Navbar.tsx`: khung thanh điều hướng nền responsive (sẵn sàng nối `useAuth` và menu ở `P2-11`).
  - Nâng cấp `frontend/src/app/layout.tsx` và `frontend/src/app/page.tsx` sang Tailwind CSS responsive trên Desktop/Mobile, giữ nguyên luồng kiểm tra kết nối 3 tầng (`/api/v1/health`) và sandbox thử nghiệm AI (`/api/v1/moderation/preview`), đồng thời bổ sung khu vực hiển thị trực quan bộ 6 màu `StatusBadge`.
- **Tệp thay đổi chính:**
  - `frontend/package.json`, `frontend/package-lock.json`, `frontend/postcss.config.mjs`
  - `frontend/src/app/globals.css`, `frontend/src/app/layout.tsx`, `frontend/src/app/page.tsx`
  - `frontend/src/components/layout/Navbar.tsx`
  - `frontend/src/components/ui/StatusBadge.tsx`, `frontend/src/components/ui/Modal.tsx`, `frontend/src/components/ui/EmptyState.tsx`, `frontend/src/components/ui/Pagination.tsx`
  - `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `cd frontend` → `npx tsc --noEmit`: **PASS** (0 lỗi TypeScript `strict: true`).
  - `cd frontend` → `npm run build`: **PASS** (Next.js 15.2.4 production build thành công, static routes sạch).
  - Xác nhận không chỉnh sửa `backend/`, `ai-service/` hay `V1__init_schema.sql`.
- **Bước tiếp theo:**
  - Thực hiện `P2-02` (Flyway `V2__social_moderation_core.sql`) hoặc `P2-11` (API client, Types, Auth & Navbar tích hợp).

### [2026-12-18 15:20] — `P1-05` — Bổ sung ghi chú định hướng mở rộng *Luồng trung gian xác minh tài khoản & thẻ học sinh* (Mục 5 — Ngoài phạm vi hiện tại)
- **Phạm vi / Tầng:** `DOC`
- **Đã hoàn thành:**
  - Bổ sung đồng bộ 1 ghi chú định hướng mở rộng sau đồ án vào **Mục 5 (`Ngoài phạm vi / Hướng phát triển tương lai`)** của `docs/01-srs-and-use-cases.md` và `docs/architecture.md` về **Luồng trung gian Xác minh tài khoản & Thẻ học sinh** (plug-in bật/tắt qua `vikids.registration.require-approval: false/true` trong `ViKidsProperties`, dữ liệu gồm họ tên, ngày sinh, trường/lớp, SĐT phụ huynh & ảnh thẻ học sinh; tách migration `V6__user_verification.sql` độc lập; lưu ảnh thẻ ở thư mục kín tách khỏi `post_media` + `Encryption at Rest` + **Zero-Retention PII** xóa cứng ngay sau khi Duyệt/Từ chối; tái sử dụng khung Moderator `USER` + tab duyệt riêng + Rate Limit theo IP tại `/auth/register`).
  - Bảo toàn nguyên vẹn **20 bảng hiện hành (`V1`–`V5`)**, **8 Chặng**, **100% Publish-First**, **Advisory-Only AI**, **Khung mờ cứng ảnh `HIGH`**, **Chống spam 5 lớp**, **`RULE-S07`** và luồng đăng ký Chặng 2.
- **Tệp thay đổi chính (3 tệp):**
  - `docs/01-srs-and-use-cases.md`, `docs/architecture.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - `git status -s` & `git diff --stat`: xác nhận chỉ đúng 3 tệp tài liệu trên thay đổi, nội dung khớp 100% giữa `01-srs-and-use-cases.md` và `architecture.md`, không đụng vào `AGENTS.md`, `docs/02`–`docs/07`, `V1__init_schema.sql` hay mã nguồn.
- **Bước tiếp theo:**
  - Bắt đầu triển khai **Chặng 2** (`P2-01` / `P2-02`) theo `docs/07-implementation-tasks.md`.

### [2026-12-18 14:10] — `P1-05` — Đổi tên `docs/api-contracts.md` → `docs/04-api-contracts.md` & đồng bộ toàn bộ liên kết tham chiếu
- **Phạm vi / Tầng:** `DOC`
- **Đã hoàn thành:**
  - Dùng `git mv docs/api-contracts.md docs/04-api-contracts.md` để đồng bộ đánh số thứ tự `01` → `09` trong thư mục `docs/` (giữ nguyên 100% nội dung kỹ thuật và giữ nguyên các tệp không đánh số `docs/architecture.md`, `docs/git-workflow.md`).
  - Cập nhật đồng bộ toàn bộ đường dẫn tham chiếu `api-contracts.md` → `04-api-contracts.md` trên các tệp hiện hành trong repo (giữ nguyên lịch sử cũ trong `docs/08-progress-log.md`).
- **Tệp thay đổi chính:**
  - `docs/api-contracts.md` → `docs/04-api-contracts.md` (rename via `git mv`)
  - `AGENTS.md`, `README.md`, `docs/05-project-rules.md`, `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Xác nhận `docs/api-contracts.md` không còn tồn tại, `docs/04-api-contracts.md` đã có mặt và **0** tham chiếu cũ `api-contracts.md` (không có tiền tố `04-`) còn sót lại ở các tệp hiện hành.
- **Bước tiếp theo:**
  - Bắt đầu triển khai **Chặng 2** (`P2-01` / `P2-02`) theo `docs/07-implementation-tasks.md`.

### [2026-12-18 13:55] — `P1-05` — Bổ sung `ProfanityMasker` che nhanh `***` ở tầng DTO & Chốt đóng băng đặc tả (Spec Freeze) trước Chặng 2
- **Phạm vi / Tầng:** `DOC` / `BE`
- **Đã hoàn thành:**
  - **Bổ sung đặc tả `common/ProfanityMasker.java` (DTO-only display masking):**
    - Che nhanh danh sách thu hẹp ~20–30 từ chửi thề thô tục nặng tuyệt đối (so khớp theo `word boundary`, không phân biệt hoa/thường; tuyệt đối không đưa các từ đa nghĩa/theo ngữ cảnh như *chó, điên, chết, ngu...* — nhường AI Chặng 4 xử lý) thành `***` **chỉ tại bước dựng DTO trả về cho `USER`/`GUEST`** (Feed, Chi tiết bài viết, Bình luận ở `P2-08`, Tin nhắn `DIRECT`/`GROUP` & payload SSE `dm.message_received` ở `P2-10`) nhằm bảo vệ trẻ em ngay trong khoảng trễ 1–3 giây của *Publish-First*.
    - Hỗ trợ bật/tắt qua `ViKidsProperties` (`vikids.profanity-mask.enabled: true`) để tiện kiểm thử.
    - **Nguyên tắc lưu trữ bất biến:** Tuyệt đối không ghi đè `***` vào PostgreSQL (`posts.body`, `comments.body`, `direct_messages.body` luôn lưu nguyên bản gốc); mọi luồng gửi sang `ai-service` (`ModerationWorker`, `ContextBuilderService`) và mọi API `MODERATOR`/`ADMIN` (`/api/v1/moderation/**`, `/api/v1/admin/**`, `audit_logs`) luôn sử dụng nguyên văn bản gốc chưa che.
  - **Chốt đóng băng đặc tả (Spec Freeze):** Toàn bộ bộ tài liệu kiến trúc, SRS, luồng nghiệp vụ, CSDL (**20 bảng, Flyway `V1`–`V5`**, không sửa `V1__init_schema.sql`), API contracts, quy tắc kỹ thuật, cây thư mục và lộ trình **8 Chặng** (gồm **100% Publish-First**, **Advisory-Only AI**, **Khung mờ cứng ảnh `HIGH`**, **Chống spam 5 lớp trên Spring Cache** và **`ProfanityMasker` tầng DTO**) đã đồng bộ 100% và đóng băng đặc tả, sẵn sàng bước sang triển khai Chặng 2.
- **Tệp thay đổi chính (6 tệp):**
  - `AGENTS.md`, `docs/02-business-flows.md`, `docs/05-project-rules.md`, `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Tự rà soát toàn văn 6 tệp đã sửa: **0** chỗ cho phép ghi đè `***` vào DB hay gửi bản đã che sang `ai-service` / `MODERATOR` / `ADMIN`; đồng bộ 100% `common/ProfanityMasker.java`, cờ `vikids.profanity-mask.enabled: true`, **20 bảng (`V1`–`V5`)**, **8 Chặng**, **100% Publish-First**, **Advisory-Only AI**, **Khung mờ cứng ảnh `HIGH`** và **Chống spam 5 lớp**.
- **Bước tiếp theo:**
  - Bắt đầu triển khai **Chặng 2** (`P2-01` Tailwind CSS & UI nền / `P2-02` Flyway `V2__social_moderation_core.sql`) theo `docs/07-implementation-tasks.md` và quy tắc cài skill tự động `RULE-W02`.

### [2026-12-18 11:25] — `P1-05` — Bổ sung cơ chế Chống spam 5 lớp bảo vệ Hàng chờ Kiểm duyệt viên 24/7 (Spring Cache — giữ nguyên 20 bảng, V1–V5, 8 Chặng)
- **Phạm vi / Tầng:** `DOC` / `DB` / `BE`
- **Đã hoàn thành:**
  - **Bảo toàn nguyên vẹn kiến trúc lõi:** Giữ nguyên **20 bảng CSDL** (không thêm bảng mới, không sửa `V1__init_schema.sql`), **Flyway `V1`–`V5`**, **8 Chặng**, **100% Publish-First**, **Advisory-Only AI** (khóa tạm `429` chỉ hạn chế tốc độ ngắn hạn trong Cache; khóa tài khoản thật `SUSPEND_USER` vẫn do Moderator/Admin quyết định) và nguyên tắc không tự ẩn bài/khóa tài khoản khi bị báo cáo. Toàn bộ bộ đếm chạy trên **Spring Cache (`Caffeine` Chặng 2 → `Redis 7` Chặng 8)**, chỉ bổ sung thêm duy nhất **1 index `post_media(sha256_checksum)`** trong `V2__social_moderation_core.sql`.
  - **Đồng bộ đủ 5 lớp Chống spam:**
    1. **Lớp 1 — Rate Limit phân tầng theo `(userId, actionType)` & tuổi tài khoản (`users.created_at < 24h`):** `POST /posts` (`5/10p`, `<24h`: `2/10p`), `POST /comments` (`15/p`, `<24h`: `5/p`), `POST /media/upload` (`10/10p`, `<24h`: `3/10p`), `POST /reports` (`10/giờ`), `POST /appeals` (`3/ngày`) → vượt ngưỡng trả ngay `429 TOO_MANY_REQUESTS` kèm header `Retry-After` (không ghi DB, không tạo `ModerationJob`).
    2. **Lớp 2 — Chống lặp văn bản & Chặn lại ảnh đã từng kết luận vi phạm:** Chuẩn hóa `body` Post/Comment → `SHA-256` lưu `dup:{userId}:{entityType}:{hash}` (TTL `5–10p`, lặp `>= 2–3 lần` → `429` + `Retry-After`); với ảnh, `ModerationWorker` tra cứu index `post_media(sha256_checksum)` — nếu trùng ảnh đã từng bị Moderator chốt `HIDE` hoặc AI chốt `CRITICAL` thì bỏ qua gọi AI Service, đặt ngay `HIDDEN` + `NOT_REQUIRED` + `audit_logs` + SSE gỡ tức thì.
    3. **Lớp 3 — Phạt nguội Strike Cooldown trong Cache (`strike:{userId}`):** Tăng khi `PolicyEngine` chấm `HIGH`/`CRITICAL` hoặc Moderator chốt `HIDE`: `>= 3 lần / 30 phút` → `cooldown:{userId}` khóa tạm đăng bài/bình luận/upload ảnh `15 phút` (`429` + `Retry-After`, vẫn đọc Feed & chat văn bản bình thường); `>= 5 lần / 24 giờ` → nâng lên `2 giờ` + tự động đặt `users.review_status = 'QUEUED'`, tính lại `priority_score` và kích hoạt `ModerationAutoAssignService`.
    4. **Lớp 4 — Tự động gom ca về `USER` & Xả hàng chờ hàng loạt khi `SUSPEND_USER`:** Khi 1 `userId` có `>= 5` mục đang `QUEUED` cùng lúc → tự động đẩy `USER` lên `QUEUED`; khi Moderator chốt `SUSPEND_USER` → tự động cập nhật hàng loạt toàn bộ bài viết, bình luận và tin nhắn ảnh đang `QUEUED`/`UNDER_REVIEW` của `author_id` sang `HIDDEN`, `review_status = 'RESOLVED'`, xóa toàn bộ `review_claims` liên quan, evict cache và ghi `audit_logs`.
    5. **Lớp 5 — Chống Report Flood & False Report:** Cập nhật công thức `PriorityScoreService` đặt trần báo cáo **`min(25 * effective_report_count, 100)`** (kết hợp kiểm tra tuổi tài khoản tối thiểu); theo dõi `false_report:{reporterId}` trong Cache (TTL `24h`) tăng mỗi khi Moderator chốt `APPROVE` — đạt `>= 5 lần / 24h` hạ trọng số báo cáo của tài khoản đó về `0` và giảm hạn mức gửi Report trong 24h.
- **Tệp thay đổi chính (9 tệp):**
  - `AGENTS.md`, `docs/architecture.md`, `docs/02-business-flows.md`, `docs/03-database-design.md`, `docs/api-contracts.md`, `docs/05-project-rules.md`, `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Quét toàn văn các tệp đặc tả: **0** công thức cũ còn dùng `25 * report_count` không có trần `min(..., 100)`; đồng bộ 100% đủ 5 lớp Chống spam, index `post_media(sha256_checksum)` trong `V2`, header `Retry-After` cho `429`, xả hàng chờ hàng loạt khi `SUSPEND_USER`, giữ nguyên **20 bảng (`V1`–`V5`)**, không sửa `V1__init_schema.sql`, **8 Chặng**, **100% Publish-First** và **Advisory-Only AI**.
- **Bước tiếp theo:**
  - Bắt đầu triển khai Chặng 2 (`P2-01` → `P2-02` → `P2-03` → `P2-04`) theo `docs/07-implementation-tasks.md` và `RULE-W02`.

### [2026-12-18 11:15] — `P1-05` — Thống nhất cơ chế "Làm mờ cứng + Đẩy ưu tiên kiểm duyệt" cho toàn bộ ảnh mức `HIGH` (Visual Safety & OCR trên cả Bài viết & Chat) và điều chỉnh ranh giới `RULE-S07` 2 cổng
- **Phạm vi / Tầng:** `DOC` / `BE` / `FE` / `MOB`
- **Đã hoàn thành:**
  - **Thống nhất xử lý mức `HIGH` cho TẤT CẢ ảnh người dùng upload (`post_media`):** Áp dụng đồng nhất cho cả **Ảnh trong Bài viết (`POST`, Feed & Nhóm cộng đồng)** lẫn **Ảnh trong Tin nhắn (`DIRECT_MESSAGE`, Chat 1–1 & Nhóm chat)** khi AI chấm `HIGH` ở **bất kỳ nhánh ảnh nào** — **Visual Safety (`0.70 <= visual_nsfw/visual_violence < 0.85`) HOẶC chữ OCR trên ảnh (`0.70 <= ocr / toxicity_score < 0.90`)**:
    - Chuyển ngay `visibility_status = 'HELD_FOR_REVIEW'` (không sửa enum/schema Flyway `V1`–`V5`, giữ nguyên **20 bảng** và **8 Chặng**) và đặt **`review_status = 'QUEUED'`**.
    - Tính `priority_score` qua `PriorityScoreService` với **`W_tier = 60` (`HIGH`)** (`view_count` theo bài viết với `POST`, `view_count = 0` với `DIRECT_MESSAGE`) và kích hoạt ngay `ModerationAutoAssignService` (`queue.item_assigned`) giao Moderator đang `ON_DUTY`.
    - Tách rạch ròi với nội dung thuần văn bản: chỉ giữ `PUBLISHED_FLAGGED` + `QUEUED` cho bài viết/bình luận **thuần văn bản** mức `HIGH` (`0.70–0.90` / repeated harassment).
  - **Thống nhất UI "Khung mờ cứng" (`HardBlurPlaceholder.tsx`) & Khóa chặt tầng Media (`GET /api/v1/media/{mediaId}`):**
    - Bổ sung 1 component dùng chung `HardBlurPlaceholder.tsx` trên cả Web (`frontend/src/components/ui/`) và Android (`mobile/src/components/ui/`) hiển thị *"Ảnh đang được kiểm duyệt viên ưu tiên kiểm tra"* (**tuyệt đối không có nút "Nhấn để xem"**; người nhận chat giữ nút **Báo cáo / Chặn**; trên Feed/Nhóm khi người khác F5 bài `HELD_FOR_REVIEW` vẫn ẩn hoàn toàn theo `RULE-S02`).
    - Backend khóa chặt `GET /api/v1/media/{mediaId}` trả **`403`/`404` cho mọi `User`/`Guest` (kể cả tác giả, người gửi hay người nhận mở trực tiếp qua DevTools)** trong suốt thời gian `HELD_FOR_REVIEW`/`HIDDEN`, chỉ mở tải lại khi Moderator chốt `APPROVE`. Chỉ UI Moderator (`MediaEvidenceViewer`) mới dùng làm mờ mềm mặc định (blur + nút "Nhấn để xem").
  - **Cập nhật ranh giới quyền riêng tư `RULE-S07` 2 cổng cho Chat (`DIRECT` & `GROUP`):**
    - Khi AI tự đẩy ảnh chat `HIGH` vào `QUEUED`, tại `GET /api/v1/moderation/DIRECT_MESSAGE/{id}` Moderator **chỉ thấy đúng 1 tin nhắn/ảnh bị gắn cờ đó (`contextMessages: []`, tuyệt đối KHÔNG mở cửa sổ 10 tin nhắn văn bản xung quanh)**.
    - Cửa sổ **10 tin nhắn ngữ cảnh** chỉ mở khi có thành viên chủ động gửi `Report` hoặc người gửi chủ động gửi `Appeal`.
    - Giữ nguyên Zero-Human-Eyes cho các nhánh còn lại: tin nhắn thuần văn bản không quét AI tự động; ảnh chat `LOW`/`REVIEW`/`UNKNOWN` giữ `PUBLISHED` + `NOT_REQUIRED`; ảnh chat `CRITICAL` (và ảnh bài viết Visual Safety `CRITICAL`) tự xóa mềm ngay `HIDDEN` + `NOT_REQUIRED` (không đẩy Moderator trừ khi `Appeal`).
  - **Chốt kết quả sau quyết định Moderator cho ca ảnh `HIGH` (Bài viết & Chat):** `APPROVE` → `PUBLISHED`, mở lại `GET /api/v1/media/{mediaId}`, evict cache (`POST`), SSE gỡ khung mờ cứng hiển thị lại ảnh gốc; `HIDE` → `HIDDEN`, giữ khóa `403`/`404`, evict cache (`POST`), SSE chuyển sang thẻ *"Ảnh đã bị ẩn do vi phạm tiêu chuẩn an toàn"* + nút **Gửi kháng nghị**.
  - **Bảo toàn nguyên vẹn:** 100% Publish-First, lọc từ cấm đồng bộ hồ sơ/tên nhóm, Avatar preset whitelist, `V1__init_schema.sql`, **20 bảng (`V1`–`V5`)**, **8 Chặng** và toàn bộ mã task hiện hành.
- **Tệp thay đổi chính (11 tệp):**
  - `AGENTS.md`, `README.md`, `docs/architecture.md`, `docs/01-srs-and-use-cases.md`, `docs/02-business-flows.md`, `docs/03-database-design.md`, `docs/api-contracts.md`, `docs/05-project-rules.md`, `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Quét đối chiếu toàn văn 10 tệp đặc tả (loại trừ lịch sử cũ trong `08-progress-log.md`): **0** tham chiếu cũ để ảnh chat `HIGH` ở `NOT_REQUIRED`, **0** tham chiếu cũ để ảnh OCR bài viết `HIGH` ở `PUBLISHED_FLAGGED`; đồng bộ 100% cơ chế khung mờ cứng (`HardBlurPlaceholder`), khóa `403`/`404` tại `GET /api/v1/media/{mediaId}`, ranh giới `RULE-S07` 2 cổng (chỉ xem 1 ảnh khi AI tự đẩy `HIGH`, mở 10 tin khi `Report`/`Appeal`), **20 bảng (`V1`–`V5`)** và **8 Chặng**.
- **Bước tiếp theo:**
  - Bắt đầu triển khai Chặng 2 (`P2-01` → `P2-02` → `P2-03` → `P2-04`) theo `docs/07-implementation-tasks.md` và `RULE-W02`.

### [2026-12-18 10:40] — `P1-05` — Bổ sung Moderator 24/7 kiểm soát Nhóm cộng đồng (`entityType = GROUP`, `SUSPEND_GROUP` / `RESTORE_GROUP` / `APPROVE`, giữ nguyên 20 bảng & `RULE-S07` cho Nhóm chat)
- **Phạm vi / Tầng:** `DOC` / `DB` / `BE` / `FE` / `MOB`
- **Đã hoàn thành:**
  - **Cơ sở dữ liệu (giữ nguyên 20 bảng, Flyway `V1`–`V5`, không sửa `V1`):**
    - Trong `V2__social_moderation_core.sql`: mở rộng `entity_type` trên `reports`, `review_claims`, `moderation_decisions`, `appeals`, `audit_logs` hỗ trợ đủ 5 loại (`'POST'`, `'COMMENT'`, `'DIRECT_MESSAGE'`, `'USER'`, `'GROUP'`); cập nhật 2 Partial Unique Index trên `reports` dùng chung cho cả `USER` và `GROUP`: `uq_reports_content_revision` (`WHERE entity_type NOT IN ('USER', 'GROUP')`) và `uq_reports_entity_open` (`WHERE entity_type IN ('USER', 'GROUP') AND status = 'OPEN'`, `content_revision = 0`).
    - Trong `V3__social_interactions_and_chat.sql` (bảng `groups`): mở rộng `status IN ('ACTIVE', 'ARCHIVED', 'SUSPENDED')`, bổ sung 3 cột `review_status`, `report_count`, `priority_score` và partial index `(review_status, priority_score DESC, created_at ASC) WHERE review_status IN ('QUEUED','UNDER_REVIEW','APPEALED')`.
  - **Luồng Báo cáo, Hàng chờ, Thẩm định & Kháng nghị cho Nhóm cộng đồng (`entityType = GROUP`):**
    - `POST /api/v1/reports` hỗ trợ `GROUP` (nút Báo cáo nhóm trên `/groups/[groupId]` cả Web & Android), không tự đình chỉ nhóm khi nhiều báo cáo (chống Report Bombing), tính `priority_score` với `W_tier = 25` (`70` khi `APPEALED`), `view_count = 0` và `age_minutes` / tie-break `created_at ASC` theo `MIN(reports.created_at)` của báo cáo `OPEN` (không dùng `groups.created_at`).
    - `GET /api/v1/moderation/queue?entityType=GROUP` (`contentRevision: 0`, `visibilityStatus: null`, `riskTier: null`, `viewCount: 0`), `GET /api/v1/moderation/GROUP/{groupId}` (xem toàn cảnh kể cả nhóm `PRIVATE` khi có Report/Appeal: thông tin nhóm, `reports`, thống kê bài bị `HIDDEN`/`HELD_FOR_REVIEW`, danh sách bài bị gắn cờ/ẩn gần đây và `auditLogs`).
    - `POST /api/v1/moderation/GROUP/{groupId}/decision` (`content_revision = 0`, `decision_version = COUNT(*) + 1`, bắt buộc `reason`): hỗ trợ 3 hành động **`APPROVE`** (đặt `RESOLVED`, đóng `OPEN` reports, reset `report_count = 0` & `priority_score = 0`), **`SUSPEND_GROUP`** (đặt `status = 'SUSPENDED'`, đóng `OPEN` reports, evict cache nhóm & Feed công khai, ẩn nhóm khỏi `GET /groups`, chặn mọi thao tác mới `403 FORBIDDEN`, ẩn toàn bộ bài/ảnh của nhóm khỏi Guest/User) và **`RESTORE_GROUP`** (khôi phục `status = 'ACTIVE'`).
    - `POST /api/v1/appeals`: cho phép Chủ nhóm (`OWNER`) gửi kháng nghị khi `groups.status = 'SUSPENDED'` (`entityType = GROUP`, `content_revision = 0`), khi `UPHELD` khôi phục `RESTORE_GROUP` (`ACTIVE`).
    - Giữ chặt ranh giới **`RULE-S07` (Zero-Human-Eyes Shield)**: cơ chế kiểm soát nhóm chỉ áp dụng cho Nhóm cộng đồng (`groups`); Moderator tuyệt đối không tự ý soi hay quản lý Nhóm chat (`conversations.type = 'GROUP'`).
- **Tệp thay đổi chính (9 tệp):**
  - `AGENTS.md`, `README.md`, `docs/01-srs-and-use-cases.md`, `docs/02-business-flows.md`, `docs/03-database-design.md`, `docs/api-contracts.md`, `docs/05-project-rules.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Quét toàn văn các tài liệu đặc tả: **0** tham chiếu cũ còn dùng tên index `uq_reports_user_open` (đã chuyển 100% sang `uq_reports_entity_open`); `entityType = GROUP`, `SUSPEND_GROUP`/`RESTORE_GROUP`/`APPROVE`, `groups.status = 'SUSPENDED'`, kháng nghị nhóm bởi `OWNER`, **20 bảng (`V1`–`V5`)**, **8 Chặng** (không thêm mã task mới) và ranh giới `RULE-S07` cho Nhóm chat đã đồng bộ 100%.
- **Bước tiếp theo:**
  - Bắt đầu triển khai Chặng 2 (`P2-01` → `P2-02` → `P2-03` → `P2-04`) theo `docs/07-implementation-tasks.md` và `RULE-W02`.

### [2026-12-18 10:25] — `P1-05` — Hoàn thiện đặc tả 3 phạm vi Tìm kiếm Nhóm cộng đồng & Tìm kiếm Thành viên Nhóm chat (`?q=`, tái sử dụng GIN `pg_trgm`)
- **Phạm vi / Tầng:** `DOC` / `DB` / `BE` / `FE` / `MOB`
- **Đã hoàn thành:**
  - **Tìm kiếm thành viên Nhóm chat:** Mở rộng `GET /api/v1/conversations/{conversationId}/members?q=&page=1&size=20` tái sử dụng GIN `pg_trgm` trên `users(username, display_name)`.
  - **Đủ 3 phạm vi tìm kiếm Nhóm cộng đồng (không thêm bảng/index mới):**
    1. **Tìm kiếm nhóm (`GET /api/v1/groups?q=&filter=all|joined&page=1&size=20`):** dùng GIN `pg_trgm` trên `groups(name)`, trả cả nhóm `PUBLIC` và `PRIVATE` nhưng nhóm `PRIVATE` **chỉ trả metadata cơ bản** (`id`, `name`, `description`, `avatarUrl`, `privacy`, `memberCount`, `membershipStatus`) để tìm và xin tham gia — tuyệt đối không lộ bài viết hay thành viên.
    2. **Tìm kiếm bài viết trong nhóm (`GET /api/v1/groups/{groupId}/posts?q=&page=1&size=20`):** tái sử dụng GIN `pg_trgm` trên `posts(body)`, khóa chặt RBAC nhóm `PRIVATE` và loại trừ chặn 2 chiều `BLOCKED`.
    3. **Tìm kiếm thành viên trong nhóm (`GET /api/v1/groups/{groupId}/members?status=APPROVED|PENDING&q=&page=1&size=20`):** tái sử dụng GIN `pg_trgm` trên `users(username, display_name)` (chỉ `OWNER` xem `PENDING`, chỉ thành viên `APPROVED` xem danh sách thành viên nhóm `PRIVATE`).
  - Cập nhật đồng bộ UI Web (`P2-13`, `P2-15` có thanh tìm kiếm nhóm, bài trong nhóm & thành viên Debounce `300–400ms`), Mobile Android (`P7-02`, `P7-04`) và test tích hợp (`P8-01`).
- **Tệp thay đổi chính (7 tệp bổ sung hoàn thiện bộ 11 tệp Phương án 3):**
  - `docs/01-srs-and-use-cases.md`, `docs/02-business-flows.md`, `docs/03-database-design.md`, `docs/api-contracts.md`, `docs/05-project-rules.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Quét toàn văn toàn bộ 11 tài liệu đặc tả: thống nhất **20 bảng** (`V1`–`V5`, **0** dòng ghi nhầm `"18 bảng"`), đủ 4 endpoint `?q=` cho nhóm cộng đồng & nhóm chat tái sử dụng GIN `pg_trgm`, nhóm `PRIVATE` chỉ trả metadata cơ bản khi tìm kiếm và bị khóa chặt ở Feed/Post/Comments/Members/Media + cấm Share `403`, giữ nguyên 2 Partial Unique Index trên `reports` và xóa sạch EXIF/GPS cho 100% ảnh upload.
- **Bước tiếp theo:**
  - Bắt đầu triển khai Chặng 2 (`P2-01` → `P2-02` → `P2-03` → `P2-04`) theo `docs/07-implementation-tasks.md` và `RULE-W02`.

### [2026-12-18 10:15] — `P1-05` — Tích hợp Phương án 3: Nhóm chat (`GROUP`) & Nhóm cộng đồng (`groups`, không giới hạn thành viên), nâng CSDL 18 → 20 bảng & chốt đồng bộ bảo mật/hiệu năng/UX
- **Phạm vi / Tầng:** `DOC` / `DB` / `BE` / `FE` / `MOB`
- **Đã hoàn thành:**
  - **Cơ sở dữ liệu (18 → 20 bảng, giữ nguyên Flyway `V1`–`V5`, không sửa `V1`):**
    - Mở rộng `conversations` (`type IN ('DIRECT','GROUP')`, `name`, `avatar_url`, `created_by`) & `conversation_participants` (`role IN ('OWNER','MEMBER')`, index `(user_id, conversation_id)` & `(conversation_id, joined_at ASC)`) trong `V3__social_interactions_and_chat.sql` để hỗ trợ **Nhóm chat (`GROUP` — 0 bảng mới)** dùng chung `direct_messages` (`entity_type = 'DIRECT_MESSAGE'`).
    - Thêm đúng 2 bảng Nhóm cộng đồng trong `V3`: **`groups`** (có GIN `pg_trgm` trên `groups(name)`) và **`group_members`** (index `(user_id, status)` & `(group_id, status, joined_at DESC)`), sau đó chạy `ALTER TABLE posts ADD COLUMN group_id UUID NULL REFERENCES groups(id)` + partial index `(group_id, visibility_status, created_at DESC) WHERE group_id IS NOT NULL` ngay trong `V3` (KHÔNG tạo FK sang `groups` ở `V2`).
  - **Nghiệp vụ, Bảo mật & Hiệu năng cho nhóm không giới hạn thành viên:**
    - **Nhóm chat (`GROUP`):** Không giới hạn tổng số thành viên, giới hạn batch mời tối đa `50` bạn bè `ACCEPTED`/lượt (+ Rate Limiting `429`); phân trang thành viên tại `GET /conversations/{id}/members`; `GET /conversations` chỉ trả `type`, `name`, `avatarUrl`, `memberCount`, `3–4` `previewParticipants`, `unreadCount`, `lastMessagePreview`; khi `OWNER` rời nhóm tự chuyển quyền theo `ORDER BY joined_at ASC`; khi A chặn (`BLOCKED`) B trong cùng nhóm chat, API tự ẩn tin nhắn của B với A bằng placeholder (*"Tin nhắn từ người bạn đã chặn"*) & không đẩy SSE của B cho A; bắn SSE chạy `@Async` ngoài `@Transactional` chỉ fan-out tới thành viên đang online; giữ nguyên Zero-Human-Eyes Shield (`RULE-S07`) cho ảnh trong cả `DIRECT` & `GROUP`.
    - **Nhóm cộng đồng (`groups`):** Tạo nhóm `PUBLIC`/`PRIVATE` (`name`/`description` kiểm duyệt từ cấm, `avatarUrl` preset whitelist), `OWNER` duyệt/gỡ thành viên, mời tối đa `50` bạn bè/lượt, sửa nhóm, xóa bài vi phạm nội quy (ghi `audit_logs`), tự chuyển `OWNER` khi rời nhóm hoặc `ARCHIVED` nếu là người cuối cùng; tái sử dụng 100% Publish-First + AI 3 trọng tâm + Mod 24/7; khóa chặt rò rỉ nhóm `PRIVATE` ở Feed/Post/Comments/Media, **cấm Share bài nhóm `PRIVATE` ra ngoài (`403 FORBIDDEN`)** và tuyệt đối không cache bài nhóm `PRIVATE` vào cache Feed công khai.
  - **Cập nhật API, Cây thư mục & Task List:** Bổ sung đầy đủ endpoint Nhóm chat (Mục 5.1) & Nhóm cộng đồng (Mục 5.2) trong `docs/api-contracts.md`, mở rộng `POST /posts` (`groupId`) & `PostResponse.group`; thêm `com.vikids.social.group/`, Web `/groups` & `/groups/[groupId]`, Mobile `(tabs)/groups.tsx` & `groups/[groupId].tsx` trong `docs/06-project-structure.md`; thêm mới `P2-14` `[BE]` và `P2-15` `[FE]` trong `docs/07-implementation-tasks.md` (không đổi mã task cũ `P2-01`..`P2-13`, `P3-*`..`P8-*`) và cập nhật `P2-03`, `P2-06`, `P2-07`, `P2-10`, `P2-13`, `P6-04`, `P7-02`..`P7-04`, `P8-01`, `P8-03`.
  - **Xác minh đồng bộ trọn bộ Phần 2:** Đảm bảo 2 Partial Unique Index trên `reports` (`uq_reports_content_revision` & `uq_reports_user_open`), `W_tier = 25` & `MIN(reports.created_at)` cho `USER`, strip 100% EXIF/GPS (kể cả `<= 5MB`), khóa `/moderation/preview` & `/actuator/metrics`, `nosniff`, SSE Heartbeat `25–30s`, `pg_trgm` (`posts`, `users`, `groups`), `unreadCount`, cap thụt lề 3 cấp và đồng hồ đếm ngược `leaseUntil` đã đồng bộ 100%.
- **Tệp thay đổi chính (11 tệp):**
  - `AGENTS.md`, `README.md`, `docs/architecture.md`, `docs/01-srs-and-use-cases.md`, `docs/02-business-flows.md`, `docs/03-database-design.md`, `docs/api-contracts.md`, `docs/05-project-rules.md`, `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Quét toàn văn 10 tài liệu đặc tả (`AGENTS.md`, `README.md`, `docs/*.md` trừ log lịch sử cũ): **0** tham chiếu cũ còn ghi `"18 bảng"`; thống nhất **20 bảng** (`V1`–`V5`), `posts.group_id` nằm trong `V3` sau `groups`, không giới hạn tổng số thành viên (batch `50`/lượt), phân trang thành viên, `@Async` SSE fan-out, khóa chặt nhóm `PRIVATE`, 2 Partial Unique Index trên `reports` và xóa sạch EXIF/GPS 100% ảnh.
- **Bước tiếp theo:**
  - Bắt đầu triển khai Chặng 2 (`P2-01` → `P2-02` → `P2-03` → `P2-04`) theo `docs/07-implementation-tasks.md` và `RULE-W02`.

### [2026-12-18 09:35] — `P1-05` — Đợt tinh chỉnh kỹ thuật cuối cùng trước Chặng 2 (Sửa 4 điểm SQL/logic `USER`, Strip 100% EXIF/GPS bảo vệ vị trí trẻ em, Gia cố Bảo mật, Index FK/`pg_trgm`, SSE Heartbeat & Tối ưu UX)
- **Phạm vi / Tầng:** `DOC` / `DB` / `BE` / `FE` / `MOB`
- **Đã hoàn thành:**
  - **Phần 1 — Sửa 4 lỗi kỹ thuật/SQL luồng Báo cáo Người dùng (`USER`) & `PriorityScoreService`:**
    1. Tách ràng buộc chống báo cáo trùng trên bảng `reports` thành đúng **2 Partial Unique Index tách biệt** (`uq_reports_content_revision` `WHERE entity_type <> 'USER'` và `uq_reports_user_open` `WHERE entity_type = 'USER' AND status = 'OPEN'` với `content_revision = 0`), xóa bỏ hoàn toàn ràng buộc `UNIQUE` toàn bảng không điều kiện để không dính lỗi `23505` khi tài khoản tái phạm ở đợt sau.
    2. Chốt trọng số nền cho `USER` bị báo cáo (`W_tier = 25`, `view_count = 0`), chốt **mốc tính `age_minutes` & tie-break `created_at ASC` bằng `MIN(reports.created_at)` của các báo cáo đang `OPEN`** (tuyệt đối không dùng `users.created_at`), và chốt quy ước JSON `items[]` của `GET /api/v1/moderation/queue` khi `entityType = "USER"` (`contentRevision: 0`, `visibilityStatus: null`, `riskTier: null`, `viewCount: 0`).
    3. Cho phép `NULL` trên `moderation_decisions.human_label`, `before_visibility`, `after_visibility` và chốt quy ước `content_revision = 0`, `decision_version = COUNT(*) + 1` theo `(entity_type, entity_id)` khi ghi quyết định & audit cho `USER`.
    4. Chốt đủ 2 nhánh quyết định cho `USER`: **`APPROVE`** đặt `review_status = 'RESOLVED'`, đóng `OPEN` reports, **đặt lại `users.report_count = 0` và `users.priority_score = 0`**; **`SUSPEND_USER`** (và Admin khóa `SUSPENDED`) ngoài evict cache hồ sơ user còn bắt buộc **đóng ngay toàn bộ kết nối SSE đang mở** của tài khoản vừa bị khóa.
  - **Phần 2 — Bảo vệ quyền riêng tư trẻ em (Strip 100% EXIF/GPS):** Cập nhật `ImageCompressionService` luôn chạy bước chuẩn hóa hướng EXIF orientation và **xóa sạch toàn bộ siêu dữ liệu EXIF / GPS / thông tin thiết bị cho 100% ảnh tải lên (kể cả ảnh `<= 5MB`)** để tuyệt đối không làm lộ tọa độ nhà/trường học của trẻ em; nếu vẫn `> 5MB` mới nén/resize xuống `<= 5MB`, rồi tính `sha256_checksum` trên tệp cuối.
  - **Phần 3 — Gia cố Bảo mật, Tối ưu Hệ thống & UX:**
    - Bảo mật: khóa `POST /api/v1/moderation/preview` (`@Profile({"local","dev"})` hoặc `MODERATOR`/`ADMIN`); Actuator chỉ mở công khai `/actuator/health`, khóa `/actuator/metrics` cho `ADMIN`/nội bộ; `GET /api/v1/media/{mediaId}` bắt buộc trả `X-Content-Type-Options: nosniff` + whitelist `Content-Type`; CORS whitelist origin từ env (cấm `*` kèm credentials) + Security Headers (`X-Frame-Options: DENY`, `Referrer-Policy`, CSP Next.js); chống User Enumeration + khóa tạm `5–15 phút` trong Cache sau `5–10` lần đăng nhập sai; giới hạn `@Size` đầu vào (`posts.body <= 5000`, tối đa `4` ảnh/bài, `comments/dm <= 2000`, `bio <= 500`, `reason <= 1000`); **chặn 2 chiều `BLOCKED`** trên `GET /api/v1/feed` & `GET /api/v1/posts/{postId}`.
    - Hệ thống: bổ sung đầy đủ index FK ở `V2` (`post_media(post_id)`, `post_media(uploader_id)`, `post_media(created_at) WHERE post_id IS NULL`, `posts(author_id, created_at DESC)`, `posts(shared_post_id) WHERE shared_post_id IS NOT NULL`, `reports(entity_type, entity_id, status)`), bật `pg_trgm` + GIN index trên `posts(body)` & `users(username, display_name)`; bổ sung **SSE Heartbeat `25–30s`**, giới hạn `5` kết nối SSE/user, Exponential Backoff auto-reconnect (xin ticket mới); `server.shutdown=graceful`, thread pool riêng cho `ModerationWorker` + backoff/circuit-breaker nhẹ khi AI lỗi liên tiếp.
    - UX: bổ sung `unreadCount` + `lastMessagePreview` trong `GET /api/v1/conversations` (không đổi schema DB); giới hạn thụt lề UI cây bình luận tối đa **3 cấp** (`visualDepth = min(depth, 3)`) kèm `@username` & *"Xem thêm X phản hồi"*; Optimistic UI (Like & gửi tin nhắn DM), Skeleton Loader, Debounce `300–400ms`, thông báo lỗi thân thiện học sinh; đồng hồ đếm ngược `leaseUntil` (`10 phút`, cảnh báo còn `2 phút`) & Quick Reason Chips trên màn hình Moderator (`P5-06`).
- **Tệp thay đổi chính (9 tệp):**
  - `AGENTS.md`, `docs/01-srs-and-use-cases.md`, `docs/02-business-flows.md`, `docs/03-database-design.md`, `docs/api-contracts.md`, `docs/05-project-rules.md`, `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Quét toàn văn toàn bộ tài liệu đặc tả (`AGENTS.md`, `docs/*.md` trừ log lịch sử cũ): `reports` chỉ dùng 2 Partial Unique Index (`uq_reports_content_revision` & `uq_reports_user_open`, **0** chỗ còn `UNIQUE` toàn bảng không điều kiện); `W_tier = 25` & `MIN(reports.created_at)` cho `USER`, strip 100% EXIF/GPS (kể cả `<= 5MB`), Index FK + `pg_trgm`, khóa `/moderation/preview` & `/actuator/metrics`, `nosniff`, SSE Heartbeat `25–30s`, `unreadCount`, cap thụt lề 3 cấp và đồng hồ đếm ngược `leaseUntil` đã đồng bộ 100%; giữ nguyên **18 bảng (`V1`–`V5`)** và **8 Chặng**.
- **Bước tiếp theo:**
  - Bắt đầu triển khai Chặng 2 (`P2-01` → `P2-02` → `P2-04`) theo `docs/07-implementation-tasks.md` và `RULE-W02`.

### [2026-12-18 09:20] — `P1-05` — Đồng bộ 4 điều chỉnh thiết kế trên toàn bộ 11 tài liệu (Bỏ tự ẩn ở `>= 3` báo cáo, Báo cáo Người dùng `USER` & Moderator khóa `USER`, Nén ảnh trung gian 2 lớp `20MB -> <=5MB`, Định hướng Mã hóa dữ liệu nhạy cảm)
- **Phạm vi / Tầng:** `DOC` / `DB` / `BE` / `FE` / `MOB`
- **Đã hoàn thành:**
  - **1. Bỏ cơ chế tự ẩn khi nhận `>= 3` báo cáo (Chống Report Bombing triệt để):** Xóa toàn bộ nhánh tự rút tạm `HELD_FOR_REVIEW` ở `>= 3` báo cáo trên sơ đồ trạng thái và quy tắc vận hành. Mọi báo cáo hợp lệ (`POST /api/v1/reports`) tuyệt đối không tự ẩn nội dung hay tự khóa tài khoản — chỉ tăng `report_count`, đẩy `review_status = QUEUED`, nâng `priority_score` (`+ 25 * report_count`) và kích hoạt `ModerationAutoAssignService` chia bài cho Moderator 24/7. Tự động rút tạm/xóa mềm chỉ áp dụng cho Policy Engine AI (Text/OCR `CRITICAL >= 0.90`, Visual Safety `HIGH 0.70–0.85` / `CRITICAL >= 0.85`).
  - **2. Báo cáo Người dùng (`entityType = USER`) & Moderator được khóa trực tiếp tài khoản `USER` thường (giữ nguyên 18 bảng):**
    - Mở rộng `users` trong `V2__social_moderation_core.sql` thêm `review_status`, `report_count`, `priority_score` + partial index hàng chờ; mở rộng `entity_type` gồm `'USER'` trên `reports`, `review_claims`, `moderation_decisions`, `audit_logs`; bổ sung Partial Unique Index `UNIQUE (entity_type, entity_id, reporter_id) WHERE entity_type = 'USER' AND status = 'OPEN'` (lưu `content_revision = 0` với `USER`).
    - Mở rộng `POST /api/v1/reports` (chặn tự báo cáo `400 VALIDATION_ERROR`), `GET /api/v1/moderation/queue?entityType=USER`, `GET /api/v1/moderation/USER/{userId}` (hồ sơ + `reports` + thống kê nội dung `HIDDEN` + `attack_events` vai trò `actor_user_id` + `auditLogs`) và `POST /api/v1/moderation/USER/{userId}/decision` (`SUSPEND_USER` / `APPROVE`, bắt buộc `reason`).
    - Rào chắn RBAC bắt buộc tại Backend: Moderator **chỉ được `SUSPEND_USER` tài khoản `role = 'USER'`** (cấm tự khóa chính mình hoặc khóa `MODERATOR`/`ADMIN` → `403 FORBIDDEN`), tự evict cache user, đóng `OPEN` reports, xóa `review_claims` và ghi `moderation_decisions` + `audit_logs`; Admin giữ toàn quyền khóa/mở mọi tài khoản.
  - **3. Nén ảnh tự động 2 lớp + Trần chống DoS `20MB` (không báo lỗi gián đoạn trải nghiệm khi ảnh `> 5MB`):**
    - Lớp 1 (Client): Web (`PostComposer.tsx`, `ChatWindow.tsx` dùng Canvas API / `browser-image-compression`) và Android (`expo-image-manipulator`) tự nén/resize ảnh `> 5MB` xuống `<= 5MB` (cạnh dài tối đa `2048px`).
    - Lớp 2 (Backend — `ImageCompressionService`): đặt trần cứng `spring.servlet.multipart.max-file-size=20MB` (chỉ trả `413` khi `> 20MB`), kiểm tra magic bytes MIME thực tế trước, chuẩn hóa hướng EXIF & tự nén/resize (`Thumbnailator`/`ImageIO`) xuống `<= 5MB`, rồi mới tính `sha256_checksum` trên tệp sau nén và lưu qua `MediaStorageService` (`post_media.file_size_bytes <= 5MB`).
  - **4. Định hướng Bảo mật & Mã hóa dữ liệu nhạy cảm (Mục 5 — Ngoài phạm vi / Hướng phát triển tương lai):** Bổ sung vào `docs/01-srs-and-use-cases.md` và `docs/architecture.md` lộ trình Encryption at Rest (`AES-256-GCM` + KMS/Vault cho `users.email`, `direct_messages.body`, `SSE-KMS` + Key Rotation cho ảnh), Encryption in Transit (HTTPS/TLS 1.3 + mTLS), và phân tích đánh đổi cân bằng giữa E2EE với Zero-Human-Eyes Shield (ưu tiên Encryption at Rest ngắn hạn, nghiên cứu E2EE + On-device Safety Scanning dài hạn).
- **Tệp thay đổi chính (11 tệp):**
  - `AGENTS.md`, `README.md`, `docs/architecture.md`, `docs/01-srs-and-use-cases.md`, `docs/02-business-flows.md`, `docs/03-database-design.md`, `docs/api-contracts.md`, `docs/05-project-rules.md`, `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Quét toàn văn 10 tài liệu đặc tả (`AGENTS.md`, `README.md`, `docs/*.md` trừ log lịch sử cũ): **0** đoạn còn mô tả `>= 3` báo cáo tự rút tạm `HELD_FOR_REVIEW`; quy tắc `entityType = USER` + rào chắn `role = 'USER'` (`403` trên self/`MODERATOR`/`ADMIN`), cơ chế nén ảnh 2 lớp (`20MB -> <= 5MB`), định hướng Mã hóa dữ liệu nhạy cảm, tổng số **18 bảng (`V1`–`V5`)** và **8 Chặng** đồng bộ 100%.
- **Bước tiếp theo:**
  - Bắt đầu triển khai Chặng 2 (`P2-01` → `P2-02` → `P2-04`) theo `docs/07-implementation-tasks.md` và `RULE-W02`.

### [2026-12-18 08:55] — `P1-05` — Chốt sạch 7 điểm đồng bộ cuối cùng trước Chặng 2 (SSE `moderation.updated`, Avatar Preset Whitelist, `/me/moderation-items` gồm DM, H2 vs PostgreSQL 16, `.github/` trùng, EXIF + `ENABLE_OCR`, Placeholder ảnh bị ẩn)
- **Phạm vi / Tầng:** `DOC` / `BE` / `AI` / `FE` / `MOB`
- **Đã hoàn thành:**
  - **`docs/api-contracts.md`:** Viết lại Mục 8 (`moderation.updated`) xóa hoàn toàn câu chữ cũ về *"phủ lớp mờ cảnh báo `PUBLISHED_FLAGGED` cho ảnh DM"*, đồng bộ tuyệt đối 2 nhánh `POST`/`COMMENT` và `DIRECT_MESSAGE` theo Policy `v1.0`; chốt `PATCH /api/v1/users/me` chỉ nhận `avatarUrl` thuộc bộ Avatar preset an toàn của hệ thống (whitelist tĩnh ở Backend, không lưu vào `post_media` tránh lọt ảnh NSFW/bạo lực & không bị `OrphanMediaCleanupJob` xóa sau `24h`); mở rộng `GET /api/v1/me/moderation-items` trả cả `DIRECT_MESSAGE` của chính người gửi bị `HELD_FOR_REVIEW`/`HIDDEN` kèm caption/thời gian tạo để hỗ trợ gửi `Appeal`.
  - **`docs/01-srs-and-use-cases.md`:** Đồng bộ Mục 1.4 khớp 100% 2 nhánh văn bản/OCR và ảnh Visual Safety (`HIGH` tạm ẩn `HELD_FOR_REVIEW` + `QUEUED`, `CRITICAL` tự xóa mềm `HIDDEN` + `NOT_REQUIRED`), đồng bộ UC-01 dùng Avatar preset an toàn.
  - **`README.md`:** Ghi rõ profile `local` (H2) chỉ dùng cho khung Base Project Chặng 1 (`V1__init_schema.sql`); từ **Chặng 2 trở đi** (`V2`–`V5` dùng Partial Index, `JSONB`, `FOR UPDATE SKIP LOCKED`) bắt buộc chạy PostgreSQL 16 bằng `docker compose up -d` và Testcontainers PostgreSQL khi test.
  - **`docs/06-project-structure.md`:** Xóa khối `├── .github/` bị lặp ở Mục 2.1, chỉ giữ 1 khối `.github/` đầy đủ (`pull_request_template.md` & `workflows/ci.yml`).
  - **`docs/05-project-rules.md`:** Bổ sung quy định Avatar preset whitelist (không nhận URL ngoài, không gắn vào `post_media`) tại `RULE-S05` & `RULE-S06`.
  - **`docs/07-implementation-tasks.md`:** Cập nhật `P2-04` (validate whitelist `avatarUrl` preset + từ cấm `displayName`/`bio`), `P2-08` (`/me/moderation-items` gồm `DIRECT_MESSAGE`), `P6-01` (chuẩn hóa hướng ảnh **EXIF orientation** trước khi OCR + cờ `ENABLE_OCR`), và `P6-05` / `P7-04` (quy cách **thẻ thông báo giữ chỗ placeholder** phân tách rõ phía người gửi kèm nút *Gửi kháng nghị* và phía người nhận/người xem kèm nút *Báo cáo / Chặn* nhanh, không làm mờ cho trẻ bấm xem).
  - **Chốt chuẩn ngưỡng Visual Safety hiện hành (tránh nhầm lẫn với các mục nhật ký lịch sử ngày 17/12):** **`0.35 / 0.70 / 0.85`** — `REVIEW` (`0.35–0.70`) giữ `PUBLISHED` + `QUEUED`; `HIGH` (`0.70–0.85`) tạm ẩn ngay `HELD_FOR_REVIEW` + `QUEUED`; `CRITICAL` (`>= 0.85`) tự xóa mềm ngay `HIDDEN` + `NOT_REQUIRED` (**tuyệt đối không làm mờ cho trẻ bấm xem**, chỉ làm mờ mặc định trên UI Moderator `MediaEvidenceViewer`).
- **Tệp thay đổi chính:**
  - `docs/api-contracts.md`
  - `docs/01-srs-and-use-cases.md`
  - `README.md`
  - `docs/06-project-structure.md`
  - `docs/05-project-rules.md`
  - `docs/07-implementation-tasks.md`
  - `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Quét toàn văn `docs/`, `AGENTS.md` và `README.md`: **0** đoạn còn sót "làm mờ cho người dùng/trẻ em bấm xem" hay "phủ lớp mờ cảnh báo `PUBLISHED_FLAGGED` cho ảnh DM"; hướng dẫn H2 ở `README.md` nhất quán tuyệt đối với PostgreSQL 16 từ Chặng 2; khối `.github/` trong Mục 2.1 của `docs/06-project-structure.md` chỉ xuất hiện đúng 1 lần; giữ nguyên 18 bảng CSDL, 8 Chặng, 4 nguồn `source_scores`, 8 thẻ `edge_case_tags` và `RULE-S07`.
- **Bước tiếp theo:**
  - Bộ tài liệu đã chốt sạch 100% — sẵn sàng bắt đầu triển khai Chặng 2 (`P2-01`, `P2-02`/`P2-03`).

### [2026-12-18 08:30] — `P1-05` — Bổ sung quy tắc xử lý ngữ cảnh giáo dục (Educational Contrast Prompts) giảm nhận diện nhầm cho nhánh Visual Safety
- **Phạm vi / Tầng:** `DOC` / `AI`
- **Đã hoàn thành:**
  - Cập nhật Mục 3.2 trong `docs/architecture.md`: bổ sung định hướng đưa nhóm prompt đối chứng mang tính giáo dục/an toàn (`"history textbook illustration ancient sword"`, `"museum artifact historical weapon"`, `"biology anatomy diagram textbook"`, `"medical chart human body educational"`) vào `CLIP`/`SigLIP` zero-shot trong `visual_safety.py` để phân biệt ảnh sách Lịch sử (vũ khí cổ/bảo tàng) và sách Sinh học (sơ đồ giải phẫu cơ thể người) với ảnh bạo lực/khiêu dâm thực tế.
  - Cập nhật task `P6-02` và `P6-03` trong `docs/07-implementation-tasks.md`: quy định rõ nhóm nhãn đối chứng giáo dục nhằm hạn chế `false_positive_ai` ở `P6-02`, và quy tắc gắn cờ `visual_safety_borderline` + `NEEDS_REVIEW` khi `visual_safety` ở vùng xám nhưng `caption_or_text`/`ocr_text` có ngữ cảnh học thuật/giáo dục (không độc hại) để đẩy hàng chờ Kiểm duyệt viên xác nhận (`QUEUED` / `HELD_FOR_REVIEW` theo đúng Policy `v1.0`).
  - Giữ nguyên tuyệt đối kiến trúc, 18 bảng CSDL, 5 mức ngưỡng `LOW`/`REVIEW`/`HIGH`/`CRITICAL`/`UNKNOWN`, giao kèo `api-contracts.md` và nguyên tắc bảo vệ trẻ em (không làm mờ cho trẻ bấm xem).
- **Tệp thay đổi chính:**
  - `docs/architecture.md`
  - `docs/07-implementation-tasks.md`
  - `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Đối chiếu chéo với `AGENTS.md`, `docs/02-business-flows.md` và `docs/api-contracts.md`: khớp 100% tín hiệu `visual_safety_borderline`, thẻ `false_positive_ai`, chế độ `advisory-only`, 5 mức Policy `v1.0` và chính sách không làm mờ ảnh trên giao diện trẻ em.
- **Bước tiếp theo:**
  - Bắt đầu Chặng 2 (`P2-01` và `P2-02`/`P2-03`).

### [2026-12-18 07:20] — `P1-05` — Chốt 5 điều chỉnh kỹ thuật trước Chặng 2 (lệch schema `V1`→`V2`, Partial Unique Index `moderation_jobs`, PostgreSQL Docker thay H2, dọn `domain/` & Appeal `decision_version = 1`)
- **Phạm vi / Tầng:** `DOC` / `DB` / `BE`
- **Đã hoàn thành:**
  - Bổ sung đầy đủ các `ALTER TABLE` còn thiếu trong đặc tả `V2__social_moderation_core.sql` (`03-database-design.md` & `P2-02` của `07-implementation-tasks.md`, không sửa `V1`):
    - `posts.body DROP NOT NULL` (cho bài chỉ ảnh/share không caption), đổi `DEFAULT` trên `posts`/`comments` sang `visibility_status = 'PUBLISHED'` và `review_status = 'NOT_REQUIRED'`.
    - `ai_analyses`: thêm 5 cột thiếu từ `V1` (`entity_type`, `entity_id`, `content_revision`, `lexicon_version`, `threshold`), nới `ai_label` lên `VARCHAR(32)` và chuyển `signals_json` sang `JSONB`.
    - `audit_logs`: `ALTER COLUMN after_visibility DROP NOT NULL` (cho thao tác Admin không đổi trạng thái hiển thị) và nới `entity_type` lên `VARCHAR(32)`.
  - Đổi ràng buộc chống trùng job trên `moderation_jobs` sang **Partial Unique Index** `uq_jobs_active_revision ON moderation_jobs (entity_type, entity_id, content_revision) WHERE status IN ('QUEUED','PROCESSING','RETRY_WAIT')` để không văng lỗi `UNIQUE` khi tin nhắn DM có ảnh đã quét xong bị `Report` sau đó.
  - Chốt chạy migration `V2`–`V5` và test Chặng 2+ trực tiếp trên **PostgreSQL 16 Docker / Testcontainers PostgreSQL** (không chạy trên H2 do Partial Index & `JSONB`).
  - Ghi rõ việc gộp/xóa package `domain/` cũ của Chặng 1 sang `user/` & `post/` ở `P2-04`/`P2-06`, và làm rõ `POST /api/v1/appeals` hỗ trợ cả nội dung bị Policy Engine tự ẩn (`HELD_FOR_REVIEW`/`HIDDEN`) khi `decision_version = 1` chưa có bản ghi `moderation_decisions`.
- **Tệp thay đổi chính:**
  - `docs/03-database-design.md`
  - `docs/02-business-flows.md`
  - `docs/07-implementation-tasks.md`
  - `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Đối chiếu trực tiếp với `V1__init_schema.sql` và `application-local.yml`: không còn lệch cột/constraint hoặc xung đột `UNIQUE` trước khi viết `V2`.
- **Bước tiếp theo:**
  - Bắt đầu Chặng 2 (`P2-01` và `P2-02`/`P2-03`).

### [2026-12-18 07:15] — `P1-05` — Siết chặt Chính sách Ảnh Visual Safety (`CRITICAL` tự xóa mềm `HIDDEN`, `HIGH` tạm ẩn `HELD_FOR_REVIEW` chờ Mod xóa — bỏ làm mờ cho trẻ bấm xem)
- **Phạm vi / Tầng:** `DOC` / `BE` / `FE` / `MOB`
- **Đã hoàn thành:**
  - Siết chặt Policy Engine (`v1.0`) cho nhánh **Hình ảnh Visual Safety (NSFW / bạo lực)** nhằm loại bỏ cơ chế "làm mờ cho trẻ bấm xem" trên Feed và Chat:
    - **Bài viết công khai — Ảnh `CRITICAL` (`visual_nsfw >= 0.85` hoặc `visual_violence >= 0.85`):** Policy Engine **tự động xóa mềm ngay (`visibility_status = HIDDEN`, `review_status = NOT_REQUIRED`)**, phát SSE `moderation.updated` gỡ khỏi Feed tức thì, evict cache và chặn tải ảnh (`403`/`404`). Không đẩy vào hàng chờ bắt Moderator duyệt lại; chỉ lưu bằng chứng kín phục vụ `audit_logs` và mở cho Mod xem khi tác giả chủ động gửi `Appeal` nếu AI nhận nhầm.
    - **Bài viết công khai — Ảnh `HIGH` (`0.70 <= visual_nsfw/visual_violence < 0.85`):** Policy Engine **tạm ẩn ngay khỏi Feed (`HELD_FOR_REVIEW`, không làm mờ cho trẻ bấm xem)** và đẩy lên hàng chờ `QUEUED` để Moderator xem trên `MediaEvidenceViewer` rồi quyết định Xóa (`HIDE`) hay Khôi phục (`APPROVE`). *(Nhánh văn bản/OCR đơn thuần giữ nguyên: `HIGH` → `PUBLISHED_FLAGGED` + `QUEUED`, `CRITICAL` → `HELD_FOR_REVIEW` + `QUEUED`).*
    - **Tin nhắn 1–1 có ảnh (Zero-Human-Eyes Shield — `RULE-S07`):** Bỏ làm mờ cho bấm xem trong khung chat trẻ em: mức **`HIGH`** tự động **tạm ẩn (`HELD_FOR_REVIEW`)**, mức **`CRITICAL`** tự động **xóa mềm (`HIDDEN`)**, và cả hai đều **giữ `review_status = NOT_REQUIRED`** (tuyệt đối không tự đẩy lên hàng chờ Moderator trừ khi có `Report` hoặc `Appeal`).
    - **Lớp làm mờ mặc định (blur + nút mở xem):** Chỉ giữ lại trên **UI Kiểm duyệt viên (`MediaEvidenceViewer`)** để bảo vệ sức khỏe tinh thần nhân viên kiểm duyệt.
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
  - Đối chiếu chéo toàn bộ 11 tệp: không còn chỗ nào cho phép trẻ em bấm mở ảnh làm mờ ở mức `HIGH`/`CRITICAL` trên Feed hay Chat; giữ nguyên 18 bảng (`V1`–`V5`), 8 Chặng, `RULE-S07` (Zero-Human-Eyes) và khả năng `Appeal` + `audit_logs`.
- **Bước tiếp theo:**
  - Bắt đầu triển khai Chặng 2 (`P2-01` hoặc `P2-02`/`P2-03`).

### [2026-12-18 07:05] — `P1-05` — Chốt Chiến lược Tối ưu/Cache phân tầng & Bổ sung Bảo mật, Stranger DM Protection, Search và Observability
- **Phạm vi / Tầng:** `DOC` / `BE` / `AI` / `FE` / `OPS`
- **Đã hoàn thành:**
  - **Chiến lược Tối ưu & Cache phân tầng (`RULE-P01`):** Chốt mô hình dùng lớp trừu tượng **Spring Cache + Caffeine** từ Chặng 2 (`P2-04`, `P2-06` — khử trùng `POST /posts/{id}/view` 10–15 phút, JWT blacklist, profile cơ bản, `friendIds`/`blockedUserIds`, `policy_version`, `queue/stats` TTL ngắn; **tuyệt đối không cache DM & hàng chờ kiểm duyệt; evict ngay khi `CRITICAL`/Moderator ẩn nội dung**) và **nâng cấp sang Redis 7 ở Chặng 8 (`P8-04`)** kèm đo benchmark Trước/Sau (`EXPLAIN ANALYZE`, SQL query/request, P95 latency, Cache Hit Ratio qua Spring Boot Actuator). Bổ sung tránh `N+1` (DTO Projection/batch query), bật Gzip, `ETag` + `Cache-Control: private, must-revalidate` cho Media (giữ RBAC), HikariCP + HTTP Keep-Alive Pool (Chặng 3), và AI dedup/cache theo `(sha256_checksum, model_version)` / hash text + chạy song song OCR & Visual Safety (Chặng 4, 6).
  - **Bổ sung An toàn & Chống lạm dụng (giữ nguyên 18 bảng CSDL, 8 Chặng):**
    - **Stranger DM Protection (`RULE-S07`):** Chỉ **hai người dùng đã là bạn bè (`friendships.status = 'ACCEPTED'`) và không chặn nhau** mới được mở hội thoại và nhắn tin 1–1 (trả `403 FORBIDDEN` nếu chưa kết bạn).
    - **JWT Revocation & Đổi mật khẩu (`RULE-S04`):** Thu hồi/blacklist JWT trong Cache khi `logout` hoặc đổi mật khẩu (`PATCH /api/v1/auth/password`).
    - **Rate Limiting (`429`) & Chống Report Bombing (`RULE-S06`):** Giới hạn tần suất `login`, `register`, `upload`, `create`, `reports` + kiểm tra tuổi tài khoản tối thiểu khi tính lưới an toàn `>= 3` báo cáo; kiểm duyệt từ cấm/an toàn hồ sơ tại `PATCH /users/me`.
    - **Tách `MediaStorageService` interface & Dọn ảnh mồ côi (`RULE-S05`):** Chạy `OrphanMediaCleanupJob` hằng ngày xóa `post_media` chưa gắn Post/DM quá `24h`.
  - **Bổ sung UX & Vận hành:** Thêm tìm kiếm người dùng (`GET /api/v1/users/search?q=...`), lọc từ khóa Feed (`GET /api/v1/feed?...&q=...`), Correlation ID `X-Request-Id` xuyên suốt 3 tầng và GitHub Actions CI (`.github/workflows/ci.yml` ở Chặng 8).
  - **Chốt rõ Ngoài phạm vi / Hướng phát triển tương lai:** Đưa **Thông báo lưu trữ (Persistent Notifications — giữ gọn 18 bảng, dùng SSE + `/me/moderation`)**, Xác minh độ tuổi & Tài khoản Phụ huynh (Parental Control), Cảnh cáo leo thang tự động (Strike), Quên mật khẩu Email/SMS OTP và S3/MinIO vào Mục 5 của `01-srs-and-use-cases.md` & `architecture.md`.
- **Tệp thay đổi chính:**
  - `AGENTS.md`
  - `docs/architecture.md`
  - `docs/01-srs-and-use-cases.md`
  - `docs/02-business-flows.md`
  - `docs/api-contracts.md`
  - `docs/05-project-rules.md`
  - `docs/06-project-structure.md`
  - `docs/07-implementation-tasks.md`
  - `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Đối chiếu chéo toàn bộ 9 tệp tài liệu: giữ nguyên **18 bảng (`V1`–`V5`)**, **8 Chặng**, toàn bộ mã task (`P2-01`–`P8-05`) và toàn bộ bất biến an toàn (`Advisory-Only AI`, `Publish-First`, `RULE-S07` DM Privacy + Zero-Human-Eyes Shield).
- **Bước tiếp theo:**
  - Bắt đầu Chặng 2: `P2-01` (Tailwind CSS & `StatusBadge` trên `frontend/`), `P2-02` & `P2-03` (Flyway `V2` & `V3`), và `P2-04` (Auth, JWT Revocation, Spring Cache + Caffeine, `X-Request-Id`, `RateLimitFilter`, Actuator).

### [2026-12-17 16:30] — `P1-05` — Bổ sung Gửi Ảnh trong Tin nhắn 1–1 (`direct_messages`) & Lá chắn Không có Mắt Người (Zero-Human-Eyes Shield)
- **Phạm vi / Tầng:** `DOC` / `DB` / `BE` / `FE` / `MOB`
- **Đã hoàn thành:**
  - Thiết kế gọn nhẹ không tạo thêm bảng mới (giữ nguyên **18 bảng CSDL**, `V1`–`V5`, không sửa `V1`): tái sử dụng bảng `post_media` (`post_id` cho phép `NULL` khi vừa upload hoặc khi gắn vào DM) và bổ sung ở `V3__social_interactions_and_chat.sql` đúng 1 cột `direct_messages.media_id UUID NULL REFERENCES post_media(id)` kèm partial `UNIQUE` index `WHERE media_id IS NOT NULL`, cho phép `body` rỗng/`NULL` kèm `CHECK (NULLIF(BTRIM(body), '') IS NOT NULL OR media_id IS NOT NULL)`.
  - Đặc tả cơ chế **Zero-Human-Eyes Shield** bảo vệ trẻ em trong tin nhắn 1–1 mà vẫn giữ chặt `RULE-S07`:
    - Tin nhắn chỉ văn bản (`media_id IS NULL`): giữ nguyên cơ chế riêng tư, chỉ qua AI & Moderator khi bị `Report`.
    - Tin nhắn có ảnh (`media_id IS NOT NULL`): gửi & hiển thị ngay (`PUBLISHED`), tự động tạo `ModerationJob` gọi `/api/v1/moderate/multimodal` (OCR + Visual Safety NSFW/bạo lực); `LOW`/`REVIEW`/`UNKNOWN` giữ `PUBLISHED`; `HIGH` chuyển `PUBLISHED_FLAGGED` (tự phủ lớp làm mờ cảnh báo + nút Báo cáo/Chặn nhanh trên chat 2 bên qua SSE `moderation.updated`); `CRITICAL` tự rút sang `HELD_FOR_REVIEW` (ẩn ngay khỏi khung chat 2 bên qua SSE) — **luôn giữ `review_status = NOT_REQUIRED`**, tuyệt đối không tự đẩy lên hàng chờ Moderator khi chưa có `Report` hoặc `Appeal`.
  - Cập nhật giao kèo API: tái sử dụng 100% `POST /api/v1/media/upload`, mở rộng `POST /api/v1/conversations/{conversationId}/messages` nhận `{ "body", "mediaId" }` và trả `media`, `visibilityStatus`, `riskTier`; đặc tả RBAC cho `GET /api/v1/media/{mediaId}` với nhánh `direct_messages` (chặn Guest/User thứ 3, chặn người nhận khi `HELD_FOR_REVIEW`/`HIDDEN`, Moderator chỉ tải khi có `Report`/`Appeal`); giữ Video/Audio ở mục *Ngoài phạm vi / Hướng phát triển tương lai*.
  - Phân bổ đồng bộ vào các task hiện hành (`P2-02`, `P2-03`, `P2-07`, `P2-10`, `P2-13`, `P6-04`, `P6-05`, `P7-04`, `P8-01`, `P8-03`) mà không thay đổi mã task hay cấu trúc 8 Chặng.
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
  - Đối chiếu chéo toàn bộ 11 tệp: tổng số bảng vẫn **18 bảng** (`V1`–`V5`), **8 Chặng**, giữ nguyên `ViKids`, `com.vikids.social` và `.agents/skills/`; không có mâu thuẫn với `RULE-S07` (ảnh DM tự quét luôn giữ `review_status = NOT_REQUIRED` trừ khi có `Report`/`Appeal`); Video/Audio vẫn nằm trong mục *Ngoài phạm vi / Hướng phát triển tương lai*.
- **Bước tiếp theo:**
  - Bắt đầu Chặng 2: `P2-01` (nạp skill `.agents/skills/ui-ux-pro-max/`, cài Tailwind CSS & `StatusBadge` theo định vị ViKids) và `P2-02` / `P2-03` (viết Flyway `V2` & `V3` gồm `direct_messages.media_id`).

### [2026-12-17 15:20] — `P1-05` — Chuyển sang mô hình 100% Publish-First, bổ sung mức `CRITICAL` & Ưu tiên Hàng chờ theo Tác động (`priority_score`)
- **Phạm vi / Tầng:** `DOC` / `DB` / `BE` / `FE`
- **Đã hoàn thành:**
  - Chuyển toàn bộ luồng tạo/sửa bài viết (kể cả có ảnh, bài chia sẻ) và bình luận sang **100% Publish-First**: lưu ngay `visibility_status = 'PUBLISHED'` (hiển thị công khai lập tức, giữ `PENDING_MODERATION` trong enum/DB để tương thích ngược `V1`), đồng thời đẩy `ModerationJob (QUEUED)` + `AuditLog` trong cùng `@Transactional`; cập nhật State Machine khởi đầu tại `PUBLISHED`.
  - Mở rộng **Policy Engine (`policy_version = "v1.0"`)** thành **5 mức `risk_tier` (`LOW`, `REVIEW`, `HIGH`, `CRITICAL`, `UNKNOWN`)**: `LOW` giữ `PUBLISHED`/`NOT_REQUIRED`, `REVIEW` (`0.35–0.70` / mâu thuẫn ngữ cảnh / OCR) giữ `PUBLISHED`/`QUEUED`, `HIGH` (`0.70–0.90` text / `0.70–0.85` ảnh / repeated harassment) chuyển `PUBLISHED_FLAGGED`/`QUEUED` (AI không tự rút), **`CRITICAL`** (`toxicity_score >= 0.90` hoặc `visual_nsfw >= 0.85` hoặc `visual_violence >= 0.85`) tự động rút tạm sang `HELD_FOR_REVIEW` + `QUEUED` + SSE `moderation.updated` gỡ khỏi UI tức thì, `UNKNOWN` (lỗi AI) giữ `PUBLISHED`/`QUEUED`; giữ lưới an toàn `>= 3` báo cáo hợp lệ tự rút tạm sang `HELD_FOR_REVIEW`.
  - Chuyển sắp xếp hàng chờ kiểm duyệt (`queue`, `queue/next`, `ModerationAutoAssignService`) sang **`ORDER BY priority_score DESC, created_at ASC`** với công thức chuẩn `W_tier + (25 * report_count) + (10 * log2(view_count + 1)) + min(age_minutes * 0.2, 20)` (`W_tier`: `CRITICAL=75`, `APPEALED=70`, `HIGH=60`, `REVIEW=25`, `UNKNOWN=15`; `comments` kế thừa `posts.view_count`; `direct_messages` dùng `view_count = 0`).
  - Cập nhật thiết kế DB (giữ nguyên **18 bảng**, không sửa `V1`): ở `V2` drop & tạo lại CHECK constraint `risk_tier` chấp nhận `'CRITICAL'` trên `posts`/`comments`, thêm `view_count` (`posts`), `report_count`, `priority_score` và index `(review_status, priority_score DESC, created_at ASC)`; ở `V3` thêm `report_count`, `priority_score` và `risk_tier` có `'CRITICAL'` cho `direct_messages`.
  - Bổ sung `POST /api/v1/posts/{postId}/view` (khử trùng `userId`/IP trong `10–15 phút`), trường `viewCount` ở `PostResponse`, các trường `priorityScore`/`viewCount`/`reportCount` ở `GET /api/v1/moderation/queue`, thêm `PriorityScoreService.java` vào `docs/06-project-structure.md` và đồng bộ các task Chặng 2, 3, 5, 6, 7.
  - Tinh chỉnh kỹ thuật trước Chặng 2: chuẩn hóa toàn bộ đường dẫn `RULE-W02` về `.agents/skills/` (khớp `.gitignore` & `docs/06-project-structure.md`), bổ sung cơ chế chống đóng băng `age_minutes` (job `@Scheduled` mỗi `5 phút` hoặc tính động trong `ORDER BY`), gỡ phụ thuộc ngược giữa `P2-06` (`POST /view` tăng nguyên tử `view_count`) với `P3-05` (nối `PriorityScoreService`), và mở rộng `P8-01` kiểm chứng `CRITICAL`, `priority_score DESC` & `ON_DUTY`/Auto-Dispatch.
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
  - Quét toàn văn 11 tệp (gồm cả `README.md`): không còn đoạn nào mô tả bài/bình luận mới treo ở `PENDING_MODERATION` hay bị rút ngay ở ngưỡng `>= 0.35`, và mọi chỗ nói về thứ tự hàng chờ đều thống nhất theo `priority_score DESC, created_at ASC`; giữ nguyên 18 bảng CSDL (`V1`–`V5`), `ViKids`, `com.vikids.social` và 8 Chặng.
- **Bước tiếp theo:**
  - Bắt đầu Chặng 2: `P2-01` (kiểm tra/cài skill `ui-ux-pro-max`, cài Tailwind CSS & `StatusBadge` theo định vị ViKids) và `P2-02` / `P2-03` (viết Flyway `V2` & `V3` có `CRITICAL`, `view_count`, `report_count`, `priority_score`).

### [2026-12-17 15:00] — `P1-05` — Bổ sung cơ chế Trạng thái Đang trực (`ON_DUTY` / `OFF_DUTY`) & Tự động Chia bài Kiểm duyệt (Auto-Dispatch) ở Chặng 5
- **Phạm vi / Tầng:** `DOC` / `DB` / `BE` / `FE`
- **Đã hoàn thành:**
  - Thiết kế gọn nhẹ không tạo thêm bảng lịch trực (giữ nguyên **18 bảng CSDL**, không sửa `V1`–`V4`): bổ sung Flyway **`V5__moderator_duty_status.sql`** thêm 2 cột `is_on_duty BOOLEAN NOT NULL DEFAULT FALSE`, `duty_updated_at TIMESTAMPTZ` và partial index `(is_on_duty, duty_updated_at) WHERE role = 'MODERATOR' AND status = 'ACTIVE'` trên bảng `users`; lưu giới hạn `maxConcurrentClaims` (mặc định `3`) qua properties Backend.
  - Đặc tả **cơ chế kiểm soát trạng thái Đang trực 3 lớp (chống treo bài)**: (1) Moderator chủ động bật/tắt `PATCH /api/v1/moderation/me/duty` (tắt nhả ngay toàn bộ `review_claims`, khôi phục `previous_review_status` và chia lại); (2) tự động đặt `is_on_duty = false` + nhả `review_claims` khi `POST /api/v1/auth/logout` hoặc mất kết nối SSE quá `2–3 phút`, kết hợp `lease_until = +10 phút`; (3) Admin giám sát danh sách đang trực qua `queue/stats` & `/admin/users`, tắt cưỡng bức qua `PATCH /api/v1/admin/users/{userId}/duty` (bắt buộc `reason`, ghi `audit_logs`) và tự tắt trực khi `SUSPENDED` hoặc thu hồi vai trò `MODERATOR`.
  - Đặc tả thuật toán Auto-Dispatch (`ModerationAutoAssignService.java`): chạy `@Scheduled` mỗi `10–15 giây` + kích hoạt ngay khi có mục mới vào `QUEUED`/`APPEALED` hoặc Moderator bật `ON_DUTY`, chọn **Least-Loaded / Round-Robin**, khóa bằng `FOR UPDATE SKIP LOCKED`, tái sử dụng `review_claims` và phát sự kiện SSE **`queue.item_assigned`**; bổ sung `POST /api/v1/moderation/queue/next` kéo mục kế tiếp không bị `409 CLAIM_CONFLICT`.
  - Cập nhật UI Moderator (`DutyToggle.tsx`, tab *"Được giao cho tôi"*, nút *"Nhận mục tiếp theo"*) và bổ sung tài khoản seed mẫu **`mod2`** (`mod2@vikids.local`) song song `mod1` trong `docs/api-contracts.md` và `DevDataSeeder` (`P2-05`).
- **Tệp thay đổi chính:**
  - `AGENTS.md`
  - `docs/01-srs-and-use-cases.md`
  - `docs/02-business-flows.md`
  - `docs/03-database-design.md`
  - `docs/api-contracts.md`
  - `docs/06-project-structure.md`
  - `docs/07-implementation-tasks.md`
  - `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Đối chiếu chéo toàn bộ 8 tệp: khớp 100% tên cột (`is_on_duty`, `duty_updated_at`), 3 endpoint mới (`PATCH /api/v1/moderation/me/duty`, `POST /api/v1/moderation/queue/next`, `PATCH /api/v1/admin/users/{userId}/duty`), sự kiện SSE `queue.item_assigned`, `ModerationAutoAssignService.java`, `DutyToggle.tsx`, `mod2`, tổng số **18 bảng** và Flyway `V5__moderator_duty_status.sql`; giữ nguyên thương hiệu `ViKids` và `com.vikids.social`.
- **Bước tiếp theo:**
  - Bắt đầu Chặng 2: `P2-01` (kiểm tra/cài skill `ui-ux-pro-max`, cài Tailwind CSS & `StatusBadge` theo định vị ViKids) và `P2-02` / `P2-03` (viết Flyway `V2__social_moderation_core.sql` & `V3__social_interactions_and_chat.sql`).

### [2026-12-17 11:42] — `P1-05` — Đổi tên thương hiệu sang **ViKids** (Mạng xã hội an toàn dành cho trẻ em Việt Nam) & Đồng bộ toàn bộ tài liệu, Base Project
- **Phạm vi / Tầng:** `DOC` / `BE` / `AI` / `FE` / `OPS`
- **Đã hoàn thành:**
  - Chuyển đổi toàn bộ tên thương hiệu dự án từ `ShieldVI` (`ShieldVI Platform`) sang **`ViKids`** (`ViKids Platform`), cập nhật nhất quán định vị sản phẩm là **Mạng xã hội an toàn dành cho trẻ em Việt Nam** (bảo vệ trẻ em khỏi ngôn từ độc hại, bắt nạt mạng lặp lại, hình ảnh/meme chứa chữ phản cảm, nội dung NSFW & bạo lực nhờ AI đa phương thức theo ngữ cảnh và đội ngũ Kiểm duyệt viên người Việt 24/7).
  - Đồng bộ toàn bộ **13 tệp tài liệu & quy trình** (`AGENTS.md`, `README.md`, `.github/pull_request_template.md`, `docs/architecture.md`, `docs/01`–`08`, `docs/api-contracts.md`, `docs/git-workflow.md`), cập nhật email seed dev sang `@vikids.local`, biến thư mục lưu ảnh sang `VIKIDS_STORAGE_DIR`, giữ nguyên 100% kiến trúc 4 khối, 18 bảng CSDL, 8 Chặng, 13 Use Cases, 4 nguồn `source_scores`, 8 thẻ `edge_case_tags`, 6 màu `StatusBadge`, mọi endpoint API và `RULE-W02`.
  - Di chuyển toàn bộ mã nguồn Java Backend từ `com.shieldvi.social` sang `com.vikids.social` (`ViKidsApplication`, `ViKidsProperties`, `ViKidsApplicationTests`, cập nhật `pom.xml`, `application*.yml`, `.env.example`, xóa thư mục cũ `com/shieldvi/`), **giữ nguyên tuyệt đối `V1__init_schema.sql`** để không lệch checksum Flyway.
  - Cập nhật đồng bộ cấu hình & định danh `vikids` / `ViKids` cho `docker-compose.yml` (`vikids-postgres`, `vikids-adminer`, `POSTGRES_DB/USER=vikids`), `ai-service/` (`app/main.py`, `app/config.py`, `.env.example`), và `frontend/` (`package.json`, `package-lock.json`, `src/app/layout.tsx`, `src/app/page.tsx`).
- **Tệp thay đổi chính:**
  - Nhóm tài liệu & quy trình (13 tệp): `AGENTS.md`, `README.md`, `.github/pull_request_template.md`, `docs/architecture.md`, `docs/01-srs-and-use-cases.md`, `docs/02-business-flows.md`, `docs/03-database-design.md`, `docs/api-contracts.md`, `docs/05-project-rules.md`, `docs/06-project-structure.md`, `docs/07-implementation-tasks.md`, `docs/08-progress-log.md`, `docs/git-workflow.md`.
  - Backend: `backend/pom.xml`, `backend/.env.example`, `backend/src/main/resources/application.yml`, `backend/src/main/resources/application-local.yml`, di chuyển 10 tệp Java sang `backend/src/main/java/com/vikids/social/**` và 1 tệp test sang `backend/src/test/java/com/vikids/social/ViKidsApplicationTests.java` (xóa thư mục `com/shieldvi/`).
  - AI Service, Frontend & Hạ tầng: `docker-compose.yml`, `ai-service/.env.example`, `ai-service/app/config.py`, `ai-service/app/main.py`, `frontend/package.json`, `frontend/package-lock.json`, `frontend/src/app/layout.tsx`, `frontend/src/app/page.tsx`.
- **Kết quả kiểm thử / xác minh:**
  - Quét toàn bộ workspace (trừ `.git/`, `node_modules/`, `target/`, `.venv/`): không còn sót `shieldvi` trong mã nguồn/cấu hình hiện hành; chỉ còn 1 dòng comment nguyên bản trong `V1__init_schema.sql` (giữ nguyên tránh lệch checksum Flyway) và lịch sử cũ của `docs/08-progress-log.md`.
  - Backend (`backend/`): `.\mvnw.cmd clean test` (chạy `com.vikids.social.ViKidsApplicationTests` với Flyway V1 + H2 `vikids` + Hibernate `ddl-auto=validate`) — **PASS** (`Tests run: 1, Failures: 0, Errors: 0`).
  - Frontend (`frontend/`): `npm run build` (`vikids-frontend@0.1.0`, Next.js 15.2.4) — **PASS**.
  - AI Service (`ai-service/`): môi trường `.venv` giai đoạn Base chưa cài `pytest` và chưa có thư mục `tests/` (kế hoạch `P8-02`); đã xác minh bằng `unittest` smoke test trên `.venv` kiểm tra `app.title`, `/health` (`service="vikids-ai-service"`), `verify_internal_token` (`vikids-...` & 401) và `moderate()` — **PASS**.
- **Bước tiếp theo:**
  - Bắt đầu Chặng 2: `P2-01` (kiểm tra/cài skill `ui-ux-pro-max`, cài Tailwind CSS & `StatusBadge` theo định vị ViKids) và `P2-02` / `P2-03` (viết Flyway `V2__social_moderation_core.sql` & `V3__social_interactions_and_chat.sql`).

### [2026-12-17 10:50] — `P1-05` — Bổ sung quy tắc `RULE-W02` (Just-in-Time Agent Skill Installation theo mốc Task)
- **Phạm vi / Tầng:** `DOC` / `OPS`
- **Đã hoàn thành:**
  - Bổ sung cơ chế **Just-in-Time Skill Installation (`RULE-W02`)** vào `AGENTS.md` (Bước 1.5 — Mục 5) và `docs/05-project-rules.md` (Mục 6.2): trước khi code các task kích hoạt, AI Agent tự kiểm tra `.agent/skills/<tên-skill>/SKILL.md` — nếu chưa có thì tự động tải/cài đúng thư mục skill từ GitHub (không tải thừa cả kho chứa), nếu đã có thì đọc và áp dụng ngay.
  - Chuẩn hóa **Bảng ánh xạ Mốc Task → Skill bắt buộc** tại `AGENTS.md` và `docs/07-implementation-tasks.md`, gắn ghi chú auto-install trực tiếp vào 5 mốc task: `P2-01` (`.agent/skills/ui-ux-pro-max/`), `P2-02` (`.agent/skills/postgres-best-practices/`), `P2-04` (`.agent/skills/java-springboot/`), `P4-06` (`.agent/skills/fastapi/`), và `P7-01` (`.agent/skills/expo/` & `.agent/skills/react-native-skills/`).
  - Chốt **Thứ tự ưu tiên (Override Rule)**: mọi chuẩn trong `AGENTS.md` và `docs/*` luôn ưu tiên cao hơn skill bên ngoài (giữ định dạng JSON lỗi `{ "error", "message", "timestamp" }`, 6 màu `StatusBadge`, cấu trúc thư mục `06-project-structure.md`, không sửa `V1__init_schema.sql`, giữ `advisory-only` AI, `RULE-S07` DM Privacy và ranh giới cấm Frontend/Mobile gọi `:8000`/`:5432`).
  - Thêm `.agent/skills/` vào `.gitignore` để không commit lẫn skill tải từ repo ngoài vào nhánh `feat/*` làm nhiễu review Pull Request.
- **Tệp thay đổi chính:**
  - `AGENTS.md`
  - `docs/05-project-rules.md`
  - `docs/07-implementation-tasks.md`
  - `.gitignore`
  - `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Đối chiếu chéo tên thư mục `.agent/skills/...` và 5 mã task (`P2-01`, `P2-02`, `P2-04`, `P4-06`, `P7-01`) giữa `AGENTS.md`, `docs/05-project-rules.md`, `docs/07-implementation-tasks.md` và `.gitignore` — khớp 100%, không cài skill sớm và chưa viết code Chặng 2.
- **Bước tiếp theo:**
  - Bắt đầu Chặng 2: `P2-01` (kiểm tra/cài skill `ui-ux-pro-max` tại `.agent/skills/ui-ux-pro-max/`, cài Tailwind CSS & `StatusBadge`) và `P2-02` / `P2-03` (kiểm tra/cài skill `postgres-best-practices`, viết Flyway `V2` & `V3`).

### [2026-12-17 10:45] — `P1-05` — Bổ sung Ứng dụng Di động Android (`mobile/`, React Native / Expo) & Đồng bộ 12 tài liệu
- **Phạm vi / Tầng:** `DOC` / `MOB`
- **Đã hoàn thành:**
  - Mở rộng tầng Client thành **2 ứng dụng ngang hàng** cùng kết nối vào **Spring Boot Social API (`:8080`)**: Web Frontend (`frontend/`, Next.js 15 — Social + Moderator 24/7 + Admin) và **Android Mobile App (`mobile/`, React Native + Expo + Expo Router + TypeScript + NativeWind — chuyên trải nghiệm Social người dùng cuối `USER` role)**.
  - Chốt chặt ranh giới bảo mật & kiến trúc cho `mobile/`: dùng chung 100% REST API hiện có với Web (`EXPO_PUBLIC_API_BASE_URL`: `http://10.0.2.2:8080/api/v1` cho Emulator / `http://<LAN_IP>:8080/api/v1` cho máy thật), lưu JWT trong `expo-secure-store`, chạy SSE foreground qua One-time SSE Ticket, **cấm** kết nối PostgreSQL (`:5432`), **cấm** gọi Python AI (`:8000`) hay chứa `AI_SERVICE_TOKEN`, và **không xây** Moderator/Admin Dashboard trên Android (ghi nhận Push Notification FCM & iOS ở mục *Ngoài phạm vi / Hướng phát triển tương lai*).
  - Bổ sung quy chuẩn code Mobile + lệnh kiểm thử DoD (`cd mobile` → `npx tsc --noEmit` và `npx expo export --platform android`), cây thư mục chi tiết **Mục 2.5 (`mobile/`)**, mở rộng lộ trình thành **8 Chặng** (thêm mới **Chặng 7** `P7-01`..`P7-05` `[MOB]` và chuyển Kiểm thử/Đóng gói/Báo cáo sang **Chặng 8** `P8-01`..`P8-05`), và cập nhật `docs/git-workflow.md` (scope `mobile`, tag `v0.7.0-phase7`, `v1.0.0-phase8`).
  - Bảo toàn nguyên vẹn **18 bảng CSDL** (`post_media` 12 cột gồm `visual_safety_json`), Flyway `V1`–`V4`, **4 nguồn `source_scores`** (`caption_or_text`, `ocr`, `visual_nsfw`, `visual_violence`) và **8 thẻ `edge_case_tags`**.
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
  - `docs/git-workflow.md`
- **Kết quả kiểm thử / xác minh:**
  - Đối chiếu chéo toàn bộ 12 tệp: số chặng thống nhất **8 Chặng**, ranh giới cấm `mobile/` gọi `:8000`/`:5432` và không xây Moderator/Admin trên Android nhất quán, giữ nguyên 18 bảng CSDL, 4 nguồn `source_scores` và 8 thẻ `edge_case_tags`.
- **Bước tiếp theo:**
  - Bắt đầu Chặng 2: `P2-01` (cài Tailwind CSS cho Frontend, áp dụng skill `ui-ux-pro-max`) và `P2-02` / `P2-03` (viết Flyway `V2__social_moderation_core.sql` & `V3__social_interactions_and_chat.sql`).

### [2026-12-17 10:42] — `OPS-01` — Tích hợp bộ skill UI/UX Pro Max (`v2.5.0`) vào Workspace Antigravity
- **Phạm vi / Tầng:** `FE` / `DOC` / `OPS`
- **Đã hoàn thành:**
  - Tích hợp chính thức skill **UI/UX Pro Max** từ `https://github.com/nextlevelbuilder/ui-ux-pro-max-skill` (`v2.5.0`) theo đúng cấu trúc Antigravity Workspace Skill tại `.agents/skills/`.
  - Cài đặt skill điều phối chính `.agents/skills/ui-ux-pro-max/` (gồm `SKILL.md` đã render đúng đường dẫn `.agents/skills/ui-ux-pro-max/scripts/search.py`, thư mục `data/` chứa 80 styles / 194 bảng màu / 74 cặp font / 141 UX guidelines / 23 stacks như Next.js & Tailwind, và thư mục `scripts/` chạy thuần Python 3 standard library).
  - Cài đặt đầy đủ 6 sub-skill đi kèm của gói (`banner-design`, `brand`, `design`, `design-system`, `slides`, `ui-styling`) vào `.agents/skills/` giống hệt hành vi của lệnh chính thức `uipro init --ai antigravity`.
  - Cập nhật cây thư mục dự án tại `docs/06-project-structure.md`.
- **Tệp thay đổi chính:**
  - `.agents/skills/ui-ux-pro-max/` (`SKILL.md`, `data/`, `scripts/`)
  - `.agents/skills/{banner-design,brand,design,design-system,slides,ui-styling}/`
  - `docs/06-project-structure.md`
  - `docs/08-progress-log.md`
- **Kết quả kiểm thử / xác minh:**
  - Chạy thử `python .agents/skills/ui-ux-pro-max/scripts/search.py "social network community moderation dashboard" --design-system -p "ShieldVI"` (PASS, sinh đầy đủ khuyến nghị Pattern/Style/Colors/Typography/Pre-delivery Checklist).
- **Bước tiếp theo:**
  - Bắt đầu Chặng 2: `P2-01` (cài Tailwind CSS cho Frontend, áp dụng skill `ui-ux-pro-max` để xây dựng Design System cho ShieldVI) và `P2-02` / `P2-03` (viết Flyway `V2__social_moderation_core.sql` & `V3__social_interactions_and_chat.sql`).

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
