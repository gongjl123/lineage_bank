package com.icbc.val.infrastructure.lineage.converter;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.query.LineageNeighborDO;
import com.icbc.val.domain.model.lineage.query.LineageProjectionRecordDO;
import com.icbc.val.infrastructure.entity.LineageNeighborEntity;
import com.icbc.val.infrastructure.entity.LineageProjectionEntity;
import com.icbc.val.infrastructure.entity.LineageNodeMetricsEntity;
import java.io.IOException;
import java.util.Map;
import java.util.List;
import com.icbc.val.infrastructure.entity.LineageEdgeLinesEntity;
import com.icbc.val.infrastructure.entity.LineageQueryDetailEntity;

/** 持久化 Entity 与按需读取领域对象转换。 */
public final class LineageReadConverter {
    private static final TypeReference<Map<String, Object>> DETAIL = new TypeReference<>() { };
    private final ObjectMapper json;

    public LineageReadConverter(ObjectMapper json) {
        this.json = json;
    }

    public LineageProjectionRecordDO projection(LineageProjectionEntity row) {
        try {
            return new LineageProjectionRecordDO(row.id(), json.readValue(row.detail(), DETAIL));
        } catch (IOException exception) {
            throw new LineageStorageException("Cannot read persisted lineage projection: " + row.id(), exception);
        }
    }

    public LineageNeighborDO neighbor(LineageNeighborEntity row) {
        return new LineageNeighborDO(row.source(), row.target(), row.evidenceCount());
    }

    public LineageProjectionRecordDO queryRecord(LineageQueryDetailEntity row) {
        if (row.contentId() != null && row.sharedDetail() == null) {
            throw new LineageStorageException("Missing published query content: " + row.contentId());
        }
        try {
            Map<String, Object> detail = row.sharedDetail() == null ? new java.util.LinkedHashMap<>()
                    : json.readValue(row.sharedDetail(), DETAIL);
            detail.putAll(json.readValue(row.detail(), DETAIL));
            return new LineageProjectionRecordDO(row.id(), detail);
        } catch (IOException failure) {
            throw new LineageStorageException("Cannot read persisted query record: " + row.id(), failure);
        }
    }

    public List<String> edgeLines(LineageEdgeLinesEntity row) {
        try {
            List<String> values=json.readValue(row.lines(),new TypeReference<List<String>>(){});
            return values.stream().filter(value -> value!=null && !value.isBlank()).distinct().sorted().toList();
        } catch (IOException failure) { throw new LineageStorageException("Cannot read business line projection",failure); }
    }

    public LineageProjectionRecordDO node(LineageProjectionRecordDO row, LineageNodeMetricsEntity metric) {
        var detail = new java.util.LinkedHashMap<>(row.detail());
        detail.put("upstream_count", metric.upstream());
        detail.put("downstream_count", metric.downstream());
        detail.put("field_count", metric.fields());
        detail.put("self_reference_count", metric.selfReferences());
        detail.put("multi_node_cycle", metric.multiNodeCycle());
        return new LineageProjectionRecordDO(row.id(), detail);
    }
}
