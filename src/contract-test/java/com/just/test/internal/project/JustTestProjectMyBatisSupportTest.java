package com.just.test.internal.project;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.util.ClassUtils;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JustTestProjectMyBatisSupportTest {

    @Test
    void secondRegistrationKeepsTheFirstDefinitions() {
        DefaultListableBeanFactory registry = new DefaultListableBeanFactory();
        registerAndRunPostProcessor(registry, "com.first.mapper");
        BeanDefinition factory = registry.getBeanDefinition(
                JustTestProjectMyBatisSupport.SQL_SESSION_FACTORY_BEAN_NAME);
        BeanDefinition template = registry.getBeanDefinition(
                JustTestProjectMyBatisSupport.SQL_SESSION_TEMPLATE_BEAN_NAME);
        BeanDefinition scanner = registry.getBeanDefinition(
                JustTestProjectMyBatisSupport.MAPPER_SCANNER_BEAN_NAME);

        registerAndRunPostProcessor(registry, "com.second.mapper");

        assertSame(factory, registry.getBeanDefinition(
                JustTestProjectMyBatisSupport.SQL_SESSION_FACTORY_BEAN_NAME));
        assertSame(template, registry.getBeanDefinition(
                JustTestProjectMyBatisSupport.SQL_SESSION_TEMPLATE_BEAN_NAME));
        assertSame(scanner, registry.getBeanDefinition(
                JustTestProjectMyBatisSupport.MAPPER_SCANNER_BEAN_NAME));
        assertEquals("com.first.mapper", scanner.getPropertyValues().get("basePackage"));
    }

    @Test
    void keepsAnApplicationSqlSessionFactory() {
        DefaultListableBeanFactory registry = new DefaultListableBeanFactory();
        RootBeanDefinition existing = new RootBeanDefinition(Object.class);
        registry.registerBeanDefinition(
                JustTestProjectMyBatisSupport.SQL_SESSION_FACTORY_BEAN_NAME, existing);

        registerAndRunPostProcessor(registry, "com.example.mapper");

        assertSame(existing, registry.getBeanDefinition(
                JustTestProjectMyBatisSupport.SQL_SESSION_FACTORY_BEAN_NAME));
        assertEquals("com.example.mapper", registry.getBeanDefinition(
                JustTestProjectMyBatisSupport.MAPPER_SCANNER_BEAN_NAME).getPropertyValues().get("basePackage"));
        assertEquals(JustTestProjectMyBatisSupport.SQL_SESSION_FACTORY_BEAN_NAME, registry.getBeanDefinition(
                JustTestProjectMyBatisSupport.MAPPER_SCANNER_BEAN_NAME)
                .getPropertyValues().get("sqlSessionFactoryBeanName"));
    }

    @Test
    void suppliesFactoryWhenAutoConfigurationClassIsPresentButNotRegistered() throws Exception {
        URL artifact = Paths.get("target", "test-fixtures", "mybatis-autoconfigure.jar").toUri().toURL();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {artifact}, getClass().getClassLoader())) {
            assertTrue(ClassUtils.isPresent(
                    "org.mybatis.spring.boot.autoconfigure.MybatisAutoConfiguration", loader));
            DefaultListableBeanFactory registry = new DefaultListableBeanFactory();

            registerAndRunPostProcessor(registry, "com.example.mapper", loader);

            assertTrue(registry.containsBeanDefinition(
                    JustTestProjectMyBatisSupport.SQL_SESSION_FACTORY_BEAN_NAME));
            assertTrue(registry.containsBeanDefinition(
                    JustTestProjectMyBatisSupport.SQL_SESSION_TEMPLATE_BEAN_NAME));
            assertEquals(JustTestProjectMyBatisSupport.SQL_SESSION_FACTORY_BEAN_NAME, registry.getBeanDefinition(
                    JustTestProjectMyBatisSupport.MAPPER_SCANNER_BEAN_NAME)
                    .getPropertyValues().get("sqlSessionFactoryBeanName"));
        }
    }

    @Test
    void keepsExistingFactoryWhenAutoConfigurationClassIsPresent() throws Exception {
        URL artifact = Paths.get("target", "test-fixtures", "mybatis-autoconfigure.jar").toUri().toURL();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {artifact}, getClass().getClassLoader())) {
            DefaultListableBeanFactory registry = new DefaultListableBeanFactory();
            RootBeanDefinition existing = new RootBeanDefinition(Object.class);
            registry.registerBeanDefinition(
                    JustTestProjectMyBatisSupport.SQL_SESSION_FACTORY_BEAN_NAME, existing);

            registerAndRunPostProcessor(registry, "com.example.mapper", loader);

            assertSame(existing, registry.getBeanDefinition(
                    JustTestProjectMyBatisSupport.SQL_SESSION_FACTORY_BEAN_NAME));
            assertEquals(JustTestProjectMyBatisSupport.SQL_SESSION_FACTORY_BEAN_NAME, registry.getBeanDefinition(
                    JustTestProjectMyBatisSupport.MAPPER_SCANNER_BEAN_NAME)
                    .getPropertyValues().get("sqlSessionFactoryBeanName"));
        }
    }

    private static void registerAndRunPostProcessor(DefaultListableBeanFactory registry, String mapperPackage) {
        registerAndRunPostProcessor(registry, mapperPackage,
                JustTestProjectMyBatisSupportTest.class.getClassLoader());
    }

    private static void registerAndRunPostProcessor(DefaultListableBeanFactory registry, String mapperPackage,
                                                    ClassLoader classLoader) {
        JustTestProjectMyBatisSupport.register(registry, new String[] {mapperPackage}, classLoader);
        registry.getBean(JustTestProjectMyBatisSupport.FACTORY_REGISTRAR_BEAN_NAME,
                        JustTestProjectMyBatisSupport.class)
                .postProcessBeanDefinitionRegistry(registry);
    }
}
