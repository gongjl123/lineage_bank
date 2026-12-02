"""Compare real Java store operations on a private SQLite copy; never clears the source.

Runs the same component workload for any packaged JAR (without the HTTP server),
including two concurrent readers. RSS is sampled on Windows; heap is sampled by
the Java helper. These are allocation/workload peaks, not retained-heap sizes or
proof of a Docker/GaussDB production memory minimum.
"""
import argparse
import ctypes
from ctypes import wintypes
import hashlib
import json
import os
from pathlib import Path
import shutil
import sqlite3
import subprocess
import tempfile
import threading
import time
import zipfile


def inventory(path):
    with sqlite3.connect(path.resolve().as_uri() + '?mode=ro', uri=True) as db:
        return {name: db.execute('SELECT COUNT(*) FROM ' + name).fetchone()[0]
                for name in ('documents', 'payloads', 'entities', 'derivations', 'relations', 'issues',
                             'name_dictionary', 'fsis_table_mappings', 'catalog_releases')}


def manifest(path):
    with sqlite3.connect(path.resolve().as_uri() + '?mode=ro', uri=True) as db:
        rows = list(db.execute('SELECT id,line,filename,hash,original_key,normalized_key,issues,updated_at '
                               'FROM documents ORDER BY id'))
        return hashlib.sha256(json.dumps(rows, ensure_ascii=False).encode('utf-8')).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source-db', required=True, type=Path)
    parser.add_argument('--jar', required=True, type=Path)
    parser.add_argument('--java-home', default=r'C:\Program Files\Java\jdk-17', type=Path)
    parser.add_argument('--max-heap', default='4g')
    parser.add_argument('--label', default='run')
    parser.add_argument('--workload', choices=('write', 'refresh', 'search'), default='write')
    parser.add_argument('--record-allocations', action='store_true', help='Bounded JFR profile; allocation summary excludes post-workload fingerprints')
    args = parser.parse_args()
    root = Path(__file__).resolve().parent.parent
    run = Path(tempfile.mkdtemp(prefix='memory-write-' + args.label + '-', dir=root / 'var'))
    print('WORKSPACE=' + str(run), flush=True)
    before = inventory(args.source_db)
    source_manifest = manifest(args.source_db)
    with sqlite3.connect(args.source_db.resolve().as_uri() + '?mode=ro', uri=True) as db:
        with sqlite3.connect(run / 'test.sqlite3') as target:
            db.backup(target)
    shutil.copyfile(args.jar, run / 'app.jar')
    with zipfile.ZipFile(run / 'app.jar') as jar:
        for name in jar.namelist():
            if name.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')) and not name.endswith('/'):
                target = (run / name).resolve()
                if run not in target.parents:
                    raise ValueError('Unsafe JAR member')
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(jar.read(name))
    classpath = os.pathsep.join(str(run / part) for part in ('classes', 'BOOT-INF/classes', 'BOOT-INF/lib/*'))
    (run / 'classes').mkdir()
    helper = {'write': 'MemoryWriteRehearsal', 'refresh': 'MemoryRefreshRehearsal', 'search': 'SearchRehearsal'}[args.workload]
    subprocess.run([str(args.java_home / 'bin/javac.exe'), '-encoding', 'UTF-8', '-cp', classpath,
                    '-d', str(run / 'classes'), str(root / 'tools' / (helper + '.java'))], check=True)
    command = [str(args.java_home / 'bin/java.exe'), '-Xms512m', '-Xmx' + args.max_heap,
               '-XX:+ExitOnOutOfMemoryError',
               '-Dfile.encoding=UTF-8', '-Xlog:gc:file=gc.log:time,level,tags',
               '-cp', classpath, helper, str(run)]
    if args.record_allocations:
        command.insert(1, '-XX:StartFlightRecording=filename=allocations.jfr,settings=profile,dumponexit=true,maxsize=128m')
    result = dict(workspace=str(run), max_heap=args.max_heap, source_inventory=before,
                  source_manifest=source_manifest,
                  helper_sha256=hashlib.sha256((root / 'tools' / (helper + '.java')).read_bytes()).hexdigest(),
                  runner_sha256=hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
                  jar_sha256=hashlib.sha256((run / 'app.jar').read_bytes()).hexdigest())
    phase = ['startup']
    stop = threading.Event()
    peaks = {}
    process = subprocess.Popen(command, cwd=run, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                               encoding='utf-8', errors='replace',
                               creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
    (run / 'process.json').write_text(json.dumps(dict(pid=process.pid, command=command)), encoding='utf-8')

    def sample():
        if os.name != 'nt':
            return
        class Counters(ctypes.Structure):
            _fields_ = [('cb', wintypes.DWORD), ('PageFaultCount', wintypes.DWORD)] + [
                (name, ctypes.c_size_t) for name in ('PeakWorkingSetSize', 'WorkingSetSize',
                'QuotaPeakPagedPoolUsage', 'QuotaPagedPoolUsage', 'QuotaPeakNonPagedPoolUsage',
                'QuotaNonPagedPoolUsage', 'PagefileUsage', 'PeakPagefileUsage', 'PrivateUsage')]
        kernel = ctypes.WinDLL('kernel32', use_last_error=True)
        kernel.OpenProcess.restype = wintypes.HANDLE
        kernel.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
        kernel.CloseHandle.argtypes = [wintypes.HANDLE]
        psapi = ctypes.WinDLL('psapi', use_last_error=True)
        psapi.GetProcessMemoryInfo.argtypes = [wintypes.HANDLE, ctypes.POINTER(Counters), wintypes.DWORD]
        handle = kernel.OpenProcess(0x410, False, process.pid)
        if not handle:
            return
        try:
            with (run / 'rss.jsonl').open('w', encoding='utf-8') as log:
                while not stop.is_set():
                    # The helper performs canonical output comparisons after the timed workload.
                    if phase[0] == 'complete':
                        stop.wait(.2)
                        continue
                    counters = Counters()
                    counters.cb = ctypes.sizeof(counters)
                    if psapi.GetProcessMemoryInfo(handle, ctypes.byref(counters), counters.cb):
                        row = dict(phase=phase[0], time=time.time(), rss=counters.WorkingSetSize,
                                   private=counters.PrivateUsage)
                        peaks[phase[0]] = max(peaks.get(phase[0], 0), row['rss'])
                        log.write(json.dumps(row) + '\n')
                    stop.wait(.2)
        finally:
            kernel.CloseHandle(handle)

    sampler = threading.Thread(target=sample, daemon=True)
    sampler.start()
    try:
        with (run / 'workload.log').open('w', encoding='utf-8') as log:
            for line in process.stdout:
                log.write(line)
                if line.startswith('METRIC '):
                    event = json.loads(line[7:])
                    phase[0] = event['phase']
                    print(args.label + ': ' + json.dumps(event, ensure_ascii=False), flush=True)
        code = process.wait()
        result.update(exit_code=code, rss_peaks=peaks,
                      source_inventory_unchanged=(inventory(args.source_db) == before
                                                  and manifest(args.source_db) == source_manifest))
        if (run / 'java-result.json').exists():
            result.update(json.loads((run / 'java-result.json').read_text(encoding='utf-8')))
        result['verified'] = code == 0 and result.get('verified', False) and result['source_inventory_unchanged']
        if code == 0:
            result['final_inventory'] = inventory(run / 'test.sqlite3')
            result['verified'] &= result['final_inventory'] == before
            if args.record_allocations:
                subprocess.run([str(args.java_home / 'bin/javac.exe'), '-encoding', 'UTF-8', '-cp', classpath,
                    '-d', str(run / 'classes'), str(root / 'tools/AllocationSummary.java')], check=True)
                subprocess.run([str(args.java_home / 'bin/java.exe'), '-Xmx512m', '-cp', classpath,
                    'AllocationSummary', str(run / 'allocations.jfr'), str(run / 'allocation-summary.json')], check=True)
                result['allocation_summary'] = str(run / 'allocation-summary.json')
        (run / 'result.json').write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding='utf-8')
        print('RESULT=' + json.dumps(dict(verified=result['verified'], exit_code=code, workspace=str(run))), flush=True)
        if not result['verified']:
            raise SystemExit(1)
    finally:
        if process.poll() is None:
            process.terminate()
            process.wait(timeout=30)
        stop.set()
        sampler.join(timeout=5)


if __name__ == '__main__':
    main()
