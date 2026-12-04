package com.just.test.internal.h2;

import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.defaults.DefaultSqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class JustTestMyBatisInterceptorConfigurerTest {

    @Test
    void installsEachCompatibilityInterceptorOnce() {
        Configuration configuration = new Configuration();
        SqlSessionFactory factory = new DefaultSqlSessionFactory(configuration);
        JustTestMyBatisInterceptorConfigurer configurer = new JustTestMyBatisInterceptorConfigurer();

        assertSame(factory, configurer.postProcessAfterInitialization(factory, "sqlSessionFactory"));
        configurer.postProcessAfterInitialization(factory, "sqlSessionFactory");

        assertEquals(2, configuration.getInterceptors().size());
        assertEquals(H2MySqlIfInterceptor.class, configuration.getInterceptors().get(0).getClass());
        assertEquals(H2MySqlStringLiteralInterceptor.class,
                configuration.getInterceptors().get(1).getClass());
    }

    @Test
    void repairsAFactoryCreatedBeforeThePostProcessor() {
        Configuration configuration = new Configuration();
        SqlSessionFactory factory = new DefaultSqlSessionFactory(configuration);
        GenericApplicationContext context = new GenericApplicationContext();
        context.getBeanFactory().registerSingleton("sqlSessionFactory", factory);
        context.refresh();
        try {
            JustTestMyBatisInterceptorConfigurer configurer = new JustTestMyBatisInterceptorConfigurer();
            configurer.setBeanFactory(context.getBeanFactory());
            configurer.afterSingletonsInstantiated();
            configurer.afterSingletonsInstantiated();

            assertEquals(2, configuration.getInterceptors().size());
            assertEquals(H2MySqlIfInterceptor.class, configuration.getInterceptors().get(0).getClass());
            assertEquals(H2MySqlStringLiteralInterceptor.class,
                    configuration.getInterceptors().get(1).getClass());
        } finally {
            context.close();
        }
    }
}
