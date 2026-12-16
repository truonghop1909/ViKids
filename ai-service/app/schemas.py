from datetime import datetime
from typing import Literal
from pydantic import BaseModel, Field


class ModerationRequest(BaseModel):
    request_id: str = Field(..., min_length=1, max_length=64)
    content_id: str = Field(..., min_length=1, max_length=64)
    text: str = Field(..., min_length=1, max_length=8000)
    parent_text: str | None = Field(default=None, max_length=8000)
    author_id: str | None = Field(default=None, max_length=64)


class ModerationResponse(BaseModel):
    schema_version: str = "1.0"
    request_id: str
    content_id: str
    model_version: str
    threshold: float
    toxicity_score: float = Field(..., ge=0.0, le=1.0)
    ai_label: Literal["CLEAN", "TOXIC"]
    suggested_action: Literal["APPROVE", "NEEDS_REVIEW"]
    decision_authority: Literal["advisory"] = "advisory"
    signals: list[str] = Field(default_factory=list)
    note: str
    analyzed_at: datetime


class HealthResponse(BaseModel):
    status: str
    service: str
    model_version: str
    threshold: float
