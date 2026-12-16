package com.just.test.internal.mock.review.qualifierorder;

import com.just.test.internal.mock.review.qualifierorder.blue.BlueQualifierCases;
import com.just.test.internal.mock.review.qualifierorder.plain.PlainQualifierCases;
import com.just.test.internal.mock.review.qualifierorder.wrong.WrongQualifierCases;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.testkit.engine.EngineExecutionResults;
import org.junit.platform.testkit.engine.EngineTestKit;
import org.junit.platform.testkit.engine.Event;
import org.springframework.test.annotation.DirtiesContext.HierarchyMode;
import org.springframework.test.context.TestContextManager;
import org.springframework.test.context.cache.DefaultCacheAwareContextLoaderDelegate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

@Isolated
class QualifierOrderTest extends DefaultCacheAwareContextLoaderDelegate {

    @Test
    void qualifierBindingDoesNotDependOnStartupOrder() {
        runInOrder(BlueQualifierCases.class, PlainQualifierCases.class);
        runInOrder(PlainQualifierCases.class, BlueQualifierCases.class);
    }

    @Test
    void wrongQualifierStillFailsOnItsOwnContext() {
        EngineExecutionResults results = EngineTestKit.engine("junit-jupiter")
                .selectors(selectClass(WrongQualifierCases.class))
                .configurationParameter("junit.jupiter.execution.parallel.enabled", "false")
                .execute();
        assertEquals(0, results.testEvents().succeeded().count());
        String message = failureText(results);
        assertTrue(message.toLowerCase().contains("qualifier") || message.contains("green"), message);
    }

    private void runInOrder(Class<?> first, Class<?> second) {
        getContextCache().clear();
        TestContextManager firstManager = new TestContextManager(first);
        TestContextManager secondManager = new TestContextManager(second);
        try {
            execute(first);
            execute(second);
            assertFalse(firstManager.getTestContext().getApplicationContext()
                    == secondManager.getTestContext().getApplicationContext());
        } finally {
            firstManager.getTestContext().markApplicationContextDirty(HierarchyMode.EXHAUSTIVE);
            secondManager.getTestContext().markApplicationContextDirty(HierarchyMode.EXHAUSTIVE);
        }
    }

    private void execute(Class<?> testClass) {
        EngineExecutionResults results = EngineTestKit.engine("junit-jupiter")
                .selectors(selectClass(testClass))
                .configurationParameter("junit.jupiter.execution.parallel.enabled", "false")
                .execute();
        results.testEvents().assertStatistics(stats -> stats.started(1).succeeded(1));
        results.containerEvents().assertStatistics(stats -> stats.failed(0));
    }

    private static String failureText(EngineExecutionResults results) {
        StringBuilder text = new StringBuilder();
        for (Event event : results.allEvents().failed().list()) {
            Throwable failure = event.getPayload(TestExecutionResult.class)
                    .flatMap(TestExecutionResult::getThrowable)
                    .orElse(null);
            while (failure != null) {
                text.append(failure).append('\n');
                failure = failure.getCause();
            }
        }
        return text.toString();
    }
}
