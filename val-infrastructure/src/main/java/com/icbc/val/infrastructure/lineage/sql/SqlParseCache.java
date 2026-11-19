package com.icbc.val.infrastructure.lineage.sql;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/** LRU 缓存同时限制 AST 数量与保留的 SQL 文本大小；解析 SQL 时不持有缓存锁。 */
final class SqlParseCache<T> {
    private final int maxEntries;
    private final long maxSqlChars;
    private final Map<String, T> values = new LinkedHashMap<>(16, .75f, true);
    private long sqlChars;

    SqlParseCache(int maxEntries, long maxSqlChars) {
        if (maxEntries < 0 || maxSqlChars < 0) {
            throw new IllegalArgumentException("SQL cache limits must not be negative");
        }
        this.maxEntries = maxEntries;
        this.maxSqlChars = maxSqlChars;
    }

    T get(String sql, Function<String, T> parser) {
        synchronized (this) {
            T cached = values.get(sql);
            if (cached != null) {
                return cached;
            }
        }
        T parsed = parser.apply(sql);
        if (maxEntries == 0 || maxSqlChars == 0 || sql.length() > maxSqlChars) {
            return parsed;
        }
        synchronized (this) {
            T cached = values.get(sql);
            if (cached != null) {
                return cached;
            }
            values.put(sql, parsed);
            sqlChars += sql.length();
            var oldest = values.entrySet().iterator();
            while (values.size() > maxEntries || sqlChars > maxSqlChars) {
                sqlChars -= oldest.next().getKey().length();
                oldest.remove();
            }
        }
        return parsed;
    }
}
