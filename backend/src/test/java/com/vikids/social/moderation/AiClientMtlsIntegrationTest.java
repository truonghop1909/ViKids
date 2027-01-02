package com.vikids.social.moderation;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import com.vikids.social.config.AiClientConfig;
import com.vikids.social.config.RequestIdFilter;
import com.vikids.social.config.ViKidsProperties;
import com.vikids.social.moderation.ModerationDtos.AiAdvisoryResponse;
import com.vikids.social.moderation.ModerationDtos.AiContextDto;
import com.vikids.social.moderation.ModerationDtos.AiModerationPayload;
import com.vikids.social.moderation.worker.AiModerationClient;
import com.vikids.social.moderation.worker.AiModerationClient.AiModerationException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.MDC;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.ResourceLoader;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// Kiểm thử tích hợp mTLS (TLS 1.3 — Internal CA) tự chủ không phụ thuộc file certs/ trong repo (RULE-S03)
class AiClientMtlsIntegrationTest {

    private static final String VALID_TOKEN = "vikids-mtls-test-internal-token-32-chars-min";
    private static final String STORE_PASSWORD = "vikids-test-p12-password";
    private static final ResourceLoader RESOURCE_LOADER = new DefaultResourceLoader();

    @TempDir
    static Path tempDir;

    private static Path serverKeystorePath;
    private static Path rogueServerKeystorePath;
    private static Path wrongSanServerKeystorePath;
    private static Path validClientKeystorePath;
    private static Path rogueClientKeystorePath;
    private static Path truststorePath;

    private static HttpsServer mtlsServer;
    private static String serverBaseUrl;

    private static final AtomicInteger handlerInvocations = new AtomicInteger(0);
    private static final AtomicReference<String> lastRequestId = new AtomicReference<>();
    private static final AtomicReference<String> lastTlsProtocol = new AtomicReference<>();

    @BeforeAll
    static void startMtlsServer() throws Exception {
        generateTemporaryPki(tempDir);

        SSLContext serverSslContext = buildServerSslContext(serverKeystorePath, truststorePath, STORE_PASSWORD);

        mtlsServer = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mtlsServer.setHttpsConfigurator(new HttpsConfigurator(serverSslContext) {
            @Override
            public void configure(HttpsParameters params) {
                SSLParameters sslParams = getSSLContext().getDefaultSSLParameters();
                sslParams.setProtocols(new String[]{"TLSv1.3"});
                // Bắt buộc xác thực chứng chỉ Client tương đương ssl.CERT_REQUIRED (--ssl-cert-reqs 2)
                sslParams.setNeedClientAuth(true);
                params.setSSLParameters(sslParams);
            }
        });

        mtlsServer.createContext("/health", exchange -> {
            handlerInvocations.incrementAndGet();
            captureRequestMetadata(exchange);
            String reqId = exchange.getRequestHeaders().getFirst(RequestIdFilter.HEADER_REQUEST_ID);
            if (reqId != null) {
                exchange.getResponseHeaders().set(RequestIdFilter.HEADER_REQUEST_ID, reqId);
            }
            sendJson(exchange, 200, """
                    {
                      "status": "ready",
                      "service": "vikids-ai-service",
                      "model_version": "mtls-test-stub-1.0",
                      "threshold": 0.41
                    }
                    """);
        });

        mtlsServer.createContext(AiModerationClient.PATH_MODERATE_TEXT, exchange -> {
            handlerInvocations.incrementAndGet();
            captureRequestMetadata(exchange);
            String reqId = exchange.getRequestHeaders().getFirst(RequestIdFilter.HEADER_REQUEST_ID);
            if (reqId != null) {
                exchange.getResponseHeaders().set(RequestIdFilter.HEADER_REQUEST_ID, reqId);
            }

            String authHeader = exchange.getRequestHeaders().getFirst(HttpHeaders.AUTHORIZATION);
            if (!isValidBearerToken(authHeader)) {
                sendJson(exchange, 401, "{\"detail\":\"Invalid internal AI service token\"}");
                return;
            }

            String effectiveReqId = reqId != null ? reqId : "generated-req-id";
            String responseJson = """
                    {
                      "schema_version": "1.0",
                      "request_id": "%s",
                      "content_id": "post-mtls-1",
                      "model_version": "mtls-test-stub-1.0",
                      "lexicon_version": "vi-lexicon-v1",
                      "threshold": 0.41,
                      "toxicity_score": 0.08,
                      "ai_label": "CLEAN",
                      "suggested_action": "ALLOW",
                      "decision_authority": "advisory",
                      "source_scores": {
                        "caption_or_text": 0.08,
                        "ocr": null,
                        "visual_nsfw": null,
                        "visual_violence": null
                      },
                      "extracted_media": [],
                      "signals": [],
                      "note": "Advisory only over mTLS TLS 1.3",
                      "analyzed_at": "2027-01-01T00:00:00Z"
                    }
                    """.formatted(effectiveReqId);
            sendJson(exchange, 200, responseJson);
        });

        mtlsServer.setExecutor(Executors.newCachedThreadPool());
        mtlsServer.start();
        serverBaseUrl = "https://127.0.0.1:" + mtlsServer.getAddress().getPort();
    }

    @AfterAll
    static void stopMtlsServer() {
        if (mtlsServer != null) {
            mtlsServer.stop(0);
        }
    }

    @BeforeEach
    void resetCounters() {
        handlerInvocations.set(0);
        lastRequestId.set(null);
        lastTlsProtocol.set(null);
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    // Kịch bản 1: Đủ Client cert hợp lệ + Truststore + đúng Bearer token -> 200 OK qua TLS 1.3 kèm X-Request-Id
    @Test
    void mtlsEnabled_validClientCertAndBearerToken_succeedsForHealthAndModerateWithRequestId() {
        ViKidsProperties properties = propertiesWithAi(
                serverBaseUrl,
                VALID_TOKEN,
                new ViKidsProperties.Ai.Mtls(
                        true,
                        validClientKeystorePath.toUri().toString(),
                        STORE_PASSWORD,
                        truststorePath.toUri().toString(),
                        STORE_PASSWORD
                )
        );
        RestClient restClient = AiClientConfig.buildAiRestClient(
                RestClient.builder(),
                properties.ai(),
                RESOURCE_LOADER
        );
        AiModerationClient client = new AiModerationClient(restClient, properties);

        String healthReqId = "req-mtls-health-001";
        MDC.put(RequestIdFilter.MDC_KEY, healthReqId);
        Map<String, Object> health = client.checkHealth();
        assertThat(health.get("status")).isEqualTo("ready");
        assertThat(lastRequestId.get()).isEqualTo(healthReqId);
        assertThat(lastTlsProtocol.get()).isEqualTo("TLSv1.3");

        String moderateReqId = "req-mtls-moderate-001";
        AiAdvisoryResponse response = client.moderate(samplePayload(moderateReqId), false);
        assertThat(response.decisionAuthority()).isEqualTo("advisory");
        assertThat(response.aiLabel()).isEqualTo("CLEAN");
        assertThat(response.requestId()).isEqualTo(moderateReqId);
        assertThat(lastRequestId.get()).isEqualTo(moderateReqId);
        assertThat(lastTlsProtocol.get()).isEqualTo("TLSv1.3");
        assertThat(handlerInvocations.get()).isEqualTo(2);
    }

    // Kịch bản 2: Client không gửi Client cert (chỉ tin CA server) -> bị từ chối ngay tầng TLS handshake, handler == 0
    @Test
    void mtlsEnabled_clientWithoutClientCert_rejectedAtTlsHandshakeBeforeAppHandler() throws Exception {
        KeyStore trustStore = loadPkcs12(truststorePath, STORE_PASSWORD);
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trustStore);

        SSLContext noClientCertContext = SSLContext.getInstance("TLSv1.3");
        noClientCertContext.init(null, tmf.getTrustManagers(), null);

        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(3))
                .sslContext(noClientCertContext)
                .sslParameters(AiClientConfig.buildMtlsSslParameters(noClientCertContext))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(5));

        RestClient restClient = RestClient.builder()
                .baseUrl(serverBaseUrl)
                .requestFactory(factory)
                .build();
        AiModerationClient client = new AiModerationClient(
                restClient,
                propertiesWithAi(serverBaseUrl, VALID_TOKEN, ViKidsProperties.Ai.Mtls.disabled())
        );

        assertThatThrownBy(() -> client.moderateText(samplePayload("req-no-cert")))
                .isInstanceOf(AiModerationException.class)
                .hasCauseInstanceOf(ResourceAccessException.class)
                .satisfies(ex -> assertThat(hasCauseAssignableTo(ex, IOException.class)).isTrue());

        // Yêu cầu không bao giờ chạm tới tầng handler ứng dụng
        assertThat(handlerInvocations.get()).isZero();
    }

    // Kịch bản 3: Client cert ký bởi CA lạ (untrusted-ca) -> bị từ chối ngay tầng TLS handshake, handler == 0
    @Test
    void mtlsEnabled_clientCertSignedByUntrustedCa_rejectedAtTlsHandshakeBeforeAppHandler() {
        ViKidsProperties properties = propertiesWithAi(
                serverBaseUrl,
                VALID_TOKEN,
                new ViKidsProperties.Ai.Mtls(
                        true,
                        rogueClientKeystorePath.toString(),
                        STORE_PASSWORD,
                        truststorePath.toString(),
                        STORE_PASSWORD
                )
        );
        RestClient restClient = AiClientConfig.buildAiRestClient(
                RestClient.builder(),
                properties.ai(),
                RESOURCE_LOADER
        );
        AiModerationClient client = new AiModerationClient(restClient, properties);

        assertThatThrownBy(() -> client.moderateText(samplePayload("req-rogue-ca")))
                .isInstanceOf(AiModerationException.class)
                .hasCauseInstanceOf(ResourceAccessException.class)
                .satisfies(ex -> assertThat(
                        hasCauseAssignableTo(ex, SSLException.class)
                                || hasCauseAssignableTo(ex, IOException.class)
                ).isTrue());

        // Yêu cầu không bao giờ chạm tới tầng handler ứng dụng
        assertThat(handlerInvocations.get()).isZero();
    }

    // Kịch bản 3b: Server dùng cert ký bởi CA lạ (rogueCaKeystore) -> AiClientConfig từ chối ở tầng TLS, handler == 0
    @Test
    void mtlsEnabled_serverCertSignedByUntrustedCa_rejectedAtTlsHandshakeBeforeAppHandler() throws Exception {
        AtomicInteger rogueServerHits = new AtomicInteger(0);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        HttpsServer rogueServer = startEphemeralMtlsServer(rogueServerKeystorePath, rogueServerHits, executor);
        try {
            String rogueServerUrl = "https://127.0.0.1:" + rogueServer.getAddress().getPort();
            ViKidsProperties properties = propertiesWithAi(
                    rogueServerUrl,
                    VALID_TOKEN,
                    new ViKidsProperties.Ai.Mtls(
                            true,
                            validClientKeystorePath.toUri().toString(),
                            STORE_PASSWORD,
                            truststorePath.toUri().toString(),
                            STORE_PASSWORD
                    )
            );
            RestClient restClient = AiClientConfig.buildAiRestClient(
                    RestClient.builder(),
                    properties.ai(),
                    RESOURCE_LOADER
            );
            AiModerationClient client = new AiModerationClient(restClient, properties);

            assertThatThrownBy(() -> client.moderateText(samplePayload("req-rogue-server-ca")))
                    .isInstanceOf(AiModerationException.class)
                    .hasCauseInstanceOf(ResourceAccessException.class)
                    .satisfies(ex -> assertThat(hasCauseAssignableTo(ex, SSLException.class)).isTrue());

            // Client từ chối chứng chỉ Server ký bởi CA lạ ngay tầng TLS handshake
            assertThat(rogueServerHits.get()).isZero();
        } finally {
            rogueServer.stop(0);
            executor.shutdownNow();
        }
    }

    // Kịch bản 3c: Server dùng cert ký bởi Internal CA hợp lệ nhưng sai SAN (không có IP:127.0.0.1) -> từ chối ở tầng TLS, handler == 0
    @Test
    void mtlsEnabled_serverCertWithWrongSan_rejectedAtTlsHandshakeBeforeAppHandler() throws Exception {
        AtomicInteger wrongSanServerHits = new AtomicInteger(0);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        HttpsServer wrongSanServer = startEphemeralMtlsServer(wrongSanServerKeystorePath, wrongSanServerHits, executor);
        try {
            String wrongSanServerUrl = "https://127.0.0.1:" + wrongSanServer.getAddress().getPort();
            ViKidsProperties properties = propertiesWithAi(
                    wrongSanServerUrl,
                    VALID_TOKEN,
                    new ViKidsProperties.Ai.Mtls(
                            true,
                            validClientKeystorePath.toUri().toString(),
                            STORE_PASSWORD,
                            truststorePath.toUri().toString(),
                            STORE_PASSWORD
                    )
            );
            RestClient restClient = AiClientConfig.buildAiRestClient(
                    RestClient.builder(),
                    properties.ai(),
                    RESOURCE_LOADER
            );
            AiModerationClient client = new AiModerationClient(restClient, properties);

            assertThatThrownBy(() -> client.moderateText(samplePayload("req-wrong-san-server")))
                    .isInstanceOf(AiModerationException.class)
                    .hasCauseInstanceOf(ResourceAccessException.class)
                    .satisfies(ex -> assertThat(hasCauseAssignableTo(ex, SSLException.class)).isTrue());

            // setEndpointIdentificationAlgorithm("HTTPS") từ chối SAN không khớp 127.0.0.1 ngay tầng TLS
            assertThat(wrongSanServerHits.get()).isZero();
        } finally {
            wrongSanServer.stop(0);
            executor.shutdownNow();
        }
    }

    // Kịch bản 4: Client cert hợp lệ nhưng sai AI_SERVICE_TOKEN -> qua TLS nhưng bị chặn 401 UNAUTHORIZED (Defense in Depth)
    @Test
    void mtlsEnabled_validClientCertWithInvalidToken_passesTlsAndReturns401Unauthorized() {
        ViKidsProperties properties = propertiesWithAi(
                serverBaseUrl,
                "wrong-internal-ai-service-token-32chars",
                new ViKidsProperties.Ai.Mtls(
                        true,
                        validClientKeystorePath.toUri().toString(),
                        STORE_PASSWORD,
                        truststorePath.toUri().toString(),
                        STORE_PASSWORD
                )
        );
        RestClient restClient = AiClientConfig.buildAiRestClient(
                RestClient.builder(),
                properties.ai(),
                RESOURCE_LOADER
        );
        AiModerationClient client = new AiModerationClient(restClient, properties);

        assertThatThrownBy(() -> client.moderateText(samplePayload("req-bad-token")))
                .isInstanceOf(AiModerationException.class)
                .hasMessageContaining("HTTP 401")
                .hasCauseInstanceOf(RestClientResponseException.class)
                .satisfies(ex -> {
                    AiModerationException aiEx = (AiModerationException) ex;
                    assertThat(aiEx.isRetryable()).isFalse();
                    RestClientResponseException httpEx = (RestClientResponseException) aiEx.getCause();
                    assertThat(httpEx.getStatusCode().value()).isEqualTo(401);
                });

        // Qua được bắt tay TLS và bị chặn đúng tại tầng xác thực Bearer token
        assertThat(handlerInvocations.get()).isEqualTo(1);
    }

    // Kịch bản 5: Fail-closed khi cấu hình mTLS sai (http://, thiếu keystore/truststore, sai mật khẩu)
    @Test
    void aiClientConfig_mtlsEnabled_failsClosedOnHttpUrlMissingFilesOrWrongPassword() {
        // 5a. baseUrl là http:// khi bật mTLS -> từ chối ngay, cấm âm thầm fallback HTTP thường
        ViKidsProperties.Ai httpUrlAi = new ViKidsProperties.Ai(
                "http://127.0.0.1:8000",
                VALID_TOKEN,
                3000,
                15000,
                new ViKidsProperties.Ai.Mtls(
                        true,
                        validClientKeystorePath.toUri().toString(),
                        STORE_PASSWORD,
                        truststorePath.toUri().toString(),
                        STORE_PASSWORD
                )
        );
        assertThatThrownBy(() -> AiClientConfig.buildAiRestClient(RestClient.builder(), httpUrlAi, RESOURCE_LOADER))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("https://");

        // 5b. Thiếu tệp keystore
        ViKidsProperties.Ai missingKeystoreAi = new ViKidsProperties.Ai(
                serverBaseUrl,
                VALID_TOKEN,
                3000,
                15000,
                new ViKidsProperties.Ai.Mtls(
                        true,
                        tempDir.resolve("does-not-exist-keystore.p12").toUri().toString(),
                        STORE_PASSWORD,
                        truststorePath.toUri().toString(),
                        STORE_PASSWORD
                )
        );
        assertThatThrownBy(() -> AiClientConfig.buildAiRestClient(
                RestClient.builder(),
                missingKeystoreAi,
                RESOURCE_LOADER
        ))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("key-store");

        // 5c. Thiếu tệp truststore
        ViKidsProperties.Ai missingTruststoreAi = new ViKidsProperties.Ai(
                serverBaseUrl,
                VALID_TOKEN,
                3000,
                15000,
                new ViKidsProperties.Ai.Mtls(
                        true,
                        validClientKeystorePath.toUri().toString(),
                        STORE_PASSWORD,
                        tempDir.resolve("does-not-exist-truststore.p12").toUri().toString(),
                        STORE_PASSWORD
                )
        );
        assertThatThrownBy(() -> AiClientConfig.buildAiRestClient(
                RestClient.builder(),
                missingTruststoreAi,
                RESOURCE_LOADER
        ))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("trust-store");

        // 5d. Sai mật khẩu keystore (và không rò rỉ mật khẩu vào thông báo lỗi)
        String secretWrongPassword = "super-secret-wrong-password-123";
        ViKidsProperties.Ai wrongKeyPasswordAi = new ViKidsProperties.Ai(
                serverBaseUrl,
                VALID_TOKEN,
                3000,
                15000,
                new ViKidsProperties.Ai.Mtls(
                        true,
                        validClientKeystorePath.toUri().toString(),
                        secretWrongPassword,
                        truststorePath.toUri().toString(),
                        STORE_PASSWORD
                )
        );
        assertThatThrownBy(() -> AiClientConfig.buildAiRestClient(
                RestClient.builder(),
                wrongKeyPasswordAi,
                RESOURCE_LOADER
        ))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining(secretWrongPassword);

        // 5e. Sai mật khẩu truststore
        ViKidsProperties.Ai wrongTrustPasswordAi = new ViKidsProperties.Ai(
                serverBaseUrl,
                VALID_TOKEN,
                3000,
                15000,
                new ViKidsProperties.Ai.Mtls(
                        true,
                        validClientKeystorePath.toUri().toString(),
                        STORE_PASSWORD,
                        truststorePath.toUri().toString(),
                        secretWrongPassword
                )
        );
        assertThatThrownBy(() -> AiClientConfig.buildAiRestClient(
                RestClient.builder(),
                wrongTrustPasswordAi,
                RESOURCE_LOADER
        ))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining(secretWrongPassword);
    }

    private static void generateTemporaryPki(Path dir) throws Exception {
        String keytool = resolveKeytoolPath();

        // 1. Internal CA hợp lệ
        Path caKeystore = dir.resolve("ca.p12");
        Path caCert = dir.resolve("ca.crt");
        runKeytool(keytool,
                "-genkeypair", "-alias", "ca",
                "-keyalg", "RSA", "-keysize", "2048",
                "-dname", "CN=ViKids Test CA,O=ViKids,C=VN",
                "-ext", "bc:c=ca:true,pathlen:0",
                "-ext", "ku:c=keyCertSign,cRLSign",
                "-validity", "2",
                "-keystore", caKeystore.toString(), "-storetype", "PKCS12",
                "-storepass", STORE_PASSWORD
        );
        runKeytool(keytool,
                "-exportcert", "-rfc", "-alias", "ca",
                "-keystore", caKeystore.toString(), "-storetype", "PKCS12",
                "-storepass", STORE_PASSWORD,
                "-file", caCert.toString()
        );

        // 2. Truststore chứa duy nhất CA hợp lệ
        truststorePath = dir.resolve("truststore.p12");
        runKeytool(keytool,
                "-importcert", "-noprompt", "-trustcacerts",
                "-alias", "vikids-internal-ca",
                "-file", caCert.toString(),
                "-keystore", truststorePath.toString(), "-storetype", "PKCS12",
                "-storepass", STORE_PASSWORD
        );

        // 3. Server cert có SAN DNS:ai-service, DNS:localhost, IP:127.0.0.1 ký bởi CA hợp lệ
        serverKeystorePath = dir.resolve("server-keystore.p12");
        issueSignedLeafKeystore(
                keytool, dir, caKeystore, caCert,
                serverKeystorePath, "ai-service",
                "CN=ai-service,O=ViKids,C=VN",
                "eku=serverAuth",
                "san=dns:ai-service,dns:localhost,ip:127.0.0.1"
        );

        // 3b. Server cert ký bởi Internal CA hợp lệ nhưng sai SAN (chỉ DNS:wrong-host, thiếu IP:127.0.0.1)
        wrongSanServerKeystorePath = dir.resolve("wrong-san-server-keystore.p12");
        issueSignedLeafKeystore(
                keytool, dir, caKeystore, caCert,
                wrongSanServerKeystorePath, "wrong-san-ai-service",
                "CN=wrong-host,O=ViKids,C=VN",
                "eku=serverAuth",
                "san=dns:wrong-host"
        );

        // 4. Client cert hợp lệ ký bởi CA hợp lệ
        validClientKeystorePath = dir.resolve("backend-keystore.p12");
        issueSignedLeafKeystore(
                keytool, dir, caKeystore, caCert,
                validClientKeystorePath, "vikids-backend",
                "CN=vikids-backend,O=ViKids,C=VN",
                "eku=clientAuth",
                null
        );

        // 5. Untrusted CA lạ + Client cert & Server cert ký bởi CA lạ
        Path rogueCaKeystore = dir.resolve("rogue-ca.p12");
        Path rogueCaCert = dir.resolve("rogue-ca.crt");
        runKeytool(keytool,
                "-genkeypair", "-alias", "ca",
                "-keyalg", "RSA", "-keysize", "2048",
                "-dname", "CN=Untrusted Rogue CA,O=Rogue,C=VN",
                "-ext", "bc:c=ca:true,pathlen:0",
                "-ext", "ku:c=keyCertSign,cRLSign",
                "-validity", "2",
                "-keystore", rogueCaKeystore.toString(), "-storetype", "PKCS12",
                "-storepass", STORE_PASSWORD
        );
        runKeytool(keytool,
                "-exportcert", "-rfc", "-alias", "ca",
                "-keystore", rogueCaKeystore.toString(), "-storetype", "PKCS12",
                "-storepass", STORE_PASSWORD,
                "-file", rogueCaCert.toString()
        );

        rogueClientKeystorePath = dir.resolve("rogue-backend-keystore.p12");
        issueSignedLeafKeystore(
                keytool, dir, rogueCaKeystore, rogueCaCert,
                rogueClientKeystorePath, "rogue-client",
                "CN=rogue-client,O=Rogue,C=VN",
                "eku=clientAuth",
                null
        );

        rogueServerKeystorePath = dir.resolve("rogue-server-keystore.p12");
        issueSignedLeafKeystore(
                keytool, dir, rogueCaKeystore, rogueCaCert,
                rogueServerKeystorePath, "rogue-ai-service",
                "CN=ai-service,O=Rogue,C=VN",
                "eku=serverAuth",
                "san=dns:ai-service,dns:localhost,ip:127.0.0.1"
        );
    }

    private static HttpsServer startEphemeralMtlsServer(
            Path customServerKeystore,
            AtomicInteger hitCounter,
            ExecutorService executor
    ) throws Exception {
        SSLContext sslContext = buildServerSslContext(customServerKeystore, truststorePath, STORE_PASSWORD);
        HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(sslContext) {
            @Override
            public void configure(HttpsParameters params) {
                SSLParameters sslParams = getSSLContext().getDefaultSSLParameters();
                sslParams.setProtocols(new String[]{"TLSv1.3"});
                sslParams.setNeedClientAuth(true);
                params.setSSLParameters(sslParams);
            }
        });
        server.createContext(AiModerationClient.PATH_MODERATE_TEXT, exchange -> {
            hitCounter.incrementAndGet();
            sendJson(exchange, 200, "{\"status\":\"unexpected\"}");
        });
        server.setExecutor(executor);
        server.start();
        return server;
    }

    private static void issueSignedLeafKeystore(
            String keytool,
            Path dir,
            Path caKeystore,
            Path caCert,
            Path targetKeystore,
            String alias,
            String dname,
            String ekuExt,
            String sanExt
    ) throws Exception {
        Path csr = dir.resolve(alias + ".csr");
        Path signedCert = dir.resolve(alias + ".crt");

        runKeytool(keytool,
                "-genkeypair", "-alias", alias,
                "-keyalg", "RSA", "-keysize", "2048",
                "-dname", dname,
                "-validity", "2",
                "-keystore", targetKeystore.toString(), "-storetype", "PKCS12",
                "-storepass", STORE_PASSWORD
        );
        runKeytool(keytool,
                "-certreq", "-alias", alias,
                "-keystore", targetKeystore.toString(), "-storetype", "PKCS12",
                "-storepass", STORE_PASSWORD,
                "-file", csr.toString()
        );

        List<String> gencertArgs = new java.util.ArrayList<>(List.of(
                "-gencert", "-alias", "ca",
                "-keystore", caKeystore.toString(), "-storetype", "PKCS12",
                "-storepass", STORE_PASSWORD,
                "-infile", csr.toString(),
                "-outfile", signedCert.toString(),
                "-rfc",
                "-ext", "bc:c=ca:false",
                "-ext", "ku:c=digitalSignature,keyEncipherment",
                "-ext", ekuExt,
                "-validity", "2"
        ));
        if (sanExt != null) {
            gencertArgs.add("-ext");
            gencertArgs.add(sanExt);
        }
        runKeytool(keytool, gencertArgs.toArray(String[]::new));

        runKeytool(keytool,
                "-importcert", "-noprompt", "-trustcacerts",
                "-alias", "ca-root",
                "-file", caCert.toString(),
                "-keystore", targetKeystore.toString(), "-storetype", "PKCS12",
                "-storepass", STORE_PASSWORD
        );
        runKeytool(keytool,
                "-importcert", "-noprompt",
                "-alias", alias,
                "-file", signedCert.toString(),
                "-keystore", targetKeystore.toString(), "-storetype", "PKCS12",
                "-storepass", STORE_PASSWORD
        );
    }

    private static String resolveKeytoolPath() {
        String javaHome = System.getProperty("java.home");
        boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
        Path candidate = Path.of(javaHome, "bin", isWindows ? "keytool.exe" : "keytool");
        if (Files.isRegularFile(candidate)) {
            return candidate.toString();
        }
        return "keytool";
    }

    private static void runKeytool(String keytool, String... args) throws Exception {
        List<String> command = new java.util.ArrayList<>(args.length + 1);
        command.add(keytool);
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exitCode = process.waitFor();
        if (exitCode != 0) {
            throw new IllegalStateException("keytool thất bại (exit=" + exitCode + "): " + output);
        }
    }

    private static SSLContext buildServerSslContext(Path keyStorePath, Path trustStorePath, String password)
            throws Exception {
        KeyStore ks = loadPkcs12(keyStorePath, password);
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, password.toCharArray());

        KeyStore ts = loadPkcs12(trustStorePath, password);
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ts);

        SSLContext ctx = SSLContext.getInstance("TLSv1.3");
        ctx.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);
        return ctx;
    }

    private static KeyStore loadPkcs12(Path path, String password) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(path)) {
            ks.load(in, password.toCharArray());
        }
        return ks;
    }

    private static void captureRequestMetadata(com.sun.net.httpserver.HttpExchange exchange) {
        lastRequestId.set(exchange.getRequestHeaders().getFirst(RequestIdFilter.HEADER_REQUEST_ID));
        if (exchange instanceof HttpsExchange httpsExchange && httpsExchange.getSSLSession() != null) {
            lastTlsProtocol.set(httpsExchange.getSSLSession().getProtocol());
        }
    }

    private static boolean isValidBearerToken(String authHeader) {
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return false;
        }
        byte[] actual = authHeader.substring("Bearer ".length()).getBytes(StandardCharsets.UTF_8);
        byte[] expected = VALID_TOKEN.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(actual, expected);
    }

    private static void sendJson(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static boolean hasCauseAssignableTo(Throwable throwable, Class<? extends Throwable> targetType) {
        Throwable cursor = throwable;
        while (cursor != null) {
            if (targetType.isInstance(cursor)) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    private static ViKidsProperties propertiesWithAi(String baseUrl, String token, ViKidsProperties.Ai.Mtls mtls) {
        return new ViKidsProperties(
                new ViKidsProperties.Cors(List.of("http://localhost:3000")),
                new ViKidsProperties.Ai(baseUrl, token, 3000, 15000, mtls),
                new ViKidsProperties.Worker(false, 1000L, 5, 90, 30000L, 3, 3, 60),
                new ViKidsProperties.Jwt("test-secret-at-least-32-bytes-long", 86400),
                new ViKidsProperties.Security(5, 15),
                new ViKidsProperties.RateLimit(true, 5, 3),
                new ViKidsProperties.ProfanityMask(true),
                new ViKidsProperties.Media("../storage/uploads", 20_971_520L, 5_242_880L, 12_000, 50_000_000L, 24, "0 0 3 * * *")
        );
    }

    private static AiModerationPayload samplePayload(String requestId) {
        return new AiModerationPayload(
                "1.0",
                requestId,
                "POST",
                "post-mtls-1",
                1,
                "Hôm nay trời rất đẹp!",
                "author-uuid",
                null,
                null,
                List.of(),
                "2027-01-01T00:00:00Z",
                new AiContextDto(null, null, List.of(), null, List.of(), true),
                List.of()
        );
    }
}
