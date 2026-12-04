package com.icbc.val.api.lineage.param;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.icbc.val.domain.PageQueryParam;
import com.icbc.val.domain.model.lineage.repository.LineageImportHistory.BatchFilter;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Locale;

public class LineageImportHistoryQueryParam extends PageQueryParam {
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT);
    private static final ZoneOffset BEIJING = ZoneOffset.ofHours(8);

    @JsonProperty private String improtTimeStart;
    @JsonProperty private String improtTimeEnd;
    @JsonProperty private String importApplication;
    @JsonProperty private String currentApplication;
    @JsonProperty private String status;
    @JsonProperty private String importUser;

    public LineageImportHistoryQueryParam() {
        setBegNum(1);
        setFetchNum(20);
    }

    public BatchFilter toBatchFilter() {
        Long start = timestamp(improtTimeStart);
        Long end = timestamp(improtTimeEnd);
        Long before = end == null ? null : end + 1000L;
        return new BatchFilter(start, before, importApplication, currentApplication, status, importUser);
    }

    private static Long timestamp(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(text, TIMESTAMP).toInstant(BEIJING).toEpochMilli();
        } catch (DateTimeParseException failure) {
            throw new IllegalArgumentException("导入时间格式应为 yyyy-MM-dd HH:mm:ss", failure);
        }
    }
}
