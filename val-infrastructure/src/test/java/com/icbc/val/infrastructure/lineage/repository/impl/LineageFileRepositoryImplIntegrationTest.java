package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.domain.model.lineage.LineageSharedRecordLimitsDO;

import java.io.FileNotFoundException;
import com.icbc.val.infrastructure.lineage.local.LineageLocalStorage;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import static org.junit.Assert.*;

public class LineageFileRepositoryImplIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testContentIsImmutableOwnedAndRemovedWithoutAffectingOtherSessions()
            throws Exception {
        var source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile());
        try (var repository = LineageLocalStorage.open(source, "sqlite", "")) {
            var first =
                    repository.createSharedRecord(
                            "uploads",
                            "one",
                            Map.of(),
                            true,
                            0,
                            new LineageSharedRecordLimitsDO(60000, 4, 0));
            repository.createSharedRecord(
                    "uploads",
                    "two",
                    Map.of(),
                    true,
                    0,
                    new LineageSharedRecordLimitsDO(60000, 4, 0));
            var files = repository.fileContents();
            byte[] bytes = "原始 JSON\u0000内容".getBytes(StandardCharsets.UTF_8);
            files.save("uploads", "one", "one/a", bytes);
            files.save("uploads", "one", "one/b", new byte[0]);
            files.save("uploads", "two", "two/a", bytes);
            assertArrayEquals(bytes, files.read("one/a"));
            assertEquals(0, files.read("one/b").length);
            assertThrows(
                    RuntimeException.class,
                    () -> files.save("uploads", "one", "one/a", new byte[0]));
            assertArrayEquals(bytes, files.read("one/a"));
            files.delete("one/b");
            files.delete("missing");
            assertThrows(FileNotFoundException.class, () -> files.read("one/b"));
            files.deleteOwner("uploads", "one");
            assertThrows(FileNotFoundException.class, () -> files.read("one/a"));
            assertArrayEquals(bytes, files.read("two/a"));
            repository.updateSharedRecord(first, Map.of(), false, 0, 60000);
            assertThrows(
                    IllegalStateException.class,
                    () -> files.save("uploads", "one", "ended", bytes));
            assertThrows(
                    IllegalStateException.class,
                    () -> files.save("uploads", "unknown", "unknown", bytes));
            assertTrue(repository.deleteSharedRecord(repository.sharedRecord("uploads", "two")));
            assertThrows(FileNotFoundException.class, () -> files.read("two/a"));
        }
    }
}
