package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import javax.sql.DataSource;

/** Explicit optional DDL and initial publication, always against a test's temporary SQLite database. */
final class QueryProjectionFixture {
    private QueryProjectionFixture() {
        throw new IllegalStateException("Utility class");
    }

    static void prepare(DataSource source, LineageServiceImpl store) throws Exception {
        String ddl =
                (Files.readString(Path.of("..", "deploy", "映射查询投影V1.sql"))
                                + "\n"
                                + Files.readString(Path.of("..", "deploy", "查询投影V1升级V2.sql"))
                                + "\n"
                                + Files.readString(Path.of("..", "deploy", "查询投影V2升级V3.sql"))
                                + "\n"
                                + java.nio.file.Files.readString(
                                        Path.of("..", "deploy", "查询投影V3升级V4.sql"))
                                + "\n"
                                + java.nio.file.Files.readString(
                                        Path.of("..", "deploy", "查询投影V4升级V5.sql")))
                        .replace("lineage_", "");
        try (var c = source.getConnection();
                var s = c.createStatement()) {
            for (String sql : ddl.split(";")) {
                if (!sql.isBlank()) {
                    s.execute(sql);
                }
            }
        }
        var field = LineageServiceImpl.class.getDeclaredField("repository");
        field.setAccessible(true);
        var repository = (LineageRepository) field.get(store);
        var lease = repository.acquireWrite(UUID.randomUUID().toString(), 120000);
        try {
            repository.publishQueryProjection(
                    store.snapshot().mapped(), lease, store.snapshot().revision());
        } finally {
            repository.releaseWrite(lease);
        }
        field = LineageServiceImpl.class.getDeclaredField("mappedReadEnabled");
        field.setAccessible(true);
        field.set(store, true);
    }
}
