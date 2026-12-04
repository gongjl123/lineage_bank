package com.icbc.val.api.lineage.param;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.repository.LineageImportHistory.BatchFilter;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class LineageImportHistoryQueryParamTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    public void testSameSecondIncludesAllMillisecondsInBeijingTime() {
        // given 北京时间同一秒的两个端点及导入人和应用条件
        var body = Map.of("improtTimeStart", "1970-01-01 08:00:00", "improtTimeEnd", "1970-01-01 08:00:00",
                "importApplication", "A", "currentApplication", "B", "status", "failed", "importUser", " 王 ");
        // when 绑定 JSON 并转换为仓储查询参数
        var query = json.convertValue(body, LineageImportHistoryQueryParam.class);
        // then 保留组合条件，起点为零毫秒，下一秒起点排除在外
        assertEquals(new BatchFilter(0L, 1000L, "A", "B", "failed", "王"), query.toBatchFilter());
        assertEquals(1, query.getBegNum());
        assertEquals(20, query.getFetchNum());
    }

    @Test
    public void testOpenBoundsAndInvalidDateText() {
        // given 空白时间、闰日和格式错误的时间参数
        var blank = json.convertValue(Map.of("improtTimeStart", " "), LineageImportHistoryQueryParam.class);
        var end = json.convertValue(Map.of("improtTimeEnd", "2024-02-29 23:59:59"), LineageImportHistoryQueryParam.class);
        // when 分别转换开放区间和非法区间
        var open = end.toBatchFilter();
        // then 缺失边界不限制查询，非法日期、时间戳和颠倒区间被拒绝
        assertEquals(BatchFilter.ALL, blank.toBatchFilter());
        assertNull(open.submittedFrom());
        assertEquals(Long.valueOf(1709222400000L), open.submittedBefore());
        for (String invalid : java.util.List.of("2026-02-29 09:00:00", "2026-12-03", "1796227200000")) {
            var bad = json.convertValue(Map.of("improtTimeStart", invalid), LineageImportHistoryQueryParam.class);
            assertThrows(IllegalArgumentException.class, bad::toBatchFilter);
        }
        var reversed = json.convertValue(Map.of("improtTimeStart", "2026-12-03 12:00:01",
                "improtTimeEnd", "2026-12-03 12:00:00"), LineageImportHistoryQueryParam.class);
        assertThrows(IllegalArgumentException.class, reversed::toBatchFilter);
    }
}
