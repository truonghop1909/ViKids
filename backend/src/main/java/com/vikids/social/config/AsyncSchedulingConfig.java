package com.vikids.social.config;

import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

// Tách @EnableAsync và @EnableScheduling sang lớp @Configuration riêng thay vì gắn trên @SpringBootApplication
// để tránh làm lỗi các slice test (@DataJpaTest, @WebMvcTest)
@Configuration(proxyBeanMethods = false)
@EnableAsync
@EnableScheduling
public class AsyncSchedulingConfig {

    public static final String CHAT_EVENT_EXECUTOR = "chatEventExecutor";

    // Thread pool giới hạn luồng riêng cho fan-out sự kiện realtime chat (@Async ngoài @Transactional - RULE-P01)
    @Bean(name = CHAT_EVENT_EXECUTOR)
    public Executor chatEventExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("chat-event-");
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(8);
        executor.setQueueCapacity(512);
        executor.setKeepAliveSeconds(60);
        executor.setTaskDecorator(mdcPropagatingTaskDecorator());
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        executor.initialize();
        return executor;
    }

    private static TaskDecorator mdcPropagatingTaskDecorator() {
        return runnable -> {
            Map<String, String> contextMap = MDC.getCopyOfContextMap();
            return () -> {
                Map<String, String> previous = MDC.getCopyOfContextMap();
                if (contextMap != null) {
                    MDC.setContextMap(contextMap);
                } else {
                    MDC.clear();
                }
                try {
                    runnable.run();
                } finally {
                    if (previous != null) {
                        MDC.setContextMap(previous);
                    } else {
                        MDC.clear();
                    }
                }
            };
        };
    }
}
