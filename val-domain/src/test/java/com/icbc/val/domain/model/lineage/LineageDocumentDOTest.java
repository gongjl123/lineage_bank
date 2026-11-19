package com.icbc.val.domain.model.lineage;

import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.List;
import java.util.Map;

@RunWith(MockitoJUnitRunner.class)
public class LineageDocumentDOTest {

    @Test
    public void testBusinessLineWithMetadataAndFallback() throws Exception {
        var derivation =
                new Derivation(
                        "S.O::C", List.of(LineageSource.column("S.T::C", "p")), Map.of(), Map.of());
        LineageDocumentDO document =
                new LineageDocumentDO(
                        "1.0", "d", "a.sql", List.of(derivation), Map.of("business_line", "std"));
        Assert.assertEquals(BusinessLine.STD, document.businessLine(BusinessLine.EAST));
        Assert.assertEquals("1.0", document.schemaVersion());
        Assert.assertEquals("std", document.metadata().get("business_line"));
        Assert.assertEquals(
                BusinessLine.YBT,
                new LineageDocumentDO("1.0", "d2", "b.sql", List.of(), Map.of())
                        .businessLine(BusinessLine.YBT));
    }
}
