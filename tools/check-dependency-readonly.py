"""Check a dependency-aligned package against existing openGauss data with one read-only JVM.

Does not start HTTP applications, initialize schemas, submit jobs or change DB roles.
Existing 8770/8769 listeners are recorded and left untouched.
"""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import threading
import time
import zipfile
from gaussdb_rehearsal_support import TestContext, save, sha


def main():
    root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', type=Path, required=True)
    args = parser.parse_args()
    context = TestContext(root)
    run = Path(tempfile.mkdtemp(prefix='cluster-rehearsal-dependency-readonly-', dir=root / 'var')).resolve()
    result = dict(verified=False, artifact_sha256=sha(args.jar), workspace=str(run),
        database_writes_performed=False, database_primary_standby_switch_performed=False,
        full_pair_write_refresh_performed=False, max_heap='3g', minimum_available_gib=5,
        available_before_start_gib=context.metrics.free_memory() / 2 ** 30,
        disk_free_before_gib=shutil.disk_usage(root).free / 2 ** 30,
        original_ports={str(p): context.metrics.port_open(p) for p in (8770, 8769)})
    save(run / 'result.json', result)
    print('WORKSPACE=' + str(run), flush=True)
    if context.metrics.free_memory() < 5 * 2 ** 30 or shutil.disk_usage(root).free < 12 * 2 ** 30:
        result['not_run_reason'] = 'Memory/disk below the declared start threshold'
        save(run / 'result.json', result)
        return
    identity = context.query("SELECT version(),current_database(),current_user,current_setting('transaction_read_only')")[0]
    assert 'opengauss' in identity[0].lower() and identity[1:] == ('regulation', 'gaussdb', 'on')
    assert context.query('SELECT version FROM lineage_java_test.lineage_schema_version') == [(9,)]
    assert context.query('SELECT COUNT(*) FROM lineage_java_test.lineage_documents') == [(1556,)]
    context.assert_idle()
    result['identity'] = dict(server=identity[0], database=identity[1], schema='lineage_java_test', read_only=identity[3])
    result['revision_before'] = context.revision()
    result['source_before'] = context.python_snapshot()
    save(run / 'result.json', result)
    with zipfile.ZipFile(args.jar) as archive:
        for name in archive.namelist():
            if name.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')) and not name.endswith('/'):
                target = (run / name).resolve()
                assert run in target.parents
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(archive.read(name))
    classes = run / 'classes'
    classes.mkdir()
    cp = os.pathsep.join(str(run / p) for p in ('classes', 'BOOT-INF/classes', 'BOOT-INF/lib/*'))
    sources = ['GaussDbFingerprint.java', 'MemoryWriteRehearsal.java']
    for name in sources:
        shutil.copyfile(root / 'tools' / name, run / name)
    shutil.copyfile(__file__, run / Path(__file__).name)
    java = Path(r'C:\Program Files\Java\jdk-17\bin')
    with (run / 'compile.log').open('wb') as log:
        subprocess.run([str(java / 'javac.exe'), '-J-Xmx256m', '--release', '17', '-encoding', 'UTF-8',
            '-cp', cp, '-d', str(classes)] + [str(run / name) for name in sources],
            stdout=log, stderr=subprocess.STDOUT, timeout=90, check=True, creationflags=0x08000000)
    assert context.metrics.free_memory() >= 5 * 2 ** 30, 'Available memory fell before JVM start'
    samples, abort = [], []
    done = threading.Event()
    with (run / 'java.log').open('wb') as log:
        command = [str(java / 'java.exe'), '-Xms512m', '-Xmx3g', '-XX:+ExitOnOutOfMemoryError',
            '-Dfile.encoding=UTF-8', '-cp', cp, 'GaussDbFingerprint', str(run / 'fingerprints.json')]
        process = subprocess.Popen(command, cwd=run, stdin=subprocess.PIPE,
            stdout=log, stderr=subprocess.STDOUT, creationflags=0x08000000)
        result['pid'] = process.pid
        save(run / 'result.json', result)

        def monitor():
            with (run / 'resources.jsonl').open('w', encoding='utf-8') as stream:
                while not done.wait(1):
                    row = dict(time=time.time(), available_memory=context.metrics.free_memory(),
                        free_disk=shutil.disk_usage(root).free, rss=context.metrics.rss(process.pid))
                    samples.append(row)
                    stream.write(json.dumps(row) + '\n')
                    stream.flush()
                    if row['available_memory'] < 1.5 * 2 ** 30 or row['free_disk'] < 8 * 2 ** 30:
                        abort.append('Memory/disk protection threshold reached')
                        process.terminate()
                        return

        meter = threading.Thread(target=monitor, daemon=True)
        meter.start()
        try:
            process.communicate(input=json.dumps(context.config).encode(), timeout=900)
        finally:
            if process.poll() is None:
                process.kill()
                process.wait(timeout=20)
            done.set()
            meter.join(timeout=5)
            result.update(java_exit_code=process.returncode, all_test_jvms_stopped=process.poll() is not None,
                resource_abort=abort, rss_peak=max((row['rss']['rss'] for row in samples if row['rss']), default=0),
                host_available_min=min((row['available_memory'] for row in samples), default=0))
            save(run / 'result.json', result)
    assert process.returncode == 0 and not abort, 'Read-only verifier failed; see owned run directory'
    actual = json.loads((run / 'fingerprints.json').read_text(encoding='utf-8'))
    expected = json.loads((root / 'var/cluster-rehearsal-opengauss-parity-f0c2wyxq/result.json').read_text(encoding='utf-8'))
    assert actual['documents'] == 1556 and actual['database_writes_performed'] is False
    assert len(actual['graph_fingerprints']) == 8 and actual['graph_fingerprints'] == expected['graph_fingerprints']
    assert context.revision() == result['revision_before'], 'Database revision changed during the read-only check'
    result['source_after'] = context.python_snapshot()
    assert result['source_after'] == result['source_before'], 'Python source changed during the check'
    for path in run.glob('*.log'):
        assert context.config['password'] not in path.read_text(encoding='utf-8', errors='replace')
    assert sha(args.jar) == result['artifact_sha256']
    result.update(verified=True, documents=1556, graph_fingerprints=actual['graph_fingerprints'])
    save(run / 'result.json', result)
    print(json.dumps(dict(verified=True, workspace=str(run)), ensure_ascii=True))


if __name__ == '__main__':
    main()
