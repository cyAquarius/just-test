package com.just.test.internal.mock.scanfilter.projectfixtures;

import com.just.test.annotation.ThreadScopedMock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ProjectScopedConfig {

    @Bean
    @ThreadScopedMock
    public ReviewClient reviewClient() {
        return null;
    }
}
