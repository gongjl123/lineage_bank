package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.app.api.impl.lineage.LineagePageRequestDO;

import com.icbc.val.api.lineage.LineageService;
import com.icbc.val.api.lineage.dto.*;
import com.icbc.val.api.lineage.param.AssetLineageTableParam;
import com.icbc.val.app.api.impl.lineage.converter.LineagePages;
import com.icbc.val.app.api.impl.lineage.converter.LineageResponseConverter;
import com.icbc.val.domain.model.lineage.LineageSnapshot;
import com.icbc.val.domain.model.lineage.graph.LineageReadGraph;
import com.icbc.val.domain.model.lineage.catalog.QualifiedReference;
import com.icbc.val.domain.model.lineage.query.*;
import com.icbc.val.domain.model.lineage.repository.LineageReadRepository;
import java.util.*;

/** 资产查询的原始视图读取编排；一个摘要的定位、统计和分页共用读取事务。 */
final class LineageReadAssetQueries {
    private static final String TABLE_KEY = "table";
    private static final String UPSTREAM = "upstream";

    private final LineageService store;
    private final LineageReadRepository reads;
    private final boolean mapped;

    LineageReadAssetQueries(LineageService store, LineageReadRepository reads, boolean mapped) {
        this.store = store;
        this.reads = Objects.requireNonNull(reads);
        this.mapped = mapped;
    }

    AssetLineageResolutionDTO resolve(AssetLineageTableParam identity, int offset, int limit) {
        var snapshot = store.snapshot();
        return reads.read(
                snapshot.revision(),
                session ->
                        resolve(
                                mapped ? session.mapped() : session,
                                snapshot,
                                identity,
                                offset,
                                limit));
    }

    AssetUpstreamTablesDTO upstreamTables(String application, String table, int maxTables) {
        var revision = store.snapshot().revision();
        return reads.read(revision, raw -> {
            var session = raw.mapped();
            var roots = new TreeSet<String>();
            String name = QualifiedReference.identifier(table);
            int offset = 0;
            LineageReadPageDO<LineageProjectionRecordDO> page;
            do {
                page = session.search(filter(name, "", application, "", "", TABLE_KEY,
                        new LineagePageRequestDO(offset, 200)));
                for (var row : page.items()) {
                    roots.add(row.id());
                }
                offset += page.items().size();
                if (page.items().isEmpty() && offset < page.total()) {
                    throw new IllegalStateException("同名表候选分页不完整");
                }
            } while (offset < page.total());
            var graph = new LineageReadGraph(session, false);
            return new UpstreamTableUnion().collect(roots, maxTables, graph::tableSources);
        });
    }

    private AssetLineageResolutionDTO resolve(
            LineageReadRepository.ReadSession session,
            LineageSnapshot snapshot,
            AssetLineageTableParam identity,
            int offset,
            int limit) {
        String name = QualifiedReference.identifier(identity.tableEnName());
        String schema =
                text(identity.dbSchema()).isEmpty()
                        ? ""
                        : QualifiedReference.identifier(identity.dbSchema());
        var filter =
                filter(
                        name,
                        schema,
                        text(identity.belongApp()),
                        text(identity.nodeId()),
                        "",
                        TABLE_KEY,
                        new LineagePageRequestDO(offset, limit));
        var page = session.search(filter);
        if (!text(identity.nodeId()).isEmpty() && page.total() == 0) {
            throw new IllegalArgumentException("所选表已失效或不符合查询条件，请重新选择");
        }
        var candidates = nodes(snapshot, page.items(), session);
        LineageNodeDTO selected = null;
        if (page.total() == 1) {
            if (candidates.isEmpty()) {
                var first = session.search(filter(name, schema, text(identity.belongApp()), text(identity.nodeId()),
                        "", TABLE_KEY, new LineagePageRequestDO(0, 1)));
                selected = nodes(snapshot, first.items(), session).get(0);
            } else {
                selected = candidates.get(0);
            }
        }
        String status;
        if (page.total() == 0) {
            status = "not_found";
        } else {
            if (page.total() == 1) {
                status = "unique";
            } else {
                status = "ambiguous";
            }
        }
        return new AssetLineageResolutionDTO(
                status,
                text(identity.tableEnName()),
                text(identity.belongApp()),
                text(identity.dbSchema()),
                mapped ? "mapped" : "raw",
                LineagePages.of(
                        page.total(),
                        (long) offset,
                        limit,
                        candidates),
                selected);
    }

    AssetLineageResultDTO<AssetLineageSummaryDTO> summary(
            AssetLineageTableParam identity, int offset, int limit) {
        var snapshot = store.snapshot();
        return reads.read(
                snapshot.revision(),
                raw -> {
                    var session = mapped ? raw.mapped() : raw;
                    var resolution = resolve(session, snapshot, identity, offset, limit);
                    var root = resolution.selected();
                    if (root == null) {
                        return new AssetLineageResultDTO<>(resolution, null);
                    }
                    long upstream = root.upstreamCount();
long downstream = root.downstreamCount();
long total = upstream + downstream;

                    var ids = new ArrayList<String>();
                    var directions = new ArrayList<String>();
                    for (String direction : List.of(UPSTREAM, "downstream")) {
                        long start =
                                UPSTREAM.equals(direction)
                                        ? offset
                                        : Math.max(0, (long) offset - upstream);
                        long count = UPSTREAM.equals(direction) ? upstream : downstream;
                        if (start >= count || ids.size() >= limit) {
                            continue;
                        }
                        var page =
                                session.neighbors(
                                        new LineageNeighborQueryDO(
                                                List.of(root.id()),
                                                TABLE_KEY,
                                                direction,
                                                false,
                                                (int) start,
                                                limit - ids.size()));
                        for (var relation : page.items()) {
                            ids.add(
                                    UPSTREAM.equals(direction)
                                            ? relation.source()
                                            : relation.target());
                            directions.add(direction);
                        }
                    }
                    var nodes = new HashMap<String, LineageNodeDTO>();
                    if (!ids.isEmpty()) {
                        nodes(snapshot, session.nodes(ids), session).forEach(row -> nodes.put(row.id(), row));
                    }
                    var items = new ArrayList<AssetLineageRelationDTO>();
                    for (int index = 0; index < ids.size(); index++) {
                        items.add(
                                new AssetLineageRelationDTO(
                                        nodes.get(ids.get(index)), directions.get(index)));
                    }
                    long fields = session.relatedFieldCount(root.id());
                    return new AssetLineageResultDTO<>(
                            resolution,
                            new AssetLineageSummaryDTO(
                                    root,
                                    total > 0 || fields > 0,
                                    upstream,
                                    downstream,
                                    total,
                                    root.fieldCount(),
                                    fields,
                                    LineagePages.of(total, (long) offset, limit, items)));
                });
    }

    String field(String tableId, String fieldName) {
        String normalized = QualifiedReference.parse("LOOKUP.TABLE::" + fieldName).column();
        return reads.read(
                store.snapshot().revision(),
                raw -> {
                    var session = mapped ? raw.mapped() : raw;
                    var page =
                            session.search(
                                    filter(
                                            normalized,
                                            "",
                                            "",
                                            "",
                                            tableId,
                                            "column",
                                            new LineagePageRequestDO(0, 2)));
                    if (page.total() == 0) {
                        throw new IllegalArgumentException("当前表未找到字段：" + fieldName);
                    }
                    if (page.total() > 1) {
                        throw new IllegalArgumentException("当前表存在多个同名字段，请使用字段节点 ID 查询");
                    }
                    return page.items().get(0).id();
                });
    }

    private LineageNodeSearchDO filter(
            String name,
            String schema,
            String application,
            String id,
            String parent,
            String kind,
            LineagePageRequestDO page) {
        return new LineageNodeSearchDO(
                "",
                kind,
                "",
                schema,
                "all",
                parent,
                "",
                application,
                name,
                id,
                List.of(),
                page.offset(),
                page.limit());
    }

    private List<LineageNodeDTO> nodes(LineageSnapshot snapshot, List<LineageProjectionRecordDO> rows, LineageReadRepository.ReadSession session) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<String,Object> page = Map.of("items", rows.stream().map(LineageProjectionRecordDO::detail).toList());
        var fallback = mapped ? com.icbc.val.domain.model.lineage.catalog.DqcMetadataCatalog.disabled() : snapshot.catalog().metadata();
        var display = session.display(page, fallback);
        @SuppressWarnings("unchecked")
        var details = (List<Map<String,Object>>) display.get("items");
        var result = new ArrayList<LineageNodeDTO>();
        for (var detail : details) {
            var node = new LinkedHashMap<>(detail);
            node.put("lineage_view", mapped ? "mapped" : "raw");
            result.add(LineageResponseConverter.node(node));
        }
        return result;
    }

    private String text(String value) {
        return value == null ? "" : value.strip();
    }
}
