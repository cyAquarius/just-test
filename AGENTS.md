# just-test

- 默认使用中文协作，代码标识符和命令保持英文。
- 本仓库是可复用的测试工具库，不得引入特定业务项目的包、依赖、表结构或用例。
- 框架代码统一放在 `com.just.test` 下。稳定公开 API 仅限 `annotation`（含 `@JustSpy`）、`CaseContext`、`JustTestLifecycle`、`StaticMockContext`，以及 Boot 模块的 `@JustTest` / `@JustTestProject`；`JustTestClassValidationExtension` 由 `@JustTest` 元注解注册，勿直接依赖。引擎实现放在 `com.just.test.internal`，不对消费方提供兼容承诺。
- 仅用于演示的代码放在 `src/contract-test` 的 `com.just.test.demo` 下（boot2 / boot3 的 `testSourceDirectory`）。
- JustTest 的公开运行模型只面向 Spring Boot；`@JustTest` 统一负责 Boot TestContext 启动，不新增非 Boot 模式，也不要求消费测试重复声明 Boot bootstrap 注解。
- 发布坐标只有两个，按使用方的 Spring Boot 代际选择，不要按 JDK 改名：`just-test-boot2` 用于 Boot 2，最低 Java 8；`just-test-boot3` 用于 Boot 3 和 Boot 4，最低 Java 17。Java 17 上的 Boot 2 仍用 `just-test-boot2`。不要新增 boot4 模块或坐标，也不要把坐标改成 jdk8 / jdk17。
- CI 基线：`just-test-boot2` = Java 8 + Spring Boot 2.7.18；`just-test-boot3` 的默认构建和 Boot 3 验证 = Java 17 + Spring Boot 3.5.16，MyBatis 测试夹具 `mybatis-spring-boot-autoconfigure` 3.0.5。同一 `just-test-boot3` 另在 Spring Boot 4.2.0 上验证契约测试和消费烟测（`-Pverify-spring-boot-4`，夹具 4.1.0，烟测在 `smoke-tests/boot4`）。不要用 Boot 4 基线替换 Boot 3 基线，也不要为 Boot 4 在产品代码里做运行时版本分支，或把 Boot 4 小版本铺成矩阵。
- 父 reactor 模块为 `just-test-core`、`just-test-boot2`、`just-test-boot3`。消费烟测在 `smoke-tests/boot2`、`smoke-tests/boot3`，以及用 Boot 4 parent 消费 `just-test-boot3` 的 `smoke-tests/boot4`。共享语义放 `just-test-core`。改 boot2 必须保持 Java 8 兼容；改 boot3 不得破坏 boot2，也不得让 Boot 3 基线或 Boot 4 验证失效。共享 `just-test-core` 的改动需同时考虑这两个坐标，以及 Boot 4 验证。
- Java 构建和测试直接使用 Maven。
- 重叠屏障契约不要移回默认 Surefire execution：`ConcurrentCasesJustTest` 留在 boot2/boot3 的 `concurrent-case-contract`，`ParallelFirstJustTest` / `ParallelSecondJustTest` 留在 `parallel-class-contract`（同一份 `src/contract-test/resources/junit-platform.properties`，`fixed.parallelism=2`）。`default-test` 仍并发跑其余类；不要为此串行化 case、放宽重叠断言或只加大超时。
- 消费方 / AI 编写 YAML 用例：见 `docs/ai-justtest-authoring.md`。采用方可把 `docs/skills/just-test/SKILL.md` 复制到自己项目的 `.cursor/skills/just-test/SKILL.md`（或对应的 agent skill 目录）。
- `@JustTestProject` 不默认关闭 OkHttp；`autoMockFeignClients` 默认 `false`，开启后只 mock 直接标注 `@FeignClient` 的接口，不含普通子接口。Redis / OSS / SDK 等仍需显式 `@JustMock` / `@ThreadScopedMock`。显式 `@JustMock` / `@JustSpy` / `@ThreadScopedMock` 优先于自动 Feign mock。`@JustSpy` 只包裹已有 Bean，未 stub 的方法走真实逻辑；Spring init / destroy（含 `AutoCloseable.close`）不会转发给隐藏的真实单例。
