package com.vikids.social;

import com.vikids.social.config.ViKidsProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@EnableConfigurationProperties(ViKidsProperties.class)
public class ViKidsApplication {

    public static void main(String[] args) {
        SpringApplication.run(ViKidsApplication.class, args);
    }
}
