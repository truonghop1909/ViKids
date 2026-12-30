package com.vikids.social.config;

import com.vikids.social.auth.entity.UserRoleEntity;
import com.vikids.social.auth.repository.RoleRepository;
import com.vikids.social.auth.repository.UserRoleRepository;
import com.vikids.social.auth.service.RbacPermissionService;
import com.vikids.social.common.ProfilePresets;
import com.vikids.social.common.enums.Gender;
import com.vikids.social.common.enums.GradeLevel;
import com.vikids.social.common.enums.Role;
import com.vikids.social.user.ProfileEntity;
import com.vikids.social.user.ProfileRepository;
import com.vikids.social.user.UserEntity;
import com.vikids.social.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Profile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

// Seed idempotent 5 tài khoản mẫu (admin, mod1, mod2, user1, user2) chỉ ở profile local/dev (docs/04 Mục 10, P2-05)
@Component
@Profile({"local", "dev"})
public class DevDataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DevDataSeeder.class);

    private record SeedAccountSpec(
            String username,
            String email,
            String rawPassword,
            Role role,
            String displayName,
            String bio,
            String avatarUrl,
            String coverUrl,
            GradeLevel gradeLevel,
            Gender gender,
            List<String> interests
    ) {}

    private static final List<SeedAccountSpec> DEFAULT_ACCOUNTS = List.of(
            new SeedAccountSpec(
                    "admin",
                    "admin@vikids.local",
                    "Admin123!",
                    Role.ADMIN,
                    "Quản trị viên ViKids",
                    null,
                    "/presets/avatars/owl-purple.png",
                    null,
                    null,
                    null,
                    List.of()
            ),
            new SeedAccountSpec(
                    "mod1",
                    "mod1@vikids.local",
                    "Mod12345!",
                    Role.MODERATOR,
                    "Kiểm duyệt viên 1",
                    null,
                    "/presets/avatars/panda-mint.png",
                    null,
                    null,
                    null,
                    List.of()
            ),
            new SeedAccountSpec(
                    "mod2",
                    "mod2@vikids.local",
                    "Mod12345!",
                    Role.MODERATOR,
                    "Kiểm duyệt viên 2",
                    null,
                    "/presets/avatars/bear-yellow.png",
                    null,
                    null,
                    null,
                    List.of()
            ),
            new SeedAccountSpec(
                    "user1",
                    "user1@vikids.local",
                    "User1234!",
                    Role.USER,
                    "Nguyễn Minh An",
                    "Mình thích vẽ tranh và đọc sách khoa học.",
                    "/presets/avatars/cat-blue.png",
                    "/presets/covers/sky-pastel.png",
                    GradeLevel.PRIMARY,
                    Gender.UNSPECIFIED,
                    List.of("DRAWING", "READING", "SCIENCE")
            ),
            new SeedAccountSpec(
                    "user2",
                    "user2@vikids.local",
                    "User1234!",
                    Role.USER,
                    "Trần Gia Bảo",
                    "Mình thích lập trình, khám phá vũ trụ và chơi thể thao.",
                    "/presets/avatars/fox-orange.png",
                    "/presets/covers/space-indigo.png",
                    GradeLevel.SECONDARY,
                    Gender.MALE,
                    List.of("CODING", "SPORTS", "SCIENCE")
            )
    );

    private final UserRepository userRepository;
    private final ProfileRepository profileRepository;
    private final RoleRepository roleRepository;
    private final UserRoleRepository userRoleRepository;
    private final RbacPermissionService rbacPermissionService;
    private final PasswordEncoder passwordEncoder;
    private final TransactionTemplate transactionTemplate;
    private final CacheManager cacheManager;

    public DevDataSeeder(
            UserRepository userRepository,
            ProfileRepository profileRepository,
            RoleRepository roleRepository,
            UserRoleRepository userRoleRepository,
            RbacPermissionService rbacPermissionService,
            PasswordEncoder passwordEncoder,
            TransactionTemplate transactionTemplate,
            CacheManager cacheManager
    ) {
        this.userRepository = userRepository;
        this.profileRepository = profileRepository;
        this.roleRepository = roleRepository;
        this.userRoleRepository = userRoleRepository;
        this.rbacPermissionService = rbacPermissionService;
        this.passwordEncoder = passwordEncoder;
        this.transactionTemplate = transactionTemplate;
        this.cacheManager = cacheManager;
    }

    @Override
    public void run(ApplicationArguments args) {
        seedDefaultAccounts();
    }

    public void seedDefaultAccounts() {
        int createdCount = 0;
        int existingCount = 0;

        for (SeedAccountSpec spec : DEFAULT_ACCOUNTS) {
            boolean created = Boolean.TRUE.equals(transactionTemplate.execute(status -> seedSingleAccount(spec)));
            if (created) {
                createdCount++;
            } else {
                existingCount++;
            }
        }

        // Chỉ log thống kê tài khoản, tuyệt đối không log mật khẩu (RULE-S04)
        log.info("DevDataSeeder hoàn tất kiểm tra 5 tài khoản mẫu local/dev (tạo mới: {}, đã tồn tại: {})",
                createdCount, existingCount);
    }

    private boolean seedSingleAccount(SeedAccountSpec spec) {
        validatePresets(spec);

        if (!roleRepository.existsById(spec.role().name())) {
            throw new IllegalStateException("Thiếu vai trò RBAC trong bảng roles: " + spec.role().name());
        }

        Optional<UserEntity> existingOpt = userRepository.findByUsernameIgnoreCase(spec.username())
                .or(() -> userRepository.findByEmailIgnoreCase(spec.email()));
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        if (existingOpt.isPresent()) {
            UserEntity existing = existingOpt.get();
            if (!profileRepository.existsById(existing.getId())) {
                profileRepository.save(buildProfile(existing, spec, now));
                evictUserProfileCache(existing.getUsername());
            }
            if (userRoleRepository.findRoleCodesByUserId(existing.getId()).isEmpty()) {
                userRoleRepository.save(new UserRoleEntity(existing.getId(), spec.role().name(), null, now));
                rbacPermissionService.evictUserAuthState(existing.getId());
            }
            return false;
        }

        // Đặt created_at lùi 7 ngày để tài khoản mẫu dev không vướng ngưỡng Rate Limit tài khoản mới < 24h khi demo
        OffsetDateTime seededCreatedAt = now.minusDays(7);
        UUID userId = UUID.randomUUID();
        UserEntity user = new UserEntity(
                userId,
                spec.username(),
                spec.email(),
                passwordEncoder.encode(spec.rawPassword()),
                seededCreatedAt
        );
        UserEntity savedUser = userRepository.save(user);
        profileRepository.save(buildProfile(savedUser, spec, now));
        userRoleRepository.save(new UserRoleEntity(userId, spec.role().name(), null, now));
        rbacPermissionService.evictUserAuthState(userId);
        return true;
    }

    private ProfileEntity buildProfile(UserEntity user, SeedAccountSpec spec, OffsetDateTime updatedAt) {
        ProfileEntity profile = new ProfileEntity(user, spec.displayName(), updatedAt);
        profile.setBio(spec.bio());
        profile.setAvatarUrl(spec.avatarUrl());
        profile.setCoverUrl(spec.coverUrl());
        profile.setGradeLevel(spec.gradeLevel() != null ? spec.gradeLevel().name() : null);
        profile.setGender(spec.gender() != null ? spec.gender().name() : null);
        profile.setInterests(spec.interests());
        return profile;
    }

    private void evictUserProfileCache(String username) {
        if (username == null || username.isBlank()) {
            return;
        }
        Cache profileCache = cacheManager.getCache(CacheConfig.CACHE_USER_PROFILES);
        if (profileCache != null) {
            profileCache.evict(username.toLowerCase(Locale.ROOT));
        }
    }

    private void validatePresets(SeedAccountSpec spec) {
        if (spec.avatarUrl() != null && !ProfilePresets.isValidAvatar(spec.avatarUrl())) {
            throw new IllegalStateException("Avatar preset không hợp lệ cho tài khoản mẫu: " + spec.username());
        }
        if (spec.coverUrl() != null && !ProfilePresets.isValidCover(spec.coverUrl())) {
            throw new IllegalStateException("Cover preset không hợp lệ cho tài khoản mẫu: " + spec.username());
        }
        for (String interest : spec.interests()) {
            if (!ProfilePresets.isValidInterest(interest)) {
                throw new IllegalStateException("Interest preset không hợp lệ cho tài khoản mẫu: " + spec.username());
            }
        }
    }
}
