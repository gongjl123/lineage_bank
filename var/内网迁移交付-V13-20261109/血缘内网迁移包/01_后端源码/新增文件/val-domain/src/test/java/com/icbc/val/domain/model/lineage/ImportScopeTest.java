package com.icbc.val.domain.model.lineage;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.ImportScope;

import org.junit.Test;

import com.icbc.val.domain.model.lineage.catalog.*;

@RunWith(MockitoJUnitRunner.class)
public class ImportScopeTest {

    @Test
    public void testScopeIdentityAndMetadataDecorationDoNotMergeApplications() throws Exception {
        var scope = new ImportScope(" 应用 ", "s", 3);
        Assert.assertEquals("应用", scope.application());
        Assert.assertEquals("S", scope.schema());
        Assert.assertEquals(3, scope.catalogVersion());
        Assert.assertEquals(scope.key(), new ImportScope("应用", "S", 99).key());
        Assert.assertNotEquals(scope.key(), new ImportScope("应用2", "S", 3).key());
        Assert.assertEquals("", new ImportScope("应用", null, 3).schema());
        Assert.assertEquals(
                new ImportScope("应用", null, 3).key(), new ImportScope("应用", " ", 3).key());
        Assert.assertNotEquals(scope.key(), new ImportScope("应用", null, 3).key());
        Assert.assertThrows(IllegalArgumentException.class, () -> new ImportScope("应用", "S", -1));
        var file = new ImportFile(scope, "x.json", "{}", null);
        Assert.assertEquals(scope.key(), file.scopeKey());
        Assert.assertEquals(scope, file.scope());
        Assert.assertEquals("{}", file.readContent());
    }
}
