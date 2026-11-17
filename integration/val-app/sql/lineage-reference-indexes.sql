-- Handoff reference only. Replace __LINEAGE_SCHEMA__ with the verified host schema.
-- The application creates these indexes during explicit schema initialization as well.
-- Existing Java tables must already exist. No Python tables are referenced.
CREATE INDEX IF NOT EXISTS "lineage_idx_entities_parent_id"
    ON "__LINEAGE_SCHEMA__"."lineage_entities" ("parent_id");
CREATE INDEX IF NOT EXISTS "lineage_idx_documents_original_key"
    ON "__LINEAGE_SCHEMA__"."lineage_documents" ("original_key");
CREATE INDEX IF NOT EXISTS "lineage_idx_documents_normalized_key"
    ON "__LINEAGE_SCHEMA__"."lineage_documents" ("normalized_key");
CREATE INDEX IF NOT EXISTS "lineage_idx_derivations_target"
    ON "__LINEAGE_SCHEMA__"."lineage_derivations" ("target");
CREATE INDEX IF NOT EXISTS "lineage_idx_relations_document_id"
    ON "__LINEAGE_SCHEMA__"."lineage_relations" ("document_id");
CREATE INDEX IF NOT EXISTS "lineage_idx_relations_source"
    ON "__LINEAGE_SCHEMA__"."lineage_relations" ("source");
CREATE INDEX IF NOT EXISTS "lineage_idx_relations_target"
    ON "__LINEAGE_SCHEMA__"."lineage_relations" ("target");
