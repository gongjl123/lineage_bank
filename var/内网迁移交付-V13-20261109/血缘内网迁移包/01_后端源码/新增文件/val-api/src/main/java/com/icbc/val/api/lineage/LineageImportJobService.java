package com.icbc.val.api.lineage;

import com.icbc.val.api.lineage.dto.LineageJobStatusDTO;

import com.icbc.val.api.lineage.param.LineageDocumentSelectionParam;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.ImportFile;
import java.util.List;
import java.util.function.Consumer;

/** 持久导入任务、上传会话提交及任务查询的服务契约。 */
public interface LineageImportJobService extends AutoCloseable {
    /** 持久化输入并登记任务，返回任务 ID；执行结果通过 get 查询。 */
    String submit(List<ImportFile> input, boolean dryRun);
    /** 任务终结后通知调用方；资源清理失败不能改变已提交的业务结果。 */
    String submit(List<ImportFile> input, boolean dryRun, Consumer<String> onFinish);
    /** 以预先分配的任务 ID 登记，供上传会话关联并恢复提交结果。 */
    String submitWithId(String id, List<ImportFile> input, boolean dryRun, Consumer<String> onFinish);
    /** 预览令牌校验通过后，异步执行选中文档的业务条线更正。 */
    String submitReassignment(List<LineageDocumentSelectionParam> documents, BusinessLine line, String previewToken);
    /** 异步执行应用/schema 归属更正，目标目录版本由 scope 携带。 */
    String submitScopedReassignment(List<LineageDocumentSelectionParam> documents, com.icbc.val.domain.model.lineage.ImportScope scope, String previewToken);
    /** 返回持久化任务的阶段、进度和结果，可跨请求或实例查询。 */
    LineageJobStatusDTO get(String id);
    /** 扫描可继续的任务并尝试认领；有效工作租约内不抢占其他实例。 */
    void recoverPending();
    @Override void close();
}
