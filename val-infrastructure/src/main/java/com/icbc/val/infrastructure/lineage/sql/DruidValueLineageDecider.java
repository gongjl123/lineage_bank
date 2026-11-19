package com.icbc.val.infrastructure.lineage.sql;

import com.icbc.val.domain.model.lineage.LineageSource;
import com.icbc.val.domain.model.lineage.graph.ValueLineageDecider;
import com.icbc.val.domain.model.lineage.graph.ValueLineageDecision;
import com.alibaba.druid.DbType;
import com.alibaba.druid.sql.SQLUtils;
import com.alibaba.druid.sql.ast.SQLExpr;
import com.alibaba.druid.sql.ast.SQLStatement;
import com.alibaba.druid.sql.ast.SQLObject;
import com.alibaba.druid.sql.ast.SQLOver;
import com.alibaba.druid.sql.ast.expr.SQLAggregateExpr;
import com.alibaba.druid.sql.ast.expr.SQLCharExpr;
import com.alibaba.druid.sql.ast.statement.SQLExprTableSource;
import com.alibaba.druid.sql.ast.expr.SQLAllColumnExpr;
import com.alibaba.druid.sql.ast.expr.SQLIdentifierExpr;
import com.alibaba.druid.sql.ast.expr.SQLPropertyExpr;
import com.alibaba.druid.sql.ast.statement.SQLCreateTableStatement;
import com.alibaba.druid.sql.ast.statement.SQLInsertStatement;
import com.alibaba.druid.sql.ast.statement.SQLJoinTableSource;
import com.alibaba.druid.sql.ast.statement.SQLSelect;
import com.alibaba.druid.sql.ast.statement.SQLSelectItem;
import com.alibaba.druid.sql.ast.statement.SQLSelectQuery;
import com.alibaba.druid.sql.ast.statement.SQLSelectQueryBlock;
import com.alibaba.druid.sql.ast.statement.SQLSelectStatement;
import com.alibaba.druid.sql.ast.statement.SQLSubqueryTableSource;
import com.alibaba.druid.sql.ast.statement.SQLTableSource;
import com.alibaba.druid.sql.ast.statement.SQLUnionQuery;
import com.alibaba.druid.sql.ast.statement.SQLUpdateSetItem;
import com.alibaba.druid.sql.ast.statement.SQLUpdateStatement;
import com.alibaba.druid.sql.visitor.SQLASTVisitorAdapter;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import java.util.Objects;
import java.util.List;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 使用 Java/Druid 实现 V6 中原由 sqlglot 完成的字段取值血缘判定。
 * 只有 SQL 明确证明实际产出的是其他字段时才移除关系；
 * SQL 缺失、不支持或无效时，保守保留原始关系。
 */
@Component
public class DruidValueLineageDecider implements ValueLineageDecider {
    private static final String AST_MATCHED = "ast_matched";
    private static final String EXPRESSION_KEY = "expression";
    private static final String LOGIC_KEY = "logic";
    private static final String MESSAGE_KEY = "message";
    private static final String ORIGINAL_TARGET_KEY = "original_target";
    private static final String RETAINED_CHAIN_MESSAGE = "，已按完整加工链保留字段值血缘。";
    private static final String SOURCE_PATH_PREFIX = "来源路径 ";
    private static final String SQL_FRAGMENT_KEY = "sql_fragment";
    private static final String TARGET_FIELD_KEY = "target_field";
    private static final String TARGET_KEY = "target";


    @Override
    public boolean canReuseAssessmentForProjection() {
        // 子类可能改变判定语义，因此必须显式声明是否允许复用分析结果。
        return getClass() == DruidValueLineageDecider.class;
    }

    private final SqlParseCache<ParsedSql> cache;

    public DruidValueLineageDecider() {
        this(8192, 8L * 1024 * 1024);
    }

    @Autowired
    public DruidValueLineageDecider(
            @Value("${lineage.sql-cache.max-entries:8192}") int maxEntries,
            @Value("${lineage.sql-cache.max-sql-chars:8388608}") long maxSqlChars) {
        this.cache = new SqlParseCache<>(maxEntries, maxSqlChars);
    }

    @Override
    public Map<String, Object> businessValuePlan(
            Map<String, Object> logic, String expression, List<LineageSource> sources) {
        return new DruidBusinessLabelPlanner().plan(logic, expression, sources);
    }

    @Override
    public String businessReference(Map<String, Object> logic, String expression) {
        try {
            ParsedSql parsed = cache.get(text(logic.get(SQL_FRAGMENT_KEY)).trim(), this::parseSql);
            SQLSelectQueryBlock block =
                    parsed.failure.isEmpty() ? outputSelectBlock(parsed.statement) : null;
            SQLExpr value = parseExpression(expression, parsed.dbType);
            if (block == null || !(value instanceof SQLPropertyExpr column)) {
                return "";
            }
            List<SQLExprTableSource> tables = new ArrayList<>();
            collectBusinessTables(block.getFrom(), tables);
            String alias = identifier(column.getOwner().toString());
            List<SQLExprTableSource> matching =
                    tables.stream()
                            .filter(
                                    table ->
                                            alias.equals(
                                                    identifier(
                                                            table.getAlias() == null
                                                                    ? table.getTableName()
                                                                    : table.getAlias())))
                            .toList();
            if (matching.size() != 1 || "*".equals(Objects.requireNonNull(column.getName()))) {
                return "";
            }
            return identifier(matching.get(0).getExpr().toString())
                    + "::"
                    + identifier(column.getName());
        } catch (RuntimeException exception) {
            return "";
        }
    }

    private void collectBusinessTables(SQLTableSource source, List<SQLExprTableSource> tables) {
        if (source instanceof SQLExprTableSource table
                && (table.getExpr() instanceof SQLIdentifierExpr
                        || table.getExpr() instanceof SQLPropertyExpr)) {
            tables.add(table);
        } else if (source instanceof SQLJoinTableSource join) {
            collectBusinessTables(join.getLeft(), tables);
            collectBusinessTables(join.getRight(), tables);
        }
    }

    @Override
    public String businessLiteral(String expression) {
        SQLExpr value = parseExpression(expression, DbType.postgresql);
        return value instanceof SQLCharExpr literal ? literal.getText().trim() : "";
    }

    @Override
    public boolean provesBusinessPassthrough(
            Map<String, Object> logic, String source, String label) {
        try {
            ParsedSql parsed = cache.get(text(logic.get(SQL_FRAGMENT_KEY)).trim(), this::parseSql);
            if (parsed.fragment || !(parsed.statement instanceof SQLSelectStatement statement)) {
                return false;
            }
            SQLSelect select = statement.getSelect();
            if (select.getWithSubQuery() != null
                    || !(select.getQuery() instanceof SQLSelectQueryBlock block)
                    || aggregatesOrTransformsRows(block)) {
                return false;
            }
            String labelExpression = labelExpression(logic);
            return matchesBusinessProjection(logic, source, label, parsed, select, block, labelExpression);
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private boolean matchesBusinessProjection(
            Map<String, Object> logic,
            String source,
            String label,
            ParsedSql parsed,
            SQLSelect select,
            SQLSelectQueryBlock block,
            String labelExpression) {
        SQLExpr value = parseExpression(text(logic.get(EXPRESSION_KEY)), parsed.dbType);
        SQLExpr labelValue = parseExpression(labelExpression, parsed.dbType);
        if (!(value instanceof SQLPropertyExpr column) || !(labelValue instanceof SQLPropertyExpr tag)
                || !identifier(column.getOwner().toString()).equals(identifier(tag.getOwner().toString()))) {
            return false;
        }
        if (!com.icbc.val.domain.model.lineage.graph.ScopedReference.plain(source)
                        .equals(businessReference(logic, text(logic.get(EXPRESSION_KEY))))
                || !com.icbc.val.domain.model.lineage.graph.ScopedReference.plain(label)
                        .equals(businessReference(logic, labelExpression))
                || !block.getSelectList().get(0).getExpr().equals(value)) {
            return false;
        }
        BusinessProofVisitor visitor =
                new BusinessProofVisitor(select, identifier(column.getOwner().toString()));
        select.accept(visitor);
        return visitor.valid;
    }

    private boolean aggregatesOrTransformsRows(SQLSelectQueryBlock block) {
        if (!(block.getFrom() instanceof SQLExprTableSource) || block.getSelectList().size() != 1) {
            return true;
        }
        return block.isDistinct() || block.getGroupBy() != null || block.getQualify() != null
                || hasWindows(block);
    }

    private boolean hasWindows(SQLSelectQueryBlock block) {
        return block.getWindows() != null && !block.getWindows().isEmpty();
    }

    private String labelExpression(Map<String, Object> logic) {
        for (String key : List.of("YWGSBM", "YSGSBM", "BIZ_LABEL")) {
            for (Map.Entry<String, Object> entry : logic.entrySet()) {
                if (key.equalsIgnoreCase(entry.getKey()) && !text(entry.getValue()).isBlank()) {
                    return text(entry.getValue());
                }
            }
        }
        return "";
    }

    private static class DialectVisitor extends SQLASTVisitorAdapter
            implements com.alibaba.druid.sql.dialect.postgresql.visitor.PGASTVisitor,
                    com.alibaba.druid.sql.dialect.oracle.visitor.OracleASTVisitor,
                    com.alibaba.druid.sql.dialect.hive.visitor.HiveASTVisitor {}

    private static final class BusinessProofVisitor extends DialectVisitor {
        private final SQLSelect root;
        private final String alias;
        private boolean valid = true;

        private BusinessProofVisitor(SQLSelect root, String alias) {
            this.root = root;
            this.alias = alias;
        }

        @Override
        public void preVisit(SQLObject item) {
            boolean nestedSelect = item instanceof SQLSelect && item != root;
            if (nestedSelect || item instanceof SQLAggregateExpr
                    || item instanceof SQLOver || item instanceof SQLSubqueryTableSource) {
                valid = false;
            }
            if (item instanceof SQLPropertyExpr property
                    && !(property.getParent() instanceof SQLExprTableSource)
                    && !property.getOwner()
                            .toString()
                            .replace("\"", "")
                            .toUpperCase(Locale.ROOT)
                            .equals(alias)) {
                valid = false;
            }
        }
    }

    @Override
    public boolean suppliesTargetValue(Map<String, Object> relation) {
        return assess(relation).suppliesTargetValue();
    }

    @Override
    public ValueLineageDecision assess(Map<String, Object> relation) {
        Object value = relation.get(LOGIC_KEY);
        Map<String, Object> logic = value instanceof Map<?, ?> map ? stringMap(map) : Map.of();
        String target = text(relation.getOrDefault(ORIGINAL_TARGET_KEY, relation.get(TARGET_KEY)));
        return assessLogic(target, logic);
    }

    public boolean logicSuppliesTargetValue(String target, Map<String, Object> logic) {
        return assessLogic(target, logic).suppliesTargetValue();
    }

    public ValueLineageDecision assessLogic(String target, Map<String, Object> logic) {
        String sql = text(logic.get(SQL_FRAGMENT_KEY)).trim();
        if (sql.isEmpty()) {
            return new ValueLineageDecision(true, "json_explicit", "missing_sql", "");
        }
        try {
            return analyze(target, logic, sql);
        } catch (RuntimeException exception) {
            // 解析成功后，AST 遍历或格式化仍可能遇到不支持的语法，需要一并处理。
            return fallback("analysis_failed", "");
        }
    }

    @Override
    public List<ValueLineageDecision> assessDerivation(
            List<Map<String, Object>> relations, Map<String, Map<String, Object>> transformLogic) {
        List<ValueLineageDecision> decisions =
                new ArrayList<>(relations.stream().map(this::assess).toList());
        for (int index = 0; index < relations.size(); index++) {
            ValueLineageDecision current = decisions.get(index);
            if (current.suppliesTargetValue() || current.requiresReview()) {
                continue;
            }
            Map<String, Object> correction =
                    parentPathCorrection(relations.get(index), transformLogic);
            if (correction == null) {
                correction = siblingPathCorrection(relations.get(index), transformLogic);
            }
            if (correction != null) {
                String status =
                        "parent_path_outputs_target".equals(correction.get("type"))
                                ? "parent_path_matched"
                                : "sibling_path_matched";
                decisions.set(
                        index,
                        new ValueLineageDecision(
                                true,
                                status,
                                "target_value_confirmed_by_path_chain",
                                current.dialect(),
                                correction));
            }
        }
        boolean allClearlyExcluded =
                !decisions.isEmpty()
                        && decisions.stream()
                                .allMatch(decision -> "ast_excluded".equals(Objects.requireNonNull(decision.status())));
        if (allClearlyExcluded) {
            for (int index = 0; index < relations.size(); index++) {
                Map<String, Object> correction = declaredSourceFallback(relations.get(index));
                decisions.set(
                        index,
                        new ValueLineageDecision(
                                true,
                                "fallback",
                                "declared_source_fallback",
                                decisions.get(index).dialect(),
                                correction));
            }
        }
        return List.copyOf(decisions);
    }

    private ValueLineageDecision analyze(String target, Map<String, Object> logic, String sql) {
        ParsedSql parsed = cache.get(sql, this::parseSql);
        String dialect = parsed.dbType == null ? "" : parsed.dbType.name();
        if (!parsed.failure.isEmpty()) {
            return fallback(parsed.failure, dialect);
        }
        if (target == null || target.lastIndexOf("::") < 0 || target.endsWith("::")) {
            return fallback("missing_target", dialect);
        }
        String targetField = identifier(target.substring(target.lastIndexOf("::") + 2));
        ValueLineageDecision insertDecision = classifyInsert(parsed, targetField, dialect);
        if (insertDecision != null) {
            return insertDecision;
        }
        if (parsed.statement instanceof SQLCreateTableStatement create
                && !create.getTableElementList().isEmpty()) {
            return fallback("positional_create", dialect);
        }
        return analyzeProjection(parsed, targetField, logic, dialect);
    }

    private ValueLineageDecision classifyInsert(ParsedSql parsed, String targetField, String dialect) {
        if (!(parsed.statement instanceof SQLInsertStatement insert)) {
            return null;
        }
        if (insert.getPartitions() != null
                && insert.getPartitions().stream()
                        .anyMatch(
                                partition ->
                                        partition.getValue() != null
                                                && simpleName(partition.getTarget())
                                                        .equals(targetField))) {
            return new ValueLineageDecision(true, AST_MATCHED, "static_partition", dialect);
        }
        if (parsed.fragment) {
            return fallback("incomplete_sql_fragment", dialect);
        }
        // INSERT(a,b) SELECT x,y 按位置对应目标字段，不能把 SELECT 别名当作目标列名。
        if (!insert.getColumns().isEmpty()) {
            return fallback("positional_insert", dialect);
        }
        return null;
    }

    private ValueLineageDecision analyzeProjection(ParsedSql parsed, String targetField,
            Map<String, Object> logic, String dialect) {
        Boolean result =
                selectProjectsTarget(parsed, targetField, text(logic.get(EXPRESSION_KEY)).trim());
        if (Boolean.FALSE.equals(result)) {
            Map<String, Object> correction =
                    singleProjectionAliasCorrection(
                            parsed, targetField, text(logic.get(EXPRESSION_KEY)).trim());
            if (correction != null) {
                return new ValueLineageDecision(
                        true,
                        parsed.fragment ? "fragment_matched" : AST_MATCHED,
                        "single_character_output_alias_typo",
                        dialect,
                        correction);
            }
        }
        if (result == null) {
            result = updateAssignsTarget(parsed.statement, targetField);
        }
        if (result == null || (parsed.fragment && !result)) {
            return fallback(
                    parsed.fragment ? "incomplete_sql_fragment" : "unresolved_statement", dialect);
        }
        return projectionDecision(result, parsed.fragment, dialect);
    }

    private ValueLineageDecision projectionDecision(boolean result, boolean fragment, String dialect) {
        String status;
        if (fragment) {
            status = "fragment_matched";
        } else {
            status = result ? AST_MATCHED : "ast_excluded";
        }
        return new ValueLineageDecision(
                result, status, result ? "target_projected" : "target_not_projected", dialect);
    }

    private ParsedSql parseSql(String sql) {
        String compatibleSql = SqlSyntaxCompatibility.normalizeTimeZone(sql);
        String completeSql = SqlSyntaxCompatibility.completePartitionHeader(compatibleSql);
        boolean header = !completeSql.equals(compatibleSql);
        for (DbType dbType : SqlSyntaxCompatibility.dialects(sql)) {
            try {
                List<SQLStatement> statements = SQLUtils.parseStatements(completeSql, dbType);
                if (statements.size() > 1) {
                    return new ParsedSql(null, dbType, false, "multiple_statements");
                }
                if (statements.size() == 1) {
                    return new ParsedSql(statements.get(0), dbType, header, "");
                }
            } catch (RuntimeException ignored) {
                // 继续尝试下一个与 V6 兼容的 SQL 方言。
            }
        }
        // 投影片段只能证明已匹配的来源，不能仅凭局部片段否定其他来源。
        if (!sql.contains(";")
                && !sql.matches(
                        "(?is)^(SELECT|WITH|INSERT|UPDATE|CREATE|DELETE|MERGE|SET|ALTER|DROP|BEGIN|DECLARE)\\b.*")) {
            for (DbType dbType : SqlSyntaxCompatibility.dialects(sql)) {
                try {
                    return new ParsedSql(
                            SQLUtils.parseSingleStatement("SELECT " + sql, dbType),
                            dbType,
                            true,
                            "");
                } catch (RuntimeException ignored) {
                    // 损坏的 SQL 片段仍保留 JSON 明确声明的关系，并附加人工核查提示。
                }
            }
        }
        return new ParsedSql(null, null, false, "parse_failed");
    }

    private ValueLineageDecision fallback(String reason, String dialect) {
        return new ValueLineageDecision(true, "fallback", reason, dialect);
    }

    private Boolean selectProjectsTarget(ParsedSql parsed, String targetField, String expression) {
        SQLSelect select = outputSelect(parsed.statement);
        if (select == null) {
            return null;
        }
        SQLSelectQuery query = select.getQuery();
        if (query instanceof SQLUnionQuery union) {
            query = union.getLeft();
        }
        if (!(query instanceof SQLSelectQueryBlock block)) {
            return null;
        }
        List<SQLSelectItem> projections = block.getSelectList();
        if (projections.isEmpty()
                || projections.stream().anyMatch(item -> containsStar(item.getExpr()))) {
            return null;
        }
        return matchesProjection(projections, targetField, parseExpression(expression, parsed.dbType));
    }

    private Boolean matchesProjection(
            List<SQLSelectItem> projections,
            String targetField,
            SQLExpr parsedExpression) {
        boolean unresolvedExpression = false;
        for (SQLSelectItem projection : projections) {
            String alias = projection.getAlias();
            if (alias != null) {
                if (identifier(alias).equals(targetField)) {
                    return true;
                }
                continue;
            }
            if (simpleName(projection.getExpr()).equals(targetField)) {
                return true;
            }
            if (parsedExpression != null && projection.getExpr().equals(parsedExpression)) {
                return true;
            }
            unresolvedExpression |= parsedExpression == null;
        }
        return unresolvedExpression ? null : false;
    }

    private Boolean updateAssignsTarget(SQLStatement statement, String targetField) {
        if (!(statement instanceof SQLUpdateStatement update)) {
            return null;
        }
        List<SQLUpdateSetItem> assignments = update.getItems();
        if (assignments.isEmpty()) {
            return null;
        }
        boolean unknownColumn = false;
        for (SQLUpdateSetItem assignment : assignments) {
            String name = simpleName(assignment.getColumn());
            if (targetField.equals(name)) {
                return true;
            }
            unknownColumn |= name.isEmpty();
        }
        return unknownColumn ? null : false;
    }

    private SQLSelect outputSelect(SQLStatement statement) {
        if (statement instanceof SQLSelectStatement select) {
            return select.getSelect();
        }
        if (statement instanceof SQLInsertStatement insert) {
            return insert.getQuery();
        }
        if (statement instanceof SQLCreateTableStatement create) {
            return create.getSelect();
        }
        return null;
    }

    private SQLSelectQueryBlock outputSelectBlock(SQLStatement statement) {
        SQLSelect select = outputSelect(statement);
        if (select == null) {
            return null;
        }
        SQLSelectQuery query = select.getQuery();
        if (query instanceof SQLUnionQuery union) {
            query = union.getLeft();
        }
        return query instanceof SQLSelectQueryBlock block ? block : null;
    }

    private Map<String, Object> parentPathCorrection(
            Map<String, Object> relation, Map<String, Map<String, Object>> transformLogic) {
        String target = text(relation.getOrDefault(ORIGINAL_TARGET_KEY, relation.get(TARGET_KEY)));
        String path = text(relation.get("path"));
        Map<String, Object> logic = objectMap(relation.get(LOGIC_KEY));
        if (target.isBlank() || logicSuppliesTargetValue(target, logic)) {
            return null;
        }
        String parent = path;
        while (parent.contains("-")) {
            parent = parent.substring(0, parent.lastIndexOf('-'));
            Map<String, Object> parentLogic = transformLogic.get(parent);
            if (parentLogic == null || text(parentLogic.get(SQL_FRAGMENT_KEY)).isBlank()) {
                continue;
            }
            ValueLineageDecision parentDecision = assessLogic(target, parentLogic);
            if (!parentDecision.suppliesTargetValue() || parentDecision.requiresReview()) {
                continue;
            }
            String targetField = fieldName(target);
            String intermediate = singleProjectedAlias(logic);
            String intermediateText = intermediate.isBlank() ? "中间结果" : "中间字段 " + intermediate;
            return result(
                    "type",
                    "parent_path_outputs_target",
                    "source_path",
                    path,
                    "target_path",
                    parent,
                    "intermediate_field",
                    intermediate,
                    TARGET_FIELD_KEY,
                    targetField,
                    MESSAGE_KEY,
                    SOURCE_PATH_PREFIX
                            + path
                            + " 先生成"
                            + intermediateText
                            + "，父路径 "
                            + parent
                            + " 再输出目标字段 "
                            + targetField
                            + RETAINED_CHAIN_MESSAGE);
        }
        return null;
    }

    private Map<String, Object> siblingPathCorrection(
            Map<String, Object> relation, Map<String, Map<String, Object>> transformLogic) {
        String target = text(relation.getOrDefault(ORIGINAL_TARGET_KEY, relation.get(TARGET_KEY)));
        String path = text(relation.get("path"));
        Map<String, Object> logic = objectMap(relation.get(LOGIC_KEY));
        if (target.isBlank() || !path.contains("-") || logicSuppliesTargetValue(target, logic)) {
            return null;
        }
        String source = text(relation.getOrDefault("original_source", relation.get("source")));
        String sourceField = fieldName(source);
        if (sourceField.isBlank()) {
            return null;
        }
        List<String> intermediates = intermediateFields(logic, sourceField);
        if (intermediates.isEmpty()) {
            return null;
        }
        String targetField = fieldName(target);
        String siblingParent = path.substring(0, path.lastIndexOf('-'));
        List<Map.Entry<String, Map<String, Object>>> siblings =
                transformLogic.entrySet().stream()
                        .filter(
                                entry ->
                                        !entry.getKey().equals(path)
                                                && entry.getKey().contains("-")
                                                && entry.getKey()
                                                        .substring(
                                                                0, entry.getKey().lastIndexOf('-'))
                                                        .equals(siblingParent))
                        .toList();
        for (Map.Entry<String, Map<String, Object>> sibling : siblings) {
            List<String> consumed =
                    intermediates.stream()
                            .filter(
                                    field ->
                                            targetOutputReferencesField(
                                                    targetField, sibling.getValue(), field))
                            .toList();
            if (!consumed.isEmpty()) {
                return siblingCorrection(
                        path, sibling.getKey(), targetField, consumed.get(0), consumed, List.of());
            }
        }
        return chainedSiblingCorrection(path, targetField, intermediates, siblings);
    }

    private Map<String, Object> chainedSiblingCorrection(
            String path,
            String targetField,
            List<String> intermediates,
            List<Map.Entry<String, Map<String, Object>>> siblings) {
        Deque<ChainStep> pending = new ArrayDeque<>();
        intermediates.forEach(
                field -> pending.addLast(new ChainStep(field, List.of(), List.of(field))));
        Set<String> visited = new HashSet<>(intermediates);
        while (!pending.isEmpty()) {
            ChainStep current = pending.removeFirst();
            for (Map.Entry<String, Map<String, Object>> sibling : siblings) {
                if (current.viaPaths().contains(sibling.getKey())) {
                    continue;
                }
                if (targetOutputReferencesField(targetField, sibling.getValue(), current.field())) {
                    return siblingCorrection(
                            path,
                            sibling.getKey(),
                            targetField,
                            current.chainFields().get(0),
                            current.chainFields(),
                            current.viaPaths());
                }
                for (ProjectionDependencies projection :
                        projectionDependencies(text(sibling.getValue().get(SQL_FRAGMENT_KEY)))) {
                    if (projection.name().isBlank()
                            || visited.contains(projection.name())
                            || !projection.fields().contains(current.field())) {
                        continue;
                    }
                    visited.add(projection.name());
                    pending.addLast(
                            new ChainStep(
                                    projection.name(),
                                    append(current.viaPaths(), sibling.getKey()),
                                    append(current.chainFields(), projection.name())));
                }
            }
        }
        return null;
    }

    private List<String> intermediateFields(Map<String, Object> logic, String sourceField) {
        List<String> intermediates = new ArrayList<>();
        for (ProjectionDependencies projection :
                projectionDependencies(text(logic.get(SQL_FRAGMENT_KEY)))) {
            if (!projection.name().isBlank()
                    && projection.fields().contains(sourceField)
                    && !intermediates.contains(projection.name())) {
                intermediates.add(projection.name());
            }
        }
        return intermediates;
    }

    private Map<String, Object> siblingCorrection(
            String sourcePath,
            String targetPath,
            String targetField,
            String firstField,
            List<String> fields,
            List<String> viaPaths) {
        String message =
                viaPaths.isEmpty()
                        ? SOURCE_PATH_PREFIX
                                + sourcePath
                                + " 先生成中间字段 "
                                + firstField
                                + "，同组路径 "
                                + targetPath
                                + " 引用该字段并输出目标字段 "
                                + targetField
                                + RETAINED_CHAIN_MESSAGE
                        : SOURCE_PATH_PREFIX
                                + sourcePath
                                + " 先生成中间字段 "
                                + firstField
                                + "，经同组路径 "
                                + String.join("、", viaPaths)
                                + " 形成 "
                                + String.join(" → ", fields)
                                + "，再由路径 "
                                + targetPath
                                + " 输出目标字段 "
                                + targetField
                                + RETAINED_CHAIN_MESSAGE;
        Map<String, Object> correction =
                result(
                        "type",
                        "sibling_output_feeds_target",
                        "source_path",
                        sourcePath,
                        "target_path",
                        targetPath,
                        "intermediate_field",
                        firstField,
                        "intermediate_fields",
                        fields,
                        TARGET_FIELD_KEY,
                        targetField,
                        MESSAGE_KEY,
                        message);
        if (!viaPaths.isEmpty()) {
            correction.put("via_paths", viaPaths);
        }
        return correction;
    }

    private boolean targetOutputReferencesField(
            String targetField, Map<String, Object> logic, String field) {
        String sql = text(logic.get(SQL_FRAGMENT_KEY)).trim();
        if (sql.isEmpty() || field.isBlank()) {
            return false;
        }
        if (projectionDependencies(sql).stream()
                .anyMatch(
                        projection ->
                                projection.name().equals(targetField)
                                        && projection.fields().contains(field))) {
            return true;
        }
        ParsedSql parsed = cache.get(sql, this::parseSql);
        if (!parsed.failure.isEmpty()
                || parsed.statement == null
                || !(parsed.statement instanceof SQLUpdateStatement update)) {
            return false;
        }
        for (SQLUpdateSetItem assignment : update.getItems()) {
            if (simpleName(assignment.getColumn()).equals(targetField)
                    && referencedFields(assignment.getValue()).contains(field)) {
                return true;
            }
        }
        return false;
    }

    private List<ProjectionDependencies> projectionDependencies(String sql) {
        if (sql.isBlank()) {
            return List.of();
        }
        ParsedSql parsed = cache.get(sql, this::parseSql);
        if (!parsed.failure.isEmpty() || parsed.statement == null) {
            return List.of();
        }
        SQLSelectQueryBlock block = outputSelectBlock(parsed.statement);
        if (block == null) {
            return List.of();
        }
        List<ProjectionDependencies> result = new ArrayList<>();
        for (SQLSelectItem item : block.getSelectList()) {
            result.add(
                    new ProjectionDependencies(
                            projectionName(item),
                            expressionValueFields(item.getExpr(), block, new HashSet<>())));
        }
        return result;
    }

    private Set<String> expressionValueFields(
            SQLExpr expression, SQLSelectQueryBlock query, Set<String> seen) {
        FieldVisitor visitor = new FieldVisitor();
        expression.accept(visitor);
        Set<String> fields = new LinkedHashSet<>();
        visitor.references.forEach(reference -> fields.add(reference.field()));
        for (FieldReference reference : visitor.references) {
            for (SQLSubqueryTableSource source : subqueries(query.getFrom())) {
                String alias = identifier(source.getAlias());
                if (!reference.qualifier().isBlank() && !reference.qualifier().equals(alias)) {
                    continue;
                }
                SQLSelectQueryBlock inner = selectBlock(source.getSelect());
                if (inner == null) {
                    continue;
                }
                String key = System.identityHashCode(inner) + "::" + reference.field();
                if (!seen.add(key)) {
                    continue;
                }
                for (SQLSelectItem item : inner.getSelectList()) {
                    if (!projectionName(item).equals(reference.field())) {
                        continue;
                    }
                    fields.addAll(expressionValueFields(item.getExpr(), inner, seen));
                }
            }
        }
        return Set.copyOf(fields);
    }

    private SQLSelectQueryBlock selectBlock(SQLSelect select) {
        if (select == null) {
            return null;
        }
        SQLSelectQuery query = select.getQuery();
        if (query instanceof SQLUnionQuery union) {
            query = union.getLeft();
        }
        return query instanceof SQLSelectQueryBlock block ? block : null;
    }

    private List<SQLSubqueryTableSource> subqueries(SQLTableSource source) {
        if (source == null) {
            return List.of();
        }
        if (source instanceof SQLSubqueryTableSource subquery) {
            return List.of(subquery);
        }
        if (source instanceof SQLJoinTableSource join) {
            List<SQLSubqueryTableSource> result = new ArrayList<>(subqueries(join.getLeft()));
            result.addAll(subqueries(join.getRight()));
            return result;
        }
        return List.of();
    }

    private Set<String> referencedFields(SQLExpr expression) {
        FieldVisitor visitor = new FieldVisitor();
        expression.accept(visitor);
        return visitor.references.stream()
                .map(FieldReference::field)
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
    }

    private String projectionName(SQLSelectItem item) {
        String alias = item.getAlias();
        return alias == null || alias.isBlank() ? simpleName(item.getExpr()) : identifier(alias);
    }

    private String singleProjectedAlias(Map<String, Object> logic) {
        ParsedSql parsed = cache.get(text(logic.get(SQL_FRAGMENT_KEY)).trim(), this::parseSql);
        SQLSelectQueryBlock block =
                parsed.failure.isEmpty() ? outputSelectBlock(parsed.statement) : null;
        if (block == null || block.getSelectList().size() != 1) {
            return "";
        }
        return identifier(block.getSelectList().get(0).getAlias());
    }

    private Map<String, Object> declaredSourceFallback(Map<String, Object> relation) {
        String targetField =
                fieldName(text(relation.getOrDefault(ORIGINAL_TARGET_KEY, relation.get(TARGET_KEY))));
        String projectedField = singleProjectedAlias(objectMap(relation.get(LOGIC_KEY)));
        String detail =
                projectedField.isBlank()
                        ? "SQL 片段未明确输出目标字段 " + targetField
                        : "SQL 输出别名 " + projectedField + " 与目标字段 " + targetField + " 不同";
        return result(
                "type",
                "declared_source_fallback",
                TARGET_FIELD_KEY,
                targetField,
                "projected_field",
                projectedField,
                MESSAGE_KEY,
                detail + "；该加工定义没有其他可识别的目标值分支，已按 JSON 显式 sources 保留并标记待核查。");
    }

    private Map<String, Object> singleProjectionAliasCorrection(
            ParsedSql parsed, String targetField, String expression) {
        SQLSelectQueryBlock block = outputSelectBlock(parsed.statement);
        if (block == null || block.getSelectList().size() != 1) {
            return null;
        }
        SQLSelectItem item = block.getSelectList().get(0);
        String projectedField = identifier(item.getAlias());
        boolean tooShort = projectedField.isBlank() || Math.min(projectedField.length(), targetField.length()) < 5;
        if (tooShort || !projectedField.matches("[A-Z0-9_]+") || !targetField.matches("[A-Z0-9_]+")
                || !oneEditApart(targetField, projectedField)) {
            return null;
        }
        SQLExpr parsedExpression = parseExpression(expression, parsed.dbType);
        if (parsedExpression == null || !item.getExpr().equals(parsedExpression)) {
            return null;
        }
        return result(
                "type",
                "single_character_output_alias_typo",
                TARGET_FIELD_KEY,
                targetField,
                "projected_field",
                projectedField,
                MESSAGE_KEY,
                "SQL 输出别名 " + projectedField + " 与目标字段 " + targetField + " 相差一个字符，已按显式来源保留字段值血缘。");
    }

    private boolean oneEditApart(String left, String right) {
        if (left.equals(right) || Math.abs(left.length() - right.length()) > 1) {
            return false;
        }
        if (left.length() == right.length()) {
            return oneSubstitutionApart(left, right);
        }
        String shorter = left.length() < right.length() ? left : right;
        String longer = left.length() < right.length() ? right : left;
        int shortIndex = 0;
        int longIndex = 0;
        int differences = 0;
        while (shortIndex < shorter.length() && longIndex < longer.length()) {
            if (shorter.charAt(shortIndex) == longer.charAt(longIndex)) {
                shortIndex++;
                longIndex++;
            } else if (++differences > 1) {
                return false;
            } else {
                longIndex++;
            }
        }
        return true;
    }

    private boolean oneSubstitutionApart(String left, String right) {
        int differences = 0;
        for (int index = 0; index < left.length(); index++) {
            if (left.charAt(index) != right.charAt(index) && ++differences > 1) {
                return false;
            }
        }
        return differences == 1;
    }

    private List<String> append(List<String> values, String value) {
        List<String> result = new ArrayList<>(values);
        result.add(value);
        return List.copyOf(result);
    }

    private String fieldName(String entity) {
        int separator = entity.lastIndexOf("::");
        return separator < 0 ? "" : identifier(entity.substring(separator + 2));
    }

    private Map<String, Object> objectMap(Object value) {
        return value instanceof Map<?, ?> map ? stringMap(map) : Map.of();
    }

    private static Map<String, Object> result(Object... values) {
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        for (int index = 0; index < values.length; index += 2) {
            result.put(String.valueOf(values[index]), values[index + 1]);
        }
        return result;
    }

    private SQLExpr parseExpression(String expression, DbType dbType) {
        if (expression == null || expression.isBlank()) {
            return null;
        }
        if (expression.startsWith("CONST:")) {
            expression = expression.substring(6);
        }
        try {
            return SQLUtils.toSQLExpr(SqlSyntaxCompatibility.normalizeTimeZone(expression), dbType);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private boolean containsStar(SQLExpr expression) {
        StarVisitor visitor = new StarVisitor();
        expression.accept(visitor);
        return visitor.found;
    }

    private String simpleName(SQLExpr expression) {
        if (expression instanceof SQLIdentifierExpr identifier) {
            return identifier(identifier.getName());
        }
        if (expression instanceof SQLPropertyExpr property) {
            return identifier(property.getName());
        }
        return "";
    }

    private String identifier(String value) {
        return value == null ? "" : value.replace("\"", "").toUpperCase(Locale.ROOT);
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private Map<String, Object> stringMap(Map<?, ?> value) {
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        value.forEach((key, item) -> result.put(String.valueOf(key), item));
        return result;
    }

    private record ProjectionDependencies(String name, Set<String> fields) {}

    private record FieldReference(String qualifier, String field) {}

    private record ChainStep(String field, List<String> viaPaths, List<String> chainFields) {}

    private static final class FieldVisitor extends DialectVisitor {
        private final Set<FieldReference> references = new LinkedHashSet<>();

        @Override
        public boolean visit(SQLIdentifierExpr item) {
            references.add(
                    new FieldReference(
                            "", item.getName().replace("\"", "").toUpperCase(Locale.ROOT)));
            return false;
        }

        @Override
        public boolean visit(SQLPropertyExpr item) {
            String qualifier = item.getOwner() == null ? "" : item.getOwner().toString();
            int dot = qualifier.lastIndexOf('.');
            if (dot >= 0) {
                qualifier = qualifier.substring(dot + 1);
            }
            references.add(
                    new FieldReference(
                            qualifier.replace("\"", "").toUpperCase(Locale.ROOT),
                            item.getName().replace("\"", "").toUpperCase(Locale.ROOT)));
            return false;
        }
    }

    private static final class ParsedSql {
        private final SQLStatement statement;
        private final DbType dbType;
        private final boolean fragment;
        private final String failure;

        private ParsedSql(SQLStatement statement, DbType dbType, boolean fragment, String failure) {
            this.statement = statement;
            this.dbType = dbType;
            this.fragment = fragment;
            this.failure = failure;
        }
    }

    private static final class StarVisitor extends DialectVisitor {
        private boolean found;

        @Override
        public boolean visit(SQLAllColumnExpr item) {
            found = true;
            return false;
        }

        @Override
        public boolean visit(SQLPropertyExpr item) {
            found |= "*".equals(item.getName());
            return !found;
        }
    }
}
