package com.vikids.social.media.dto;

import java.time.OffsetDateTime;
import java.util.UUID;

public final class MediaDtos {

    private MediaDtos() {}

    public record MediaUploadResponse(
            UUID id,
            String mediaType,
            String mimeType,
            long fileSizeBytes,
            String url,
            OffsetDateTime createdAt
    ) {}
}
