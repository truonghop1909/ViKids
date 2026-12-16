from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    ai_service_token: str = "shieldvi-dev-internal-token-change-me-32chars"
    ai_model_name: str = "base-lexical-stub-0.1"
    ai_toxic_threshold: float = 0.41

    model_config = SettingsConfigDict(env_file=".env", extra="ignore")


settings = Settings()
