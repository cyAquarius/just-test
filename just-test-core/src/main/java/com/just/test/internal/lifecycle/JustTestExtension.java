package com.just.test.internal.lifecycle;

import com.just.test.annotation.BeforeCase;
import com.just.test.context.CaseContext;
import com.just.test.internal.context.CaseExecutionContext;
import com.just.test.internal.context.CaseParameterException;
import com.just.test.lifecycle.JustTestLifecycle;
import com.just.test.internal.datasource.SchemaInitializer;
import com.just.test.internal.datasource.JustTestRoutingDataSource;
import com.just.test.internal.loader.DataSetLoader;
import com.just.test.internal.mock.JustMockInjector;
import com.just.test.internal.mock.JustMockInterceptActivation;
import com.just.test.mock.StaticMockContext;
import com.just.test.internal.mock.ThreadScopedMockRegistry;
import com.just.test.internal.scope.ThreadScope;
import com.just.test.internal.verifier.DataSetVerifier;
import com.just.test.internal.verifier.ExceptionVerifier;
import com.just.test.internal.verifier.ResultVerifier;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.InvocationInterceptor;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.junit.jupiter.api.extension.ReflectiveInvocationContext;
import org.opentest4j.TestAbortedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.framework.Advised;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * 单个 JustTest case invocation 的完整生命周期。
 *
 * <p>不对消费方提供兼容承诺。由内部 test-template provider 注册为 JUnit 扩展，
 * 因此必须保持 public。</p>
 *
 * <p>执行顺序：case bind / schema / prepare / mock setup → JUnit {@code @BeforeEach}
 * → {@code @BeforeCase} / {@code beforeExecute} / test / {@code afterExecute} / verify
 * → JUnit {@code @AfterEach} → resource cleanup。</p>
 *
 * <p>{@code afterExecute} 在测试方法返回或抛出后始终调用，然后才进行 YAML / 生命周期验证
 * 并决定吞掉还是重新抛出未处理异常，覆盖范围与用户 {@code @AfterEach} 对称。</p>
 */
public final class JustTestExtension implements BeforeEachCallback, AfterEachCallback,
        InvocationInterceptor, ParameterResolver {

    private static final Logger log = LoggerFactory.getLogger(JustTestExtension.class);
    private static final String SCHEMA_LOCATION = "classpath:sql/schema.sql";
    private static final ApplicationContextDiagnostics CONTEXT_DIAGNOSTICS =
            new ApplicationContextDiagnostics();
    private static final TransactionThreadCleanup TRANSACTION_THREAD_CLEANUP =
            new TransactionThreadCleanup();

    private final CaseContext caseContext;
    private ApplicationContext applicationContext;
    private JustTestRoutingDataSource routingDataSource;
    private StaticMockContext staticMockContext;
    private JdbcTemplate jdbcTemplate;
    private JustTestLifecycle lifecycle;
    private boolean caseBound;

    public JustTestExtension(CaseContext caseContext) {
        if (caseContext == null) {
            throw new IllegalArgumentException("caseContext must not be null");
        }
        this.caseContext = caseContext;
    }

    @Override
    public boolean supportsParameter(ParameterContext parameterContext,
                                     ExtensionContext extensionContext) {
        return parameterContext.getParameter().getType() == CaseContext.class;
    }

    @Override
    public Object resolveParameter(ParameterContext parameterContext,
                                   ExtensionContext extensionContext) {
        return caseContext;
    }

    @Override
    public void beforeEach(ExtensionContext extensionContext) throws Exception {
        caseContext.getParams();
        Object testInstance = extensionContext.getRequiredTestInstance();
        if (!(testInstance instanceof JustTestLifecycle)) {
            throw new IllegalStateException(String.format(
                    "[JustTest] %s must implement JustTestLifecycle",
                    testInstance.getClass().getName()));
        }
        lifecycle = (JustTestLifecycle) testInstance;
        applicationContext = SpringExtension.getApplicationContext(extensionContext);
        CONTEXT_DIAGNOSTICS.observe(applicationContext);
        jdbcTemplate = requireJdbcTemplate(applicationContext);

        CaseExecutionContext.bind(caseContext);
        caseBound = true;
        try {
            Throwable staleResourceFailure = TRANSACTION_THREAD_CLEANUP.cleanup(
                    applicationContext, caseContext.getCaseName(), LeakPhase.BEFORE_CASE, null);
            if (staleResourceFailure != null) {
                throw asException(staleResourceFailure);
            }
            routingDataSource = beginCaseDatabase(applicationContext);
            prepareCaseData();

            ThreadScope.resetCurrentThread();
            JustMockInterceptActivation.activate(testInstance, applicationContext);
            prewarmThreadScopedMocks(applicationContext);
            JustMockInjector.injectJustMocks(testInstance, applicationContext);

            staticMockContext = new StaticMockContext(applicationContext);
            lifecycle.configureStaticMocks(caseContext, staticMockContext);
            warnIfMultipleContexts(testInstance.getClass());
        } catch (Throwable failure) {
            warnFailure(extensionContext, failure);
            Throwable cleanupFailure = cleanupCaseResources();
            if (cleanupFailure != null) {
                if (failure instanceof TestAbortedException) {
                    cleanupFailure.addSuppressed(failure);
                    throw asException(cleanupFailure);
                }
                failure.addSuppressed(cleanupFailure);
            }
            throw asException(failure);
        }
    }

    @Override
    public void interceptTestTemplateMethod(Invocation<Void> invocation,
                                            ReflectiveInvocationContext<Method> invocationContext,
                                            ExtensionContext extensionContext) throws Throwable {
        try {
            invokeBeforeCaseMethods(extensionContext, caseContext.getCaseName());
            lifecycle.beforeExecute(caseContext);

            TestAbortedException aborted = null;
            Error testError = null;
            CaseParameterException parameterError = null;
            try {
                // JUnit test-template 方法是 void；结果必须由测试调用 CaseContext#setResult。
                invocation.proceed();
            } catch (TestAbortedException failure) {
                aborted = failure;
            } catch (CaseParameterException failure) {
                // 参数读取/转换发生在业务调用之前。expect_exception 不能把它或它的 cause 当成预期异常。
                parameterError = failure;
                caseContext.setException(failure);
            } catch (Error failure) {
                // AssertionError / AssertionFailedError / VirtualMachineError 是测试失败，
                // 与 @BeforeCase 一样直接抛出，不进入 expect_exception 校验。
                // afterExecute 仍执行：测试方法已经抛出。
                testError = failure;
                caseContext.setException(failure);
            } catch (Throwable failure) {
                caseContext.setException(failure);
                log.debug("[JustTest] Exception captured for case [{}]: {}",
                        caseContext.getCaseName(), failure.getClass().getSimpleName());
            }

            try {
                lifecycle.afterExecute(caseContext);
            } catch (Throwable afterExecuteFailure) {
                throw preferReportedFailure(aborted, testError, parameterError, afterExecuteFailure);
            }
            if (aborted != null) {
                throw aborted;
            }
            if (testError != null) {
                throw testError;
            }
            if (parameterError != null) {
                throw parameterError;
            }
            verifyCase();
        } catch (Throwable failure) {
            warnFailure(extensionContext, failure);
            throw failure;
        }
    }

    @Override
    public void afterEach(ExtensionContext extensionContext) throws Exception {
        Throwable executionFailure = extensionContext.getExecutionException().orElse(null);
        if (executionFailure != null) {
            warnFailure(extensionContext, executionFailure);
        }
        Throwable cleanupFailure = cleanupCaseResources();
        if (cleanupFailure == null) {
            return;
        }
        if (executionFailure != null && !(executionFailure instanceof TestAbortedException)) {
            executionFailure.addSuppressed(cleanupFailure);
            return;
        }
        throw asException(cleanupFailure);
    }

    private void prepareCaseData() {
        SchemaInitializer.initialize(jdbcTemplate, SCHEMA_LOCATION);
        DataSetLoader.load(jdbcTemplate, caseContext.getCasePath());
        log.debug("[JustTest] Data prepared for case: {}", caseContext.getCaseName());
    }

    private void verifyCase() throws Throwable {
        if (caseContext.getException() instanceof TestAbortedException) {
            throw caseContext.getException();
        }
        List<String> failures = new ArrayList<>();
        String casePath = caseContext.getCasePath();

        boolean exceptionHandled = verifyHook(() -> lifecycle.verifyException(caseContext));
        if (!exceptionHandled) {
            verifyBuiltIn(() -> {
                if (caseContext.getException() != null) {
                    failures.addAll(ExceptionVerifier.verify(caseContext.getException(), casePath));
                } else if (ExceptionVerifier.hasExpectException(casePath)) {
                    failures.add("[exception]: expected exception but none was thrown");
                }
            });
        }
        if (!verifyHook(() -> lifecycle.verifyResult(caseContext))) {
            verifyBuiltIn(() -> failures.addAll(ResultVerifier.verify(caseContext.getResult(), casePath)));
        }
        if (!verifyHook(() -> lifecycle.verifyDatabase(caseContext, jdbcTemplate))) {
            verifyBuiltIn(() -> failures.addAll(DataSetVerifier.verify(jdbcTemplate, casePath)));
        }

        boolean unexpectedException = !exceptionHandled
                && caseContext.getException() != null
                && !ExceptionVerifier.hasExpectException(casePath);
        if (!failures.isEmpty()) {
            StringBuilder message = new StringBuilder("[JustTest] Verification failed for case [")
                    .append(caseContext.getCaseName()).append("]:\n");
            for (String failure : failures) {
                message.append("  - ").append(failure).append("\n");
            }
            AssertionError error = new AssertionError(message.toString());
            if (caseContext.getException() != null) {
                error.addSuppressed(caseContext.getException());
            }
            throw error;
        }
        if (unexpectedException) {
            throw caseContext.getException();
        }
        log.debug("[JustTest] Verification passed for case: {}", caseContext.getCaseName());
    }

    /**
     * 断言失败和参数转换错误优先于 assumption 中止。另一侧作为 suppressed 保留。
     * 两边都是中止时仍报告中止。afterExecute 的其他失败仍是主失败，并跳过 YAML 验证。
     */
    private Throwable preferReportedFailure(TestAbortedException aborted,
                                            Error testError,
                                            CaseParameterException parameterError,
                                            Throwable afterExecuteFailure) {
        Throwable primaryTestFailure = testError != null ? testError : parameterError;
        boolean afterAbort = afterExecuteFailure instanceof TestAbortedException;
        if (primaryTestFailure != null && afterAbort) {
            if (primaryTestFailure != afterExecuteFailure) {
                primaryTestFailure.addSuppressed(afterExecuteFailure);
            }
            return primaryTestFailure;
        }
        if (aborted != null && !afterAbort) {
            if (aborted != afterExecuteFailure) {
                afterExecuteFailure.addSuppressed(aborted);
            }
            return afterExecuteFailure;
        }
        if (aborted != null) {
            if (aborted != afterExecuteFailure) {
                aborted.addSuppressed(afterExecuteFailure);
            }
            return aborted;
        }
        if (primaryTestFailure != null && primaryTestFailure != afterExecuteFailure) {
            afterExecuteFailure.addSuppressed(primaryTestFailure);
        }
        Throwable caseException = caseContext.getException();
        if (caseException != null
                && caseException != afterExecuteFailure
                && caseException != primaryTestFailure) {
            afterExecuteFailure.addSuppressed(caseException);
        }
        return afterExecuteFailure;
    }

    private boolean verifyHook(BooleanSupplier hook) throws Throwable {
        try {
            return hook.getAsBoolean();
        } catch (Throwable failure) {
            attachCaseException(failure);
            throw failure;
        }
    }

    /**
     * 内置校验抛配置错误时，配置错误仍是主失败，用例里的原始异常作为 suppressed。
     * 不包住整个 {@link #verifyCase}：用户钩子已经由 {@link #verifyHook} 附加过一次。
     */
    private void verifyBuiltIn(VerifierCall verifier) throws Throwable {
        try {
            verifier.run();
        } catch (Throwable failure) {
            attachCaseException(failure);
            throw failure;
        }
    }

    private void attachCaseException(Throwable failure) {
        Throwable original = caseContext.getException();
        if (original != null && original != failure) {
            failure.addSuppressed(original);
        }
    }

    @FunctionalInterface
    private interface VerifierCall {
        void run() throws Throwable;
    }

    private Throwable cleanupCaseResources() {
        if (!caseBound) {
            return null;
        }
        Throwable failure = null;
        failure = closeStaticMocks(failure);
        failure = resetInterceptStubs(failure);
        failure = clearThreadScope(failure);
        failure = TRANSACTION_THREAD_CLEANUP.cleanup(
                applicationContext, caseContext.getCaseName(), LeakPhase.AFTER_CASE, failure);
        failure = releaseCaseDatabase(failure);
        try {
            CaseExecutionContext.clear();
        } finally {
            applicationContext = null;
            caseBound = false;
        }
        return failure;
    }

    private Throwable closeStaticMocks(Throwable failure) {
        try {
            if (staticMockContext != null) {
                staticMockContext.close();
            }
        } catch (Throwable cleanupFailure) {
            failure = appendFailure(failure, cleanupFailure);
        } finally {
            staticMockContext = null;
        }
        return failure;
    }

    private Throwable resetInterceptStubs(Throwable failure) {
        try {
            JustMockInterceptActivation.resetStubsAndClear(applicationContext);
        } catch (Throwable cleanupFailure) {
            failure = appendFailure(failure, cleanupFailure);
        }
        return failure;
    }

    private Throwable clearThreadScope(Throwable failure) {
        try {
            ThreadScope.clearCurrentThread();
        } catch (Throwable cleanupFailure) {
            failure = appendFailure(failure, cleanupFailure);
        }
        return failure;
    }

    private Throwable releaseCaseDatabase(Throwable failure) {
        try {
            if (routingDataSource != null) {
                routingDataSource.releaseCurrentCase();
            }
        } catch (Throwable cleanupFailure) {
            failure = appendFailure(failure, cleanupFailure);
        } finally {
            routingDataSource = null;
        }
        return failure;
    }

    private Throwable appendFailure(Throwable failure, Throwable additional) {
        if (failure == null) {
            return additional;
        }
        failure.addSuppressed(additional);
        return failure;
    }

    private void warnIfMultipleContexts(Class<?> testClass) {
        if (CONTEXT_DIAGNOSTICS.markRiskWarning()) {
            log.warn("[JustTest] Multiple Spring ApplicationContexts detected for {}. "
                            + "If application code uses a static ContextHolder, factory, or registry, "
                            + "ensure configureStaticMocks() covers the relevant static gateway.",
                    testClass.getName());
        }
    }

    private void warnFailure(ExtensionContext extensionContext, Throwable failure) {
        Class<?> testClass = extensionContext.getRequiredTestClass();
        if (CONTEXT_DIAGNOSTICS.markFailureWarningFor(testClass)) {
            log.warn("[JustTest] Case [{}] failed with {} while multiple Spring ApplicationContexts "
                            + "were observed. Check JVM static ContextHolder/factory/registry state and "
                            + "ensure configureStaticMocks() covers the relevant gateway.",
                    caseContext.getCaseName(), failure.getClass().getName());
        }
    }

    private JustTestRoutingDataSource beginCaseDatabase(ApplicationContext context) {
        JustTestRoutingDataSource dataSource = requireRoutingDataSource(context);
        dataSource.beginCase();
        return dataSource;
    }

    /**
     * 解析框架拥有的 {@link JustTestRoutingDataSource}；缺失视为配置错误。
     */
    static JustTestRoutingDataSource requireRoutingDataSource(ApplicationContext applicationContext) {
        try {
            return applicationContext.getBean(JustTestRoutingDataSource.class);
        } catch (NoSuchBeanDefinitionException e) {
            throw new IllegalStateException(
                    "[JustTest] JustTestRoutingDataSource is missing. "
                            + "@JustTest owns H2 infrastructure and requires the framework routing DataSource; "
                            + "this is a configuration error.", e);
        }
    }

    /**
     * 解析框架拥有的唯一 {@link JdbcTemplate}；缺失视为配置错误，多个候选仍暴露歧义。
     */
    static JdbcTemplate requireJdbcTemplate(ApplicationContext applicationContext) {
        try {
            return applicationContext.getBean(JdbcTemplate.class);
        } catch (NoUniqueBeanDefinitionException e) {
            throw e;
        } catch (NoSuchBeanDefinitionException e) {
            throw new IllegalStateException(
                    "[JustTest] JdbcTemplate is missing. "
                            + "@JustTest owns H2 infrastructure and requires the framework JdbcTemplate; "
                            + "this is a configuration error.", e);
        }
    }

    private void prewarmThreadScopedMocks(ApplicationContext context) {
        ThreadScopedMockRegistry registry;
        try {
            registry = context.getBean(ThreadScopedMockRegistry.class);
        } catch (NoSuchBeanDefinitionException e) {
            return;
        }
        for (String beanName : registry.getBeanNames()) {
            try {
                Object bean = context.getBean(beanName);
                if (bean instanceof Advised) {
                    ((Advised) bean).getTargetSource().getTarget();
                }
            } catch (Exception e) {
                log.warn("[JustTest] Failed to prewarm thread-scoped mock '{}': {}", beanName, e.getMessage());
            }
        }
    }

    private void invokeBeforeCaseMethods(ExtensionContext extensionContext, String caseName) {
        Object testInstance = extensionContext.getRequiredTestInstance();
        List<Class<?>> hierarchy = new ArrayList<>();
        for (Class<?> type = testInstance.getClass(); type != null && type != Object.class;
             type = type.getSuperclass()) {
            hierarchy.add(type);
        }
        // 与 JUnit @BeforeEach 一致：先父类后子类。同类按方法名，避免 getDeclaredMethods 顺序不确定。
        // 覆写且重新标注时只保留最派生方法。invoke 会虚分派，父子 Method 各调一次会把子类方法体执行两遍。
        // 接口 default 方法不在这条类继承链上，不收集。
        Collections.reverse(hierarchy);
        List<Method> selected = new ArrayList<>();
        for (Class<?> type : hierarchy) {
            Method[] methods = type.getDeclaredMethods();
            Arrays.sort(methods, Comparator.comparing(Method::getName));
            for (Method method : methods) {
                if (isOverridableInstance(method)) {
                    dropOverridden(selected, method);
                }
                if (method.isAnnotationPresent(BeforeCase.class) && !method.isBridge()) {
                    selected.add(method);
                }
            }
        }
        for (Method method : selected) {
            if (method.getAnnotation(BeforeCase.class).value().equals(caseName)) {
                invokeBeforeCaseMethod(testInstance, method, caseName);
            }
        }
    }

    /**
     * 去掉被 {@code derived} 覆盖的较不派生方法，让覆写留在子类自己的位置上。
     */
    private static void dropOverridden(List<Method> selected, Method derived) {
        Iterator<Method> iterator = selected.iterator();
        while (iterator.hasNext()) {
            if (overrides(derived, iterator.next())) {
                iterator.remove();
            }
        }
    }

    private static boolean isOverridableInstance(Method method) {
        int modifiers = method.getModifiers();
        return !Modifier.isStatic(modifiers) && !Modifier.isPrivate(modifiers);
    }

    /**
     * {@code derived} 是否覆盖 {@code base}。private / static 不覆盖。
     * 包访问方法只在同一包内覆盖。
     */
    private static boolean overrides(Method derived, Method base) {
        if (!isOverridableInstance(derived) || !isOverridableInstance(base)) {
            return false;
        }
        if (!derived.getName().equals(base.getName())
                || !Arrays.equals(derived.getParameterTypes(), base.getParameterTypes())) {
            return false;
        }
        if (derived.getDeclaringClass() == base.getDeclaringClass()
                || !base.getDeclaringClass().isAssignableFrom(derived.getDeclaringClass())) {
            return false;
        }
        if (isPackagePrivate(derived) || isPackagePrivate(base)) {
            return packageName(derived.getDeclaringClass()).equals(packageName(base.getDeclaringClass()));
        }
        return true;
    }

    private static boolean isPackagePrivate(Method method) {
        int modifiers = method.getModifiers();
        return !Modifier.isPublic(modifiers)
                && !Modifier.isProtected(modifiers)
                && !Modifier.isPrivate(modifiers);
    }

    private static String packageName(Class<?> type) {
        String name = type.getName();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(0, dot);
    }

    private void invokeBeforeCaseMethod(Object testInstance, Method method, String caseName) {
        try {
            method.setAccessible(true);
            method.invoke(testInstance);
            log.debug("[JustTest] Invoked @BeforeCase(\"{}\") -> {}", caseName, method.getName());
        } catch (Exception e) {
            Throwable cause = e instanceof InvocationTargetException ? e.getCause() : e;
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            if (cause instanceof TestAbortedException) {
                throw (TestAbortedException) cause;
            }
            throw new RuntimeException(String.format(
                    "[JustTest] @BeforeCase(\"%s\") method %s failed: %s",
                    caseName, method.getName(), cause.getMessage()), cause);
        }
    }

    private Exception asException(Throwable failure) {
        if (failure instanceof Error) {
            throw (Error) failure;
        }
        if (failure instanceof Exception) {
            return (Exception) failure;
        }
        return new RuntimeException(failure);
    }
}
