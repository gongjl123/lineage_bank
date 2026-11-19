package com.icbc.val.domain.model.lineage.catalog;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.graph.ScopedReference;
import org.junit.Test;
import java.util.List;
import java.util.Map;

@RunWith(MockitoJUnitRunner.class)
public class DqcMetadataCatalogTest {
    @Test
    public void testApplicationsRepositoryDefaultReturnsSortedDistinctCurrentChoices() {
        var current =
                new java.util.concurrent.atomic.AtomicReference<>(
                        new DqcMetadataCatalog(
                                true,
                                List.of(
                                        table("1", "OTHER", "S", "T", "表", "Y"),
                                        table("2", "APP", "S", "T", "表", "Y"),
                                        table("3", "APP", "Q", "T", "表", "Y")),
                                List.of()));
        com.icbc.val.domain.model.lineage.repository.DqcMetadataRepository repository =
                current::get;
        Assert.assertEquals(List.of("APP", "OTHER"), repository.applications());
        current.set(DqcMetadataCatalog.disabled());
        Assert.assertTrue(repository.applications().isEmpty());
    }

    @Test
    public void testRefusesUnboundedNameExpansion() {
        var tables = new java.util.ArrayList<DqcTable>();
        for (int index = 0; index < 201; index++) {
            tables.add(table(Integer.toString(index), "APP", "S", "T" + index, "相同名称", "Y"));
        }
        var catalog = new DqcMetadataCatalog(true, tables, List.of());
        Assert.assertThrows(
                com.icbc.val.domain.model.lineage.exception.LineageReadLimitException.class,
                () -> catalog.rawSearchScope("相同"));
    }

    @Test
    public void testPreservesLineageFieldTokensWithoutTreatingThemAsDqcIdentifiers() {
        var catalog =
                new DqcMetadataCatalog(
                        true,
                        List.of(table("1", "APP", "S", "T", "源表", "Y")),
                        List.of(new DqcColumn("1", "1", "ID", "真实字段", "1")));
        for (String token : List.of("*", "1", "count(1)", "sum(a.x)", "count(\"Id\")", "x.y")) {
            var ref = QualifiedReference.parse("db.s.t::" + token);
            Assert.assertEquals("DB", ref.catalog());
            Assert.assertEquals("S", ref.schema());
            Assert.assertEquals("T", ref.table());
            Assert.assertEquals(token.toUpperCase(java.util.Locale.ROOT), ref.column());
            var match = catalog.lookup("APP", "s.t::" + token);
            Assert.assertEquals("unmatched", match.get("name_status"));
            Assert.assertEquals("", match.get("chinese_name"));
            Assert.assertEquals("源表", match.get("table_chinese_name"));
        }
        for (String value :
                List.of(
                        "s.t::",
                        "s.t::a b",
                        "s.t::x:y",
                        "s.t::<p>x",
                        "s.t::x\u0001y",
                        "s.*::id",
                        "*.t::id",
                        "s.*")) {
            Assert.assertThrows(
                    IllegalArgumentException.class, () -> QualifiedReference.parse(value));
        }
        Assert.assertThrows(
                IllegalArgumentException.class, () -> QualifiedReference.identifier("*"));
        Assert.assertThrows(
                IllegalArgumentException.class, () -> QualifiedReference.identifier("COUNT(1)"));
    }

    @Test
    public void testDistinguishesApplicationsSchemasConflictsAndMissingNames() {
        var catalog =
                new DqcMetadataCatalog(
                        true,
                        List.of(
                                table("9007199254740993", "APP", "db@s", "T", "甲", "Y"),
                                table("2", "OTHER", "s", "T", "乙", "Y"),
                                table("3", "APP", "q", "T", "丙", "Y"),
                                table("4", "APP", "s", "NO_COLS", "无字段", ""),
                                table("5", "APP", "s", "EMPTY", null, "Y"),
                                table("6", "APP", "s", "OFF", "停用", "N"),
                                table("7", "APP", "bad@", "T", "坏", "Y"),
                                table("8", "APP", "s", "UNK", "未知", "?"),
                                table("9", "APP", "s", "DUP", "重复", "Y"),
                                table("10", "APP", "s", "DUP", "重复", "Y")),
                        List.of(
                                new DqcColumn("1", "9007199254740993", "ID", "编号甲", "1"),
                                new DqcColumn("2", "2", "ID", "编号乙", "1"),
                                new DqcColumn("3", "9007199254740993", "DUP", "一", "1"),
                                new DqcColumn("4", "9007199254740993", "DUP", "二", "2"),
                                new DqcColumn("5", "missing", "ID", "孤立", "1"),
                                new DqcColumn("6", "2", "bad name", "无效", "1")));
        Assert.assertTrue(catalog.enabled());
        Assert.assertEquals(List.of("Q", "S"), catalog.applications().get("APP"));
        Assert.assertEquals("编号甲", catalog.lookup("APP", "s.t::id").get("chinese_name"));
        Assert.assertEquals("编号乙", catalog.lookup("OTHER", "s.t::id").get("chinese_name"));
        Assert.assertEquals("丙", catalog.lookup("APP", "q.t").get("chinese_name"));
        Assert.assertEquals("无字段", catalog.lookup("APP", "s.no_cols").get("chinese_name"));
        Assert.assertEquals("unmatched", catalog.lookup("APP", "s.t::missing").get("name_status"));
        Assert.assertEquals("ambiguous", catalog.lookup("APP", "s.dup::id").get("name_status"));
        Assert.assertEquals("ambiguous", catalog.lookup("APP", "s.t::dup").get("name_status"));
        Assert.assertEquals(
                List.of(
                        new com.icbc.val.domain.model.lineage.query.LineageNameMatchDO(
                                "APP", "S", "T", "")),
                catalog.rawSearchScope("甲"));
        Assert.assertEquals(
                List.of(
                        new com.icbc.val.domain.model.lineage.query.LineageNameMatchDO(
                                "APP", "S", "T", "ID")),
                catalog.rawSearchScope("编号甲"));
        Assert.assertTrue(catalog.rawSearchScope("重复").isEmpty());
        Assert.assertTrue(catalog.rawSearchScope("一").isEmpty());
        Assert.assertTrue(catalog.rawSearchScope("").isEmpty());
        Assert.assertTrue(DqcMetadataCatalog.disabled().rawSearchScope("甲").isEmpty());
        Assert.assertEquals("unmatched", catalog.lookup("APP", "s.off").get("name_status"));
        Assert.assertEquals(true, catalog.lookup("APP", "s.empty").get("name_missing"));
        Assert.assertTrue(catalog.issues().size() >= 6);
        Assert.assertEquals(
                catalog.fingerprint(), DqcMetadataCatalog.restore(catalog.content()).fingerprint());
        Assert.assertEquals(
                catalog.lookup("APP", "s.t"),
                DqcMetadataCatalog.restore(catalog.content()).lookup("APP", "s.t"));
        Assert.assertFalse(DqcMetadataCatalog.restore(Map.of()).enabled());
        for (String app : List.of("", "a\nb", "x".repeat(101))) {
            Assert.assertThrows(
                    IllegalArgumentException.class, () -> DqcMetadataCatalog.application(app));
        }
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new DqcMetadataCatalog(
                                true,
                                List.of(
                                        table("1", "APP", "s", "T", "甲", "Y"),
                                        table("1", "APP", "s", "Q", "乙", "Y")),
                                List.of()));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new DqcMetadataCatalog(
                                true,
                                List.of(),
                                List.of(
                                        new DqcColumn("1", "x", "ID", "", ""),
                                        new DqcColumn("1", "x", "ID", "", ""))));
    }

    private DqcTable table(
            String id, String app, String schema, String name, String chinese, String use) {
        return new DqcTable(id, app, schema, name, chinese, "1", use);
    }

    @Test
    public void testDecorateWithScopedNames() throws Exception {
        var catalog =
                new DqcMetadataCatalog(
                        true,
                        List.of(new DqcTable("1", "应用", "db@S", "T", "名称", "1", "Y")),
                        List.of());
        Map<String, Object> node =
                Map.of(
                        "id",
                        "table:" + ScopedReference.encode("应用", "S.T"),
                        "qualified_name",
                        "S.T");
        var decorated =
                catalog.decorateResult(
                        Map.of("nodes", List.of(node), "root_node", node, "sql", "select 1"));
        Assert.assertEquals(
                "名称", ((Map<?, ?>) ((List<?>) decorated.get("nodes")).get(0)).get("chinese_name"));
        Assert.assertTrue(catalog.matches(node, "名称"));
        Assert.assertFalse(catalog.matches(node, "does-not-exist"));
        Assert.assertTrue(catalog.matches(node, null));
        Assert.assertEquals(
                "not_applicable",
                catalog.decorateResult(Map.of("id", "table:S.T", "qualified_name", "S.T"))
                        .get("name_status"));
        Assert.assertSame(node, DqcMetadataCatalog.disabled().decorateResult(node));
    }
}
