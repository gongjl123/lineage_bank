CREATE TABLE IF NOT EXISTS trial_batch (
    id TEXT PRIMARY KEY, submitted INTEGER NOT NULL, actor TEXT NOT NULL,
    status TEXT NOT NULL, total INTEGER NOT NULL, error TEXT, application TEXT, summary TEXT
);
CREATE INDEX IF NOT EXISTS trial_batch_order ON trial_batch(submitted DESC,id);
CREATE TABLE IF NOT EXISTS trial_original (digest TEXT UNIQUE NOT NULL, content BLOB NOT NULL);
CREATE TABLE IF NOT EXISTS trial_file (
    batch TEXT NOT NULL, item INTEGER NOT NULL, name TEXT NOT NULL, size INTEGER NOT NULL,
    digest TEXT NOT NULL, application TEXT, scope TEXT, original_schema TEXT, action TEXT,
    outcome TEXT, doc TEXT, corrected INTEGER, corrected_by TEXT, PRIMARY KEY(batch,item)
);
CREATE INDEX IF NOT EXISTS trial_file_doc ON trial_file(doc);
CREATE TABLE IF NOT EXISTS trial_move (
    job TEXT, source TEXT, name TEXT, digest TEXT, target TEXT, actor TEXT,
    target_application TEXT, target_schema TEXT, PRIMARY KEY(job,source)
);
CREATE TABLE IF NOT EXISTS trial_operator (id INTEGER PRIMARY KEY CHECK(id=1), name TEXT NOT NULL);
DROP TRIGGER IF EXISTS trial_register;
CREATE TRIGGER trial_register AFTER INSERT ON lineage_shared_records
WHEN NEW.kind='jobs' AND json_extract(NEW.payload,'$.operation')='import' AND json_extract(NEW.payload,'$.dry_run')=0
BEGIN
    INSERT INTO trial_batch(id,submitted,actor,status,total)
    VALUES(NEW.id,json_extract(NEW.payload,'$.started_at'),(SELECT name FROM trial_operator WHERE id=1),'processing',json_extract(NEW.payload,'$.total'));
END;
CREATE TRIGGER IF NOT EXISTS trial_archive AFTER INSERT ON lineage_shared_records
WHEN NEW.kind='job-inputs' AND EXISTS(SELECT 1 FROM trial_batch WHERE id=NEW.id)
BEGIN
    INSERT INTO trial_file(batch,item,name,size,digest,application,scope,original_schema,action,doc,outcome)
    SELECT NEW.id,entry.key,entry.value->>'filename',entry.value->>'byte_size',entry.value->>'sha256',
        entry.value->>'application',entry.value->>'line',entry.value->>'schema',entry.value->>'$.decision.action',
        (SELECT id FROM lineage_documents WHERE hash=entry.value->>'sha256' AND (line=entry.value->>'line' OR application=entry.value->>'application')
         AND filename=entry.value->>'filename' ORDER BY id LIMIT 1), NULL
    FROM json_each(NEW.payload,'$.files') entry;
    UPDATE trial_file SET outcome='duplicate' WHERE batch=NEW.id AND doc IS NOT NULL;
    UPDATE trial_batch SET application=(SELECT application FROM trial_file WHERE batch=NEW.id LIMIT 1) WHERE id=NEW.id;
    INSERT OR IGNORE INTO trial_original(digest,content)
    SELECT entry.value->>'sha256',temp.content FROM json_each(NEW.payload,'$.files') entry
    JOIN lineage_upload_contents temp ON temp.storage_key=entry.value->>'storage_key';
    SELECT CASE WHEN EXISTS(SELECT 1 FROM trial_file f LEFT JOIN trial_original o ON o.digest=f.digest
        WHERE f.batch=NEW.id AND o.rowid IS NULL) THEN RAISE(ABORT,'Original file unavailable') END;
END;
CREATE TRIGGER IF NOT EXISTS trial_finish AFTER UPDATE ON lineage_shared_records
WHEN NEW.kind='jobs' AND NEW.payload->>'status' IN ('failed','succeeded') AND EXISTS(SELECT 1 FROM trial_batch WHERE id=NEW.id AND status='processing')
BEGIN
    UPDATE trial_batch SET status=NEW.payload->>'status',error=NEW.payload->>'error',summary=NEW.payload->>'result' WHERE id=NEW.id;
    UPDATE trial_file SET outcome=CASE
        WHEN NEW.payload->>'status'='failed' AND name IN (SELECT value FROM json_each(NEW.payload,'$.failed_files')) THEN 'failed'
        WHEN NEW.payload->>'status'='failed' THEN 'uncommitted'
        WHEN name IN (SELECT value FROM json_each(NEW.payload,'$.result.skipped_empty_files')) THEN 'empty'
        WHEN action='skip' THEN 'skipped'
        WHEN outcome='duplicate' OR NEW.payload->>'$.result.unchanged'=NEW.payload->>'total' THEN 'duplicate'
        WHEN action='update' THEN 'updated' ELSE 'imported' END WHERE batch=NEW.id;
    UPDATE trial_file SET doc=CASE WHEN outcome IN ('failed','uncommitted','skipped','empty') THEN NULL ELSE coalesce(doc,(
        SELECT id FROM lineage_documents WHERE hash=trial_file.digest AND application=trial_file.application
        ORDER BY id LIMIT 1)) END WHERE batch=NEW.id;
    UPDATE trial_file SET original_schema=coalesce(nullif(original_schema,''),(SELECT import_schema FROM lineage_documents WHERE id=doc)) WHERE batch=NEW.id;
END;
DROP TRIGGER IF EXISTS trial_move_start;
CREATE TRIGGER trial_move_start AFTER INSERT ON lineage_shared_records
WHEN NEW.kind='job-inputs' AND json_type(NEW.payload,'$.documents')='array'
BEGIN
    INSERT INTO trial_move(job,source,name,digest,target,actor,target_application,target_schema)
    SELECT NEW.id,d.id,d.filename,d.hash,NEW.payload->>'line',(SELECT name FROM trial_operator WHERE id=1),
        CASE WHEN coalesce(NEW.payload->>'schema','')='' THEN NEW.payload->>'application' END,d.import_schema
    FROM json_each(NEW.payload,'$.documents') item JOIN lineage_documents d ON d.id=item.value->>'dataset_id';
END;
DROP TRIGGER IF EXISTS trial_move_finish;
CREATE TRIGGER trial_move_finish AFTER UPDATE ON lineage_shared_records
WHEN NEW.kind='jobs' AND NEW.payload->>'status' IN ('failed','succeeded') AND NEW.payload->>'operation'='reassign'
BEGIN
    UPDATE trial_file SET doc=destination,corrected_by=actor,corrected=NEW.updated_at
    FROM (SELECT m.source,m.actor,min(d.id) AS destination FROM trial_move m JOIN lineage_documents d
        ON d.hash=m.digest AND d.filename=m.name AND (d.line=m.target OR
            (d.application=m.target_application AND (coalesce(m.target_schema,'')='' OR d.import_schema=m.target_schema)))
        WHERE m.job=NEW.id AND NOT EXISTS(SELECT 1 FROM lineage_documents old WHERE old.id=m.source)
        GROUP BY m.source,m.actor HAVING count(*)=1) moved
    WHERE NEW.payload->>'status'='succeeded' AND trial_file.doc=moved.source;
    DELETE FROM trial_move WHERE job=NEW.id;
END;
