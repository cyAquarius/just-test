package com.just.test.internal.verifier;
import com.just.test.internal.loader.DataSetLoader;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DataSetVerifierTest {

    private static final String FLAG_CASE_PATH =
            "com/just/test/verifier/database/flags";
    private static final String EXPECT_FLAGS = "C, CN, N, R, A, D, D<digits>, J";

    @Test
    void quotesKeywordIdentifiersAndChecksFallbackNullAndUniqueness() {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:review_keywords;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE",
                "sa", "", true);
        try {
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            jdbc.execute("CREATE TABLE \"order\" (\"key\" INT, \"value\" VARCHAR(20), \"year\" INT)");
            DataSetLoader.load(jdbc, "com/just/test/verifier/database/keyword-columns");
            assertTrue(DataSetVerifier.verify(jdbc, "com/just/test/verifier/database/keyword-columns").isEmpty());
            assertTrue(DataSetVerifier.verify(jdbc, "com/just/test/verifier/database/missing-null-column")
                    .get(0).contains("missing column deleted_at"));

            jdbc.execute("INSERT INTO \"order\" VALUES (3, 'present', NULL)");
            assertTrue(DataSetVerifier.verify(jdbc, "com/just/test/verifier/database/keyword-columns")
                    .get(0).contains("WHERE matched 2 rows"));

            DataSetLoader.cleanTables(jdbc);
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM \"order\"", Integer.class));
        } finally {
            dataSource.destroy();
        }
    }

    @Test
    void supportsNullConditionValues() {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:verifier_null;MODE=MySQL;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1", "sa", "", true);
        try {
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            jdbcTemplate.execute("CREATE TABLE nullable_sample(id INT, marker VARCHAR(20))");
            jdbcTemplate.update("INSERT INTO nullable_sample(id, marker) VALUES (?, ?)", 1, null);

            Map<String, Object> expectedRow = new LinkedHashMap<>();
            expectedRow.put("marker[C]", null);
            expectedRow.put("id", 1);
            Map<String, Object> expected = new LinkedHashMap<>();
            expected.put("nullable_sample", Arrays.asList(expectedRow));

            List<String> failures = DataSetVerifier.verifyFromMap(jdbcTemplate, expected);

            assertTrue(failures.isEmpty(), failures.toString());
        } finally {
            dataSource.destroy();
        }
    }

    @Test
    void loadsYamlAndSupportsConditionNotExistAndIgnoredFields() {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:verifier_flags;MODE=MySQL;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1", "sa", "", true);
        try {
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            jdbcTemplate.execute("CREATE TABLE sample(id INT, status VARCHAR(20), ignored VARCHAR(20))");
            jdbcTemplate.update("INSERT INTO sample(id, status, ignored) VALUES (?, ?, ?)",
                    1, "ready", "actual-value");

            List<String> failures = DataSetVerifier.verify(jdbcTemplate, FLAG_CASE_PATH);

            assertTrue(failures.isEmpty(), failures.toString());
        } finally {
            dataSource.destroy();
        }
    }

    @Test
    void rejectsLowercaseCnInsteadOfExactMatch() {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:verifier_flag_cn;MODE=MySQL;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1", "sa", "", true);
        try {
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            jdbcTemplate.execute("CREATE TABLE sample(id INT, status VARCHAR(20))");
            jdbcTemplate.update("INSERT INTO sample(id, status) VALUES (?, ?)", 1, "ready");

            String casePath = "com/just/test/verifier/database/flag-cn";
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> DataSetVerifier.verify(jdbcTemplate, casePath));
            assertUnknownFlag(error, "id", "cn", casePath + "/expect.yaml", EXPECT_FLAGS);
        } finally {
            dataSource.destroy();
        }
    }

    @Test
    void rejectsMisspelledAndWrongStageExpectFlags() {
        assertUnknownExpect("com/just/test/verifier/database/flag-cc", "status", "CC");
        assertUnknownExpect("com/just/test/verifier/database/flag-nn", "ignored", "NN");
        assertUnknownExpect("com/just/test/verifier/database/flag-f", "gmt_create", "F");
    }

    @Test
    void keepsLegalMatcherFlags() {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:verifier_legal_flags;MODE=MySQL;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1", "sa", "", true);
        try {
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            jdbcTemplate.execute("CREATE TABLE sample("
                    + "id INT, name VARCHAR(20), owner VARCHAR(20), ext VARCHAR(100), gmt TIMESTAMP)");
            jdbcTemplate.update(
                    "INSERT INTO sample(id, name, owner, ext, gmt) VALUES (?, ?, ?, ?, ?)",
                    1, "ready", "alice", "{\"k\":\"v\"}", new Timestamp(System.currentTimeMillis()));

            Map<String, Object> expectedRow = new LinkedHashMap<>();
            expectedRow.put("id[C]", 1);
            expectedRow.put("name[R]", "rea.*");
            expectedRow.put("owner[A]", null);
            expectedRow.put("ext[J]", "{\"k\":\"v\"}");
            expectedRow.put("gmt[D60]", "1999-01-01 00:00:00");
            Map<String, Object> expected = new LinkedHashMap<>();
            expected.put("sample", Arrays.asList(expectedRow));

            List<String> failures = DataSetVerifier.verifyFromMap(jdbcTemplate, expected);

            assertTrue(failures.isEmpty(), failures.toString());
        } finally {
            dataSource.destroy();
        }
    }

    @Test
    void failsWhenConditionMatchesMoreThanOneRow() {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:verifier_multi_c;MODE=MySQL;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1", "sa", "", true);
        try {
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            jdbcTemplate.execute("CREATE TABLE sample(id INT, status VARCHAR(20))");
            jdbcTemplate.update("INSERT INTO sample(id, status) VALUES (?, ?)", 1, "ready");
            jdbcTemplate.update("INSERT INTO sample(id, status) VALUES (?, ?)", 1, "ready");

            Map<String, Object> expectedRow = new LinkedHashMap<>();
            expectedRow.put("id[C]", 1);
            expectedRow.put("status", "ready");
            Map<String, Object> expected = new LinkedHashMap<>();
            expected.put("sample", Arrays.asList(expectedRow));

            List<String> failures = DataSetVerifier.verifyFromMap(jdbcTemplate, expected);

            assertTrue(failures.stream().anyMatch(failure ->
                    failure.contains("[C] matched 2 rows") && failure.contains("tighten [C]")),
                    failures.toString());
        } finally {
            dataSource.destroy();
        }
    }

    @Test
    void rejectsEmptyExpectRowAndRowWithOnlyIgnoredFields() {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:verifier_empty_row;MODE=MySQL;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "", true);
        try {
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            jdbcTemplate.execute("CREATE TABLE sample(id INT)");
            jdbcTemplate.update("INSERT INTO sample(id) VALUES (1)");

            Map<String, Object> emptyRow = new LinkedHashMap<>();
            Map<String, Object> emptyExpect = new LinkedHashMap<>();
            emptyExpect.put("sample", Arrays.asList(emptyRow));
            IllegalArgumentException empty = assertThrows(IllegalArgumentException.class,
                    () -> DataSetVerifier.verifyFromMap(jdbcTemplate, emptyExpect));
            assertTrue(empty.getMessage().contains("sample"), empty.getMessage());
            assertTrue(empty.getMessage().contains("row[0]"), empty.getMessage());
            assertTrue(empty.getMessage().contains("empty"), empty.getMessage());
            assertTrue(empty.getMessage().contains("[CN]"), empty.getMessage());

            Map<String, Object> ignoredRow = new LinkedHashMap<>();
            ignoredRow.put("id[N]", 1);
            Map<String, Object> ignoredExpect = new LinkedHashMap<>();
            ignoredExpect.put("sample", Arrays.asList(ignoredRow));
            IllegalArgumentException ignored = assertThrows(IllegalArgumentException.class,
                    () -> DataSetVerifier.verifyFromMap(jdbcTemplate, ignoredExpect));
            assertTrue(ignored.getMessage().contains("[C]"), ignored.getMessage());
            assertTrue(ignored.getMessage().contains("[CN]"), ignored.getMessage());

            Map<String, Object> plainRow = new LinkedHashMap<>();
            plainRow.put("id", 1);
            Map<String, Object> plainExpect = new LinkedHashMap<>();
            plainExpect.put("sample", Arrays.asList(plainRow));
            assertTrue(DataSetVerifier.verifyFromMap(jdbcTemplate, plainExpect).isEmpty());
        } finally {
            dataSource.destroy();
        }
    }

    @Test
    void rejectsUnsafeWhereColumnNames() {
        Map<String, Object> expectedRow = new LinkedHashMap<>();
        expectedRow.put("id;drop[C]", 1);
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("sample", Arrays.asList(expectedRow));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> DataSetVerifier.verifyFromMap(new JdbcTemplate(), expected));
        assertTrue(error.getMessage().contains("column name"), error.getMessage());
    }

    @Test
    void matchesYamlIntegerToDecimalScale() {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:verifier_decimal_scale;MODE=MySQL;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1", "sa", "", true);
        try {
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            jdbcTemplate.execute("CREATE TABLE money_sample(id INT, amount DECIMAL(10,2))");
            jdbcTemplate.update("INSERT INTO money_sample(id, amount) VALUES (1, 100.00)");
            Object stored = jdbcTemplate.queryForObject(
                    "SELECT amount FROM money_sample", Object.class);
            assertTrue(stored instanceof BigDecimal, String.valueOf(stored));
            assertEquals("100.00", ((BigDecimal) stored).toPlainString());

            List<String> failures = DataSetVerifier.verify(jdbcTemplate,
                    "com/just/test/verifier/database/decimal-scale");

            assertTrue(failures.isEmpty(), failures.toString());
        } finally {
            dataSource.destroy();
        }
    }

    @Test
    void rejectsDecimalThatDiffersAfterScaleNormalization() {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:verifier_decimal_miss;MODE=MySQL;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1", "sa", "", true);
        try {
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            jdbcTemplate.execute("CREATE TABLE money_sample(id INT, amount DECIMAL(10,2))");
            jdbcTemplate.update("INSERT INTO money_sample(id, amount) VALUES (1, 100.01)");

            List<String> failures = DataSetVerifier.verify(jdbcTemplate,
                    "com/just/test/verifier/database/decimal-scale");

            assertTrue(failures.stream().anyMatch(failure ->
                    failure.contains("money_sample")
                            && failure.contains("amount")
                            && failure.contains("<100>")
                            && failure.contains("<100.01>")), failures.toString());
        } finally {
            dataSource.destroy();
        }
    }

    private static void assertUnknownExpect(String casePath, String field, String flag) {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> DataSetVerifier.verify(new JdbcTemplate(), casePath));
        assertUnknownFlag(error, field, flag, casePath + "/expect.yaml", EXPECT_FLAGS);
    }

    private static void assertUnknownFlag(IllegalArgumentException error, String field, String flag,
                                          String casePath, String legalFlags) {
        String message = error.getMessage();
        assertTrue(message.contains("field '" + field + "'"), message);
        assertTrue(message.contains("[" + flag + "]"), message);
        assertTrue(message.contains(casePath), message);
        assertTrue(message.contains("case-sensitive"), message);
        assertTrue(message.contains("Legal flags: " + legalFlags), message);
    }
}
