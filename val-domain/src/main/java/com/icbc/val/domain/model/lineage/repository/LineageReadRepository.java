package com.icbc.val.domain.model.lineage.repository;

import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.domain.model.lineage.query.*;

import java.util.List;
import java.util.function.Function;

/** 一个回调内的版本、计数、邻接和详情共享数据库读取事务。 */
public interface LineageReadRepository {
    <T> T read(DatabaseRevision expected, Function<ReadSession, T> query);
    /** 导入预校验使用发布级读取预算，普通页面查询继续使用原有读取上限。 */
    <T> T readForPreparation(DatabaseRevision expected,
            com.icbc.val.domain.model.lineage.LineagePublicationLimitsDO limits,Function<ReadSession,T> query);

    interface ReadSession {
        DatabaseRevision revision();
        default java.util.Map<String,Object> display(java.util.Map<String,Object> value,
                com.icbc.val.domain.model.lineage.catalog.DqcMetadataCatalog fallback) {
            return fallback.decorateResult(value);
        }
        default LineageDocumentPageDO documents(LineageDocumentQueryDO query) {
            throw new UnsupportedOperationException("文档按需读取尚未接入");
        }
        default LineageProjectionRecordDO document(String id, boolean original) {
            throw new UnsupportedOperationException("文档按需读取尚未接入");
        }
        default long legacyDocumentCount() { throw new UnsupportedOperationException("文档按需读取尚未接入"); }
        default List<com.icbc.val.domain.model.lineage.LineageStoredDocumentDO> storedDocuments(List<String> ids) {
            throw new UnsupportedOperationException("文档准备读取尚未接入");
        }
        default List<com.icbc.val.domain.model.lineage.LineageStoredDocumentDO> documentMatches(
                LineageDocumentMatchDO query) {
            throw new UnsupportedOperationException("文档准备读取尚未接入");
        }
        /** 对前缀、可选换行及 ID/摘要行计算 SHA-256，与内存快照生成校验令牌的输入保持一致。 */
        default String documentFingerprint(String prefix) { throw new UnsupportedOperationException("文档准备读取尚未接入"); }
        default ReadSession business(LineageBusinessQueryDO query) {
            throw new UnsupportedOperationException("业务查询投影尚未接入");
        }
        default java.util.Map<String,Object> businessSummary() { throw new UnsupportedOperationException("业务查询投影尚未接入"); }
        default java.util.Map<String,Object> businessPlan() { throw new UnsupportedOperationException("业务查询投影尚未接入"); }
        default LineageRecordPageDO records(
                LineageRecordQueryDO query) {
            throw new UnsupportedOperationException("查询记录投影尚未接入");
        }
        /** 与原始图读取会话共享事务和累计读取预算。 */
        default ReadSession mapped() { throw new UnsupportedOperationException("映射查询投影尚未接入"); }
        default String resolve(String id) { return id; }
        default java.util.Map<String, Object> edgeMetadata(String level, String source, String target) {
            return java.util.Map.of();
        }
        /** 批量节点详情，包含同一发布版本的全局度数、字段数和环路标记。 */
        List<LineageProjectionRecordDO> nodes(List<String> ids);
        LineageReadPageDO<LineageProjectionRecordDO> search(LineageNodeSearchDO query);
        long relatedFieldCount(String tableId);
        LineageReadPageDO<LineageProjectionRecordDO> projections(LineageProjectionQueryDO query);
        LineageReadPageDO<LineageNeighborDO> neighbors(LineageNeighborQueryDO query);
    }
}
