"""Current HTTP contract, on-demand reads and DQC in a separate disposable openGauss schema."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import socket
import subprocess
import time
import urllib.parse
import urllib.request
import uuid

import psycopg
from psycopg import sql


def main():
    root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', required=True, type=Path)
    parser.add_argument('--gauss-config', required=True, type=Path)
    parser.add_argument('--runtime-classpath', required=True, type=Path)
    parser.add_argument('--out', required=True, type=Path)
    parser.add_argument('--benchmark-move', action='store_true')
    parser.add_argument('--large-move', action='store_true')
    args = parser.parse_args()
    out = args.out.resolve(); out.mkdir(parents=True, exist_ok=False)
    cfg = json.loads(args.gauss_config.read_text(encoding='utf-8-sig'))
    endpoint = urllib.parse.urlsplit(cfg['jdbc_url'][5:])
    assert (endpoint.hostname, endpoint.port, endpoint.path, cfg['schema']) == ('192.168.127.128', 5432, '/regulation', 'lineage_java_test')
    schema = 'lineage_dqc_check_' + uuid.uuid4().hex[:12]
    metadata_schema = schema + '_metadata'
    created = []; process = None; checks = []; jobs_seen = []
    java = r'C:\Program Files\Java\jdk-17\bin\java.exe'
    env = {key: value for key, value in os.environ.items() if not key.startswith('LINEAGE_')}
    env.update(LINEAGE_DB_BACKEND='gaussdb', LINEAGE_DB_URL=cfg['jdbc_url'], LINEAGE_DB_USERNAME=cfg['username'],
               LINEAGE_DB_PASSWORD=cfg['password'], LINEAGE_DB_SCHEMA=schema, LINEAGE_DB_TABLE_PREFIX='lineage_',
               LINEAGE_DQC_SCHEMA=metadata_schema, LINEAGE_DQC_ENABLED='true', LINEAGE_INITIALIZE_SCHEMA='false',
               LINEAGE_QUERY_MODE='on-demand', LINEAGE_PUBLICATION_ENGINE='legacy', LINEAGE_PUBLICATION_MAX_CALCULATION_SECONDS='3600',
               LINEAGE_PUBLICATION_WORK_DIRECTORY=str(out/'work'), LINEAGE_UPLOAD_DIR=str(out/'uploads'),
               LINEAGE_MAPPING_FILE='', LINEAGE_NAME_DICTIONARY_FILE='', LINEAGE_API_BASE='/lineage-service')
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0)); port = sock.getsockname()[1]
    base = 'http://127.0.0.1:' + str(port) + '/lineage-service/'

    def request(path, method='GET', body=None, status=200, raw=None):
        data = raw if raw is not None else None if body is None else json.dumps(body).encode()
        headers = {'Content-Type': 'application/octet-stream' if raw is not None else 'application/json'}
        with urllib.request.urlopen(urllib.request.Request(base+path, data=data, method=method, headers=headers), timeout=60) as response:
            result = json.load(response)
            assert response.status == status and result['code'] == '0', (path, response.status, result)
            return result['result']

    def files(**filters):
        return request('document-files', 'POST', dict(begNum=1, fetchNum=200, **filters))

    def node(id, view='raw'):
        return request('node?' + urllib.parse.urlencode(dict(id=id, view=view)))

    def correction_graph(application, expected_name):
        root_id = f'column:@{application}@Q.T::ID'
        params = dict(id=root_id, view='mapped', direction='upstream', depth=1)
        graph = request('graph?' + urllib.parse.urlencode(params))
        members = {item['id']: item for item in graph['nodes']}
        assert members[root_id]['application'] == application, members[root_id]
        assert members[root_id]['chineseName'] == expected_name, members[root_id]
        edges = {(edge['source'], edge['target']) for edge in graph['edges']}
        assert any(source.endswith('X.INPUT::ID') and target == root_id for source, target in edges), edges
        return set(members), edges

    def wait_job(id):
        phases = []
        deadline = time.monotonic() + (900 if args.large_move else 60)
        while time.monotonic() < deadline:
            state = request('import-jobs/'+id)
            if not phases or phases[-1] != state['phase']: phases.append(state['phase'])
            if state['status'] in ('succeeded', 'failed'):
                assert state['status'] == 'succeeded', state
                jobs_seen.append({'id': id, 'phases': phases}); return state['result']
            time.sleep(.1)
        raise AssertionError('Job timeout')

    def doc(dataset, target='S.T::ID'):
        return dict(schema_version='1.0', dataset_id=dataset, script_name='fixture.sql', derivations=[dict(target=target,
                    sources=[dict(kind='column', ref='X.INPUT::ID', path='p')],
                    transform_logic={'p': dict(expression='i.ID', sql_fragment='select i.ID from X.INPUT i')})])


    def submit_documents(body):
        files_to_upload = [(item['filename'], json.dumps(item['content'], ensure_ascii=False).encode()) for item in body['documents']]
        manifest = dict(application=body['application'], catalogVersion=body['catalogVersion'],
                        documents=[dict(filename=name, size=len(content), lastModified=0) for name, content in files_to_upload])
        session = request('import-sessions', 'POST', manifest, status=201)
        if len(files_to_upload) > 200:
            import requests
            for start_index in range(0, len(files_to_upload), 50):
                parts = [(str(index), (name, content, 'application/octet-stream')) for index, (name, content) in
                         enumerate(files_to_upload[start_index:start_index+50], start_index)]
                response = requests.post(base+'import-sessions/'+session['id']+'/files/batch', files=parts, timeout=60)
                response.raise_for_status()
                assert str(response.json()['code']) == '0'
        else:
            for index, pair in enumerate(files_to_upload):
                request('import-sessions/'+session['id']+'/files/'+str(index), 'PUT', raw=pair[1])
        for dry in ('true', 'false'):
            job = request('import-sessions/'+session['id']+'/submit?dryRun='+dry, 'POST', body={}, status=202)
            wait_job(job['id'])

    def start():
        with (out/('server-'+str(time.time_ns())+'.log')).open('wb') as log:
            worker = subprocess.Popen([java, '-Xms256m', '-Xmx2g', '-Dfile.encoding=UTF-8', '-jar', str(args.jar.resolve()),
                '--server.address=127.0.0.1', '--server.port='+str(port)], cwd=out, env=env, stdout=log,
                stderr=subprocess.STDOUT, creationflags=0x08000000)
        try:
            for _ in range(150):
                if worker.poll() is not None: raise AssertionError('Isolated service exited; inspect logs')
                try:
                    if isinstance(request('stats')['documents'], int): return worker
                except OSError: pass
                time.sleep(.2)
            raise AssertionError('Startup timeout')
        except BaseException:
            if worker.poll() is None: worker.terminate(); worker.wait(20)
            raise

    def benchmark_move(db, version):
        fixture = []
        for index in range(1292 if args.large_move else 96):
            name = f'bench-{index:03d}'
            document = doc(name)
            document['derivations'] = [doc(name, f'S.T{index}::COL{field}')['derivations'][0] for field in range(12)]
            fixture.append(dict(filename=name+'.json', content=document))
        submit_documents(dict(application='FSIS', catalogVersion=version, documents=fixture))
        tables = ('query_nodes', 'query_edges', 'query_aliases')
        samples = []
        for size in ((20, 1292) if args.large_move else (8, 80)):
            pool = db.execute(sql.SQL('SELECT id,hash,application FROM {}.lineage_documents WHERE filename LIKE %s ORDER BY filename')
                              .format(sql.Identifier(schema)), ('bench-%',)).fetchall()
            selected = [dict(datasetId=key, hash=digest, application=app) for key, digest, app in pool
                        if app == 'FSIS' or size == 1292][:size]
            assert len(selected) == size
            changed = sum(row['application'] != 'OTHER' for row in selected)
            for table in tables:
                db.execute(sql.SQL('CREATE TEMP TABLE {} AS SELECT id,xmin::text AS stamp FROM {}.{}').format(
                    sql.Identifier('before_'+table), sql.Identifier(schema), sql.Identifier('lineage_'+table)))
            body = dict(application='OTHER', catalogVersion=version,
                        documents=[dict(datasetId=row['datasetId'], hash=row['hash']) for row in selected])
            preview = request('document-files/reassign/preview', 'POST', body)
            assert preview['canApply'] and preview['changed'] == changed and preview['unchanged'] == size-changed
            started = time.monotonic()
            job = request('document-files/reassign', 'POST', dict(body, previewToken=preview['previewToken']), status=202)
            assert wait_job(job['id'])['changed'] == changed
            elapsed = round(time.monotonic()-started, 3)
            retained = {}
            for table in tables:
                before = sql.Identifier('before_'+table)
                retained[table] = db.execute(sql.SQL('SELECT count(*) FROM {}.{} r JOIN {} b ON b.id=r.id AND b.stamp=r.xmin::text')
                    .format(sql.Identifier(schema), sql.Identifier('lineage_'+table), before)).fetchone()[0]
                db.execute(sql.SQL('DROP TABLE {}').format(before))
            samples.append(dict(selected=size, moved=changed, seconds=elapsed, retained=retained))
        assert files(application='OTHER')['page']['totalNum'] == (1296 if args.large_move else 92)
        return samples

    with psycopg.connect(host=endpoint.hostname, port=endpoint.port, dbname=endpoint.path[1:],
            user=cfg['username'], password=cfg['password'], connect_timeout=5, autocommit=True) as db:
        try:
            assert 'opengauss' in db.execute('SELECT version()').fetchone()[0].lower()
            for owned in (schema, metadata_schema):
                db.execute(sql.SQL('CREATE SCHEMA {}').format(sql.Identifier(owned))); created.append(owned)
            db.execute(sql.SQL('SET search_path TO {}').format(sql.Identifier(metadata_schema)))
            db.execute('CREATE TABLE dqc_obj_table(id BIGINT PRIMARY KEY,belong_app TEXT,db_schema TEXT,table_en_name TEXT,table_cn_name TEXT,table_version TEXT,is_use TEXT)')
            db.execute('CREATE TABLE dqc_obj_column(id BIGINT PRIMARY KEY,table_id BIGINT,column_en_name TEXT,column_cn_name TEXT,column_version TEXT)')
            db.execute("INSERT INTO dqc_obj_table VALUES (1,'FSIS','database@S','T','业务表','1','Y'),(2,'OTHER','database@S','T','其他表','1','Y'),(3,'OTHER','database@S','B','湖表','1','Y')")
            db.execute("INSERT INTO dqc_obj_column VALUES (1,1,'ID','业务编号','1'),(2,2,'ID','其他编号','1'),(3,3,'ID','湖表编号','1')")
            db.execute("INSERT INTO dqc_obj_table VALUES (4,'FSIS','database@Q','T','原客户表','1','Y'),"
                       "(5,'OTHER','database@Q','T','新客户表','1','Y')")
            db.execute("INSERT INTO dqc_obj_column VALUES (4,4,'ID','原客户编号','1'),(5,5,'ID','新客户编号','1')")
            with (out/'bootstrap.log').open('wb') as log:
                result = subprocess.run([java, '-Xmx512m', '-Dfile.encoding=UTF-8', '-jar', str(args.jar.resolve()),
                    '--server.port=0', '--lineage.bootstrap-only=true', '--lineage.database.initialize-schema=true',
                    '--lineage.query.mode=snapshot', '--lineage.catalog.dqc-enabled=false'], cwd=out, env=env,
                    stdout=log, stderr=subprocess.STDOUT, timeout=90, creationflags=0x08000000)
            assert result.returncode == 0, 'Bootstrap failed'
            with db.transaction():
                db.execute(sql.SQL('SET LOCAL search_path TO {}').format(sql.Identifier(schema)))
                for name in ('映射查询投影V1.sql', '查询投影V1升级V2.sql', '查询投影V2升级V3.sql', '查询明细索引精简.sql', '查询投影V3升级V4.sql', '查询投影V4升级V5.sql'):
                    ddl = '\n'.join(line for line in (root/'deploy'/name).read_text(encoding='utf-8').splitlines() if not line.strip().startswith('--'))
                    for statement in ddl.split(';'):
                        statement = statement.strip()
                        if statement and statement not in ('BEGIN', 'COMMIT'): db.execute(statement)
            projection_cfg = dict(cfg, schema=schema, table_prefix='lineage_')
            with (out/'projection.log').open('wb') as log:
                result = subprocess.run([java, '-Xmx512m', '-Dfile.encoding=UTF-8', '--class-path', args.runtime_classpath.read_text(encoding='utf-8-sig').strip(),
                    str(root/'tools/PrepareQueryProjection.java')], input=json.dumps(projection_cfg).encode(), cwd=out,
                    stdout=log, stderr=subprocess.STDOUT, timeout=60, creationflags=0x08000000)
            assert result.returncode == 0, 'Projection preparation failed'
            process = start()
            assert request('stats')['documents'] == 0
            assert request('catalogs/metadata')['enabled'] and request('catalogs/metadata')['applications'] == {}
            version = request('catalogs/metadata')['version']
            assert set(request('catalogs/applications')) == {'FSIS', 'OTHER'}
            checks.append('live cross-schema DQC application choices')
            for app, dataset, target in [('FSIS', 'same', 'S.T::ID'), ('OTHER', 'same', 'S.T::ID'), ('OTHER', 'lake', 'S.B::ID')]:
                body = dict(application=app, catalogVersion=version, documents=[dict(filename=dataset+'.json', content=doc(dataset,target))])
                submit_documents(body)
            a = request('nodes', 'POST', dict(q='业务编号',kind='column',view='raw',begNum=1,fetchNum=20))['list'][0]
            b = request('nodes', 'POST', dict(q='其他编号',kind='column',view='raw',begNum=1,fetchNum=20))['list'][0]
            assert a['id'] != b['id'] and a['application'] == 'FSIS' and a['schema'] == 'S'
            assert node(a['parentId'])['chineseName'] == '业务表'
            assert files(application='FSIS')['page']['totalNum'] == 1
            checks.append('table/column Chinese names and same-name application isolation')
            patch = {'format_version':1,'mappings':[dict(source='S.T',target='S.B',source_application='FSIS',target_application='OTHER')]}
            preview = request('catalogs/preview','POST',patch)
            request('catalogs/publish','POST',dict(patch=patch,previewToken=preview['previewToken']))
            assert node(a['id'],'mapped')['chineseName'] == '湖表编号'
            version = request('catalogs/metadata')['version']
            live_mapping = sql.SQL("UPDATE {}.lineage_fsis_table_mappings SET target_table=%s WHERE source_table=%s").format(sql.Identifier(schema))
            assert db.execute(live_mapping, ('@OTHER@S.T', '@FSIS@S.T')).rowcount == 1
            updated = node(a['id'], 'mapped')
            assert updated['id'] == b['id'] and updated['chineseName'] == '其他编号', updated
            assert request('catalogs/metadata')['version'] == version
            assert db.execute(live_mapping, ('@OTHER@S.B', '@FSIS@S.T')).rowcount == 1
            assert node(a['id'], 'mapped')['chineseName'] == '湖表编号'
            checks.append('external mapping changes take effect before another import or catalog release')
            content = json.dumps(doc('upload')).encode()
            session = request('import-sessions','POST',dict(application='FSIS',catalogVersion=version,
                documents=[dict(filename='upload.json',size=len(content),lastModified=0)]),status=201)
            request('import-sessions/'+session['id']+'/files/0','PUT',raw=content)
            for dry in ('true','false'):
                job = request('import-sessions/'+session['id']+'/submit?dryRun='+dry,'POST',body={},status=202)
                assert wait_job(job['id'])['added'] == 1
            checks.append('scoped lake mapping and staged preview/formal append import')
            before = request('catalogs')['tableMapping']['configurationFingerprint']
            db.execute("UPDATE dqc_obj_column SET column_cn_name='更新编号' WHERE id=1")
            assert request('catalogs/metadata')['version'] == version
            assert node(a['id'])['chineseName'] == '更新编号'
            assert request('catalogs')['tableMapping']['configurationFingerprint'] == before
            checks.append('updated DQC name visible immediately with the same catalog version')
            submit_documents(dict(application='FSIS',catalogVersion=version,documents=[dict(filename='move-'+s.lower()+'.json',content=doc('move',s+'.T::ID')) for s in ('S','Q')]))
            assert node('table:@FSIS@Q.T')['chineseName'] == '原客户表'
            assert node('column:@FSIS@Q.T::ID')['chineseName'] == '原客户编号'
            correction_graph('FSIS', '原客户编号')
            db.execute("INSERT INTO dqc_obj_table VALUES (6,'OTHER','database@Q','T','新客户表','1','Y')")
            db.execute("INSERT INTO dqc_obj_column VALUES (6,6,'ID','另一客户编号','1')")
            selected = [item for item in files()['page']['list'] if item['filename'].startswith('move-')]
            originals = {item['filename']:request('document?'+urllib.parse.urlencode(dict(id=item['datasetId'],original='true')))['content'] for item in selected}
            body = dict(application='OTHER',catalogVersion=version,documents=[dict(datasetId=item['datasetId'],hash=item['hash']) for item in selected])
            preview = request('document-files/reassign/preview','POST',body)
            assert preview['canApply'] and preview['changed'] == 2
            job = request('document-files/reassign','POST',dict(body,previewToken=preview['previewToken']),status=202)
            assert wait_job(job['id'])['changed'] == 2
            moved = [item for item in files()['page']['list'] if item['filename'] in originals]
            assert len(moved) == 2 and all(item['application'] == 'OTHER' for item in moved)
            assert {item['schema'] for item in moved} == {'S','Q'}
            for item in moved:
                assert request('document?'+urllib.parse.urlencode(dict(id=item['datasetId'],original='true')))['content'] == originals[item['filename']]
            checks.append('application-only correction across schemas preserves original JSON')
            old_hits = request('nodes', 'POST', dict(q='原客户表', kind='table', view='raw', begNum=1, fetchNum=20))
            assert not old_hits['list'], old_hits
            corrected_table = 'table:@OTHER@Q.T'
            corrected_field = 'column:@OTHER@Q.T::ID'
            for candidates in (['新客户表'], ['另一客户表', '新客户表']):
                table = node(corrected_table)
                field = node(corrected_field)
                assert table['application'] == field['application'] == 'OTHER'
                assert table['nameStatus'] == field['nameStatus'] == 'ambiguous'
                assert table['chineseName'] == field['chineseName'] == ''
                assert table['nameCandidates'] == candidates, table
                assert field['nameCandidates'] == [], field
                topology = correction_graph('OTHER', '')
                if len(candidates) == 1:
                    corrected_topology = topology
                    db.execute("UPDATE dqc_obj_table SET table_cn_name='另一客户表' WHERE id=6")
                else:
                    assert topology == corrected_topology
            checks.append('correction into duplicate target DQC records succeeds; distinct table names are candidates')
            db.execute("UPDATE dqc_obj_table SET is_use='N' WHERE id=6")
            assert node(corrected_table)['chineseName'] == '新客户表'
            assert node(corrected_field)['chineseName'] == '新客户编号'
            assert correction_graph('OTHER', '新客户编号') == corrected_topology
            checks.append('target-only table and field names resolve live with identical graph nodes and edges')
            process.terminate(); process.wait(20); process = start()
            assert request('stats')['documents'] == 6
            assert files(application='FSIS')['page']['totalNum'] == 2 and files(application='OTHER')['page']['totalNum'] == 4
            assert node(a['id'])['chineseName'] == '更新编号'
            assert correction_graph('OTHER', '新客户编号') == corrected_topology
            checks.append('restart preserves published directory, names and corrected ownership')
            data = db.execute(sql.SQL('SELECT epoch,revision,document_revision,catalog_version,publication_id FROM {}.lineage_data_state').format(sql.Identifier(schema))).fetchone()
            projection = db.execute(sql.SQL('SELECT epoch,revision,document_revision,catalog_version,publication_id FROM {}.lineage_query_state').format(sql.Identifier(schema))).fetchone()
            assert data == projection
            index_count = db.execute("SELECT count(*),sum(CASE WHEN indexdef LIKE '%% WHERE %%' THEN 1 ELSE 0 END) FROM pg_indexes WHERE schemaname=%s AND tablename='lineage_query_records'",(schema,)).fetchone()
            assert index_count == (9,7), index_count
            checks.append('atomic query revision and optimized indexes')
            report = dict(passed=True, backend='openGauss', mode='on-demand', heap='2g', application='FSIS',
                schema=schema,dqcSchema=metadata_schema,documents=6,checks=checks,jobs=jobs_seen,
                jarSha256=hashlib.file_digest(args.jar.open('rb'),'sha256').hexdigest())
            if args.benchmark_move or args.large_move:
                report['moveBenchmarks'] = benchmark_move(db, version)
            (out/'result.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
        finally:
            if process is not None and process.poll() is None: process.terminate(); process.wait(20)
            for owned in reversed(created):
                assert owned in (schema, metadata_schema) and owned.startswith('lineage_dqc_check_')
                db.execute(sql.SQL('DROP SCHEMA {} CASCADE').format(sql.Identifier(owned)))
            (out/'cleanup.json').write_text(json.dumps({'schemasRemoved':created,'applicationStopped':True}),encoding='utf-8')
    print(json.dumps({'passed':True,'checks':len(checks),'output':str(out)},ensure_ascii=False))


if __name__ == '__main__':
    main()
