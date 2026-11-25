package com.icbc.val.domain.model.lineage.repository;

import com.icbc.val.domain.model.lineage.DatabaseRevision;
import java.util.function.Consumer;

public interface LineageMappedProjectionSupport {
    void onMappingChange(Consumer<DatabaseRevision> rebuild);
    boolean mappingsChanged(DatabaseRevision expected);
}
