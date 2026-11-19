package com.icbc.val.app.api.impl.lineage;

/** 导入服务的查询模式、读取仓储和发布预算。 */
public record LineageRuntimeSettings(
        com.icbc.val.domain.model.lineage.LineageQueryMode mode,
        com.icbc.val.domain.model.lineage.repository.LineageReadRepository reads,
        com.icbc.val.domain.model.lineage.LineagePublicationLimitsDO limits) {}
