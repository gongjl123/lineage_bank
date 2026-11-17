package com.icbc.val.domain.model.lineage;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** 带并发版本的任务或会话状态；文件正文由 LineageFileRepository 单独管理。 */
public record LineageSharedRecordDO(String kind, String id, long version, Map<String, Object> data,
                           long updatedAt, long expiresAt, long readAt) {
    public LineageSharedRecordDO {
        data = Collections.unmodifiableMap(new LinkedHashMap<>(data));
    }
}
