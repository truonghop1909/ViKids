package com.vikids.social.group.repository;

import com.vikids.social.group.entity.GroupEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface GroupRepository extends JpaRepository<GroupEntity, UUID> {

    // Khóa hàng nhóm cộng đồng khi cập nhật thông tin/privacy, duyệt/mời/gỡ hoặc rời nhóm (chống race condition)
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT g FROM GroupEntity g WHERE g.id = :groupId")
    Optional<GroupEntity> findByIdForUpdate(@Param("groupId") UUID groupId);

    // Khám phá nhóm đang ACTIVE khi không có từ khóa q (ẩn hoàn toàn SUSPENDED / ARCHIVED - RULE-S02)
    @Query(
            value = """
                    SELECT g.*
                    FROM groups g
                    WHERE g.status = 'ACTIVE'
                    ORDER BY g.created_at DESC, g.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM groups g
                    WHERE g.status = 'ACTIVE'
                    """,
            nativeQuery = true
    )
    Page<GroupEntity> findActiveGroups(Pageable pageable);

    // Tìm kiếm nhóm đang ACTIVE theo tên q — tách nhánh riêng để Planner dùng GIN idx_groups_name_trgm (RULE-P01)
    @Query(
            value = """
                    SELECT g.*
                    FROM groups g
                    WHERE g.status = 'ACTIVE'
                      AND g.name ILIKE :pattern
                    ORDER BY g.created_at DESC, g.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM groups g
                    WHERE g.status = 'ACTIVE'
                      AND g.name ILIKE :pattern
                    """,
            nativeQuery = true
    )
    Page<GroupEntity> searchActiveGroupsByName(@Param("pattern") String pattern, Pageable pageable);

    // Danh sách nhóm đang ACTIVE mà người dùng đã là thành viên APPROVED (khai thác idx_group_members_user_status)
    @Query(
            value = """
                    SELECT g.*
                    FROM groups g
                    JOIN group_members gm ON gm.group_id = g.id
                    WHERE g.status = 'ACTIVE'
                      AND gm.user_id = :userId
                      AND gm.status = 'APPROVED'
                    ORDER BY gm.joined_at DESC, g.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM groups g
                    JOIN group_members gm ON gm.group_id = g.id
                    WHERE g.status = 'ACTIVE'
                      AND gm.user_id = :userId
                      AND gm.status = 'APPROVED'
                    """,
            nativeQuery = true
    )
    Page<GroupEntity> findJoinedActiveGroups(@Param("userId") UUID userId, Pageable pageable);

    // Tìm kiếm trong nhóm đang ACTIVE đã tham gia theo tên q (dùng GIN idx_groups_name_trgm + idx_group_members_user_status)
    @Query(
            value = """
                    SELECT g.*
                    FROM groups g
                    JOIN group_members gm ON gm.group_id = g.id
                    WHERE g.status = 'ACTIVE'
                      AND gm.user_id = :userId
                      AND gm.status = 'APPROVED'
                      AND g.name ILIKE :pattern
                    ORDER BY gm.joined_at DESC, g.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM groups g
                    JOIN group_members gm ON gm.group_id = g.id
                    WHERE g.status = 'ACTIVE'
                      AND gm.user_id = :userId
                      AND gm.status = 'APPROVED'
                      AND g.name ILIKE :pattern
                    """,
            nativeQuery = true
    )
    Page<GroupEntity> searchJoinedActiveGroupsByName(
            @Param("userId") UUID userId,
            @Param("pattern") String pattern,
            Pageable pageable
    );
}
