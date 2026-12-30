package com.vikids.social.group.repository;

import com.vikids.social.group.entity.GroupMemberEntity;
import com.vikids.social.group.entity.GroupMemberId;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GroupMemberRepository extends JpaRepository<GroupMemberEntity, GroupMemberId> {

    interface GroupMemberCountProjection {
        UUID getGroupId();

        long getMemberCount();
    }

    // DTO Projection chống N+1: chỉ nạp 4 cột tóm tắt user (id, username, display_name, avatar_url)
    // kèm role_code, status, joined_at; tuyệt đối không nạp profiles.interests JSONB, bio hay cover_url (RULE-P01)
    interface GroupMemberProjection {
        UUID getUserId();

        String getUsername();

        String getDisplayName();

        String getAvatarUrl();

        String getRoleCode();

        String getStatus();

        Instant getJoinedAt();
    }

    Optional<GroupMemberEntity> findByIdGroupIdAndIdUserId(UUID groupId, UUID userId);

    boolean existsByIdGroupIdAndIdUserIdAndStatus(UUID groupId, UUID userId, String status);

    // Đếm số thành viên APPROVED đang có users.status = 'ACTIVE' cho 1 nhóm (khớp 100% với GET /groups/{id}/members)
    @Query(
            value = """
                    SELECT COUNT(*)
                    FROM group_members gm
                    JOIN users u ON u.id = gm.user_id
                    WHERE gm.group_id = :groupId
                      AND gm.status = 'APPROVED'
                      AND u.status = 'ACTIVE'
                    """,
            nativeQuery = true
    )
    long countActiveApprovedMembersByGroupId(@Param("groupId") UUID groupId);

    List<GroupMemberEntity> findByIdGroupIdInAndIdUserIdAndStatus(
            Collection<UUID> groupIds,
            UUID userId,
            String status
    );

    // Batch nạp trạng thái thành viên (APPROVED hoặc PENDING) của 1 user trên nhiều nhóm (chống N+1 - RULE-P01)
    List<GroupMemberEntity> findByIdGroupIdInAndIdUserId(Collection<UUID> groupIds, UUID userId);

    // Batch kiểm tra các thành viên đã tồn tại khi mời tối đa 50 bạn bè vào nhóm (chống N+1)
    List<GroupMemberEntity> findByIdGroupIdAndIdUserIdIn(UUID groupId, Collection<UUID> userIds);

    // Batch đếm số thành viên APPROVED đang ACTIVE cho danh sách nhóm trong 1 truy vấn (chống N+1 - RULE-P01, khớp GET /groups/{id}/members)
    @Query(
            value = """
                    SELECT gm.group_id AS groupId,
                           COUNT(*) AS memberCount
                    FROM group_members gm
                    JOIN users u ON u.id = gm.user_id
                    WHERE gm.group_id IN (:groupIds)
                      AND gm.status = 'APPROVED'
                      AND u.status = 'ACTIVE'
                    GROUP BY gm.group_id
                    """,
            nativeQuery = true
    )
    List<GroupMemberCountProjection> countApprovedMembersByGroupIds(@Param("groupIds") Collection<UUID> groupIds);

    // O(1) — Tìm đúng 1 thành viên APPROVED đang ACTIVE tham gia sớm nhất (ORDER BY joined_at ASC, user_id ASC LIMIT 1 FOR UPDATE)
    // để kiểm tra lưu trữ ARCHIVED hoặc bàn giao OWNER khi rời nhóm không giới hạn thành viên (docs/02 Mục 4.4)
    @Query(
            value = """
                    SELECT gm.*
                    FROM group_members gm
                    JOIN users u ON u.id = gm.user_id
                    WHERE gm.group_id = :groupId
                      AND gm.status = 'APPROVED'
                      AND u.status = 'ACTIVE'
                    ORDER BY gm.joined_at ASC, gm.user_id ASC
                    LIMIT 1
                    FOR UPDATE
                    """,
            nativeQuery = true
    )
    Optional<GroupMemberEntity> findEarliestActiveApprovedMemberForUpdate(@Param("groupId") UUID groupId);

    // O(1) — Kiểm tra nhanh nhóm còn ít nhất 1 chủ nhóm (OWNER) APPROVED đang ACTIVE hay không
    @Query(
            value = """
                    SELECT EXISTS (
                        SELECT 1
                        FROM group_members gm
                        JOIN users u ON u.id = gm.user_id
                        WHERE gm.group_id = :groupId
                          AND gm.status = 'APPROVED'
                          AND gm.role_code = 'OWNER'
                          AND u.status = 'ACTIVE'
                    )
                    """,
            nativeQuery = true
    )
    boolean existsActiveApprovedOwner(@Param("groupId") UUID groupId);

    // Tự động duyệt toàn bộ đơn PENDING của tài khoản đang ACTIVE khi đổi nhóm từ PRIVATE sang PUBLIC (docs/02 Mục 4.4)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
            value = """
                    UPDATE group_members
                    SET status = 'APPROVED',
                        joined_at = :now
                    WHERE group_id = :groupId
                      AND status = 'PENDING'
                      AND EXISTS (
                          SELECT 1
                          FROM users u
                          WHERE u.id = group_members.user_id
                            AND u.status = 'ACTIVE'
                      )
                    """,
            nativeQuery = true
    )
    int approveAllPendingByGroupId(@Param("groupId") UUID groupId, @Param("now") OffsetDateTime now);

    // Xóa sạch các đơn PENDING còn sót khi thành viên APPROVED cuối cùng rời nhóm và nhóm chuyển ARCHIVED
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
            value = """
                    DELETE FROM group_members
                    WHERE group_id = :groupId
                      AND status = 'PENDING'
                    """,
            nativeQuery = true
    )
    int deleteAllPendingByGroupId(@Param("groupId") UUID groupId);

    // Phân trang danh sách thành viên nhóm khi không có từ khóa q (khai thác idx_group_members_group_status)
    @Query(
            value = """
                    SELECT u.id AS userId,
                           u.username AS username,
                           p.display_name AS displayName,
                           p.avatar_url AS avatarUrl,
                           gm.role_code AS roleCode,
                           gm.status AS status,
                           gm.joined_at AS joinedAt
                    FROM group_members gm
                    JOIN users u ON u.id = gm.user_id
                    LEFT JOIN profiles p ON p.user_id = u.id
                    WHERE gm.group_id = :groupId
                      AND gm.status = :status
                      AND u.status = 'ACTIVE'
                    ORDER BY CASE WHEN gm.role_code = 'OWNER' THEN 0 ELSE 1 END ASC,
                             gm.joined_at DESC,
                             u.id ASC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM group_members gm
                    JOIN users u ON u.id = gm.user_id
                    WHERE gm.group_id = :groupId
                      AND gm.status = :status
                      AND u.status = 'ACTIVE'
                    """,
            nativeQuery = true
    )
    Page<GroupMemberProjection> findMembersByStatusWithoutQuery(
            @Param("groupId") UUID groupId,
            @Param("status") String status,
            Pageable pageable
    );

    // Tìm kiếm thành viên nhóm theo từ khóa q bằng CTE UNION tách biệt (không dùng COALESCE) để PostgreSQL
    // khai thác đồng thời 2 GIN index pg_trgm: idx_users_username_trgm & idx_profiles_display_name_trgm (RULE-P01)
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
                    SELECT u.id AS userId,
                           u.username AS username,
                           p.display_name AS displayName,
                           p.avatar_url AS avatarUrl,
                           gm.role_code AS roleCode,
                           gm.status AS status,
                           gm.joined_at AS joinedAt
                    FROM group_members gm
                    JOIN matched_users mu ON mu.user_id = gm.user_id
                    JOIN users u ON u.id = gm.user_id
                    LEFT JOIN profiles p ON p.user_id = u.id
                    WHERE gm.group_id = :groupId
                      AND gm.status = :status
                      AND u.status = 'ACTIVE'
                    ORDER BY CASE WHEN gm.role_code = 'OWNER' THEN 0 ELSE 1 END ASC,
                             gm.joined_at DESC,
                             u.id ASC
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
                    FROM group_members gm
                    JOIN matched_users mu ON mu.user_id = gm.user_id
                    JOIN users u ON u.id = gm.user_id
                    WHERE gm.group_id = :groupId
                      AND gm.status = :status
                      AND u.status = 'ACTIVE'
                    """,
            nativeQuery = true
    )
    Page<GroupMemberProjection> searchMembersByStatusAndPattern(
            @Param("groupId") UUID groupId,
            @Param("status") String status,
            @Param("pattern") String pattern,
            Pageable pageable
    );
}
