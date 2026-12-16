package com.shieldvi.social;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("local")
class ShieldViApplicationTests {

    @Test
    void contextLoadsWithFlywayAndJpaValidation() {
        // Xac nhan Spring Context, Flyway V1 migration va Hibernate ddl-auto=validate khoi dong thanh cong
    }
}
