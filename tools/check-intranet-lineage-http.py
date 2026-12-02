"""Verify the intranet contract on two temporary JVMs with an isolated SQLite database."""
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
import urllib.request

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-home', type=Path, default=Path('C:/Program Files/Java/jdk-17'))
    args = parser.parse_args()
    jar = ROOT / 'val-start/target/val-start-1.0.0-SNAPSHOT.jar'
    assert jar.is_file(), 'Run Maven verify first'
    run = Path(tempfile.mkdtemp(prefix='intranet-http-', dir=ROOT / 'var'))
    processes, logs, checks = [], [], []
    env = {k: v for k, v in os.environ.items() if not k.startswith('LINEAGE_')}

    def call(port, path, body=None, headers=None):
        data = None if body is None else json.dumps(body, ensure_ascii=False).encode('utf-8')
        request = urllib.request.Request(f'http://127.0.0.1:{port}/lineage-service{path}', data=data,
                                         headers={'Content-Type': 'application/json', **(headers or {})})
        try:
            response = urllib.request.urlopen(request, timeout=8)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            return response.status, dict(response.headers), json.loads(response.read())

    def wait_until(action, seconds=35):
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            try:
                value = action()
                if value:
                    return value
            except (OSError, urllib.error.URLError):
                pass
            time.sleep(.2)
        raise AssertionError('Timed out; see isolated server logs at ' + str(run))

    def start(name, initialize):
        with socket.socket() as listener:
            listener.bind(('127.0.0.1', 0))
            port = listener.getsockname()[1]
        assert port != 8770
        output = (run / (name + '.log')).open('wb')
        logs.append(output)
        command = [str(args.java_home / 'bin/java.exe'), '-Xmx512m', '-Dfile.encoding=UTF-8', '-jar', str(jar),
                   '--server.port=' + str(port), '--lineage.web.api-base=/lineage-service',
                   '--lineage.database.backend=sqlite', '--lineage.database.url=jdbc:sqlite:' + str(run / 'private.sqlite3'),
                   '--lineage.database.table-prefix=', '--lineage.database.managed-data-source=false',
                   '--lineage.database.initialize-schema=' + str(initialize).lower(), '--lineage.catalog.dqc-enabled=false',
                   '--lineage.upload.directory=' + str(run / 'uploads'), '--lineage.cluster.refresh-interval-millis=200']
        process = subprocess.Popen(command, cwd=run, env=env, stdout=output, stderr=subprocess.STDOUT,
                                   creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        processes.append(process)
        wait_until(lambda: call(port, '/stats')[0] == 200, 60)
        return port

    try:
        first, second = start('instance-a', True), start('instance-b', False)
        document = {'script_name': 'job.sql', 'derivations': [{'target': 'YBT.T_EAST_YBT_JGGXB::ID',
                    'sources': ['<p>EAST.BD_ORG_JGXXB::ID'], 'transform_logic': {'p': {'expression': 'ID'}}}]}
        body = {'documents': [{'filename': 'lineage.json', 'content': document}]}
        status, headers, result = call(first, '/import', body)
        assert status == 200 and result['code'] == '0' and result['result']['added'] == 1, result
        revision = int(headers['X-Lineage-Revision'])
        wait_until(lambda: int(call(second, '/stats')[1]['X-Lineage-Revision']) >= revision)
        checks.append('Database commit propagates to the second JVM without restart')
        for port in (first, second):
            status, headers, result = call(port, '/asset-lineage/summary',
                                          {'tableEnName': 'T_EAST_YBT_JGGXB', 'begNum': 1, 'fetchNum': 1})
            assert status == 200 and result['code'] == '0' and result['result']['resolution']['status'] == 'unique', result
            summary = result['result']['data']
            assert summary['upstreamCount'] == 1 and summary['relations']['totalNum'] == 1, summary
            assert 'BD_ORG_JGXXB' in summary['relations']['list'][0]['object']['id'], summary
            assert int(headers['X-Lineage-Revision']) >= revision
            status, _, page = call(port, '/document-files', {'begNum': 2, 'fetchNum': 1})
            assert status == 200 and page['result']['page']['totalNum'] == 1 and page['result']['page']['list'] == [], page
            for view in ('mapped', 'raw'):
                status, _, graph = call(port, '/asset-lineage/graph?tableEnName=T_EAST_YBT_JGGXB&view=' + view)
                assert status == 200 and len(graph['result']['data']['nodes']) >= 2, graph
            status, _, stale = call(port, '/asset-lineage/summary', {'tableEnName': 'T_EAST_YBT_JGGXB'},
                                    {'X-Lineage-Min-Revision': '999999999'})
            assert status == 409 and stale['code'] == 'SNAPSHOT_REFRESHING', stale
            status, _, invalid = call(port, '/document-files', {'begNum': 0, 'fetchNum': 1})
            assert status == 200 and invalid['code'] != '0', invalid
        checks.append('GET graph and POST summary/page contract, empty page totals and stale version rejection on both JVMs')
        with sqlite3.connect(run / 'private.sqlite3') as connection:
            before_catalog = connection.execute('SELECT revision,document_revision,catalog_version FROM data_state WHERE id=1').fetchone()
        patch = {'format_version': 1, 'mappings': [{'source': 'S.UNUSED', 'target': 'S.MAPPED'}]}
        _, _, preview = call(first, '/catalogs/preview', patch)
        status, _, published = call(first, '/catalogs/publish', {'patch': patch, 'previewToken': preview['result']['previewToken']})
        assert status == 200 and published['code'] == '0', published
        wait_until(lambda: any(row['target'] == 'S.MAPPED' for row in call(second, '/catalogs')[2]['result']['content']['mappings']))
        with sqlite3.connect(run / 'private.sqlite3') as connection:
            after_catalog = connection.execute('SELECT revision,document_revision,catalog_version FROM data_state WHERE id=1').fetchone()
        assert after_catalog == (before_catalog[0] + 1, before_catalog[1], before_catalog[2] + 1)
        checks.append('Catalog-only publication advances merged state atomically and refreshes the other JVM without changing document revision')
        status, _, submitted = call(first, '/import-jobs?dryRun=true', body, {'Idempotency-Key': 'intranet-check'})
        assert status == 202 and submitted['code'] == '0', submitted
        task_id = submitted['result']['id']
        task = wait_until(lambda: (lambda value: value if value.get('result', {}).get('status') in ('succeeded', 'failed') else None)(
            call(second, '/import-jobs/' + task_id)[2]))
        assert task['result']['status'] == 'succeeded' and task['result']['result']['dryRun'] is True, task
        checks.append('Persisted asynchronous validation result can be polled from the other JVM')
        with sqlite3.connect(run / 'private.sqlite3') as connection:
            tables = {row[0] for row in connection.execute("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")}
            assert len(tables) == 14 and not {'name_dictionary', 'name_dictionary_config', 'import_batches', 'catalog_state', 'table_mapping_config'}.intersection(tables), tables
            assert connection.execute('SELECT version FROM schema_version').fetchone() == (12,)
        checks.append('Schema 12 has 14 tables; imports and shared tasks do not recreate retired tables')
        report = {'status': 'passed', 'workspace': str(run), 'ports': [first, second], 'checks': checks,
                  'scope': 'isolated SQLite HTTP/JVM integration; no host authentication or GaussDB service'}
        (run / 'result.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
        print(json.dumps(report, ensure_ascii=True))
    finally:
        for process in reversed(processes):
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=12)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait(timeout=5)
        for output in logs:
            output.close()


if __name__ == '__main__':
    main()
