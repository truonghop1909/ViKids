package com.vikids.social.moderation.service;

import com.vikids.social.common.enums.EntityType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.UUID;

// Hook điều phối chia bài tự động cho Kiểm duyệt viên đang ON_DUTY:
// ở Chặng 3 (P3-05) giữ dạng no-op an toàn có log debug và sẽ nối triển khai Auto-Dispatch thật tại Chặng 5 (P5-08)
@Service
public class ModerationAutoAssignService {

    private static final Logger log = LoggerFactory.getLogger(ModerationAutoAssignService.class);

    public void tryAutoAssign(EntityType entityType, UUID entityId, double priorityScore) {
        log.debug(
                "Auto-assign hook (no-op ở Chặng 3, sẽ nối triển khai thật ở P5-08): entityType={}, entityId={}, priorityScore={}",
                entityType,
                entityId,
                priorityScore
        );
    }
}
