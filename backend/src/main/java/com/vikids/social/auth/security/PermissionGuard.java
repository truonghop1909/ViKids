package com.vikids.social.auth.security;

import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.auth.service.RbacPermissionService;
import com.vikids.social.common.enums.Role;
import com.vikids.social.common.enums.UserStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.Set;

// Kiểm tra RBAC fail-closed (401 -> 403 thiếu cặp function_code:command_code trong permissions - RULE-S01)
@Component("permissionGuard")
public class PermissionGuard {

    private final RbacPermissionService rbacPermissionService;

    public PermissionGuard(RbacPermissionService rbacPermissionService) {
        this.rbacPermissionService = rbacPermissionService;
    }

    public boolean hasPermission(String functionCode, String commandCode) {
        AuthenticatedUser principal = currentUserOrNull();
        if (principal == null || principal.roleCode() == null) {
            return false;
        }
        if (!UserStatus.ACTIVE.name().equals(principal.status())) {
            return false;
        }
        Set<String> permissions = rbacPermissionService.getPermissionsForRole(principal.roleCode());
        return permissions.contains(functionCode + ":" + commandCode);
    }

    public boolean hasRole(String roleCode) {
        AuthenticatedUser principal = currentUserOrNull();
        return principal != null
                && UserStatus.ACTIVE.name().equals(principal.status())
                && roleCode.equals(principal.roleCode());
    }

    // Kiểm tra chặt cả vai trò hiệu lực lẫn quyền (function_code, command_code) để chống kế thừa RBAC (RULE-S01)
    public boolean hasRoleAndPermission(String roleCode, String functionCode, String commandCode) {
        return hasRole(roleCode) && hasPermission(functionCode, commandCode);
    }

    // Dành cho endpoint đọc công khai Guest/USER: Guest được phép, đã đăng nhập phải đúng vai trò & quyền (MOD/ADMIN -> 403)
    public boolean isGuestOrHasRoleAndPermission(String roleCode, String functionCode, String commandCode) {
        AuthenticatedUser principal = currentUserOrNull();
        if (principal == null) {
            return true;
        }
        return hasRoleAndPermission(roleCode, functionCode, commandCode);
    }

    // Dành cho GET /api/v1/media/{mediaId}: cho Guest, USER (MEDIA:READ) hoặc MODERATOR (MEDIA_EVIDENCE:READ); ADMIN -> 403
    public boolean isGuestOrCanReadMedia() {
        AuthenticatedUser principal = currentUserOrNull();
        if (principal == null) {
            return true;
        }
        return hasRoleAndPermission(Role.USER.name(), "MEDIA", "READ")
                || hasRoleAndPermission(Role.MODERATOR.name(), "MEDIA_EVIDENCE", "READ");
    }

    public static AuthenticatedUser currentUserOrNull() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return null;
        }
        Object principal = auth.getPrincipal();
        if (principal instanceof AuthenticatedUser user) {
            return user;
        }
        return null;
    }
}
