-- P20: controlled upgrade of an existing Java lineage schema from 9 to 10.
-- Stop ALL lineage writers, finish/cancel old jobs and back up the database first.
-- Replace every __LINEAGE_SCHEMA__ with the reviewed physical schema name.
-- This template assumes the lineage_ table prefix. It never changes DQC tables.
-- Execute the whole file in one session with stop-on-error enabled.
BEGIN;
SET LOCAL search_path TO "__LINEAGE_SCHEMA__";
LOCK TABLE lineage_schema_version, lineage_documents IN ACCESS EXCLUSIVE MODE;

DO $$
DECLARE
    version_count INTEGER;
    current_version INTEGER;
BEGIN
    SELECT COUNT(*), MIN(version) INTO version_count, current_version
      FROM lineage_schema_version;
    IF version_count <> 1 OR current_version <> 9 THEN
        RAISE EXCEPTION 'Expected exactly one Java lineage schema version 9; aborting migration';
    END IF;
END $$;

ALTER TABLE lineage_documents ADD COLUMN application TEXT;
ALTER TABLE lineage_documents ADD COLUMN import_schema TEXT;
ALTER TABLE lineage_documents ADD COLUMN identity_version INTEGER NOT NULL DEFAULT 1;
UPDATE lineage_schema_version SET version = 10 WHERE version = 9;
COMMIT;

-- Historical IDs, payloads, lake mappings and catalog releases are unchanged.
SELECT version FROM "__LINEAGE_SCHEMA__".lineage_schema_version;
SELECT COUNT(*) AS documents,
       SUM(CASE WHEN identity_version = 1 AND application IS NULL THEN 1 ELSE 0 END) AS legacy_documents
  FROM "__LINEAGE_SCHEMA__".lineage_documents;
