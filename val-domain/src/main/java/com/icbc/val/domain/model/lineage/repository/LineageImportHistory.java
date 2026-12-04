package com.icbc.val.domain.model.lineage.repository;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.Map;
import java.util.Set;

public interface LineageImportHistory {
    record Window(int page, int size) {
        public Window {
            if (page < 1 || page > 10000000 || !Set.of(10, 20, 30, 40, 50, 100).contains(size)) {
                throw new IllegalArgumentException("导入记录分页参数无效");
            }
        }

        public int offset() {
            return (page - 1) * size;
        }
    }

    record Original(int item, String name, long size, String digest) {}

    record BatchFilter(Long submittedFrom, Long submittedBefore, String importApplication, String currentApplication,
            String status, String importUser) {
        public static final BatchFilter ALL = new BatchFilter(null, null, null, null, null);

        public BatchFilter(Long submittedFrom, Long submittedBefore, String importApplication, String currentApplication, String status) {
            this(submittedFrom, submittedBefore, importApplication, currentApplication, status, null);
        }

        public BatchFilter {
            importUser = importUser == null ? "" : importUser.strip();
            if (submittedFrom != null && submittedBefore != null && submittedFrom >= submittedBefore) {
                throw new IllegalArgumentException("导入时间范围无效");
            }
            if (status != null && !status.isBlank() && !Set.of("processing", "succeeded", "failed").contains(status)) {
                throw new IllegalArgumentException("批次结果无效");
            }
        }
    }

    Map<String, Object> batches(Window page, BatchFilter filter);
    Map<String, Object> files(String batch, String search, Window page);
    List<Map<String, Object>> documents(String batch);
    List<Original> originals(String batch, String search, Integer item);
    void copy(Original original, OutputStream destination) throws IOException;
}
