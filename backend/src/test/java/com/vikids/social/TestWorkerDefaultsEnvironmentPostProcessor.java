package com.vikids.social;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;

import java.util.Map;

// Tắt mặc định vikids.worker.polling-enabled trong toàn bộ test classpath (cả profile local lẫn prod-verify)
// mà không tạo src/test/resources/application-local.yml làm shadow cấu hình springdoc/datasource của main.
// Các bài test cần bật polling có thể ghi đè trực tiếp qua @SpringBootTest(properties = "vikids.worker.polling-enabled=true").
public class TestWorkerDefaultsEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    private static final String PROPERTY_SOURCE_NAME = "vikidsTestWorkerDefaults";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        MutablePropertySources propertySources = environment.getPropertySources();
        if (propertySources.contains(PROPERTY_SOURCE_NAME)) {
            return;
        }
        MapPropertySource source = new MapPropertySource(
                PROPERTY_SOURCE_NAME,
                Map.of(
                        "vikids.worker.polling-enabled", false,
                        "vikids.policy.priority-refresh-enabled", false,
                        "vikids.sse.heartbeat-enabled", false
                )
        );
        if (propertySources.contains(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME)) {
            propertySources.addAfter(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, source);
        } else {
            propertySources.addFirst(source);
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
