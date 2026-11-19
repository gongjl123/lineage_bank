package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.app.api.impl.lineage.LineageEvidencePageQueryDO;
import com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO;
import com.icbc.val.domain.model.lineage.query.LineageTraversalDO;

import com.icbc.val.domain.model.lineage.query.LineageRecordQueryDO;
import com.icbc.val.domain.model.lineage.query.LineageBusinessQueryDO;
import com.icbc.val.domain.model.lineage.graph.LineageReadBusinessGraph;
import com.icbc.val.common.exception.LineageStorageException;

import com.icbc.val.domain.model.lineage.repository.LineageReadRepository;
import com.icbc.val.domain.model.lineage.query.LineageNodeSearchDO;
import com.icbc.val.domain.model.lineage.graph.LineageReadGraph;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import com.icbc.val.api.lineage.param.*;
import com.icbc.val.app.api.impl.lineage.converter.LineagePages;
import com.icbc.val.api.lineage.dto.LineageAssociatedTablesDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessBranchesDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessEvidenceDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessGraphDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessTagsDTO;
import com.icbc.val.api.lineage.dto.LineageDefinitionsPageDTO;
import com.icbc.val.api.lineage.dto.LineageEvidencePageDTO;
import com.icbc.val.api.lineage.dto.LineageGraphDTO;
import com.icbc.val.api.lineage.dto.LineageImpactDTO;
import com.icbc.val.api.lineage.dto.LineageIssueDTO;
import com.icbc.val.api.lineage.dto.LineageLinesDTO;
import com.icbc.val.api.lineage.dto.LineageMappingStatusDTO;
import com.icbc.val.api.lineage.dto.LineageNodeDTO;
import com.icbc.val.common.PlainPage;
import com.icbc.val.api.lineage.dto.LineageStatsDTO;
import com.icbc.val.api.lineage.dto.LineageTableMappingsDTO;
import com.icbc.val.api.lineage.dto.LineageTablePathDTO;
import com.icbc.val.app.api.impl.lineage.converter.LineageResponseConverter;

import com.icbc.val.api.lineage.LineageQueryService;
import com.icbc.val.api.lineage.LineageService;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.domain.model.lineage.graph.BusinessIndex;
import com.icbc.val.domain.model.lineage.graph.LineageGraph;
import org.springframework.stereotype.Service;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 统一查询编排，复用当前请求固定的快照，不承担 HTTP 或返回体封装。 */
@Service
public class LineageQueryServiceImpl implements LineageQueryService {
    private final LineageService store;
    private final LineageReadRepository reads;
    private final boolean rawReadEnabled;
    private final boolean mappedReadEnabled;
    private final boolean detailReadEnabled;
    private final boolean businessReadEnabled;

    public LineageQueryServiceImpl(LineageService store) {
        this(store, null, false);
    }

    public LineageQueryServiceImpl(
            LineageService store, LineageReadRepository reads, boolean rawReadEnabled) {
        this(store, reads, rawReadEnabled, false);
    }

    public LineageQueryServiceImpl(
            LineageService store,
            LineageReadRepository reads,
            boolean rawReadEnabled,
            boolean mappedReadEnabled) {
        this(store, reads, rawReadEnabled, mappedReadEnabled, false);
    }

    public LineageQueryServiceImpl(
            LineageService store,
            LineageReadRepository reads,
            boolean rawReadEnabled,
            boolean mappedReadEnabled,
            boolean detailReadEnabled) {
        this(store, reads, rawReadEnabled, mappedReadEnabled, detailReadEnabled, false);
    }

    public LineageQueryServiceImpl(
            LineageService store,
            LineageReadRepository reads,
            boolean rawReadEnabled,
            boolean mappedReadEnabled,
            boolean detailReadEnabled,
            boolean businessReadEnabled) {
        this(
                store,
                reads,
                rawReadEnabled,
                mappedReadEnabled,
                detailReadEnabled,
                businessReadEnabled,
                "snapshot");
    }

    @Autowired
    public LineageQueryServiceImpl(
            LineageService store,
            LineageReadRepository reads,
            @Value("${lineage.query.raw-read-enabled:false}") boolean rawReadEnabled,
            @Value("${lineage.query.mapped-read-enabled:false}") boolean mappedReadEnabled,
            @Value("${lineage.query.detail-read-enabled:false}") boolean detailReadEnabled,
            @Value("${lineage.query.business-read-enabled:false}") boolean businessReadEnabled,
            @Value("${lineage.query.mode:on-demand}") String mode) {
        boolean onDemand =
                com.icbc.val.domain.model.lineage.LineageQueryMode.parse(mode)
                        == com.icbc.val.domain.model.lineage.LineageQueryMode.ON_DEMAND;
        this.store = store;
        this.reads = reads;
        this.rawReadEnabled = rawReadEnabled || onDemand;
        this.mappedReadEnabled = mappedReadEnabled || onDemand;
        this.detailReadEnabled = detailReadEnabled || onDemand;
        this.businessReadEnabled = businessReadEnabled || onDemand;
        if ((this.rawReadEnabled
                        || this.mappedReadEnabled
                        || this.detailReadEnabled
                        || this.businessReadEnabled)
                && reads == null) {
            throw new IllegalArgumentException("按需查询缺少读取仓储");
        }
    }

    @Override
    public LineageLinesDTO lines(String view) {
        if (detailReadEnabled) {
            return LineageResponseConverter.lines(
                    readRecords(
                            new LineageRecordQueryDO(
                                    LineageRecordQueryDO.Kind.LINES,
                                    view,
                                    "",
                                    "",
                                    "",
                                    "",
                                    "",
                                    "",
                                    0,
                                    1)));
        }
        List<Map<String, Object>> items = new ArrayList<>();
        Map<String, String> scopes = new LinkedHashMap<>();
        for (BusinessLine line : BusinessLine.values()) {
            scopes.put(line.code(), line.code().toUpperCase(Locale.ROOT));
        }
        store.snapshot().documents().values().stream()
                .sorted(Comparator.comparing(item -> item.line()))
                .forEach(
                        item -> {
                            Object app = item.normalized().metadata().get("application");
                            if (app != null) {
                                Object schema = item.normalized().metadata().get("import_schema");
                                scopes.put(
                                        item.line(),
                                        app
                                                + " / "
                                                + (String.valueOf(schema).isBlank()
                                                        ? "多 schema"
                                                        : schema));
                            }
                        });
        for (var scope : scopes.entrySet()) {
            String code = scope.getKey();
            long documents =
                    store.snapshot().documents().values().stream()
                            .filter(item -> item.line().equals(code))
                            .count();
            var tables =
                    nodes(
                            new LineageNodeFilterDO("", "table", "", "all", ""),
                            0,
                            1,
                            "",
                            code,
                            view);
            var columns =
                    nodes(
                            new LineageNodeFilterDO("", "column", "", "all", ""),
                            0,
                            1,
                            "",
                            code,
                            view);
            items.add(
                    result(
                            "id",
                            code,
                            "name",
                            scope.getValue(),
                            "documents",
                            documents,
                            "tables",
                            tables.getTotalNum(),
                            "columns",
                            columns.getTotalNum()));
        }
        return LineageResponseConverter.lines(result("items", items, "lineage_view", view));
    }

    @Override
    public LineageStatsDTO stats(String view) {
        if (detailReadEnabled) {
            return LineageResponseConverter.stats(
                    readRecords(
                            new LineageRecordQueryDO(
                                    LineageRecordQueryDO.Kind.STATS,
                                    view,
                                    "",
                                    "",
                                    "",
                                    "",
                                    "",
                                    "",
                                    0,
                                    1)));
        }
        return LineageResponseConverter.stats(
                mapped(view) ? store.snapshot().mapped().stats() : store.snapshot().raw().stats());
    }

    LineageTableMappingsDTO tableMappings(String q, int offset, int limit) {
        LineagePages.validate(offset, limit, 500);
        return LineageResponseConverter.tableMappings(
                store.tableNameMapper().catalog(q, offset, bounded(limit, 1, 500)), limit);
    }

    LineageMappingStatusDTO mappingStatus(String q, int offset, int limit) {
        LineagePages.validate(offset, limit, 500);
        if (detailReadEnabled) {
            return LineageResponseConverter.mappingStatus(
                    readRecords(
                            new LineageRecordQueryDO(
                                    LineageRecordQueryDO.Kind.MAPPING_STATUS,
                                    "mapped",
                                    "",
                                    "",
                                    "",
                                    q,
                                    "",
                                    "",
                                    offset,
                                    limit)),
                    limit);
        }
        return LineageResponseConverter.mappingStatus(
                store.snapshot().mapped().mappingStatus(q, offset, bounded(limit, 1, 500), null),
                limit);
    }

    @Override
    public LineageBusinessTagsDTO businessTags(
            String q, int offset, int limit, String id, String view) {
        LineagePages.validate(offset, limit, 200);
        if (businessReadEnabled) {
            return LineageResponseConverter.businessTags(
                    readRecords(
                            new LineageRecordQueryDO(
                                    LineageRecordQueryDO.Kind.BUSINESS_SUMMARY,
                                    view,
                                    id,
                                    "",
                                    "",
                                    q,
                                    "",
                                    "",
                                    offset,
                                    limit)),
                    limit);
        }
        BusinessIndex business = business(view);
        String root = id.isBlank() ? "" : resolve(id, view);
        return LineageResponseConverter.businessTags(
                business.catalog(q, offset, bounded(limit, 1, 200), root), limit);
    }

    @Override
    public LineageBusinessGraphDTO businessUpstream(
            String id, String tag, LineageTraversalDO traversalOptions, String view, String scopeMode) {
        return LineageResponseConverter.businessGraph(
                businessLineage(
                        id,
                        tag,
                        "upstream",
                        traversalOptions,
                        view,
                        scopeMode));
    }

    @Override
    public LineageBusinessGraphDTO businessLineage(
            String id,
            String tag,
            String direction,
            LineageTraversalDO traversalOptions,
            String view,
            String scopeMode) {
        requireDirection(direction, true);
        if (businessReadEnabled) {
            bounded(traversalOptions.depth(), 0, 100);
            bounded(traversalOptions.maxNodes(), 1, 1000);
            bounded(traversalOptions.maxEdges(), 1, 5000);
            var context =
                    new LineageBusinessQueryDO(
                            view,
                            id,
                            tag,
                            LineageBusinessQueryDO.Purpose.FIELD,
                            scopeMode,
                            direction);
            return LineageResponseConverter.businessGraph(
                    readBusiness(
                            context,
                            session ->
                                    new LineageReadBusinessGraph(session, context)
                                            .field(
                                                    direction,
                                                    traversalOptions.depth(),
                                                    traversalOptions.maxNodes(),
                                                    traversalOptions.includeConstants(),
                                                    traversalOptions.maxEdges())));
        }
        var snapshot = store.snapshot();
        boolean useMapped = mapped(view);
        LineageGraph selected = useMapped ? snapshot.mapped().projectedGraph() : snapshot.raw();
        String root = useMapped ? snapshot.mapped().resolve(id) : selected.resolve(id);
        Map<String, Object> result =
                selected.business()
                        .fieldLineage(
                                root,
                                tag,
                                direction,
                                new LineageTraversalDO(
                                        traversalOptions.depth(),
                                        bounded(traversalOptions.maxNodes(), 1, 1000),
                                        traversalOptions.includeConstants(),
                                        bounded(traversalOptions.maxEdges(), 1, 5000)),
                                scopeMode);
        return LineageResponseConverter.businessGraph(
                useMapped
                        ? snapshot.mapped().decorateResult(result)
                        : snapshot.catalog().metadata().decorateResult(result));
    }

    LineageBusinessBranchesDTO businessBranches(
            String id, String tag, int offset, int limit, String view) {
        LineagePages.validate(offset, limit, 100);
        if (businessReadEnabled) {
            return LineageResponseConverter.businessBranches(
                    readRecords(
                            new LineageRecordQueryDO(
                                    LineageRecordQueryDO.Kind.BUSINESS_BRANCH,
                                    view,
                                    id,
                                    "",
                                    "",
                                    "",
                                    tag,
                                    "",
                                    offset,
                                    limit)),
                    limit);
        }
        return LineageResponseConverter.businessBranches(
                business(view).branchList(tag, resolve(id, view), offset, bounded(limit, 1, 100)),
                limit);
    }

    LineageBusinessEvidenceDTO businessEvidence(String id, int offset, int limit, String view) {
        LineagePages.validate(offset, limit, 100);
        if (businessReadEnabled) {
            return LineageResponseConverter.businessEvidence(
                    readRecords(
                            new LineageRecordQueryDO(
                                    LineageRecordQueryDO.Kind.BUSINESS_DIAGNOSTIC,
                                    view,
                                    id,
                                    "",
                                    "",
                                    "",
                                    "",
                                    "",
                                    offset,
                                    limit)),
                    limit);
        }
        return LineageResponseConverter.businessEvidence(
                business(view).diagnostics(resolve(id, view), offset, bounded(limit, 1, 100)),
                limit);
    }

    PlainPage<LineageNodeDTO> nodes(
            LineageNodeFilterDO criteria,
            int offset,
            int limit,
            String businessTag,
            String line,
            String view) {
        LineagePages.validate(offset, limit, 200);
        if (businessReadEnabled && !businessTag.isBlank()) {
            var snapshot = store.snapshot();
            var names =
                    mapped(view)
                            ? List.<com.icbc.val.domain.model.lineage.query.LineageNameMatchDO>of()
                            : snapshot.catalog().metadata().rawSearchScope(criteria.query());
            var filter =
                    new LineageNodeSearchDO(
                            criteria.query(),
                            criteria.kind(),
                            criteria.namespace(),
                            "",
                            criteria.status(),
                            criteria.parentId(),
                            line,
                            "",
                            "",
                            "",
                            names,
                            offset,
                            limit);
            var context =
                    new LineageBusinessQueryDO(
                            view, "", businessTag, LineageBusinessQueryDO.Purpose.SEARCH, "legacy");
            return reads.read(
                    snapshot.revision(),
                    session -> {
                        var page = session.business(context).search(filter);
                        var value =
                                result(
                                        "total",
                                        page.total(),
                                        "offset",
                                        page.offset(),
                                        "items",
                                        page.items().stream().map(item -> item.detail()).toList());
                        return LineageResponseConverter.nodes(
                                mapped(view)
                                        ? value
                                        : snapshot.catalog().metadata().decorateResult(value),
                                limit);
                    });
        }
        if ((mapped(view) ? mappedReadEnabled : rawReadEnabled) && businessTag.isBlank()) {
            var snapshot = store.snapshot();
            var names =
                    mapped(view)
                            ? List.<com.icbc.val.domain.model.lineage.query.LineageNameMatchDO>of()
                            : snapshot.catalog().metadata().rawSearchScope(criteria.query());
            var filter =
                    new LineageNodeSearchDO(
                            criteria.query(),
                            criteria.kind(),
                            criteria.namespace(),
                            "",
                            criteria.status(),
                            criteria.parentId(),
                            line,
                            "",
                            "",
                            "",
                            names,
                            offset,
                            limit);
            return reads.read(
                    snapshot.revision(),
                    session -> {
                        var page = (mapped(view) ? session.mapped() : session).search(filter);
                        var value =
                                result(
                                        "total",
                                        page.total(),
                                        "offset",
                                        page.offset(),
                                        "items",
                                        page.items().stream().map(item -> item.detail()).toList());
                        return LineageResponseConverter.nodes(
                                mapped(view)
                                        ? value
                                        : snapshot.catalog().metadata().decorateResult(value),
                                limit);
                    });
        }
        Set<String> visible =
                businessTag.isBlank() ? null : business(view).matchingNodeIds(businessTag);
        if (!businessTag.isBlank() && visible.isEmpty()) {
            throw new IllegalArgumentException("Unknown business tag: " + businessTag);
        }
        if (mapped(view)) {
            return LineageResponseConverter.nodes(
                    store.snapshot()
                            .mapped()
                            .search(
                                    criteria,
                                    offset,
                                    bounded(limit, 1, 200),
                                    line,
                                    visible),
                    limit);
        }
        var snapshot = store.snapshot();
        return LineageResponseConverter.nodes(
                snapshot.catalog()
                        .metadata()
                        .decorateResult(
                                snapshot.raw()
                                        .search(
                                                new LineageNodeFilterDO(
                                                        "",
                                                        criteria.kind(),
                                                        criteria.namespace(),
                                                        criteria.status(),
                                                        criteria.parentId()),
                                                offset,
                                                bounded(limit, 1, 200),
                                                line,
                                                visible,
                                                id ->
                                                        snapshot.catalog()
                                                                .metadata()
                                                                .matches(
                                                                        snapshot.raw().node(id),
                                                                        criteria.query()))),
                limit);
    }

    @Override
    public LineageNodeDTO node(String id, String view) {
        if ((mapped(view) ? mappedReadEnabled : rawReadEnabled)) {
            var value = readGraph(mapped(view), false, graph -> graph.node(id));
            value.put("lineage_view", view);
            return LineageResponseConverter.node(value);
        }
        Map<String, Object> value =
                mapped(view)
                        ? store.snapshot().mapped().node(id)
                        : store.snapshot()
                                .catalog()
                                .metadata()
                                .decorateResult(store.snapshot().raw().node(id));
        value.put("lineage_view", view);
        return LineageResponseConverter.node(value);
    }

    @Override
    public LineageGraphDTO graph(
            String id,
            String direction,
            LineageTraversalDO traversalOptions,
            String businessTag,
            String view) {
        requireDirection(direction, true);
        if (businessReadEnabled && !businessTag.isBlank()) {
            bounded(traversalOptions.depth(), 0, 100);
            bounded(traversalOptions.maxNodes(), 1, 1000);
            bounded(traversalOptions.maxEdges(), 1, 5000);
            var context =
                    new LineageBusinessQueryDO(
                            view,
                            id,
                            businessTag,
                            LineageBusinessQueryDO.Purpose.ANNOTATION,
                            "legacy");
            return LineageResponseConverter.graph(
                    readBusiness(
                            context,
                            session -> {
                                var value =
                                        new LineageReadGraph(session, id.startsWith("column:"))
                                                .subgraph(
                                                        id,
                                                        direction,
                                                        traversalOptions.depth(),
                                                        traversalOptions.maxNodes(),
                                                        traversalOptions.includeConstants(),
                                                        traversalOptions.maxEdges(),
                                                        null);
                                value.put("value_lineage", id.startsWith("column:"));
                                return new LineageReadBusinessGraph(session, context)
                                        .annotate(value);
                            }));
        }
        if ((mapped(view) ? mappedReadEnabled : rawReadEnabled) && businessTag.isBlank()) {
            bounded(traversalOptions.depth(), 0, 100);
            bounded(traversalOptions.maxNodes(), 1, 1000);
            bounded(traversalOptions.maxEdges(), 1, 5000);
            boolean valueOnly = id.startsWith("column:");
            var value =
                    readGraph(
                            mapped(view),
                            valueOnly,
                            selected ->
                                    selected.subgraph(
                                            id,
                                            direction,
                                            traversalOptions.depth(),
                                            traversalOptions.maxNodes(),
                                            traversalOptions.includeConstants(),
                                            traversalOptions.maxEdges(),
                                            null));
            value.put("value_lineage", valueOnly);
            return LineageResponseConverter.graph(value);
        }
        LineageGraph graph = graph(view);
        String root = resolve(id, view);
        boolean valueOnly = "column".equals(graph.node(root).get("type"));
        Map<String, Object> result =
                graph.subgraph(
                        root,
                        direction,
                        traversalOptions.depth(),
                        bounded(traversalOptions.maxNodes(), 1, 1000),
                        traversalOptions.includeConstants(),
                        bounded(traversalOptions.maxEdges(), 1, 5000),
                        valueOnly
                                ? (source, target, traversal) -> graph.valueEdge(source, target)
                                : null);
        if (!businessTag.isBlank()) {
            if (business(view).matchingNodeIds(businessTag).isEmpty()) {
                throw new IllegalArgumentException("Unknown business tag: " + businessTag);
            }
            result = business(view).annotate(result, businessTag);
        }
        result.put("value_lineage", valueOnly);
        return LineageResponseConverter.graph(
                mapped(view)
                        ? store.snapshot().mapped().decorateResult(result)
                        : store.snapshot().catalog().metadata().decorateResult(result));
    }

    @Override
    public LineageImpactDTO impact(String id, int depth, int maxNodes, String view) {
        if ((mapped(view) ? mappedReadEnabled : rawReadEnabled)) {
            bounded(depth, 0, 100);
            return LineageResponseConverter.impact(
                    readGraph(
                            mapped(view),
                            false,
                            graph -> graph.impact(id, depth, bounded(maxNodes, 1, 50000))));
        }
        return LineageResponseConverter.impact(
                mapped(view)
                        ? store.snapshot().mapped().impact(id, depth, bounded(maxNodes, 1, 50000))
                        : store.snapshot()
                                .catalog()
                                .metadata()
                                .decorateResult(
                                        store.snapshot()
                                                .raw()
                                                .impact(id, depth, bounded(maxNodes, 1, 50000))));
    }

    @Override
    public LineageAssociatedTablesDTO associatedTables(String id, int maxNodes, String view) {
        if ((mapped(view) ? mappedReadEnabled : rawReadEnabled)) {
            return LineageResponseConverter.associatedTables(
                    readGraph(
                            mapped(view),
                            false,
                            graph -> graph.associatedTables(id, bounded(maxNodes, 1, 50000))));
        }
        return LineageResponseConverter.associatedTables(
                mapped(view)
                        ? store.snapshot()
                                .mapped()
                                .associatedTables(id, bounded(maxNodes, 1, 50000))
                        : store.snapshot()
                                .catalog()
                                .metadata()
                                .decorateResult(
                                        store.snapshot()
                                                .raw()
                                                .associatedTables(
                                                        id, bounded(maxNodes, 1, 50000))));
    }

    @Override
    public LineageTablePathDTO tablePath(
            String id,
            String target,
            String direction,
            int maxNodes,
            String businessTag,
            String view) {
        requireDirection(direction, false);
        if (businessReadEnabled && !businessTag.isBlank()) {
            var context =
                    new LineageBusinessQueryDO(
                            view,
                            id,
                            businessTag,
                            LineageBusinessQueryDO.Purpose.ANNOTATION,
                            "legacy");
            return LineageResponseConverter.tablePath(
                    readBusiness(
                            context,
                            session ->
                                    new LineageReadBusinessGraph(session, context)
                                            .annotate(
                                                    new LineageReadGraph(session, false)
                                                            .tablePath(
                                                                    id,
                                                                    target,
                                                                    direction,
                                                                    bounded(maxNodes, 1, 50000)))));
        }
        if ((mapped(view) ? mappedReadEnabled : rawReadEnabled) && businessTag.isBlank()) {
            return LineageResponseConverter.tablePath(
                    readGraph(
                            mapped(view),
                            false,
                            graph ->
                                    graph.tablePath(
                                            id, target, direction, bounded(maxNodes, 1, 50000))));
        }
        Map<String, Object> result =
                mapped(view)
                        ? store.snapshot()
                                .mapped()
                                .tablePath(id, target, direction, bounded(maxNodes, 1, 50000))
                        : store.snapshot()
                                .catalog()
                                .metadata()
                                .decorateResult(
                                        store.snapshot()
                                                .raw()
                                                .tablePath(
                                                        id,
                                                        target,
                                                        direction,
                                                        bounded(maxNodes, 1, 50000)));
        return LineageResponseConverter.tablePath(
                businessTag.isBlank() ? result : business(view).annotate(result, businessTag));
    }

    LineageEvidencePageDTO evidence(
            LineageEvidencePageQueryDO criteria,
            String businessTag,
            String businessRoot,
            String view,
            String scopeMode) {
        LineagePages.validate(criteria.offset(), criteria.limit(), 100);
        if (!Set.of("proven", "legacy").contains(scopeMode)) {
            throw new IllegalArgumentException("scope_mode must be proven or legacy");
        }
        if (businessReadEnabled && !businessTag.isBlank()) {
            return LineageResponseConverter.evidencePage(
                    readRecords(
                            new LineageRecordQueryDO(
                                    LineageRecordQueryDO.Kind.EVIDENCE,
                                    view,
                                    criteria.id(),
                                    criteria.source(),
                                    criteria.target(),
                                    criteria.query(),
                                    "",
                                    "",
                                    criteria.offset(),
                                    criteria.limit()),
                            new LineageBusinessQueryDO(
                                    view,
                                    businessRoot.isBlank() ? criteria.id() : businessRoot,
                                    businessTag,
                                    LineageBusinessQueryDO.Purpose.EVIDENCE,
                                    scopeMode)),
                    criteria.limit());
        }
        if (detailReadEnabled && businessTag.isBlank()) {
            return LineageResponseConverter.evidencePage(
                    readRecords(
                            new LineageRecordQueryDO(
                                    LineageRecordQueryDO.Kind.EVIDENCE,
                                    view,
                                    criteria.id(),
                                    criteria.source(),
                                    criteria.target(),
                                    criteria.query(),
                                    "",
                                    "",
                                    criteria.offset(),
                                    criteria.limit())),
                    criteria.limit());
        }
        var snapshot = store.snapshot();
        boolean useMapped = mapped(view);
        LineageGraph selected = useMapped ? snapshot.mapped().projectedGraph() : snapshot.raw();
        int pageSize = bounded(criteria.limit(), 1, 100);
        Set<Integer> allowed = null;
        if (!businessTag.isBlank()) {
            String rootId = businessRoot.isBlank() ? criteria.id() : businessRoot;
            String root = useMapped ? snapshot.mapped().resolve(rootId) : selected.resolve(rootId);
            allowed = selected.business().evidenceIndexes(businessTag, root, scopeMode);
        }
        return LineageResponseConverter.evidencePage(
                useMapped
                        ? snapshot.mapped()
                                .evidence(
                                        criteria.id(),
                                        criteria.source(),
                                        criteria.target(),
                                        criteria.offset(),
                                        pageSize,
                                        criteria.query(),
                                        allowed)
                        : snapshot.catalog()
                                .metadata()
                                .decorateResult(
                                        selected.evidence(
                                                criteria.id(),
                                                criteria.source(),
                                                criteria.target(),
                                                criteria.offset(),
                                                pageSize,
                                                criteria.query(),
                                                allowed)),
                criteria.limit());
    }

    LineageDefinitionsPageDTO definitions(String id, int offset, int limit, String q, String view) {
        LineagePages.validate(offset, limit, 100);
        if (detailReadEnabled) {
            return LineageResponseConverter.definitionsPage(
                    readRecords(
                            new LineageRecordQueryDO(
                                    LineageRecordQueryDO.Kind.DEFINITION,
                                    view,
                                    id,
                                    "",
                                    "",
                                    q,
                                    "",
                                    "",
                                    offset,
                                    limit)),
                    limit);
        }
        return LineageResponseConverter.definitionsPage(
                mapped(view)
                        ? store.snapshot()
                                .mapped()
                                .definitions(id, offset, bounded(limit, 1, 100), q)
                        : store.snapshot()
                                .catalog()
                                .metadata()
                                .decorateResult(
                                        store.snapshot()
                                                .raw()
                                                .definitions(
                                                        id, offset, bounded(limit, 1, 100), q)),
                limit);
    }

    PlainPage<LineageIssueDTO> issues(
            String code, String severity, String q, int offset, int limit, String view) {
        LineagePages.validate(offset, limit, 200);
        if (detailReadEnabled) {
            return LineageResponseConverter.issuesPage(
                    readRecords(
                            new LineageRecordQueryDO(
                                    LineageRecordQueryDO.Kind.ISSUE,
                                    view,
                                    "",
                                    "",
                                    "",
                                    q,
                                    code,
                                    severity,
                                    offset,
                                    limit)),
                    limit);
        }
        String needle = q.trim().toUpperCase(Locale.ROOT);
        List<LineageIssue> source =
                mapped(view) ? store.snapshot().mapped().issues() : store.snapshot().raw().issues();
        List<Map<String, Object>> rows =
                source.stream()
                        .filter(item -> code.isBlank() || item.code().equalsIgnoreCase(code))
                        .filter(
                                item ->
                                        severity.isBlank()
                                                || item.severity()
                                                        .name()
                                                        .equalsIgnoreCase(severity))
                        .map(this::issue)
                        .filter(
                                item ->
                                        needle.isBlank()
                                                || item.toString()
                                                        .toUpperCase(Locale.ROOT)
                                                        .contains(needle))
                        .sorted(Comparator.comparing(item -> String.valueOf(item.get("code"))))
                        .toList();
        return LineageResponseConverter.issuesPage(
                result(
                        "total",
                        rows.size(),
                        "offset",
                        offset,
                        "items",
                        rows.stream()
                                .skip(Math.max(0, offset))
                                .limit(bounded(limit, 1, 200))
                                .toList()),
                limit);
    }

    private Map<String, Object> readRecords(LineageRecordQueryDO query) {
        return readRecords(query, null);
    }

    private Map<String, Object> readRecords(
            LineageRecordQueryDO query, LineageBusinessQueryDO business) {
        return reads.read(
                store.snapshot().revision(),
                session -> {
                    String root =
                            mapped(query.view()) && !query.root().isEmpty()
                                    ? session.mapped().resolve(query.root())
                                    : query.root();
                    var selected =
                            new LineageRecordQueryDO(
                                    query.kind(),
                                    query.view(),
                                    root,
                                    query.source(),
                                    query.target(),
                                    query.text(),
                                    query.code(),
                                    query.severity(),
                                    query.offset(),
                                    query.limit());
                    var page =
                            (business == null ? session : session.business(business))
                                    .records(selected);
                    if (Set.of(
                                    LineageRecordQueryDO.Kind.STATS,
                                    LineageRecordQueryDO.Kind.LINES,
                                    LineageRecordQueryDO.Kind.MAPPING_SUMMARY)
                            .contains(query.kind())) {
                        if (page.total() != 1 || page.items().size() != 1) {
                            throw new LineageStorageException("Published aggregate is missing");
                        }
                        return new LinkedHashMap<>(page.items().get(0).detail());
                    }
                    Map<String, Object> result =
                            result(
                                    "total",
                                    page.total(),
                                    "offset",
                                    page.offset(),
                                    "items",
                                    page.items().stream().map(item -> item.detail()).toList());
                    switch (query.kind()) {
                        case EVIDENCE -> {
                            result.put("direct_upstream", page.directUpstream());
                            result.put("direct_downstream", page.directDownstream());
                            result.put("internal", page.internal());
                            result.put("scope", "direct_relations");
                            result.put("unfiltered_total", page.unfilteredTotal());
                            result.put("query", query.text());
                        }
                        case DEFINITION -> {
                            result.put("unfiltered_total", page.unfilteredTotal());
                            result.put("query", query.text());
                        }
                        case MAPPING_STATUS -> {
                            var summary =
                                    session.records(
                                            new LineageRecordQueryDO(
                                                    LineageRecordQueryDO.Kind.MAPPING_SUMMARY,
                                                    "mapped",
                                                    "",
                                                    "",
                                                    "",
                                                    "",
                                                    "",
                                                    "",
                                                    0,
                                                    1));
                            if (summary.total() != 1 || summary.items().size() != 1) {
                                throw new LineageStorageException(
                                        "Published mapping summary is missing");
                            }
                            result.put("summary", summary.items().get(0).detail());
                        }
                        case BUSINESS_SUMMARY -> result.put("root", root);
                        case BUSINESS_BRANCH -> {
                            result.put("root", root);
                            result.put("tag", query.code());
                        }
                        case BUSINESS_DIAGNOSTIC -> {
                            result.put("root", root);
                            result.put("status_counts", page.statusCounts());
                        }
                        default -> {}
                    }
                    if (query.view().equals("mapped")
                            && (query.kind() == LineageRecordQueryDO.Kind.EVIDENCE
                                    || query.kind() == LineageRecordQueryDO.Kind.DEFINITION)) {
                        result.put("lineage_view", "mapped");
                    }
                    return result;
                });
    }

    private Map<String, Object> readBusiness(
            LineageBusinessQueryDO context,
            Function<LineageReadRepository.ReadSession, Map<String, Object>> query) {
        var snapshot = store.snapshot();
        return reads.read(
                snapshot.revision(),
                session -> {
                    var value = query.apply(session.business(context));
                    if (!mapped(context.view())) {
                        return snapshot.catalog().metadata().decorateResult(value);
                    }
                    if (value.get("nodes") instanceof List<?> nodes) {
                        for (Object node : nodes) {
                            @SuppressWarnings("unchecked")
                            var row = (Map<String, Object>) node;
                            row.putIfAbsent("predecessor", null);
                            // 映射图节点沿用历史匹配标记；路径注释保留完整的匹配统计。
                            if (context.purpose() == LineageBusinessQueryDO.Purpose.ANNOTATION
                                    && !Boolean.TRUE.equals(value.get("path_mode"))) {
                                row.remove("business_field_count");
                                row.remove("business_branch_count");
                                row.remove("business_evidence_count");
                            }
                        }
                    }
                    value.put("lineage_view", "mapped");
                    value.put("scope", "explicit_sources_with_table_mapping");
                    value.put("mapping_rule", "table_mapping_and_same_name_field");
                    return value;
                });
    }

    private Map<String, Object> readGraph(
            boolean mapped,
            boolean valueOnly,
            Function<LineageReadGraph, Map<String, Object>> query) {
        var snapshot = store.snapshot();
        return reads.read(
                snapshot.revision(),
                session -> {
                    var value =
                            query.apply(
                                    new LineageReadGraph(
                                            mapped ? session.mapped() : session, valueOnly));
                    if (!mapped) {
                        return snapshot.catalog().metadata().decorateResult(value);
                    }
                    if (value.get("nodes") instanceof List<?> nodes) {
                        for (Object node : nodes) {
                            @SuppressWarnings("unchecked")
                            var row = (Map<String, Object>) node;
                            row.putIfAbsent("predecessor", null);
                        }
                    }
                    value.put("lineage_view", "mapped");
                    value.put("scope", "explicit_sources_with_table_mapping");
                    value.put("mapping_rule", "table_mapping_and_same_name_field");
                    return value;
                });
    }

    private LineageGraph graph(String view) {
        return mapped(view) ? store.snapshot().mapped().projectedGraph() : store.snapshot().raw();
    }

    private BusinessIndex business(String view) {
        return mapped(view)
                ? store.snapshot().mapped().business()
                : store.snapshot().raw().business();
    }

    private String resolve(String id, String view) {
        return mapped(view)
                ? store.snapshot().mapped().resolve(id)
                : store.snapshot().raw().resolve(id);
    }

    private boolean mapped(String view) {
        if (!Set.of("mapped", "raw").contains(view)) {
            throw new IllegalArgumentException("lineage view must be mapped or raw");
        }
        return view.equals("mapped");
    }

    private void requireDirection(String direction, boolean allowBoth) {
        if (!Set.of("upstream", "downstream").contains(direction)
                && !(allowBoth && direction.equals("both"))) {
            throw new IllegalArgumentException("Invalid lineage direction: " + direction);
        }
    }

    private int bounded(int value, int minimum, int maximum) {
        if (value < minimum || value > maximum) {
            throw new IllegalArgumentException(
                    "Value must be between " + minimum + " and " + maximum);
        }
        return value;
    }

    private Map<String, Object> issue(LineageIssue issue) {
        return issue.displayRecord();
    }

    private static Map<String, Object> result(Object... values) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index < values.length; index += 2) {
            result.put(String.valueOf(values[index]), values[index + 1]);
        }
        return result;
    }

    @Override
    public LineageTableMappingsDTO tableMappings(LineageMappingQueryParam param) {
        String q = param.getQ();
        int offset = param.offset();
        int limit = param.getFetchNum();
        return tableMappings(q, offset, limit);
    }

    @Override
    public LineageMappingStatusDTO mappingStatus(LineageMappingQueryParam param) {
        String q = param.getQ();
        int offset = param.offset();
        int limit = param.getFetchNum();
        return mappingStatus(q, offset, limit);
    }

    @Override
    public LineageBusinessTagsDTO businessTags(LineageTagQueryParam param) {
        String q = param.getQ();
        int offset = param.offset();
        int limit = param.getFetchNum();
        String id = param.getId();
        String view = param.getView();
        return businessTags(q, offset, limit, id, view);
    }

    @Override
    public LineageBusinessBranchesDTO businessBranches(LineageBranchQueryParam param) {
        String id = param.getId();
        String tag = param.getTag();
        int offset = param.offset();
        int limit = param.getFetchNum();
        String view = param.getView();
        return businessBranches(id, tag, offset, limit, view);
    }

    @Override
    public LineageBusinessEvidenceDTO businessEvidence(LineageBusinessEvidenceQueryParam param) {
        String id = param.getId();
        int offset = param.offset();
        int limit = param.getFetchNum();
        String view = param.getView();
        return businessEvidence(id, offset, limit, view);
    }

    @Override
    public PlainPage<LineageNodeDTO> nodes(LineageNodeQueryParam param) {
        String q = param.getQ();
        String kind = param.getKind();
        String namespace = param.getNamespace();
        String status = param.getStatus();
        String parentId = param.getParentId();
        int offset = param.offset();
        int limit = param.getFetchNum();
        String businessTag = param.getBusinessTag();
        String line = param.getLine();
        String view = param.getView();
        return nodes(
                new LineageNodeFilterDO(q, kind, namespace, status, parentId),
                offset,
                limit,
                businessTag,
                line,
                view);
    }

    @Override
    public LineageEvidencePageDTO evidence(LineageEvidenceQueryParam param) {
        String id = param.getId();
        String source = param.getSource();
        String target = param.getTarget();
        int offset = param.offset();
        int limit = param.getFetchNum();
        String q = param.getQ();
        String businessTag = param.getBusinessTag();
        String businessRoot = param.getBusinessRoot();
        String view = param.getView();
        String scopeMode = param.getScopeMode();
        return evidence(
                new LineageEvidencePageQueryDO(id, source, target, offset, limit, q),
                businessTag,
                businessRoot,
                view,
                scopeMode);
    }

    @Override
    public LineageDefinitionsPageDTO definitions(LineageDefinitionQueryParam param) {
        String id = param.getId();
        int offset = param.offset();
        int limit = param.getFetchNum();
        String q = param.getQ();
        String view = param.getView();
        return definitions(id, offset, limit, q, view);
    }

    @Override
    public PlainPage<LineageIssueDTO> issues(LineageIssueQueryParam param) {
        String code = param.getCode();
        String severity = param.getSeverity();
        String q = param.getQ();
        int offset = param.offset();
        int limit = param.getFetchNum();
        String view = param.getView();
        return issues(code, severity, q, offset, limit, view);
    }
}
