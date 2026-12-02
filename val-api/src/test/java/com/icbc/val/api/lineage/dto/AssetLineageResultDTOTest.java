package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.common.PlainPage;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.List;

@RunWith(MockitoJUnitRunner.class)
public class AssetLineageResultDTOTest {

    @Test
    public void testJsonWithPresentSummary() throws Exception {
        // given 准备唯一匹配的资产解析结果和血缘摘要
        var json = new ObjectMapper().findAndRegisterModules();
        var resolution = AssetDtoFixture.resolution();
        var summary = AssetDtoFixture.summary();
        var value = new AssetLineageResultDTO<>(resolution, summary);

        // when 将结果序列化并按摘要类型反序列化
        byte[] encoded = json.writeValueAsBytes(value);
        JsonNode wire = json.readTree(encoded);
        AssetLineageResultDTO<AssetLineageSummaryDTO> decoded = json.readValue(
                encoded, new TypeReference<AssetLineageResultDTO<AssetLineageSummaryDTO>>() {});

        // then 响应保留解析结果和摘要，往返转换后内容一致
        Assert.assertEquals(json.readTree(json.writeValueAsBytes(resolution)), wire.get("resolution"));
        Assert.assertEquals(json.readTree(json.writeValueAsBytes(summary)), wire.get("data"));
        Assert.assertEquals(wire, json.readTree(json.writeValueAsBytes(decoded)));
    }

    @Test
    public void testJsonOmitsDataWhenAssetNotFound() {
        // given 准备未匹配资产的解析结果，摘要为空
        var resolution = new AssetLineageResolutionDTO(
                "not_found", "T", "APP", "S", "mapped", new PlainPage<>(List.of()), null);
        var value = new AssetLineageResultDTO<AssetLineageSummaryDTO>(resolution, null);

        // when 将未匹配结果转为 JSON
        JsonNode wire = new ObjectMapper().valueToTree(value);

        // then 响应保留未匹配状态，省略 data 字段
        Assert.assertEquals("not_found", wire.path("resolution").path("status").asText());
        Assert.assertFalse(wire.has("data"));
    }
}
