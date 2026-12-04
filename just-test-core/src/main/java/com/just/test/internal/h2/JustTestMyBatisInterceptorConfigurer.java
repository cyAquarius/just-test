package com.just.test.internal.h2;

import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.SingletonBeanRegistry;

/**
 * 自动把 JustTest 的 H2 兼容拦截器安装到应用提供的 MyBatis SqlSessionFactory。
 *
 * <p>显式 {@code @Bean} 里调用 {@code SqlSessionFactoryBean.getObject()} 时，工厂可能在
 * 本后处理器注册前就被创建，{@code postProcessAfterInitialization} 看不到它。
 * 单例都就绪后再扫一遍已经创建的工厂，把漏装的拦截器补上。之后才创建的工厂仍走后处理器。
 * 不在这里包一层工厂：应用自己提供的工厂必须同样被扫到。</p>
 */
public class JustTestMyBatisInterceptorConfigurer implements BeanPostProcessor, BeanFactoryAware,
        SmartInitializingSingleton {

    private BeanFactory beanFactory;

    @Override
    public void setBeanFactory(BeanFactory beanFactory) {
        this.beanFactory = beanFactory;
    }

    @Override
    public Object postProcessBeforeInitialization(Object bean, String beanName) throws BeansException {
        return bean;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (bean instanceof SqlSessionFactory) {
            install(((SqlSessionFactory) bean).getConfiguration());
        }
        return bean;
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (!(beanFactory instanceof ListableBeanFactory) || !(beanFactory instanceof SingletonBeanRegistry)) {
            return;
        }
        ListableBeanFactory listable = (ListableBeanFactory) beanFactory;
        SingletonBeanRegistry singletons = (SingletonBeanRegistry) beanFactory;
        // allowEagerInit=false，避免为了判断类型去初始化无关的 FactoryBean。
        // 只修补已经创建的工厂；尚未创建的留给上面的后处理器。
        String[] names = listable.getBeanNamesForType(SqlSessionFactory.class, false, false);
        for (int i = 0; i < names.length; i++) {
            if (!singletons.containsSingleton(names[i])) {
                continue;
            }
            Object bean = listable.getBean(names[i]);
            if (bean instanceof SqlSessionFactory) {
                install(((SqlSessionFactory) bean).getConfiguration());
            }
        }
    }

    static void install(Configuration configuration) {
        addIfAbsent(configuration, H2MySqlIfInterceptor.class, new H2MySqlIfInterceptor());
        addIfAbsent(configuration, H2MySqlStringLiteralInterceptor.class,
                new H2MySqlStringLiteralInterceptor());
    }

    private static void addIfAbsent(Configuration configuration,
                                    Class<? extends Interceptor> interceptorType,
                                    Interceptor interceptor) {
        for (Interceptor existing : configuration.getInterceptors()) {
            if (interceptorType.isInstance(existing)) {
                return;
            }
        }
        configuration.addInterceptor(interceptor);
    }
}
