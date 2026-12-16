package com.just.test.internal.mock;

import com.just.test.internal.project.JustTestProjectFeignAutoMock;
import org.springframework.core.AliasRegistry;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 保存已解析的字段定义到逻辑 Bean 名的绑定。
 *
 * <p>共享 Context 时，后启动的测试类不会再次跑 Bean 替换。字段若没有精确绑定，
 * 就按类型对上已经注册的 {@code @ThreadScopedMock} 或 Feign auto-mock。</p>
 */
public class JustMockBindings {

    private final Map<JustMockDefinition, String> beanNames;
    private final Map<String, List<String>> aliases = new LinkedHashMap<>();
    private final JustMockInterceptPlan interceptPlan;

    JustMockBindings(Map<JustMockDefinition, String> beanNames) {
        this(beanNames, JustMockInterceptPlan.none());
    }

    JustMockBindings(Map<JustMockDefinition, String> beanNames, JustMockInterceptPlan interceptPlan) {
        this(beanNames, interceptPlan, null);
    }

    JustMockBindings(Map<JustMockDefinition, String> beanNames, JustMockInterceptPlan interceptPlan,
                     AliasRegistry registry) {
        if (registry != null) {
            beanNames.values().forEach(name -> aliases.put(name, Arrays.asList(registry.getAliases(name))));
        }
        this.beanNames = Collections.unmodifiableMap(new LinkedHashMap<JustMockDefinition, String>(beanNames));
        this.interceptPlan = interceptPlan == null ? JustMockInterceptPlan.none() : interceptPlan;
    }

    String getBeanName(JustMockDefinition definition) {
        if (definition == null) {
            return null;
        }
        String exact = beanNames.get(definition);
        if (exact != null) {
            return exact;
        }
        if (definition.isSpy() || !definition.isFieldDeclaration()) {
            return null;
        }
        String matched = matchShared(definition);
        if (matched != null) {
            return matched;
        }
        if (interceptPlan.isProject()) {
            throw interceptPlan.notInstalled(definition);
        }
        return null;
    }

    private String matchShared(JustMockDefinition definition) {
        String explicit = definition.getExplicitBeanName();
        String matched = null;
        for (Map.Entry<JustMockDefinition, String> entry : beanNames.entrySet()) {
            JustMockDefinition source = entry.getKey();
            if (source.isFieldDeclaration() || source.isSpy()) {
                continue;
            }
            boolean intercept = JustMockInterceptActivation.SOURCE.equals(source.sourceLabel());
            boolean threadScoped = isKnownThreadScopedSource(source);
            if (!intercept && !threadScoped) {
                continue;
            }
            if (!typesCompatible(definition.getType(), source.getType())) {
                continue;
            }
            String beanName = entry.getValue();
            if (definition.hasQualifierAnnotations()
                    && !definition.qualifierSelects(beanName)
                    && !definition.qualifierSelects(source.getExplicitBeanName())) {
                continue;
            }
            if (explicit != null && !explicit.isEmpty()
                    && !explicit.equals(beanName)
                    && !explicit.equals(source.getExplicitBeanName())
                    && !aliases.getOrDefault(beanName, Collections.emptyList()).contains(explicit)) {
                continue;
            }
            if (matched != null && !matched.equals(beanName)) {
                throw new IllegalStateException("[JustMock] Multiple thread-scoped mocks match "
                        + definition.describe() + ". Candidates include '" + matched + "' and '"
                        + beanName + "'. Use @JustMock(name = \"...\") or @Qualifier. "
                        + "JustTest does not choose between them or auto-exclude auto-configurations.");
            }
            matched = beanName;
        }
        return matched;
    }

    private static boolean isKnownThreadScopedSource(JustMockDefinition source) {
        String label = source.sourceLabel();
        return "@ThreadScopedMock".equals(label)
                || JustTestProjectFeignAutoMock.SOURCE.equals(label);
    }

    private static boolean typesCompatible(Class<?> fieldType, Class<?> sourceType) {
        return fieldType.isAssignableFrom(sourceType);
    }
}
