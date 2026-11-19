package com.icbc.val.domain.model.lineage;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.enums.*;
import com.icbc.val.domain.model.lineage.exception.*;

import java.nio.file.Path;
import java.util.*;

import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.Rule;
import org.junit.Test;
import org.mockito.Mock;
import com.icbc.val.domain.model.lineage.repository.LineageFileRepository;
import org.junit.rules.TemporaryFolder;

@RunWith(MockitoJUnitRunner.class)
public class ImportFileTest {
    @Mock private LineageFileRepository repository;

    @Test
    public void testStoredReadsOneFileLazilyAndChecksSizeHashAndEncoding() throws Exception {
        byte[] bytes = "中文内容".getBytes(StandardCharsets.UTF_8);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        org.mockito.Mockito.when(repository.read("key")).thenReturn(bytes);
        var file =
                new ImportFile(
                        BusinessLine.EAST,
                        "data.json",
                        null,
                        null,
                        null,
                        null,
                        hash,
                        (long) bytes.length,
                        "key",
                        repository);
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.never()).read("key");
        Assert.assertEquals("key", file.storageKey());
        Assert.assertSame(repository, file.fileRepository());
        Assert.assertEquals("中文内容", file.readContent());
        org.mockito.Mockito.when(repository.read("key"))
                .thenReturn("相同长度".getBytes(StandardCharsets.UTF_8));
        Assert.assertThrows(IOException.class, file::readContent);
        org.mockito.Mockito.when(repository.read("key")).thenReturn(new byte[1]);
        Assert.assertThrows(IOException.class, file::readContent);
        org.mockito.Mockito.when(repository.read("key")).thenReturn(new byte[] {(byte) 0xff});
        Assert.assertThrows(
                IOException.class,
                () ->
                        new ImportFile(
                                        BusinessLine.EAST,
                                        "bad.json",
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        1L,
                                        "key",
                                        repository)
                                .readContent());
    }

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testCompleteStagedBytesAreVerifiedIncludingSameSizeTampering() throws Exception {
        var path = temporary.newFile().toPath();
        byte[] bytes = "数据".getBytes(StandardCharsets.UTF_8);
        Files.write(path, bytes);
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        var file =
                new ImportFile(
                        BusinessLine.EAST,
                        "sample.json",
                        null,
                        path,
                        null,
                        null,
                        sha,
                        (long) bytes.length);
        Assert.assertEquals(sha, file.expectedSha256());
        Assert.assertEquals(Long.valueOf(bytes.length), file.expectedBytes());
        Assert.assertEquals("数据", file.readContent());
        Files.writeString(path, "其他");
        Assert.assertThrows(IOException.class, file::readContent);
        var wrongSize =
                new ImportFile(BusinessLine.EAST, "sample.json", null, path, null, null, null, 1L);
        Assert.assertThrows(IOException.class, wrongSize::readContent);
        Files.delete(path);
        Assert.assertThrows(IOException.class, file::readContent);
    }

    @Test
    public void testMalformedUtf8AndOversizeFilesFailWithoutWholeFileLoading() throws Exception {
        var path = temporary.newFile().toPath();
        Files.write(path, new byte[] {(byte) 0xc3});
        Assert.assertThrows(
                IOException.class,
                () -> new ImportFile(BusinessLine.EAST, "bad.json", null, path).readContent());
        try (var sparse = new java.io.RandomAccessFile(path.toFile(), "rw")) {
            sparse.setLength(64L * 1024 * 1024 + 1);
        }
        Assert.assertThrows(
                IOException.class,
                () -> new ImportFile(BusinessLine.EAST, "large.json", null, path).readContent());
        Assert.assertThrows(
                IOException.class,
                () ->
                        new ImportFile(
                                        BusinessLine.EAST,
                                        "large-inline.json",
                                        "x".repeat(64 * 1024 * 1024 + 1))
                                .readContent());
        Assert.assertEquals(
                "{}", new ImportFile(BusinessLine.EAST, "inline.json", "{}").readContent());
        Assert.assertNull(new ImportFile(BusinessLine.EAST, "empty.json", null).readContent());
    }

    @Test
    public void testReadContentWithStagedAndInlineInputs() throws Exception {
        Path staged = Files.createTempFile("val-api-", ".json");
        try {
            ImportFile file = new ImportFile(BusinessLine.STANDARD, "staged.json", null, staged);
            Assert.assertEquals(staged, file.stagedPath());
            Files.writeString(staged, "{\"version\":1}");
            Assert.assertEquals("{\"version\":1}", file.readContent());
            Files.writeString(staged, "{\"version\":2}");
            Assert.assertEquals("{\"version\":2}", file.readContent());
            Files.delete(staged);
            Assert.assertThrows(java.io.IOException.class, file::readContent);
            Assert.assertEquals(
                    "{}", new ImportFile(BusinessLine.EAST, "inline.json", "{}").readContent());
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    @Test
    public void testInlineWithBusinessLine() throws Exception {
        var file = new ImportFile(BusinessLine.EAST, "a.json", "{}");
        Assert.assertEquals("east", file.line().code());
        Assert.assertEquals("{}", file.content());
    }
}
