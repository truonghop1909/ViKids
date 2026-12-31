import hmac
from fastapi import Depends, FastAPI, HTTPException
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from .config import settings
from .schemas import HealthResponse, ModerationRequest, ModerationResponse
from .service import evaluate_content

app = FastAPI(
    title="ViKids Moderation AI Service",
    version="0.1.0",
    description="Dịch vụ AI độc lập (advisory-only) bảo vệ trẻ em cho mạng xã hội an toàn ViKids.",
)

bearer_scheme = HTTPBearer(auto_error=False)


def verify_internal_token(
    credentials: HTTPAuthorizationCredentials | None = Depends(bearer_scheme),
) -> None:
    if not credentials or credentials.scheme.lower() != "bearer":
        raise HTTPException(status_code=401, detail="Invalid internal AI service token")
    if not hmac.compare_digest(
        credentials.credentials.encode(),
        settings.ai_service_token.encode(),
    ):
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
    "/api/v1/moderate/text",
    response_model=ModerationResponse,
    dependencies=[Depends(verify_internal_token)],
)
def moderate_text(payload: ModerationRequest) -> ModerationResponse:
    return evaluate_content(payload)


@app.post(
    "/api/v1/moderate/multimodal",
    response_model=ModerationResponse,
    dependencies=[Depends(verify_internal_token)],
)
def moderate_multimodal(payload: ModerationRequest) -> ModerationResponse:
    return evaluate_content(payload)


@app.post(
    "/api/v1/moderate",
    response_model=ModerationResponse,
    dependencies=[Depends(verify_internal_token)],
)
def moderate(payload: ModerationRequest) -> ModerationResponse:
    return evaluate_content(payload)
