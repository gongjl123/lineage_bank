package com.icbc.val.api.lineage;

import com.icbc.val.api.lineage.param.*;
import com.icbc.val.api.lineage.dto.LineageAssociatedTablesDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessBranchesDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessEvidenceDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessGraphDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessTagsDTO;
import com.icbc.val.api.lineage.dto.LineageDefinitionsPageDTO;
import com.icbc.val.api.lineage.dto.LineageEvidencePageDTO;
import com.icbc.val.api.lineage.dto.LineageGraphDTO;
import com.icbc.val.api.lineage.dto.LineageImpactDTO;
import com.icbc.val.api.lineage.dto.LineageIssueDTO;
import com.icbc.val.api.lineage.dto.LineageLinesDTO;
import com.icbc.val.api.lineage.dto.LineageMappingStatusDTO;
import com.icbc.val.api.lineage.dto.LineageNodeDTO;
import com.icbc.val.common.PlainPage;
import com.icbc.val.api.lineage.dto.LineageStatsDTO;
import com.icbc.val.api.lineage.dto.LineageTableMappingsDTO;
import com.icbc.val.api.lineage.dto.LineageTablePathDTO;


/** 血缘只读查询契约；图选择、业务筛选与查询预算由应用服务协调。 */
public interface LineageQueryService {
    /** 按原始或映射视图返回业务条线统计。 */
    LineageLinesDTO lines(String view);
    /** 返回当前请求所用发布版本的总体统计。 */
    LineageStatsDTO stats(String view);
    LineageTableMappingsDTO tableMappings(LineageMappingQueryParam param);
    LineageMappingStatusDTO mappingStatus(LineageMappingQueryParam param);
    LineageBusinessTagsDTO businessTags(LineageTagQueryParam param);
    /** 供内部图查询组合调用；HTTP 请求使用接收 Param 的入口统一处理参数。 */
    LineageBusinessTagsDTO businessTags(String q, int offset, int limit, String id, String view);
    LineageBusinessGraphDTO businessUpstream(String id, String tag,
            int depth,
            int maxNodes,
            boolean includeConstants,
            int maxEdges,
            String view,
            String scopeMode);
    LineageBusinessGraphDTO businessLineage(String id, String tag,
            String direction,
            int depth,
            int maxNodes,
            boolean includeConstants,
            int maxEdges,
            String view,
            String scopeMode);
    LineageBusinessBranchesDTO businessBranches(LineageBranchQueryParam param);
    LineageBusinessEvidenceDTO businessEvidence(LineageBusinessEvidenceQueryParam param);
    /** 先按视图和条件筛选再分页；param 将内网页码转换为内部偏移。 */
    PlainPage<LineageNodeDTO> nodes(LineageNodeQueryParam param);
    LineageNodeDTO node(String id,
            String view);
    /**
     * 以 id 为根按方向和层数展开图；节点与连线上限共同限制本次返回规模。
     * 结果可能被截断，应结合返回的截断原因判断，不能把局部图当作完整血缘。
     */
    LineageGraphDTO graph(String id,
            String direction,
            int depth,
            int maxNodes,
            boolean includeConstants,
            int maxEdges,
            String businessTag,
            String view);
    /** 沿下游查询影响范围，并按层数及节点预算限制本次遍历。 */
    LineageImpactDTO impact(String id,
            int depth,
            int maxNodes,
            String view);
    LineageAssociatedTablesDTO associatedTables(String id,
            int maxNodes,
            String view);
    /** 在当前视图中查询两个节点之间的表级路径，可附带业务标签约束。 */
    LineageTablePathDTO tablePath(String id, String target,
            String direction,
            int maxNodes,
            String businessTag,
            String view);
    /** 分页返回来源关系对应的加工依据，避免一次展开全部 SQL 详情。 */
    LineageEvidencePageDTO evidence(LineageEvidenceQueryParam param);
    LineageDefinitionsPageDTO definitions(LineageDefinitionQueryParam param);
    PlainPage<LineageIssueDTO> issues(LineageIssueQueryParam param);
}
