package com.just.test.internal.verifier;

import com.just.test.internal.loader.DataSetLoader;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResultVerifierTest {

    private static final String CASE_PATH = "com/just/test/verifier/result/flags";
    private static final String RESPONSE_FLAGS = "C, N, R, A, D, D<digits>, J";

    @Test
    void bareMatchersAssertTheWholeResponse() {
        String root = "com/just/test/verifier/result/";
        assertTrue(ResultVerifier.verify(java.sql.Timestamp.valueOf("2026-11-13 10:00:00"),
                root + "bare-regex").isEmpty());
        assertFalse(ResultVerifier.verify("wrong", root + "bare-regex").isEmpty());
        assertTrue(ResultVerifier.verify("{\"ok\":true}", root + "bare-json").isEmpty());
        assertFalse(ResultVerifier.verify("{\"ok\":false}", root + "bare-json").isEmpty());
        assertTrue(ResultVerifier.verify(java.time.Instant.now(), root + "bare-date").isEmpty());
        assertFalse(ResultVerifier.verify(java.time.Instant.EPOCH, root + "bare-date").isEmpty());
        assertTrue(ResultVerifier.verify(null, root + "bare-n").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> ResultVerifier.verify(null, root + "bare-n-sibling"));

        List<String> failures = ResultVerifier.verify(Collections.singletonList("ok"), root + "wrong-type");
        assertTrue(failures.get(0).contains("expected a mapping"));
        assertTrue(failures.get(0).contains("SingletonList"));
    }

    @Test
    void structuredJsonPreservesNullMembersIncludingObjectsInLists() {
        String path = "com/just/test/verifier/result/structured-json-nulls";
        String complete = "{\"name\":null,\"items\":[{\"code\":1.0,\"detail\":null}]}";
        String missing = "{\"items\":[{\"code\":1}]}";
        assertFalse(ResultVerifier.verify(Collections.singletonMap("payload", missing), path).isEmpty());
        assertTrue(ResultVerifier.verify(Collections.singletonMap("payload", complete), path).isEmpty());
    }

    @Test
    void emptyObjectAssertionsRejectJsonTextAtEveryLevel() {
        String root = "com/just/test/verifier/result/";
        assertFalse(ResultVerifier.verify("{}", root + "top-empty-object").isEmpty());
        assertFalse(ResultVerifier.verify(Collections.singletonMap("child", "{}"),
                root + "nested-empty-object").isEmpty());
        assertFalse(ResultVerifier.verify(Collections.singletonList("{}"),
                root + "list-empty-object").isEmpty());
    }

    @Test
    void unorderedDecimalKeysMatchByValueAndMustBeUnique() {
        String path = "com/just/test/verifier/result/list-decimal-key";
        Map<String, Object> paid = new LinkedHashMap<>();
        paid.put("amount", new java.math.BigDecimal("100.00"));
        paid.put("state", "paid");
        Map<String, Object> pending = new LinkedHashMap<>();
        pending.put("amount", new java.math.BigDecimal("200.00"));
        pending.put("state", "pending");
        assertTrue(ResultVerifier.verify(Arrays.asList(pending, paid), path).isEmpty());

        pending.put("amount", new java.math.BigDecimal("100.0"));
        for (List<?> order : Arrays.asList(Arrays.asList(paid, pending), Arrays.asList(pending, paid))) {
            assertTrue(ResultVerifier.verify(order, path).get(0).contains("ambiguous [C]"));
        }
    }

    @Test
    void permutationsPreserveCompositeKeysAndDiagnostics() {
        String path = "com/just/test/verifier/result/list-composite-keys";
        Map<String, Object> nullable = keyedRow("same", null, "empty");
        Map<String, Object> decimal = keyedRow("same", 1.0, "decimal");
        List<Map<String, Object>> rows = new LinkedList<>(Arrays.asList(
                keyedRow("same", 1L, "int"), decimal, keyedRow("other", 1, "other"), nullable,
                keyedRow("same", "null", "literal"),
                keyedRow("same", java.sql.Timestamp.valueOf("2026-11-13 10:00:00"), "timestamp")));
        Random random = new Random(206);
        for (int i = 0; i < 32; i++) {
            Collections.shuffle(rows, random);
            assertEquals(Collections.emptyList(), ResultVerifier.verify(rows, path));

            decimal.put("id", "1");
            assertEquals(Arrays.asList(
                    "[result]: ambiguous [C] key {group=same, id=1}",
                    "[result]: no matching element found for key {id=1.0, group=same}"),
                    ResultVerifier.verify(rows, path));
            decimal.put("id", 1.0);
        }

        nullable.remove("id");
        assertEquals(Collections.singletonList(
                "[result]: no matching element found for key {group=same, id=null}"),
                ResultVerifier.verify(rows, path));
    }

    private static Map<String, Object> keyedRow(String group, Object id, String name) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("group", group);
        row.put("id", id);
        row.put("name", name);
        return row;
    }

    @Test
    void differentSelectorsCannotReuseAnAlreadyMatchedRow() {
        String path = "com/just/test/verifier/result/list-mixed-selectors";
        assertTrue(ResultVerifier.verify(Arrays.asList(item(2, "second"), item(1, "first")), path).isEmpty());
        assertEquals(Arrays.asList(
                "[result[key=[1]].name]: expected <first> but got <second>",
                "[result]: ambiguous [C] key {name=second}"),
                ResultVerifier.verify(Arrays.asList(item(2, "first"), item(1, "second")), path));
    }

    @Test
    void verifiesNestedFlagsAndUnorderedList() {
        Map<String, Object> actual = new LinkedHashMap<>();
        actual.put("status", "ready");
        actual.put("ignored", "actual-value");
        actual.put("metadata", "{\"items\":[2,1],\"enabled\":true}");
        actual.put("items", Arrays.asList(item(1, "first"), item(2, "second")));

        List<String> failures = ResultVerifier.verify(actual, CASE_PATH);

        assertTrue(failures.isEmpty(), failures.toString());
    }

    @Test
    void reportsExactValueMismatch() {
        Map<String, Object> actual = new LinkedHashMap<>();
        actual.put("status", "wrong");
        actual.put("ignored", "actual-value");
        actual.put("metadata", "{\"enabled\":true,\"items\":[2,1]}");
        actual.put("items", Arrays.asList(item(2, "second"), item(1, "first")));

        List<String> failures = ResultVerifier.verify(actual, CASE_PATH);

        assertTrue(failures.stream().anyMatch(failure -> failure.contains("result.status")));
    }

    @Test
    void rejectsMixedKeyedAndUnkeyedUnorderedItems() {
        List<Map<String, Object>> actual = Arrays.asList(item(2, "second"), item(1, "first"));

        List<String> failures = ResultVerifier.verify(actual,
                "com/just/test/verifier/result/mixed-keys");

        assertTrue(failures.stream().anyMatch(
                failure -> failure.contains("every expected item must declare at least one [C] field")));
    }

    @Test
    void rejectsMixedKeyedAndUnkeyedItemsInNestedList() {
        Map<String, Object> actual = new LinkedHashMap<>();
        actual.put("items", Arrays.asList(item(1, "first"), item(2, "second")));

        List<String> failures = ResultVerifier.verify(actual,
                "com/just/test/verifier/result/nested-mixed-keys");

        assertTrue(failures.stream().anyMatch(
                failure -> failure.contains("every expected item must declare at least one [C] field")));
    }

    @Test
    void rejectsConditionFlagOutsideResponseListElement() {
        Map<String, Object> matchingRoot = new LinkedHashMap<>();
        matchingRoot.put("id", 123);
        matchingRoot.put("status", "ok");
        assertConditionFlagRejected(matchingRoot, "com/just/test/verifier/result/flag-c-map", "id[C]");

        Map<String, Object> user = new LinkedHashMap<>();
        user.put("id", 123);
        Map<String, Object> matchingNested = new LinkedHashMap<>();
        matchingNested.put("status", "ok");
        matchingNested.put("user", user);
        assertConditionFlagRejected(matchingNested, "com/just/test/verifier/result/flag-c-nested", "id[C]");

        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("code", "abc");
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", 1);
        item.put("name", "first");
        item.put("profile", profile);
        assertConditionFlagRejected(Collections.singletonList(item),
                "com/just/test/verifier/result/flag-c-nested-in-list", "code[C]");
    }

    @Test
    void rejectsNestedBareFlagInEitherOrder() {
        Map<String, Object> actual = new LinkedHashMap<>();
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("status", "wrong");
        actual.put("nested", nested);

        for (String casePath : Arrays.asList(
                "com/just/test/verifier/result/flag-n-first",
                "com/just/test/verifier/result/flag-n-last")) {
            IllegalArgumentException failure = org.junit.jupiter.api.Assertions.assertThrows(
                    IllegalArgumentException.class, () -> ResultVerifier.verify(actual, casePath));
            assertTrue(failure.getMessage().contains("nested bare flag [N]"));
        }
    }

    @Test
    void rejectsLowercaseCnInsteadOfExactMatch() {
        Map<String, Object> actual = new LinkedHashMap<>();
        actual.put("status", "ready");

        String casePath = "com/just/test/verifier/result/flag-cn";
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> ResultVerifier.verify(actual, casePath));
        assertUnknownFlag(error, "status", "cn", casePath + "/response.yaml", RESPONSE_FLAGS);
    }

    @Test
    void rejectsMisspelledAndWrongStageResponseFlags() {
        assertUnknownResponse("com/just/test/verifier/result/flag-cc", "name", "CC");
        assertUnknownResponse("com/just/test/verifier/result/flag-stage-cn", "id", "CN");
        assertUnknownResponse("com/just/test/verifier/result/flag-cc-key", "[CC]", "CC");
    }

    @Test
    void matchesYamlIntegerAndNumericStringToBigDecimalScale() {
        Map<String, Object> actual = new LinkedHashMap<>();
        actual.put("amount", new BigDecimal("100.00"));
        actual.put("quoted", new BigDecimal("100.00"));

        List<String> failures = ResultVerifier.verify(actual,
                "com/just/test/verifier/result/decimal-scale");

        assertTrue(failures.isEmpty(), failures.toString());
    }

    @Test
    void rejectsBigDecimalThatDiffersAfterScaleNormalization() {
        Map<String, Object> actual = new LinkedHashMap<>();
        actual.put("amount", new BigDecimal("100.01"));
        actual.put("quoted", new BigDecimal("100.00"));

        List<String> failures = ResultVerifier.verify(actual,
                "com/just/test/verifier/result/decimal-scale");

        assertEquals(1, failures.size(), failures.toString());
        String failure = failures.get(0);
        assertTrue(failure.contains("result.amount"), failure);
        assertTrue(failure.contains("<100>"), failure);
        assertTrue(failure.contains("<100.01>"), failure);
    }

    @Test
    void keepsIntegerAndDoubleOnExactStrings() {
        Map<String, Object> actual = new LinkedHashMap<>();
        actual.put("count", Double.valueOf("100.0"));

        List<String> failures = ResultVerifier.verify(actual,
                "com/just/test/verifier/result/integer-double");

        assertTrue(failures.stream().anyMatch(failure ->
                failure.contains("result.count")
                        && failure.contains("<100>")
                        && failure.contains("<100.0>")), failures.toString());
    }

    @Test
    void matchesBareYamlTimestampAsTheSameString() {
        Object parsed = DataSetLoader.parseYamlRaw(
                "com/just/test/verifier/result/timestamp-string", "response.yaml");
        assertTrue(parsed instanceof Map, String.valueOf(parsed));
        Object createdAt = ((Map<?, ?>) parsed).get("createdAt");
        assertEquals("2026-11-13 10:00:00", createdAt);
        assertEquals(String.class, createdAt.getClass());

        Map<String, Object> actual = new LinkedHashMap<>();
        actual.put("createdAt", "2026-11-13 10:00:00");
        List<String> failures = ResultVerifier.verify(actual,
                "com/just/test/verifier/result/timestamp-string");

        assertTrue(failures.isEmpty(), failures.toString());
    }

    @Test
    void comparesGetterlessPojoThroughMapAndList() {
        GetterlessRow row = new GetterlessRow("alpha", 3);

        List<String> asMap = ResultVerifier.verify(row,
                "com/just/test/verifier/result/getterless-map");
        assertTrue(asMap.isEmpty(), asMap.toString());

        // Arrays.asList 已是 List，元素走 toMap。数组不是 List，整段走 toList。
        String listCase = "com/just/test/verifier/result/getterless-list";
        List<String> asList = ResultVerifier.verify(Arrays.asList(row), listCase);
        List<String> asArray = ResultVerifier.verify(new GetterlessRow[] {row}, listCase);

        assertTrue(asList.isEmpty(), asList.toString());
        assertTrue(asArray.isEmpty(), asArray.toString());
    }

    private static void assertConditionFlagRejected(Object actual, String casePath, String key) {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> ResultVerifier.verify(actual, casePath));
        String message = failure.getMessage();
        assertTrue(message.contains(casePath + "/response.yaml"), message);
        assertTrue(message.contains("[C] is only valid on a response List element"), message);
        assertTrue(message.contains(key), message);
    }

    private static void assertUnknownResponse(String casePath, String field, String flag) {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> ResultVerifier.verify(new LinkedHashMap<String, Object>(), casePath));
        assertUnknownFlag(error, field, flag, casePath + "/response.yaml", RESPONSE_FLAGS);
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

    @Test
    void comparesNestedListsByStructureAndInnerConditionKeys() {
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("name", "second");
        second.put("id", 2);
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("name", "first");
        first.put("id", 1);

        List<String> failures = ResultVerifier.verify(
                Collections.singletonList(Arrays.asList(second, first)),
                "com/just/test/verifier/result/list-of-list");

        assertTrue(failures.isEmpty(), failures.toString());
    }

    @Test
    void nestedListTypeMismatchNamesThePath() {
        List<String> failures = ResultVerifier.verify(
                Collections.singletonList("not-a-list"),
                "com/just/test/verifier/result/list-of-list");

        assertTrue(failures.stream().anyMatch(failure ->
                failure.contains("result[0]") && failure.contains("expected List")), failures.toString());
    }

    @Test
    void explicitTopLevelNullAssertsANullResultAndAMissingFileSkips() {
        List<String> unexpected = ResultVerifier.verify("unexpected",
                "com/just/test/verifier/result/top-null");
        assertTrue(unexpected.stream().anyMatch(failure -> failure.contains("expected null")),
                unexpected.toString());
        assertTrue(ResultVerifier.verify(null, "com/just/test/verifier/result/top-null").isEmpty());

        List<String> tilde = ResultVerifier.verify("unexpected",
                "com/just/test/verifier/result/top-tilde");
        assertTrue(tilde.stream().anyMatch(failure -> failure.contains("expected null")), tilde.toString());

        assertTrue(ResultVerifier.verify("unexpected",
                "com/just/test/verifier/result/top-absent").isEmpty());

        IllegalArgumentException empty = assertThrows(IllegalArgumentException.class, () ->
                ResultVerifier.verify(null, "com/just/test/verifier/result/top-empty"));
        assertTrue(empty.getMessage().contains("present but empty"), empty.getMessage());
        assertTrue(empty.getMessage().contains("top-empty/response.yaml"), empty.getMessage());

        IllegalArgumentException comment = assertThrows(IllegalArgumentException.class, () ->
                ResultVerifier.verify("unexpected", "com/just/test/verifier/result/top-comment"));
        assertTrue(comment.getMessage().contains("present but empty"), comment.getMessage());
    }

    @Test
    void rootEmptyObjectRequiresAMappingAndKeepsNestedAndFlagSemantics() {
        String emptyObject = "com/just/test/verifier/result/top-empty-object";

        List<String> nullResult = ResultVerifier.verify(null, emptyObject);
        assertTrue(nullResult.stream().anyMatch(failure ->
                failure.contains("actual is null")), nullResult.toString());

        List<String> scalar = ResultVerifier.verify("unexpected", emptyObject);
        assertTrue(scalar.stream().anyMatch(failure ->
                failure.contains("expected a mapping")), scalar.toString());

        List<String> number = ResultVerifier.verify(Integer.valueOf(7), emptyObject);
        assertTrue(number.stream().anyMatch(failure ->
                failure.contains("expected a mapping")), number.toString());

        List<String> bool = ResultVerifier.verify(Boolean.TRUE, emptyObject);
        assertTrue(bool.stream().anyMatch(failure ->
                failure.contains("expected a mapping")), bool.toString());

        List<String> list = ResultVerifier.verify(Collections.singletonList("ok"), emptyObject);
        assertTrue(list.stream().anyMatch(failure ->
                failure.contains("expected a mapping")), list.toString());

        assertTrue(ResultVerifier.verify(new LinkedHashMap<String, Object>(), emptyObject).isEmpty());
        Map<String, Object> filled = new LinkedHashMap<String, Object>();
        filled.put("extra", "ignored");
        assertTrue(ResultVerifier.verify(filled, emptyObject).isEmpty());
        assertTrue(ResultVerifier.verify(new GetterlessRow("alpha", 3), emptyObject).isEmpty());

        String nested = "com/just/test/verifier/result/nested-empty-object";
        Map<String, Object> nestedNull = new LinkedHashMap<String, Object>();
        nestedNull.put("child", null);
        assertFalse(ResultVerifier.verify(nestedNull, nested).isEmpty());
        Map<String, Object> nestedScalar = new LinkedHashMap<String, Object>();
        nestedScalar.put("child", "x");
        assertFalse(ResultVerifier.verify(nestedScalar, nested).isEmpty());
        Map<String, Object> nestedList = new LinkedHashMap<String, Object>();
        nestedList.put("child", Collections.singletonList("x"));
        assertFalse(ResultVerifier.verify(nestedList, nested).isEmpty());
        Map<String, Object> nestedMap = new LinkedHashMap<String, Object>();
        nestedMap.put("child", new LinkedHashMap<String, Object>());
        assertTrue(ResultVerifier.verify(nestedMap, nested).isEmpty());

        String listCase = "com/just/test/verifier/result/list-empty-object";
        assertFalse(ResultVerifier.verify(Collections.singletonList(null), listCase).isEmpty());
        assertFalse(ResultVerifier.verify(Collections.singletonList("x"), listCase).isEmpty());
        assertFalse(ResultVerifier.verify(
                Collections.singletonList(Collections.singletonList("x")), listCase).isEmpty());
        assertTrue(ResultVerifier.verify(
                Collections.singletonList(new LinkedHashMap<String, Object>()), listCase).isEmpty());

        assertTrue(ResultVerifier.verify("ok", "com/just/test/verifier/result/bare-n").isEmpty());
        assertTrue(ResultVerifier.verify(java.sql.Timestamp.valueOf("2026-11-13 10:00:00"),
                "com/just/test/verifier/result/bare-regex").isEmpty());
        assertTrue(ResultVerifier.verify("{\"ok\":true}",
                "com/just/test/verifier/result/bare-json").isEmpty());
        assertTrue(ResultVerifier.verify(java.time.Instant.now(),
                "com/just/test/verifier/result/bare-date").isEmpty());
        assertTrue(ResultVerifier.verify(null, "com/just/test/verifier/result/top-null").isEmpty());
        assertTrue(ResultVerifier.verify("unexpected",
                "com/just/test/verifier/result/top-absent").isEmpty());
    }

    @Test
    void missingNullResponseFieldFailsAndPresentNullPasses() {
        Map<String, Object> presentOnly = new LinkedHashMap<>();
        presentOnly.put("present", "value");
        presentOnly.put("extra", "ignored");

        List<String> missing = ResultVerifier.verify(presentOnly,
                "com/just/test/verifier/result/missing-null");
        assertTrue(missing.stream().anyMatch(failure -> failure.contains("result.optional")), missing.toString());

        Map<String, Object> presentNull = new LinkedHashMap<>();
        presentNull.put("optional", null);
        presentNull.put("present", "value");
        assertTrue(ResultVerifier.verify(presentNull,
                "com/just/test/verifier/result/missing-null").isEmpty());
        assertTrue(ResultVerifier.verify(presentOnly,
                "com/just/test/verifier/result/skip-null").isEmpty());

        Map<String, Object> child = new LinkedHashMap<>();
        child.put("present", "value");
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("child", child);
        List<String> nestedMissing = ResultVerifier.verify(nested,
                "com/just/test/verifier/result/missing-null-nested");
        assertTrue(nestedMissing.stream().anyMatch(failure ->
                failure.contains("result.child.optional")), nestedMissing.toString());

        Map<String, Object> element = new LinkedHashMap<>();
        element.put("id", 1);
        List<String> listMissing = ResultVerifier.verify(Collections.singletonList(element),
                "com/just/test/verifier/result/missing-null-list");
        assertTrue(listMissing.stream().anyMatch(failure ->
                failure.contains("result[0].optional")), listMissing.toString());

        List<String> jsonMissing = ResultVerifier.verify(presentOnly,
                "com/just/test/verifier/result/missing-null-json");
        assertTrue(jsonMissing.stream().anyMatch(failure ->
                failure.contains("result.payload")), jsonMissing.toString());

        Map<String, Object> jsonNull = new LinkedHashMap<>();
        jsonNull.put("payload", null);
        assertTrue(ResultVerifier.verify(jsonNull,
                "com/just/test/verifier/result/missing-null-json").isEmpty());
    }

    @Test
    void keepsPresentNullOnPojoFieldsAndStillRejectsMissingMapKeys() {
        NullableRow row = new NullableRow(null, "value");
        List<String> pojo = ResultVerifier.verify(row, "com/just/test/verifier/result/missing-null");
        assertTrue(pojo.isEmpty(), pojo.toString());

        String listCase = "com/just/test/verifier/result/pojo-null-list";
        List<String> asList = ResultVerifier.verify(Collections.singletonList(row), listCase);
        List<String> asArray = ResultVerifier.verify(new NullableRow[] {row}, listCase);
        assertTrue(asList.isEmpty(), asList.toString());
        assertTrue(asArray.isEmpty(), asArray.toString());

        Map<String, Object> wrapped = new LinkedHashMap<>();
        wrapped.put("payload", new NullableBean(null, "value"));
        List<String> json = ResultVerifier.verify(wrapped, "com/just/test/verifier/result/pojo-null-json");
        assertTrue(json.isEmpty(), json.toString());

        Map<String, Object> missingKey = new LinkedHashMap<>();
        missingKey.put("present", "value");
        List<String> missing = ResultVerifier.verify(missingKey, "com/just/test/verifier/result/missing-null");
        assertTrue(missing.stream().anyMatch(failure ->
                failure.contains("[result.optional]: missing field")), missing.toString());
    }

    @Test
    void jsonFlagMatchesPojoElementsInsideListAndMap() {
        String path = "com/just/test/verifier/result/json-pojo-collections";
        Map<String, Payload> pojoMap = new LinkedHashMap<>();
        pojoMap.put("item", new Payload(1, "x"));
        Map<String, Object> bag = new LinkedHashMap<>();
        bag.put("a", 1.0d);
        bag.put("b", "x");
        bag.put("n", null);

        Map<String, Object> actual = new LinkedHashMap<>();
        actual.put("pojoList", Arrays.asList(new Payload(1, "x")));
        actual.put("pojoMap", pojoMap);
        actual.put("items", Arrays.asList(1, "x", true));
        actual.put("bag", bag);
        actual.put("pojoNullList", Arrays.asList(new NullableBean(null, "value")));

        List<String> matched = ResultVerifier.verify(actual, path);
        assertTrue(matched.isEmpty(), matched.toString());

        actual.put("pojoList", Arrays.asList(new Payload(1, "y")));
        List<String> mismatch = ResultVerifier.verify(actual, path);
        assertTrue(mismatch.stream().anyMatch(failure ->
                failure.contains("[result.pojoList]") && failure.contains("[J]")), mismatch.toString());
    }

    private static Map<String, Object> item(int id, String name) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", id);
        item.put("name", name);
        return item;
    }

    private static final class GetterlessRow {
        private final String name;
        private final int qty;

        private GetterlessRow(String name, int qty) {
            this.name = name;
            this.qty = qty;
        }
    }

    /** 没有 getter。toMap / toList 必须靠字段序列化才能看见 optional。 */
    private static final class NullableRow {
        private final String optional;
        private final String present;

        private NullableRow(String optional, String present) {
            this.optional = optional;
            this.present = present;
        }
    }

    /** [J] 对普通对象走 getter 序列化，null 返回值也要写进 JSON。 */
    private static final class NullableBean {
        private final String optional;
        private final String present;

        private NullableBean(String optional, String present) {
            this.optional = optional;
            this.present = present;
        }

        public String getOptional() {
            return optional;
        }

        public String getPresent() {
            return present;
        }
    }

    /** [J] 对 List / Map 里的普通对象走 getter 序列化，和顶层 POJO 同一套字段名。 */
    private static final class Payload {
        private final int a;
        private final String b;

        private Payload(int a, String b) {
            this.a = a;
            this.b = b;
        }

        public int getA() {
            return a;
        }

        public String getB() {
            return b;
        }
    }
}
