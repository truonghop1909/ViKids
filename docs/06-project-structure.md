# 06. Cây Thư mục Dự án (Project Directory Structure)

Tài liệu này là **nguồn chân lý duy nhất** về cấu trúc thư mục cho toàn bộ dự án **ViKids** — Mạng xã hội an toàn dành cho trẻ em Việt Nam (đồng bộ 100% với [AGENTS.md](../AGENTS.md)). Khi thêm module mới, cập nhật lại tài liệu này.

---

## 1. Cấu trúc Hiện tại (Chặng 1–3 hoàn thành & `P4-00`..`P4-03` — `v0.3.0-phase3` → Chặng 4)

```text
lamDoAnBanMoi/
├── AGENTS.md                                   # Quy tắc rút gọn cho AI coding agent (đồng bộ docs/05..08)
├── .agents/                                    # Workspace AI Skills (ngoại trừ vikids-code-review tracked in Git, các skill RULE-W02 còn lại được [GITIGNORED])
│   └── skills/
│       ├── banner-design/                      # [GITIGNORED] Sub-skill thiết kế banner
│       ├── brand/                              # [GITIGNORED] Sub-skill nhận diện thương hiệu
│       ├── design/                             # [GITIGNORED] Sub-skill thiết kế tổng hợp
│       ├── design-system/                      # [GITIGNORED] Sub-skill kiến trúc design tokens & component specs
│       ├── java-springboot/                    # [GITIGNORED] Skill best practices Spring Boot 3 / Java 21 (cài ở P2-04)
│       ├── postgres-best-practices/            # [GITIGNORED] Skill best practices PostgreSQL 16 & Flyway (cài ở P2-02)
│       ├── slides/                             # [GITIGNORED] Sub-skill trình chiếu HTML
│       ├── ui-styling/                         # [GITIGNORED] Sub-skill Tailwind CSS & shadcn/ui styling
│       ├── ui-ux-pro-max/                      # [GITIGNORED] Skill thiết kế UI/UX (SKILL.md, data/, scripts/search.py)
│       └── vikids-code-review/                 # [TRACKED IN GIT] Skill checklist review git diff độc lập (SKILL.md)
├── .github/
│   ├── dependabot.yml                          # Tự động kiểm tra & mở PR cập nhật phiên bản/bảo mật dependencies hàng tháng (monthly) vào nhánh dev
│   ├── pull_request_template.md                # Mẫu Pull Request kèm checklist DoD của ViKids
│   └── workflows/
│       └── ci.yml                              # GitHub Actions CI theo monorepo path-filter + ViKids Guardrails + CI Gate
├── docker-compose.yml                          # PostgreSQL 16 + Adminer
├── README.md                                   # Tổng quan dự án & hướng dẫn chạy nhanh
├── .editorconfig                               # Chuẩn format tự động (indent, UTF-8, LF/CRLF) cho Java, TS, Python, SQL & Markdown
├── .gitignore
├── scripts/                                    # Script tiện ích vận hành (P4-00)
│   ├── generate-mtls-certs.ps1                 # Sinh Internal CA & bộ chứng chỉ mTLS cục bộ (Windows PowerShell 5.1; lưu vào certs/ bị gitignore)
│   └── generate-mtls-certs.sh                  # Sinh Internal CA & bộ chứng chỉ mTLS cục bộ (Linux/macOS/CI; lưu vào certs/ bị gitignore)
├── docs/                                       # Bộ tài liệu thiết kế & nhật ký tiến độ
│   ├── architecture.md                         # Kiến trúc 3 tầng, AI Text / Image (OCR & Visual Safety) / Context & Mod 24/7
│   ├── 01-srs-and-use-cases.md                 # SRS, Use Cases (Social + AI + Mod 24/7) & RBAC
│   ├── 02-business-flows.md                    # Luồng nghiệp vụ, State Machine, Policy v1.0 & Quyết định KT
│   ├── 03-database-design.md                   # CSDL 29 bảng PostgreSQL 16, ERD & Flyway V1–V5
│   ├── 04-api-contracts.md                     # Giao kèo REST API (đủ JSON), Admin, SSE & Internal AI
│   ├── 05-project-rules.md                     # Quy tắc kỹ thuật, bảo mật, ML & DoD
│   ├── 06-project-structure.md                 # Cây thư mục dự án (tài liệu này)
│   ├── 07-implementation-tasks.md              # Danh sách task triển khai theo 8 chặng
│   ├── 08-progress-log.md                      # Nhật ký tiến độ (cập nhật sau mỗi task hoàn thành)
│   ├── git-workflow.md                         # Quy trình Git (3 nhịp độ), PR, Release & Backup/Rollback
│   └── diagrams/                               # Sơ đồ PlantUML (.puml) & DBML đồng bộ Spec Freeze
│       ├── Architecture/                       # 1 sơ đồ kiến trúc & triển khai hệ thống (system-architecture-deployment.puml)
│       ├── Database/                           # 3 sơ đồ ERD PlantUML (erd-00..02.puml) + lược đồ DBML 29 bảng (vikids-erd-29-tables.dbml)
│       ├── Sequences/                          # 5 sơ đồ tuần tự (Publish-First, AI Async, RULE-S07, Mod 24/7, Report/Appeal)
│       └── Use Case/                           # 5 sơ đồ Use Case (Overview, Guest, USER, MODERATOR, ADMIN)
├── backend/                                    # Java 21 + Spring Boot 3.4.5 (:8080)
│   ├── .mvn/
│   │   └── wrapper/
│   │       └── maven-wrapper.properties
│   ├── pom.xml
│   ├── mvnw
│   ├── mvnw.cmd
│   ├── .env.example
│   └── src/
│       ├── main/
│       │   ├── java/com/vikids/social/
│       │   │   ├── ViKidsApplication.java
│       │   │   ├── audit/                      # Nhật ký kiểm toán bất biến (append-only, P2-06)
│       │   │   │   ├── AuditLogEntity.java
│       │   │   │   ├── AuditLogRepository.java
│       │   │   │   └── AuditService.java
│       │   │   ├── auth/                       # Xác thực JWT, thu hồi phiên & cụm RBAC 3 bảng (Hybrid >= 8 file, P2-04)
│       │   │   │   ├── controller/
│       │   │   │   │   └── AuthController.java
│       │   │   │   ├── dto/
│       │   │   │   │   └── AuthDtos.java
│       │   │   │   ├── entity/
│       │   │   │   │   ├── PermissionEntity.java
│       │   │   │   │   ├── PermissionId.java
│       │   │   │   │   ├── RoleEntity.java
│       │   │   │   │   ├── UserRoleEntity.java
│       │   │   │   │   └── UserRoleId.java
│       │   │   │   ├── repository/
│       │   │   │   │   ├── PermissionRepository.java
│       │   │   │   │   ├── RoleRepository.java
│       │   │   │   │   └── UserRoleRepository.java
│       │   │   │   ├── security/
│       │   │   │   │   ├── JwtAuthenticationFilter.java
│       │   │   │   │   ├── JwtTokenProvider.java
│       │   │   │   │   └── PermissionGuard.java
│       │   │   │   └── service/
│       │   │   │       ├── AuthService.java
│       │   │   │       ├── RbacPermissionService.java
│       │   │   │       └── TokenBlacklistService.java
│       │   │   ├── chat/                       # Nhắn tin 1–1 (DIRECT) & Nhóm chat (GROUP — phân quyền Lớp 3 conversation_role_permissions, @Async realtime hook, RULE-S07; Hybrid >= 8 file, P2-10)
│       │   │   │   ├── controller/
│       │   │   │   │   └── ChatController.java
│       │   │   │   ├── dto/
│       │   │   │   │   └── ChatDtos.java
│       │   │   │   ├── entity/
│       │   │   │   │   ├── ConversationEntity.java
│       │   │   │   │   ├── ConversationParticipantEntity.java
│       │   │   │   │   ├── ConversationParticipantId.java
│       │   │   │   │   ├── ConversationRoleEntity.java
│       │   │   │   │   ├── ConversationRolePermissionEntity.java
│       │   │   │   │   ├── ConversationRolePermissionId.java
│       │   │   │   │   └── DirectMessageEntity.java
│       │   │   │   ├── repository/
│       │   │   │   │   ├── ConversationParticipantRepository.java
│       │   │   │   │   ├── ConversationRepository.java
│       │   │   │   │   ├── ConversationRolePermissionRepository.java
│       │   │   │   │   ├── ConversationRoleRepository.java
│       │   │   │   │   └── DirectMessageRepository.java
│       │   │   │   ├── security/
│       │   │   │   │   └── ConversationPermissionGuard.java
│       │   │   │   └── service/
│       │   │   │       ├── ChatRealtimeDispatcher.java
│       │   │   │       ├── ChatService.java
│       │   │   │       └── ConversationPermissionService.java
│       │   │   ├── comment/                    # Bình luận đa cấp (depth <= 32), Like bình luận & Idempotency (Hybrid >= 8 file, P2-08)
│       │   │   │   ├── controller/
│       │   │   │   │   └── CommentController.java
│       │   │   │   ├── dto/
│       │   │   │   │   └── CommentDtos.java
│       │   │   │   ├── entity/
│       │   │   │   │   ├── CommentEntity.java
│       │   │   │   │   ├── CommentLikeEntity.java
│       │   │   │   │   └── CommentLikeId.java
│       │   │   │   ├── repository/
│       │   │   │   │   ├── CommentLikeRepository.java
│       │   │   │   │   └── CommentRepository.java
│       │   │   │   └── service/
│       │   │   │       └── CommentService.java
│       │   │   ├── common/                     # Thành phần dùng chung (enum, exception, phân trang, preset, hash, profanity masker)
│       │   │   │   ├── enums/
│       │   │   │   │   ├── ConversationRoleCode.java
│       │   │   │   │   ├── ConversationType.java
│       │   │   │   │   ├── EntityType.java
│       │   │   │   │   ├── FriendshipStatus.java
│       │   │   │   │   ├── Gender.java
│       │   │   │   │   ├── GradeLevel.java
│       │   │   │   │   ├── GroupMemberStatus.java
│       │   │   │   │   ├── GroupPrivacy.java
│       │   │   │   │   ├── GroupRoleCode.java
│       │   │   │   │   ├── GroupStatus.java
│       │   │   │   │   ├── MediaType.java
│       │   │   │   │   ├── ModerationJobOutcome.java
│       │   │   │   │   ├── ModerationJobStatus.java
│       │   │   │   │   ├── ReviewStatus.java
│       │   │   │   │   ├── RiskTier.java
│       │   │   │   │   ├── Role.java
│       │   │   │   │   ├── UserStatus.java
│       │   │   │   │   └── VisibilityStatus.java
│       │   │   │   ├── exception/
│       │   │   │   │   ├── BadRequestException.java
│       │   │   │   │   ├── ConflictException.java
│       │   │   │   │   ├── ForbiddenException.java
│       │   │   │   │   ├── ResourceNotFoundException.java
│       │   │   │   │   ├── TooManyRequestsException.java
│       │   │   │   │   └── UnauthorizedException.java
│       │   │   │   ├── GlobalExceptionHandler.java
│       │   │   │   ├── HashUtils.java
│       │   │   │   ├── PageResponse.java
│       │   │   │   ├── ProfanityMasker.java
│       │   │   │   └── ProfilePresets.java
│       │   │   ├── config/                     # Security, mTLS AI Client, Caffeine Cache, OpenAPI (local/dev), Async/Scheduling, DevDataSeeder, CORS, Correlation ID & Rate Limit Lớp 1–3
│       │   │   │   ├── AiClientConfig.java     # Dựng RestClient + JDK 21 HttpClient bật mTLS (TLS 1.3, PKCS12 keystore/truststore, fail-closed — P4-00)
│       │   │   │   ├── AsyncSchedulingConfig.java  # Bật @EnableAsync ("chatEventExecutor", "moderationEventExecutor", "moderationWorkerExecutor") & @EnableScheduling ("taskScheduler") tách riêng khỏi @SpringBootApplication (P2-07 / P2-10 / P3-03 / P3-05)
│       │   │   │   ├── CacheConfig.java
│       │   │   │   ├── DevDataSeeder.java      # Seed idempotent 5 tài khoản mẫu (admin, mod1, mod2, user1, user2) ở profile local/dev (P2-05)
│       │   │   │   ├── OpenApiConfig.java      # Cấu hình OpenAPI 3 + JWT Bearer (bearerAuth), chỉ @Profile({"local", "dev"})
│       │   │   │   ├── RateLimitFilter.java
│       │   │   │   ├── RequestIdFilter.java
│       │   │   │   ├── SecurityConfig.java
│       │   │   │   ├── ViKidsProperties.java
│       │   │   │   └── WebConfig.java
│       │   │   ├── friendship/                 # Kết bạn, lời mời & chặn 2 chiều BLOCKED (khóa tổ hợp FriendshipId chuẩn hóa unsigned, P2-09)
│       │   │   │   ├── FriendshipController.java
│       │   │   │   ├── FriendshipDtos.java
│       │   │   │   ├── FriendshipEntity.java
│       │   │   │   ├── FriendshipId.java
│       │   │   │   ├── FriendshipRepository.java
│       │   │   │   └── FriendshipService.java
│       │   │   ├── group/                      # Nhóm cộng đồng (PUBLIC / PRIVATE, phân quyền Lớp 3 group_role_permissions, đủ 3 tìm kiếm ?q=; Hybrid >= 8 file, P2-06/P2-14)
│       │   │   │   ├── controller/
│       │   │   │   │   └── GroupController.java
│       │   │   │   ├── dto/
│       │   │   │   │   └── GroupDtos.java
│       │   │   │   ├── entity/
│       │   │   │   │   ├── GroupEntity.java
│       │   │   │   │   ├── GroupMemberEntity.java
│       │   │   │   │   ├── GroupMemberId.java
│       │   │   │   │   ├── GroupRoleEntity.java
│       │   │   │   │   ├── GroupRolePermissionEntity.java
│       │   │   │   │   └── GroupRolePermissionId.java
│       │   │   │   ├── repository/
│       │   │   │   │   ├── GroupMemberRepository.java
│       │   │   │   │   ├── GroupRepository.java
│       │   │   │   │   ├── GroupRolePermissionRepository.java
│       │   │   │   │   └── GroupRoleRepository.java
│       │   │   │   ├── security/
│       │   │   │   │   └── GroupPermissionGuard.java
│       │   │   │   └── service/
│       │   │   │       ├── GroupPermissionService.java
│       │   │   │       └── GroupService.java
│       │   │   ├── health/
│   │   │   │   │   └── HealthController.java
│       │   │   ├── media/                      # Upload & phục vụ ảnh an toàn (xóa EXIF/GPS 100%, nén <= 5MB, RBAC 4 nhánh, ETag, dọn rác 24h; Hybrid >= 8 file, P2-07)
│       │   │   │   ├── controller/
│       │   │   │   │   └── MediaController.java
│       │   │   │   ├── dto/
│       │   │   │   │   └── MediaDtos.java
│       │   │   │   ├── entity/
│       │   │   │   │   └── MediaFileEntity.java
│       │   │   │   ├── repository/
│       │   │   │   │   └── MediaFileRepository.java
│       │   │   │   └── service/
│       │   │   │       ├── ImageCompressionService.java
│       │   │   │       ├── LocalMediaStorageService.java
│       │   │   │       ├── MediaService.java
│       │   │   │       ├── MediaStorageService.java
│       │   │   │       └── OrphanMediaCleanupJob.java
│       │   │   ├── moderation/                 # Kiểm duyệt bất đồng bộ, hàng đợi, enqueue dùng chung, gom ngữ cảnh AI, Worker 3 pha, Stale Guard, Policy Engine v1.0, PriorityScore, Lớp 3-5 chống spam, hook Auto-Assign/SSE & theo dõi kiểm duyệt cá nhân (Hybrid >= 8 file, P2-06/P2-08/P3-01..P3-05)
│       │   │   │   ├── controller/
│       │   │   │   │   └── MyModerationController.java
│       │   │   │   ├── dto/
│       │   │   │   │   └── MyModerationDtos.java
│       │   │   │   ├── entity/
│       │   │   │   │   ├── AiAnalysisEntity.java
│       │   │   │   │   ├── ModerationClaimEntity.java
│       │   │   │   │   ├── ModerationClaimId.java
│       │   │   │   │   └── ModerationJobEntity.java
│       │   │   │   ├── policy/
│       │   │   │   │   ├── PolicyConfig.java
│       │   │   │   │   ├── PolicyEngine.java
│       │   │   │   │   ├── PriorityScoreRefreshJob.java
│       │   │   │   │   ├── PriorityScoreService.java
│       │   │   │   │   └── SpamStrikeAndAggregationService.java
│       │   │   │   ├── repository/
│       │   │   │   │   ├── AiAnalysisRepository.java
│       │   │   │   │   ├── ModerationClaimRepository.java
│       │   │   │   │   ├── ModerationJobRepository.java
│       │   │   │   │   └── MyModerationRepository.java
│       │   │   │   ├── service/
│       │   │   │   │   ├── ModerationAutoAssignService.java
│       │   │   │   │   ├── ModerationJobEnqueueService.java
│       │   │   │   │   ├── ModerationRealtimeEventPublisher.java
│       │   │   │   │   └── MyModerationService.java
│       │   │   │   ├── worker/
│       │   │   │   │   ├── AiModerationClient.java
│       │   │   │   │   ├── ContextBuilderService.java
│       │   │   │   │   ├── LockedModerationTarget.java
│       │   │   │   │   ├── ModerationJobProcessor.java
│       │   │   │   │   ├── ModerationWorker.java
│       │   │   │   │   └── StaleModerationGuard.java
│       │   │   │   ├── ModerationDtos.java
│       │   │   │   └── ModerationPreviewController.java
│       │   │   ├── post/                       # Bài viết 100% Publish-First, Feed, Share, Like, View Count & Cache (P2-06)
│       │   │   │   ├── PostCacheService.java
│       │   │   │   ├── PostController.java
│       │   │   │   ├── PostDtos.java
│       │   │   │   ├── PostEntity.java
│       │   │   │   ├── PostLikeEntity.java
│       │   │   │   ├── PostLikeId.java
│       │   │   │   ├── PostLikeRepository.java
│       │   │   │   ├── PostRepository.java
│       │   │   │   └── PostService.java
│       │   │   ├── realtime/                   # Kênh Realtime SSE + One-time SSE Ticket, lọc 3 vai trò độc lập, giới hạn 5 kết nối/user & Heartbeat 25s (P3-06)
│       │   │   │   ├── SseBroadcaster.java
│       │   │   │   ├── SseController.java
│       │   │   │   ├── SseDtos.java
│       │   │   │   └── SseTicketService.java
│       │   │   └── user/                       # Tài khoản & hồ sơ cá nhân 1–1 (profiles) (P2-04)
│       │   │       ├── ProfileEntity.java
│       │   │       ├── ProfileRepository.java
│       │   │       ├── UserController.java
│       │   │       ├── UserDtos.java
│       │   │       ├── UserEntity.java
│       │   │       ├── UserRepository.java
│       │   │       └── UserService.java
│       │   └── resources/
│       │       ├── application.yml
│       │       ├── application-local.yml
│       │       └── db/migration/
│       │           ├── V1__init_schema.sql
│       │           ├── V2__social_moderation_core.sql
│       │           └── V3__social_interactions_and_chat.sql
│       └── test/
│           ├── java/com/vikids/social/
│           │   ├── TestWorkerDefaultsEnvironmentPostProcessor.java # Tắt mặc định polling, priority-refresh, heartbeat & vikids.ai.mtls.enabled trong test classpath (P3-03 / P3-05 / P3-06 / P4-00)
│           │   ├── ViKidsApplicationTests.java
│           │   ├── auth/
│           │   │   ├── AuthIntegrationTest.java
│           │   │   ├── NonDevProfileSecurityIntegrationTest.java
│           │   │   └── RbacStrictSeparationIntegrationTest.java
│           │   ├── chat/
│           │   │   └── ChatIntegrationTest.java
│           │   ├── comment/
│           │   │   └── CommentIntegrationTest.java
│           │   ├── common/
│           │   │   ├── GlobalExceptionHandlerTest.java
│           │   │   └── ProfanityMaskerTest.java
│           │   ├── friendship/
│           │   │   └── FriendshipIntegrationTest.java
│           │   ├── group/
│           │   │   └── GroupIntegrationTest.java
│           │   ├── media/
│           │   │   ├── ImageCompressionServiceTest.java
│           │   │   ├── LocalMediaStorageServiceTest.java
│           │   │   ├── MediaIntegrationTest.java
│           │   │   ├── MediaServiceTest.java
│           │   │   └── OrphanMediaCleanupJobTest.java
│           │   ├── moderation/
│           │   │   ├── AiClientMtlsIntegrationTest.java    # Kiểm thử tích hợp mTLS TLS 1.3 (5 kịch bản: 200, thiếu cert, CA lạ, 401, fail-closed — P4-00)
│           │   │   ├── AiModerationClientTest.java
│           │   │   ├── ContextBuilderServiceIntegrationTest.java
│           │   │   ├── ModerationWorkerIntegrationTest.java
│           │   │   ├── PolicyAndPriorityIntegrationTest.java
│           │   │   ├── PolicyEngineUnitTest.java
│           │   │   ├── PriorityScoreAndSpamUnitTest.java
│           │   │   ├── PublishFirstTransactionIntegrationTest.java
│           │   │   └── StaleAndHumanDecisionGuardIntegrationTest.java
│           │   ├── post/
│           │   │   └── PostIntegrationTest.java
│           │   └── realtime/
│           │       ├── SseBroadcasterUnitTest.java
│           │       └── SseRealtimeIntegrationTest.java
│           └── resources/
│               └── META-INF/
│                   └── spring.factories
├── ai-service/                                 # Python 3.12 + FastAPI (:8000)
│   ├── pyproject.toml                          # Cấu hình Pytest (pythonpath, basetemp) & Ruff (line-length = 100)
│   ├── requirements.txt
│   ├── requirements-dev.txt                    # Công cụ dev/CI (pytest, httpx, ruff)
│   ├── requirements-train.txt                  # Dependencies offline ML/data (datasets, pandas, scikit-learn, torch, transformers — P4-01)
│   ├── .env.example
│   ├── run_mtls.py                             # Entrypoint Uvicorn mTLS bắt buộc ssl.CERT_REQUIRED & TLS 1.3 (P4-00)
│   ├── app/
│   │   ├── __init__.py
│   │   ├── config.py
│   │   ├── main.py
│   │   ├── schemas.py
│   │   ├── service.py
│   │   └── pipelines/
│   │       ├── __init__.py
│   │       └── text/
│   │           ├── __init__.py
│   │           ├── lexicon.py                  # Loader singleton & matcher biên từ Unicode có whitelist chống false positive (P4-01)
│   │           └── normalizer.py               # Chuẩn hóa tiếng Việt NFC/zero-width/elongation/teencode/leetspeak & SHA-256 hash dùng chung Training-Inference (P4-01)
│   ├── lexicons/
│   │   └── vi_toxic_lexicon_v1.json            # Từ điển có phiên bản vi-lexicon-v1 (5 nhóm trọng số + safe_whitelist_phrases, P4-01)
│   ├── training/                               # Offline ML Data & Training (không import vào app/)
│   │   ├── __init__.py
│   │   ├── collect_dataset.py                  # Thu thập ViHSD (online/offline --vihsd-dir) + curated_vi_edge_cases.jsonl -> data/standardized/ (P4-01)
│   │   ├── curated_vi_edge_cases.jsonl         # 200 mẫu edge-case tiếng Việt cân bằng (100 CLEAN / 100 TOXIC, 8 slice_tags — P4-01)
│   │   ├── preprocess_dataset.py               # Khử trùng text_hash, lọc xung đột nhãn, chia group-aware stratified train/val/test chống data leakage (seed=42, P4-02)
│   │   └── train_baseline.py                   # Huấn luyện & đối chứng Baseline TF-IDF (word 1-2 + char_wb 3-5) + LogReg / Calibrated LinearSVC, quét ngưỡng trên val & benchmark CPU latency -> artifacts/baseline/ (P4-03)
│   └── tests/
│       ├── test_collect_dataset.py             # Kiểm thử mapping nhãn RULE-M02, lọc rỗng/NaN, text_hash & xuất dataset_summary.json offline (P4-01)
│       ├── test_main.py                        # Bộ Pytest nền (/health, X-Request-Id, auth 401, advisory CLEAN/TOXIC)
│       ├── test_mtls.py                        # Kiểm thử tích hợp Uvicorn mTLS TLS 1.3 thực tế (P4-00)
│       ├── test_normalizer_and_lexicon.py      # Kiểm thử chuẩn hóa tiếng Việt, biên từ Unicode, lách luật & 0 false positive whitelist (P4-01)
│       ├── test_preprocess_dataset.py          # Kiểm thử 0 data leakage, group-aware split, xung đột nhãn, tái lập seed=42 & phủ 8 slice_tags (P4-02)
│       └── test_train_baseline.py              # Kiểm thử metric/threshold/anti-leakage thuần stdlib (luôn chạy trên CI) & pipeline train/reload sklearn (pytest.importorskip, P4-03)
└── frontend/                                   # Next.js 15 App Router + TypeScript + Tailwind CSS v4 (:3000)
    ├── package.json
    ├── tsconfig.json
    ├── next.config.ts                          # CSP & Security Headers theo origin Social API (P2-11)
    ├── postcss.config.mjs
    ├── .env.example
    ├── public/
    │   ├── logo-vikids.png
    │   └── logo-vikids-icon.png
    └── src/
        ├── app/
        │   ├── (auth)/
        │   │   ├── login/
        │   │   │   └── page.tsx
        │   │   └── register/
        │   │       └── page.tsx
        │   ├── admin/
        │   │   └── users/
        │   │       └── page.tsx                # Trang đích tối thiểu bọc RoleGuard(["ADMIN"]) (P2-11)
        │   ├── friends/
        │   │   └── page.tsx                    # Quản lý Bạn bè, Tìm kiếm người dùng (Debounce 350ms) & Chặn (P2-13)
        │   ├── groups/
        │   │   ├── [groupId]/
        │   │   │   └── page.tsx                # Chi tiết nhóm cộng đồng, Bảng tin/Thành viên, khóa PRIVATE & banner SUSPENDED + hook Report/Appeal Chặng 5 (P2-15)
        │   │   └── page.tsx                    # Khám phá & tìm kiếm Nhóm cộng đồng (?q= Debounce 350ms, Tất cả/Đã tham gia) & tạo nhóm mới (P2-15)
        │   ├── me/
        │   │   └── moderation/
        │   │       └── page.tsx                # Theo dõi trạng thái kiểm duyệt cá nhân & điểm nối Kháng nghị Chặng 5 (P2-13)
        │   ├── messages/
        │   │   └── page.tsx                    # Nhắn tin 1–1 (DIRECT) & Nhóm chat (GROUP) 2 cột responsive + ?conversationId= (P2-13)
        │   ├── moderation/
        │   │   └── queue/
        │   │       └── page.tsx                # Trang đích tối thiểu bọc RoleGuard(["MODERATOR"]) (P2-11)
        │   ├── posts/
        │   │   └── [postId]/
        │   │       └── page.tsx                # Chi tiết bài viết, tự ghi nhận lượt xem, CommentForm & CommentTree (P2-12)
        │   ├── profile/
        │   │   └── [username]/
        │   │       └── page.tsx                # Trang cá nhân, Sửa hồ sơ, Đổi mật khẩu, Kết bạn/Chặn & điểm nối Báo cáo USER (P2-13)
        │   ├── apple-icon.png
        │   ├── globals.css
        │   ├── icon.png
        │   ├── layout.tsx                      # Root layout bọc AuthProvider + SseProvider + Navbar (P2-11, P3-07)
        │   └── page.tsx                        # Social Feed (Tất cả / Bạn bè, tìm kiếm ?q= Debounce) bọc RoleGuard(["USER"], allowGuest) (P2-12)
        ├── components/
        │   ├── layout/
        │   │   ├── Navbar.tsx                  # Thanh điều hướng tách biệt tuyệt đối 3 vai trò & đồng bộ badge unreadCount (P2-11, P2-13)
        │   │   └── RoleGuard.tsx               # Khóa truy cập chéo vai trò không kế thừa (P2-11)
        │   ├── providers/
        │   │   ├── AuthProvider.tsx            # Quản lý phiên JWT, /auth/me, auto-logout 401 & đồng bộ đa tab (P2-11)
        │   │   └── SseProvider.tsx             # Quản lý 1 kết nối SSE (EventSource) duy nhất/tab dùng one-time ticket, Exponential Backoff 1s–30s & tự dọn sạch khi logout/401 (P3-07)
        │   └── ui/
        │       ├── EmptyState.tsx
        │       ├── HardBlurPlaceholder.tsx     # Khung mờ cứng HELD_FOR_REVIEW (tuyệt đối không nút nhấn xem, không <img>) & thẻ HIDDEN + Gửi kháng nghị dùng chung cho Bài viết & Chat (P3-07)
        │       ├── Modal.tsx
        │       ├── Pagination.tsx
        │       ├── PresetVisual.tsx            # Ánh xạ preset avatars/covers/groupAvatars thành huy hiệu pastel + icon Lucide (P2-13)
        │       ├── ProtectedMediaImage.tsx     # Tải ảnh GET /api/v1/media/{id} kèm Bearer cho nhóm PRIVATE & chat + revokeObjectURL (P2-12)
        │       └── StatusBadge.tsx
        ├── features/
        │   ├── auth/
        │   │   ├── LoginForm.tsx
        │   │   └── RegisterForm.tsx
        │   ├── chat/
        │   │   ├── ChatWindow.tsx              # Cửa sổ chat DIRECT/GROUP: Optimistic UI retry giữ Idempotency-Key, ảnh Bearer & khung bảo vệ (P2-13)
        │   │   ├── ConversationList.tsx        # Danh sách hội thoại, unreadCount, lastMessagePreview & modal Nhắn tin mới (P2-13)
        │   │   ├── CreateGroupChatModal.tsx    # Modal tạo nhóm chat chọn avatar preset & tối đa 50 bạn ACCEPTED/lượt (P2-13)
        │   │   └── GroupChatSettingsModal.tsx  # Quản trị nhóm chat: đổi tên/avatar (OWNER), thành viên ?q= Debounce, mời & rời nhóm (P2-13)
        │   ├── comments/
        │   │   ├── CommentForm.tsx             # Form bình luận / phản hồi <= 2000 ký tự + Idempotency-Key (P2-12)
        │   │   └── CommentTree.tsx             # Cây bình luận đa cấp responsive (visualDepth <= 3, @username, thu gọn/mở rộng, Optimistic Like) (P2-12)
        │   ├── feed/
        │   │   ├── FeedList.tsx                # Bảng tin Tất cả / Bạn bè, ?q= Debounce 350ms, Skeleton Loader & Pagination (P2-12)
        │   │   ├── PostCard.tsx                # Thẻ bài viết: Optimistic Like, Group badge, SharedPost, Sửa từ rawBody & khung bảo vệ (P2-12)
        │   │   ├── PostComposer.tsx            # Soạn bài <= 5000 ký tự + tối đa 4 ảnh tự nén <= 5MB + Idempotency-Key, nhận groupId (P2-12)
        │   │   └── SharePostModal.tsx          # Modal chia sẻ bài viết kèm caption tùy chọn & chặn nhóm PRIVATE (P2-12)
        │   ├── friends/
        │   │   ├── FriendActionButtons.tsx     # Cụm nút Kết bạn / Chấp nhận / Hủy / Nhắn tin 1–1 / Chặn / Bỏ chặn (P2-13)
        │   │   └── FriendList.tsx              # Tìm kiếm người dùng ?q= Debounce 350ms & 4 tab quản lý quan hệ (P2-13)
        │   ├── groups/
        │   │   ├── CreateGroupModal.tsx        # Modal tạo Nhóm cộng đồng (PUBLIC/PRIVATE, preset avatar an toàn) (P2-15)
        │   │   ├── EditGroupModal.tsx          # Modal chỉnh sửa nhóm (OWNER partial update + cảnh báo đổi PUBLIC <-> PRIVATE) (P2-15)
        │   │   ├── GroupCard.tsx               # Thẻ nhóm trên /groups kèm thao tác nhanh Tham gia / Gửi đơn / Hủy đơn / Vào nhóm (P2-15)
        │   │   ├── GroupFeed.tsx               # Bảng tin nhóm: PostComposer(groupId), ?q= Debounce 350ms, PostCard (OWNER xóa bài) & Pagination (P2-15)
        │   │   └── GroupMemberPanel.tsx        # Quản trị thành viên phân trang, ?q= Debounce 350ms, tab Chờ duyệt & mời tối đa 50 bạn ACCEPTED (P2-15)
        │   └── profile/
        │       ├── ChangePasswordModal.tsx     # Modal đổi mật khẩu & tự logout về /login sau khi thu hồi JWT (P2-13)
        │       └── EditProfileModal.tsx        # Modal cập nhật hồ sơ partial update, preset an toàn & tối đa 5 sở thích (P2-13)
        ├── hooks/
        │   ├── useAuth.ts
        │   ├── useDebounce.ts                  # Hook debounce tìm kiếm (mặc định 350ms) dùng chung cho Feed / Users / Groups (P2-12)
        │   ├── useIdempotencyKey.ts
        │   └── useSseEvents.ts                 # Hook lắng nghe sự kiện Realtime SSE dùng chung từ SseProvider qua ref ổn định (P3-07)
        └── lib/
            ├── api-client.ts                   # Wrapper fetch thống nhất, ApiError, Retry-After & Việt hóa lỗi (P2-11)
            ├── endpoints.ts                    # Toàn bộ hàm gọi REST API có định kiểu đầy đủ (P2-11)
            ├── formatters.ts                   # Format ngày giờ tiếng Việt, trạng thái & Retry-After (P2-11)
            ├── image-compression.ts            # Nén/resize ảnh > 5MB hoặc > 2048px xuống <= 5MB bằng Canvas API thuần (P2-12)
            ├── moderation-realtime.ts          # Helper thuần ánh xạ sự kiện SSE moderation.updated sang Post/Comment/DirectMessage/MyModerationItem (P3-07)
            ├── presets.ts                      # Danh mục preset & nhãn tiếng Việt đồng bộ ProfilePresets (P2-11)
            ├── unread-messages.ts              # Đồng bộ nhẹ tổng unreadCount & activeChatConversationId giữa /messages và Navbar qua event vikids:unread-updated (P2-13, P3-07)
            └── types/
                ├── auth.ts
                ├── content.ts
                ├── events.ts
                ├── group.ts
                ├── moderation.ts
                └── social.ts
```

---

## 2. Cấu trúc Đích Đầy đủ (Target Full Architecture — Chặng 2 đến Chặng 8)

### 2.1. Thư mục gốc (Root)

```text
lamDoAnBanMoi/
├── AGENTS.md
├── .agents/
│   └── skills/                                 # Skill nội bộ vikids-code-review (tracked in Git) + các skill RULE-W02 [GITIGNORED] (ui-ux-pro-max, postgres-best-practices, java-springboot, fastapi, expo, react-native-skills)
├── .github/
│   ├── dependabot.yml                          # Tự động mở PR cập nhật phiên bản/bảo mật dependencies hàng tháng (monthly) vào nhánh dev (Maven, npm, pip, Actions)
│   ├── pull_request_template.md
│   └── workflows/
│       ├── ci.yml                              # GitHub Actions CI (dựng sớm từ Chặng 2): paths-filter, Guardrails, PR title, Backend+PG16, Frontend, AI, Mobile & CI Gate
│       └── cd-release.yml                      # (Chặng 8) CD build/push Docker image lên GHCR & tạo GitHub Release theo tag v*
├── docker-compose.yml                          # Full-stack orchestration (DB, Backend, AI, Frontend; bổ sung Redis 7 ở Chặng 8)
├── README.md
├── .editorconfig                               # Chuẩn format tự động đa ngôn ngữ cho IDE/Editor
├── .gitignore
├── docs/
│   ├── architecture.md
│   ├── 01-srs-and-use-cases.md
│   ├── 02-business-flows.md
│   ├── 03-database-design.md
│   ├── 04-api-contracts.md
│   ├── 05-project-rules.md
│   ├── 06-project-structure.md
│   ├── 07-implementation-tasks.md
│   ├── 08-progress-log.md                      # Nhật ký tiến độ tích lũy
│   ├── 09-ml-evaluation-report.md              # (Chặng 4 & 8) Báo cáo thực nghiệm AI & Error Analysis
│   ├── git-workflow.md                         # Quy trình Git, PR, Release & Backup/Rollback
│   └── diagrams/                               # Sơ đồ PlantUML (.puml) & DBML: Architecture/, Database/, Sequences/, Use Case/
├── certs/                                      # [GITIGNORED] Chứa ca.crt, *.crt, *.key, *.p12 sinh cục bộ cho mTLS (tuyệt đối không commit)
├── scripts/
│   ├── dev-up.ps1                              # Khởi chạy nhanh toàn bộ stack trên Windows
│   ├── generate-mtls-certs.ps1                 # (P4-00) Script tạo Internal CA & chứng chỉ mTLS cục bộ trên Windows (ca.crt, ai-service.*, backend-keystore.p12, truststore.p12)
│   ├── generate-mtls-certs.sh                  # (P4-00) Script tương đương trên Linux/macOS
│   └── smoke-test.ps1                          # Kiểm thử end-to-end nhanh 3 tầng
├── storage/                                    # [GITIGNORED] Lưu tệp ảnh upload cục bộ (IMAGE <= 5MB)
│   └── uploads/
├── backend/
├── ai-service/
├── frontend/                                   # Web App (Next.js 15: Social + Moderation 24/7 + Admin)
└── mobile/                                     # (Chặng 7) Android App (React Native / Expo: Social USER role)
```

---

### 2.2. Tầng Core Backend (`backend/`) — Package-by-Feature

> **Quy chuẩn Hybrid (`package-by-feature` + sub-package theo tầng vai trò):**
> - **Feature nhỏ (`< 8` file)** (như `health/`, `user/`, `report/`, `appeal/`): giữ phẳng trực tiếp trong thư mục feature để tránh tạo thư mục lồng quá sâu.
> - **Feature lớn (`>= 8` file)** (như `auth/`, `moderation/`, `chat/`, `group/`...): bắt buộc gom vào các sub-package theo tầng vai trò: `controller/` (`*Controller.java`), `dto/` (`*Dtos.java`, `*Request.java`, `*Response.java`), `entity/` (`*Entity.java`, `*Id.java`), `repository/` (`*Repository.java`), `service/` (`*Service.java`), và tùy chọn `security/` (Filter, JWT Provider, Guard — chỉ tạo ở `auth/` hoặc module bảo mật). Chỉ tạo sub-package thực sự có file (không tạo thư mục rỗng) và giữ nguyên các sub-package đặc thù đã thiết kế sẵn như `worker/`, `policy/` trong `moderation/`.

```text
backend/
├── Dockerfile                                  # (Chặng 8)
├── pom.xml
├── mvnw / mvnw.cmd
├── .env.example
└── src/
    ├── main/
    │   ├── java/com/vikids/social/
    │   │   ├── ViKidsApplication.java
    │   │   ├── common/                         # Thành phần dùng chung
    │   │   │   ├── enums/                      # Role, UserStatus, VisibilityStatus, ReviewStatus, RiskTier, EntityType, MediaType...
    │   │   │   ├── exception/                  # ResourceNotFoundException, ForbiddenException, ConflictException...
    │   │   │   ├── GlobalExceptionHandler.java
    │   │   │   ├── PageResponse.java           # Chuẩn { items, page, size, totalItems, totalPages, hasNext }
    │   │   │   ├── HashUtils.java              # SHA-256 request_hash & file checksum
    │   │   │   ├── ProfilePresets.java         # Whitelist tĩnh an toàn cho avatarUrl, coverUrl, groupAvatars & 8 mã interests (GET /api/v1/presets)
    │   │   │   └── ProfanityMasker.java        # Che nhanh ~20–30 từ chửi tục nặng thành *** CHỈ ở tầng DTO (USER/GUEST & SSE dm.message_received), bật/tắt qua vikids.profanity-mask.enabled; không ghi đè DB/AI/Moderator
    │   │   ├── config/
    │   │   │   ├── AiClientConfig.java         # (P4-00) Dựng SSLContext nạp backend-keystore.p12 + truststore.p12 cho RestClient (JdkClientHttpRequestFactory) gọi AI Service khi bật mTLS
    │   │   │   ├── SecurityConfig.java
    │   │   │   ├── OpenApiConfig.java          # Cấu hình OpenAPI 3 + JWT Bearer (bearerAuth), chỉ @Profile({"local", "dev"})
    │   │   │   ├── CacheConfig.java            # Spring Cache + Caffeine từ Chặng 2 (nâng cấp Redis 7 ở Chặng 8): cache hiệu năng + cache vai trò/ma trận permissions RBAC + toàn bộ bộ đếm Chống spam 5 lớp (Rate Limit phân tầng, dup:{userId}:{entityType}:{hash}, strike/cooldown:{userId}, false_report:{reporterId} — 0 bảng DB mới)
    │   │   │   ├── RateLimitFilter.java        # Chống spam Lớp 1–3: Rate Limit phân tầng theo (userId, actionType) & tuổi tài khoản < 24h (posts 5/2, comments 15/5, messages 30/10, upload 10/3, reports 10/h, appeals 3/d, login/register/mời nhóm), kiểm tra Strike Cooldown (15m/2h) & chặn lặp văn bản SHA-256 -> 429 TOO_MANY_REQUESTS + Retry-After
    │   │   │   ├── RequestIdFilter.java        # Correlation ID (X-Request-Id) gắn MDC log xuyên suốt 3 tầng
    │   │   │   ├── ViKidsProperties.java
    │   │   │   ├── AsyncSchedulingConfig.java
    │   │   │   ├── DevDataSeeder.java          # Seed admin, mod1, mod2, user1, user2 ở profile local/dev (gán vai trò qua user_roles)
    │   │   │   └── WebConfig.java
    │   │   ├── health/
    │   │   │   └── HealthController.java
    │   │   ├── auth/                           # UC-01 & RBAC 3 bảng (roles, user_roles, permissions): Register, Login, Logout (JWT revocation), Change Password, Me, JWT & Permission Guard
    │   │   │   ├── controller/
    │   │   │   │   └── AuthController.java
    │   │   │   ├── dto/
    │   │   │   │   └── AuthDtos.java
    │   │   │   ├── entity/
    │   │   │   │   ├── PermissionEntity.java   # Bảng permissions (PK (role_code, function_code, command_code), @EmbeddedId PermissionId)
    │   │   │   │   ├── PermissionId.java       # @Embeddable composite key (roleCode, functionCode, commandCode) cho PermissionEntity
    │   │   │   │   ├── RoleEntity.java         # Bảng roles (code VARCHAR(32) PK, description, created_at)
    │   │   │   │   ├── UserRoleEntity.java     # Bảng user_roles (PK (user_id, role_code), assigned_by, assigned_at)
    │   │   │   │   └── UserRoleId.java         # @Embeddable composite key (userId, roleCode) cho UserRoleEntity
    │   │   │   ├── repository/
    │   │   │   │   ├── PermissionRepository.java
    │   │   │   │   ├── RoleRepository.java
    │   │   │   │   └── UserRoleRepository.java
    │   │   │   ├── security/
    │   │   │   │   ├── JwtAuthenticationFilter.java
    │   │   │   │   ├── JwtTokenProvider.java
    │   │   │   │   └── PermissionGuard.java    # Bean kiểm tra fail-closed (401 → 403 thiếu (function_code, command_code)) dùng trong @PreAuthorize / Security layer
    │   │   │   └── service/
    │   │   │       ├── AuthService.java
    │   │   │       ├── RbacPermissionService.java  # Nạp & cache vai trò hiệu lực + tập (function_code, command_code) trên Spring Cache (Caffeine → Redis 7); evict ngay khi user_roles/permissions thay đổi
    │   │   │       └── TokenBlacklistService.java  # Thu hồi JWT vào Cache tới hết hạn khi logout / đổi mật khẩu / đổi vai trò
    │   │   ├── user/                           # Tài khoản & hồ sơ cá nhân 1–1 (profiles)
    │   │   │   ├── UserEntity.java             # Không còn cột role (đã tách sang user_roles ở V2)
    │   │   │   ├── ProfileEntity.java      # Quan hệ @OneToOne + @MapsId với UserEntity (9 cột)
    │   │   │   ├── UserRepository.java
    │   │   │   ├── ProfileRepository.java
    │   │   │   ├── UserController.java
    │   │   │   ├── UserService.java
    │   │   │   └── UserDtos.java
    │   │   ├── post/                           # UC-02 & UC-03: Bài viết, Feed, Share, Like bài viết *(nợ kỹ thuật nhẹ: 9 file phẳng hiện tại — tách sub-packages ở PR refactor(backend) riêng)*
    │   │   │   ├── PostCacheService.java
    │   │   │   ├── PostEntity.java
    │   │   │   ├── PostLikeEntity.java
    │   │   │   ├── PostLikeId.java
    │   │   │   ├── PostRepository.java
    │   │   │   ├── PostLikeRepository.java
    │   │   │   ├── PostController.java
    │   │   │   ├── PostService.java
    │   │   │   └── PostDtos.java
    │   │   ├── comment/                        # UC-03: Bình luận đa cấp (depth <= 32), Like bình luận (Hybrid >= 8 file)
    │   │   │   ├── controller/
    │   │   │   │   └── CommentController.java
    │   │   │   ├── dto/
    │   │   │   │   └── CommentDtos.java
    │   │   │   ├── entity/
    │   │   │   │   ├── CommentEntity.java
    │   │   │   │   ├── CommentLikeEntity.java
    │   │   │   │   └── CommentLikeId.java
    │   │   │   ├── repository/
    │   │   │   │   ├── CommentLikeRepository.java
    │   │   │   │   └── CommentRepository.java
    │   │   │   └── service/
    │   │   │       └── CommentService.java
    │   │   ├── media/                          # UC-02, UC-04 & UC-08: Upload & phục vụ ảnh IMAGE (strip 100% EXIF/GPS + nén trung gian 20MB -> <=5MB, RBAC + nosniff + ETag) dùng chung Post & DM + dọn ảnh mồ côi 24h + OCR & Visual Safety metadata (Hybrid >= 8 file)
    │   │   │   ├── controller/
    │   │   │   │   └── MediaController.java
    │   │   │   ├── dto/
    │   │   │   │   └── MediaDtos.java
    │   │   │   ├── entity/
    │   │   │   │   └── MediaFileEntity.java
    │   │   │   ├── repository/
    │   │   │   │   └── MediaFileRepository.java
    │   │   │   └── service/
    │   │   │       ├── ImageCompressionService.java # Luôn chuẩn hóa hướng & xóa sạch EXIF/GPS cho 100% ảnh (kể cả <=5MB); nén/resize nếu >5MB (trần DoS 20MB) xuống <=5MB trước khi tính SHA-256
    │   │   │       ├── LocalMediaStorageService.java
    │   │   │       ├── MediaService.java
    │   │   │       ├── MediaStorageService.java # Interface lưu trữ tệp (sẵn sàng chuyển sang S3/MinIO)
    │   │   │       └── OrphanMediaCleanupJob.java # @Scheduled dọn ảnh chưa gắn Post/DM quá 24h
    │   │   ├── friendship/                     # UC-04: Kết bạn, lời mời & Chặn người dùng (Block)
    │   │   │   ├── FriendshipEntity.java       # Bảng friendships (PK (user_low_id, user_high_id), @EmbeddedId FriendshipId)
    │   │   │   ├── FriendshipId.java           # @Embeddable composite key (userLowId, userHighId) cho FriendshipEntity
    │   │   │   ├── FriendshipRepository.java
    │   │   │   ├── FriendshipController.java
    │   │   │   ├── FriendshipService.java
    │   │   │   └── FriendshipDtos.java
    │   │   ├── chat/                           # UC-04: Nhắn tin 1–1 (DIRECT) & Nhóm chat (GROUP, không giới hạn thành viên, phân trang members, @Async SSE fan-out, placeholder khi chặn, phân quyền Lớp 3 qua conversation_roles/conversation_role_permissions), bảo vệ ảnh chat (HIGH -> HELD_FOR_REVIEW + QUEUED chỉ mở đúng 1 ảnh, CRITICAL -> HIDDEN + NOT_REQUIRED Zero-Human-Eyes) & 10 tin ngữ cảnh khi bị Report/Appeal (Hybrid >= 8 file)
    │   │   │   ├── controller/
    │   │   │   │   └── ChatController.java
    │   │   │   ├── dto/
    │   │   │   │   └── ChatDtos.java
    │   │   │   ├── entity/
    │   │   │   │   ├── ConversationEntity.java
    │   │   │   │   ├── ConversationParticipantEntity.java  # Cột role_code FK -> conversation_roles(code)
    │   │   │   │   ├── ConversationParticipantId.java      # @Embeddable composite key (conversationId, userId)
    │   │   │   │   ├── ConversationRoleEntity.java         # Bảng conversation_roles (code VARCHAR(16) PK: OWNER, MEMBER)
    │   │   │   │   ├── ConversationRolePermissionEntity.java # Bảng conversation_role_permissions (PK (role_code, function_code, command_code))
    │   │   │   │   ├── ConversationRolePermissionId.java   # @Embeddable composite key (roleCode, functionCode, commandCode)
    │   │   │   │   └── DirectMessageEntity.java
    │   │   │   ├── repository/
    │   │   │   │   ├── ConversationParticipantRepository.java
    │   │   │   │   ├── ConversationRepository.java
    │   │   │   │   ├── ConversationRolePermissionRepository.java
    │   │   │   │   ├── ConversationRoleRepository.java
    │   │   │   │   └── DirectMessageRepository.java
    │   │   │   ├── security/
    │   │   │   │   └── ConversationPermissionGuard.java    # Kiểm tra Lớp 3 fail-closed 403 đối chiếu conversation_role_permissions
    │   │   │   └── service/
    │   │   │       ├── ChatRealtimeDispatcher.java         # @Async("chatEventExecutor") + @TransactionalEventListener(AFTER_COMMIT)
    │   │   │       ├── ChatService.java
    │   │   │       └── ConversationPermissionService.java  # Nạp & cache CACHE_CONVERSATION_ROLE_PERMISSIONS trên Spring Cache
    │   │   ├── group/                          # UC-04: Nhóm cộng đồng (PUBLIC / PRIVATE, không giới hạn thành viên, duyệt đơn, RBAC nhóm kín & phân quyền Lớp 3 qua group_roles/group_role_permissions; Hybrid >= 8 file)
    │   │   │   ├── controller/
    │   │   │   │   └── GroupController.java
    │   │   │   ├── dto/
    │   │   │   │   └── GroupDtos.java
    │   │   │   ├── entity/
    │   │   │   │   ├── GroupEntity.java
    │   │   │   │   ├── GroupMemberEntity.java              # Cột role_code FK -> group_roles(code)
    │   │   │   │   ├── GroupMemberId.java
    │   │   │   │   ├── GroupRoleEntity.java                # Bảng group_roles (code VARCHAR(16) PK: OWNER, MEMBER)
    │   │   │   │   ├── GroupRolePermissionEntity.java      # Bảng group_role_permissions (PK (role_code, function_code, command_code))
    │   │   │   │   └── GroupRolePermissionId.java          # @Embeddable composite key (roleCode, functionCode, commandCode)
    │   │   │   ├── repository/
    │   │   │   │   ├── GroupMemberRepository.java
    │   │   │   │   ├── GroupRepository.java
    │   │   │   │   ├── GroupRolePermissionRepository.java
    │   │   │   │   └── GroupRoleRepository.java
    │   │   │   ├── security/
    │   │   │   │   └── GroupPermissionGuard.java           # Kiểm tra Lớp 3 fail-closed 403 đối chiếu group_role_permissions (nạp cache Spring Cache)
    │   │   │   └── service/
    │   │   │       ├── GroupPermissionService.java
    │   │   │       └── GroupService.java
    │   │   ├── moderation/                     # UC-06..UC-11: Hàng đợi, Worker, Policy Engine, Duyệt 24/7 *(nợ kỹ thuật nhẹ: ModerationDtos.java & ModerationPreviewController.java đang ở root — di chuyển vào dto/ & controller/ ở PR refactor(backend) riêng)*
    │   │   │   ├── controller/
    │   │   │   │   ├── ModerationQueueController.java      # (Chặng 5)
    │   │   │   │   └── MyModerationController.java
    │   │   │   ├── dto/
    │   │   │   │   └── MyModerationDtos.java
    │   │   │   ├── entity/
    │   │   │   │   ├── AiAnalysisEntity.java
    │   │   │   │   ├── HarassmentEventEntity.java          # (Chặng 4)
    │   │   │   │   ├── ModerationClaimEntity.java
    │   │   │   │   ├── ModerationClaimId.java
    │   │   │   │   ├── ModerationDecisionEntity.java       # (Chặng 5)
    │   │   │   │   ├── ModerationJobEntity.java
    │   │   │   │   └── ModeratorDutySessionEntity.java     # (Chặng 5)
    │   │   │   ├── policy/
    │   │   │   │   ├── PolicyConfig.java
    │   │   │   │   ├── PolicyEngine.java
    │   │   │   │   ├── PriorityScoreRefreshJob.java
    │   │   │   │   ├── PriorityScoreService.java           # Tính & cập nhật priority_score theo W_tier, trần report min(25*effective_report_count, 100), view_count & age_minutes + gom ca >=5 QUEUED về USER
    │   │   │   │   └── SpamStrikeAndAggregationService.java
    │   │   │   ├── repository/
    │   │   │   │   ├── AiAnalysisRepository.java
    │   │   │   │   ├── HarassmentEventRepository.java      # (Chặng 4)
    │   │   │   │   ├── ModerationClaimRepository.java
    │   │   │   │   ├── ModerationDecisionRepository.java   # (Chặng 5)
    │   │   │   │   ├── ModerationJobRepository.java
    │   │   │   │   ├── ModeratorDutySessionRepository.java # (Chặng 5)
    │   │   │   │   └── MyModerationRepository.java
    │   │   │   ├── service/
    │   │   │   │   ├── ModerationAutoAssignService.java    # Hook Chặng 3; triển khai thật ở Chặng 5 (P5-08)
    │   │   │   │   ├── ModerationJobEnqueueService.java
    │   │   │   │   ├── ModerationRealtimeEventPublisher.java
    │   │   │   │   ├── ModerationWorkflowService.java      # (Chặng 5)
    │   │   │   │   └── MyModerationService.java
    │   │   │   ├── worker/
    │   │   │   │   ├── AiModerationClient.java
    │   │   │   │   ├── ContextBuilderService.java
    │   │   │   │   ├── LockedModerationTarget.java
    │   │   │   │   ├── ModerationJobProcessor.java
    │   │   │   │   ├── ModerationWorker.java
    │   │   │   │   └── StaleModerationGuard.java
    │   │   │   ├── ModerationDtos.java
    │   │   │   └── ModerationPreviewController.java
    │   │   ├── report/                         # UC-05: Báo cáo POST / COMMENT / DIRECT_MESSAGE / USER / GROUP (chỉ tăng priority_score có trần <= 100, không tự ẩn/khóa; False Report tracking)
    │   │   │   ├── ReportEntity.java
    │   │   │   ├── ReportRepository.java
    │   │   │   ├── ReportController.java
    │   │   │   ├── ReportService.java
    │   │   │   └── ReportDtos.java
    │   │   ├── appeal/                         # UC-05 & UC-12: Kháng nghị & giải quyết kháng nghị
    │   │   │   ├── AppealEntity.java
    │   │   │   ├── AppealRepository.java
    │   │   │   ├── AppealController.java
    │   │   │   ├── AppealService.java
    │   │   │   └── AppealDtos.java
    │   │   ├── audit/                          # Nhật ký kiểm toán bất biến (append-only)
    │   │   │   ├── AuditLogEntity.java
    │   │   │   ├── AuditLogRepository.java
    │   │   │   └── AuditService.java
    │   │   ├── admin/                          # UC-13: Quản trị tài khoản, vai trò (user_roles), ma trận permissions (/admin/roles*), nhóm, chính sách & audit
    │   │   │   ├── AdminController.java
    │   │   │   ├── AdminService.java
    │   │   │   └── AdminDtos.java
    │   │   └── realtime/                       # Kênh SSE + One-time SSE Ticket
    │   │       ├── SseBroadcaster.java
    │   │       ├── SseController.java
    │   │       ├── SseDtos.java
    │   │       └── SseTicketService.java
    │   └── resources/
    │       ├── application.yml
    │       ├── application-local.yml
    │       ├── application-docker.yml
    │       └── db/migration/
    │           ├── V1__init_schema.sql                   # 6 bảng nền (KHÔNG chỉnh sửa)
    │           ├── V2__social_moderation_core.sql        # +9 bảng (roles, user_roles, permissions, profiles, media_files, moderation_decisions, moderation_claims, reports, appeals) — tổng 15 bảng
    │           ├── V3__social_interactions_and_chat.sql  # +12 bảng (gồm 4 bảng phân quyền nhóm conversation_roles/conversation_role_permissions & group_roles/group_role_permissions, groups, group_members, conversations GROUP & ALTER TABLE posts ADD group_id) — tổng 27 bảng
    │           ├── V4__harassment_events.sql             # +1 bảng (harassment_events) — nâng tổng lên 28 trước V5
    │           └── V5__moderator_duty_status.sql         # (Chặng 5) +1 bảng (moderator_duty_sessions) — đủ 29 bảng
    └── test/
        ├── java/com/vikids/social/
        │   ├── TestWorkerDefaultsEnvironmentPostProcessor.java
        │   ├── ViKidsApplicationTests.java
        │   ├── auth/
        │   │   ├── AuthIntegrationTest.java
        │   │   ├── NonDevProfileSecurityIntegrationTest.java
        │   │   └── RbacStrictSeparationIntegrationTest.java
        │   ├── chat/ChatIntegrationTest.java
        │   ├── comment/CommentIntegrationTest.java
        │   ├── common/
        │   │   ├── GlobalExceptionHandlerTest.java
        │   │   └── ProfanityMaskerTest.java
        │   ├── friendship/FriendshipIntegrationTest.java
        │   ├── group/GroupIntegrationTest.java
        │   ├── media/
        │   │   ├── ImageCompressionServiceTest.java
        │   │   ├── LocalMediaStorageServiceTest.java
        │   │   ├── MediaIntegrationTest.java
        │   │   ├── MediaServiceTest.java
        │   │   └── OrphanMediaCleanupJobTest.java
        │   ├── moderation/
        │   │   ├── AiClientMtlsIntegrationTest.java    # (P4-00) Kiểm chứng bắt tay mTLS thật & từ chối chứng chỉ lạ/thiếu chứng chỉ
        │   │   ├── AiModerationClientTest.java
        │   │   ├── ContextBuilderServiceIntegrationTest.java
        │   │   ├── ModerationClaimConflictTest.java    # (Chặng 5)
        │   │   ├── ModerationWorkerIntegrationTest.java
        │   │   ├── PolicyAndPriorityIntegrationTest.java
        │   │   ├── PolicyEngineUnitTest.java
        │   │   ├── PriorityScoreAndSpamUnitTest.java
        │   │   ├── PublishFirstTransactionIntegrationTest.java
        │   │   └── StaleAndHumanDecisionGuardIntegrationTest.java
        │   ├── post/PostIntegrationTest.java
        │   ├── realtime/
        │   │   ├── SseBroadcasterUnitTest.java
        │   │   └── SseRealtimeIntegrationTest.java
        │   └── report/ReportAndAppealTest.java         # (Chặng 5/8)
        └── resources/META-INF/spring.factories
```

---

### 2.3. Tầng AI Service & Thực nghiệm ML (`ai-service/`)

```text
ai-service/
├── Dockerfile                                  # (Chặng 8)
├── pyproject.toml                              # Cấu hình Pytest & Ruff (line-length = 100)
├── requirements.txt                            # Runtime FastAPI + Text Inference
├── requirements-dev.txt                        # Dev & CI lightweight (pytest, httpx, ruff)
├── requirements-train.txt                      # Training & Evaluation (PyTorch, Transformers, scikit-learn)
├── requirements-multimodal.txt                 # (Chặng 6) OCR tiếng Việt (PaddleOCR/VietOCR) & Visual Safety pretrained (CLIP/SigLIP/ViT NSFW)
├── .env.example
├── run_mtls.py                                 # (P4-00) Entrypoint khởi chạy Uvicorn bật mTLS (ssl.CERT_REQUIRED + TLS 1.3)
├── app/                                        # Runtime API (CHỈ phục vụ suy luận)
│   ├── __init__.py
│   ├── main.py                                 # FastAPI app + lifespan load model
│   ├── config.py                               # Pydantic Settings (AI_ENGINE_MODE, model_version, threshold, token)
│   ├── core/
│   │   ├── security.py                         # verify_internal_token (hmac.compare_digest)
│   │   └── logging.py
│   ├── api/
│   │   ├── health.py                           # GET /health
│   │   └── moderate.py                         # POST /api/v1/moderate, /moderate/text, /moderate/multimodal
│   ├── schemas/
│   │   ├── common.py
│   │   ├── text_moderation.py
│   │   └── multimodal_moderation.py
│   ├── pipelines/
│   │   ├── text/
│   │   │   ├── normalizer.py                   # Chuẩn hóa tiếng Việt, teencode, tiếng lóng, kéo dài ký tự
│   │   │   ├── lexicon.py                      # Quét từ cấm, chửi thề, biến thể lách luật có phiên bản
│   │   │   ├── baseline_predictor.py           # TF-IDF + LogisticRegression/SVM
│   │   │   └── transformer_predictor.py        # ViSoBERT / PhoBERT inference
│   │   ├── context/
│   │   │   ├── context_analyzer.py             # Nhận diện trích dẫn, can ngăn, xin lỗi, dấu hiệu mỉa mai
│   │   │   ├── target_resolver.py              # @mention -> reply_parent -> context -> UNKNOWN
│   │   │   └── harassment_detector.py          # Chuỗi bình luận công kích lặp lại & evidence_comment_ids
│   │   └── multimodal/                         # (Chặng 6) OCR chữ trên ảnh/meme, Visual Safety (NSFW/Bạo lực) & hợp nhất Caption
│   │       ├── ocr_extractor.py                # OCR chữ tiếng Việt trên ảnh/meme/ảnh chụp màn hình (PaddleOCR / VietOCR)
│   │       ├── visual_safety.py                # Kiểm duyệt ảnh khiêu dâm (NSFW) & bạo lực/máu me bằng model pretrained (CLIP/SigLIP/ViT)
│   │       └── multimodal_fusion.py            # Hợp nhất điểm & tín hiệu từ caption_or_text + ocr + visual_nsfw + visual_violence
│   └── services/
│       └── moderation_orchestrator.py
├── lexicons/
│   └── vi_toxic_lexicon_v1.json
├── training/                                   # Offline ML Training (không import vào app/)
│   ├── __init__.py
│   ├── collect_dataset.py                      # (P4-01) Thu thập ViHSD & gộp curated_vi_edge_cases.jsonl -> data/standardized/
│   ├── curated_vi_edge_cases.jsonl             # (P4-01) 200 mẫu edge-case học sinh Việt Nam (100 CLEAN / 100 TOXIC, 8 slice_tags)
│   ├── preprocess_dataset.py                   # (P4-02) Khử trùng text_hash, chia train/val/test chống data leakage (seed=42) -> data/processed/
│   ├── train_baseline.py                       # (P4-03) Huấn luyện & đối chứng Baseline TF-IDF (word + char_wb) + LogReg / Calibrated LinearSVC -> artifacts/baseline/
│   ├── train_transformer.py
│   └── tune_threshold.py
├── evaluation/
│   ├── evaluate_models.py
│   ├── benchmark_latency.py
│   └── error_analysis.py
├── tests/
│   ├── test_collect_dataset.py                 # (P4-01) Kiểm thử pipeline collect_dataset.py (offline tmp_path, RULE-M02)
│   ├── test_main.py                            # Bộ kiểm thử nền (Chặng 2: /health, token 401, advisory CLEAN/TOXIC)
│   ├── test_mtls.py                            # (P4-00) Kiểm thử tích hợp Uvicorn mTLS (TLS 1.3 + CERT_REQUIRED + Bearer 401)
│   ├── test_normalizer_and_lexicon.py          # (P4-01) Kiểm thử normalizer.py & lexicon.py (vi-lexicon-v1, whitelist, lách luật)
│   ├── test_preprocess_dataset.py              # (P4-02) Kiểm thử preprocess_dataset.py (0 leakage, group-aware, conflict policy, seed=42)
│   ├── test_train_baseline.py                  # (P4-03) Kiểm thử pure metric/threshold/anti-leakage (CI) & train/reload sklearn (local)
│   ├── test_health_and_auth.py
│   ├── test_text_moderation.py
│   ├── test_target_and_harassment.py
│   └── test_multimodal.py
├── data/                                       # [GITIGNORED]
└── artifacts/                                  # [GITIGNORED]
```

---

### 2.4. Tầng Frontend (`frontend/`) — Next.js 15 App Router + Tailwind CSS

```text
frontend/
├── Dockerfile                                  # (Chặng 8)
├── package.json
├── tsconfig.json
├── next.config.ts
├── postcss.config.mjs                          # Cấu hình Tailwind CSS v4 (@tailwindcss/postcss)
├── .env.example
├── public/
│   ├── logo-vikids.png
│   └── logo-vikids-icon.png
└── src/
    ├── app/
    │   ├── apple-icon.png
    │   ├── icon.png
    │   ├── globals.css                         # Tailwind CSS setup & design tokens ViKids
    │   ├── layout.tsx                          # Root layout + AuthProvider + SseProvider
    │   ├── page.tsx                            # Social Feed (Tất cả / Bạn bè)
    │   ├── (auth)/
    │   │   ├── login/page.tsx
    │   │   └── register/page.tsx
    │   ├── posts/[postId]/page.tsx             # Chi tiết bài viết, Share, Like & Cây bình luận kéo dài
    │   ├── profile/[username]/page.tsx         # Trang cá nhân, nút Kết bạn / Chặn / Nhắn tin / Báo cáo người dùng (USER)
    │   ├── friends/page.tsx                    # Quản lý bạn bè, lời mời & danh sách chặn
    │   ├── groups/
    │   │   ├── page.tsx                        # Khám phá Nhóm cộng đồng & danh sách nhóm đã tham gia
    │   │   └── [groupId]/page.tsx              # Chi tiết nhóm, bảng tin trong nhóm, quản lý thành viên & duyệt đơn PRIVATE
    │   ├── messages/page.tsx                   # Nhắn tin 1–1 & Nhóm chat (GROUP) realtime + nút Báo cáo tin nhắn
    │   ├── me/moderation/page.tsx              # Theo dõi trạng thái kiểm duyệt & kháng nghị cá nhân
    │   ├── moderation/                         # Khu vực Kiểm duyệt viên người Việt 24/7
    │   │   ├── layout.tsx                      # Sidebar + nút gạt DutyToggle (ON_DUTY/OFF_DUTY) + thanh SLA / Queue Stats
    │   │   ├── queue/page.tsx                  # Hàng chờ ưu tiên theo priority_score DESC (tab "Được giao cho tôi", nút "Nhận mục tiếp theo", lọc entityType gồm USER, GROUP & riskTier=CRITICAL|HIGH|REVIEW|UNKNOWN)
    │   │   ├── items/[entityType]/[id]/page.tsx# Chi tiết kiểm duyệt toàn cảnh (chuỗi cmt, ảnh/OCR, AI, ảnh chat HIGH chỉ mở đúng 1 ảnh khi AI tự đẩy / mở 10 tin khi Report/Appeal, hồ sơ USER hoặc Nhóm GROUP; Claim, Decision gồm SUSPEND_USER & SUSPEND_GROUP/RESTORE_GROUP)
    │   │   ├── appeals/page.tsx                # Xử lý kháng nghị
    │   │   └── audit-logs/page.tsx             # Tra cứu lịch sử kiểm toán phạm vi kiểm duyệt (GET /api/v1/moderation/audit-logs)
    │   └── admin/
    │       ├── users/page.tsx                  # Quản trị tài khoản, tạo trực tiếp tài khoản MODERATOR & phân quyền (không cộng dồn)
    │       ├── roles/page.tsx                  # Quản trị danh mục vai trò & ma trận permissions (/api/v1/admin/roles*)
    │       ├── groups/page.tsx                 # Quản lý Nhóm cộng đồng (GET /api/v1/admin/groups, PATCH /api/v1/admin/groups/{id}/status)
    │       └── system/page.tsx                 # Giám sát hệ thống/ca trực (GET /api/v1/admin/system/stats), Audit Logs & cấu hình Policy
    ├── components/
    │   ├── layout/{Navbar.tsx, RoleGuard.tsx}  # RoleGuard: khóa tuyệt đối truy cập chéo vai trò USER / MODERATOR / ADMIN (không kế thừa)
    │   ├── providers/{AuthProvider.tsx, SseProvider.tsx}
    │   └── ui/{StatusBadge.tsx, HardBlurPlaceholder.tsx, PresetVisual.tsx, ProtectedMediaImage.tsx, Modal.tsx, EmptyState.tsx, Pagination.tsx} # HardBlurPlaceholder: khung mờ cứng dùng chung cho mọi ảnh HELD_FOR_REVIEW (dựng ở P3-07, hoàn thiện multimodal ở P6-05 — tuyệt đối không có nút "Nhấn để xem")
    ├── features/
    │   ├── auth/{LoginForm.tsx, RegisterForm.tsx}
    │   ├── feed/{PostComposer.tsx, PostCard.tsx, SharePostModal.tsx, FeedList.tsx} # PostComposer tự nén/resize ảnh >5MB (<=2048px, <=5MB) bằng Canvas/browser-image-compression; PostCard dùng HardBlurPlaceholder cho ảnh HELD_FOR_REVIEW (Visual Safety/OCR HIGH — không có nút nhấn xem) & thẻ ẩn + nút Kháng nghị khi HIDDEN
    │   ├── comments/{CommentTree.tsx, CommentForm.tsx}
    │   ├── friends/{FriendActionButtons.tsx, FriendList.tsx}
    │   ├── groups/{GroupCard.tsx, CreateGroupModal.tsx, EditGroupModal.tsx, GroupMemberPanel.tsx, GroupFeed.tsx}
    │   ├── profile/{ChangePasswordModal.tsx, EditProfileModal.tsx}
    │   ├── chat/{ConversationList.tsx, ChatWindow.tsx, CreateGroupChatModal.tsx, GroupChatSettingsModal.tsx} # Hỗ trợ chat 1–1 & Nhóm chat (tạo nhóm, phân trang thành viên, placeholder khi chặn), tự nén ảnh >5MB (Canvas/browser-image-compression -> <=5MB); dùng chung HardBlurPlaceholder ("Ảnh đang được kiểm duyệt viên ưu tiên kiểm tra", không có nút nhấn xem) khi ảnh HIGH (Visual Safety/OCR -> HELD_FOR_REVIEW + QUEUED), thẻ ẩn + nút Kháng nghị khi HIDDEN (CRITICAL/Mod HIDE), người nhận giữ nút Báo cáo/Chặn nhanh
    │   ├── reports/ReportModal.tsx             # Hỗ trợ POST / COMMENT / DIRECT_MESSAGE / USER / GROUP
    │   ├── appeals/AppealModal.tsx
    │   └── moderation/
    │       ├── DutyToggle.tsx                  # (Chặng 5) Nút gạt Đang trực (ON_DUTY) / Nghỉ trực (OFF_DUTY) gọi PATCH /moderation/me/duty
    │       ├── QueueTable.tsx
    │       ├── AiEvidencePanel.tsx             # Điểm AI, nguồn caption_or_text/ocr/visual_nsfw/visual_violence, target, repeated evidence
    │       ├── MediaEvidenceViewer.tsx         # (Scaffold Chặng 5 P5-06, nâng cấp OCR/Visual Safety Chặng 6 P6-05) Chỉ dùng trên UI Moderator: hiển thị ảnh kèm khung chữ OCR, điểm Visual Safety & làm mờ mềm mặc định (blur + nút "Nhấn để xem") để bảo vệ mắt nhân viên kiểm duyệt
    │       ├── DecisionPanel.tsx               # Claim, Approve/Flag/Hide/Restore, humanLabel, edgeCaseTags, reason
    │       └── AuditTimeline.tsx
    ├── hooks/
    │   ├── useAuth.ts
    │   ├── useDebounce.ts
    │   ├── useSseEvents.ts                     # Gọi /events/ticket rồi mở EventSource
    │   └── useIdempotencyKey.ts
    └── lib/
        ├── api-client.ts                       # Wrapper fetch thống nhất (Bearer token, Idempotency-Key, error parsing)
        ├── endpoints.ts                        # Các hàm gọi API có định kiểu đầy đủ
        ├── image-compression.ts                # Nén/resize ảnh client (>5MB -> <=5MB, <=2048px)
        ├── moderation-realtime.ts              # Đồng bộ trạng thái moderation.updated realtime trên UI
        ├── presets.ts                          # Danh mục preset an toàn (avatarUrl, coverUrl, groupAvatars, interests) đồng bộ GET /api/v1/presets
        ├── formatters.ts                       # Format ngày giờ tiếng Việt, nhãn trạng thái
        ├── unread-messages.ts                  # Đồng bộ badge số tin nhắn chưa đọc giữa Navbar & trang /messages
        └── types/                              # TypeScript interfaces khớp 100% docs/04-api-contracts.md
            ├── auth.ts
            ├── content.ts
            ├── social.ts                       # Friends, Block, Conversations (DIRECT & GROUP), DirectMessages
            ├── group.ts                        # Community Groups & GroupMembers
            ├── moderation.ts
            └── events.ts
```

---

### 2.5. Tầng Mobile Android (`mobile/`) — React Native / Expo *(Chặng 7)*

```text
mobile/
├── app.json                                    # Cấu hình Expo (Android package, permissions ảnh/camera)
├── package.json                                # Expo, Expo Router, NativeWind, expo-secure-store, expo-image-picker, expo-image-manipulator
├── tsconfig.json                               # TypeScript strict: true
├── tailwind.config.js                          # NativeWind Tailwind config
├── .env.example                                # EXPO_PUBLIC_API_BASE_URL=http://10.0.2.2:8080/api/v1
├── app/                                        # Expo Router (CHỈ dành cho vai trò USER — không có Moderation/Admin)
│   ├── _layout.tsx                             # Root layout + AuthProvider + Foreground SSE Provider
│   ├── (auth)/
│   │   ├── login.tsx                           # Đăng nhập
│   │   └── register.tsx                        # Đăng ký
│   ├── (tabs)/
│   │   ├── _layout.tsx                         # Bottom Tab Navigation (Feed, Nhóm, Bạn bè, Tin nhắn, Cá nhân)
│   │   ├── index.tsx                           # Social Feed (Tất cả / Bạn bè) + nút đăng bài
│   │   ├── groups.tsx                          # Khám phá Nhóm cộng đồng & danh sách nhóm đã tham gia
│   │   ├── friends.tsx                         # Danh sách bạn bè, lời mời kết bạn & danh sách chặn
│   │   ├── messages.tsx                        # Danh sách hội thoại 1–1 & Nhóm chat (kèm unreadCount)
│   │   └── profile.tsx                         # Hồ sơ cá nhân, lối vào /me/moderation & Đăng xuất
│   ├── posts/[postId].tsx                      # Chi tiết bài viết, thả tim, chia sẻ & cây bình luận đa cấp
│   ├── groups/[groupId].tsx                    # Chi tiết Nhóm cộng đồng, bảng tin nhóm & quản lý thành viên
│   ├── chat/[conversationId].tsx               # Cửa sổ chat 1–1 & Nhóm chat realtime + nút Báo cáo tin nhắn
│   ├── me/moderation.tsx                       # Theo dõi trạng thái kiểm duyệt nội dung cá nhân & Kháng nghị
│   └── profile/[username].tsx                  # Hồ sơ người dùng khác (Kết bạn / Chặn / Nhắn tin / Báo cáo người dùng)
└── src/
    ├── components/
    │   ├── providers/{AuthProvider.tsx, SseProvider.tsx}
    │   └── ui/
    │       ├── StatusBadge.tsx                 # Đồng bộ 6 màu trạng thái kiểm duyệt bằng NativeWind
    │       ├── HardBlurPlaceholder.tsx         # Khung mờ cứng dùng chung cho mọi ảnh HELD_FOR_REVIEW trên Feed, Nhóm & Chat (tuyệt đối không có nút "Nhấn để xem")
    │       ├── EmptyState.tsx
    │       └── ModalSheet.tsx
    ├── features/
    │   ├── auth/                               # LoginForm, RegisterForm
    │   ├── feed/                               # PostComposer (text + expo-image-picker + expo-image-manipulator tự nén <= 5MB, <= 2048px), PostCard (dùng HardBlurPlaceholder khi ảnh HELD_FOR_REVIEW & thẻ ẩn + Kháng nghị khi HIDDEN), SharePostModal
    │   ├── comments/                           # CommentTree (depth <= 32), CommentForm
    │   ├── friends/                            # FriendActionButtons, FriendList
    │   ├── groups/                             # GroupCard, CreateGroupModal, GroupMemberSheet, GroupFeed
    │   ├── chat/                               # ConversationList, ChatWindow (1–1 & Nhóm chat, expo-image-picker + expo-image-manipulator tự nén <= 5MB, placeholder khi chặn; dùng chung HardBlurPlaceholder không có nút nhấn xem khi ảnh HIGH -> HELD_FOR_REVIEW + QUEUED, thẻ ẩn + Kháng nghị khi HIDDEN, người nhận giữ nút Báo cáo/Chặn nhanh qua SSE foreground)
    │   ├── reports/                            # ReportModal (POST / COMMENT / DIRECT_MESSAGE / USER / GROUP)
    │   └── appeals/                            # AppealModal (gửi kháng nghị cho nội dung HIDDEN / HELD_FOR_REVIEW)
    ├── hooks/
    │   ├── useAuth.ts                          # Đọc/ghi JWT qua expo-secure-store
    │   ├── useSseEvents.ts                     # Gọi /events/ticket và lắng nghe SSE khi foreground
    │   └── useIdempotencyKey.ts                # Sinh UUID v4 chống tạo trùng
    └── lib/
        ├── api-client.ts                       # Wrapper fetch thống nhất (EXPO_PUBLIC_API_BASE_URL, Bearer, Idempotency-Key)
        ├── endpoints.ts                        # Các hàm gọi REST API dùng chung 100% với Web
        ├── presets.ts                          # Danh mục preset an toàn đồng bộ GET /api/v1/presets
        ├── storage.ts                          # Wrapper expo-secure-store (không dùng plain AsyncStorage cho JWT)
        ├── formatters.ts                       # Format ngày giờ tiếng Việt, nhãn trạng thái
        └── types/                              # TypeScript interfaces khớp 100% docs/04-api-contracts.md
            ├── auth.ts
            ├── content.ts
            ├── social.ts
            ├── group.ts
            ├── moderation.ts
            └── events.ts
```

---

## 3. Hướng dẫn nhanh Vị trí Đặt File Mới

| Cần thêm gì? | Đặt tại đâu? |
| :--- | :--- |
| Thay đổi bảng/cột/index DB | `backend/src/main/resources/db/migration/V{n}__{mo_ta}.sql` |
| API nghiệp vụ mới (post, chat, friendship...) | `backend/src/main/java/com/vikids/social/<feature>/` |
| Cấu hình OpenAPI 3 / Swagger UI (chỉ `local`/`dev`) | `backend/src/main/java/com/vikids/social/config/OpenApiConfig.java` *(và gắn trực tiếp `@Tag`, `@Operation`, `@SecurityRequirements`, `@ExampleObject`/`@Schema` ngay trên từng `*Controller.java`)* |
| Luật ánh xạ điểm AI sang trạng thái | `backend/src/main/java/com/vikids/social/moderation/policy/` |
| Pipeline AI runtime (text, context, image OCR & Visual Safety) | `ai-service/app/pipelines/{text,context,multimodal}/` |
| Script huấn luyện / đánh giá thực nghiệm | `ai-service/training/` hoặc `ai-service/evaluation/` |
| Trang (route) mới trên Web Next.js | `frontend/src/app/<route>/page.tsx` |
| Component đặc thù nghiệp vụ trên Web | `frontend/src/features/<feature>/` |
| TypeScript interfaces theo API contract (Web) | `frontend/src/lib/types/` |
| Màn hình (route) mới trên Android Expo Router | `mobile/app/<route>.tsx` |
| Component đặc thù nghiệp vụ trên Android | `mobile/src/features/<feature>/` |
| TypeScript interfaces theo API contract (Android) | `mobile/src/lib/types/` |
| Ghi nhận kết quả sau mỗi task | `docs/08-progress-log.md` |
