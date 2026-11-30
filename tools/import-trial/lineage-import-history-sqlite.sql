DROP INDEX IF EXISTS trial_batch_order;
DROP INDEX IF EXISTS trial_file_doc;
CREATE TABLE IF NOT EXISTS lineage_import_batch (
    id TEXT PRIMARY KEY, submitted INTEGER NOT NULL, actor TEXT NOT NULL,
    status TEXT NOT NULL, total INTEGER NOT NULL, error TEXT, application TEXT, summary TEXT
);
CREATE INDEX IF NOT EXISTS lineage_import_batch_order ON lineage_import_batch(submitted DESC,id);
CREATE TABLE IF NOT EXISTS lineage_import_original (digest TEXT UNIQUE NOT NULL, content BLOB NOT NULL);
CREATE TABLE IF NOT EXISTS lineage_import_file (
    batch TEXT NOT NULL, item INTEGER NOT NULL, name TEXT NOT NULL, size INTEGER NOT NULL,
    digest TEXT NOT NULL, application TEXT, scope TEXT, original_schema TEXT, action TEXT,
    outcome TEXT, doc TEXT, corrected INTEGER, corrected_by TEXT, PRIMARY KEY(batch,item)
);
CREATE INDEX IF NOT EXISTS lineage_import_file_doc ON lineage_import_file(doc);
CREATE TABLE IF NOT EXISTS lineage_import_move (
    job TEXT, source TEXT, name TEXT, digest TEXT, target TEXT, actor TEXT,
    target_application TEXT, target_schema TEXT, PRIMARY KEY(job,source)
);
DROP TRIGGER IF EXISTS lineage_import_register;
DROP TRIGGER IF EXISTS lineage_import_archive;
DROP TRIGGER IF EXISTS lineage_import_finish;
DROP TRIGGER IF EXISTS lineage_import_move_start;
DROP TRIGGER IF EXISTS lineage_import_move_finish;
DROP TABLE IF EXISTS main.lineage_import_operator;
