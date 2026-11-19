package com.icbc.val.domain.model.lineage;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.enums.*;
import com.icbc.val.domain.model.lineage.exception.*;

import java.util.*;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineagePublicationSizeDOTest {

    @Test
    public void testPlusWithAdmissionCounters() throws Exception {
        Assert.assertThrows(
                IllegalArgumentException.class, () -> new LineagePublicationSizeDO(-1, 0, 0, 0));
        var json = new ObjectMapper();
        Assert.assertEquals(
                new LineagePublicationSizeDO(2, 20, 4, 6),
                new LineagePublicationSizeDO(1, 10, 2, 3)
                        .plus(new LineagePublicationSizeDO(1, 10, 2, 3)));
        Assert.assertEquals(
                json.valueToTree(
                        Map.of(
                                "documents",
                                2L,
                                "payloadBytes",
                                20L,
                                "derivations",
                                4L,
                                "relations",
                                6L)),
                json.valueToTree(new LineagePublicationSizeDO(2, 20, 4, 6)));
    }
}
