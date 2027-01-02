#!/usr/bin/env bash
# Sinh bộ chứng chỉ Internal CA và mTLS (TLS 1.3) cục bộ cho kênh nội bộ ViKids Backend (:8080) <-> AI Service (:8000).
# Tuân thủ RULE-S03: đầu ra mặc định lưu vào ./certs (đã đưa vào .gitignore — TUYỆT ĐỐI KHÔNG commit).
#
# Cách dùng:
#   ./scripts/generate-mtls-certs.sh [OUTPUT_DIR]
# Biến môi trường tùy chọn:
#   MTLS_OUTPUT_DIR, AI_MTLS_KEY_STORE_PASSWORD, AI_MTLS_TRUST_STORE_PASSWORD, MTLS_CERT_DAYS, MTLS_CA_DAYS

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

OUTPUT_DIR="${1:-${MTLS_OUTPUT_DIR:-${REPO_ROOT}/certs}}"
KEYSTORE_PASSWORD="${AI_MTLS_KEY_STORE_PASSWORD:-vikids-mtls-keystore-dev-change-me}"
TRUSTSTORE_PASSWORD="${AI_MTLS_TRUST_STORE_PASSWORD:-vikids-mtls-truststore-dev-change-me}"
DAYS="${MTLS_CERT_DAYS:-825}"
CA_DAYS="${MTLS_CA_DAYS:-3650}"

if ! command -v openssl >/dev/null 2>&1; then
  echo "ERROR: Khong tim thay 'openssl' trong PATH. Vui long cai dat OpenSSL va thu lai." >&2
  exit 1
fi

KEYTOOL_BIN=""
if command -v keytool >/dev/null 2>&1; then
  KEYTOOL_BIN="$(command -v keytool)"
elif [ -n "${JAVA_HOME:-}" ] && [ -x "${JAVA_HOME}/bin/keytool" ]; then
  KEYTOOL_BIN="${JAVA_HOME}/bin/keytool"
fi

mkdir -p "${OUTPUT_DIR}"
OUTPUT_DIR="$(cd "${OUTPUT_DIR}" && pwd)"

echo "[ViKids mTLS] OpenSSL: $(command -v openssl)"
if [ -n "${KEYTOOL_BIN}" ]; then
  echo "[ViKids mTLS] Keytool: ${KEYTOOL_BIN}"
else
  echo "[ViKids mTLS] Keytool khong co trong PATH/JAVA_HOME; se dung OpenSSL -jdktrust cho truststore.p12"
fi
echo "[ViKids mTLS] Thu muc dau ra: ${OUTPUT_DIR}"

TEMP_DIR="$(mktemp -d)"
trap 'rm -rf "${TEMP_DIR}"' EXIT

cat > "${TEMP_DIR}/ca-ext.cnf" <<'EOF'
[req]
distinguished_name = dn
x509_extensions = v3_ca
prompt = no

[dn]
C = VN
O = ViKids Platform
CN = ViKids Internal CA

[v3_ca]
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid:always,issuer
basicConstraints = critical, CA:TRUE, pathlen:0
keyUsage = critical, keyCertSign, cRLSign
EOF

cat > "${TEMP_DIR}/server-req.cnf" <<'EOF'
[req]
distinguished_name = dn
prompt = no

[dn]
C = VN
O = ViKids Platform
CN = ai-service
EOF

cat > "${TEMP_DIR}/server-ext.cnf" <<'EOF'
basicConstraints = critical, CA:FALSE
keyUsage = critical, digitalSignature, keyEncipherment
extendedKeyUsage = serverAuth
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid,issuer
subjectAltName = DNS:ai-service,DNS:localhost,IP:127.0.0.1
EOF

cat > "${TEMP_DIR}/client-req.cnf" <<'EOF'
[req]
distinguished_name = dn
prompt = no

[dn]
C = VN
O = ViKids Platform
CN = vikids-backend
EOF

cat > "${TEMP_DIR}/client-ext.cnf" <<'EOF'
basicConstraints = critical, CA:FALSE
keyUsage = critical, digitalSignature
extendedKeyUsage = clientAuth
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid,issuer
EOF

CA_KEY="${OUTPUT_DIR}/ca.key"
CA_CRT="${OUTPUT_DIR}/ca.crt"
CA_SRL="${TEMP_DIR}/ca.srl"

SERVER_KEY="${OUTPUT_DIR}/ai-service.key"
SERVER_CSR="${TEMP_DIR}/ai-service.csr"
SERVER_CRT="${OUTPUT_DIR}/ai-service.crt"

CLIENT_KEY="${OUTPUT_DIR}/backend.key"
CLIENT_CSR="${TEMP_DIR}/backend.csr"
CLIENT_CRT="${OUTPUT_DIR}/backend.crt"

BACKEND_KEYSTORE="${OUTPUT_DIR}/backend-keystore.p12"
TRUSTSTORE="${OUTPUT_DIR}/truststore.p12"

# 1. Sinh Internal CA (RSA 4096, basicConstraints=CA:TRUE)
openssl genrsa -out "${CA_KEY}" 4096
openssl req -x509 -new -nodes \
  -key "${CA_KEY}" \
  -sha256 \
  -days "${CA_DAYS}" \
  -config "${TEMP_DIR}/ca-ext.cnf" \
  -out "${CA_CRT}"

# 2. Sinh Server cert cho AI Service (EKU=serverAuth, SAN bat buoc theo RULE-S03)
openssl genrsa -out "${SERVER_KEY}" 2048
openssl req -new \
  -key "${SERVER_KEY}" \
  -config "${TEMP_DIR}/server-req.cnf" \
  -out "${SERVER_CSR}"
openssl x509 -req \
  -in "${SERVER_CSR}" \
  -CA "${CA_CRT}" \
  -CAkey "${CA_KEY}" \
  -CAcreateserial \
  -CAserial "${CA_SRL}" \
  -out "${SERVER_CRT}" \
  -days "${DAYS}" \
  -sha256 \
  -extfile "${TEMP_DIR}/server-ext.cnf"

# 3. Sinh Client cert cho Core Backend (EKU=clientAuth, CN=vikids-backend)
openssl genrsa -out "${CLIENT_KEY}" 2048
openssl req -new \
  -key "${CLIENT_KEY}" \
  -config "${TEMP_DIR}/client-req.cnf" \
  -out "${CLIENT_CSR}"
openssl x509 -req \
  -in "${CLIENT_CSR}" \
  -CA "${CA_CRT}" \
  -CAkey "${CA_KEY}" \
  -CAcreateserial \
  -CAserial "${CA_SRL}" \
  -out "${CLIENT_CRT}" \
  -days "${DAYS}" \
  -sha256 \
  -extfile "${TEMP_DIR}/client-ext.cnf"

# 4. Dong goi PKCS12 Keystore cho Spring Boot (chua backend.crt + backend.key + chuoi ca.crt)
rm -f "${BACKEND_KEYSTORE}"
openssl pkcs12 -export \
  -in "${CLIENT_CRT}" \
  -inkey "${CLIENT_KEY}" \
  -certfile "${CA_CRT}" \
  -name "vikids-backend" \
  -out "${BACKEND_KEYSTORE}" \
  -passout "pass:${KEYSTORE_PASSWORD}"

# 5. Dong goi PKCS12 Truststore chi chua ca.crt dang TrustedCertificateEntry tuong thich JDK 21 TrustManagerFactory
rm -f "${TRUSTSTORE}"
if [ -n "${KEYTOOL_BIN}" ]; then
  "${KEYTOOL_BIN}" -importcert -noprompt -trustcacerts \
    -alias "vikids-internal-ca" \
    -file "${CA_CRT}" \
    -keystore "${TRUSTSTORE}" \
    -storetype PKCS12 \
    -storepass "${TRUSTSTORE_PASSWORD}"
else
  # OpenSSL 3.2+ gan thuoc tinh oracleTrustedKeyUsage qua -jdktrust de JDK 21 TrustManagerFactory doc duoc
  openssl pkcs12 -export -nokeys \
    -in "${CA_CRT}" \
    -name "vikids-internal-ca" \
    -jdktrust anyExtendedKeyUsage \
    -out "${TRUSTSTORE}" \
    -passout "pass:${TRUSTSTORE_PASSWORD}"
fi

chmod 600 "${CA_KEY}" "${SERVER_KEY}" "${CLIENT_KEY}" "${BACKEND_KEYSTORE}" "${TRUSTSTORE}"

echo "[ViKids mTLS] Da sinh xong bo chung chi tai: ${OUTPUT_DIR}"
echo "  - CA:         ca.crt, ca.key"
echo "  - AI Server:  ai-service.crt, ai-service.key (SAN: DNS:ai-service, DNS:localhost, IP:127.0.0.1)"
echo "  - BE Client:  backend.crt, backend.key"
echo "  - Spring P12: backend-keystore.p12, truststore.p12"
echo "[ViKids mTLS] LUU Y: Thu muc certs/ da bi chan trong .gitignore — TUYET DOI KHONG commit vao Git."
