DO $$
DECLARE
    suffix text;
    old_name text;
    new_name text;
BEGIN
    FOR suffix IN SELECT name FROM (VALUES ('batch'), ('file'), ('original'), ('move'), ('operator')) AS names(name) LOOP
        old_name := 'trial_' || suffix;
        new_name := 'lineage_import_' || suffix;
        IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_schema = current_schema() AND table_name = old_name) THEN
            IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_schema = current_schema() AND table_name = new_name) THEN
                RAISE EXCEPTION 'Import history table name conflict: % and %', old_name, new_name;
            END IF;
            EXECUTE 'ALTER TABLE ' || quote_ident(current_schema()) || '.' || quote_ident(old_name) || ' RENAME TO ' || quote_ident(new_name);
        END IF;
    END LOOP;
END;
$$;
ALTER INDEX IF EXISTS trial_batch_order RENAME TO lineage_import_batch_order;
ALTER INDEX IF EXISTS trial_file_doc RENAME TO lineage_import_file_doc;
DROP TRIGGER IF EXISTS trial_capture ON lineage_shared_records;
DROP FUNCTION IF EXISTS trial_capture_history();
CREATE TABLE IF NOT EXISTS lineage_import_batch (
    id text PRIMARY KEY, submitted bigint NOT NULL, actor text NOT NULL,
    status text NOT NULL, total integer NOT NULL, error text, application text, summary text
);
CREATE INDEX IF NOT EXISTS lineage_import_batch_order ON lineage_import_batch(submitted DESC,id);
CREATE TABLE IF NOT EXISTS lineage_import_original (digest text PRIMARY KEY, content bytea NOT NULL);
CREATE TABLE IF NOT EXISTS lineage_import_file (
    batch text NOT NULL, item integer NOT NULL, name text NOT NULL, size bigint NOT NULL,
    digest text NOT NULL, application text, scope text, original_schema text, action text,
    outcome text, doc text, corrected bigint, corrected_by text, PRIMARY KEY(batch,item)
);
CREATE INDEX IF NOT EXISTS lineage_import_file_doc ON lineage_import_file(doc);
CREATE TABLE IF NOT EXISTS lineage_import_move (
    job text, source text, name text, digest text, target text, actor text,
    target_application text, target_schema text, PRIMARY KEY(job,source)
);
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=current_schema()
        AND table_name='lineage_import_move' AND column_name='target_application') THEN
        ALTER TABLE lineage_import_move ADD COLUMN target_application text;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=current_schema()
        AND table_name='lineage_import_move' AND column_name='target_schema') THEN
        ALTER TABLE lineage_import_move ADD COLUMN target_schema text;
    END IF;
END;
$$;
DROP TRIGGER IF EXISTS lineage_import_capture ON lineage_shared_records;
DROP FUNCTION IF EXISTS lineage_import_capture_history();
DO $$
BEGIN
    EXECUTE 'DROP TABLE IF EXISTS ' || quote_ident(current_schema()) || '.lineage_import_operator';
END;
$$;
