package com.vikids.social.media;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikids.social.auth.entity.UserRoleEntity;
import com.vikids.social.auth.repository.UserRoleRepository;
import com.vikids.social.common.HashUtils;
import com.vikids.social.common.enums.GroupMemberStatus;
import com.vikids.social.common.enums.GroupPrivacy;
import com.vikids.social.common.enums.GroupRoleCode;
import com.vikids.social.common.enums.GroupStatus;
import com.vikids.social.common.enums.Role;
import com.vikids.social.common.enums.UserStatus;
import com.vikids.social.config.DevDataSeeder;
import com.vikids.social.group.entity.GroupEntity;
import com.vikids.social.group.entity.GroupMemberEntity;
import com.vikids.social.group.repository.GroupMemberRepository;
import com.vikids.social.group.repository.GroupRepository;
import com.vikids.social.media.entity.MediaFileEntity;
import com.vikids.social.media.repository.MediaFileRepository;
import com.vikids.social.media.service.OrphanMediaCleanupJob;
import com.vikids.social.user.ProfileEntity;
import com.vikids.social.user.ProfileRepository;
import com.vikids.social.user.UserEntity;
import com.vikids.social.user.UserRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class MediaIntegrationTest {

    private static final long MAX_STORED_BYTES = 5_242_880L;
    private static final long MAX_UPLOAD_BYTES = 20_971_520L;
    private static Path tempStorageDir;

    @DynamicPropertySource
    static void overrideMediaStorageDir(DynamicPropertyRegistry registry) throws IOException {
        tempStorageDir = Files.createTempDirectory("vikids-media-it-");
        registry.add("vikids.media.storage-dir", () -> tempStorageDir.toAbsolutePath().toString());
    }

    @AfterAll
    static void removeTempStorageDir() throws IOException {
        if (tempStorageDir != null && Files.exists(tempStorageDir)) {
            deleteDirectoryContents(tempStorageDir);
            Files.deleteIfExists(tempStorageDir);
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
    private PasswordEncoder passwordEncoder;

    @Autowired
    private GroupRepository groupRepository;

    @Autowired
    private GroupMemberRepository groupMemberRepository;

    @Autowired
    private MediaFileRepository mediaFileRepository;

    @Autowired
    private OrphanMediaCleanupJob orphanMediaCleanupJob;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private UUID user1Id;
    private UUID user2Id;
    private UUID user3Id;
    private String user1Token;
    private String user2Token;
    private String user3Token;
    private String mod1Token;
    private String adminToken;

    @BeforeEach
    void setUp() throws Exception {
        cleanupDatabase();
        clearAllCaches();
        deleteDirectoryContents(tempStorageDir);
        devDataSeeder.seedDefaultAccounts();
        // Lùi created_at > 24h để không chạm hạn mức nick mới (3 ảnh/10p) trong bộ test tổng hợp
        jdbcTemplate.execute("UPDATE users SET created_at = NOW() - INTERVAL '48 hours'");

        user1Id = userRepository.findByUsernameIgnoreCase("user1").orElseThrow().getId();
        user2Id = userRepository.findByUsernameIgnoreCase("user2").orElseThrow().getId();
        user3Id = createActiveUser("user3", "user3@vikids.local", "User123456!");

        user1Token = loginAndGetToken("user1", "User1234!");
        user2Token = loginAndGetToken("user2", "User1234!");
        user3Token = loginAndGetToken("user3", "User123456!");
        mod1Token = loginAndGetToken("mod1", "Mod12345!");
        adminToken = loginAndGetToken("admin", "Admin123!");
    }

    @AfterEach
    void tearDown() throws IOException {
        cleanupDatabase();
        clearAllCaches();
        deleteDirectoryContents(tempStorageDir);
    }

    @Test
    void uploadSupportsJpegPngWebpStripsExifGpsAndEnforcesRoleAuth() throws Exception {
        // JPEG có gắn EXIF Orientation=6 + GPS thật -> khi tải lại phải xoay chuẩn và sạch 100% EXIF/GPS
        byte[] rawJpeg = encodeBufferedImage(createTestImage(100, 50, BufferedImage.TYPE_INT_RGB), "jpeg");
        byte[] jpegWithExif = injectApp1ExifWithOrientationAndGps(rawJpeg, 6, "KidsPhoneCam", "GPS-10.7626N-106.6602E");

        UUID jpegId = uploadImage(user1Token, "photo.jpg", "image/jpeg", jpegWithExif, "image/jpeg");
        MediaFileEntity jpegEntity = mediaFileRepository.findById(jpegId).orElseThrow();
        assertThat(jpegEntity.getStoragePath()).isEqualTo(jpegId + ".jpg");
        assertThat(Files.exists(tempStorageDir.resolve(jpegEntity.getStoragePath()))).isTrue();
        assertThat(jpegEntity.getFileSizeBytes()).isLessThanOrEqualTo(MAX_STORED_BYTES);

        MvcResult downloaded = mockMvc.perform(get("/api/v1/media/{mediaId}", jpegId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/jpeg"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, must-revalidate"))
                .andReturn();

        byte[] servedBytes = downloaded.getResponse().getContentAsByteArray();
        assertThat(HashUtils.sha256Hex(servedBytes)).isEqualTo(jpegEntity.getSha256Checksum());
        assertThat(hasJpegApp1Marker(servedBytes)).isFalse();
        assertThat(containsAscii(servedBytes, "KidsPhoneCam")).isFalse();
        assertThat(containsAscii(servedBytes, "GPS-10.7626N")).isFalse();
        BufferedImage servedImage = ImageIO.read(new ByteArrayInputStream(servedBytes));
        assertThat(servedImage.getWidth()).isEqualTo(50);
        assertThat(servedImage.getHeight()).isEqualTo(100);

        // PNG & WebP đều upload thành công
        byte[] pngBytes = encodeBufferedImage(createTestImage(80, 80, BufferedImage.TYPE_INT_ARGB), "png");
        UUID pngId = uploadImage(user1Token, "draw.png", "image/png", pngBytes, "image/png");
        assertThat(Files.exists(tempStorageDir.resolve(pngId + ".png"))).isTrue();

        byte[] webpBytes = encodeBufferedImage(createTestImage(90, 60, BufferedImage.TYPE_INT_RGB), "webp");
        UUID webpId = uploadImage(user1Token, "meme.webp", "image/webp", webpBytes, "image/webp");
        assertThat(Files.exists(tempStorageDir.resolve(webpId + ".webp"))).isTrue();

        // Guest -> 401; MODERATOR & ADMIN -> 403
        MockMultipartFile sample = new MockMultipartFile("file", "a.png", "image/png", pngBytes);
        mockMvc.perform(multipart("/api/v1/media/upload").file(sample))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(multipart("/api/v1/media/upload").file(sample)
                        .header(HttpHeaders.AUTHORIZATION, bearer(mod1Token)))
                .andExpect(status().isForbidden());
        mockMvc.perform(multipart("/api/v1/media/upload").file(sample)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isForbidden());
    }

    @Test
    void uploadCompressesOver5MbRejectsSpoofedMagicBytesAndOver20Mb() throws Exception {
        // Ảnh PNG nhiễu ngẫu nhiên > 5MB (<= 20MB) phải tự nén xuống <= 5MB & checksum khớp tệp cuối
        byte[] largePng = encodeBufferedImage(createHighEntropyImage(1800, 1800), "png");
        assertThat(largePng.length).isGreaterThan((int) MAX_STORED_BYTES);
        assertThat(largePng.length).isLessThanOrEqualTo((int) MAX_UPLOAD_BYTES);

        MvcResult uploadRes = mockMvc.perform(multipart("/api/v1/media/upload")
                        .file(new MockMultipartFile("file", "big.png", "image/png", largePng))
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode json = objectMapper.readTree(uploadRes.getResponse().getContentAsString());
        UUID mediaId = UUID.fromString(json.get("id").asText());
        long storedSize = json.get("fileSizeBytes").asLong();
        assertThat(storedSize).isLessThanOrEqualTo(MAX_STORED_BYTES);

        MediaFileEntity entity = mediaFileRepository.findById(mediaId).orElseThrow();
        byte[] diskBytes = Files.readAllBytes(tempStorageDir.resolve(entity.getStoragePath()));
        assertThat(diskBytes.length).isEqualTo((int) storedSize);
        assertThat(entity.getSha256Checksum()).isEqualTo(HashUtils.sha256Hex(diskBytes));

        // File HTML/text giả đuôi .jpg & Content-Type image/jpeg -> 400 VALIDATION_ERROR
        MockMultipartFile spoofed = new MockMultipartFile(
                "file",
                "fake.jpg",
                "image/jpeg",
                "<html><body>not an image</body></html>".getBytes(StandardCharsets.UTF_8)
        );
        mockMvc.perform(multipart("/api/v1/media/upload")
                        .file(spoofed)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // Tệp vượt trần DoS > 20MB -> 413 PAYLOAD_TOO_LARGE
        MockMultipartFile oversized = new MockMultipartFile(
                "file",
                "huge.jpg",
                "image/jpeg",
                new byte[(int) MAX_UPLOAD_BYTES + 1]
        );
        mockMvc.perform(multipart("/api/v1/media/upload")
                        .file(oversized)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.error").value("PAYLOAD_TOO_LARGE"));
    }

    @Test
    void unattachedOrphanMediaOnlyAccessibleByUploader() throws Exception {
        byte[] pngBytes = encodeBufferedImage(createTestImage(64, 64, BufferedImage.TYPE_INT_RGB), "png");
        UUID mediaId = uploadImage(user1Token, "draft.png", "image/png", pngBytes, "image/png");

        mockMvc.perform(get("/api/v1/media/{mediaId}", mediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/media/{mediaId}", mediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/media/{mediaId}", mediaId))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/media/{mediaId}", mediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(mod1Token)))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/media/{mediaId}", mediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isForbidden());
    }

    @Test
    void postMediaRbacCoversPublicPrivateSuspendedBlockedAndModerationStates() throws Exception {
        byte[] pngBytes = encodeBufferedImage(createTestImage(64, 64, BufferedImage.TYPE_INT_RGB), "png");

        // 1. Bài công khai PUBLISHED (review_status = NOT_REQUIRED)
        UUID publicMediaId = uploadImage(user1Token, "pub.png", "image/png", pngBytes, "image/png");
        UUID publicPostId = createPostWithMedia(user1Id, null, publicMediaId, "PUBLISHED", "NOT_REQUIRED");

        mockMvc.perform(get("/api/v1/media/{mediaId}", publicMediaId))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/media/{mediaId}", publicMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/media/{mediaId}", publicMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/media/{mediaId}", publicMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(mod1Token)))
                .andExpect(status().isForbidden());

        // Chặn 2 chiều BLOCKED -> user2 không còn tải được ảnh bài viết của user1
        insertBlockedFriendship(user2Id, user1Id);
        mockMvc.perform(get("/api/v1/media/{mediaId}", publicMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isNotFound());
        jdbcTemplate.execute("DELETE FROM friendships");

        // 2. HELD_FOR_REVIEW (QUEUED): tác giả -> 403, người khác/Guest -> 404, MOD -> 200, ADMIN -> 403
        updatePostStatus(publicPostId, "HELD_FOR_REVIEW", "QUEUED");
        mockMvc.perform(get("/api/v1/media/{mediaId}", publicMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/media/{mediaId}", publicMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/media/{mediaId}", publicMediaId))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/media/{mediaId}", publicMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(mod1Token)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/media/{mediaId}", publicMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isForbidden());

        // 3. HIDDEN với review_status = NOT_REQUIRED (CRITICAL tự ẩn chưa Appeal): MOD cũng -> 403
        updatePostStatus(publicPostId, "HIDDEN", "NOT_REQUIRED");
        mockMvc.perform(get("/api/v1/media/{mediaId}", publicMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/media/{mediaId}", publicMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(mod1Token)))
                .andExpect(status().isForbidden());

        // Moderator chốt APPROVE -> mở tải lại 200
        updatePostStatus(publicPostId, "PUBLISHED", "APPROVED");
        mockMvc.perform(get("/api/v1/media/{mediaId}", publicMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/media/{mediaId}", publicMediaId))
                .andExpect(status().isOk());

        // 4. Nhóm PRIVATE & SUSPENDED
        GroupEntity privateGroup = createGroup("CLB Bí Mật", GroupPrivacy.PRIVATE, GroupStatus.ACTIVE, user1Id);
        addGroupMember(privateGroup.getId(), user2Id, GroupRoleCode.MEMBER, GroupMemberStatus.APPROVED);

        UUID privateMediaId = uploadImage(user1Token, "priv.png", "image/png", pngBytes, "image/png");
        createPostWithMedia(user1Id, privateGroup.getId(), privateMediaId, "PUBLISHED", "NOT_REQUIRED");

        mockMvc.perform(get("/api/v1/media/{mediaId}", privateMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/media/{mediaId}", privateMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/media/{mediaId}", privateMediaId))
                .andExpect(status().isNotFound());

        // Đình chỉ nhóm -> thành viên APPROVED cũng không tải được (404)
        jdbcTemplate.update("UPDATE groups SET status = 'SUSPENDED' WHERE id = ?", privateGroup.getId());
        mockMvc.perform(get("/api/v1/media/{mediaId}", privateMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isNotFound());
    }

    @Test
    void directMessageMediaRbacCoversDirectAndGroupParticipantsBlockedAndModerationStates() throws Exception {
        byte[] pngBytes = encodeBufferedImage(createTestImage(64, 64, BufferedImage.TYPE_INT_RGB), "png");

        // Hội thoại nhóm GROUP có user1, user2, user3
        UUID convId = createConversation("GROUP", "Nhóm Học Toán", user1Id, user1Id, user2Id, user3Id);
        UUID dmMediaId = uploadImage(user1Token, "chat.png", "image/png", pngBytes, "image/png");
        UUID dmId = createDirectMessageWithMedia(convId, user1Id, dmMediaId, "PUBLISHED", "NOT_REQUIRED");

        // PUBLISHED: thành viên -> 200; Guest & người ngoài -> 404; MOD (NOT_REQUIRED) -> 403; ADMIN -> 403
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(mod1Token)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isForbidden());

        // Trong nhóm chat, user3 chặn user1 -> user3 không tải được ảnh của user1 (404), user2 vẫn tải được (200)
        insertBlockedFriendship(user3Id, user1Id);
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk());

        // Người ngoài không thuộc conversation_participants -> 404
        UUID outsiderId = createActiveUser("outsider", "outsider@vikids.local", "User123456!");
        String outsiderToken = loginAndGetToken("outsider", "User123456!");
        assertThat(outsiderId).isNotNull();
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(outsiderToken)))
                .andExpect(status().isNotFound());

        // HELD_FOR_REVIEW + QUEUED (ảnh chat HIGH AI tự đẩy hàng chờ): thành viên -> 403, Guest/outsider -> 404, MOD -> 200, ADMIN -> 403
        updateDirectMessageStatus(dmId, "HELD_FOR_REVIEW", "QUEUED");
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(outsiderToken)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(mod1Token)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isForbidden());

        // HIDDEN + NOT_REQUIRED (CRITICAL tự xóa mềm chưa có Appeal): MOD -> 403 (Zero-Human-Eyes)
        updateDirectMessageStatus(dmId, "HIDDEN", "NOT_REQUIRED");
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(mod1Token)))
                .andExpect(status().isForbidden());

        // Sau khi người gửi bấm Appeal (HIDDEN + APPEALED): MOD -> 200, thành viên vẫn -> 403
        updateDirectMessageStatus(dmId, "HIDDEN", "APPEALED");
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(mod1Token)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isForbidden());
    }

    @Test
    void rbacIsEnforcedBeforeIfNoneMatch304AndReturnsOpaqueEtagHeaders() throws Exception {
        byte[] pngBytes = encodeBufferedImage(createTestImage(64, 64, BufferedImage.TYPE_INT_RGB), "png");
        UUID mediaId = uploadImage(user1Token, "etag.png", "image/png", pngBytes, "image/png");
        UUID postId = createPostWithMedia(user1Id, null, mediaId, "PUBLISHED", "NOT_REQUIRED");

        MvcResult firstGet = mockMvc.perform(get("/api/v1/media/{mediaId}", mediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, must-revalidate"))
                .andReturn();

        String etag = firstGet.getResponse().getHeader(HttpHeaders.ETAG);
        assertThat(etag).isNotBlank();
        // ETag mờ (opaque hash), tuyệt đối không để lộ visibility_status hay tên file
        assertThat(etag.toUpperCase()).doesNotContain("PUBLISHED").doesNotContain("HIDDEN").doesNotContain("HELD");
        assertThat(etag).doesNotContain(mediaId.toString());

        // Gửi lại If-None-Match (cả dạng chuẩn & weak W/) khi còn quyền -> 304 Not Modified
        mockMvc.perform(get("/api/v1/media/{mediaId}", mediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isNotModified())
                .andExpect(header().string(HttpHeaders.ETAG, etag))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, must-revalidate"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));

        mockMvc.perform(get("/api/v1/media/{mediaId}", mediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .header(HttpHeaders.IF_NONE_MATCH, "W/" + etag))
                .andExpect(status().isNotModified());

        // Chuyển bài sang HELD_FOR_REVIEW và gửi lại đúng ETag cũ -> BẮT BUỘC trả 403/404, KHÔNG trả 304
        updatePostStatus(postId, "HELD_FOR_REVIEW", "QUEUED");
        mockMvc.perform(get("/api/v1/media/{mediaId}", mediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/media/{mediaId}", mediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/media/{mediaId}", mediaId)
                        .header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isNotFound());

        // Khôi phục PUBLISHED nhưng user2 chặn user1 -> gửi lại đúng ETag cũ vẫn phải trả 404 (KHÔNG trả 304)
        updatePostStatus(postId, "PUBLISHED", "APPROVED");
        insertBlockedFriendship(user2Id, user1Id);
        mockMvc.perform(get("/api/v1/media/{mediaId}", mediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isNotFound());
    }

    @Test
    void orphanMediaCleanupJobDeletesOnlyOldUnattachedMediaAndPreservesAttachedAndRecent() throws Exception {
        byte[] pngBytes = encodeBufferedImage(createTestImage(48, 48, BufferedImage.TYPE_INT_RGB), "png");

        // 1. Ảnh mồ côi quá 24h -> phải bị xóa cả DB lẫn đĩa
        UUID oldOrphanId = uploadImage(user1Token, "old-orphan.png", "image/png", pngBytes, "image/png");
        jdbcTemplate.update("UPDATE media_files SET created_at = NOW() - INTERVAL '25 hours' WHERE id = ?", oldOrphanId);

        // 2. Ảnh mồ côi mới (< 24h) -> phải giữ nguyên
        UUID recentOrphanId = uploadImage(user1Token, "recent-orphan.png", "image/png", pngBytes, "image/png");

        // 3. Ảnh đã gắn bài viết (dù > 24h) -> phải giữ nguyên
        UUID postMediaId = uploadImage(user1Token, "attached-post.png", "image/png", pngBytes, "image/png");
        createPostWithMedia(user1Id, null, postMediaId, "PUBLISHED", "NOT_REQUIRED");
        jdbcTemplate.update("UPDATE media_files SET created_at = NOW() - INTERVAL '48 hours' WHERE id = ?", postMediaId);

        // 4. Ảnh đã gắn direct_messages (post_id IS NULL nhưng có trong direct_messages, dù > 24h) -> phải giữ nguyên
        UUID dmMediaId = uploadImage(user1Token, "attached-dm.png", "image/png", pngBytes, "image/png");
        UUID convId = createConversation("DIRECT", null, user1Id, user1Id, user2Id);
        createDirectMessageWithMedia(convId, user1Id, dmMediaId, "PUBLISHED", "NOT_REQUIRED");
        jdbcTemplate.update("UPDATE media_files SET created_at = NOW() - INTERVAL '48 hours' WHERE id = ?", dmMediaId);

        int cleaned = orphanMediaCleanupJob.cleanupOrphanMedia();

        assertThat(cleaned).isEqualTo(1);
        assertThat(mediaFileRepository.findById(oldOrphanId)).isEmpty();
        assertThat(Files.exists(tempStorageDir.resolve(oldOrphanId + ".png"))).isFalse();

        assertThat(mediaFileRepository.findById(recentOrphanId)).isPresent();
        assertThat(Files.exists(tempStorageDir.resolve(recentOrphanId + ".png"))).isTrue();

        assertThat(mediaFileRepository.findById(postMediaId)).isPresent();
        assertThat(Files.exists(tempStorageDir.resolve(postMediaId + ".png"))).isTrue();

        assertThat(mediaFileRepository.findById(dmMediaId)).isPresent();
        assertThat(Files.exists(tempStorageDir.resolve(dmMediaId + ".png"))).isTrue();
    }

    @Test
    void moderatorCanLoadQueuedEvidenceFromPrivateAndSuspendedGroupsWhileAdminIsForbidden() throws Exception {
        byte[] pngBytes = encodeBufferedImage(createTestImage(64, 64, BufferedImage.TYPE_INT_RGB), "png");

        // 1. Nhóm PRIVATE đang ACTIVE có bài vào hàng chờ QUEUED
        GroupEntity privateGroup = createGroup("CLB Kín Kiểm Duyệt", GroupPrivacy.PRIVATE, GroupStatus.ACTIVE, user1Id);
        addGroupMember(privateGroup.getId(), user2Id, GroupRoleCode.MEMBER, GroupMemberStatus.APPROVED);

        UUID privateMediaId = uploadImage(user1Token, "private-queued.png", "image/png", pngBytes, "image/png");
        UUID privatePostId = createPostWithMedia(user1Id, privateGroup.getId(), privateMediaId, "HELD_FOR_REVIEW", "QUEUED");

        mockMvc.perform(get("/api/v1/media/{mediaId}", privateMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(mod1Token)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/png"));
        mockMvc.perform(get("/api/v1/media/{mediaId}", privateMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/media/{mediaId}", privateMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/media/{mediaId}", privateMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/media/{mediaId}", privateMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                .andExpect(status().isNotFound());

        // 2. Nhóm bị SUSPENDED nhưng bài viết vẫn đang có review_status = QUEUED -> MODERATOR vẫn tải được bằng chứng, ADMIN -> 403
        jdbcTemplate.update("UPDATE groups SET status = 'SUSPENDED' WHERE id = ?", privateGroup.getId());
        updatePostStatus(privatePostId, "PUBLISHED", "QUEUED");

        mockMvc.perform(get("/api/v1/media/{mediaId}", privateMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(mod1Token)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/png"));
        mockMvc.perform(get("/api/v1/media/{mediaId}", privateMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/media/{mediaId}", privateMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isNotFound());
    }

    @Test
    void directMessageGroupIfNoneMatch304EnforcesRbacAfterLockAndParticipantRemoval() throws Exception {
        byte[] pngBytes = encodeBufferedImage(createTestImage(64, 64, BufferedImage.TYPE_INT_RGB), "png");

        UUID convId = createConversation("GROUP", "Nhóm Ôn Thi", user1Id, user1Id, user2Id, user3Id);
        UUID dmMediaId = uploadImage(user1Token, "dm-etag.png", "image/png", pngBytes, "image/png");
        UUID dmId = createDirectMessageWithMedia(convId, user1Id, dmMediaId, "PUBLISHED", "NOT_REQUIRED");

        MvcResult firstGet = mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk())
                .andReturn();
        String etag = firstGet.getResponse().getHeader(HttpHeaders.ETAG);
        assertThat(etag).isNotBlank();

        // Khi còn là thành viên & ảnh đang PUBLISHED -> If-None-Match trả 304 Not Modified
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isNotModified())
                .andExpect(header().string(HttpHeaders.ETAG, etag))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, must-revalidate"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));

        // Chuyển sang HELD_FOR_REVIEW -> gửi kèm ETag cũ bắt buộc trả 403 (không trả 304)
        updateDirectMessageStatus(dmId, "HELD_FOR_REVIEW", "QUEUED");
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isForbidden());

        // Chuyển sang HIDDEN -> gửi kèm ETag cũ bắt buộc trả 403 (không trả 304)
        updateDirectMessageStatus(dmId, "HIDDEN", "NOT_REQUIRED");
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isForbidden());

        // Khôi phục PUBLISHED nhưng gỡ user2 khỏi conversation_participants -> gửi kèm ETag cũ bắt buộc trả 404 (không trả 304)
        updateDirectMessageStatus(dmId, "PUBLISHED", "APPROVED");
        jdbcTemplate.update(
                "DELETE FROM conversation_participants WHERE conversation_id = ? AND user_id = ?",
                convId,
                user2Id
        );
        mockMvc.perform(get("/api/v1/media/{mediaId}", dmMediaId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isNotFound());
    }

    @Test
    void uploadValidatesMissingFilePartEmptyFileAndEnforcesRateLimitWithRetryAfter() throws Exception {
        // 1. Thiếu part "file" -> 400 VALIDATION_ERROR
        mockMvc.perform(multipart("/api/v1/media/upload")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // 2. Tệp 0 byte -> 400 VALIDATION_ERROR
        MockMultipartFile emptyFile = new MockMultipartFile("file", "empty.png", "image/png", new byte[0]);
        mockMvc.perform(multipart("/api/v1/media/upload")
                        .file(emptyFile)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // 3. RateLimitFilter cho MEDIA_UPLOAD (tài khoản thường: 10 lần/10 phút -> lần thứ 11 trả 429 + Retry-After)
        byte[] tinyPng = encodeBufferedImage(createTestImage(16, 16, BufferedImage.TYPE_INT_RGB), "png");
        for (int i = 0; i < 10; i++) {
            mockMvc.perform(multipart("/api/v1/media/upload")
                            .file(new MockMultipartFile("file", "img-" + i + ".png", "image/png", tinyPng))
                            .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                    .andExpect(status().isCreated());
        }

        MvcResult rateLimited = mockMvc.perform(multipart("/api/v1/media/upload")
                        .file(new MockMultipartFile("file", "img-11.png", "image/png", tinyPng))
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error").value("TOO_MANY_REQUESTS"))
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andReturn();

        String retryAfter = rateLimited.getResponse().getHeader(HttpHeaders.RETRY_AFTER);
        assertThat(retryAfter).isNotBlank();
        assertThat(Long.parseLong(retryAfter)).isPositive();
    }

    private UUID uploadImage(
            String token,
            String filename,
            String contentType,
            byte[] bytes,
            String expectedMime
    ) throws Exception {
        MvcResult result = mockMvc.perform(multipart("/api/v1/media/upload")
                        .file(new MockMultipartFile("file", filename, contentType, bytes))
                        .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.mediaType").value("IMAGE"))
                .andExpect(jsonPath("$.mimeType").value(expectedMime))
                .andReturn();

        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        UUID id = UUID.fromString(json.get("id").asText());
        assertThat(json.get("url").asText()).isEqualTo("/api/v1/media/" + id);
        return id;
    }

    private UUID createPostWithMedia(
            UUID authorId,
            UUID groupId,
            UUID mediaId,
            String visibilityStatus,
            String reviewStatus
    ) {
        UUID postId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO posts (
                    id, author_id, group_id, body, content_revision, decision_version,
                    visibility_status, review_status, risk_tier, view_count, report_count, priority_score,
                    created_at, updated_at
                ) VALUES (?, ?, ?, ?, 1, 1, ?, ?, 'LOW', 0, 0, 0, NOW(), NOW())
                """,
                postId, authorId, groupId, "Bài viết có ảnh", visibilityStatus, reviewStatus
        );
        jdbcTemplate.update("UPDATE media_files SET post_id = ? WHERE id = ?", postId, mediaId);
        return postId;
    }

    private void updatePostStatus(UUID postId, String visibilityStatus, String reviewStatus) {
        jdbcTemplate.update(
                "UPDATE posts SET visibility_status = ?, review_status = ? WHERE id = ?",
                visibilityStatus, reviewStatus, postId
        );
    }

    private UUID createConversation(String type, String name, UUID createdBy, UUID... participants) {
        UUID convId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO conversations (id, type, name, created_by, last_message_at, created_at)
                VALUES (?, ?, ?, ?, NOW(), NOW())
                """,
                convId, type, name, createdBy
        );
        for (int i = 0; i < participants.length; i++) {
            String roleCode = i == 0 ? "OWNER" : "MEMBER";
            jdbcTemplate.update(
                    """
                    INSERT INTO conversation_participants (conversation_id, user_id, role_code, joined_at)
                    VALUES (?, ?, ?, NOW())
                    """,
                    convId, participants[i], roleCode
            );
        }
        return convId;
    }

    private UUID createDirectMessageWithMedia(
            UUID conversationId,
            UUID senderId,
            UUID mediaId,
            String visibilityStatus,
            String reviewStatus
    ) {
        UUID msgId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO direct_messages (
                    id, conversation_id, sender_id, media_id, body,
                    content_revision, decision_version, visibility_status, review_status, risk_tier,
                    report_count, priority_score, created_at
                ) VALUES (?, ?, ?, ?, ?, 1, 1, ?, ?, 'LOW', 0, 0, NOW())
                """,
                msgId, conversationId, senderId, mediaId, "Gửi ảnh nè", visibilityStatus, reviewStatus
        );
        return msgId;
    }

    private void updateDirectMessageStatus(UUID msgId, String visibilityStatus, String reviewStatus) {
        jdbcTemplate.update(
                "UPDATE direct_messages SET visibility_status = ?, review_status = ? WHERE id = ?",
                visibilityStatus, reviewStatus, msgId
        );
    }

    private GroupEntity createGroup(String name, GroupPrivacy privacy, GroupStatus status, UUID creatorId) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        GroupEntity group = new GroupEntity(
                UUID.randomUUID(),
                name,
                "Mô tả nhóm kiểm thử",
                null,
                privacy.name(),
                creatorId,
                now
        );
        group.setStatus(status.name());
        groupRepository.saveAndFlush(group);
        addGroupMember(group.getId(), creatorId, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);
        return group;
    }

    private void addGroupMember(UUID groupId, UUID userId, GroupRoleCode roleCode, GroupMemberStatus status) {
        groupMemberRepository.saveAndFlush(new GroupMemberEntity(
                groupId,
                userId,
                roleCode.name(),
                status.name(),
                OffsetDateTime.now(ZoneOffset.UTC)
        ));
    }

    private void insertBlockedFriendship(UUID requesterId, UUID targetId) {
        jdbcTemplate.update(
                """
                INSERT INTO friendships (user_low_id, user_high_id, requester_id, status, created_at, updated_at)
                VALUES (LEAST(CAST(? AS uuid), CAST(? AS uuid)), GREATEST(CAST(? AS uuid), CAST(? AS uuid)), ?, 'BLOCKED', NOW(), NOW())
                ON CONFLICT (user_low_id, user_high_id)
                DO UPDATE SET requester_id = EXCLUDED.requester_id, status = 'BLOCKED', updated_at = NOW()
                """,
                requesterId, targetId, requesterId, targetId, requesterId
        );
    }

    private UUID createActiveUser(String username, String email, String rawPassword) {
        UUID userId = UUID.randomUUID();
        OffsetDateTime createdAt = OffsetDateTime.now(ZoneOffset.UTC).minusHours(48);
        jdbcTemplate.update(
                """
                INSERT INTO users (id, username, email, password_hash, status, review_status, report_count, priority_score, created_at)
                VALUES (?, ?, ?, ?, 'ACTIVE', 'NOT_REQUIRED', 0, 0, ?)
                """,
                userId, username, email, passwordEncoder.encode(rawPassword), createdAt
        );
        jdbcTemplate.update(
                "INSERT INTO profiles (user_id, display_name, interests, updated_at) VALUES (?, ?, '[]'::jsonb, ?)",
                userId, username, createdAt
        );
        jdbcTemplate.update(
                "INSERT INTO user_roles (user_id, role_code, assigned_at) VALUES (?, 'USER', ?)",
                userId, createdAt
        );
        return userId;
    }

    private String loginAndGetToken(String identifier, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "usernameOrEmail", identifier,
                                "password", password
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private void cleanupDatabase() {
        jdbcTemplate.execute("""
                TRUNCATE TABLE
                    audit_logs,
                    appeals,
                    reports,
                    moderation_claims,
                    moderation_decisions,
                    ai_analyses,
                    moderation_jobs,
                    direct_messages,
                    conversation_participants,
                    conversations,
                    comment_likes,
                    comments,
                    post_likes,
                    media_files,
                    posts,
                    group_members,
                    groups,
                    friendships,
                    user_roles,
                    profiles,
                    users
                CASCADE
                """);
    }

    private void clearAllCaches() {
        for (String cacheName : cacheManager.getCacheNames()) {
            Cache cache = cacheManager.getCache(cacheName);
            if (cache != null) {
                cache.clear();
            }
        }
    }

    private static void deleteDirectoryContents(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.filter(path -> !path.equals(dir))
                    .sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException ignored) {
                        }
                    });
        }
    }

    private static BufferedImage createTestImage(int width, int height, int type) {
        BufferedImage img = new BufferedImage(width, height, type);
        Graphics2D g = img.createGraphics();
        try {
            g.setColor(new Color(40, 120, 220));
            g.fillRect(0, 0, width, height);
            g.setColor(Color.ORANGE);
            g.fillRect(4, 4, Math.max(8, width / 3), Math.max(8, height / 3));
        } finally {
            g.dispose();
        }
        return img;
    }

    private static BufferedImage createHighEntropyImage(int width, int height) {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Random random = new Random(99L);
        int[] pixels = new int[width * height];
        for (int i = 0; i < pixels.length; i++) {
            pixels[i] = random.nextInt() & 0x00FFFFFF;
        }
        img.setRGB(0, 0, width, height, pixels, 0, width);
        return img;
    }

    private static byte[] encodeBufferedImage(BufferedImage image, String format) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        boolean written = ImageIO.write(image, format, out);
        assertThat(written).isTrue();
        return out.toByteArray();
    }

    private static byte[] injectApp1ExifWithOrientationAndGps(
            byte[] jpegBytes,
            int orientation,
            String make,
            String gpsMarker
    ) throws IOException {
        byte[] makeBytes = (make + "\0").getBytes(StandardCharsets.US_ASCII);
        byte[] gpsBytes = (gpsMarker + "\0").getBytes(StandardCharsets.US_ASCII);
        int dataOffset = 8 + 2 + (3 * 12) + 4;
        int gpsOffset = dataOffset + makeBytes.length;

        ByteArrayOutputStream tiff = new ByteArrayOutputStream();
        tiff.write(new byte[]{'M', 'M', 0x00, 0x2A, 0x00, 0x00, 0x00, 0x08});
        writeShortBE(tiff, 3);
        writeShortBE(tiff, 0x010F);
        writeShortBE(tiff, 2);
        writeIntBE(tiff, makeBytes.length);
        writeIntBE(tiff, dataOffset);
        writeShortBE(tiff, 0x0112);
        writeShortBE(tiff, 3);
        writeIntBE(tiff, 1);
        writeShortBE(tiff, orientation);
        writeShortBE(tiff, 0);
        writeShortBE(tiff, 0x010E);
        writeShortBE(tiff, 2);
        writeIntBE(tiff, gpsBytes.length);
        writeIntBE(tiff, gpsOffset);
        writeIntBE(tiff, 0);
        tiff.write(makeBytes);
        tiff.write(gpsBytes);

        byte[] exifHeader = new byte[]{'E', 'x', 'i', 'f', 0x00, 0x00};
        byte[] tiffBytes = tiff.toByteArray();
        int app1Length = 2 + exifHeader.length + tiffBytes.length;

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(jpegBytes, 0, 2);
        out.write(0xFF);
        out.write(0xE1);
        writeShortBE(out, app1Length);
        out.write(exifHeader);
        out.write(tiffBytes);
        out.write(jpegBytes, 2, jpegBytes.length - 2);
        return out.toByteArray();
    }

    private static boolean hasJpegApp1Marker(byte[] jpeg) {
        int i = 2;
        while (i + 3 < jpeg.length) {
            if ((jpeg[i] & 0xFF) != 0xFF) {
                break;
            }
            int marker = jpeg[i + 1] & 0xFF;
            if (marker == 0xDA || marker == 0xD9) {
                break;
            }
            if (marker == 0xE1) {
                return true;
            }
            int segmentLen = ((jpeg[i + 2] & 0xFF) << 8) | (jpeg[i + 3] & 0xFF);
            if (segmentLen < 2) {
                break;
            }
            i += 2 + segmentLen;
        }
        return false;
    }

    private static boolean containsAscii(byte[] haystack, String needle) {
        byte[] needleBytes = needle.getBytes(StandardCharsets.US_ASCII);
        outer:
        for (int i = 0; i <= haystack.length - needleBytes.length; i++) {
            for (int j = 0; j < needleBytes.length; j++) {
                if (haystack[i + j] != needleBytes[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static void writeShortBE(ByteArrayOutputStream out, int value) {
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    private static void writeIntBE(ByteArrayOutputStream out, int value) {
        out.write((value >>> 24) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }
}
