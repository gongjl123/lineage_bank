package com.icbc.val.api.lineage;

import com.icbc.val.api.lineage.dto.LineageJobSubmissionDTO;
import com.icbc.val.api.lineage.dto.LineageUploadCancellationDTO;
import com.icbc.val.api.lineage.dto.LineageUploadLimitsDTO;
import com.icbc.val.api.lineage.dto.LineageUploadReceiptDTO;
import com.icbc.val.api.lineage.dto.LineageUploadSessionDTO;

import com.icbc.val.api.lineage.param.LineageUploadFileParam;
import com.icbc.val.api.lineage.param.LineageUploadPart;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import java.io.InputStream;
import java.util.List;

/** 页面上传会话、逐文件传输和提交服务。 */
public interface LineageUploadService extends AutoCloseable {
    /** 返回单文件、批次、并发会话和暂存容量等限制，供前端提前检查。 */
    LineageUploadLimitsDTO limits();
    /** 根据文件声明创建暂存会话，此时尚未接收文件内容。 */
    LineageUploadSessionDTO create(List<LineageUploadFileParam> declarations, BusinessLine line);
    /** 创建绑定应用、schema 和目录版本的上传会话。 */
    LineageUploadSessionDTO createScoped(List<LineageUploadFileParam> declarations, com.icbc.val.domain.model.lineage.ImportScope scope);
    /** 查询持久化会话状态，供断线恢复和逐文件重传前核对。 */
    LineageUploadSessionDTO get(String id);
    /**
     * 按文件清单中的下标流式接收正文，并核对声明长度和摘要。
     * 上传完成只表示暂存成功，仍需提交任务才能写入血缘业务数据。
     */
    LineageUploadReceiptDTO upload(String id, int index, InputStream input, long declaredLength);
    /** 按组暂存文件并保存进度，失败时保留本组已经暂存成功的文件。 */
    void uploadBatch(String id, List<LineageUploadPart> parts);
    /** 将已上传会话提交为异步预校验或正式导入任务。 */
    LineageJobSubmissionDTO submit(String id, boolean dryRun, LineageImportJobService jobs);
    /** 携带同名文件处理选择提交；选择需与预览文件的内容摘要一致。 */
    LineageJobSubmissionDTO submit(String id, boolean dryRun, LineageImportJobService jobs,
            java.util.List<com.icbc.val.api.lineage.param.LineageImportDecisionParam> decisions);
    /** 取消尚可取消的会话；已经执行的业务任务仍按其持久状态处理。 */
    LineageUploadCancellationDTO cancel(String id);
    /** 定时清理过期暂存数据，状态更新需要容忍其他实例并发推进会话。 */
    void scheduledCleanup();
    @Override void close();
}
