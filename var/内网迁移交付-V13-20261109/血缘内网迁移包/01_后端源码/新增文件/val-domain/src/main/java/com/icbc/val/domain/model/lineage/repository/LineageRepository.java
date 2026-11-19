package com.icbc.val.domain.model.lineage.repository;

import com.icbc.val.domain.model.lineage.LineageDocumentChangesDO;
import com.icbc.val.domain.model.lineage.LineageSharedRecordLimitsDO;

import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.domain.model.lineage.ImportProgress;
import com.icbc.val.domain.model.lineage.LoadedState;
import com.icbc.val.domain.model.lineage.LineageSharedRecordDO;
import com.icbc.val.domain.model.lineage.LineageStoredDocumentDO;
import com.icbc.val.domain.model.lineage.WriteLease;
import com.icbc.val.domain.model.lineage.catalog.CatalogBundle;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.domain.model.lineage.graph.LineageGraph;
import com.icbc.val.domain.model.lineage.graph.MappedLineageGraph;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 血缘持久化与集群协调契约。
 * 文档、图投影和版本发布必须保持原子性；共享任务及上传会话通过记录版本进行并发校验。
 */
public interface LineageRepository extends AutoCloseable {

    int SCHEMA_VERSION = 14;

    LineageFileRepository fileContents();

    /** 返回数据库当前已提交版本，不代表本实例已经加载到该版本。 */
    DatabaseRevision revision();

    /** 在一致事务中读取目录和版本；includeDocuments 决定是否同时载入文档正文。 */
    LoadedState loadState(boolean includeDocuments);

    /** 读取任何文档正文之前，先检查全量发布输入是否符合资源上限。 */
    com.icbc.val.domain.model.lineage.LineagePublicationInputDO loadForPublication(
            DatabaseRevision expected,
            com.icbc.val.domain.model.lineage.LineagePublicationLimitsDO limits);

    /** 在同一次一致性读取中流式处理已通过资源检查的正文；返回值只保留元数据，不持有全部文档。 */
    com.icbc.val.domain.model.lineage.LineagePublicationInputDO visitForPublication(
            DatabaseRevision expected,
            com.icbc.val.domain.model.lineage.LineagePublicationLimitsDO limits,
            Consumer<LineageStoredDocumentDO> visitor);

    /** 读取一致状态时复用已知发布版本中未变化的不可变文档，减少重复解析。 */
    LoadedState loadState(
            boolean includeDocuments,
            DatabaseRevision previousRevision,
            Map<String, LineageStoredDocumentDO> previousDocuments);

    /** 获取全局写租约；新持有者使用新的 fencing token，防止旧实例继续提交。 */
    WriteLease acquireWrite(String owner, long durationMillis);

    /** 仅当前租约持有者可续期；返回 false 时，调用方必须停止当前发布。 */
    boolean renewWrite(WriteLease lease);

    void releaseWrite(WriteLease lease);

    /** 根据操作 ID 查询已提交结果，用于提交响应丢失后的核实与幂等恢复。 */
    DatabaseRevision committedRevision(String operationId);

    /** 记录一次无数据变化的操作结果，供任务恢复识别该操作已完成。 */
    DatabaseRevision recordUnchanged(WriteLease lease, DatabaseRevision expected);

    LineageSharedRecordDO sharedRecord(String kind, String id);

    List<LineageSharedRecordDO> sharedRecords(String kind, boolean activeOnly, int limit);

    List<LineageSharedRecordDO> expiredSharedRecords(String kind, int limit);

    /** 创建共享记录并预留资源；活动记录数和预留容量由仓储统一检查。 */
    LineageSharedRecordDO createSharedRecord(
            String kind,
            String id,
            Map<String, Object> data,
            boolean active,
            long reservedBytes,
            LineageSharedRecordLimitsDO limits);

    /** 按 expected 的记录版本条件更新；并发修改时拒绝覆盖新状态。 */
    LineageSharedRecordDO updateSharedRecord(
            LineageSharedRecordDO expected,
            Map<String, Object> data,
            boolean active,
            long reservedBytes,
            long ttlMillis);

    /** 仅当记录仍与 expected 匹配时删除，避免清理掉已经被其他实例推进的任务。 */
    boolean deleteSharedRecord(LineageSharedRecordDO expected);

    DatabaseRevision replaceAll(
            List<LineageStoredDocumentDO> documents,
            LineageGraph graph,
            Consumer<ImportProgress> progress,
            WriteLease lease,
            DatabaseRevision expected);

    /** 在同一事务中发布变化文档及完整图中受影响的记录。 */
    DatabaseRevision applyChanges(
            List<LineageStoredDocumentDO> changedDocuments,
            List<String> removedDocuments,
            LineageGraph graph,
            Consumer<ImportProgress> progress,
            WriteLease lease,
            DatabaseRevision expected);

    /** 启用查询投影时，投影与原始文档、发布版本在同一事务中提交。 */
    DatabaseRevision applyChanges(
            List<LineageStoredDocumentDO> changedDocuments,
            List<String> removedDocuments,
            LineageGraph graph,
            Consumer<ImportProgress> progress,
            WriteLease lease,
            DatabaseRevision expected,
            MappedLineageGraph queryProjection);

    DatabaseRevision applyChanges(
            LineageDocumentChangesDO changes,
            LineageGraph graph,
            Consumer<ImportProgress> progress,
            WriteLease lease,
            DatabaseRevision expected,
            MappedLineageGraph queryProjection,
            Runnable checkpoint);

    DatabaseRevision publishCatalog(
            CatalogBundle next,
            String note,
            WriteLease lease,
            DatabaseRevision expected,
            MappedLineageGraph queryProjection);

    DatabaseRevision publishCatalog(
            CatalogBundle next,
            String note,
            WriteLease lease,
            DatabaseRevision expected,
            MappedLineageGraph queryProjection,
            Runnable checkpoint);

    /** 为已有版本显式准备查询投影，并沿用相同的写锁与 fencing token 校验。 */
    DatabaseRevision publishQueryProjection(
            MappedLineageGraph queryProjection, WriteLease lease, DatabaseRevision expected);

    DatabaseRevision publishCatalog(
            CatalogBundle next, String note, WriteLease lease, DatabaseRevision expected);

    String backend();

    int schemaVersion();

    List<LineageStoredDocumentDO> loadDocuments();

    /** 直接读取当前湖表映射；首次空映射库才使用本地种子缺省值。 */
    TableNameMapper loadTableNameMapper(Supplier<TableNameMapper> fallback);

    /** 在指定版本下只读取映射表，沿用已加载的来源说明，不重复载入DQC快照。 */
    TableNameMapper loadTableNameMapper(DatabaseRevision expected, TableNameMapper settings);

    /** 读取当前已发布的名称配置，不依赖独立的字典表。 */
    NameDictionary loadNameDictionary(Supplier<NameDictionary> fallback);

    long initializeCatalog(CatalogBundle initial);

    long publishCatalog(long expectedVersion, CatalogBundle next, String note);

    void replaceAll(List<LineageStoredDocumentDO> documents, LineageGraph graph);

    void replaceAll(
            List<LineageStoredDocumentDO> documents,
            LineageGraph graph,
            Consumer<ImportProgress> progress);

    @Override
    void close();
}
