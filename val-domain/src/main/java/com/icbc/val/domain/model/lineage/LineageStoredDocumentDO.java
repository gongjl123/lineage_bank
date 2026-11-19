package com.icbc.val.domain.model.lineage;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** 快照中的不可变文档；原始 JSON 保存为压缩 UTF-8 字节，不常驻缓存解析树。 */
public final class LineageStoredDocumentDO implements java.io.Serializable {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final String id;
    private final String line;
    private final String filename;
    private final String hash;
    private final Original original;
    private final LineageDocumentDO normalized;
    private final List<LineageIssue> issues;
    private final Instant updatedAt;

    @JsonCreator
    public LineageStoredDocumentDO(
            @JsonProperty("id") String id,
            @JsonProperty("line") String line,
            @JsonProperty("filename") String filename,
            @JsonProperty("hash") String hash,
            @JsonProperty("original") JsonNode original,
            @JsonProperty("normalized") LineageDocumentDO normalized,
            @JsonProperty("issues") List<LineageIssue> issues,
            @JsonProperty("updatedAt") Instant updatedAt) {
        this(
                new LineageDocumentIdentityDO(id, line, filename, hash),
                Original.fromNode(original),
                normalized,
                issues,
                updatedAt);
    }

    private LineageStoredDocumentDO(
            LineageDocumentIdentityDO identity,
            Original original,
            LineageDocumentDO normalized,
            List<LineageIssue> issues,
            Instant updatedAt) {
        this.id = identity.id();
        this.line = identity.line();
        this.filename = identity.filename();
        this.hash = identity.hash();
        this.original = original;
        this.normalized = normalized;
        this.issues = List.copyOf(issues);
        this.updatedAt = updatedAt;
    }

    /** 通过流式解析校验存储的 JSON，重新加载时不额外保留一份解析树。 */
    public static LineageStoredDocumentDO fromOriginalJson(
            LineageDocumentIdentityDO identity,
            byte[] json,
            LineageDocumentDO normalized,
            List<LineageIssue> issues,
            Instant updatedAt) {
        return new LineageStoredDocumentDO(
                identity,
                Original.fromBytes(json),
                normalized,
                issues,
                updatedAt);
    }

    @JsonProperty
    public String id() {
        return id;
    }

    @JsonProperty
    public String line() {
        return line;
    }

    @JsonProperty
    public String filename() {
        return filename;
    }

    @JsonProperty
    public String hash() {
        return hash;
    }

    @JsonProperty
    public LineageDocumentDO normalized() {
        return normalized;
    }

    @JsonProperty
    public List<LineageIssue> issues() {
        return issues;
    }

    @JsonProperty
    public Instant updatedAt() {
        return updatedAt;
    }

    /** 每次调用都返回独立解析树，调用方修改该树不会影响已固定的快照。 */
    @JsonProperty
    public JsonNode original() {
        try (GZIPInputStream input =
                new GZIPInputStream(new ByteArrayInputStream(original.compressed))) {
            return JSON.readTree(input);
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot read retained original JSON", exception);
        }
    }

    /** 按现有数据库载荷格式返回一份新解压的字节数组。 */
    public byte[] originalJsonBytes() {
        try (GZIPInputStream input =
                new GZIPInputStream(new ByteArrayInputStream(original.compressed))) {
            return input.readAllBytes();
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot read retained original JSON", exception);
        }
    }

    public boolean hasOriginalSchemaVersion() {
        return original.hasSchemaVersion;
    }

    /** 更正业务归属时与旧快照共享不可变原文，避免复制相同正文。 */
    public LineageStoredDocumentDO relocated(
            String newId,
            String newLine,
            LineageDocumentDO moved,
            List<LineageIssue> movedIssues,
            Instant updated) {
        return new LineageStoredDocumentDO(
                new LineageDocumentIdentityDO(newId, newLine, filename, hash),
                original,
                moved,
                movedIssues,
                updated);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof LineageStoredDocumentDO item)) {
            return false;
        }
        return Objects.equals(id, item.id)
                && Objects.equals(line, item.line)
                && Objects.equals(filename, item.filename)
                && Objects.equals(hash, item.hash)
                && Objects.equals(normalized, item.normalized)
                && issues.equals(item.issues)
                && Objects.equals(updatedAt, item.updatedAt)
                && (original == item.original || original().equals(item.original()));
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, line, filename, hash, original(), normalized, issues, updatedAt);
    }

    @Override
    public String toString() {
        return "LineageStoredDocumentDO[id="
                + id
                + ", line="
                + line
                + ", filename="
                + filename
                + ", hash="
                + hash
                + ", original="
                + original()
                + ", normalized="
                + normalized
                + ", issues="
                + issues
                + ", updatedAt="
                + updatedAt
                + "]";
    }

    private static final class Original implements java.io.Serializable {
        private final byte[] compressed;
        private final boolean hasSchemaVersion;

        private Original(byte[] json, boolean hasSchemaVersion) {
            this.hasSchemaVersion = hasSchemaVersion;
            try {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try (GZIPOutputStream output = new GZIPOutputStream(bytes)) {
                    output.write(json);
                }
                compressed = bytes.toByteArray();
            } catch (IOException exception) {
                throw new IllegalStateException("Cannot retain original JSON", exception);
            }
        }

        private static Original fromNode(JsonNode node) {
            Objects.requireNonNull(node, "Original JSON is required");
            try {
                return new Original(JSON.writeValueAsBytes(node), node.has("schema_version"));
            } catch (IOException exception) {
                throw new IllegalArgumentException("Cannot serialize original JSON", exception);
            }
        }

        private static Original fromBytes(byte[] bytes) {
            Objects.requireNonNull(bytes, "Original JSON is required");
            boolean hasSchemaVersion = false;
            try (JsonParser parser = JSON.createParser(bytes)) {
                JsonToken first = parser.nextToken();
                if (first == null) {
                    throw new IllegalArgumentException("Original JSON is empty");
                }
                if (first == JsonToken.START_OBJECT) {
                    while (parser.nextToken() != JsonToken.END_OBJECT) {
                        if (!parser.hasToken(JsonToken.FIELD_NAME)) {
                            throw new IllegalArgumentException("Invalid original JSON object");
                        }
                        if ("schema_version".equals(parser.currentName())) {
                            hasSchemaVersion = true;
                        }
                        if (parser.nextToken() == null) {
                            throw new IllegalArgumentException("Incomplete original JSON");
                        }
                        parser.skipChildren();
                    }
                } else {
                    parser.skipChildren();
                }
                if (parser.nextToken() != null) {
                    throw new IllegalArgumentException("Original JSON contains trailing values");
                }
                return new Original(bytes, hasSchemaVersion);
            } catch (IOException exception) {
                throw new IllegalArgumentException("Cannot parse original JSON", exception);
            }
        }
    }
}
