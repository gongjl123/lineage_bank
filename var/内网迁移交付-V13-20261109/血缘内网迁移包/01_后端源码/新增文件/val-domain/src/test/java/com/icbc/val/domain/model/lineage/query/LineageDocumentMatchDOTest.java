package com.icbc.val.domain.model.lineage.query;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.query.*;
import java.util.*;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageDocumentMatchDOTest {

    @Test
    public void testConditionsWithPathAliasesAndLiteralNames() throws Exception {
        var query =
                new LineageDocumentMatchDO(
                        LineageDocumentMatchDO.Kind.LEGACY,
                        "APP",
                        "path/A_%!.json",
                        "other\\B_%.sql",
                        "native");
        Assert.assertEquals("app", query.scopeLower());
        Assert.assertEquals("a_%!.json", query.filename());
        Assert.assertEquals("%/a!_!%!!.json", query.filenamePattern());
        Assert.assertEquals("%/b!_!%.sql", query.scriptPattern());
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> new LineageDocumentMatchDO(null, "APP", "a.json", "", ""));
    }
}
