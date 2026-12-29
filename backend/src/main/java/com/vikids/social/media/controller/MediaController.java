package com.vikids.social.media.controller;

import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.media.dto.MediaDtos.MediaUploadResponse;
import com.vikids.social.media.service.MediaService;
import com.vikids.social.media.service.MediaService.MediaServeResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.UUID;

@Tag(name = "Media", description = "Upload và phục vụ tệp ảnh an toàn (xóa EXIF/GPS 100%, nén <= 5MB, RBAC 4 nhánh, ETag)")
@RestController
@RequestMapping("/api/v1/media")
public class MediaController {

    private final MediaService mediaService;

    public MediaController(MediaService mediaService) {
        this.mediaService = mediaService;
    }

    @Operation(
            summary = "Upload ảnh (JPEG/PNG/WebP, trần 20MB, tự xóa EXIF/GPS 100% & nén xuống <= 5MB)",
            description = "Chỉ vai trò USER có quyền MEDIA:CREATE. Dùng chung cho bài viết (gồm bài nhóm) và tin nhắn chat (DIRECT/GROUP)."
    )
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("@permissionGuard.hasRoleAndPermission('USER', 'MEDIA', 'CREATE')")
    public ResponseEntity<MediaUploadResponse> upload(
            @RequestParam("file") MultipartFile file,
            @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        MediaUploadResponse response = mediaService.upload(file, currentUser);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @Operation(
            summary = "Tải/xem tệp ảnh theo mediaId kèm RBAC 4 nhánh và ETag mờ",
            description = "Hỗ trợ Guest, USER (MEDIA:READ) và MODERATOR bằng chứng (MEDIA_EVIDENCE:READ); ADMIN luôn bị chặn 403. Kiểm tra 100% RBAC trước If-None-Match (304)."
    )
    @GetMapping("/{mediaId}")
    @PreAuthorize("@permissionGuard.isGuestOrCanReadMedia()")
    public ResponseEntity<Resource> getMedia(
            @PathVariable UUID mediaId,
            @AuthenticationPrincipal AuthenticatedUser viewer,
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch
    ) {
        MediaServeResult result = mediaService.getMedia(mediaId, viewer, ifNoneMatch);

        if (result.notModified()) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                    .header(HttpHeaders.ETAG, result.etag())
                    .header(HttpHeaders.CACHE_CONTROL, "private, must-revalidate")
                    .header("X-Content-Type-Options", "nosniff")
                    .build();
        }

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(result.mimeType()))
                .contentLength(result.fileSizeBytes())
                .header(HttpHeaders.ETAG, result.etag())
                .header(HttpHeaders.CACHE_CONTROL, "private, must-revalidate")
                .header("X-Content-Type-Options", "nosniff")
                .body(result.resource());
    }
}
