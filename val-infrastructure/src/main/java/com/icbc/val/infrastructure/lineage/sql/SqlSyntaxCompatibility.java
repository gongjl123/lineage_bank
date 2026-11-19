package com.icbc.val.infrastructure.lineage.sql;

import java.util.Arrays;
import java.util.regex.Pattern;

/** 仅在解析阶段等价改写宿主 Druid 1.2.16 不支持的 PostgreSQL 语法。 */
final class SqlSyntaxCompatibility {
    private static final Pattern HIVE =
            Pattern.compile("(?i)\\b(OVERWRITE|PARTITION|DISTRIBUTE|SORT|RLIKE|LATERAL)\\b");
    private static final Pattern ZONE =
            Pattern.compile("(?i)\\bAT\\s+TIME\\s+ZONE\\s+('(?:''|[^'])*')");
    private static final Pattern TIMESTAMP = Pattern.compile("(?i)\\bTO_TIMESTAMP\\s*$");
    private static final Pattern DOLLAR = Pattern.compile("\\$(?:[A-Za-z_][A-Za-z_0-9]*)?\\$");

    private SqlSyntaxCompatibility() {}

    static java.util.List<com.alibaba.druid.DbType> dialects(String sql) {
        return HIVE.matcher(sql).find()
                ? java.util.List.of(
                        com.alibaba.druid.DbType.postgresql,
                        com.alibaba.druid.DbType.oracle,
                        com.alibaba.druid.DbType.hive)
                : java.util.List.of(
                        com.alibaba.druid.DbType.postgresql, com.alibaba.druid.DbType.oracle);
    }

    /** 独立的分区子句是常见 JSON 片段，不能按完整 INSERT 语句判断。 */
    static String completePartitionHeader(String sql) {
        if (!sql.stripLeading().regionMatches(true, 0, "INSERT", 0, 6)) {
            return sql;
        }
        String code = codeMask(sql).trim();
        if (!code.matches("(?is)^INSERT\\s+(OVERWRITE|INTO)\\b.*\\bPARTITION\\s*\\(.*\\)\\s*;?$")
                || code.matches("(?is).*\\b(SELECT|WITH|VALUES)\\b.*")) {
            return sql;
        }
        String header = sql.trim().replaceFirst(";\\s*$", "");
        if (codeMask(header).contains(";")) {
            return sql;
        }
        // 此处只为语句头提供 AST；调用方会标记为片段，
        // 不会将补出的 SELECT 值作为来源依据，也不会据此否定字段关系。
        return header + " SELECT 1";
    }

    static String normalizeTimeZone(String sql) {
        if (sql == null || !ZONE.matcher(sql).find()) {
            return sql;
        }
        String result = sql;
        for (int pass = 0; pass < 64; pass++) {
            String mask = codeMask(result);
            var matches = ZONE.matcher(result);
            boolean replaced = false;
            while (matches.find()) {
                if (mask.charAt(matches.start()) == ' ') {
                    continue;
                }
                if (mask.substring(matches.end()).stripLeading().startsWith("::")) {
                    continue;
                }
                int end = precedingCallEnd(mask, matches.start());
                if (end < 0) {
                    continue;
                }
                int call = timestampCallStart(mask, end);
                if (call < 0) {
                    continue;
                }

                String operand = result.substring(call, end + 1);
                result =
                        result.substring(0, call)
                                + "TIMEZONE("
                                + matches.group(1)
                                + ", "
                                + operand
                                + ")"
                                + result.substring(matches.end());
                replaced = true;
                break;
            }
            if (!replaced) {
                break;
            }
        }
        return result;
    }

    private static int precedingCallEnd(String mask, int zoneStart) {
        int end = zoneStart - 1;
        while (end >= 0 && Character.isWhitespace(mask.charAt(end))) {
            end--;
        }
        if (end < 0 || mask.charAt(end) != ')') {
            return -1;
        }
        return end;
    }

    private static int timestampCallStart(String mask, int end) {
                        int start = end;
        int depth = 1;

                        while (--start >= 0 && depth > 0) {
                            if (mask.charAt(start) == ')') {
                                depth++;
                            }
                            if (mask.charAt(start) == '(') {
                                depth--;
                            }
                        }
                        if (depth != 0) {
                            return -1;
                        }
                        // start 位于匹配到的左括号前一个字符。
                        var function = TIMESTAMP.matcher(mask.substring(0, start + 1));
                        if (!function.find()
                                || (function.start() > 0
                                        && ".$_".indexOf(mask.charAt(function.start() - 1)) >= 0)) {
                            return -1;
                        }
        return function.start();
    }

    /** 保留 SQL 代码位置和括号结构；跳过引号内文本、标识符及注释。 */
    private static String codeMask(String sql) {
        char[] mask = sql.toCharArray();
        for (int i = 0; i < sql.length(); ) {
            int start = i;
            char ch = sql.charAt(i);
            if (ch == '\'' || ch == '"' || ch == '`') {
                i = quotedEnd(sql, i, ch);
            } else if (sql.startsWith("--", i)) {
                i = lineCommentEnd(sql, i);
            } else if (sql.startsWith("/*", i)) {
                i = blockCommentEnd(sql, i);
            } else if (ch == '$') {
                var dollar = DOLLAR.matcher(sql);
                dollar.region(i, sql.length());
                if (!dollar.lookingAt()) {
                    i++;
                    continue;
                }
                int close = sql.indexOf(dollar.group(), dollar.end());
                i = close < 0 ? sql.length() : close + dollar.group().length();
            } else {
                i++;
                continue;
            }
            Arrays.fill(mask, start, i, ' ');
        }
        return new String(mask);
    }

    private static int lineCommentEnd(String sql, int index) {
        while (index < sql.length() && sql.charAt(index) != '\n' && sql.charAt(index) != '\r') {
            index++;
        }
        return index;
    }

    private static int blockCommentEnd(String sql, int index) {
        index += 2;
        int depth = 1;
        while (index < sql.length() && depth > 0) {
            if (sql.startsWith("/*", index)) {
                depth++;
                index += 2;
            } else if (sql.startsWith("*/", index)) {
                depth--;
                index += 2;
            } else {
                index++;
            }
        }
        return index;
    }

    private static int quotedEnd(String sql, int index, char quote) {
        index++;
        while (index < sql.length()) {
            char current = sql.charAt(index++);
            if (current == '\\' && index < sql.length()) {
                index++;
                continue;
            }
            if (current == quote) {
                if (index < sql.length() && sql.charAt(index) == quote) {
                    index++;
                    continue;
                }
                break;
            }
        }
        return index;
    }
}
