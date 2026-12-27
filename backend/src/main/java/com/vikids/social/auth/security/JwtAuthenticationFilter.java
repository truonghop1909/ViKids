package com.vikids.social.auth.security;

import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.auth.security.JwtTokenProvider.ParsedToken;
import com.vikids.social.auth.service.RbacPermissionService;
import com.vikids.social.auth.service.RbacPermissionService.UserAuthSnapshot;
import com.vikids.social.auth.service.TokenBlacklistService;
import com.vikids.social.common.enums.UserStatus;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

// Xác thực JWT Bearer, kiểm tra blacklist & trạng thái ACTIVE từ Cache để vô hiệu hóa tức thì khi bị SUSPENDED (RULE-S01/S04)
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtTokenProvider jwtTokenProvider;
    private final TokenBlacklistService tokenBlacklistService;
    private final RbacPermissionService rbacPermissionService;

    public JwtAuthenticationFilter(
            JwtTokenProvider jwtTokenProvider,
            TokenBlacklistService tokenBlacklistService,
            RbacPermissionService rbacPermissionService
    ) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.tokenBlacklistService = tokenBlacklistService;
        this.rbacPermissionService = rbacPermissionService;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            filterChain.doFilter(request, response);
            return;
        }

        String rawToken = header.substring(BEARER_PREFIX.length()).trim();
        ParsedToken parsed = jwtTokenProvider.parseAndValidate(rawToken);
        if (parsed == null
                || tokenBlacklistService.isTokenBlacklisted(parsed.jti())
                || tokenBlacklistService.isUserTokenRevoked(parsed.userId(), parsed.issuedAt())) {
            SecurityContextHolder.clearContext();
            filterChain.doFilter(request, response);
            return;
        }

        UserAuthSnapshot snapshot = rbacPermissionService.getUserAuthSnapshot(parsed.userId());
        if (snapshot == null
                || !UserStatus.ACTIVE.name().equals(snapshot.status())
                || snapshot.roleCode() == null) {
            SecurityContextHolder.clearContext();
            filterChain.doFilter(request, response);
            return;
        }

        // Nạp quyền từ bảng permissions (cached) làm GrantedAuthority song song với PermissionGuard
        Set<String> permissionKeys = rbacPermissionService.getPermissionsForRole(snapshot.roleCode());
        List<SimpleGrantedAuthority> authorities = new ArrayList<>(permissionKeys.size() + 1);
        authorities.add(new SimpleGrantedAuthority("ROLE_" + snapshot.roleCode()));
        for (String permKey : permissionKeys) {
            authorities.add(new SimpleGrantedAuthority("PERM_" + permKey));
        }

        AuthenticatedUser principal = new AuthenticatedUser(
                snapshot.userId(),
                snapshot.username(),
                snapshot.roleCode(),
                snapshot.status(),
                snapshot.createdAt(),
                parsed.jti(),
                parsed.expiresAt()
        );

        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(principal, null, authorities);
        authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
        SecurityContextHolder.getContext().setAuthentication(authentication);

        filterChain.doFilter(request, response);
    }
}
