package com.icbc.val.domain.model.lineage;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.Map;

@RunWith(MockitoJUnitRunner.class)
public class ImportProgressTest {

    @Test
    public void testJsonWithProgressAndFilename() throws Exception {
        ImportProgress progress = new ImportProgress("validating", 1, 2, "a.json", "正在校验文件");
        Map<?, ?> progressJson = new ObjectMapper().convertValue(progress, Map.class);
        Assert.assertEquals("validating", progressJson.get("phase"));
        Assert.assertEquals(1L, progressJson.get("completed"));
        Assert.assertEquals(2L, progressJson.get("total"));
        Assert.assertEquals("a.json", progressJson.get("filename"));
        Assert.assertEquals("正在校验文件", progressJson.get("message"));
    }
}
