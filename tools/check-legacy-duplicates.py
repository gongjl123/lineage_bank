"""Rehearse reviewed legacy duplicate cleanup and moved-file imports on a SQLite copy.

The source database is opened read-only. All DELETE/import requests go exclusively
to a new local Java process with a copied JAR and private database; no live API is used.
"""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import socket
import sqlite3
import subprocess
import tempfile
import time
import urllib.request
import urllib.error


def main():
    root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source-db', type=Path, required=True)
    parser.add_argument('--candidates', type=Path, required=True)
    parser.add_argument('--java', default=r'C:\Program Files\Java\jdk-17\bin\java.exe')
    parser.add_argument('--max-heap', default='6g', help='Heap for the isolated full-data test server')
    parser.add_argument('--jar', type=Path, default=root / 'val-start/target/val-start-1.0.0-SNAPSHOT.jar')
    args = parser.parse_args()
    (root / 'var').mkdir(exist_ok=True)
    run = Path(tempfile.mkdtemp(prefix='legacy-duplicates-', dir=root / 'var'))
    print('Rehearsal directory:', run, flush=True)
    baseline = run / 'baseline.sqlite3'
    with sqlite3.connect(args.source_db.resolve().as_uri() + '?mode=ro', uri=True) as source:
        with sqlite3.connect(baseline) as copy:
            source.backup(copy)
    candidates = json.loads(args.candidates.read_text(encoding='utf-8-sig'))['candidates']
    assert candidates, 'No reviewed candidates'
    old_ids = {item['old_dataset_id'] for item in candidates}
    keep_ids = {item['keep_dataset_id'] for item in candidates}
    assert len(old_ids) == len(keep_ids) == len(candidates)
    assert not old_ids.intersection(keep_ids)
    with sqlite3.connect(baseline.as_uri() + '?mode=ro', uri=True) as db:
        rows = {row[0]: dict(line=row[1], filename=row[2], hash=row[3], content=bytes(row[4]))
                for row in db.execute('SELECT d.id,d.line,d.filename,d.hash,p.data FROM documents d '
                                      'JOIN payloads p ON p.key=d.original_key')}
        before = {table: db.execute('SELECT COUNT(*) FROM ' + table).fetchone()[0]
                  for table in ('documents', 'derivations', 'relations')}
        expected = dict(before, documents=before['documents'] - len(old_ids))
        for table in ('derivations', 'relations'):
            extra = sum(db.execute('SELECT COUNT(*) FROM ' + table + ' WHERE document_id=?', (id_,))
                        .fetchone()[0] for id_ in old_ids)
            expected[table] -= extra

    def name(value):
        return value.replace('\\', '/').rsplit('/', 1)[-1].casefold()

    def alias(row):
        return row['line'], name(row['filename']), name(json.loads(row['content'])['script_name'])

    for item in candidates:
        old, keep = rows[item['old_dataset_id']], rows[item['keep_dataset_id']]
        assert old['hash'] == item['old_hash'] and keep['hash'] == item['keep_hash'], 'Stale review'
        assert old['line'] == keep['line'] == item['line']
        assert alias(old) == alias(keep), 'Unrelated documents'
        content_hash = hashlib.sha256(json.dumps((json.loads(keep['content']),), ensure_ascii=False,
                                                 sort_keys=True).encode('utf-8')).hexdigest()
        assert content_hash == item['python_content_hash'], 'Retained version differs from Python review'
    survivors = {id_: row for id_, row in rows.items() if id_ not in old_ids}
    legacy = [row for row in survivors.values() if 'schema_version' not in json.loads(row['content'])]
    assert len({alias(row) for row in legacy}) == len(legacy), 'Unreviewed ambiguous documents remain'
    shutil.copy2(baseline, run / 'test.sqlite3')
    shutil.copy2(args.jar, run / 'app.jar')
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        port = sock.getsockname()[1]
    base = f'http://127.0.0.1:{port}/lineage-service/'

    def request(route, method='GET', body=None, timeout=30):
        data = body if isinstance(body, bytes) else None if body is None else json.dumps(body).encode('utf-8')
        req = urllib.request.Request(base + route, data=data, method=method, headers={
            'Content-Type': 'application/octet-stream' if isinstance(body, bytes) else 'application/json'})
        try:
            with urllib.request.urlopen(req, timeout=timeout) as response:
                return json.load(response)
        except urllib.error.HTTPError as error:
            raise RuntimeError(f'{method} {route}: HTTP {error.code}: '
                               + error.read().decode('utf-8', errors='replace')) from error

    def submit(session, dry_run):
        job_id = request(f'import-sessions/{session}/submit?dry_run={str(dry_run).lower()}', 'POST')['id']
        deadline = time.monotonic() + 180
        while True:
            job = request('import-jobs/' + job_id)
            if job['status'] in ('succeeded', 'failed'):
                assert job['status'] == 'succeeded', job
                return job['result']
            assert time.monotonic() < deadline, 'Import job timeout'
            time.sleep(.1)

    with (run / 'server.log').open('w', encoding='utf-8') as log:
        process = subprocess.Popen([args.java, '-Xmx' + args.max_heap, '-jar', str(run / 'app.jar'),
            '--server.address=127.0.0.1', f'--server.port={port}', '--lineage.database.backend=sqlite',
            f'--lineage.database.url=jdbc:sqlite:{run / "test.sqlite3"}',
            f'--lineage.upload.directory={run / "uploads"}',
            '--lineage.catalog.mapping-file=', '--lineage.catalog.name-dictionary-file='], cwd=run,
            stdout=log, stderr=subprocess.STDOUT, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        try:
            deadline = time.monotonic() + 180
            while True:
                assert process.poll() is None, f'Test server exited ({process.returncode}); see {run / "server.log"}'
                try:
                    request('stats')
                    break
                except OSError:
                    assert time.monotonic() < deadline, 'Startup timeout'
                    time.sleep(.5)
            assert request('document-files?limit=1')['total'] == before['documents']
            print('Verified review; rehearsing cleanup of', len(old_ids), 'records on copy', flush=True)
            deleted = request('documents', 'DELETE', {'ids': sorted(old_ids)}, timeout=180)
            assert deleted['changed'] == len(old_ids), deleted
            assert request('document-files?limit=1')['total'] == expected['documents']
            results = []
            for line in sorted({item['line'] for item in candidates}):
                files = [row for row in survivors.values() if row['line'] == line]
                manifest = [dict(filename='moved-for-check/' + row['filename'], size=len(row['content']),
                                 last_modified=0) for row in files]
                session = request('import-sessions?line=' + line, 'POST', {'documents': manifest})['id']
                print('Reimporting', len(files), line, 'files with changed directories', flush=True)
                for index, row in enumerate(files):
                    request(f'import-sessions/{session}/files/{index}', 'PUT', row['content'])
                for dry_run in (True, False):
                    result = submit(session, dry_run)
                    assert result['changed'] == result['added'] == result['updated'] == 0, result
                    assert result['unchanged'] == len(files) and result['graph_rebuilt'] is False, result
                    results.append(dict(line=line, dry_run=dry_run, unchanged=result['unchanged']))
            with sqlite3.connect((run / 'test.sqlite3').as_uri() + '?mode=ro', uri=True) as db:
                actual = {table: db.execute('SELECT COUNT(*) FROM ' + table).fetchone()[0] for table in expected}
                assert actual == expected, (actual, expected)
                retained = {id_: hash_ for id_, hash_ in db.execute('SELECT id,hash FROM documents')}
                assert retained == {id_: row['hash'] for id_, row in survivors.items()}
                lines = dict(db.execute('SELECT line,COUNT(*) FROM documents GROUP BY line'))
            report = dict(live_database_modified=False, before=before, after=actual, lines=lines,
                          removed_on_copy=len(old_ids), reimports=results, preserved_ids_and_hashes=True)
            (run / 'result.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
            print(json.dumps(report, ensure_ascii=False), flush=True)
        finally:
            process.terminate()
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=10)


if __name__ == '__main__':
    main()
