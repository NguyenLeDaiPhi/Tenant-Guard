package com.orderservice;

import com.orderservice.test.OrderServiceTestContainerBase;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class OrderServiceApplicationTests extends OrderServiceTestContainerBase {

    @Test
    void contextLoads() {
        // Verifies the application context loads successfully with Testcontainers PostgreSQL
    }
}
