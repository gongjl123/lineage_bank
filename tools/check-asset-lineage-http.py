"""Exercise asset APIs and an old/new JAR rollback against a private SQLite database."""
import argparse
import datetime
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


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', type=Path, required=True)
    parser.add_argument('--rollback-jar', type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parent.parent
    run = Path(tempfile.mkdtemp(prefix='lineage-asset-http-'))
    database = run / 'fixture.sqlite3'
    with sqlite3.connect(database) as connection:
        connection.executescript("""
            CREATE TABLE dqc_obj_table(id BIGINT PRIMARY KEY,belong_app TEXT,db_schema TEXT,table_en_name TEXT,table_cn_name TEXT,table_version TEXT,is_use TEXT);
            CREATE TABLE dqc_obj_column(id BIGINT PRIMARY KEY,table_id BIGINT,column_en_name TEXT,column_cn_name TEXT,column_version TEXT);
            INSERT INTO dqc_obj_table VALUES (1,'APP','S','ORG','Organization','1','Y'),(2,'APP','Q','ORG','Other schema','1','Y'),(3,'OTHER','S','ORG','Other application','1','Y');
            INSERT INTO dqc_obj_column VALUES (1,1,'X','Code','1');
        """)
    environment = os.environ.copy()
    environment.update(LINEAGE_DB_BACKEND='sqlite', LINEAGE_DB_URL='jdbc:sqlite:' + str(database), LINEAGE_DB_SCHEMA='',
                       LINEAGE_DQC_SCHEMA='', LINEAGE_DQC_ENABLED='true', LINEAGE_INITIALIZE_SCHEMA='true',
                       LINEAGE_DB_TABLE_PREFIX='lineage_', LINEAGE_API_BASE='/bridge/lineage/api',
                       LINEAGE_UPLOAD_DIR=str(run / 'uploads'), LINEAGE_MAPPING_FILE='', LINEAGE_NAME_DICTIONARY_FILE='')
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0)); port = sock.getsockname()[1]
    origin = 'http://127.0.0.1:' + str(port)
    api = origin + '/bridge/lineage/api/'
    process = None
    checks = []

    def request(path, method='GET', body=None, expected=200):
        data = None if body is None else json.dumps(body).encode()
        req = urllib.request.Request(api + path, data=data, method=method,
                                     headers={} if data is None else {'Content-Type': 'application/json'})
        try:
            response = urllib.request.urlopen(req, timeout=30)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            value = json.load(response)
            assert response.status == expected, (path, response.status, value)
            if expected == 200:
                assert value['code'] == '0', value
                assert response.headers.get('X-Lineage-Revision') is not None, path
        return value.get('result')

    def asset(route, **params):
        return request('asset-lineage/' + route + '?' + urllib.parse.urlencode(params))

    def documents():
        # Stored timestamps have millisecond precision; in-memory imports may have nanoseconds.
        items = request('document-files?limit=200')['items']
        for item in items:
            item['updated_at'] = datetime.datetime.fromisoformat(item['updated_at'].replace('Z', '+00:00')).isoformat(timespec='milliseconds')
        value = sorted(json.dumps(item, sort_keys=True) for item in items)
        (run / ('manifest-' + str(time.time_ns()) + '.json')).write_text(json.dumps(value, indent=2), encoding='utf-8')
        return value

    def start(jar):
        log = (run / ('server-' + str(time.time_ns()) + '.log')).open('wb')
        command = ['C:/Program Files/Java/jdk-17/bin/java.exe', '-Xmx512m', '-Dfile.encoding=UTF-8',
                   '-Dorg.springframework.boot.logging.LoggingSystem=none', '-jar', str(jar.resolve()),
                   '--server.address=127.0.0.1', '--server.port=' + str(port)]
        worker = subprocess.Popen(command, cwd=run, env=environment, stdout=log, stderr=subprocess.STDOUT,
                                  creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        log.close()
        for _ in range(180):
            if worker.poll() is not None: raise RuntimeError('Service failed; inspect ' + str(run))
            try:
                if isinstance(request('stats')['documents'], int): return worker
            except (OSError, AssertionError): pass
            time.sleep(.3)
        worker.terminate(); worker.wait(timeout=30)
        raise RuntimeError('Startup timeout; inspect ' + str(run))

    def stop(worker):
        worker.terminate(); worker.wait(timeout=30)

    try:
        process = start(args.jar)
        metadata = request('catalogs/metadata')
        fixture = json.loads((root / 'val-app/src/test/resources/business-scope.json').read_text(encoding='utf-8'))
        for app, schema in [('APP', 'S'), ('APP', 'Q'), ('OTHER', 'S')]:
            document = fixture if schema == 'S' else json.loads(json.dumps(fixture).replace('S.', 'Q.'))
            request('import', 'POST', {'application': app, 'catalog_version': metadata['version'],
                    'documents': [{'filename': app + '-' + schema + '.json', 'content': document}]})
        before = documents()
        assert asset('resolve', table_name='ORG')['total'] == 3
        assert asset('resolve', table_name='ORG', belong_app='APP')['total'] == 2
        assert asset('resolve', table_name='ORG', schema='S')['total'] == 2
        assert asset('resolve', table_name='ORG', belong_app=' ', schema='')['total'] == 3
        identity = dict(table_name='ORG', belong_app='APP', schema='S')
        unique = asset('resolve', **identity)
        assert unique['status'] == 'unique' and unique['selected']['application'] == 'APP'
        assert asset('resolve', table_name='OR')['status'] == 'not_found'
        assert asset('summary', table_name='ORG')['resolution']['status'] == 'ambiguous'
        assert 'data' not in asset('summary', table_name='ABSENT')
        request('asset-lineage/resolve', expected=400)
        request('asset-lineage/resolve?table_name=%20', expected=422)
        request('asset-lineage/resolve?table_name=ORG&limit=201', expected=422)
        request('asset-lineage/resolve?table_name=ORG&node_id=other', expected=422)
        checks.append('optional conditions, exact lookup, ambiguity, empty filters and input errors')
        summary = asset('summary', **identity)['data']
        assert summary['upstream_count'] == 1 and summary['downstream_count'] == 1
        assert summary['direct_relation_count'] == 2 and summary['relations']['total'] == 2
        assert summary['field_count'] == summary['related_field_count'] == 1
        paged = asset('summary', **identity, offset=1, limit=1)['data']
        assert len(paged['relations']['items']) == 1 and paged['direct_relation_count'] == 2
        for view in ['raw', 'mapped']:
            resolved = asset('resolve', **identity, view=view)['selected']
            wrapped = asset('graph', **identity, view=view)['data']
            old = request('graph?' + urllib.parse.urlencode(dict(id=resolved['id'], view=view)))
            assert wrapped == old
            field = asset('graph', **identity, field_name='X', view=view)['data']['root']
            assert asset('business-tags', **identity, field_name='X', view=view)['data']['total'] == 3
            business = asset('business-lineage', **identity, field_name='X', tag='保函', view=view)['data']
            existing = request('business-lineage?' + urllib.parse.urlencode(dict(id=field, tag='保函', direction='upstream', view=view)))
            assert business == existing
        checks.append('summary totals and pages, raw/mapped graph and business query equivalence')
        patch = {'format_version': 1, 'mappings': [{'source': 'S.ORG', 'target': 'BUSINESS.ORG_B',
                 'source_application': 'APP', 'target_application': 'APP', 'sheets': ['asset-http']}]}
        preview = request('catalogs/preview', 'POST', patch)
        request('catalogs/publish', 'POST', {'patch': patch, 'preview_token': preview['preview_token']})
        original = asset('resolve', **identity)
        business = asset('resolve', table_name='ORG_B', belong_app='APP', schema='BUSINESS')
        assert original['selected']['id'] == business['selected']['id']
        assert asset('resolve', table_name='ORG_B', view='raw')['status'] == 'not_found'
        assert documents() == before
        checks.append('original/mapped aliases share a root and retained documents stay unchanged')
        static = root / 'val-start/src/main/resources/static'
        entries = ['asset-preview.html', 'index.html', 'import-management.html', 'new-import-button.html']
        resources = entries + [p.relative_to(static).as_posix() for p in (static / 'assets/vue').glob('*') if p.is_file()]
        assert len(resources) > len(entries), 'Build the Vue frontend before packaging Java'
        for name in resources:
            with urllib.request.urlopen(origin + '/' + name, timeout=10) as response:
                assert response.read() == (root / 'val-start/src/main/resources/static' / name).read_bytes(), name
        checks.append('served preview and viewer resources match source')
        stable_stats = request('stats')
        stable_resolution = asset('resolve', **identity)
        stable_catalog = request('catalogs')
        (run / 'catalog-before.json').write_text(json.dumps(stable_catalog, indent=2), encoding='utf-8')
        stop(process); process = None
        if args.rollback_jar:
            process = start(args.rollback_jar)
            assert request('stats') == stable_stats
            assert documents() == before
            restored_catalog = request('catalogs')
            (run / 'catalog-restored.json').write_text(json.dumps(restored_catalog, indent=2), encoding='utf-8')
            assert restored_catalog['version'] == stable_catalog['version']
            assert restored_catalog['content'] == stable_catalog['content']
            assert restored_catalog['fingerprint'] == stable_catalog['fingerprint']
            for key in ['table_mapping', 'name_dictionary']:
                # Initialization provenance is filled from storage on a fresh JVM, not a rule change.
                assert {k:v for k,v in restored_catalog[key].items() if k != 'initialized_at'} == {
                    k:v for k,v in stable_catalog[key].items() if k != 'initialized_at'}
            stop(process); process = None
            checks.append('old JAR rollback on the same database preserves documents, mappings and catalog')
        process = start(args.jar)
        assert request('stats') == stable_stats
        assert asset('resolve', **identity) == stable_resolution
        assert documents() == before
        checks.append('updated JAR restart after rollback retains the same asset lookup')
        report = dict(status='passed', isolated_directory=str(run), checks=checks,
                      rollback_rehearsed=bool(args.rollback_jar), production_database_touched=False)
        (run / 'result.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
        print(json.dumps(report, ensure_ascii=False), flush=True)
    finally:
        if process is not None and process.poll() is None: stop(process)


if __name__ == '__main__': main()
