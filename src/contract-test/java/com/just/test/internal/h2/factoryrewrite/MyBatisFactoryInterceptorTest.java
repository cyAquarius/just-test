package com.just.test.internal.h2.factoryrewrite;

import com.just.test.context.CaseContext;
import com.just.test.internal.config.JustTestDataSourceConfig;
import com.just.test.internal.context.CaseExecutionContext;
import com.just.test.internal.h2.H2MySqlIfInterceptor;
import com.just.test.internal.h2.H2MySqlStringLiteralInterceptor;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Paths;
import java.sql.Timestamp;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MyBatisFactoryInterceptorTest {

    @Test
    void explicitFactoryGetsBothInterceptorsAndRewritesMapperSql() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(JustTestDataSourceConfig.class, ExplicitFactoryApplication.class);
            context.refresh();
            assertFactoryRewrites(context.getBean(SqlSessionFactory.class));
        }
    }

    @Test
    void autoConfiguredFactoryGetsBothInterceptorsAndRewritesMapperSql() throws Exception {
        URL artifact = Paths.get("target", "test-fixtures", "mybatis-autoconfigure.jar").toUri().toURL();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {artifact}, getClass().getClassLoader());
             AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.setClassLoader(loader);
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
                    "myBatisContract", Collections.singletonMap(
                            "mybatis.configuration.map-underscore-to-camel-case", "true")));
            context.register(JustTestDataSourceConfig.class, AutoConfiguredApplication.class);
            context.refresh();

            SqlSessionFactory factory = context.getBean(SqlSessionFactory.class);
            assertTrue(factory.getConfiguration().isMapUnderscoreToCamelCase());
            assertFactoryRewrites(factory);
        }
    }

    private static void assertFactoryRewrites(SqlSessionFactory factory) {
        List<Interceptor> interceptors = factory.getConfiguration().getInterceptors();
        assertTrue(interceptors.stream().anyMatch(interceptor -> interceptor instanceof H2MySqlIfInterceptor),
                interceptors.toString());
        assertTrue(interceptors.stream().anyMatch(
                interceptor -> interceptor instanceof H2MySqlStringLiteralInterceptor), interceptors.toString());

        CaseExecutionContext.bind(new CaseContext("rewrite", "com/just/test/internal/h2/factoryrewrite"));
        try {
            DataSource dataSource = factory.getConfiguration().getEnvironment().getDataSource();
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            jdbcTemplate.execute("CREATE TABLE rewrite_record ("
                    + "id BIGINT PRIMARY KEY, created_at TIMESTAMP NOT NULL)");
            jdbcTemplate.update("INSERT INTO rewrite_record(id, created_at) VALUES (?, ?)",
                    1L, Timestamp.valueOf("2024-03-05 12:30:00"));
            try (SqlSession session = factory.openSession()) {
                assertEquals("2024-03-05", session.getMapper(RewriteMapper.class).rewritten(1L));
            }
        } finally {
            CaseExecutionContext.clear();
        }
    }

    @SpringBootConfiguration
    @MapperScan(basePackageClasses = RewriteMapper.class)
    static class ExplicitFactoryApplication {

        @Bean
        SqlSessionFactory sqlSessionFactory(DataSource dataSource) throws Exception {
            SqlSessionFactoryBean factory = new SqlSessionFactoryBean();
            factory.setDataSource(dataSource);
            return factory.getObject();
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @MapperScan(basePackageClasses = RewriteMapper.class)
    static class AutoConfiguredApplication {
    }
}
