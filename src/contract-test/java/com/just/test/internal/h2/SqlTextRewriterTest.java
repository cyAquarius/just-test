package com.just.test.internal.h2;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlTextRewriterTest {

    @Test
    void rewritesNestedDateFormatAndRejectsDynamicPatterns() {
        assertEquals("SELECT FORMATDATETIME(COALESCE(FORMATDATETIME(created_at, 'yyyy'), updated_at), 'MM')",
                SqlTextRewriter.rewriteDateFormatFunctions(
                        "SELECT DATE_FORMAT(COALESCE(DATE_FORMAT(created_at, '%Y'), updated_at), '%m')"));
        for (String format : java.util.Arrays.asList("#{fmt}", "CONCAT('%', 'Y')")) {
            IllegalArgumentException failure = org.junit.jupiter.api.Assertions.assertThrows(
                    IllegalArgumentException.class, () -> SqlTextRewriter.rewriteDateFormatFunctions(
                            "SELECT DATE_FORMAT(created_at, " + format + ")"));
            org.junit.jupiter.api.Assertions.assertTrue(failure.getMessage().contains("literal format"));
        }
        assertEquals("status<>'DELETED' AND doc->\"field\" = 'x'",
                SqlTextRewriter.rewriteDoubleQuotedLiterals("status<>\"DELETED\" AND doc->\"field\" = \"x\""));
    }

    @Test
    void returnsOriginalSqlWhenRewriteTokenIsAbsent() {
        String withoutIf = "SELECT enabled FROM sample";
        String withoutDateFormat = "SELECT create_time FROM sample";
        String withoutDoubleQuote = "SELECT name FROM sample";

        assertSame(withoutIf, SqlTextRewriter.rewriteIfFunctions(withoutIf));
        assertSame(withoutDateFormat, SqlTextRewriter.rewriteDateFormatFunctions(withoutDateFormat));
        assertSame(withoutDoubleQuote, SqlTextRewriter.rewriteDoubleQuotedLiterals(withoutDoubleQuote));
    }

    @Test
    void rewritesIfFunctionOnlyInExecutableSql() {
        String sql = "SELECT IF(enabled, 'IF(value)', 0), \"IF(identifier)\", `IF(column)` "
                + "FROM sample /* IF(comment) */ -- IF(line)\nWHERE id = 1";

        assertEquals(
                "SELECT CASEWHEN(enabled, 'IF(value)', 0), \"IF(identifier)\", `IF(column)` "
                        + "FROM sample /* IF(comment) */ -- IF(line)\nWHERE id = 1",
                SqlTextRewriter.rewriteIfFunctions(sql));
    }

    @Test
    void rewritesSpacedIfFunctionAndPreservesWhitespace() {
        String sql = "SELECT IF (enabled, 'yes', 'no') FROM sample";

        assertEquals(
                "SELECT CASEWHEN (enabled, 'yes', 'no') FROM sample",
                SqlTextRewriter.rewriteIfFunctions(sql));
    }

    @Test
    void rewritesDateFormatFunctionCaseInsensitivelyAndPreservesWhitespace() {
        String sql = "SELECT DATE_FORMAT(create_time, '%Y-%m-%d %H:%i:%s'), "
                + "date_format (updated_at, '%y/%m/%d %h:%i:%S') FROM sample";

        assertEquals(
                "SELECT FORMATDATETIME(create_time, 'yyyy''-''MM''-''dd'' ''HH'':''mm'':''ss'), "
                        + "FORMATDATETIME (updated_at, 'yy''/''MM''/''dd'' ''hh'':''mm'':''ss') FROM sample",
                SqlTextRewriter.rewriteDateFormatFunctions(sql));
    }

    @Test
    void rewritesDoubleQuotedDateFormatPatternToSingleQuotedJavaPattern() {
        String sql = "SELECT DATE_FORMAT(create_time, \"%Y-%m-%d\") FROM sample";

        assertEquals(
                "SELECT FORMATDATETIME(create_time, 'yyyy''-''MM''-''dd') FROM sample",
                SqlTextRewriter.rewriteDateFormatFunctions(sql));
    }

    @Test
    void unescapesDoubleQuotedDateFormatPatternQuotes() {
        String sql = "SELECT DATE_FORMAT(create_time, \"%Y-%m-%d \"\"UTC\"\"\") FROM sample";

        assertEquals(
                "SELECT FORMATDATETIME(create_time, 'yyyy''-''MM''-''dd'' \"UTC\"''') FROM sample",
                SqlTextRewriter.rewriteDateFormatFunctions(sql));
    }

    @Test
    void quotesAsciiLiteralTextInDateFormatPattern() {
        String sql = "SELECT DATE_FORMAT(created_at, 'Date: %Y'), DATE_FORMAT(created_at, 'Day %d') "
                + "FROM sample";

        assertEquals(
                "SELECT FORMATDATETIME(created_at, '''Date: ''yyyy'), "
                        + "FORMATDATETIME(created_at, '''Day ''dd') FROM sample",
                SqlTextRewriter.rewriteDateFormatFunctions(sql));
    }

    @Test
    void rewritesMonthNameTimeAndEscapedPercent() {
        String sql = "SELECT DATE_FORMAT(created_at, '%M'), DATE_FORMAT(created_at, '%T'), "
                + "DATE_FORMAT(created_at, '%%'), DATE_FORMAT(created_at, '%% done') FROM sample";

        assertEquals(
                "SELECT FORMATDATETIME(created_at, 'MMMM', 'en'), "
                        + "FORMATDATETIME(created_at, 'HH:mm:ss'), "
                        + "FORMATDATETIME(created_at, '''%'''), "
                        + "FORMATDATETIME(created_at, '''% done''') FROM sample",
                SqlTextRewriter.rewriteDateFormatFunctions(sql));
    }

    @Test
    void quotesSymbolDigitAndCjkDateFormatLiterals() {
        String sql = "SELECT DATE_FORMAT(created_at, '%Y年%m月%d日'), "
                + "DATE_FORMAT(created_at, '{%Y}'), DATE_FORMAT(created_at, '#%Y#'), "
                + "DATE_FORMAT(created_at, '%Y}'), DATE_FORMAT(created_at, '2024-%Y') FROM sample";

        assertEquals(
                "SELECT FORMATDATETIME(created_at, 'yyyy''年''MM''月''dd''日'''), "
                        + "FORMATDATETIME(created_at, '''{''yyyy''}'''), "
                        + "FORMATDATETIME(created_at, '''#''yyyy''#'''), "
                        + "FORMATDATETIME(created_at, 'yyyy''}'''), "
                        + "FORMATDATETIME(created_at, '''2024-''yyyy') FROM sample",
                SqlTextRewriter.rewriteDateFormatFunctions(sql));
    }

    @Test
    void doublesApostrophesInsideDateFormatLiterals() {
        String sql = "SELECT DATE_FORMAT(created_at, 'It''s %Y') FROM sample";

        assertEquals(
                "SELECT FORMATDATETIME(created_at, '''It''''s ''yyyy') FROM sample",
                SqlTextRewriter.rewriteDateFormatFunctions(sql));
    }

    @Test
    void rejectsUnknownDateFormatSpecifierWithOriginalFormat() {
        String format = "Date: %Q";
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () ->
                SqlTextRewriter.rewriteDateFormatFunctions(
                        "SELECT DATE_FORMAT(created_at, '" + format + "') FROM sample"));

        assertTrue(error.getMessage().contains(format));
        assertTrue(error.getMessage().contains("%Q"));

        IllegalArgumentException quoted = assertThrows(IllegalArgumentException.class, () ->
                SqlTextRewriter.rewriteDateFormatFunctions(
                        "SELECT DATE_FORMAT(created_at, 'It''s %Q') FROM sample"));
        assertTrue(quoted.getMessage().contains("It's %Q"));
    }

    @Test
    void rejectsTrailingPercentInDateFormatPattern() {
        String format = "100%";
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () ->
                SqlTextRewriter.rewriteDateFormatFunctions(
                        "SELECT DATE_FORMAT(created_at, '" + format + "') FROM sample"));

        assertTrue(error.getMessage().contains(format));
    }

    @Test
    void doesNotRewriteDateFormatTextInsideQuotesOrComments() {
        String sql = "SELECT 'DATE_FORMAT(create_time, ''%Y-%m-%d'')', "
                + "\"DATE_FORMAT(identifier, '%Y-%m-%d')\", `DATE_FORMAT(column, '%Y-%m-%d')` "
                + "/* DATE_FORMAT(comment, '%Y-%m-%d') */ -- DATE_FORMAT(line, '%Y-%m-%d')\n"
                + "FROM sample";

        assertEquals(sql, SqlTextRewriter.rewriteDateFormatFunctions(sql));
    }

    @Test
    void preservesNestedExpressionAsDateFormatFirstArgument() {
        String sql = "SELECT DATE_FORMAT(COALESCE(create_time, fallback_time), '%Y-%m-%d') "
                + "FROM sample";

        assertEquals(
                "SELECT FORMATDATETIME(COALESCE(create_time, fallback_time), 'yyyy''-''MM''-''dd') "
                        + "FROM sample",
                SqlTextRewriter.rewriteDateFormatFunctions(sql));
    }

    @Test
    void preservesDateFormatCallWithoutTopLevelComma() {
        String sql = "SELECT DATE_FORMAT(expr) FROM sample";

        assertEquals(sql, SqlTextRewriter.rewriteDateFormatFunctions(sql));
    }

    @Test
    void rewritesDoubleQuotedLiteralsInsideConcat() {
        String sql = "SELECT CONCAT(\"a\",\"b\"), concat(\"x\",\"y\"), \"quoted_column\" FROM sample";

        assertEquals(
                "SELECT CONCAT('a','b'), concat('x','y'), \"quoted_column\" FROM sample",
                SqlTextRewriter.rewriteDoubleQuotedLiterals(sql));
    }

    @Test
    void rewritesDoubleQuotedLiteralsOnlyInsideSupportedFunctions() {
        String sql = "SELECT \"quoted_column\", REPLACE(name, \",\", \"O'Reilly\"), \"outside\" FROM sample";

        assertEquals(
                "SELECT \"quoted_column\", REPLACE(name, ',', 'O''Reilly'), \"outside\" FROM sample",
                SqlTextRewriter.rewriteDoubleQuotedLiterals(sql));
    }

    @Test
    void preservesQuotedTextInComments() {
        String sql = "SELECT REPLACE(name, \"a\", \"b\") /* REPLACE(\"x\", \"y\") */";

        assertEquals("SELECT REPLACE(name, 'a', 'b') /* REPLACE(\"x\", \"y\") */",
                SqlTextRewriter.rewriteDoubleQuotedLiterals(sql));
    }

    @Test
    void pinsBackslashQuoteDateFormatAsUnrewritten() {
        // #107 已知限制，钉住当前行为，不是推荐写法：
        // H2 里 \' 是反斜杠加结束引号，扫描却把它当成转义，DATE_FORMAT(d,'x\') 整段漏改写。
        String sql = "SELECT DATE_FORMAT(d,'x\\') FROM sample";

        assertEquals(sql, SqlTextRewriter.rewriteDateFormatFunctions(sql));
    }

    @Test
    void pinsBrokenEscapedDoubleQuoteRewrite() {
        // #107 已知限制，钉住当前行为，不是推荐写法：
        // \" 不会被当成转义，比较右值 "a\"b" 会变成破碎输出 'a\'b"。
        assertEquals("name = 'a\\'b\"",
                SqlTextRewriter.rewriteDoubleQuotedLiterals("name = \"a\\\"b\""));
    }

    @Test
    void rewritesDoubleQuotedLiteralOnRightSideOfComparisonOnly() {
        String sql = "SELECT \"quoted_column\" FROM sample WHERE description != \"historical\" "
                + "AND category = \"A\"";

        assertEquals("SELECT \"quoted_column\" FROM sample WHERE description != 'historical' "
                        + "AND category = 'A'",
                SqlTextRewriter.rewriteDoubleQuotedLiterals(sql));
    }

    @Test
    void rewritesDoubleQuotedLiteralsAfterLikeFamilyAndInLists() {
        assertEquals("SELECT \"name\" FROM t WHERE name LIKE 'abc%' AND id IN ('1','2')",
                SqlTextRewriter.rewriteDoubleQuotedLiterals(
                        "SELECT \"name\" FROM t WHERE name LIKE \"abc%\" AND id IN (\"1\",\"2\")"));
        assertEquals("WHERE name NOT LIKE 'x' AND name NOT REGEXP 'y' AND name NOT RLIKE 'z' "
                        + "AND id NOT IN ('1', '2')",
                SqlTextRewriter.rewriteDoubleQuotedLiterals(
                        "WHERE name NOT LIKE \"x\" AND name NOT REGEXP \"y\" AND name NOT RLIKE \"z\" "
                                + "AND id NOT IN (\"1\", \"2\")"));
        assertEquals("WHERE name rlike '^a' AND id in ('1')",
                SqlTextRewriter.rewriteDoubleQuotedLiterals(
                        "WHERE name rlike \"^a\" AND id in (\"1\")"));
        assertEquals("WHERE id IN (SELECT \"id\" FROM t WHERE name = 'a')",
                SqlTextRewriter.rewriteDoubleQuotedLiterals(
                        "WHERE id IN (SELECT \"id\" FROM t WHERE name = \"a\")"));
        assertEquals("WHERE (a, b) IN (SELECT \"a\", \"b\" FROM sample)",
                SqlTextRewriter.rewriteDoubleQuotedLiterals(
                        "WHERE (a, b) IN (SELECT \"a\", \"b\" FROM sample)"));
        assertEquals("WHERE id NOT IN (SELECT \"a\", \"b\" FROM sample)",
                SqlTextRewriter.rewriteDoubleQuotedLiterals(
                        "WHERE id NOT IN (SELECT \"a\", \"b\" FROM sample)"));
        assertEquals("WHERE id IN (/* hint */ SELECT \"a\", \"b\" FROM t)",
                SqlTextRewriter.rewriteDoubleQuotedLiterals(
                        "WHERE id IN (/* hint */ SELECT \"a\", \"b\" FROM t)"));
        assertEquals("WHERE id IN ((SELECT \"a\", \"b\" FROM t WHERE id IN ('1', '2')))",
                SqlTextRewriter.rewriteDoubleQuotedLiterals(
                        "WHERE id IN ((SELECT \"a\", \"b\" FROM t WHERE id IN (\"1\", \"2\")))"));
        assertEquals("SELECT * FROM t WHERE name BETWEEN \"a\" AND \"b\"",
                SqlTextRewriter.rewriteDoubleQuotedLiterals(
                        "SELECT * FROM t WHERE name BETWEEN \"a\" AND \"b\""));
    }
}
