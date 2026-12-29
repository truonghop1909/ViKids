package com.vikids.social.moderation.service;

import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.common.PageResponse;
import com.vikids.social.common.ProfanityMasker;
import com.vikids.social.common.enums.VisibilityStatus;
import com.vikids.social.common.exception.BadRequestException;
import com.vikids.social.moderation.dto.MyModerationDtos.MyModerationItemResponse;
import com.vikids.social.moderation.repository.MyModerationRepository;
import com.vikids.social.moderation.repository.MyModerationRepository.ModerationItemRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Service
public class MyModerationService {

    private static final int MAX_PAGE_SIZE = 50;
    private static final int PREVIEW_MAX_LENGTH = 200;

    private static final List<String> DEFAULT_VISIBILITY_STATUSES = List.of(
            VisibilityStatus.PUBLISHED_FLAGGED.name(),
            VisibilityStatus.HELD_FOR_REVIEW.name(),
            VisibilityStatus.HIDDEN.name()
    );

    private final MyModerationRepository myModerationRepository;
    private final ProfanityMasker profanityMasker;

    public MyModerationService(
            MyModerationRepository myModerationRepository,
            ProfanityMasker profanityMasker
    ) {
        this.myModerationRepository = myModerationRepository;
        this.profanityMasker = profanityMasker;
    }

    @Transactional(readOnly = true)
    public PageResponse<MyModerationItemResponse> getMyModerationItems(
            AuthenticatedUser currentUser,
            String visibilityStatusParam,
            int page,
            int size
    ) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        List<String> statuses = parseVisibilityStatuses(visibilityStatusParam);

        long totalItems = myModerationRepository.countModerationItems(currentUser.userId(), statuses);
        if (totalItems == 0L) {
            return new PageResponse<>(List.of(), safePage, safeSize, 0L, 0, false);
        }

        int totalPages = (int) Math.ceil((double) totalItems / safeSize);
        long offset = (long) (safePage - 1) * safeSize;
        if (offset >= totalItems) {
            return new PageResponse<>(List.of(), safePage, safeSize, totalItems, totalPages, false);
        }

        List<ModerationItemRow> rows = myModerationRepository.findModerationItems(
                currentUser.userId(),
                statuses,
                safeSize,
                offset
        );

        List<MyModerationItemResponse> items = new ArrayList<>(rows.size());
        for (ModerationItemRow row : rows) {
            boolean appealableVisibility = VisibilityStatus.HELD_FOR_REVIEW.name().equals(row.visibilityStatus())
                    || VisibilityStatus.HIDDEN.name().equals(row.visibilityStatus());
            boolean canAppeal = appealableVisibility && !row.hasBlockingAppeal() && !row.hiddenByGroupOwner();

            items.add(new MyModerationItemResponse(
                    row.entityType(),
                    row.entityId(),
                    row.postId(),
                    row.groupId(),
                    row.conversationId(),
                    buildContentPreview(row),
                    row.visibilityStatus(),
                    row.reviewStatus(),
                    row.riskTier(),
                    canAppeal,
                    row.createdAt(),
                    row.updatedAt()
            ));
        }

        boolean hasNext = safePage < totalPages;
        return new PageResponse<>(items, safePage, safeSize, totalItems, totalPages, hasNext);
    }

    private List<String> parseVisibilityStatuses(String rawParam) {
        if (rawParam == null || rawParam.isBlank()) {
            return DEFAULT_VISIBILITY_STATUSES;
        }
        String[] parts = rawParam.split(",", -1);
        Set<String> validStatuses = new LinkedHashSet<>();
        for (String part : parts) {
            String token = part.trim().toUpperCase(Locale.ROOT);
            if (token.isEmpty()) {
                throw new BadRequestException("Tham số visibilityStatus không hợp lệ");
            }
            try {
                VisibilityStatus parsed = VisibilityStatus.valueOf(token);
                validStatuses.add(parsed.name());
            } catch (IllegalArgumentException ex) {
                throw new BadRequestException("Giá trị visibilityStatus không hợp lệ: " + part.trim());
            }
        }
        if (validStatuses.isEmpty()) {
            return DEFAULT_VISIBILITY_STATUSES;
        }
        return List.copyOf(validStatuses);
    }

    private String buildContentPreview(ModerationItemRow row) {
        String rawBody = row.rawBody();
        if (rawBody != null && !rawBody.isBlank()) {
            // Che từ thô tục nặng ở tầng DTO trả về cho USER trước khi cắt đoạn tóm tắt (RULE-A06)
            String masked = profanityMasker.mask(rawBody).trim();
            if (masked.length() <= PREVIEW_MAX_LENGTH) {
                return masked;
            }
            return masked.substring(0, PREVIEW_MAX_LENGTH - 3).trim() + "...";
        }
        if (row.hasMedia()) {
            return "[Hình ảnh]";
        }
        if (row.sharedPost()) {
            return "[Bài viết chia sẻ]";
        }
        return "";
    }
}
