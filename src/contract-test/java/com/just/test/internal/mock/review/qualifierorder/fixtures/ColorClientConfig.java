package com.just.test.internal.mock.review.qualifierorder.fixtures;

import com.just.test.annotation.ThreadScopedMock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ColorClientConfig {

    @Bean("blue")
    @ThreadScopedMock
    public ColorClient blue() {
        return null;
    }

    @Bean("red")
    @ThreadScopedMock
    public ColorClient red() {
        return null;
    }
}
