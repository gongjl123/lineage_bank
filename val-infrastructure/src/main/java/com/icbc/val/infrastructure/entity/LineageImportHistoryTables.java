package com.icbc.val.infrastructure.entity;

import java.util.function.Function;

public record LineageImportHistoryTables(String batches, String files, String documents, String originals, String moves, String uploads) {
    public LineageImportHistoryTables(Function<String, String> table) {
        this(table.apply("import_batch"), table.apply("import_file"), table.apply("documents"), table.apply("import_original"),
                table.apply("import_move"), table.apply("upload_contents"));
    }
}
