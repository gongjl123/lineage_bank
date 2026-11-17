package com.icbc.val.domain.model.lineage;

import java.util.Map;

/** 发布准备所需的一致状态及逐文档规模，用于加载检查和变更后累计预算计算。 */
public record LineagePublicationInputDO(LoadedState state,Map<String,LineagePublicationSizeDO> documentSizes) {
    public LineagePublicationInputDO { documentSizes=Map.copyOf(documentSizes); }
}
