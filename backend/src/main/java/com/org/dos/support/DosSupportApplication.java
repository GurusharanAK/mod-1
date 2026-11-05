package com.org.dos.support;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Module 01 — Support & Bug Raising Application Entrypoint.
 * Delivery Operations Suite (DOS).
 * Traceability: NFR-08, NFR-13
 */
@SpringBootApplication
@EnableScheduling
@ConfigurationPropertiesScan
public class DosSupportApplication {

    public static void main(String[] args) {
        SpringApplication.run(DosSupportApplication.class, args);
    }
}
