package com.icbc.val.infrastructure.lineage.repository.impl;

import org.junit.Assert;
import com.icbc.val.infrastructure.entity.LineageFileContentEntity;
import com.icbc.val.infrastructure.mapper.LineageFileMapper;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.mybatis.spring.SqlSessionTemplate;
import java.io.FileNotFoundException;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.class)
public class LineageFileRepositoryImplTest {
    @Mock private SqlSessionTemplate sessions;
    @Mock private LineageFileMapper mapper;
    private LineageFileRepositoryImpl repository;

    @Before
    public void setUp() {
        when(sessions.getMapper(LineageFileMapper.class)).thenReturn(mapper);
        repository = new LineageFileRepositoryImpl(sessions, "contents", "owners");
    }

    @Test
    public void testSaveAndReadPreserveOwnerKeyAndRawBytes() throws Exception {
        byte[] bytes = {0, 1, -1};
        when(mapper.insert("contents", "owners", "upload", "session", "file", bytes)).thenReturn(1);
        when(mapper.select("contents", "file"))
                .thenReturn(new LineageFileContentEntity("file", bytes));
        repository.save("upload", "session", "file", bytes);
        Assert.assertArrayEquals(bytes, repository.read("file"));
        verify(mapper).insert("contents", "owners", "upload", "session", "file", bytes);
    }

    @Test
    public void testExpiredOwnerAndMissingFileRequireUploadAgain() {
        Assert.assertThrows(
                IllegalStateException.class,
                () -> repository.save("upload", "expired", "file", new byte[0]));
        Assert.assertThrows(FileNotFoundException.class, () -> repository.read("missing"));
    }

    @Test
    public void testCleanupDeletesOnlyRequestedFileOrOwner() {
        repository.delete("file");
        repository.deleteOwner("job", "job-1");
        verify(mapper).delete("contents", "file");
        verify(mapper).deleteOwner("contents", "job", "job-1");
        verifyNoMoreInteractions(mapper);
    }
}
