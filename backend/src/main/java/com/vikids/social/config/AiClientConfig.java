package com.vikids.social.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.Locale;
import java.util.Objects;

// Cấu hình HTTP Client nội bộ gọi Python AI Service với mTLS (TLS 1.3 — Internal CA) song song Bearer Token (RULE-S03)
@Configuration
public class AiClientConfig {

    private static final String PKCS12_TYPE = "PKCS12";
    private static final String TLS_1_3 = "TLSv1.3";
    private static final String TLS_1_2 = "TLSv1.2";

    private final ViKidsProperties properties;
    private final ResourceLoader resourceLoader;

    public AiClientConfig(ViKidsProperties properties, ResourceLoader resourceLoader) {
        this.properties = properties;
        this.resourceLoader = resourceLoader;
    }

    @Bean
    public RestClient aiRestClient(RestClient.Builder builder) {
        return buildAiRestClient(builder, properties.ai(), resourceLoader);
    }

    // Helper tách riêng để tái sử dụng trực tiếp trong integration test mTLS mà không nhân bản logic SSL/RestClient
    public static RestClient buildAiRestClient(
            RestClient.Builder builder,
            ViKidsProperties.Ai aiConfig,
            ResourceLoader resourceLoader
    ) {
        Objects.requireNonNull(builder, "RestClient.Builder không được null");
        Objects.requireNonNull(aiConfig, "Cấu hình vikids.ai không được null");
        Objects.requireNonNull(resourceLoader, "ResourceLoader không được null");

        if (isBlank(aiConfig.baseUrl())) {
            throw new IllegalStateException("Thiếu cấu hình bắt buộc vikids.ai.base-url.");
        }

        // Dùng JDK 21 HttpClient (HTTP/1.1 Keep-Alive Pool) để tái sử dụng kết nối sang FastAPI và tránh overhead h2c (RULE-P01)
        HttpClient.Builder httpClientBuilder = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(aiConfig.connectTimeoutMs()));

        ViKidsProperties.Ai.Mtls mtls = aiConfig.mtls() != null
                ? aiConfig.mtls()
                : ViKidsProperties.Ai.Mtls.disabled();

        if (mtls.enabled()) {
            validateHttpsBaseUrl(aiConfig.baseUrl());
            SSLContext sslContext = buildMtlsSslContext(mtls, resourceLoader);
            SSLParameters sslParameters = buildMtlsSslParameters(sslContext);
            httpClientBuilder
                    .sslContext(sslContext)
                    .sslParameters(sslParameters);
        }

        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClientBuilder.build());
        factory.setReadTimeout(Duration.ofMillis(aiConfig.readTimeoutMs()));

        return builder
                .baseUrl(aiConfig.baseUrl().trim())
                .requestFactory(factory)
                .build();
    }

    public static SSLContext buildMtlsSslContext(
            ViKidsProperties.Ai.Mtls mtls,
            ResourceLoader resourceLoader
    ) {
        Objects.requireNonNull(mtls, "Cấu hình vikids.ai.mtls không được null");
        if (isBlank(mtls.keyStore())) {
            throw new IllegalStateException("mTLS đang bật nhưng thiếu vikids.ai.mtls.key-store (RULE-S03).");
        }
        if (isBlank(mtls.keyStorePassword())) {
            throw new IllegalStateException("mTLS đang bật nhưng thiếu vikids.ai.mtls.key-store-password (RULE-S03).");
        }
        if (isBlank(mtls.trustStore())) {
            throw new IllegalStateException("mTLS đang bật nhưng thiếu vikids.ai.mtls.trust-store (RULE-S03).");
        }
        if (isBlank(mtls.trustStorePassword())) {
            throw new IllegalStateException("mTLS đang bật nhưng thiếu vikids.ai.mtls.trust-store-password (RULE-S03).");
        }

        char[] keyStoreChars = mtls.keyStorePassword().toCharArray();
        char[] trustStoreChars = mtls.trustStorePassword().toCharArray();
        try {
            KeyStore keyStore = loadPkcs12Store(mtls.keyStore(), keyStoreChars, resourceLoader, "key-store");
            requireAtLeastOnePrivateKey(keyStore, mtls.keyStore());

            KeyStore trustStore = loadPkcs12Store(mtls.trustStore(), trustStoreChars, resourceLoader, "trust-store");
            requireAtLeastOneTrustedCert(trustStore, mtls.trustStore());

            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(keyStore, keyStoreChars);

            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(trustStore);

            SSLContext sslContext = createTlsContext();
            sslContext.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);
            return sslContext;
        } catch (GeneralSecurityException | IOException ex) {
            // Không bao giờ đưa mật khẩu store vào thông báo lỗi
            throw new IllegalStateException(
                    "Không thể khởi tạo mTLS SSLContext cho kênh nội bộ AI Service (RULE-S03): " + ex.getMessage(),
                    ex
            );
        } finally {
            Arrays.fill(keyStoreChars, '\0');
            Arrays.fill(trustStoreChars, '\0');
        }
    }

    public static SSLParameters buildMtlsSslParameters(SSLContext sslContext) {
        SSLParameters params = new SSLParameters();
        String[] supported = sslContext.getSupportedSSLParameters().getProtocols();
        boolean supportsTls13 = supported != null && Arrays.asList(supported).contains(TLS_1_3);
        // Ưu tiên cứng TLS 1.3 theo RULE-S03; chỉ fallback TLS 1.2 nếu runtime không hỗ trợ TLS 1.3
        params.setProtocols(supportsTls13 ? new String[]{TLS_1_3} : new String[]{TLS_1_2});
        // Bắt buộc xác thực hostname/SAN của ai-service.crt (DNS:ai-service, DNS:localhost, IP:127.0.0.1)
        params.setEndpointIdentificationAlgorithm("HTTPS");
        return params;
    }

    private static void validateHttpsBaseUrl(String baseUrl) {
        URI uri;
        try {
            uri = URI.create(baseUrl.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("vikids.ai.base-url không phải URI hợp lệ: " + baseUrl, ex);
        }
        String scheme = uri.getScheme();
        if (scheme == null || !"https".equals(scheme.toLowerCase(Locale.ROOT))) {
            throw new IllegalStateException(
                    "Khi vikids.ai.mtls.enabled=true, vikids.ai.base-url bắt buộc dùng https:// (RULE-S03), hiện tại: "
                            + baseUrl
            );
        }
    }

    private static KeyStore loadPkcs12Store(
            String location,
            char[] password,
            ResourceLoader resourceLoader,
            String label
    ) throws GeneralSecurityException, IOException {
        Resource resource = resolveResource(resourceLoader, location.trim());
        if (!resource.exists() || !resource.isReadable()) {
            throw new IllegalStateException(
                    "Không tìm thấy hoặc không đọc được mTLS " + label + " tại '" + location + "' (RULE-S03)."
            );
        }
        KeyStore store = KeyStore.getInstance(PKCS12_TYPE);
        try (InputStream input = resource.getInputStream()) {
            store.load(input, password);
        }
        return store;
    }

    private static Resource resolveResource(ResourceLoader resourceLoader, String location) {
        // Xử lý đường dẫn tuyệt đối Windows (vd: C:\...\keystore.p12) hoặc đường dẫn thuần không có prefix URL
        if (isWindowsDrivePath(location) || !location.contains(":")) {
            return new FileSystemResource(Path.of(location));
        }
        return resourceLoader.getResource(location);
    }

    private static boolean isWindowsDrivePath(String path) {
        return path.length() >= 2
                && Character.isLetter(path.charAt(0))
                && path.charAt(1) == ':';
    }

    private static void requireAtLeastOnePrivateKey(KeyStore keyStore, String location) throws GeneralSecurityException {
        Enumeration<String> aliases = keyStore.aliases();
        while (aliases.hasMoreElements()) {
            String alias = aliases.nextElement();
            if (keyStore.isKeyEntry(alias)) {
                return;
            }
        }
        throw new IllegalStateException(
                "mTLS key-store tại '" + location + "' không chứa PrivateKeyEntry hợp lệ để xác thực Client (RULE-S03)."
        );
    }

    private static void requireAtLeastOneTrustedCert(KeyStore trustStore, String location)
            throws GeneralSecurityException {
        Enumeration<String> aliases = trustStore.aliases();
        while (aliases.hasMoreElements()) {
            String alias = aliases.nextElement();
            if (trustStore.isCertificateEntry(alias)) {
                return;
            }
        }
        throw new IllegalStateException(
                "mTLS trust-store tại '" + location
                        + "' không chứa TrustedCertificateEntry (CA) hợp lệ để xác thực Server (RULE-S03)."
        );
    }

    private static SSLContext createTlsContext() throws NoSuchAlgorithmException {
        try {
            return SSLContext.getInstance(TLS_1_3);
        } catch (NoSuchAlgorithmException ex) {
            return SSLContext.getInstance("TLS");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
