# 贡献指南

本仓库是可复用的 JustTest 测试工具库。协作默认使用中文，代码标识符与命令保持英文。产品说明见 [README.zh-CN.md](README.zh-CN.md)。

## 不要用 `[skip ci]` 跳过结构或依赖变更

GitHub 的 `[skip ci]` / `[ci skip]` 会跳过本仓库的验证与发布工作流。下列变更**不得**带该标记：

- 模块结构、`pom.xml`、依赖或 BOM 版本
- `just-test-core` / `just-test-boot2` / `just-test-boot3` 的源码
- 契约测试、消费烟测、CI workflow

不要用 `[skip ci]` 代替本应执行的验证。纯 Markdown / `LICENSE` 路径的 push 仍会跑 Boot 2、Boot 3 和 Boot 4 验证。

## 版本与发布

父 POM 当前版本为 `1.2.15`。Maven Central 已发布版本为 `1.2.15`；本地 `mvn install` 使用 `1.2.15` 坐标。正式版只上传 `just-test-boot2` 与 `just-test-boot3`（core 打进 JAR），不走 GitHub Packages。

发布时：

1. `main` 上验证通过，不要使用 `[skip ci]`；父 POM 版本必须已经是要发布的 `X.Y.Z`；
2. 打与 POM 完全一致的 `vX.Y.Z` tag 并 push。CI 校验 tag（去掉前缀 `v`）等于 `project.version`，不再用 tag 改写 POM；
3. 发布 job 只在 `main` 或 tag 上运行。`workflow_dispatch` 仍可用于重试，但必须从 `main` 或该 tag 触发；
4. 上传前会把暂存的 shaded JAR 与 flattened POM 装进隔离本地仓库，做静态检查（POM 不含 core / parent，JAR / sources / javadoc 含 core 公开 API）并跑消费烟测；
5. 仓库需已配置 Secrets：`CENTRAL_USERNAME`、`CENTRAL_PASSWORD`、`GPG_PRIVATE_KEY`、`GPG_PASSPHRASE`。

## 如何构建与验证

消费烟测使用独立 POM，不要折入父 reactor。坐标仍是 `just-test-boot2` 与 `just-test-boot3`。

仅有 Java 8 时可验证 Boot 2：

```bash
JAVA_HOME=/path/to/jdk8 PATH="$JAVA_HOME/bin:$PATH" \
  mvn --batch-mode --no-transfer-progress -pl just-test-boot2 -am clean install
JAVA_HOME=/path/to/jdk8 PATH="$JAVA_HOME/bin:$PATH" \
  mvn --batch-mode --no-transfer-progress -f smoke-tests/boot2/pom.xml clean test
```

Java 17 环境可验证 Boot 3 基线（3.5.16，MyBatis 测试夹具 3.0.5）：

```bash
JAVA_HOME=/path/to/jdk17 PATH="$JAVA_HOME/bin:$PATH" \
  mvn --batch-mode --no-transfer-progress -pl just-test-boot3 -am clean install
JAVA_HOME=/path/to/jdk17 PATH="$JAVA_HOME/bin:$PATH" \
  mvn --batch-mode --no-transfer-progress -f smoke-tests/boot3/pom.xml clean test
```

同一 `just-test-boot3` 在 Spring Boot 4.2.0 上的验证（夹具换成 4.1.0，不替换上面的 Boot 3 基线）：

```bash
JAVA_HOME=/path/to/jdk17 PATH="$JAVA_HOME/bin:$PATH" \
  mvn --batch-mode --no-transfer-progress -pl just-test-boot3 -am -Pverify-spring-boot-4 clean install
JAVA_HOME=/path/to/jdk17 PATH="$JAVA_HOME/bin:$PATH" \
  mvn --batch-mode --no-transfer-progress -f smoke-tests/boot4/pom.xml clean test
```

两个坐标共用 `src/contract-test`。Boot 4 验证跑的是同一份契约测试。Java 17 下的 `mvn clean install` 不能替代真实 Java 8 验证。本地同时用 Java 8/17 Toolchains 构建时可用 `-Pdual-jdk-release`。`-Pverify-spring-boot-4` 只在 `just-test-boot3` 上生效，发布构建不要带它。
