package com.icbc.val.app.api.impl.lineage;

import org.junit.Assert;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.repository.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.AdditionalMatchers.aryEq;

@RunWith(MockitoJUnitRunner.class)
public class SharedFilesTest {
    @Mock private LineageRepository repository;
    @Mock private LineageFileRepository contents;

    @Test
    public void testStageRestoreRetainsScopeDecisionAndContentReference() throws Exception {
        when(repository.fileContents()).thenReturn(contents);
        SharedFiles files = new SharedFiles(repository);
        ImportScope scope = new ImportScope("FSIS", "YBT", 3);
        ImportDecision decision = new ImportDecision("add", null, null, null);
        ImportFile input =
                new ImportFile(
                        null, "分片/a.json", "{}", null, scope, decision, null, null, null, null);
        var manifest = files.stage(List.of(input), "task", 1024);
        verify(contents)
                .save(
                        eq("jobs"),
                        eq("task"),
                        eq("jobs/task/0"),
                        aryEq("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        var restored = files.restore(manifest).get(0);
        Assert.assertEquals(scope, restored.scope());
        Assert.assertEquals(decision, restored.decision());
        Assert.assertEquals(input.filename(), restored.filename());
        Assert.assertEquals(2L, restored.expectedBytes().longValue());
        Assert.assertEquals("jobs/task/0", restored.storageKey());
        files.stage(List.of(restored), "retry", 1024);
        verifyNoMoreInteractions(contents);
        files.deleteTask("task");
        verify(contents).deleteOwner("jobs", "task");
    }

    @Test
    public void testLegacyManifestAndSizeLimits() {
        when(repository.fileContents()).thenReturn(contents);
        SharedFiles files = new SharedFiles(repository);
        ImportFile input = new ImportFile(BusinessLine.EAST, "a.json", "{}");
        Assert.assertEquals(
                BusinessLine.EAST,
                files.restore(files.stage(List.of(input), "legacy", 2)).get(0).line());
        Assert.assertThrows(
                IllegalArgumentException.class, () -> files.stage(List.of(input), "too-large", 1));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> files.stage(Collections.nCopies(5001, input), "too-many", 1024));
        Assert.assertThrows(
                IllegalStateException.class, () -> files.restore(List.of(Map.of("line", "EAST"))));
    }
}
