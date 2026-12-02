package com.just.test.demo.project.testconfigapp.scan;

import com.just.test.annotation.CaseSource;
import com.just.test.annotation.JustTest;
import com.just.test.context.CaseContext;
import com.just.test.demo.project.testconfigapp.fixtures.BusinessMarker;
import com.just.test.lifecycle.JustTestLifecycle;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@JustTest
class TestConfigurationScanJustTest implements JustTestLifecycle {

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private BusinessMarker businessMarker;

    @TestConfiguration
    static class NestedTestConfig {

        @Bean
        String nestedTestConfigBean() {
            return "nested";
        }
    }

    @CaseSource
    void excludesScannedTestConfiguration(CaseContext context) {
        assertEquals("business", businessMarker.marker());
        assertTrue(applicationContext.containsBean("includedConfigBean"));
        assertTrue(applicationContext.containsBean("importedTestOnlyBean"));
        assertTrue(applicationContext.containsBean("nestedTestConfigBean"));
        assertFalse(applicationContext.containsBean("scannedTestOnlyBean"));
        assertFalse(applicationContext.containsBean("scannedTestOnlyComponent"));
        context.setResult("excluded");
    }
}
