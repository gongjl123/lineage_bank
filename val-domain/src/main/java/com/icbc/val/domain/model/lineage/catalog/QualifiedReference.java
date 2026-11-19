package com.icbc.val.domain.model.lineage.catalog;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 表标识保留引号内的大小写；字段部分兼容历史 JSON 中的血缘标记。 */
public record QualifiedReference(String catalog, String schema, String table, String column) {
    public static QualifiedReference parse(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("表字段引用不能为空");
        }
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        char quote = 0;
        int columnBoundary = -1;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (quote != 0) {
                current.append(c);
                if (c == quote) {
                    if (i + 1 < value.length() && value.charAt(i + 1) == quote) {
                        current.append(value.charAt(++i));
                    } else {
                        quote = 0;
                    }
                }
            } else if (c == '"' || c == '`' || c == '[') {
                if (!current.toString().isBlank()) {
                    throw new IllegalArgumentException("标识符引号位置不正确：" + value);
                }
                quote = c == '[' ? ']' : c;
                current.append(c);
            } else if (c == '.' && columnBoundary < 0) {
                parts.add(identifier(current.toString()));
                current.setLength(0);
            } else if (c == ':' && i + 1 < value.length() && value.charAt(i + 1) == ':') {
                parts.add(identifier(current.toString()));
                current.setLength(0);
                columnBoundary = parts.size();
                current.append(value.substring(i + 2));
                break;
            } else {
                current.append(c);
            }
        }
        if (quote != 0) {
            throw new IllegalArgumentException("标识符引号未闭合：" + value);
        }
        parts.add(
                columnBoundary < 0
                        ? identifier(current.toString())
                        : fieldReference(current.toString()));
        int tableParts = columnBoundary < 0 ? parts.size() : columnBoundary;
        if (tableParts < 2 || tableParts > 3) {
            throw new IllegalArgumentException("引用需要 schema.table 或 catalog.schema.table：" + value);
        }
        return new QualifiedReference(
                tableParts == 3 ? parts.get(0) : "",
                parts.get(tableParts - 2),
                parts.get(tableParts - 1),
                columnBoundary < 0 ? "" : parts.get(parts.size() - 1));
    }

    /** 历史 JSON 的 :: 后允许保留 *、数字和 COUNT(1) 等表达式。 */
    private static String fieldReference(String value) {
        String input = value.trim();
        if (input.startsWith("\"") || input.startsWith("`") || input.startsWith("[")) {
            return identifier(input);
        }
        if (!input.matches("[^\\s:<>\\p{Cntrl}]+")) {
            throw new IllegalArgumentException("不支持的字段引用：" + value);
        }
        return input.toUpperCase(Locale.ROOT);
    }

    public static String identifier(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("标识符不能为空");
        }
        String input = value.trim();
        char first = input.charAt(0);
        if (first == '"' || first == '`' || first == '[') {
            char end = first == '[' ? ']' : first;
            if (input.length() < 3 || input.charAt(input.length() - 1) != end) {
                throw new IllegalArgumentException("标识符引号不正确：" + value);
            }
            StringBuilder decoded = new StringBuilder();
            for (int i = 1; i < input.length() - 1; i++) {
                char c = input.charAt(i);
                if (c == end) {
                    if (i + 1 >= input.length() - 1 || input.charAt(++i) != end) {
                        throw new IllegalArgumentException("标识符引号不正确：" + value);
                    }
                }
                if (Character.isISOControl(c)) {
                    throw new IllegalArgumentException("标识符包含控制字符");
                }
                decoded.append(c);
            }
            return decoded.toString();
        }
        if (!input.matches("[\\p{L}_][\\p{L}\\p{N}_$#]*")) {
            throw new IllegalArgumentException("不支持的标识符：" + value);
        }
        return input.toUpperCase(Locale.ROOT);
    }

    public static String schemaFromLocation(String value) {
        if (value == null) {
            throw new IllegalArgumentException("db_schema 不能为空");
        }
        String input = value.trim();
        int at = input.indexOf('@');
        if (at != input.lastIndexOf('@')) {
            throw new IllegalArgumentException("db_schema 包含多个 @：" + value);
        }
        return identifier(at < 0 ? input : input.substring(at + 1));
    }
}
