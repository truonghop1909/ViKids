package com.vikids.social.audit;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

@Service
public class AuditService {

    private final AuditLogRepository auditLogRepository;

    public AuditService(AuditLogRepository auditLogRepository) {
        this.auditLogRepository = auditLogRepository;
    }

    // Tham gia transaction hiện có của nghiệp vụ gọi để bảo đảm tính nguyên tử (RULE-A02 / RULE-A06)
    @Transactional(propagation = Propagation.REQUIRED)
    public AuditLogEntity record(
            String entityType,
            UUID entityId,
            Integer contentRevision,
            Integer decisionVersion,
            UUID actorId,
            String actorRole,
            String eventType,
            String reason,
            String beforeVisibility,
            String afterVisibility,
            String policyVersion,
            Map<String, Object> details
    ) {
        String safeReason = (reason == null || reason.isBlank()) ? eventType : reason.trim();
        AuditLogEntity log = new AuditLogEntity(
                UUID.randomUUID(),
                entityType,
                entityId,
                contentRevision,
                decisionVersion,
                actorId,
                actorRole,
                eventType,
                safeReason,
                beforeVisibility,
                afterVisibility,
                policyVersion,
                details == null ? Map.of() : details,
                OffsetDateTime.now(ZoneOffset.UTC)
        );
        return auditLogRepository.save(log);
    }
}
