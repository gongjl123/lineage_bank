package com.icbc.val.domain.model.lineage;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Test;

public class LineageSharedRecordLimitsDOTest {
    @Test
    public void testLimitUnitsAndLargeBudgetsSurviveNamedArgumentBinding() throws Exception {
        var mapper = new ObjectMapper();
        var limits =
                mapper.readValue(
                        "{\"maxReservedBytes\":8589934592,\"maxActive\":17,\"ttlMillis\":3600000}",
                        LineageSharedRecordLimitsDO.class);
        Assert.assertEquals(8L * 1024 * 1024 * 1024, limits.maxReservedBytes());
        Assert.assertEquals(17, limits.maxActive());
        Assert.assertEquals(60L * 60 * 1000, limits.ttlMillis());
        Assert.assertEquals(
                limits,
                mapper.readValue(
                        mapper.writeValueAsBytes(limits), LineageSharedRecordLimitsDO.class));
    }
}
