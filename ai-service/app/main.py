import hmac
from fastapi import Depends, FastAPI, Header, HTTPException
from .config import settings
from .schemas import HealthResponse, ModerationRequest, ModerationResponse
from .service import evaluate_content

app = FastAPI(
    title="ViKids Moderation AI Service",
    version="0.1.0",
    description="Dịch vụ AI độc lập (advisory-only) bảo vệ trẻ em cho mạng xã hội an toàn ViKids.",
)


def verify_internal_token(authorization: str | None = Header(default=None)) -> None:
    expected = f"Bearer {settings.ai_service_token}"
    if not authorization or not hmac.compare_digest(authorization.encode(), expected.encode()):
        raise HTTPException(status_code=401, detail="Invalid internal AI service token")


@app.get("/health", response_model=HealthResponse)
def health() -> HealthResponse:
    return HealthResponse(
        status="ready",
        service="vikids-ai-service",
        model_version=settings.ai_model_name,
        threshold=settings.ai_toxic_threshold,
    )


@app.post(
    "/api/v1/moderate",
    response_model=ModerationResponse,
    dependencies=[Depends(verify_internal_token)],
)
def moderate(payload: ModerationRequest) -> ModerationResponse:
    return evaluate_content(payload)
