package com.icbc.val.infrastructure.mapper;

import com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import org.apache.ibatis.builder.StaticSqlSource;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.junit.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.sqlite.SQLiteDataSource;
import static org.junit.Assert.assertEquals;

public class LineageHistoryResultMapTest {
    @Test
    public void testUppercaseColumnLabelsPreserveHistoryKeys() {
        // given 使用 SQLite 内存库加载导入历史的真实 Mapper 映射
        var source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite::memory:");
        var sessions = LineageLocalMyBatis.sessions(source);
        // when 用大写 JDBC 列标签为七条查询提供结果行
        // then 每一行应只包含对应业务键，并保持字段值及 originalSchema 的拼写
        assertHistoryRow(sessions, LineageHistoryMapper.class, "batches",
                "id", "submitted", "actor", "status", "total", "application", "error", "summary");
        assertHistoryRow(sessions, LineageHistoryMapper.class, "outcomes", "batch", "outcome", "qty", "bytes");
        assertHistoryRow(sessions, LineageHistoryMapper.class, "owners", "batch", "application", "documents");
        assertHistoryRow(sessions, LineageHistoryMapper.class, "totals", "total", "bytes");
        assertHistoryRow(sessions, LineageHistoryMapper.class, "files", "item", "name", "size", "outcome",
                "corrected", "corrected_by", "originalSchema", "doc", "hash", "application", "schema");
        assertHistoryRow(sessions, LineageHistoryMapper.class, "documents", "doc", "hash", "application", "shared");
        assertHistoryRow(sessions, LineageHistoryWriteMapper.class, "fileOutcomes", "item", "name", "action", "outcome");
    }

    private void assertHistoryRow(SqlSessionTemplate sessions, Class<?> mapper, String query, String... keys) {
        var config = sessions.getConfiguration();
        var original = config.getMappedStatement(mapper.getName() + "." + query);
        var columns = new StringJoiner(", ", "SELECT ", "");
        Map<String, Integer> expected = new LinkedHashMap<>();
        for (String key : keys) {
            int value = expected.size() + 1;
            expected.put(key, value);
            columns.add(value + " AS \"" + key.toUpperCase(Locale.ROOT) + "\"");
        }
        String statementId = original.getId() + "Uppercase";
        var statement = new MappedStatement.Builder(config, statementId,
                new StaticSqlSource(config, columns.toString()), SqlCommandType.SELECT);
        config.addMappedStatement(statement.resultMaps(original.getResultMaps()).build());
        assertEquals(query, expected, sessions.selectOne(statementId));
    }
}
