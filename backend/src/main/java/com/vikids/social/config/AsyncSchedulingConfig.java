package com.vikids.social.config;

import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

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
    public static final String MODERATION_EVENT_EXECUTOR = "moderationEventExecutor";
    public static final String MODERATION_WORKER_EXECUTOR = "moderationWorkerExecutor";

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

    // Thread pool riêng cho fan-out sự kiện realtime kiểm duyệt (@Async + AFTER_COMMIT - P3-05 / P3-06)
    @Bean(name = MODERATION_EVENT_EXECUTOR)
    public Executor moderationEventExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("mod-event-");
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(6);
        executor.setQueueCapacity(512);
        executor.setKeepAliveSeconds(60);
        executor.setTaskDecorator(mdcPropagatingTaskDecorator());
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        executor.initialize();
        return executor;
    }

    // Thread pool giới hạn luồng riêng cho ModerationWorker để không tranh luồng với HTTP API người dùng (RULE-P01)
    @Bean(name = MODERATION_WORKER_EXECUTOR)
    public ThreadPoolTaskExecutor moderationWorkerExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("mod-worker-");
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(64);
        executor.setKeepAliveSeconds(60);
        executor.setTaskDecorator(mdcPropagatingTaskDecorator());
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(25);
        executor.initialize();
        return executor;
    }

    // Scheduler đa luồng để các tác vụ @Scheduled (ModerationWorker, LeaseRecovery, OrphanMediaCleanupJob) không khóa chéo nhau
    @Bean
    public ThreadPoolTaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(4);
        scheduler.setThreadNamePrefix("vikids-sched-");
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(15);
        scheduler.initialize();
        return scheduler;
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
