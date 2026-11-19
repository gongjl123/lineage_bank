package com.icbc.val.domain.model.lineage.graph;

import com.icbc.val.domain.model.lineage.LineageSource;

import java.util.List;
import java.util.Map;

@FunctionalInterface
public interface ValueLineageDecider {

    boolean suppliesTargetValue(Map<String, Object> relation);

    /** 通过 FROM 中的物理表别名解析 SQL 字段；无法确认的绑定保持为空。 */
    default String businessReference(Map<String, Object> logic, String expression) {
        return "";
    }

    default String businessLiteral(String expression) {
        return "";
    }

    /** 保守的字段取值计划，与加工路径上的业务或技术注释分开处理。 */
    default Map<String, Object> businessValuePlan(Map<String, Object> logic, String expression,
                                                  List<LineageSource> sources) {
        String literal = businessLiteral(expression);
        if (!literal.isEmpty()) {
            return Map.of("op", "literal", "value", literal);
        }
        String reference = businessReference(logic, expression);
        return reference.isEmpty() ? Map.of("op", "unknown", "reason", "标签表达式缺少 SQL 解析依据")
                : Map.of("op", "ref", "ref", reference);
    }

    default boolean provesBusinessPassthrough(Map<String, Object> logic, String source, String label) {
        return false;
    }

    /** 只有判定完全基于原始来源、目标、路径和未修改的逻辑，且不依赖视图投影时，才允许显式启用复用。 */
    default boolean canReuseAssessmentForProjection() {
        return false;
    }

    default ValueLineageDecision assess(Map<String, Object> relation) {
        return new ValueLineageDecision(suppliesTargetValue(relation), "json_explicit", "explicit_sources", "");
    }

    default List<ValueLineageDecision> assessDerivation(List<Map<String, Object>> relations,
                                                        Map<String, Map<String, Object>> transformLogic) {
        return relations.stream().map(this::assess).toList();
    }
}
