-- Java lineage schema 10 -> 11 (GaussDB/openGauss).
-- Stop ALL application instances and back up the database and shared upload files first.
-- Replace __LINEAGE_SCHEMA__ and, if necessary, every lineage_ table prefix before execution.
-- Execute this entire transaction in one session with stop-on-error enabled.
-- Historical catalog payloads, DQC tables, graph projections and shared tasks are preserved.
BEGIN;
SET LOCAL search_path TO "__LINEAGE_SCHEMA__";
LOCK TABLE lineage_schema_version, lineage_catalog_state, lineage_catalog_releases,
           lineage_name_dictionary, lineage_name_dictionary_config, lineage_import_batches
    IN ACCESS EXCLUSIVE MODE;

DO $$
DECLARE
    version_count INTEGER;
    current_version INTEGER;
    catalog_count INTEGER;
    catalog_version BIGINT;
BEGIN
    SELECT COUNT(*), MIN(version) INTO version_count, current_version FROM lineage_schema_version;
    IF version_count <> 1 OR current_version <> 10 THEN
        RAISE EXCEPTION 'Expected exactly one Java lineage schema version 10; aborting migration';
    END IF;
    SELECT COUNT(*), MIN(version) INTO catalog_count, catalog_version FROM lineage_catalog_state WHERE id = 1;
    IF catalog_count <> 1 OR catalog_version < 0 THEN
        RAISE EXCEPTION 'Current catalog state is missing or invalid; aborting migration';
    END IF;
    IF catalog_version = 0 AND EXISTS (SELECT 1 FROM lineage_name_dictionary) THEN
        RAISE EXCEPTION 'Legacy names have no published snapshot; initialize the catalog with the version-10 application before migration';
    END IF;
    IF catalog_version > 0 AND NOT EXISTS (SELECT 1 FROM lineage_catalog_releases WHERE version = catalog_version) THEN
        RAISE EXCEPTION 'Current catalog release is missing; aborting migration';
    END IF;
END $$;

-- No CASCADE: unexpected external dependencies abort and roll back the transaction.
DROP TABLE lineage_name_dictionary;
DROP TABLE lineage_name_dictionary_config;
DROP TABLE lineage_import_batches;
UPDATE lineage_schema_version SET version = 11 WHERE version = 10;
COMMIT;

SELECT version FROM "__LINEAGE_SCHEMA__".lineage_schema_version;
-- Rollback requires restoring the matching pre-upgrade database backup and previous application.
-- Recreating empty legacy tables is not a data-preserving rollback.
