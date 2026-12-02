"""Two independent JVMs on a private SQLite database/shared directory. No source data is changed.

This exercises application coordination and crash recovery, not Docker capacity or GaussDB failover.
"""
import argparse
import hashlib
import json
import os
import re
from pathlib import Path
import shutil
import socket
import sqlite3
import subprocess
import tempfile
import time
import urllib.error
import urllib.request
import urllib.parse

API_BASE = '/lineage-service'


def request(base, route, method='GET', data=None, headers=None):
    payload = json.dumps(data).encode() if data is not None and not isinstance(data, bytes) else data
    req = urllib.request.Request(base + API_BASE + '/' + route, data=payload, method=method,
        headers={'Content-Type': 'application/json', **(headers or {})})
    try:
        response = urllib.request.urlopen(req, timeout=15)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        body = json.load(response)
        if response.status < 400:
            assert body.get('code') == '0', body
            body = body['result']
        return response.status, body, dict(response.headers)


def port():
    with socket.socket() as listener:
        listener.bind(('127.0.0.1', 0))
        return listener.getsockname()[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', type=Path, required=True)
    parser.add_argument('--java-home', type=Path, default=Path(r'C:\Program Files\Java\jdk-17'))
    parser.add_argument('--context-path', default='')
    parser.add_argument('--api-base', default='/lineage-service')
    parser.add_argument('--table-prefix', default='')
    args = parser.parse_args()
    if args.table_prefix and not re.fullmatch(r'[A-Za-z_][A-Za-z0-9_]{0,19}', args.table_prefix):
        parser.error('Invalid table prefix')
    global API_BASE
    API_BASE = args.api_base
    root = Path(__file__).resolve().parent.parent
    run = Path(tempfile.mkdtemp(prefix='cluster-rehearsal-', dir=root / 'var')).resolve()
    database = run / 'cluster.sqlite3'
    jar = run / 'app.jar'
    shutil.copyfile(args.jar.resolve(), jar)
    print('WORKSPACE=' + str(run), flush=True)
    java = str(args.java_home / 'bin/java.exe')
    common = [java, '-Xms128m', '-Xmx1g', '-XX:+ExitOnOutOfMemoryError', '-Dfile.encoding=UTF-8', '-jar', str(jar),
        '--lineage.database.backend=sqlite', '--lineage.web.host-result-envelope=false',
        '--lineage.catalog.mapping-file=', '--lineage.catalog.name-dictionary-file=',
        '--lineage.database.url=jdbc:sqlite:' + str(database), '--lineage.upload.directory=' + str(run / 'uploads'),
        '--lineage.cluster.refresh-interval-millis=500', '--lineage.cluster.write-lease-millis=3000']
    common += ['--lineage.database.table-prefix=' + args.table_prefix, '--lineage.web.api-base=' + API_BASE,
        '--server.servlet.context-path=' + args.context_path]
    processes, logs, checks = {}, [], []
    def start(name, selected_port):
        log = (run / (name + '.log')).open('wb'); logs.append(log)
        process = subprocess.Popen(common + ['--server.port=' + str(selected_port), '--lineage.database.initialize-schema=false'],
            cwd=root, stdout=log, stderr=subprocess.STDOUT, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        processes[name] = process
        base = 'http://127.0.0.1:' + str(selected_port) + args.context_path
        for attempt in range(180):
            if process.poll() is not None: raise AssertionError(name + ' exited: ' + str(process.returncode))
            try:
                if request(base, 'stats')[0] == 200: return base
            except (OSError, ValueError): pass
            time.sleep(.5)
        raise AssertionError(name + ' never became ready')
    def expect(base, route, method='GET', data=None, code=200, headers=None):
        status, body, response_headers = request(base, route, method, data, headers)
        assert status == code, (route, status, body)
        return body, response_headers
    def await_job(base, job):
        for attempt in range(300):
            body, _ = expect(base, 'import-jobs/' + job)
            if body['status'] in ('succeeded', 'failed'):
                assert body['status'] == 'succeeded', body
                return body
            time.sleep(.1)
        raise AssertionError('Task stuck: ' + json.dumps(body))
    def content(identifier):
        return {'schema_version': '1.0', 'dataset_id': identifier, 'script_name': identifier + '.sql',
            'derivations': [{'target': 'S.OUT::ID', 'sources': [{'kind': 'column', 'ref': 'S.INPUT::ID', 'path': 'p'}],
                'transform_logic': {'p': {'expression': 'S.INPUT.ID'}}}]}
    def import_body(identifier):
        return {'documents': [{'filename': identifier + '.json', 'content': content(identifier)}], 'line': 'ybt'}
    def loaded_revision(base):
        _, headers = expect(base, 'stats')
        headers = {key.lower(): value for key, value in headers.items()}
        value = {key: headers['x-lineage-' + key] for key in ('epoch', 'revision', 'publication')}
        assert all(value.values()), value
        return value
    def sql(statement, parameters=()):
        with sqlite3.connect(database, timeout=15) as db: return db.execute(statement, parameters).fetchall()
    try:
        if args.table_prefix:
            sql('CREATE TABLE documents(id TEXT PRIMARY KEY,host_value TEXT)')
            sql("INSERT INTO documents VALUES('host','preserved')")
            sql('CREATE TABLE schema_version(version INTEGER)')
            sql('INSERT INTO schema_version VALUES(123)')
        with (run / 'bootstrap.log').open('wb') as log:
            subprocess.run(common + ['--spring.main.web-application-type=none', '--lineage.bootstrap-only=true'],
                cwd=root, stdout=log, stderr=subprocess.STDOUT, check=True, timeout=120,
                creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        a_port, b_port = port(), port()
        a, b = start('a', a_port), start('b', b_port)
        checks.append('single bootstrap and two independent initialized JVMs')
        data = json.dumps(content('routed')).encode()
        session, _ = expect(a, 'import-sessions?line=ybt', 'POST', {'documents': [{'filename': 'dir/routed.json', 'size': len(data), 'lastModified': 0}]}, code=201)
        sid = session['id']
        expect(b, 'import-sessions/' + sid + '/files/0', 'PUT', data)
        assert expect(a, 'import-sessions/' + sid)[0]['uploaded'] == 1
        preview, _ = expect(b, 'import-sessions/' + sid + '/submit?dry_run=true', 'POST', code=202)
        await_job(a, preview['id'])
        assert expect(a, 'import-sessions/' + sid)[0]['status'] == 'validated'
        commit, _ = expect(a, 'import-sessions/' + sid + '/submit', 'POST', code=202)
        finished = await_job(b, commit['id'])
        duplicate, _ = expect(b, 'import-sessions/' + sid + '/submit', 'POST', code=202)
        assert duplicate['id'] == commit['id']
        revision = finished['result']['revision']
        headers = {'X-Lineage-Epoch': revision['epoch'], 'X-Lineage-Min-Revision': str(revision['revision'])}
        for attempt in range(100):
            status, stats, _ = request(b, 'stats?view=raw', headers=headers)
            if status == 200: break
            assert status == 409
            time.sleep(.1)
        assert status == 200 and stats['documents'] == 1
        checks.append('cross-instance create/upload/preview/submit/poll/idempotency and read-after-write')
        expect(a, 'import', 'POST', import_body('x'))
        expect(b, 'import', 'POST', import_body('y'))
        assert sql('SELECT COUNT(*) FROM ' + args.table_prefix + 'documents')[0][0] == 3
        checks.append('stale writer refresh preserves changes from both JVMs')
        for attempt in range(100):
            ha, hb = loaded_revision(a), loaded_revision(b)
            if ha == hb: break
            time.sleep(.1)
        assert ha == hb
        patch = {'format_version': 1, 'mappings': [{'source': 'S.A', 'target': 'S.B'}]}
        preview, _ = expect(a, 'catalogs/preview', 'POST', patch)
        expect(b, 'catalogs/publish', 'POST', {'patch': patch, 'preview_token': preview['preview_token']})
        checks.append('catalog preview and publication routed to different JVMs')
        # Hold only the application writer lease. Registry transactions remain available.
        sql("UPDATE " + args.table_prefix + "write_coordination SET owner='test-blocker',fence=fence+1,lease_until=?", (int(time.time() * 1000) + 60000,))
        job, _ = expect(a, 'import-jobs?line=ybt', 'POST', import_body('takeover'), code=202)
        time.sleep(.3)
        processes['a'].kill(); processes['a'].wait(timeout=15)
        sql("UPDATE " + args.table_prefix + "write_coordination SET owner='',lease_until=0")
        sql("UPDATE " + args.table_prefix + "shared_records SET updated_at=0 WHERE kind='jobs' AND id=? AND active=1", (job['id'],))
        await_job(b, job['id'])
        assert sql("SELECT COUNT(*) FROM " + args.table_prefix + "documents WHERE filename='takeover.json'")[0][0] == 1
        assert sql('SELECT COUNT(*) FROM ' + args.table_prefix + 'operation_publications WHERE operation_id=?', (job['id'],))[0][0] == 1
        checks.append('kill A while writer unavailable; B recovers durable input exactly once (test clock advanced)')
        a = start('a-restarted', a_port)
        for attempt in range(100):
            revision_a, revision_b = loaded_revision(a), loaded_revision(b)
            if revision_a == revision_b: break
            time.sleep(.1)
        assert revision_a == revision_b
        assert expect(a, 'stats?view=raw')[0]['documents'] == 4
        expect(a, 'stats', code=409, headers={'X-Lineage-Min-Revision': '999999'})
        assert sql('PRAGMA integrity_check') == [('ok',)]
        if args.table_prefix:
            assert sql("SELECT host_value FROM documents WHERE id='host'") == [('preserved',)]
            assert sql('SELECT version FROM schema_version') == [(123,)]
            checks.append('same schema with prefixed lineage tables preserves colliding host table names')
        checks.append('restarted JVM converges; future-version reads rejected; database integrity ok')
        result = {'verified': True, 'jar_sha256': hashlib.sha256(jar.read_bytes()).hexdigest(),
            'checks': checks, 'documents': 4, 'revision': revision_a,
            'context_path': args.context_path, 'api_base': API_BASE, 'table_prefix': args.table_prefix,
            'scope': 'private SQLite; two 1 GiB JVMs; no production capacity or GaussDB failover claim'}
        (run / 'result.json').write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding='utf-8')
        print(json.dumps(result, ensure_ascii=False), flush=True)
    finally:
        for process in processes.values():
            if process.poll() is None: process.terminate()
        for process in processes.values():
            if process.poll() is None:
                try: process.wait(timeout=20)
                except subprocess.TimeoutExpired: process.kill(); process.wait(timeout=10)
        for log in logs: log.close()


if __name__ == '__main__': main()
