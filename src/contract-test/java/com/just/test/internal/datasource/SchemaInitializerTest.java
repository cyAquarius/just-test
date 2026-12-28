package com.just.test.internal.datasource;

import com.just.test.context.CaseContext;
import com.just.test.internal.context.CaseExecutionContext;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SchemaInitializerTest {

    private static final String URL = "jdbc:h2:mem:{key};MODE=MySQL;"
            + "DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE";

    @Test
    void splitsOriginalSqlBeforeNormalizingBackslashesAndReportsTheResource() {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        try {
            CaseExecutionContext.bind(new CaseContext("split-schema", "test/split-schema"));
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            SchemaInitializer.initialize(jdbc, "classpath:sql/schema-split-before-clean.sql");
            assertEquals("\\", jdbc.queryForObject("SELECT path FROM escaped_boundary", String.class));
            assertEquals("a; -- # b", jdbc.queryForObject("SELECT note FROM escaped_boundary", String.class));
            assertEquals(3, jdbc.queryForObject("SELECT unsigned_qty FROM escaped_boundary", Integer.class));
        } finally {
            CaseExecutionContext.clear();
            dataSource.destroy();
        }
        org.springframework.jdbc.datasource.SingleConnectionDataSource external =
                new org.springframework.jdbc.datasource.SingleConnectionDataSource(
                        "jdbc:h2:mem:schema_invalid_review", "sa", "", true);
        try {
            RuntimeException failure = org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class,
                    () -> SchemaInitializer.initialize(new JdbcTemplate(external),
                            "classpath:sql/schema-invalid-review.sql"));
            org.junit.jupiter.api.Assertions.assertTrue(
                    failure.getCause().getMessage().contains("schema-invalid-review.sql"));
        } finally {
            external.destroy();
        }
    }

    @Test
    void removesEscapedCommentQuotesCompletely() {
        assertEquals("col VARCHAR(32) NOT NULL", SchemaInitializer.cleanMySqlSyntax(
                "col VARCHAR(32) NOT NULL COMMENT 'it\\'s a flag'"));
        assertEquals("col VARCHAR(32) NOT NULL", SchemaInitializer.cleanMySqlSyntax(
                "col VARCHAR(32) NOT NULL COMMENT 'it''s a flag'"));
        assertEquals("col INT", SchemaInitializer.cleanMySqlSyntax(
                "col INT COMMENT 'it\\'s ''ok'''"));
        assertEquals(")", SchemaInitializer.cleanMySqlSyntax(
                ") COMMENT='owner''s table'"));
        assertEquals("enabled BIT(1) NOT NULL DEFAULT 0", SchemaInitializer.cleanMySqlSyntax(
                "enabled BIT(1) NOT NULL DEFAULT b'0' COMMENT 'it\\'s a flag'"));
    }

    @Test
    void convertsDefaultBitLiteralsFromBinaryToDecimal() {
        assertEquals("enabled BIT(1) NOT NULL DEFAULT 0", SchemaInitializer.cleanMySqlSyntax(
                "enabled BIT(1) NOT NULL DEFAULT b'0'"));
        assertEquals("v INT DEFAULT 1", SchemaInitializer.cleanMySqlSyntax(
                "v INT DEFAULT b'1'"));
        assertEquals("v INT DEFAULT 2", SchemaInitializer.cleanMySqlSyntax(
                "v INT DEFAULT b'10'"));
        assertEquals("v INT DEFAULT 5", SchemaInitializer.cleanMySqlSyntax(
                "v INT DEFAULT b'101'"));
        assertEquals("v INT DEFAULT 5", SchemaInitializer.cleanMySqlSyntax(
                "v INT DEFAULT B'101'"));
        assertEquals("v DECIMAL(20) DEFAULT 18446744073709551615", SchemaInitializer.cleanMySqlSyntax(
                "v DECIMAL(20) DEFAULT b'1111111111111111111111111111111111111111111111111111111111111111'"));
        assertEquals("note VARCHAR(64) DEFAULT 'DEFAULT b''101'''", SchemaInitializer.cleanMySqlSyntax(
                "note VARCHAR(64) DEFAULT 'DEFAULT b''101'''"));
        assertEquals("`b'101'` INT DEFAULT 5", SchemaInitializer.cleanMySqlSyntax(
                "`b'101'` INT DEFAULT b'101'"));
        assertEquals("/* DEFAULT b'101' */ v INT DEFAULT 5", SchemaInitializer.cleanMySqlSyntax(
                "/* DEFAULT b'101' */ v INT DEFAULT b'101'"));
    }

    @Test
    void keepsKeywordsInsideStringLiterals() {
        assertEquals("DEFAULT 'is UNSIGNED ok'", SchemaInitializer.cleanMySqlSyntax(
                "DEFAULT 'is UNSIGNED ok'"));
        assertEquals("DEFAULT \"is UNSIGNED ok\"", SchemaInitializer.cleanMySqlSyntax(
                "DEFAULT \"is UNSIGNED ok\""));
        assertEquals("DEFAULT 'ENGINE=InnoDB'", SchemaInitializer.cleanMySqlSyntax(
                "DEFAULT 'ENGINE=InnoDB'"));
        assertEquals("note VARCHAR(64) DEFAULT 'ON UPDATE CURRENT_TIMESTAMP'",
                SchemaInitializer.cleanMySqlSyntax(
                        "note VARCHAR(64) DEFAULT 'ON UPDATE CURRENT_TIMESTAMP'"));
    }

    @Test
    void keepsCollateTextInsideIdentifiersAndLiterals() {
        assertEquals("collate_flag VARCHAR(32) NOT NULL", SchemaInitializer.cleanMySqlSyntax(
                "collate_flag VARCHAR(32) NOT NULL"));
        assertEquals("`collate_flag` VARCHAR(32) NOT NULL", SchemaInitializer.cleanMySqlSyntax(
                "`collate_flag` VARCHAR(32) NOT NULL"));
        assertEquals("DEFAULT 'collate utf8'", SchemaInitializer.cleanMySqlSyntax(
                "DEFAULT 'collate utf8'"));
        assertEquals("name VARCHAR(64) NOT NULL", SchemaInitializer.cleanMySqlSyntax(
                "name VARCHAR(64) COLLATE utf8mb4_unicode_ci NOT NULL"));
        assertEquals(")", SchemaInitializer.cleanMySqlSyntax(
                ") COLLATE=utf8mb4_unicode_ci"));
        assertEquals(")", SchemaInitializer.cleanMySqlSyntax(
                ") COLLATE = utf8mb4_bin"));
        assertEquals("", SchemaInitializer.cleanMySqlSyntax(
                "DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci").trim());
        assertEquals("", SchemaInitializer.cleanMySqlSyntax(
                "DEFAULT COLLATE utf8mb4_bin").trim());
    }

    @Test
    void keepsKeywordsInsideComments() {
        assertEquals("/* UNSIGNED COLLATE utf8 */ id INT", SchemaInitializer.cleanMySqlSyntax(
                "/* UNSIGNED COLLATE utf8 */ id INT"));
        assertEquals("-- UNSIGNED COLLATE utf8\nid INT", SchemaInitializer.cleanMySqlSyntax(
                "-- UNSIGNED COLLATE utf8\nid INT"));
        assertEquals("# ENGINE=InnoDB\nid INT", SchemaInitializer.cleanMySqlSyntax(
                "# ENGINE=InnoDB\nid INT"));
    }

    @Test
    void normalizesMySqlBackslashEscapesInSingleQuotedLiterals() {
        assertEquals("note VARCHAR(64) NOT NULL DEFAULT 'it''s ok'",
                SchemaInitializer.cleanMySqlSyntax(
                        "note VARCHAR(64) NOT NULL DEFAULT 'it\\'s ok' COMMENT 'it\\'s a flag'"));
        assertEquals("DEFAULT 'a\\b'", SchemaInitializer.cleanMySqlSyntax("DEFAULT 'a\\\\b'"));
        assertEquals("DEFAULT 'it''s ok'", SchemaInitializer.cleanMySqlSyntax("DEFAULT 'it''s ok'"));
        assertEquals("DEFAULT 'it'''", SchemaInitializer.cleanMySqlSyntax("DEFAULT 'it\\''"));
        assertEquals("DEFAULT 'line\nbreak'", SchemaInitializer.cleanMySqlSyntax("DEFAULT 'line\\nbreak'"));
        assertEquals("DEFAULT 'tab\there'", SchemaInitializer.cleanMySqlSyntax("DEFAULT 'tab\\there'"));
        assertEquals("DEFAULT 'say \"hi\"'", SchemaInitializer.cleanMySqlSyntax("DEFAULT 'say \\\"hi\\\"'"));
        assertEquals("DEFAULT '100\\%\\_x'", SchemaInitializer.cleanMySqlSyntax("DEFAULT '100\\%\\_\\x'"));
        assertEquals("DEFAULT '\\%'", SchemaInitializer.cleanMySqlSyntax("DEFAULT '\\%'"));
        assertEquals("DEFAULT '\\_'", SchemaInitializer.cleanMySqlSyntax("DEFAULT '\\_'"));
        assertEquals("DEFAULT 'x'", SchemaInitializer.cleanMySqlSyntax("DEFAULT '\\x'"));
        assertEquals("DEFAULT \"it\\'s ok\"", SchemaInitializer.cleanMySqlSyntax("DEFAULT \"it\\'s ok\""));
        assertEquals("`it\\'s`", SchemaInitializer.cleanMySqlSyntax("`it\\'s`"));
        assertEquals("/* 'it\\'s' */ id INT", SchemaInitializer.cleanMySqlSyntax("/* 'it\\'s' */ id INT"));
    }

    @Test
    void createsTableFromMysqldumpDefaultsWithBackslashEscapes() {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        try {
            CaseExecutionContext.bind(new CaseContext(
                    "escaped-default", "test/escaped-default"));
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            SchemaInitializer.initialize(jdbcTemplate, "classpath:sql/schema-escaped-default.sql");

            jdbcTemplate.update("INSERT INTO exported_default(id) VALUES (1)");

            assertEquals("it's ok", jdbcTemplate.queryForObject(
                    "SELECT note FROM exported_default", String.class));
            assertEquals("a\\b", jdbcTemplate.queryForObject(
                    "SELECT path FROM exported_default", String.class));
            assertEquals("it's ok", jdbcTemplate.queryForObject(
                    "SELECT doubled FROM exported_default", String.class));
            assertEquals("100\\%\\_x", jdbcTemplate.queryForObject(
                    "SELECT pattern FROM exported_default", String.class));
        } finally {
            CaseExecutionContext.clear();
            dataSource.destroy();
        }
    }

    @Test
    void createsTableFromExportedDdlWithEscapedComments() {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        try {
            CaseExecutionContext.bind(new CaseContext(
                    "escaped-comment", "test/escaped-comment"));
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            SchemaInitializer.initialize(jdbcTemplate, "classpath:sql/schema-escaped-comment.sql");

            jdbcTemplate.update("INSERT INTO exported_flag(id) VALUES (1)");

            assertEquals("is UNSIGNED ok", jdbcTemplate.queryForObject(
                    "SELECT collate_flag FROM exported_flag", String.class));
            assertEquals("collate utf8", jdbcTemplate.queryForObject(
                    "SELECT doubled_quote FROM exported_flag", String.class));
            assertEquals(false, jdbcTemplate.queryForObject(
                    "SELECT enabled FROM exported_flag", Boolean.class));
        } finally {
            CaseExecutionContext.clear();
            dataSource.destroy();
        }
    }

    @Test
    void insertsConvertedBitLiteralDefaults() {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        try {
            CaseExecutionContext.bind(new CaseContext(
                    "bit-defaults", "test/bit-defaults"));
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            SchemaInitializer.initialize(jdbcTemplate, "classpath:sql/schema-bit-defaults.sql");

            jdbcTemplate.update("INSERT INTO bit_defaults(id) VALUES (1)");

            assertEquals(false, jdbcTemplate.queryForObject(
                    "SELECT bit0 FROM bit_defaults", Boolean.class));
            assertEquals(Integer.valueOf(2), jdbcTemplate.queryForObject(
                    "SELECT bit10 FROM bit_defaults", Integer.class));
            assertEquals(Integer.valueOf(5), jdbcTemplate.queryForObject(
                    "SELECT bit101 FROM bit_defaults", Integer.class));
            assertEquals(Integer.valueOf(5), jdbcTemplate.queryForObject(
                    "SELECT bit101_upper FROM bit_defaults", Integer.class));
            assertEquals("DEFAULT b'101'", jdbcTemplate.queryForObject(
                    "SELECT note FROM bit_defaults", String.class));
        } finally {
            CaseExecutionContext.clear();
            dataSource.destroy();
        }
    }

    @Test
    void cleanedSchemaCacheKeepsClassLoaderResourcesApart() throws Exception {
        Path alphaRoot = Files.createTempDirectory("just-test-schema-alpha");
        Path betaRoot = Files.createTempDirectory("just-test-schema-beta");
        writeSchema(alphaRoot, "CREATE TABLE alpha_marker(id INT)");
        writeSchema(betaRoot, "CREATE TABLE beta_marker(id INT)");
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader alphaLoader = schemaLoader(alphaRoot);
             URLClassLoader betaLoader = schemaLoader(betaRoot)) {
            Thread.currentThread().setContextClassLoader(alphaLoader);
            assertEquals(Integer.valueOf(0), countRows("alpha-loader", "alpha_marker"));
            assertThrows(Exception.class, () -> countRows("alpha-loader-miss", "beta_marker"));

            Thread.currentThread().setContextClassLoader(betaLoader);
            assertEquals(Integer.valueOf(0), countRows("beta-loader", "beta_marker"));
            assertThrows(Exception.class, () -> countRows("beta-loader-miss", "alpha_marker"));
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
            deleteRecursively(alphaRoot);
            deleteRecursively(betaRoot);
        }
    }

    private static URLClassLoader schemaLoader(Path root) throws Exception {
        return new SchemaResourceLoader(root);
    }

    /**
     * 同一 classpath 路径只暴露这个目录里的 schema.sql，类仍从测试 ClassLoader 加载。
     */
    private static final class SchemaResourceLoader extends URLClassLoader {
        private final Path root;

        private SchemaResourceLoader(Path root) throws Exception {
            super(new URL[] {root.toUri().toURL()}, SchemaInitializerTest.class.getClassLoader());
            this.root = root;
        }

        @Override
        public URL getResource(String name) {
            if ("sql/schema.sql".equals(name)) {
                Path file = root.resolve(name);
                if (Files.isRegularFile(file)) {
                    try {
                        return file.toUri().toURL();
                    } catch (IOException e) {
                        return null;
                    }
                }
            }
            return super.getResource(name);
        }
    }

    private static void writeSchema(Path root, String ddl) throws IOException {
        Path file = root.resolve("sql").resolve("schema.sql");
        Files.createDirectories(file.getParent());
        Files.write(file, ddl.getBytes(StandardCharsets.UTF_8));
    }

    private static Integer countRows(String caseName, String table) {
        JustTestRoutingDataSource dataSource = new JustTestRoutingDataSource(URL);
        try {
            CaseExecutionContext.bind(new CaseContext(caseName, "test/" + caseName));
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            SchemaInitializer.initialize(jdbcTemplate, "classpath:sql/schema.sql");
            return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        } finally {
            CaseExecutionContext.clear();
            dataSource.destroy();
        }
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        Files.walk(root).sorted(Comparator.reverseOrder()).forEach(path -> {
            try {
                Files.deleteIfExists(path);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }
}
