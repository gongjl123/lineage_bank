"""Small-data application/HTTP rehearsal on the explicitly selected openGauss test schema.

Two Windows JVMs, one existing database. Python lineage_v4 is SELECT-only and fingerprinted.
No password logging, database failover, production port restart or val-app migration.
"""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
import time
import traceback
import zlib
from urllib.parse import urlsplit

import psycopg
from psycopg import sql as pgsql


def loaded_revision(headers):
    headers = {key.lower(): value for key, value in headers.items()}
    result = {key: headers['x-lineage-' + key] for key in ('epoch', 'revision', 'publication')}
    assert all(result.values()), result
    result['revision'] = int(result['revision'])
    return result


def sha(path):
    digest = hashlib.sha256()
    with Path(path).open('rb') as stream:
        for block in iter(lambda: stream.read(8 * 1024 * 1024), b''):
            digest.update(block)
    return digest.hexdigest()


def save(path, value):
    temporary = path.with_suffix('.tmp')
    temporary.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding='utf-8')
    temporary.replace(path)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--config', type=Path, default=Path('var/gaussdb-test/connection.json'))
    parser.add_argument('--jar', type=Path, default=Path('var/verification-artifacts/a75ca3ca392659ff25973ffdc87723443505b88c05bb0c239ceb91b0f9a27fc0.jar'))
    parser.add_argument('--java-home', type=Path, default=Path(r'C:\Program Files\Java\jdk-17'))
    parser.add_argument('--reset-owned-import', action='store_true',
        help='Reset only imported originals whose JSON matches the Python source in the owned test schema')
    args = parser.parse_args()
    root = Path(__file__).resolve().parent.parent
    config = json.loads(args.config.read_text(encoding='utf-8-sig'))
    endpoint = urlsplit(config['jdbc_url'][5:])
    schema = config['schema']; prefix = 'lineage_'
    assert endpoint.hostname == '192.168.127.128' and endpoint.port == 5432
    assert endpoint.path == '/regulation' and config['expected_database'] == 'regulation'
    assert schema == 'lineage_java_test' and config['username'] == 'gaussdb'
    password = os.environ.get(config.get('password_env', ''), '') or config['password']
    assert password
    owner_file = root / 'var/gaussdb-test/schema-owner.json'
    spec = importlib.util.spec_from_file_location('cluster_http', root / 'tools/check-cluster.py')
    http = importlib.util.module_from_spec(spec); spec.loader.exec_module(http)
    with socket.socket() as client:
        client.settimeout(.3); assert client.connect_ex(('127.0.0.1', 8770)) != 0
    run = Path(tempfile.mkdtemp(prefix='cluster-rehearsal-opengauss-', dir=root / 'var')).resolve()
    shutil.copyfile(__file__, run / Path(__file__).name)
    shutil.copyfile(args.jar, run / 'app.jar')
    result = dict(verified=False, phase='inspect', workspace=str(run), artifact_sha256=sha(args.jar),
        runner_sha256=sha(__file__), host='Windows JVMs; database in local Ubuntu VM',
        server='openGauss 6.0.0', database='regulation', schema=schema, table_prefix=prefix,
        jvm_heap='1g per JVM; small-data protocol workload', checks=[],
        database_primary_standby_switch_performed=False, commercial_gaussdb_acceptance_performed=False)
    save(run / 'result.json', result)
    print('WORKSPACE=' + str(run), flush=True)
    processes = {}; process_history = []; logs = []; trigger_created = False; function_created = False

    def connect(readonly=True, autocommit=False):
        connection = psycopg.connect(host=endpoint.hostname, port=endpoint.port, dbname='regulation',
            user=config['username'], password=password, connect_timeout=5, autocommit=autocommit)
        connection.read_only = readonly
        return connection

    def sql(statement, parameters=(), readonly=True):
        with connect(readonly) as connection:
            with connection.cursor() as cursor:
                cursor.execute(statement, parameters)
                return cursor.fetchall() if cursor.description else []

    def table(name):
        assert name.replace('_', '').isalnum()
        return pgsql.Identifier(schema, prefix + name)

    def source_snapshot():
        snapshot = {}
        with connect() as connection:
            with connection.cursor() as cursor:
                cursor.execute('SET LOCAL statement_timeout=90000')
                cursor.execute("SELECT table_name FROM information_schema.tables WHERE table_schema='lineage_v4' AND table_type='BASE TABLE' ORDER BY table_name")
                names = [row[0] for row in cursor.fetchall()]
                assert len(names) == 12
                for name in names:
                    cursor.execute(pgsql.SQL('SELECT md5(row_to_json(t)::text) AS row_hash FROM {} t ORDER BY row_hash').format(pgsql.Identifier('lineage_v4', name)))
                    digest = hashlib.sha256(); count = 0
                    while rows := cursor.fetchmany(1000):
                        for (value,) in rows:
                            digest.update(value.encode('ascii')); digest.update(b'\n'); count += 1
                    snapshot[name] = dict(rows=count, row_content_sha256=digest.hexdigest())
            connection.rollback()
        return snapshot

    def mark(phase):
        result['phase'] = phase; save(run / 'result.json', result)
        print('PHASE=' + phase, flush=True)

    def expect(base, route, method='GET', data=None, code=200, headers=None):
        status, body, returned = http.request(base, route, method, data, headers)
        assert status == code, (route, status, body)
        return body, returned

    def await_job(base, identifier, timeout=180):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            value, _ = expect(base, 'import-jobs/' + identifier)
            if value['status'] in ('succeeded', 'failed'):
                assert value['status'] == 'succeeded', value
                return value
            time.sleep(.2)
        raise AssertionError('Job did not finish: ' + identifier)

    def converge(a, b, documents):
        deadline = time.monotonic() + 60
        while time.monotonic() < deadline:
            aa = loaded_revision(expect(a, 'stats')[1]); bb = loaded_revision(expect(b, 'stats')[1])
            if aa == bb:
                for base in (a, b): assert expect(base, 'stats?view=raw')[0]['documents'] == documents
                return aa
            time.sleep(.2)
        raise AssertionError('JVM snapshots did not converge')

    def content(identifier, target='S.OUT::ID'):
        return dict(schema_version='1.0', dataset_id='gauss-' + identifier, script_name='gauss-' + identifier + '.sql',
            derivations=[dict(target=target, sources=[dict(kind='column', ref='S.INPUT::ID', path='p')],
                transform_logic={'p': {'expression': 'S.INPUT.ID'}})])

    def body(identifier, target='S.OUT::ID'):
        return dict(documents=[dict(filename='gauss-' + identifier + '.json', content=content(identifier, target))], line='ybt')

    environment = {key: value for key, value in os.environ.items() if not key.startswith('LINEAGE_')}
    environment.update(LINEAGE_DB_BACKEND='gaussdb', LINEAGE_DB_URL=config['jdbc_url'],
        LINEAGE_DB_SCHEMA=schema, LINEAGE_DB_TABLE_PREFIX=prefix, LINEAGE_DB_USERNAME=config['username'],
        LINEAGE_DB_PASSWORD=password, LINEAGE_UPLOAD_DIR=str(run/'uploads'), LINEAGE_MAPPING_FILE='',
        LINEAGE_NAME_DICTIONARY_FILE='')
    common = [str(args.java_home/'bin/java.exe'), '-Xms128m', '-Xmx1g', '-XX:+ExitOnOutOfMemoryError',
        '-Dfile.encoding=UTF-8', '-jar', str(run/'app.jar'), '--server.address=127.0.0.1',
        '--lineage.cluster.refresh-interval-millis=500', '--lineage.cluster.write-lease-millis=120000']

    def start(name):
        selected = http.port(); assert selected not in (8770, 8769)
        log = (run/(name+'.log')).open('wb'); logs.append(log)
        process = subprocess.Popen(common+['--server.port='+str(selected), '--lineage.database.initialize-schema=false'],
            cwd=run, env=environment, stdout=log, stderr=subprocess.STDOUT,
            creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        processes[name] = process
        process_history.append(process)
        result.setdefault('processes', []).append(dict(name=name, pid=process.pid, port=selected))
        save(run/'result.json', result)
        base = 'http://127.0.0.1:' + str(selected)
        for _ in range(180):
            if process.poll() is not None: raise AssertionError(name+' exited: '+str(process.returncode))
            try:
                if http.request(base, 'stats')[0] == 200: return base
            except (OSError, ValueError): pass
            time.sleep(.5)
        raise AssertionError(name+' not ready')

    def stop(name, kill=False):
        process = processes.pop(name)
        if process.poll() is None:
            process.kill() if kill else process.terminate()
            try: process.wait(timeout=20)
            except subprocess.TimeoutExpired: process.kill(); process.wait(timeout=10)

    def business_snapshot():
        snapshot = {}
        for name in ['documents','payloads','entities','derivations','relations','issues','import_batches']:
            rows = sql(pgsql.SQL('SELECT md5(row_to_json(t)::text) AS h FROM {} t ORDER BY h').format(table(name)))
            snapshot[name] = dict(rows=len(rows), sha256=hashlib.sha256('\n'.join(row[0] for row in rows).encode()).hexdigest())
        return snapshot

    try:
        version, database, user = sql('SELECT version(),current_database(),current_user')[0]
        assert 'opengauss' in version.lower() and database == 'regulation' and user == 'gaussdb'
        result['server_version'] = version
        result['python_before'] = source_snapshot(); save(run/'result.json', result)
        assert result['python_before']['documents']['rows'] == 1556
        exists = bool(sql('SELECT schema_name FROM information_schema.schemata WHERE schema_name=%s',(schema,)))
        if exists:
            assert owner_file.exists(), 'Existing test schema has no local ownership record; refused to reuse'
            owner = json.loads(owner_file.read_text(encoding='utf-8'))
            assert owner['schema'] == schema and owner['database'] == 'regulation'
            assert owner['created_by_this_workflow']
            shared = Path(owner['shared_upload_directory']).resolve()
            assert root/'var' in shared.parents and (shared/'.lineage-storage-id').is_file()
            registered = json.loads(sql(pgsql.SQL('SELECT payload FROM {} WHERE kind=%s AND id=%s').format(table('shared_records')),('storage','default'))[0][0])
            assert registered['identity'] == (shared/'.lineage-storage-id').read_text(encoding='utf-8').strip()
            environment['LINEAGE_UPLOAD_DIR'] = str(shared)
        else:
            sql(pgsql.SQL('CREATE SCHEMA {} AUTHORIZATION {}').format(pgsql.Identifier(schema),pgsql.Identifier('gaussdb')),readonly=False)
            save(owner_file,dict(database='regulation',schema=schema,created_by_this_workflow=True,
                shared_upload_directory=str(run/'uploads'),created_at=time.time()))
        result['schema_created_or_owned'] = True
        mark('bootstrap')
        with (run/'bootstrap.log').open('wb') as log:
            subprocess.run(common+['--spring.main.web-application-type=none','--lineage.bootstrap-only=true',
                '--lineage.database.initialize-schema=true'],cwd=run,env=environment,stdout=log,stderr=subprocess.STDOUT,
                check=True,timeout=120,creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0))
        assert sql(pgsql.SQL('SELECT version FROM {}').format(table('schema_version'))) == [(9,)]
        existing = sql(pgsql.SQL('SELECT d.id,d.line,d.filename,p.data FROM {} d JOIN {} p ON p.key=d.original_key ORDER BY d.id').format(table('documents'),table('payloads')))
        assert len(existing) == sql(pgsql.SQL('SELECT COUNT(*) FROM {}').format(table('documents')))[0][0]
        if existing:
            assert args.reset_owned_import, 'Nonempty owned schema requires --reset-owned-import'
            def canonical(value):
                return json.dumps(value,ensure_ascii=False,sort_keys=True,separators=(',',':'))
            for _,line,filename,data in existing:
                source = sql('SELECT p.data FROM lineage_v4.documents d JOIN lineage_v4.payloads p ON p.key=d.original_key WHERE d.line=%s AND d.filename=%s',(line,filename))
                assert len(source)==1 and canonical(json.loads(bytes(data)))==canonical(json.loads(zlib.decompress(bytes(source[0][0])))), 'Refused to reset unknown or modified test document'
            result['owned_reset_source_verified_documents'] = len(existing)
            diagnostic = dict(documents=len(existing),rollback=True,steps=[])
            with connect(readonly=False) as connection:
                try:
                    with connection.cursor() as cursor:
                        cursor.execute('SET LOCAL statement_timeout=30000')
                        for name in ['relations','derivations','issues','entities','documents','payloads']:
                            started=time.perf_counter();cursor.execute(pgsql.SQL('DELETE FROM {}').format(table(name)))
                            diagnostic['steps'].append(dict(table=name,seconds=time.perf_counter()-started,rows=cursor.rowcount))
                finally:connection.rollback()
            assert sql(pgsql.SQL('SELECT COUNT(*) FROM {}').format(table('documents')))==[(len(existing),)]
            save(root/'var/gaussdb-test/diagnostics/delete-after.json',diagnostic)
            result['delete_after_diagnostic']=diagnostic
        result['checks'].append('owned isolated schema initialized with prefixed Java schema 9; Python baseline fingerprint captured')
        mark('two-jvm-http')
        a, b = start('a'), start('b')
        converge(a,b,len(existing))
        if existing:
            expect(a,'documents','DELETE',dict(ids=[row[0] for row in existing]))
            converge(a,b,0)
            result['checks'].append('reset only workflow-owned imported originals after exact Python JSON comparison; indexed deletion probe rolled back')
        for base in (a,b):
            assert loaded_revision(expect(base,'stats')[1])['epoch']
        result['checks'].append('two independent 1 GiB Windows JVMs connect to the same openGauss test schema')
        data = json.dumps(content('routed'),ensure_ascii=False).encode()
        session,_=expect(a,'import-sessions?line=ybt','POST',dict(documents=[dict(filename='gauss-routed.json',size=len(data),lastModified=0)]),code=201)
        sid=session['id'];expect(b,'import-sessions/'+sid+'/files/0','PUT',data)
        preview,_=expect(b,'import-sessions/'+sid+'/submit?dry_run=true','POST',code=202);await_job(a,preview['id'])
        commit,_=expect(a,'import-sessions/'+sid+'/submit','POST',code=202);finished=await_job(b,commit['id'])
        duplicate,_=expect(b,'import-sessions/'+sid+'/submit','POST',code=202);assert duplicate['id']==commit['id']
        revision=finished['result']['revision']
        headers={'X-Lineage-Epoch':revision['epoch'],'X-Lineage-Min-Revision':str(revision['revision'])}
        deadline=time.monotonic()+30
        while True:
            status,stats,_=http.request(b,'stats?view=raw',headers=headers)
            if status==200:assert stats['documents']==1;break
            assert status==409 and time.monotonic()<deadline;time.sleep(.2)
        expect(a,'import','POST',body('left'));expect(b,'import','POST',body('right'))
        converge(a,b,3)
        result['checks'].append('cross-JVM upload, preview, submit, polling, idempotency and minimum-version reads; separate writes retained')
        mark('update-delete-rollback')
        expect(b,'import','POST',body('routed','S.UPDATED::ID'));converge(a,b,3)
        identifier=sql(pgsql.SQL('SELECT id FROM {} WHERE filename=%s').format(table('documents')),('gauss-right.json',))[0][0]
        expect(a,'documents','DELETE',dict(ids=[identifier]));converge(a,b,2)
        expect(b,'import','POST',body('right'));converge(a,b,3)
        before=business_snapshot();before_revision=sql(pgsql.SQL('SELECT * FROM {}').format(table('data_state')))
        function=pgsql.Identifier(schema,'lineage_test_reject_insert')
        sql(pgsql.SQL("""CREATE FUNCTION {}() RETURNS trigger AS $$ BEGIN
            IF NEW.filename='gauss-rollback.json' THEN RAISE EXCEPTION 'intentional rehearsal rollback'; END IF;
            RETURN NEW; END; $$ LANGUAGE plpgsql""").format(function),readonly=False);function_created=True
        sql(pgsql.SQL('CREATE TRIGGER lineage_test_reject_insert BEFORE INSERT ON {} FOR EACH ROW EXECUTE PROCEDURE {}()').format(table('documents'),function),readonly=False);trigger_created=True
        expect(a,'import','POST',body('rollback'),code=503)
        assert business_snapshot()==before and sql(pgsql.SQL('SELECT * FROM {}').format(table('data_state')))==before_revision
        sql(pgsql.SQL('DROP TRIGGER lineage_test_reject_insert ON {}').format(table('documents')),readonly=False);trigger_created=False
        sql(pgsql.SQL('DROP FUNCTION {}()').format(function),readonly=False);function_created=False
        result['checks'].append('existing-document update, delete and restore; real INSERT failure rolls back all business rows and revision')
        mark('catalog-and-admission')
        patch=dict(format_version=1,mappings=[dict(source='S.A',target='S.B')])
        preview,_=expect(a,'catalogs/preview','POST',patch)
        expect(b,'catalogs/publish','POST',dict(patch=patch,preview_token=preview['preview_token']));converge(a,b,3)
        # Application table lease only. No database outage, topology, clock or task timestamps are changed.
        sql(pgsql.SQL("UPDATE {} SET owner='rehearsal-blocker',fence=fence+1,lease_until=(EXTRACT(EPOCH FROM clock_timestamp())*1000)::bigint+60000 WHERE id=1").format(table('write_coordination')),readonly=False)
        job,_=expect(a,'import-jobs?line=ybt','POST',body('takeover'),code=202)
        expect(b,'import-jobs?line=ybt','POST',body('rejected-overlap'),code=409)
        assert sql(pgsql.SQL('SELECT COUNT(*) FROM {} WHERE kind=%s AND id=%s').format(table('shared_records')),('job-inputs',job['id']))==[(1,)]
        stop('a',kill=True)
        started=time.monotonic();await_job(b,job['id'],timeout=180);result['task_recovery_seconds']=time.monotonic()-started
        assert sql(pgsql.SQL('SELECT COUNT(*) FROM {} WHERE operation_id=%s').format(table('operation_publications')),(job['id'],))==[(1,)]
        result['checks'].append('cross-JVM catalog publication; one active job admission; only test A stopped; B completes durable task after real test application-lease expiry with one publication')
        mark('restart-convergence')
        a=start('a-restarted');result['final_revision']=converge(a,b,4)
        expect(a,'stats',code=409,headers={'X-Lineage-Min-Revision':'999999'})
        for base in (a,b):
            for view in ('raw','mapped'):
                nodes,headers=expect(base,'nodes?view='+view+'&kind=column&limit=50')
                assert nodes['items'] and headers.get('X-Lineage-Revision')
        result['checks'].append('restarted JVM loads persisted graph and converges; future-version reads rejected; raw/mapped HTTP queries return version headers')
        result['documents']=4;result['verified']=True;mark('complete')
    except BaseException as failure:
        result['error']=str(failure).replace(password,'<redacted>')
        result['error_type']=type(failure).__name__
        result['traceback']=traceback.format_exc().replace(password,'<redacted>')
        mark('failed');raise
    finally:
        for name in list(processes):stop(name)
        for log in logs:log.close()
        if trigger_created:
            sql(pgsql.SQL('DROP TRIGGER lineage_test_reject_insert ON {}').format(table('documents')),readonly=False)
        if function_created:
            sql(pgsql.SQL('DROP FUNCTION {}()').format(pgsql.Identifier(schema,'lineage_test_reject_insert')),readonly=False)
        result['python_after']=source_snapshot()
        result['python_unchanged']=result.get('python_before')==result['python_after']
        result['all_test_jvms_stopped']=all(process.poll() is not None for process in process_history)
        with socket.socket() as client:
            client.settimeout(.3);result['original_8770_stopped']=client.connect_ex(('127.0.0.1',8770))!=0
        result['verified'] &= result['python_unchanged'] and result['original_8770_stopped'] and result['all_test_jvms_stopped']
        for path in run.glob('*.log'):
            assert password not in path.read_text(encoding='utf-8',errors='replace'),'Credential appeared in log'
        save(run/'result.json',result)
        print('RESULT='+json.dumps(dict(verified=result['verified'],phase=result['phase'],workspace=str(run))),flush=True)
    assert result['verified']


if __name__=='__main__':main()
