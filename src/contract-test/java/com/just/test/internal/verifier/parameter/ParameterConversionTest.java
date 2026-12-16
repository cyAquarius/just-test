package com.just.test.internal.verifier.parameter;

import com.just.test.internal.context.CaseParameterException;
import org.junit.jupiter.api.Test;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.testkit.engine.EngineExecutionResults;
import org.junit.platform.testkit.engine.EngineTestKit;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

class ParameterConversionTest {

    @Test
    void parameterConversionIsNotAnExpectedBusinessException() {
        EngineExecutionResults results = EngineTestKit.engine("junit-jupiter")
                .selectors(selectClass(ParameterConversionCases.class))
                .configurationParameter("junit.jupiter.execution.parallel.enabled", "false")
                .execute();

        results.testEvents().assertStatistics(stats -> stats.started(5).succeeded(1).failed(4));
        assertTrue(results.testEvents().succeeded().list().get(0).getTestDescriptor().getDisplayName()
                .startsWith("business"), results.testEvents().succeeded().list().toString());

        for (String name : new String[] {"type-only", "message", "cause-type", "map-type"}) {
            Throwable failure = failure(results, name);
            assertEquals(CaseParameterException.class, failure.getClass(), name + " " + failure);
            assertTrue(failure.getMessage().contains("[JustTest]"), failure.getMessage());
            assertTrue(failure.getMessage().contains(name.equals("map-type") ? "matchRequest" : "customerId"),
                    failure.getMessage());
        }
    }

    private static Throwable failure(EngineExecutionResults results, String name) {
        List<Throwable> failures = results.testEvents().failed().stream()
                .filter(event -> event.getTestDescriptor().getDisplayName().startsWith(name))
                .map(event -> event.getRequiredPayload(TestExecutionResult.class).getThrowable().get())
                .collect(Collectors.toList());
        assertEquals(1, failures.size(), name);
        return failures.get(0);
    }
}
