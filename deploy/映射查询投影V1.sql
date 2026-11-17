-- Optional derived query projection, format 1, for the existing schema 12 store.
-- Current code requires format 2: apply 查询投影V1升级V2.sql next, then rebuild the projection.
-- Execute explicitly against an isolated/stopped target before enabling mapped reads/writes.
-- Select the intended schema/search_path and replace the lineage_ prefix if configured differently.
-- These tables contain rebuildable results only. They do not modify original documents or schema_version.
BEGIN;
CREATE TABLE lineage_query_nodes (
    id TEXT PRIMARY KEY, type TEXT NOT NULL, parent_id TEXT,
    sort_key TEXT NOT NULL, search_terms TEXT NOT NULL, detail TEXT NOT NULL
);
CREATE TABLE lineage_query_aliases (id TEXT PRIMARY KEY, canonical TEXT NOT NULL);
CREATE TABLE lineage_query_edges (
    id TEXT PRIMARY KEY, level TEXT NOT NULL, source TEXT NOT NULL, target TEXT NOT NULL,
    value_edge INTEGER NOT NULL, detail TEXT NOT NULL
);
CREATE TABLE lineage_query_state (
    id INTEGER PRIMARY KEY, format_version INTEGER NOT NULL, epoch TEXT NOT NULL,
    revision BIGINT NOT NULL, document_revision BIGINT NOT NULL,
    catalog_version BIGINT NOT NULL, publication_id TEXT NOT NULL
);
CREATE INDEX lineage_idx_query_nodes_parent ON lineage_query_nodes(parent_id);
CREATE INDEX lineage_idx_query_nodes_type_sort ON lineage_query_nodes(type,sort_key,id);
CREATE INDEX lineage_idx_query_nodes_sort ON lineage_query_nodes(sort_key,id);
CREATE INDEX lineage_idx_query_edges_source ON lineage_query_edges(level,source);
CREATE INDEX lineage_idx_query_edges_target ON lineage_query_edges(level,target);
-- Also serve related-field existence checks without a leading level predicate.
CREATE INDEX lineage_idx_query_edges_source_node ON lineage_query_edges(source);
CREATE INDEX lineage_idx_query_edges_target_node ON lineage_query_edges(target);
COMMIT;
