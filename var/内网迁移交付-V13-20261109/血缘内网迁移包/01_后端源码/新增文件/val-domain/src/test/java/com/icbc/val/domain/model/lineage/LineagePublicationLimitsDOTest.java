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
public class LineagePublicationLimitsDOTest {

    @Test
    public void testRequireWithEachLimitAndDeploymentDefaults() throws Exception {
        var limits = new LineagePublicationLimitsDO(2, 100, 3, 4, 5);
        limits.require(new LineagePublicationSizeDO(2, 100, 3, 4));
        for (var size :
                List.of(
                        new LineagePublicationSizeDO(3, 1, 1, 1),
                        new LineagePublicationSizeDO(1, 101, 1, 1),
                        new LineagePublicationSizeDO(1, 1, 4, 1),
                        new LineagePublicationSizeDO(1, 1, 1, 5))) {
            Assert.assertThrows(LineagePublicationLimitException.class, () -> limits.require(size));
        }
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> new LineagePublicationLimitsDO(0, 1, 1, 1, 1));
        var json = new ObjectMapper();
        Assert.assertEquals(
                json.valueToTree(
                        Map.of(
                                "maxDocuments",
                                5000,
                                "maxPayloadBytes",
                                536870912L,
                                "maxDerivations",
                                500000L,
                                "maxRelations",
                                2000000L,
                                "maxCalculationSeconds",
                                3600)),
                json.valueToTree(LineagePublicationLimitsDO.defaults()));
    }
}
