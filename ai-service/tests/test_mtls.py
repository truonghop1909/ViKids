from __future__ import annotations

import asyncio
import os
import shutil
import socket
import ssl
import subprocess
import tempfile
import threading
import time
from collections.abc import Generator
from pathlib import Path
from typing import Any

import httpx
import pytest
import uvicorn

from app.config import settings
from app.main import REQUEST_ID_HEADER, app
from run_mtls import MtlsUvicornServer, create_mtls_server


class _CountingAsgiApp:
    """ASGI wrapper nhẹ chỉ dùng trong test để đếm số request thực sự chạm vào FastAPI."""

    def __init__(self, inner_app: Any) -> None:
        self._inner_app = inner_app
        self._lock = threading.Lock()
        self._http_hits = 0

    @property
    def http_hits(self) -> int:
        with self._lock:
            return self._http_hits

    def reset(self) -> None:
        with self._lock:
            self._http_hits = 0

    async def __call__(self, scope: dict[str, Any], receive: Any, send: Any) -> None:
        if scope.get("type") == "http":
            with self._lock:
                self._http_hits += 1
        await self._inner_app(scope, receive, send)


def _resolve_openssl() -> str:
    found = shutil.which("openssl")
    if found:
        return found
    for candidate in (
        r"C:\Program Files\Git\usr\bin\openssl.exe",
        r"C:\Program Files (x86)\Git\usr\bin\openssl.exe",
    ):
        if Path(candidate).is_file():
            return candidate
    pytest.fail("Không tìm thấy openssl trong PATH hoặc Git for Windows để chạy test mTLS.")


def _run_openssl(openssl_bin: str, args: list[str]) -> None:
    env = os.environ.copy()
    env["MSYS_NO_PATHCONV"] = "1"
    proc = subprocess.run(
        [openssl_bin, *args],
        capture_output=True,
        text=True,
        env=env,
        check=False,
    )
    if proc.returncode != 0:
        raise RuntimeError(f"OpenSSL failed ({args}): {proc.stderr or proc.stdout}")


def _generate_test_pki(tmp_path: Path) -> dict[str, Path]:
    openssl = _resolve_openssl()

    ca_ext = tmp_path / "ca.cnf"
    ca_ext.write_text(
        "[req]\n"
        "distinguished_name = dn\n"
        "x509_extensions = v3_ca\n"
        "prompt = no\n"
        "[dn]\n"
        "CN = ViKids Test Internal CA\n"
        "[v3_ca]\n"
        "basicConstraints = critical, CA:TRUE, pathlen:0\n"
        "keyUsage = critical, keyCertSign, cRLSign\n",
        encoding="utf-8",
    )
    server_ext = tmp_path / "server.cnf"
    server_ext.write_text(
        "basicConstraints = critical, CA:FALSE\n"
        "keyUsage = critical, digitalSignature, keyEncipherment\n"
        "extendedKeyUsage = serverAuth\n"
        "subjectAltName = DNS:ai-service,DNS:localhost,IP:127.0.0.1\n",
        encoding="utf-8",
    )
    client_ext = tmp_path / "client.cnf"
    client_ext.write_text(
        "basicConstraints = critical, CA:FALSE\n"
        "keyUsage = critical, digitalSignature\n"
        "extendedKeyUsage = clientAuth\n",
        encoding="utf-8",
    )

    # 1. Internal CA hợp lệ
    ca_key = tmp_path / "ca.key"
    ca_crt = tmp_path / "ca.crt"
    _run_openssl(openssl, ["genrsa", "-out", str(ca_key), "2048"])
    _run_openssl(
        openssl,
        [
            "req", "-x509", "-new", "-nodes",
            "-key", str(ca_key),
            "-sha256", "-days", "2",
            "-config", str(ca_ext),
            "-out", str(ca_crt),
        ],
    )

    # 2. Server cert AI Service (SAN: ai-service, localhost, 127.0.0.1)
    server_key = tmp_path / "ai-service.key"
    server_csr = tmp_path / "ai-service.csr"
    server_crt = tmp_path / "ai-service.crt"
    _run_openssl(openssl, ["genrsa", "-out", str(server_key), "2048"])
    _run_openssl(
        openssl,
        [
            "req", "-new",
            "-key", str(server_key),
            "-subj", "/CN=ai-service",
            "-out", str(server_csr),
        ],
    )
    _run_openssl(
        openssl,
        [
            "x509", "-req",
            "-in", str(server_csr),
            "-CA", str(ca_crt),
            "-CAkey", str(ca_key),
            "-CAcreateserial",
            "-out", str(server_crt),
            "-days", "2", "-sha256",
            "-extfile", str(server_ext),
        ],
    )

    # 3. Client cert Backend hợp lệ ký bởi Internal CA
    client_key = tmp_path / "backend.key"
    client_csr = tmp_path / "backend.csr"
    client_crt = tmp_path / "backend.crt"
    _run_openssl(openssl, ["genrsa", "-out", str(client_key), "2048"])
    _run_openssl(
        openssl,
        [
            "req", "-new",
            "-key", str(client_key),
            "-subj", "/CN=vikids-backend",
            "-out", str(client_csr),
        ],
    )
    _run_openssl(
        openssl,
        [
            "x509", "-req",
            "-in", str(client_csr),
            "-CA", str(ca_crt),
            "-CAkey", str(ca_key),
            "-CAcreateserial",
            "-out", str(client_crt),
            "-days", "2", "-sha256",
            "-extfile", str(client_ext),
        ],
    )

    # 4. Rogue CA & Rogue Client cert (không nằm trong truststore của AI Service)
    rogue_ca_ext = tmp_path / "rogue-ca.cnf"
    rogue_ca_ext.write_text(
        "[req]\n"
        "distinguished_name = dn\n"
        "x509_extensions = v3_ca\n"
        "prompt = no\n"
        "[dn]\n"
        "CN = Rogue Untrusted CA\n"
        "[v3_ca]\n"
        "basicConstraints = critical, CA:TRUE, pathlen:0\n"
        "keyUsage = critical, keyCertSign, cRLSign\n",
        encoding="utf-8",
    )
    rogue_ca_key = tmp_path / "rogue-ca.key"
    rogue_ca_crt = tmp_path / "rogue-ca.crt"
    _run_openssl(openssl, ["genrsa", "-out", str(rogue_ca_key), "2048"])
    _run_openssl(
        openssl,
        [
            "req", "-x509", "-new", "-nodes",
            "-key", str(rogue_ca_key),
            "-sha256", "-days", "2",
            "-config", str(rogue_ca_ext),
            "-out", str(rogue_ca_crt),
        ],
    )

    rogue_client_key = tmp_path / "rogue-backend.key"
    rogue_client_csr = tmp_path / "rogue-backend.csr"
    rogue_client_crt = tmp_path / "rogue-backend.crt"
    _run_openssl(openssl, ["genrsa", "-out", str(rogue_client_key), "2048"])
    _run_openssl(
        openssl,
        [
            "req", "-new",
            "-key", str(rogue_client_key),
            "-subj", "/CN=rogue-client",
            "-out", str(rogue_client_csr),
        ],
    )
    _run_openssl(
        openssl,
        [
            "x509", "-req",
            "-in", str(rogue_client_csr),
            "-CA", str(rogue_ca_crt),
            "-CAkey", str(rogue_ca_key),
            "-CAcreateserial",
            "-out", str(rogue_client_crt),
            "-days", "2", "-sha256",
            "-extfile", str(client_ext),
        ],
    )

    return {
        "ca_crt": ca_crt,
        "server_crt": server_crt,
        "server_key": server_key,
        "client_crt": client_crt,
        "client_key": client_key,
        "rogue_client_crt": rogue_client_crt,
        "rogue_client_key": rogue_client_key,
    }


def _find_free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


def _client_ssl_context(
    ca_crt: Path,
    client_crt: Path | None = None,
    client_key: Path | None = None,
) -> ssl.SSLContext:
    ctx = ssl.create_default_context(cafile=str(ca_crt))
    ctx.minimum_version = ssl.TLSVersion.TLSv1_3
    if client_crt is not None and client_key is not None:
        ctx.load_cert_chain(certfile=str(client_crt), keyfile=str(client_key))
    return ctx


@pytest.fixture(scope="module")
def mtls_server() -> Generator[dict[str, object]]:
    # Tạo thư mục tạm trong OS temp (ngoài repo) để chạy xanh 100% trên cả Windows và CI
    with tempfile.TemporaryDirectory(prefix="vikids-mtls-") as tmp_dir:
        tmp_path = Path(tmp_dir)
        pki = _generate_test_pki(tmp_path)
        port = _find_free_port()
        counting_app = _CountingAsgiApp(app)

        server = create_mtls_server(
            app=counting_app,
            host="127.0.0.1",
            port=port,
            ssl_certfile=str(pki["server_crt"]),
            ssl_keyfile=str(pki["server_key"]),
            ssl_ca_certs=str(pki["ca_crt"]),
            ssl_cert_reqs=int(ssl.CERT_REQUIRED),
            min_tls_version=ssl.TLSVersion.TLSv1_3,
            log_level="error",
        )
        server.install_signal_handlers = lambda: None  # type: ignore[method-assign]

        thread = threading.Thread(target=server.run, daemon=True)
        thread.start()

        deadline = time.monotonic() + 10.0
        while not server.started:
            if not thread.is_alive():
                pytest.fail("Uvicorn mTLS server dừng đột ngột trước khi sẵn sàng.")
            if time.monotonic() > deadline:
                pytest.fail("Quá thời gian chờ Uvicorn mTLS server khởi động.")
            time.sleep(0.05)

        try:
            yield {
                "base_url": f"https://127.0.0.1:{port}",
                "port": port,
                "pki": pki,
                "counter": counting_app,
            }
        finally:
            server.should_exit = True
            thread.join(timeout=5.0)


def test_mtls_valid_client_cert_and_token_succeeds_over_tls13(
    mtls_server: dict[str, object],
) -> None:
    base_url = str(mtls_server["base_url"])
    port = int(mtls_server["port"])  # type: ignore[arg-type]
    pki: dict[str, Path] = mtls_server["pki"]  # type: ignore[assignment]
    counter: _CountingAsgiApp = mtls_server["counter"]  # type: ignore[assignment]
    counter.reset()

    ctx = _client_ssl_context(pki["ca_crt"], pki["client_crt"], pki["client_key"])

    # Xác minh bắt tay thương lượng đúng TLSv1.3
    with socket.create_connection(("127.0.0.1", port), timeout=5.0) as raw_sock:
        with ctx.wrap_socket(raw_sock, server_hostname="127.0.0.1") as tls_sock:
            assert tls_sock.version() == "TLSv1.3"

    with httpx.Client(base_url=base_url, verify=ctx, timeout=5.0) as client:
        health_req_id = "req-mtls-health-001"
        health_resp = client.get("/health", headers={REQUEST_ID_HEADER: health_req_id})
        assert health_resp.status_code == 200
        assert health_resp.headers.get(REQUEST_ID_HEADER) == health_req_id
        assert health_resp.json()["status"] == "ready"

        mod_req_id = "req-mtls-moderate-001"
        mod_resp = client.post(
            "/api/v1/moderate/text",
            json={
                "schema_version": "1.0",
                "request_id": mod_req_id,
                "entity_type": "POST",
                "content_id": "post-mtls-1",
                "content_revision": 1,
                "text": "Hôm nay lớp mình cùng nhau đọc sách rất vui.",
            },
            headers={
                "Authorization": f"Bearer {settings.ai_service_token}",
                REQUEST_ID_HEADER: mod_req_id,
            },
        )
        assert mod_resp.status_code == 200
        assert mod_resp.headers.get(REQUEST_ID_HEADER) == mod_req_id
        body = mod_resp.json()
        assert body["decision_authority"] == "advisory"
        assert body["ai_label"] == "CLEAN"

    assert counter.http_hits == 2


def test_mtls_rejects_client_without_certificate_at_tls_layer(
    mtls_server: dict[str, object],
) -> None:
    base_url = str(mtls_server["base_url"])
    pki: dict[str, Path] = mtls_server["pki"]  # type: ignore[assignment]
    counter: _CountingAsgiApp = mtls_server["counter"]  # type: ignore[assignment]
    counter.reset()

    # Chỉ tin cậy CA của server, KHÔNG gửi client certificate
    ctx = _client_ssl_context(pki["ca_crt"])
    with httpx.Client(base_url=base_url, verify=ctx, timeout=5.0) as client:
        with pytest.raises(
            (
                ssl.SSLError,
                httpx.ConnectError,
                httpx.ReadError,
                httpx.WriteError,
                httpx.RemoteProtocolError,
            )
        ):
            client.get("/health")

    # Request bị chặn ở tầng TLS handshake, số lần chạm vào FastAPI bằng 0
    assert counter.http_hits == 0


def test_mtls_rejects_client_cert_signed_by_untrusted_ca_at_tls_layer(
    mtls_server: dict[str, object],
) -> None:
    base_url = str(mtls_server["base_url"])
    pki: dict[str, Path] = mtls_server["pki"]  # type: ignore[assignment]
    counter: _CountingAsgiApp = mtls_server["counter"]  # type: ignore[assignment]
    counter.reset()

    # Gửi client certificate ký bởi Rogue CA không nằm trong truststore của AI Service
    ctx = _client_ssl_context(
        pki["ca_crt"],
        pki["rogue_client_crt"],
        pki["rogue_client_key"],
    )
    with httpx.Client(base_url=base_url, verify=ctx, timeout=5.0) as client:
        with pytest.raises(
            (
                ssl.SSLError,
                httpx.ConnectError,
                httpx.ReadError,
                httpx.WriteError,
                httpx.RemoteProtocolError,
            )
        ):
            client.get("/health")

    # Request bị chặn ở tầng TLS handshake, số lần chạm vào FastAPI bằng 0
    assert counter.http_hits == 0


def test_mtls_valid_client_cert_with_invalid_token_returns_401(
    mtls_server: dict[str, object],
) -> None:
    base_url = str(mtls_server["base_url"])
    pki: dict[str, Path] = mtls_server["pki"]  # type: ignore[assignment]
    counter: _CountingAsgiApp = mtls_server["counter"]  # type: ignore[assignment]
    counter.reset()

    ctx = _client_ssl_context(pki["ca_crt"], pki["client_crt"], pki["client_key"])
    payload = {
        "schema_version": "1.0",
        "request_id": "req-mtls-bad-token-001",
        "entity_type": "POST",
        "content_id": "post-mtls-unauth",
        "content_revision": 1,
        "text": "Xin chào các bạn!",
    }

    with httpx.Client(base_url=base_url, verify=ctx, timeout=5.0) as client:
        bad_token_resp = client.post(
            "/api/v1/moderate/text",
            json=payload,
            headers={
                "Authorization": "Bearer wrong-internal-token",
                REQUEST_ID_HEADER: "req-mtls-bad-token-001",
            },
        )
        assert bad_token_resp.status_code == 401
        assert bad_token_resp.headers.get(REQUEST_ID_HEADER) == "req-mtls-bad-token-001"

        missing_token_resp = client.post("/api/v1/moderate/text", json=payload)
        assert missing_token_resp.status_code == 401
        assert missing_token_resp.headers.get(REQUEST_ID_HEADER)

    assert counter.http_hits == 2


def test_create_mtls_server_fails_closed_on_invalid_config(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    with tempfile.TemporaryDirectory(prefix="vikids-mtls-cfg-") as tmp_dir:
        tmp_path = Path(tmp_dir)
        dummy = tmp_path / "dummy.pem"
        dummy.write_text("dummy", encoding="utf-8")

        # Giả lập môi trường dev đã cấu hình sẵn SSL_* trong .env: truyền rõ "" vẫn phải fail-closed
        monkeypatch.setattr(settings, "ssl_certfile", str(dummy))
        monkeypatch.setattr(settings, "ssl_keyfile", str(dummy))
        monkeypatch.setattr(settings, "ssl_ca_certs", str(dummy))

        with pytest.raises(ValueError, match="SSL_CERTFILE"):
            create_mtls_server(
                ssl_certfile="",
                ssl_keyfile=str(dummy),
                ssl_ca_certs=str(dummy),
            )

        with pytest.raises(ValueError, match="SSL_KEYFILE"):
            create_mtls_server(
                ssl_certfile=str(dummy),
                ssl_keyfile="",
                ssl_ca_certs=str(dummy),
            )

        with pytest.raises(ValueError, match="SSL_CA_CERTS"):
            create_mtls_server(
                ssl_certfile=str(dummy),
                ssl_keyfile=str(dummy),
                ssl_ca_certs="",
            )

        with pytest.raises(FileNotFoundError):
            create_mtls_server(
                ssl_certfile=str(tmp_path / "missing.crt"),
                ssl_keyfile=str(dummy),
                ssl_ca_certs=str(dummy),
            )

        with pytest.raises(ValueError, match="ssl_cert_reqs=2"):
            create_mtls_server(
                ssl_certfile=str(dummy),
                ssl_keyfile=str(dummy),
                ssl_ca_certs=str(dummy),
                ssl_cert_reqs=int(ssl.CERT_OPTIONAL),
            )


def test_mtls_uvicorn_server_startup_fails_closed_when_ssl_context_missing() -> None:
    plain_config = uvicorn.Config(app=app, host="127.0.0.1", port=_find_free_port())
    server = MtlsUvicornServer(plain_config)

    with pytest.raises(RuntimeError, match="SSLContext"):
        asyncio.run(server.startup())
