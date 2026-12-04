package com.just.test.internal.mock.scanfilter;

import com.just.test.internal.mock.scanfilter.other.OtherClientCases;
import com.just.test.internal.mock.scanfilter.review.ReviewClientCases;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.platform.testkit.engine.EngineExecutionResults;
import org.junit.platform.testkit.engine.EngineTestKit;
import org.springframework.test.annotation.DirtiesContext.HierarchyMode;
import org.springframework.test.context.TestContextManager;
import org.springframework.test.context.cache.DefaultCacheAwareContextLoaderDelegate;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

@Isolated
class ScanFilterBindingTest extends DefaultCacheAwareContextLoaderDelegate {

    @Test
    void differentJustMocksDoNotShareTheExcludedScanContext() {
        runInOrder(ReviewClientCases.class, OtherClientCases.class);
        runInOrder(OtherClientCases.class, ReviewClientCases.class);
    }

    private void runInOrder(Class<?> first, Class<?> second) {
        getContextCache().clear();
        TestContextManager firstManager = new TestContextManager(first);
        TestContextManager secondManager = new TestContextManager(second);
        try {
            execute(first);
            execute(second);
            assertNotSame(firstManager.getTestContext().getApplicationContext(),
                    secondManager.getTestContext().getApplicationContext());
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
}
