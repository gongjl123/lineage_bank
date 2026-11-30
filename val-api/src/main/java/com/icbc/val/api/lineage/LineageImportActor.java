package com.icbc.val.api.lineage;

@FunctionalInterface
public interface LineageImportActor {
    String UNKNOWN = "未记录";

    String current();
}
