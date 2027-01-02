import uuid

from fastapi.testclient import TestClient

from app.config import settings
from app.main import app

client = TestClient(app)


def _auth_headers(token: str | None = None) -> dict[str, str]:
    return {"Authorization": f"Bearer {token or settings.ai_service_token}"}


def test_health_returns_ready() -> None:
    response = client.get("/health", headers={"X-Request-Id": "req-health-echo-1"})
    assert response.status_code == 200
    assert response.headers.get("X-Request-Id") == "req-health-echo-1"
    body = response.json()
    assert body["status"] == "ready"
    assert body["service"] == "vikids-ai-service"
    assert body["model_version"] == settings.ai_model_name

    auto_resp = client.get("/health")
    assert auto_resp.status_code == 200
    assert auto_resp.headers.get("X-Request-Id")


def test_request_id_sanitizes_invalid_values() -> None:
    valid_max_len = "req_1.2-ABC" + ("a" * 53)
    assert len(valid_max_len) == 64
    valid_resp = client.get("/health", headers={"X-Request-Id": valid_max_len})
    assert valid_resp.status_code == 200
    assert valid_resp.headers.get("X-Request-Id") == valid_max_len

    invalid_values = [
        "a" * 65,
        "req bad space",
        "req;injected=1",
        "req/path/../escape",
        "req<script>",
    ]
    for invalid in invalid_values:
        resp = client.get("/health", headers={"X-Request-Id": invalid})
        assert resp.status_code == 200
        returned = resp.headers.get("X-Request-Id")
        assert returned is not None
        assert returned != invalid
        parsed = uuid.UUID(returned)
        assert parsed.version == 4


def test_moderate_requires_valid_internal_token() -> None:
    payload = {
        "request_id": "req-unauth-1",
        "content_id": "post-1",
        "text": "Xin chào các bạn!",
    }
    missing = client.post("/api/v1/moderate", json=payload)
    assert missing.status_code == 401

    invalid = client.post(
        "/api/v1/moderate",
        json=payload,
        headers=_auth_headers("wrong-token"),
    )
    assert invalid.status_code == 401


def test_moderate_clean_text_is_advisory_allow() -> None:
    payload = {
        "request_id": "req-clean-1",
        "content_id": "post-clean-1",
        "text": "Hôm nay mình vẽ bức tranh bầu trời rất đẹp.",
    }
    response = client.post("/api/v1/moderate", json=payload, headers=_auth_headers())
    assert response.status_code == 200
    body = response.json()
    assert body["decision_authority"] == "advisory"
    assert body["lexicon_version"] == "vi-lexicon-base-stub"
    assert body["ai_label"] == "CLEAN"
    assert body["suggested_action"] == "ALLOW"
    assert 0.0 <= body["toxicity_score"] < settings.ai_toxic_threshold
    assert body["source_scores"] == {
        "caption_or_text": body["toxicity_score"],
        "ocr": None,
        "visual_nsfw": None,
        "visual_violence": None,
    }


def test_moderate_toxic_text_flags_needs_review() -> None:
    payload = {
        "request_id": "req-toxic-1",
        "content_id": "post-toxic-1",
        "text": "Bạn thật là đồ ngu và ngu ngốc",
    }
    response = client.post("/api/v1/moderate", json=payload, headers=_auth_headers())
    assert response.status_code == 200
    body = response.json()
    assert body["decision_authority"] == "advisory"
    assert body["ai_label"] == "TOXIC"
    assert body["suggested_action"] == "NEEDS_REVIEW"
    assert body["toxicity_score"] >= settings.ai_toxic_threshold
    assert len(body["signals"]) >= 1


def test_moderate_text_requires_valid_internal_token() -> None:
    payload = {
        "schema_version": "1.0",
        "request_id": "req-text-unauth-1",
        "entity_type": "POST",
        "content_id": "post-text-unauth-1",
        "content_revision": 1,
        "text": "Xin chào các bạn!",
    }
    missing = client.post("/api/v1/moderate/text", json=payload)
    assert missing.status_code == 401

    invalid = client.post(
        "/api/v1/moderate/text",
        json=payload,
        headers=_auth_headers("wrong-token"),
    )
    assert invalid.status_code == 401


def test_moderate_text_accepts_spring_boot_clean_payload() -> None:
    payload = {
        "schema_version": "1.0",
        "request_id": "550e8400-e29b-41d4-a716-446655440000",
        "entity_type": "COMMENT",
        "content_id": "comment-clean-1",
        "content_revision": 1,
        "text": "Hôm nay trời đẹp quá, chúc các bạn học tốt!",
        "author_id": "user-uuid-1",
        "parent_id": "parent-comment-uuid",
        "parent_text": "Các bạn thấy hôm nay thế nào?",
        "mentioned_user_ids": ["user-uuid-2"],
        "timestamp": "2026-12-31T08:00:00Z",
        "context": {
            "post_id": "post-uuid-1",
            "post_text": "Chào buổi sáng cả lớp!",
            "recent_comments": [
                {
                    "comment_id": "prev-comment-uuid",
                    "author_id": "user-uuid-2",
                    "parent_id": None,
                    "text": "Chào bạn nhé!",
                    "timestamp": "2026-12-31T07:55:00Z",
                }
            ],
            "conversation_id": None,
            "recent_messages": [],
            "complete": True,
        },
        "media_items": [],
    }
    response = client.post("/api/v1/moderate/text", json=payload, headers=_auth_headers())
    assert response.status_code == 200
    body = response.json()
    assert body["request_id"] == payload["request_id"]
    assert body["content_id"] == payload["content_id"]
    assert body["decision_authority"] == "advisory"
    assert body["lexicon_version"] == "vi-lexicon-base-stub"
    assert body["ai_label"] == "CLEAN"
    assert body["suggested_action"] == "ALLOW"
    assert 0.0 <= body["toxicity_score"] < settings.ai_toxic_threshold
    assert body["source_scores"] == {
        "caption_or_text": body["toxicity_score"],
        "ocr": None,
        "visual_nsfw": None,
        "visual_violence": None,
    }


def test_moderate_text_accepts_spring_boot_toxic_payload() -> None:
    payload = {
        "schema_version": "1.0",
        "request_id": "550e8400-e29b-41d4-a716-446655440001",
        "entity_type": "POST",
        "content_id": "post-toxic-spring-1",
        "content_revision": 1,
        "text": "Bạn thật là đồ ngu và ngu ngốc!",
        "author_id": "user-uuid-1",
        "parent_id": None,
        "parent_text": None,
        "mentioned_user_ids": [],
        "timestamp": "2026-12-31T08:05:00Z",
        "context": {
            "post_id": None,
            "post_text": None,
            "recent_comments": [],
            "conversation_id": None,
            "recent_messages": [],
            "complete": True,
        },
        "media_items": [],
    }
    response = client.post("/api/v1/moderate/text", json=payload, headers=_auth_headers())
    assert response.status_code == 200
    body = response.json()
    assert body["decision_authority"] == "advisory"
    assert body["ai_label"] == "TOXIC"
    assert body["suggested_action"] == "NEEDS_REVIEW"
    assert 0.70 <= body["toxicity_score"] < 0.90
    assert len(body["signals"]) >= 2


def test_moderate_text_handles_empty_or_whitespace_text_for_image_only_post() -> None:
    for text_value in ("", "   \n\t  ", None):
        payload = {
            "schema_version": "1.0",
            "request_id": "req-image-only-1",
            "entity_type": "POST",
            "content_id": "post-image-only-1",
            "content_revision": 1,
            "text": text_value,
            "author_id": "user-uuid-1",
            "media_items": [
                {
                    "media_id": "media-uuid-1",
                    "media_type": "IMAGE",
                    "sha256_checksum": "a" * 64,
                    "local_path": "/uploads/media-uuid-1.jpg",
                }
            ],
        }
        response = client.post("/api/v1/moderate/text", json=payload, headers=_auth_headers())
        assert response.status_code == 200
        body = response.json()
        assert body["decision_authority"] == "advisory"
        assert body["lexicon_version"] == "vi-lexicon-base-stub"
        assert body["ai_label"] == "CLEAN"
        assert body["suggested_action"] == "ALLOW"
        assert body["source_scores"] == {
            "caption_or_text": body["toxicity_score"],
            "ocr": None,
            "visual_nsfw": None,
            "visual_violence": None,
        }
        assert body["signals"] == []


def test_moderate_multimodal_requires_valid_internal_token() -> None:
    payload = {
        "schema_version": "1.0",
        "request_id": "req-mm-unauth-1",
        "entity_type": "POST",
        "content_id": "post-mm-unauth-1",
        "content_revision": 1,
        "text": "Ảnh đẹp quá",
        "media_items": [
            {
                "media_id": "media-uuid-1",
                "media_type": "IMAGE",
                "sha256_checksum": "a" * 64,
                "local_path": "/uploads/media-uuid-1.jpg",
            }
        ],
    }
    missing = client.post("/api/v1/moderate/multimodal", json=payload)
    assert missing.status_code == 401

    invalid = client.post(
        "/api/v1/moderate/multimodal",
        json=payload,
        headers=_auth_headers("wrong-token"),
    )
    assert invalid.status_code == 401


def test_moderate_multimodal_handles_empty_or_whitespace_text_with_media() -> None:
    for text_value in ("", "   \n\t  ", None):
        payload = {
            "schema_version": "1.0",
            "request_id": "req-mm-empty-1",
            "entity_type": "DIRECT_MESSAGE",
            "content_id": "dm-mm-empty-1",
            "content_revision": 1,
            "text": text_value,
            "author_id": "user-uuid-1",
            "media_items": [
                {
                    "media_id": "media-uuid-2",
                    "media_type": "IMAGE",
                    "sha256_checksum": "b" * 64,
                    "local_path": "/uploads/media-uuid-2.png",
                }
            ],
        }
        response = client.post(
            "/api/v1/moderate/multimodal",
            json=payload,
            headers=_auth_headers(),
        )
        assert response.status_code == 200
        body = response.json()
        assert body["request_id"] == payload["request_id"]
        assert body["content_id"] == payload["content_id"]
        assert body["decision_authority"] == "advisory"
        assert body["lexicon_version"] == "vi-lexicon-base-stub"
        assert body["ai_label"] == "CLEAN"
        assert body["suggested_action"] == "ALLOW"
        assert body["source_scores"] == {
            "caption_or_text": body["toxicity_score"],
            "ocr": None,
            "visual_nsfw": None,
            "visual_violence": None,
        }
        assert body["signals"] == []


def test_moderate_multimodal_flags_toxic_caption_with_media() -> None:
    payload = {
        "schema_version": "1.0",
        "request_id": "req-mm-toxic-1",
        "entity_type": "POST",
        "content_id": "post-mm-toxic-1",
        "content_revision": 1,
        "text": "Bạn thật là đồ ngu và ngu ngốc!",
        "author_id": "user-uuid-1",
        "media_items": [
            {
                "media_id": "media-uuid-3",
                "media_type": "IMAGE",
                "sha256_checksum": "c" * 64,
                "local_path": "/uploads/media-uuid-3.webp",
            }
        ],
    }
    response = client.post(
        "/api/v1/moderate/multimodal",
        json=payload,
        headers=_auth_headers(),
    )
    assert response.status_code == 200
    body = response.json()
    assert body["decision_authority"] == "advisory"
    assert body["lexicon_version"] == "vi-lexicon-base-stub"
    assert body["ai_label"] == "TOXIC"
    assert body["suggested_action"] == "NEEDS_REVIEW"
    assert 0.70 <= body["toxicity_score"] < 0.90
    assert body["source_scores"] == {
        "caption_or_text": body["toxicity_score"],
        "ocr": None,
        "visual_nsfw": None,
        "visual_violence": None,
    }
    assert len(body["signals"]) >= 2
