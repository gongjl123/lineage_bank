package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.graph.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;

final class StorageGraphFixture {
    private StorageGraphFixture() {
        throw new IllegalStateException("Utility class");
    }

    static LineageStoredDocumentDO document(String id, String source, String hash, boolean large) {
        String sql = "SELECT X FROM " + source + (large ? " /*" + "条件".repeat(3000) + "*/" : "");
        var derivation = new Derivation("S.B::X", List.of(LineageSource.column(source + "::X", "p")),
                Map.of("p", Map.of("expression", "X", "sql_fragment", sql)), Map.of());
        var doc = new LineageDocumentDO("1.0", id, id + ".sql", List.of(derivation), Map.of("business_line", "EAST"));
        return new LineageStoredDocumentDO(id, "EAST", id + ".json", hash, new ObjectMapper().createObjectNode(), doc, List.of(), Instant.EPOCH);
    }
    static LineageGraph graph(LineageStoredDocumentDO... documents) {
        return new LineageGraph(java.util.Arrays.stream(documents).map(LineageStoredDocumentDO::normalized).toList(), List.of(), relation -> true);
    }
    static MappedLineageGraph mapped(LineageStoredDocumentDO... documents) {
        return new MappedLineageGraph(graph(documents), TableNameMapper.empty(), NameDictionary.empty());
    }
}
