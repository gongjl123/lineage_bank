package com.icbc.val.domain.model.lineage;

import com.icbc.val.domain.model.lineage.catalog.CatalogBundle;
import com.icbc.val.domain.model.lineage.graph.LineageGraph;
import com.icbc.val.domain.model.lineage.graph.MappedLineageGraph;
import java.util.Map;

/**
 * 一次发布对应的在线状态，图、目录、文档和版本共同组成同一视图。
 * 按需查询模式仅保留名称元数据和版本，raw/mapped、文档及湖表映射不常驻；查询通过读取仓储完成。
 */
public record LineageSnapshot(
        LineageGraph raw,
        MappedLineageGraph mapped,
        Map<String, LineageStoredDocumentDO> documents,
        CatalogBundle catalog,
        long catalogVersion,
        DatabaseRevision revision) {

    public LineageSnapshot {
        documents = java.util.Map.copyOf(documents);
    }

    public LineageSnapshot withRevision(DatabaseRevision version) {
        return new LineageSnapshot(raw, mapped, documents, catalog, version.catalogVersion(), version);
    }
}
