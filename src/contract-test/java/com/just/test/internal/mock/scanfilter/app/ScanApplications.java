package com.just.test.internal.mock.scanfilter.app;

import com.just.test.annotation.JustTestProject;
import com.just.test.internal.mock.scanfilter.fixtures.excluded.ExcludedMockConfig;
import com.just.test.internal.mock.scanfilter.projectfixtures.ProjectScopedConfig;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;

public final class ScanApplications {
    public static final String EXCLUDED_PACKAGE =
            "com.just.test.internal.mock.scanfilter.fixtures.excluded";
    public static final String KEEPER_PACKAGE =
            "com.just.test.internal.mock.scanfilter.fixtures.keeper";
    public static final String PROJECT_PACKAGE =
            "com.just.test.internal.mock.scanfilter.projectfixtures";

    private ScanApplications() {
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @ComponentScan(
            basePackages = EXCLUDED_PACKAGE,
            excludeFilters = @ComponentScan.Filter(
                    type = FilterType.ASSIGNABLE_TYPE, classes = ExcludedMockConfig.class))
    public static class ExcludeByTypeApplication {
    }

    @SpringBootConfiguration
    @ComponentScan(
            basePackages = {EXCLUDED_PACKAGE, KEEPER_PACKAGE},
            excludeFilters = @ComponentScan.Filter(
                    type = FilterType.ASSIGNABLE_TYPE, classes = ExcludedMockConfig.class))
    public static class KeeperApplication {
    }

    @SpringBootConfiguration
    @ComponentScan(
            basePackages = {EXCLUDED_PACKAGE, KEEPER_PACKAGE},
            excludeFilters = @ComponentScan.Filter(
                    type = FilterType.REGEX, pattern = ".*\\.ExcludedMockConfig"))
    public static class ExcludeByRegexApplication {
    }

    @SpringBootConfiguration
    @ComponentScan(
            basePackages = KEEPER_PACKAGE,
            excludeFilters = @ComponentScan.Filter(
                    type = FilterType.CUSTOM, classes = TypeExcludeFilter.class))
    public static class CustomFilterApplication {
    }

    @JustTestProject(
            basePackages = PROJECT_PACKAGE,
            excludeFilters = @ComponentScan.Filter(
                    type = FilterType.ASSIGNABLE_TYPE, classes = ProjectScopedConfig.class))
    public static class ProjectExcludeApplication {
    }

    @JustTestProject(basePackages = PROJECT_PACKAGE)
    public static class ProjectPlainApplication {
    }
}
