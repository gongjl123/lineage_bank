package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis;
import com.icbc.val.infrastructure.entity.LineageImportHistoryTables;
import com.icbc.val.infrastructure.mapper.LineageHistoryMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.repository.LineageImportHistory.Window;
import com.icbc.val.domain.model.lineage.repository.LineageImportHistory.Original;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.Assert.*;

public class ImportHistoryReaderTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private JdbcTemplate jdbc;
    private ImportHistoryReader history;

    @Before
    public void setUp() throws Exception {
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile().getPath());
        jdbc = new JdbcTemplate(source);
        jdbc.execute("CREATE TABLE import_batch(id,submitted,actor,status,total,application,error,summary)");
        jdbc.execute("CREATE TABLE import_file(batch,item,name,size,digest,outcome,doc,original_schema,corrected,corrected_by)");
        jdbc.execute("CREATE TABLE documents(id,hash,application,import_schema)");
        jdbc.execute("CREATE TABLE import_original(digest,content)");
        history = new ImportHistoryReader(
                LineageLocalMyBatis.sessions(source)
                        .getMapper(LineageHistoryMapper.class),
                new LineageImportHistoryTables(name -> name), new ObjectMapper());
    }

    @Test
    public void testPaginationOrdersTiesAndRetainsTotalsBeyondLastPage() {
        // given 十二个批次的提交时间相同，文件名包含通配符
        for (int item = 0; item < 12; item++) {
            jdbc.update("INSERT INTO import_batch(id,submitted,status,total) VALUES(?,3,'processing',0)", String.format("p%02d", item));
            jdbc.update("INSERT INTO import_file(batch,item,name,size) VALUES('p00',?,'!_%.json',?)", item, item);
        }
        var secondPage = new Window(2, 10);
        // when 每页十条查询第二页
        var second = history.batches(secondPage);
        // then 同时间按批次号排序，越界页仍保留汇总值
        assertEquals(12L, second.get("total"));
        assertEquals(List.of("p10", "p11"), ((List<?>) second.get("rows")).stream().map(row -> ((Map<?, ?>) row).get("id")).toList());
        var files = history.files("p00", "!_%", secondPage);
        assertEquals(12, files.get("total"));
        assertEquals(66, files.get("bytes"));
        assertEquals(List.of(10, 11), ((List<?>) files.get("rows")).stream().map(row -> ((Map<?, ?>) row).get("item")).toList());
        var beyond = new Window(3, 10);
        assertEquals(List.of(), history.batches(beyond).get("rows"));
        assertEquals(Map.of("total", 12, "bytes", 66, "rows", List.of()), history.files("p00", "!_%", beyond));
    }

    @Test
    public void testQueriesAndStreamsImmutableOriginals() throws Exception {
        // given 在空历史库中准备两个批次及一份需要分块读取的原件
        Window page = new Window(1, 10);
        assertEquals(List.of(), history.batches(page).get("rows"));
        jdbc.update("INSERT INTO import_batch VALUES('a',2,'Alice','succeeded',1,'src',null,?),('b',1,'Bob','processing',1,'src',null,null)", "{\"added\":2}");
        jdbc.update("INSERT INTO documents VALUES('id','digest','destination','S')");
        byte[] content = new byte[1024 * 1024 + 19];
        content[content.length - 1] = 42;
        jdbc.update("INSERT INTO import_original VALUES('digest',?)", content);
        jdbc.update("INSERT INTO import_file VALUES('a',0,'a%_.json',?,'digest','duplicate','id','S',12,'Bob'),('b',0,'x.json',1,'other',null,'id','S',null,null)", content.length);
        // when 读取批次列表、文件明细和归档原件
        var batches = (List<?>) history.batches(page).get("rows");
        var first = (Map<?, ?>) batches.get(0);
        // then 经办人、统计和归属与入库数据一致，原件按字节还原
        assertEquals("Alice", first.get("actor"));
        assertEquals(1, first.get("duplicate"));
        assertEquals(2, first.get("added"));
        assertEquals((long) content.length, first.get("bytes"));
        assertEquals(List.of(Map.of("application", "destination", "documents", 1)), first.get("ownership"));
        assertEquals(1, history.files("a", "%_", page).get("total"));
        assertEquals(0, history.files("b", "%_", page).get("total"));
        assertEquals(true, history.documents("a").get(0).get("shared"));
        assertTrue(history.documents("b").isEmpty());
        assertThrows(NoSuchElementException.class, () -> history.files("unknown", "", page));
        var entries = history.originals("a", "", null);
        assertEquals(entries, history.originals("a", "", 0));
        assertTrue(history.originals("a", "", 1).isEmpty());
        var out = new ByteArrayOutputStream();
        history.copy(new Original(0, "empty", 0, "missing"), out);
        assertEquals(0, out.size());
        assertThrows(IOException.class, () -> history.copy(new Original(0, "short", content.length + 1L, "digest"), new ByteArrayOutputStream()));
        history.copy(entries.get(0), out);
        assertArrayEquals(content, out.toByteArray());
        assertThrows(IOException.class, () -> history.copy(new Original(0,"bad",2,"missing"), out));
        jdbc.update("UPDATE import_batch SET summary='{' WHERE id='a'");
        assertThrows(IllegalStateException.class, () -> history.batches(page));
    }
}
