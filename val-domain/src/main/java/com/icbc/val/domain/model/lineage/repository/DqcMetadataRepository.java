package com.icbc.val.domain.model.lineage.repository;

import com.icbc.val.domain.model.lineage.catalog.DqcMetadataCatalog;

/** 读取一致的 DQC 元数据快照；此接口不提供修改 DQC 数据的能力。 */
public interface DqcMetadataRepository {
    DqcMetadataCatalog load();

    /** 应用选择直接读取当前 DQC；实现可只查询 belong_app，避免加载全部字段元数据。 */
    default java.util.List<String> applications() {
        return java.util.List.copyOf(load().applications().keySet());
    }
}
