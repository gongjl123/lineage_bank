package com.icbc.val.domain.model.lineage;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Collections;

/** 单个目标字段的派生定义；来源路径关联转换逻辑，构造时复制集合以稳定快照内容。 */
public record Derivation(
        String target,
        List<LineageSource> sources,
        Map<String, Map<String, Object>> transformLogic,
        Map<String, Object> metadata) implements java.io.Serializable {

    public Derivation {
        sources = List.copyOf(sources);
        Map<String, Map<String, Object>> copiedLogic = new LinkedHashMap<>();
        transformLogic.forEach((key, value) -> copiedLogic.put(key,
                Collections.unmodifiableMap(new LinkedHashMap<>(value))));
        transformLogic = Collections.unmodifiableMap(copiedLogic);
        metadata = Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
    }
}
