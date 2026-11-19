package com.icbc.val.domain.model.lineage;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.Map;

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
