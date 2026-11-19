package com.icbc.val.domain.model.lineage;

import com.icbc.val.domain.model.lineage.enums.BusinessLine;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 规范化后的血缘文档；统一标准与历史输入格式，供图构建使用，原始 JSON 另行保留。 */
public record LineageDocumentDO(
        String schemaVersion,
        String datasetId,
        String scriptName,
        List<Derivation> derivations,
        Map<String, Object> metadata) implements java.io.Serializable {

    public LineageDocumentDO {
        derivations = List.copyOf(derivations);
        metadata = Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
    }

    public BusinessLine businessLine(BusinessLine fallback) {
        Object value = metadata.get("business_line");
        return value == null ? fallback : BusinessLine.from(String.valueOf(value));
    }
}
