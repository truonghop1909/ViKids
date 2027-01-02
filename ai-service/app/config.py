import ssl

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    ai_service_token: str = "vikids-dev-internal-token-change-me-32chars"
    ai_model_name: str = "base-lexical-stub-0.1"
    ai_toxic_threshold: float = 0.41

    # Cấu hình mTLS cho kênh nội bộ Backend <-> AI Service (RULE-S03)
    ai_service_host: str = "0.0.0.0"
    ai_service_port: int = 8000
    ssl_certfile: str | None = None
    ssl_keyfile: str | None = None
    ssl_ca_certs: str | None = None
    ssl_cert_reqs: int = int(ssl.CERT_REQUIRED)  # 2 = ssl.CERT_REQUIRED

    model_config = SettingsConfigDict(env_file=".env", extra="ignore")


settings = Settings()
