package com.icbc.val.domain.model.lineage.query;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

@RunWith(MockitoJUnitRunner.class)
public class LineageNeighborDOTest {

    @Test
    public void testJsonWithSourceTargetAndEvidenceCount() throws Exception {
        var json = new ObjectMapper();
        var neighbor = new LineageNeighborDO("a", "b", 3);
        Assert.assertEquals(
                neighbor,
                json.readValue(json.writeValueAsBytes(neighbor), LineageNeighborDO.class));
        Assert.assertEquals(3, neighbor.evidenceCount());
    }
}
