package com.just.test.internal.mock.scanfilter.fixtures.excluded;

import com.just.test.annotation.ThreadScopedMock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ExcludedMockConfig {

    @Bean
    @ThreadScopedMock
    public ReviewClient reviewClient() {
        return null;
    }

    @Bean
    @ThreadScopedMock
    public OtherClient otherClient() {
        return null;
    }
}
