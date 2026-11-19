package com.icbc.val.domain.model.lineage.graph;

import java.util.LinkedHashMap;
import java.util.Map;

/** 字段取值血缘的判定结果；对无法确认的情况显式标记不确定，不默认为成功。 */
public record ValueLineageDecision(boolean suppliesTargetValue, String status, String reason, String dialect,
                                   Map<String, Object> correction) implements java.io.Serializable {

    public ValueLineageDecision(boolean suppliesTargetValue, String status, String reason, String dialect) {
        this(suppliesTargetValue, status, reason, dialect, Map.of());
    }

    public ValueLineageDecision {
        correction = correction == null ? Map.of()
                : Map.copyOf(new LinkedHashMap<>(correction));
    }

    public boolean requiresReview() {
        return status.equals("fallback");
    }

    public Map<String, Object> toMap() {
        return Map.of("supplies_target_value", suppliesTargetValue, "status", status,
                "reason", reason, "dialect", dialect, "requires_review", requiresReview());
    }
}
