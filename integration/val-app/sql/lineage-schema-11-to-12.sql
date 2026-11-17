-- GaussDB/openGauss: Java lineage schema 11 -> 12 (16 tables -> 14).
-- Stop ALL instances; back up the database and shared upload files first.
-- Replace __LINEAGE_SCHEMA__ and, if necessary, the lineage_ table prefix.
-- Execute as one transaction, stop on any error and ROLLBACK before proceeding.
BEGIN;
SET LOCAL search_path TO "__LINEAGE_SCHEMA__";
LOCK TABLE lineage_schema_version, lineage_data_state, lineage_catalog_state,
           lineage_catalog_releases, lineage_table_mapping_config, lineage_fsis_table_mappings
    IN ACCESS EXCLUSIVE MODE;

DO $$
DECLARE
    current_version BIGINT;
BEGIN
    IF (SELECT COUNT(*) FROM lineage_schema_version) <> 1
       OR (SELECT version FROM lineage_schema_version) <> 11 THEN
        RAISE EXCEPTION 'Expected exactly one Java lineage schema version 11';
    END IF;
    IF (SELECT COUNT(*) FROM lineage_catalog_state) <> 1
       OR NOT EXISTS (SELECT 1 FROM lineage_catalog_state WHERE id=1 AND version>=0)
       OR (SELECT COUNT(*) FROM lineage_data_state) <> 1
       OR NOT EXISTS (SELECT 1 FROM lineage_data_state WHERE id=1) THEN
        RAISE EXCEPTION 'Missing or ambiguous current catalog/data state';
    END IF;
    SELECT version INTO current_version FROM lineage_catalog_state WHERE id=1;
    IF current_version=0 THEN
        IF EXISTS (SELECT 1 FROM lineage_fsis_table_mappings)
           OR EXISTS (SELECT 1 FROM lineage_table_mapping_config WHERE id<>1 OR workbook<>'' OR fingerprint<>'') THEN
            RAISE EXCEPTION 'Unpublished mapping data: initialize its catalog using the schema-11 application first';
        END IF;
    ELSE
        IF (SELECT COUNT(*) FROM lineage_table_mapping_config) <> 1
           OR NOT EXISTS (
               SELECT 1 FROM lineage_catalog_releases r CROSS JOIN lineage_table_mapping_config c
               WHERE r.version=current_version AND c.id=1
                 AND r.payload::jsonb->>'mapping_workbook'=c.workbook
                 AND r.payload::jsonb->>'mapping_fingerprint'=c.fingerprint) THEN
            RAISE EXCEPTION 'Missing current release or mapping metadata differs from its published payload';
        END IF;
    END IF;
END $$;

ALTER TABLE lineage_data_state ADD COLUMN catalog_version BIGINT NOT NULL DEFAULT 0;
UPDATE lineage_data_state SET catalog_version=(SELECT version FROM lineage_catalog_state WHERE id=1) WHERE id=1;
ALTER TABLE lineage_catalog_releases ADD COLUMN mapping_initialized_at TIMESTAMPTZ;
-- Prior per-release initialization times were not stored. Use each release's creation time.
-- Preserve the EXACT current initialization time from the old config table.
UPDATE lineage_catalog_releases SET mapping_initialized_at=created_at WHERE version>0;
UPDATE lineage_catalog_releases SET mapping_initialized_at=(SELECT initialized_at FROM lineage_table_mapping_config WHERE id=1)
    WHERE version=(SELECT catalog_version FROM lineage_data_state WHERE id=1) AND version>0;

-- No CASCADE: external dependencies must be reviewed, not silently deleted.
DROP TABLE lineage_catalog_state;
DROP TABLE lineage_table_mapping_config;
UPDATE lineage_schema_version SET version=12 WHERE version=11;
COMMIT;
SELECT version FROM "__LINEAGE_SCHEMA__".lineage_schema_version;
-- Payloads, fingerprints, document/graph rows, task records and published revisions are unchanged.
-- Rollback requires the matching pre-upgrade database/shared-file backup and schema-11 application.
