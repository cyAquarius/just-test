package com.just.test.internal.verifier.parameter;

import com.just.test.annotation.CaseSource;
import com.just.test.annotation.JustTest;
import com.just.test.context.CaseContext;
import com.just.test.lifecycle.JustTestLifecycle;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.ContextConfiguration;

/**
 * Surefire 不直接执行本类。{@link ParameterConversionTest} 用 EngineTestKit 启动。
 */
@JustTest
@ContextConfiguration(classes = ParameterConversionCases.EmptyConfiguration.class)
public class ParameterConversionCases implements JustTestLifecycle {

    @CaseSource
    void read(CaseContext context) {
        if ("business".equals(context.getCaseName())) {
            throw new IllegalArgumentException("customer not found");
        }
        if ("map-type".equals(context.getCaseName())) {
            context.getMap("matchRequest");
            return;
        }
        context.setResult(context.getLong("customerId"));
    }

    @Configuration
    static class EmptyConfiguration {
    }
}
