package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.domain.model.lineage.catalog.DqcMetadataCatalog;
import com.icbc.val.domain.model.lineage.graph.LineageReadGraph;
import com.icbc.val.domain.model.lineage.query.*;
import com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class LiveMappedReadTest extends QueryProjectionFixture {
    @Test
    public void testLiveMappingMovesEdgesAndPreservesPendingFields() throws Exception {
        publish();
        execute("INSERT INTO fsis_table_mappings(source_table,target_table,source_sheets) VALUES('S.A','S.B','[\"首次\"]')");
        var reads = reader(10000, 16000000);
        reads.useCurrentMappings(source);
        var revision = repository.revision();
        reads.read(revision, rawSession -> {
            var session = rawSession.mapped();
            var graph = new LineageReadGraph(session, false);
            assertEquals("table:S.B", session.resolve("table:S.A"));
            assertEquals(2, graph.node("table:S.B").get("mapping_member_count"));
            assertEquals(List.of("首次"), graph.node("table:S.B").get("mapping_sheets"));
            var pending = graph.node("column:S.A::MISSING");
            assertEquals(true, pending.get("mapping_pending"));
            assertEquals("field_missing", pending.get("mapping_status"));
            assertEquals("column:S.B::ID", session.resolve("column:S.A::ID"));
            var scope = new LineageNeighborQueryDO(List.of("table:S.B"), "table", "downstream", false, 0, 100);
            assertTrue(session.neighbors(scope).items().stream().anyMatch(edge -> edge.target().equals("table:S.C")));
            assertEquals(2L, session.edgeMetadata("table", "table:S.B", "table:S.C").get("mapping_evidence_count"));
            return null;
        });
        execute("UPDATE fsis_table_mappings SET target_table='S.NEW' WHERE source_table='S.A'");
        reads.read(revision, rawSession -> {
            var session = rawSession.mapped();
            assertEquals("table:S.NEW", session.resolve("table:S.A"));
            for (String name : List.of("A", "NEW")) {
                var asset = new LineageNodeSearchDO("", "table", "", "S", "all", "", "", "", name, "", List.of(), 0, 10);
                assertEquals(List.of("table:S.NEW"), session.search(asset).items().stream().map(LineageProjectionRecordDO::id).toList());
            }
            var field = new LineageNodeSearchDO("", "column", "", "", "all", "table:S.NEW", "", "", "ID", "", List.of(), 0, 10);
            assertEquals("column:S.A::ID", session.search(field).items().get(0).id());
            assertTrue(session.relatedFieldCount("table:S.NEW") > 0);
            var graph = new LineageReadGraph(session, true);
            assertEquals("target_table_missing", graph.node("table:S.NEW").get("mapping_status"));
            assertEquals("column:S.A::ID", session.resolve("column:S.A::ID"));
            var changed = graph.subgraph("column:S.A::ID", "downstream", 1, 20, false, 100, null);
            assertTrue(((List<?>) changed.get("edges")).size() >= 2);
            var old = new LineageNeighborQueryDO(List.of("table:S.B"), "table", "both", false, 0, 100);
            assertFalse(session.neighbors(old).items().stream().anyMatch(edge -> edge.source().equals("table:S.B") && edge.target().equals("table:S.C")));
            return null;
        });
        execute("DELETE FROM fsis_table_mappings WHERE source_table='S.A'");
        assertThrows(IllegalArgumentException.class, () -> reads.read(revision, rawSession -> rawSession.mapped().resolve("table:S.NEW")));
    }

    @Test
    public void testChecksDerivedProjectionOnExternalChangesAndRetriesInNewTransaction() throws Exception {
        publish();
        execute("INSERT INTO fsis_table_mappings VALUES('S.A','S.B','[\"mapping\"]')");
        execute("INSERT INTO fsis_table_mappings VALUES('S.Z','S.ABSENT','[]')");
        var reads = reader(10000, 16000000);
        reads.useCurrentMappings(source);
        var revision = repository.revision();
        assertFalse(reads.mappingsChanged(revision));
        execute("UPDATE query_records SET detail='{}' WHERE kind='MAPPING_SUMMARY'");
        assertFalse(reads.mappingsChanged(revision));
        execute("UPDATE fsis_table_mappings SET source_sheets='[]' WHERE source_table='S.A'");
        assertTrue(reads.mappingsChanged(revision));
        reads.onMappingChange(expected -> {
            assertEquals(revision, expected);
            new org.springframework.jdbc.core.JdbcTemplate(source).update("UPDATE fsis_table_mappings SET source_sheets=? WHERE source_table='S.A'", "[\"mapping\"]");
        });
        var query = new LineageRecordQueryDO(LineageRecordQueryDO.Kind.MAPPING_SUMMARY, "mapped", "", "", "", "", "", "", 0, 1);
        assertEquals(1L, reads.read(revision, session -> session.records(query)).total());
        assertFalse(reads.mappingsChanged(revision));
    }

    @Test
    public void testFreshDqcLabelsAcrossReadTransactions() throws Exception {
        publish();
        execute("CREATE TABLE dqc_obj_table(id INTEGER PRIMARY KEY,belong_app TEXT,db_schema TEXT,table_en_name TEXT,table_cn_name TEXT,table_version TEXT,is_use TEXT)");
        execute("CREATE TABLE dqc_obj_column(id INTEGER PRIMARY KEY,table_id INTEGER,column_en_name TEXT,column_cn_name TEXT,column_version TEXT)");
        execute("INSERT INTO dqc_obj_table VALUES(1,'APP','host@S','T','表名','v1','Y')");
        execute("INSERT INTO dqc_obj_column VALUES(1,1,'ID','原字段','v1')");
        var reads = reader(10000, 16000000);
        reads.useCurrentNames(LineageLocalMyBatis.sessions(source), "");
        var rev = repository.revision();
        Map<String,Object> node = Map.of("id", "column:@APP@S.T::ID", "qualified_name", "S.T::ID");
        var fallback = DqcMetadataCatalog.disabled();
        var first = reads.read(rev, session -> session.mapped().display(node, fallback));
        assertEquals("原字段", first.get("chinese_name"));
        execute("UPDATE dqc_obj_column SET column_cn_name='最新字段' WHERE id=1");
        execute("UPDATE dqc_obj_table SET table_cn_name='最新表' WHERE id=1");
        var next = reads.read(rev, session -> session.display(node, fallback));
        assertEquals("最新字段", next.get("chinese_name"));
        var search = new LiveDqcLookup(LineageLocalMyBatis.sessions(source).getMapper(com.icbc.val.infrastructure.mapper.LineageDqcMetadataMapper.class), "", 100);
        var query = new LineageNodeSearchDO("最新字段", "column", "", "", "all", "", "", "", "", "", List.of(), 0, 10);
        assertEquals(List.of(new LineageNameMatchDO("APP", "S", "T", "ID")), search.search(query));
        assertEquals("最新表", next.get("table_chinese_name"));
        execute("INSERT INTO dqc_obj_table VALUES(2,'APP','S','T','冲突','v2','Y')");
        assertEquals("ambiguous", reads.read(rev, session -> session.display(node, fallback)).get("name_status"));
        execute("UPDATE dqc_obj_table SET is_use='N'");
        assertEquals("unmatched", reads.read(rev, session -> session.display(node, fallback)).get("name_status"));
        assertThrows(IllegalArgumentException.class, () -> reads.useCurrentNames(LineageLocalMyBatis.sessions(source), "a-b"));
    }
}
