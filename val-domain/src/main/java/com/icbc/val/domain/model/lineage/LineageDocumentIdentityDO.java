package com.icbc.val.domain.model.lineage;

/** 已存文档的标识、归属、文件名和内容指纹。 */
public record LineageDocumentIdentityDO(String id, String line, String filename, String hash) {}
