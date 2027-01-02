import hmac
import logging
import re
import time
import uuid

from fastapi import Depends, FastAPI, HTTPException, Request, Response
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer

from .config import settings
from .schemas import HealthResponse, ModerationRequest, ModerationResponse
from .service import evaluate_content

logger = logging.getLogger("vikids.ai")

REQUEST_ID_HEADER = "X-Request-Id"
SAFE_REQUEST_ID = re.compile(r"^[a-zA-Z0-9._-]{1,64}$")

app = FastAPI(
    title="ViKids Moderation AI Service",
    version="0.1.0",
    description="Dịch vụ AI độc lập (advisory-only) bảo vệ trẻ em cho mạng xã hội an toàn ViKids.",
)

bearer_scheme = HTTPBearer(auto_error=False)


# Tiếp nhận & phản hồi X-Request-Id để truy vết đồng bộ 3 tầng (RULE-S03, RULE-P01)
@app.middleware("http")
async def request_id_middleware(request: Request, call_next) -> Response:
    incoming = (request.headers.get(REQUEST_ID_HEADER) or "").strip()
    request_id = incoming if SAFE_REQUEST_ID.fullmatch(incoming) else str(uuid.uuid4())
    request.state.request_id = request_id

    started_at = time.perf_counter()
    response = await call_next(request)
    duration_ms = (time.perf_counter() - started_at) * 1000.0

    response.headers[REQUEST_ID_HEADER] = request_id
    logger.info(
        "request_id=%s method=%s path=%s status=%d duration_ms=%.1f",
        request_id,
        request.method,
        request.url.path,
        response.status_code,
        duration_ms,
    )
    return response


# Xác thực tầng ứng dụng song song mTLS (so sánh constant-time tránh timing attack — RULE-S03)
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
