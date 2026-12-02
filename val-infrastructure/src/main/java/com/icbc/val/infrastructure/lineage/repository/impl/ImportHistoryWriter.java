package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.common.exception.LineageDataValidationException;
import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.domain.model.lineage.LineageSharedRecordDO;
import com.icbc.val.infrastructure.entity.LineageImportHistoryTables;
import com.icbc.val.infrastructure.mapper.LineageHistoryMapper;
import com.icbc.val.infrastructure.mapper.LineageHistoryWriteMapper;
import org.apache.ibatis.exceptions.PersistenceException;
import org.apache.ibatis.session.ExecutorType;
import org.apache.ibatis.session.defaults.DefaultSqlSession;
import org.apache.ibatis.transaction.managed.ManagedTransaction;
import org.mybatis.spring.SqlSessionTemplate;

import java.sql.Connection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

final class ImportHistoryWriter {
    private final ObjectMapper json;
    private final int timeoutSeconds;
    private final SqlSessionTemplate sessions;
    private final LineageImportHistoryTables tables;

    ImportHistoryWriter(ObjectMapper json, LineageImportHistoryTables tables, SqlSessionTemplate sessions, int timeoutSeconds) {
        this.json = json;
        this.tables = tables;
        this.sessions = sessions;
        this.timeoutSeconds = timeoutSeconds;
    }

    private void write(Connection connection, Consumer<DefaultSqlSession> work) {
        var configuration = sessions.getSqlSessionFactory().getConfiguration();
        var transaction = new ManagedTransaction(connection, false) {
            @Override
            public Integer getTimeout() {
                return timeoutSeconds;
            }
        };
        try (var session = new DefaultSqlSession(configuration, configuration.newExecutor(transaction, ExecutorType.BATCH), false)) {
            work.accept(session);
            session.flushStatements();
        } catch (PersistenceException failure) {
            var translated = sessions.getPersistenceExceptionTranslator().translateExceptionIfPossible(failure);
            if (translated != null) {
                throw translated;
            }
            throw failure;
        }
    }

    void created(Connection connection, LineageSharedRecordDO record) {
        var data = record.data();
        if ("jobs".equals(record.kind()) && "import".equals(data.get("operation")) && Boolean.FALSE.equals(data.get("dry_run"))) {
            write(connection, session -> session.getMapper(LineageHistoryWriteMapper.class)
                    .createBatch(tables, record.id(), data.get("started_at"), actor(data), data.get("total")));
        } else if ("job-inputs".equals(record.kind())) {
            if (data.get("documents") instanceof List<?> selection) {
                write(connection, session -> stageMoves(session.getMapper(LineageHistoryWriteMapper.class), record, selection));
            } else if (data.get("files") instanceof List<?> manifest) {
                write(connection, session -> {
                    if (session.getMapper(LineageHistoryMapper.class).batchExists(tables, record.id()) == 1) {
                        archive(session.getMapper(LineageHistoryWriteMapper.class), record.id(), manifest);
                    }
                });
            }
        }
    }

    private String actor(Map<String, Object> data) {
        return data.get("actor") instanceof String name && !name.isEmpty() ? name : "未记录";
    }

    private void archive(LineageHistoryWriteMapper mapper, String batch, List<?> manifest) {
        var keys = new LinkedHashMap<String, String>();
        String application = null;
        int index = 0;
        for (Object value : manifest) {
            JsonNode file = json.valueToTree(value);
            var origin = new LineageHistoryWriteMapper.Origin(file.path("application").asText(null),
                    file.path("line").asText(null), file.path("schema").asText(null));
            if (index == 0) {
                application = origin.application();
            }
            String digest = file.get("sha256").asText();
            mapper.archiveFile(tables, batch, new LineageHistoryWriteMapper.FileEntry(index, file.get("filename").asText(),
                    file.get("byte_size").asLong(), digest, origin, file.path("decision").path("action").asText(null)));
            index++;
            keys.merge(digest, file.get("storage_key").asText(), (left, right) -> left.compareTo(right) <= 0 ? left : right);
        }
        mapper.markDuplicates(tables, batch);
        mapper.setApplication(tables, batch, application);
        keys.forEach((digest, key) -> mapper.copyOriginal(tables, digest, key));
        var missing = mapper.missingOriginals(tables, batch).stream().map(name -> LineageIssue.of("STAGED_FILE_READ",
                "暂存文件无法读取或校验不一致，请重新上传。", name, "", LineageIssue.Severity.ERROR)).toList();
        if (!missing.isEmpty()) {
            throw new LineageDataValidationException(missing);
        }
    }

    private void stageMoves(LineageHistoryWriteMapper mapper, LineageSharedRecordDO record, List<?> selection) {
        var data = record.data();
        Object owner = data.get("application");
        if (data.get("schema") instanceof String schema && !schema.isEmpty()) {
            owner = null;
        }
        for (Object item : selection) {
            JsonNode document = json.valueToTree(item);
            mapper.stageMove(tables, record.id(), data.get("line"), actor(data), owner, document.get("dataset_id").asText());
        }
    }

    boolean terminal(String kind, boolean active, Map<String, Object> data) {
        return !active && "jobs".equals(kind) && ("import".equals(data.get("operation")) || "reassign".equals(data.get("operation")))
                && ("succeeded".equals(data.get("status")) || "failed".equals(data.get("status")));
    }

    void finished(Connection connection, LineageSharedRecordDO record) {
        write(connection, session -> {
            var mapper = session.getMapper(LineageHistoryWriteMapper.class);
            if ("import".equals(record.data().get("operation"))) {
                finishImport(mapper, record);
            } else {
                if ("succeeded".equals(record.data().get("status"))) {
                    mapper.applyMoves(tables, record.id(), record.updatedAt());
                }
                mapper.clearMoves(tables, record.id());
            }
        });
    }

    private void finishImport(LineageHistoryWriteMapper mapper, LineageSharedRecordDO record) {
        JsonNode data = json.valueToTree(record.data());
        JsonNode report = data.path("result");
        String status = data.get("status").asText();
        String summary = report.isMissingNode() ? null : report.toString();
        mapper.finishBatch(tables, record.id(), status, data.path("error").asText(null), summary);
        if (mapper.flush().get(0).getUpdateCounts()[0] == 0) {
            return;
        }
        Set<String> failed = names(data.path("failed_files"));
        Set<String> empty = names(report.path("skipped_empty_files"));
        boolean unchanged = report.hasNonNull("unchanged") && report.path("unchanged").asInt() == data.path("total").asInt();
        for (var file : mapper.fileOutcomes(tables, record.id())) {
            mapper.setOutcome(tables, record.id(), file.get("item"), outcome(file, "failed".equals(status), failed, empty, unchanged));
        }
        mapper.linkDocuments(tables, record.id());
        mapper.setOriginalSchemas(tables, record.id());
    }

    private Set<String> names(JsonNode values) {
        var names = new HashSet<String>();
        for (JsonNode value : values) {
            names.add(value.asText());
        }
        return names;
    }

    private String outcome(Map<String, Object> file, boolean failure, Set<String> failed, Set<String> empty, boolean unchanged) {
        Object name = file.get("name");
        if (failure) {
            return failed.contains(name) ? "failed" : "uncommitted";
        }
        if (empty.contains(name)) {
            return "empty";
        }
        if ("skip".equals(file.get("action"))) {
            return "skipped";
        }
        if (unchanged || "duplicate".equals(file.get("outcome"))) {
            return "duplicate";
        }
        return "update".equals(file.get("action")) ? "updated" : "imported";
    }
}
