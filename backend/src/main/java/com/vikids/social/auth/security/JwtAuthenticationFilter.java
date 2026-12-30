package com.vikids.social.auth.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.auth.security.JwtTokenProvider.ParsedToken;
import com.vikids.social.auth.service.RbacPermissionService;
import com.vikids.social.auth.service.RbacPermissionService.UserAuthSnapshot;
import com.vikids.social.auth.service.TokenBlacklistService;
import com.vikids.social.common.GlobalExceptionHandler;
import com.vikids.social.common.enums.UserStatus;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

// Xác thực JWT Bearer, kiểm tra blacklist, trạng thái ACTIVE và đúng 1 vai trò hiệu lực từ Cache (RULE-S01 / RULE-S04)
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtTokenProvider jwtTokenProvider;
    private final TokenBlacklistService tokenBlacklistService;
    private final RbacPermissionService rbacPermissionService;
    private final ObjectMapper objectMapper;

    public JwtAuthenticationFilter(
            JwtTokenProvider jwtTokenProvider,
            TokenBlacklistService tokenBlacklistService,
            RbacPermissionService rbacPermissionService,
            ObjectMapper objectMapper
    ) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.tokenBlacklistService = tokenBlacklistService;
        this.rbacPermissionService = rbacPermissionService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        if (isPublicBootstrapEndpoint(request)) {
            filterChain.doFilter(request, response);
            return;
        }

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
            writeUnauthorized(response, "Phiên đăng nhập không hợp lệ hoặc đã hết hạn");
            return;
        }

        UserAuthSnapshot snapshot = rbacPermissionService.getUserAuthSnapshot(parsed.userId());
        if (snapshot == null) {
            SecurityContextHolder.clearContext();
            writeUnauthorized(response, "Phiên đăng nhập không hợp lệ");
            return;
        }

        // Fail-closed tức thì cho tài khoản SUSPENDED (không hạ cấp thành Guest trên endpoint đọc công khai - RULE-S01)
        if (!UserStatus.ACTIVE.name().equals(snapshot.status())) {
            SecurityContextHolder.clearContext();
            writeUnauthorized(response, "Tài khoản của bạn hiện đang bị tạm khóa");
            return;
        }

        // Fail-closed nếu tài khoản thiếu vai trò, có >1 vai trò trong user_roles hoặc vai trò JWT đã lệch vai trò hiện tại
        if (snapshot.roleCode() == null || !Objects.equals(parsed.roleCode(), snapshot.roleCode())) {
            SecurityContextHolder.clearContext();
            writeUnauthorized(response, "Phiên đăng nhập không còn hợp lệ. Vui lòng đăng nhập lại.");
            return;
        }

        // Nạp vai trò duy nhất và tập quyền từ bảng permissions (cached) làm GrantedAuthority song song với PermissionGuard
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

    private boolean isPublicBootstrapEndpoint(HttpServletRequest request) {
        String method = request.getMethod();
        if (HttpMethod.OPTIONS.matches(method)) {
            return true;
        }
        String uri = request.getRequestURI();
        if (HttpMethod.GET.matches(method)) {
            return "/api/v1/health".equals(uri)
                    || "/actuator/health".equals(uri)
                    || "/api/v1/presets".equals(uri);
        }
        if (HttpMethod.POST.matches(method)) {
            return "/api/v1/auth/login".equals(uri)
                    || "/api/v1/auth/register".equals(uri);
        }
        return false;
    }

    private void writeUnauthorized(HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), GlobalExceptionHandler.errorBody("UNAUTHORIZED", message));
    }
}
