package com.vikids.social.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikids.social.auth.security.JwtAuthenticationFilter;
import com.vikids.social.common.GlobalExceptionHandler;
import com.vikids.social.common.enums.Role;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

        private final JwtAuthenticationFilter jwtAuthenticationFilter;
        private final RateLimitFilter rateLimitFilter;
        private final ObjectMapper objectMapper;
        private final Environment environment;

        public SecurityConfig(
                        JwtAuthenticationFilter jwtAuthenticationFilter,
                        RateLimitFilter rateLimitFilter,
                        ObjectMapper objectMapper,
                        Environment environment) {
                this.jwtAuthenticationFilter = jwtAuthenticationFilter;
                this.rateLimitFilter = rateLimitFilter;
                this.objectMapper = objectMapper;
                this.environment = environment;
        }

        @Bean
        public PasswordEncoder passwordEncoder() {
                return new BCryptPasswordEncoder(10);
        }

        // Chặn Servlet container tự đăng ký lại 2 filter đã gắn trong
        // SecurityFilterChain để bảo toàn đúng thứ tự JWT -> Authorization -> RateLimit
        @Bean
        public FilterRegistrationBean<JwtAuthenticationFilter> disableJwtFilterAutoRegistration(
                        JwtAuthenticationFilter filter) {
                FilterRegistrationBean<JwtAuthenticationFilter> reg = new FilterRegistrationBean<>(filter);
                reg.setEnabled(false);
                return reg;
        }

        @Bean
        public FilterRegistrationBean<RateLimitFilter> disableRateLimitFilterAutoRegistration(RateLimitFilter filter) {
                FilterRegistrationBean<RateLimitFilter> reg = new FilterRegistrationBean<>(filter);
                reg.setEnabled(false);
                return reg;
        }

        @Bean
        public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
                boolean isDevPreviewProfile = environment.acceptsProfiles(Profiles.of("local", "dev"));

                http
                                .csrf(AbstractHttpConfigurer::disable)
                                .cors(Customizer.withDefaults())
                                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                                // Gắn Security Headers cơ bản theo RULE-S04
                                .headers(headers -> headers
                                                .frameOptions(frame -> frame.deny())
                                                .referrerPolicy(referrer -> referrer
                                                                .policy(ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                                                .contentTypeOptions(Customizer.withDefaults()))
                                .exceptionHandling(ex -> ex
                                                .authenticationEntryPoint((request, response,
                                                                authException) -> writeError(response,
                                                                                HttpStatus.UNAUTHORIZED, "UNAUTHORIZED",
                                                                                "Bạn cần đăng nhập để thực hiện thao tác này"))
                                                .accessDeniedHandler((request, response,
                                                                accessDeniedException) -> writeError(response,
                                                                                HttpStatus.FORBIDDEN, "FORBIDDEN",
                                                                                "Bạn không có quyền thực hiện thao tác này")))
                                .authorizeHttpRequests(auth -> {
                                        // 1. Public hệ thống & xác thực đầu vào
                                        auth.requestMatchers(HttpMethod.OPTIONS, "/**").permitAll();
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/health", "/actuator/health",
                                                        "/api/v1/presets").permitAll();
                                        auth.requestMatchers(HttpMethod.POST, "/api/v1/auth/register",
                                                        "/api/v1/auth/login").permitAll();

                                        // 2. Cụm Xác thực phiên dùng chung (USER / MODERATOR / ADMIN) & SSE Realtime
                                        auth.requestMatchers(HttpMethod.POST, "/api/v1/auth/logout")
                                                        .hasAuthority("PERM_AUTH:LOGOUT");
                                        auth.requestMatchers(HttpMethod.PATCH, "/api/v1/auth/password")
                                                        .hasAuthority("PERM_AUTH:UPDATE");
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/auth/me")
                                                        .hasAuthority("PERM_AUTH:READ");
                                        auth.requestMatchers(HttpMethod.POST, "/api/v1/events/ticket")
                                                        .hasAuthority("PERM_AUTH:READ");
                                        // EventSource không gửi được Authorization header; xác thực one-time ticket
                                        // fail-closed tại SseController (RULE-S04)
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/events/stream").permitAll();

                                        // 3. Ngoại lệ Dev Preview & Swagger UI chỉ mở khi chạy profile local/dev
                                        if (isDevPreviewProfile) {
                                                auth.requestMatchers(HttpMethod.POST, "/api/v1/moderation/preview")
                                                                .permitAll();
                                                auth.requestMatchers(HttpMethod.GET,
                                                                "/v3/api-docs",
                                                                "/v3/api-docs/**",
                                                                "/swagger-ui/**",
                                                                "/swagger-ui.html").permitAll();
                                        }

                                        // 4. Cụm Kiểm duyệt 24/7 — Độc quyền MODERATOR (Strict Role Separation, ADMIN &
                                        // USER -> 403, RULE-S01)
                                        auth.requestMatchers(HttpMethod.PATCH, "/api/v1/moderation/me/duty")
                                                        .access(requireRoleAndPermission(Role.MODERATOR,
                                                                        "MODERATION_DUTY:UPDATE"));
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/moderation/queue",
                                                        "/api/v1/moderation/queue/stats")
                                                        .access(requireRoleAndPermission(Role.MODERATOR,
                                                                        "MODERATION_QUEUE:READ"));
                                        auth.requestMatchers(HttpMethod.POST, "/api/v1/moderation/queue/next")
                                                        .access(requireRoleAndPermission(Role.MODERATOR,
                                                                        "MODERATION_QUEUE:CLAIM"));
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/moderation/appeals")
                                                        .access(requireRoleAndPermission(Role.MODERATOR,
                                                                        "MODERATION_APPEAL:READ"));
                                        auth.requestMatchers(HttpMethod.POST,
                                                        "/api/v1/moderation/appeals/{appealId}/resolve")
                                                        .access(requireRoleAndPermission(Role.MODERATOR,
                                                                        "MODERATION_APPEAL:RESOLVE"));
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/moderation/audit-logs")
                                                        .access(requireRoleAndPermission(Role.MODERATOR,
                                                                        "MODERATION_AUDIT:READ"));
                                        auth.requestMatchers(HttpMethod.POST,
                                                        "/api/v1/moderation/{entityType}/{entityId}/claim")
                                                        .access(requireRoleAndPermission(Role.MODERATOR,
                                                                        "MODERATION_QUEUE:CLAIM"));
                                        auth.requestMatchers(HttpMethod.DELETE,
                                                        "/api/v1/moderation/{entityType}/{entityId}/claim")
                                                        .access(requireRoleAndPermission(Role.MODERATOR,
                                                                        "MODERATION_QUEUE:CLAIM"));
                                        auth.requestMatchers(HttpMethod.POST,
                                                        "/api/v1/moderation/{entityType}/{entityId}/decision")
                                                        .access(requireRoleAndPermission(Role.MODERATOR,
                                                                        "MODERATION_DECISION:CREATE"));
                                        auth.requestMatchers(HttpMethod.GET,
                                                        "/api/v1/moderation/{entityType}/{entityId}")
                                                        .access(requireRoleAndPermission(Role.MODERATOR,
                                                                        "MODERATION_QUEUE:READ"));
                                        auth.requestMatchers("/api/v1/moderation/**").hasRole(Role.MODERATOR.name());

                                        // 5. Cụm Quản trị Hệ thống & Actuator Metrics — Độc quyền ADMIN (USER &
                                        // MODERATOR -> 403, RULE-S01)
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/admin/users")
                                                        .access(requireRoleAndPermission(Role.ADMIN,
                                                                        "ADMIN_USER:READ"));
                                        auth.requestMatchers(HttpMethod.POST, "/api/v1/admin/users")
                                                        .access(requireRoleAndPermission(Role.ADMIN,
                                                                        "ADMIN_USER:CREATE"));
                                        auth.requestMatchers(HttpMethod.PATCH, "/api/v1/admin/users/{userId}/role")
                                                        .access(requireRoleAndPermission(Role.ADMIN,
                                                                        "ADMIN_ROLE:UPDATE"));
                                        auth.requestMatchers(HttpMethod.PATCH, "/api/v1/admin/users/{userId}/status",
                                                        "/api/v1/admin/users/{userId}/duty")
                                                        .access(requireRoleAndPermission(Role.ADMIN,
                                                                        "ADMIN_USER:UPDATE"));
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/admin/roles")
                                                        .access(requireRoleAndPermission(Role.ADMIN,
                                                                        "ADMIN_ROLE:READ"));
                                        auth.requestMatchers(HttpMethod.GET,
                                                        "/api/v1/admin/roles/{roleCode}/permissions")
                                                        .access(requireRoleAndPermission(Role.ADMIN,
                                                                        "ADMIN_PERMISSION:READ"));
                                        auth.requestMatchers(HttpMethod.POST,
                                                        "/api/v1/admin/roles/{roleCode}/permissions")
                                                        .access(requireRoleAndPermission(Role.ADMIN,
                                                                        "ADMIN_PERMISSION:CREATE"));
                                        auth.requestMatchers(HttpMethod.DELETE,
                                                        "/api/v1/admin/roles/{roleCode}/permissions/{functionCode}/{commandCode}")
                                                        .access(requireRoleAndPermission(Role.ADMIN,
                                                                        "ADMIN_PERMISSION:DELETE"));
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/admin/groups")
                                                        .access(requireRoleAndPermission(Role.ADMIN,
                                                                        "ADMIN_GROUP:READ"));
                                        auth.requestMatchers(HttpMethod.PATCH, "/api/v1/admin/groups/{groupId}/status")
                                                        .access(requireRoleAndPermission(Role.ADMIN,
                                                                        "ADMIN_GROUP:UPDATE"));
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/admin/system/stats")
                                                        .access(requireRoleAndPermission(Role.ADMIN,
                                                                        "ADMIN_SYSTEM:READ"));
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/admin/policies")
                                                        .access(requireRoleAndPermission(Role.ADMIN,
                                                                        "ADMIN_POLICY:READ"));
                                        auth.requestMatchers(HttpMethod.PATCH, "/api/v1/admin/policies/active")
                                                        .access(requireRoleAndPermission(Role.ADMIN,
                                                                        "ADMIN_POLICY:UPDATE"));
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/admin/audit-logs")
                                                        .access(requireRoleAndPermission(Role.ADMIN,
                                                                        "ADMIN_AUDIT:READ"));
                                        auth.requestMatchers("/api/v1/admin/**").hasRole(Role.ADMIN.name());
                                        auth.requestMatchers("/actuator/metrics", "/actuator/metrics/**")
                                                        .access(requireRoleAndPermission(Role.ADMIN,
                                                                        "ADMIN_SYSTEM:READ"));

                                        // 6. Cụm Mạng xã hội — Độc quyền USER (một số endpoint đọc mở cho Guest theo
                                        // docs/04; MODERATOR & ADMIN luôn -> 403)
                                        // 6.1. Hồ sơ & tìm kiếm người dùng (đặt /users/search trước wildcard
                                        // /users/{username})
                                        auth.requestMatchers(HttpMethod.PATCH, "/api/v1/users/me")
                                                        .access(requireRoleAndPermission(Role.USER, "PROFILE:UPDATE"));
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/users/search")
                                                        .access(requireRoleAndPermission(Role.USER, "PROFILE:READ"));
                                        auth.requestMatchers(HttpMethod.POST, "/api/v1/users/{targetUserId}/block")
                                                        .access(requireRoleAndPermission(Role.USER, "FRIEND:UPDATE"));
                                        auth.requestMatchers(HttpMethod.DELETE, "/api/v1/users/{targetUserId}/block")
                                                        .access(requireRoleAndPermission(Role.USER, "FRIEND:DELETE"));
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/users/{username}/posts")
                                                        .access(allowGuestOrRoleAndPermission(Role.USER, "POST:READ"));
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/users/{username}")
                                                        .access(allowGuestOrRoleAndPermission(Role.USER,
                                                                        "PROFILE:READ"));
                                        auth.requestMatchers("/api/v1/users/**").hasRole(Role.USER.name());

                                        // 6.2. Feed
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/feed")
                                                        .access(allowGuestOrRoleAndPermission(Role.USER, "FEED:READ"));
                                        auth.requestMatchers("/api/v1/feed/**").hasRole(Role.USER.name());

                                        // 6.3. Bài viết, lượt xem, thả tim & bình luận theo bài
                                        auth.requestMatchers(HttpMethod.POST, "/api/v1/posts")
                                                        .access(requireRoleAndPermission(Role.USER, "POST:CREATE"));
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/posts/{postId}")
                                                        .access(allowGuestOrRoleAndPermission(Role.USER, "POST:READ"));
                                        auth.requestMatchers(HttpMethod.POST, "/api/v1/posts/{postId}/view")
                                                        .access(allowGuestOrRoleAndPermission(Role.USER, "POST:READ"));
                                        auth.requestMatchers(HttpMethod.PATCH, "/api/v1/posts/{postId}")
                                                        .access(requireRoleAndPermission(Role.USER, "POST:UPDATE"));
                                        auth.requestMatchers(HttpMethod.DELETE, "/api/v1/posts/{postId}")
                                                        .access(requireRoleAndPermission(Role.USER, "POST:DELETE"));
                                        auth.requestMatchers(HttpMethod.POST, "/api/v1/posts/{postId}/like")
                                                        .access(requireRoleAndPermission(Role.USER, "POST:UPDATE"));
                                        auth.requestMatchers(HttpMethod.DELETE, "/api/v1/posts/{postId}/like")
                                                        .access(requireRoleAndPermission(Role.USER, "POST:UPDATE"));
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/posts/{postId}/comments")
                                                        .access(allowGuestOrRoleAndPermission(Role.USER,
                                                                        "COMMENT:READ"));
                                        auth.requestMatchers(HttpMethod.POST, "/api/v1/posts/{postId}/comments")
                                                        .access(requireRoleAndPermission(Role.USER, "COMMENT:CREATE"));
                                        auth.requestMatchers("/api/v1/posts/**").hasRole(Role.USER.name());

                                        // 6.4. Bình luận & thả tim bình luận
                                        auth.requestMatchers(HttpMethod.PATCH, "/api/v1/comments/{commentId}")
                                                        .access(requireRoleAndPermission(Role.USER, "COMMENT:UPDATE"));
                                        auth.requestMatchers(HttpMethod.DELETE, "/api/v1/comments/{commentId}")
                                                        .access(requireRoleAndPermission(Role.USER, "COMMENT:DELETE"));
                                        auth.requestMatchers(HttpMethod.POST, "/api/v1/comments/{commentId}/like")
                                                        .access(requireRoleAndPermission(Role.USER, "COMMENT:UPDATE"));
                                        auth.requestMatchers(HttpMethod.DELETE, "/api/v1/comments/{commentId}/like")
                                                        .access(requireRoleAndPermission(Role.USER, "COMMENT:UPDATE"));
                                        auth.requestMatchers("/api/v1/comments/**").hasRole(Role.USER.name());

                                        // 6.5. Media: upload chỉ USER; tải ảnh cho Guest / USER (MEDIA:READ) /
                                        // MODERATOR bằng chứng (MEDIA_EVIDENCE:READ), ADMIN -> 403
                                        auth.requestMatchers(HttpMethod.POST, "/api/v1/media/upload")
                                                        .access(requireRoleAndPermission(Role.USER, "MEDIA:CREATE"));
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/media/{mediaId}")
                                                        .access(allowGuestOrMediaViewer());
                                        auth.requestMatchers("/api/v1/media/**").hasRole(Role.USER.name());

                                        // 6.6. Theo dõi kiểm duyệt cá nhân (/me/**)
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/me/moderation-items")
                                                        .access(requireRoleAndPermission(Role.USER, "APPEAL:READ"));
                                        auth.requestMatchers("/api/v1/me/**").hasRole(Role.USER.name());

                                        // 6.7. Kết bạn
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/friends")
                                                        .access(requireRoleAndPermission(Role.USER, "FRIEND:READ"));
                                        auth.requestMatchers(HttpMethod.POST, "/api/v1/friends/requests")
                                                        .access(requireRoleAndPermission(Role.USER, "FRIEND:CREATE"));
                                        auth.requestMatchers(HttpMethod.POST,
                                                        "/api/v1/friends/requests/{targetUserId}/accept")
                                                        .access(requireRoleAndPermission(Role.USER, "FRIEND:UPDATE"));
                                        auth.requestMatchers(HttpMethod.DELETE, "/api/v1/friends/{targetUserId}")
                                                        .access(requireRoleAndPermission(Role.USER, "FRIEND:DELETE"));
                                        auth.requestMatchers("/api/v1/friends/**").hasRole(Role.USER.name());

                                        // 6.8. Nhắn tin 1-1 & Nhóm chat
                                        auth.requestMatchers(HttpMethod.GET,
                                                        "/api/v1/conversations",
                                                        "/api/v1/conversations/{conversationId}/members",
                                                        "/api/v1/conversations/{conversationId}/messages")
                                                        .access(requireRoleAndPermission(Role.USER, "CHAT:READ"));
                                        auth.requestMatchers(HttpMethod.POST,
                                                        "/api/v1/conversations",
                                                        "/api/v1/conversations/{conversationId}/members",
                                                        "/api/v1/conversations/{conversationId}/messages")
                                                        .access(requireRoleAndPermission(Role.USER, "CHAT:CREATE"));
                                        auth.requestMatchers(HttpMethod.PATCH, "/api/v1/conversations/{conversationId}")
                                                        .access(requireRoleAndPermission(Role.USER, "CHAT:UPDATE"));
                                        auth.requestMatchers(HttpMethod.POST,
                                                        "/api/v1/conversations/{conversationId}/read")
                                                        .access(requireRoleAndPermission(Role.USER, "CHAT:UPDATE"));
                                        auth.requestMatchers(HttpMethod.DELETE,
                                                        "/api/v1/conversations/{conversationId}/members/{userId}")
                                                        .access(requireRoleAndPermission(Role.USER, "CHAT:DELETE"));
                                        auth.requestMatchers("/api/v1/conversations/**").hasRole(Role.USER.name());

                                        // 6.9. Nhóm cộng đồng (PUBLIC / PRIVATE)
                                        auth.requestMatchers(HttpMethod.GET,
                                                        "/api/v1/groups",
                                                        "/api/v1/groups/{groupId}",
                                                        "/api/v1/groups/{groupId}/posts")
                                                        .access(allowGuestOrRoleAndPermission(Role.USER, "GROUP:READ"));
                                        auth.requestMatchers(HttpMethod.GET, "/api/v1/groups/{groupId}/members")
                                                        .access(requireRoleAndPermission(Role.USER, "GROUP:READ"));
                                        auth.requestMatchers(HttpMethod.POST,
                                                        "/api/v1/groups",
                                                        "/api/v1/groups/{groupId}/join",
                                                        "/api/v1/groups/{groupId}/members")
                                                        .access(requireRoleAndPermission(Role.USER, "GROUP:CREATE"));
                                        auth.requestMatchers(HttpMethod.PATCH, "/api/v1/groups/{groupId}")
                                                        .access(requireRoleAndPermission(Role.USER, "GROUP:UPDATE"));
                                        auth.requestMatchers(HttpMethod.POST,
                                                        "/api/v1/groups/{groupId}/members/{userId}/approve")
                                                        .access(requireRoleAndPermission(Role.USER, "GROUP:UPDATE"));
                                        auth.requestMatchers(HttpMethod.DELETE,
                                                        "/api/v1/groups/{groupId}/leave",
                                                        "/api/v1/groups/{groupId}/members/{userId}")
                                                        .access(requireRoleAndPermission(Role.USER, "GROUP:DELETE"));
                                        auth.requestMatchers("/api/v1/groups/**").hasRole(Role.USER.name());

                                        // 6.10. Báo cáo & Kháng nghị
                                        auth.requestMatchers(HttpMethod.POST, "/api/v1/reports")
                                                        .access(requireRoleAndPermission(Role.USER, "REPORT:CREATE"));
                                        auth.requestMatchers("/api/v1/reports/**").hasRole(Role.USER.name());
                                        auth.requestMatchers(HttpMethod.POST, "/api/v1/appeals")
                                                        .access(requireRoleAndPermission(Role.USER, "APPEAL:CREATE"));
                                        auth.requestMatchers("/api/v1/appeals/**").hasRole(Role.USER.name());

                                        // 7. Fallback fail-closed
                                        auth.anyRequest().authenticated();
                                })
                                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                                // Đặt sau AuthorizationFilter để 401/403 URL-level luôn fail-closed trước khi
                                // vào RateLimitFilter (RULE-S01)
                                .addFilterAfter(rateLimitFilter, AuthorizationFilter.class);

                return http.build();
        }

        private static AuthorizationManager<RequestAuthorizationContext> requireRoleAndPermission(
                        Role role,
                        String permissionKey) {
                String roleAuthority = "ROLE_" + role.name();
                String permAuthority = "PERM_" + permissionKey;
                return (authenticationSupplier, context) -> {
                        Authentication auth = authenticationSupplier.get();
                        if (isAnonymousOrUnauthenticated(auth)) {
                                return new AuthorizationDecision(false);
                        }
                        return new AuthorizationDecision(
                                        hasAuthority(auth, roleAuthority) && hasAuthority(auth, permAuthority));
                };
        }

        private static AuthorizationManager<RequestAuthorizationContext> allowGuestOrRoleAndPermission(
                        Role role,
                        String permissionKey) {
                String roleAuthority = "ROLE_" + role.name();
                String permAuthority = "PERM_" + permissionKey;
                return (authenticationSupplier, context) -> {
                        Authentication auth = authenticationSupplier.get();
                        if (isAnonymousOrUnauthenticated(auth)) {
                                return new AuthorizationDecision(true);
                        }
                        return new AuthorizationDecision(
                                        hasAuthority(auth, roleAuthority) && hasAuthority(auth, permAuthority));
                };
        }

        private static AuthorizationManager<RequestAuthorizationContext> allowGuestOrMediaViewer() {
                return (authenticationSupplier, context) -> {
                        Authentication auth = authenticationSupplier.get();
                        if (isAnonymousOrUnauthenticated(auth)) {
                                return new AuthorizationDecision(true);
                        }
                        boolean socialUser = hasAuthority(auth, "ROLE_" + Role.USER.name())
                                        && hasAuthority(auth, "PERM_MEDIA:READ");
                        boolean moderator = hasAuthority(auth, "ROLE_" + Role.MODERATOR.name())
                                        && hasAuthority(auth, "PERM_MEDIA_EVIDENCE:READ");
                        return new AuthorizationDecision(socialUser || moderator);
                };
        }

        private static boolean isAnonymousOrUnauthenticated(Authentication auth) {
                return auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken;
        }

        private static boolean hasAuthority(Authentication auth, String targetAuthority) {
                for (GrantedAuthority authority : auth.getAuthorities()) {
                        if (targetAuthority.equals(authority.getAuthority())) {
                                return true;
                        }
                }
                return false;
        }

        private void writeError(HttpServletResponse response, HttpStatus status, String errorCode, String message)
                        throws IOException {
                response.setStatus(status.value());
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                objectMapper.writeValue(response.getWriter(), GlobalExceptionHandler.errorBody(errorCode, message));
        }
}
