package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.infrastructure.mapper.LineageImportMapper;
import com.icbc.val.domain.model.lineage.util.LineageDigestUtils;
import com.icbc.val.domain.model.lineage.ImportProgress;
import com.icbc.val.domain.model.lineage.LineageDocumentChangesDO;
import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.domain.model.lineage.LineageStoredDocumentDO;
import com.icbc.val.domain.model.lineage.graph.LineageGraph;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * 对比持久化投影差异，同时考虑跨文档影响与解析器版本变化。
 * 只保留身份和校验摘要；大型 JSON 记录按需序列化，并通过有界批次写入。
 * 写入 fencing token、事务、版本发布与回滚均由调用方管理。
 */
final class IncrementalProjectionWriter {
    private static final String COLUMN_ID_PREFIX = "column:";
    private static final String DERIVATIONS_TABLE = "derivations";
    private static final String DOCUMENTS_TABLE = "documents";
    private static final String ENTITIES_TABLE = "entities";
    private static final String INSERT_INTO_SQL = "INSERT INTO ";
    private static final String ISSUES_TABLE = "issues";
    private static final String PAYLOADS_TABLE = "payloads";
    private static final String UPDATE_SQL = "UPDATE ";

    private final Connection connection;
    private final LineageImportMapper mapper;
    private final ObjectMapper json;
    private final com.fasterxml.jackson.databind.ObjectWriter canonical;
    private final Function<String, String> table;
    private final boolean serverDigest;
    private final Consumer<ImportProgress> progress;
    private long total;
    private long completed;
    private String message;

    IncrementalProjectionWriter(
            Connection connection,
            LineageImportMapper mapper,
            ObjectMapper json,
            Function<String, String> table,
            boolean serverDigest,
            Consumer<ImportProgress> progress) {
        this.connection = connection;
        this.mapper = mapper;
        this.json = json;
        this.canonical =
                json.writer()
                        .with(
                                com.fasterxml.jackson.databind.SerializationFeature
                                        .ORDER_MAP_ENTRIES_BY_KEYS);
        this.table = table;
        this.serverDigest = serverDigest;
        this.progress = progress;
    }

    long write(List<LineageStoredDocumentDO> changed, List<String> removed, LineageGraph graph)
            throws SQLException, JsonProcessingException {
        return write(new LineageDocumentChangesDO(changed, removed), graph);
    }

    long write(LineageDocumentChangesDO changes, LineageGraph graph) throws SQLException, JsonProcessingException {
        var changed = changes.changedDocuments();
        var removed = changes.removedDocuments();
        Map<String, List<String>> oldDocuments = documents();
        Set<String> destinations = new HashSet<>();
        if (changes.applicationReassignment() && !removed.isEmpty() && oldDocuments.keySet().containsAll(removed)
                && changed.stream().noneMatch(item -> oldDocuments.containsKey(item.id()))) {
            changed.forEach(item -> destinations.add(item.id()));
        }
        Diff entities =
                diff(ENTITIES_TABLE, "id,type,parent_id,detail", graph::streamEntityRecordsForStorage);
        Diff derivations =
                documentDiff(destinations, removed,
                        DERIVATIONS_TABLE,
                        "id,document_id,ordinal,target,detail",
                        graph::streamDerivationRecordsForStorage);
        Diff relations =
                documentDiff(destinations, removed,
                        "relations",
                        "id,document_id,derivation_id,source,target,source_ordinal,path,business_tag,detail",
                        graph::streamRelationRecordsForStorage);
        IssueDiff issues = issueDiff(graph.issues());
        Set<String> stalePayloads = new LinkedHashSet<>();
        for (String id : removed) {
            stalePayloads.addAll(oldDocuments.getOrDefault(id, List.of()));
        }
        for (LineageStoredDocumentDO item : changed) {
            List<String> keys = keys(item);
            for (String previous : oldDocuments.getOrDefault(item.id(), List.of())) {
                if (!keys.contains(previous)) {
                    stalePayloads.add(previous);
                }
            }
        }
        List<String> deletedDocuments = removed.stream().filter(oldDocuments::containsKey).toList();
        total =
                entities.size()
                        + derivations.size()
                        + relations.size()
                        + issues.added().size()
                        + issues.removed().size()
                        + 3L * changed.size()
                        + deletedDocuments.size()
                        + stalePayloads.size();
        stage("正在清理受影响的旧关系");
        deleteDetails(relations, destinations);
        deleteDetails(derivations, destinations);
        stage("正在写入新增和修改的文档");
        writeDocuments(changed, oldDocuments);
        stage("正在写入受影响的表和字段");
        upsert(entities, graph::streamEntityRecordsForStorage);
        stage("正在写入受影响的加工定义");
        upsert(derivations, graph::streamDerivationRecordsForStorage);
        stage("正在写入受影响的血缘关系");
        upsert(relations, graph::streamRelationRecordsForStorage);
        stage("正在清理不再使用的节点和文档");
        // 保留的子记录引用已全部更新，可以在保持即时外键检查的情况下继续删除旧记录。
        delete(
                ENTITIES_TABLE,
                entities.removed().stream().filter(id -> id.startsWith(COLUMN_ID_PREFIX)).toList());
        delete(
                ENTITIES_TABLE,
                entities.removed().stream().filter(id -> !id.startsWith(COLUMN_ID_PREFIX)).toList());
        delete(DOCUMENTS_TABLE, deletedDocuments);
        deleteBy(PAYLOADS_TABLE, "key", stalePayloads);
        stage("正在更新受影响的数据提示");
        delete(ISSUES_TABLE, issues.removed());
        try (BoundedJdbcBatch rows =
                batch(
                        INSERT_INTO_SQL
                                + table.apply(ISSUES_TABLE)
                                + " (id,code,severity,document_id,location,message,data) VALUES (?,?,?,?,?,?,?)")) {
            for (Map.Entry<String, LineageIssue> entry : issues.added().entrySet()) {
                Object[] values = issueValues(entry.getValue());
                Object[] row = new Object[7];
                row[0] = entry.getKey();
                System.arraycopy(values, 0, row, 1, values.length);
                rows.add(row);
            }
            rows.flush();
        }
        if (completed != total) {
            throw new IllegalStateException("Incremental write count mismatch");
        }
        return completed;
    }

    private Map<String, List<String>> documents() throws SQLException {
        Map<String, List<String>> result = new HashMap<>();
        mapper.selectDocumentKeys(
                table.apply(DOCUMENTS_TABLE),
                context -> {
                    var row = context.getResultObject();
                    result.put(row.id(), List.of(row.originalKey(), row.normalizedKey()));
                });
        return result;
    }

    private Diff documentDiff(Set<String> destinations, List<String> removed, String name, String columns,
            Supplier<Stream<Map<String, Object>>> source) throws SQLException, JsonProcessingException {
        if (destinations.isEmpty()) {
            return diff(name, columns, source);
        }
        Set<String> oldIds = new LinkedHashSet<>();
        for (int start = 0; start < removed.size(); start += BoundedJdbcBatch.MAX_ROWS) {
            var owners = removed.subList(start, Math.min(start + BoundedJdbcBatch.MAX_ROWS, removed.size()));
            mapper.selectOwnedProjectionIds(table.apply(name), owners, row -> oldIds.add(row.getResultObject()));
        }
        try (var rows = source.get()) {
            var added = rows.filter(row -> destinations.contains(row.get("document")))
                    .map(row -> text(row.get("id"))).collect(java.util.stream.Collectors.toSet());
            return new Diff(name, columns, added, Set.of(), oldIds);
        }
    }

    private void deleteDetails(Diff details, Set<String> destinations) throws SQLException {
        if (destinations.isEmpty()) {
            delete(details.name(), details.removed());
            return;
        }
        var ids = List.copyOf(details.removed());
        for (int start = 0; start < ids.size(); start += BoundedJdbcBatch.MAX_ROWS) {
            var batch = ids.subList(start, Math.min(start + BoundedJdbcBatch.MAX_ROWS, ids.size()));
            completed += mapper.deleteQueryRecords(table.apply(details.name()), batch);
            progress.accept(new ImportProgress("writing", completed, total, "", message));
        }
    }

    private Diff diff(String name, String columns, Supplier<Stream<Map<String, Object>>> source)
            throws SQLException, JsonProcessingException {
        Map<String, String> remaining = new java.util.LinkedHashMap<>();
        // MD5 只用于检测内容变化，不承担安全校验；PostgreSQL/openGauss 在服务端计算摘要，
        // 避免每次导入都通过网络传输未变化的 SQL/JSON 详情。
        mapper.selectProjectionSignatures(
                table.apply(name),
                serverDigest,
                context -> {
                    var row = context.getResultObject();
                    remaining.put(row.id(), serverDigest ? row.detail() : digest(row.detail()));
                });
        Set<String> added = new HashSet<>();
        Set<String> updated = new HashSet<>();
        Map<String, String> uncertain = new LinkedHashMap<>();
        long pendingBytes = 0;
        try (var stream = source.get()) {
            var iterator = stream.iterator();
            while (iterator.hasNext()) {
                Map<String, Object> row = iterator.next();
                String id = String.valueOf(row.get("id"));
                String previous = remaining.remove(id);
                if (previous == null) {
                    added.add(id);
                } else {
                    String detail = json.writeValueAsString(row);
                    if (!previous.equals(digest(detail))) {
                        uncertain.put(id, detail);
                        pendingBytes += 3L * detail.length();
                        if (uncertain.size() >= BoundedJdbcBatch.MAX_ROWS
                                || pendingBytes >= BoundedJdbcBatch.MAX_BYTES) {
                            recheck(name, uncertain, updated);
                            uncertain.clear();
                            pendingBytes = 0;
                        }
                    }
                }
            }
        }
        recheck(name, uncertain, updated);
        return new Diff(name, columns, added, updated, remaining.keySet());
    }

    /** 历史版本或 JVM 重启后，JSON 键顺序及格式可能不同，比较时需消除这些表示差异。 */
    private void recheck(String name, Map<String, String> candidates, Set<String> updated)
            throws SQLException, JsonProcessingException {
        if (candidates.isEmpty()) {
            return;
        }
        for (var row :
                mapper.selectProjectionDetails(
                        table.apply(name), List.copyOf(candidates.keySet()))) {
            if (!json.readTree(row.detail()).equals(json.readTree(candidates.get(row.id())))) {
                updated.add(row.id());
            }
        }
    }

    private IssueDiff issueDiff(List<LineageIssue> issues)
            throws SQLException, JsonProcessingException {
        Map<String, List<String>> byContent = new HashMap<>();
        Map<String, Integer> consumed = new HashMap<>();
        Set<String> occupied = new HashSet<>();
        mapper.selectIssues(
                table.apply(ISSUES_TABLE),
                context -> {
                    var row = context.getResultObject();
                    occupied.add(row.id());
                    try {
                        Object[] values = {
                            row.code(),
                            row.severity(),
                            nullable(row.documentId()),
                            nullable(row.location()),
                            row.message(),
                            canonical.writeValueAsString(json.readValue(row.data(), Object.class))
                        };
                        byContent
                                .computeIfAbsent(
                                        LineageDigestUtils.sha256(json.writeValueAsString(values)),
                                        ignored -> new ArrayList<>())
                                .add(row.id());
                    } catch (JsonProcessingException failure) {
                        throw new LineageStorageException(
                                "Cannot compare persisted lineage issue: " + row.id(), failure);
                    }
                });
        Map<String, LineageIssue> added = new java.util.LinkedHashMap<>();
        for (LineageIssue issue : issues) {
            String content = LineageDigestUtils.sha256(json.writeValueAsString(issueValues(issue)));
            List<String> matches = byContent.get(content);
            int used = consumed.getOrDefault(content, 0);
            if (matches != null && used < matches.size()) {
                consumed.put(content, used + 1);
                continue;
            }
            String prefix = "issue:" + LineageDigestUtils.sha256(content) + ":";
            int occurrence = 0;
            String id;
            do {
                id = LineageDigestUtils.sha256(prefix + occurrence++);
            } while (!occupied.add(id));
            added.put(id, issue);
        }
        Set<String> removed = new HashSet<>();
        byContent.forEach(
                (content, matches) -> {
                    for (int i = consumed.getOrDefault(content, 0); i < matches.size(); i++) {
                        removed.add(matches.get(i));
                    }
                });
        return new IssueDiff(added, removed);
    }

    private Object[] issueValues(LineageIssue issue) throws JsonProcessingException {
        return new Object[] {
            issue.code(),
            issue.severity().name().toLowerCase(Locale.ROOT),
            nullable(issue.document()),
            nullable(issue.location()),
            issue.message(),
            canonical.writeValueAsString(issue.data())
        };
    }

    private void writeDocuments(
            List<LineageStoredDocumentDO> changed, Map<String, List<String>> old)
            throws SQLException, JsonProcessingException {
        String columns =
                "line,filename,hash,original_key,normalized_key,issues,updated_at,application,import_schema,identity_version";
        String assignments =
                String.join(
                        ",",
                        Arrays.stream(columns.split(",")).map(column -> column + "=?").toList());
        try (BoundedJdbcBatch payloadInsert =
                        batch(
                                INSERT_INTO_SQL
                                        + table.apply(PAYLOADS_TABLE)
                                        + " (key,data) VALUES (?,?)");
                BoundedJdbcBatch payloadUpdate =
                        batch(UPDATE_SQL + table.apply(PAYLOADS_TABLE) + " SET data=? WHERE key=?")) {
            for (LineageStoredDocumentDO item : changed) {
                List<String> keys = keys(item);
                List<String> previous = old.getOrDefault(item.id(), List.of());
                byte[][] data = {
                    item.originalJsonBytes(), json.writeValueAsBytes(item.normalized())
                };
                for (int i = 0; i < 2; i++) {
                    if (previous.contains(keys.get(i))) {
                        payloadUpdate.add(data[i], keys.get(i));
                    } else {
                        payloadInsert.add(keys.get(i), data[i]);
                    }
                }
            }
            payloadInsert.flush();
            payloadUpdate.flush();
        }
        try (BoundedJdbcBatch inserts =
                        batch(
                                INSERT_INTO_SQL
                                        + table.apply(DOCUMENTS_TABLE)
                                        + " ("
                                        + columns
                                        + ",id) VALUES (?,?,?,?,?,?,?,?,?,?,?)");
                BoundedJdbcBatch updates =
                        batch(
                                UPDATE_SQL
                                        + table.apply(DOCUMENTS_TABLE)
                                        + " SET "
                                        + assignments
                                        + " WHERE id=?")) {
            for (LineageStoredDocumentDO item : changed) {
                List<String> keys = keys(item);
                Object[] values = {
                    item.line(),
                    item.filename(),
                    item.hash(),
                    keys.get(0),
                    keys.get(1),
                    json.writeValueAsString(item.issues()),
                    Timestamp.from(item.updatedAt()),
                    item.normalized().metadata().get("application"),
                    item.normalized().metadata().get("import_schema"),
                    item.normalized().metadata().getOrDefault("identity_version", 1),
                    item.id()
                };
                if (old.containsKey(item.id())) {
                    updates.add(values);
                } else {
                    inserts.add(values);
                }
            }
            inserts.flush();
            updates.flush();
        }
    }

    private List<String> keys(LineageStoredDocumentDO item) {
        return List.of(
                "original:" + item.id() + ":" + item.hash(),
                "normalized:" + item.id() + ":" + item.hash());
    }

    private void upsert(Diff diff, Supplier<Stream<Map<String, Object>>> source)
            throws SQLException, JsonProcessingException {
        String[] columns = diff.columns().split(",");
        String placeholders = String.join(",", java.util.Collections.nCopies(columns.length, "?"));
        String assignments =
                String.join(
                        ",", Arrays.stream(columns).skip(1).map(column -> column + "=?").toList());
        try (BoundedJdbcBatch inserts =
                        batch(
                                INSERT_INTO_SQL
                                        + table.apply(diff.name())
                                        + " ("
                                        + diff.columns()
                                        + ") VALUES ("
                                        + placeholders
                                        + ")");
                BoundedJdbcBatch updates =
                        batch(
                                UPDATE_SQL
                                        + table.apply(diff.name())
                                        + " SET "
                                        + assignments
                                        + " WHERE id=?");
                var stream = source.get()) {
            var iterator = stream.iterator();
            boolean columnsStarted = false;
            while (iterator.hasNext()) {
                Map<String, Object> row = iterator.next();
                String id = text(row.get("id"));
                if (ENTITIES_TABLE.equals(diff.name()) && !columnsStarted && id.startsWith(COLUMN_ID_PREFIX)) {
                    inserts.flush();
                    updates.flush();
                    columnsStarted = true;
                }
                boolean added = diff.added().contains(id);
                if (!added && !diff.updated().contains(id)) {
                    continue;
                }
                Object[] values = values(diff.name(), row);
                if (added) {
                    inserts.add(values);
                } else {
                    Object[] update = new Object[values.length];
                    System.arraycopy(values, 1, update, 0, values.length - 1);
                    update[values.length - 1] = id;
                    updates.add(update);
                }
            }
            inserts.flush();
            updates.flush();
        }
    }

    private Object[] values(String name, Map<String, Object> row) throws JsonProcessingException {
        String detail = json.writeValueAsString(row);
String id = text(row.get("id"));

        if (ENTITIES_TABLE.equals(name)) {
            return new Object[] {id, text(row.get("type")), nullable(row.get("parent_id")), detail};
        }
        if (DERIVATIONS_TABLE.equals(name)) {
            return new Object[] {
                id,
                text(row.get("document")),
                ((Number) row.get("index")).intValue(),
                text(row.get("target")),
                detail
            };
        }
        return new Object[] {
            id,
            text(row.get("document")),
            text(row.get("derivation_id")),
            text(row.get("source")),
            text(row.get("target")),
            ((Number) row.get("source_index")).intValue(),
            nullable(row.get("path")),
            nullable(LineageRepositoryImpl.businessTag(row)),
            detail
        };
    }

    private void delete(String name, Iterable<String> ids) throws SQLException {
        deleteBy(name, "id", ids);
    }

    private void deleteBy(String name, String column, Iterable<String> ids) throws SQLException {
        try (BoundedJdbcBatch batch =
                batch("DELETE FROM " + table.apply(name) + " WHERE " + column + "=?")) {
            for (String id : ids) {
                batch.add(id);
            }
            batch.flush();
        }
    }

    private BoundedJdbcBatch batch(String sql) throws SQLException {
        return new BoundedJdbcBatch(
                connection.prepareStatement(sql),
                null,
                count -> {
                    completed += count;
                    progress.accept(new ImportProgress("writing", completed, total, "", message));
                });
    }

    private void stage(String text) {
        message = text + "（待整批提交）";
        progress.accept(new ImportProgress("writing", completed, total, "", message));
    }

    private static String digest(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("MD5")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("JDK does not provide MD5", error);
        }
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String nullable(Object value) {
        return value == null || text(value).isBlank() ? null : text(value);
    }

    private record Diff(
            String name,
            String columns,
            Set<String> added,
            Set<String> updated,
            Set<String> removed) {
        long size() {
            return (long) added.size() + updated.size() + removed.size();
        }
    }

    private record IssueDiff(Map<String, LineageIssue> added, Set<String> removed) {}
}
