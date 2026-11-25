"""P20 HTTP rehearsal in a fresh SQLite database or an owned, disposable openGauss schema.

Never targets the running lineage schema. Credentials stay in the child environment.
"""
import argparse
import json
import os
from pathlib import Path
import socket
import sqlite3
import subprocess
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', required=True, type=Path)
    parser.add_argument('--gauss-config', type=Path)
    args = parser.parse_args()
    run = Path(tempfile.mkdtemp(prefix='lineage-p20-http-'))
    environment = os.environ.copy()
    schema = ''
    database = None
    process = None
    if args.gauss_config:
        import psycopg
        from psycopg import sql
        config = json.loads(args.gauss_config.read_text(encoding='utf-8-sig'))
        assert config['schema'] == 'lineage_java_test', 'Expected the existing private local test configuration'
        endpoint = urllib.parse.urlsplit(config['jdbc_url'][5:])
        database = psycopg.connect(host=endpoint.hostname, port=endpoint.port, dbname=endpoint.path.lstrip('/'),
                                   user=config['username'], password=config['password'], connect_timeout=5, autocommit=True)
        assert 'opengauss' in database.execute('SELECT version()').fetchone()[0].lower()
        schema = 'lineage_p20_' + uuid.uuid4().hex[:12]
        database.execute(sql.SQL('CREATE SCHEMA {}').format(sql.Identifier(schema)))
        database.execute(sql.SQL('SET search_path TO {}').format(sql.Identifier(schema)))
        environment.update(LINEAGE_DB_BACKEND='gaussdb', LINEAGE_DB_URL=config['jdbc_url'],
                           LINEAGE_DB_USERNAME=config['username'], LINEAGE_DB_PASSWORD=config['password'],
                           LINEAGE_DB_SCHEMA=schema, LINEAGE_DQC_SCHEMA=schema)
    else:
        database = sqlite3.connect(run / 'fixture.sqlite3')
        environment.update(LINEAGE_DB_BACKEND='sqlite', LINEAGE_DB_URL='jdbc:sqlite:' + str(run / 'fixture.sqlite3'),
                           LINEAGE_DB_SCHEMA='', LINEAGE_DQC_SCHEMA='')
    def sql_exec(statement):
        database.execute(statement)
        if not args.gauss_config:
            database.commit()
    sql_exec('CREATE TABLE dqc_obj_table(id BIGINT PRIMARY KEY,belong_app TEXT,db_schema TEXT,table_en_name TEXT,table_cn_name TEXT,table_version TEXT,is_use TEXT)')
    sql_exec('CREATE TABLE dqc_obj_column(id BIGINT PRIMARY KEY,table_id BIGINT,column_en_name TEXT,column_cn_name TEXT,column_version TEXT)')
    sql_exec("INSERT INTO dqc_obj_table VALUES (1,'APP','database@S','T','Table A','1','Y'),(2,'OTHER','database@S','T','Table B','1','Y'),(3,'OTHER','database@S','B','Lake B','1','Y')")
    sql_exec("INSERT INTO dqc_obj_column VALUES (1,1,'ID','Field A','1'),(2,2,'ID','Field B','1'),(3,3,'ID','Lake Field','1')")
    environment.update(LINEAGE_DQC_ENABLED='true', LINEAGE_INITIALIZE_SCHEMA='true', LINEAGE_DB_TABLE_PREFIX='lineage_',
                       LINEAGE_API_BASE='/lineage-service', LINEAGE_UPLOAD_DIR=str(run / 'uploads'), LINEAGE_MAPPING_FILE='', LINEAGE_NAME_DICTIONARY_FILE='')
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0)); port = sock.getsockname()[1]
    base = 'http://127.0.0.1:' + str(port) + '/lineage-service/'
    def request(path, method='GET', body=None, expected=200, raw=None):
        payload = raw if raw is not None else None if body is None else json.dumps(body).encode()
        headers = {'Content-Type': 'application/octet-stream'} if raw is not None else {'Content-Type': 'application/json'} if body is not None else {}
        req = urllib.request.Request(base + path, data=payload, method=method, headers=headers)
        try:
            response = urllib.request.urlopen(req, timeout=30)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            data = json.load(response)
            assert response.status == expected, (path, response.status, data)
        return data.get('result')
    def start():
        log = open(run / ('server-' + str(time.time_ns()) + '.log'), 'wb')
        command = [str(Path('C:/Program Files/Java/jdk-17/bin/java.exe')), '-Xmx512m',
                   '-Dfile.encoding=UTF-8', '-Dorg.springframework.boot.logging.LoggingSystem=none', '-jar', str(args.jar.resolve()),
                   '--server.address=127.0.0.1', '--server.port=' + str(port)]
        worker = subprocess.Popen(command, cwd=run, env=environment, stdout=log, stderr=subprocess.STDOUT,
                                  creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        log.close()
        for _ in range(150):
            if worker.poll() is not None:
                raise RuntimeError('Isolated service failed to start; logs: ' + str(run))
            try:
                if request('live')['status'] == 'up':
                    return worker
            except (OSError, AssertionError):
                pass
            time.sleep(.2)
        worker.terminate(); worker.wait(15)
        raise RuntimeError('Isolated service startup timeout: ' + str(run))
    def doc(dataset, target='S.T::ID'):
        return dict(schema_version='1.0', dataset_id=dataset, script_name='fixture.sql', derivations=[dict(target=target,
                    sources=[dict(kind='column', ref='X.INPUT::ID', path='p')],
                    transform_logic={'p': dict(expression='i.ID', sql_fragment='select i.ID from X.INPUT i')})])
    def await_job(job):
        for _ in range(200):
            state = request('import-jobs/' + job)
            if state['status'] in ('succeeded', 'failed'):
                assert state['status'] == 'succeeded', state
                return
            time.sleep(.05)
        raise AssertionError('job timeout')
    try:
        process = start()
        assert request('stats')['documents'] == 0
        assert request('catalogs/metadata')['enabled']
        assert request('catalogs/metadata')['applications'] == {}
        version = request('catalogs/metadata')['version']
        for app, dataset, target in [('APP', 'same', 'S.T::ID'), ('OTHER', 'same', 'S.T::ID'), ('OTHER', 'lake', 'S.B::ID')]:
            body = dict(application=app, schema='S', catalog_version=version, documents=[dict(filename=dataset+'.json', content=doc(dataset,target))])
            request('validate', 'POST', body)
            request('import', 'POST', body)
        assert request('stats')['documents'] == 3
        assert request('document-files?application=APP')['total'] == 1
        assert request('document-files?application=OTHER')['total'] == 2
        a = request('nodes?' + urllib.parse.urlencode(dict(q='Field A', kind='column', view='raw')))['items'][0]
        b = request('nodes?' + urllib.parse.urlencode(dict(q='Field B', kind='column', view='raw')))['items'][0]
        assert a['id'] != b['id'] and a['application'] == 'APP' and a['schema'] == 'S'
        patch = {'format_version':1,'mappings':[dict(source='S.T', target='S.B', source_application='APP', target_application='OTHER')]}
        preview = request('catalogs/preview','POST',patch)
        request('catalogs/publish','POST',dict(patch=patch,preview_token=preview['preview_token']))
        assert request('node?' + urllib.parse.urlencode(dict(id=a['id'], view='mapped')))['chinese_name'] == 'Lake Field'
        version = request('catalogs/metadata')['version']
        content = json.dumps(doc('upload')).encode()
        session = request('import-sessions','POST',dict(application='APP',schema='S',catalog_version=version,
                          documents=[dict(filename='upload.json',size=len(content),last_modified=0)]),expected=201)
        assert session['application'] == 'APP'
        request('import-sessions/'+session['id']+'/files/0','PUT',raw=content)
        job = request('import-sessions/'+session['id']+'/submit','POST',expected=202)
        await_job(job['id'])
        before = request('catalogs')['table_mapping']['configuration_fingerprint']
        sql_exec("UPDATE dqc_obj_column SET column_cn_name='Updated A' WHERE id=1")
        assert request('catalogs/metadata')['version'] == version
        assert request('node?' + urllib.parse.urlencode(dict(id=a['id'],view='raw')))['chinese_name'] == 'Updated A'
        assert request('catalogs')['table_mapping']['configuration_fingerprint'] == before
        assert request('stats')['documents'] == 4
        version = request('catalogs/metadata')['version']
        move_documents = [dict(filename='move-' + schema.lower() + '.json', content=doc('move', schema + '.T::ID')) for schema in ('S', 'Q')]
        request('import', 'POST', dict(application='APP', catalog_version=version, documents=move_documents))
        manifest = request('document-files?limit=200')['items']
        filtered = request('document-files?application=APP')
        assert filtered['total'] == 4 and filtered['all_total'] == 6
        assert {item['schema'] for item in filtered['items']} == {'S', 'Q'}
        assert all(item['application'] == 'APP' for item in filtered['items'])
        pages = [request('document-files?application=APP&limit=2&offset=' + str(offset)) for offset in (0, 2)]
        assert {item['dataset_id'] for page in pages for item in page['items']} == {item['dataset_id'] for item in filtered['items']}
        assert request('document-files?application=APP&q=move')['total'] == 2
        selected = [dict(dataset_id=item['dataset_id'], hash=item['hash']) for item in manifest if item['filename'] in ('move-s.json', 'move-q.json')]
        assert len(selected) == 2
        originals = {item['filename']: request('document?' + urllib.parse.urlencode(dict(id=item['dataset_id'], original='true')))['content']
                     for item in manifest if item['filename'] in ('move-s.json', 'move-q.json')}
        change = dict(documents=selected, application='OTHER', catalog_version=version)
        preview = request('document-files/reassign/preview', 'POST', change)
        assert preview['can_apply'] and preview['changed'] == 2 and preview['conflicts'] == 0
        assert len({item['to_line'] for item in preview['items']}) == 2
        change['preview_token'] = preview['preview_token']
        job = request('document-files/reassign', 'POST', change, expected=202)
        await_job(job['id'])
        moved = [item for item in request('document-files?limit=200')['items'] if item['filename'] in originals]
        assert len(moved) == 2 and {item['schema'] for item in moved} == {'S', 'Q'}
        assert all(item['application'] == 'OTHER' for item in moved)
        for item in moved:
            assert request('document?' + urllib.parse.urlencode(dict(id=item['dataset_id'], original='true')))['content'] == originals[item['filename']]
        unchanged = request('document-files/reassign/preview', 'POST', dict(application='OTHER', catalog_version=version,
                            documents=[dict(dataset_id=item['dataset_id'], hash=item['hash']) for item in moved]))
        assert unchanged['unchanged'] == 2 and not unchanged['can_apply']
        process.terminate(); process.wait(20); process = start()
        assert request('stats')['documents'] == 6
        assert request('document-files?application=APP')['total'] == 2
        assert request('document-files?application=OTHER')['total'] == 4
        assert request('node?' + urllib.parse.urlencode(dict(id=a['id'],view='raw')))['chinese_name'] == 'Updated A'
        recovered = [item for item in request('document-files?limit=200')['items'] if item['filename'] in originals]
        assert {(item['application'], item['schema'], item['hash']) for item in recovered} == {(item['application'], item['schema'], item['hash']) for item in moved}
        result = dict(status='passed', backend='openGauss' if args.gauss_config else 'sqlite', schema_version=10,
                      documents=6, isolated_directory=str(run), checks=['directory publication','application identity isolation',
                      'lake mapping','durable upload','DQC name refresh','mapping preservation',
                      'application filter across schemas, search and paging',
                      'application-only reassignment across schemas','unchanged original JSON','restart recovery'])
        (run/'result.json').write_text(json.dumps(result,indent=2),encoding='utf-8')
        print(json.dumps(result))
    finally:
        if process is not None and process.poll() is None:
            process.terminate(); process.wait(20)
        if schema:
            assert schema.startswith('lineage_p20_') and len(schema) == 24
            database.execute(sql.SQL('DROP SCHEMA {} CASCADE').format(sql.Identifier(schema)))
        database.close()


if __name__ == '__main__':
    main()
