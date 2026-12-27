package com.vikids.social.auth.security;

import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.auth.service.RbacPermissionService;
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
