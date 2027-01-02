"""Khởi chạy ViKids AI Service với mTLS bắt buộc (TLS 1.3 + ssl.CERT_REQUIRED — RULE-S03).

Cách dùng:
    python run_mtls.py
    python run_mtls.py --ssl-certfile ../certs/ai-service.crt \
        --ssl-keyfile ../certs/ai-service.key \
        --ssl-ca-certs ../certs/ca.crt --port 8000

Hoặc gọi trực tiếp Uvicorn CLI (tương đương ssl_cert_reqs=2):
    uvicorn app.main:app --host 0.0.0.0 --port 8000 \
        --ssl-keyfile ../certs/ai-service.key \
        --ssl-certfile ../certs/ai-service.crt \
        --ssl-ca-certs ../certs/ca.crt \
        --ssl-cert-reqs 2
"""

from __future__ import annotations

import argparse
import ssl
from pathlib import Path
from typing import Any

import uvicorn

from app.config import settings


def _require_existing_file(path_value: str | None, label: str) -> str:
    if not path_value or not path_value.strip():
        raise ValueError(f"Thiếu đường dẫn bắt buộc {label} khi khởi chạy mTLS (RULE-S03).")
    resolved = Path(path_value).expanduser()
    if not resolved.is_file():
        raise FileNotFoundError(f"Không tìm thấy tệp {label}: {resolved}")
    return str(resolved)


class MtlsUvicornServer(uvicorn.Server):
    """Mở rộng uvicorn.Server để khóa cứng minimum TLS version (>= TLS 1.3) sau khi nạp SSL."""

    def __init__(
        self,
        config: uvicorn.Config,
        *,
        min_tls_version: ssl.TLSVersion = ssl.TLSVersion.TLSv1_3,
    ) -> None:
        super().__init__(config)
        self._min_tls_version = min_tls_version

    async def startup(self, sockets: list[Any] | None = None) -> None:
        if not self.config.loaded:
            self.config.load()
        # Khóa chặt TLS cũ (< 1.2) và ưu tiên/ép TLS 1.3 trên kênh nội bộ Backend <-> AI (RULE-S03)
        if self.config.ssl is None:
            raise RuntimeError(
                "SSLContext chưa được khởi tạo trong Uvicorn config "
                "— từ chối khởi chạy không có mTLS (RULE-S03)."
            )
        self.config.ssl.minimum_version = self._min_tls_version
        self.config.ssl.verify_mode = ssl.CERT_REQUIRED
        await super().startup(sockets=sockets)


def create_mtls_server(
    app: Any = "app.main:app",
    *,
    host: str | None = None,
    port: int | None = None,
    ssl_certfile: str | None = None,
    ssl_keyfile: str | None = None,
    ssl_ca_certs: str | None = None,
    ssl_cert_reqs: int | None = None,
    min_tls_version: ssl.TLSVersion = ssl.TLSVersion.TLSv1_3,
    log_level: str = "info",
) -> MtlsUvicornServer:
    effective_certfile = settings.ssl_certfile if ssl_certfile is None else ssl_certfile
    effective_keyfile = settings.ssl_keyfile if ssl_keyfile is None else ssl_keyfile
    effective_ca_certs = settings.ssl_ca_certs if ssl_ca_certs is None else ssl_ca_certs
    effective_host = settings.ai_service_host if host is None else host

    certfile = _require_existing_file(effective_certfile, "SSL_CERTFILE")
    keyfile = _require_existing_file(effective_keyfile, "SSL_KEYFILE")
    ca_certs = _require_existing_file(effective_ca_certs, "SSL_CA_CERTS")

    effective_reqs = settings.ssl_cert_reqs if ssl_cert_reqs is None else ssl_cert_reqs
    if effective_reqs != int(ssl.CERT_REQUIRED):
        raise ValueError(
            "mTLS bắt buộc ssl_cert_reqs=2 (ssl.CERT_REQUIRED) để từ chối client thiếu chứng chỉ."
        )

    config = uvicorn.Config(
        app=app,
        host=effective_host,
        port=settings.ai_service_port if port is None else port,
        ssl_version=ssl.PROTOCOL_TLS_SERVER,
        ssl_certfile=certfile,
        ssl_keyfile=keyfile,
        ssl_ca_certs=ca_certs,
        ssl_cert_reqs=ssl.CERT_REQUIRED,
        log_level=log_level,
    )
    return MtlsUvicornServer(config, min_tls_version=min_tls_version)


def _parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Chạy ViKids AI Service với mTLS (TLS 1.3).")
    parser.add_argument("--host", default=settings.ai_service_host)
    parser.add_argument("--port", type=int, default=settings.ai_service_port)
    parser.add_argument("--ssl-certfile", default=settings.ssl_certfile)
    parser.add_argument("--ssl-keyfile", default=settings.ssl_keyfile)
    parser.add_argument("--ssl-ca-certs", default=settings.ssl_ca_certs)
    parser.add_argument("--ssl-cert-reqs", type=int, default=settings.ssl_cert_reqs)
    parser.add_argument(
        "--min-tls",
        choices=("1.2", "1.3"),
        default="1.3",
        help="Phiên bản TLS tối thiểu (mặc định 1.3 theo RULE-S03).",
    )
    return parser.parse_args()


def main() -> None:
    args = _parse_args()
    min_tls = ssl.TLSVersion.TLSv1_3 if args.min_tls == "1.3" else ssl.TLSVersion.TLSv1_2
    server = create_mtls_server(
        app="app.main:app",
        host=args.host,
        port=args.port,
        ssl_certfile=args.ssl_certfile,
        ssl_keyfile=args.ssl_keyfile,
        ssl_ca_certs=args.ssl_ca_certs,
        ssl_cert_reqs=args.ssl_cert_reqs,
        min_tls_version=min_tls,
    )
    server.run()


if __name__ == "__main__":
    main()
