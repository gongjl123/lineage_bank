"""Exercise upload/validation/import in an isolated server and temporary SQLite database.

Default: 209 synthetic documents. --source-db reads original payloads from an existing
SQLite database in read-only mode; the source database is never passed to the server.
"""
import argparse
import json
from pathlib import Path
import shutil
import socket
import sqlite3
import subprocess
import tempfile
import time
import urllib.request


def main():
    root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source-db', type=Path)
    parser.add_argument('--jar', type=Path, default=root / 'val-start/target/val-start-1.0.0-SNAPSHOT.jar')
    parser.add_argument('--java', default=r'C:\Program Files\Java\jdk-17\bin\java.exe')
    parser.add_argument('--output', type=Path, default=root / 'var/import-flow-result.json')
    parser.add_argument('--baseline', action='store_true', help='Measure import only, without requiring the optimized flow')
    args = parser.parse_args()
    batches = {}
    expected = None
    if args.source_db:
        with sqlite3.connect(args.source_db.resolve().as_uri() + '?mode=ro', uri=True) as connection:
            connection.execute('BEGIN')
            for line, filename, content in connection.execute(
                    'SELECT d.line,d.filename,p.data FROM documents d JOIN payloads p ON p.key=d.original_key ORDER BY d.line,d.id'):
                batches.setdefault(line, []).append((filename, bytes(content)))
            expected = {key: connection.execute('SELECT COUNT(*) FROM ' + table).fetchone()[0]
                        for key, table in [('documents', 'documents'), ('entities', 'entities'),
                                           ('relations', 'relations'), ('derivations', 'derivations')]}
    else:
        files = []
        for index in range(209):
            document = dict(schema_version='1.0', dataset_id=f'progress-{index}', script_name=f'progress-{index}.sql', derivations=[])
            for field in range(40):
                document['derivations'].append(dict(target=f'TEST.T{index}::F{field}',
                    sources=[dict(kind='column', ref=f'TEST.S{index}::F{field}', path='p')],
                    transform_logic={'p': dict(expression=f'T.F{field}', sql_fragment=f'SELECT T.F{field} FROM TEST.S{index} T')}))
            files.append((f'{index}.json', json.dumps(document).encode('utf-8')))
        batches['east'] = files
    assert batches, 'No documents to test'
    run = Path(tempfile.mkdtemp(prefix='lineage-import-flow-'))
    shutil.copy2(args.jar, run / 'app.jar')
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        port = sock.getsockname()[1]
    base = f'http://127.0.0.1:{port}/lineage-service/'

    def request(route, method='GET', body=None):
        data = body if isinstance(body, bytes) else None if body is None else json.dumps(body).encode('utf-8')
        req = urllib.request.Request(base + route, data=data, method=method,
            headers={'Content-Type': 'application/octet-stream' if isinstance(body, bytes) else 'application/json'})
        with urllib.request.urlopen(req, timeout=30) as response:
            return json.load(response)

    def upload(line, files):
        manifest = [dict(filename=name, size=len(content), last_modified=0) for name, content in files]
        session = request('import-sessions?line=' + line, 'POST', {'documents': manifest})['id']
        for index, (_, content) in enumerate(files):
            request(f'import-sessions/{session}/files/{index}', 'PUT', content)
        return session

    results = []

    def submit(session, dry_run, label):
        started = time.monotonic()
        job_id = request(f'import-sessions/{session}/submit?dry_run={str(dry_run).lower()}', 'POST')['id']
        observations = []
        while True:
            job = request('import-jobs/' + job_id)
            state = {key: job.get(key) for key in ('status', 'phase', 'phase_processed', 'phase_total', 'message', 'elapsed_millis')}
            if not observations or any(state[key] != observations[-1][key] for key in ('status', 'phase', 'message')):
                observations.append(state)
                print(label, json.dumps(state, ensure_ascii=True), flush=True)
            if job['status'] in ('succeeded', 'failed'):
                break
            assert time.monotonic() - started < 600, 'Import exceeded ten minutes'
            time.sleep(.05)
        results.append(dict(label=label, seconds=round(time.monotonic() - started, 3),
                            observations=observations, status=job['status'], result=job.get('result')))
        return job

    log = (run / 'server.log').open('w', encoding='utf-8')
    process = subprocess.Popen([args.java, '-Xmx2g', '-jar', str(run / 'app.jar'),
        '--server.address=127.0.0.1', f'--server.port={port}', '--lineage.database.backend=sqlite',
        f'--lineage.database.url=jdbc:sqlite:{run / "test.sqlite3"}', f'--lineage.upload.directory={run / "uploads"}',
        '--lineage.catalog.mapping-file=', '--lineage.catalog.name-dictionary-file='], cwd=run,
        stdout=log, stderr=subprocess.STDOUT, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
    try:
        deadline = time.monotonic() + 60
        while True:
            assert process.poll() is None, f'Server failed: {run / "server.log"}'
            try:
                request('stats')
                break
            except OSError:
                assert time.monotonic() < deadline, 'Server did not start'
                time.sleep(.2)
        assert request('document-files?limit=1')['total'] == 0
        total = 0
        for line, files in batches.items():
            session = upload(line, files)
            if not args.baseline:
                preview = submit(session, True, line + '-validate')
                assert preview['status'] == 'succeeded', preview.get('error')
                assert preview['result']['graph_rebuilt'] is False
                assert preview['result']['graph_analysis_pending'] is True
                assert request('document-files?limit=1')['total'] == total
                assert not any(s['phase'] in ('building', 'writing', 'committing') for s in results[-1]['observations'])
            imported = submit(session, False, line + '-import')
            assert imported['status'] == 'succeeded', imported.get('error')
            total += len(files)
            assert request('document-files?limit=1')['total'] == total
        stats = request('stats')
        if expected:
            assert all(stats[key] == count for key, count in expected.items()), (expected, stats)
        if not args.baseline:
            line = next(reversed(batches))
            files = batches[line]
            unchanged = submit(upload(line, files), False, line + '-unchanged')
            assert unchanged['status'] == 'succeeded'
            assert unchanged['result']['changed'] == 0
            assert unchanged['result']['unchanged'] == len(files)
            assert unchanged['result']['graph_rebuilt'] is False
            assert not any(s['phase'] in ('building', 'writing', 'committing') for s in results[-1]['observations'])
            failed = submit(upload(line, [files[0], ('invalid.json', b'{invalid')]), False, 'invalid-batch')
            assert failed['status'] == 'failed'
            assert request('stats') == stats, 'Invalid batch changed committed graph'
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(dict(run=str(run), source='read-only database' if args.source_db else 'synthetic',
            files=total, stats=stats, results=results, succeeded=True), ensure_ascii=False, indent=2), encoding='utf-8')
        print('PASS:', json.dumps([dict(label=r['label'], seconds=r['seconds']) for r in results]), flush=True)
    finally:
        process.terminate()
        process.wait(timeout=20)
        log.close()


if __name__ == '__main__':
    main()
