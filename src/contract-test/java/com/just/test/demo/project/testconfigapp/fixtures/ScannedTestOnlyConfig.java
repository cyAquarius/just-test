package com.just.test.demo.project.testconfigapp.fixtures;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

@TestConfiguration
public class ScannedTestOnlyConfig {

    @Bean
    public String scannedTestOnlyBean() {
        return "scanned-test-only";
    }
}
