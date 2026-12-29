package com.vikids.social.friendship;

import com.vikids.social.common.exception.BadRequestException;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

@Embeddable
public class FriendshipId implements Serializable {

    private static final long serialVersionUID = 1L;

    @Column(name = "user_low_id", nullable = false)
    private UUID userLowId;

    @Column(name = "user_high_id", nullable = false)
    private UUID userHighId;

    protected FriendshipId() {}

    private FriendshipId(UUID userLowId, UUID userHighId) {
        this.userLowId = userLowId;
        this.userHighId = userHighId;
    }

    // Chuẩn hóa cặp khóa theo thứ tự chuỗi RFC 4122 (tương đương so sánh unsigned 16-byte của PostgreSQL uuid,
    // khớp 100% ck_friendships_order & LEAST/GREATEST; tránh sai lệch signed long của UUID.compareTo() - RULE-D05)
    public static FriendshipId of(UUID a, UUID b) {
        if (a == null || b == null) {
            throw new BadRequestException("Mã người dùng không hợp lệ");
        }
        if (a.equals(b)) {
            throw new BadRequestException("Không thể thực hiện thao tác kết bạn hoặc chặn với chính mình");
        }
        boolean aIsLower = a.toString().compareTo(b.toString()) < 0;
        return aIsLower ? new FriendshipId(a, b) : new FriendshipId(b, a);
    }

    public UUID getUserLowId() {
        return userLowId;
    }

    public UUID getUserHighId() {
        return userHighId;
    }

    public UUID other(UUID selfId) {
        if (Objects.equals(userLowId, selfId)) {
            return userHighId;
        }
        if (Objects.equals(userHighId, selfId)) {
            return userLowId;
        }
        throw new IllegalArgumentException("selfId không thuộc cặp quan hệ này");
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof FriendshipId that)) return false;
        return Objects.equals(userLowId, that.userLowId)
                && Objects.equals(userHighId, that.userHighId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(userLowId, userHighId);
    }
}
