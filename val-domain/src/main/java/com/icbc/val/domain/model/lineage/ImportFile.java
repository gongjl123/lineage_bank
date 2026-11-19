package com.icbc.val.domain.model.lineage;

import com.icbc.val.domain.model.lineage.enums.BusinessLine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** 内部服务和本地工具可传入正文；上传文件通过存储引用按需读取，避免整批驻留内存。 */
public record ImportFile(
        BusinessLine line,
        String filename,
        String content,
        Path stagedPath,
        ImportScope scope,
        ImportDecision decision,
        String expectedSha256,
        Long expectedBytes,
        String storageKey,
        com.icbc.val.domain.model.lineage.repository.LineageFileRepository fileRepository) {
    private static final int MAX_FILE_BYTES = 64 * 1024 * 1024;

    public ImportFile(
            BusinessLine line,
            String filename,
            String content,
            Path stagedPath,
            ImportScope scope,
            ImportDecision decision,
            String expectedSha256,
            Long expectedBytes) {
        this(
                line,
                filename,
                content,
                stagedPath,
                scope,
                decision,
                expectedSha256,
                expectedBytes,
                null,
                null);
    }

    public ImportFile(
            BusinessLine line,
            String filename,
            String content,
            Path stagedPath,
            ImportScope scope,
            ImportDecision decision) {
        this(line, filename, content, stagedPath, scope, decision, null, null);
    }

    public ImportFile(
            BusinessLine line,
            String filename,
            String content,
            Path stagedPath,
            ImportScope scope) {
        this(line, filename, content, stagedPath, scope, null);
    }

    public ImportFile(BusinessLine line, String filename, String content, Path stagedPath) {
        this(line, filename, content, stagedPath, null);
    }

    public ImportFile(BusinessLine line, String filename, String content) {
        this(line, filename, content, null);
    }

    public ImportFile(ImportScope scope, String filename, String content, Path stagedPath) {
        this(null, filename, content, stagedPath, java.util.Objects.requireNonNull(scope));
    }

    public String scopeKey() {
        return scope == null ? line.code() : scope.key();
    }

    public String readContent() throws IOException {
        if (storageKey != null) {
            byte[] bytes = fileRepository.read(storageKey);
            if (bytes.length > MAX_FILE_BYTES
                    || (expectedBytes != null && bytes.length != expectedBytes)) {
                throw new IOException("Staged file size differs");
            }
            try {
                String hash =
                        java.util.HexFormat.of()
                                .formatHex(
                                        java.security.MessageDigest.getInstance("SHA-256")
                                                .digest(bytes));
                if (expectedSha256 != null && !expectedSha256.equals(hash)) {
                    throw new IOException("Staged file integrity differs");
                }
            } catch (java.security.NoSuchAlgorithmException failure) {
                throw new IllegalStateException(failure);
            }
            return java.nio.charset.StandardCharsets.UTF_8
                    .newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(bytes))
                    .toString();
        }
        if (stagedPath == null) {
            if (content != null
                    && (content.length() > MAX_FILE_BYTES
                            || content.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                                    > MAX_FILE_BYTES)) {
                throw new IOException("Import file exceeds the byte limit");
            }
            return content;
        }
        long declared = Files.size(stagedPath);
        if (declared > MAX_FILE_BYTES || (expectedBytes != null && declared != expectedBytes)) {
            throw new IOException("Staged file size differs");
        }
        try (var input = Files.newInputStream(stagedPath);
                var output = new java.io.ByteArrayOutputStream()) {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int count;
            long read = 0;
            while ((count = input.read(buffer)) != -1) {
                read += count;
                if (read > MAX_FILE_BYTES || (expectedBytes != null && read > expectedBytes)) {
                    throw new IOException("Staged file grew beyond its limit");
                }
                digest.update(buffer, 0, count);
                output.write(buffer, 0, count);
            }
            String hash = java.util.HexFormat.of().formatHex(digest.digest());
            if ((expectedBytes != null && read != expectedBytes)
                    || (expectedSha256 != null && !expectedSha256.equals(hash))) {
                throw new IOException("Staged file integrity differs");
            }
            return java.nio.charset.StandardCharsets.UTF_8
                    .newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(output.toByteArray()))
                    .toString();
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
