package com.vikids.social.auth;

import com.vikids.social.auth.entity.UserRoleEntity;
import com.vikids.social.auth.repository.UserRoleRepository;
import com.vikids.social.auth.security.JwtTokenProvider;
import com.vikids.social.config.DevDataSeeder;
import com.vikids.social.config.OpenApiConfig;
import com.vikids.social.moderation.ModerationPreviewController;
import com.vikids.social.user.ProfileEntity;
import com.vikids.social.user.ProfileRepository;
import com.vikids.social.user.UserEntity;
import com.vikids.social.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// Xác minh ở profile production/không phải local|dev: DevDataSeeder, OpenApiConfig & ModerationPreviewController KHÔNG nạp và /moderation/preview + Swagger bị khóa (RULE-S04)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("prod-verify")
class NonDevProfileSecurityIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectProvider<DevDataSeeder> devDataSeederProvider;

    @Autowired
    private ObjectProvider<OpenApiConfig> openApiConfigProvider;

    @Autowired
    private ObjectProvider<ModerationPreviewController> previewControllerProvider;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ProfileRepository profileRepository;

    @Autowired
    private UserRoleRepository userRoleRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @BeforeEach
    void cleanState() {
        jdbcTemplate.execute("DELETE FROM comments");
        jdbcTemplate.execute("DELETE FROM posts");
        jdbcTemplate.execute("DELETE FROM friendships");
        jdbcTemplate.execute("DELETE FROM user_roles");
        jdbcTemplate.execute("DELETE FROM profiles");
        jdbcTemplate.execute("DELETE FROM users");
        for (String cacheName : cacheManager.getCacheNames()) {
            Cache cache = cacheManager.getCache(cacheName);
            if (cache != null) {
                cache.clear();
            }
        }
    }

    @Test
    void devOnlyBeansAreNotLoadedAndModerationPreviewIsLockedOutsideLocalOrDev() throws Exception {
        assertThat(devDataSeederProvider.getIfAvailable()).isNull();
        assertThat(openApiConfigProvider.getIfAvailable()).isNull();
        assertThat(previewControllerProvider.getIfAvailable()).isNull();
        assertThat(userRepository.count()).isZero();

        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

        mockMvc.perform(get("/swagger-ui/index.html"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

        UserEntity user = createUser("prod_user", "prod_user@vikids.local", "USER");
        UserEntity mod = createUser("prod_mod", "prod_mod@vikids.local", "MODERATOR");
        UserEntity admin = createUser("prod_admin", "prod_admin@vikids.local", "ADMIN");
        String userToken = jwtTokenProvider.generateToken(user.getId(), user.getUsername(), "USER").token();
        String modToken = jwtTokenProvider.generateToken(mod.getId(), mod.getUsername(), "MODERATOR").token();
        String adminToken = jwtTokenProvider.generateToken(admin.getId(), admin.getUsername(), "ADMIN").token();

        // Guest -> 401 UNAUTHORIZED; USER & ADMIN -> 403 FORBIDDEN; MODERATOR -> 404 NOT_FOUND (controller không được nạp ngoài local/dev)
        mockMvc.perform(post("/api/v1/moderation/preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"hello\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

        mockMvc.perform(post("/api/v1/moderation/preview")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"hello\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));

        mockMvc.perform(post("/api/v1/moderation/preview")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"hello\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));

        mockMvc.perform(post("/api/v1/moderation/preview")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + modToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"hello\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));
    }

    private UserEntity createUser(String username, String email, String roleCode) {
        return transactionTemplate.execute(status -> {
            OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
            UUID id = UUID.randomUUID();
            UserEntity saved = userRepository.save(new UserEntity(id, username, email, passwordEncoder.encode("Secret123!"), now));
            profileRepository.save(new ProfileEntity(saved, username, now));
            userRoleRepository.save(new UserRoleEntity(id, roleCode, null, now));
            return saved;
        });
    }
}
