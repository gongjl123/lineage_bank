package com.icbc.val.api.lineage.dto;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.common.PlainPage;
import java.util.List;
final class AssetDtoFixture {
    private AssetDtoFixture() {
        throw new IllegalStateException("Utility class");
    }

    static LineageNodeDTO table() throws Exception {
        return new ObjectMapper().readValue("{\"id\":\"table:S.T\",\"type\":\"table\",\"qualifiedName\":\"S.T\",\"name\":\"T\"}", LineageNodeDTO.class);
    }
    static AssetLineageResolutionDTO resolution() throws Exception {
        var table = table();
        return new AssetLineageResolutionDTO("unique", "T", "APP", "S", "mapped", new PlainPage<>(List.of(table)), table);
    }
    static AssetLineageSummaryDTO summary() throws Exception {
        var table = table();
        return new AssetLineageSummaryDTO(table, false, 0, 0, 0, 1, 0, new PlainPage<>(List.of(new AssetLineageRelationDTO(table, "upstream"))));
    }
}
