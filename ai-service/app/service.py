"""Lớp dịch vụ suy luận AI (Base Stub).

Giai đoạn 1 (Base Project): dùng bộ tín hiệu tối giản để kiểm thử giao kèo API
giữa Spring Boot <-> FastAPI. Giai đoạn tiếp theo sẽ cắm checkpoint ViSoBERT,
bộ phân tích ngữ cảnh/target/lặp lại và nhánh OCR vào cùng interface này.
"""
from datetime import datetime, timezone
import re
from .config import settings
from .schemas import ModerationRequest, ModerationResponse

# Bộ tín hiệu mẫu nhỏ chỉ phục vụ smoke-test luồng end-to-end ở giai đoạn Base.
_SAMPLE_TOXIC_CUES = (
    "ngu ngốc",
    "đồ ngu",
    "cút đi",
    "đồ rác rưởi",
    "biến đi",
    "óc chó",
    "xúc phạm",
)


def evaluate_content(payload: ModerationRequest) -> ModerationResponse:
    normalized = re.sub(r"\s+", " ", payload.text.strip().lower())
    matched = [cue for cue in _SAMPLE_TOXIC_CUES if cue in normalized]

    if matched:
        score = min(0.95, 0.55 + 0.15 * len(matched))
    else:
        score = 0.08

    is_toxic = score >= settings.ai_toxic_threshold
    return ModerationResponse(
        request_id=payload.request_id,
        content_id=payload.content_id,
        model_version=settings.ai_model_name,
        threshold=settings.ai_toxic_threshold,
        toxicity_score=round(score, 4),
        ai_label="TOXIC" if is_toxic else "CLEAN",
        suggested_action="NEEDS_REVIEW" if is_toxic else "APPROVE",
        decision_authority="advisory",
        signals=[f"cue:{cue}" for cue in matched],
        note=(
            "Kết quả mang tính khuyến nghị (advisory) từ base stub; "
            "chưa thay thế quyết định kiểm duyệt hoặc kết luận hành vi bắt nạt."
        ),
        analyzed_at=datetime.now(timezone.utc),
    )
