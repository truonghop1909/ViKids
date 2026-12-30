package com.vikids.social.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikids.social.auth.entity.UserRoleEntity;
import com.vikids.social.auth.repository.UserRoleRepository;
import com.vikids.social.chat.dto.ChatDtos.DmMessageReceivedSsePayload;
import com.vikids.social.chat.service.ChatRealtimeDispatcher.ChatMessageFanOutSink;
import com.vikids.social.chat.service.ConversationPermissionService;
import com.vikids.social.common.enums.Role;
import com.vikids.social.common.enums.UserStatus;
import com.vikids.social.config.DevDataSeeder;
import com.vikids.social.friendship.FriendshipEntity;
import com.vikids.social.friendship.FriendshipId;
import com.vikids.social.friendship.FriendshipRepository;
import com.vikids.social.media.entity.MediaFileEntity;
import com.vikids.social.media.repository.MediaFileRepository;
import com.vikids.social.media.service.MediaStorageService;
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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Bean;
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

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class ChatIntegrationTest {

    record CapturedFanOut(List<UUID> recipientIds, DmMessageReceivedSsePayload payload, String threadName) {}

    @TestConfiguration(proxyBeanMethods = false)
    static class AsyncSinkTestConfig {

        static final BlockingQueue<CapturedFanOut> FAN_OUT_EVENTS = new LinkedBlockingQueue<>();

        @Bean
        ChatMessageFanOutSink testChatMessageFanOutSink() {
            return (eligibleRecipientIds, payload) -> FAN_OUT_EVENTS.offer(
                    new CapturedFanOut(List.copyOf(eligibleRecipientIds), payload, Thread.currentThread().getName())
            );
        }
    }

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
    private MediaFileRepository mediaFileRepository;

    @Autowired
    private MediaStorageService mediaStorageService;

    @Autowired
    private ConversationPermissionService conversationPermissionService;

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
    private UUID user3Id;
    private UUID user4Id;
    private String user1Token;
    private String user2Token;
    private String user3Token;
    private String user4Token;
    private String mod1Token;
    private String adminToken;

    @BeforeEach
    void setUp() throws Exception {
        cleanupDatabase();
        clearAllCaches();
        AsyncSinkTestConfig.FAN_OUT_EVENTS.clear();

        devDataSeeder.seedDefaultAccounts();
        createSocialUser(UUID.randomUUID(), "user3", "user3@vikids.local", "Trần Quốc Bảo", UserStatus.ACTIVE.name());
        createSocialUser(UUID.randomUUID(), "user4", "user4@vikids.local", "Lê Hoàng Cúc", UserStatus.ACTIVE.name());

        // Lùi created_at > 24h để không chạm ngưỡng rate-limit tài khoản mới (<24h) trong bộ test tổng hợp
        jdbcTemplate.execute("UPDATE users SET created_at = NOW() - INTERVAL '48 hours'");

        user1Id = userRepository.findByUsernameIgnoreCase("user1").orElseThrow().getId();
        user2Id = userRepository.findByUsernameIgnoreCase("user2").orElseThrow().getId();
        user3Id = userRepository.findByUsernameIgnoreCase("user3").orElseThrow().getId();
        user4Id = userRepository.findByUsernameIgnoreCase("user4").orElseThrow().getId();

        user1Token = loginAndGetToken("user1", "User1234!");
        user2Token = loginAndGetToken("user2", "User1234!");
        user3Token = loginAndGetToken("user3", "User1234!");
        user4Token = loginAndGetToken("user4", "User1234!");
        mod1Token = loginAndGetToken("mod1", "Mod12345!");
        adminToken = loginAndGetToken("admin", "Admin123!");
    }

    @AfterEach
    void tearDown() {
        AsyncSinkTestConfig.FAN_OUT_EVENTS.clear();
        cleanupDatabase();
        clearAllCaches();
    }

    // =========================================================================
    // 1. Stranger DM Protection & Chống tạo trùng phòng DIRECT
    // =========================================================================

    @Test
    void directConversationEnforcesStrangerDmProtectionReusesExistingRoomAndBlocksMessagingAfterUnfriendOrBlock()
            throws Exception {
        // Tự mở hội thoại 1-1 với chính mình -> 400
        mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "DIRECT",
                                "participantId", user1Id
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // Chưa kết bạn gọi POST /conversations (DIRECT) -> 403 FORBIDDEN (Stranger DM Protection)
        mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "DIRECT",
                                "participantId", user2Id
                        ))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));

        // Đang PENDING (chưa ACCEPTED) vẫn bị chặn 403
        mockMvc.perform(post("/api/v1/friends/requests")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("targetUserId", user2Id))))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "DIRECT",
                                "participantId", user2Id
                        ))))
                .andExpect(status().isForbidden());

        // Đang BLOCKED gọi mở DIRECT -> 403
        mockMvc.perform(post("/api/v1/users/{targetUserId}/block", user3Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "DIRECT",
                                "participantId", user3Id
                        ))))
                .andExpect(status().isForbidden());

        // user2 chấp nhận lời mời -> ACCEPTED -> mở DIRECT lần đầu trả 201 Created
        mockMvc.perform(post("/api/v1/friends/requests/{targetUserId}/accept", user1Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk());

        MvcResult createdRes = mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "DIRECT",
                                "participantId", user2Id
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("DIRECT"))
                .andExpect(jsonPath("$.memberCount").value(2))
                .andReturn();
        UUID directConvId = UUID.fromString(
                objectMapper.readTree(createdRes.getResponse().getContentAsString()).get("id").asText()
        );

        // Gọi lần 2 (từ chính user1 hoặc từ chiều ngược lại user2) -> trả lại đúng phòng cũ (200 OK), không tạo trùng
        mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "DIRECT",
                                "participantId", user1Id
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(directConvId.toString()));

        Long directCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM conversations WHERE type = 'DIRECT'",
                Long.class
        );
        assertThat(directCount).isEqualTo(1L);

        // Gửi tin nhắn khi đang ACCEPTED -> 201 Created
        mockMvc.perform(post("/api/v1/conversations/{id}/messages", directConvId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Xin chào bạn mới!"))))
                .andExpect(status().isCreated());

        // Hủy kết bạn sau đó -> gửi tin mới vào phòng DIRECT bị 403 FORBIDDEN
        mockMvc.perform(delete("/api/v1/friends/{targetUserId}", user2Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/v1/conversations/{id}/messages", directConvId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Nhắn sau khi hủy kết bạn"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));

        // Kết bạn lại rồi chặn nhau -> gửi tin vào phòng DIRECT cũng bị 403 FORBIDDEN
        establishAcceptedFriendship(user1Id, user2Id);
        mockMvc.perform(post("/api/v1/users/{targetUserId}/block", user2Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/conversations/{id}/messages", directConvId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Nhắn khi đã bị chặn"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));
    }

    // =========================================================================
    // 2. Nhóm chat GROUP, Phân quyền Lớp 3 (conversation_role_permissions) & Chuyển OWNER
    // =========================================================================

    @Test
    void groupConversationValidatesInputEnforcesLayer3PermissionsMemberSearchAndTransfersOwnerOnLeave()
            throws Exception {
        establishAcceptedFriendship(user1Id, user2Id);
        establishAcceptedFriendship(user1Id, user3Id);
        establishAcceptedFriendship(user2Id, user3Id);

        // Từ chối tên chứa từ cấm (400)
        mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "GROUP",
                                "name", "Nhóm vcl học tập",
                                "participantIds", List.of(user2Id)
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // Từ chối avatar ngoài preset whitelist (400)
        mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "GROUP",
                                "name", "CLB Vẽ Tranh",
                                "avatarUrl", "https://evil.example.com/nsfw.png",
                                "participantIds", List.of(user2Id)
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // Từ chối mời > 50 user trong 1 lượt (400)
        List<UUID> fiftyOneIds = new ArrayList<>(51);
        for (int i = 0; i < 51; i++) {
            fiftyOneIds.add(UUID.randomUUID());
        }
        mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "GROUP",
                                "name", "Nhóm Đông Quá Hạn Mức",
                                "participantIds", fiftyOneIds
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // Từ chối mời người chưa kết bạn (user4 chưa kết bạn với user1) -> 403
        mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "GROUP",
                                "name", "Nhóm Thử Nghiệm",
                                "participantIds", List.of(user2Id, user4Id)
                        ))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));

        // Tạo nhóm hợp lệ với user2 (user1 = OWNER, user2 = MEMBER) -> 201 Created
        MvcResult createGroupRes = mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "GROUP",
                                "name", "CLB Khoa Học Nhí",
                                "avatarUrl", "/presets/groups/science-lab.png",
                                "participantIds", List.of(user2Id)
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("GROUP"))
                .andExpect(jsonPath("$.name").value("CLB Khoa Học Nhí"))
                .andExpect(jsonPath("$.avatarUrl").value("/presets/groups/science-lab.png"))
                .andExpect(jsonPath("$.myRole").value("OWNER"))
                .andExpect(jsonPath("$.memberCount").value(2))
                .andReturn();
        UUID groupId = UUID.fromString(
                objectMapper.readTree(createGroupRes.getResponse().getContentAsString()).get("id").asText()
        );

        // PATCH /conversations/{id}: MEMBER không có CHAT_GROUP_INFO:UPDATE -> 403; OWNER sửa thành công -> 200
        mockMvc.perform(patch("/api/v1/conversations/{id}", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Tên Do Member Đổi"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));

        mockMvc.perform(patch("/api/v1/conversations/{id}", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "CLB Sáng Tạo Trẻ",
                                "avatarUrl", "/presets/groups/book-club.png"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("CLB Sáng Tạo Trẻ"))
                .andExpect(jsonPath("$.avatarUrl").value("/presets/groups/book-club.png"));

        // POST /conversations/{id}/members: MEMBER (user2) có quyền CHAT_GROUP_MEMBER:INVITE -> mời bạn mình (user3) thành công
        mockMvc.perform(post("/api/v1/conversations/{id}/members", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("participantIds", List.of(user3Id)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberCount").value(3));

        // Mời lại user3 lần nữa -> idempotent (vẫn 3 thành viên)
        mockMvc.perform(post("/api/v1/conversations/{id}/members", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("participantIds", List.of(user3Id)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberCount").value(3));

        // GET /conversations/{id}/members?q=: người ngoài (user4) nhận 403; thành viên tìm đúng theo username & displayName, không nạp bio/interests
        mockMvc.perform(get("/api/v1/conversations/{id}/members", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user4Token)))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/conversations/{id}/members", groupId)
                        .param("q", "Quốc Bảo")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].user.id").value(user3Id.toString()))
                .andExpect(jsonPath("$.items[0].user.username").value("user3"))
                .andExpect(jsonPath("$.items[0].role").value("MEMBER"))
                .andExpect(jsonPath("$.items[0].user.bio").doesNotExist())
                .andExpect(jsonPath("$.items[0].user.interests").doesNotExist());

        // Chứng minh KHÔNG hard-code vai trò: thu hồi động CHAT_GROUP_MEMBER:INVITE của MEMBER trong DB + evict cache -> MEMBER mời bị 403
        establishAcceptedFriendship(user2Id, user4Id);
        try {
            jdbcTemplate.update(
                    """
                    DELETE FROM conversation_role_permissions
                    WHERE role_code = 'MEMBER'
                      AND function_code = 'CHAT_GROUP_MEMBER'
                      AND command_code = 'INVITE'
                    """
            );
            conversationPermissionService.evictAllConversationRolePermissions();

            mockMvc.perform(post("/api/v1/conversations/{id}/members", groupId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("participantIds", List.of(user4Id)))))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("FORBIDDEN"));
        } finally {
            jdbcTemplate.update(
                    """
                    INSERT INTO conversation_role_permissions (role_code, function_code, command_code)
                    VALUES ('MEMBER', 'CHAT_GROUP_MEMBER', 'INVITE')
                    ON CONFLICT (role_code, function_code, command_code) DO NOTHING
                    """
            );
            conversationPermissionService.evictAllConversationRolePermissions();
        }

        // Khôi phục xong -> MEMBER (user2) lại mời được user4 bình thường (tổng 4 thành viên)
        mockMvc.perform(post("/api/v1/conversations/{id}/members", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("participantIds", List.of(user4Id)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberCount").value(4));

        // DELETE /members/{userId}: MEMBER (user2) cố gỡ user3 -> 403; OWNER (user1) gỡ user4 -> 204
        mockMvc.perform(delete("/api/v1/conversations/{id}/members/{uid}", groupId, user3Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));

        mockMvc.perform(delete("/api/v1/conversations/{id}/members/{uid}", groupId, user4Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isNoContent());

        // Điều chỉnh joined_at rõ ràng để user2 là thành viên vào sớm hơn user3, rồi cho OWNER (user1) tự rời nhóm
        jdbcTemplate.update(
                "UPDATE conversation_participants SET joined_at = NOW() - INTERVAL '20 minutes' WHERE conversation_id = ? AND user_id = ?",
                groupId,
                user2Id
        );
        jdbcTemplate.update(
                "UPDATE conversation_participants SET joined_at = NOW() - INTERVAL '10 minutes' WHERE conversation_id = ? AND user_id = ?",
                groupId,
                user3Id
        );

        mockMvc.perform(delete("/api/v1/conversations/{id}/members/{uid}", groupId, user1Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isNoContent());

        // Xác minh user2 tự động nhận role_code = 'OWNER' và thực hiện được quyền CHAT_GROUP_INFO:UPDATE
        String user2NewRole = jdbcTemplate.queryForObject(
                "SELECT role_code FROM conversation_participants WHERE conversation_id = ? AND user_id = ?",
                String.class,
                groupId,
                user2Id
        );
        assertThat(user2NewRole).isEqualTo("OWNER");

        mockMvc.perform(patch("/api/v1/conversations/{id}", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "CLB Do Chủ Mới Quản Lý"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("CLB Do Chủ Mới Quản Lý"))
                .andExpect(jsonPath("$.myRole").value("OWNER"));
    }

    // =========================================================================
    // 3. Danh sách hội thoại (previewParticipants <= 4, memberCount, unreadCount, POST /read)
    // =========================================================================

    @Test
    void listConversationsCapsPreviewParticipantsTracksUnreadCountAndResetsOnMarkRead() throws Exception {
        UUID user5Id = UUID.randomUUID();
        UUID user6Id = UUID.randomUUID();
        createSocialUser(user5Id, "user5", "user5@vikids.local", "Phạm Gia Huy", UserStatus.ACTIVE.name());
        createSocialUser(user6Id, "user6", "user6@vikids.local", "Đặng Thu Hà", UserStatus.ACTIVE.name());

        establishAcceptedFriendship(user1Id, user2Id);
        establishAcceptedFriendship(user1Id, user3Id);
        establishAcceptedFriendship(user1Id, user4Id);
        establishAcceptedFriendship(user1Id, user5Id);
        establishAcceptedFriendship(user1Id, user6Id);

        // Tạo nhóm 6 thành viên -> previewParticipants chỉ trả tối đa 4 người, memberCount = 6
        MvcResult groupRes = mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "GROUP",
                                "name", "Nhóm 6 Bạn Nhỏ",
                                "participantIds", List.of(user2Id, user3Id, user4Id, user5Id, user6Id)
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.memberCount").value(6))
                .andExpect(jsonPath("$.previewParticipants", hasSize(4)))
                .andExpect(jsonPath("$.unreadCount").value(0))
                .andReturn();
        UUID groupId = UUID.fromString(
                objectMapper.readTree(groupRes.getResponse().getContentAsString()).get("id").asText()
        );

        // user2 và user3 gửi 2 tin nhắn vào nhóm -> unreadCount của user1 tăng lên 2, còn user3 vừa gửi nên unreadCount của user3 = 0
        mockMvc.perform(post("/api/v1/conversations/{id}/messages", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Tin nhắn số 1 từ user2"))))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/conversations/{id}/messages", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Tin nhắn số 2 từ user3"))))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(groupId.toString()))
                .andExpect(jsonPath("$.items[0].memberCount").value(6))
                .andExpect(jsonPath("$.items[0].previewParticipants", hasSize(4)))
                .andExpect(jsonPath("$.items[0].unreadCount").value(2))
                .andExpect(jsonPath("$.items[0].lastMessagePreview.body").value("Tin nhắn số 2 từ user3"));

        // user1 gọi POST /read -> unreadCount lập tức về 0
        mockMvc.perform(post("/api/v1/conversations/{id}/read", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversationId").value(groupId.toString()))
                .andExpect(jsonPath("$.lastReadAt").isNotEmpty());

        mockMvc.perform(get("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].unreadCount").value(0));
    }

    // =========================================================================
    // 4. RULE-S07 (Text vs Media ModerationJob), Media Single-Use, ProfanityMasker, Idempotency & Async Hook
    // =========================================================================

    @Test
    void messagingSeparatesTextZeroHumanEyesFromImageModerationJobsEnforcesSingleUseIdempotencyAndAsyncDispatch()
            throws Exception {
        establishAcceptedFriendship(user1Id, user2Id);

        MvcResult convRes = mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "DIRECT",
                                "participantId", user2Id
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID convId = UUID.fromString(
                objectMapper.readTree(convRes.getResponse().getContentAsString()).get("id").asText()
        );

        // 1. Gửi tin nhắn rỗng cả body lẫn mediaId -> 400
        mockMvc.perform(post("/api/v1/conversations/{id}/messages", convId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"   \",\"mediaId\":null}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // 2. Tin thuần văn bản có từ thô tục nặng + Idempotency-Key:
        // - DTO trả về và SSE payload đều đã che *** qua ProfanityMasker
        // - CSDL lưu nguyên bản gốc chưa che *** (RULE-A06)
        // - TUYỆT ĐỐI KHÔNG tạo moderation_jobs (RULE-S07 Zero-Human-Eyes)
        AsyncSinkTestConfig.FAN_OUT_EVENTS.clear();
        String idemKey = UUID.randomUUID().toString();
        String rawProfaneText = "Hôm nay vcl vui ghê";

        MvcResult textMsgRes = mockMvc.perform(post("/api/v1/conversations/{id}/messages", convId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", rawProfaneText))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.body").value("Hôm nay *** vui ghê"))
                .andExpect(jsonPath("$.media").value(nullValue()))
                .andExpect(jsonPath("$.visibilityStatus").value("PUBLISHED"))
                .andReturn();
        UUID textMsgId = UUID.fromString(
                objectMapper.readTree(textMsgRes.getResponse().getContentAsString()).get("id").asText()
        );

        String storedBodyInDb = jdbcTemplate.queryForObject(
                "SELECT body FROM direct_messages WHERE id = ?",
                String.class,
                textMsgId
        );
        assertThat(storedBodyInDb).isEqualTo(rawProfaneText);

        Long textJobsCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM moderation_jobs WHERE entity_type = 'DIRECT_MESSAGE' AND entity_id = ?",
                Long.class,
                textMsgId
        );
        assertThat(textJobsCount).isZero();

        // Xác minh hook @Async chạy trên thread pool riêng "chat-event-*" ngoài luồng HTTP chính sau AFTER_COMMIT
        CapturedFanOut asyncEvent = AsyncSinkTestConfig.FAN_OUT_EVENTS.poll(3, TimeUnit.SECONDS);
        assertThat(asyncEvent).isNotNull();
        assertThat(asyncEvent.threadName()).startsWith("chat-event-");
        assertThat(asyncEvent.recipientIds()).containsExactly(user2Id);
        assertThat(asyncEvent.payload().body()).isEqualTo("Hôm nay *** vui ghê");

        // 3. Idempotency-Key replay cùng key + cùng payload -> 200 OK + Idempotency-Replayed: true (không tạo tin mới)
        mockMvc.perform(post("/api/v1/conversations/{id}/messages", convId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", rawProfaneText))))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.id").value(textMsgId.toString()));

        // Cùng key nhưng khác payload -> 409 IDEMPOTENCY_CONFLICT
        mockMvc.perform(post("/api/v1/conversations/{id}/messages", convId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Nội dung khác hẳn"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("IDEMPOTENCY_CONFLICT"));

        // Cùng key nhưng gửi sang phòng chat khác -> 409 IDEMPOTENCY_CONFLICT
        establishAcceptedFriendship(user1Id, user3Id);
        MvcResult secondConvRes = mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "DIRECT",
                                "participantId", user3Id
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID secondConvId = UUID.fromString(
                objectMapper.readTree(secondConvRes.getResponse().getContentAsString()).get("id").asText()
        );

        mockMvc.perform(post("/api/v1/conversations/{id}/messages", secondConvId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", rawProfaneText))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("IDEMPOTENCY_CONFLICT"));

        // 4. Tin nhắn có mediaId: kiểm tra ownership (403), single-use với bài viết/tin nhắn khác (409), và tự tạo moderation_jobs
        UUID otherUserMediaId = insertDummyMedia(user2Id, null);
        mockMvc.perform(post("/api/v1/conversations/{id}/messages", convId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("mediaId", otherUserMediaId))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));

        UUID postId = createPostViaApi(user1Token, "Bài viết giữ ảnh");
        UUID mediaAttachedToPost = insertDummyMedia(user1Id, postId);
        mockMvc.perform(post("/api/v1/conversations/{id}/messages", convId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("mediaId", mediaAttachedToPost))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONFLICT"));

        UUID cleanChatMediaId = insertDummyMedia(user1Id, null);
        Map<String, Object> imgPayload = new HashMap<>();
        imgPayload.put("body", "Xem bức tranh mình mới vẽ nè!");
        imgPayload.put("mediaId", cleanChatMediaId);

        MvcResult imgMsgRes = mockMvc.perform(post("/api/v1/conversations/{id}/messages", convId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(imgPayload)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.visibilityStatus").value("PUBLISHED"))
                .andExpect(jsonPath("$.media.id").value(cleanChatMediaId.toString()))
                .andExpect(jsonPath("$.media.url").value("/api/v1/media/" + cleanChatMediaId))
                .andReturn();
        UUID imgMsgId = UUID.fromString(
                objectMapper.readTree(imgMsgRes.getResponse().getContentAsString()).get("id").asText()
        );

        // Phải có đúng 1 moderation_jobs (DIRECT_MESSAGE, QUEUED) cho tin có ảnh
        String jobStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM moderation_jobs WHERE entity_type = 'DIRECT_MESSAGE' AND entity_id = ?",
                String.class,
                imgMsgId
        );
        assertThat(jobStatus).isEqualTo("QUEUED");

        // Gắn lại chính ảnh đó vào tin nhắn thứ 2 -> 409 CONFLICT (single-use)
        mockMvc.perform(post("/api/v1/conversations/{id}/messages", convId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("mediaId", cleanChatMediaId))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONFLICT"));

        // GET /messages trả đầy đủ media cho tin ảnh mới nhất
        mockMvc.perform(get("/api/v1/conversations/{id}/messages", convId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(imgMsgId.toString()))
                .andExpect(jsonPath("$.items[0].media.id").value(cleanChatMediaId.toString()))
                .andExpect(jsonPath("$.items[1].id").value(textMsgId.toString()))
                .andExpect(jsonPath("$.items[1].body").value("Hôm nay *** vui ghê"));
    }

    // =========================================================================
    // 5. Redacted Shell (HELD_FOR_REVIEW / HIDDEN + canAppeal), Block Placeholder trong GROUP & Strict Role Separation
    // =========================================================================

    @Test
    void historyAppliesRedactedShellForHeldOrHiddenMessagesBlockPlaceholderInGroupAndStrictRoleSeparation()
            throws Exception {
        establishAcceptedFriendship(user1Id, user2Id);
        establishAcceptedFriendship(user1Id, user3Id);

        MvcResult groupRes = mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "GROUP",
                                "name", "Nhóm Đọc Sách",
                                "participantIds", List.of(user2Id, user3Id)
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID groupId = UUID.fromString(
                objectMapper.readTree(groupRes.getResponse().getContentAsString()).get("id").asText()
        );

        // user2 gửi 1 tin nhắn có ảnh vào nhóm
        UUID user2MediaId = insertDummyMedia(user2Id, null);
        MvcResult heldMsgRes = mockMvc.perform(post("/api/v1/conversations/{id}/messages", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Ảnh vùng xám cần duyệt",
                                "mediaId", user2MediaId
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID heldMsgId = UUID.fromString(
                objectMapper.readTree(heldMsgRes.getResponse().getContentAsString()).get("id").asText()
        );

        // Giả lập PolicyEngine chuyển tin ảnh sang HELD_FOR_REVIEW (HIGH)
        jdbcTemplate.update(
                "UPDATE direct_messages SET visibility_status = 'HELD_FOR_REVIEW', review_status = 'QUEUED', risk_tier = 'HIGH' WHERE id = ?",
                heldMsgId
        );

        // Người gửi (user2) xem lịch sử -> nhận redacted shell (body = null, media = null) và canAppeal = true
        mockMvc.perform(get("/api/v1/conversations/{id}/messages", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(heldMsgId.toString()))
                .andExpect(jsonPath("$.items[0].body").value(nullValue()))
                .andExpect(jsonPath("$.items[0].media").value(nullValue()))
                .andExpect(jsonPath("$.items[0].visibilityStatus").value("HELD_FOR_REVIEW"))
                .andExpect(jsonPath("$.items[0].canAppeal").value(true));

        // Thành viên khác (user1) xem lịch sử -> nhận redacted shell (body = null, media = null) và canAppeal = false
        mockMvc.perform(get("/api/v1/conversations/{id}/messages", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(heldMsgId.toString()))
                .andExpect(jsonPath("$.items[0].body").value(nullValue()))
                .andExpect(jsonPath("$.items[0].media").value(nullValue()))
                .andExpect(jsonPath("$.items[0].visibilityStatus").value("HELD_FOR_REVIEW"))
                .andExpect(jsonPath("$.items[0].canAppeal").value(false));

        // user1 đánh dấu đã đọc trước khi chặn user3
        mockMvc.perform(post("/api/v1/conversations/{id}/read", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk());

        // user1 chặn user3 trong cùng nhóm chat GROUP -> user3 vẫn ở trong nhóm nhưng tin nhắn của user3 bị thay bằng placeholder với user1
        mockMvc.perform(post("/api/v1/users/{targetUserId}/block", user3Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk());

        AsyncSinkTestConfig.FAN_OUT_EVENTS.clear();
        UUID user3MediaId = insertDummyMedia(user3Id, null);
        MvcResult blockedMsgRes = mockMvc.perform(post("/api/v1/conversations/{id}/messages", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Nội dung bí mật từ user3",
                                "mediaId", user3MediaId
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID blockedMsgId = UUID.fromString(
                objectMapper.readTree(blockedMsgRes.getResponse().getContentAsString()).get("id").asText()
        );

        // Sự kiện realtime @Async của user3 chỉ gửi cho user2, tuyệt đối KHÔNG đẩy cho user1 đã BLOCKED user3
        CapturedFanOut fanOutFromBlocked = AsyncSinkTestConfig.FAN_OUT_EVENTS.poll(3, TimeUnit.SECONDS);
        assertThat(fanOutFromBlocked).isNotNull();
        assertThat(fanOutFromBlocked.recipientIds()).containsExactly(user2Id);
        assertThat(fanOutFromBlocked.recipientIds()).doesNotContain(user1Id);

        // user1 xem lịch sử nhóm -> thấy placeholder "Tin nhắn từ người bạn đã chặn" và media = null, unreadCount vẫn = 0
        mockMvc.perform(get("/api/v1/conversations/{id}/messages", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(blockedMsgId.toString()))
                .andExpect(jsonPath("$.items[0].body").value("Tin nhắn từ người bạn đã chặn"))
                .andExpect(jsonPath("$.items[0].media").value(nullValue()));

        mockMvc.perform(get("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].unreadCount").value(0))
                .andExpect(jsonPath("$.items[0].lastMessagePreview.body").value("Tin nhắn từ người bạn đã chặn"))
                .andExpect(jsonPath("$.items[0].lastMessagePreview.hasMedia").value(false));

        // Thành viên không chặn (user2) vẫn xem được tin nhắn và ảnh của user3 bình thường
        mockMvc.perform(get("/api/v1/conversations/{id}/messages", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(blockedMsgId.toString()))
                .andExpect(jsonPath("$.items[0].body").value("Nội dung bí mật từ user3"))
                .andExpect(jsonPath("$.items[0].media.id").value(user3MediaId.toString()));

        // Người ngoài hội thoại (user4) truy cập messages / read -> 403 FORBIDDEN
        mockMvc.perform(get("/api/v1/conversations/{id}/messages", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user4Token)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/conversations/{id}/messages", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user4Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Người ngoài nhắn"))))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/conversations/{id}/read", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user4Token)))
                .andExpect(status().isForbidden());

        // Strict Role Separation: Guest (401), MODERATOR (403) và ADMIN (403) trên mọi endpoint /conversations/**
        List<Map.Entry<HttpMethod, String>> endpoints = List.of(
                Map.entry(HttpMethod.GET, "/api/v1/conversations"),
                Map.entry(HttpMethod.POST, "/api/v1/conversations"),
                Map.entry(HttpMethod.GET, "/api/v1/conversations/" + groupId + "/members"),
                Map.entry(HttpMethod.PATCH, "/api/v1/conversations/" + groupId),
                Map.entry(HttpMethod.POST, "/api/v1/conversations/" + groupId + "/members"),
                Map.entry(HttpMethod.DELETE, "/api/v1/conversations/" + groupId + "/members/" + user2Id),
                Map.entry(HttpMethod.GET, "/api/v1/conversations/" + groupId + "/messages"),
                Map.entry(HttpMethod.POST, "/api/v1/conversations/" + groupId + "/messages"),
                Map.entry(HttpMethod.POST, "/api/v1/conversations/" + groupId + "/read")
        );

        for (Map.Entry<HttpMethod, String> ep : endpoints) {
            String sampleBody = (ep.getKey() == HttpMethod.POST || ep.getKey() == HttpMethod.PATCH) ? "{}" : null;
            mockMvc.perform(buildRequest(ep.getKey(), ep.getValue(), null, sampleBody))
                    .andExpect(status().isUnauthorized());
            mockMvc.perform(buildRequest(ep.getKey(), ep.getValue(), mod1Token, sampleBody))
                    .andExpect(status().isForbidden());
            mockMvc.perform(buildRequest(ep.getKey(), ep.getValue(), adminToken, sampleBody))
                    .andExpect(status().isForbidden());
        }
    }

    // =========================================================================
    // 6. HIDDEN Redacted Shell + canAppeal, Redacted lastMessagePreview, DIRECT BLOCKED & DIRECT Group Ops 400
    // =========================================================================

    @Test
    void hiddenMessageAppealFlagsRedactedPreviewsDirectBlockConsistencyAndDirectGroupOpsRejected()
            throws Exception {
        establishAcceptedFriendship(user1Id, user2Id);
        UUID mod1Id = userRepository.findByUsernameIgnoreCase("mod1").orElseThrow().getId();

        // 1. Nhóm chat GROUP: kiểm tra lastMessagePreview redacted cho HELD_FOR_REVIEW & HIDDEN, và canAppeal cho HIDDEN
        MvcResult groupRes = mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "GROUP",
                                "name", "Nhóm Kiểm Chứng Redacted",
                                "participantIds", List.of(user2Id)
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID groupId = UUID.fromString(
                objectMapper.readTree(groupRes.getResponse().getContentAsString()).get("id").asText()
        );

        UUID groupMediaId = insertDummyMedia(user2Id, null);
        MvcResult msgRes = mockMvc.perform(post("/api/v1/conversations/{id}/messages", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Nội dung nhạy cảm tuyệt đối không được lộ ở preview",
                                "mediaId", groupMediaId
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID msgId = UUID.fromString(
                objectMapper.readTree(msgRes.getResponse().getContentAsString()).get("id").asText()
        );

        // Chuyển tin mới nhất sang HELD_FOR_REVIEW -> GET /conversations trả lastMessagePreview redacted, hasMedia = false
        jdbcTemplate.update(
                "UPDATE direct_messages SET visibility_status = 'HELD_FOR_REVIEW', review_status = 'QUEUED', risk_tier = 'HIGH' WHERE id = ?",
                msgId
        );

        mockMvc.perform(get("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(groupId.toString()))
                .andExpect(jsonPath("$.items[0].lastMessagePreview.visibilityStatus").value("HELD_FOR_REVIEW"))
                .andExpect(jsonPath("$.items[0].lastMessagePreview.hasMedia").value(false))
                .andExpect(jsonPath("$.items[0].lastMessagePreview.body").value("Ảnh đang được kiểm duyệt viên ưu tiên kiểm tra"));

        // Chuyển tin mới nhất sang HIDDEN -> lastMessagePreview redacted + GET /messages trả redacted shell & canAppeal
        jdbcTemplate.update(
                "UPDATE direct_messages SET visibility_status = 'HIDDEN', review_status = 'RESOLVED', risk_tier = 'CRITICAL', content_revision = 1, decision_version = 1 WHERE id = ?",
                msgId
        );

        mockMvc.perform(get("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(groupId.toString()))
                .andExpect(jsonPath("$.items[0].lastMessagePreview.visibilityStatus").value("HIDDEN"))
                .andExpect(jsonPath("$.items[0].lastMessagePreview.hasMedia").value(false))
                .andExpect(jsonPath("$.items[0].lastMessagePreview.body").value("Tin nhắn đã bị ẩn do vi phạm tiêu chuẩn an toàn"));

        // Chưa có appeal: người gửi (user2) thấy canAppeal = true, người khác (user1) thấy canAppeal = false
        mockMvc.perform(get("/api/v1/conversations/{id}/messages", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(msgId.toString()))
                .andExpect(jsonPath("$.items[0].body").value(nullValue()))
                .andExpect(jsonPath("$.items[0].media").value(nullValue()))
                .andExpect(jsonPath("$.items[0].visibilityStatus").value("HIDDEN"))
                .andExpect(jsonPath("$.items[0].canAppeal").value(true));

        mockMvc.perform(get("/api/v1/conversations/{id}/messages", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(msgId.toString()))
                .andExpect(jsonPath("$.items[0].body").value(nullValue()))
                .andExpect(jsonPath("$.items[0].media").value(nullValue()))
                .andExpect(jsonPath("$.items[0].visibilityStatus").value("HIDDEN"))
                .andExpect(jsonPath("$.items[0].canAppeal").value(false));

        // Đã có appeal OPEN -> canAppeal = false
        UUID appealId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO appeals (id, entity_type, entity_id, content_revision, appealed_decision_version, author_id, reason, status, created_at)
                VALUES (?, 'DIRECT_MESSAGE', ?, 1, 1, ?, 'Đề nghị xem xét lại tin nhắn', 'OPEN', NOW())
                """,
                appealId, msgId, user2Id
        );

        mockMvc.perform(get("/api/v1/conversations/{id}/messages", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(msgId.toString()))
                .andExpect(jsonPath("$.items[0].canAppeal").value(false));

        // Chuyển appeal sang RESOLVED (REJECTED) trùng (content_revision = 1, appealed_decision_version = 1) -> vẫn canAppeal = false
        jdbcTemplate.update(
                """
                UPDATE appeals
                SET status = 'RESOLVED', outcome = 'REJECTED', resolution_reason = 'Giữ nguyên quyết định ẩn', resolved_by = ?, resolved_at = NOW()
                WHERE id = ?
                """,
                mod1Id, appealId
        );

        mockMvc.perform(get("/api/v1/conversations/{id}/messages", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(msgId.toString()))
                .andExpect(jsonPath("$.items[0].canAppeal").value(false));

        // 2. Phòng DIRECT: chặn 2 chiều đồng nhất giữa GET /conversations và GET /conversations/{id}/messages (không lộ URL ảnh bị 404)
        MvcResult directRes = mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "DIRECT",
                                "participantId", user2Id
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID directId = UUID.fromString(
                objectMapper.readTree(directRes.getResponse().getContentAsString()).get("id").asText()
        );

        UUID directMediaId = insertDummyMedia(user2Id, null);
        MvcResult directMsgRes = mockMvc.perform(post("/api/v1/conversations/{id}/messages", directId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Ảnh cũ trước khi bị chặn",
                                "mediaId", directMediaId
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID directMsgId = UUID.fromString(
                objectMapper.readTree(directMsgRes.getResponse().getContentAsString()).get("id").asText()
        );

        // 3. Gọi các thao tác quản lý nhóm trên phòng DIRECT -> tất cả đều trả 400 VALIDATION_ERROR
        mockMvc.perform(patch("/api/v1/conversations/{id}", directId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Đổi tên phòng 1-1"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        mockMvc.perform(post("/api/v1/conversations/{id}/members", directId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("participantIds", List.of(user3Id)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        mockMvc.perform(delete("/api/v1/conversations/{id}/members/{uid}", directId, user2Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // user1 chặn user2 -> cả GET /conversations lẫn GET /conversations/{directId}/messages đều trả placeholder & media = null
        mockMvc.perform(post("/api/v1/users/{targetUserId}/block", user2Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/conversations/{id}/messages", directId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(directMsgId.toString()))
                .andExpect(jsonPath("$.items[0].body").value("Tin nhắn từ người bạn đã chặn"))
                .andExpect(jsonPath("$.items[0].media").value(nullValue()));

        mockMvc.perform(get("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(directId.toString()))
                .andExpect(jsonPath("$.items[0].lastMessagePreview.body").value("Tin nhắn từ người bạn đã chặn"))
                .andExpect(jsonPath("$.items[0].lastMessagePreview.hasMedia").value(false));
    }

    // =========================================================================
    // 7. Thành viên cuối rời nhóm, Bảo vệ OWNER khi gỡ & Race Condition Idempotency-Key + mediaId
    // =========================================================================

    @Test
    void lastOwnerLeavingKeepsEmptyGroupRemovingOwnerTransfersOwnershipAndConcurrentImageIdempotency()
            throws Exception {
        establishAcceptedFriendship(user1Id, user2Id);
        establishAcceptedFriendship(user1Id, user3Id);

        // 1. Thành viên cuối cùng (OWNER) tự rời nhóm GROUP -> 204 No Content, giữ bản ghi conversations rỗng thành viên
        MvcResult soloGroupRes = mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "GROUP",
                                "name", "Nhóm Một Mình",
                                "participantIds", List.of()
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.memberCount").value(1))
                .andReturn();
        UUID soloGroupId = UUID.fromString(
                objectMapper.readTree(soloGroupRes.getResponse().getContentAsString()).get("id").asText()
        );

        mockMvc.perform(delete("/api/v1/conversations/{id}/members/{uid}", soloGroupId, user1Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isNoContent());

        Long remainingConvRows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM conversations WHERE id = ?",
                Long.class,
                soloGroupId
        );
        Long remainingParticipantRows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM conversation_participants WHERE conversation_id = ?",
                Long.class,
                soloGroupId
        );
        assertThat(remainingConvRows).isEqualTo(1L);
        assertThat(remainingParticipantRows).isZero();

        // 2. Nhánh gỡ thành viên khác (CHAT_GROUP_MEMBER:REMOVE): nếu gỡ OWNER thì tự động chuyển OWNER theo joined_at ASC, user_id ASC
        MvcResult teamGroupRes = mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "GROUP",
                                "name", "Nhóm Bảo Vệ Owner",
                                "participantIds", List.of(user2Id, user3Id)
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID teamGroupId = UUID.fromString(
                objectMapper.readTree(teamGroupRes.getResponse().getContentAsString()).get("id").asText()
        );

        jdbcTemplate.update(
                "UPDATE conversation_participants SET joined_at = NOW() - INTERVAL '20 minutes' WHERE conversation_id = ? AND user_id = ?",
                teamGroupId, user2Id
        );
        jdbcTemplate.update(
                "UPDATE conversation_participants SET joined_at = NOW() - INTERVAL '10 minutes' WHERE conversation_id = ? AND user_id = ?",
                teamGroupId, user3Id
        );

        try {
            jdbcTemplate.update(
                    """
                    INSERT INTO conversation_role_permissions (role_code, function_code, command_code)
                    VALUES ('MEMBER', 'CHAT_GROUP_MEMBER', 'REMOVE')
                    ON CONFLICT (role_code, function_code, command_code) DO NOTHING
                    """
            );
            conversationPermissionService.evictAllConversationRolePermissions();

            // user3 gỡ user1 (OWNER) -> user2 (vào sớm nhất trong những người còn lại) tự động trở thành OWNER
            mockMvc.perform(delete("/api/v1/conversations/{id}/members/{uid}", teamGroupId, user1Id)
                            .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                    .andExpect(status().isNoContent());

            String promotedRole = jdbcTemplate.queryForObject(
                    "SELECT role_code FROM conversation_participants WHERE conversation_id = ? AND user_id = ?",
                    String.class,
                    teamGroupId, user2Id
            );
            assertThat(promotedRole).isEqualTo("OWNER");
        } finally {
            jdbcTemplate.update(
                    """
                    DELETE FROM conversation_role_permissions
                    WHERE role_code = 'MEMBER'
                      AND function_code = 'CHAT_GROUP_MEMBER'
                      AND command_code = 'REMOVE'
                    """
            );
            conversationPermissionService.evictAllConversationRolePermissions();
        }

        // 3. Chống race condition 2 request gửi ảnh đồng thời cùng Idempotency-Key + cùng mediaId
        MvcResult directRes = mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "DIRECT",
                                "participantId", user2Id
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID directId = UUID.fromString(
                objectMapper.readTree(directRes.getResponse().getContentAsString()).get("id").asText()
        );

        UUID concurrentMediaId = insertDummyMedia(user1Id, null);
        String concurrentKey = UUID.randomUUID().toString();
        String payloadJson = objectMapper.writeValueAsString(Map.of(
                "body", "Gửi ảnh đồng thời với Idempotency-Key",
                "mediaId", concurrentMediaId
        ));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<MvcResult>> futures = new ArrayList<>(2);
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    return mockMvc.perform(post("/api/v1/conversations/{id}/messages", directId)
                                    .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                                    .header("Idempotency-Key", concurrentKey)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(payloadJson))
                            .andReturn();
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            MvcResult r1 = futures.get(0).get(10, TimeUnit.SECONDS);
            MvcResult r2 = futures.get(1).get(10, TimeUnit.SECONDS);

            List<Integer> statuses = List.of(r1.getResponse().getStatus(), r2.getResponse().getStatus());
            assertThat(statuses).containsExactlyInAnyOrder(201, 200);

            MvcResult replayed = r1.getResponse().getStatus() == 200 ? r1 : r2;
            MvcResult created = r1.getResponse().getStatus() == 201 ? r1 : r2;
            assertThat(replayed.getResponse().getHeader("Idempotency-Replayed")).isEqualTo("true");

            String idCreated = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText();
            String idReplayed = objectMapper.readTree(replayed.getResponse().getContentAsString()).get("id").asText();
            assertThat(idReplayed).isEqualTo(idCreated);

            Long dmCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM direct_messages WHERE conversation_id = ?",
                    Long.class,
                    directId
            );
            assertThat(dmCount).isEqualTo(1L);
        } finally {
            pool.shutdownNow();
        }

        // Cùng Idempotency-Key + cùng mediaId nhưng khác body -> vẫn trả 409 IDEMPOTENCY_CONFLICT
        mockMvc.perform(post("/api/v1/conversations/{id}/messages", directId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .header("Idempotency-Key", concurrentKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Nội dung khác hẳn dùng lại key ảnh",
                                "mediaId", concurrentMediaId
                        ))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("IDEMPOTENCY_CONFLICT"));
    }

    // =========================================================================
    // 8. Hậu review P2-10: Đóng rò riskTier khi BLOCKED, đồng bộ CHAT_GROUP_MESSAGE:READ trên Media & Rate Limit 429
    // =========================================================================

    @Test
    void blockedMessageHidesRiskTierGroupMediaEnforcesLayer3ReadPermissionAndChatEndpointsReturn429WithRetryAfter()
            throws Exception {
        establishAcceptedFriendship(user1Id, user2Id);
        establishAcceptedFriendship(user1Id, user3Id);

        MvcResult groupRes = mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "GROUP",
                                "name", "Nhóm Gia Cố Hậu Review",
                                "participantIds", List.of(user2Id, user3Id)
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID groupId = UUID.fromString(
                objectMapper.readTree(groupRes.getResponse().getContentAsString()).get("id").asText()
        );

        // 1. Đóng rò riskTier trên tin nhắn bị BLOCKED (kể cả khi risk_tier = 'HIGH' hoặc 'CRITICAL' trong DB)
        MvcResult highRiskMsgRes = mockMvc.perform(post("/api/v1/conversations/{id}/messages", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Tin nhắn mức HIGH từ user2"))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID highRiskMsgId = UUID.fromString(
                objectMapper.readTree(highRiskMsgRes.getResponse().getContentAsString()).get("id").asText()
        );

        MvcResult criticalRiskMsgRes = mockMvc.perform(post("/api/v1/conversations/{id}/messages", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Tin nhắn mức CRITICAL từ user2"))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID criticalRiskMsgId = UUID.fromString(
                objectMapper.readTree(criticalRiskMsgRes.getResponse().getContentAsString()).get("id").asText()
        );

        jdbcTemplate.update("UPDATE direct_messages SET risk_tier = 'HIGH' WHERE id = ?", highRiskMsgId);
        jdbcTemplate.update("UPDATE direct_messages SET risk_tier = 'CRITICAL' WHERE id = ?", criticalRiskMsgId);

        // user1 chặn user2 -> cả 2 tin đều trả placeholder và riskTier = "UNKNOWN"
        mockMvc.perform(post("/api/v1/users/{targetUserId}/block", user2Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/conversations/{id}/messages", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(criticalRiskMsgId.toString()))
                .andExpect(jsonPath("$.items[0].body").value("Tin nhắn từ người bạn đã chặn"))
                .andExpect(jsonPath("$.items[0].media").value(nullValue()))
                .andExpect(jsonPath("$.items[0].visibilityStatus").value("PUBLISHED"))
                .andExpect(jsonPath("$.items[0].riskTier").value("UNKNOWN"))
                .andExpect(jsonPath("$.items[1].id").value(highRiskMsgId.toString()))
                .andExpect(jsonPath("$.items[1].body").value("Tin nhắn từ người bạn đã chặn"))
                .andExpect(jsonPath("$.items[1].media").value(nullValue()))
                .andExpect(jsonPath("$.items[1].visibilityStatus").value("PUBLISHED"))
                .andExpect(jsonPath("$.items[1].riskTier").value("UNKNOWN"));

        // 2. Đồng bộ phân quyền Lớp 3 CHAT_GROUP_MESSAGE:READ tại GET /api/v1/media/{mediaId} cho ảnh nhóm chat GROUP
        UUID storedMediaId = UUID.randomUUID();
        byte[] samplePng = "vikids-group-chat-sample-png".getBytes(StandardCharsets.UTF_8);
        String storagePath = mediaStorageService.store(storedMediaId, "png", samplePng);
        try {
            transactionTemplate.executeWithoutResult(tx -> {
                MediaFileEntity entity = new MediaFileEntity(
                        storedMediaId,
                        user1Id,
                        storagePath,
                        "image/png",
                        samplePng.length,
                        "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                        OffsetDateTime.now(ZoneOffset.UTC)
                );
                mediaFileRepository.saveAndFlush(entity);
            });

            mockMvc.perform(post("/api/v1/conversations/{id}/messages", groupId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "body", "Ảnh chia sẻ trong nhóm chat",
                                    "mediaId", storedMediaId
                            ))))
                    .andExpect(status().isCreated());

            // Trước khi thu hồi quyền: MEMBER (user3) tải ảnh nhóm chat thành công (200 OK)
            mockMvc.perform(get("/api/v1/media/{mediaId}", storedMediaId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                    .andExpect(status().isOk());

            // Thu hồi động quyền CHAT_GROUP_MESSAGE:READ của MEMBER trong DB + evict cache
            try {
                jdbcTemplate.update(
                        """
                        DELETE FROM conversation_role_permissions
                        WHERE role_code = 'MEMBER'
                          AND function_code = 'CHAT_GROUP_MESSAGE'
                          AND command_code = 'READ'
                        """
                );
                conversationPermissionService.evictAllConversationRolePermissions();

                // MEMBER (user3) bị chặn đồng bộ ở cả GET /messages (403) lẫn GET /api/v1/media/{mediaId} (404)
                mockMvc.perform(get("/api/v1/conversations/{id}/messages", groupId)
                                .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                        .andExpect(status().isForbidden());

                mockMvc.perform(get("/api/v1/media/{mediaId}", storedMediaId)
                                .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                        .andExpect(status().isNotFound());

                // OWNER (user1) vẫn giữ quyền CHAT_GROUP_MESSAGE:READ nên tải ảnh bình thường (200 OK)
                mockMvc.perform(get("/api/v1/media/{mediaId}", storedMediaId)
                                .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                        .andExpect(status().isOk());
            } finally {
                jdbcTemplate.update(
                        """
                        INSERT INTO conversation_role_permissions (role_code, function_code, command_code)
                        VALUES ('MEMBER', 'CHAT_GROUP_MESSAGE', 'READ')
                        ON CONFLICT (role_code, function_code, command_code) DO NOTHING
                        """
                );
                conversationPermissionService.evictAllConversationRolePermissions();
            }

            // Khôi phục quyền xong -> MEMBER (user3) tải lại ảnh nhóm thành công (200 OK)
            mockMvc.perform(get("/api/v1/media/{mediaId}", storedMediaId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                    .andExpect(status().isOk());
        } finally {
            mediaStorageService.deleteIfExists(storagePath);
        }

        // 3. Kiểm chứng 429 TOO_MANY_REQUESTS kèm header Retry-After cho luồng chat
        // 3a. POST /api/v1/conversations/{id}/members (MEMBER_INVITE: 10 req / 10 phút cho tài khoản thường)
        clearAllCaches();
        for (int i = 0; i < 10; i++) {
            mockMvc.perform(post("/api/v1/conversations/{id}/members", groupId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("participantIds", List.of(user3Id)))))
                    .andExpect(status().isOk());
        }

        MvcResult inviteRateLimitedRes = mockMvc.perform(post("/api/v1/conversations/{id}/members", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("participantIds", List.of(user3Id)))))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.error").value("TOO_MANY_REQUESTS"))
                .andReturn();
        assertThat(Long.parseLong(inviteRateLimitedRes.getResponse().getHeader(HttpHeaders.RETRY_AFTER)))
                .isPositive();

        // 3b. POST /api/v1/conversations/{id}/messages (MESSAGE_SEND: 10 req / phút cho tài khoản mới <24h)
        jdbcTemplate.update("UPDATE users SET created_at = NOW() WHERE id = ?", user3Id);
        clearAllCaches();
        String freshUser3Token = loginAndGetToken("user3", "User1234!");

        for (int i = 0; i < 10; i++) {
            mockMvc.perform(post("/api/v1/conversations/{id}/messages", groupId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(freshUser3Token))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("body", "Tin kiểm tra rate limit #" + i))))
                    .andExpect(status().isCreated());
        }

        MvcResult messageRateLimitedRes = mockMvc.perform(post("/api/v1/conversations/{id}/messages", groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(freshUser3Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Tin vượt ngưỡng rate limit"))))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.error").value("TOO_MANY_REQUESTS"))
                .andReturn();
        assertThat(Long.parseLong(messageRateLimitedRes.getResponse().getHeader(HttpHeaders.RETRY_AFTER)))
                .isPositive();
    }

    // =========================================================================
    // Test Fixtures & Helpers
    // =========================================================================

    private void establishAcceptedFriendship(UUID userA, UUID userB) {
        transactionTemplate.executeWithoutResult(tx -> {
            OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
            FriendshipEntity entity = new FriendshipEntity(
                    FriendshipId.of(userA, userB),
                    userA,
                    FriendshipEntity.STATUS_ACCEPTED,
                    now,
                    now
            );
            friendshipRepository.saveAndFlush(entity);
        });
        clearAllCaches();
    }

    private UUID insertDummyMedia(UUID uploaderId, UUID postId) {
        UUID mediaId = UUID.randomUUID();
        transactionTemplate.executeWithoutResult(tx -> {
            MediaFileEntity entity = new MediaFileEntity(
                    mediaId,
                    uploaderId,
                    mediaId + ".jpg",
                    "image/jpeg",
                    1024L,
                    "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                    OffsetDateTime.now(ZoneOffset.UTC)
            );
            if (postId != null) {
                entity.setPostId(postId);
            }
            mediaFileRepository.saveAndFlush(entity);
        });
        return mediaId;
    }

    private UUID createPostViaApi(String token, String body) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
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
            profile.setBio("Giới thiệu thử nghiệm không được nạp trong DTO Projection chat");
            profile.setInterests(List.of("DRAWING", "SCIENCE"));
            profileRepository.save(profile);

            userRoleRepository.save(new UserRoleEntity(id, Role.USER.name(), null, createdAt));
        });
    }

    private MockHttpServletRequestBuilder buildRequest(
            HttpMethod method,
            String path,
            String bearerToken,
            String body
    ) {
        MockHttpServletRequestBuilder builder = request(method, path);
        if (bearerToken != null) {
            builder.header(HttpHeaders.AUTHORIZATION, bearer(bearerToken));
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

    private static String bearer(String token) {
        return "Bearer " + token;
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
