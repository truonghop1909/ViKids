package com.vikids.social.realtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.common.GlobalExceptionHandler;
import com.vikids.social.common.exception.TooManyRequestsException;
import com.vikids.social.common.exception.UnauthorizedException;
import com.vikids.social.realtime.SseDtos.SseAuthenticatedPrincipal;
import com.vikids.social.realtime.SseDtos.SseTicketResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

@Tag(name = "Realtime SSE", description = "Cấp one-time SSE ticket và luồng Server-Sent Events tách biệt 3 vai trò")
@RestController
@RequestMapping("/api/v1/events")
public class SseController {

    private final SseTicketService sseTicketService;
    private final SseBroadcaster sseBroadcaster;
    private final ObjectMapper objectMapper;

    public SseController(
            SseTicketService sseTicketService,
            SseBroadcaster sseBroadcaster,
            ObjectMapper objectMapper
    ) {
        this.sseTicketService = sseTicketService;
        this.sseBroadcaster = sseBroadcaster;
        this.objectMapper = objectMapper;
    }

    @Operation(summary = "Cấp one-time SSE ticket ngắn hạn (TTL 60s) để mở /api/v1/events/stream")
    @PostMapping("/ticket")
    @PreAuthorize("@permissionGuard.hasPermission('AUTH', 'READ')")
    public ResponseEntity<SseTicketResponse> issueTicket(
            @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        return ResponseEntity.ok(sseTicketService.issueTicket(currentUser));
    }

    @Operation(summary = "Mở luồng Realtime SSE bằng one-time ticket (không truyền JWT trên URL)")
    @SecurityRequirements
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @RequestParam(name = "ticket", required = false) String ticket,
            HttpServletResponse response
    ) throws IOException {
        // Khi EventSource gửi Accept: text/event-stream, viết trực tiếp JSON lỗi 401/429 trước khi mở stream
        // để tránh Spring MVC trả nhầm 406 Not Acceptable thay vì 401/429 chuẩn (RULE-S04)
        final SseAuthenticatedPrincipal principal;
        try {
            principal = sseTicketService.consumeTicket(ticket);
        } catch (UnauthorizedException ex) {
            writeJsonError(response, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", ex.getMessage(), null);
            return null;
        }

        try {
            SseEmitter emitter = sseBroadcaster.connect(principal);
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache");
            response.setHeader("X-Accel-Buffering", "no");
            return emitter;
        } catch (TooManyRequestsException ex) {
            writeJsonError(
                    response,
                    HttpStatus.TOO_MANY_REQUESTS,
                    "TOO_MANY_REQUESTS",
                    ex.getMessage(),
                    ex.getRetryAfterSeconds()
            );
            return null;
        }
    }

    private void writeJsonError(
            HttpServletResponse response,
            HttpStatus status,
            String errorCode,
            String message,
            Long retryAfterSeconds
    ) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        if (retryAfterSeconds != null) {
            response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(Math.max(1L, retryAfterSeconds)));
        }
        objectMapper.writeValue(response.getWriter(), GlobalExceptionHandler.errorBody(errorCode, message));
        response.flushBuffer();
    }
}
