package com.icbc.val.api.lineage.param;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageDeleteDocumentsParamTest {

    @Test
    public void testIdsWithImmutableInputCopy() throws Exception {
        var ids = new ArrayList<>(List.of("east:a"));
        var deletion = new LineageDeleteDocumentsParam(ids);
        ids.clear();
        Assert.assertEquals(List.of("east:a"), deletion.ids());
        Assert.assertThrows(UnsupportedOperationException.class, () -> deletion.ids().clear());
        Assert.assertTrue(new LineageDeleteDocumentsParam(null).ids().isEmpty());
    }
}
