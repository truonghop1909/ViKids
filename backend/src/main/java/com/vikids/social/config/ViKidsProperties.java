package com.vikids.social.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "vikids")
public record ViKidsProperties(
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
