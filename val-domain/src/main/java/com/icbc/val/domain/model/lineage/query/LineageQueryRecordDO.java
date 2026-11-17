package com.icbc.val.domain.model.lineage.query;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** 流式发布一条派生记录，不保留额外的全库记录集合。 */
public record LineageQueryRecordDO(String id, String view, LineageRecordQueryDO.Kind kind, long ordinal,
        String source, String target, String sourceParent, String targetParent, String code, String severity,
        String searchText, Map<String, Object> detail) {
    public LineageQueryRecordDO {
        detail = Collections.unmodifiableMap(new LinkedHashMap<>(detail));
    }

    public LineageQueryRecordDO withDetail(Map<String, Object> value) {
        return new LineageQueryRecordDO(id, view, kind, ordinal, source, target, sourceParent, targetParent, code, severity, searchText, value);
    }
}
