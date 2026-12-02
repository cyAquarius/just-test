package com.just.test.demo.project.testconfigapp;

import com.just.test.annotation.JustTestProject;
import com.just.test.demo.project.testconfigapp.fixtures.ImportedTestOnlyConfig;
import org.springframework.context.annotation.Import;

/** 扫描根包含测试专用配置；显式导入的测试配置仍应进入 Context。 */
@JustTestProject(basePackages = "com.just.test.demo.project.testconfigapp.fixtures")
@Import(ImportedTestOnlyConfig.class)
public class JustTestApplication {
}
