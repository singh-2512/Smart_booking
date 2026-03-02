package com.smartbooking;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Single entry point for both runtime processes built from this codebase.
 * The API and the background worker run the same artifact; {@code app.runtime.role}
 * decides which responsibilities a process activates (see {@link com.smartbooking.config.RuntimeRole}).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class SmartBookingBackendApplication {

    public static void main(String[] args) {
        SpringApplication.run(SmartBookingBackendApplication.class, args);
    }

}
