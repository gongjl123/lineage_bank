-- Extend the optional format-1 projection after 映射查询投影V1.sql.
-- Execute explicitly in the intended schema and replace lineage_ if configured differently.
-- All rows are rebuildable. Base schema_version and original documents are unchanged.
BEGIN;
CREATE TABLE lineage_query_records (
    id TEXT PRIMARY KEY, view_name TEXT NOT NULL, kind TEXT NOT NULL, ordinal BIGINT NOT NULL,
    source TEXT, target TEXT, source_parent TEXT, target_parent TEXT,
    code TEXT, severity TEXT, search_text TEXT, detail TEXT NOT NULL
);
CREATE INDEX lineage_idx_query_records_kind_order ON lineage_query_records(view_name,kind,ordinal);
CREATE INDEX lineage_idx_query_records_source ON lineage_query_records(view_name,kind,source);
CREATE INDEX lineage_idx_query_records_target ON lineage_query_records(view_name,kind,target);
CREATE INDEX lineage_idx_query_records_source_parent ON lineage_query_records(view_name,kind,source_parent);
CREATE INDEX lineage_idx_query_records_target_parent ON lineage_query_records(view_name,kind,target_parent);
CREATE INDEX lineage_idx_query_records_issue ON lineage_query_records(view_name,kind,code,ordinal);
-- Invalidate the previous marker until all format-2 records have been published atomically.
DELETE FROM lineage_query_state;
COMMIT;
