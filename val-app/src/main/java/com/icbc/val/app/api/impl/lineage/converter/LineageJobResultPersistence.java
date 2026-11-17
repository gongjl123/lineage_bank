package com.icbc.val.app.api.impl.lineage.converter;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyName;
import com.fasterxml.jackson.databind.introspect.Annotated;
import com.fasterxml.jackson.databind.introspect.JacksonAnnotationIntrospector;
import com.icbc.val.api.lineage.dto.LineageWriteResultDTO;
import java.util.Map;

/** 共享任务结果沿用历史存储键名；HTTP 响应的字段规范变化不影响任务恢复。 */
public final class LineageJobResultPersistence {
    private static final ObjectMapper STORAGE = new ObjectMapper().findAndRegisterModules()
            .setAnnotationIntrospector(new JacksonAnnotationIntrospector() {
                @Override public PropertyName findNameForSerialization(Annotated member) {
                    JsonAlias legacy = member.getAnnotation(JsonAlias.class);
                    return legacy != null && legacy.value().length > 0
                            ? PropertyName.construct(legacy.value()[0]) : super.findNameForSerialization(member);
                }
            });
    private LineageJobResultPersistence() { }

    public static Map<String, Object> toMap(LineageWriteResultDTO result) {
        return STORAGE.convertValue(result, new TypeReference<Map<String, Object>>() { });
    }
}
