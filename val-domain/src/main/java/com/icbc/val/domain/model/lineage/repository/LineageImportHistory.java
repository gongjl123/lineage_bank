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

    Map<String, Object> batches(Window page);
    Map<String, Object> files(String batch, String search, Window page);
    List<Map<String, Object>> documents(String batch);
    List<Original> originals(String batch, String search, Integer item);
    void copy(Original original, OutputStream destination) throws IOException;
}
