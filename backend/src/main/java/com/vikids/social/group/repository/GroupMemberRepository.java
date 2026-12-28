package com.vikids.social.group.repository;

import com.vikids.social.group.entity.GroupMemberEntity;
import com.vikids.social.group.entity.GroupMemberId;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GroupMemberRepository extends JpaRepository<GroupMemberEntity, GroupMemberId> {

    Optional<GroupMemberEntity> findByIdGroupIdAndIdUserId(UUID groupId, UUID userId);

    boolean existsByIdGroupIdAndIdUserIdAndStatus(UUID groupId, UUID userId, String status);

    List<GroupMemberEntity> findByIdGroupIdInAndIdUserIdAndStatus(
            Collection<UUID> groupIds,
            UUID userId,
            String status
    );
}
