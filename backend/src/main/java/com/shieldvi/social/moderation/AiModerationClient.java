package com.shieldvi.social.moderation;

import com.shieldvi.social.config.ShieldViProperties;
import com.shieldvi.social.moderation.ModerationDtos.AiModerationRequest;
import com.shieldvi.social.moderation.ModerationDtos.AiModerationResponse;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Map;

@Component
public class AiModerationClient {

    private final RestClient aiRestClient;
    private final ShieldViProperties properties;

    public AiModerationClient(RestClient aiRestClient, ShieldViProperties properties) {
        this.aiRestClient = aiRestClient;
        this.properties = properties;
    }

    public Map<String, Object> checkHealth() {
        try {
            Map<String, Object> response = aiRestClient.get()
                    .uri("/health")
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            return response != null ? response : Map.of("status", "unknown");
        } catch (Exception ex) {
            return Map.of("status", "unreachable");
        }
    }

    public AiModerationResponse moderate(AiModerationRequest request) {
        return aiRestClient.post()
                .uri("/api/v1/moderate")
                .header("Authorization", "Bearer " + properties.ai().token())
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(AiModerationResponse.class);
    }
}
