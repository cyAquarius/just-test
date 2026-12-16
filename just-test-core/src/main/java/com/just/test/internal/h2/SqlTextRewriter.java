package com.just.test.internal.h2;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** SQL 文本的轻量级词法改写，只处理字符串、标识符和注释之外的函数调用。 */
final class SqlTextRewriter {

    private static final Set<String> STRING_FUNCTIONS = new HashSet<>(Arrays.asList(
            "REPLACE", "CONCAT", "CONCAT_WS", "INSERT", "LOCATE", "INSTR", "POSITION",
            "SUBSTRING_INDEX"));

    private SqlTextRewriter() {
    }

    static String rewriteIfFunctions(String sql) {
        if (sql == null || sql.isEmpty()) {
            return sql;
        }
        if (!containsFunctionIgnoreCase(sql, "IF")) {
            return sql;
        }
        StringBuilder result = new StringBuilder(sql.length());
        int index = 0;
        while (index < sql.length()) {
            char current = sql.charAt(index);
            if (current == '\'' || current == '"' || current == '`') {
                index = appendQuoted(sql, index, current, result, false);
            } else if (startsLineComment(sql, index)) {
                index = appendLineComment(sql, index, result);
            } else if (startsBlockComment(sql, index)) {
                index = appendBlockComment(sql, index, result);
            } else if (matchesFunction(sql, index, "IF")) {
                result.append("CASEWHEN");
                index += 2;
            } else {
                result.append(current);
                index++;
            }
        }
        return result.toString();
    }

    static String rewriteDateFormatFunctions(String sql) {
        if (sql == null || sql.isEmpty()) {
            return sql;
        }
        if (!containsIgnoreCase(sql, "DATE_FORMAT")) {
            return sql;
        }
        StringBuilder result = new StringBuilder(sql.length());
        int index = 0;
        while (index < sql.length()) {
            char current = sql.charAt(index);
            if (current == '\'' || current == '"' || current == '`') {
                index = appendQuoted(sql, index, current, result, false);
            } else if (startsLineComment(sql, index)) {
                index = appendLineComment(sql, index, result);
            } else if (startsBlockComment(sql, index)) {
                index = appendBlockComment(sql, index, result);
            } else if (matchesFunction(sql, index, "DATE_FORMAT")) {
                int nextIndex = appendDateFormatFunction(sql, index, result);
                if (nextIndex > index) {
                    index = nextIndex;
                } else {
                    index = appendUnchangedDateFormatFunction(sql, index, result);
                }
            } else {
                result.append(current);
                index++;
            }
        }
        return result.toString();
    }

    static String rewriteDoubleQuotedLiterals(String sql) {
        if (sql == null || sql.isEmpty()) {
            return sql;
        }
        if (!containsIgnoreCase(sql, "\"")) {
            return sql;
        }
        StringBuilder result = new StringBuilder(sql.length());
        Deque<Boolean> stringFunctionScopes = new ArrayDeque<>();
        Deque<Boolean> inListScopes = new ArrayDeque<>();
        boolean pendingStringFunction = false;
        boolean pendingNot = false;
        boolean pendingLike = false;
        boolean pendingIn = false;
        int index = 0;
        while (index < sql.length()) {
            char current = sql.charAt(index);
            boolean inStringFunction = !stringFunctionScopes.isEmpty() && stringFunctionScopes.peek();
            boolean inInList = !inListScopes.isEmpty() && inListScopes.peek();
            if (current == '\'') {
                index = appendQuoted(sql, index, current, result, false);
                pendingStringFunction = false;
                pendingNot = false;
                pendingLike = false;
                pendingIn = false;
            } else if (current == '`') {
                index = appendQuoted(sql, index, current, result, false);
                pendingStringFunction = false;
                pendingNot = false;
                pendingLike = false;
                pendingIn = false;
            } else if (current == '"') {
                boolean convert = inStringFunction
                        || followsComparisonOperator(sql, index)
                        || pendingLike
                        || (inInList && followsInListSeparator(sql, index));
                index = appendQuoted(sql, index, current, result, convert);
                pendingStringFunction = false;
                pendingNot = false;
                pendingLike = false;
                pendingIn = false;
            } else if (startsLineComment(sql, index)) {
                index = appendLineComment(sql, index, result);
            } else if (startsBlockComment(sql, index)) {
                index = appendBlockComment(sql, index, result);
            } else if (isIdentifierStart(current)) {
                int end = index + 1;
                while (end < sql.length() && isIdentifierPart(sql.charAt(end))) {
                    end++;
                }
                String identifier = sql.substring(index, end);
                result.append(identifier);
                String upper = identifier.toUpperCase(Locale.ROOT);
                boolean likeFamily = isLikeFamily(upper);
                boolean inOperator = "IN".equals(upper);
                if (pendingNot && (likeFamily || inOperator)) {
                    pendingLike = likeFamily;
                    pendingIn = inOperator;
                    pendingNot = false;
                } else {
                    pendingLike = likeFamily;
                    pendingIn = inOperator;
                    pendingNot = "NOT".equals(upper);
                }
                pendingStringFunction = STRING_FUNCTIONS.contains(upper);
                index = end;
            } else if (current == '(') {
                stringFunctionScopes.push(inStringFunction || pendingStringFunction);
                inListScopes.push(pendingIn && !opensSubquery(sql, index));
                result.append(current);
                pendingStringFunction = false;
                pendingNot = false;
                pendingLike = false;
                pendingIn = false;
                index++;
            } else if (current == ')') {
                if (!stringFunctionScopes.isEmpty()) {
                    stringFunctionScopes.pop();
                }
                if (!inListScopes.isEmpty()) {
                    inListScopes.pop();
                }
                result.append(current);
                pendingStringFunction = false;
                pendingNot = false;
                pendingLike = false;
                pendingIn = false;
                index++;
            } else {
                result.append(current);
                if (!Character.isWhitespace(current)) {
                    pendingStringFunction = false;
                    pendingNot = false;
                    pendingLike = false;
                    pendingIn = false;
                }
                index++;
            }
        }
        return result.toString();
    }

    private static int appendDateFormatFunction(String sql, int functionIndex, StringBuilder result) {
        int functionEnd = functionIndex + "DATE_FORMAT".length();
        int openParenthesis = skipWhitespace(sql, functionEnd, sql.length());
        if (openParenthesis >= sql.length() || sql.charAt(openParenthesis) != '(') {
            return -1;
        }

        int closeParenthesis = findMatchingParenthesis(sql, openParenthesis);
        if (closeParenthesis < 0) {
            return -1;
        }
        int comma = findTopLevelComma(sql, openParenthesis + 1, closeParenthesis);
        if (comma < 0) {
            return -1;
        }

        int firstArgumentStart = skipWhitespace(sql, openParenthesis + 1, comma);
        int firstArgumentEnd = trimWhitespace(sql, firstArgumentStart, comma);
        int formatStart = skipWhitespace(sql, comma + 1, closeParenthesis);
        int formatEnd = trimWhitespace(sql, formatStart, closeParenthesis);

        result.append("FORMATDATETIME");
        result.append(sql, functionEnd, openParenthesis + 1);
        if (isSingleQuotedLiteral(sql, firstArgumentStart, firstArgumentEnd)) {
            result.append(sql, openParenthesis + 1, firstArgumentStart);
            result.append("CAST(");
            result.append(sql, firstArgumentStart, firstArgumentEnd);
            result.append(" AS TIMESTAMP)");
            result.append(sql, firstArgumentEnd, comma);
        } else {
            result.append(rewriteDateFormatFunctions(sql.substring(openParenthesis + 1, comma)));
        }
        result.append(sql, comma, formatStart);
        if (isSingleQuotedLiteral(sql, formatStart, formatEnd)) {
            appendRewrittenDateFormatPattern(result,
                    unescapeQuotedLiteral(sql, formatStart, formatEnd, '\''));
        } else if (isQuotedLiteral(sql, formatStart, formatEnd, '"')) {
            appendRewrittenDateFormatPattern(result,
                    unescapeQuotedLiteral(sql, formatStart, formatEnd, '"'));
        } else {
            throw new IllegalArgumentException("[JustTest] DATE_FORMAT requires a literal format argument: "
                    + sql.substring(formatStart, formatEnd));
        }
        result.append(sql, formatEnd, closeParenthesis + 1);
        return closeParenthesis + 1;
    }

    private static int appendUnchangedDateFormatFunction(String sql, int functionIndex,
                                                         StringBuilder result) {
        int functionEnd = functionIndex + "DATE_FORMAT".length();
        int openParenthesis = skipWhitespace(sql, functionEnd, sql.length());
        if (openParenthesis < sql.length() && sql.charAt(openParenthesis) == '(') {
            int closeParenthesis = findMatchingParenthesis(sql, openParenthesis);
            if (closeParenthesis >= 0) {
                result.append(sql, functionIndex, closeParenthesis + 1);
                return closeParenthesis + 1;
            }
        }
        result.append(sql, functionIndex, sql.length());
        return sql.length();
    }

    private static int findMatchingParenthesis(String sql, int openParenthesis) {
        int depth = 1;
        int index = openParenthesis + 1;
        while (index < sql.length()) {
            char current = sql.charAt(index);
            if (current == '\'' || current == '"' || current == '`') {
                index = skipQuoted(sql, index, current);
            } else if (startsLineComment(sql, index)) {
                index = skipLineComment(sql, index);
            } else if (startsBlockComment(sql, index)) {
                index = skipBlockComment(sql, index);
            } else if (current == '(') {
                depth++;
                index++;
            } else if (current == ')') {
                depth--;
                if (depth == 0) {
                    return index;
                }
                index++;
            } else {
                index++;
            }
        }
        return -1;
    }

    private static int findTopLevelComma(String sql, int start, int end) {
        int depth = 0;
        int index = start;
        while (index < end) {
            char current = sql.charAt(index);
            if (current == '\'' || current == '"' || current == '`') {
                index = skipQuoted(sql, index, current);
            } else if (startsLineComment(sql, index)) {
                index = skipLineComment(sql, index);
            } else if (startsBlockComment(sql, index)) {
                index = skipBlockComment(sql, index);
            } else if (current == '(') {
                depth++;
                index++;
            } else if (current == ')') {
                depth--;
                index++;
            } else if (current == ',' && depth == 0) {
                return index;
            } else {
                index++;
            }
        }
        return -1;
    }

    private static int skipWhitespace(String sql, int start, int end) {
        int index = start;
        while (index < end && Character.isWhitespace(sql.charAt(index))) {
            index++;
        }
        return index;
    }

    private static int trimWhitespace(String sql, int start, int end) {
        int index = end;
        while (index > start && Character.isWhitespace(sql.charAt(index - 1))) {
            index--;
        }
        return index;
    }

    private static boolean isSingleQuotedLiteral(String sql, int start, int end) {
        return isQuotedLiteral(sql, start, end, '\'');
    }

    private static boolean isQuotedLiteral(String sql, int start, int end, char quote) {
        return start < end && sql.charAt(start) == quote
                && skipQuoted(sql, start, quote) == end;
    }

    private static String unescapeQuotedLiteral(String sql, int start, int end, char quote) {
        StringBuilder result = new StringBuilder(end - start - 2);
        int index = start + 1;
        while (index < end - 1) {
            char current = sql.charAt(index);
            if (current == quote && index + 1 < end - 1
                    && sql.charAt(index + 1) == quote) {
                result.append(quote);
                index += 2;
            } else if (current == '\\' && index + 1 < end - 1
                    && sql.charAt(index + 1) == quote) {
                result.append(quote);
                index += 2;
            } else {
                result.append(current);
                index++;
            }
        }
        return result.toString();
    }

    private static void appendSqlStringLiteral(StringBuilder result, String value) {
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            if (current == '\'') {
                result.append("''");
            } else {
                result.append(current);
            }
        }
    }

    private static int skipQuoted(String sql, int index, char quote) {
        index++;
        while (index < sql.length()) {
            if (sql.charAt(index) == '\\' && index + 1 < sql.length()) {
                index += 2;
                continue;
            }
            if (sql.charAt(index) == quote) {
                if (index + 1 < sql.length() && sql.charAt(index + 1) == quote) {
                    index += 2;
                    continue;
                }
                return index + 1;
            }
            index++;
        }
        return index;
    }

    private static int skipLineComment(String sql, int index) {
        while (index < sql.length()) {
            char current = sql.charAt(index++);
            if (current == '\n' || current == '\r') {
                break;
            }
        }
        return index;
    }

    private static int skipBlockComment(String sql, int index) {
        index += 2;
        while (index < sql.length()) {
            if (index + 1 < sql.length() && sql.charAt(index) == '*' && sql.charAt(index + 1) == '/') {
                return index + 2;
            }
            index++;
        }
        return index;
    }

    private static void appendRewrittenDateFormatPattern(StringBuilder result, String pattern) {
        result.append('\'');
        String rewritten = rewriteDateFormatPattern(pattern);
        appendSqlStringLiteral(result, rewritten);
        result.append('\'');
        for (int index = 0; index + 1 < pattern.length(); index++) {
            if (pattern.charAt(index) == '%' && pattern.charAt(++index) == 'M') {
                result.append(", 'en'");
                break;
            }
        }
    }

    /**
     * H2 {@code FORMATDATETIME} 使用 {@code DateTimeFormatter}。
     * 非说明符片段一律加引号，内部单引号双写。数字、符号和中文加引号不改变结果，
     * 同时覆盖 #、{、} 这类保留字符。
     */
    private static String rewriteDateFormatPattern(String pattern) {
        StringBuilder result = new StringBuilder(pattern.length());
        StringBuilder literal = new StringBuilder();
        int index = 0;
        while (index < pattern.length()) {
            char current = pattern.charAt(index);
            if (current == '%') {
                if (index + 1 >= pattern.length()) {
                    throw unsupportedDateFormatSpecifier(pattern, "%");
                }
                char specifier = pattern.charAt(index + 1);
                if (specifier == '%') {
                    literal.append('%');
                } else {
                    String mapped = dateFormatPatternToken(specifier);
                    if (mapped == null) {
                        throw unsupportedDateFormatSpecifier(pattern, "%" + specifier);
                    }
                    appendDateFormatLiteral(result, literal);
                    result.append(mapped);
                }
                index += 2;
            } else {
                literal.append(current);
                index++;
            }
        }
        appendDateFormatLiteral(result, literal);
        return result.toString();
    }

    private static String dateFormatPatternToken(char specifier) {
        switch (specifier) {
            case 'Y':
                return "yyyy";
            case 'y':
                return "yy";
            case 'm':
                return "MM";
            case 'M':
                return "MMMM";
            case 'd':
                return "dd";
            case 'H':
                return "HH";
            case 'h':
                return "hh";
            case 'i':
                return "mm";
            case 's':
            case 'S':
                return "ss";
            case 'T':
                return "HH:mm:ss";
            default:
                return null;
        }
    }

    private static void appendDateFormatLiteral(StringBuilder result, StringBuilder literal) {
        if (literal.length() == 0) {
            return;
        }
        result.append('\'');
        for (int index = 0; index < literal.length(); index++) {
            char current = literal.charAt(index);
            if (current == '\'') {
                result.append("''");
            } else {
                result.append(current);
            }
        }
        result.append('\'');
        literal.setLength(0);
    }

    private static IllegalArgumentException unsupportedDateFormatSpecifier(String pattern, String specifier) {
        return new IllegalArgumentException("[JustTest] Unsupported DATE_FORMAT specifier " + specifier
                + " in format '" + pattern + "'");
    }

    private static boolean containsIgnoreCase(String text, String token) {
        int limit = text.length() - token.length();
        for (int index = 0; index <= limit; index++) {
            if (text.regionMatches(true, index, token, 0, token.length())) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsFunctionIgnoreCase(String text, String functionName) {
        int limit = text.length() - functionName.length();
        for (int index = 0; index <= limit; index++) {
            if (matchesFunction(text, index, functionName)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesFunction(String sql, int index, String functionName) {
        int end = index + functionName.length();
        if (end > sql.length() || !sql.regionMatches(true, index, functionName, 0, functionName.length())) {
            return false;
        }
        if (index > 0 && isIdentifierPart(sql.charAt(index - 1))) {
            return false;
        }
        if (end < sql.length() && isIdentifierPart(sql.charAt(end))) {
            return false;
        }
        while (end < sql.length() && Character.isWhitespace(sql.charAt(end))) {
            end++;
        }
        return end < sql.length() && sql.charAt(end) == '(';
    }

    private static boolean followsComparisonOperator(String sql, int quoteIndex) {
        int index = quoteIndex - 1;
        while (index >= 0 && Character.isWhitespace(sql.charAt(index))) {
            index--;
        }
        if (index < 0) {
            return false;
        }
        char current = sql.charAt(index);
        if (current == '=') {
            return true;
        }
        return current == '!' || current == '<'
                || (current == '>' && (index == 0 || sql.charAt(index - 1) != '-'));
    }

    private static boolean isLikeFamily(String upperIdentifier) {
        return "LIKE".equals(upperIdentifier)
                || "REGEXP".equals(upperIdentifier)
                || "RLIKE".equals(upperIdentifier);
    }

    /**
     * {@code IN (} 后面如果是子查询，括号内的双引号列名不能改成字面量。
     * 额外包一层括号、以及空白和注释，仍然算子查询。嵌套的值列表不受影响。
     */
    private static boolean opensSubquery(String sql, int openParenIndex) {
        int index = skipIgnorable(sql, openParenIndex + 1);
        while (index < sql.length() && sql.charAt(index) == '(') {
            index = skipIgnorable(sql, index + 1);
        }
        return startsKeyword(sql, index, "SELECT") || startsKeyword(sql, index, "WITH");
    }

    private static int skipIgnorable(String sql, int index) {
        while (index < sql.length()) {
            if (Character.isWhitespace(sql.charAt(index))) {
                index++;
                continue;
            }
            if (startsLineComment(sql, index)) {
                index += sql.charAt(index) == '#' ? 1 : 2;
                while (index < sql.length() && sql.charAt(index) != '\n' && sql.charAt(index) != '\r') {
                    index++;
                }
                continue;
            }
            if (startsBlockComment(sql, index)) {
                index += 2;
                while (index + 1 < sql.length()
                        && !(sql.charAt(index) == '*' && sql.charAt(index + 1) == '/')) {
                    index++;
                }
                if (index + 1 < sql.length()) {
                    index += 2;
                } else {
                    index = sql.length();
                }
                continue;
            }
            break;
        }
        return index;
    }

    private static boolean startsKeyword(String sql, int index, String keyword) {
        int end = index + keyword.length();
        if (index < 0 || end > sql.length()
                || !sql.regionMatches(true, index, keyword, 0, keyword.length())) {
            return false;
        }
        if (index > 0 && isIdentifierPart(sql.charAt(index - 1))) {
            return false;
        }
        return end >= sql.length() || !isIdentifierPart(sql.charAt(end));
    }

    /** {@code IN} / {@code NOT IN} 列表里，紧跟 {@code (} 或 {@code ,} 的双引号才是字面量。 */
    private static boolean followsInListSeparator(String sql, int quoteIndex) {
        int index = quoteIndex - 1;
        while (index >= 0 && Character.isWhitespace(sql.charAt(index))) {
            index--;
        }
        if (index < 0) {
            return false;
        }
        char current = sql.charAt(index);
        return current == '(' || current == ',';
    }

    private static int appendQuoted(String sql, int index, char quote,
                                    StringBuilder result, boolean convertDoubleQuote) {
        result.append(convertDoubleQuote ? '\'' : quote);
        index++;
        while (index < sql.length()) {
            char current = sql.charAt(index);
            if (current == quote) {
                if (index + 1 < sql.length() && sql.charAt(index + 1) == quote) {
                    if (convertDoubleQuote) {
                        result.append(quote);
                    } else {
                        result.append(quote).append(quote);
                    }
                    index += 2;
                    continue;
                }
                result.append(convertDoubleQuote ? '\'' : quote);
                return index + 1;
            }
            if (convertDoubleQuote && current == '\'') {
                result.append("''");
            } else {
                result.append(current);
            }
            index++;
        }
        return index;
    }

    private static boolean startsLineComment(String sql, int index) {
        return (sql.charAt(index) == '#' && (index + 1 >= sql.length() || sql.charAt(index + 1) != '{'))
                || (sql.charAt(index) == '-' && index + 1 < sql.length() && sql.charAt(index + 1) == '-');
    }

    private static boolean startsBlockComment(String sql, int index) {
        return sql.charAt(index) == '/' && index + 1 < sql.length() && sql.charAt(index + 1) == '*';
    }

    private static int appendLineComment(String sql, int index, StringBuilder result) {
        while (index < sql.length()) {
            char current = sql.charAt(index++);
            result.append(current);
            if (current == '\n' || current == '\r') {
                break;
            }
        }
        return index;
    }

    private static int appendBlockComment(String sql, int index, StringBuilder result) {
        result.append("/*");
        index += 2;
        while (index < sql.length()) {
            if (index + 1 < sql.length() && sql.charAt(index) == '*' && sql.charAt(index + 1) == '/') {
                result.append("*/");
                return index + 2;
            }
            result.append(sql.charAt(index++));
        }
        return index;
    }

    private static boolean isIdentifierStart(char value) {
        return Character.isLetter(value) || value == '_';
    }

    private static boolean isIdentifierPart(char value) {
        return Character.isLetterOrDigit(value) || value == '_' || value == '$';
    }
}
