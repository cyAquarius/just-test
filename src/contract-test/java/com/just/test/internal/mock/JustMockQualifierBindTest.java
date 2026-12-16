package com.just.test.internal.mock;

import com.just.test.annotation.JustMock;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JustMockQualifierBindTest {

    @Test
    void sharedInterceptDoesNotBindADifferentQualifierByType() {
        JustMockBindings bindings = bindings(JustMockInterceptActivation.SOURCE, true);
        JustMockDefinition red = definition("red");

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> bindings.getBeanName(red));

        assertTrue(failure.getMessage().contains("was not installed"), failure.getMessage());
        assertTrue(failure.getMessage().contains("red"), failure.getMessage());
        assertEquals("blue", bindings.getBeanName(definition("blue")));
    }

    @Test
    void sharedThreadScopedMockMatchesTheQualifierValue() {
        JustMockBindings bindings = bindings("@ThreadScopedMock", false);

        assertEquals("blue", bindings.getBeanName(definition("blue")));
        assertNull(bindings.getBeanName(definition("red")));
    }

    private static JustMockBindings bindings(String sourceLabel, boolean project) {
        JustMockDefinition source = JustMockDefinition.forBeanName(Color.class, "blue", sourceLabel);
        Map<JustMockDefinition, String> names = new LinkedHashMap<JustMockDefinition, String>();
        names.put(source, "blue");
        JustMockInterceptPlan plan = project
                ? JustMockInterceptPlan.project(JustMockQualifierBindTest.class,
                Collections.<Class<?>>emptySet(), Collections.<Class<?>>emptySet())
                : JustMockInterceptPlan.none();
        return new JustMockBindings(names, plan);
    }

    private static JustMockDefinition definition(String qualifier) {
        try {
            Field field = Holder.class.getDeclaredField(qualifier);
            return JustMockDefinition.forField(field, field.getAnnotation(JustMock.class));
        } catch (NoSuchFieldException ex) {
            throw new AssertionError(ex);
        }
    }

    interface Color {
        String color();
    }

    static class Holder {
        @JustMock
        @Qualifier("blue")
        private Color blue;

        @JustMock
        @Qualifier("red")
        private Color red;
    }
}
