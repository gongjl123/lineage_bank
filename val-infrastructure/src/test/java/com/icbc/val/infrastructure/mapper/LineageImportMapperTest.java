package com.icbc.val.infrastructure.mapper;

import com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.List;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/** 验证 Mapper 与 JDBC 共用事务，以及比较查询不会复用批写前的缓存结果。 */
public class LineageImportMapperTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private JdbcTemplate jdbc;
    private LineageImportMapper mapper;
    private TransactionTemplate transaction;

    @Before
    public void setUp() throws Exception {
        var source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile("import.sqlite3"));
        jdbc = new JdbcTemplate(source);
        mapper = LineageLocalMyBatis.sessions(source).getMapper(LineageImportMapper.class);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        jdbc.execute(
                "CREATE TABLE documents(id TEXT PRIMARY KEY,original_key TEXT,normalized_key TEXT)");
        jdbc.execute("CREATE TABLE entities(id TEXT PRIMARY KEY,detail TEXT)");
        jdbc.execute(
                "CREATE TABLE issues(id TEXT PRIMARY KEY,code TEXT,severity TEXT,document_id TEXT,location TEXT,message TEXT,data TEXT)");
        jdbc.execute(
                "CREATE TABLE query_records(id TEXT PRIMARY KEY,view_name TEXT,kind TEXT,ordinal INTEGER,source TEXT,target TEXT,source_parent TEXT,target_parent TEXT,code TEXT,severity TEXT,search_text TEXT,detail TEXT,content_id TEXT)");
    }

    @Test
    public void testSelectComparisonWithJdbcWritesAndRollback() {
        transaction.execute(
                status -> {
                    jdbc.update(
                            "INSERT INTO entities VALUES (?,?)",
                            "table:@FSIS@S.T",
                            "{\"name\":\"原名称\"}");
                    var first =
                            mapper.selectProjectionDetails("entities", List.of("table:@FSIS@S.T"));
                    assertEquals("{\"name\":\"原名称\"}", first.get(0).detail());
                    jdbc.update(
                            "UPDATE entities SET detail=? WHERE id=?",
                            "{\"name\":\"新名称\"}",
                            "table:@FSIS@S.T");
                    assertEquals(
                            "{\"name\":\"新名称\"}",
                            mapper.selectProjectionDetails("entities", List.of("table:@FSIS@S.T"))
                                    .get(0)
                                    .detail());
                    List<String> details = new ArrayList<>();
                    mapper.selectProjectionSignatures(
                            "entities", false, row -> details.add(row.getResultObject().detail()));
                    assertEquals(List.of("{\"name\":\"新名称\"}"), details);
                    jdbc.update("INSERT INTO issues VALUES ('i','CHECK','info',NULL,'','提示','{}')");
                    mapper.selectIssues(
                            "issues",
                            row -> {
                                assertNull(row.getResultObject().documentId());
                                assertEquals("提示", row.getResultObject().message());
                            });
                    jdbc.update(
                            "INSERT INTO query_records(id,view_name,kind,ordinal,detail) VALUES ('stats','mapped','STATS',0,'{}')");
                    assertFalse(mapper.hasQueryRecords("query_records"));
                    jdbc.update(
                            "INSERT INTO query_records(id,view_name,kind,ordinal,source,search_text,detail) VALUES ('r','mapped','DEFINITION',7,'column:@FSIS@S.T::C','中文','{}')");
                    assertTrue(mapper.hasQueryRecords("query_records"));
                    var record =
                            mapper.selectQueryRecords("query_records", List.of("r"), false).get(0);
                    assertEquals(7, record.ordinal());
                    assertEquals("column:@FSIS@S.T::C", record.source());
                    assertNull(record.target());
                    assertEquals("中文", record.searchText());
                    assertEquals(1, mapper.deleteQueryRecords("query_records", List.of("r")));
                    assertFalse(mapper.hasQueryRecords("query_records"));
                    assertEquals(1, mapper.clearProjection("query_records"));
                    status.setRollbackOnly();
                    return null;
                });
        for (String table : List.of("entities", "issues", "query_records")) {
            assertEquals(
                    Long.valueOf(0),
                    jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class));
        }
    }

    @Test
    public void testDeleteOnlyUnreferencedContentsInPublicationTransaction() {
        jdbc.execute("CREATE TABLE contents(id TEXT PRIMARY KEY)");
        jdbc.update("INSERT INTO contents VALUES ('shared'),('old'),('unused')");
        jdbc.update("INSERT INTO query_records(id,content_id) VALUES ('first','shared'),('second','shared'),('previous','old'),('inline',NULL)");
        transaction.execute(status -> {
            jdbc.update("UPDATE query_records SET content_id='shared' WHERE id='previous'");
            assertEquals(2, mapper.deleteUnusedContents("contents", "query_records"));
            assertEquals(List.of("shared"), jdbc.queryForList("SELECT id FROM contents", String.class));
            assertEquals(0, mapper.deleteUnusedContents("contents", "query_records"));
            jdbc.update("DELETE FROM query_records WHERE content_id IS NOT NULL");
            assertEquals(1, mapper.deleteUnusedContents("contents", "query_records"));
            status.setRollbackOnly();
            return null;
        });
        assertEquals(List.of("old", "shared", "unused"),
                jdbc.queryForList("SELECT id FROM contents ORDER BY id", String.class));
        assertEquals(1, mapper.deleteUnusedContents("contents", "query_records"));
        assertEquals(List.of("old", "shared"),
                jdbc.queryForList("SELECT id FROM contents ORDER BY id", String.class));
    }

    @Test
    public void testSelectDocumentKeysWithMultipleFetchBatches() {
        transaction.execute(
                status -> {
                    jdbc.batchUpdate(
                            "INSERT INTO documents VALUES (?,?,?)",
                            new org.springframework.jdbc.core.BatchPreparedStatementSetter() {
                                @Override
                                public int getBatchSize() {
                                    return 601;
                                }

                                @Override
                                public void setValues(java.sql.PreparedStatement query, int index)
                                        throws java.sql.SQLException {
                                    query.setString(1, "doc-" + index);
                                    query.setString(2, "original-" + index);
                                    query.setString(3, "normalized-" + index);
                                }
                            });
                    AtomicInteger count = new AtomicInteger();
                    mapper.selectDocumentKeys(
                            "documents",
                            context -> {
                                var row = context.getResultObject();
                                String index = row.id().substring(4);
                                assertEquals("original-" + index, row.originalKey());
                                assertEquals("normalized-" + index, row.normalizedKey());
                                count.incrementAndGet();
                            });
                    assertEquals(601, count.get());
                    return null;
                });
    }
}
