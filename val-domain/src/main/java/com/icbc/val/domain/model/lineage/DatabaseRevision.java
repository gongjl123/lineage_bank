package com.icbc.val.domain.model.lineage;

/**
 * 标识一次已提交发布；epoch 用于区分数据库恢复或重建后重新开始的版本序列。
 *
 * @param epoch 数据库版本序列标识，不能只比较不同 epoch 下的 revision 数值
 * @param revision 总发布版本，文档或目录变化后推进
 * @param documentRevision 文档数据版本，用于判断是否需要重新加载文档
 * @param catalogVersion 已发布目录版本
 * @param publicationId 本次发布的唯一标识，用于精确比对发布状态
 */
public record DatabaseRevision(String epoch, long revision, long documentRevision,
                               long catalogVersion, String publicationId) { }
