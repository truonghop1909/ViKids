from fastapi.testclient import TestClient

from app.config import settings
from app.main import app

client = TestClient(app)


def _auth_headers(token: str | None = None) -> dict[str, str]:
    return {"Authorization": f"Bearer {token or settings.ai_service_token}"}


def test_health_returns_ready() -> None:
    response = client.get("/health")
    assert response.status_code == 200
    body = response.json()
    assert body["status"] == "ready"
    assert body["service"] == "vikids-ai-service"
    assert body["model_version"] == settings.ai_model_name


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


def test_moderate_clean_text_is_advisory_approve() -> None:
    payload = {
        "request_id": "req-clean-1",
        "content_id": "post-clean-1",
        "text": "Hôm nay mình vẽ bức tranh bầu trời rất đẹp.",
    }
    response = client.post("/api/v1/moderate", json=payload, headers=_auth_headers())
    assert response.status_code == 200
    body = response.json()
    assert body["decision_authority"] == "advisory"
    assert body["ai_label"] == "CLEAN"
    assert body["suggested_action"] == "APPROVE"
    assert 0.0 <= body["toxicity_score"] < settings.ai_toxic_threshold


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
