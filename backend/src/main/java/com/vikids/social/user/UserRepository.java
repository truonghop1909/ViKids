package com.vikids.social.user;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<UserEntity, UUID> {

    Optional<UserEntity> findByUsernameIgnoreCase(String username);

    // Khóa hàng users bằng FOR UPDATE khi cập nhật review_status / priority_score (Lớp 3 & Lớp 4 chống spam, quyết định USER)
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM UserEntity u WHERE u.id = :userId")
    Optional<UserEntity> findByIdForUpdate(@Param("userId") UUID userId);

    Optional<UserEntity> findByEmailIgnoreCase(String email);

    boolean existsByUsernameIgnoreCase(String username);

    boolean existsByEmailIgnoreCase(String email);

    @Query("""
            SELECT u FROM UserEntity u
            WHERE LOWER(u.username) = LOWER(:identifier)
               OR LOWER(u.email) = LOWER(:identifier)
            """)
    Optional<UserEntity> findByUsernameOrEmail(@Param("identifier") String identifier);

    interface UserSearchProjection {
        UUID getId();

        String getUsername();

        String getDisplayName();

        String getAvatarUrl();
    }

    interface FriendshipPairProjection {
        UUID getRequesterId();

        String getStatus();
    }

    interface UserMentionProjection {
        UUID getId();

        String getUsername();
    }

    // Batch giải @mention sang userId trong 1 truy vấn duy nhất (chỉ ánh xạ tài khoản ACTIVE mang đúng vai trò USER theo RULE-S01, không JOIN profiles/JSONB - RULE-P01)
    @Query(
            value = """
                    SELECT u.id AS id,
                           u.username AS username
                    FROM users u
                    WHERE LOWER(u.username) IN (:lowerUsernames)
                      AND u.status = 'ACTIVE'
                      AND EXISTS (
                            SELECT 1
                            FROM user_roles ur
                            WHERE ur.user_id = u.id
                              AND ur.role_code = 'USER'
                          )
                      AND NOT EXISTS (
                            SELECT 1
                            FROM user_roles ur_other
                            WHERE ur_other.user_id = u.id
                              AND ur_other.role_code <> 'USER'
                          )
                    """,
            nativeQuery = true
    )
    List<UserMentionProjection> findActiveUserIdsByLowerUsernames(
            @Param("lowerUsernames") Collection<String> lowerUsernames
    );

    // Tìm danh sách USER ACTIVE khi không truyền từ khóa q (tách riêng khỏi nhánh ILIKE để giữ plan tối ưu và tránh tham số NULL)
    @Query(
            value = """
                    SELECT u.id AS id,
                           u.username AS username,
                           p.display_name AS displayName,
                           p.avatar_url AS avatarUrl
                    FROM users u
                    JOIN user_roles ur ON ur.user_id = u.id AND ur.role_code = 'USER'
                    LEFT JOIN profiles p ON p.user_id = u.id
                    WHERE u.status = 'ACTIVE'
                      AND u.id <> :currentUserId
                      AND NOT EXISTS (
                            SELECT 1
                            FROM user_roles ur_other
                            WHERE ur_other.user_id = u.id
                              AND ur_other.role_code <> 'USER'
                          )
                      AND NOT EXISTS (
                            SELECT 1
                            FROM friendships f
                            WHERE f.status = 'BLOCKED'
                              AND f.user_low_id = LEAST(u.id, :currentUserId)
                              AND f.user_high_id = GREATEST(u.id, :currentUserId)
                          )
                    ORDER BY u.username ASC, u.id ASC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM users u
                    JOIN user_roles ur ON ur.user_id = u.id AND ur.role_code = 'USER'
                    WHERE u.status = 'ACTIVE'
                      AND u.id <> :currentUserId
                      AND NOT EXISTS (
                            SELECT 1
                            FROM user_roles ur_other
                            WHERE ur_other.user_id = u.id
                              AND ur_other.role_code <> 'USER'
                          )
                      AND NOT EXISTS (
                            SELECT 1
                            FROM friendships f
                            WHERE f.status = 'BLOCKED'
                              AND f.user_low_id = LEAST(u.id, :currentUserId)
                              AND f.user_high_id = GREATEST(u.id, :currentUserId)
                          )
                    """,
            nativeQuery = true
    )
    Page<UserSearchProjection> searchActiveUsersWithoutQuery(
            @Param("currentUserId") UUID currentUserId,
            Pageable pageable
    );

    // Tách nhánh UNION theo user_id và bỏ COALESCE để PostgreSQL Planner dùng được đồng thời
    // idx_users_username_trgm và idx_profiles_display_name_trgm; chỉ nạp 4 cột tóm tắt (không nạp JSONB interests - RULE-P01)
    @Query(
            value = """
                    WITH matched_users AS (
                        SELECT u2.id AS user_id
                        FROM users u2
                        WHERE u2.username ILIKE :pattern
                        UNION
                        SELECT p2.user_id AS user_id
                        FROM profiles p2
                        WHERE p2.display_name ILIKE :pattern
                    )
                    SELECT u.id AS id,
                           u.username AS username,
                           p.display_name AS displayName,
                           p.avatar_url AS avatarUrl
                    FROM matched_users mu
                    JOIN users u ON u.id = mu.user_id
                    JOIN user_roles ur ON ur.user_id = u.id AND ur.role_code = 'USER'
                    LEFT JOIN profiles p ON p.user_id = u.id
                    WHERE u.status = 'ACTIVE'
                      AND u.id <> :currentUserId
                      AND NOT EXISTS (
                            SELECT 1
                            FROM user_roles ur_other
                            WHERE ur_other.user_id = u.id
                              AND ur_other.role_code <> 'USER'
                          )
                      AND NOT EXISTS (
                            SELECT 1
                            FROM friendships f
                            WHERE f.status = 'BLOCKED'
                              AND f.user_low_id = LEAST(u.id, :currentUserId)
                              AND f.user_high_id = GREATEST(u.id, :currentUserId)
                          )
                    ORDER BY u.username ASC, u.id ASC
                    """,
            countQuery = """
                    WITH matched_users AS (
                        SELECT u2.id AS user_id
                        FROM users u2
                        WHERE u2.username ILIKE :pattern
                        UNION
                        SELECT p2.user_id AS user_id
                        FROM profiles p2
                        WHERE p2.display_name ILIKE :pattern
                    )
                    SELECT COUNT(*)
                    FROM matched_users mu
                    JOIN users u ON u.id = mu.user_id
                    JOIN user_roles ur ON ur.user_id = u.id AND ur.role_code = 'USER'
                    WHERE u.status = 'ACTIVE'
                      AND u.id <> :currentUserId
                      AND NOT EXISTS (
                            SELECT 1
                            FROM user_roles ur_other
                            WHERE ur_other.user_id = u.id
                              AND ur_other.role_code <> 'USER'
                          )
                      AND NOT EXISTS (
                            SELECT 1
                            FROM friendships f
                            WHERE f.status = 'BLOCKED'
                              AND f.user_low_id = LEAST(u.id, :currentUserId)
                              AND f.user_high_id = GREATEST(u.id, :currentUserId)
                          )
                    """,
            nativeQuery = true
    )
    Page<UserSearchProjection> searchActiveUsersByPattern(
            @Param("currentUserId") UUID currentUserId,
            @Param("pattern") String pattern,
            Pageable pageable
    );

    @Query(
            value = """
                    SELECT f.requester_id AS requesterId,
                           f.status AS status
                    FROM friendships f
                    WHERE f.user_low_id = LEAST(CAST(:userA AS uuid), CAST(:userB AS uuid))
                      AND f.user_high_id = GREATEST(CAST(:userA AS uuid), CAST(:userB AS uuid))
                    """,
            nativeQuery = true
    )
    Optional<FriendshipPairProjection> findFriendshipPair(@Param("userA") UUID userA, @Param("userB") UUID userB);
}
