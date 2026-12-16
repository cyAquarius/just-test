package com.just.test.internal.lifecycle.review.assumption;

import com.just.test.annotation.CaseSource;
import com.just.test.annotation.JustTest;
import com.just.test.context.CaseContext;
import com.just.test.lifecycle.JustTestLifecycle;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.ContextConfiguration;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Surefire 不直接执行本类。{@link AssumptionHookTest} 用 EngineTestKit 启动。
 */
@JustTest
@ContextConfiguration(classes = AssumptionHookCases.EmptyConfiguration.class)
public class AssumptionHookCases implements JustTestLifecycle {

    @CaseSource
    void run(CaseContext context) {
        if ("abort-then-assert".equals(context.getCaseName())) {
            assumeTrue(false, "assumption failed");
        }
        if ("assert-then-abort".equals(context.getCaseName())) {
            throw new AssertionError("body assertion");
        }
    }

    @Override
    public void afterExecute(CaseContext context) {
        if ("abort-then-assert".equals(context.getCaseName())) {
            throw new AssertionError("after assertion");
        }
        if ("assert-then-abort".equals(context.getCaseName())) {
            assumeTrue(false, "after assumption");
        }
    }

    @Configuration
    static class EmptyConfiguration {
    }
}
