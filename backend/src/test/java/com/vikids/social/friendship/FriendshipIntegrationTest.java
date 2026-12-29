package com.vikids.social.friendship;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikids.social.auth.entity.UserRoleEntity;
import com.vikids.social.auth.repository.UserRoleRepository;
import com.vikids.social.common.enums.Role;
import com.vikids.social.common.enums.UserStatus;
import com.vikids.social.common.exception.BadRequestException;
import com.vikids.social.config.CacheConfig;
import com.vikids.social.config.DevDataSeeder;
import com.vikids.social.user.ProfileEntity;
import com.vikids.social.user.ProfileRepository;
import com.vikids.social.user.UserEntity;
import com.vikids.social.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class FriendshipIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DevDataSeeder devDataSeeder;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ProfileRepository profileRepository;

    @Autowired
    private UserRoleRepository userRoleRepository;

    @Autowired
    private FriendshipRepository friendshipRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private UUID user1Id;
    private UUID user2Id;
    private UUID mod1Id;
    private UUID adminId;
    private String user1Token;
    private String user2Token;
    private String mod1Token;
    private String adminToken;

    @BeforeEach
    void setUp() throws Exception {
        cleanupDatabase();
        clearAllCaches();
        devDataSeeder.seedDefaultAccounts();
        // Lùi created_at >24h để không chạm giới hạn tài khoản mới (<24h) khi tạo bài/bình luận kiểm thử liên thông
        jdbcTemplate.execute("UPDATE users SET created_at = NOW() - INTERVAL '48 hours'");

        user1Id = userRepository.findByUsernameIgnoreCase("user1").orElseThrow().getId();
        user2Id = userRepository.findByUsernameIgnoreCase("user2").orElseThrow().getId();
        mod1Id = userRepository.findByUsernameIgnoreCase("mod1").orElseThrow().getId();
        adminId = userRepository.findByUsernameIgnoreCase("admin").orElseThrow().getId();

        user1Token = loginAndGetToken("user1", "User1234!");
        user2Token = loginAndGetToken("user2", "User1234!");
        mod1Token = loginAndGetToken("mod1", "Mod12345!");
        adminToken = loginAndGetToken("admin", "Admin123!");
    }

    @AfterEach
    void tearDown() {
        cleanupDatabase();
        clearAllCaches();
    }

    @Test
    void fullFriendshipLifecycleAndFriendsFeedCacheSync() throws Exception {
        UUID post1Id = createPostViaApi(user1Token, "Bài viết của user1 cho kiểm thử bạn bè");
        UUID post2Id = createPostViaApi(user2Token, "Bài viết của user2 cho kiểm thử bạn bè");

        // Nạp sẵn cache friendIds cho cả 2 phía trước khi kết bạn (cả 2 đều đang có tập bạn bè rỗng)
        mockMvc.perform(get("/api/v1/feed?tab=friends")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
        mockMvc.perform(get("/api/v1/feed?tab=friends")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
        assertThat(cacheManager.getCache(CacheConfig.CACHE_FRIEND_IDS).get(user1Id)).isNotNull();
        assertThat(cacheManager.getCache(CacheConfig.CACHE_FRIEND_IDS).get(user2Id)).isNotNull();

        // 1. user1 gửi lời mời kết bạn tới user2 -> 201 Created (PENDING_OUTGOING)
        mockMvc.perform(post("/api/v1/friends/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("targetUserId", user2Id))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.user.id").value(user2Id.toString()))
                .andExpect(jsonPath("$.user.username").value("user2"))
                .andExpect(jsonPath("$.user.displayName").isNotEmpty())
                .andExpect(jsonPath("$.status").value("PENDING_OUTGOING"))
                .andExpect(jsonPath("$.createdAt").isNotEmpty());

        // Danh sách PENDING_OUTGOING ở user1 & PENDING_INCOMING ở user2 khớp 100%, không lộ nhầm chiều
        mockMvc.perform(get("/api/v1/friends?status=PENDING_OUTGOING")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].user.id").value(user2Id.toString()))
                .andExpect(jsonPath("$.items[0].status").value("PENDING_OUTGOING"))
                .andExpect(jsonPath("$.items[0].user.bio").doesNotExist())
                .andExpect(jsonPath("$.items[0].user.interests").doesNotExist());
        mockMvc.perform(get("/api/v1/friends?status=PENDING_INCOMING")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));

        mockMvc.perform(get("/api/v1/friends?status=PENDING_INCOMING")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].user.id").value(user1Id.toString()))
                .andExpect(jsonPath("$.items[0].status").value("PENDING_INCOMING"));
        mockMvc.perform(get("/api/v1/friends?status=PENDING_OUTGOING")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));

        // Trạng thái trên hồ sơ công khai khớp PENDING_OUTGOING / PENDING_INCOMING
        mockMvc.perform(get("/api/v1/users/user2")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.friendshipStatus").value("PENDING_OUTGOING"));
        mockMvc.perform(get("/api/v1/users/user1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.friendshipStatus").value("PENDING_INCOMING"));

        // 2. Người gửi (user1) cố tự chấp nhận lời mời của chính mình -> 403 FORBIDDEN
        mockMvc.perform(post("/api/v1/friends/requests/{targetUserId}/accept", user2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));

        // 3. Người nhận (user2) chấp nhận lời mời -> 200 OK (ACCEPTED) & evict friendIds cả 2 phía sau commit
        mockMvc.perform(post("/api/v1/friends/requests/{targetUserId}/accept", user1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.id").value(user1Id.toString()))
                .andExpect(jsonPath("$.status").value("ACCEPTED"));

        assertThat(cacheManager.getCache(CacheConfig.CACHE_FRIEND_IDS).get(user1Id)).isNull();
        assertThat(cacheManager.getCache(CacheConfig.CACHE_FRIEND_IDS).get(user2Id)).isNull();

        // Không clear cache thủ công: Feed tab=friends của cả 2 phía lập tức thấy bài của nhau
        mockMvc.perform(get("/api/v1/feed?tab=friends")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(post2Id.toString()));
        mockMvc.perform(get("/api/v1/feed?tab=friends")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(post1Id.toString()));

        // Danh sách mặc định GET /api/v1/friends (ACCEPTED) khớp ở cả 2 phía
        mockMvc.perform(get("/api/v1/friends")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].user.id").value(user2Id.toString()))
                .andExpect(jsonPath("$.items[0].status").value("ACCEPTED"));
        mockMvc.perform(get("/api/v1/friends?status=ACCEPTED")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].user.id").value(user1Id.toString()))
                .andExpect(jsonPath("$.items[0].status").value("ACCEPTED"));

        // 4. user1 hủy kết bạn -> 204 No Content & Feed tab=friends của cả 2 phía lập tức rỗng (không clear cache thủ công)
        mockMvc.perform(delete("/api/v1/friends/{targetUserId}", user2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isNoContent());

        assertThat(cacheManager.getCache(CacheConfig.CACHE_FRIEND_IDS).get(user1Id)).isNull();
        assertThat(cacheManager.getCache(CacheConfig.CACHE_FRIEND_IDS).get(user2Id)).isNull();

        mockMvc.perform(get("/api/v1/feed?tab=friends")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
        mockMvc.perform(get("/api/v1/feed?tab=friends")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
        mockMvc.perform(get("/api/v1/users/user2")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.friendshipStatus").value("NONE"));

        // Hủy lại khi không còn quan hệ -> 404 NOT_FOUND
        mockMvc.perform(delete("/api/v1/friends/{targetUserId}", user2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));
    }

    @Test
    void cancelOutgoingDeclineIncomingAndResendRequestSuccessfully() throws Exception {
        // 1. user1 gửi lời mời rồi tự hủy lời mời đã gửi
        mockMvc.perform(post("/api/v1/friends/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("targetUserId", user2Id))))
                .andExpect(status().isCreated());

        mockMvc.perform(delete("/api/v1/friends/{targetUserId}", user2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isNoContent());

        assertThat(friendshipRepository.count()).isZero();

        // 2. user1 gửi lại lời mời mới -> user2 từ chối lời mời đến
        mockMvc.perform(post("/api/v1/friends/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("targetUserId", user2Id))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING_OUTGOING"));

        mockMvc.perform(delete("/api/v1/friends/{targetUserId}", user1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isNoContent());

        assertThat(friendshipRepository.count()).isZero();

        // 3. Sau khi từ chối, user2 gửi lời mời ngược lại cho user1 và user1 chấp nhận thành công
        mockMvc.perform(post("/api/v1/friends/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("targetUserId", user1Id))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.user.id").value(user1Id.toString()))
                .andExpect(jsonPath("$.status").value("PENDING_OUTGOING"));

        mockMvc.perform(post("/api/v1/friends/requests/{targetUserId}/accept", user2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.id").value(user2Id.toString()))
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
    }

    @Test
    void uuidPairNormalizationMatchesPostgreSqlUnsignedOrderAcrossSignedBoundary() throws Exception {
        // Chứng minh Java UUID.compareTo() sai dấu ở cả MSB (f... vs 1...) và LSB (8000... vs 7fff...),
        // còn FriendshipId.of() khớp 100% thứ tự unsigned của PostgreSQL (LEAST/GREATEST & ck_friendships_order)
        UUID lowMsbId = UUID.fromString("11111111-1111-4111-8111-111111111111");
        UUID highMsbId = UUID.fromString("f1111111-1111-4111-8111-111111111111");
        assertThat(highMsbId.compareTo(lowMsbId)).isNegative();

        FriendshipId msbAB = FriendshipId.of(lowMsbId, highMsbId);
        FriendshipId msbBA = FriendshipId.of(highMsbId, lowMsbId);
        assertThat(msbAB).isEqualTo(msbBA);
        assertThat(msbAB.getUserLowId()).isEqualTo(lowMsbId);
        assertThat(msbAB.getUserHighId()).isEqualTo(highMsbId);

        UUID lowLsbId = UUID.fromString("22222222-2222-4222-7fff-222222222222");
        UUID highLsbId = UUID.fromString("22222222-2222-4222-8000-222222222222");
        assertThat(highLsbId.compareTo(lowLsbId)).isNegative();

        FriendshipId lsbAB = FriendshipId.of(lowLsbId, highLsbId);
        FriendshipId lsbBA = FriendshipId.of(highLsbId, lowLsbId);
        assertThat(lsbAB).isEqualTo(lsbBA);
        assertThat(lsbAB.getUserLowId()).isEqualTo(lowLsbId);
        assertThat(lsbAB.getUserHighId()).isEqualTo(highLsbId);

        // Chặn null và self-UUID ngay trong FriendshipId.of()
        assertThatThrownBy(() -> FriendshipId.of(lowMsbId, lowMsbId)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> FriendshipId.of(null, lowMsbId)).isInstanceOf(BadRequestException.class);

        // Đối chiếu trực tiếp với LEAST/GREATEST kiểu uuid trên PostgreSQL 16
        UUID pgLeast = jdbcTemplate.queryForObject(
                "SELECT LEAST(CAST(? AS uuid), CAST(? AS uuid))",
                UUID.class,
                lowMsbId,
                highMsbId
        );
        UUID pgGreatest = jdbcTemplate.queryForObject(
                "SELECT GREATEST(CAST(? AS uuid), CAST(? AS uuid))",
                UUID.class,
                lowMsbId,
                highMsbId
        );
        assertThat(pgLeast).isEqualTo(lowMsbId);
        assertThat(pgGreatest).isEqualTo(highMsbId);

        // Tạo 2 tài khoản thật có UUID qua ranh giới bit dấu để test cả 2 chiều a < b và a > b qua REST API
        createSocialUser(lowMsbId, "lowuuid", "lowuuid@vikids.local", "Bé Low UUID", UserStatus.ACTIVE.name());
        createSocialUser(highMsbId, "highuuid", "highuuid@vikids.local", "Bé High UUID", UserStatus.ACTIVE.name());
        String lowToken = loginAndGetToken("lowuuid", "User1234!");
        String highToken = loginAndGetToken("highuuid", "User1234!");

        // Chiều 1: a < b (low -> high)
        mockMvc.perform(post("/api/v1/friends/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + lowToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("targetUserId", highMsbId))))
                .andExpect(status().isCreated());

        FriendshipEntity storedDir1 = friendshipRepository.findById(FriendshipId.of(lowMsbId, highMsbId)).orElseThrow();
        assertThat(storedDir1.getId().getUserLowId()).isEqualTo(lowMsbId);
        assertThat(storedDir1.getId().getUserHighId()).isEqualTo(highMsbId);
        assertThat(storedDir1.getRequesterId()).isEqualTo(lowMsbId);

        mockMvc.perform(post("/api/v1/friends/requests/{targetUserId}/accept", lowMsbId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + highToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
        mockMvc.perform(delete("/api/v1/friends/{targetUserId}", lowMsbId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + highToken))
                .andExpect(status().isNoContent());

        // Chiều 2: a > b (high -> low) kèm block/unblock để chắc chắn UPSERT & DELETE đều chuẩn hóa khớp ck_friendships_order
        mockMvc.perform(post("/api/v1/friends/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + highToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("targetUserId", lowMsbId))))
                .andExpect(status().isCreated());

        FriendshipEntity storedDir2 = friendshipRepository.findById(FriendshipId.of(highMsbId, lowMsbId)).orElseThrow();
        assertThat(storedDir2.getId().getUserLowId()).isEqualTo(lowMsbId);
        assertThat(storedDir2.getId().getUserHighId()).isEqualTo(highMsbId);
        assertThat(storedDir2.getRequesterId()).isEqualTo(highMsbId);

        mockMvc.perform(post("/api/v1/users/{targetUserId}/block", lowMsbId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + highToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("BLOCKED"));

        mockMvc.perform(delete("/api/v1/users/{targetUserId}/block", lowMsbId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + highToken))
                .andExpect(status().isNoContent());
        assertThat(friendshipRepository.findById(FriendshipId.of(lowMsbId, highMsbId))).isEmpty();
    }

    @Test
    void validationInvalidTargetsDuplicateRequestsAndStrictRbac() throws Exception {
        UUID suspendedUserId = UUID.randomUUID();
        createSocialUser(suspendedUserId, "suspended_kid", "suspended@vikids.local", "Tài khoản khóa", UserStatus.SUSPENDED.name());
        UUID missingUserId = UUID.randomUUID();

        // 1. Tự kết bạn / tự accept / tự hủy / tự chặn / tự bỏ chặn -> 400 VALIDATION_ERROR
        mockMvc.perform(post("/api/v1/friends/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("targetUserId", user1Id))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));
        mockMvc.perform(post("/api/v1/friends/requests/{targetUserId}/accept", user1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));
        mockMvc.perform(delete("/api/v1/friends/{targetUserId}", user1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));
        mockMvc.perform(post("/api/v1/users/{targetUserId}/block", user1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));
        mockMvc.perform(delete("/api/v1/users/{targetUserId}/block", user1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // 2. Tham số đầu vào không hợp lệ -> 400 VALIDATION_ERROR
        mockMvc.perform(get("/api/v1/friends?status=INVALID_FILTER")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));
        mockMvc.perform(post("/api/v1/friends/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));
        mockMvc.perform(post("/api/v1/friends/requests/not-a-uuid/accept")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // 3. Đối tượng không hợp lệ (MODERATOR, ADMIN, SUSPENDED, UUID không tồn tại)
        for (UUID invalidTarget : List.of(mod1Id, adminId, suspendedUserId, missingUserId)) {
            mockMvc.perform(post("/api/v1/friends/requests")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("targetUserId", invalidTarget))))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error").value("NOT_FOUND"));
            mockMvc.perform(post("/api/v1/friends/requests/{targetUserId}/accept", invalidTarget)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error").value("NOT_FOUND"));
        }

        // Cấm chặn MODERATOR / ADMIN / UUID không tồn tại -> 404 NOT_FOUND
        for (UUID nonSocialTarget : List.of(mod1Id, adminId, missingUserId)) {
            mockMvc.perform(post("/api/v1/users/{targetUserId}/block", nonSocialTarget)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error").value("NOT_FOUND"));
        }

        // 4. Gửi trùng lời mời (cùng chiều, ngược chiều) và chấp nhận trùng -> 409 CONFLICT
        mockMvc.perform(post("/api/v1/friends/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("targetUserId", user2Id))))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/v1/friends/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("targetUserId", user2Id))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONFLICT"));
        mockMvc.perform(post("/api/v1/friends/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("targetUserId", user1Id))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONFLICT"));

        mockMvc.perform(post("/api/v1/friends/requests/{targetUserId}/accept", user1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/friends/requests/{targetUserId}/accept", user1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONFLICT"));
        mockMvc.perform(post("/api/v1/friends/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("targetUserId", user2Id))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONFLICT"));

        // 5. Strict Role Separation trên toàn bộ 6 endpoint: Guest -> 401; MODERATOR & ADMIN -> 403
        record EndpointSpec(HttpMethod method, String path, String body) {}
        List<EndpointSpec> endpoints = List.of(
                new EndpointSpec(HttpMethod.GET, "/api/v1/friends", null),
                new EndpointSpec(HttpMethod.POST, "/api/v1/friends/requests",
                        objectMapper.writeValueAsString(Map.of("targetUserId", user2Id))),
                new EndpointSpec(HttpMethod.POST, "/api/v1/friends/requests/" + user2Id + "/accept", null),
                new EndpointSpec(HttpMethod.DELETE, "/api/v1/friends/" + user2Id, null),
                new EndpointSpec(HttpMethod.POST, "/api/v1/users/" + user2Id + "/block", null),
                new EndpointSpec(HttpMethod.DELETE, "/api/v1/users/" + user2Id + "/block", null)
        );

        for (EndpointSpec ep : endpoints) {
            mockMvc.perform(buildRequest(ep.method(), ep.path(), null, ep.body()))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
            mockMvc.perform(buildRequest(ep.method(), ep.path(), mod1Token, ep.body()))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("FORBIDDEN"));
            mockMvc.perform(buildRequest(ep.method(), ep.path(), adminToken, ep.body()))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("FORBIDDEN"));
        }
    }

    @Test
    void blockAntiBypassAndImmediateTwoWayCachePropagationAcrossSocialEndpoints() throws Exception {
        // 1. Thiết lập quan hệ bạn bè ACCEPTED và bài viết/bình luận ban đầu của 2 bên
        UUID post1Id = createPostViaApi(user1Token, "Bài viết công khai của user1");
        UUID post2Id = createPostViaApi(user2Token, "Bài viết công khai của user2");

        mockMvc.perform(post("/api/v1/friends/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("targetUserId", user2Id))))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/v1/friends/requests/{targetUserId}/accept", user1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk());

        // Tạo bình luận trước khi chặn (đặt trước bước nạp cache postDetails vì tạo bình luận sẽ evict postDetails)
        mockMvc.perform(post("/api/v1/posts/{postId}/comments", post1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Bình luận trước khi bị chặn"))))
                .andExpect(status().isCreated());

        // Làm nóng toàn bộ cache (friendIds, blockedUserIds, postDetails, userProfiles) qua HTTP trước khi chặn
        mockMvc.perform(get("/api/v1/feed?tab=all")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)));
        mockMvc.perform(get("/api/v1/feed?tab=friends")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)));
        mockMvc.perform(get("/api/v1/feed?tab=friends")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)));
        mockMvc.perform(get("/api/v1/posts/{postId}", post2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/posts/{postId}", post1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/users/user2")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.friendshipStatus").value("ACCEPTED"));
        mockMvc.perform(get("/api/v1/users/user1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.friendshipStatus").value("ACCEPTED"));
        mockMvc.perform(get("/api/v1/users/search?q=user")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(user2Id.toString()));

        // Xác nhận cache thực sự đã được làm nóng trước khi thực thi block
        assertThat(cacheManager.getCache(CacheConfig.CACHE_FRIEND_IDS).get(user1Id)).isNotNull();
        assertThat(cacheManager.getCache(CacheConfig.CACHE_FRIEND_IDS).get(user2Id)).isNotNull();
        assertThat(cacheManager.getCache(CacheConfig.CACHE_BLOCKED_USER_IDS).get(user1Id)).isNotNull();
        assertThat(cacheManager.getCache(CacheConfig.CACHE_BLOCKED_USER_IDS).get(user2Id)).isNotNull();
        assertThat(cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).get(post1Id)).isNotNull();
        assertThat(cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).get(post2Id)).isNotNull();

        // 2. user1 chặn user2 -> tự cắt quan hệ ACCEPTED sang BLOCKED (requester_id = user1) & idempotent khi gọi lặp lại
        mockMvc.perform(post("/api/v1/users/{targetUserId}/block", user2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.id").value(user2Id.toString()))
                .andExpect(jsonPath("$.status").value("BLOCKED"));
        mockMvc.perform(post("/api/v1/users/{targetUserId}/block", user2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("BLOCKED"));

        FriendshipEntity blockedRow = friendshipRepository.findById(FriendshipId.of(user1Id, user2Id)).orElseThrow();
        assertThat(blockedRow.getStatus()).isEqualTo(FriendshipEntity.STATUS_BLOCKED);
        assertThat(blockedRow.getRequesterId()).isEqualTo(user1Id);

        // 3. GET /friends?status=BLOCKED chỉ hiển thị cho người chặn (user1); user2 thấy rỗng
        mockMvc.perform(get("/api/v1/friends?status=BLOCKED")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].user.id").value(user2Id.toString()))
                .andExpect(jsonPath("$.items[0].status").value("BLOCKED"));
        mockMvc.perform(get("/api/v1/friends?status=BLOCKED")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
        mockMvc.perform(get("/api/v1/friends?status=ACCEPTED")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
        mockMvc.perform(get("/api/v1/friends?status=ACCEPTED")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));

        // 4. Chống bypass: người bị chặn (user2) thử mọi cách gỡ hoặc ghi đè lệnh chặn đều thất bại
        mockMvc.perform(delete("/api/v1/friends/{targetUserId}", user1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/v1/users/{targetUserId}/block", user1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/users/{targetUserId}/block", user1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isNotFound());

        // Chính người chặn gọi nhầm DELETE /friends thay vì DELETE /block cũng bị chặn (không xóa bản ghi BLOCKED)
        mockMvc.perform(delete("/api/v1/friends/{targetUserId}", user2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isForbidden());

        // Xác minh DB vẫn giữ nguyên BLOCKED với requester_id = user1Id
        FriendshipEntity stillBlocked = friendshipRepository.findById(FriendshipId.of(user1Id, user2Id)).orElseThrow();
        assertThat(stillBlocked.getStatus()).isEqualTo(FriendshipEntity.STATUS_BLOCKED);
        assertThat(stillBlocked.getRequesterId()).isEqualTo(user1Id);

        // Không thể gửi lời mời kết bạn cho nhau theo cả 2 chiều -> 403 FORBIDDEN
        mockMvc.perform(post("/api/v1/friends/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("targetUserId", user2Id))))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/friends/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("targetUserId", user1Id))))
                .andExpect(status().isForbidden());

        // 5. Liên thông trực tiếp qua HTTP (TUYỆT ĐỐI không clear cache thủ công): ẩn 2 chiều trên Feed, Post, Profile, Search & chặn Comment
        mockMvc.perform(get("/api/v1/feed?tab=all")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(post1Id.toString()));
        mockMvc.perform(get("/api/v1/feed?tab=all")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(post2Id.toString()));

        mockMvc.perform(get("/api/v1/feed?tab=friends")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
        mockMvc.perform(get("/api/v1/feed?tab=friends")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));

        mockMvc.perform(get("/api/v1/posts/{postId}", post2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/posts/{postId}", post1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/users/user2")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/users/user1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/users/search?q=user")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
        mockMvc.perform(get("/api/v1/users/search?q=user")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));

        mockMvc.perform(post("/api/v1/posts/{postId}/comments", post1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Thử bình luận khi đã bị chặn"))))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/posts/{postId}/comments", post2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Thử bình luận ngược lại khi đang chặn"))))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/posts/{postId}/comments", post1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));

        // 6. user1 bỏ chặn user2 -> evict cache 2 phía ngay lập tức, 2 bên xem lại hồ sơ/bài viết/bình luận và kết bạn lại bình thường
        mockMvc.perform(delete("/api/v1/users/{targetUserId}/block", user2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isNoContent());

        // Gọi bỏ chặn lần 2 -> 404 NOT_FOUND
        mockMvc.perform(delete("/api/v1/users/{targetUserId}/block", user2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isNotFound());

        // Không clear cache thủ công: mọi endpoint đọc & tương tác phục hồi tức thì ở cả 2 phía
        mockMvc.perform(get("/api/v1/friends?status=BLOCKED")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
        mockMvc.perform(get("/api/v1/users/user2")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.friendshipStatus").value("NONE"));
        mockMvc.perform(get("/api/v1/users/user1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.friendshipStatus").value("NONE"));
        mockMvc.perform(get("/api/v1/posts/{postId}", post2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/posts/{postId}", post1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/feed?tab=all")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)));
        mockMvc.perform(get("/api/v1/users/search?q=user")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(user1Id.toString()));
        mockMvc.perform(post("/api/v1/posts/{postId}/comments", post1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Bình luận lại sau khi được bỏ chặn"))))
                .andExpect(status().isCreated());

        // Gửi lại lời mời kết bạn và chấp nhận bình thường sau khi bỏ chặn
        mockMvc.perform(post("/api/v1/friends/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("targetUserId", user1Id))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING_OUTGOING"));
        mockMvc.perform(post("/api/v1/friends/requests/{targetUserId}/accept", user2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
    }

    @Test
    void blockTerminatesPendingRequestAndPaginationHandlesSuspendedUsers() throws Exception {
        // 1. Chặn cắt ngang lời mời PENDING: user1 gửi -> user2 chặn user1 -> chuyển sang BLOCKED (requester_id = user2)
        mockMvc.perform(post("/api/v1/friends/requests")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("targetUserId", user2Id))))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/users/{targetUserId}/block", user1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("BLOCKED"));

        FriendshipEntity row = friendshipRepository.findById(FriendshipId.of(user1Id, user2Id)).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(FriendshipEntity.STATUS_BLOCKED);
        assertThat(row.getRequesterId()).isEqualTo(user2Id);

        mockMvc.perform(get("/api/v1/friends?status=PENDING_OUTGOING")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));

        // user2 gọi bỏ chặn để chuẩn bị test phân trang
        mockMvc.perform(delete("/api/v1/users/{targetUserId}/block", user1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isNoContent());

        // 2. Phân trang danh sách ACCEPTED & lọc tài khoản SUSPENDED (ẩn khỏi ACCEPTED nhưng vẫn giữ ở BLOCKED để bỏ chặn)
        List<UUID> friendIds = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            UUID id = UUID.randomUUID();
            createSocialUser(id, "friend" + i, "friend" + i + "@vikids.local", "Bạn số " + i, UserStatus.ACTIVE.name());
            String token = loginAndGetToken("friend" + i, "User1234!");
            mockMvc.perform(post("/api/v1/friends/requests")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("targetUserId", id))))
                    .andExpect(status().isCreated());
            mockMvc.perform(post("/api/v1/friends/requests/{targetUserId}/accept", user1Id)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                    .andExpect(status().isOk());
            friendIds.add(id);
        }

        // Trang 1 (size=2) -> 2 phần tử, totalItems=3, totalPages=2, hasNext=true
        mockMvc.perform(get("/api/v1/friends?status=ACCEPTED&page=1&size=2")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.totalItems").value(3))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.hasNext").value(true));

        // Trang 2 (size=2) -> 1 phần tử, hasNext=false
        mockMvc.perform(get("/api/v1/friends?status=ACCEPTED&page=2&size=2")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.hasNext").value(false));

        // Chặn user2 rồi khóa (SUSPENDED) cả friend1 (ACCEPTED) lẫn user2 (BLOCKED)
        mockMvc.perform(post("/api/v1/users/{targetUserId}/block", user2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk());
        jdbcTemplate.update("UPDATE users SET status = 'SUSPENDED' WHERE id IN (?, ?)", friendIds.getFirst(), user2Id);

        // friend1 bị SUSPENDED tự động ẩn khỏi danh sách bạn bè ACCEPTED (còn 2 bạn ACTIVE)
        mockMvc.perform(get("/api/v1/friends?status=ACCEPTED")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(2));

        // user2 bị SUSPENDED vẫn hiển thị trong danh sách BLOCKED của user1 và vẫn bỏ chặn được
        mockMvc.perform(get("/api/v1/friends?status=BLOCKED")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].user.id").value(user2Id.toString()));
        mockMvc.perform(delete("/api/v1/users/{targetUserId}/block", user2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isNoContent());
    }

    private UUID createPostViaApi(String token, String body) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", body))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText());
    }

    private void createSocialUser(UUID id, String username, String email, String displayName, String status) {
        transactionTemplate.executeWithoutResult(tx -> {
            OffsetDateTime createdAt = OffsetDateTime.now(ZoneOffset.UTC).minusHours(48);
            UserEntity user = new UserEntity(
                    id,
                    username,
                    email,
                    passwordEncoder.encode("User1234!"),
                    createdAt
            );
            user.setStatus(status);
            userRepository.save(user);

            ProfileEntity profile = new ProfileEntity(user, displayName, createdAt);
            profile.setBio("Hồ sơ thử nghiệm không được nạp trong DTO Projection danh sách bạn bè");
            profile.setInterests(List.of("DRAWING", "READING"));
            profileRepository.save(profile);

            userRoleRepository.save(new UserRoleEntity(id, Role.USER.name(), null, createdAt));
        });
    }

    private MockHttpServletRequestBuilder buildRequest(HttpMethod method, String path, String bearerToken, String body) {
        MockHttpServletRequestBuilder builder = request(method, path);
        if (bearerToken != null) {
            builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken);
        }
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return builder;
    }

    private String loginAndGetToken(String usernameOrEmail, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "usernameOrEmail", usernameOrEmail,
                                "password", password
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return json.get("accessToken").asText();
    }

    private void cleanupDatabase() {
        jdbcTemplate.execute("DELETE FROM audit_logs");
        jdbcTemplate.execute("DELETE FROM appeals");
        jdbcTemplate.execute("DELETE FROM reports");
        jdbcTemplate.execute("DELETE FROM moderation_decisions");
        jdbcTemplate.execute("DELETE FROM moderation_claims");
        jdbcTemplate.execute("DELETE FROM ai_analyses");
        jdbcTemplate.execute("DELETE FROM moderation_jobs");
        jdbcTemplate.execute("DELETE FROM post_likes");
        jdbcTemplate.execute("DELETE FROM comment_likes");
        jdbcTemplate.execute("DELETE FROM comments");
        jdbcTemplate.execute("DELETE FROM direct_messages");
        jdbcTemplate.execute("DELETE FROM conversation_participants");
        jdbcTemplate.execute("DELETE FROM conversations");
        jdbcTemplate.execute("DELETE FROM media_files");
        jdbcTemplate.execute("DELETE FROM posts");
        jdbcTemplate.execute("DELETE FROM group_members");
        jdbcTemplate.execute("DELETE FROM groups");
        jdbcTemplate.execute("DELETE FROM friendships");
        jdbcTemplate.execute("DELETE FROM user_roles");
        jdbcTemplate.execute("DELETE FROM profiles");
        jdbcTemplate.execute("DELETE FROM users");
    }

    private void clearAllCaches() {
        for (String cacheName : cacheManager.getCacheNames()) {
            Cache cache = cacheManager.getCache(cacheName);
            if (cache != null) {
                cache.clear();
            }
        }
    }
}
