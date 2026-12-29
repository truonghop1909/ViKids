package com.vikids.social.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

// Tách @EnableScheduling sang lớp @Configuration riêng thay vì gắn trên @SpringBootApplication
// để tránh làm lỗi các slice test (@DataJpaTest, @WebMvcTest)
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class AsyncSchedulingConfig {
}
