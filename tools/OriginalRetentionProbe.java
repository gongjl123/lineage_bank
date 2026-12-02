import com.icbc.val.domain.model.lineage.LineageDocumentDO;
import com.icbc.val.domain.model.lineage.LineageStoredDocumentDO;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.sqlite.SQLiteDataSource;

import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Isolates original-content retention, not the complete graph or server footprint. */
public class OriginalRetentionProbe {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final LineageDocumentDO NORMALIZED = new LineageDocumentDO("1", "sample", "sample.sql", List.of(), Map.of());
    private static final List<LineageStoredDocumentDO> RETAINED = new ArrayList<>();

    private static long settledHeap() throws InterruptedException {
        for (int i = 0; i < 3; i++) { System.gc(); Thread.sleep(200); }
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    public static void main(String[] args) throws Exception {
        SQLiteDataSource source = new SQLiteDataSource();
        // Use the driver's own read-only URI so the source cannot be accidentally written.
        source.setUrl("jdbc:sqlite:" + Path.of(args[0]).toUri() + "?mode=ro");
        try (Connection connection = source.getConnection(); Statement statement = connection.createStatement()) {
            for (int i = 0; i < 200; i++) {
                new LineageStoredDocumentDO("warmup", "east", "a.json", "hash", JSON.readTree("{\"schema_version\":\"1\",\"nested\":[1,2,3]}"),
                        NORMALIZED, List.of(), Instant.EPOCH).original();
            }
            long empty = settledHeap();
            long started = System.nanoTime();
            long sourceBytes = 0;
            try (ResultSet rows = statement.executeQuery("SELECT d.id,d.line,d.filename,d.hash,p.data FROM documents d "
                    + "JOIN payloads p ON p.key=d.original_key ORDER BY d.id")) {
                while (rows.next()) {
                    byte[] bytes = rows.getBytes(5);
                    sourceBytes += bytes.length;
                    RETAINED.add(new LineageStoredDocumentDO(rows.getString(1), rows.getString(2), rows.getString(3), rows.getString(4),
                            JSON.readTree(bytes), NORMALIZED, List.of(), Instant.EPOCH));
                }
            }
            long loadMillis = (System.nanoTime() - started) / 1_000_000;
            long retained = settledHeap();
            started = System.nanoTime();
            int count = 0;
            try (ResultSet rows = statement.executeQuery("SELECT p.data FROM documents d "
                    + "JOIN payloads p ON p.key=d.original_key ORDER BY d.id")) {
                while (rows.next()) {
                    if (!RETAINED.get(count++).original().equals(JSON.readTree(rows.getBytes(1)))) {
                        throw new AssertionError("Original changed at index " + count);
                    }
                }
            }
            if (count != RETAINED.size() || count == 0) throw new AssertionError("Document count mismatch");
            long readMillis = (System.nanoTime() - started) / 1_000_000;
            long afterRead = settledHeap();
            System.out.println(JSON.writeValueAsString(Map.of("verified", true, "documents", count,
                    "source_json_bytes", sourceBytes, "empty_heap", empty, "retained_heap", retained,
                    "retained_delta", retained - empty, "after_reads_heap", afterRead,
                    "load_ms", loadMillis, "read_and_compare_ms", readMillis,
                    "scope", "original content and document headers only; dummy normalized documents; forced GC; no graph/server capacity claim")));
        }
    }
}
