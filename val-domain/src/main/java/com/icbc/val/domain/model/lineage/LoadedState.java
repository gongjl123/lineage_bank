package com.icbc.val.domain.model.lineage;

import com.icbc.val.domain.model.lineage.catalog.CatalogBundle;

import java.util.List;

/** 在同一个数据库事务中读取文档、目录和版本，避免组合出跨版本状态。 */
public record LoadedState(DatabaseRevision revision, List<LineageStoredDocumentDO> documents, CatalogBundle catalog) {
    public LoadedState {
        documents = List.copyOf(documents);
    }
}
