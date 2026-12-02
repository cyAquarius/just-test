package com.just.test.lifecycle.assertionfailure;

import org.junit.jupiter.api.Test;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.testkit.engine.EngineTestKit;
import org.junit.platform.testkit.engine.Event;
import org.junit.platform.testkit.engine.Events;
import org.opentest4j.AssertionFailedError;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AssertionFailureContractTest {

    @Test
    void assertionFailuresStayVisibleAndBusinessMismatchesKeepTheOriginal() {
        AssertionFailureCases.AFTER_EXECUTE.set(0);
        Events tests = EngineTestKit.engine("junit-jupiter")
                .selectors(DiscoverySelectors.selectClass(AssertionFailureCases.class))
                .execute()
                .testEvents();

        assertEquals(0, tests.succeeded().count());
        assertEquals(3, tests.failed().count());
        assertAssertionFailure(tests, "unrelated-exception");
        assertAssertionFailure(tests, "exact-assertion-type");
        assertBusinessMismatch(failure(tests.failed(), "business-mismatch"));
        assertEquals(3, AssertionFailureCases.AFTER_EXECUTE.get());
    }

    private static void assertAssertionFailure(Events tests, String name) {
        Throwable failure = failure(tests.failed(), name);
        assertEquals(AssertionFailedError.class, failure.getClass(), failure.toString());
        assertEquals("deliberate assertion", failure.getMessage());
        assertFalse(failure.getMessage().contains("Verification failed"), failure.toString());
        assertTrue(stackContains(failure, AssertionFailureCases.class.getName()), failure.toString());
    }

    private static void assertBusinessMismatch(Throwable failure) {
        assertEquals(AssertionError.class, failure.getClass(), failure.toString());
        String message = failure.getMessage();
        assertTrue(message.contains("Verification failed"), message);
        assertTrue(message.contains("java.lang.IllegalArgumentException"), message);
        assertTrue(message.contains("java.lang.IllegalStateException"), message);
        assertEquals(1, failure.getSuppressed().length);
        Throwable original = failure.getSuppressed()[0];
        assertEquals(IllegalStateException.class, original.getClass());
        assertEquals("original business failure", original.getMessage());
        assertTrue(stackContains(original, AssertionFailureCases.class.getName()), original.toString());
    }

    private static boolean stackContains(Throwable failure, String className) {
        for (StackTraceElement element : failure.getStackTrace()) {
            if (className.equals(element.getClassName())) {
                return true;
            }
        }
        return false;
    }

    private static Throwable failure(Events events, String name) {
        List<Throwable> failures = events.stream()
                .filter(event -> name.equals(event.getTestDescriptor().getDisplayName()))
                .map(AssertionFailureContractTest::throwable)
                .collect(Collectors.toList());
        assertEquals(1, failures.size(), name);
        return failures.get(0);
    }

    private static Throwable throwable(Event event) {
        return event.getRequiredPayload(TestExecutionResult.class).getThrowable().get();
    }
}
