import argparse
import sqlite3
from contextlib import closing
from io import BytesIO
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
from unittest.mock import Mock
from uuid import uuid4

from trial_server import HERE, Handler, initialize_history


BATCH = 'a' * 32
HISTORY_TABLES = {'lineage_import_' + suffix for suffix in ('batch', 'file', 'original', 'move')}


def seed(db, marker, legacy):
    db.execute('CREATE TABLE lineage_shared_records(kind text,id text,payload text,active integer,updated_at bigint)')
    db.execute('CREATE TABLE lineage_documents(id text,filename text,hash text,line text,application text,import_schema text)')
    db.execute('CREATE TABLE lineage_upload_contents(storage_key text,content bytea)')
    if not legacy:
        return
    db.execute('''CREATE TABLE trial_batch(id text PRIMARY KEY,submitted bigint,actor text,status text,
                  total integer,error text,application text,summary text)''')
    db.execute('''CREATE TABLE trial_file(batch text,item integer,name text,size bigint,digest text,application text,
                  scope text,original_schema text,action text,outcome text,doc text,corrected bigint,corrected_by text,
                  PRIMARY KEY(batch,item))''')
    db.execute('CREATE TABLE trial_original(digest text PRIMARY KEY, content bytea NOT NULL)')
    db.execute('CREATE TABLE trial_operator(id integer PRIMARY KEY,name text NOT NULL)')
    db.execute('''CREATE TABLE trial_move(job text,source text,name text,digest text,target text,actor text,
                  PRIMARY KEY(job,source))''')
    db.execute('CREATE INDEX trial_batch_order ON trial_batch(submitted DESC,id)')
    db.execute('CREATE INDEX trial_file_doc ON trial_file(doc)')
    db.execute(f"INSERT INTO trial_batch(id,submitted,actor,total,status) VALUES({marker},42,'original-user',1,'succeeded')", (BATCH,))
    db.execute(f"INSERT INTO trial_file(batch,item,name,size,digest) VALUES({marker},0,'old.json',3,'hash')", (BATCH,))
    db.execute("UPDATE trial_file SET corrected_by='original-corrector',corrected=51")
    db.execute(f"INSERT INTO trial_original VALUES('hash',{marker})", (b'\x00A\xff',))
    db.execute("INSERT INTO trial_move(job,source) VALUES('ongoing','doc')")
    db.execute("INSERT INTO trial_operator VALUES(1,'test-user')")


def rename_all(db):
    for suffix in ('batch', 'file', 'original', 'move', 'operator'):
        db.execute(f'ALTER TABLE trial_{suffix} RENAME TO lineage_import_{suffix}')


def check_results(db, legacy):
    if legacy:
        batch = db.execute('SELECT id,submitted,actor FROM lineage_import_batch').fetchall()
        assert batch == [(BATCH, 42, 'original-user')], batch
        record = db.execute('''SELECT f.name,o.content FROM lineage_import_file f
                            JOIN lineage_import_original o ON o.digest=f.digest''').fetchone()
        assert (record[0], bytes(record[1])) == ('old.json', b'\x00A\xff')
        assert db.execute('SELECT corrected_by,corrected FROM lineage_import_file').fetchall() == [('original-corrector', 51)]
        assert db.execute('SELECT source,target_application,target_schema FROM lineage_import_move').fetchall() == [('doc', None, None)]
    db.execute('''INSERT INTO lineage_shared_records VALUES('jobs','new',
               '{"operation":"import","actor":"authenticated-user","dry_run":false,"started_at":43,"total":1}',1,43)''')
    assert not db.execute("SELECT actor,status FROM lineage_import_batch WHERE id='new'").fetchall()


def check_history_reads(db, read):
    content = BytesIO()

    def download(batch, action, entries, copy_original):
        assert (batch, action, len(entries)) == (BATCH, 'file/0', 1)
        copy_original(entries[0], content)

    handler = SimpleNamespace(command='GET', ok=Mock(), send_originals=download)
    read(handler, db, '', {})
    batches = handler.ok.call_args.args[0]
    assert batches['total'] == 1 and batches['rows'][0]['id'] == BATCH
    read(handler, db, '/' + BATCH + '/files', {})
    detail = handler.ok.call_args.args[0]
    assert detail['total'] == 1 and detail['rows'][0]['name'] == 'old.json'
    read(handler, db, '/' + BATCH + '/file/0', {})
    assert content.getvalue() == b'\x00A\xff'


def sqlite_checks(directory):
    for mode in ('new', 'legacy', 'renamed', 'conflict'):
        database = directory / (mode + '.sqlite3')
        with closing(sqlite3.connect(database)) as db:
            seed(db, '?', mode != 'new')
            if mode == 'renamed':
                rename_all(db)
            if mode != 'new':
                db.execute('CREATE TRIGGER trial_register AFTER INSERT ON lineage_shared_records BEGIN SELECT 1; END')
            if mode == 'conflict':
                db.execute('CREATE TABLE lineage_import_operator(untouched text)')
            db.commit()
        if mode == 'conflict':
            try:
                initialize_history(database)
            except ValueError as error:
                assert 'trial_operator and lineage_import_operator' in str(error)
            else:
                raise AssertionError('Conflicting history tables must not be merged')
            with closing(sqlite3.connect(database)) as db:
                assert db.execute('SELECT id FROM trial_batch').fetchall() == [(BATCH,)]
                assert db.execute("SELECT name FROM sqlite_master WHERE name IN ('trial_register','lineage_import_batch')").fetchall() == [('trial_register',)]
            continue
        initialize_history(database)
        initialize_history(database)
        with closing(sqlite3.connect(database)) as db:
            assert not db.execute("SELECT name FROM sqlite_master WHERE name GLOB 'trial_*'").fetchall()
            tables = db.execute("SELECT name FROM sqlite_master WHERE type='table' AND name GLOB 'lineage_import_*'")
            assert {name for name, in tables} == HISTORY_TABLES
            check_results(db, mode != 'new')
            if mode != 'new':
                db.row_factory = sqlite3.Row
                check_history_reads(db, Handler.history)
    print('PASS SQLite: four tables after fresh, legacy and renamed installs; historical actors, originals, restart and conflict rollback')


def gauss_checks():
    import psycopg
    from psycopg import sql
    from gauss_history import GaussHandler
    from launch_gauss import connection_settings

    script = (HERE.parent.parent / 'deploy/lineage-import-history-gauss.sql').read_text(encoding='utf-8')
    with psycopg.connect(**connection_settings()) as db:
        for mode in ('new', 'legacy', 'renamed', 'conflict'):
            with db.transaction(force_rollback=True):
                schema = sql.Identifier('lineage_import_test_' + uuid4().hex)
                db.execute(sql.SQL('CREATE SCHEMA {}').format(schema))
                db.execute(sql.SQL('SET LOCAL search_path TO {},pg_catalog').format(schema))
                seed(db, '%s', mode != 'new')
                if mode == 'renamed':
                    rename_all(db)
                if mode != 'new':
                    db.execute('''CREATE FUNCTION trial_capture_history() RETURNS trigger LANGUAGE plpgsql AS $$
                               BEGIN RETURN NEW; END; $$''')
                    db.execute('''CREATE TRIGGER trial_capture AFTER INSERT ON lineage_shared_records
                               FOR EACH ROW EXECUTE PROCEDURE trial_capture_history()''')
                if mode == 'conflict':
                    db.execute('CREATE TABLE lineage_import_operator(untouched text)')
                    try:
                        with db.transaction():
                            db.execute(script, prepare=False)
                    except psycopg.Error as error:
                        assert 'trial_operator and lineage_import_operator' in str(error), str(error)
                    else:
                        raise AssertionError('Conflicting history tables must not be merged')
                    assert db.execute('SELECT id FROM trial_batch').fetchall() == [(BATCH,)]
                    assert not db.execute("SELECT table_name FROM information_schema.tables WHERE table_schema=current_schema() AND table_name='lineage_import_batch'").fetchall()
                    continue
                db.execute(script, prepare=False)
                db.execute(script, prepare=False)
                tables = db.execute("SELECT table_name FROM information_schema.tables WHERE table_schema=current_schema() AND left(table_name,15)='lineage_import_'")
                assert {name for name, in tables} == HISTORY_TABLES
                assert not db.execute("SELECT table_name FROM information_schema.tables WHERE table_schema=current_schema() AND left(table_name,6)='trial_'").fetchall()
                check_results(db, mode != 'new')
                if mode != 'new':
                    check_history_reads(db, GaussHandler.read_history)
    print('PASS openGauss: four tables after fresh, legacy and renamed installs; historical actors, originals, restart and conflict rollback')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--gauss', action='store_true', help='Also use an isolated rollback-only openGauss schema')
    args = parser.parse_args()
    with TemporaryDirectory() as temp:
        sqlite_checks(Path(temp))
    if args.gauss:
        gauss_checks()
