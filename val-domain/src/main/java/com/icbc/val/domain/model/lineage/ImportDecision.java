package com.icbc.val.domain.model.lineage;

/**
 * 用户对单个文件的处理选择；绑定预览时的输入摘要，更新时还绑定已有内容摘要。
 *
 * @param action review 等待确认，add 新增独立来源，update 更新已有文档，skip 跳过本次输入
 * @param targetId 更新时选中的已有文档 ID
 * @param expectedHash 预览时已有文档的摘要，防止覆盖期间已变化的内容
 * @param incomingHash 本次输入摘要，防止确认选择被套用到另一份文件
 */
public record ImportDecision(String action, String targetId, String expectedHash, String incomingHash) {
    public ImportDecision {
        action = action == null || action.isBlank() ? "review" : action;
        if (!java.util.Set.of("review", "add", "update", "skip").contains(action)) {
            throw new IllegalArgumentException("同名文件处理方式无效。");
        }
    }
}
