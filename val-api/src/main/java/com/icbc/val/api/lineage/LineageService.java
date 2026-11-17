package com.icbc.val.api.lineage;

import com.icbc.val.api.lineage.param.*;
import com.icbc.val.api.lineage.dto.LineageCatalogDTO;
import com.icbc.val.api.lineage.dto.LineageCatalogPreviewDTO;
import com.icbc.val.api.lineage.dto.LineageCatalogPublicationDTO;
import com.icbc.val.api.lineage.dto.LineageDocumentDetailDTO;
import com.icbc.val.api.lineage.dto.LineageDocumentsDTO;
import com.icbc.val.api.lineage.dto.LineageReassignmentPreviewDTO;
import com.icbc.val.api.lineage.dto.LineageWriteResultDTO;

import com.icbc.val.api.lineage.param.LineageDocumentSelectionParam;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.ImportProgress;
import com.icbc.val.domain.model.lineage.LineageDocumentIds;
import com.icbc.val.domain.model.lineage.LineageSnapshot;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** 血缘查询、导入及基础配置的应用服务契约；HTTP 和存储实现由各自模块承接。 */
public interface LineageService extends AutoCloseable {
    /** 按当前 DQC 校验应用并解析 schema；version 用于检查调用方选择的目录是否已经过期。 */
    com.icbc.val.domain.model.lineage.ImportScope resolveImportScope(String application, String schema, Long version);

    /** 返回已发布元数据；其中的应用信息反映该次发布，不代替实时应用列表。 */
    com.icbc.val.api.lineage.dto.LineageMetadataDTO metadata();
    /** 返回当前 DQC 的所属应用编码，供打开导入页面时直接加载。 */
    List<String> applications();
    /** 读取 DQC 数据并预览与已发布元数据的差异，不直接发布。 */
    com.icbc.val.api.lineage.dto.LineageMetadataPreviewDTO previewMetadata();
    /** 校验预览令牌后发布元数据，防止确认时应用的内容与预览不一致。 */
    LineageCatalogPublicationDTO publishMetadata(String previewToken);
    /** 请求已固定快照时返回固定版本，否则返回本实例当前在线快照。 */
    LineageSnapshot snapshot();
    /** 将当前快照绑定到调用线程；请求结束必须配对调用 unpinSnapshot。 */
    LineageSnapshot pinSnapshot();
    /** 解除线程上的快照绑定，避免线程池复用时带入上一次请求的状态。 */
    void unpinSnapshot();
    /** 调度入口：尝试同步数据库版本，失败时保留最后一份可用快照。 */
    void scheduledRefresh();
    /** 检查并加载新的已提交版本；返回本次是否更新了在线快照。 */
    boolean refreshIfChanged();
    /** dryRun 只生成校验和预览结果，不提交血缘业务变更。 */
    LineageWriteResultDTO importFiles(List<ImportFile> files, boolean dryRun);
    /** 带阶段进度回调的批次导入；正式提交前完成整批校验。 */
    LineageWriteResultDTO importFiles(List<ImportFile> files, boolean dryRun, Consumer<ImportProgress> progress);
    /** 删除选中文档，并按剩余文档重新计算受影响的血缘结果。 */
    LineageWriteResultDTO deleteDocuments(LineageDocumentIds selection);
    /** 预览业务条线更正，检查选中文档的内容摘要及目标身份冲突。 */
    LineageReassignmentPreviewDTO previewReassignment(List<LineageDocumentSelectionParam> selection, BusinessLine targetLine);
    /** 预览应用/schema 归属更正，校验使用的目录版本。 */
    LineageReassignmentPreviewDTO previewScopedReassignment(List<LineageDocumentSelectionParam> selection, com.icbc.val.domain.model.lineage.ImportScope scope);
    /** 按页返回文档清单；不在列表查询中展开所有原始 JSON。 */
    LineageDocumentsDTO documents(LineageDocumentQueryParam param);
    /** 查询单份文档；original 决定是否附带保留的原始 JSON。 */
    LineageDocumentDetailDTO document(String id, boolean original);
    TableNameMapper tableNameMapper();
    LineageCatalogDTO catalogs();
    /** 将补丁合并到当前目录并生成预览令牌，未提供的配置项保持原样。 */
    LineageCatalogPreviewDTO previewCatalog(Map<String, Object> patch);
    /** 再次验证补丁和预览令牌后发布，避免基于过期预览覆盖新配置。 */
    LineageCatalogPublicationDTO publishCatalog(Map<String, Object> patch, String previewToken);
    @Override void close();
}
