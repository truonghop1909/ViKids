<#
.SYNOPSIS
    Sinh bo chung chi Internal CA va mTLS (TLS 1.3) cuc bo cho kenh noi bo ViKids Backend (:8080) <-> AI Service (:8000).
.DESCRIPTION
    Thuc thi quy tac RULE-S03:
      - Internal CA: ca.key, ca.crt (basicConstraints=CA:TRUE)
      - Server cert (FastAPI): ai-service.key, ai-service.crt (EKU=serverAuth, SAN=DNS:ai-service,DNS:localhost,IP:127.0.0.1)
      - Client cert (Spring Boot): backend.key, backend.crt (EKU=clientAuth, CN=vikids-backend)
      - PKCS12 Keystore cho Spring Boot: backend-keystore.p12
      - PKCS12 Truststore cho Spring Boot (tuong thich JDK 21 TrustManagerFactory): truststore.p12

    Dau ra mac dinh nam trong ./certs (da dua vao .gitignore -- TUYET DOI KHONG commit).
.EXAMPLE
    .\scripts\generate-mtls-certs.ps1
.EXAMPLE
    .\scripts\generate-mtls-certs.ps1 -OutputDir .\certs -KeyStorePassword "changeit" -TrustStorePassword "changeit"
#>
[CmdletBinding()]
param(
    [string]$OutputDir = "",
    [string]$KeyStorePassword = "",
    [string]$TrustStorePassword = "",
    [int]$Days = 825,
    [int]$CaDays = 3650
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

function Resolve-OpenSslPath {
    $cmd = Get-Command openssl -ErrorAction SilentlyContinue
    if ($null -ne $cmd -and -not [string]::IsNullOrWhiteSpace($cmd.Source)) {
        return $cmd.Source
    }

    $candidates = @(
        "C:\Program Files\Git\usr\bin\openssl.exe",
        "C:\Program Files (x86)\Git\usr\bin\openssl.exe",
        "C:\Program Files\OpenSSL-Win64\bin\openssl.exe"
    )
    foreach ($candidate in $candidates) {
        if (Test-Path -LiteralPath $candidate) {
            return $candidate
        }
    }

    throw "Khong tim thay 'openssl' trong PATH hoac 'C:\Program Files\Git\usr\bin\openssl.exe'. Vui long cai Git for Windows hoac OpenSSL va thu lai."
}

function Resolve-KeytoolPath {
    $cmd = Get-Command keytool -ErrorAction SilentlyContinue
    if ($null -ne $cmd -and -not [string]::IsNullOrWhiteSpace($cmd.Source)) {
        return $cmd.Source
    }

    if (-not [string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
        $javaHomeKeytool = Join-Path $env:JAVA_HOME "bin\keytool.exe"
        if (Test-Path -LiteralPath $javaHomeKeytool) {
            return $javaHomeKeytool
        }
    }

    $jdkRoots = @(
        "C:\Program Files\Eclipse Adoptium",
        "C:\Program Files\Java"
    )
    foreach ($root in $jdkRoots) {
        if (Test-Path -LiteralPath $root) {
            $found = Get-ChildItem -Path $root -Filter "keytool.exe" -Recurse -ErrorAction SilentlyContinue | Select-Object -First 1
            if ($null -ne $found) {
                return $found.FullName
            }
        }
    }

    return $null
}

function Invoke-NativeTool {
    param(
        [Parameter(Mandatory = $true)][string]$Executable,
        [Parameter(Mandatory = $true)][string[]]$Arguments,
        [Parameter(Mandatory = $true)][string]$StepName
    )

    # Trong PowerShell 5.1, native tool (nhu openssl) ghi thong bao thuong ra stderr se bi nem loi neu ErrorActionPreference=Stop
    $prevPreference = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $output = & $Executable @Arguments 2>&1
        $exitCode = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prevPreference
    }

    if ($exitCode -ne 0) {
        $details = ($output | ForEach-Object { $_.ToString() }) -join [Environment]::NewLine
        throw "Loi tai buoc '$StepName' (exit=$exitCode):`n$details"
    }
}

function Write-Utf8NoBom {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][string]$Content
    )
    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($Path, $Content, $utf8NoBom)
}

$repoRoot = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($OutputDir)) {
    if (-not [string]::IsNullOrWhiteSpace($env:MTLS_OUTPUT_DIR)) {
        $OutputDir = $env:MTLS_OUTPUT_DIR
    } else {
        $OutputDir = Join-Path $repoRoot "certs"
    }
}

if ([string]::IsNullOrWhiteSpace($KeyStorePassword)) {
    if (-not [string]::IsNullOrWhiteSpace($env:AI_MTLS_KEY_STORE_PASSWORD)) {
        $KeyStorePassword = $env:AI_MTLS_KEY_STORE_PASSWORD
    } else {
        $KeyStorePassword = "vikids-mtls-keystore-dev-change-me"
    }
}

if ([string]::IsNullOrWhiteSpace($TrustStorePassword)) {
    if (-not [string]::IsNullOrWhiteSpace($env:AI_MTLS_TRUST_STORE_PASSWORD)) {
        $TrustStorePassword = $env:AI_MTLS_TRUST_STORE_PASSWORD
    } else {
        $TrustStorePassword = "vikids-mtls-truststore-dev-change-me"
    }
}

$openSsl = Resolve-OpenSslPath
$keytool = Resolve-KeytoolPath

if (-not (Test-Path -LiteralPath $OutputDir)) {
    New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null
}
$resolvedOutDir = (Resolve-Path -LiteralPath $OutputDir).Path

Write-Host "[ViKids mTLS] OpenSSL: $openSsl"
if ($null -ne $keytool) {
    Write-Host "[ViKids mTLS] Keytool: $keytool"
} else {
    Write-Host "[ViKids mTLS] Keytool khong co trong PATH/JAVA_HOME; se dung OpenSSL -jdktrust cho truststore.p12"
}
Write-Host "[ViKids mTLS] Thu muc dau ra: $resolvedOutDir"

$caKey = Join-Path $resolvedOutDir "ca.key"
$caCrt = Join-Path $resolvedOutDir "ca.crt"

$serverKey = Join-Path $resolvedOutDir "ai-service.key"
$serverCrt = Join-Path $resolvedOutDir "ai-service.crt"

$clientKey = Join-Path $resolvedOutDir "backend.key"
$clientCrt = Join-Path $resolvedOutDir "backend.crt"

$backendKeystore = Join-Path $resolvedOutDir "backend-keystore.p12"
$truststore = Join-Path $resolvedOutDir "truststore.p12"

$tempDir = Join-Path ([System.IO.Path]::GetTempPath()) ("vikids-mtls-" + [Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Path $tempDir -Force | Out-Null

# Dat toan bo tep trung gian CSR/SRL vao $tempDir de tu dong don trong finally khi loi giua chung
$caSrl = Join-Path $tempDir "ca.srl"
$serverCsr = Join-Path $tempDir "ai-service.csr"
$clientCsr = Join-Path $tempDir "backend.csr"

try {
    $caExtPath = Join-Path $tempDir "ca-ext.cnf"
    $serverReqPath = Join-Path $tempDir "server-req.cnf"
    $serverExtPath = Join-Path $tempDir "server-ext.cnf"
    $clientReqPath = Join-Path $tempDir "client-req.cnf"
    $clientExtPath = Join-Path $tempDir "client-ext.cnf"

    Write-Utf8NoBom -Path $caExtPath -Content @"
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
"@

    Write-Utf8NoBom -Path $serverReqPath -Content @"
[req]
distinguished_name = dn
prompt = no

[dn]
C = VN
O = ViKids Platform
CN = ai-service
"@

    Write-Utf8NoBom -Path $serverExtPath -Content @"
basicConstraints = critical, CA:FALSE
keyUsage = critical, digitalSignature, keyEncipherment
extendedKeyUsage = serverAuth
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid,issuer
subjectAltName = DNS:ai-service,DNS:localhost,IP:127.0.0.1
"@

    Write-Utf8NoBom -Path $clientReqPath -Content @"
[req]
distinguished_name = dn
prompt = no

[dn]
C = VN
O = ViKids Platform
CN = vikids-backend
"@

    Write-Utf8NoBom -Path $clientExtPath -Content @"
basicConstraints = critical, CA:FALSE
keyUsage = critical, digitalSignature
extendedKeyUsage = clientAuth
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid,issuer
"@

    # 1. Sinh Internal CA (RSA 4096, basicConstraints=CA:TRUE)
    Invoke-NativeTool -Executable $openSsl -StepName "Generate Internal CA key" -Arguments @(
        "genrsa", "-out", $caKey, "4096"
    )
    Invoke-NativeTool -Executable $openSsl -StepName "Generate Internal CA cert" -Arguments @(
        "req", "-x509", "-new", "-nodes",
        "-key", $caKey,
        "-sha256",
        "-days", $CaDays.ToString(),
        "-config", $caExtPath,
        "-out", $caCrt
    )

    # 2. Sinh Server cert cho AI Service (EKU=serverAuth, SAN bat buoc theo RULE-S03)
    Invoke-NativeTool -Executable $openSsl -StepName "Generate AI Service server key" -Arguments @(
        "genrsa", "-out", $serverKey, "2048"
    )
    Invoke-NativeTool -Executable $openSsl -StepName "Generate AI Service CSR" -Arguments @(
        "req", "-new",
        "-key", $serverKey,
        "-config", $serverReqPath,
        "-out", $serverCsr
    )
    Invoke-NativeTool -Executable $openSsl -StepName "Sign AI Service server cert" -Arguments @(
        "x509", "-req",
        "-in", $serverCsr,
        "-CA", $caCrt,
        "-CAkey", $caKey,
        "-CAcreateserial",
        "-CAserial", $caSrl,
        "-out", $serverCrt,
        "-days", $Days.ToString(),
        "-sha256",
        "-extfile", $serverExtPath
    )

    # 3. Sinh Client cert cho Core Backend (EKU=clientAuth, CN=vikids-backend)
    Invoke-NativeTool -Executable $openSsl -StepName "Generate Backend client key" -Arguments @(
        "genrsa", "-out", $clientKey, "2048"
    )
    Invoke-NativeTool -Executable $openSsl -StepName "Generate Backend client CSR" -Arguments @(
        "req", "-new",
        "-key", $clientKey,
        "-config", $clientReqPath,
        "-out", $clientCsr
    )
    Invoke-NativeTool -Executable $openSsl -StepName "Sign Backend client cert" -Arguments @(
        "x509", "-req",
        "-in", $clientCsr,
        "-CA", $caCrt,
        "-CAkey", $caKey,
        "-CAcreateserial",
        "-CAserial", $caSrl,
        "-out", $clientCrt,
        "-days", $Days.ToString(),
        "-sha256",
        "-extfile", $clientExtPath
    )

    # 4. Dong goi PKCS12 Keystore cho Spring Boot (chua backend.crt + backend.key + chuoi ca.crt)
    if (Test-Path -LiteralPath $backendKeystore) {
        Remove-Item -LiteralPath $backendKeystore -Force
    }
    Invoke-NativeTool -Executable $openSsl -StepName "Export backend-keystore.p12" -Arguments @(
        "pkcs12", "-export",
        "-in", $clientCrt,
        "-inkey", $clientKey,
        "-certfile", $caCrt,
        "-name", "vikids-backend",
        "-out", $backendKeystore,
        "-passout", "pass:$KeyStorePassword"
    )

    # 5. Dong goi PKCS12 Truststore chi chua ca.crt dang TrustedCertificateEntry tuong thich JDK 21 TrustManagerFactory
    if (Test-Path -LiteralPath $truststore) {
        Remove-Item -LiteralPath $truststore -Force
    }
    if ($null -ne $keytool) {
        Invoke-NativeTool -Executable $keytool -StepName "Create truststore.p12 via keytool" -Arguments @(
            "-importcert", "-noprompt", "-trustcacerts",
            "-alias", "vikids-internal-ca",
            "-file", $caCrt,
            "-keystore", $truststore,
            "-storetype", "PKCS12",
            "-storepass", $TrustStorePassword
        )
    } else {
        # OpenSSL 3.2+ gan thuoc tinh oracleTrustedKeyUsage qua -jdktrust de JDK 21 TrustManagerFactory doc duoc
        Invoke-NativeTool -Executable $openSsl -StepName "Create truststore.p12 via OpenSSL -jdktrust" -Arguments @(
            "pkcs12", "-export", "-nokeys",
            "-in", $caCrt,
            "-name", "vikids-internal-ca",
            "-jdktrust", "anyExtendedKeyUsage",
            "-out", $truststore,
            "-passout", "pass:$TrustStorePassword"
        )
    }

    Write-Host "[ViKids mTLS] Da sinh xong bo chung chi tai: $resolvedOutDir"
    Write-Host "  - CA:         ca.crt, ca.key"
    Write-Host "  - AI Server:  ai-service.crt, ai-service.key (SAN: DNS:ai-service, DNS:localhost, IP:127.0.0.1)"
    Write-Host "  - BE Client:  backend.crt, backend.key"
    Write-Host "  - Spring P12: backend-keystore.p12, truststore.p12"
    Write-Host "[ViKids mTLS] LUU Y: Thu muc certs/ da bi chan trong .gitignore -- TUYET DOI KHONG commit vao Git."
} finally {
    if (Test-Path -LiteralPath $tempDir) {
        Remove-Item -LiteralPath $tempDir -Recurse -Force
    }
}
