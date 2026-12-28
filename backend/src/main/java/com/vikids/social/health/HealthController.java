package com.vikids.social.health;

import com.vikids.social.moderation.worker.AiModerationClient;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

@Tag(name = "System Health", description = "Kiểm tra tình trạng kết nối Backend, PostgreSQL và AI Service")
@RestController
@RequestMapping("/api/v1/health")
public class HealthController {

    private final JdbcTemplate jdbcTemplate;
    private final AiModerationClient aiClient;

    public HealthController(JdbcTemplate jdbcTemplate, AiModerationClient aiClient) {
        this.jdbcTemplate = jdbcTemplate;
        this.aiClient = aiClient;
    }

    @Operation(summary = "Kiểm tra sức khỏe dịch vụ ViKids Social API")
    @SecurityRequirements
    @GetMapping
    public Map<String, Object> health() {
        String dbStatus = checkDatabase();
        Map<String, Object> aiStatus = aiClient.checkHealth();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "ready");
        body.put("service", "vikids-social-api");
        body.put("database", dbStatus);
        body.put("aiService", aiStatus);
        body.put("timestamp", OffsetDateTime.now().toString());
        return body;
    }

    private String checkDatabase() {
        try {
            Integer ok = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            return (ok != null && ok == 1) ? "up" : "unknown";
        } catch (Exception ex) {
            return "down";
        }
    }
}
