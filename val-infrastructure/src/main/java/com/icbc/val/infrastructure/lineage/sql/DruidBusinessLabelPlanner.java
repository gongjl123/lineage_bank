package com.icbc.val.infrastructure.lineage.sql;

import com.icbc.val.domain.model.lineage.LineageSource;
import com.icbc.val.domain.model.lineage.enums.SourceKind;
import com.alibaba.druid.DbType;
import com.alibaba.druid.sql.SQLUtils;
import com.alibaba.druid.sql.ast.SQLExpr;
import com.alibaba.druid.sql.ast.expr.*;
import com.alibaba.druid.sql.ast.statement.*;

import java.util.Objects;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 解析可能产出业务标签的表达式；条件谓词中的字面量和技术路由注释不作为输出值。 */
final class DruidBusinessLabelPlanner {
    private static final String AND_SQL = " AND ";
    private static final String BRANCHES_KEY = "branches";
    private static final String CONDITION_KEY = "condition";
    private static final String LITERAL_KEY = "literal";
    private static final String VALUE_KEY = "value";

    Map<String, Object> plan(
            Map<String, Object> logic, String expression, List<LineageSource> sources) {
        String value =
                expression == null ? "" : expression.trim().replaceFirst("(?i)^CONST:\\s*", "");
        if (value.isBlank()) {
            return unknown("缺少标签字段加工表达式");
        }
        for (DbType dialect :
                SqlSyntaxCompatibility.dialects(
                        value + " " + logic.getOrDefault("sql_fragment", ""))) {
            try {
                SQLSelectQueryBlock expressionBlock =
                        select(
                                value.matches("(?is)^SELECT\\b.*") ? value : "SELECT " + value,
                                dialect);
                if (expressionBlock == null || expressionBlock.getSelectList().size() != 1) {
                    continue;
                }
                SQLSelectQueryBlock query = queryBlock(logic, expressionBlock, dialect);
                SQLExpr output = expressionBlock.getSelectList().get(0).getExpr();
                Map<String, Object> result =
                        new LinkedHashMap<>(expression(output, query, sources, 0));
                addGroupInputs(result, output, query, sources);
                if (query != null) {
                    result.put(
                            "filter_condition",
                            query.getWhere() == null ? "" : query.getWhere().toString());
                    result.put(
                            "driver_table",
                            query.getFrom() instanceof SQLExprTableSource table
                                    ? identifier(table.getExpr().toString())
                                    : "");
                }
                return result;
            } catch (RuntimeException ignored) {
                // 尝试其他受支持方言；无效 SQL 不应被猜测成字符串标签。
            }
        }
        return unknown("无法解析标签表达式：" + value.substring(0, Math.min(200, value.length())));
    }

    private void addGroupInputs(
            Map<String, Object> result,
            SQLExpr output,
            SQLSelectQueryBlock query,
            List<LineageSource> sources) {
        if (output instanceof SQLMethodInvokeExpr method
                && "COALESCE".equalsIgnoreCase(Objects.requireNonNull(method.getMethodName()))
                && !method.getArguments().isEmpty()
                && method.getArguments().stream()
                        .allMatch(
                                argument ->
                                        argument instanceof SQLIdentifierExpr
                                                || argument instanceof SQLPropertyExpr)) {
            List<String> inputs = new ArrayList<>();
            for (SQLExpr argument : method.getArguments()) {
                Map<String, Object> input = column(argument, query, sources, 0);
                if (!"ref".equals(Objects.requireNonNull(input.get("op")))) {
                    inputs.clear();
                    break;
                }
                inputs.add(String.valueOf(input.get("ref")));
            }
            if (!inputs.isEmpty()) {
                result.put("group_inputs", inputs.stream().distinct().sorted().toList());
            }
        }
    }

    private SQLSelectQueryBlock queryBlock(
            Map<String, Object> logic,
            SQLSelectQueryBlock expressionBlock,
            DbType dialect) {
        String sql =
                String.valueOf(logic.getOrDefault("sql_fragment", ""))
                        .replaceAll(
                                "(?i)([A-Z_][A-Z0-9_]*)\\$\\{version_num}(?=\\.)", "$1");
        SQLSelectQueryBlock query =
                expressionBlock.getFrom() != null ? expressionBlock : select(sql, dialect);
        if (query == null && !sql.isBlank()) {
            query =
                    select(
                            sql,
                            dialect == DbType.postgresql
                                    ? DbType.oracle
                                    : DbType.postgresql);
            if (query == null
                    && SqlSyntaxCompatibility.dialects(sql).contains(DbType.hive)) {
                query = select(sql, DbType.hive);
            }
        }
        return query;
    }

    private SQLSelectQueryBlock select(String sql, DbType dialect) {
        if (sql.isBlank()) {
            return null;
        }
        try {
            var statements =
                    SQLUtils.parseStatements(
                            SqlSyntaxCompatibility.normalizeTimeZone(sql), dialect);
            if (statements.size() == 1
                    && statements.get(0) instanceof SQLSelectStatement statement
                    && statement.getSelect().getWithSubQuery() == null
                    && statement.getSelect().getQuery() instanceof SQLSelectQueryBlock block) {
                return block;
            }
        } catch (RuntimeException ignored) {
            // 独立字面量或 CASE 片段仍可能解析，但不基于损坏的 SQL 推断表别名绑定。
        }
        return null;
    }

    private Map<String, Object> expression(
            SQLExpr value, SQLSelectQueryBlock query, List<LineageSource> sources, int depth) {
        if (depth > 16) {
            return unknown("标签 SQL 表达式超过16层");
        }
        var literal = literalExpression(value);
        if (literal != null) {
            return literal;
        }
        if (value instanceof SQLIdentifierExpr || value instanceof SQLPropertyExpr) {
            return column(value, query, sources, depth);
        }
        if (value instanceof SQLCaseExpr cases) {
            return caseExpression(cases, query, sources, depth);
        }
        if (value instanceof SQLMethodInvokeExpr method && isCoalescing(method)) {
            return coalescedExpression(method, query, sources, depth);
        }
        String detail = value.toString();
        return unknown("标签表达式暂不支持：" + detail.substring(0, Math.min(200, detail.length())));
    }

    private Map<String, Object> literalExpression(SQLExpr value) {
        if (value == null || value instanceof SQLNullExpr) {
            return Map.of("op", LITERAL_KEY, VALUE_KEY, "");
        }
        if (value instanceof SQLCharExpr literal) {
            return Map.of("op", LITERAL_KEY, VALUE_KEY, literal.getText());
        }
        if (value instanceof SQLNumericLiteralExpr number) {
            return Map.of("op", LITERAL_KEY, VALUE_KEY, number.getNumber().toString());
        }
        return null;
    }

    private boolean isCoalescing(SQLMethodInvokeExpr method) {
        return "COALESCE".equalsIgnoreCase(Objects.requireNonNull(method.getMethodName()))
                || ("NVL".equalsIgnoreCase(Objects.requireNonNull(method.getMethodName()))
                        && method.getArguments().size() == 2);
    }

    private Map<String, Object> coalescedExpression(
            SQLMethodInvokeExpr method,
            SQLSelectQueryBlock query,
            List<LineageSource> sources,
            int depth) {
        List<Map<String, Object>> branches = new ArrayList<>();
        List<String> guards = new ArrayList<>();
        for (SQLExpr argument : method.getArguments()) {
            if (argument instanceof SQLNullExpr) {
                continue;
            }
            List<String> conditions = new ArrayList<>(guards);
            conditions.add("(" + argument + ") IS NOT NULL");
            branches.add(
                    Map.of(
                            CONDITION_KEY,
                            String.join(AND_SQL, conditions),
                            VALUE_KEY,
                            expression(argument, query, sources, depth + 1)));
            if (argument instanceof SQLCharExpr || argument instanceof SQLNumericLiteralExpr) {
                break;
            }
            guards.add("(" + argument + ") IS NULL");
        }
        return Map.of("op", "case", BRANCHES_KEY, branches);
    }

    private Map<String, Object> caseExpression(
            SQLCaseExpr cases,
            SQLSelectQueryBlock query,
            List<LineageSource> sources,
            int depth) {
        List<Map<String, Object>> branches = new ArrayList<>();
        List<String> guards = new ArrayList<>();
        List<Map<String, Object>> checks = new ArrayList<>();
        for (SQLCaseExpr.Item item : cases.getItems()) {
            if (branches.size() == 64) {
                branches.add(
                        Map.of(
                                CONDITION_KEY,
                                "其余分支未展开",
                                VALUE_KEY,
                                unknown("标签 CASE 超过64个分支，结果已截断")));
                return Map.of("op", "case", BRANCHES_KEY, branches);
            }
            SQLExpr predicate =
                    cases.getValueExpr() == null
                            ? item.getConditionExpr()
                            : new SQLBinaryOpExpr(
                                    cases.getValueExpr().clone(),
                                    SQLBinaryOperator.Equality,
                                    item.getConditionExpr().clone());
            String condition = predicate.toString();
            Map<String, Object> check = equality(predicate, query, sources, depth);
            List<String> currentGuards = new ArrayList<>(guards);
            currentGuards.add("(" + condition + ") IS TRUE");
            List<Map<String, Object>> currentChecks = new ArrayList<>(checks);
            if (!check.isEmpty()) {
                Map<String, Object> positive = new LinkedHashMap<>(check);
                positive.put("expected", true);
                currentChecks.add(positive);
                Map<String, Object> negative = new LinkedHashMap<>(check);
                negative.put("expected", false);
                checks.add(negative);
            }
            branches.add(
                    Map.of(
                            CONDITION_KEY,
                            String.join(AND_SQL, currentGuards),
                            "checks",
                            currentChecks,
                            VALUE_KEY,
                            expression(item.getValueExpr(), query, sources, depth + 1)));
            guards.add("(" + condition + ") IS NOT TRUE");
        }
        branches.add(
                Map.of(
                        CONDITION_KEY,
                        guards.isEmpty() ? "ELSE" : String.join(AND_SQL, guards),
                        "checks",
                        checks,
                        VALUE_KEY,
                        expression(cases.getElseExpr(), query, sources, depth + 1)));
        return Map.of("op", "case", BRANCHES_KEY, branches);
    }

    private Map<String, Object> column(
            SQLExpr value, SQLSelectQueryBlock query, List<LineageSource> sources, int depth) {
        String field =
                identifier(
                        value instanceof SQLPropertyExpr property
                                ? property.getName()
                                : ((SQLIdentifierExpr) value).getName());
        String qualifier =
                value instanceof SQLPropertyExpr property
                        ? identifier(property.getOwner().toString())
                        : "";
        if (qualifier.contains(".")) {
            return Map.of("op", "ref", "ref", qualifier + "::" + field);
        }
        List<SQLTableSource> tables = new ArrayList<>();
        if (query != null) {
            collect(query.getFrom(), tables);
        }
        List<SQLTableSource> matched =
                qualifier.isBlank()
                        ? tables
                        : tables.stream().filter(table -> qualifier.equals(alias(table))).toList();
        if (matched.size() == 1) {
            var resolved = tableColumn(matched.get(0), field, sources, depth);
            if (resolved != null) {
                return resolved;
            }
        }
        // 仅在字段确实未限定表名且不存在竞争 SQL 来源时，才采用 JSON 中明确给出的来源依据。
        if (qualifier.isBlank() && tables.size() <= 1) {
            return unqualifiedReference(sources, field, value);
        }
        return unknown("标签引用无法唯一定位：" + value);
    }

    private Map<String, Object> unqualifiedReference(
            List<LineageSource> sources,
            String field,
            SQLExpr value) {
        List<String> references =
                sources.stream()
                        .filter(source -> source.kind() == SourceKind.COLUMN)
                        .map(LineageSource::ref)
                        .filter(ref -> ref.toUpperCase(Locale.ROOT).endsWith("::" + field))
                        .map(ref -> ref.toUpperCase(Locale.ROOT))
                        .distinct()
                        .toList();
        if (references.size() == 1) {
            return Map.of("op", "ref", "ref", references.get(0));
        }
        return unknown("标签引用无法唯一定位：" + value);
    }

    private Map<String, Object> tableColumn(
            SQLTableSource source,
            String field,
            List<LineageSource> sources,
            int depth) {
        if (source instanceof SQLExprTableSource physical
                && (physical.getExpr() instanceof SQLPropertyExpr
                        || physical.getExpr() instanceof SQLIdentifierExpr)) {
            String table = identifier(physical.getExpr().toString());
            if (table.contains(".")) {
                return Map.of("op", "ref", "ref", table + "::" + field);
            }
        }
        if (source instanceof SQLSubqueryTableSource subquery
                && subquery.getSelect().getWithSubQuery() == null
                && subquery.getSelect().getQuery() instanceof SQLSelectQueryBlock block) {
            List<SQLSelectItem> selected =
                    block.getSelectList().stream()
                            .filter(item -> field.equals(outputName(item)))
                            .toList();
            if (selected.size() == 1) {
                Map<String, Object> nested =
                        expression(selected.get(0).getExpr(), block, sources, depth + 1);
                return block.getWhere() == null
                        ? nested
                        : Map.of(
                                "op",
                                "case",
                                BRANCHES_KEY,
                                List.of(
                                        Map.of(
                                                CONDITION_KEY,
                                                "子查询取数条件：" + block.getWhere(),
                                                VALUE_KEY,
                                                nested)));
            }
        }
        return null;
    }

    private Map<String, Object> equality(
            SQLExpr value, SQLSelectQueryBlock query, List<LineageSource> sources, int depth) {
        if (value instanceof SQLBinaryOpExpr binary
                && binary.getOperator() == SQLBinaryOperator.Equality) {
            SQLExpr left = binary.getLeft();
SQLExpr right = binary.getRight();

            if (left instanceof SQLCharExpr) {
                left = binary.getRight();
                right = binary.getLeft();
            }
            if ((left instanceof SQLPropertyExpr || left instanceof SQLIdentifierExpr)
                    && right instanceof SQLCharExpr literal) {
                Map<String, Object> plan = column(left, query, sources, depth + 1);
                if ("ref".equals(Objects.requireNonNull(plan.get("op")))) {
                    return Map.of("ref", plan.get("ref"), VALUE_KEY, literal.getText());
                }
            }
        }
        return Map.of();
    }

    private void collect(SQLTableSource source, List<SQLTableSource> tables) {
        if (source instanceof SQLJoinTableSource join) {
            collect(join.getLeft(), tables);
            collect(join.getRight(), tables);
        } else if (source != null) {
            tables.add(source);
        }
    }

    private String alias(SQLTableSource table) {
        if (table.getAlias() != null) {
            return identifier(table.getAlias());
        }
        if (table instanceof SQLExprTableSource physical) {
            return identifier(physical.getTableName());
        }
        return identifier("");
    }

    private String outputName(SQLSelectItem item) {
        if (item.getAlias() != null) {
            return identifier(item.getAlias());
        }
        if (item.getExpr() instanceof SQLPropertyExpr property) {
            return identifier(property.getName());
        }
        if (item.getExpr() instanceof SQLIdentifierExpr field) {
            return identifier(field.getName());
        }
        return identifier("");
    }

    private String identifier(String value) {
        return value == null ? "" : value.replace("\"", "").toUpperCase(Locale.ROOT);
    }

    private Map<String, Object> unknown(String reason) {
        return Map.of("op", "unknown", "reason", reason);
    }
}
