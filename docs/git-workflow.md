# Quy trình Git, Phát hành & Backup/Rollback (Git Workflow Handbook)

Tài liệu này quy định **quy trình sử dụng Git chuẩn công ty phần mềm** áp dụng xuyên suốt dự án **ViKids Platform** (Mạng xã hội an toàn dành cho trẻ em Việt Nam), đồng bộ trực tiếp với [05-project-rules.md](05-project-rules.md), [07-implementation-tasks.md](07-implementation-tasks.md) và [08-progress-log.md](08-progress-log.md).

---

## 1. Chiến lược Nhánh (Branching Strategy)

Dự án áp dụng mô hình **Git Flow tinh gọn**: gồm **2 nhánh dài hạn** (`main`, `dev`) và các **nhánh công việc ngắn hạn**.

| Nhánh | Vai trò | Quy tắc bắt buộc |
| :--- | :--- | :--- |
| `main` | Bản ổn định / Release / Demo bảo vệ | **Cấm push trực tiếp.** Chỉ nhận merge từ `dev` (cuối mỗi Chặng) hoặc `hotfix/*` qua Pull Request, kèm gắn tag (`v0.1.0-phase1`, `v0.2.0-phase2`...). |
| `dev` | Nhánh tích hợp chính (Integration) | Luôn giữ trạng thái build/test xanh. Mọi nhánh công việc đều tách từ `dev` và mở PR merge ngược lại `dev`. |
| `feat/<tầng>-<tên>` | Phát triển tính năng mới theo task `P2-xx`..`P8-xx` | VD: `feat/fe-tailwind-setup`, `feat/db-flyway-v2-v3`, `feat/be-auth-jwt`, `feat/mob-expo-setup`. |
| `fix/<tầng>-<tên>` | Sửa lỗi phát hiện trên `dev` | VD: `fix/be-sse-ticket-expiry`, `fix/fe-comment-tree`. |
| `ml/<thí-nghiệm>` | Thử nghiệm dữ liệu & huấn luyện mô hình AI | VD: `ml/tfidf-svm-baseline`, `ml/visobert-vs-phobert`. |
| `docs/<chủ-đề>` | Cập nhật tài liệu, mẫu PR, quy trình | VD: `docs/git-workflow`, `docs/api-contracts-chat`. |
| `hotfix/<tên>` | Vá lỗi khẩn cấp trên `main` | Tách từ `main`, sửa xong mở PR merge ngược lại **cả `main` và `dev`**. |

> **Cấu hình khuyến nghị trên GitHub:**
> - Bật **Branch protection** cho cả **`dev`** và **`main`** (chặn force-push, yêu cầu Pull Request và yêu cầu status check **`CI Gate`** trong `.github/workflows/ci.yml` đạt xanh trước khi merge).
> - Workflow **ViKids CI** (`.github/workflows/ci.yml`) tự động chạy theo `paths-filter` cho từng tầng (`backend` + PostgreSQL 16, `frontend`, `ai-service`, `mobile`), đồng thời luôn chạy `guardrails` (chặn commit `.env`/key/model nặng, bảo vệ ranh giới 3 tầng và chặn sửa/xóa file Flyway `V*.sql` đã merge theo `RULE-D02`) và `pr-title` (kiểm tra tiêu đề PR theo Conventional Commits).
> - `.github/dependabot.yml` tự động quét và mở PR cập nhật phiên bản/bảo mật dependencies hàng tháng (`monthly`) vào nhánh `dev` cho Maven, npm, pip và GitHub Actions.
> - Vào **Settings → General → Pull Requests** → bật **Automatically delete head branches** để GitHub tự xóa nhánh `feat/*` sau khi merge PR.

---

## 2. Quy ước Commit (Conventional Commits)

Mọi commit tuân theo cấu trúc chuẩn tại [05-project-rules.md](05-project-rules.md):

```text
<type>(<scope>): <mô tả ngắn gọn, thì hiện tại, chữ thường>
```

- **`type`:**
  - `feat`: tính năng mới
  - `fix`: sửa lỗi
  - `refactor`: tái cấu trúc code (không đổi hành vi)
  - `test`: bổ sung / cập nhật kiểm thử
  - `docs`: tài liệu, nhật ký tiến độ
  - `chore`: cấu hình, dependencies, tooling
  - `ci`: cấu hình CI/CD (GitHub Actions, Dependabot)
  - `build`: thay đổi hệ thống build / đóng gói
  - `perf`: tối ưu hiệu năng
  - `ml`: thử nghiệm dữ liệu / mô hình AI
  - `revert`: hoàn tác commit / PR đã merge
- **`scope`:** `backend`, `frontend`, `mobile`, `ai`, `db`, `docs`, `ops`, `deps`, `deps-dev` *(dùng cho PR Dependabot)*, `progress`, `release`.
  - **Lưu ý PR Title (`CI Gate`):** Regex kiểm tra tiêu đề PR tại `.github/workflows/ci.yml` (`\([a-z0-9_-]+\)`) **chỉ chấp nhận 1 scope duy nhất (không chứa dấu phẩy)** — VD không dùng `fix(ai,backend): ...` làm tiêu đề PR.

**Ví dụ chuẩn:**
- `feat(frontend): configure Tailwind CSS and StatusBadge (P2-01)`
- `feat(db): add Flyway V2 social moderation core migration (P2-02)`
- `feat(backend): implement JWT authentication and RBAC filter (P2-04, P2-05)`
- `feat(mobile): setup Expo Router and NativeWind (P7-01)`
- `docs(progress): mark P2-01 done and update progress log`

---

## 3. Quy trình Làm việc Theo 3 Nhịp độ

> **Tóm tắt dễ nhớ:**
> - **1 lần sửa nhỏ** = 1 `commit` trên nhánh đang làm.
> - **1 Task hoàn chỉnh** = 1 nhánh `feat/*` (hoặc `fix/*`) → 1 PR vào `dev`.
> - **1 Chặng hoàn chỉnh** = 1 PR từ `dev` vào `main` + 1 `tag`.

### 3.1. Nhịp 1 — Đang làm dở trong 1 Task *(trên cùng 1 nhánh `feat/...`)*

Lặp lại vòng ngắn này mỗi khi xong một phần logic nhỏ (VD: xong Entity → xong Service → xong Controller → xong UI):

```powershell
git status
git add <file-da-sua>
git commit -m "feat(backend): ..."
git push
```

- **Không** tạo nhánh mới, **không** tạo PR vội khi task chưa xong.
- Kể cả khi **đã mở PR** mà tự phát hiện lỗi cần sửa thêm: cứ đứng ngay trên nhánh đó sửa code → `git commit` → `git push`, PR trên GitHub sẽ **tự động cập nhật**.

---

### 3.2. Nhịp 2 — Hoàn thành trọn vẹn 1 Task *(hoặc cụm 2–3 task liên quan)* → Quy trình 8 bước

Áp dụng cho từng task trong [07-implementation-tasks.md](07-implementation-tasks.md) (VD: `P2-01`, cụm `P2-02 + P2-03`, cụm `P2-04 + P2-05`...):

1. **Đồng bộ `dev` và tách nhánh mới:**
   ```powershell
   git checkout dev
   git pull origin dev
   git checkout -b feat/<tang>-<ten-task>
   ```
2. **Code và commit nhỏ theo từng bước logic** trên nhánh vừa tách (theo Nhịp 1).
3. **Chạy kiểm thử tự động tầng vừa sửa:**
   - Backend: `cd backend; .\mvnw.cmd test`
   - AI Service: `cd ai-service; ruff check app tests; python -m pytest -v` *(cài trước `pip install -r requirements-dev.txt` khi chạy lint/test)*
   - Web Frontend: `cd frontend; npm run build`
   - Mobile Android: `cd mobile; npx tsc --noEmit` *(và `npx expo export --platform android` khi kiểm tra đóng gói)*
4. **AI Code Review độc lập qua `git diff` *(tách conversation mới — khuyến nghị mạnh)*:**
   - Mục tiêu: loại bỏ thiên kiến xác nhận (confirmation bias) và nhiễu ngữ cảnh của phiên viết code, đối chiếu độc lập toàn bộ diff với `AGENTS.md` và bộ tài liệu `docs/02`–`08`.
   - Trước khi review, **commit các thay đổi trên nhánh `feat/*`** (hoặc ít nhất kiểm tra `git status --short` để đảm bảo phiên review không bỏ sót file mới tạo chưa stage).
   - Mở **1 conversation mới** trong cùng workspace và gọi ngắn gọn skill `.agents/skills/vikids-code-review/SKILL.md`:
     > *"Review `git diff` cho Task `<Ma-Task>` theo skill `vikids-code-review`."*
   - Xử lý kết quả theo mức độ ưu tiên:
     - Nếu có **🔴 Blocker**: sửa ngay trên cùng nhánh `feat/*` (có thể mang danh sách Blocker quay lại conversation viết code gốc để vá), chạy lại kiểm thử ở Bước 3 rồi review lại phần vừa sửa.
     - Nếu `PASS` hoặc chỉ còn mục nhỏ đã xử lý → chuyển sang Bước 5.
5. **Hoàn tất Tiêu chí Hoàn thành (DoD), cập nhật `origin/dev` và Push:**
   - Đánh dấu `[x]` ở [07-implementation-tasks.md](07-implementation-tasks.md) và thêm 1 mục mới lên đầu [08-progress-log.md](08-progress-log.md) (`RULE-W01`), sau đó commit riêng:
     ```powershell
     git add docs/07-implementation-tasks.md docs/08-progress-log.md
     git commit -m "docs(progress): complete <Ma-Task> and update progress log"
     ```
   - Rà soát `git status` và `git diff origin/dev...HEAD` để chắc chắn không dính `.env`, mật khẩu, hay file rác.
   - Đồng bộ `origin/dev` và đẩy nhánh lên GitHub:
     ```powershell
     git fetch origin
     git rebase origin/dev
     git push -u origin feat/<tang>-<ten-task>
     ```
     *(Nếu có nhiều người cùng làm chung 1 nhánh `feat/*`, dùng `git merge origin/dev` thay cho `rebase` để tránh phải force-push.)*
6. **Mở Pull Request vào `dev`, kiểm tra `CI Gate` & Self-Review:**
   - Kiểm tra đúng chiều merge trên GitHub: **`base: dev` ← `compare: feat/<tang>-<ten-task>`** *(không để nhầm `base: main`)*.
   - Đặt **tiêu đề PR** theo chuẩn Conventional Commits (VD: `feat(backend): implement ... (P2-05)`) để vượt qua kiểm tra `Conventional PR Title`.
   - Điền đầy đủ khung mô tả từ `.github/pull_request_template.md`.
   - Chờ GitHub Actions **`CI Gate`** chạy xanh (`guardrails`, `pr-title` và các tầng có thay đổi) và đọc kỹ tab **Files changed** (self-review) trước khi bấm **Squash and merge** (hoặc **Merge pull request**).
7. **Xóa nhánh sau khi Merge:**
   - Trên GitHub: bấm **Delete branch** (hoặc để tự xóa nếu đã bật *Automatically delete head branches*).
   - Ở máy local:
     ```powershell
     git checkout dev
     git pull origin dev
     git branch -d feat/<tang>-<ten-task>
     git fetch --prune
     ```
8. **Kiểm tra nhanh cây lịch sử:**
   ```powershell
   git log --oneline --decorate --graph -n 10
   ```

---

### 3.3. Nhịp 3 — Hoàn thành cả 1 Chặng lớn *(theo lộ trình 8 Chặng, VD: xong hết Chặng 2 / Chặng 7 / Chặng 8)*

1. Kiểm thử tích hợp toàn stack (`PostgreSQL` + `backend` + `ai-service` + `frontend`, cộng thêm `mobile` từ Chặng 7) theo đúng tiêu chí nghiệm thu của Chặng trong [07-implementation-tasks.md](07-implementation-tasks.md).
2. Mở PR trên GitHub: **`base: main` ← `compare: dev`**, đặt **tiêu đề PR** theo chuẩn Conventional Commits *(VD: `chore(release): merge phase 2 into main`)* để đạt check `Conventional PR Title` / `CI Gate`, và chọn **Create a merge commit** *(không chọn Squash khi merge `dev` → `main` để giữ chung lịch sử)*.
3. Kéo `main` về local, gắn tag mốc phát hành (`v0.2.0-phase2` ... `v0.7.0-phase7`, `v1.0.0-phase8`) và đồng bộ ngược `main` → `dev` (fast-forward để `dev` không bị báo *Behind 1* do merge commit):
   ```powershell
   git checkout main
   git pull origin main
   # Ví dụ mốc Chặng 2 (tương tự cho v0.7.0-phase7: Mobile Android, v1.0.0-phase8: Full Release)
   git tag -a v0.2.0-phase2 -m "Complete Phase 2: Auth, RBAC, Social Core & Chat"
   git push origin v0.2.0-phase2

   # Đồng bộ ngược fast-forward để dev ngang hàng với main (0 | 0)
   git checkout dev
   git merge main
   git push origin dev
   ```

---

## 4. Quy trình Backup & Rollback khi Code bị Lỗi

### 4.1. Hai nguyên tắc vàng trước khi quay lại bản cũ
1. **Luôn backup trước khi rollback mạnh tay:** Tạo nhánh dự phòng (`git branch backup/<ten-loi>`) hoặc `git stash` để giữ lại code lỗi nếu cần đối chiếu nguyên nhân.
2. **Phân biệt nhánh cá nhân và nhánh chung (`dev` / `main`):**
   - Code **chưa merge** lên nhánh chung → dùng `restore` / `reset`.
   - Code **đã merge vào `dev` hoặc `main`** → **LUÔN dùng `revert`** (tạo commit đảo ngược), **tuyệt đối không** dùng `git reset --hard` + `git push --force` trên `dev`/`main`.

---

### 4.2. Năm tình huống Rollback thường gặp

#### Tình huống 1 — Đang sửa/xóa dở (chưa commit), code hỏng muốn quay về bản sạch gần nhất
- Khôi phục 1 file cụ thể:
  ```powershell
  git restore <duong-dan-file>
  ```
- Khôi phục toàn bộ file đã sửa (file mới tạo chưa `git add` vẫn còn nguyên):
  ```powershell
  git restore .
  ```
- Cất tạm toàn bộ code lỗi (kể cả file mới tạo) để backup rồi quay về trạng thái sạch:
  ```powershell
  git stash push -u -m "backup: code dang bi loi"
  git stash list                 # Xem danh sách bản đã cất
  git stash apply stash@{0}      # Lấy lại khi cần xem
  ```

#### Tình huống 2 — Đã `git commit` ở máy local (chưa merge vào `dev`) nhưng đi sai hướng
1. Xem lịch sử tìm mã commit còn chạy tốt:
   ```powershell
   git log --oneline -n 10
   ```
2. **Tạo nhánh backup giữ nguyên bản lỗi:**
   ```powershell
   git branch backup/<ten-loi>
   ```
3. Quay về bản cũ theo 1 trong 2 cách:
   - **Giữ lại code đã viết để sửa tiếp** (chỉ gỡ commit):
     ```powershell
     git reset --soft HEAD~1
     ```
   - **Quay sạch 100% về đúng commit ổn định** *(bản lỗi vẫn nằm an toàn ở nhánh `backup/*`)*:
     ```powershell
     git reset --hard <ma-commit-chay-tot>
     ```

#### Tình huống 3 — Đã merge PR bị lỗi lên `dev` hoặc `main` *(Chuẩn công ty)*
- **Cách 1 (Khuyên dùng — ngay trên GitHub):**
  1. Mở lại Pull Request bị lỗi (*Pull requests → Closed*).
  2. Bấm nút **Revert** ở cuối trang PR.
  3. GitHub tự tạo PR mới có tiêu đề `Revert "..."` *(đã được job `Conventional PR Title` trong `.github/workflows/ci.yml` chấp nhận tự động; hoặc có thể đổi sang `revert(<scope>): ...` nếu muốn đồng nhất lịch sử)* → kiểm tra diff, chờ `CI Gate` xanh rồi bấm **Merge**.
  4. Về máy local kéo bản đã khôi phục: `git checkout dev; git pull origin dev`.
- **Cách 2 (Bằng Terminal):**
  ```powershell
  git checkout dev
  git pull origin dev
  git checkout -b fix/revert-<ten-loi>

  # Commit thường (hoặc PR dùng Squash & Merge):
  git revert <ma-commit-bi-loi>

  # Merge Commit (PR dùng Create a merge commit): thêm "-m 1"
  git revert -m 1 <ma-merge-commit>

  git push -u origin fix/revert-<ten-loi>
  # Mở PR từ fix/revert-<ten-loi> -> dev như bình thường
  ```

#### Tình huống 4 — Chạy lại bản ổn định cũ theo Tag (VD: `v0.1.0-phase1` để demo khẩn)
Tạo nhánh tạm từ tag mà không ảnh hưởng tới `dev` hay `main`:
```powershell
git checkout -b demo/phase1-stable v0.1.0-phase1
```
Dùng xong quay về `dev` và xóa nhánh tạm (`git checkout dev; git branch -d demo/phase1-stable`).

#### Tình huống 5 — Cứu hộ khẩn cấp khi lỡ `git reset --hard` nhầm
Mọi commit đã từng tạo vẫn được Git lưu trong nhật ký cục bộ khoảng 30 ngày:
```powershell
# 1. Tìm lại mã commit trước thời điểm lỡ tay
git reflog -n 10

# 2. Tạo nhánh cứu hộ tại đúng mã commit bị mất
git checkout -b rescue/khoi-phuc <ma-commit-trong-reflog>
```

---

### 4.3. Lưu ý đặc biệt riêng cho ViKids (Code + PostgreSQL / Flyway)

Git chỉ quay lui **mã nguồn**, **không tự quay lui bảng/dữ liệu trong PostgreSQL**:
- Không bao giờ chỉnh sửa file Flyway đã merge (`V1__init_schema.sql`, `V2__...`) vì sẽ gây lỗi lệch checksum (`RULE-D02`).
- Nếu rollback code về bản cũ hơn migration đã chạy trên PostgreSQL cục bộ, Spring Boot (`ddl-auto=validate`) sẽ báo lỗi schema. Ở môi trường dev Docker, reset sạch DB cục bộ để Flyway chạy lại khớp bản code vừa rollback:
  ```powershell
  docker compose down -v
  docker compose up -d
  ```
- Không commit file backup `.sql`, `.env`, dữ liệu huấn luyện (`ai-service/data/`), checkpoint model (`.pt`, `.bin`, `.safetensors`) hay ảnh upload (`storage/uploads/`) vào Git.

---

### 4.4. Bảng Tra cứu Nhanh (5 giây)

| Tình huống | Lệnh chuẩn |
| :--- | :--- |
| Sửa/xóa nhầm 1 file chưa commit | `git restore <file>` |
| Cất tạm code đang dở để quay về sạch | `git stash push -u -m "backup: ..."` |
| Quay về bản cũ ở nhánh cá nhân (chưa merge) | `git branch backup/<ten>` → `git reset --hard <hash>` |
| Hoàn tác PR đã merge lên `dev` / `main` | Bấm nút **Revert** trên GitHub PR (hoặc `git revert <hash>`) |
| Chạy thử/demo bản ổn định theo tag | `git checkout -b demo/<ten> <tag>` |
| Lỡ `reset --hard` nhầm, cần cứu commit cũ | `git reflog` → `git checkout -b rescue/fix <hash>` |
| Xem toàn bộ diff nhánh hiện tại so với `dev` trước khi review | `git status --short; git diff origin/dev...HEAD` |
| Dọn tên nhánh remote đã bị xóa | `git fetch --prune` |
