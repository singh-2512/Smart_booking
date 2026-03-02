package com.smartbooking;

import org.springframework.boot.SpringApplication;

/**
 * Runs the application locally against throwaway Testcontainers instead of the
 * Compose services: {@code ./mvnw spring-boot:test-run}.
 */
public class TestSmartBookingBackendApplication {

    public static void main(String[] args) {
        SpringApplication.from(SmartBookingBackendApplication::main)
                .with(TestcontainersConfiguration.class)
                .withAdditionalProfiles("test")
                .run(args);
    }

}
