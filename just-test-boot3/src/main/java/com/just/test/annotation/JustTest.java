package com.just.test.annotation;

import com.just.test.lifecycle.JustTestClassValidationExtension;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTestContextBootstrapper;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.BootstrapWith;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 启用 JustTest 的 Spring Boot 测试基础设施。测试方法使用 {@link CaseSource} 声明 YAML case invocation。
 *
 * <p>该注解定义测试类级执行契约：必须标在具体测试类上，抽象 Support / 基类不得携带；
 * 测试类必须实现 {@code JustTestLifecycle}，类内可执行测试方法只能使用 {@code @CaseSource}；
 * 普通 JUnit 测试方法必须放在未标注 {@code @JustTest} 的独立测试类中。
 * 未实现接口或不兼容的 JUnit 方法会在 {@code BeforeAll} 失败。</p>
 *
 * <p>可以再作为组合注解的元注解。测试类上不要与 {@code @SpringBootTest}、其他
 * {@code @BootstrapWith}、类或 case 方法级 {@code @Transactional}/{@code @Sql} 组合；
 * 框架会在执行前报告这些不兼容配置。组合注解若再引入不同的 bootstrapper，同样失败。</p>
 *
 * <p>框架基础配置由 Spring Test 的 ContextCustomizer 注册，因此这里不声明配置类；
 * Spring Boot 会自动发现消费工程的专用测试启动配置。</p>
 */
@Target({ElementType.TYPE, ElementType.ANNOTATION_TYPE})
@Retention(RetentionPolicy.RUNTIME)
@JustTestMarker
@ExtendWith({JustTestClassValidationExtension.class, SpringExtension.class})
@BootstrapWith(SpringBootTestContextBootstrapper.class)
@ContextConfiguration
@ActiveProfiles("test")
public @interface JustTest {
}
