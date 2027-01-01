package com.just.test.internal.datasource;

import com.just.test.context.CaseContext;
import com.just.test.internal.context.CaseExecutionContext;
import com.just.test.internal.loader.DataSetLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 会改写 JVM 全局属性 {@code justtest.schema.clone}。
 * 契约测试按类并发，本类必须隔离，避免其它类读到被关掉的 schema clone。
 */
@Isolated
class JustTestRoutingDataSourceTest {

    private static final String URL = "jdbc:h2:mem:{key};MODE=MySQL";

    @Test
    void requiresNewCommitAndRollbackAreIndependentOfOuterTransaction() {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        bindCase("requires-new");
        try {
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            jdbc.execute("CREATE TABLE tx_sample(id INT PRIMARY KEY)");
            org.springframework.jdbc.datasource.DataSourceTransactionManager manager =
                    new org.springframework.jdbc.datasource.DataSourceTransactionManager(dataSource);
            org.springframework.transaction.support.TransactionTemplate outer =
                    new org.springframework.transaction.support.TransactionTemplate(manager);
            org.springframework.transaction.support.TransactionTemplate inner =
                    new org.springframework.transaction.support.TransactionTemplate(manager);
            inner.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            outer.execute(status -> {
                jdbc.update("INSERT INTO tx_sample VALUES (1)");
                inner.execute(nested -> {
                    jdbc.update("INSERT INTO tx_sample VALUES (2)");
                    nested.setRollbackOnly();
                    return null;
                });
                assertEquals(Collections.singletonList(1),
                        jdbc.queryForList("SELECT id FROM tx_sample", Integer.class));
                return null;
            });
            outer.execute(status -> {
                jdbc.update("INSERT INTO tx_sample VALUES (3)");
                inner.execute(nested -> jdbc.update("INSERT INTO tx_sample VALUES (4)"));
                status.setRollbackOnly();
                return null;
            });
            assertEquals(java.util.Arrays.asList(1, 4),
                    jdbc.queryForList("SELECT id FROM tx_sample ORDER BY id", Integer.class));

            java.sql.Connection leftover = dataSource.getConnection();
            assertFalse(leftover.isClosed());
            dataSource.releaseCurrentCase();
            assertTrue(leftover.isClosed());
        } catch (java.sql.SQLException failure) {
            throw new AssertionError(failure);
        } finally {
            CaseExecutionContext.clear();
            dataSource.destroy();
        }
    }

    @Test
    void isolatesDatabasesAcrossApplicationContexts() {
        JustTestRoutingDataSource first = new JustTestRoutingDataSource(URL);
        JustTestRoutingDataSource second = new JustTestRoutingDataSource(URL);
        try {
            bindCase("contexts");
            assertNotEquals(first.currentDbKey(), second.currentDbKey());
        } finally {
            CaseExecutionContext.clear();
            first.destroy();
            second.destroy();
        }
    }

    @Test
    void releasesMemoryDatabaseWhenContextIsDestroyed() {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        bindCase("release");
        String databaseKey = dataSource.currentDbKey();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.execute("CREATE TABLE released_table(id INT PRIMARY KEY)");

        dataSource.destroy();
        CaseExecutionContext.clear();

        JdbcTemplate reopened = new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(
                "jdbc:h2:mem:" + databaseKey + ";MODE=MySQL", "sa", ""));
        assertEquals(0, reopened.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE UPPER(TABLE_NAME) = 'RELEASED_TABLE'",
                Integer.class));
    }

    @Test
    void rejectsDatabaseAccessAfterContextIsDestroyed() {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        try {
            bindCase("destroyed");
            new JdbcTemplate(dataSource).execute("CREATE TABLE before_destroy(id INT)");

            dataSource.destroy();

            IllegalStateException failure = assertThrows(IllegalStateException.class, dataSource::getConnection);
            org.junit.jupiter.api.Assertions.assertTrue(failure.getMessage().contains("ApplicationContext was destroyed"));
        } finally {
            CaseExecutionContext.clear();
            dataSource.destroy();
        }
    }

    @Test
    void waitsForActiveCaseBeforeDestroyingContext() throws Exception {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            bindCase("active");
            dataSource.beginCase();
            new JdbcTemplate(dataSource).execute("CREATE TABLE active_case(id INT)");

            Future<?> destroy = executor.submit(dataSource::destroy);
            Thread.sleep(100);
            assertFalse(destroy.isDone(), "Context destruction must wait for the active case");

            dataSource.releaseCurrentCase();
            destroy.get(5, TimeUnit.SECONDS);
            assertThrows(IllegalStateException.class, dataSource::getConnection);
        } finally {
            CaseExecutionContext.clear();
            executor.shutdownNow();
            dataSource.destroy();
        }
    }

    @Test
    void initializesAllSchemaResourcesAndCleansEveryTable() {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        try {
            bindCase("clean");
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            SchemaInitializer.initialize(jdbcTemplate,
                    "classpath:sql/schema-part-one.sql", "classpath:sql/schema-part-two.sql");
            jdbcTemplate.execute("CREATE TABLE unexpected_audit("
                    + "id BIGINT PRIMARY KEY, first_id BIGINT NOT NULL, detail VARCHAR(32), "
                    + "FOREIGN KEY(first_id) REFERENCES first_table(id))");
            jdbcTemplate.update("INSERT INTO first_table(id) VALUES (1)");
            jdbcTemplate.update("INSERT INTO second_table(id) VALUES (1)");
            jdbcTemplate.update(
                    "INSERT INTO unexpected_audit(id, first_id, detail) VALUES (1, 1, 'outside-yaml')");

            DataSetLoader.cleanTables(jdbcTemplate);

            assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM first_table", Integer.class));
            assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM second_table", Integer.class));
            assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM unexpected_audit", Integer.class));
        } finally {
            CaseExecutionContext.clear();
            dataSource.destroy();
        }
    }

    @Test
    void clonesCachedSchemaWithoutSharingRowsBetweenCases() throws Exception {
        Path schemaFile = Files.createTempFile("justtest-schema-cache-", ".sql");
        Files.write(schemaFile, "CREATE TABLE clone_cache_record (id BIGINT PRIMARY KEY);\n"
                .getBytes(StandardCharsets.UTF_8));
        String schemaLocation = schemaFile.toUri().toString();
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        try {
            bindCase("clone-first");
            SchemaInitializer.initialize(jdbcTemplate, schemaLocation);
            jdbcTemplate.update("INSERT INTO clone_cache_record(id) VALUES (1)");
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM clone_cache_record", Integer.class));
            dataSource.releaseCurrentCase();
            CaseExecutionContext.clear();
            Files.delete(schemaFile);

            bindCase("clone-second");
            SchemaInitializer.initialize(jdbcTemplate, schemaLocation);

            assertEquals(0, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM clone_cache_record", Integer.class));
            assertEquals(2L, testCounter(dataSource, "cloneCount"));
            assertEquals(1L, testCounter(dataSource, "scriptCaptureCount"));
        } finally {
            Files.deleteIfExists(schemaFile);
            CaseExecutionContext.clear();
            dataSource.destroy();
        }
    }

    @Test
    void fallsBackToCachedDdlWhenSchemaCloneFails() throws Exception {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        try {
            bindCase("clone-fallback");
            failNextSchemaClone(dataSource);

            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            SchemaInitializer.initialize(jdbcTemplate, "classpath:sql/schema-part-one.sql");

            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES "
                            + "WHERE UPPER(TABLE_NAME) = 'FIRST_TABLE'",
                    Integer.class));
            assertEquals(0L, testCounter(dataSource, "cloneCount"));
            assertEquals(1L, testCounter(dataSource, "fallbackCount"));
        } finally {
            CaseExecutionContext.clear();
            dataSource.destroy();
        }
    }

    @Test
    void canDisableSchemaCloneWithSystemProperty() throws Exception {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        String original = System.getProperty("justtest.schema.clone");
        try {
            System.setProperty("justtest.schema.clone", "false");
            bindCase("clone-disabled");
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);

            SchemaInitializer.initialize(jdbcTemplate, "classpath:sql/schema-part-one.sql");

            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES "
                            + "WHERE UPPER(TABLE_NAME) = 'FIRST_TABLE'",
                    Integer.class));
            assertEquals(0L, testCounter(dataSource, "cloneCount"));
            assertEquals(0L, testCounter(dataSource, "fallbackCount"));
        } finally {
            if (original == null) {
                System.clearProperty("justtest.schema.clone");
            } else {
                System.setProperty("justtest.schema.clone", original);
            }
            CaseExecutionContext.clear();
            dataSource.destroy();
        }
    }

    @Test
    void removesTableAutoIncrementOptionsButPreservesColumnAttribute() {
        String ddl = "CREATE TABLE t_xxx (id INT AUTO_INCREMENT PRIMARY KEY)"
                + " ENGINE=InnoDB AUTO_INCREMENT=100 auto_increment = 200 AUTO_INCREMENT  =   300"
                + " DEFAULT CHARSET=utf8mb4;";

        String cleaned = SchemaInitializer.cleanMySqlSyntax(ddl);

        assertTrue(cleaned.contains("id INT AUTO_INCREMENT PRIMARY KEY"));
        assertFalse(cleaned.matches("(?is).*AUTO_INCREMENT\\s*=\\s*\\d+.*"));
    }

    @Test
    void retriesInitializationAfterFailure() {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        try {
            bindCase("retry");
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            assertThrows(RuntimeException.class, () -> SchemaInitializer.initialize(
                    jdbcTemplate, "classpath:sql/schema-invalid.sql"));

            assertEquals(0, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE UPPER(TABLE_NAME) = 'RETRY_TABLE'",
                    Integer.class));
            SchemaInitializer.initialize(jdbcTemplate, "classpath:sql/schema-retry.sql");

            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE UPPER(TABLE_NAME) = 'RETRY_TABLE'",
                    Integer.class));
        } finally {
            CaseExecutionContext.clear();
            dataSource.destroy();
        }
    }

    @Test
    void isolatesRepeatedConcurrentCaseDataAcrossWorkerThreads() throws Exception {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        ExecutorService executor = Executors.newFixedThreadPool(4);
        try {
            for (int round = 0; round < 3; round++) {
                CyclicBarrier barrier = new CyclicBarrier(4);
                List<Future<String>> futures = new ArrayList<>();
                for (int caseIndex = 0; caseIndex < 4; caseIndex++) {
                    final String marker = "round-" + round + "-case-" + caseIndex;
                    futures.add(executor.submit(() -> {
                        bindCase(marker);
                        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
                        SchemaInitializer.initialize(jdbcTemplate, "classpath:sql/schema-concurrent.sql");
                        DataSetLoader.cleanTables(jdbcTemplate);
                        jdbcTemplate.update(
                                "INSERT INTO concurrent_record(id, marker) VALUES (1, ?)", marker);
                        barrier.await(10, TimeUnit.SECONDS);
                        assertEquals(1, jdbcTemplate.queryForObject(
                                "SELECT COUNT(*) FROM concurrent_record", Integer.class));
                        assertEquals(marker, jdbcTemplate.queryForObject(
                                "SELECT marker FROM concurrent_record WHERE id = 1", String.class));
                        try {
                            return dataSource.currentDbKey();
                        } finally {
                            dataSource.releaseCurrentCase();
                            CaseExecutionContext.clear();
                        }
                    }));
                }
                Set<String> databaseKeys = new HashSet<>();
                for (Future<String> future : futures) {
                    databaseKeys.add(future.get(15, TimeUnit.SECONDS));
                }
                assertEquals(4, databaseKeys.size());
            }
        } finally {
            executor.shutdownNow();
            dataSource.destroy();
        }
    }

    @Test
    void rejectsDatabaseAccessOutsideJustTestCase() {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        try {
            IllegalStateException failure = assertThrows(IllegalStateException.class, dataSource::getConnection);
            org.junit.jupiter.api.Assertions.assertTrue(failure.getMessage().contains("active JustTest case"));
        } finally {
            dataSource.destroy();
        }
    }

    @Test
    void isolatesCasesReusingTheSameThread() {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        try {
            bindCase("first");
            String firstKey = dataSource.currentDbKey();
            new JdbcTemplate(dataSource).execute("CREATE TABLE first_case(id INT)");
            dataSource.releaseCurrentCase();
            CaseExecutionContext.clear();

            bindCase("second");
            String secondKey = dataSource.currentDbKey();
            assertNotEquals(firstKey, secondKey);
            assertEquals(0, new JdbcTemplate(dataSource).queryForObject(
                    "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE UPPER(TABLE_NAME) = 'FIRST_CASE'",
                    Integer.class));
        } finally {
            CaseExecutionContext.clear();
            dataSource.destroy();
        }
    }

    @Test
    void rebuildsClosedCaseDataSource() throws Exception {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        try {
            bindCase("closed");
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            jdbcTemplate.execute("CREATE TABLE before_close(id INT)");
            String databaseKey = dataSource.currentDbKey();
            SingleConnectionDataSource closedDataSource = getCaseDataSource(dataSource, databaseKey);

            closedDataSource.destroy();

            jdbcTemplate.execute("CREATE TABLE after_rebuild(id INT)");
            SingleConnectionDataSource rebuiltDataSource = getCaseDataSource(dataSource, databaseKey);
            assertNotSame(closedDataSource, rebuiltDataSource);
            try (Connection connection = rebuiltDataSource.getConnection()) {
                assertTrue(connection.isValid(1));
            }
            assertEquals(0, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE UPPER(TABLE_NAME) = 'BEFORE_CLOSE'",
                    Integer.class));
        } finally {
            CaseExecutionContext.clear();
            dataSource.destroy();
        }
    }

    @Test
    void destroyTimesOutWhenCaseLeaseStaysHeld() throws Exception {
        assertEquals(60L, JustTestRoutingDataSource.DESTROY_LOCK_TIMEOUT_SECONDS);
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch timeoutObserved = new CountDownLatch(1);
        AtomicReference<String> executionId = new AtomicReference<String>();
        ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "justtest-destroy-timeout");
            thread.setDaemon(true);
            return thread;
        });
        Future<Integer> holder = null;
        try {
            holder = executor.submit(() -> {
                bindCase("destroy-timeout");
                executionId.set(CaseExecutionContext.requireCaseId());
                dataSource.beginCase();
                new JdbcTemplate(dataSource).execute("CREATE TABLE lock_hold(id INT)");
                holding.countDown();
                try {
                    assertTrue(timeoutObserved.await(10, TimeUnit.SECONDS));
                    return new JdbcTemplate(dataSource).queryForObject(
                            "SELECT COUNT(*) FROM lock_hold", Integer.class);
                } finally {
                    dataSource.releaseCurrentCase();
                    CaseExecutionContext.clear();
                }
            });

            assertTrue(holding.await(5, TimeUnit.SECONDS));
            PrintStream previousErr = System.err;
            ByteArrayOutputStream logBuffer = new ByteArrayOutputStream();
            System.setErr(new PrintStream(logBuffer, true, "UTF-8"));
            IllegalStateException failure;
            try {
                failure = assertThrows(IllegalStateException.class,
                        () -> dataSource.destroyWithin(200, TimeUnit.MILLISECONDS));
            } finally {
                System.setErr(previousErr);
            }
            String logs = logBuffer.toString("UTF-8");
            String message = failure.getMessage();
            assertTrue(message.contains("Timed out after 200 MILLISECONDS"), message);
            assertTrue(message.contains("thread=justtest-destroy-timeout"), message);
            assertTrue(message.contains("executionId=" + executionId.get()), message);
            assertTrue(message.contains("readLockCount=1"), message);
            assertTrue(message.contains("writeLocked=false"), message);
            assertTrue(logs.contains("ERROR"), logs);
            assertTrue(logs.contains(JustTestRoutingDataSource.DESTROY_TIMEOUT_MARKER), logs);
            assertTrue(logs.contains("thread=justtest-destroy-timeout"), logs);
            assertTrue(logs.contains("executionId=" + executionId.get()), logs);
            assertTrue(logs.contains("readLockCount=1"), logs);

            timeoutObserved.countDown();
            assertEquals(0, holder.get(5, TimeUnit.SECONDS));
        } finally {
            timeoutObserved.countDown();
            executor.shutdownNow();
            if (holder != null) {
                try {
                    holder.get(5, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                    // 持锁线程若已失败，仍继续销毁，避免套件停在写锁上。
                }
            }
            CaseExecutionContext.clear();
            dataSource.destroy();
        }
    }

    @Test
    void shutsDownTemplateDatabaseAfterCloneWithoutDroppingOtherDatabases() throws Exception {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        SingleConnectionDataSource survivor = memoryDataSource(
                "jdbc:h2:mem:justtest_shutdown_survivor;MODE=MySQL;DB_CLOSE_DELAY=-1");
        try {
            new JdbcTemplate(survivor).execute("CREATE TABLE survivor_table(id INT PRIMARY KEY)");

            bindCase("template-shutdown-first");
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            SchemaInitializer.initialize(jdbcTemplate, "classpath:sql/schema-part-one.sql");
            jdbcTemplate.update("INSERT INTO first_table(id) VALUES (1)");
            dataSource.releaseCurrentCase();
            CaseExecutionContext.clear();

            bindCase("template-shutdown-second");
            SchemaInitializer.initialize(jdbcTemplate, "classpath:sql/schema-part-one.sql");
            assertEquals(0, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM first_table", Integer.class));
            assertEquals(2L, testCounter(dataSource, "cloneCount"));
            assertEquals(1L, testCounter(dataSource, "scriptCaptureCount"));
            assertEquals(0L, testCounter(dataSource, "fallbackCount"));

            String templateUrl = templateUrl(dataSource);
            assertEquals(1, countTable(templateUrl, "FIRST_TABLE"));
            dataSource.releaseCurrentCase();
            CaseExecutionContext.clear();

            dataSource.destroy();

            assertMemoryDatabaseAbsent(templateUrl);
            assertEquals(1, countTable(survivor.getUrl(), "SURVIVOR_TABLE"));
        } finally {
            CaseExecutionContext.clear();
            survivor.destroy();
            dataSource.destroy();
        }
    }

    @Test
    void failedTemplateReplacementDoesNotLeaveAnEmptyDatabaseAlive() throws Exception {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        try {
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            bindCase("valid");
            SchemaInitializer.initialize(jdbc, "classpath:sql/schema-part-one.sql");
            String url = templateUrl(dataSource);
            dataSource.releaseCurrentCase();
            CaseExecutionContext.clear();

            bindCase("broken");
            assertThrows(RuntimeException.class, () ->
                    SchemaInitializer.initialize(jdbc, "classpath:sql/schema-invalid.sql"));
            // 模板 URL 带 DB_CLOSE_DELAY=-1。仅 DROP ALL OBJECTS 仍能用 IFEXISTS 连上。
            assertMemoryDatabaseAbsent(url);

            SchemaInitializer.initialize(jdbc, "classpath:sql/schema-retry.sql");
            assertEquals(1, countTable(jdbc, "RETRY_TABLE"));
        } finally {
            CaseExecutionContext.clear();
            dataSource.destroy();
        }
    }

    @Test
    void shutsDownTemplateWhenHeldConnectionIsAlreadyClosed() throws Exception {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        try {
            bindCase("template-closed-connection");
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            SchemaInitializer.initialize(jdbcTemplate, "classpath:sql/schema-part-one.sql");
            String templateUrl = templateUrl(dataSource);
            SingleConnectionDataSource template = templateDataSource(dataSource);
            template.destroy();

            assertEquals(1, countTable(templateUrl, "FIRST_TABLE"));
            dataSource.releaseCurrentCase();
            CaseExecutionContext.clear();
            dataSource.destroy();

            assertMemoryDatabaseAbsent(templateUrl);
        } finally {
            CaseExecutionContext.clear();
            dataSource.destroy();
        }
    }

    @Test
    void reclonesAfterTemplateIsReplaced() throws Exception {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        try {
            bindCase("template-replace-first");
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            SchemaInitializer.initialize(jdbcTemplate, "classpath:sql/schema-part-one.sql");
            jdbcTemplate.update("INSERT INTO first_table(id) VALUES (1)");
            dataSource.releaseCurrentCase();
            CaseExecutionContext.clear();

            bindCase("template-replace-second");
            SchemaInitializer.initialize(jdbcTemplate, "classpath:sql/schema-part-two.sql");
            assertEquals(1, countTable(jdbcTemplate, "SECOND_TABLE"));
            assertEquals(0, countTable(jdbcTemplate, "FIRST_TABLE"));
            dataSource.releaseCurrentCase();
            CaseExecutionContext.clear();

            bindCase("template-replace-third");
            SchemaInitializer.initialize(jdbcTemplate, "classpath:sql/schema-part-two.sql");
            assertEquals(0, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM second_table", Integer.class));
            assertEquals(3L, testCounter(dataSource, "cloneCount"));
            assertEquals(2L, testCounter(dataSource, "scriptCaptureCount"));
            assertEquals(0L, testCounter(dataSource, "fallbackCount"));
        } finally {
            CaseExecutionContext.clear();
            dataSource.destroy();
        }
    }

    @SuppressWarnings("unchecked")
    private static SingleConnectionDataSource getCaseDataSource(
            JustTestRoutingDataSource dataSource, String databaseKey) throws Exception {
        Field field = JustTestRoutingDataSource.class.getDeclaredField("dataSources");
        field.setAccessible(true);
        Map<String, SingleConnectionDataSource> dataSources =
                (Map<String, SingleConnectionDataSource>) field.get(dataSource);
        return dataSources.get(databaseKey);
    }

    private static void bindCase(String name) {
        CaseExecutionContext.bind(new CaseContext(name, "test/" + name));
    }

    private static void failNextSchemaClone(JustTestRoutingDataSource dataSource) throws Exception {
        Field field = JustTestRoutingDataSource.class.getDeclaredField("forceCloneFailureForTests");
        field.setAccessible(true);
        ((AtomicBoolean) field.get(dataSource)).set(true);
    }

    private static long testCounter(JustTestRoutingDataSource dataSource, String fieldName) throws Exception {
        Field field = JustTestRoutingDataSource.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        return ((AtomicLong) field.get(dataSource)).get();
    }

    private static String templateUrl(JustTestRoutingDataSource dataSource) throws Exception {
        return templateDataSource(dataSource).getUrl();
    }

    private static SingleConnectionDataSource templateDataSource(
            JustTestRoutingDataSource dataSource) throws Exception {
        Field field = JustTestRoutingDataSource.class.getDeclaredField("templateDataSource");
        field.setAccessible(true);
        return (SingleConnectionDataSource) field.get(dataSource);
    }

    private static SingleConnectionDataSource memoryDataSource(String url) {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl(url);
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        dataSource.setSuppressClose(true);
        return dataSource;
    }

    private static int countTable(String url, String tableName) {
        SingleConnectionDataSource probe = memoryDataSource(url);
        try {
            return countTable(new JdbcTemplate(probe), tableName);
        } finally {
            probe.destroy();
        }
    }

    private static int countTable(JdbcTemplate jdbcTemplate, String tableName) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE UPPER(TABLE_NAME) = ?",
                Integer.class, tableName);
    }

    private static void assertMemoryDatabaseAbsent(String url) {
        SingleConnectionDataSource probe = memoryDataSource(url + ";IFEXISTS=TRUE");
        try {
            SQLException failure = assertThrows(SQLException.class, probe::getConnection);
            assertTrue(failure.getMessage().toLowerCase(Locale.ROOT).contains("not found"),
                    failure.getMessage());
        } finally {
            probe.destroy();
        }
    }
}
