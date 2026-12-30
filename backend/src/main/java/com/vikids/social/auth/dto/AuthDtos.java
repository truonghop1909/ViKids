package com.vikids.social.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

public final class AuthDtos {

    // Chặn đăng ký username trùng đường dẫn tĩnh của /api/v1/users/{username}
    public static final Set<String> RESERVED_USERNAMES = Set.of("search", "me");

    private AuthDtos() {}

    public static boolean isReservedUsername(String username) {
        return username != null && RESERVED_USERNAMES.contains(username.trim().toLowerCase(Locale.ROOT));
    }

    public record AuthenticatedUser(
            UUID userId,
            String username,
            String roleCode,
            String status,
            OffsetDateTime createdAt,
            String jti,
            Instant tokenExpiresAt
    ) {}

    public record RegisterRequest(
            @NotBlank(message = "Tên đăng nhập không được để trống")
            @Size(min = 3, max = 30, message = "Tên đăng nhập phải từ 3 đến 30 ký tự")
            @Pattern(regexp = "^[a-zA-Z0-9_.-]+$", message = "Tên đăng nhập chỉ được chứa chữ cái, chữ số và ký tự _, ., -")
            String username,

            @NotBlank(message = "Email không được để trống")
            @Email(message = "Email không đúng định dạng")
            @Size(max = 254, message = "Email quá dài")
            String email,

            @NotBlank(message = "Mật khẩu không được để trống")
            @Size(min = 8, max = 100, message = "Mật khẩu phải từ 8 đến 100 ký tự")
            String password,

            @NotBlank(message = "Tên hiển thị không được để trống")
            @Size(min = 1, max = 100, message = "Tên hiển thị phải từ 1 đến 100 ký tự")
            String displayName
    ) {}

    public record LoginRequest(
            @NotBlank(message = "Vui lòng nhập tên đăng nhập hoặc email")
            @Size(max = 254, message = "Thông tin đăng nhập không hợp lệ")
            String usernameOrEmail,

            @NotBlank(message = "Mật khẩu không được để trống")
            @Size(max = 100, message = "Mật khẩu không hợp lệ")
            String password
    ) {}

    public record ChangePasswordRequest(
            @NotBlank(message = "Mật khẩu hiện tại không được để trống")
            @Size(max = 100)
            String currentPassword,

            @NotBlank(message = "Mật khẩu mới không được để trống")
            @Size(min = 8, max = 100, message = "Mật khẩu mới phải từ 8 đến 100 ký tự")
            String newPassword
    ) {}

    public record AuthUserSummary(
            UUID id,
            String username,
            String email,
            String displayName,
            String avatarUrl,
            String role,
            String status
    ) {}

    public record AuthResponse(
            String accessToken,
            String tokenType,
            long expiresInSeconds,
            AuthUserSummary user
    ) {}

    public record MeResponse(
            UUID id,
            String username,
            String email,
            String displayName,
            String bio,
            String avatarUrl,
            String coverUrl,
            String gradeLevel,
            String gender,
            List<String> interests,
            String role,
            String status
    ) {}

    public record MessageResponse(String message) {}
}
