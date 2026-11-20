-- Local Java SQLite schema 10 -> 11; never use this file against GaussDB.
-- Stop all instances and back up the database/shared upload files before execution.
-- This template uses lineage_. Replace every occurrence if your local database has another prefix.
-- Execute the whole file; assertion failures roll back all changes.
PRAGMA foreign_keys = ON;
BEGIN IMMEDIATE;
CREATE TEMP TABLE lineage_cleanup_guard (ok INTEGER NOT NULL);
CREATE TEMP TRIGGER lineage_cleanup_guard_fail BEFORE INSERT ON lineage_cleanup_guard
WHEN NEW.ok <> 1 BEGIN
    SELECT RAISE(ROLLBACK, 'Expected schema 10 and a complete published catalog; no database changes were applied');
END;
INSERT INTO lineage_cleanup_guard
SELECT CASE WHEN
    (SELECT COUNT(*) FROM lineage_schema_version) = 1
    AND (SELECT version FROM lineage_schema_version) = 10
    AND (SELECT COUNT(*) FROM lineage_catalog_state WHERE id = 1 AND version >= 0) = 1
    AND (
        ((SELECT version FROM lineage_catalog_state WHERE id = 1) = 0
            AND NOT EXISTS (SELECT 1 FROM lineage_name_dictionary))
        OR EXISTS (
            SELECT 1 FROM lineage_catalog_releases r JOIN lineage_catalog_state s ON r.version = s.version
            WHERE s.id = 1 AND s.version > 0)
    )
THEN 1 ELSE 0 END;
DROP TABLE lineage_name_dictionary;
DROP TABLE lineage_name_dictionary_config;
DROP TABLE lineage_import_batches;
UPDATE lineage_schema_version SET version = 11 WHERE version = 10;
DROP TRIGGER lineage_cleanup_guard_fail;
DROP TABLE lineage_cleanup_guard;
COMMIT;
