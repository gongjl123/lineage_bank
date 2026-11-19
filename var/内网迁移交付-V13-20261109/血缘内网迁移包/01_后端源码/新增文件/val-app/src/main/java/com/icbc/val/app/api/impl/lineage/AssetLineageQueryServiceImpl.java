package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.query.LineageTraversalDO;

import com.icbc.val.domain.model.lineage.repository.LineageReadRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import com.icbc.val.api.lineage.param.*;
import com.icbc.val.api.lineage.AssetLineageQueryService;
import com.icbc.val.app.api.impl.lineage.converter.LineagePages;
import com.icbc.val.api.lineage.LineageQueryService;
import com.icbc.val.api.lineage.LineageService;
import com.icbc.val.api.lineage.dto.*;
import com.icbc.val.api.lineage.param.AssetLineageTableParam;
import com.icbc.val.domain.model.lineage.catalog.QualifiedReference;
import com.icbc.val.domain.model.lineage.graph.LineageGraph;
import org.springframework.stereotype.Service;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/** 在当前请求对应的已发布图中解析资产业务标识，同时识别映射后的表别名。 */
@Service
public class AssetLineageQueryServiceImpl implements AssetLineageQueryService {
    private final LineageService store;
    private final LineageQueryService queries;
    private final LineageReadAssetQueries rawReads;
    private final LineageReadAssetQueries mappedReads;

    public AssetLineageQueryServiceImpl(LineageService store, LineageQueryService queries) {
        this(store, queries, null, false);
    }

    public AssetLineageQueryServiceImpl(
            LineageService store,
            LineageQueryService queries,
            LineageReadRepository reads,
            boolean rawReadEnabled) {
        this(store, queries, reads, rawReadEnabled, false);
    }

    public AssetLineageQueryServiceImpl(
            LineageService store,
            LineageQueryService queries,
            LineageReadRepository reads,
            boolean rawReadEnabled,
            boolean mappedReadEnabled) {
        this(store, queries, reads, rawReadEnabled, mappedReadEnabled, false);
    }

    public AssetLineageQueryServiceImpl(
            LineageService store,
            LineageQueryService queries,
            LineageReadRepository reads,
            boolean rawReadEnabled,
            boolean mappedReadEnabled,
            boolean businessReadEnabled) {
        this(
                store,
                queries,
                reads,
                rawReadEnabled,
                mappedReadEnabled,
                businessReadEnabled,
                "snapshot");
    }

    @Autowired
    public AssetLineageQueryServiceImpl(
            LineageService store,
            LineageQueryService queries,
            LineageReadRepository reads,
            @Value("${lineage.query.raw-read-enabled:false}") boolean rawReadEnabled,
            @Value("${lineage.query.mapped-read-enabled:false}") boolean mappedReadEnabled,
            @Value("${lineage.query.business-read-enabled:false}") boolean businessReadEnabled,
            @Value("${lineage.query.mode:on-demand}") String mode) {
        boolean onDemand =
                com.icbc.val.domain.model.lineage.LineageQueryMode.parse(mode)
                        == com.icbc.val.domain.model.lineage.LineageQueryMode.ON_DEMAND;
        this.store = store;
        this.queries = queries;
        this.rawReads =
                (rawReadEnabled || businessReadEnabled || onDemand)
                        ? new LineageReadAssetQueries(store, reads, false)
                        : null;
        this.mappedReads =
                (mappedReadEnabled || businessReadEnabled || onDemand)
                        ? new LineageReadAssetQueries(store, reads, true)
                        : null;
    }

    AssetLineageResolutionDTO resolve(AssetLineageTableParam identity, int offset, int limit) {
        page(offset, limit);
        if (identity == null || text(identity.tableEnName()).isEmpty()) {
            throw new IllegalArgumentException("英文表名 tableEnName 必传");
        }
        String table = text(identity.tableEnName());
        String app = text(identity.belongApp());
        String schema = text(identity.dbSchema());
        String view = text(identity.view());
        if (!List.of("raw", "mapped").contains(view)) {
            throw new IllegalArgumentException("view 必须为 mapped 或 raw");
        }
        if (rawReads != null && view.equals("raw")) {
            return rawReads.resolve(identity, offset, limit);
        }
        if (mappedReads != null && view.equals("mapped")) {
            return mappedReads.resolve(identity, offset, limit);
        }
        var snapshot = store.snapshot();
        LineageGraph selected =
                view.equals("raw") ? snapshot.raw() : snapshot.mapped().projectedGraph();
        var ids = new TreeSet<>(selected.findTableIds(table, app, schema));
        if (view.equals("mapped")) {
            for (String original : snapshot.raw().findTableIds(table, app, schema)) {
                ids.add(snapshot.mapped().resolve(original));
            }
        }
        String requested = text(identity.nodeId());
        if (!requested.isEmpty()) {
            if (!ids.contains(requested)) {
                throw new IllegalArgumentException("所选表已失效或不符合查询条件，请重新选择");
            }
            ids.retainAll(List.of(requested));
        }
        String status;
        if (ids.isEmpty()) {
            status = "not_found";
        } else {
            if (ids.size() == 1) {
                status = "unique";
            } else {
                status = "ambiguous";
            }
        }
        LineageNodeDTO root = ids.size() == 1 ? queries.node(ids.first(), view) : null;
        List<LineageNodeDTO> items =
                ids.stream().skip(offset).limit(limit).map(id -> queries.node(id, view)).toList();
        return new AssetLineageResolutionDTO(
                status,
                table,
                app,
                schema,
                view,
                LineagePages.of((long) ids.size(), (long) offset, limit, items),
                root);
    }

    AssetLineageResultDTO<AssetLineageSummaryDTO> summary(
            AssetLineageTableParam identity, int offset, int limit) {
        page(offset, limit);
        if (rawReads != null && identity != null && text(identity.view()).equals("raw")) {
            return rawReads.summary(identity, offset, limit);
        }
        if (mappedReads != null && identity != null && text(identity.view()).equals("mapped")) {
            return mappedReads.summary(identity, offset, limit);
        }
        var resolution = resolve(identity, offset, limit);
        if (resolution.selected() == null) {
            return new AssetLineageResultDTO<>(resolution, null);
        }
        var graph = selectedGraph(identity);
        String id = resolution.selected().id();
        List<String> upstream = graph.directNodeIds(id, "upstream");
List<String> downstream = graph.directNodeIds(id, "downstream");

        List<String> fields = graph.fieldIds(id);
        long relatedFields =
                fields.stream()
                        .filter(
                                field ->
                                        !graph.directNodeIds(field, "upstream").isEmpty()
                                                || !graph.directNodeIds(field, "downstream")
                                                        .isEmpty()
                                                || ((Number)
                                                                        graph.node(field)
                                                                                .get(
                                                                                        "self_reference_count"))
                                                                .longValue()
                                                        > 0)
                        .count();
        var relations = new ArrayList<AssetLineageRelationDTO>();
        long total = (long) upstream.size() + downstream.size();
        long end = Math.min(total, (long) offset + limit);
        for (long index = offset; index < end; index++) {
            boolean source = index < upstream.size();
            String related =
                    source
                            ? upstream.get((int) index)
                            : downstream.get((int) index - upstream.size());
            relations.add(
                    new AssetLineageRelationDTO(
                            queries.node(related, resolution.lineageView()),
                            source ? "upstream" : "downstream"));
        }
        var data =
                new AssetLineageSummaryDTO(
                        resolution.selected(),
                        total > 0 || relatedFields > 0,
                        upstream.size(),
                        downstream.size(),
                        total,
                        fields.size(),
                        relatedFields,
                        LineagePages.of(total, (long) offset, limit, relations));
        return new AssetLineageResultDTO<>(resolution, data);
    }

    @Override
    public AssetLineageResultDTO<LineageGraphDTO> graph(
            AssetLineageTableParam identity,
            String fieldName,
            String direction,
            LineageTraversalDO traversalOptions) {
        trace(direction, traversalOptions.depth(), traversalOptions.maxNodes(), traversalOptions.maxEdges());
        var resolution = resolve(identity, 0, 50);
        return new AssetLineageResultDTO<>(
                resolution,
                resolution.selected() == null
                        ? null
                        : queries.graph(
                                root(identity, resolution, fieldName, false),
                                direction,
                                traversalOptions,
                                "",
                                resolution.lineageView()));
    }

    AssetLineageResultDTO<LineageBusinessTagsDTO> businessTags(
            AssetLineageTableParam identity,
            String fieldName,
            String query,
            int offset,
            int limit) {
        page(offset, limit);
        var resolution = resolve(identity, 0, 50);
        return new AssetLineageResultDTO<>(
                resolution,
                resolution.selected() == null
                        ? null
                        : queries.businessTags(
                                text(query),
                                offset,
                                limit,
                                root(identity, resolution, fieldName, true),
                                resolution.lineageView()));
    }

    @Override
    public AssetLineageResultDTO<LineageBusinessGraphDTO> businessLineage(
            AssetLineageTableParam identity,
            String fieldName,
            String tag,
            String direction,
            LineageTraversalDO traversalOptions,
            String scopeMode) {
        trace(direction, traversalOptions.depth(), traversalOptions.maxNodes(), traversalOptions.maxEdges());
        if (!List.of("proven", "legacy").contains(scopeMode)) {
            throw new IllegalArgumentException("scope_mode 必须为 proven 或 legacy");
        }
        if (text(tag).isEmpty()) {
            throw new IllegalArgumentException("业务标签 tag 必传");
        }
        var resolution = resolve(identity, 0, 50);
        return new AssetLineageResultDTO<>(
                resolution,
                resolution.selected() == null
                        ? null
                        : queries.businessLineage(
                                root(identity, resolution, fieldName, true),
                                text(tag),
                                direction,
                                traversalOptions,
                                resolution.lineageView(),
                                scopeMode));
    }

    private String root(
            AssetLineageTableParam identity,
            AssetLineageResolutionDTO resolution,
            String fieldName,
            boolean required) {
        String field = text(fieldName);
        if (field.isEmpty()) {
            if (required) {
                throw new IllegalArgumentException("字段名 fieldName 必传");
            }
            return resolution.selected().id();
        }
        // 历史 JSON 还允许 *、1、COUNT(1) 等技术字段，不能只按普通字段名校验。
        String normalized = QualifiedReference.parse("LOOKUP.TABLE::" + field).column();
        if (rawReads != null && text(identity.view()).equals("raw")) {
            return rawReads.field(resolution.selected().id(), field);
        }
        if (mappedReads != null && text(identity.view()).equals("mapped")) {
            return mappedReads.field(resolution.selected().id(), field);
        }
        var graph = selectedGraph(identity);
        var matches =
                graph.fieldIds(resolution.selected().id()).stream()
                        .filter(
                                id ->
                                        QualifiedReference.parse(
                                                        String.valueOf(
                                                                graph.node(id)
                                                                        .get("qualified_name")))
                                                .column()
                                                .equals(normalized))
                        .toList();
        if (matches.isEmpty()) {
            throw new IllegalArgumentException("当前表未找到字段：" + field);
        }
        if (matches.size() > 1) {
            throw new IllegalArgumentException("当前表存在多个同名字段，请使用字段节点 ID 查询");
        }
        return matches.get(0);
    }

    private LineageGraph selectedGraph(AssetLineageTableParam identity) {
        return text(identity.view()).equals("raw")
                ? store.snapshot().raw()
                : store.snapshot().mapped().projectedGraph();
    }

    private void page(int offset, int limit) {
        if (offset < 0 || limit < 1 || limit > 200) {
            throw new IllegalArgumentException("offset 不能为负数，limit 应在 1 到 200 之间");
        }
    }

    private void trace(String direction, int depth, int maxNodes, int maxEdges) {
        if (!List.of("both", "upstream", "downstream").contains(direction)) {
            throw new IllegalArgumentException("无效的血缘方向");
        }
        if (depth < 1
                || depth > 100
                || maxNodes < 1
                || maxNodes > 1000
                || maxEdges < 1
                || maxEdges > 5000) {
            throw new IllegalArgumentException(
                    "depth 应在 1 到 100 之间，max_nodes 在 1 到 1000 之间，max_edges 在 1 到 5000 之间");
        }
    }

    private String text(String value) {
        return value == null ? "" : value.strip();
    }

    @Override
    public AssetLineageResolutionDTO resolve(AssetLineagePageParam param) {
        String table = param.getTableEnName();
        String application = param.getBelongApp();
        String schema = param.getDbSchema();
        String nodeId = param.getNodeId();
        String view = param.getView();
        int offset = param.offset();
        int limit = param.getFetchNum();
        return resolve(
                new AssetLineageTableParam(table, application, schema, nodeId, view),
                offset,
                limit);
    }

    @Override
    public AssetLineageResultDTO<AssetLineageSummaryDTO> summary(AssetLineagePageParam param) {
        String table = param.getTableEnName();
        String application = param.getBelongApp();
        String schema = param.getDbSchema();
        String nodeId = param.getNodeId();
        String view = param.getView();
        int offset = param.offset();
        int limit = param.getFetchNum();
        return summary(
                new AssetLineageTableParam(table, application, schema, nodeId, view),
                offset,
                limit);
    }

    @Override
    public AssetLineageResultDTO<LineageBusinessTagsDTO> businessTags(
            AssetLineageTagQueryParam param) {
        String table = param.getTableEnName();
        String application = param.getBelongApp();
        String schema = param.getDbSchema();
        String nodeId = param.getNodeId();
        String view = param.getView();
        String field = param.getFieldName();
        String q = param.getQ();
        int offset = param.offset();
        int limit = param.getFetchNum();
        return businessTags(
                new AssetLineageTableParam(table, application, schema, nodeId, view),
                field,
                q,
                offset,
                limit);
    }
}
