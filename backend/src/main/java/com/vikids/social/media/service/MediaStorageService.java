package com.vikids.social.media.service;

import org.springframework.core.io.Resource;

import java.util.UUID;

// Interface lưu trữ tệp ảnh cục bộ/đám mây, sẵn sàng chuyển đổi sang S3/MinIO mà không đổi nghiệp vụ (RULE-S05)
public interface MediaStorageService {

    String store(UUID mediaId, String normalizedExtension, byte[] content);

    Resource loadAsResource(String storagePath);

    // Phân giải đường dẫn cục bộ an toàn (đã chống Path Traversal/symlink) cho AI multimodal (RULE-S05)
    String resolveLocalPath(String storagePath);

    boolean deleteIfExists(String storagePath);
}
