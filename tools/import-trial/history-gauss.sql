CREATE TABLE IF NOT EXISTS trial_batch (
    id text PRIMARY KEY, submitted bigint NOT NULL, actor text NOT NULL,
    status text NOT NULL, total integer NOT NULL, error text, application text, summary text
);
CREATE INDEX IF NOT EXISTS trial_batch_order ON trial_batch(submitted DESC,id);
CREATE TABLE IF NOT EXISTS trial_original (digest text PRIMARY KEY, content bytea NOT NULL);
CREATE TABLE IF NOT EXISTS trial_file (
    batch text NOT NULL, item integer NOT NULL, name text NOT NULL, size bigint NOT NULL,
    digest text NOT NULL, application text, scope text, original_schema text, action text,
    outcome text, doc text, corrected bigint, corrected_by text, PRIMARY KEY(batch,item)
);
CREATE INDEX IF NOT EXISTS trial_file_doc ON trial_file(doc);
CREATE TABLE IF NOT EXISTS trial_move (
    job text, source text, name text, digest text, target text, actor text,
    target_application text, target_schema text, PRIMARY KEY(job,source)
);
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=current_schema()
        AND table_name='trial_move' AND column_name='target_application') THEN
        ALTER TABLE trial_move ADD COLUMN target_application text;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=current_schema()
        AND table_name='trial_move' AND column_name='target_schema') THEN
        ALTER TABLE trial_move ADD COLUMN target_schema text;
    END IF;
END;
$$;
CREATE TABLE IF NOT EXISTS trial_operator (id integer PRIMARY KEY CHECK(id=1), name text NOT NULL);
CREATE OR REPLACE FUNCTION trial_capture_history() RETURNS trigger LANGUAGE plpgsql
SET search_path FROM CURRENT AS $$
DECLARE
    data json;
    report json;
BEGIN
    IF NEW.kind NOT IN ('jobs','job-inputs') THEN RETURN NEW; END IF;
    IF TG_OP='UPDATE' AND (NEW.kind<>'jobs' OR NEW.active<>0) THEN RETURN NEW; END IF;
    data := NEW.payload::json;
    IF TG_OP='INSERT' AND NEW.kind='jobs' AND data->>'operation'='import' AND NOT (data->>'dry_run')::boolean THEN
        INSERT INTO trial_batch(id,submitted,actor,status,total)
        SELECT NEW.id,(data->>'started_at')::bigint,name,'processing',(data->>'total')::integer FROM trial_operator WHERE id=1;
    ELSIF TG_OP='INSERT' AND NEW.kind='job-inputs' AND EXISTS (SELECT 1 FROM trial_batch WHERE id=NEW.id) THEN
        INSERT INTO trial_file(batch,item,name,size,digest,application,scope,original_schema,action,doc)
        SELECT NEW.id,idx,entry->>'filename',(entry->>'byte_size')::bigint,entry->>'sha256',entry->>'application',
            entry->>'line',entry->>'schema',entry->'decision'->>'action',
            (SELECT d.id FROM lineage_documents d WHERE d.hash=entry->>'sha256' AND d.filename=entry->>'filename'
                AND (d.line=entry->>'line' OR d.application=entry->>'application') ORDER BY d.id LIMIT 1)
        FROM (SELECT (row_number() OVER ()-1)::integer AS idx, value AS entry FROM json_array_elements(data->'files')) entries;
        UPDATE trial_file SET outcome='duplicate' WHERE batch=NEW.id AND doc IS NOT NULL;
        UPDATE trial_batch SET application=(SELECT application FROM trial_file WHERE batch=NEW.id ORDER BY item LIMIT 1) WHERE id=NEW.id;
        INSERT INTO trial_original(digest,content)
        SELECT pending.digest,u.content FROM (SELECT entry->>'sha256' AS digest,min(entry->>'storage_key') AS storage_key
            FROM json_array_elements(data->'files') AS entry GROUP BY entry->>'sha256') pending
        JOIN lineage_upload_contents u ON u.storage_key=pending.storage_key
        WHERE NOT EXISTS (SELECT 1 FROM trial_original o WHERE o.digest=pending.digest);
        IF EXISTS (SELECT 1 FROM trial_file f LEFT JOIN trial_original o ON o.digest=f.digest WHERE f.batch=NEW.id AND o.digest IS NULL)
        THEN RAISE EXCEPTION 'Import original unavailable'; END IF;
    ELSIF TG_OP='INSERT' AND NEW.kind='job-inputs' AND json_typeof(data->'documents')='array' THEN
        INSERT INTO trial_move(job,source,name,digest,target,actor,target_application,target_schema)
        SELECT NEW.id,d.id,d.filename,d.hash,data->>'line',(SELECT name FROM trial_operator WHERE id=1),
            CASE WHEN coalesce(data->>'schema','')='' THEN data->>'application' END,d.import_schema
        FROM json_array_elements(data->'documents') item JOIN lineage_documents d ON d.id=item->>'dataset_id';
    ELSIF TG_OP='UPDATE' AND data->>'status' IN ('failed','succeeded') AND data->>'operation'='import' THEN
        UPDATE trial_batch SET status=data->>'status',error=data->>'error',summary=(data->'result')::text
        WHERE id=NEW.id AND status='processing';
        IF NOT FOUND THEN RETURN NEW; END IF;
        report := data->'result';
        UPDATE trial_file f SET outcome=CASE
            WHEN data->>'status'='failed' AND f.name IN (SELECT json_array_elements_text(data->'failed_files')) THEN 'failed'
            WHEN data->>'status'='failed' THEN 'uncommitted'
            WHEN f.name IN (SELECT json_array_elements_text(report->'skipped_empty_files')) THEN 'empty'
            WHEN f.action='skip' THEN 'skipped'
            WHEN f.outcome='duplicate' OR report->>'unchanged'=data->>'total' THEN 'duplicate'
            WHEN f.action='update' THEN 'updated' ELSE 'imported' END WHERE f.batch=NEW.id;
        UPDATE trial_file f SET doc=CASE WHEN outcome IN ('failed','uncommitted','skipped','empty') THEN NULL ELSE coalesce(doc,(
            SELECT d.id FROM lineage_documents d WHERE d.hash=f.digest AND d.application=f.application
                ORDER BY CASE WHEN d.filename=f.name THEN 0 ELSE 1 END,d.id LIMIT 1)) END WHERE f.batch=NEW.id;
        UPDATE trial_file f SET original_schema=coalesce(nullif(f.original_schema,''),d.import_schema)
        FROM lineage_documents d WHERE f.batch=NEW.id AND f.doc=d.id;
    ELSIF TG_OP='UPDATE' AND data->>'status' IN ('failed','succeeded') AND data->>'operation'='reassign' THEN
        IF data->>'status'='succeeded' THEN
            UPDATE trial_file f SET doc=moved.destination,corrected_by=moved.actor,corrected=NEW.updated_at
            FROM (SELECT m.source,m.actor,min(d.id) AS destination FROM trial_move m JOIN lineage_documents d
                ON d.hash=m.digest AND d.filename=m.name AND (d.line=m.target OR
                    (d.application=m.target_application AND (coalesce(m.target_schema,'')='' OR d.import_schema=m.target_schema)))
                WHERE m.job=NEW.id AND NOT EXISTS(SELECT 1 FROM lineage_documents old_doc WHERE old_doc.id=m.source)
                GROUP BY m.source,m.actor HAVING count(*)=1) moved
            WHERE f.doc=moved.source;
        END IF;
        DELETE FROM trial_move WHERE job=NEW.id;
    END IF;
    RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS trial_capture ON lineage_shared_records;
CREATE TRIGGER trial_capture AFTER INSERT OR UPDATE ON lineage_shared_records
FOR EACH ROW EXECUTE PROCEDURE trial_capture_history();
