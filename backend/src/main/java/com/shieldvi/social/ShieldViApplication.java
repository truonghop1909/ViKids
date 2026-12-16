package com.shieldvi.social;

import com.shieldvi.social.config.ShieldViProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(ShieldViProperties.class)
public class ShieldViApplication {

    public static void main(String[] args) {
        SpringApplication.run(ShieldViApplication.class, args);
    }
}
