package com.icbc.val.api.lineage.dto;

import java.util.List;

public record AssetUpstreamTablesDTO(int matchedTableCount, List<String> upstreamTables, boolean truncated) {
    public AssetUpstreamTablesDTO {
        upstreamTables = List.copyOf(upstreamTables);
    }
}
