# just-test

[中文文档](README.zh-CN.md)

Reusable Java test toolkit under the [Apache License 2.0](LICENSE).

- Two coordinates, one public API: `just-test-boot2` is for Spring Boot 2, and `just-test-boot3` is for Spring Boot 3 and Spring Boot 4. They share `com.just.test` and the same core semantics. Choose the coordinate by the application's Spring Boot generation. The JDK is only a minimum.
- Test scope only: repeatable setup, assertions, and test doubles.
- It does not replace application design, production database compatibility testing, or concurrency control in application code.

Adopt in this order: [coordinates](#coordinates), [write a test](#write-a-test), then [rules](#rules) when a startup or mock does not match the sample.

<a id="coordinates"></a>

## Coordinates

Maven Central group is `io.github.cyaquarius`. The current released version is `1.2.15`.

| | Boot 2 | Boot 3 and Boot 4 |
| --- | --- | --- |
| `artifactId` | `just-test-boot2` | `just-test-boot3` |
| Minimum Java | 8 | 17 |
| CI baseline | Spring Boot 2.7.18 | Spring Boot 3.5.16, also verified on 4.2.0 |
| Java package | `com.just.test` | `com.just.test` |
| Released version | `1.2.15` | `1.2.15` |
| Local install | `1.2.15` | `1.2.15` |

Boot 2:

```xml
<dependency>
    <groupId>io.github.cyaquarius</groupId>
    <artifactId>just-test-boot2</artifactId>
    <version>1.2.15</version>
    <scope>test</scope>
</dependency>
```

- Boot 3 or Boot 4: use `just-test-boot3`. Do not depend on both top-level artifacts.
- Choose by Spring Boot generation, not by JDK. A Boot 2 application on Java 17 still uses `just-test-boot2`. The coordinates stay `just-test-boot2` / `just-test-boot3` and are not renamed to jdk8 / jdk17.
- Do not declare `just-test-core`. It is shaded into the boot JAR and has no Central coordinate of its own.
- Central publishes only `just-test-boot2` and `just-test-boot3`.
- A repository that already proxies Central only needs the dependency above.
- Without Central access, proxy Central, or upload the boot2 / boot3 artifacts to a private release repository and keep group `io.github.cyaquarius`.
- `mvn install` from this repository is for local development and installs `1.2.15`, the same version now published on Maven Central. Release history: [changelog](#changelog). Library baseline: [compatibility](#compatibility).

<a id="capabilities"></a>

## Capabilities

```mermaid
flowchart TB
  subgraph coordinates [Coordinates]
    boot2["just-test-boot2<br>Boot 2, Java 8 minimum"]
    boot3["just-test-boot3<br>Boot 3 and 4, Java 17 minimum"]
  end
  subgraph run [One JustTest class]
    project["@JustTestProject"]
    jt["@JustTest plus YAML cases"]
    h2node["H2 per context and case"]
  end
  subgraph doubles [Doubles]
    mockNode["@JustMock"]
    spyNode["@JustSpy"]
    beanNode["@ThreadScopedMock"]
    statNode["StaticMockContext"]
  end
  boot2 --> project
  boot3 --> project
  project --> jt
  jt --> h2node
  jt --> mockNode
  jt --> spyNode
  jt --> beanNode
  jt --> statNode
```

- [`@JustTest`](#justtest) runs the Boot test class on framework H2, JDBC, and transactions.
- [`@JustTestProject`](#justtestproject) is the consumer startup annotation.
- [`@CaseSource`](#casesource) turns each YAML case into one JUnit invocation. Files: `prepare.yaml`, `response.yaml`, `expect.yaml`, `expect_exception.yaml`.
- [`@JustMock`](#justmock), [`@JustSpy`](#justspy), and [`@ThreadScopedMock`](#threadscoped) are thread-scoped doubles.
- [`StaticMockContext`](#static-mocks) replaces a static context or factory for one case thread.
- [H2](#h2) isolates each case database. [SQL rewrite](#sql-rewrite) is a narrow MySQL-to-H2 bridge for MyBatis.

<a id="write-a-test"></a>

## Write a test

AI-authored cases: [docs/ai-justtest-authoring.md](docs/ai-justtest-authoring.md). Adopters can copy [docs/skills/just-test/SKILL.md](docs/skills/just-test/SKILL.md) to their own project's `.cursor/skills/just-test/SKILL.md` (or the equivalent agent skill directory).

```mermaid
flowchart LR
  app["JustTestApplication<br>@JustTestProject"] --> sup["Support<br>JustTestLifecycle"]
  sup --> cls["Concrete class<br>@JustTest"]
  cls --> src["One @CaseSource<br>void, setResult"]
  src --> yaml["Sibling YAML directories"]
```

```mermaid
classDiagram
  class JustTestProject {
    <<annotation>>
    basePackages
    mapperPackages
    autoMockFeignClients
    interceptMocks
  }
  class JustTest {
    <<annotation>>
  }
  class JustTestLifecycle {
    <<interface>>
    beforeExecute()
    afterExecute()
    configureStaticMocks()
  }
  class OrderJustTestSupport {
    <<abstract>>
  }
  class CreateJustTest {
    createOrder()
  }
  OrderJustTestSupport ..|> JustTestLifecycle
  CreateJustTest --|> OrderJustTestSupport
  CreateJustTest .. JustTest
  JustTestProject .. CreateJustTest
```

<a id="startup-class"></a>

### Startup class

```java
// src/test/java/com/example/justtest/JustTestApplication.java
@JustTestProject(
    basePackages = "com.example",
    mapperPackages = "com.example.mapper", // optional; omit if the project has no MyBatis
    dataSourceAliases = "masterDataSource", // optional legacy bean names
    transactionManagerAliases = "masterDataTransactionManager"
    // autoMockFeignClients = true // opt-in thread-scoped mocks for @FeignClient only
    // autoMockFeignClientExcludes = { BillingClient.class }
)
public class JustTestApplication {
}
```

- `JustTestApplication` is the consumer startup configuration for JustTest. It needs no `main` method. The class body can stay empty.
- Put it in a dedicated test package. Put every JustTest class in that package or a child package, for example `com.example.justtest.order`.
- Spring Boot finds this nearer test configuration before the parent package that holds the production `Application`.
- Placing the class only under `src/test` does not prevent a clash: the test classpath contains production classes and test classes.
- Keep ordinary JUnit tests that are not JustTest outside that tree.
- A hand-written `@SpringBootConfiguration` + `@EnableAutoConfiguration` + `@ComponentScan` startup class still works. Prefer `@JustTestProject` for new projects.
- Scan excludes, OkHttp, Feign auto-mock, aliases, and intercept membership: [`@JustTestProject`](#justtestproject) and [`@JustMock`](#justmock).

<a id="test-class"></a>

### Test class and case method

```java
// src/test/java/com/example/justtest/order/OrderJustTestSupport.java
abstract class OrderJustTestSupport implements JustTestLifecycle {

    @Autowired
    protected OrderService orderService;

    @JustMock
    protected PricingClient pricingClient;
}

// src/test/java/com/example/justtest/order/create/CreateJustTest.java
@JustTest
class CreateJustTest extends OrderJustTestSupport {

    @CaseSource
    void createOrder(CaseContext context) {
        context.setResult(orderService.create(context.getLong("customerId")));
    }
}
```

- JustTest does not collect the `@CaseSource` method's Java return value. The method is `void`.
- Call `context.setResult(...)` when `response.yaml` or `verifyResult` should see a result. Omitting it asserts against `null`.
- `@JustTest` already includes the Spring Boot bootstrapper and loads `application-test.yml` through the `test` profile.
- Do not combine `@JustTest` with `@SpringBootTest` or another `@BootstrapWith`.
- The dedicated test package should expose exactly one `@SpringBootConfiguration`.
- Use `@ContextConfiguration(classes = JustTestApplication.class)` only when a test is outside that package hierarchy, several startup configurations are candidates, or that test needs a special configuration.
- Use `@JustMock(name = "beanName")` or `@Qualifier("beanName")` when a type has multiple candidates. Candidate rules: [`@JustMock`](#justmock).
- Prefer `@JustMock` when replacing Spring beans. `@MockBean` is not required.
- Do not use `ReflectionTestUtils` to replace an `@JustMock` `ThreadScope` proxy with a raw Mockito mock in a business bean field. Stub only the test-class `@JustMock` field. Detail: [antipatterns](#antipatterns).
- Use `@JustSpy` when only some methods should be stubbed and the rest must hit the real bean, including `prepare.yaml`. Stubbing, self-invocation, and AOP: [`@JustSpy`](#justspy).

<a id="static-gateways"></a>

### Static gateways

Bind a static Spring gateway per case:

```java
@Override
public void configureStaticMocks(CaseContext context, StaticMockContext mocks) {
    MockedStatic<SpringContextHolder> holder = mocks.mockStatic(SpringContextHolder.class);
    holder.when(SpringContextHolder::getApplicationContext)
          .thenReturn(mocks.getApplicationContext());
}
```

- Unstubbed static methods keep calling the real implementation.
- Do not close the returned `MockedStatic`. JustTest closes every registration after user `@AfterEach`, on the original case thread.
- Boot 2 uses Mockito 4. Static mocks and final-type mocks need the inline mock maker: put `mock-maker-inline` in `src/test/resources/mockito-extensions/org.mockito.plugins.MockMaker`, or add the matching `mockito-inline`.
- `just-test-boot3` uses Mockito 5 on Boot 3 and Boot 4. Its default mock maker is inline. A consumer that overrides MockMaker still owns static and final mock support.
- JustTest does not select a MockMaker globally.
- Boot 2's final-method guard runs when the Mockito version starts with `4.` and the current MockMaker is not treated as inline. Inline means the maker implements `InlineMockMaker`, or its class name contains `inline`. That class-name check can miss a custom MockMaker. A Boot 2 classpath that overrides Mockito with 2.x or 3.x leaves the guard inactive, so public or protected final instance methods can still run on the mock. JustTest does not probe MockMaker capabilities. On `just-test-boot3`, Mockito 5's inline mock maker can stub those final methods on the mock reached after the test field unwraps the Spring proxy. A business bean receives the class proxy, and a call to the same final method does not enter that mock.

<a id="case-directories"></a>

### Case directories

- The default case root is the test class package. Case directories are siblings of the `.java` file on the classpath: `{packagePath}/*/*.yaml|yml`.
- JustTest does not probe `{packagePath}/{SimpleClassName}/`.
- A package may contain at most one concrete class that **directly** declares `@JustTest`. Inheriting the marker from a parent is not enough.
- Abstract Support bases belong in the parent business-class directory. They hold shared lifecycle and mocks only. They must not be `@JustTest`, and they must not own case YAML. Annotating an abstract Support fails fast.
- Put one `@CaseSource` method on the concrete class. Several `@CaseSource` methods on the same class share every sibling case.
- The case layout stays Support + method packages. Do not invent a second case-root convention.
- `@CaseSource("custom-root")` resolves to `{packagePath}/{custom-root}/`. A missing package root or custom root fails with `No YAML case directories found` and names the expected sibling layout. There is no silent fallback to a class-named directory or any other root.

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

Each case directory may include `request.yaml`, `prepare.yaml`, `response.yaml`, `expect.yaml`, and `expect_exception.yaml` as needed. The same stage also accepts `.yml`. If both suffixes exist for one stage, JustTest fails fast and names both paths. Duplicate keys in a case file fail at parse time.

Map those YAML files onto the test classpath:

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

- Keep `src/test/resources` for `schema.sql` and `application-test.yml`.
- YAML may also live under `src/test/resources` at the same package path. The discovery path does not change.
- Flag meanings: [YAML files and flags](#yaml).

<a id="rules"></a>

## Rules

<a id="justtest"></a>

### `@JustTest`

- Configures Spring Test, H2, `JdbcTemplate`, and a transaction manager. A `REQUIRES_NEW` transaction uses its own connection and commits or rolls back independently of the outer transaction.
- Registers a `refresh` scope stand-in when none exists, so beans that use `@RefreshScope` or `@Scope("refresh")` load without Spring Cloud refresh infrastructure.
- Tests do not get real refresh semantics.
- Class-level execution contract: [lifecycle](#lifecycle).

<a id="justtestproject"></a>

### `@JustTestProject`

Recommended consumer startup annotation. An empty class is enough.

- `@JustTestProject` combines `@SpringBootConfiguration`, `@EnableAutoConfiguration`, and `@ComponentScan`.

**Framework-owned**

- H2, the transaction manager, and `JdbcTemplate`.
- The default component-scan denylist. `FeignAutoConfiguration` and `FeignContext` are not excluded.
- When `mapperPackages` is set, JustTest registers MapperScan. An application-defined `SqlSessionFactory` takes precedence. A registered MyBatis or MyBatis-Plus auto-configuration uses the primary `justTestDataSource` and binds its properties such as `mybatis.*`. If no factory is registered — including when that auto-configuration is excluded — JustTest supplies any missing factory and template.
- The framework does not choose a Feign HTTP client.
- The framework does not auto-mock Redis, object storage, SDKs, or other non-Feign beans.

**Defaults you may overlay**

- `excludeClasses`, `excludeFilters`, `includeFilters`, `excludeAutoConfiguration`, `autoMockFeignClients`, and `autoMockFeignClientExcludes`.
- You do not need to copy the default denylist.
- `enableFeignOkHttp` is a deprecated no-op kept for source compatibility.

**The project must declare**

- `basePackages`. JustTest does not guess a business root.
- `src/test/resources/sql/schema.sql`.
- Explicit `@JustMock` or `@ThreadScopedMock` for non-Feign external dependencies.
- Do not put production DataSource or transaction-manager configuration on the test startup class.

**Scan excludes**

- Other `@SpringBootApplication` / `@SpringBootConfiguration` types under `basePackages`, including other `@JustTestProject` bootstraps.
- `@Controller`, `@RestController`, and `@ControllerAdvice`, when those annotations exist.
- `@FeignClient`, when OpenFeign is present.
- Known job and scheduling stereotypes, when they can be detected without a hard dependency.
- Test-only types under `basePackages`, such as `@TestConfiguration`, are not component-scanned. Explicit `@Import`, `@ContextConfiguration`, and a nested test configuration on the test class still apply. A hand-written `@ComponentScan` is unchanged.

**Transport and Feign**

- OkHttp / Feign transport stays a project setting. JustTest does not write `feign.okhttp.enabled` or `spring.cloud.openfeign.okhttp.enabled`, including the value `false`.
- If `OkHttpFeignConfiguration` registers a bean named `client` that collides with `@Resource private XxxClient client`, disable OkHttp in the project, or rename the field, or use `@Resource(name = ...)`.
- `FeignAutoConfiguration` and `FeignContext` stay enabled.
- `autoMockFeignClients` defaults to `false`.
- When it is `true`, JustTest discovers interfaces annotated with `@FeignClient` (annotation presence only; no `*Client` name heuristic) and registers the same thread-scoped Mockito mocks as `@JustMock`.
- Explicit `@JustMock`, `@JustSpy`, and `@ThreadScopedMock` replace those auto mocks for the same type. `@JustSpy` wraps the existing bean instead of replacing it with a pure mock.
- `autoMockFeignClientExcludes` skips selected Feign types.
- Redis, OSS, SDKs, and other clients stay explicit mocks on Support or MockConfig.

**Aliases and MyBatis**

- `dataSource` and `transactionManager` are registered as aliases of the JustTest primaries when those names are free.
- Extra names in `dataSourceAliases` / `transactionManagerAliases` are registered the same way for legacy `@Qualifier` / `@Transactional` values.
- Blank alias entries are ignored. Duplicates are discarded.
- A name that already exists as a bean definition or alias is left unchanged. JustTest logs the skip.
- `mapperPackages` without mybatis-spring fails fast.
- mybatis-spring without `mapperPackages` does not invent a scan root.

**Moving an existing startup class**

- A hand-written startup class still works.
- Migrating a narrow hand-written startup class to `@JustTestProject` widens component scan and Boot auto-configuration. Move the project's `excludeAutoConfiguration` and mock declarations with that wider surface.
- JustTest will not auto-exclude third-party `*AutoConfiguration` classes to make a mock win. Conflict behavior: [`@ThreadScopedMock` and auto-configuration](#threadscoped).

<a id="casesource"></a>

### `@CaseSource`

- Discovers YAML cases and creates one full JUnit test-template invocation per case.
- `CaseContext` is available to the test and to standard per-test lifecycle methods.
- `@CaseSource` is itself the test annotation. Do not combine it with another JUnit test annotation.
- Directory rules: [case directories](#case-directories). Step order: [lifecycle](#lifecycle).

<a id="justmock"></a>

### `@JustMock`

```mermaid
sequenceDiagram
  participant Test as Test class
  participant Ctx as ApplicationContext
  participant Bean as Real bean
  alt With JustTestProject
    Test->>Ctx: Bind JustMock of a real bean
    Note over Ctx: Intercept set is frozen before first start
    alt This class declared JustMock
      Test->>Bean: Unstubbed call returns a Mockito default
    else This class did not declare it
      Test->>Bean: Call reaches the real bean and its advisors
    end
    Note over Bean: Self-call this.foo does not enter the intercept
  else Without JustTestProject
    Test->>Ctx: Replace the bean definition
    Note over Ctx: Replacement stays in the cache key
  end
```

**Thread-scoped mock**

- `@JustMock` creates a thread-scoped Mockito mock.
- Spring auto-proxy leaves that per-thread instance unwrapped, so the injected field stays a Mockito mock when the concrete class would otherwise be advised, such as a `@Repository` implementation.

**Choosing a bean**

- When several beans share a type, an explicit `name` wins only for a type-compatible bean.
- If an existing bean's type cannot be resolved (for example, a `FactoryBean` hides its object type), name fallback still applies.
- A same-named bean of an unrelated type is not replaced.
- A wrong explicit name fails with a missing-candidate error.
- Multiple candidates of the same type still fail fast at startup.
- JustTest does not auto-exclude `*AutoConfiguration`.

**Bind an existing thread-scoped mock**

- If the resolved target is already a thread-scoped mock from a `@ThreadScopedMock` `@Bean`, or from `@JustTestProject(autoMockFeignClients = true)`, the field only binds to that mock.
- JustTest does not register another bean definition.
- That declaration is not part of the Spring Test context cache key.
- If the startup class's component scan excludes that thread-scoped mock, the declaration stays in the cache key. A custom scan filter that cannot be reproduced reliably when the cache key is decided also keeps the declaration in the key, so two test classes do not share the wrong context.
- Classes that bind different subsets of those existing mocks share one `ApplicationContext`.
- Injection unwraps the scoped proxy, so `when(field...)` and `doReturn(...).when(field)` stub the field directly.
- Per-case reset is unchanged.

**Real bean, with `@JustTestProject`**

- `@JustMock` of a real bean is also a bind.
- The real bean is hidden at startup. Its advisors stay on it.
- The public bean is a thread-scoped Mockito mock whose default answer switches per thread.
- If this test class declared `@JustMock` for that type, unstubbed calls return Mockito defaults. Otherwise the call goes to the real bean.
- Activation follows the declaration, not whether any stub is registered.
- Stubs reset at case end.
- The declaration does not enter the context cache key, so different real-bean subsets share one context.
- The intercept set is fixed before the first start of that shared context and cannot grow afterward.
- The set is `interceptMocks` on that `@JustTestProject`, plus real-bean `@JustMock` types on `@JustTest` classes in that startup class's package and subpackages whose resolved startup class is that same `@JustTestProject` class.
- A test outside that package tree that needs intercept must list the types in `interceptMocks`.
- A later `@JustMock` of a type that was not installed fails fast. JustTest does not replace the bean and does not split the cache.
- A call the real bean makes to itself (`this.foo()`) does not enter the intercept.

**Same bean, interface and implementation (`1.2.8`)**

```mermaid
flowchart TD
  iface["@JustMock on the interface"] --> same{"Same unique bean?"}
  impl["@JustMock on the implementation"] --> same
  same -->|yes| once["One thread intercept<br/>Both fields bind to it"]
  same -->|unsafe| stop["Fail fast at startup<br/>Types, bean name, test classes"]
```

- `1.2.7` still intercepts a real bean and still shares one context. Registration in that release is per declaration type.
- `1.2.8` registers one thread intercept per resolved bean name.
- An interface declaration and an implementation declaration that resolve to that same unique bean share the intercept. Both `@JustMock` fields bind to it.
- Declaring either type activates Mockito defaults for the current test class. A class that declared neither still calls the real bean.
- A second declaration that cannot be merged (incompatible mock type, or more than one matching bean) fails at context startup.
- That failure names the declaration types, the bean name, and the test classes that declared them.
- A mixed interface / implementation pair that resolves to the same bean stays valid. JustTest does not require those declarations to be rewritten.

**Real bean, without `@JustTestProject`**

- A real bean is still replaced.
- That replacement still participates in the cache key.

```mermaid
flowchart TD
  subgraph miss [Missing intercept]
    missIn["Real-bean JustMock type was not installed"] --> missOut["Fail fast<br>Do not replace the bean<br>Do not split the cache"]
  end
  subgraph many [Same type]
    multiIn["Several candidates"] --> multiOut["Fail fast at startup<br>No auto-exclude"]
    autoIn["Mock coexists with a same-type AutoConfiguration bean"] --> autoOut["Fail fast once and abort the class<br>No silent preference"]
  end
  subgraph spyclash [Spy clash]
    spyIn["JustSpy shares a type or bean with JustMock or ThreadScopedMock"] --> spyOut["Fail once with a class diagnostic<br>Abort the class"]
  end
```

- Any matching check fails startup. The figure groups the checks; it is not an execution order. Diagnostics for the auto-configuration case: [`@ThreadScopedMock` and auto-configuration](#threadscoped).

<a id="justspy"></a>

### `@JustSpy`

- Partially stubs an existing bean. Unstubbed methods run that real bean, including `prepare.yaml` / H2 data.
- Bean selection uses the same `name` / `@Qualifier` / candidate rules as `@JustMock`.
- If no bean exists, startup fails. JustTest never creates one.
- The real bean stays a hidden singleton. It is not a second injectable bean of that type.
- The original name becomes a thread-scoped scoped proxy. Each thread's instance is `mock(type, withSettings().defaultAnswer(delegatesTo(realBean)))`.
- That covers MyBatis `MapperFactoryBean` and Feign-style JDK proxies without `Mockito.spy`.
- The delegate is the container bean as Spring exposes it.
- When that bean is an AOP proxy such as `@Transactional`, unstubbed calls go through the proxy and its advisors, not the unwrapped target.
- Spring auto-proxy leaves the thread-scoped mock unwrapped, so `@Repository` exception translation and `@Transactional` stay on the real bean.
- `doReturn` / `doThrow` apply directly to the injected field.
- Stub with `doReturn`, `doThrow`, or `doNothing`. `when(spy.foo())` invokes the real method.
- Self-invocation inside the real bean (`this.bar()`) is not intercepted.
- An explicit `@JustSpy` wins over `autoMockFeignClients` for that type.
- The same field cannot carry both `@JustMock` and `@JustSpy`.
- The same type, or the same resolved bean, cannot also be `@JustMock` or `@ThreadScopedMock`. Startup fails once with a class-level diagnostic (type, candidates, sources), and JUnit aborts the class.
- `@JustSpy` stays in the Spring Test context cache key. It is unchanged by the real-bean `@JustMock` intercept.
- Each case reset builds a new delegating mock, so stubs do not leak.

<a id="threadscoped"></a>

### `@ThreadScopedMock` and auto-configuration

- `@ThreadScopedMock` applies the same scoped-mock model to an annotated `@Bean` method.
- The method only declares the type and bean name. JustTest ignores the method body and always creates the thread-scoped mock itself.
- Custom `MockSettings`, `defaultAnswer`, `name`, `extraInterfaces`, or a hand-written fake in that body are discarded.
- Stub the mock in `beforeExecute` or `@BeforeCase`.

```java
@Bean
@ThreadScopedMock
public TaskCenterClient taskCenterClient() {
    return null; // method body is not executed; stub in beforeExecute or @BeforeCase
}
```

- If a `@JustMock` or `@ThreadScopedMock` bean still coexists with a same-type bean from an `*AutoConfiguration`, JustTest fails fast once at context startup.
- The diagnostic names the conflicting type, candidate names, mock versus auto-configuration origin, and the next step: `excludeAutoConfiguration` or remove the extra mock.
- JustTest does not auto-exclude auto-configurations, does not silently prefer the mock, and does not change `@Resource` matching.
- JUnit aborts the test class, so YAML `@CaseSource` cases do not each rebuild the same failed context.

<a id="static-mocks"></a>

### `StaticMockContext`

- Can replace an application static context or factory gateway on the current case thread, and restores it at case end.
- Active window, async threads, and legacy tests: [boundaries](#boundaries).

<a id="h2"></a>

### H2

- The JustTest context uses the H2 `DataSource`, transaction manager, and `JdbcTemplate` supplied by the framework.
- Exclude remaining production persistence configuration with the `test` profile or with `excludeClasses` / `excludeFilters`.
- The framework does not rewrite user bean `@Primary` metadata.
- The framework does not choose between production and test data sources on the consumer's behalf.
- The H2 database is isolated per JustTest `ApplicationContext` and active case.
- Cleaned DDL is cached. The schema is cloned from a template database by default. Disable cloning with the JVM system property `-Djusttest.schema.clone=false`.
- Each case database is released at case end. Schema initialization is retried after failure.
- For MySQL `schema.sql` dumps, the cleaner strips common `SHOW CREATE TABLE` extras: table `ROW_FORMAT`, `UNSIGNED`, `ON UPDATE CURRENT_TIMESTAMP`, and column `CHARACTER SET`. `DEFAULT b'...'` is rewritten from binary to the matching decimal integer. JustTest splits the original script using MySQL quoting and escaping rules, removes comments including `#` line comments, and cleans each statement.
- The cleaner does not cover every MySQL dialect.
- A missing framework `JdbcTemplate` or `JustTestRoutingDataSource`, when `@JustTest` owns H2, is a configuration error and fails fast. It does not skip prepare or verify. See [boundaries](#boundaries).

<a id="sql-rewrite"></a>

### MySQL-to-H2 rewrites

- MyBatis test SQL gets a narrow rewrite: `IF(...)` becomes `CASEWHEN(...)`, and `DATE_FORMAT(...)` becomes `FORMATDATETIME(...)`.
- Mapper SQL is rewritten for both an application-declared MyBatis factory and a factory created by MyBatis auto-configuration.
- The `DATE_FORMAT` rewrite runs through the MyBatis `StatementHandler` interceptor. The format argument must be a string literal, and `%M` returns English month names.
- Plain `JdbcTemplate` SQL is not rewritten unless it goes through that interceptor.
- Legacy double-quoted string literals are rewritten only in these places: arguments of `REPLACE`, `CONCAT`, `CONCAT_WS`, `INSERT`, `LOCATE`, `INSTR`, `POSITION`, and `SUBSTRING_INDEX`; the right-hand side of `=`, `!=`, `<>`, `<`, `>`, `<=`, and `>=`; operands of `LIKE`, `NOT LIKE`, `REGEXP`, `RLIKE`, `NOT REGEXP`, and `NOT RLIKE`; and items in an `IN` or `NOT IN` value list. Double-quoted column names inside a subquery stay quoted.
- Double-quoted identifiers such as `"column"` stay identifiers. `BETWEEN` and the rest of the MySQL dialect are not rewritten.
- New SQL should use standard single-quoted strings. That limit is also stated under [boundaries](#boundaries).

<a id="yaml"></a>

## YAML files and flags

- `request.yaml`: input exposed through `CaseContext` (`getString`, `getLong`, `getInt`, `getObject`, `getList`, and `getMap`).
- `prepare.yaml`: rows inserted before the case.
- `response.yaml`: expected return value. Compared only to the object written with `CaseContext.setResult`, not the test method's Java return value. A missing file skips result verification. A top-level `null` or `~` asserts that the result is null. An empty file, or a file that contains only comments, is a configuration error. A top-level `{}` asserts that the result is an object or Map and does not require specific fields; `null`, scalars, and lists fail.
- `expect.yaml`: expected database rows.
- `expect_exception.yaml`: expected exception type and optional message. An empty file, a missing `type`, more than one message condition, or extra fields are configuration errors. A `CaseContext` parameter conversion failure is not treated as that expected business exception.

Unquoted `true` and `false` are booleans regardless of case. Only plain decimal integer literals become integers. Values such as `0123`, `10:30`, and `NO` stay strings. Quoted values stay strings.

Use only letters, digits, and underscores in `prepare.yaml` and `expect.yaml` table and column names. JustTest quotes the names in generated SQL, so keywords such as `order` and `value` work.

A bare `[A]`, `[R]`, `[D]` / `[D60]`, or `[J]` at the root of `response.yaml` asserts the entire result. A bare `[N]` skips the entire result and must be the only root key. In nested objects, flags must be field suffixes.

Field suffix flags are stage-specific:

- `[C]` selects rows in `expect.yaml` and enables unordered List matching in `response.yaml`.
- In `response.yaml`, `[C]` is valid only on an object that is a direct element of a List. A `[C]` field on a root or nested object fails immediately. A List element that is itself a List is compared as a list, and `[C]` is valid on the inner list's direct element objects.
- A response field expected to be null must be present and null. A missing field fails even when the expected value is null. A null property on a returned object is present. Use `[N]` to ignore a field that may be absent. Extra fields on the actual result are not rejected. A missing database column fails the same way when the expected value is null.
- Once any List item uses `[C]`, every expected item must be an object with at least one `[C]` field.
- JustTest rejects unordered expectations that mix keyed and unkeyed items.
- `[CN]` applies only to `expect.yaml`.
- `[F]` applies only to `prepare.yaml`.
- The remaining flags apply to the preparation or assertion stage in the table.

| Flag | Meaning |
| --- | --- |
| `[C]` | Row selection key; also enables unordered list matching. |
| `[CN]` | Selected row must not exist. |
| `[N]` | Skip the field; in `prepare.yaml`, do not insert it. |
| `[R]` | Regular-expression match. |
| `[A]` | Non-null assertion. |
| `[D]` / `[D60]` | Actual time is within N seconds of *now* (default 60). The YAML expected value is not compared. |
| `[J]` | JSON structural comparison. The actual value may be JSON text, UTF-8 bytes, a Clob, a Map, or a List. Objects are serialized to JSON before comparison, including objects nested in a Map or List, and null fields on those objects are kept. |
| `[F]` | Raw database function in `prepare.yaml`, such as `NOW()`. |

Flags are case-sensitive. An unknown flag such as `[cn]` or `[CC]`, or a flag used outside its stage, fails immediately. The error names the field, the case path, and the flags legal for that stage.

For database expectations, prefer explicit `[C]` fields so the intended row is unambiguous. Both `[C]` and fallback row selection must match a single row. Fallback selection uses `IS NULL` for null fields. A `[C]` key in an unordered List must also identify a single element. `[J]` compares JSON structure; numeric values match as BigDecimal, so `1` and `1.0` are equal, and JSON that cannot be parsed is an error. A string or other character sequence is parsed as JSON text, `byte[]` is read as UTF-8, a Clob is read as characters, a Map or List is compared as a structure after objects nested in it are serialized to JSON, and any other object is serialized to JSON first. Null fields on those objects are kept.

Exact comparison drops a trailing `.0` from a `java.sql.Timestamp` on both the database and result paths, so YAML `2026-11-13 10:00:00` matches `2026-11-13 10:00:00.0`. `[D]` parses an actual timestamp string with ISO instant, offset date-time, and local date-time formatters before `yyyy-MM-dd HH:mm:ss`; a local date-time uses the system default zone.

<a id="lifecycle"></a>

## Lifecycle

```mermaid
sequenceDiagram
  participant J as JUnit
  participant C as Case
  participant DB as Case database
  participant M as Mocks
  J->>C: 1. Invocation and CaseContext
  C->>DB: 2. Bind case, init database, load prepare.yaml
  C->>M: 3. Reset mocks, inject fields, static mocks
  C->>C: 4. User BeforeEach
  C->>C: 5. BeforeCase, test, afterExecute, YAML verify
  C->>C: 6. User AfterEach
  M->>DB: 7. Close mocks and release the case database
```

- `@JustTest` is a class-level execution contract: the test class must implement `JustTestLifecycle`, and every executable test method in the class must use `@CaseSource`.
- If the class does not implement the interface, or it contains `@Test`, `@RepeatedTest`, `@ParameterizedTest`, `@TestFactory`, or another ordinary JUnit test method, JustTest fails in `BeforeAll` and asks you to fix the class.
- When `junit.jupiter.execution.parallel.enabled=true`, a `@TestInstance(PER_CLASS)` case with an explicit `@Execution(CONCURRENT)` on its method or inherited from its class fails validation in `BeforeAll`. See [parallel execution](#parallel).
- For incremental adoption, leave existing JUnit test classes unchanged and put new cases in a separate `@JustTest` class. Legacy classes without `@JustTest` are unaffected.
- `@CaseSource` is itself the test annotation. Do not combine it with another JUnit test annotation.

For every YAML case JustTest performs:

1. create an independent JUnit invocation and its `CaseContext`;
2. bind the case, create and initialize a fresh case database, and load `prepare.yaml`;
3. reset and prewarm scoped mocks, inject `@JustMock` / `@JustSpy` fields, and configure case static mocks;
4. execute user `@BeforeEach` methods;
5. invoke matching `@BeforeCase("case-name")` methods and `beforeExecute`, execute the test, then call `afterExecute`. `afterExecute` still runs when the test throws; it is not called if `beforeExecute` failed. Then verify exception, result, and database data. If `afterExecute` itself throws, YAML verification is skipped. An assertion failure outranks an assumption abort, and the other exception is suppressed. When neither side is an abort, the `afterExecute` exception is primary and the test exception is suppressed. An assertion failure thrown by the test is not a business exception: `expect_exception.yaml` does not match it, and that failure is what the test reports. A parameter conversion failure is not matched either. An exception that is not declared in `expect_exception.yaml` and not handled by `verifyException` is rethrown after `afterExecute` and YAML verification. When verification of a business exception fails, the original exception stays attached to the verification failure. When a built-in verifier fails because of a configuration error (an empty `expect_exception.yaml`, or a `response.yaml` / `expect.yaml` that cannot be parsed), that configuration error stays the primary failure and the original case exception is attached as suppressed;
6. execute user `@AfterEach` methods;
7. close static and scoped mocks and release the case database, retaining cleanup failures without hiding the original test failure.

- `@BeforeCase` on a class method that overrides a superclass method runs once. JustTest keeps the most-derived method for that signature, then runs parent methods before child methods and sorts methods in one class by name. `@BeforeCase` on an interface default method is unsupported: those methods are not collected and not validated.

<a id="compatibility"></a>

## Compatibility

| Component | `just-test-boot2` | `just-test-boot3` |
| --- | --- | --- |
| Minimum Java | 8 | 17 |
| Spring Boot default build baseline | 2.7.18 | 3.5.16 |
| Spring Framework | 5.3.31 | 6.2.19 |
| JUnit Jupiter | 5.14.5 | 5.12.2 |
| Mockito | 4.11.0 | 5.17.0 |
| MyBatis / mybatis-spring | 3.5.20 / 2.1.2 | 3.5.20 / 3.0.6 |
| H2 | 2.1.214 | 2.3.232 |
| SnakeYAML | 1.33 | 2.4 |
| fastjson2 | 2.0.66 | 2.0.66 |
| SLF4J | 1.7.36 | 2.0.18 |

- `just-test-boot2` keeps the final Boot 2 release, 2.7.18, and a Java 8 minimum.
- The default build and Boot 3 verification baseline for `just-test-boot3` stays 3.5.16, with a Java 17 minimum. The MyBatis auto-configuration test fixture is `mybatis-spring-boot-autoconfigure` 3.0.5.
- CI also runs the same coordinate's contract tests and consumer smoke on Spring Boot 4.2.0. 4.2.0 is this repository's Boot 4 baseline and the current stable Spring Boot 4 on Maven Central. CI does not matrix 4.0, 4.1, and 4.2. That run uses Spring Framework 7.1.0, JUnit Jupiter 6.1.3, Mockito 5.24.0, H2 2.5.252, SnakeYAML 2.7, and SLF4J 2.0.20. MyBatis / mybatis-spring stay 3.5.20 / 3.0.6, and fastjson2 stays 2.0.66. Only the test fixture changes to `mybatis-spring-boot-autoconfigure` 4.1.0, because 3.0.5 still calls `PropertyMapper.alwaysApplyingWhenNonNull()`, which Boot 4 removed. This does not replace the Boot 3 baseline and does not add a coordinate.
- A Boot 4 project that uses the MyBatis Spring Boot starter (`mybatis-spring-boot-starter`) uses the 4.x line. The 3.x line is for Boot 3.
- Versions come from the corresponding Spring Boot BOM except for MyBatis, mybatis-spring, fastjson2, Boot 2 Mockito / SnakeYAML, the Boot 2 `junit-bom` override (JUnit Jupiter 5.14.5), and build plugins.
- Builds use Maven Compiler Plugin 3.15.0 and Surefire 3.5.6.
- CI uses `actions/checkout@v7` and `actions/setup-java@v6`.
- The table is the default build and validation baseline for each of the two coordinates. The Boot 4 numbers are the classpath of that same `just-test-boot3` verification, not a third coordinate.
- CI also runs consumer smoke tests under the corresponding Spring Boot parent / BOM to cover a common application layout. The Boot 4 smoke project is `smoke-tests/boot4` and still depends on `just-test-boot3`.

<a id="boundaries"></a>

## Boundaries and concurrency

JustTest isolates the test resources it owns. It does **not** make arbitrary application code globally parallel-safe.

- Static registries initialized by application code remain an application concern.
- Case static mocks affect only the current thread. They are active for user `@BeforeEach`, the test, and user `@AfterEach`; they cannot cover Spring context refresh or Spring Test listeners that run before the case invocation, and do not propagate to application-created asynchronous threads.
- When multiple Spring contexts are detected, JustTest emits one risk warning. A related case failure adds a diagnostic log without replacing the original exception. The presence of an arbitrary static mock does not suppress this hint because the framework cannot know whether it covers the relevant gateway.
- New and legacy test classes can coexist; legacy classes without `@JustTest` do not activate the JustTest lifecycle. If both run in parallel while application code shares a JVM-static ContextHolder or factory, JustTest cannot protect the legacy test thread. Keep affected legacy tests serial or migrate their static gateway.
- Manually created threads, `CompletableFuture` common-pool tasks, and executors not managed by JustTest do not receive mock or database context automatically; database or thread-scoped mock access without an active case fails fast instead of creating an empty H2 database or an unstubbed mock. When `@JustTest` owns H2 infrastructure, a missing framework `JdbcTemplate` or `JustTestRoutingDataSource` is also a configuration error and fails fast rather than skipping prepare/verify.
- Spring `@Transactional` and `@Sql` are unsupported on a JustTest class or `@CaseSource` method because their lifecycle runs before a case is bound; JustTest fails fast on these configurations. Use `prepare.yaml` and `expect.yaml` for deterministic case data instead.
- A passing rerun is not proof of concurrency safety. Keep flaky suites serial until their ownership and lifecycle boundaries are established.
- Write new SQL with standard single-quoted strings. The double-quote rewrite is only a compatibility bridge for existing MySQL mapper SQL.

<a id="parallel"></a>

### Parallel execution

The consumer project's JUnit configuration controls scheduling. JustTest isolates framework-owned resources once tests run in parallel.

```mermaid
flowchart TD
  on["classes.default = concurrent"] --> ask{"Static state, shared resources,<br>and async threads are safe?"}
  ask -->|no| seq["Keep mode.default = same_thread"]
  ask -->|yes| conc["Set mode.default = concurrent"]
  conc --> per{"PER_CLASS?"}
  per -->|yes| explicit{"Any case uses explicit CONCURRENT<br>from its method or class?"}
  explicit -->|yes| fail["BeforeAll fails"]
  explicit -->|no| same["Cases stay SAME_THREAD"]
  per -->|no| go["PER_METHOD cases may run together"]
```

Start with classes concurrent and cases inside each class sequential:

```properties
# src/test/resources/junit-platform.properties
junit.jupiter.execution.parallel.enabled=true
junit.jupiter.execution.parallel.mode.default=same_thread
junit.jupiter.execution.parallel.mode.classes.default=concurrent
```

- After verifying that application static state, external shared resources, and asynchronous threads are safe, set `mode.default` to `concurrent` to allow `PER_METHOD` cases within the same class to run concurrently.
- Normal tests do not need `@Execution`. Use `@Execution(ExecutionMode.SAME_THREAD)` only to downgrade an exceptional class that cannot satisfy the concurrency boundaries.
- JUnit runs `PER_CLASS` child nodes on `SAME_THREAD` by default. JustTest accepts a `PER_CLASS` class without `@Execution` even when `mode.default=concurrent`. When JUnit parallel is enabled (`junit.jupiter.execution.parallel.enabled=true`), JustTest rejects a `PER_CLASS` case whose method declares `@Execution(CONCURRENT)` or inherits it from the class. A method-level `@Execution(SAME_THREAD)` overrides class-level `CONCURRENT`.
- Concurrent `PER_CLASS` cases would share one test instance and can race `@JustMock` field injection.
- If parallel is disabled, leftover `@Execution` or `mode.default=concurrent` settings are ignored for this check.
- Use the JUnit default `PER_METHOD` with concurrent cases, or keep `PER_CLASS` with `SAME_THREAD`.
- Class-level parallelism (`mode.classes.default`) is not case concurrency.
- An overlap or barrier contract that needs N parties also needs N free workers from the same pool.
- This repository's contract tests pin that pool at 2 in `src/contract-test/resources/junit-platform.properties` (`junit.jupiter.execution.parallel.config.strategy=fixed`, `junit.jupiter.execution.parallel.config.fixed.parallelism=2`).
- A 2-party barrier holds one worker until the other party enters. If those parties share the default suite's pool with other concurrent classes, one worker can stay inside another class, the missing party is never scheduled, and the barrier times out.
- That timeout is JUnit scheduling on a saturated fixed pool. JustTest isolation is unchanged: consumers may still run test classes concurrently and, after the safety check above, cases within a class.
- The Surefire split only reserves both workers for the barrier.
- In this repository, `just-test-boot2` and `just-test-boot3` keep that properties file for every Surefire execution.
- `ConcurrentCasesJustTest` (in-class case overlap) runs in `concurrent-case-contract`.
- `ParallelFirstJustTest` and `ParallelSecondJustTest` (class-level overlap) run in `parallel-class-contract`.
- The `default-test` execution still runs the other contract classes concurrently.
- Leave the overlap classes in those executions. Moving them back into `default-test`, serializing their cases, weakening the overlap assertions, or only raising the barrier timeout leaves the same stall in place.
- Closing the Spring context destroys `JustTestRoutingDataSource` with a 60-second `tryLock`. If a case lease still holds the lifecycle read lock, destroy logs `[JustTest] DESTROY TIMEOUT` at ERROR with the holding thread and `executionId`, then throws. On that context-close path, Spring Framework `DisposableBeanAdapter` (5.3.31 on the Boot 2 baseline, 6.2.19 on the Boot 3 baseline) catches `DisposableBean.destroy()` and logs `Invocation of destroy method failed on bean with name '...'` at WARN, so the suite does not fail. The ERROR line is the timeout signal. The Boot 4 CI baseline uses Spring Framework 7.1.0. JustTest does not change Spring's destroy handling.

<a id="antipatterns"></a>

### Parallel rollout antipatterns

A parallel failure is not automatically a JustTest isolation failure; first inspect the downstream project's test doubles, static state, and resource lifecycle. The following patterns can make usage errors look like framework flakes:

1. **Replacing an `@JustMock` proxy with `ReflectionTestUtils`**
   - **Wrong:** In `beforeExecute`, use `ReflectionTestUtils` to write a raw Mockito mock into a business bean field, replacing the `ThreadScope` proxy created by `@JustMock`. Business beans are often singletons, so this pollutes a singleton field and lets other threads or cases see the wrong stub.
   - **Right:** Stub only the test-class `@JustMock` field and keep business beans wired to the scoped proxy. Use `StaticMockContext` / `configureStaticMocks` to configure static factory or context gateways per case.

2. **Adding a keep-alive flag to the case H2 URL**
   - **Wrong:** Add `DB_CLOSE_DELAY=-1` (or a similar keep-alive flag) to the case URL to hide `already closed`. This only defers the lifecycle problem and can cause memory growth, slower full runs, or OOM.
   - **Right:** Follow the resource boundary described in [#12 (`already closed`)](https://github.com/cyAquarius/just-test/issues/12): when switching cases, unbind thread-bound JDBC/MyBatis holders first, then release the old `DataSource` and rebuild the current case `DataSource`. The template database may use `DB_CLOSE_DELAY=-1` internally for schema cloning (see [#16](https://github.com/cyAquarius/just-test/issues/16)); that is not permission to add it to case URLs. The default case URL contains no `DB_CLOSE_DELAY`.

3. **Expecting JustTest to repair application static registries**
   - **Wrong:** Blame JustTest for concurrency pollution in an application static context, factory, or registry, expect the framework to repair it automatically, or default to adding a global `ContextCreationLock` upstream. JustTest does not own the isolation or concurrency governance of those application static gateways.
   - **Right:** Use this rollout checklist:
     - Multiple Spring Context warning → check whether `StaticMockContext` / `configureStaticMocks` covers the relevant static context or factory gateway.
     - Diagnose Bean wiring issues such as the Mapper `#0` dual-bean case by name, qualifier, and startup configuration; see [#11](https://github.com/cyAquarius/just-test/issues/11) instead of hiding them with a global lock.
     - Tests that cannot be isolated stay serial: use `@Execution(ExecutionMode.SAME_THREAD)` or run the test class serially.
     - Do not default to adding a global `ContextCreationLock` upstream; fix the static gateway isolation first, and keep unisolated tests serial.

4. **Unstubbed external dependencies plus business fail-open**
   - **Wrong:** Leave critical external dependencies unstubbed while business code swallows an exception or treats it as success; parallel timing and return values can make this look like a framework flake.
   - **Right:** Stub critical collaborators in `beforeExecute` / `@BeforeCase` and assert success and exception paths explicitly; do not pass undefined external return values into business fail-open logic.

<a id="changelog"></a>

## Changelog

The current Maven Central release is `1.2.15`. The rules above match that release.

- **1.2.15** — A main-branch change after that release, not published on its own: repeated `@SpringBootConfiguration` lookups for the same package and the same ClassLoader reuse the in-memory result. A failed directory listing is not remembered. Which `@JustMock` declarations join the intercept union is unchanged. The version stays 1.2.15.
- **1.2.15** — A main-branch change after that release, not published on its own: a failed database check's table snapshot says it shows at most the first 10 rows, not the table's total row count. The Chinese `@CaseSource` note and the `CaseContext` class comment now match that scope: `CaseContext` is injected into each case's test method and the lifecycle methods that run per case, and `@BeforeAll` / `@AfterAll` cannot use it. `CaseContext.getList` documents that a missing key or a null value returns an empty list. The version stays 1.2.15.
- **1.2.15** — A main-branch change after that release, not published on its own: pinned dependency jars move to the newest stable release that still fits each coordinate. Boot 2 JUnit Jupiter 5.14.4 → 5.14.5 (latest 5.x patch; class files remain Java 8). MyBatis 3.5.19 → 3.5.20 (class files remain Java 8). fastjson2 2.0.64 → 2.0.66 (the compiler target remains Java 8). The `just-test-boot3` default test fixture `mybatis-spring-boot-autoconfigure` 3.0.4 → 3.0.5. The Boot 4 verification fixture stays 4.1.0. There is no new coordinate, and the just-test version stays 1.2.15.
- **1.2.15** — A main-branch documentation change after that release, not published on its own: a Boot 4 project that uses the MyBatis Spring Boot starter (`mybatis-spring-boot-starter`) uses the 4.x line. The 3.x line is for Boot 3.
- **1.2.15** — A main-branch change after that release, not published on its own: the same `just-test-boot3` coordinate covers Spring Boot 3 and Spring Boot 4. CI keeps the Boot 3.5.16 baseline and MyBatis test fixture 3.0.5, and also verifies contract tests and consumer smoke on Spring Boot 4.2.0 with fixture `mybatis-spring-boot-autoconfigure` 4.1.0. There is no new Maven coordinate, and product code does not branch on Boot 4 at runtime.
- **1.2.15** — A `[C]` field in `response.yaml` is valid only on an object that is a direct List element. A `[C]` on a root or nested object fails immediately. An assertion failure thrown by the test is not matched by `expect_exception.yaml`. When verification of a business exception fails, the original exception stays attached. [Issue #166](https://github.com/cyAquarius/just-test/issues/166).
- **1.2.15** — `@JustTestProject` component scan skips test-only configuration under `basePackages`, the same way a Boot application does. Explicit imports and nested test configuration still apply. [Issue #167](https://github.com/cyAquarius/just-test/issues/167).
- **1.2.15** — Published module `url` and `scm` stay at the repository root. The publish check rejects a staged POM whose `url` or `scm` points at a module directory. [Issue #168](https://github.com/cyAquarius/just-test/issues/168).
- **1.2.15** — Document that schema cloning is disabled with the JVM system property `-Djusttest.schema.clone=false`. [Issue #169](https://github.com/cyAquarius/just-test/issues/169).
- **1.2.15** — Nested lists in `response.yaml` compare as lists, and `[C]` is valid on a direct element of an inner list. `[J]` accepts JSON text, UTF-8 bytes, Clob values, and Map, List, or ordinary objects. [Issue #171](https://github.com/cyAquarius/just-test/issues/171).
- **1.2.15** — `IF(...)` and `DATE_FORMAT(...)` are rewritten for both an application-declared MyBatis factory and a factory created by auto-configuration. [Issue #172](https://github.com/cyAquarius/just-test/issues/172).
- **1.2.15** — A `response.yaml` field expected to be null must be present. A missing field fails; `[N]` still skips that field. A present null passes. [Issue #173](https://github.com/cyAquarius/just-test/issues/173).
- **1.2.15** — When component scan excludes a thread-scoped mock, or uses a custom filter that cannot be reproduced reliably, `@JustMock` stays in the context cache key. [Issue #174](https://github.com/cyAquarius/just-test/issues/174).
- **1.2.15** — A configuration error from the built-in exception, result, or database verifier stays the primary failure and keeps the original case exception. [Issue #175](https://github.com/cyAquarius/just-test/issues/175).
- **1.2.15** — A null field on a returned object stays present during result comparison, including null fields on list elements. `[J]` keeps that null when the actual value is an object. A map missing the key still fails with `missing field`. [Issue #177](https://github.com/cyAquarius/just-test/issues/177).
- **1.2.15** — `[J]` compares objects nested in a List or Map as JSON, so a list or map of DTOs matches the same structure as a top-level object. A List or Map of JSON values still matches. [Issue #179](https://github.com/cyAquarius/just-test/issues/179).
- **1.2.15** — `CaseContext.getMap` throws when the value exists and is not a Map. A missing key or a null value still returns an empty Map. [Issue #182](https://github.com/cyAquarius/just-test/issues/182).
- **1.2.15** — `mapperPackages` supplies a `SqlSessionFactory` when MyBatis auto-configuration is on the classpath but not registered, including after `excludeAutoConfiguration`. An existing factory still wins. [Issue #183](https://github.com/cyAquarius/just-test/issues/183).
- **1.2.15** — A composed `@JustTest` annotation is not treated as a second `@BootstrapWith`. A direct `@BootstrapWith`, or a composition that brings a different bootstrapper, still fails. [Issue #184](https://github.com/cyAquarius/just-test/issues/184).
- **1.2.15** — Double-quoted literals are also rewritten for `LIKE`, `NOT LIKE`, `REGEXP`, `RLIKE`, their `NOT` forms, and `IN` / `NOT IN` lists. Quoted identifiers and `BETWEEN` stay unchanged. [Issue #185](https://github.com/cyAquarius/just-test/issues/185).
- **1.2.15** — The cleaned DDL cache key includes resolved resource URLs, so two ClassLoaders can load the same path with different contents. The same URL still hits. [Issue #186](https://github.com/cyAquarius/just-test/issues/186).
- **1.2.15** — The JDK toolchain release-gate matrix resolves Maven home and compiles its checker once, so a default build does not start a Maven JVM for every matrix row. [Issue #187](https://github.com/cyAquarius/just-test/issues/187).
- **1.2.15** — YAML keys that collide after normalization fail. An empty `expect.yaml` row, or a row with no `[C]` / `[CN]` and no assertable field, fails fast. Asserting no row still uses `[CN]`. [Issue #188](https://github.com/cyAquarius/just-test/issues/188).
- **1.2.15** — `[J]` throws a clear error when the actual Map, List, or object contains a circular reference. A shared subtree that is not a cycle still compares as usual. [Issue #190](https://github.com/cyAquarius/just-test/issues/190).
- **1.2.15** — A `CaseContext` parameter conversion failure is not treated as the business exception declared in `expect_exception.yaml`. The failure is still an `IllegalArgumentException`, and the case fails with that exception.
- **1.2.15** — A `response.yaml` of `null` or `~` asserts a null result. A missing file still skips result verification. An empty file, or a file with only comments, is a configuration error.
- **1.2.15** — `autoMockFeignClients` replaces only the target Feign interface. A plain sub-interface, or another bean that occupies the default name, is left in place; a name clash fails startup.
- **1.2.15** — `expect_exception.yaml` allows one message condition. A YAML List or Map used as a `[J]` expectation is compared as JSON, not through the collection's `toString()`. A circular YAML alias fails with the resource path. `[J]` reports a circular reference when the expectation is null and the actual value cycles.
- **1.2.15** — A `@JustMock` with `@Qualifier` on `@JustTestProject` stays in the context cache key. When `afterExecute` and an assumption both fail, the assertion outranks the abort. Double-quoted column names inside an `IN` or `NOT IN` subquery are left unchanged.

- **1.2.14** — Thread-scoped spies and real-bean intercepts keep Spring lifecycle callbacks on the real singleton’s own lifecycle. ThreadScope supports nested bean creation. [Issue #156](https://github.com/cyAquarius/just-test/issues/156).
- **1.2.14** — Context caching distinguishes generic spy fields and preserves named and aliased thread-scoped bindings. Mock and spy definitions retain factory-method qualifiers. [Issue #157](https://github.com/cyAquarius/just-test/issues/157).
- **1.2.14** — `@JustTestProject` scans during configuration parsing and excludes other project bootstraps. Scanned MyBatis factories take precedence, MyBatis auto-configuration properties apply, custom scan filters work, and Feign auto-mock requires a directly annotated interface. [Issue #158](https://github.com/cyAquarius/just-test/issues/158).
- **1.2.14** — Each case supports independent `REQUIRES_NEW` transactions. MySQL schema splitting preserves escapes. SQL compatibility fixes cover nested `DATE_FORMAT`, English month names, double-quoted comparisons, and `FIND_IN_SET('', '')`. [Issue #159](https://github.com/cyAquarius/just-test/issues/159).
- **1.2.14** — YAML implicitly resolves only decimal integers and `true` / `false` booleans for those types. SQL identifiers are quoted. Response flags, null row selection, ambiguous matches, and exception keys are validated. [Issue #160](https://github.com/cyAquarius/just-test/issues/160).
- **1.2.14** — Verification hooks preserve case failures. Transaction leaks fail aborted cases, and cleanup checks bound resources without creating lazy beans. Fixed `@BeforeCase` overrides, repeated `@Sql` validation, and parameter conversions. Bare `PER_CLASS` now follows JUnit’s `SAME_THREAD` default under `mode.default=concurrent`. [Issue #161](https://github.com/cyAquarius/just-test/issues/161).
- **1.2.14** — Publishing verifies staged artifacts in an isolated Maven repository and includes core sources and Javadocs. The publish job requires main or a tag, tag versions must match the POM, and toolchain validation uses Maven’s version matcher. [Issue #162](https://github.com/cyAquarius/just-test/issues/162).
- **1.2.14** — Case directory names with spaces or Chinese characters load their stages on a file classpath. Discovered cases with no loadable stage files fail with the case path. [Issue #148](https://github.com/cyAquarius/just-test/issues/148).
- **1.2.14** — Prepare and expect require a list of mappings for each table and report the stage file, table, and invalid row index where applicable. [Issue #149](https://github.com/cyAquarius/just-test/issues/149).
- **1.2.14** — Request YAML loads per case, so malformed input fails only that invocation. YAML parse errors include the classpath path. [Issue #151](https://github.com/cyAquarius/just-test/issues/151) [Issue #153](https://github.com/cyAquarius/just-test/issues/153).
- **1.2.14** — Integer and long parameter accessors reject fractions and overflow and support integer strings consistently across scalar, object, and list access. [Issue #152](https://github.com/cyAquarius/just-test/issues/152).
- **1.2.14** — JUnit assumption aborts stay skipped, and `@BeforeCase` preserves assertion failures. Central upload has connection and total timeouts, fails on HTTP errors, and passes its Bearer header via stdin. [Issue #154](https://github.com/cyAquarius/just-test/issues/154).

- **1.2.13** — MySQL DDL cleanup keeps the backslash in single-quoted `\%` and `\_`, matching MySQL outside pattern matching. Other unknown escapes such as `\x` still drop the backslash, so H2 stores `\%`, `\_`, and `x`. [Issue #145](https://github.com/cyAquarius/just-test/issues/145).

- **1.2.12** — Exact comparison drops a trailing `.0` from `java.sql.Timestamp` on both `expect.yaml` and `response.yaml`. YAML `2026-11-13 10:00:00` matches a timestamp whose `toString()` is `2026-11-13 10:00:00.0`. A non-zero fraction stays on the exact string. `[D]` timestamp strings try `ISO_INSTANT`, `ISO_OFFSET_DATE_TIME`, and `ISO_LOCAL_DATE_TIME` before `Timestamp.valueOf`, so a `Z` suffix, a numeric offset, and a missing seconds field parse. `ISO_LOCAL_DATE_TIME` uses the system default zone. [Issue #139](https://github.com/cyAquarius/just-test/issues/139).
- **1.2.12** — An overriding `@BeforeCase` method runs once. JustTest keeps the most-derived method for that signature. `@BeforeCase` on an interface default method is unsupported and is not collected or validated. [Issue #139](https://github.com/cyAquarius/just-test/issues/139).

- **1.2.12** — MySQL DDL cleanup normalizes backslash escapes inside single-quoted literals for H2: `\'` becomes `''`, and `\\` follows MySQL escape rules, so a mysqldump default such as `DEFAULT 'it\'s ok'` creates the table and keeps the same string value. `DATE_FORMAT` quotes every non-specifier literal, so `'{%Y}'` and other text containing `{`, `}`, or `#` format as written; quoting digits, symbols, and CJK does not change the formatted value. Two known quote-escape limits stay pinned as current behavior, not recommended spellings: `DATE_FORMAT(d,'x\')` is not rewritten, and `"a\"b"` still becomes the broken `'a\'b"`. [Issue #138](https://github.com/cyAquarius/just-test/issues/138).

- **1.2.12** — the publish SNAPSHOT gate follows Maven `ArtifactUtils.isSnapshot`. A version is refused when its last eight letters are `SNAPSHOT` in any case, including `1.2.10-snapshot` and `1.2.10-Snapshot`, or when it is a timestamp snapshot such as `1.0-20261116.120000-1`. Release versions such as `1.2.11` still pass. [Issue #140](https://github.com/cyAquarius/just-test/issues/140).
- **1.2.12** — `require-jdk-toolchain.sh` counts only `<type>jdk</type>` entries. Multiline `<version>` / `<type>` tags and several toolchains written on one line are read. A non-JDK toolchain whose `<version>` equals the requested major does not satisfy the gate. [Issue #140](https://github.com/cyAquarius/just-test/issues/140).
- **1.2.12** — a database destroy that cannot take the lifecycle write lock within 60 seconds logs `[JustTest] DESTROY TIMEOUT` at ERROR with the holding thread and execution id before it throws. Spring `DisposableBeanAdapter` still records that exception as WARN on context close, so the suite does not fail there. See [parallel execution](#parallel). [Issue #140](https://github.com/cyAquarius/just-test/issues/140).
- **1.2.12** — the Boot 2 final-method guard's preconditions are documented. It treats a Mockito version that starts with `4.` as Boot 2, and treats `InlineMockMaker` or a class name containing `inline` as inline. Overriding Mockito 2 or 3, or relying on the class-name check, can miss. JustTest still does not select a MockMaker. [Issue #140](https://github.com/cyAquarius/just-test/issues/140).

- **1.2.11** — `@JustSpy` wrap snapshots and restores bean aliases around `removeBeanDefinition` on the same path as `@JustMock` replacement and real-bean intercept, honoring registries that drop aliases on removal. Stock `DefaultListableBeanFactory` keeps them. An alias that would clash with an existing bean name or another alias is skipped and logged; the rest of the install continues. [Issue #103](https://github.com/cyAquarius/just-test/issues/103).

- **1.2.10** — a class-level `@Disabled` `@JustTest`, including a composed annotation that is itself `@Disabled`, is left out of the real-bean `@JustMock` intercept union. An enabled class in the same startup-class scan still contributes its types. A `@Disabled` test method does not drop the class. The known-source cache key includes the test `ClassLoader`. `ThreadScope` conversation ids are an incrementing id, stable for that thread, and reset copies destruction callbacks before running them. `@ThreadScopedMock` reads bean-definition metadata and does not initialize a `FactoryBean` to learn its type. A primitive or array `@JustMock` or `@JustSpy` field fails fast. JavaBeans decapitalize keeps an acronym (`URLClient` stays `URLClient`). A nested `*AutoConfiguration` conflict lists `Outer.NestedAutoConfiguration.class`. A second same-type Feign bean, or a later `@JustTestProject` Feign, data-source alias, or MyBatis contribution, is logged and the first one is kept. [Issue #114](https://github.com/cyAquarius/just-test/issues/114).
- **1.2.10** — `@BeforeCase` runs parent methods before child methods, and methods in the same class run in method-name order. This is a contract tightening versus 1.2.9, where subclass methods ran first. A `@BeforeCase` method with parameters fails in `BeforeAll`; the error names the method and says it must have no parameters. `afterExecute` behavior is unchanged: it still runs when the test throws, and it is not called if `beforeExecute` failed. The lifecycle wording now matches that. [Issue #112](https://github.com/cyAquarius/just-test/issues/112).
- **1.2.10** — Exact comparison is scale-symmetric when either side is a `BigDecimal`. YAML `100` matches JDBC `100.00`. YAML `100` and JDBC `100.01` stay unequal. Integer, Long, and Double values compared with each other stay on exact string comparison. A bare YAML timestamp such as `2026-11-13 10:00:00` stays that string; use `[D]` or `[R]` when the case needs a date matcher. `toList` serializes fields, same as `toMap`, so a POJO without getters matches on both paths. [Issue #110](https://github.com/cyAquarius/just-test/issues/110).
- **1.2.10** — `[D]` / `[D60]` accepts `LocalDateTime`, `Instant`, `OffsetDateTime`, and `ZonedDateTime` in the same tolerance window. `LocalDateTime` uses the system default zone. A timestamp string may use an ISO `T`. `java.util.Date` and `java.sql.Timestamp` behavior is unchanged. [Issue #109](https://github.com/cyAquarius/just-test/issues/109).
- **1.2.10** — a `@ThreadScopedMock` `@Bean` method only declares the type and bean name. JustTest ignores the method body and still creates the thread-scoped mock itself. Stub in `beforeExecute` or `@BeforeCase`. [Issue #106](https://github.com/cyAquarius/just-test/issues/106).
- **1.2.10** — static `@JustMock` and `@JustSpy` fields fail fast in `BeforeAll`. The error names the field and says that static mock and spy fields break thread isolation, because concurrent cases would write the same field and clobber stubs. Instance fields are unchanged. [Issue #105](https://github.com/cyAquarius/just-test/issues/105).
- **1.2.10** — Boot 2 fails fast when `@JustMock` replacement, `@JustSpy`, or a real-bean intercept mocks a concrete class that declares a public or protected final instance method, including methods on superclasses other than `java.lang.Object`, and the current MockMaker is not inline. The error tells the adopter to add `mockito-extensions/org.mockito.plugins.MockMaker` or the `mockito-inline` dependency. JustTest still does not select a MockMaker. Private, package-private, and static finals do not trigger it, and Boot 3 is unchanged. [Issue #104](https://github.com/cyAquarius/just-test/issues/104).
- **1.2.10** — `@JustMock` replacement and real-bean intercept snapshot and restore bean aliases around `removeBeanDefinition`, honoring registries that drop aliases on removal. Stock `DefaultListableBeanFactory` keeps them. An alias that would clash with an existing bean name or another alias is skipped and logged; the rest of the install continues. [Issue #103](https://github.com/cyAquarius/just-test/issues/103).
- **1.2.10** — MySQL DDL cleanup leaves strings, comments, and backtick identifiers unchanged. An escaped comment quote (`\'` or `''`) is removed with the `COMMENT` clause instead of leaving a fragment that breaks H2. `COLLATE` still strips column `COLLATE name` and table `COLLATE=name`, and no longer deletes identifiers such as `collate_flag`. [Issue #102](https://github.com/cyAquarius/just-test/issues/102).
- **1.2.10** — double-quoted literal compatibility includes `CONCAT`. `CONCAT("a","b")` is rewritten to `CONCAT('a','b')`. New SQL should still use single quotes. [Issue #107](https://github.com/cyAquarius/just-test/issues/107).
- **1.2.10** — `DATE_FORMAT` literal text is quoted for H2 `FORMATDATETIME`, so English text such as `Date: %Y` and `Day %d` keeps its letters. `%M` maps to the month name, `%T` maps to `HH:mm:ss`, and `%%` maps to one `%`. An unknown specifier fails fast and the error includes the original format string. Numeric patterns such as `%Y-%m-%d %H:%i:%s` and CJK literals still format as before. [Issue #101](https://github.com/cyAquarius/just-test/issues/101).
- **1.2.10** — YAML load and assertion edges fail fast instead of passing silently. Duplicate keys are rejected. An `expect_exception.yaml` that exists but is empty or missing `type` is a configuration error and does not swallow exceptions. An `expect.yaml` `[C]` that matches more than one row fails until `[C]` is tightened. `[J]` compares numbers as BigDecimal (`1` equals `1.0`) and reports JSON parse failures instead of falling back to string comparison. The rules for bare flags in nested objects changed in 1.2.14. [Issue #113](https://github.com/cyAquarius/just-test/issues/113).
- **1.2.10** — unknown or wrong-case YAML flags such as `[cn]` and `[CC]` fail fast instead of falling through to exact matching. The error names the field, the case path, and the flags legal for that stage. [Issue #108](https://github.com/cyAquarius/just-test/issues/108).
- **1.2.10** — load `.yml` case stage files that discovery already accepts. A directory that only has `.yml` fixtures applies prepare data and assertions. The same stage with both `.yaml` and `.yml` fails fast. [Issue #100](https://github.com/cyAquarius/just-test/issues/100).

- **1.2.9** — recognize MapperFactoryBean product metadata when installing thread intercepts without initializing unrelated FactoryBeans. [Issue #97](https://github.com/cyAquarius/just-test/issues/97).

- **1.2.8** — one thread intercept per resolved bean name. [Issue #93](https://github.com/cyAquarius/just-test/issues/93).
  - An interface `@JustMock` and an implementation `@JustMock` that resolve to the same unique bean register once. Both fields bind to that thread-scoped mock.
  - Declaring either type activates Mockito defaults. A test class that declared neither still calls the real bean.
  - A declaration that cannot be merged (incompatible mock type, ambiguous beans) fails at context startup.
  - The failure lists the declaration types, the bean name, and the test classes that declared them.
  - The `1.2.7` context-sharing intercept stays. This release does not replace it with a fail-fast that rejects every mixed interface / implementation pair.
- **1.2.7** — `@JustMock` of a real bean intercepts that bean instead of replacing it and splitting the Spring Test context. [Issue #88](https://github.com/cyAquarius/just-test/issues/88). Canonical rules: [`@JustMock`](#justmock).
  - Tests that use the same `@JustTestProject` startup class share one `ApplicationContext`.
  - The intercept set is fixed before the first start of that shared context and cannot grow afterward.
  - The set is `@JustTestProject(interceptMocks = ...)` plus real-bean `@JustMock` types from `@JustTest` classes in that startup class's package and subpackages whose resolved startup class is that same `@JustTestProject` class.
  - A test outside that package tree that needs intercept must list the types in `interceptMocks`.
  - On the current thread, a declared `@JustMock` returns Mockito defaults until stubbed.
  - A test class that did not declare `@JustMock` for that type still calls the real bean and its advisors.
  - Stubs reset at case end.
  - These declarations do not register another bean definition and do not enter the context cache key.
  - A `@JustMock` whose type was not installed fails fast. JustTest does not replace the bean and does not split the cache.
  - `@JustSpy` is unchanged and still part of the cache key.
  - Self-invocation (`this.foo()`) inside the real bean does not enter the intercept.
- **1.2.6** — `@JustMock` of an already thread-scoped mock is a bind. [Issue #85](https://github.com/cyAquarius/just-test/issues/85).
  - The target is a `@ThreadScopedMock` `@Bean`, or a Feign client created by `autoMockFeignClients`.
  - The field is injected and unwrapped for stubbing.
  - The bean definition is not registered again, and the declaration does not create a new Spring Test context.
  - `@JustSpy` still changes the context cache key.
- **1.2.5** — thread-scoped `@JustSpy` and `@JustMock` stay stubbable when Spring would otherwise auto-proxy the concrete class (`@Repository`, `@Transactional`). Advisors stay on the real bean. [Issue #81](https://github.com/cyAquarius/just-test/issues/81).
- **1.2.4** — adds `@JustSpy`, so a test can stub some methods of an existing bean while unstubbed methods keep the real bean, including `prepare.yaml` / H2.
- **1.2.3** — unfinished Spring transaction synchronization or thread state fails the case that leaked it.
  - The check runs at every case boundary, including when that case's `expect_exception.yaml` matched.
  - Business code must commit or roll back on every path, or validate before calling `getTransaction`.
  - JustTest quarantines a detected leak so the next case is isolated. That quarantine is not a substitute for business rollback.
  - [Issues #6](https://github.com/cyAquarius/just-test/issues/6) and [#12](https://github.com/cyAquarius/just-test/issues/12) covered MyBatis / JDBC holders. [#67](https://github.com/cyAquarius/just-test/issues/67) additionally covers Spring transaction synchronization and active-transaction thread state.
- **1.2.2** — `@JustMock` / `@ThreadScopedMock` coexisting with a same-type bean from an `*AutoConfiguration` fails fast, with a class-level diagnostic instead of a repeated `NoUniqueBeanDefinitionException` per YAML case. JustTest still does not auto-exclude auto-configurations.
- **1.2.1** — withdrew the framework default OkHttp disable, and added opt-in `@JustTestProject(autoMockFeignClients)` for `@FeignClient` interfaces only.

<a id="public-api"></a>

## Public API

- Stable public API, under `com.just.test`: `annotation` (`@JustTest`, `@JustTestProject`, `@CaseSource`, `@JustMock`, `@JustSpy`, `@BeforeCase`, `@ThreadScopedMock`), `CaseContext`, `JustTestLifecycle`, and `StaticMockContext`.
- `JustTestMarker` and the Boot `JustTestClassValidationExtension` exist so `@JustTest` can register JUnit / Spring infrastructure. Do not depend on them directly.
- Engine types live in `com.just.test.internal`. They are unsupported for consumers even when they remain public for JUnit or Spring registration.
- When moving an application to Boot 3 or Boot 4, migrate its Java EE types to Jakarta as that Spring Boot generation requires. Boot 2 stays on javax.
- Java SE `javax.sql.DataSource` is not part of that migration.

<a id="build"></a>

## Build and verify

An environment with only Java 8 can verify Boot 2:

```bash
JAVA_HOME=/path/to/jdk8 PATH="$JAVA_HOME/bin:$PATH" \
  mvn --batch-mode --no-transfer-progress -pl just-test-boot2 -am clean install
JAVA_HOME=/path/to/jdk8 PATH="$JAVA_HOME/bin:$PATH" \
  mvn --batch-mode --no-transfer-progress -f smoke-tests/boot2/pom.xml clean test
```

A Java 17 environment can verify the Boot 3 baseline:

```bash
JAVA_HOME=/path/to/jdk17 PATH="$JAVA_HOME/bin:$PATH" \
  mvn --batch-mode --no-transfer-progress -pl just-test-boot3 -am clean install
JAVA_HOME=/path/to/jdk17 PATH="$JAVA_HOME/bin:$PATH" \
  mvn --batch-mode --no-transfer-progress -f smoke-tests/boot3/pom.xml clean test
```

The same `just-test-boot3` coordinate on Spring Boot 4.2.0:

```bash
JAVA_HOME=/path/to/jdk17 PATH="$JAVA_HOME/bin:$PATH" \
  mvn --batch-mode --no-transfer-progress -pl just-test-boot3 -am -Pverify-spring-boot-4 clean install
JAVA_HOME=/path/to/jdk17 PATH="$JAVA_HOME/bin:$PATH" \
  mvn --batch-mode --no-transfer-progress -f smoke-tests/boot4/pom.xml clean test
```

- Both coordinates run the same contract suite from `src/contract-test`. The Boot 4 verification runs that same suite with a Spring Boot 4.2.0 classpath and MyBatis test fixture 4.1.0.
- The second command for Boot 2 / Boot 3 runs the matching project under `smoke-tests/`. The second Boot 4 command runs `smoke-tests/boot4`, which still depends on `just-test-boot3`.
- On Java 17, `mvn clean install` builds the entire reactor. It does not replace the real Java 8 verification above.
- CI runs independent jobs for Boot 2.7.18, Boot 3.5.16, and the same `just-test-boot3` artifact on Boot 4.2.0, including consumer smoke tests.
- This repository contains reusable framework code and minimal demos only. Do not add product-specific packages, schemas, or tests.
