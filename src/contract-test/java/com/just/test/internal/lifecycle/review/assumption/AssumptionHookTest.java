package com.just.test.internal.lifecycle.review.assumption;

import org.junit.jupiter.api.Test;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.testkit.engine.EngineExecutionResults;
import org.junit.platform.testkit.engine.EngineTestKit;
import org.opentest4j.TestAbortedException;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

class AssumptionHookTest {

    @Test
    void assertionOutranksAssumptionInEitherOrder() {
        EngineExecutionResults results = EngineTestKit.engine("junit-jupiter")
                .selectors(selectClass(AssumptionHookCases.class))
                .configurationParameter("junit.jupiter.execution.parallel.enabled", "false")
                .execute();

        results.testEvents().assertStatistics(stats -> stats.started(2).failed(2).aborted(0).succeeded(0));

        Throwable afterAssertion = failure(results, "abort-then-assert");
        assertEquals(AssertionError.class, afterAssertion.getClass());
        assertEquals("after assertion", afterAssertion.getMessage());
        assertTrue(Arrays.stream(afterAssertion.getSuppressed()).anyMatch(TestAbortedException.class::isInstance),
                Arrays.toString(afterAssertion.getSuppressed()));

        Throwable bodyAssertion = failure(results, "assert-then-abort");
        assertEquals(AssertionError.class, bodyAssertion.getClass());
        assertEquals("body assertion", bodyAssertion.getMessage());
        assertTrue(Arrays.stream(bodyAssertion.getSuppressed()).anyMatch(TestAbortedException.class::isInstance),
                Arrays.toString(bodyAssertion.getSuppressed()));
    }

    private static Throwable failure(EngineExecutionResults results, String name) {
        return results.testEvents().failed().stream()
                .filter(event -> name.equals(event.getTestDescriptor().getDisplayName()))
                .map(event -> event.getRequiredPayload(TestExecutionResult.class).getThrowable().get())
                .findFirst()
                .orElseThrow(() -> new AssertionError("missing " + name));
    }
}
