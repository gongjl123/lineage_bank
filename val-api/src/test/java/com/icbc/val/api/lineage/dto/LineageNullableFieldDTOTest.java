package com.icbc.val.api.lineage.dto;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageNullableFieldDTOTest {

    @Test
    public void testJsonWithExplicitNullAndPresentValue() throws Exception {
        var json = new ObjectMapper();
        Assert.assertEquals("null", json.writeValueAsString(new LineageNullableFieldDTO<>(null)));
        Assert.assertEquals(
                json.readTree("[1,2]"),
                json.valueToTree(new LineageNullableFieldDTO<>(List.of(1, 2))));
    }
}
