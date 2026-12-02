package com.just.test.lifecycle.assertionfailure;

import com.just.test.annotation.CaseSource;
import com.just.test.annotation.JustTest;
import com.just.test.context.CaseContext;
import com.just.test.lifecycle.JustTestLifecycle;
import org.opentest4j.AssertionFailedError;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.ContextConfiguration;

import java.util.concurrent.atomic.AtomicInteger;

@JustTest
@ContextConfiguration(classes = AssertionFailureCases.EmptyConfiguration.class)
public class AssertionFailureCases implements JustTestLifecycle {

    static final AtomicInteger AFTER_EXECUTE = new AtomicInteger();

    @Override
    public void afterExecute(CaseContext context) {
        AFTER_EXECUTE.incrementAndGet();
    }

    @CaseSource
    void runsCase(CaseContext context) {
        if ("business-mismatch".equals(context.getCaseName())) {
            throw new IllegalStateException("original business failure");
        }
        throw new AssertionFailedError("deliberate assertion");
    }

    @Configuration
    static class EmptyConfiguration {
    }
}
