package com.icbc.val.domain.model.lineage;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.enums.*;
import com.icbc.val.domain.model.lineage.exception.*;

import java.util.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@RunWith(MockitoJUnitRunner.class)
public class LineageStoredDocumentDOTest {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final LineageDocumentDO normalized =
            new LineageDocumentDO("1.0", "east:a", "中文.sql", List.of(), Map.of());

    private LineageStoredDocumentDO document(JsonNode original) {
        return new LineageStoredDocumentDO(
                "east:a",
                "east",
                "中文.json",
                "hash",
                original,
                normalized,
                List.of(),
                Instant.EPOCH);
    }

    @Test
    public void testOriginalIsIsolatedFromConstructorAndReaderMutations() throws Exception {
        ObjectNode input =
                (ObjectNode) json.readTree("{\"schema_version\":null,\"nested\":{\"中文\":\"原值\"}}");
        JsonNode expected = input.deepCopy();
        LineageStoredDocumentDO item = document(input);
        ((ObjectNode) input.get("nested")).put("中文", "changed");
        ObjectNode returned = (ObjectNode) item.original();
        returned.remove("schema_version");
        ((ObjectNode) returned.get("nested")).put("中文", "changed again");
        Assert.assertEquals(expected, item.original());
        Assert.assertTrue(item.hasOriginalSchemaVersion());
        byte[] encoded = item.originalJsonBytes();
        Assert.assertEquals(expected, json.readTree(encoded));
        java.util.Arrays.fill(encoded, (byte) 0);
        Assert.assertEquals(expected, item.original());
    }

    @Test
    public void testReloadKeepsExactPayloadBytesAndTopLevelSchemaDetection() throws Exception {
        String source =
                " { \"nested\": {\"schema_version\":\"nested\"}, \"n\":9223372036854775808123, \"v\":1.25e-7 } ";
        byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
        LineageStoredDocumentDO item =
                LineageStoredDocumentDO.fromOriginalJson(
                        new LineageDocumentIdentityDO("east:a", "east", "中文.json", "hash"),
                        bytes,
                        normalized,
                        List.of(),
                        Instant.EPOCH);
        java.util.Arrays.fill(bytes, (byte) 0);
        Assert.assertArrayEquals(source.getBytes(StandardCharsets.UTF_8), item.originalJsonBytes());
        Assert.assertEquals(json.readTree(source), item.original());
        Assert.assertFalse(item.hasOriginalSchemaVersion());
        Assert.assertEquals(item, document(item.original()));
        Assert.assertEquals(
                document(item.original()),
                document(
                        json.readTree(
                                "{\"v\":1.25e-7,\"n\":9223372036854775808123,\"nested\":{\"schema_version\":\"nested\"}}")));
    }

    @Test
    public void testRelocatingPreservesOriginalWhileChangingIdentity() throws Exception {
        LineageStoredDocumentDO previous = document(json.readTree("{\"script_name\":\"旧文件.sql\"}"));
        LineageDocumentDO moved =
                new LineageDocumentDO("1.0", "ybt:a", "中文.sql", List.of(), Map.of());
        LineageStoredDocumentDO next =
                previous.relocated("ybt:a", "ybt", moved, List.of(), Instant.ofEpochSecond(10));
        ((ObjectNode) previous.original()).put("script_name", "caller mutation");
        Assert.assertEquals("east:a", previous.id());
        Assert.assertEquals("ybt:a", next.id());
        Assert.assertEquals("ybt", next.line());
        Assert.assertEquals(moved, next.normalized());
        Assert.assertEquals(Instant.ofEpochSecond(10), next.updatedAt());
        Assert.assertEquals(previous.original(), next.original());
        Assert.assertArrayEquals(previous.originalJsonBytes(), next.originalJsonBytes());
    }

    @Test
    public void testSerializedDocumentKeepsTheExistingEightProperties() throws Exception {
        LineageStoredDocumentDO item =
                document(json.readTree("{\"schema_version\":\"1\",\"text\":\"中文\\n内容\"}"));
        JsonNode encoded = json.valueToTree(item);
        Assert.assertEquals(8, encoded.size());
        Assert.assertEquals(item.original(), encoded.get("original"));
        LineageStoredDocumentDO copy = json.treeToValue(encoded, LineageStoredDocumentDO.class);
        Assert.assertEquals(item, copy);
        Assert.assertEquals(item.hashCode(), copy.hashCode());
        Assert.assertEquals(item, item);
        Assert.assertNotEquals(item, null);
        Assert.assertNotEquals(item, "other");
        Assert.assertTrue(item.toString().startsWith("LineageStoredDocumentDO[id=east:a,"));
    }

    @Test
    public void testInvalidPersistedJsonFailsBeforeItCanEnterASnapshot() {
        for (String invalid : List.of("", "{", "{\"a\":}", "{} {}", "[] false", "{\"a\": [1,]}")) {
            Assert.assertThrows(
                    invalid,
                    IllegalArgumentException.class,
                    () ->
                            LineageStoredDocumentDO.fromOriginalJson(
                                    new LineageDocumentIdentityDO(
                                            "east:a", "east", "a.json", "hash"),
                                    invalid.getBytes(StandardCharsets.UTF_8),
                                    normalized,
                                    List.of(),
                                    Instant.EPOCH));
        }
    }

    @Test
    public void testHeaderWithStoredOriginalAndIssues() throws Exception {
        ImportFile file = new ImportFile(BusinessLine.EAST, "a.json", "{}");
        ArrayList<com.icbc.val.domain.model.lineage.LineageIssue> issues = new ArrayList<>();
        LineageStoredDocumentDO stored =
                new LineageStoredDocumentDO(
                        "east:a",
                        "east",
                        file.filename(),
                        "hash",
                        new ObjectMapper().readTree("{}"),
                        new LineageDocumentDO("1.0", "east:a", "a.sql", List.of(), Map.of()),
                        issues,
                        Instant.EPOCH);
        issues.clear();
        Assert.assertNotNull(stored.original());
        Assert.assertEquals("east:a", stored.id());
        Assert.assertEquals("east", stored.line());
        Assert.assertEquals("a.json", stored.filename());
        Assert.assertEquals("hash", stored.hash());
        Assert.assertEquals("a.sql", stored.normalized().scriptName());
        Assert.assertEquals(Instant.EPOCH, stored.updatedAt());
        Assert.assertEquals(List.of(), stored.issues());
    }
}
