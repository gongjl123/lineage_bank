package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.DatabaseRevision;
/** 内部恢复信号：该操作已有提交记录，直接恢复成功结果，避免重复执行业务写入。 */
final class PublicationAlreadyCommitted extends IllegalStateException {
    private final DatabaseRevision revision;

    PublicationAlreadyCommitted(DatabaseRevision revision) {
        super("Operation was already committed");
        this.revision = revision;
    }

    DatabaseRevision revision() {
        return revision;
    }
}
