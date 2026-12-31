package com.just.test.lifecycle.beforecase.visibility;

import com.just.test.annotation.BeforeCase;
import com.just.test.annotation.CaseSource;
import com.just.test.annotation.JustTest;
import com.just.test.context.CaseContext;
import com.just.test.lifecycle.JustTestLifecycle;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.ContextConfiguration;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@code @BeforeCase} 的 private / static 无参方法必须真正执行。
 * 校验器接受它们，但历史审查曾误判为静默跳过；这里用调用次数钉住运行时合同。
 */
@JustTest
@ContextConfiguration(classes = BeforeCaseVisibilityContractJustTest.EmptyConfiguration.class)
class BeforeCaseVisibilityContractJustTest implements JustTestLifecycle {

    private static final List<String> STATIC_ORDER = new ArrayList<String>();

    private final List<String> order = new ArrayList<String>();

    @BeforeCase("run")
    private void privateSetup() {
        order.add("private");
    }

    @BeforeCase("run")
    static void staticSetup() {
        STATIC_ORDER.clear();
        STATIC_ORDER.add("static");
    }

    @BeforeCase("other")
    private void unmatchedPrivateSetup() {
        order.add("unmatched-private");
    }

    @CaseSource
    void privateAndStaticBeforeCaseMethodsRun(CaseContext context) {
        assertEquals("run", context.getCaseName());
        assertEquals(Arrays.asList("private", "beforeExecute"), order);
        assertEquals(Arrays.asList("static"), STATIC_ORDER);
    }

    @Override
    public void beforeExecute(CaseContext context) {
        order.add("beforeExecute");
    }

    @Configuration
    static class EmptyConfiguration {
    }
}
