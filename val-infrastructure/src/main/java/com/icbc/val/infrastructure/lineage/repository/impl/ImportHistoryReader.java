package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.repository.LineageImportHistory;
import com.github.pagehelper.PageHelper;
import com.icbc.val.infrastructure.entity.LineageImportHistoryTables;
import com.icbc.val.infrastructure.mapper.LineageHistoryMapper;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

final class ImportHistoryReader implements LineageImportHistory {
    private static final List<String> FILE_OUTCOMES = List.of("duplicate", "skipped", "empty", "failed", "uncommitted");
    private final LineageHistoryMapper mapper;
    private final LineageImportHistoryTables tables;
    private final ObjectMapper json;

    ImportHistoryReader(LineageHistoryMapper mapper, LineageImportHistoryTables tables, ObjectMapper json) {
        this.mapper = mapper;
        this.tables = tables;
        this.json = json;
    }

    @Override
    public Map<String, Object> batches(Window page, BatchFilter filter) {
        List<Map<String, Object>> rows;
        long total;
        try (var paging = PageHelper.startPage(page.page(), page.size()).setReasonable(false)) {
            rows = mapper.batches(tables, filter, filter.importUser().isEmpty() ? null : pattern(filter.importUser()));
            total = paging.getTotal();
        }
        Map<Object, Map<String, Object>> indexed = new HashMap<>();
        Map<Object, List<Map<String, Object>>> owners = new HashMap<>();
        for (var row : rows) {
            Object id = row.get("id");
            row.putIfAbsent("application", null);
            row.putIfAbsent("error", null);
            indexed.put(id, row);
            List<Map<String, Object>> ownership = new ArrayList<>();
            owners.put(id, ownership);
            row.put("ownership", ownership);
            JsonNode summary = parseSummary((String) row.remove("summary"));
            row.put("added", summary.path("added").asInt());
            row.put("updated", summary.path("updated").asInt());
            row.put("bytes", 0L);
            for (String outcome : FILE_OUTCOMES) {
                row.put(outcome, 0);
            }
        }
        if (!rows.isEmpty()) {
            var ids = indexed.keySet();
            for (var counts : mapper.outcomes(tables, ids)) {
                var row = indexed.get(counts.get("batch"));
                row.put("bytes", (long) row.get("bytes") + ((Number) counts.get("bytes")).longValue());
                String outcome = (String) counts.get("outcome");
                if (outcome != null && FILE_OUTCOMES.contains(outcome) && !"processing".equals(row.get("status"))) {
                    row.put(outcome, counts.get("qty"));
                }
            }
            for (var owner : mapper.owners(tables, ids)) {
                owner.putIfAbsent("application", null);
                owners.get(owner.remove("batch")).add(owner);
            }
        }
        return Map.of("total", total, "rows", rows);
    }

    private JsonNode parseSummary(String summary) {
        try {
            return summary == null ? json.createObjectNode() : json.readTree(summary);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("导入记录摘要格式无效", failure);
        }
    }

    private void requireBatch(String batch) {
        if (mapper.batchExists(tables, batch) == 0) {
            throw new NoSuchElementException("导入批次不存在");
        }
    }

    private String pattern(String search) {
        return "%" + search.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    @Override
    public Map<String, Object> files(String batch, String search, Window page) {
        requireBatch(batch);
        String pattern = pattern(search);
        var result = mapper.totals(tables, batch, pattern);
        List<Map<String, Object>> rows;
        try (var paging = PageHelper.startPage(page.page(), page.size(), false).setReasonable(false)) {
            rows = mapper.files(tables, batch, pattern);
        }
        for (var row : rows) {
            for (String field : List.of("outcome", "corrected", "corrected_by", "originalSchema", "doc", "hash", "application", "schema")) {
                row.putIfAbsent(field, null);
            }
        }
        result.put("rows", rows);
        return result;
    }

    @Override
    public List<Map<String, Object>> documents(String batch) {
        requireBatch(batch);
        var rows = mapper.documents(tables, batch);
        for (var row : rows) {
            row.putIfAbsent("application", null);
            row.put("shared", ((Number) row.get("shared")).intValue() != 0);
        }
        return rows;
    }

    @Override
    public List<Original> originals(String batch, String search, Integer item) {
        requireBatch(batch);
        return mapper.originals(tables, batch, pattern(search), item);
    }

    @Override
    public void copy(Original original, OutputStream destination) throws IOException {
        long offset = 0;
        while (offset < original.size()) {
            int length = (int) Math.min(1024 * 1024L, original.size() - offset);
            var block = mapper.block(tables, original.digest(), Math.toIntExact(offset + 1), length);
            if (block == null || block.content().length != length) {
                throw new IOException("归档原件不完整");
            }
            destination.write(block.content());
            offset += length;
        }
    }
}
