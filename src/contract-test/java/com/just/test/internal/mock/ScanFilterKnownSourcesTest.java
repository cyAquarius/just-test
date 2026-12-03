package com.just.test.internal.mock;

import com.just.test.annotation.JustMock;
import com.just.test.internal.mock.scanfilter.ExcludedClientProbes;
import com.just.test.internal.mock.scanfilter.KeeperClientProbes;
import com.just.test.internal.mock.scanfilter.ProjectClientProbes;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScanFilterKnownSourcesTest {

    @Test
    void mirroredFiltersKeepOnlyTheThreadScopedMockThatRemains() throws Exception {
        assertFalse(confident(ExcludedClientProbes.Review.class));
        assertFalse(confident(ExcludedClientProbes.Other.class));
        assertFalse(confident(KeeperClientProbes.Review.class));
        assertTrue(confident(KeeperClientProbes.Other.class));
        assertFalse(confident(KeeperClientProbes.RegexReview.class));
        assertTrue(confident(KeeperClientProbes.RegexOther.class));
    }

    @Test
    void customFilterIsNotTreatedAsAConfidentBind() throws Exception {
        assertFalse(confident(KeeperClientProbes.CustomOther.class));
    }

    @Test
    void projectScanIsNotAConfidentBind() throws Exception {
        assertFalse(confident(ProjectClientProbes.Excluded.class));
        assertFalse(confident(ProjectClientProbes.Plain.class));
    }

    private static boolean confident(Class<?> testClass) throws Exception {
        Field field = null;
        for (Field candidate : testClass.getDeclaredFields()) {
            if (candidate.getAnnotation(JustMock.class) != null) {
                field = candidate;
                break;
            }
        }
        JustMockDefinition definition = JustMockDefinition.forField(field, field.getAnnotation(JustMock.class));
        return JustMockKnownSources.forTest(testClass, Collections.emptyList()).isConfidentBind(definition);
    }
}
