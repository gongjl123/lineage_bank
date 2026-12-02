"""Full Spring Boot HTTP import in an isolated 3 GiB container; no exposed ports."""
import argparse
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import sqlite3
import subprocess
import sys
import time
import uuid


def module(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    loaded = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(loaded)
    return loaded


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, required=True)
    parser.add_argument('--image', required=True)
    parser.add_argument('--jar', type=Path)
    parser.add_argument('--resume', action='store_true', help='Continue only STD after the preserved three-batch HTTP timeout')
    parser.add_argument('--recheck', action='store_true', help='Restore STD in the audited owned copy to retest post-import admission')
    args = parser.parse_args()
    assert not (args.resume and args.recheck)
    reusing = args.resume or args.recheck
    root = args.root.resolve()
    assert os.name == 'posix' and root.name == 'lineage-container-budget-20261105-2138'
    assert json.loads((root / 'matrix-status.json').read_text())['phase'] == 'complete'
    tools = root / 'tools'
    monitor = module('container_monitor', tools / 'check-import-container-budget.py')
    paired = module('container_pair', tools / 'run-container-budget-matrix.py')
    command, save = monitor.command, monitor.save
    assert shutil.disk_usage(root).free >= (1 if reusing else 22) * 1024**3
    assert monitor.available_memory() >= 4 * 1024**3
    assert args.image == json.loads((root / 'legacy-2g/container-result.json').read_text())['imageId']
    jar = (args.jar or root / 'app.jar').resolve()
    assert jar.parent == root and jar.is_file(), 'Use an explicit preserved test JAR inside this phase'
    run = root / ('http-scope-lock-2g' if args.recheck else 'http-resume-2g' if args.resume else 'http-2g')
    run.mkdir()
    client_output = run / 'client'
    client_output.mkdir()
    database = run / 'test.sqlite3'
    fixture = root / 'fixture'
    if reusing:
        previous = root / ('http-resume-2g' if args.recheck else 'http-2g')
        old = json.loads((previous / 'http-container-result.json').read_text())
        assert old['phase'] == 'failed'
        if args.recheck:
            audit = json.loads((previous / 'publication-audit-status.json').read_text())
            assert audit['phase'] == 'complete' and audit['publishedDataVerified']
            prior_state = audit['publishedState']
        else:
            partial = json.loads((previous / 'partial-publication-proof.json').read_text())
            assert partial['partialPublicationVerified'] and partial['changedDocuments'] == 1458
            prior_state = partial['state']
        for identifier in old['clientIds'] + [old['serverId']]:
            state = json.loads(command(['docker', 'inspect', identifier]).stdout)[0]
            assert not state['State']['Running'] and state['Config']['Labels']['lineage.rehearsal'].startswith('resource-budget-http')
        moved = []
        for name in ('test.sqlite3', 'test.sqlite3-wal', 'test.sqlite3-shm', 'uploads'):
            path = previous / name
            if path.exists():
                assert path.resolve().parent == previous and not path.is_symlink() and not (run / name).exists()
                path.rename(run / name); moved.append(name)
        save(previous / 'continued-in.json', {'destination': str(run), 'movedOwnedFiles': moved, 'originalFailureRemainsFailed': True})
    else:
        shutil.copyfile(fixture / 'source.sqlite3', database)
        shutil.copytree(fixture / 'uploads', run / 'uploads')
    with sqlite3.connect(str(database)) as connection:
        assert connection.execute('PRAGMA journal_mode=WAL').fetchone()[0] == 'wal'
        before = connection.execute('SELECT epoch,revision,document_revision,catalog_version FROM lineage_data_state WHERE id=1').fetchone()
        if reusing:
            assert list(before) == prior_state
            current = dict(connection.execute('SELECT id,hash FROM lineage_documents'))
            manifest = json.loads((fixture / 'fixture.json').read_text())
            assert len(current) == 1556
            for row in manifest['documents']:
                assert current[row['id']] == row['hash' if args.resume and row['line'] == 'std' else 'changedSha256']
        # The component fixture intentionally removes volatile coordination rows.
        # HTTP uploads/jobs require the same four seed locks as LocalStorage's
        # initializer; add them only to this owned copy, preserving business rows.
        locks_before = connection.execute('SELECT kind,generation FROM lineage_shared_record_locks ORDER BY kind').fetchall()
        for kind in ('jobs', 'job-inputs', 'uploads', 'storage'):
            connection.execute('INSERT OR IGNORE INTO lineage_shared_record_locks(kind,generation) VALUES (?,0)', (kind,))
        locks_after = connection.execute('SELECT kind,generation FROM lineage_shared_record_locks ORDER BY kind').fetchall()
        assert {row[0] for row in locks_after} == {'jobs', 'job-inputs', 'uploads', 'storage'}
        save(run / 'http-fixture-initialization.json', {'scope': 'owned HTTP database copy only',
            'reason': 'Restore coordination seeds removed by prepare-full-snapshot-fixture.py',
            'locksBefore': locks_before, 'locksAfter': locks_after, 'businessStateBefore': before})
        node = 'table:YBT.T_EAST_YBT_BHYXYZB'
        assert connection.execute('SELECT count(*) FROM lineage_query_nodes WHERE id=?', (node,)).fetchone()[0] == 1
    connection.close()
    with database.open('rb') as handle:
        os.fsync(handle.fileno())
        os.posix_fadvise(handle.fileno(), 0, 0, os.POSIX_FADV_DONTNEED)
    suffix = uuid.uuid4().hex[:10]
    environment = {
        'LINEAGE_PORT': '8770', 'LINEAGE_DB_BACKEND': 'sqlite',
        'LINEAGE_DB_URL': 'jdbc:sqlite:/work/test.sqlite3', 'LINEAGE_DB_SCHEMA': '',
        'LINEAGE_DB_TABLE_PREFIX': 'lineage_', 'LINEAGE_INITIALIZE_SCHEMA': 'false',
        'LINEAGE_UPLOAD_DIR': '/work/uploads', 'LINEAGE_DQC_ENABLED': 'false',
        'LINEAGE_MAPPING_FILE': '', 'LINEAGE_NAME_DICTIONARY_FILE': '',
        'LINEAGE_QUERY_MODE': 'on-demand', 'LINEAGE_PUBLICATION_ENGINE': 'legacy',
        'LINEAGE_PUBLICATION_MAX_CALCULATION_SECONDS': '2400',
        'LINEAGE_PUBLICATION_WORK_DIRECTORY': '/work/publication-work',
    }
    create = ['docker', 'create', '--name', 'lineage-http-' + suffix,
        '--label', 'lineage.rehearsal=resource-budget-http', '--network', 'none',
        '--cpus', '4', '--memory', '3g', '--memory-swap', '3g', '--restart', 'no',
        '--user', f'{os.getuid()}:{os.getgid()}', '--read-only', '--workdir', '/work',
        '--tmpfs', '/tmp:rw,exec,nosuid,nodev,mode=1777,size=64m',
        '--mount', f'type=bind,src={run},dst=/work',
        '--mount', f'type=bind,src={jar},dst=/app.jar,readonly', '--entrypoint', 'java']
    for key, value in environment.items():
        create.extend(['--env', key + '=' + value])
    create.extend([args.image, '-Xms256m', '-Xmx2g', '-XX:ActiveProcessorCount=4',
        '-XX:+ExitOnOutOfMemoryError', '-Dfile.encoding=UTF-8',
        '-Xlog:gc*:file=/work/gc.log:time,level,tags', '-jar', '/app.jar', '--server.address=127.0.0.1'])
    server = command(create).stdout.strip()
    client_base = ['docker', 'create', '--label', 'lineage.rehearsal=resource-budget-http-client',
        '--network', 'container:' + server, '--cpus', '1', '--memory', '256m', '--memory-swap', '256m',
        '--restart', 'no', '--read-only', '--user', f'{os.getuid()}:{os.getgid()}',
        '--tmpfs', '/tmp:rw,exec,nosuid,nodev,mode=1777,size=32m',
        '--mount', f'type=bind,src={fixture},dst=/fixture,readonly',
        '--mount', f'type=bind,src={root / ("helper-scope-lock" if args.recheck else "helper-resume" if args.resume else "helper")},dst=/helper,readonly',
        '--mount', f'type=bind,src={root / "legacy-2g/unpacked"},dst=/app,readonly',
        '--mount', f'type=bind,src={client_output},dst=/client', '--entrypoint', 'java', args.image,
        '-Xms32m', '-Xmx128m', '-XX:ActiveProcessorCount=1', '-Dfile.encoding=UTF-8',
        '-cp', '/helper:/app/BOOT-INF/lib/*', 'ContainerHttpImportRehearsal', '/fixture', '/client', node]
    proof = {'phase': 'starting', 'serverId': server, 'imageId': args.image, 'environment': environment,
        'sourceBusinessWrites': False, 'backend': 'isolated SQLite mirror', 'cpus': 4,
        'memory': 3 * 1024**3, 'heap': 2 * 1024**3, 'sourceState': before,
        'jarPath': str(jar), 'jarSha256': monitor.digest(jar), 'fixtureSha256': monitor.digest(fixture / 'fixture.json'),
        'httpClientOutsideApplicationCgroup': True, 'clientIds': [], 'startedAt': time.time()}
    proof['resumedAfterHttpTimeout'] = args.resume
    proof['focusedScopeLockRecheck'] = args.recheck
    save(run / 'http-container-result.json', proof)
    command(['docker', 'start', server])
    stopped, cgroup, rss_peak, memory_peak, disk_peak, work_peak = None, None, 0, 0, 0, 0
    started = time.monotonic()
    active_client = None
    diagnostic_taken = False
    try:
        # First prove that the real JAR can serve page/stats/graph requests before
        # uploading the entire corpus. Both clients share only its isolated network.
        active_client = command(client_base + ['smoke']).stdout.strip()
        proof['clientIds'].append(active_client)
        command(['docker', 'start', active_client])
        proof['phase'] = 'smoke'
        save(run / 'http-container-result.json', proof)
        with (run / 'http-container-samples.jsonl').open('w') as stream:
            while True:
                state = json.loads(command(['docker', 'inspect', server]).stdout)[0]
                client = json.loads(command(['docker', 'inspect', active_client]).stdout)[0]
                limits = state['HostConfig']
                assert limits['Memory'] == limits['MemorySwap'] == 3 * 1024**3
                assert limits['NanoCpus'] == 4000000000 and limits['NetworkMode'] == 'none'
                if not state['State']['Running']:
                    raise RuntimeError('Application exited: ' + json.dumps(state['State']))
                pid = state['State']['Pid']
                if cgroup is None:
                    cgroup, version = monitor.cgroup_location(pid)
                    proof['kernelCpuLimits'] = monitor.cpu_limits(pid, 4)
                sample = monitor.cgroup_sample(cgroup, version)
                assert sample.get('memory.limit_in_bytes' if version == 1 else 'memory.max') == 3 * 1024**3
                assert sample.get('memory.memsw.limit_in_bytes' if version == 1 else 'memory.swap.max') == (3 * 1024**3 if version == 1 else 0)
                sample['seconds'] = time.monotonic() - started
                proc = Path(f'/proc/{pid}/status').read_text()
                found = re.search(r'VmHWM:\s+(\d+) kB', proc)
                if found:
                    rss_peak = max(rss_peak, int(found[1]) * 1024)
                memory_peak = max(memory_peak, *(sample.get(k, 0) for k in ('memory.max_usage_in_bytes', 'memory.peak', 'memory.current')))
                size = 0
                for path in run.glob('test.sqlite3*'):
                    try:
                        size += path.stat().st_size
                    except FileNotFoundError:
                        pass
                disk_peak = max(disk_peak, size)
                sample['databaseDiskBytes'] = size
                work_size = 0
                for path in (run / 'publication-work').rglob('*'):
                    try:
                        if path.is_file():
                            work_size += path.stat().st_size
                    except FileNotFoundError:
                        pass
                work_peak = max(work_peak, work_size)
                sample['preparationWorkspaceBytes'] = work_size
                progress_file = client_output / 'http-progress.json'
                if reusing and not diagnostic_taken and progress_file.exists():
                    current_progress = json.loads(progress_file.read_text())
                    waiting = current_progress['phase'] == 'next-session-check' or (current_progress['phase'] == 'upload' and current_progress['done'] == 0)
                    if waiting and time.time()*1000-current_progress['timeMillis'] > 20000:
                        diagnostic_taken = True
                        diagnostic_started = time.time()
                        diagnostic = command(['docker','exec',server,'/opt/java/openjdk/bin/jcmd','-J-Xmx32m','1','Thread.print'],check=False)
                        (run / 'waiting-thread-dump.txt').write_text(diagnostic.stdout + diagnostic.stderr)
                        proof['waitingDiagnostic'] = {'startedAt': diagnostic_started, 'seconds': time.time()-diagnostic_started, 'exitCode': diagnostic.returncode}
                stream.write(json.dumps(sample) + '\n'); stream.flush()
                if not client['State']['Running']:
                    if client['State']['ExitCode'] or client['State']['OOMKilled']:
                        raise RuntimeError('HTTP client failed: ' + json.dumps(client['State']))
                    if proof['phase'] == 'smoke':
                        assert json.loads((client_output / 'http-smoke.json').read_text())['verified']
                        active_client = command(client_base + (['restore-std'] if args.recheck else ['only-std'] if args.resume else [])).stdout.strip()
                        proof['clientIds'].append(active_client)
                        command(['docker', 'start', active_client])
                        proof['phase'] = 'importing-std-admission-recheck' if args.recheck else 'importing-std-resume' if args.resume else 'importing-four-line-snapshots'
                        save(run / 'http-container-result.json', proof)
                    else:
                        assert json.loads((client_output / 'http-result.json').read_text())['verified']
                        break
                if time.monotonic()-started > 100 * 60:
                    stopped = 'owned-http-test-timeout'
                elif monitor.available_memory() < 512 * 1024**2 or shutil.disk_usage(root).free < 1024**3:
                    stopped = 'host-resource-guard'
                if stopped:
                    raise RuntimeError(stopped)
                time.sleep(1)
        proof['httpWorkflowVerified'] = True
    except Exception as error:
        proof['error'] = str(error)
        raise
    finally:
        proof['serverStateBeforeStop'] = json.loads(command(['docker', 'inspect', server]).stdout)[0]['State']
        for identifier in proof['clientIds'] + [server]:
            state = json.loads(command(['docker', 'inspect', identifier]).stdout)[0]
            if state['State']['Running']:
                command(['docker', 'stop', '--time', '180' if identifier == server else '20', identifier])
            logs = command(['docker', 'logs', identifier], check=False)
            (run / (('server' if identifier == server else identifier[:12]) + '.log')).write_text(logs.stdout + logs.stderr)
        proof['serverStateAfterStop'] = json.loads(command(['docker', 'inspect', server]).stdout)[0]['State']
        proof.update(rssPeak=rss_peak, cgroupMemoryPeak=memory_peak, databaseDiskPeak=disk_peak, preparationWorkspaceDiskPeak=work_peak, stopped=stopped,
                     monitorSeconds=time.monotonic()-started, phase='checking' if proof.get('httpWorkflowVerified') else 'failed')
        save(run / 'http-container-result.json', proof)
    if args.recheck:
        with sqlite3.connect(database.as_uri() + '?mode=ro', uri=True) as connection:
            rows = dict(connection.execute('SELECT id,hash FROM lineage_documents'))
            assert len(rows) == 1556
            assert all(rows[row['id']] == row['hash' if row['line'] == 'std' else 'changedSha256'] for row in manifest['documents'])
            published = list(connection.execute('SELECT epoch,revision,document_revision,catalog_version FROM lineage_data_state WHERE id=1').fetchone())
            assert published == [before[0], before[1]+1, before[2]+1, before[3]]
            assert connection.execute('PRAGMA integrity_check').fetchall() == [('ok',)]
            assert not connection.execute('PRAGMA foreign_key_check').fetchall()
        save(run / 'published-input-proof.json', {'allInputHashesVerified': True, 'publishedState': published,
             'documents': 1556, 'scope': 'STD restored; focused admission regression, not four-batch acceptance'})
        proof.update(phase='complete', complete=True, completedAt=time.time(), focusedScopeLockVerified=True)
        save(run / 'http-container-result.json', proof)
        return
    fingerprints = module('http_fingerprints', tools / 'check-full-snapshot-memory.py')
    projections = module('http_search', tools / 'check-full-projection.py')
    comparison = module('http_comparison', tools / 'compare-full-snapshot-results.py')
    save(run / 'fingerprints.json', fingerprints.fingerprints(database))
    save(run / 'semantic-fingerprints.json', {table: comparison.semantic_table(database, table) for table in ('payloads', 'query_nodes')})
    save(run / 'search-fingerprints.json', projections.search_fingerprints(database))
    published = comparison.verify_inputs(run, json.loads((fixture / 'fixture.json').read_text()), {'workload': 'full'})
    publications = 1 if args.resume else 4
    assert published == [before[0], before[1]+publications, before[2]+publications, before[3]], published
    save(run / 'published-input-proof.json', {'allInputHashesVerified': True, 'publishedState': published, 'documents': 1556})
    parity = paired.compare_semantics(root / 'reference', run)
    save(run / 'native-parity.json', parity)
    assert parity['verified'], 'Complete HTTP publication differs from the native baseline'
    proof.update(phase='complete', complete=True, completedAt=time.time(), nativeParityVerified=True)
    save(run / 'http-container-result.json', proof)


if __name__ == '__main__':
    main()
