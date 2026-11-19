package com.icbc.val.domain.model.lineage.catalog;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.List;

@RunWith(MockitoJUnitRunner.class)
public class QualifiedReferenceTest {

    @Test
    public void testParsesLocationsAndQuotedQualifiedReferencesWithoutLosingCase() {
        Assert.assertEquals("ETLFSIS", QualifiedReference.schemaFromLocation("BDSP_FSIS@ETLFSIS"));
        Assert.assertEquals(
                "FSIS", QualifiedReference.schemaFromLocation("NFSISCluster/fsisdb/east@fsis"));
        Assert.assertEquals("FEDI", QualifiedReference.schemaFromLocation("FSISDB1@FEDI"));
        Assert.assertEquals("FSIS", QualifiedReference.schemaFromLocation(" fsis "));
        var ref = QualifiedReference.parse("db.\"my.schema\".\"Ta.ble\"::\"Id\"");
        Assert.assertEquals("DB", ref.catalog());
        Assert.assertEquals("my.schema", ref.schema());
        Assert.assertEquals("Ta.ble", ref.table());
        Assert.assertEquals("Id", ref.column());
        Assert.assertEquals("A\"B", QualifiedReference.identifier("\"A\"\"B\""));
        Assert.assertEquals("A]B", QualifiedReference.identifier("[A]]B]"));
        Assert.assertEquals("Id", QualifiedReference.identifier("`Id`"));
        Assert.assertEquals("", QualifiedReference.parse("s.t").column());
        for (String value : List.of("x@y@z", "abc@", "", "x;y")) {
            Assert.assertThrows(
                    IllegalArgumentException.class,
                    () -> QualifiedReference.schemaFromLocation(value));
        }
        for (String value :
                List.of("t::id", "a.b.c.d::id", "s.t::id::x", "s.\"broken::id", "s.\"a\"b::id")) {
            Assert.assertThrows(
                    IllegalArgumentException.class, () -> QualifiedReference.parse(value));
        }
        Assert.assertThrows(IllegalArgumentException.class, () -> QualifiedReference.parse(null));
        Assert.assertThrows(
                IllegalArgumentException.class, () -> QualifiedReference.schemaFromLocation(null));
        Assert.assertThrows(
                IllegalArgumentException.class, () -> QualifiedReference.identifier("\"x"));
        Assert.assertThrows(
                IllegalArgumentException.class, () -> QualifiedReference.identifier("\"a\nb\""));
    }
}
