package com.icbc.val.domain.model.lineage.query;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** 现有持久化图记录；保留领域内部字段格式，不作为 HTTP DTO。 */
public record LineageProjectionRecordDO(String id, Map<String, Object> detail) {
    public LineageProjectionRecordDO {
        detail = Collections.unmodifiableMap(new LinkedHashMap<>(detail));
    }
}
