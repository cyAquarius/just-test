package com.just.test.internal.verifier;

import com.just.test.internal.loader.DataSetLoader;
import com.just.test.internal.matcher.BuiltInMatchers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 数据集验证器（ACTS 2.0 风格）。从测试类同包加载 expect.yaml，与数据库实际数据比对。
 *
 * <h3>字段角色由 bracket flag 决定</h3>
 * <ul>
 *   <li>{@code [C]} — WHERE 定位条件</li>
 *   <li>{@code [N]} — 跳过验证</li>
 *   <li>{@code [CN]} — 定位后断言行不存在</li>
 *   <li>{@code [R]} — 正则匹配</li>
 *   <li>{@code [A]} — 非空断言</li>
 *   <li>{@code [D]} / {@code [D60]} — 实际时间距当前时刻 N 秒内（YAML 期望值不比较）</li>
 *   <li>{@code [J]} — JSON 结构比较</li>
 *   <li>无 flag — 精确断言（Y）</li>
 * </ul>
 *
 * <p>{@code [C]} 必须唯一命中一行。命中多行时失败，并提示收紧 {@code [C]}，
 * 不会只校验第一行，也不会补 {@code ORDER BY}。</p>
 */
public class DataSetVerifier {

    private static final Logger log = LoggerFactory.getLogger(DataSetVerifier.class);

    /**
     * 从 casePath 加载 expect.yaml 并校验数据库状态。
     *
     * @param jdbcTemplate H2 JdbcTemplate
     * @param casePath     classpath 相对路径（如 "com/example/.../deductBalance"）
     * @return 验证失败的详细信息列表，空列表表示全部通过
     */
    public static List<String> verify(JdbcTemplate jdbcTemplate, String casePath) {
        Map<String, Object> yamlData = DataSetLoader.parseYamlByPath(casePath, "expect.yaml");
        return verifyFromMap(jdbcTemplate, yamlData, DataSetLoader.stageLocation(casePath, "expect.yaml"));
    }

    /**
     * 从已解析的 YAML Map 校验数据库状态。
     */
    static List<String> verifyFromMap(JdbcTemplate jdbcTemplate, Map<String, Object> yamlData) {
        return verifyFromMap(jdbcTemplate, yamlData, null);
    }

    /**
     * 从已解析的 YAML Map 校验数据库状态。
     *
     * @param caseLocation case 路径，写入未知 flag 的错误信息；没有路径时传 null
     */
    static List<String> verifyFromMap(JdbcTemplate jdbcTemplate, Map<String, Object> yamlData, String caseLocation) {
        List<String> failures = new ArrayList<>();

        if (yamlData == null || yamlData.isEmpty()) {
            return failures;
        }

        Map<String, List<Map<String, Object>>> tables = DataSetLoader.requireTableRows(yamlData, caseLocation);
        BuiltInMatchers.requireKnownFlags(yamlData, BuiltInMatchers.FlagStage.EXPECT, caseLocation);
        for (Map.Entry<String, List<Map<String, Object>>> entry : tables.entrySet()) {
            String tableName = entry.getKey();
            DataSetLoader.validateTableName(tableName);
            verifyTable(jdbcTemplate, tableName, entry.getValue(), failures);
        }

        return failures;
    }

    private static void verifyTable(JdbcTemplate jdbcTemplate, String tableName,
                                    List<Map<String, Object>> expectedRows, List<String> failures) {
        for (int i = 0; i < expectedRows.size(); i++) {
            Map<String, Object> expectedRow = expectedRows.get(i);
            if (expectedRow.isEmpty()) {
                throw new IllegalArgumentException(String.format(
                        "[JustTest] [%s] row[%d] is empty. Use [CN] to assert that no row exists.",
                        tableName, i));
            }
            verifyRow(jdbcTemplate, tableName, expectedRow, i, failures);
        }
    }

    private static void verifyRow(JdbcTemplate jdbcTemplate, String tableName,
                                  Map<String, Object> rawRow, int rowIndex, List<String> failures) {
        List<ParsedField> fields = parseFields(rawRow);
        if (!hasRowTargetOrAssertion(fields)) {
            throw new IllegalArgumentException(String.format(
                    "[JustTest] [%s] row[%d] has no [C], [CN], or assertable field. "
                            + "Use [CN] to assert that no row exists.",
                    tableName, rowIndex));
        }

        boolean assertNotExist = fields.stream()
                .anyMatch(f -> BuiltInMatchers.FLAG_CN.equals(f.flag));

        StringBuilder where = new StringBuilder();
        List<Object> params = new ArrayList<>();
        buildWhereClause(fields, where, params);

        List<Map<String, Object>> actualRows;
        if (where.length() == 0) {
            actualRows = jdbcTemplate.queryForList("SELECT * FROM " + DataSetLoader.quoteIdentifier(tableName));
        } else {
            actualRows = jdbcTemplate.queryForList(
                    "SELECT * FROM " + DataSetLoader.quoteIdentifier(tableName) + " WHERE " + where, params.toArray());
        }

        // CN — 断言行不存在
        if (assertNotExist) {
            if (!actualRows.isEmpty()) {
                failures.add(String.format("[%s] row[%d]: expected row NOT to exist but found %d row(s)",
                        tableName, rowIndex, actualRows.size()));
            }
            return;
        }

        // 断言行存在
        if (actualRows.isEmpty()) {
            failures.add(String.format("[%s] row[%d]: no matching row found in database", tableName, rowIndex));
            dumpTable(jdbcTemplate, tableName, failures);
            return;
        }

        boolean conditioned = fields.stream()
                .anyMatch(f -> BuiltInMatchers.FLAG_C.equals(f.flag));
        if (actualRows.size() > 1) {
            failures.add(String.format("[%s] row[%d]: %s matched %d rows; %s",
                    tableName, rowIndex, conditioned ? "[C]" : "WHERE", actualRows.size(),
                    conditioned ? "tighten [C] so it matches exactly one row" : "expected exactly one row"));
            return;
        }
        Map<String, Object> actualRow = actualRows.get(0);

        // 逐字段验证
        for (ParsedField field : fields) {
            String flag = field.flag;

            if (BuiltInMatchers.FLAG_C.equals(flag) || BuiltInMatchers.FLAG_CN.equals(flag)) {
                continue;
            }
            if (BuiltInMatchers.FLAG_N.equals(flag)) {
                continue;
            }

            if (!actualRow.containsKey(field.fieldName)) {
                failures.add(String.format("[%s] row[%d]: missing column %s", tableName, rowIndex, field.fieldName));
                continue;
            }
            Object actualValue = actualRow.get(field.fieldName);

            // A/R/D/J — 统一 matcher flag 分发
            String fieldPath = tableName + " row[" + rowIndex + "]." + field.fieldName;
            String matcherResult = BuiltInMatchers.assertMatcherFlag(flag, field.value, actualValue, fieldPath);
            if (matcherResult != null) {
                if (!matcherResult.isEmpty()) {
                    failures.add(matcherResult);
                }
                continue;
            }

            // Y（默认）— 精确匹配。BigDecimal 标度与 Timestamp 尾部 .0 走 ExactComparison。
            if (ExactComparison.decimalScalesMatch(field.value, actualValue)) {
                continue;
            }
            String expectedStr = field.value == null ? null : field.value.toString();
            String actualStr = actualValue == null ? null : ExactComparison.normalizeActual(actualValue);
            if (expectedStr == null && actualStr != null) {
                failures.add(String.format("[%s] row[%d].%s: expected null but got <%s>",
                        tableName, rowIndex, field.fieldName, actualStr));
            } else if (expectedStr != null && !expectedStr.equals(actualStr)) {
                failures.add(String.format("[%s] row[%d].%s: expected <%s> but got <%s>",
                        tableName, rowIndex, field.fieldName, expectedStr, actualStr));
            }
        }
    }

    private static boolean hasRowTargetOrAssertion(List<ParsedField> fields) {
        for (ParsedField field : fields) {
            if (BuiltInMatchers.FLAG_C.equals(field.flag) || BuiltInMatchers.FLAG_CN.equals(field.flag)) {
                return true;
            }
            if (!BuiltInMatchers.FLAG_N.equals(field.flag)) {
                return true;
            }
        }
        return false;
    }

    private static void buildWhereClause(List<ParsedField> fields, StringBuilder where, List<Object> params) {
        // 策略1：C / CN flag 字段
        for (ParsedField f : fields) {
            if (BuiltInMatchers.FLAG_C.equals(f.flag) || BuiltInMatchers.FLAG_CN.equals(f.flag)) {
                appendCondition(where, params, f.fieldName, f.value);
            }
        }
        if (where.length() > 0) {
            return;
        }

        // 兜底：所有无 flag 字段做 WHERE（建议显式使用 [C] flag）
        log.warn("[JustTest] No [C] flag found in expect row, falling back to all-field WHERE. " +
                "Consider adding [C] flag for explicit row targeting.");
        for (ParsedField f : fields) {
            if (f.flag == null) {
                appendCondition(where, params, f.fieldName, f.value);
            }
        }
    }

    private static void appendCondition(StringBuilder where, List<Object> params,
                                        String fieldName, Object value) {
        DataSetLoader.validateColumnName(fieldName);
        if (where.length() > 0) {
            where.append(" AND ");
        }
        if (value == null) {
            where.append(DataSetLoader.quoteIdentifier(fieldName)).append(" IS NULL");
        } else {
            where.append(DataSetLoader.quoteIdentifier(fieldName)).append(" = ?");
            params.add(value);
        }
    }

    private static List<ParsedField> parseFields(Map<String, Object> rawRow) {
        List<ParsedField> result = new ArrayList<>();
        for (Map.Entry<String, Object> entry : rawRow.entrySet()) {
            String rawKey = entry.getKey();
            String flag = BuiltInMatchers.extractFlag(rawKey);
            String fieldName = BuiltInMatchers.extractFieldName(rawKey);
            result.add(new ParsedField(fieldName, flag, entry.getValue()));
        }
        return result;
    }

    static class ParsedField {
        final String fieldName;
        final String flag;
        final Object value;

        ParsedField(String fieldName, String flag, Object value) {
            this.fieldName = fieldName;
            this.flag = flag;
            this.value = value;
        }
    }

    /**
     * 验证失败时 dump 表当前数据（最多 10 行），辅助排查。
     */
    private static void dumpTable(JdbcTemplate jdbcTemplate, String tableName, List<String> failures) {
        try {
            List<Map<String, Object>> allRows = jdbcTemplate.queryForList(
                    "SELECT * FROM " + DataSetLoader.quoteIdentifier(tableName) + " LIMIT 10");
            if (allRows.isEmpty()) {
                failures.add(String.format("  [snapshot] %s is EMPTY", tableName));
            } else {
                failures.add(String.format(
                        "  [snapshot] %s shows at most the first 10 rows (%d shown, not the total row count):",
                        tableName, allRows.size()));
                for (int i = 0; i < allRows.size(); i++) {
                    failures.add(String.format("    row[%d]: %s", i, allRows.get(i)));
                }
            }
        } catch (Exception e) {
            log.debug("[JustTest] Failed to dump table {}: {}", tableName, e.getMessage());
        }
    }
}
