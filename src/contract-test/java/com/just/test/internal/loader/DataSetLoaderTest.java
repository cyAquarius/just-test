package com.just.test.internal.loader;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DataSetLoaderTest {

    @Test
    void limitsImplicitBooleansAndIntegersToUnambiguousForms() {
        Map<String, Object> data = DataSetLoader.parseYamlByPath(
                "com/just/test/internal/loader/implicit-scalars", "request.yaml");
        assertEquals("10:30", data.get("time"));
        assertEquals("0123", data.get("code"));
        assertEquals("no", data.get("NO"));
        assertEquals("ON", data.get("on"));
        assertEquals(true, data.get("active"));
        assertEquals(false, data.get("valid"));
        assertEquals(-12345, data.get("decimal"));
        assertEquals("123", data.get("quotedInt"));
        assertEquals("true", data.get("quotedBoolean"));
    }

    @Test
    void appliesPrepareOnlyFlagsWithoutTreatingThemAsColumnNames() {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:loader_flags;MODE=MySQL;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1", "sa", "", true);
        try {
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            jdbcTemplate.execute("CREATE TABLE loader_sample("
                    + "id INT, ignored VARCHAR(20), created_at TIMESTAMP)");

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", 1);
            row.put("ignored[N]", "must-not-be-inserted");
            row.put("created_at[F]", "CURRENT_TIMESTAMP");
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("loader_sample", Arrays.asList(row));

            DataSetLoader.loadFromMap(jdbcTemplate, data, "test");

            Map<String, Object> actual = jdbcTemplate.queryForMap("SELECT * FROM loader_sample");
            assertEquals(1, actual.get("ID"));
            assertNull(actual.get("IGNORED"));
            assertNotNull(actual.get("CREATED_AT"));
        } finally {
            dataSource.destroy();
        }
    }

    @Test
    void parseYamlByPathNormalizesFlowSequenceFlagKeys() {
        Map<String, Object> yaml = DataSetLoader.parseYamlByPath(
                "com/just/test/internal/loader/flow-keys", "prepare.yaml");
        assertNotNull(yaml);
        @SuppressWarnings("unchecked")
        Map<String, Object> row = ((List<Map<String, Object>>) yaml.get("loader_flow")).get(0);
        assertTrue(row.containsKey("[N]"));
        assertEquals("ok", row.get("name"));
    }

    @Test
    void parseYamlByPathLoadsYmlWhenYamlIsAbsent() {
        Map<String, Object> yaml = DataSetLoader.parseYamlByPath(
                "com/just/test/internal/loader/suffixresolve/yml-only", "prepare.yaml");
        assertNotNull(yaml);
        @SuppressWarnings("unchecked")
        Map<String, Object> row = ((List<Map<String, Object>>) yaml.get("loader_suffix")).get(0);
        assertEquals("from-yml", row.get("name"));
    }

    @Test
    void parseYamlByPathFailsWhenYamlAndYmlBothExist() {
        IllegalStateException error = assertThrows(IllegalStateException.class, () ->
                DataSetLoader.parseYamlByPath(
                        "com/just/test/internal/loader/suffixresolve/both", "prepare.yaml"));
        assertTrue(error.getMessage().contains("same case stage"), error.getMessage());
        assertTrue(error.getMessage().contains("prepare.yaml"), error.getMessage());
        assertTrue(error.getMessage().contains("prepare.yml"), error.getMessage());
    }

    @Test
    void parseYamlByPathReturnsNullWhenStageFileIsMissing() {
        assertNull(DataSetLoader.parseYamlByPath(
                "com/just/test/internal/loader/suffixresolve/missing", "prepare.yaml"));
    }

    @Test
    void rejectsDuplicateKeysOnTheSharedParsePath() {
        String casePath = "com/just/test/internal/loader/duplicate-keys";
        for (String fileName : Arrays.asList("prepare.yaml", "expect.yaml", "response.yaml")) {
            RuntimeException error = assertThrows(RuntimeException.class,
                    () -> DataSetLoader.parseYamlRaw(casePath, fileName));
            String message = error.getMessage();
            assertTrue(message.toLowerCase().contains("duplicate"), message);
            assertTrue(message.contains("name"), message);
            assertTrue(message.contains(casePath + "/" + fileName), message);
            assertNotNull(error.getCause());

            RuntimeException asMap = assertThrows(RuntimeException.class,
                    () -> DataSetLoader.parseYamlByPath(casePath, fileName));
            assertTrue(asMap.getMessage().toLowerCase().contains("duplicate"), asMap.getMessage());
            assertTrue(asMap.getMessage().contains(casePath + "/" + fileName), asMap.getMessage());
            assertNotNull(asMap.getCause());
        }
    }

    @Test
    void rejectsYamlKeysThatCollideAfterNormalization() {
        Map<Object, Object> raw = new LinkedHashMap<Object, Object>();
        raw.put(Integer.valueOf(1), "int-key");
        raw.put("1", "string-key");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> DataSetLoader.normalizeYamlKeys(raw));

        assertTrue(error.getMessage().toLowerCase().contains("duplicate"), error.getMessage());
        assertTrue(error.getMessage().contains("'1'"), error.getMessage());

        RuntimeException parsed = assertThrows(RuntimeException.class, () -> DataSetLoader.parseYamlRaw(
                "com/just/test/internal/loader/normalized-duplicate-key", "expect.yaml"));
        assertTrue(parsed.getMessage().toLowerCase().contains("duplicate"), parsed.getMessage());
        assertTrue(parsed.getMessage().contains("normalized-duplicate-key/expect.yaml"), parsed.getMessage());
    }

    @Test
    void rejectsCircularAliasesAndKeepsSharedOnes() {
        Map<String, Object> node = new LinkedHashMap<String, Object>();
        node.put("self", node);
        IllegalArgumentException mapCycle = assertThrows(IllegalArgumentException.class,
                () -> DataSetLoader.normalizeYamlKeys(node));
        assertTrue(mapCycle.getMessage().contains("Circular YAML alias"), mapCycle.getMessage());

        List<Object> items = new ArrayList<Object>();
        items.add(items);
        IllegalArgumentException listCycle = assertThrows(IllegalArgumentException.class,
                () -> DataSetLoader.normalizeYamlKeys(items));
        assertTrue(listCycle.getMessage().contains("Circular YAML alias"), listCycle.getMessage());

        Map<String, Object> shared = new LinkedHashMap<String, Object>();
        shared.put("a", Integer.valueOf(1));
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("left", shared);
        root.put("right", shared);
        assertNotNull(DataSetLoader.normalizeYamlKeys(root));

        for (String casePath : Arrays.asList(
                "com/just/test/internal/loader/yaml-cycle-map",
                "com/just/test/internal/loader/yaml-cycle-list")) {
            RuntimeException parsed = assertThrows(RuntimeException.class,
                    () -> DataSetLoader.parseYamlRaw(casePath, "request.yaml"));
            assertTrue(parsed.getMessage().contains("Circular YAML alias"), parsed.getMessage());
            assertTrue(parsed.getMessage().contains(casePath + "/request.yaml"), parsed.getMessage());
        }

        Map<String, Object> aliased = DataSetLoader.parseYamlByPath(
                "com/just/test/internal/loader/yaml-shared-alias", "request.yaml");
        assertEquals(aliased.get("left"), aliased.get("right"));
        assertEquals(aliased.get("shared"), aliased.get("left"));
    }

    @Test
    void rejectsUnsafeColumnNames() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id;drop", 1);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("loader_sample", Arrays.asList(row));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> DataSetLoader.loadFromMap(new JdbcTemplate(), data, "test"));
        assertTrue(error.getMessage().contains("column name"), error.getMessage());
    }

    @Test
    void rejectsUnknownPrepareFlagsBeforeInsert() {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource(
                "jdbc:h2:mem:loader_unknown_flags;MODE=MySQL;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1", "sa", "", true);
        try {
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            jdbcTemplate.execute("CREATE TABLE loader_sample(id INT, created_at TIMESTAMP)");

            assertUnknownPrepare(jdbcTemplate, "com/just/test/internal/loader/flag-cn", "id", "cn");
            assertUnknownPrepare(jdbcTemplate, "com/just/test/internal/loader/flag-cc", "id", "CC");
            assertUnknownPrepare(jdbcTemplate, "com/just/test/internal/loader/flag-f", "created_at", "f");
            Number inserted = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM loader_sample", Number.class);
            assertEquals(0, inserted.intValue());
        } finally {
            dataSource.destroy();
        }
    }

    @Test
    void keepsBareTimestampsAsStrings() {
        Object scalar = DataSetLoader.parseYamlRaw(
                "com/just/test/internal/loader/timestamp-scalar", "response.yaml");
        assertEquals("2026-11-13 10:00:00", scalar);
        assertEquals(String.class, scalar.getClass());

        Map<String, Object> yaml = DataSetLoader.parseYamlByPath(
                "com/just/test/internal/loader/timestamp-types", "response.yaml");
        assertNotNull(yaml);
        assertTimestampString(yaml, "plain", "2026-11-13 10:00:00");
        assertTimestampString(yaml, "date", "2026-11-13");
        assertTimestampString(yaml, "iso", "2026-11-13T10:00:00");
        assertTimestampString(yaml, "quoted", "2026-11-13 10:00:00");
        assertEquals(Integer.valueOf(100), yaml.get("number"));
        assertEquals(Boolean.TRUE, yaml.get("flag"));
    }

    private static void assertTimestampString(Map<String, Object> yaml, String key, String expected) {
        Object value = yaml.get(key);
        assertEquals(expected, value);
        assertEquals(String.class, value.getClass(), key);
    }

    private static void assertUnknownPrepare(JdbcTemplate jdbcTemplate, String casePath,
                                             String field, String flag) {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> DataSetLoader.load(jdbcTemplate, casePath));
        String message = error.getMessage();
        assertTrue(message.contains("field '" + field + "'"), message);
        assertTrue(message.contains("[" + flag + "]"), message);
        assertTrue(message.contains(casePath + "/prepare.yaml"), message);
        assertTrue(message.contains("case-sensitive"), message);
        assertTrue(message.contains("Legal flags: N, F"), message);
    }
}
