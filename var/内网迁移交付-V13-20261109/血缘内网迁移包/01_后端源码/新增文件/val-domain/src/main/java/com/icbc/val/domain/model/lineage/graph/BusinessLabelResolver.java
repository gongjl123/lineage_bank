package com.icbc.val.domain.model.lineage.graph;

import com.icbc.val.domain.model.lineage.LineageSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 追踪标签字段的实际取值，不把加工路径上的业务或技术注释当作字段值。 */
final class BusinessLabelResolver {
    private static final int MAX_VALUES = 64;
    private final List<Map<String, Object>> records;
    private final ValueLineageDecider sql;
    private final Map<String, List<Integer>> byTarget = new HashMap<>();
    private final Map<Integer, Map<String, Map<String, Object>>> plans = new HashMap<>();
    private final Map<String, Evaluation> complete = new HashMap<>();

    BusinessLabelResolver(List<Map<String, Object>> records, ValueLineageDecider sql) {
        this.records = records;
        this.sql = sql;
        for (int index = 0; index < records.size(); index++) {
            Map<String, Object> record = records.get(index);
            String ref =
                    text(record.getOrDefault("original_target", record.get("target")))
                            .replaceFirst("(?i)^column:", "")
                            .toUpperCase(Locale.ROOT);
            byTarget.computeIfAbsent(ref, ignored -> new ArrayList<>()).add(index);
        }
    }

    Map<String, Object> resolve(
            Map<String, Object> logic, String expression, List<LineageSource> sources) {
        return resolve(logic, expression, sources, "");
    }

    Map<String, Object> resolve(
            Map<String, Object> logic,
            String expression,
            List<LineageSource> sources,
            String target) {
        Map<String, Object> plan =
                scopedPlan(sql.businessValuePlan(logic, expression, sources), target);
        Evaluation result = evaluate(plan, Set.of(), 0, new int[] {0});
        List<Map<String, Object>> labels = new ArrayList<>();
        for (Map<String, Object> value : result.values()) {
            if (text(value.get("name")).isBlank()) {
                continue;
            }
            Map<String, Object> visible = new LinkedHashMap<>(value);
            visible.remove("_bindings");
            labels.add(Map.copyOf(visible));
        }
        return Map.of(
                "labels",
                List.copyOf(labels),
                "issues",
                result.issues(),
                "driver_table",
                plan.getOrDefault("driver_table", ""),
                "filter_condition",
                plan.getOrDefault("filter_condition", ""));
    }

    private Map<String, Object> scopedPlan(Map<String, Object> plan, String target) {
        Map<String, Object> result = new LinkedHashMap<>();
        plan.forEach(
                (key, value) -> {
                    if (key.equals("ref") && value instanceof String ref && !ref.startsWith("@")) {
                        result.put(key, ScopedReference.inScopeOf(target, ref));
                    } else if (value instanceof Map<?, ?> row) {
                        result.put(key, scopedPlan(object(row), target));
                    } else if (value instanceof List<?> rows) {
                        result.put(
                                key,
                                rows.stream()
                                        .map(
                                                row ->
                                                        row instanceof Map<?, ?> map
                                                                ? scopedPlan(object(map), target)
                                                                : row)
                                        .toList());
                    } else {
                        result.put(key, value);
                    }
                });
        return result;
    }

    private Evaluation evaluate(
            Map<String, Object> plan, Set<String> trail, int depth, int[] budget) {
        if (depth >= 20) {
            return problem("标签追溯超过20层");
        }
        if (++budget[0] > 4096) {
            return problem("标签追溯超过4096个步骤");
        }
        String operation = text(plan.get("op"));
        if (operation.equals("literal")) {
            return new Evaluation(
                    List.of(
                            Map.of(
                                    "name",
                                    text(plan.get("value")),
                                    "conditions",
                                    List.of(),
                                    "evidence",
                                    List.of(),
                                    "_bindings",
                                    Map.of())),
                    List.of());
        }
        if (operation.equals("ref")) {
            return reference(text(plan.get("ref")).toUpperCase(Locale.ROOT), trail, depth, budget);
        }
        if (operation.equals("case")) {
            List<Map<String, Object>> values = new ArrayList<>();
            List<String> issues = new ArrayList<>();
            for (Map<String, Object> branch : rows(plan.get("branches"))) {
                Evaluation result = evaluate(object(branch.get("value")), trail, depth + 1, budget);
                issues.addAll(result.issues());
                for (Map<String, Object> value : result.values()) {
                    Map<String, Object> bindings = object(value.get("_bindings"));
                    boolean impossible = false;
                    for (Map<String, Object> check :
                            rows(branch.getOrDefault("checks", List.of()))) {
                        String ref = text(check.get("ref"));
                        if (bindings.containsKey(ref)
                                && bindings.get(ref).equals(check.get("value"))
                                        != Boolean.TRUE.equals(check.get("expected"))) {
                            impossible = true;
                            break;
                        }
                    }
                    if (!impossible) {
                        values.add(append(value, text(branch.get("condition")), Map.of(), issues));
                    }
                }
                if (values.size() > MAX_VALUES || budget[0] > 4096) {
                    break;
                }
            }
            return bound(values, issues);
        }
        return problem(text(plan.getOrDefault("reason", "标签表达式无法解析")));
    }

    private Evaluation reference(String ref, Set<String> trail, int depth, int[] budget) {
        if (trail.contains(ref)) {
            return problem("标签引用循环：" + ref);
        }
        Evaluation cached = complete.get(ref);
        if (cached != null) {
            return cached;
        }
        List<Integer> choices = byTarget.getOrDefault(ref, List.of());
        if (choices.isEmpty()) {
            return problem("未采集标签字段定义：" + ref);
        }
        Set<String> visited = new LinkedHashSet<>(trail);
        visited.add(ref);
        List<Map<String, Object>> values = new ArrayList<>();
        List<String> issues = new ArrayList<>();
        if (choices.size() > 1) {
            issues.add("标签字段存在多份定义，尚未确认适用分支：" + ref);
        }
        for (int index : choices) {
            Map<String, Object> record = records.get(index);
            Map<String, Map<String, Object>> paths = plans.computeIfAbsent(index, this::valuePlans);
            if (paths.isEmpty()) {
                issues.add("缺少标签字段加工表达式：" + ref);
            }
            for (Map.Entry<String, Map<String, Object>> entry : paths.entrySet()) {
                Evaluation branch = evaluate(entry.getValue(), visited, depth + 1, budget);
                issues.addAll(branch.issues());
                String filter = text(entry.getValue().get("filter_condition"));
                String condition =
                        filter.isBlank() ? "" : ref + " / " + entry.getKey() + " 取数条件：" + filter;
                Map<String, Object> evidence =
                        Map.of(
                                "document",
                                record.get("document"),
                                "target",
                                ref,
                                "path",
                                entry.getKey());
                for (Map<String, Object> value : branch.values()) {
                    Map<String, Object> traced =
                            new LinkedHashMap<>(append(value, condition, evidence, issues));
                    Map<String, Object> bindings =
                            new LinkedHashMap<>(object(value.get("_bindings")));
                    bindings.put(ref, value.get("name"));
                    traced.put("_bindings", Map.copyOf(bindings));
                    values.add(Map.copyOf(traced));
                }
                if (values.size() > MAX_VALUES || budget[0] > 4096) {
                    break;
                }
            }
            if (values.size() > MAX_VALUES || budget[0] > 4096) {
                break;
            }
        }
        Evaluation result = bound(values, issues);
        // 定义缺失、循环或预算不足导致的局部结果不能污染其他根节点的解析。
        if (result.issues().isEmpty()) {
            complete.put(ref, result);
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Map<String, Object>> valuePlans(int index) {
        Map<String, Object> record = records.get(index);
        String target =
                text(record.getOrDefault("original_target", record.get("target")))
                        .toUpperCase(Locale.ROOT);
        // 沿用 V6 明确定义的标签产出字段；编码列或任意描述列必须先有
        // 明确的命名规则，才能被提升为业务展示名称。
        if (!BusinessIndex.BUSINESS_FIELDS.contains(
                target.substring(target.lastIndexOf("::") + 2))) {
            return Map.of();
        }
        List<LineageSource> sources =
                (List<LineageSource>)
                        record.getOrDefault("original_sources", record.get("sources"));
        Map<String, Map<String, Object>> logic =
                (Map<String, Map<String, Object>>) record.get("transform_logic");
        Map<String, Map<String, Object>> result = new java.util.TreeMap<>();
        logic.forEach(
                (path, row) ->
                        result.put(
                                path,
                                scopedPlan(
                                        sql.businessValuePlan(
                                                row,
                                                text(row.get("expression")),
                                                sources.stream()
                                                        .filter(
                                                                source ->
                                                                        source.path().equals(path))
                                                        .toList()),
                                        target.replaceFirst("(?i)^column:", ""))));
        return result;
    }

    private Map<String, Object> append(
            Map<String, Object> value,
            String condition,
            Map<String, Object> evidence,
            List<String> issues) {
        List<String> conditions = new ArrayList<>();
        if (!condition.isBlank()) {
            conditions.add(condition);
        }
        ((List<?>) value.get("conditions")).stream().map(Object::toString).forEach(conditions::add);
        List<Map<String, Object>> basis = new ArrayList<>();
        if (!evidence.isEmpty()) {
            basis.add(evidence);
        }
        basis.addAll(rows(value.get("evidence")));
        if (conditions.size() > 20 || basis.size() > 20) {
            issues.add("标签条件或来源依据超过20项，结果已截断");
        }
        Map<String, Object> result = new LinkedHashMap<>(value);
        result.put("conditions", conditions.stream().distinct().limit(20).toList());
        result.put("evidence", basis.stream().distinct().limit(20).toList());
        return Map.copyOf(result);
    }

    private Evaluation bound(List<Map<String, Object>> values, List<String> issues) {
        List<Map<String, Object>> unique = values.stream().distinct().toList();
        List<String> warnings = new ArrayList<>(issues);
        if (unique.size() > MAX_VALUES) {
            warnings.add("标签候选超过64项，结果已截断");
        }
        return new Evaluation(
                unique.stream().limit(MAX_VALUES).toList(),
                warnings.stream().distinct().sorted().limit(32).toList());
    }

    private Evaluation problem(String message) {
        return new Evaluation(List.of(), List.of(message));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> rows(Object value) {
        return (List<Map<String, Object>>) value;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> object(Object value) {
        return (Map<String, Object>) value;
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private record Evaluation(List<Map<String, Object>> values, List<String> issues)
            implements java.io.Serializable {}
}
