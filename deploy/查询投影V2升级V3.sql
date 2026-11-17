-- Format 3 publishes business summaries, resolutions, proofs and selected evidence links.
-- Execute explicitly after V2 in the intended schema, adjusting lineage_ when required.
BEGIN;
CREATE INDEX lineage_idx_query_business_root ON lineage_query_records(view_name,kind,source,code,severity,target);
CREATE INDEX lineage_idx_query_business_target ON lineage_query_records(view_name,kind,code,target);
DELETE FROM lineage_query_state;
COMMIT;
