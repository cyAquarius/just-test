package com.just.test.internal.mock.scanfilter.fixtures.keeper;

import com.just.test.annotation.ThreadScopedMock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class KeeperMockConfig {

    @Bean
    @ThreadScopedMock
    public OtherClient otherClient() {
        return null;
    }
}
