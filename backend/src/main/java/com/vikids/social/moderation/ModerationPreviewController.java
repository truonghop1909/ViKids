package com.vikids.social.moderation;

import com.vikids.social.moderation.ModerationDtos.AiModerationRequest;
import com.vikids.social.moderation.ModerationDtos.AiModerationResponse;
import com.vikids.social.moderation.ModerationDtos.PreviewRequest;
import jakarta.validation.Valid;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

// Chỉ mở endpoint preview 3 tầng ở môi trường local/dev để tránh bị lợi dụng DoS sang AI Service ở production (RULE-S04)
@Profile({"local", "dev"})
@RestController
@RequestMapping("/api/v1/moderation")
public class ModerationPreviewController {

    private final AiModerationClient aiClient;

    public ModerationPreviewController(AiModerationClient aiClient) {
        this.aiClient = aiClient;
    }

    @PostMapping("/preview")
    public AiModerationResponse preview(@Valid @RequestBody PreviewRequest request) {
        AiModerationRequest aiRequest = new AiModerationRequest(
                UUID.randomUUID().toString(),
                "preview-" + UUID.randomUUID().toString().substring(0, 8),
                request.text(),
                request.parentText(),
                "demo-user"
        );
        return aiClient.moderate(aiRequest);
    }
}
