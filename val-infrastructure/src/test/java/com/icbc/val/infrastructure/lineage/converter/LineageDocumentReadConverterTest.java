package com.icbc.val.infrastructure.lineage.converter;

import com.fasterxml.jackson.databind.JsonNode;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.infrastructure.entity.LineageDocumentContentEntity;
import com.icbc.val.infrastructure.entity.LineageDocumentHashEntity;
import com.icbc.val.infrastructure.entity.LineageDocumentManifestEntity;
import com.icbc.val.infrastructure.entity.LineageStoredDocumentEntity;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class LineageDocumentReadConverterTest {
    private final LineageDocumentReadConverter converter = new LineageDocumentReadConverter();
    private static final Instant UPDATED = Instant.parse("2026-11-01T02:03:04Z");
    private static final String NORMALIZED =
            """
            {"schemaVersion":"1.0","datasetId":"doc","scriptName":"job.sql",
             "derivations":[],"metadata":{"application":"应用","import_schema":"S"}}
            """;
    private static final String ISSUES =
            """
            [{"code":"CHECK","message":"待核对","document":"doc","location":"field",
              "severity":"WARNING","data":{}}]
            """;

    @Test
    public void testManifestPreservesFieldsAndDefaultsMissingTimestamp() {
        var row =
                new LineageDocumentManifestEntity(
                        "doc",
                        "east",
                        "a.json",
                        "hash",
                        Timestamp.from(UPDATED),
                        "应用",
                        "S",
                        "job.sql",
                        3,
                        1);
        var result = converter.manifest(row);
        assertEquals("doc", result.id());
        assertEquals(
                Map.of(
                        "dataset_id",
                        "doc",
                        "line",
                        "east",
                        "filename",
                        "a.json",
                        "hash",
                        "hash",
                        "application",
                        "应用",
                        "schema",
                        "S",
                        "script_name",
                        "job.sql",
                        "derivations",
                        3L,
                        "issues",
                        1L,
                        "updated_at",
                        UPDATED.toString()),
                result.detail());

        var missing =
                converter
                        .manifest(
                                new LineageDocumentManifestEntity(
                                        "doc", "east", "a.json", "hash", null, null, null, null, 0,
                                        0))
                        .detail();
        assertEquals(Instant.EPOCH.toString(), missing.get("updated_at"));
        assertTrue(missing.containsKey("application"));
        assertNull(missing.get("application"));
        assertNull(missing.get("schema"));
    }

    @Test
    public void testContentOriginalDoesNotParseNormalizedFieldsOrIssues() {
        var result = converter.content(content("{\"原文\":\"保留\"}", "invalid issues"), true);
        assertEquals("doc", result.id());
        assertEquals("doc", result.detail().get("dataset_id"));
        assertEquals("保留", ((JsonNode) result.detail().get("content")).path("原文").asText());
        assertEquals(2, result.detail().size());
    }

    @Test
    public void testContentNormalizedBuildsManifestAndTypedIssues() {
        var result = converter.content(content(NORMALIZED, ISSUES), false);
        Map<?, ?> manifest = (Map<?, ?>) result.detail().get("manifest");
        assertEquals("doc", result.id());
        assertEquals("doc", manifest.get("dataset_id"));
        assertEquals("应用", manifest.get("application"));
        assertEquals("S", manifest.get("schema"));
        assertEquals("job.sql", manifest.get("script_name"));
        assertEquals(0L, manifest.get("derivations"));
        assertEquals(1L, manifest.get("issues"));
        assertEquals(UPDATED.toString(), manifest.get("updated_at"));
        assertEquals(
                List.of(
                        LineageIssue.of(
                                "CHECK", "待核对", "doc", "field", LineageIssue.Severity.WARNING)),
                result.detail().get("issues"));
        assertFalse(result.detail().containsKey("dataset_id"));
    }

    @Test
    public void testContentMissingAndNullMetadataValuesStayNull() {
        for (String metadata : List.of("{}", "{\"application\":null,\"import_schema\":null}")) {
            var result =
                    converter.content(
                            content("{\"derivations\":[],\"metadata\":" + metadata + "}", "[]"),
                            false);
            Map<?, ?> manifest = (Map<?, ?>) result.detail().get("manifest");
            assertNull(manifest.get("application"));
            assertNull(manifest.get("schema"));
            assertEquals("", manifest.get("script_name"));
            assertEquals(0L, manifest.get("issues"));
        }
    }

    @Test
    public void testContentRejectsInvalidJsonAndNormalizedStructureWithDocumentId() {
        for (String data : List.of("", "{", "null", "[]", "123")) {
            for (boolean original : List.of(true, false)) {
                var failure =
                        assertThrows(
                                LineageStorageException.class,
                                () -> converter.content(content(data, "[]"), original));
                assertEquals("Cannot read persisted document: doc", failure.getMessage());
                assertNotNull(failure.getCause());
            }
        }
        for (String data :
                List.of(
                        "{}",
                        "{\"derivations\":{},\"metadata\":{}}",
                        "{\"derivations\":[],\"metadata\":[]}")) {
            assertThrows(
                    LineageStorageException.class,
                    () -> converter.content(content(data, "[]"), false));
        }
        for (String issues : List.of("bad", "null", "{}")) {
            assertThrows(
                    LineageStorageException.class,
                    () -> converter.content(content(NORMALIZED, issues), false));
        }
    }

    @Test
    public void testStoredRestoresOriginalNormalizedIssuesAndTimestamp() {
        for (Timestamp updated : new Timestamp[] {Timestamp.from(UPDATED), null}) {
            var result =
                    converter.stored(
                            new LineageStoredDocumentEntity(
                                    "doc",
                                    "east",
                                    "a.json",
                                    "hash",
                                    updated,
                                    bytes("{\"原文\":true}"),
                                    bytes(NORMALIZED),
                                    ISSUES));
            assertEquals("doc", result.id());
            assertEquals("east", result.line());
            assertEquals("a.json", result.filename());
            assertEquals("hash", result.hash());
            assertTrue(result.original().path("原文").asBoolean());
            assertEquals("job.sql", result.normalized().scriptName());
            assertEquals("应用", result.normalized().metadata().get("application"));
            assertEquals("CHECK", result.issues().get(0).code());
            assertEquals(updated == null ? Instant.EPOCH : UPDATED, result.updatedAt());
        }
    }

    @Test
    public void testStoredWrapsCorruptOriginalNormalizedAndIssues() {
        for (String[] parts :
                List.of(
                        new String[] {"{", NORMALIZED, "[]"},
                        new String[] {"{}", "bad", "[]"},
                        new String[] {"{}", NORMALIZED, "bad"})) {
            var failure =
                    assertThrows(
                            LineageStorageException.class,
                            () ->
                                    converter.stored(
                                            new LineageStoredDocumentEntity(
                                                    "doc",
                                                    "east",
                                                    "a.json",
                                                    "hash",
                                                    null,
                                                    bytes(parts[0]),
                                                    bytes(parts[1]),
                                                    parts[2])));
            assertEquals("Cannot read preparation document: doc", failure.getMessage());
            assertNotNull(failure.getCause());
        }
    }

    @Test
    public void testFingerprintSortsDocumentsAndPreservesPrefixAndSeparators() {
        var a = new LineageDocumentHashEntity("a", "ha");
        var b = new LineageDocumentHashEntity("b", "hb");
        var rows = List.of(b, a);
        assertEquals(
                "7f64ac6ea5fd639e3d0e99be4ea5c9637805536136571798164df12fcd43ee82",
                converter.fingerprint(rows, ""));
        assertEquals(
                "78609df3dfa9a0b3d0d9c5e203eff250fcd481fdf3d1b6fdb15b33fa18a47410",
                converter.fingerprint(rows, "prefix"));
        assertEquals(
                "e7a2e8b216e5aec3facf743962d3997f2e7d70088ef257de472d6a258049832e",
                converter.fingerprint(List.of(), "prefix"));
        assertEquals(converter.fingerprint(List.of(a, b), ""), converter.fingerprint(rows, ""));
        assertNotEquals(converter.fingerprint(rows, ""), converter.fingerprint(rows, "prefix"));
        assertNotEquals(converter.fingerprint(rows, ""), converter.fingerprint(List.of(a), ""));
        assertNotEquals(
                converter.fingerprint(rows, ""),
                converter.fingerprint(
                        List.of(a, new LineageDocumentHashEntity("b", "changed")), ""));
        assertEquals(List.of(b, a), rows);
        assertEquals(
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                converter.fingerprint(List.of(), ""));
    }

    private LineageDocumentContentEntity content(String data, String issues) {
        return new LineageDocumentContentEntity(
                "doc", "east", "a.json", "hash", Timestamp.from(UPDATED), bytes(data), issues);
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
