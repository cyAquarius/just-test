package com.just.test.demo.project.testconfigapp.fixtures;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class IncludedConfiguration {

    @Bean
    public String includedConfigBean() {
        return "included";
    }
}
