package com.icbc.val.domain.model.lineage.query;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.query.*;
import java.util.*;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageDocumentQueryDOTest {

    @Test
    public void testConditionsWithNormalizedTextAndBoundedPage() throws Exception {
        var query = new LineageDocumentQueryDO(" east ", " APP ", " a_%! ", 0, 20);
        Assert.assertEquals("EAST", query.line());
        Assert.assertEquals("APP", query.application());
        Assert.assertEquals("%A!_!%!!%", query.pattern());
        Assert.assertEquals("", new LineageDocumentQueryDO(null, null, null, 0, 1).text());
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> new LineageDocumentQueryDO("", "", "", -1, 10));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> new LineageDocumentQueryDO("", "", "", 0, 201));
    }
}
