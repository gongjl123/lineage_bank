package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class AssetUpstreamTablesDTOTest {

    @Test
    public void testCopiesUpstreamNamesAndPreventsMutation() {
        // given 准备一份可修改的上游表名列表
        var names = new ArrayList<>(List.of("S.A"));

        // when 构造查询结果后清空输入列表
        var dto = new AssetUpstreamTablesDTO(2, names, true);
        names.clear();

        // then 返回的表名仍在，且不能通过结果列表修改
        Assert.assertEquals(List.of("S.A"), dto.upstreamTables());
        Assert.assertThrows(UnsupportedOperationException.class, () -> dto.upstreamTables().clear());
    }

    @Test
    public void testJsonWithTruncatedTableNames() {
        // given 准备匹配两个表但只返回一个上游表名的截断结果
        var json = new ObjectMapper();
        var dto = new AssetUpstreamTablesDTO(2, List.of("S.A"), true);

        // when 将上游表查询结果转为 JSON
        JsonNode wire = json.valueToTree(dto);

        // then 对象及响应都保留匹配数、表名列表和截断标记
        Assert.assertEquals(2, dto.matchedTableCount());
        Assert.assertTrue(dto.truncated());
        Assert.assertEquals(json.valueToTree(2), wire.get("matchedTableCount"));
        Assert.assertEquals(json.valueToTree(List.of("S.A")), wire.get("upstreamTables"));
        Assert.assertEquals(json.valueToTree(true), wire.get("truncated"));
    }
}
