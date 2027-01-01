package com.just.test.internal.matcher;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONFactory;
import com.alibaba.fastjson2.JSONWriter;
import com.alibaba.fastjson2.writer.FieldWriter;
import com.alibaba.fastjson2.writer.ObjectWriter;
import com.just.test.internal.verifier.ExactComparison;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.sql.Clob;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * ACTS 2.0 风格 Flag 体系。通过字段名后缀 bracket flag 控制字段角色。
 *
 * <h3>Flag 列表</h3>
 * <table>
 *   <tr><th>Flag</th><th>含义</th><th>阶段</th><th>示例</th></tr>
 *   <tr><td>C</td><td>Condition — WHERE 定位条件</td><td>expect/clean</td><td>{@code id[C]: 1}</td></tr>
 *   <tr><td>Y</td><td>Yes — 精确断言（默认，无需显式标记）</td><td>expect</td><td>{@code balance: "0.00"}</td></tr>
 *   <tr><td>N</td><td>No — 跳过验证</td><td>expect/prepare</td><td>{@code add_time[N]:}</td></tr>
 *   <tr><td>CN</td><td>Condition + Not exist — 定位后断言行不存在</td><td>expect</td><td>{@code id[CN]: 1}</td></tr>
 *   <tr><td>R</td><td>Regex — 正则匹配</td><td>expect</td><td>{@code name[R]: "张.*"}</td></tr>
 *   <tr><td>A</td><td>Available — 非空断言</td><td>expect</td><td>{@code create_by[A]:}</td></tr>
 *   <tr><td>D</td><td>Date — 相对当前时刻的新鲜度（秒），YAML 期望值不比较</td><td>expect</td><td>{@code gmt_create[D60]:} 距现在 60 秒内</td></tr>
 *   <tr><td>J</td><td>JSON — JSON 结构比较；数值按 BigDecimal 归一后比较</td><td>expect</td><td>{@code ext_info[J]: '{"k":"v"}'}</td></tr>
 *   <tr><td>F</td><td>Function — DB 函数（prepare 阶段插入）</td><td>prepare</td><td>{@code gmt_create[F]: "NOW()"}</td></tr>
 * </table>
 *
 * <p>Flag 区分大小写。未知 flag、大小写错误（如 {@code [cn]}）或用在不适用阶段的 flag
 * 在解析时失败。错误信息包含字段名、case 路径和该阶段的合法 flag，不会降级为精确匹配。</p>
 */
public final class BuiltInMatchers {

    /** Condition — WHERE 定位条件 */
    public static final String FLAG_C = "C";
    /** No — 跳过 */
    public static final String FLAG_N = "N";
    /** Condition + Not exist */
    public static final String FLAG_CN = "CN";
    /** Regex — 正则匹配 */
    public static final String FLAG_R = "R";
    /** Available — 非空断言 */
    public static final String FLAG_A = "A";
    /** Date — 相对当前时刻的新鲜度（秒）；YAML 期望值不参与比较 */
    public static final String FLAG_D = "D";
    /** JSON — JSON 结构比较 */
    public static final String FLAG_J = "J";
    /** Function — DB 函数 */
    public static final String FLAG_F = "F";

    /**
     * 一个 YAML 阶段允许的 bracket flag。
     * 不在该集合内的 flag（含大小写错误）在解析时失败，不会降级为精确匹配。
     */
    public enum FlagStage {
        /** {@code prepare.yaml}：{@code N}、{@code F} */
        PREPARE,
        /** {@code expect.yaml}：{@code C}、{@code CN}、{@code N}、{@code R}、{@code A}、{@code D}、{@code J} */
        EXPECT,
        /** {@code response.yaml}：{@code C}、{@code N}、{@code R}、{@code A}、{@code D}、{@code J} */
        RESPONSE,
        /** {@code expect_exception.yaml}：{@code N}、{@code R}、{@code A}、{@code D}、{@code J} */
        EXCEPTION
    }

    private BuiltInMatchers() {
    }

    // ==================== Bracket Flag 解析 ====================

    /**
     * 判断字段名是否包含 bracket flag，如 "id[C]"、"add_time[N]"。
     */
    static boolean hasBracketFlag(String fieldName) {
        return fieldName != null && fieldName.endsWith("]") && fieldName.contains("[");
    }

    /**
     * 提取真实字段名（去掉 bracket flag）。如 "id[C]" → "id"。
     */
    public static String extractFieldName(String fieldName) {
        if (!hasBracketFlag(fieldName)) {
            return fieldName;
        }
        return fieldName.substring(0, fieldName.indexOf('['));
    }

    /**
     * 提取 bracket flag。如 "id[C]" → "C"，"gmt_create[D60]" → "D60"。
     */
    public static String extractFlag(String fieldName) {
        if (!hasBracketFlag(fieldName)) {
            return null;
        }
        return fieldName.substring(fieldName.indexOf('[') + 1, fieldName.length() - 1);
    }

    /**
     * 判断 flag 是否为 D（日期容差）类型。支持 "D" 和 "D60" 格式。
     */
    public static boolean isDateFlag(String flag) {
        return flag != null && flag.startsWith(FLAG_D)
                && (flag.length() == 1 || isNumeric(flag.substring(1)));
    }

    /**
     * 从 D flag 中提取容差秒数。"D" → 60（默认），"D120" → 120。
     */
    public static int extractDateTolerance(String flag) {
        if (flag == null || !flag.startsWith(FLAG_D)) {
            return 60;
        }
        if (flag.length() == 1) {
            return 60; // 默认 60 秒
        }
        try {
            return Integer.parseInt(flag.substring(1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "[JustTest] Invalid date tolerance [" + flag + "]", e);
        }
    }

    // ==================== Flag 白名单 ====================

    /**
     * 校验节点里的全部 bracket flag。无 flag 的 key 跳过。
     * 未知、大小写不匹配或本阶段不适用的 flag 抛出 {@link IllegalArgumentException}。
     *
     * @param node         YAML 节点（Map、List 或标量）
     * @param stage        该阶段允许的 flag
     * @param caseLocation case 路径，建议含阶段文件名；没有路径时传 null
     */
    public static void requireKnownFlags(Object node, FlagStage stage, String caseLocation) {
        if (stage == null) {
            throw new IllegalArgumentException("[JustTest] Flag stage is required");
        }
        walkFlags(node, stage, caseLocation, true, false);
    }

    private static void walkFlags(Object node, FlagStage stage, String caseLocation,
                                  boolean root, boolean listElement) {
        if (node instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) node;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() instanceof String) {
                    String key = (String) entry.getKey();
                    requireKnownFlag(key, stage, caseLocation);
                    if (stage == FlagStage.RESPONSE) {
                        requireValidResponseKey(key, root, map.size(), caseLocation);
                        requireResponseConditionOnListElement(key, listElement, caseLocation);
                    }
                }
                walkFlags(entry.getValue(), stage, caseLocation, false, false);
            }
        } else if (node instanceof List) {
            for (Object item : (List<?>) node) {
                walkFlags(item, stage, caseLocation, false, true);
            }
        }
    }

    /**
     * {@code [C]} 只用于 {@code response.yaml} 的 List 元素定位。
     * 根对象或嵌套对象上的 {@code [C]} 立即失败，不当成精确断言，也不静默跳过。
     */
    private static void requireResponseConditionOnListElement(String key, boolean listElement,
                                                              String caseLocation) {
        if (!FLAG_C.equals(extractFlag(key)) || listElement) {
            return;
        }
        String location = caseLocation == null || caseLocation.trim().isEmpty()
                ? "(unknown)" : caseLocation;
        throw new IllegalArgumentException("[JustTest] " + location
                + ": [C] is only valid on a response List element: " + key);
    }

    private static void requireValidResponseKey(String key, boolean root, int keyCount, String caseLocation) {
        String flag = extractFlag(key);
        if (flag == null || !extractFieldName(key).isEmpty()) {
            return;
        }
        if (!root) {
            throw new IllegalArgumentException("[JustTest] " + caseLocation + ": nested bare flag " + key);
        }
        if (FLAG_C.equals(flag)) {
            throw new IllegalArgumentException("[JustTest] " + caseLocation + ": " + key + " requires a field name");
        }
        if (FLAG_N.equals(flag) && keyCount != 1) {
            throw new IllegalArgumentException("[JustTest] " + caseLocation + ": [N] must be the only key");
        }
    }

    private static void requireKnownFlag(String rawKey, FlagStage stage, String caseLocation) {
        String flag = extractFlag(rawKey);
        if (flag == null) {
            return;
        }
        if (!isAllowed(flag, stage)) {
            throw new IllegalArgumentException(unknownFlagMessage(rawKey, flag, stage, caseLocation));
        }
        requireParsableDateTolerance(rawKey, flag, caseLocation);
    }

    /**
     * {@code [D60]} 的秒数必须能被 {@link Integer#parseInt} 接受。
     * 超出 int 范围时失败，并带上字段和 case，而不是裸 {@link NumberFormatException}。
     */
    private static void requireParsableDateTolerance(String rawKey, String flag, String caseLocation) {
        if (!isDateFlag(flag) || flag.length() == 1) {
            return;
        }
        try {
            extractDateTolerance(flag);
        } catch (IllegalArgumentException e) {
            String fieldName = extractFieldName(rawKey);
            if (fieldName == null || fieldName.isEmpty()) {
                fieldName = rawKey;
            }
            String location = caseLocation == null || caseLocation.trim().isEmpty()
                    ? "(unknown)" : caseLocation;
            throw new IllegalArgumentException(
                    "[JustTest] Invalid date tolerance [" + flag + "] on field '" + fieldName
                            + "' in case '" + location
                            + "'. Tolerance must fit in a Java int number of seconds.",
                    e);
        }
    }

    /**
     * {@code legalFlags} 的文案必须与这里的判断一致。
     */
    private static boolean isAllowed(String flag, FlagStage stage) {
        switch (stage) {
            case PREPARE:
                return FLAG_N.equals(flag) || FLAG_F.equals(flag);
            case EXPECT:
                return FLAG_C.equals(flag) || FLAG_CN.equals(flag) || FLAG_N.equals(flag)
                        || isAssertionMatcher(flag);
            case RESPONSE:
                return FLAG_C.equals(flag) || FLAG_N.equals(flag) || isAssertionMatcher(flag);
            case EXCEPTION:
                return FLAG_N.equals(flag) || isAssertionMatcher(flag);
            default:
                throw new IllegalStateException("[JustTest] Unknown flag stage: " + stage);
        }
    }

    private static boolean isAssertionMatcher(String flag) {
        return FLAG_R.equals(flag) || FLAG_A.equals(flag) || FLAG_J.equals(flag) || isDateFlag(flag);
    }

    private static String legalFlags(FlagStage stage) {
        switch (stage) {
            case PREPARE:
                return "N, F";
            case EXPECT:
                return "C, CN, N, R, A, D, D<digits>, J";
            case RESPONSE:
                return "C, N, R, A, D, D<digits>, J";
            case EXCEPTION:
                return "N, R, A, D, D<digits>, J";
            default:
                throw new IllegalStateException("[JustTest] Unknown flag stage: " + stage);
        }
    }

    private static String unknownFlagMessage(String rawKey, String flag, FlagStage stage, String caseLocation) {
        String fieldName = extractFieldName(rawKey);
        if (fieldName == null || fieldName.isEmpty()) {
            fieldName = rawKey;
        }
        String location = caseLocation == null || caseLocation.trim().isEmpty() ? "(unknown)" : caseLocation;
        return "[JustTest] Unknown flag [" + flag + "] on field '" + fieldName
                + "' in case '" + location
                + "'. Flags are case-sensitive. Legal flags: " + legalFlags(stage);
    }

    // ==================== 统一 Flag 断言 ====================

    /**
     * 对 matcher 类 flag（A/R/D/J）执行断言，消除 DataSetVerifier、ResultVerifier
     * 与 ExceptionVerifier 的重复分发逻辑。
     *
     * <p>处理的 flag：A（非空）、R（正则）、D/Dxx（相对当前时刻的新鲜度）、J（JSON 结构）。
     * {@code [D]} 忽略 YAML 期望值。不处理 C/CN/N 和默认精确匹配（无 flag），由调用方自行处理。
     * 未知 flag 须先由 {@link #requireKnownFlags} 拒绝，本方法仍对非 matcher flag 返回 null。</p>
     *
     * @param flag          bracket flag（如 "A"、"R"、"D60"、"J"），null 表示无 flag
     * @param expectedValue YAML 中的期望值
     * @param actualValue   实际值（DB 字段值或返回值字段）
     * @param fieldPath     字段路径，用于错误信息（如 "table row[0].col" 或 "result.field"）
     * @return {@code null} 表示该 flag 不由本方法处理（调用方需继续分发）；
     *         空字符串表示已处理且验证通过；非空字符串表示验证失败信息
     */
    public static String assertMatcherFlag(String flag, Object expectedValue, Object actualValue, String fieldPath) {
        if (FLAG_A.equals(flag)) {
            return actualValue == null
                    ? String.format("[%s]: expected not null but got null", fieldPath)
                    : "";
        }

        if (FLAG_R.equals(flag)) {
            String pattern = expectedValue == null ? "" : expectedValue.toString();
            FieldMatcher matcher = regexMatcher(pattern);
            return matcher.matches(actualValue) ? ""
                    : String.format("[%s]: expected %s but got <%s>", fieldPath, matcher.describe(), actualValue);
        }

        if (flag != null && isDateFlag(flag)) {
            int tolerance;
            try {
                tolerance = extractDateTolerance(flag);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(
                        "[JustTest] Invalid date tolerance [" + flag + "] at '" + fieldPath + "'", e);
            }
            FieldMatcher matcher = dateMatcher(tolerance);
            return matcher.matches(actualValue) ? ""
                    : String.format("[%s]: expected %s but got <%s>", fieldPath, matcher.describe(), actualValue);
        }

        if (FLAG_J.equals(flag)) {
            String expectedJson = jsonExpectation(expectedValue);
            FieldMatcher matcher = jsonMatcher(expectedJson);
            return matcher.matches(actualValue) ? ""
                    : String.format("[%s]: expected %s but got <%s>", fieldPath, matcher.describe(), actualValue);
        }

        return null; // 非 matcher flag，调用方自行处理
    }

    // ==================== 匹配器工厂 ====================

    /**
     * 创建正则匹配器。
     */
    public static FieldMatcher regexMatcher(String pattern) {
        return new RegexMatcher(pattern);
    }

    /**
     * 创建 JSON 比较匹配器。
     */
    public static FieldMatcher jsonMatcher(String expectedJson) {
        return new JsonMatcher(expectedJson);
    }

    /**
     * YAML 的 List / Map 按 JSON 文本比较。不能用集合 {@code toString()}：
     * {@code ["1"]} 会变成 {@code [1]}，{@code ["1,2"]} 会变成两个数字。
     */
    private static String jsonExpectation(Object expectedValue) {
        if (expectedValue == null) {
            return null;
        }
        if (expectedValue instanceof Map || expectedValue instanceof List) {
            return JSON.toJSONString(expectedValue, JSONWriter.Feature.WriteNulls);
        }
        return expectedValue.toString();
    }

    /**
     * 创建日期新鲜度匹配器：实际时间须落在距当前时刻 {@code toleranceSeconds} 秒内。
     * YAML 期望值不参与比较。
     */
    public static FieldMatcher dateMatcher(int toleranceSeconds) {
        return new DateMatcher(toleranceSeconds);
    }

    // ==================== 匹配器实现 ====================

    private static boolean isNumeric(String str) {
        for (char c : str.toCharArray()) {
            if (!Character.isDigit(c)) {
                return false;
            }
        }
        return !str.isEmpty();
    }

    static class RegexMatcher implements FieldMatcher {
        private final Pattern pattern;

        RegexMatcher(String regex) {
            try {
                this.pattern = Pattern.compile(regex);
            } catch (java.util.regex.PatternSyntaxException e) {
                throw new IllegalArgumentException(
                        "[JustTest] Invalid regex in [R] flag: " + regex, e);
            }
        }

        @Override
        public boolean matches(Object actualValue) {
            if (actualValue == null) {
                return false;
            }
            String text = actualValue instanceof Timestamp
                    ? ExactComparison.normalizeActual(actualValue) : actualValue.toString();
            return pattern.matcher(text).matches();
        }

        @Override
        public String describe() {
            return "[R](" + pattern.pattern() + ")";
        }
    }

    static class DateMatcher implements FieldMatcher {
        private final int toleranceSeconds;

        DateMatcher(int toleranceSeconds) {
            this.toleranceSeconds = toleranceSeconds;
        }

        @Override
        public boolean matches(Object actualValue) {
            if (actualValue == null) {
                return false;
            }
            long actualMillis;
            if (actualValue instanceof Timestamp) {
                actualMillis = ((java.sql.Timestamp) actualValue).getTime();
            } else if (actualValue instanceof java.util.Date) {
                actualMillis = ((java.util.Date) actualValue).getTime();
            } else if (actualValue instanceof LocalDateTime) {
                actualMillis = ((LocalDateTime) actualValue)
                        .atZone(ZoneId.systemDefault())
                        .toInstant()
                        .toEpochMilli();
            } else if (actualValue instanceof Instant) {
                actualMillis = ((Instant) actualValue).toEpochMilli();
            } else if (actualValue instanceof OffsetDateTime) {
                actualMillis = ((OffsetDateTime) actualValue).toInstant().toEpochMilli();
            } else if (actualValue instanceof ZonedDateTime) {
                actualMillis = ((ZonedDateTime) actualValue).toInstant().toEpochMilli();
            } else {
                Long parsed = parseTimestampText(actualValue.toString());
                if (parsed == null) {
                    return false;
                }
                actualMillis = parsed;
            }
            long diff = Math.abs(System.currentTimeMillis() - actualMillis);
            return diff <= (long) toleranceSeconds * 1000;
        }

        @Override
        public String describe() {
            return "[D" + toleranceSeconds + "] (within " + toleranceSeconds + "s of now)";
        }

        /**
         * 先试 Java 8 的 ISO instant、offset、local date-time，失败再走
         * {@code Timestamp.valueOf}（{@code T} 换成空格）。
         * {@code ISO_LOCAL_DATE_TIME} 与 {@link LocalDateTime} 分支一样按系统默认时区换算。
         */
        private static Long parseTimestampText(String text) {
            Long isoMillis = parseIsoTimestamp(text);
            if (isoMillis != null) {
                return isoMillis;
            }
            try {
                return java.sql.Timestamp.valueOf(text.replace('T', ' ')).getTime();
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }

        private static Long parseIsoTimestamp(String text) {
            try {
                return DateTimeFormatter.ISO_INSTANT.parse(text, Instant::from).toEpochMilli();
            } catch (DateTimeParseException ex) {
                // 不是 UTC instant，继续试带偏移和本地时间。
            }
            try {
                return DateTimeFormatter.ISO_OFFSET_DATE_TIME.parse(text, OffsetDateTime::from)
                        .toInstant()
                        .toEpochMilli();
            } catch (DateTimeParseException ex) {
                // 不是带偏移的日期时间。
            }
            try {
                return DateTimeFormatter.ISO_LOCAL_DATE_TIME.parse(text, LocalDateTime::from)
                        .atZone(ZoneId.systemDefault())
                        .toInstant()
                        .toEpochMilli();
            } catch (DateTimeParseException ex) {
                return null;
            }
        }
    }

    static class JsonMatcher implements FieldMatcher {
        private final String expectedJson;

        JsonMatcher(String expectedJson) {
            this.expectedJson = expectedJson;
        }

        @Override
        public boolean matches(Object actualValue) {
            if (actualValue == null && expectedJson == null) {
                return true;
            }
            if (actualValue == null || expectedJson == null) {
                // 期望为 null 时不会进入结构比较。成环的实际值要在失败信息格式化前拒绝，
                // 文本、字节和 Clob 仍留给调用方按普通值描述。
                if (actualValue != null && mayContainCycle(actualValue)) {
                    parseActual(actualValue);
                }
                return false;
            }
            Object expected = parseJson(expectedJson, "expected");
            Object actual = parseActual(actualValue);
            return jsonEquals(expected, actual);
        }

        /**
         * 先把实际值收成可比较的 JSON 结构。文本按 JSON 解析，{@code byte[]} 按 UTF-8，
         * {@link Clob}（含 {@link java.sql.NClob}）读字符内容。Map / List 按结构比较，
         * 其中的普通对象与顶层对象一样序列化并保留 null 字段。键和 JSON 标量保持原样，
         * 因此 null 键不会被写成字符串 {@code "null"}。循环引用直接失败，不写成 {@code $ref}。
         */
        private static Object parseActual(Object actualValue) {
            if (actualValue instanceof CharSequence) {
                return parseJson(actualValue.toString(), "actual");
            }
            if (actualValue instanceof byte[]) {
                return parseJson(new String((byte[]) actualValue, StandardCharsets.UTF_8), "actual");
            }
            if (actualValue instanceof Clob) {
                return parseJson(readClob((Clob) actualValue), "actual");
            }
            return normalizeStructure(actualValue,
                    Collections.<Object>newSetFromMap(new IdentityHashMap<Object, Boolean>()));
        }

        /**
         * 递归把 Map / List 里的普通对象收成 JSON。null、字符串、布尔和数值直接留下，
         * 键不改写。这样 {@code List<Dto>} 和 {@code Map<String, Dto>} 与顶层 POJO 走同一套
         * {@link JSON#toJSONString}，已经是 JSON 值的 Map / List 仍然按原结构比较。
         * {@code path} 只记录当前递归路径上的对象；同一个无环子节点出现两次仍正常比较。
         */
        private static Object normalizeStructure(Object value, Set<Object> path) {
            if (value instanceof Map) {
                if (!path.add(value)) {
                    throw circularReference();
                }
                try {
                    Map<?, ?> source = (Map<?, ?>) value;
                    Map<Object, Object> normalized = new LinkedHashMap<Object, Object>();
                    for (Map.Entry<?, ?> entry : source.entrySet()) {
                        normalized.put(entry.getKey(), normalizeStructure(entry.getValue(), path));
                    }
                    return normalized;
                } finally {
                    path.remove(value);
                }
            }
            if (value instanceof List) {
                if (!path.add(value)) {
                    throw circularReference();
                }
                try {
                    List<?> source = (List<?>) value;
                    List<Object> normalized = new ArrayList<Object>(source.size());
                    for (Object item : source) {
                        normalized.add(normalizeStructure(item, path));
                    }
                    return normalized;
                } finally {
                    path.remove(value);
                }
            }
            if (isJsonLeaf(value)) {
                return value;
            }
            detectCycle(value, path);
            return parseJson(JSON.toJSONString(value, JSONWriter.Feature.WriteNulls), "actual");
        }

        /**
         * 检查 fastjson 在只开 {@code WriteNulls}、不开 {@code FieldBased} 和
         * {@code ReferenceDetection} 时会继续递归的子节点。回到当前路径上的对象即循环引用。
         * {@code this$} 以及 {@code Throwable.cause == this} 不会被序列化，因此不算循环。
         */
        private static void detectCycle(Object value, Set<Object> path) {
            if (isJsonLeaf(value)) {
                return;
            }
            if (!path.add(value)) {
                throw circularReference();
            }
            try {
                if (value instanceof Map) {
                    for (Object child : ((Map<?, ?>) value).values()) {
                        detectCycle(child, path);
                    }
                    return;
                }
                if (value instanceof Collection) {
                    for (Object child : (Collection<?>) value) {
                        detectCycle(child, path);
                    }
                    return;
                }
                Class<?> type = value.getClass();
                if (type.isArray()) {
                    if (type.getComponentType().isPrimitive()) {
                        return;
                    }
                    int length = Array.getLength(value);
                    for (int i = 0; i < length; i++) {
                        detectCycle(Array.get(value, i), path);
                    }
                    return;
                }
                detectBeanCycle(value, path);
            } finally {
                path.remove(value);
            }
        }

        /**
         * fastjson 的 {@code getFieldWriters()} 是原始 {@code List}，读字段值也走原始 {@code FieldWriter}。
         * 只跟着它实际会序列化的属性走，因此 {@code FieldBased} 仍然关闭。
         */
        @SuppressWarnings({"rawtypes", "unchecked"})
        private static void detectBeanCycle(Object value, Set<Object> path) {
            ObjectWriter objectWriter = JSONFactory.getDefaultObjectWriterProvider()
                    .getObjectWriter(value.getClass(), value.getClass(), false);
            List fieldWriters = objectWriter.getFieldWriters();
            for (int i = 0; i < fieldWriters.size(); i++) {
                FieldWriter fieldWriter = (FieldWriter) fieldWriters.get(i);
                if (fieldWriter.fieldName != null && fieldWriter.fieldName.startsWith("this$")) {
                    continue;
                }
                Object fieldValue = fieldWriter.getFieldValue(value);
                if (fieldValue == value
                        && fieldWriter.fieldClass == Throwable.class
                        && fieldWriter.field != null
                        && fieldWriter.field.getDeclaringClass() == Throwable.class) {
                    continue;
                }
                detectCycle(fieldValue, path);
            }
        }

        private static boolean isJsonLeaf(Object value) {
            return value == null
                    || value instanceof String
                    || value instanceof Boolean
                    || value instanceof Number;
        }

        private static boolean mayContainCycle(Object value) {
            return !(value instanceof CharSequence)
                    && !(value instanceof byte[])
                    && !(value instanceof Clob)
                    && !isJsonLeaf(value);
        }

        private static IllegalArgumentException circularReference() {
            return new IllegalArgumentException(
                    "[JustTest] [J] actual contains a circular reference");
        }

        private static String readClob(Clob clob) {
            try {
                long length = clob.length();
                if (length > Integer.MAX_VALUE) {
                    throw new IllegalArgumentException(
                            "[JustTest] [J] failed to read actual JSON from Clob: value is too large");
                }
                return clob.getSubString(1, (int) length);
            } catch (SQLException ex) {
                throw new IllegalArgumentException(
                        "[JustTest] [J] failed to read actual JSON from Clob: " + ex.getMessage(), ex);
            }
        }

        @Override
        public String describe() {
            return "[J](" + expectedJson + ")";
        }

        private static Object parseJson(String text, String side) {
            try {
                return JSON.parse(text);
            } catch (RuntimeException e) {
                throw new IllegalArgumentException(
                        "[JustTest] [J] failed to parse " + side + " JSON <" + text + ">: "
                                + e.getMessage(),
                        e);
            }
        }

        /**
         * 数值先归一成 BigDecimal，再用 {@link BigDecimal#compareTo} 比较，因此 {@code 1} 与 {@code 1.0} 相等。
         * 不改动字符串、布尔或对象结构的比较。
         */
        private static boolean jsonEquals(Object left, Object right) {
            if (left == right) {
                return true;
            }
            if (left == null || right == null) {
                return false;
            }
            if (left instanceof Number && right instanceof Number) {
                return toBigDecimal((Number) left).compareTo(toBigDecimal((Number) right)) == 0;
            }
            if (left instanceof Map && right instanceof Map) {
                Map<?, ?> leftMap = (Map<?, ?>) left;
                Map<?, ?> rightMap = (Map<?, ?>) right;
                if (leftMap.size() != rightMap.size()) {
                    return false;
                }
                for (Map.Entry<?, ?> entry : leftMap.entrySet()) {
                    if (!rightMap.containsKey(entry.getKey())) {
                        return false;
                    }
                    if (!jsonEquals(entry.getValue(), rightMap.get(entry.getKey()))) {
                        return false;
                    }
                }
                return true;
            }
            if (left instanceof List && right instanceof List) {
                List<?> leftList = (List<?>) left;
                List<?> rightList = (List<?>) right;
                if (leftList.size() != rightList.size()) {
                    return false;
                }
                for (int i = 0; i < leftList.size(); i++) {
                    if (!jsonEquals(leftList.get(i), rightList.get(i))) {
                        return false;
                    }
                }
                return true;
            }
            return left.equals(right);
        }

        private static BigDecimal toBigDecimal(Number number) {
            if (number instanceof BigDecimal) {
                return (BigDecimal) number;
            }
            if (number instanceof BigInteger) {
                return new BigDecimal((BigInteger) number);
            }
            if (number instanceof Long || number instanceof Integer
                    || number instanceof Short || number instanceof Byte) {
                return BigDecimal.valueOf(number.longValue());
            }
            return new BigDecimal(number.toString());
        }
    }
}
