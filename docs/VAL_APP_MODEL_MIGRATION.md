> 2026-11-02 本轮两表合并：当前代码要求血缘表结构 **12**，共 **14 张表**；此前 schema 11 / 16 表的说明为上一轮记录。现有库须按版本执行离线升级，不能直接改版本号。详见[血缘表精简与双实例恢复说明](血缘表精简与双实例恢复说明.md)。最新迁入包为 `var/state-merge-20261102/内网血缘增量迁入包.zip`。

# 血缘源码增量迁入清单

> 2026-11-01 实施更新：本文保留整改前的检查证据。后续后端改造、实际保留的 JDBC 边界与验证限制见 [实施结果](内网代码规范改造实施结果.md)，新接口契约见 [对接说明](内网血缘接口对接说明.md)。旧包只作历史备份，不再按旧依赖片段迁入。

2026-11-01 已完成[接口与方法精简](内网迁移接口与方法精简检查.md)：移除六个非必需入口，上传统一保留持久化流程，本地建表和文件种子工具不迁入。

更新日期：2026-11-01。本轮按“增量新增或更新 Java 类到现有 val-app”调整。所有业务代码直接使用 `com.icbc.val`，例如 `com.icbc.val.api.lineage.AssetLineageQueryService`。内网参考工程为 `../val-app/val-app`，本轮没有修改参考工程。

## 如何复制

使用 `var/table-cleanup-20261102/内网血缘增量迁入包.zip`，按包内模块和相对路径复制“新增文件”。`迁移清单.json` 给出每个文件的处理方式和 SHA-256 摘要。分类基于本轮提供的内网参考源码；如果目标内网已经有后续改动，先核对摘要。

2026-11-02：本版要求 schema 11。已合入上一包时，先看“本轮三表精简源码变更.json”，移除两个旧字典 Entity，更新 Repository、Mapper/XML 等；数据库先按 [实施结果第 6 节](内网代码规范改造实施结果.md) 完成 10 → 11，再统一切换实例。

此前精简版的文件数量仅作历史记录；本轮包含新增 Mapper/XML、Entity、分页 Param 和公共类型复用，准确数量以新包内 `迁移清单.json` 为准。可重新运行 `python tools/export-lineage-sources.py --reference-root <最新内网源码目录>` 生成针对新基线的清单及更新 diff。

## 已有公共类直接复用

下列文件在本地工作区与参考工程逐字节一致，用于本地编译和验证；增量包不包含它们。内网原文件无需覆盖，也不存在独立返回体向宿主返回体的转换。

| 文件 | 处理 |
| --- | --- |
| `val-common/src/main/java/com/icbc/val/common/error/CommonErrorCode.java` | 复用现有文件，不覆盖 |
| `val-common/src/main/java/com/icbc/val/common/error/IErrorCode.java` | 复用现有文件，不覆盖 |
| `val-common/src/main/java/com/icbc/val/common/exception/BizException.java` | 复用现有文件，不覆盖 |
| `val-common/src/main/java/com/icbc/val/common/PlainResult.java` | 复用现有文件，不覆盖 |
| `val-common/src/main/java/com/icbc/val/common/success/CommonSuccCode.java` | 复用现有文件，不覆盖 |
| `val-common/src/main/java/com/icbc/val/common/success/ISuccessCode.java` | 复用现有文件，不覆盖 |
| `val-domain/src/main/java/com/icbc/val/domain/model/audit/AuditEventType.java` | 复用现有文件，不覆盖 |
| `val-web/src/main/java/com/icbc/val/web/audit/annotation/OperationAudit.java` | 复用现有文件，不覆盖 |
| `val-web/src/main/java/com/icbc/val/web/audit/targetAudit/AuditTarget.java` | 复用现有文件，不覆盖 |
| `val-web/src/main/java/com/icbc/val/web/audit/targetAudit/AuditTargetResolver.java` | 复用现有文件，不覆盖 |
| `val-web/src/main/java/com/icbc/val/web/audit/targetAudit/NoOpAuditTargetResolver.java` | 复用现有文件，不覆盖 |

`LineageBizException` 是新增的血缘业务异常，继承现有 `com.icbc.val.common.exception.BizException`；`LineageErrorCode` 实现现有 `IErrorCode`。它们用于保留导入校验明细、冲突和 HTTP 状态，不修改公共异常类。Controller 和过滤器直接返回现有 `PlainResult`。

操作审计直接使用现有 `OperationAudit` 注解，由内网现有 `OperationAuditAspect`、操作者提供器和审计记录服务处理。原 `LineageOperation`、自定义日志接入口、返回体转换工厂及 `LineageHostResultAdvice` 均已移除。异步接口的审计表示提交任务是否成功，任务最终处理结果仍查询导入任务接口。

## 现有启动、配置与异常处理

- 保留内网 `com.icbc.val.start.Application`。它已有 `scanBasePackages={"com.icbc.val"}`，能够直接扫描新增血缘代码，无需额外组件加载模块或开关。
- 保留现有 `PrimmaryDataSourceConfig` 和 `primaryDataSource`。新增 `LineageStorageConfig` 直接注入该数据源，不创建第二个连接池，也不负责关闭宿主连接池。
- 保留现有 `GlobalExceptionHandler`。新增 `LineageExceptionHandler` 仅处理 `com.icbc.val.web.controller.lineage` 下的接口，保留血缘特有的错误明细；其他控制器继续使用原全局处理器。血缘版本响应头同样仅作用于血缘控制器。
- 将包内 `需要合并配置/application-lineage.yml` 的 `lineage` 节点合并到现有配置。不要覆盖整个配置文件；生产仓储不自动建表，血缘表初始化沿用已有迁移资料；`initialize-schema` 仅供本地启动。
- 按 `需要合并配置/模块依赖核对.json` 和各模块 dependencies 片段补充缺失依赖，复用内网 BOM；不要用本地 POM 替换内网 POM。现有商业 GaussDB 驱动沿用内网版本。
- 内网现有登录、权限、审计设施继续负责血缘页面与接口；将新接口纳入对应权限。源码增量包不引入模拟登录身份。

## 导入与查询

导入、上传任务、同名选择、归属更正、删除、元数据维护、摘要和完整血缘查询均保留。资产页面调用摘要及完整血缘接口，内网其他页面调用导入接口，两者属于同一后端。业务标签后端接口继续保留，资产嵌入视图可以隐藏其入口。

配置片段采用 `/api/lineage` 前缀，例如 `/api/lineage/asset-lineage/summary?table_name=T_EAST_YBT_JGGXB`；只要求英文表名，`belong_app`、`schema` 选填。本地预览继续使用 `/api`，差异由 `lineage.web.api-base` 配置控制。

## 不迁入的本地文件

四个本地类不迁入：`val-start` 本地包中的 `LineageLocalApplication`、`LineageLocalDataSourceConfig`、`LineageCatalogSeedLoader`，以及 `val-infrastructure` 本地包中的 `LineageLocalStorage`。它们只负责本地启动、建库和文件种子初始化。增量包也不包含根 POM、各模块完整 POM、本地 application.yml、静态首页和日志配置。完整血缘页面如需复用，应按内网前端资源目录另行合并，不覆盖内网首页。

数据库表名、存储版本、已导入数据和内存索引同步协议沿用现有实现，本轮不增加数据库迁移。

## 新增文件逐项清单

下面是实际源码文件，不是未来需要二次改包名的模板。每行按相同模块、相同相对路径新增。

| 模块 | 文件 | 操作 |
| --- | --- | --- |
| val-api | [`src/main/java/com/icbc/val/api/lineage/AssetLineageQueryService.java`](../val-api/src/main/java/com/icbc/val/api/lineage/AssetLineageQueryService.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/AssetLineageRelationDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/AssetLineageRelationDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/AssetLineageResolutionDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/AssetLineageResolutionDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/AssetLineageResultDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/AssetLineageResultDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/AssetLineageSummaryDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/AssetLineageSummaryDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageAssociatedTablesDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageAssociatedTablesDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageAssociatedTablesSummaryDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageAssociatedTablesSummaryDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessBranchDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessBranchDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessBranchesDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessBranchesDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessEvidenceDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessEvidenceDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessFilterDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessFilterDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessGraphDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessGraphDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessLabelDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessLabelDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessLabelEvidenceDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessLabelEvidenceDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessLabelSourceDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessLabelSourceDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessProofDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessProofDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessTagDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessTagDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessTagsDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageBusinessTagsDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageCatalogChangeDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageCatalogChangeDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageCatalogDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageCatalogDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageCatalogPreviewDiffDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageCatalogPreviewDiffDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageCatalogPreviewDiffMappingsDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageCatalogPreviewDiffMappingsDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageCatalogPreviewDiffNamesDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageCatalogPreviewDiffNamesDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageCatalogPreviewDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageCatalogPreviewDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageCatalogPublicationDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageCatalogPublicationDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageCatalogReleaseDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageCatalogReleaseDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageCatalogReleaseSummaryDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageCatalogReleaseSummaryDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageClusterStatusDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageClusterStatusDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageDefinitionDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageDefinitionDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageDefinitionsPageDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageDefinitionsPageDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageDirectionSummaryDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageDirectionSummaryDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageDocumentDetailDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageDocumentDetailDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageDocumentDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageDocumentDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageDocumentsDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageDocumentsDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageEdgeDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageEdgeDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageEvidenceDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageEvidenceDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageEvidencePageDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageEvidencePageDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageGraphDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageGraphDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageImpactDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageImpactDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageImportJobDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageImportJobDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageIssueDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageIssueDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageJobStatusDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageJobStatusDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageJobSubmissionDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageJobSubmissionDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageLineDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageLineDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageLinesDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageLinesDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageMappingBasisDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageMappingBasisDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageMappingBasisRowDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageMappingBasisRowDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageMappingConnectivityDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageMappingConnectivityDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageMappingMemberDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageMappingMemberDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageMappingStatusDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageMappingStatusDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageMappingStatusItemDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageMappingStatusItemDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageMappingSummaryDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageMappingSummaryDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageMetadataDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageMetadataDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageMetadataPreviewDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageMetadataPreviewDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageNameDictionarySummaryDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageNameDictionarySummaryDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageNodeDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageNodeDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageNullableFieldDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageNullableFieldDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageOriginalCountsDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageOriginalCountsDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineagePageDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineagePageDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageReassignmentItemDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageReassignmentItemDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageReassignmentPreviewDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageReassignmentPreviewDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageRevisionDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageRevisionDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageSourceDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageSourceDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageSqlAnalysisDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageSqlAnalysisDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageSqlStatisticsDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageSqlStatisticsDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageStatsDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageStatsDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageTableMappingDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageTableMappingDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageTableMappingsDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageTableMappingsDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageTablePathDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageTablePathDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageUploadCancellationDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageUploadCancellationDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageUploadFileDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageUploadFileDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageUploadLimitsDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageUploadLimitsDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageUploadReceiptDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageUploadReceiptDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageUploadSessionDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageUploadSessionDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageValueCorrectionDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageValueCorrectionDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/dto/LineageWriteResultDTO.java`](../val-api/src/main/java/com/icbc/val/api/lineage/dto/LineageWriteResultDTO.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/LineageImportJobNotFoundException.java`](../val-api/src/main/java/com/icbc/val/api/lineage/LineageImportJobNotFoundException.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/LineageImportJobService.java`](../val-api/src/main/java/com/icbc/val/api/lineage/LineageImportJobService.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/LineageQueryService.java`](../val-api/src/main/java/com/icbc/val/api/lineage/LineageQueryService.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/LineageService.java`](../val-api/src/main/java/com/icbc/val/api/lineage/LineageService.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/LineageUploadException.java`](../val-api/src/main/java/com/icbc/val/api/lineage/LineageUploadException.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/LineageUploadService.java`](../val-api/src/main/java/com/icbc/val/api/lineage/LineageUploadService.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/package-info.java`](../val-api/src/main/java/com/icbc/val/api/lineage/package-info.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/param/AssetLineageTableParam.java`](../val-api/src/main/java/com/icbc/val/api/lineage/param/AssetLineageTableParam.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/param/LineageCatalogPublicationParam.java`](../val-api/src/main/java/com/icbc/val/api/lineage/param/LineageCatalogPublicationParam.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/param/LineageCatalogRollbackParam.java`](../val-api/src/main/java/com/icbc/val/api/lineage/param/LineageCatalogRollbackParam.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/param/LineageDeleteDocumentsParam.java`](../val-api/src/main/java/com/icbc/val/api/lineage/param/LineageDeleteDocumentsParam.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/param/LineageDocumentSelectionParam.java`](../val-api/src/main/java/com/icbc/val/api/lineage/param/LineageDocumentSelectionParam.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/param/LineageImportDecisionParam.java`](../val-api/src/main/java/com/icbc/val/api/lineage/param/LineageImportDecisionParam.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/param/LineageImportDecisionsParam.java`](../val-api/src/main/java/com/icbc/val/api/lineage/param/LineageImportDecisionsParam.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/param/LineageImportDocumentParam.java`](../val-api/src/main/java/com/icbc/val/api/lineage/param/LineageImportDocumentParam.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/param/LineageImportParam.java`](../val-api/src/main/java/com/icbc/val/api/lineage/param/LineageImportParam.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/param/LineageMetadataPublicationParam.java`](../val-api/src/main/java/com/icbc/val/api/lineage/param/LineageMetadataPublicationParam.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/param/LineageReassignmentParam.java`](../val-api/src/main/java/com/icbc/val/api/lineage/param/LineageReassignmentParam.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/param/LineageReassignmentSubmission.java`](../val-api/src/main/java/com/icbc/val/api/lineage/param/LineageReassignmentSubmission.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/param/LineageUploadFileParam.java`](../val-api/src/main/java/com/icbc/val/api/lineage/param/LineageUploadFileParam.java) | 新增 |
| val-api | [`src/main/java/com/icbc/val/api/lineage/param/LineageUploadManifestParam.java`](../val-api/src/main/java/com/icbc/val/api/lineage/param/LineageUploadManifestParam.java) | 新增 |
| val-app | [`src/main/java/com/icbc/val/app/api/impl/lineage/AssetLineageQueryServiceImpl.java`](../val-app/src/main/java/com/icbc/val/app/api/impl/lineage/AssetLineageQueryServiceImpl.java) | 新增 |
| val-app | [`src/main/java/com/icbc/val/app/api/impl/lineage/CommitUncertainException.java`](../val-app/src/main/java/com/icbc/val/app/api/impl/lineage/CommitUncertainException.java) | 新增 |
| val-app | [`src/main/java/com/icbc/val/app/api/impl/lineage/converter/LineageResponseConverter.java`](../val-app/src/main/java/com/icbc/val/app/api/impl/lineage/converter/LineageResponseConverter.java) | 新增 |
| val-app | [`src/main/java/com/icbc/val/app/api/impl/lineage/ImportConflictResolver.java`](../val-app/src/main/java/com/icbc/val/app/api/impl/lineage/ImportConflictResolver.java) | 新增 |
| val-app | [`src/main/java/com/icbc/val/app/api/impl/lineage/LineageImportJobServiceImpl.java`](../val-app/src/main/java/com/icbc/val/app/api/impl/lineage/LineageImportJobServiceImpl.java) | 新增 |
| val-app | [`src/main/java/com/icbc/val/app/api/impl/lineage/LineageQueryServiceImpl.java`](../val-app/src/main/java/com/icbc/val/app/api/impl/lineage/LineageQueryServiceImpl.java) | 新增 |
| val-app | [`src/main/java/com/icbc/val/app/api/impl/lineage/LineageServiceImpl.java`](../val-app/src/main/java/com/icbc/val/app/api/impl/lineage/LineageServiceImpl.java) | 新增 |
| val-app | [`src/main/java/com/icbc/val/app/api/impl/lineage/LineageUploadServiceImpl.java`](../val-app/src/main/java/com/icbc/val/app/api/impl/lineage/LineageUploadServiceImpl.java) | 新增 |
| val-app | [`src/main/java/com/icbc/val/app/api/impl/lineage/package-info.java`](../val-app/src/main/java/com/icbc/val/app/api/impl/lineage/package-info.java) | 新增 |
| val-app | [`src/main/java/com/icbc/val/app/api/impl/lineage/PublicationAlreadyCommitted.java`](../val-app/src/main/java/com/icbc/val/app/api/impl/lineage/PublicationAlreadyCommitted.java) | 新增 |
| val-app | [`src/main/java/com/icbc/val/app/api/impl/lineage/SharedFiles.java`](../val-app/src/main/java/com/icbc/val/app/api/impl/lineage/SharedFiles.java) | 新增 |
| val-app | [`src/main/java/com/icbc/val/app/api/impl/lineage/WriteSession.java`](../val-app/src/main/java/com/icbc/val/app/api/impl/lineage/WriteSession.java) | 新增 |
| val-app | [`src/main/java/com/icbc/val/app/config/LineageSchedulingConfig.java`](../val-app/src/main/java/com/icbc/val/app/config/LineageSchedulingConfig.java) | 新增 |
| val-common | [`src/main/java/com/icbc/val/common/error/LineageErrorCode.java`](../val-common/src/main/java/com/icbc/val/common/error/LineageErrorCode.java) | 新增 |
| val-common | [`src/main/java/com/icbc/val/common/exception/LineageBizException.java`](../val-common/src/main/java/com/icbc/val/common/exception/LineageBizException.java) | 新增 |
| val-common | [`src/main/java/com/icbc/val/common/exception/LineageStorageException.java`](../val-common/src/main/java/com/icbc/val/common/exception/LineageStorageException.java) | 新增 |
| val-common | [`src/main/java/com/icbc/val/common/package-info.java`](../val-common/src/main/java/com/icbc/val/common/package-info.java) | 新增 |
| val-common | [`src/main/java/com/icbc/val/common/util/DigestUtils.java`](../val-common/src/main/java/com/icbc/val/common/util/DigestUtils.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/catalog/CatalogBundle.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/catalog/CatalogBundle.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/catalog/DqcColumn.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/catalog/DqcColumn.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/catalog/DqcMetadataCatalog.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/catalog/DqcMetadataCatalog.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/catalog/DqcTable.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/catalog/DqcTable.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/catalog/NameDictionary.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/catalog/NameDictionary.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/catalog/QualifiedReference.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/catalog/QualifiedReference.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/catalog/TableNameMapper.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/catalog/TableNameMapper.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/DatabaseRevision.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/DatabaseRevision.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/Derivation.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/Derivation.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/enums/BusinessLine.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/enums/BusinessLine.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/enums/SourceKind.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/enums/SourceKind.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/exception/LineageDataValidationException.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/exception/LineageDataValidationException.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/exception/WriterBusyException.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/exception/WriterBusyException.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/graph/BusinessIndex.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/graph/BusinessIndex.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/graph/BusinessLabelResolver.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/graph/BusinessLabelResolver.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/graph/GraphRecord.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/graph/GraphRecord.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/graph/LineageGraph.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/graph/LineageGraph.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/graph/MappedLineageGraph.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/graph/MappedLineageGraph.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/graph/ScopedReference.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/graph/ScopedReference.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/graph/ValueLineageDecider.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/graph/ValueLineageDecider.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/graph/ValueLineageDecision.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/graph/ValueLineageDecision.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/ImportBatch.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/ImportBatch.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/ImportDecision.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/ImportDecision.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/ImportFile.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/ImportFile.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/ImportProgress.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/ImportProgress.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/ImportScope.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/ImportScope.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/LineageDocumentDO.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/LineageDocumentDO.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/LineageDocumentIds.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/LineageDocumentIds.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/LineageIssue.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/LineageIssue.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/LineageSharedRecordDO.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/LineageSharedRecordDO.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/LineageSnapshot.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/LineageSnapshot.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/LineageSource.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/LineageSource.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/LineageStoredDocumentDO.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/LineageStoredDocumentDO.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/LoadedState.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/LoadedState.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/NormalizedDocument.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/NormalizedDocument.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/package-info.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/package-info.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/repository/DqcMetadataRepository.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/repository/DqcMetadataRepository.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/repository/LineageRepository.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/repository/LineageRepository.java) | 新增 |
| val-domain | [`src/main/java/com/icbc/val/domain/model/lineage/WriteLease.java`](../val-domain/src/main/java/com/icbc/val/domain/model/lineage/WriteLease.java) | 新增 |
| val-infrastructure | [`src/main/java/com/icbc/val/infrastructure/config/LineageStorageConfig.java`](../val-infrastructure/src/main/java/com/icbc/val/infrastructure/config/LineageStorageConfig.java) | 新增 |
| val-infrastructure | [`src/main/java/com/icbc/val/infrastructure/lineage/converter/LineageDocumentConverter.java`](../val-infrastructure/src/main/java/com/icbc/val/infrastructure/lineage/converter/LineageDocumentConverter.java) | 新增 |
| val-infrastructure | [`src/main/java/com/icbc/val/infrastructure/lineage/package-info.java`](../val-infrastructure/src/main/java/com/icbc/val/infrastructure/lineage/package-info.java) | 新增 |
| val-infrastructure | [`src/main/java/com/icbc/val/infrastructure/lineage/parser/LineageJsonParser.java`](../val-infrastructure/src/main/java/com/icbc/val/infrastructure/lineage/parser/LineageJsonParser.java) | 新增 |
| val-infrastructure | [`src/main/java/com/icbc/val/infrastructure/lineage/repository/impl/BoundedJdbcBatch.java`](../val-infrastructure/src/main/java/com/icbc/val/infrastructure/lineage/repository/impl/BoundedJdbcBatch.java) | 新增 |
| val-infrastructure | [`src/main/java/com/icbc/val/infrastructure/lineage/repository/impl/CoordinationJdbcScope.java`](../val-infrastructure/src/main/java/com/icbc/val/infrastructure/lineage/repository/impl/CoordinationJdbcScope.java) | 新增 |
| val-infrastructure | [`src/main/java/com/icbc/val/infrastructure/lineage/repository/impl/IncrementalProjectionWriter.java`](../val-infrastructure/src/main/java/com/icbc/val/infrastructure/lineage/repository/impl/IncrementalProjectionWriter.java) | 新增 |
| val-infrastructure | [`src/main/java/com/icbc/val/infrastructure/lineage/repository/impl/JdbcDqcMetadataRepository.java`](../val-infrastructure/src/main/java/com/icbc/val/infrastructure/lineage/repository/impl/JdbcDqcMetadataRepository.java) | 新增 |
| val-infrastructure | [`src/main/java/com/icbc/val/infrastructure/lineage/repository/impl/LineageRepositoryImpl.java`](../val-infrastructure/src/main/java/com/icbc/val/infrastructure/lineage/repository/impl/LineageRepositoryImpl.java) | 新增 |
| val-infrastructure | [`src/main/java/com/icbc/val/infrastructure/lineage/sql/DruidBusinessLabelPlanner.java`](../val-infrastructure/src/main/java/com/icbc/val/infrastructure/lineage/sql/DruidBusinessLabelPlanner.java) | 新增 |
| val-infrastructure | [`src/main/java/com/icbc/val/infrastructure/lineage/sql/DruidValueLineageDecider.java`](../val-infrastructure/src/main/java/com/icbc/val/infrastructure/lineage/sql/DruidValueLineageDecider.java) | 新增 |
| val-infrastructure | [`src/main/java/com/icbc/val/infrastructure/lineage/sql/SqlParseCache.java`](../val-infrastructure/src/main/java/com/icbc/val/infrastructure/lineage/sql/SqlParseCache.java) | 新增 |
| val-infrastructure | [`src/main/java/com/icbc/val/infrastructure/lineage/sql/SqlSyntaxCompatibility.java`](../val-infrastructure/src/main/java/com/icbc/val/infrastructure/lineage/sql/SqlSyntaxCompatibility.java) | 新增 |
| val-infrastructure | [`src/main/java/com/icbc/val/infrastructure/lineage/validator/LineageSchemaValidator.java`](../val-infrastructure/src/main/java/com/icbc/val/infrastructure/lineage/validator/LineageSchemaValidator.java) | 新增 |
| val-infrastructure | [`src/main/java/com/icbc/val/infrastructure/lineage/validator/LineageSemanticValidator.java`](../val-infrastructure/src/main/java/com/icbc/val/infrastructure/lineage/validator/LineageSemanticValidator.java) | 新增 |
| val-start | [`src/main/java/com/icbc/val/start/package-info.java`](../val-start/src/main/java/com/icbc/val/start/package-info.java) | 新增 |
| val-web | [`src/main/java/com/icbc/val/web/advice/LineageSnapshotRevisionAdvice.java`](../val-web/src/main/java/com/icbc/val/web/advice/LineageSnapshotRevisionAdvice.java) | 新增 |
| val-web | [`src/main/java/com/icbc/val/web/controller/lineage/AssetLineageController.java`](../val-web/src/main/java/com/icbc/val/web/controller/lineage/AssetLineageController.java) | 新增 |
| val-web | [`src/main/java/com/icbc/val/web/controller/lineage/LineageCatalogController.java`](../val-web/src/main/java/com/icbc/val/web/controller/lineage/LineageCatalogController.java) | 新增 |
| val-web | [`src/main/java/com/icbc/val/web/controller/lineage/LineageController.java`](../val-web/src/main/java/com/icbc/val/web/controller/lineage/LineageController.java) | 新增 |
| val-web | [`src/main/java/com/icbc/val/web/controller/lineage/package-info.java`](../val-web/src/main/java/com/icbc/val/web/controller/lineage/package-info.java) | 新增 |
| val-web | [`src/main/java/com/icbc/val/web/exception/LineageExceptionHandler.java`](../val-web/src/main/java/com/icbc/val/web/exception/LineageExceptionHandler.java) | 新增 |
| val-web | [`src/main/java/com/icbc/val/web/filter/LineageInlineJsonRequestFilter.java`](../val-web/src/main/java/com/icbc/val/web/filter/LineageInlineJsonRequestFilter.java) | 新增 |
| val-web | [`src/main/java/com/icbc/val/web/filter/LineageSnapshotReadFilter.java`](../val-web/src/main/java/com/icbc/val/web/filter/LineageSnapshotReadFilter.java) | 新增 |
| val-web | [`src/main/java/com/icbc/val/web/response/LineageErrorResponses.java`](../val-web/src/main/java/com/icbc/val/web/response/LineageErrorResponses.java) | 新增 |
| val-web | [`src/main/java/com/icbc/val/web/utils/LineageApiPath.java`](../val-web/src/main/java/com/icbc/val/web/utils/LineageApiPath.java) | 新增 |
| val-infrastructure | [`src/main/resources/schemas/legacy.schema.json`](../val-infrastructure/src/main/resources/schemas/legacy.schema.json) | 新增 |
| val-infrastructure | [`src/main/resources/schemas/lineage.schema.json`](../val-infrastructure/src/main/resources/schemas/lineage.schema.json) | 新增 |

## 验证范围

执行 `mvn -o clean verify`；使用 `tools/check-val-source-integration.py` 只读编译参考工程真实的 Application、GlobalExceptionHandler 和公共类型，并在隔离数据库中验证组件扫描、返回类型、原接口隔离、共享连接池、导入和资产查询。该验证不替代内网 CTP BOM、商业数据库驱动、登录权限和审计库的完整构建联调。最新结果见 [统一执行记录](JAVA_REQUIREMENTS_EXECUTION_PLAN.md) 文首。
