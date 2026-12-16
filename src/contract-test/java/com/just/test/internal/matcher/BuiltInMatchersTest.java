package com.just.test.internal.matcher;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import com.alibaba.fastjson2.JSON;
import javax.sql.rowset.serial.SerialClob;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BuiltInMatchersTest {

    @Test
    void dateFlagIgnoresYamlExpectedValueAndComparesAgainstNow() {
        Timestamp now = new Timestamp(System.currentTimeMillis());
        String ignoredExpected = "1999-01-01 00:00:00";

        String passed = BuiltInMatchers.assertMatcherFlag(
                "D60", ignoredExpected, now, "row.gmt_create");
        assertEquals("", passed);

        Timestamp tooOld = new Timestamp(System.currentTimeMillis() - 120_000L);
        String failed = BuiltInMatchers.assertMatcherFlag(
                "D60", ignoredExpected, tooOld, "row.gmt_create");
        assertTrue(failed.contains("within 60s of now"), failed);
        assertFalse(failed.contains(ignoredExpected), failed);
    }

    @Test
    void dateMatcherDescribeStatesFreshnessAgainstNow() {
        assertEquals("[D60] (within 60s of now)", BuiltInMatchers.dateMatcher(60).describe());
    }

    @Test
    void dateMatcherAcceptsJavaTimeAndIsoTWithinTolerance() {
        String ignoredExpected = "1999-01-01 00:00:00";
        DateTimeFormatter isoLocal = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
        DateTimeFormatter jdbcLocal = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        ZoneOffset notSystemOffset = OffsetDateTime.now().getOffset().getTotalSeconds() == 0
                ? ZoneOffset.ofHours(8) : ZoneOffset.UTC;

        assertDateFlagPasses(LocalDateTime.now(), ignoredExpected);
        assertDateFlagPasses(Instant.now(), ignoredExpected);
        assertDateFlagPasses(OffsetDateTime.now(notSystemOffset), ignoredExpected);
        assertDateFlagPasses(ZonedDateTime.now(notSystemOffset), ignoredExpected);
        assertDateFlagPasses(new Date(), ignoredExpected);
        assertDateFlagPasses(LocalDateTime.now().format(isoLocal), ignoredExpected);
        assertDateFlagPasses(LocalDateTime.now().format(jdbcLocal), ignoredExpected);

        assertDateFlagFails(LocalDateTime.now().minusSeconds(120), ignoredExpected);
        assertDateFlagFails(Instant.now().minusSeconds(120), ignoredExpected);
        assertDateFlagFails(OffsetDateTime.now(notSystemOffset).minusSeconds(120), ignoredExpected);
        assertDateFlagFails(ZonedDateTime.now(notSystemOffset).minusSeconds(120), ignoredExpected);
        assertDateFlagFails(new Date(System.currentTimeMillis() - 120_000L), ignoredExpected);
        assertDateFlagFails(LocalDateTime.now().minusSeconds(120).format(isoLocal), ignoredExpected);
        assertDateFlagFails("not-a-date", ignoredExpected);
    }

    @Test
    void dateMatcherAcceptsIsoInstantOffsetAndMissingSeconds() {
        String ignoredExpected = "1999-01-01 00:00:00";
        ZoneOffset notSystemOffset = OffsetDateTime.now().getOffset().getTotalSeconds() == 0
                ? ZoneOffset.ofHours(8) : ZoneOffset.UTC;
        DateTimeFormatter missingMinutes = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");
        DateTimeFormatter missingMinutesOffset = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mmXXX");

        assertDateFlagPasses(DateTimeFormatter.ISO_INSTANT.format(Instant.now()), ignoredExpected);
        assertDateFlagPasses(
                DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(OffsetDateTime.now(notSystemOffset)),
                ignoredExpected);
        // 截到分钟最多早 60 秒，再加上断言本身的耗时，用 120 秒窗口避免卡在整分钟边界。
        assertEquals("", BuiltInMatchers.assertMatcherFlag(
                "D120", ignoredExpected, LocalDateTime.now().format(missingMinutes), "row.gmt_create"));
        assertEquals("", BuiltInMatchers.assertMatcherFlag(
                "D120", ignoredExpected,
                OffsetDateTime.now(notSystemOffset).format(missingMinutesOffset),
                "row.gmt_create"));
        assertEquals("", BuiltInMatchers.assertMatcherFlag(
                "D120", ignoredExpected,
                OffsetDateTime.now(ZoneOffset.UTC).format(missingMinutesOffset),
                "row.gmt_create"));

        assertDateFlagFails(
                DateTimeFormatter.ISO_INSTANT.format(Instant.now().minusSeconds(120)), ignoredExpected);
        assertDateFlagFails(LocalDateTime.now().minusMinutes(3).format(missingMinutes), ignoredExpected);
    }

    @Test
    void jsonMatcherComparesNumbersAsBigDecimal() {
        assertEquals("", BuiltInMatchers.assertMatcherFlag("J", "1", "1.0", "row.n"));
        assertEquals("", BuiltInMatchers.assertMatcherFlag(
                "J", "{\"n\":1,\"items\":[1.0,2]}", "{\"items\":[1,2.00],\"n\":1.0}", "row.ext"));

        String mismatch = BuiltInMatchers.assertMatcherFlag("J", "1", "2", "row.n");
        assertTrue(mismatch.contains("row.n"), mismatch);
        assertFalse(BuiltInMatchers.jsonMatcher("\"1\"").matches("1"));
    }

    @Test
    void jsonMatcherReportsParseFailureInsteadOfStringFallback() {
        IllegalArgumentException sameText = assertThrows(IllegalArgumentException.class,
                () -> BuiltInMatchers.assertMatcherFlag("J", "not-json", "not-json", "row.ext"));
        assertTrue(sameText.getMessage().contains("[J]"), sameText.getMessage());
        assertTrue(sameText.getMessage().contains("not-json"), sameText.getMessage());
        assertTrue(sameText.getMessage().contains("failed to parse"), sameText.getMessage());

        IllegalArgumentException braces = assertThrows(IllegalArgumentException.class,
                () -> BuiltInMatchers.jsonMatcher("{").matches("{"));
        assertTrue(braces.getMessage().contains("failed to parse"), braces.getMessage());
    }

    @Test
    void jsonMatcherNormalizesTextBytesClobMapAndList() throws Exception {
        String expected = "{\"a\":\"x,y\"}";
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("a", "x,y");
        JsonPayload payload = new JsonPayload();
        payload.setA("x,y");

        assertTrue(BuiltInMatchers.jsonMatcher(expected).matches(new StringBuilder(expected)));
        assertTrue(BuiltInMatchers.jsonMatcher(expected).matches(expected.getBytes(StandardCharsets.UTF_8)));
        assertTrue(BuiltInMatchers.jsonMatcher(expected).matches(new SerialClob(expected.toCharArray())));
        assertTrue(BuiltInMatchers.jsonMatcher(expected).matches(map));
        assertTrue(BuiltInMatchers.jsonMatcher(expected).matches(JSON.parseObject(expected)));
        assertTrue(BuiltInMatchers.jsonMatcher(expected).matches(payload));
        assertTrue(BuiltInMatchers.jsonMatcher("[\"x,y\",1]").matches(Arrays.asList("x,y", 1)));
        assertTrue(BuiltInMatchers.jsonMatcher("[\"x,y\"]").matches(JSON.parseArray("[\"x,y\"]")));

        JsonPayload nested = new JsonPayload();
        nested.setA("x,y");
        Map<String, Object> pojoMap = new LinkedHashMap<>();
        pojoMap.put("item", nested);
        assertTrue(BuiltInMatchers.jsonMatcher("[{\"a\":\"x,y\"}]").matches(Arrays.asList(nested)));
        assertTrue(BuiltInMatchers.jsonMatcher("{\"item\":{\"a\":\"x,y\"}}").matches(pojoMap));
        assertFalse(BuiltInMatchers.jsonMatcher("[{\"a\":\"other\"}]").matches(Arrays.asList(nested)));

        Map<Object, Object> nullKey = new LinkedHashMap<>();
        nullKey.put(null, "x");
        nullKey.put("a", 1);
        assertFalse(BuiltInMatchers.jsonMatcher("{\"null\":\"x\",\"a\":1}").matches(nullKey));
        Map<Integer, String> intKey = new LinkedHashMap<>();
        intKey.put(1, "a");
        assertFalse(BuiltInMatchers.jsonMatcher("{\"1\":\"a\"}").matches(intKey));

        assertFalse(BuiltInMatchers.jsonMatcher(expected).matches(
                "{\"a\":\"no\"}".getBytes(StandardCharsets.UTF_8)));
        IllegalArgumentException binary = assertThrows(IllegalArgumentException.class,
                () -> BuiltInMatchers.jsonMatcher(expected).matches("not-json".getBytes(StandardCharsets.UTF_8)));
        assertTrue(binary.getMessage().contains("failed to parse actual JSON"), binary.getMessage());
        assertTrue(binary.getMessage().contains("not-json"), binary.getMessage());
        assertFalse(binary.getMessage().contains("[B@"), binary.getMessage());
    }

    @Test
    void jsonMatcherRejectsSelfReferentialMap() {
        Map<String, Object> value = new LinkedHashMap<String, Object>();
        value.put("name", "root");
        value.put("self", value);
        assertCircularReference(() -> BuiltInMatchers.jsonMatcher("{}").matches(value));
    }

    @Test
    void jsonMatcherRejectsSelfReferentialList() {
        List<Object> value = new ArrayList<Object>();
        value.add("x");
        value.add(value);
        assertCircularReference(() -> BuiltInMatchers.jsonMatcher("[]").matches(value));
    }

    @Test
    void jsonFlagPreservesYamlCollectionTypes() {
        List<String> one = Collections.singletonList("1");
        assertEquals("", BuiltInMatchers.assertMatcherFlag("J", one, "[\"1\"]", "items"));
        assertFalse(BuiltInMatchers.assertMatcherFlag("J", one, "[1]", "items").isEmpty());
        assertEquals("", BuiltInMatchers.assertMatcherFlag("J", one, one, "items"));

        List<String> comma = Collections.singletonList("1,2");
        assertEquals("", BuiltInMatchers.assertMatcherFlag("J", comma, "[\"1,2\"]", "items"));
        assertFalse(BuiltInMatchers.assertMatcherFlag("J", comma, "[1,2]", "items").isEmpty());

        Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put("a", Integer.valueOf(1));
        assertEquals("", BuiltInMatchers.assertMatcherFlag("J", map, "{\"a\":1}", "payload"));
    }

    @Test
    void jsonFlagRejectsCircularActualWhenExpectedIsNull() {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        List<Object> list = new ArrayList<Object>();
        map.put("items", list);
        list.add(map);
        assertCircularReference(() -> BuiltInMatchers.assertMatcherFlag("J", null, map, "payload"));
        assertCircularReference(() -> BuiltInMatchers.assertMatcherFlag("J", null, list, "payload"));
    }

    @Test
    void jsonMatcherRejectsMapAndListCycle() {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        List<Object> list = new ArrayList<Object>();
        map.put("list", list);
        list.add(map);
        assertCircularReference(() -> BuiltInMatchers.jsonMatcher("{}").matches(map));
        assertCircularReference(() -> BuiltInMatchers.jsonMatcher("[]").matches(list));
    }

    @Test
    void jsonMatcherAllowsSharedAcyclicSubtree() {
        Map<String, Object> child = new LinkedHashMap<String, Object>();
        child.put("a", "x");
        Map<String, Object> parent = new LinkedHashMap<String, Object>();
        parent.put("left", child);
        parent.put("right", child);
        assertTrue(BuiltInMatchers.jsonMatcher(
                "{\"left\":{\"a\":\"x\"},\"right\":{\"a\":\"x\"}}").matches(parent));
        assertFalse(BuiltInMatchers.jsonMatcher(
                "{\"left\":{\"a\":\"other\"},\"right\":{\"a\":\"x\"}}").matches(parent));

        List<Object> nested = new ArrayList<Object>();
        nested.add("x");
        List<Object> lists = new ArrayList<Object>();
        lists.add(nested);
        lists.add(nested);
        assertTrue(BuiltInMatchers.jsonMatcher("[[\"x\"],[\"x\"]]").matches(lists));
        assertFalse(BuiltInMatchers.jsonMatcher("[[\"x\"],[\"y\"]]").matches(lists));

        SelfRefPayload shared = new SelfRefPayload();
        shared.setName("x");
        Map<String, Object> sharedParent = new LinkedHashMap<String, Object>();
        sharedParent.put("a", shared);
        sharedParent.put("b", shared);
        assertTrue(BuiltInMatchers.jsonMatcher(
                "{\"a\":{\"links\":null,\"name\":\"x\",\"self\":null},"
                        + "\"b\":{\"links\":null,\"name\":\"x\",\"self\":null}}").matches(sharedParent));
    }

    @Test
    void jsonMatcherRejectsSelfReferentialPojo() {
        SelfRefPayload self = new SelfRefPayload();
        self.setName("root");
        self.setSelf(self);
        assertCircularReference(() -> BuiltInMatchers.jsonMatcher("{}").matches(self));

        SelfRefPayload left = new SelfRefPayload();
        SelfRefPayload right = new SelfRefPayload();
        left.setName("left");
        right.setName("right");
        left.setSelf(right);
        right.setSelf(left);
        assertCircularReference(() -> BuiltInMatchers.jsonMatcher("{}").matches(left));

        SelfRefPayload node = new SelfRefPayload();
        node.setName("node");
        Map<String, Object> links = new LinkedHashMap<String, Object>();
        links.put("node", node);
        node.setLinks(links);
        assertCircularReference(() -> BuiltInMatchers.jsonMatcher("{}").matches(node));

        SelfRefPayload acyclic = new SelfRefPayload();
        acyclic.setName("ok");
        assertTrue(BuiltInMatchers.jsonMatcher(
                "{\"links\":null,\"name\":\"ok\",\"self\":null}").matches(acyclic));
    }

    @Test
    void dateToleranceOverflowNamesFieldAndCase() {
        assertInvalidDateTolerance("D99999999999");
    }

    @Test
    void unicodeDateDigitsKeepIntegerParseSemantics() {
        assertEquals(123, BuiltInMatchers.extractDateTolerance("D\uFF11\uFF12\uFF13"));
    }

    @Test
    void acceptsOnlyFlagsLegalForEachStage() {
        assertStage(BuiltInMatchers.FlagStage.PREPARE, "N, F",
                new String[]{"N", "F"},
                new String[]{"n", "f", "C", "CN", "R", "A", "D", "D60", "J", "CC"});
        assertStage(BuiltInMatchers.FlagStage.EXPECT, "C, CN, N, R, A, D, D<digits>, J",
                new String[]{"C", "CN", "N", "R", "A", "D", "D0", "D60", "J"},
                new String[]{"c", "cn", "CC", "NN", "F", "f", "d60", "Y", "D60x"});
        assertStage(BuiltInMatchers.FlagStage.RESPONSE, "C, N, R, A, D, D<digits>, J",
                new String[]{"C", "N", "R", "A", "D", "D60", "J"},
                new String[]{"c", "cn", "CN", "CC", "F", "Y"});
        assertStage(BuiltInMatchers.FlagStage.EXCEPTION, "N, R, A, D, D<digits>, J",
                new String[]{"N", "R", "A", "D", "D60", "J"},
                new String[]{"n", "cn", "C", "CN", "CC", "F", "Y"});
    }

    @Test
    void reportsNestedFieldAndFlagOnlyKey() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id[cn]", 1);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("sample", Arrays.asList(row));

        IllegalArgumentException nested = assertThrows(IllegalArgumentException.class, () ->
                BuiltInMatchers.requireKnownFlags(root, BuiltInMatchers.FlagStage.EXPECT,
                        "com/example/case/expect.yaml"));
        assertTrue(nested.getMessage().contains("field 'id'"), nested.getMessage());
        assertTrue(nested.getMessage().contains("com/example/case/expect.yaml"), nested.getMessage());

        Map<String, Object> flagOnly = new LinkedHashMap<>();
        flagOnly.put("[CC]", "nope");
        IllegalArgumentException bare = assertThrows(IllegalArgumentException.class, () ->
                BuiltInMatchers.requireKnownFlags(flagOnly, BuiltInMatchers.FlagStage.RESPONSE, "  "));
        assertTrue(bare.getMessage().contains("field '[CC]'"), bare.getMessage());
        assertTrue(bare.getMessage().contains("'(unknown)'"), bare.getMessage());
        assertTrue(bare.getMessage().contains("case-sensitive"), bare.getMessage());
    }

    private static void assertCircularReference(Executable executable) {
        Throwable thrown = null;
        try {
            executable.execute();
        } catch (Throwable ex) {
            thrown = ex;
        }
        assertNotNull(thrown, "expected IllegalArgumentException");
        assertFalse(thrown instanceof StackOverflowError, thrown.toString());
        assertTrue(thrown instanceof IllegalArgumentException, thrown.toString());
        assertEquals("[JustTest] [J] actual contains a circular reference", thrown.getMessage());
    }

    private static void assertDateFlagPasses(Object actual, String ignoredExpected) {
        assertEquals("", BuiltInMatchers.assertMatcherFlag(
                "D", ignoredExpected, actual, "row.gmt_create"));
    }

    private static void assertDateFlagFails(Object actual, String ignoredExpected) {
        String failed = BuiltInMatchers.assertMatcherFlag(
                "D", ignoredExpected, actual, "row.gmt_create");
        assertTrue(failed.contains("within 60s of now"), failed);
        assertFalse(failed.contains(ignoredExpected), failed);
    }

    private static void assertInvalidDateTolerance(String flag) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("gmt[" + flag + "]", "ignored");
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () ->
                BuiltInMatchers.requireKnownFlags(node, BuiltInMatchers.FlagStage.EXPECT,
                        "com/example/date-case/expect.yaml"));
        String message = error.getMessage();
        assertTrue(message.contains("field 'gmt'"), message);
        assertTrue(message.contains("[" + flag + "]"), message);
        assertTrue(message.contains("com/example/date-case/expect.yaml"), message);
        assertTrue(message.contains("Java int"), message);

        IllegalArgumentException direct = assertThrows(IllegalArgumentException.class, () ->
                BuiltInMatchers.assertMatcherFlag(flag, "ignored", new Timestamp(System.currentTimeMillis()),
                        "row.gmt"));
        assertTrue(direct.getMessage().contains("row.gmt"), direct.getMessage());
        assertTrue(direct.getMessage().contains("[" + flag + "]"), direct.getMessage());
    }

    private static void assertStage(BuiltInMatchers.FlagStage stage, String legalFlags,
                                    String[] accepted, String[] rejected) {
        Map<String, Object> ok = new LinkedHashMap<>();
        ok.put("plain", 1);
        for (String flag : accepted) {
            ok.put("col[" + flag + "]", 1);
        }
        // response.yaml 的 [C] 只允许出现在 List 元素上。
        Object node = stage == BuiltInMatchers.FlagStage.RESPONSE ? Arrays.asList(ok) : ok;
        BuiltInMatchers.requireKnownFlags(node, stage, "case/file.yaml");

        for (String flag : rejected) {
            Map<String, Object> bad = new LinkedHashMap<>();
            bad.put("col[" + flag + "]", 1);
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () ->
                    BuiltInMatchers.requireKnownFlags(bad, stage, "case/file.yaml"));
            String message = error.getMessage();
            assertTrue(message.contains("field 'col'"), message);
            assertTrue(message.contains("[" + flag + "]"), message);
            assertTrue(message.contains("case/file.yaml"), message);
            assertTrue(message.contains("case-sensitive"), message);
            assertTrue(message.contains("Legal flags: " + legalFlags), message);
        }
    }

    static final class JsonPayload {
        private String a;

        public String getA() {
            return a;
        }

        public void setA(String value) {
            this.a = value;
        }
    }

    static final class SelfRefPayload {
        private String name;
        private SelfRefPayload self;
        private Map<String, Object> links;

        public String getName() {
            return name;
        }

        public void setName(String value) {
            this.name = value;
        }

        public SelfRefPayload getSelf() {
            return self;
        }

        public void setSelf(SelfRefPayload value) {
            this.self = value;
        }

        public Map<String, Object> getLinks() {
            return links;
        }

        public void setLinks(Map<String, Object> value) {
            this.links = value;
        }
    }
}
