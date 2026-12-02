"""Exercise schema 10 -> 11 on isolated copies; never connect to the user's running service."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import socket
import sqlite3
import subprocess
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
RETIRED = {'name_dictionary', 'name_dictionary_config', 'import_batches'}


def snapshot(database):
    with sqlite3.connect(database) as connection:
        names = [row[0] for row in connection.execute("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")]
        return {name: sorted(repr(row) for row in connection.execute('SELECT * FROM "' + name + '"')) for name in names}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--schema10-jar', type=Path, default=ROOT / 'var/table-cleanup-20261102/schema10-application.jar')
    parser.add_argument('--java-home', type=Path, default=Path('C:/Program Files/Java/jdk-17'))
    args = parser.parse_args()
    current = ROOT / 'val-start/target/val-start-1.0.0-SNAPSHOT.jar'
    assert args.schema10_jar.is_file() and current.is_file()
    run = Path(tempfile.mkdtemp(prefix='schema-cleanup-', dir=ROOT / 'var'))
    database = run / 'private.sqlite3'
    sql = (ROOT / 'integration/val-app/sql/lineage-schema-10-to-11-sqlite.sql').read_text(encoding='utf-8').replace('lineage_', '')
    env = {key: value for key, value in os.environ.items() if not key.startswith('LINEAGE_')}
    processes, logs, checks = [], [], []

    def call(port, path, body=None, allow_error=False):
        data = None if body is None else json.dumps(body, ensure_ascii=False).encode('utf-8')
        request = urllib.request.Request(f'http://127.0.0.1:{port}/lineage-service{path}', data=data,
                                         headers={'Content-Type': 'application/json'})
        with urllib.request.urlopen(request, timeout=10) as response:
            value = json.load(response)
        if allow_error and value['code'] != '0':
            return value
        assert value['code'] == '0', value
        return value['result']

    def wait_until(action, seconds=60):
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            try:
                value = action()
                if value:
                    return value
            except (OSError, urllib.error.URLError):
                pass
            time.sleep(.2)
        raise AssertionError('Timed out; see logs in ' + str(run))

    def stop(process):
        if process.poll() is None:
            process.terminate()
            try:
                process.wait(timeout=12)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=5)

    def start(jar, initialize, label):
        with socket.socket() as listener:
            listener.bind(('127.0.0.1', 0))
            port = listener.getsockname()[1]
        assert port != 8770
        output = (run / (label + '.log')).open('wb')
        logs.append(output)
        command = [str(args.java_home / 'bin/java.exe'), '-Xmx512m', '-Dfile.encoding=UTF-8', '-jar', str(jar),
                   '--server.port=' + str(port), '--lineage.web.api-base=/lineage-service',
                   '--lineage.database.backend=sqlite', '--lineage.database.url=jdbc:sqlite:' + str(database),
                   '--lineage.database.table-prefix=', '--lineage.database.managed-data-source=false',
                   '--lineage.database.initialize-schema=' + str(initialize).lower(), '--lineage.catalog.dqc-enabled=false',
                   '--lineage.upload.directory=' + str(run / 'uploads')]
        process = subprocess.Popen(command, cwd=run, env=env, stdout=output, stderr=subprocess.STDOUT,
                                   creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        processes.append(process)
        wait_until(lambda: call(port, '/stats'))
        return process, port

    def reject_copy(label, mutation):
        copy = run / (label + '.sqlite3')
        shutil.copyfile(database, copy)
        with sqlite3.connect(copy) as connection:
            connection.executescript(mutation)
        before = snapshot(copy)
        with sqlite3.connect(copy) as connection:
            connection.execute('PRAGMA foreign_keys=ON')
            try:
                connection.executescript(sql)
            except sqlite3.DatabaseError:
                connection.rollback()
            else:
                raise AssertionError('Unsafe migration accepted: ' + label)
        assert snapshot(copy) == before, label
        checks.append('Migration rejects and rolls back ' + label)

    try:
        old, port = start(args.schema10_jar, True, 'schema10')
        document = {'script_name': 'job.sql', 'derivations': [{'target': 'EAST.T_EAST_YBT_JGGXB::ID',
                    'sources': ['<p>EAST.BD_ORG_JGXXB::ID'], 'transform_logic': {'p': {'expression': 'ID'}}}]}
        request = {'documents': [{'filename': 'lineage.json', 'content': document}]}
        assert call(port, '/import', request)['added'] == 1
        patch = {'format_version': 1, 'names': [{'source_type': 'east', 'table_name_en': 'JGGXB',
                 'table_name_cn': '机构关系表', 'field_name_en': 'ID', 'field_name_cn': '机构编号'}]}
        preview = call(port, '/catalogs/preview', patch)
        call(port, '/catalogs/publish', {'patch': patch, 'previewToken': preview['previewToken']})
        task_id = call(port, '/import-jobs?dryRun=true', request)['id']
        task = wait_until(lambda: (lambda value: value if value['status'] in ('succeeded', 'failed') else None)(
            call(port, '/import-jobs/' + task_id)))
        assert task['status'] == 'succeeded', task
        stop(old)
        with sqlite3.connect(database) as connection:
            assert connection.execute('SELECT version FROM schema_version').fetchone() == (10,)
        before = snapshot(database)
        assert len(before) == 19 and all(name in before for name in RETIRED)
        reject_copy('wrong-version', 'UPDATE schema_version SET version=9;')
        reject_copy('missing-catalog-release', 'UPDATE catalog_state SET version=999999 WHERE id=1;')
        reject_copy('unpublished-legacy-names', 'UPDATE catalog_state SET version=0 WHERE id=1;')
        reject_copy('external-foreign-key', 'PRAGMA foreign_keys=ON; CREATE TABLE external_ref(id INTEGER REFERENCES name_dictionary_config(id)); INSERT INTO external_ref VALUES(1);')
        empty = run / 'empty-catalog.sqlite3'
        shutil.copyfile(database, empty)
        with sqlite3.connect(empty) as connection:
            connection.executescript('UPDATE catalog_state SET version=0 WHERE id=1; DELETE FROM name_dictionary; DELETE FROM catalog_releases;')
            connection.executescript(sql)
            assert connection.execute('SELECT version FROM schema_version').fetchone() == (11,)
        assert len(snapshot(empty)) == 16
        checks.append('Migration also accepts an empty unpublished catalog')
        with sqlite3.connect(database) as connection:
            connection.executescript(sql)
            assert connection.execute('SELECT version FROM schema_version').fetchone() == (11,)
            assert connection.execute('PRAGMA integrity_check').fetchone() == ('ok',)
            assert not connection.execute('PRAGMA foreign_key_check').fetchall()
        after = snapshot(database)
        assert len(after) == 16 and not RETIRED.intersection(after)
        assert {k: v for k, v in before.items() if k not in RETIRED | {'schema_version'}} == {
            k: v for k, v in after.items() if k != 'schema_version'}
        checks.append('19 -> 16 tables; every retained row and catalog payload is identical')
        new, port = start(current, False, 'schema11')
        catalog = call(port, '/catalogs')
        assert len(catalog['content']['names']) == 1, catalog
        node = call(port, '/node?view=mapped&id=' + urllib.parse.quote('column:EAST.T_EAST_YBT_JGGXB::ID', safe=''))
        assert '机构关系表' in json.dumps(node, ensure_ascii=False) and '机构编号' in json.dumps(node, ensure_ascii=False), node
        assert call(port, '/import-jobs/' + task_id)['result']['dryRun'] is True
        document['script_name'] = 'changed.sql'
        conflict = call(port, '/import', request, allow_error=True)
        assert conflict['code'] == 'LINEAGE_INVALID_DATA', conflict
        incoming = next(issue for issue in conflict['result']['issues'] if issue['code'] == 'IMPORT_NAME_CONFLICT')['data']['files'][0]
        selected = incoming['candidates'][0]
        request['documents'][0]['decision'] = dict(action='update', targetId=selected['id'],
                                                   expectedHash=selected['hash'], incomingHash=incoming['incoming_hash'])
        assert call(port, '/import', request)['updated'] == 1
        summary = call(port, '/asset-lineage/summary', {'tableEnName': 'T_EAST_YBT_JGGXB'})
        assert summary['resolution']['status'] == 'unique' and summary['data']['upstreamCount'] == 1, summary
        checks.append('Version-11 restart restores old Chinese names/tasks, then imports updates and queries lineage without retired tables')
        stop(new)
        assert not RETIRED.intersection(snapshot(database))
        report = dict(status='passed', workspace=str(run), checks=checks,
                      schema10_jar_sha256=hashlib.sha256(args.schema10_jar.read_bytes()).hexdigest(),
                      scope='isolated SQLite migration and real JVM restart; GaussDB SQL requires target-environment execution')
        (run / 'result.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
        print(json.dumps(report, ensure_ascii=True))
    finally:
        for process in reversed(processes):
            stop(process)
        for output in logs:
            output.close()


if __name__ == '__main__':
    main()
