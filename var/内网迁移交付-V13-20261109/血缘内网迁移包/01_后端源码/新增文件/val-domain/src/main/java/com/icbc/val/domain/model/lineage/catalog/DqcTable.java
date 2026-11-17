package com.icbc.val.domain.model.lineage.catalog;

/** dqc_obj_table 的最小只读数据对象，不依赖宿主管理页面的模型。 */
public record DqcTable(String id, String application, String dbSchema, String englishName,
                       String chineseName, String version, String isUse) { }
