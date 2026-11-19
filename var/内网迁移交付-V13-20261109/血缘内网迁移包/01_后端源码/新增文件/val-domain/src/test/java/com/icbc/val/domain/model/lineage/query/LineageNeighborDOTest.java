package com.icbc.val.domain.model.lineage.query;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.query.*;
import java.util.*;
import org.junit.Test;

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
