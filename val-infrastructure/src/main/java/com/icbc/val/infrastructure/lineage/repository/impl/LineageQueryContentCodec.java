package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.icbc.val.domain.model.lineage.query.LineageQueryRecordDO;
import com.icbc.val.domain.model.lineage.util.LineageDigestUtils;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 查询索引保留筛选字段，较大的展示片段按内容共享。 */
final class LineageQueryContentCodec {
    private final ObjectWriter json;

    LineageQueryContentCodec(ObjectMapper json) {
        // Keep object keys deterministic without changing array order, SQL text or the caller's
        // mapper.
        this.json = json.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    }

    Content split(LineageQueryRecordDO row) throws JsonProcessingException {
        List<String> fields =
                switch (row.kind()) {
                    case EVIDENCE -> List.of("logic");
                    case DEFINITION -> List.of("transform_logic");
                    case BUSINESS_BRANCH -> List.of("label_values", "label_issues");
                    case BUSINESS_DIAGNOSTIC -> List.of("labels", "issues");
                    default -> List.of();
                };
        Map<String, Object> shared = new LinkedHashMap<>();
        for (String field : fields) {
            if (row.detail().containsKey(field)) {
                shared.put(field, row.detail().get(field));
            }
        }
        String content = json.writeValueAsString(shared);
        // 短内容直接内联保存，通常比额外的内容键、数据行及索引占用更小。
        if (content.getBytes(StandardCharsets.UTF_8).length < 1024) {
            return new Content(json.writeValueAsString(row.detail()), null, null);
        }
        Map<String, Object> detail = new LinkedHashMap<>(row.detail());
        fields.forEach(detail::remove);
        return new Content(
                json.writeValueAsString(detail), LineageDigestUtils.sha256(content), content);
    }

    record Content(String detail, String id, String sharedDetail) {}
}
