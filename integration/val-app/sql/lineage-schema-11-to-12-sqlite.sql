-- Local Java SQLite schema 11 -> 12; stop all instances and back up first.
-- Replace lineage_ consistently if the database uses a different/empty prefix.
-- Run this whole file on one connection, stop on error and ROLLBACK.
PRAGMA foreign_keys=ON;
BEGIN IMMEDIATE;
CREATE TEMP TABLE lineage_merge_guard (ok INTEGER NOT NULL);
CREATE TEMP TRIGGER lineage_merge_guard_fail BEFORE INSERT ON lineage_merge_guard
WHEN NEW.ok<>1 BEGIN
    SELECT RAISE(ROLLBACK, 'Expected schema 11, unique state and matching published mapping metadata');
END;
INSERT INTO lineage_merge_guard
SELECT CASE WHEN
    (SELECT COUNT(*) FROM lineage_schema_version)=1
    AND (SELECT version FROM lineage_schema_version)=11
    AND (SELECT COUNT(*) FROM lineage_catalog_state)=1
    AND EXISTS (SELECT 1 FROM lineage_catalog_state WHERE id=1 AND version>=0)
    AND (SELECT COUNT(*) FROM lineage_data_state)=1
    AND EXISTS (SELECT 1 FROM lineage_data_state WHERE id=1)
    AND (
        ((SELECT version FROM lineage_catalog_state WHERE id=1)=0
            AND NOT EXISTS (SELECT 1 FROM lineage_fsis_table_mappings)
            AND NOT EXISTS (SELECT 1 FROM lineage_table_mapping_config WHERE id<>1 OR workbook<>'' OR fingerprint<>''))
        OR ((SELECT COUNT(*) FROM lineage_table_mapping_config)=1 AND EXISTS (
            SELECT 1 FROM lineage_catalog_releases r
            JOIN lineage_catalog_state s ON r.version=s.version
            CROSS JOIN lineage_table_mapping_config c
            WHERE s.id=1 AND s.version>0 AND c.id=1
                AND json_extract(r.payload,'$.mapping_workbook')=c.workbook
                AND json_extract(r.payload,'$.mapping_fingerprint')=c.fingerprint))
    )
THEN 1 ELSE 0 END;
ALTER TABLE lineage_data_state ADD COLUMN catalog_version BIGINT NOT NULL DEFAULT 0;
UPDATE lineage_data_state SET catalog_version=(SELECT version FROM lineage_catalog_state WHERE id=1) WHERE id=1;
ALTER TABLE lineage_catalog_releases ADD COLUMN mapping_initialized_at TIMESTAMP;
UPDATE lineage_catalog_releases SET mapping_initialized_at=created_at WHERE version>0;
UPDATE lineage_catalog_releases SET mapping_initialized_at=(SELECT initialized_at FROM lineage_table_mapping_config WHERE id=1)
    WHERE version=(SELECT catalog_version FROM lineage_data_state WHERE id=1) AND version>0;
DROP TABLE lineage_catalog_state;
DROP TABLE lineage_table_mapping_config;
UPDATE lineage_schema_version SET version=12 WHERE version=11;
DROP TRIGGER lineage_merge_guard_fail;
DROP TABLE lineage_merge_guard;
COMMIT;
