package com.vikids.social.auth.controller;

import com.vikids.social.auth.dto.AuthDtos.AuthResponse;
import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.auth.dto.AuthDtos.ChangePasswordRequest;
import com.vikids.social.auth.dto.AuthDtos.LoginRequest;
import com.vikids.social.auth.dto.AuthDtos.MeResponse;
import com.vikids.social.auth.dto.AuthDtos.MessageResponse;
import com.vikids.social.auth.dto.AuthDtos.RegisterRequest;
import com.vikids.social.auth.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Auth", description = "Đăng ký, đăng nhập, đổi mật khẩu và quản lý phiên JWT")
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @Operation(summary = "Đăng ký tài khoản USER mới")
    @SecurityRequirements
    @PostMapping("/register")
    public ResponseEntity<AuthResponse> register(
            @Valid @RequestBody RegisterRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(authService.register(request));
    }

    @Operation(summary = "Đăng nhập và nhận JWT accessToken")
    @SecurityRequirements
    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest httpRequest) {
        String clientIp = httpRequest.getRemoteAddr();
        return ResponseEntity.ok(authService.login(request, clientIp));
    }

    @Operation(summary = "Đăng xuất và đưa JWT hiện tại vào blacklist")
    @PostMapping("/logout")
    @PreAuthorize("@permissionGuard.hasPermission('AUTH', 'LOGOUT')")
    public ResponseEntity<MessageResponse> logout(@AuthenticationPrincipal AuthenticatedUser currentUser) {
        authService.logout(currentUser);
        return ResponseEntity.ok(new MessageResponse("Đăng xuất thành công"));
    }

    @Operation(summary = "Đổi mật khẩu và thu hồi toàn bộ JWT cũ")
    @PatchMapping("/password")
    @PreAuthorize("@permissionGuard.hasPermission('AUTH', 'UPDATE')")
    public ResponseEntity<MessageResponse> changePassword(
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            @Valid @RequestBody ChangePasswordRequest request) {
        authService.changePassword(currentUser, request);
        return ResponseEntity.ok(new MessageResponse("Đổi mật khẩu thành công. Vui lòng đăng nhập lại."));
    }

    @Operation(summary = "Lấy thông tin tài khoản và danh sách quyền hiện tại")
    @GetMapping("/me")
    @PreAuthorize("@permissionGuard.hasPermission('AUTH', 'READ')")
    public ResponseEntity<MeResponse> me(@AuthenticationPrincipal AuthenticatedUser currentUser) {
        return ResponseEntity.ok(authService.getMe(currentUser));
    }
}
