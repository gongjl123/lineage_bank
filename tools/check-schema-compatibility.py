"""Compare original-document validation and normalization between two packaged versions.

Uses the preserved SQLite source in read-only mode, one 512 MiB JVM at a time.
Does not connect to the running database, start HTTP applications or submit writes.
"""
import argparse
import ctypes
import hashlib
import json
import os
from pathlib import Path
import shutil
import sqlite3
import subprocess
import threading
import zipfile


def sha(path):
    with Path(path).open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def save(path, value):
    path.write_text(json.dumps(value, ensure_ascii=True, indent=2), encoding='utf-8')


def available_memory():
    class MemoryStatus(ctypes.Structure):
        _fields_ = [('length', ctypes.c_ulong), ('load', ctypes.c_ulong)] + [
            (name, ctypes.c_ulonglong) for name in
            ('total', 'available', 'page_total', 'page_available', 'virtual_total', 'virtual_available', 'extended')]
    status = MemoryStatus()
    status.length = ctypes.sizeof(status)
    assert ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(status))
    return status.available


def run_probe(root, jar, run, database):
    assert available_memory() >= 2 * 2 ** 30, 'Need 2 GiB available before starting the small validation JVM'
    run.mkdir()
    with zipfile.ZipFile(jar) as archive:
        for name in archive.namelist():
            if name.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')) and not name.endswith('/'):
                target = (run / name).resolve()
                assert run in target.parents
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(archive.read(name))
    classes = run / 'classes'
    classes.mkdir()
    source = run / 'SchemaCompatibilityProbe.java'
    shutil.copyfile(root / 'tools/SchemaCompatibilityProbe.java', source)
    cp = os.pathsep.join(str(run / p) for p in ('classes', 'BOOT-INF/classes', 'BOOT-INF/lib/*'))
    java = Path(r'C:\Program Files\Java\jdk-17\bin')
    with (run / 'compile.log').open('wb') as log:
        subprocess.run([str(java / 'javac.exe'), '-J-Xmx256m', '--release', '17', '-encoding', 'UTF-8',
            '-cp', cp, '-d', str(classes), str(source)], stdout=log, stderr=subprocess.STDOUT,
            timeout=60, check=True, creationflags=0x08000000)
    logging = run / 'logback.xml'
    logging.write_text('<configuration><root level="ERROR"/></configuration>', encoding='utf-8')
    content = hashlib.sha256()
    count = 0
    timed_out = threading.Event()
    with (run / 'java.log').open('wb') as log:
        process = subprocess.Popen([str(java / 'java.exe'), '-Xms64m', '-Xmx512m',
            '-XX:+ExitOnOutOfMemoryError', '-Dfile.encoding=UTF-8',
            '-Dlogback.configurationFile=' + str(logging), '-cp', cp, 'SchemaCompatibilityProbe',
            str(run / 'outcomes.jsonl')], stdin=subprocess.PIPE, stdout=log, stderr=subprocess.STDOUT,
            creationflags=0x08000000)

        def abort():
            timed_out.set()
            process.kill()

        timer = threading.Timer(300, abort)
        timer.start()
        try:
            with sqlite3.connect(database.as_uri() + '?mode=ro', uri=True) as connection:
                connection.execute('PRAGMA query_only=ON')
                rows = connection.execute('SELECT d.id,d.line,d.filename,p.data FROM documents d '
                    'JOIN payloads p ON p.key=d.original_key ORDER BY d.id')
                for identity, line, filename, data in rows:
                    original = data if isinstance(data, str) else bytes(data).decode('utf-8')
                    packet = json.dumps(dict(id=identity, line=line, filename=filename, content=original),
                        ensure_ascii=True).encode() + b'\n'
                    content.update(packet)
                    process.stdin.write(packet)
                    count += 1
            process.stdin.close()
            process.wait(timeout=300)
            assert process.returncode == 0 and not timed_out.is_set(), 'Probe failed; see owned run logs'
        finally:
            timer.cancel()
            if process.poll() is None:
                process.kill()
                process.wait(timeout=20)
    outcomes = [json.loads(line) for line in (run / 'outcomes.jsonl').read_text(encoding='utf-8').splitlines()]
    assert count == len(outcomes) == 1556
    summary = dict(artifact_sha256=sha(jar), documents=count, input_sha256=content.hexdigest(),
        accepted=sum(row['accepted'] for row in outcomes), all_test_jvms_stopped=process.poll() is not None)
    save(run / 'summary.json', summary)
    print(json.dumps(dict(stage=run.name, **summary)), flush=True)
    return summary, outcomes


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--before', type=Path, required=True)
    parser.add_argument('--after', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    root = Path(__file__).resolve().parent.parent
    out = args.output.resolve()
    assert (root / 'var') in out.parents and not out.exists(), 'Use a new evidence directory below var'
    assert shutil.disk_usage(root).free >= 8 * 2 ** 30
    out.mkdir(parents=True)
    database = (root / 'var/lineage.sqlite3').resolve()
    original_sha = sha(database)
    assert original_sha == '6631885844685d3d3e7c7a94333ff93f272875355a5296b6b2e017c4f7b90034'
    save(out / 'result.json', dict(verified=False, database_writes_performed=False))
    summaries, outcomes = [], []
    for label, jar in [('before', args.before.resolve()), ('after', args.after.resolve())]:
        summary, rows = run_probe(root, jar, out / label, database)
        summaries.append(summary)
        outcomes.append(rows)
    assert summaries[0]['input_sha256'] == summaries[1]['input_sha256']
    differences = [old['id'] for old, new in zip(*outcomes) if old != new]
    save(out / 'differences.json', differences)
    assert not differences, 'Validation/normalization changed; inspect differences before accepting'
    assert summaries[1]['accepted'] == 1556
    assert sha(database) == original_sha
    result = dict(verified=True, documents=1556, summaries=summaries,
        identical_validation_normalization_and_semantic_issues=True, original_database_sha256=original_sha,
        database_writes_performed=False, database_primary_standby_switch_performed=False,
        commercial_gaussdb_driver_validation_performed=False,
        all_test_jvms_stopped=all(value['all_test_jvms_stopped'] for value in summaries))
    save(out / 'result.json', result)
    print(json.dumps(result), flush=True)


if __name__ == '__main__':
    main()
