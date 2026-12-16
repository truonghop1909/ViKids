package com.shieldvi.social.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "shieldvi")
public record ShieldViProperties(
        Cors cors,
        Ai ai
) {
    public record Cors(List<String> allowedOrigins) {}

    public record Ai(
            String baseUrl,
            String token,
            int connectTimeoutMs,
            int readTimeoutMs
    ) {}
}
