package com.vikids.social.group.entity;

import com.vikids.social.common.enums.GroupMemberStatus;
import com.vikids.social.common.enums.GroupRoleCode;
import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "group_members")
public class GroupMemberEntity {

    @EmbeddedId
    private GroupMemberId id;

    @Column(name = "role_code", nullable = false, length = 16)
    private String roleCode = GroupRoleCode.MEMBER.name();

    @Column(name = "status", nullable = false, length = 16)
    private String status = GroupMemberStatus.APPROVED.name();

    @Column(name = "joined_at", nullable = false)
    private OffsetDateTime joinedAt;

    protected GroupMemberEntity() {}

    public GroupMemberEntity(UUID groupId, UUID userId, String roleCode, String status, OffsetDateTime joinedAt) {
        this.id = new GroupMemberId(groupId, userId);
        this.roleCode = roleCode;
        this.status = status;
        this.joinedAt = joinedAt;
    }

    public GroupMemberId getId() {
        return id;
    }

    public String getRoleCode() {
        return roleCode;
    }

    public void setRoleCode(String roleCode) {
        this.roleCode = roleCode;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public OffsetDateTime getJoinedAt() {
        return joinedAt;
    }

    public void setJoinedAt(OffsetDateTime joinedAt) {
        this.joinedAt = joinedAt;
    }
}
