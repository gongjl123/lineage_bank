-- Read-only inventory; valid both before and after the version 9 -> 10 upgrade.
-- Replace __LINEAGE_SCHEMA__; adjust lineage_ only if the deployment uses another prefix.
-- Archive the results with the reviewed application/schema binding manifest.
SELECT version FROM "__LINEAGE_SCHEMA__".lineage_schema_version;
SELECT id, line, filename, hash, original_key, normalized_key
  FROM "__LINEAGE_SCHEMA__".lineage_documents ORDER BY line, id;
SELECT source_table, target_table, source_sheets
  FROM "__LINEAGE_SCHEMA__".lineage_fsis_table_mappings ORDER BY source_table;
SELECT version, summary, note, created_at
  FROM "__LINEAGE_SCHEMA__".lineage_catalog_releases ORDER BY version;
SELECT kind, id, version, active, updated_at, expires_at
  FROM "__LINEAGE_SCHEMA__".lineage_shared_records
 WHERE active = 1 ORDER BY kind, id;
SELECT owner, fence, lease_until
  FROM "__LINEAGE_SCHEMA__".lineage_write_coordination;

-- Use API reassignment preview/publish to bind documents after catalog publication.
-- Use catalog patch preview/publish to bind lake-rule source/target applications.
-- Do not UPDATE document IDs, line or normalized payloads directly with SQL.
