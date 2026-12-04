package com.just.test.lifecycle;

import com.just.test.annotation.JustTest;
import com.just.test.annotation.JustTestMarker;
import com.just.test.internal.lifecycle.JustTestClassValidator;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.test.context.BootstrapWith;

import java.lang.annotation.Annotation;
import java.util.HashSet;
import java.util.Set;

/**
 * {@code @JustTest} 元注解注册的类级校验扩展。
 *
 * <p>消费测试只需声明 {@code @JustTest}，不要直接 {@code @ExtendWith} 本类型。
 * 本扩展必须保持 public，以便 JUnit 能从注解实例化它。</p>
 *
 * <p>Boot bootstrapper 约束留在本适配器；JUnit / {@code JustTestLifecycle} /
 * {@code PER_CLASS} 并发 / {@code @Transactional} / {@code @Sql} 共享规则委托给 core 的
 * {@link JustTestClassValidator}，在 {@code BeforeAll} 失败。</p>
 */
public final class JustTestClassValidationExtension implements BeforeAllCallback {

    @Override
    public void beforeAll(ExtensionContext context) {
        Class<?> testClass = context.getRequiredTestClass();
        validateBootBootstrapper(testClass);
        JustTestClassValidator.validate(testClass, context);
    }

    static void validateTestClass(Class<?> testClass) {
        validateBootBootstrapper(testClass);
        JustTestClassValidator.validate(testClass);
    }

    private static void validateBootBootstrapper(Class<?> testClass) {
        if (AnnotatedElementUtils.hasAnnotation(testClass, SpringBootTest.class)) {
            throw JustTestClassValidator.configurationError(testClass,
                    "must not combine @JustTest with @SpringBootTest; @JustTest already configures the Boot bootstrapper");
        }
        if (hasAdditionalBootstrapWith(testClass)) {
            throw JustTestClassValidator.configurationError(testClass,
                    "must not declare another @BootstrapWith; @JustTest already configures the Boot bootstrapper");
        }
    }

    /**
     * {@code @JustTest} 自己的 {@code @BootstrapWith} 不算第二个。
     * 从 {@code @JustTest} / {@code @JustTestMarker} 组合出来的注解同样跳过，
     * 除非它再带来一个不同的 bootstrapper。直接标在测试类上的 {@code @BootstrapWith}，
     * 以及与 JustTest 无关、另带 {@code @BootstrapWith} 的组合注解，仍然拒绝。
     */
    private static boolean hasAdditionalBootstrapWith(Class<?> testClass) {
        Class<?> expectedBootstrapper = JustTest.class.getAnnotation(BootstrapWith.class).value();
        for (Annotation annotation : testClass.getAnnotations()) {
            Class<? extends Annotation> annotationType = annotation.annotationType();
            if (annotationType == JustTest.class) {
                continue;
            }
            if (annotationType == BootstrapWith.class) {
                return true;
            }
            if (isJustTestComposition(annotationType)) {
                if (composedBootstrapperDiffers(annotationType, expectedBootstrapper, new HashSet<Class<?>>())) {
                    return true;
                }
                continue;
            }
            if (AnnotatedElementUtils.hasAnnotation(annotationType, BootstrapWith.class)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isJustTestComposition(Class<? extends Annotation> annotationType) {
        return AnnotatedElementUtils.hasAnnotation(annotationType, JustTest.class)
                || AnnotatedElementUtils.hasAnnotation(annotationType, JustTestMarker.class);
    }

    private static boolean composedBootstrapperDiffers(Class<?> annotationType, Class<?> expected,
                                                       Set<Class<?>> seen) {
        if (annotationType == null || !annotationType.isAnnotation() || !seen.add(annotationType)) {
            return false;
        }
        if (annotationType == JustTest.class || annotationType == JustTestMarker.class) {
            return false;
        }
        BootstrapWith direct = annotationType.getAnnotation(BootstrapWith.class);
        if (direct != null && direct.value() != expected) {
            return true;
        }
        for (Annotation meta : annotationType.getDeclaredAnnotations()) {
            Class<? extends Annotation> metaType = meta.annotationType();
            if (metaType.getName().startsWith("java.lang.annotation.")) {
                continue;
            }
            if (composedBootstrapperDiffers(metaType, expected, seen)) {
                return true;
            }
        }
        return false;
    }
}
