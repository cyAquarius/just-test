# AI 编写 JustTest 用例

给任意模型或代理的生成与核对配方。形态是 **YAML 用例 + 薄 Java glue**，不是手写 assert 堆。产品细节以 [README.zh-CN.md](../README.zh-CN.md) / [README.md](../README.md) 为准。采用方可把 [docs/skills/just-test/SKILL.md](skills/just-test/SKILL.md) 复制到自己项目的 `.cursor/skills/just-test/SKILL.md`（或对应的 agent skill 目录）。

- 不要编造公司业务包、表结构或用例。
- 在本仓库改框架时，演示只放 `src/contract-test` 的 `com.just.test.demo`。

## 生成顺序

```mermaid
flowchart LR
  coord["Boot 2 用 boot2，Boot 3/4 用 boot3"] --> app["JustTestApplication"]
  app --> tree["Support + 方法包"]
  tree --> glue["一个 @CaseSource"]
  glue --> yaml["sibling YAML"]
  yaml --> check["对照文末核对清单"]
```

## 坐标

按使用方的 Spring Boot 代际选一个坐标，`scope` 用 `test`。JDK 只是下限：`just-test-boot2` 最低 Java 8，`just-test-boot3` 最低 Java 17。Java 17 上的 Boot 2 仍用 `just-test-boot2`。不要把坐标改成 jdk8 / jdk17。

| 消费工程的 Spring Boot | 最低 Java | Maven Central |
| --- | --- | --- |
| Spring Boot 2 | 8 | `io.github.cyaquarius:just-test-boot2:1.2.15` |
| Spring Boot 3 或 4 | 17 | `io.github.cyaquarius:just-test-boot3:1.2.15` |

- 不要同时引入两个顶层 artifact。
- 不要单独声明 `just-test-core`：它已 shade 进 boot JAR，Central 不上架。
- 生成时使用已发布的 `1.2.15` 坐标。
- Boot 4 项目如果使用 MyBatis Spring Boot starter（`mybatis-spring-boot-starter`），使用 4.x。3.x 是给 Boot 3 的。

## 启动类

消费工程必须提供 `src/test/resources/sql/schema.sql`（初始化 H2），以及专用 `JustTestApplication`：

```java
@JustTestProject(
    basePackages = "com.example",
    mapperPackages = "com.example.mapper", // 可选
    dataSourceAliases = "masterDataSource", // 可选存量 Bean 名
    transactionManagerAliases = "masterDataTransactionManager"
    // autoMockFeignClients = true // 按需：只自动 mock @FeignClient
    // autoMockFeignClientExcludes = { BillingClient.class }
)
public class JustTestApplication {
}
```

**位置与扫描**

- 放入独立测试包。所有 `@JustTest` 类放在该包或其子包。
- 框架拥有默认扫描 denylist，**不**排除 `FeignAutoConfiguration` / `FeignContext`。
- 可选 MyBatis 装配仍由 `mapperPackages` 声明。自动配置已经注册时，`mybatis.*` 等属性会生效；应用自己的 `SqlSessionFactory` 优先。自动配置被排除且没有工厂时，JustTest 补工厂和模板。
- `basePackages` 下其他 `@JustTestProject` 启动类与普通 `@SpringBootConfiguration` 一样会被排除。
- `basePackages` 下的 `@TestConfiguration` / `@TestComponent` 不会被组件扫描进来。显式 `@Import`、`@ContextConfiguration` 和测试类里嵌套的测试配置仍然生效。
- 项目只声明 `basePackages`、差异过滤器、需要兼容的数据源 / 事务别名，以及是否打开 `autoMockFeignClients`。
- 手写 `@SpringBootConfiguration` 启动类仍可用。
- 三层职责（框架拥有 / 默认可覆盖 / 项目必须声明）见 README「编写测试」。
- 用例目录仍是 Support + 方法包，不要改成别的 case 根。

**传输层**

- 不默认关闭 OkHttp。传输层由项目自行选择。
- 若出现名为 `client` 的 OkHttp Bean，与 `@Resource private XxxClient client` 冲突，项目可自行关 OkHttp，或改 `@Resource(name=…)` / 字段名。

**别名**

- `dataSource` 与 `transactionManager` 在名称空闲时始终注册。
- 额外名称：空白忽略、重复去重；已被 Bean 定义或别名占用则跳过。

**Feign 与显式 mock**

- Redis / OSS / SDK / 自定义 Client 的 mock 放在 Support 的 `@JustMock`（或 `@ThreadScopedMock`）上。
- 只有打开 `autoMockFeignClients` 时，才按直接标注的 `@FeignClient` 接口自动 mock。不按 `*Client` 名字推断，也不 mock 未再标注的子接口。
- 显式 `@JustMock` / `@JustSpy` / `@ThreadScopedMock` 优先于自动 Feign mock。
- `@JustSpy` 不会把该类型再自动 mock 成纯 mock，并且仍然进入缓存 key。Spring init / destroy（含 `AutoCloseable.close`）不会转发给隐藏的真实单例；不要指望在 spy / 拦截 mock 上调用 `close()` 来关闭真实 Bean。

**已是线程级 mock 时的 `@JustMock`**

- 目标已经由 `autoMockFeignClients` 或 `@ThreadScopedMock` 做成线程级 mock 时，`@JustMock` 只绑定。
- 不新增 Bean 定义，也不因此新建 Spring Test Context。测试类写法不变。

**`@JustTestProject` 上的真实 Bean `@JustMock`**

- 同样只绑定：启动时真实 Bean 被藏起来（advisor 留在真实 Bean 上），对外是按线程切换的 Mockito mock。
- 当前测试类声明了该类型时，未 stub 返回 Mockito 默认值；没声明的类仍走真实 Bean。
- case 结束重置 stub。这条声明不进缓存 key。同一启动类下字段子集不同的测试共用一个 Context。
- 类型全集在该共享 Context 第一次启动前确定，之后不能再增加。
- 来源有两处：`@JustTestProject(interceptMocks)`；以及该启动类所在包及其子包里、解析出的启动类就是这个 `@JustTestProject` 类的 `@JustTest` 上的真实 Bean `@JustMock`。
- 包树之外的测试若需要拦截，必须把类型写进 `interceptMocks`。
- 没装上的类型 fail-fast。不要指望框架退回替换定义，也不要指望它拆开缓存。
- 真实 Bean 内部的 `this.foo()` 不会进拦截。
- final 或当前 mock-maker 不能代理的类型会在启动期失败。
- 已发布的 `1.2.8`：同一个真实 Bean 可以同时按接口和实现类 `@JustMock`。按解析到的 Bean 名只注册一次拦截，两个字段绑定同一个线程级 mock。
- 当前类声明了其中任一类型，未 stub 走 Mockito 默认值；都没声明仍走真实 Bean。
- 无法安全合并（mock 类型不兼容、多个候选 Bean）会在启动期 fail-fast。诊断里有声明类型、Bean 名和声明它们的测试类。
- 解析到同一个 Bean 时，不要为了混用接口和实现去改测试类。
- 没有 `@JustTestProject` 的手写启动类上，真实 Bean `@JustMock` 仍会替换定义并进入缓存 key。
- 同一类型多个候选时仍在启动期 fail-fast。不要指望框架自动 exclude 自动配置。

**迁移与自动配置冲突**

- 从较窄的手写启动类迁到 `@JustTestProject` 会扩大扫描和自动配置面。把原来的 `excludeAutoConfiguration` 与 mock 一并迁过去。
- JustTest **不会**自动 exclude 第三方 `*AutoConfiguration`。
- 若 `@JustMock` / `@ThreadScopedMock` 与某个 `*AutoConfiguration` 的同类型 Bean 共存，Context 启动会 fail-fast 一次：列出冲突类型、候选 Bean 名、mock / 自动配置来源，并建议 `excludeAutoConfiguration` 或删掉多余 mock。
- JUnit 中止该类。后续 YAML case 不会反复刷新同一个失败 Context。
- `@Resource` 语义不变。框架也不会静默让 mock 压过生产 Bean。

**Boot 测试入口**

- `@JustTest` 已包含 Boot TestContext 与 `test` profile。
- 不要再叠 `@SpringBootTest` 或 `@BootstrapWith`。
- 启动配置不得加载生产 `DataSource` / 事务管理器。

**已发布语义（生成时按此写，不要按更旧的替换行为写）**

- `1.2.9`：安装线程拦截时读取 MapperFactoryBean 产品类型元数据，不提前初始化无关 FactoryBean。[Issue #97](https://github.com/cyAquarius/just-test/issues/97)。
- `1.2.8`：同一 Bean 的接口 / 实现 `@JustMock` 按 Bean 名去重，规则见上。#93。生成时使用已发布的 `1.2.15` 坐标；这次按 Bean 名去重已经在 Maven Central 上。
- `1.2.7`：指向真实 Bean 的 `@JustMock` 是线程拦截，规则见上。#88。
- `1.2.6`：针对已有线程级 mock 的 `@JustMock` 是绑定。#85。
- `1.2.5`：线程作用域 `@JustSpy` / `@JustMock` 保持为可 stub 的 Mockito mock，Spring 自动代理的 advisor 留在真实 Bean 上。#81。
- `1.2.4`：新增 `@JustSpy`。
- `1.2.3`：case 边界 fail-fast 检测未结束的 Spring 事务同步 / 线程状态，并且只在检测到泄漏后隔离线程。
  - 泄漏源 case 即使匹配 `expect_exception.yaml` 也会失败。
  - 业务代码仍必须在所有路径 commit / rollback。框架隔离不是业务 rollback 的替代品。
  - #6 / #12 处理 holder。#67 补充事务同步与 active-transaction 状态。
- `1.2.2`：上面的 mock 与 `*AutoConfiguration` 冲突 fail-fast。
- `1.2.1`：撤回框架默认关闭 OkHttp；`autoMockFeignClients` 为 opt-in，且仅 `@FeignClient`。

## 用例目录

默认 case 根是测试类所在包。case 目录是 `.java` 的同级兄弟，不要再套一层简单类名。

```text
src/test/java/com/example/justtest/order/
├── OrderJustTestSupport.java
├── create/
│   ├── CreateJustTest.java
│   ├── ok/
│   ├── dup/
│   └── bad-input/
└── cancel/
    ├── CancelJustTest.java
    └── ok/
```

- classpath 对应 `com/example/justtest/order/create/{ok,dup,bad-input}/*.yaml|yml`。
- 阶段文件可以用 `.yaml` 或 `.yml`。同一阶段两种后缀同时存在时 fail-fast，不会静默选其中一个。
- `CreateJustTest` 的包是 `com.example.justtest.order.create`，不是 `.../create/CreateJustTest/`。
- 一个业务类目录（如 `order/`）下放抽象 `Support`（共享 mock / 生命周期）。Support **不要**标 `@JustTest`，**不要**放 case YAML；不计入「一包一个具体类」。抽象类上标 `@JustTest` 会 fail-fast 并列出 FQCN。
- 每个业务方法一个子包、一个**自身标注** `@JustTest` 的具体类、一个 `@CaseSource`。同一类上多个 `@CaseSource` 会共享本包全部 sibling case，不推荐。
- 同一包有多个**直接标注** `@JustTest` 的具体类时启动 fail-fast，并列出冲突 FQCN。父包里的抽象 Support 不算。仅从 Support 继承 marker、具体类自身未标注，不能准入。
- 不要探测 `{package}/{SimpleClassName}/`。类名套娃不是默认布局。
- `@CaseSource("custom-root")` 解析为 `{packagePath}/{custom-root}/`。根为空同样 fail-fast，不会静默回退。

YAML 与测试类放在同一棵 `src/test/java` 树时，消费工程 POM 增加：

```xml
<testResources>
    <testResource>
        <directory>src/test/java</directory>
        <includes>
            <include>**/*.yaml</include>
            <include>**/*.yml</include>
        </includes>
    </testResource>
    <testResource>
        <directory>src/test/resources</directory>
    </testResource>
</testResources>
```

- `src/test/resources` 留给 `schema.sql` / `application-test.yml`。 MySQL dump 会先按 MySQL 引号和转义规则切分（含 `#` 行注释）再清理；`DATE_FORMAT` 的格式参数必须是字符串字面量，`%M` 为英文月份名。应用自己声明的 MyBatis 工厂和自动配置创建的工厂都会改写 `IF(...)` 与 `DATE_FORMAT(...)`。 每个 case 的 `REQUIRES_NEW` 使用独立连接。
- YAML 也可以按同一包路径放在 `src/test/resources`。发现路径不变。
- 每个 case 子目录按需要放 yaml，不必五个文件都写。

## Java glue

```java
// src/test/java/com/example/justtest/order/OrderJustTestSupport.java
abstract class OrderJustTestSupport implements JustTestLifecycle {

    @Autowired
    protected OrderService orderService;

    @JustMock
    protected PricingClient pricingClient;

    @Override
    public void beforeExecute(CaseContext context) {
        when(pricingClient.quote(anyLong()))
                .thenReturn(context.getObject("quote", Quote.class));
    }
}

// src/test/java/com/example/justtest/order/create/CreateJustTest.java
@JustTest
class CreateJustTest extends OrderJustTestSupport {

    @BeforeCase("dup")
    void stubRejected() {
        when(pricingClient.quote(anyLong())).thenThrow(new PricingUnavailableException());
    }

    @CaseSource
    void createOrder(CaseContext context) {
        context.setResult(orderService.create(context.getLong("customerId")));
    }
}
```

- 具体测试类必须**自身**标注 `@JustTest`，并 `implements JustTestLifecycle`。生命周期与 mock 可经由父包 Support 继承。`@JustTest` 不能写在 Support 或抽象基类上。
- 可执行方法只能有一个 `@CaseSource`。不要混 `@Test`。
- `@CaseSource` 方法是 `void`。框架**不**采集 Java 返回值。`response.yaml` / `verifyResult` 只看 `context.setResult(...)`。漏写按 `null` 断言。
- 外部依赖在 `beforeExecute` 或 `@BeforeCase("case-name")` 里 stub。不要把未定义返回值交给业务 fail-open。
- 子类覆写父类方法并再次标注 `@BeforeCase` 时只执行最派生方法一次。接口 default 方法上的 `@BeforeCase` 不受支持，框架不收集也不校验。
- 替换 Spring Bean 用 `@JustMock`。只 stub 已有 Bean 的个别方法、其余走真实逻辑（包括 `prepare.yaml` / H2）时用 `@JustSpy`。
- 静态 Context / 工厂入口用 `configureStaticMocks` + `StaticMockContext`。
- 使用 `@JustTestProject` 时，真实 Bean 的 `@JustMock` 不拆 Context：未 stub 必须是 Mockito 默认值，没声明 `@JustMock` 的类仍走真实 Bean。
- 已发布的 `1.2.8` 里，接口和实现解析到同一个 Bean 时只拦截一次；声明了任一类型即激活。不能安全合并则启动期 fail-fast，不要改成运行期递归。
- 包树之外的测试若需要拦截，必须把类型写进 `interceptMocks`。该共享 Context 第一次启动后不能再追加类型。
- 真实 Bean 内部的 `this.foo()` 不会进拦截。final 或当前 mock-maker 不能代理的类型会在启动期失败。
- `@JustSpy` 必须 stub 成 `doReturn` / `doThrow` / `doNothing`。`when(spy.foo())` 会先调用真实方法。
- 真实 Bean 内部的 `this.bar()` 不会被 spy 拦截。`@JustSpy` 仍进入缓存 key。
- `@JustSpy` 委托的是容器里的那个 Bean。若它是 `@Transactional` 等 AOP 代理，未 stub 的调用仍走代理，不会拆到 target。
- 线程作用域的 `@JustSpy` / `@JustMock` 实例不会再被自动代理包一层（例如 `@Repository` 的异常转换、具体类上的 `@Transactional`）。advisor 留在真实 Bean 上，测试字段可以直接 `doReturn` / `doThrow`。
- MyBatis Mapper 与 Feign 这类 JDK 代理用 `delegatesTo`，不要用 `Mockito.spy`。
- 找不到 Bean 时 `@JustSpy` 启动失败，不会自动创建。
- 同一字段不能同时标 `@JustMock` 和 `@JustSpy`。同一类型或同一个已解析 Bean 不能再被 `@JustMock` / `@ThreadScopedMock`。启动期 fail-fast 一次（类型、候选、来源）。
- 显式 `@JustSpy` 优先于 `autoMockFeignClients`。case 重置后 stub 不泄漏。
- 稳定公开 API 仅限 `annotation`（含 `@JustSpy`）、`CaseContext`、`JustTestLifecycle`、`StaticMockContext`，以及 Boot 模块的 `@JustTest` / `@JustTestProject`。
- 不要依赖 `com.just.test.internal`，也不要直接使用 `JustTestClassValidationExtension`。

## Flag

| Flag | 用途 |
| --- | --- |
| `[C]` | `expect.yaml` 行定位；`response.yaml` List 无序匹配 |
| `[CN]` | 仅 `expect.yaml`：定位行必须不存在 |
| `[N]` | 跳过字段；在 `prepare.yaml` 中不插入该列 |
| `[R]` | 正则匹配 |
| `[A]` | 非空 |
| `[D]` / `[D60]` | 实际时间距*现在* N 秒内（默认 60）；YAML 期望值不参与比较 |
| `[J]` | JSON 结构比较 |
| `[F]` | 仅 `prepare.yaml`：原始库函数，如 `NOW()` |

- 未加引号的 `true` / `false`（忽略大小写）是布尔值；只有普通十进制整数字面量会变成整数。`0123`、`10:30`、`NO` 保持字符串，需要原样时请加引号。
- `prepare.yaml` / `expect.yaml` 的表名和列名只用字母、数字和下划线。框架会在生成的 SQL 里加引号，因此 `order`、`value` 这类关键字也可以用。
- `response.yaml` 根上单独的 `[A]`、`[R]`、`[D]` / `[D60]`、`[J]` 对整个结果断言。根上单独的 `[N]` 跳过整个结果，且必须是唯一的根键。嵌套对象里 Flag 必须写在字段名后缀上；单独的 `[N]:` 之类是配置错误。
- `[C]` 在 `response.yaml` 里只写在作为 List 直接元素的对象上。普通对象或嵌套对象上的 `[C]` 是配置错误，会立即失败，不会跳过断言（`1.2.15` 起）。元素本身仍是 List 时按列表比较，内层 List 的直接元素对象可以写 `[C]`（`1.2.15` 起）。
- `[C]` 一旦用在 List 上，每个预期元素都必须是对象，且至少有一个 `[C]` 字段。
- 库表断言优先写明确的 `[C]`。`[C]` 和无 `[C]` 的兜底定位都必须只命中一行；兜底会把 null 字段写成 `IS NULL`。缺列即使期望为 null 也会失败。
- `response.yaml` 里期望为 null 的字段必须存在且值为 null。字段缺失会失败（`1.2.15` 起）。返回对象上值为 null 的属性算作字段存在。要忽略可能不存在的字段请写 `[N]`。不检查实际结果里多出来的字段。
- `[J]` 比较 JSON 结构。数值按 BigDecimal 比较，`1` 与 `1.0` 相等。解析失败会报错，不会退回字符串比较。实际值可以是 JSON 文本、UTF-8 字节、Clob、Map 或 List。对象先序列化成 JSON，Map / List 里的对象也一样，并保留值为 null 的字段（Map / List 中的普通对象从 `1.2.15` 起）。期望侧的 YAML List / Map 也按 JSON 结构比较，不要依赖集合的 `toString()`。
- YAML 重复 key 在解析时失败。`expect_exception.yaml` 存在但为空、没有 `type`，或出现 `type` / `message` 以外的键，都是配置错误，不会吞掉任意异常。
- Flag 区分大小写。未知、拼错或用错阶段（如 `[cn]`、`[CC]`）会立即失败，错误里有字段名、case 路径和该阶段合法 Flag。

## 反模式

- 同时引入 `just-test-boot2` 与 `just-test-boot3`，或单独声明 `just-test-core`。
- 依赖 `com.just.test.internal`，或直接使用 `JustTestClassValidationExtension`。
- 用 `ReflectionTestUtils` 把 raw Mockito mock 写入业务 Bean，覆盖 `@JustMock` 的 `ThreadScope` proxy。
- 在 `@JustTest` 类或 `@CaseSource` 方法上使用 Spring `@Transactional` / `@Sql`（生命周期早于 case 绑定，框架 fail-fast）。用 `prepare.yaml` / `expect.yaml`。
- 再叠 `@SpringBootTest`、普通 `@Test`，或不写 `context.setResult` 却期望 `response.yaml` 对上返回值。
- 再套一层 `{SimpleClassName}/`，在同一包放多个具体 `@JustTest` 类，或给抽象 Support 放 case YAML / 标 `@JustTest`。
- 同一类上堆多个 `@CaseSource`，或让多个类共享同一个无差别 `@CaseSource` 自定义根。

## 写出前核对

- [ ] 只依赖 `just-test-boot2` 或 `just-test-boot3` 之一，已发布版本 `1.2.15`，`scope` 为 `test`，没有 `just-test-core`。
- [ ] 同一个真实 Bean 的接口 `@JustMock` 与实现类 `@JustMock` 可以并存。`1.2.8` 按 Bean 名只拦截一次。不要为了这种混用去改声明；不能安全合并时期望启动期 fail-fast。
- [ ] 有 `src/test/resources/sql/schema.sql`，且启动类不加载生产 DataSource / 事务管理器。不要假设全部 MySQL 方言都能直接跑在 H2 上；新 SQL 用单引号。
- [ ] `@JustTestProject` 在独立测试包，`@JustTest` 类在该包或子包。
- [ ] 没有默认关闭 OkHttp。`autoMockFeignClients` 仅在需要时打开，且只覆盖 `@FeignClient`。
- [ ] 非 Feign 外部依赖有显式 `@JustMock` 或 `@ThreadScopedMock`。
- [ ] 包树外需要拦截的真实 Bean 类型已经写入 `interceptMocks`。没有在该共享 Context 第一次启动后再追加类型。
- [ ] 具体类自身有 `@JustTest`。抽象 Support 没有 `@JustTest`，也没有 case YAML。
- [ ] 一个具体类只有一个 `@CaseSource`，方法为 `void`；需要断言结果时调用了 `setResult`。
- [ ] YAML 是 sibling 目录，没有套 `{SimpleClassName}/`，并且 `testResources` 收录了 yaml。
- [ ] 没有用 `ReflectionTestUtils` 替换 `ThreadScope` proxy。
- [ ] 没有叠加 `@SpringBootTest`、`@Test`、`@Transactional`、`@Sql`。
- [ ] `@JustSpy` 使用 `doReturn` / `doThrow` / `doNothing`。
- [ ] 没有依赖 `com.just.test.internal` 或 `JustTestClassValidationExtension`。
