package com.just.test.internal.loader;

import com.just.test.internal.matcher.BuiltInMatchers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.representer.Representer;
import org.yaml.snakeyaml.resolver.Resolver;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.regex.Pattern;

/**
 * YAML 数据集加载器（ACTS 2.0 风格）。
 *
 * <p>从 classpath 上的 case 目录加载 YAML（{@code casePath/prepare.yaml} 等），
 * 解析 prepare 块并将数据 INSERT 到 H2。阶段文件先找 {@code .yaml}，再找 {@code .yml}；
 * 同一阶段两种后缀都存在时立即失败。</p>
 */
public class DataSetLoader {

    private static final Logger log = LoggerFactory.getLogger(DataSetLoader.class);
    private static final Pattern SAFE_SQL_IDENTIFIER = Pattern.compile("^[a-zA-Z0-9_]+$");
    private static final String ALL_TABLES_SQL =
            "SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES "
                    + "WHERE TABLE_SCHEMA = CURRENT_SCHEMA() AND TABLE_TYPE = 'BASE TABLE'";

    /**
     * 校验表名只包含安全字符（字母、数字、下划线）。
     */
    public static void validateTableName(String tableName) {
        validateSqlIdentifier(tableName, "table name");
    }

    /**
     * 校验列名只包含安全字符（字母、数字、下划线）。
     */
    public static void validateColumnName(String columnName) {
        validateSqlIdentifier(columnName, "column name");
    }

    private static void validateSqlIdentifier(String name, String kind) {
        if (name == null || !SAFE_SQL_IDENTIFIER.matcher(name).matches()) {
            throw new IllegalArgumentException(
                    "[JustTest] Invalid " + kind + ": " + name + " — only [a-zA-Z0-9_] allowed");
        }
    }

    /**
     * 从 casePath 加载 prepare.yaml 或 prepare.yml 并灌入数据库。
     *
     * @param jdbcTemplate H2 JdbcTemplate
     * @param casePath     classpath 相对路径（如 "com/example/.../deductBalance"）
     */
    public static void load(JdbcTemplate jdbcTemplate, String casePath) {
        if (casePath == null || casePath.isEmpty()) {
            return;
        }
        Map<String, Object> yamlData = parseYamlByPath(casePath, "prepare.yaml");
        if (yamlData == null) {
            return;
        }
        loadFromMap(jdbcTemplate, yamlData, stageLocation(casePath, "prepare.yaml"));
    }

    /**
     * 清空当前 Schema 的全部业务表。
     *
     * <p>不是 case 主路径：每个 case 使用独立内存库，框架不靠 TRUNCATE 做隔离。
     * 仅契约测试或需要在同一连接上重置表数据时调用。</p>
     *
     * <p>不能以 H2 的行数估算决定是否清理：它是性能统计，不是隔离正确性信号。</p>
     */
    public static void cleanTables(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.execute((ConnectionCallback<Void>) connection -> {
            List<String> tables = new ArrayList<>();
            try (Statement query = connection.createStatement();
                 ResultSet resultSet = query.executeQuery(ALL_TABLES_SQL)) {
                while (resultSet.next()) {
                    String table = resultSet.getString(1);
                    tables.add(table);
                }
            }
            try (Statement cleanup = connection.createStatement()) {
                cleanup.execute("SET REFERENTIAL_INTEGRITY FALSE");
                try {
                    for (String table : tables) {
                        // H2 的 TRUNCATE 会自动恢复该 identity 列在 DDL 中声明的初始值。
                        cleanup.addBatch("TRUNCATE TABLE " + quoteIdentifier(table));
                    }
                    cleanup.executeBatch();
                } finally {
                    cleanup.execute("SET REFERENTIAL_INTEGRITY TRUE");
                }
            }
            log.debug("[JustTest] Truncated {} tables in one batch", tables.size());
            return null;
        });
    }

    /**
     * 从已解析的 YAML Map 加载数据到数据库。
     */
    static void loadFromMap(JdbcTemplate jdbcTemplate, Map<String, Object> yamlData, String source) {
        if (yamlData == null || yamlData.isEmpty()) {
            log.debug("[JustTest] No prepare data from: {}", source);
            return;
        }
        Map<String, List<Map<String, Object>>> tables = requireTableRows(yamlData, source);
        BuiltInMatchers.requireKnownFlags(yamlData, BuiltInMatchers.FlagStage.PREPARE, source);

        for (Map.Entry<String, List<Map<String, Object>>> entry : tables.entrySet()) {
            String tableName = entry.getKey();
            validateTableName(tableName);
            List<Map<String, Object>> rows = entry.getValue();
            if (rows.isEmpty()) {
                continue;
            }
            insertRows(jdbcTemplate, tableName, rows);
        }
    }

    @SuppressWarnings("unchecked")
    public static Map<String, List<Map<String, Object>>> requireTableRows(Map<String, Object> data, String source) {
        for (Map.Entry<String, Object> entry : data.entrySet()) {
            String location = source + ", table '" + entry.getKey() + "'";
            Object value = entry.getValue();
            if (!(value instanceof List)) {
                throw new IllegalArgumentException(
                        "[JustTest] Expected a list in " + location + ", got " + yamlType(value));
            }
            int index = 0;
            for (Object row : (List<?>) value) {
                if (!(row instanceof Map)) {
                    throw new IllegalArgumentException("[JustTest] Expected a mapping in " + location
                            + ", row[" + index + "], got " + yamlType(row));
                }
                index++;
            }
        }
        return (Map<String, List<Map<String, Object>>>) (Map<?, ?>) data;
    }

    private static String yamlType(Object value) {
        return value == null ? "null" : value.getClass().getSimpleName();
    }

    public static void requireStageResource(String casePath) {
        for (String stage : new String[]{"request", "prepare", "expect", "response", "expect_exception"}) {
            if (resourceExists(casePath + "/" + stage + ".yaml")
                    || resourceExists(casePath + "/" + stage + ".yml")) {
                return;
            }
        }
        throw new IllegalStateException("[JustTest] No loadable stage files for case: " + casePath);
    }

    /**
     * 从 casePath 加载指定阶段文件。
     *
     * <p>传入逻辑名（如 {@code prepare.yaml}）。先找同名 {@code .yaml}，再找 {@code .yml}。
     * 都不存在返回 null。两种后缀同时存在时失败，不静默选择其中一个。</p>
     *
     * @param casePath classpath 相对路径（如 "com/example/.../deductBalance"）
     * @param fileName 阶段文件名（如 prepare.yaml、expect.yaml）
     * @return YAML 数据 Map，文件不存在返回 null
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseYamlByPath(String casePath, String fileName) {
        String resourcePath = resolveStageResource(casePath, fileName);
        Object raw = readResolvedYaml(casePath, fileName, resourcePath);
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof Map)) {
            throw new IllegalArgumentException(
                    "[JustTest] YAML must be a mapping: " + resourcePath);
        }
        return (Map<String, Object>) raw;
    }

    /**
     * 解析阶段文件，返回原始对象（可能是 Map 或 List）。
     * 用于 response.yaml 等可能为顶层 List 的场景。后缀规则与 {@link #parseYamlByPath} 相同。
     *
     * @param casePath classpath 相对路径
     * @param fileName 阶段文件名
     * @return YAML 原始对象，文件不存在返回 null
     */
    public static Object parseYamlRaw(String casePath, String fileName) {
        return readResolvedYaml(casePath, fileName, resolveStageResource(casePath, fileName));
    }

    /**
     * 定位 case 阶段文件。
     *
     * @param casePath classpath 相对路径
     * @param fileName 阶段文件名；以 {@code .yaml} 或 {@code .yml} 结尾时两种后缀都探测
     * @return 实际存在的 classpath 路径；都不存在返回 null
     */
    public static String resolveStageResource(String casePath, String fileName) {
        String stem = stageStem(fileName);
        if (stem == null) {
            String exact = casePath + "/" + fileName;
            return resourceExists(exact) ? exact : null;
        }
        String yamlPath = casePath + "/" + stem + ".yaml";
        String ymlPath = casePath + "/" + stem + ".yml";
        boolean yamlExists = resourceExists(yamlPath);
        boolean ymlExists = resourceExists(ymlPath);
        if (yamlExists && ymlExists) {
            throw new IllegalStateException(
                    "[JustTest] Both .yaml and .yml exist for the same case stage: "
                            + yamlPath + " and " + ymlPath);
        }
        if (yamlExists) {
            return yamlPath;
        }
        if (ymlExists) {
            return ymlPath;
        }
        return null;
    }

    /**
     * case 阶段文件的 classpath 路径。文件不存在时返回逻辑路径，供错误信息使用。
     */
    public static String stageLocation(String casePath, String fileName) {
        if (casePath == null || casePath.isEmpty()) {
            return fileName;
        }
        String resolved = resolveStageResource(casePath, fileName);
        if (resolved != null) {
            return resolved;
        }
        return casePath + "/" + fileName;
    }

    private static Object readResolvedYaml(String casePath, String fileName, String resourcePath) {
        if (resourcePath == null) {
            log.debug("[JustTest] YAML file not found: {}", casePath + "/" + fileName);
            return null;
        }
        try (InputStream is = Thread.currentThread().getContextClassLoader().getResourceAsStream(resourcePath)) {
            if (is == null) {
                log.debug("[JustTest] YAML file not found: {}", resourcePath);
                return null;
            }
            // 显式传入同一份 LoaderOptions。Yaml(BaseConstructor) 会另造一份默认配置，
            // 把 allowDuplicateKeys 设回 true。构造后再写一次 false，兼容 SnakeYAML 1.33 与 2.4。
            // StringTimestampResolver 不注册 timestamp，裸时间戳保持字符串。
            LoaderOptions options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            SafeConstructor constructor = new SafeConstructor(options);
            DumperOptions dumperOptions = new DumperOptions();
            Yaml yaml = new Yaml(constructor, new Representer(dumperOptions), dumperOptions, options,
                    new StringTimestampResolver());
            constructor.setAllowDuplicateKeys(false);
            Object raw = yaml.load(new InputStreamReader(is, StandardCharsets.UTF_8));
            return normalizeYamlKeys(raw);
        } catch (Exception e) {
            throw new RuntimeException("[JustTest] Failed to parse YAML: " + resourcePath + ": " + e.getMessage(), e);
        }
    }

    private static String stageStem(String fileName) {
        if (fileName.endsWith(".yaml")) {
            return fileName.substring(0, fileName.length() - ".yaml".length());
        }
        if (fileName.endsWith(".yml")) {
            return fileName.substring(0, fileName.length() - ".yml".length());
        }
        return null;
    }

    private static boolean resourceExists(String resourcePath) {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        return loader.getResource(resourcePath) != null;
    }

    /**
     * 递归规范化 YAML 解析结果中的 Map key。
     *
     * <p>SnakeYAML 会把 {@code [A]:} 解析为 flow sequence（key 类型为 {@code List}），
     * 需要还原为字符串 {@code "[A]"}，以匹配 JustTest Flag 体系。</p>
     */
    static Object normalizeYamlKeys(Object obj) {
        return normalizeYamlKeys(obj, Collections.<Object>newSetFromMap(new IdentityHashMap<Object, Boolean>()));
    }

    /**
     * 文件存在且内容是 YAML 的 null 文档（{@code null}、{@code ~}、{@code Null}）。
     * 空文件和只含注释的文件不是显式 null。
     */
    public static boolean isExplicitNullDocument(String resourcePath) {
        String text = readResourceText(resourcePath);
        String body = stripYamlComments(text).trim();
        if (body.startsWith("---")) {
            body = body.substring(3).trim();
        }
        if (body.endsWith("...")) {
            body = body.substring(0, body.length() - 3).trim();
        }
        return "~".equals(body) || "null".equalsIgnoreCase(body);
    }

    @SuppressWarnings("unchecked")
    private static Object normalizeYamlKeys(Object obj, Set<Object> path) {
        if (obj instanceof Map) {
            if (!path.add(obj)) {
                throw new IllegalArgumentException("[JustTest] Circular YAML alias");
            }
            try {
                Map<Object, Object> raw = (Map<Object, Object>) obj;
                Map<String, Object> result = new LinkedHashMap<>();
                for (Map.Entry<Object, Object> entry : raw.entrySet()) {
                    String key = toStringKey(entry.getKey());
                    if (result.containsKey(key)) {
                        throw new IllegalArgumentException(
                                "[JustTest] Duplicate YAML key after normalization: '" + key + "'");
                    }
                    result.put(key, normalizeYamlKeys(entry.getValue(), path));
                }
                return result;
            } finally {
                path.remove(obj);
            }
        }
        if (obj instanceof List) {
            if (!path.add(obj)) {
                throw new IllegalArgumentException("[JustTest] Circular YAML alias");
            }
            try {
                List<Object> raw = (List<Object>) obj;
                List<Object> result = new ArrayList<>(raw.size());
                for (Object item : raw) {
                    result.add(normalizeYamlKeys(item, path));
                }
                return result;
            } finally {
                path.remove(obj);
            }
        }
        return obj;
    }

    private static String readResourceText(String resourcePath) {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        InputStream input = loader.getResourceAsStream(resourcePath);
        if (input == null) {
            return "";
        }
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int read;
            while ((read = input.read(chunk)) >= 0) {
                buffer.write(chunk, 0, read);
            }
            return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
        } catch (java.io.IOException ex) {
            throw new IllegalArgumentException(
                    "[JustTest] Failed to read YAML: " + resourcePath, ex);
        } finally {
            try {
                input.close();
            } catch (java.io.IOException ignored) {
                // 读取已经完成，关闭失败不影响这次分类。
            }
        }
    }

    static String stripYamlComments(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(text.length());
        boolean quoted = false;
        char quote = 0;
        for (int index = 0; index < text.length(); index++) {
            char current = text.charAt(index);
            if (quoted) {
                out.append(current);
                if (current == quote && text.charAt(index - 1) != '\\') {
                    quoted = false;
                }
                continue;
            }
            if (current == '"' || current == '\'') {
                quoted = true;
                quote = current;
                out.append(current);
                continue;
            }
            if (current == '#') {
                while (index < text.length() && text.charAt(index) != '\n') {
                    index++;
                }
                if (index < text.length()) {
                    out.append('\n');
                }
                continue;
            }
            out.append(current);
        }
        return out.toString();
    }

    /**
     * 将 SnakeYAML 解析出的 key 转为 String。
     * <ul>
     *   <li>{@code List["A"]} → {@code "[A]"}</li>
     *   <li>{@code List["C", "id"]} → {@code "[C,id]"}</li>
     *   <li>其他类型 → {@code toString()}</li>
     * </ul>
     */
    private static String toStringKey(Object key) {
        if (key instanceof String) {
            return (String) key;
        }
        if (key instanceof List) {
            List<?> list = (List<?>) key;
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) sb.append(",");
                sb.append(list.get(i));
            }
            sb.append("]");
            return sb.toString();
        }
        return String.valueOf(key);
    }

    public static String quoteIdentifier(String name) {
        if (name == null || !SAFE_SQL_IDENTIFIER.matcher(name).matches()) {
            throw new IllegalArgumentException("[JustTest] Invalid SQL identifier: " + name);
        }
        return "\"" + name + "\"";
    }

    private static void insertRows(JdbcTemplate jdbcTemplate, String tableName, List<Map<String, Object>> rows) {
        int insertedCount = 0;
        for (Map<String, Object> row : rows) {
            if (row.isEmpty()) {
                continue;
            }
            StringJoiner columns = new StringJoiner(", ");
            StringJoiner placeholders = new StringJoiner(", ");
            List<Object> values = new ArrayList<>();

            for (Map.Entry<String, Object> col : row.entrySet()) {
                String rawKey = col.getKey();
                String flag = BuiltInMatchers.extractFlag(rawKey);
                String fieldName = BuiltInMatchers.extractFieldName(rawKey);

                // N flag — prepare 阶段跳过该列
                if (BuiltInMatchers.FLAG_N.equals(flag)) {
                    continue;
                }

                validateColumnName(fieldName);
                columns.add(quoteIdentifier(fieldName));

                // F flag — DB 函数，直接拼入 SQL（如 NOW()）
                if (BuiltInMatchers.FLAG_F.equals(flag)) {
                    placeholders.add(col.getValue() == null ? "NULL" : col.getValue().toString());
                } else {
                    placeholders.add("?");
                    values.add(col.getValue());
                }
            }

            if (columns.length() == 0) {
                continue;
            }

            String sql = String.format("INSERT INTO %s (%s) VALUES (%s)",
                    quoteIdentifier(tableName), columns, placeholders);

            try {
                jdbcTemplate.update(sql, values.toArray());
                insertedCount++;
            } catch (Exception e) {
                throw new RuntimeException(
                        String.format("[JustTest] Failed to insert into %s: %s", tableName, e.getMessage()), e);
            }
        }
        log.debug("[JustTest] Inserted {} rows into {}", insertedCount, tableName);
    }

    /**
     * 不注册 {@link Tag#TIMESTAMP}。其余隐式规则使用三参数 {@code addImplicitResolver}，
     * Boot 2 消费方的 SnakeYAML 1.30 与 Boot 3 的 2.4 都有这个重载。
     * {@code 2026-11-13 10:00:00} 因此保持字符串。需要日期匹配时用 [D] / [R]。
     */
    private static final class StringTimestampResolver extends Resolver {
        @Override
        protected void addImplicitResolvers() {
            addImplicitResolver(Tag.BOOL, Pattern.compile("true|false", Pattern.CASE_INSENSITIVE), "tTfF");
            addImplicitResolver(Tag.INT, Pattern.compile("[-+]?(0|[1-9][0-9_]*)"), "-+0123456789");
            addImplicitResolver(Tag.FLOAT, FLOAT, "-+0123456789.");
            addImplicitResolver(Tag.MERGE, MERGE, "<");
            addImplicitResolver(Tag.NULL, NULL, "~nN\0");
            addImplicitResolver(Tag.NULL, EMPTY, null);
            addImplicitResolver(Tag.YAML, YAML, "!&*");
        }
    }
}
