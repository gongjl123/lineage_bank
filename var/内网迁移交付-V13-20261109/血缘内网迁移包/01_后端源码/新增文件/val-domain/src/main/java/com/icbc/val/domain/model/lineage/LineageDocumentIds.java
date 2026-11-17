package com.icbc.val.domain.model.lineage;

import java.util.List;

public record LineageDocumentIds(List<String> ids) {
    public LineageDocumentIds {
        ids = List.copyOf(ids);
    }
}
