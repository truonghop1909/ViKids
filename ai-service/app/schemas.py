from datetime import datetime
from typing import Literal
from pydantic import BaseModel, ConfigDict, Field


class ModerationContextComment(BaseModel):
    model_config = ConfigDict(extra="ignore")

    comment_id: str | None = Field(default=None, max_length=64)
    author_id: str | None = Field(default=None, max_length=64)
    parent_id: str | None = Field(default=None, max_length=64)
    text: str | None = Field(default="", max_length=8000)
    timestamp: datetime | str | None = None


class ModerationContextMessage(BaseModel):
    model_config = ConfigDict(extra="ignore")

    message_id: str | None = Field(default=None, max_length=64)
    sender_id: str | None = Field(default=None, max_length=64)
    text: str | None = Field(default="", max_length=8000)
    has_media: bool = False
    timestamp: datetime | str | None = None


class ModerationContext(BaseModel):
    model_config = ConfigDict(extra="ignore")

    post_id: str | None = Field(default=None, max_length=64)
    post_text: str | None = Field(default=None, max_length=8000)
    recent_comments: list[ModerationContextComment] | None = None
    conversation_id: str | None = Field(default=None, max_length=64)
    recent_messages: list[ModerationContextMessage] | None = None
    complete: bool | None = True


class ModerationMediaItem(BaseModel):
    model_config = ConfigDict(extra="ignore")

    media_id: str | None = Field(default=None, max_length=64)
    media_type: str | None = Field(default=None, max_length=32)
    sha256_checksum: str | None = Field(default=None, max_length=128)
    local_path: str | None = Field(default=None, max_length=1024)


class ModerationRequest(BaseModel):
    model_config = ConfigDict(extra="ignore")

    schema_version: str | None = Field(default="1.0", max_length=32)
    request_id: str = Field(..., min_length=1, max_length=64)
    entity_type: str | None = Field(default=None, max_length=32)
    content_id: str = Field(..., min_length=1, max_length=64)
    content_revision: int | None = Field(default=None, ge=1)
    text: str | None = Field(default="", max_length=8000)
    parent_id: str | None = Field(default=None, max_length=64)
    parent_text: str | None = Field(default=None, max_length=8000)
    author_id: str | None = Field(default=None, max_length=64)
    mentioned_user_ids: list[str] | None = None
    timestamp: datetime | str | None = None
    context: ModerationContext | None = None
    media_items: list[ModerationMediaItem] | None = None


class ModerationSourceScores(BaseModel):
    caption_or_text: float | None = Field(default=None, ge=0.0, le=1.0)
    ocr: float | None = Field(default=None, ge=0.0, le=1.0)
    visual_nsfw: float | None = Field(default=None, ge=0.0, le=1.0)
    visual_violence: float | None = Field(default=None, ge=0.0, le=1.0)


class ModerationResponse(BaseModel):
    schema_version: str = "1.0"
    request_id: str
    content_id: str
    model_version: str
    lexicon_version: str = "vi-lexicon-base-stub"
    threshold: float
    toxicity_score: float = Field(..., ge=0.0, le=1.0)
    ai_label: Literal["CLEAN", "TOXIC"]
    suggested_action: Literal["ALLOW", "NEEDS_REVIEW"]
    decision_authority: Literal["advisory"] = "advisory"
    source_scores: ModerationSourceScores
    signals: list[str] = Field(default_factory=list)
    note: str
    analyzed_at: datetime


class HealthResponse(BaseModel):
    status: str
    service: str
    model_version: str
    threshold: float
