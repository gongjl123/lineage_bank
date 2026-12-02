"""Full-data HTTP and two-JVM rehearsal on one private SQLite copy.

Windows localhost only. Never starts 8770, writes source data, or changes database topology.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
import ctypes
from ctypes import wintypes
import hashlib
import http.client
import importlib.util
import json
import math
import os
from pathlib import Path
import shutil
import socket
import sqlite3
import subprocess
import tempfile
import threading
import time
import traceback
import urllib.parse
import urllib.request
import urllib.error

GIB = 2 ** 30
FLAGS = getattr(subprocess, 'CREATE_NO_WINDOW', 0)


def loaded_revision(headers):
    headers = {key.lower(): value for key, value in headers.items()}
    result = {key: headers['x-lineage-' + key] for key in ('epoch', 'revision', 'publication')}
    assert all(result.values()), result
    result['revision'] = int(result['revision'])
    return result


def sha(path):
    digest = hashlib.sha256()
    with Path(path).open('rb') as stream:
        for block in iter(lambda: stream.read(8 * 1024 * 1024), b''):
            digest.update(block)
    return digest.hexdigest()


def save(path, data):
    temporary = path.with_suffix(path.suffix + '.tmp')
    temporary.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding='utf-8')
    temporary.replace(path)


def canonical(data):
    return hashlib.sha256(json.dumps(data, ensure_ascii=False, sort_keys=True,
                                    separators=(',', ':')).encode()).hexdigest()


def port_open(port):
    with socket.socket() as client:
        client.settimeout(.3)
        return client.connect_ex(('127.0.0.1', port)) == 0


def free_memory():
    class Memory(ctypes.Structure):
        _fields_ = [('length', wintypes.DWORD), ('load', wintypes.DWORD)] + [
            (name, ctypes.c_ulonglong) for name in ('total', 'available', 'page_total',
            'page_available', 'virtual_total', 'virtual_available', 'extended')]
    state = Memory(); state.length = ctypes.sizeof(state)
    if not ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(state)):
        raise OSError('Cannot read host memory')
    return state.available


def rss(pid):
    class Counters(ctypes.Structure):
        _fields_ = [('cb', wintypes.DWORD), ('faults', wintypes.DWORD)] + [
            (name, ctypes.c_size_t) for name in ('peak', 'rss', 'quota_peak', 'quota',
            'nonpaged_peak', 'nonpaged', 'pagefile', 'pagefile_peak', 'private')]
    kernel = ctypes.WinDLL('kernel32', use_last_error=True)
    kernel.OpenProcess.restype = wintypes.HANDLE
    kernel.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
    kernel.CloseHandle.argtypes = [wintypes.HANDLE]
    psapi = ctypes.WinDLL('psapi', use_last_error=True)
    psapi.GetProcessMemoryInfo.argtypes = [wintypes.HANDLE, ctypes.POINTER(Counters), wintypes.DWORD]
    handle = kernel.OpenProcess(0x410, False, pid)
    if not handle:
        return None
    try:
        state = Counters(); state.cb = ctypes.sizeof(state)
        if psapi.GetProcessMemoryInfo(handle, ctypes.byref(state), state.cb):
            return {'rss': state.rss, 'private': state.private}
    finally:
        kernel.CloseHandle(handle)


def request(base, route, method='GET', data=None, headers=None, timeout=180):
    payload = json.dumps(data, ensure_ascii=False).encode() if data is not None and not isinstance(data, bytes) else data
    req = urllib.request.Request(base + '/lineage-service/' + route, data=payload, method=method,
        headers={'Content-Type': 'application/json', **(headers or {})})
    try:
        response = urllib.request.urlopen(req, timeout=timeout)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        body = json.load(response)
        if response.status < 400:
            assert body.get('code') == '0', body
            body = body['result']
        return response.status, body, dict(response.headers)


def expect(base, route, method='GET', data=None, code=200, headers=None):
    status, body, response_headers = request(base, route, method, data, headers)
    assert status == code, (route, status, body)
    return body, response_headers


def route(name, **parameters):
    return name + '?' + urllib.parse.urlencode(parameters)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', required=True, type=Path)
    parser.add_argument('--baseline', required=True, type=Path)
    parser.add_argument('--source-db', required=True, type=Path)
    parser.add_argument('--journal-mode', choices=('delete', 'wal'), default='delete',
                        help='Explicit journal mode on the private test copy only')
    parser.add_argument('--java-home', default=r'C:\Program Files\Java\jdk-17', type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parent.parent
    assert os.name == 'nt' and not port_open(8770), 'Requires Windows and stopped original service'
    assert free_memory() >= 8 * GIB and shutil.disk_usage(root).free >= 12 * GIB, 'Insufficient starting resources'
    spec = importlib.util.spec_from_file_location('memory_helper', root / 'tools/check-memory-write.py')
    helper = importlib.util.module_from_spec(spec); spec.loader.exec_module(helper)
    source = args.source_db.resolve()
    assert source == (root / 'var/lineage.sqlite3').resolve()
    original_jar = root / 'var/ha-upgrade-20261026-103005/lineage-bank.jar'
    source_before = dict(sha256=sha(source), manifest=helper.manifest(source), inventory=helper.inventory(source),
                         original_jar_sha256=sha(original_jar))
    assert source_before['inventory']['documents'] == 1556
    assert sha(args.jar) == 'a75ca3ca392659ff25973ffdc87723443505b88c05bb0c239ceb91b0f9a27fc0'
    assert sha(args.baseline) == '5221f58123e87d2f2fded1f97dd3d45d883fd2da6ea31c6efd3ba803051ec0b0'
    run = Path(tempfile.mkdtemp(prefix='cluster-rehearsal-phase7-', dir=root / 'var')).resolve()
    shutil.copyfile(__file__, run / 'runner.py')
    database = run / 'test.sqlite3'
    with sqlite3.connect(source.as_uri() + '?mode=ro', uri=True) as db:
        assert db.execute('SELECT COUNT(*) FROM shared_records WHERE active=1').fetchone()[0] == 0
        with sqlite3.connect(database) as target:
            db.backup(target)
    with sqlite3.connect(database) as target:
        mode = target.execute('PRAGMA journal_mode=' + args.journal_mode).fetchone()[0]
        assert mode == args.journal_mode
    uploads = run / 'uploads'; uploads.mkdir()
    shutil.copyfile(root / 'var/uploads/.lineage-storage-id', uploads / '.lineage-storage-id')
    shutil.copyfile(args.jar, run / 'app.jar')
    shutil.copyfile(args.baseline, run / 'baseline.jar')
    state = dict(verified=False, workspace=str(run), phase='prepared', source_before=source_before,
                 private_sqlite_journal_mode=mode,
                 jar_sha256=sha(args.jar), baseline_sha256=sha(args.baseline),
                 runner_sha256=sha(__file__), max_heap_per_jvm='3g', checks=[], processes=[],
                 excluded=['database primary/standby switching', 'deployment implementation', 'val-app migration'],
                 host='Windows localhost; no VM or Docker')
    save(run / 'result.json', state)
    print('WORKSPACE=' + str(run), flush=True)
    processes = {}; logs = []; stop = threading.Event(); abort = []; current_phase = ['prepared']
    memory_peaks = {}; samples = []; latencies = []; latencies_lock = threading.Lock()

    def mark(phase):
        current_phase[0] = phase; state['phase'] = phase
        save(run / 'result.json', state)
        print('PHASE=' + phase, flush=True)

    def healthy():
        if abort:
            raise RuntimeError(abort[0])
        for name, process in list(processes.items()):
            if process.poll() is not None:
                raise RuntimeError(name + ' exited unexpectedly: ' + str(process.returncode))

    def sample():
        last_heap = 0
        with (run / 'resources.jsonl').open('w', encoding='utf-8') as log:
            while not stop.wait(1):
                try:
                    available = free_memory(); free_disk = shutil.disk_usage(run).free
                    row = dict(time=time.time(), phase=current_phase[0], available_memory=available, free_disk=free_disk, processes={})
                    for name, process in list(processes.items()):
                        if process.poll() is None:
                            counters = rss(process.pid)
                            if counters:
                                row['processes'][name] = counters
                                memory_peaks[name] = max(memory_peaks.get(name, 0), counters['rss'])
                    if time.monotonic() - last_heap >= 10:
                        for name, process in list(processes.items()):
                            if process.poll() is None:
                                read = subprocess.run([str(args.java_home / 'bin/jstat.exe'), '-gc', str(process.pid)],
                                    capture_output=True, encoding='utf-8', timeout=8, creationflags=FLAGS)
                                lines = read.stdout.splitlines()
                                if len(lines) >= 2:
                                    row.setdefault('jstat', {})[name] = dict(zip(lines[0].split(), lines[1].split()))
                        last_heap = time.monotonic()
                    samples.append(row); log.write(json.dumps(row) + '\n'); log.flush()
                    if available < 1.5 * GIB or free_disk < 8 * GIB:
                        abort.append('Resource guard: memory or disk below limit')
                        for process in list(processes.values()):
                            if process.poll() is None: process.terminate()
                        return
                except Exception as error:
                    abort.append('Resource sampler failed: ' + str(error))
                    return

    sampler = threading.Thread(target=sample, daemon=True); sampler.start()

    def start(name, jar):
        with socket.socket() as listener:
            listener.bind(('127.0.0.1', 0)); selected = listener.getsockname()[1]
        assert selected not in (8770, 8769)
        temporary = run / (name + '-tmp'); temporary.mkdir()
        command = [str(args.java_home / 'bin/java.exe'), '-Xms512m', '-Xmx3g', '-XX:+ExitOnOutOfMemoryError',
            '-Dfile.encoding=UTF-8', '-Djava.io.tmpdir=' + str(temporary),
            '-Xlog:gc*:file=' + name + '-gc.log:time,level,tags', '-jar', str(jar),
            '--server.address=127.0.0.1', '--server.port=' + str(selected),
            '--lineage.database.backend=sqlite', '--lineage.database.url=jdbc:sqlite:' + str(database),
            '--lineage.database.initialize-schema=false', '--lineage.database.table-prefix=',
            '--lineage.web.api-base=/lineage-service', '--lineage.web.host-result-envelope=false',
            '--lineage.catalog.mapping-file=', '--lineage.catalog.name-dictionary-file=',
            '--lineage.upload.directory=' + str(uploads), '--lineage.cluster.refresh-interval-millis=1000',
            '--lineage.cluster.write-lease-millis=120000']
        environment = {key: value for key, value in os.environ.items() if not key.startswith('LINEAGE_')}
        log = (run / (name + '.log')).open('wb'); logs.append(log)
        process = subprocess.Popen(command, cwd=run, env=environment, stdout=log, stderr=subprocess.STDOUT, creationflags=FLAGS)
        processes[name] = process
        state['processes'].append(dict(name=name, pid=process.pid, port=selected, command=command))
        save(run / 'result.json', state)
        base = 'http://127.0.0.1:' + str(selected)
        deadline = time.monotonic() + 240
        while time.monotonic() < deadline:
            healthy()
            try:
                if request(base, 'stats', timeout=3)[0] == 200:
                    return base
            except (OSError, ValueError):
                pass
            time.sleep(.5)
        raise AssertionError(name + ' not ready')

    def terminate(name, force=False):
        process = processes.pop(name)
        if process.poll() is None:
            process.kill() if force else process.terminate()
            try: process.wait(timeout=20)
            except subprocess.TimeoutExpired: process.kill(); process.wait(timeout=10)

    def await_job(base, identifier, timeout=420):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            healthy()
            body, _ = expect(base, 'import-jobs/' + identifier)
            if body['status'] in ('succeeded', 'failed'):
                assert body['status'] == 'succeeded', body
                return body
            time.sleep(.5)
        raise AssertionError('Task timed out: ' + json.dumps(body, ensure_ascii=False))

    def sql(statement, parameters=()):
        with sqlite3.connect(database, timeout=30) as db:
            return db.execute(statement, parameters).fetchall()

    def converge(a, b, timeout=240):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            healthy()
            ha = loaded_revision(expect(a, 'stats')[1]); hb = loaded_revision(expect(b, 'stats')[1])
            if ha == hb:
                return ha
            time.sleep(.5)
        raise AssertionError('Instances did not converge')

    def compatibility_cases(base):
        cases = []
        for view in ('raw', 'mapped'):
            initial, _ = expect(base, route('nodes', view=view, kind='column', limit=2))
            node = initial['items'][0]
            queries = ['', '账户', 'ID', node['qualified_name'], ' ', '__phase7_no_match__']
            parameters = [dict(q=q) for q in queries] + [dict(offset=7, limit=3), dict(offset=-2, limit=3),
                dict(offset=2147483647, limit=3), dict(kind='table'), dict(namespace=node['namespace']),
                dict(status='defined'), dict(status='external'), dict(line='east'), dict(line='ybt'),
                dict(parent_id=node['parent_id']), dict(limit=1), dict(limit=200)]
            for values in parameters:
                cases.append((route('nodes', **dict(dict(view=view, kind='column', limit=10), **values)), 200))
            for values, status in [(dict(limit=0), 422), (dict(limit=201), 422),
                                   (dict(parent_id='missing-phase7'), 200 if view == 'raw' else 422)]:
                cases.append((route('nodes', view=view, kind='column', **values), status))
            for name, values in [('node', {}), ('graph', dict(depth=1, max_nodes=20, max_edges=50)),
                                 ('evidence', dict(limit=5)), ('definitions', dict(limit=5))]:
                cases.append((route(name, view=view, id=node['id'], **values), 200))
        return cases

    def execute_cases(base, cases):
        values = []
        for url, status in cases:
            body, _ = expect(base, url, code=status)
            values.append(dict(route=url, status=status, sha256=canonical(body)))
        return values


    def reader(base, label, done, urls):
        index = 0
        while not done.is_set():
            url = urls[index % len(urls)]; index += 1
            phase = current_phase[0]; started = time.perf_counter()
            try:
                status, body, headers = request(base, url, timeout=30)
                assert status == 200 and isinstance(body['items'], list), (status, body)
                assert len(body['items']) <= 50
                assert headers.get('X-Lineage-Epoch') and headers.get('X-Lineage-Revision')
                error = None
            except Exception as problem:
                status = None; error = str(problem)
            with latencies_lock:
                latencies.append(dict(phase=phase, instance=label, route=url, status=status,
                    milliseconds=(time.perf_counter()-started)*1000, error=error))
            if error:
                abort.append('Concurrent HTTP query failed: ' + error); return
            done.wait(.1)

    readers_done = threading.Event(); readers = []
    try:
        mark('baseline-http')
        old = start('baseline', run / 'baseline.jar')
        cases = compatibility_cases(old)
        baseline_cases = execute_cases(old, cases)
        old_stats = {view: expect(old, 'stats?view=' + view)[0] for view in ('raw', 'mapped')}
        save(run / 'baseline-http.json', dict(cases=baseline_cases, stats=old_stats))
        terminate('baseline')
        mark('candidate-http')
        a = start('a', run / 'app.jar')
        actual = execute_cases(a, cases)
        assert actual == baseline_cases
        assert {view: expect(a, 'stats?view=' + view)[0] for view in ('raw', 'mapped')} == old_stats
        state['compatibility_cases'] = len(cases)
        state['checks'].append('full-data old/new HTTP responses, stats, ordering, filters, pagination and errors equal')
        mark('two-jvm-startup')
        b = start('b', run / 'app.jar')
        state['initial_revision'] = converge(a, b)
        for base in (a, b):
            assert expect(base, 'stats?view=raw')[0]['documents'] == 1556
        state['checks'].append('two independent 3 GiB HTTP JVMs load the complete 1556-document database and converge')
        urls = [route('nodes', view=view, kind='column', limit=50, q=query)
                for view in ('raw', 'mapped') for query in ('', '账户', 'ID')]
        mark('read-only')
        for label, base in [('a', a), ('b', b)]:
            thread = threading.Thread(target=reader, args=(base, label, readers_done, urls), daemon=True)
            thread.start(); readers.append(thread)
        for _ in range(150): healthy(); time.sleep(.1)

        # An unchanged actual source document exercises upload/preview/commit without graph mutation.
        with sqlite3.connect(source.as_uri() + '?mode=ro', uri=True) as db:
            identifier, line, filename, raw = db.execute('SELECT d.id,d.line,d.filename,p.data FROM documents d '
                'JOIN payloads p ON p.key=d.original_key ORDER BY d.id LIMIT 1').fetchone()
        original = json.loads(raw)
        raw_bytes = json.dumps(original, ensure_ascii=False).encode()
        mark('cross-instance-upload')
        session, _ = expect(a, 'import-sessions?line=' + line, 'POST',
            {'documents': [dict(filename=filename, size=len(raw_bytes), lastModified=0)]}, code=201)
        sid = session['id']
        expect(b, 'import-sessions/' + sid + '/files/0', 'PUT', raw_bytes)
        preview, _ = expect(b, 'import-sessions/' + sid + '/submit?dry_run=true', 'POST', code=202)
        await_job(a, preview['id'])
        commit, _ = expect(a, 'import-sessions/' + sid + '/submit', 'POST', code=202)
        await_job(b, commit['id'])
        duplicate, _ = expect(b, 'import-sessions/' + sid + '/submit', 'POST', code=202)
        assert duplicate['id'] == commit['id']
        assert helper.manifest(database) == source_before['manifest']
        state['checks'].append('actual unchanged document cross-instance upload/preview/submit/poll and repeat-submit idempotency')

        def content(name):
            return dict(schema_version='1.0', dataset_id='phase7-' + name, script_name='phase7-' + name + '.sql',
                derivations=[dict(target='PHASE7.OUT_' + name.upper() + '::ID',
                    sources=[dict(kind='column', ref='PHASE7.INPUT::ID', path='p')],
                    transform_logic={'p': {'expression': 'PHASE7.INPUT.ID'}})])

        def submit(base, name):
            body, _ = expect(base, 'import-jobs?line=ybt', 'POST',
                {'documents': [dict(filename='phase7-' + name + '.json', content=content(name))]}, code=202)
            return body['id']

        mark('concurrent-write-refresh')
        def simultaneous_submit(base, name):
            return request(base, 'import-jobs?line=ybt', 'POST',
                {'documents': [dict(filename='phase7-' + name + '.json', content=content(name))]})
        with ThreadPoolExecutor(max_workers=2) as executor:
            fa = executor.submit(simultaneous_submit, a, 'left')
            fb = executor.submit(simultaneous_submit, b, 'right')
            outcomes = [('left', a, fa.result()), ('right', b, fb.result())]
        state['simultaneous_admission'] = [dict(name=name, status=reply[0], body=reply[1]) for name, _, reply in outcomes]
        assert sorted(reply[0] for _, _, reply in outcomes) == [202, 409], outcomes
        identifiers = []
        for name, base, (status, body, _) in outcomes:
            if status == 202:
                identifiers.append(body['id']); await_job(base, body['id'])
            else:
                assert '共享任务或暂存额度已用满' in body['detail'], body
        for name, base, (status, _, _) in outcomes:
            if status == 409:
                identifier = submit(base, name); identifiers.append(identifier); await_job(base, identifier)
        state['after_write_revision'] = converge(a, b)
        assert sql('SELECT COUNT(*) FROM documents')[0][0] == 1558
        for identifier in identifiers:
            assert sql('SELECT COUNT(*) FROM operation_publications WHERE operation_id=?', (identifier,)) == [(1,)]
        for base in (a, b):
            assert expect(base, 'stats?view=raw')[0]['documents'] == 1558
        state['checks'].append('cluster-wide job admission accepts one concurrent task and rejects the other with 409; later explicit submission succeeds; both distinct writes retained and published once; full-data peer refresh converges')

        # Stop only test JVM A while its task is constructing a candidate, before any commit.
        mark('application-task-recovery')
        takeover = submit(a, 'recovery')
        deadline = time.monotonic() + 30
        while time.monotonic() < deadline:
            job, _ = expect(b, 'import-jobs/' + takeover)
            if job['status'] == 'running' and job.get('phase') not in ('queued', 'validate', 'validating'):
                break
            if job['status'] in ('succeeded', 'failed'):
                raise AssertionError('Recovery interruption point missed: ' + str(job))
            time.sleep(.02)
        else:
            raise AssertionError('Recovery interruption phase not observed')
        state['interrupted_job'] = dict(id=takeover, status=job['status'], phase=job.get('phase'), at=time.time())
        # Let A disappear from the query generator before ending its process.
        readers_done.set()
        for thread in readers: thread.join(timeout=35)
        healthy(); terminate('a', force=True)
        survivors_done = threading.Event()
        survivor = threading.Thread(target=reader, args=(b, 'b', survivors_done, urls), daemon=True)
        survivor.start()
        try:
            started = time.monotonic(); await_job(b, takeover, timeout=420)
            state['task_recovery_seconds'] = time.monotonic() - started
        finally:
            survivors_done.set(); survivor.join(timeout=35)
        assert sql('SELECT COUNT(*) FROM operation_publications WHERE operation_id=?', (takeover,)) == [(1,)]
        state['checks'].append('test application A interrupted before commit; B recovers durable task with real lease expiry and one publication; no database switch or test-clock change')
        mark('application-restart-convergence')
        a = start('a-restarted', run / 'app.jar')
        state['final_revision'] = converge(a, b)
        expect(a, 'stats', code=409, headers={'X-Lineage-Min-Revision': '999999'})
        for base in (a, b):
            assert expect(base, 'stats?view=raw')[0]['documents'] == 1559
        with sqlite3.connect(source.as_uri() + '?mode=ro', uri=True) as db:
            source_rows = db.execute('SELECT id,line,filename,hash,original_key,normalized_key,issues,updated_at FROM documents ORDER BY id').fetchall()
        actual_rows = sql("SELECT id,line,filename,hash,original_key,normalized_key,issues,updated_at FROM documents WHERE filename NOT LIKE 'phase7-%' ORDER BY id")
        assert source_rows == actual_rows
        with sqlite3.connect(source.as_uri() + '?mode=ro', uri=True) as source_db, sqlite3.connect(database) as target_db:
            payload_count = 0; byte_equal = 0
            for key, data in source_db.execute('SELECT key,data FROM payloads ORDER BY key'):
                row = target_db.execute('SELECT data FROM payloads WHERE key=?', (key,)).fetchone()
                assert row is not None, key
                if row[0] == data: byte_equal += 1
                else: assert json.loads(row[0]) == json.loads(data), key
                payload_count += 1
        state['original_payloads_verified'] = payload_count
        state['original_payloads_byte_equal'] = byte_equal
        assert sql('PRAGMA integrity_check') == [('ok',)]
        state['checks'].append('restarted application converges; future-version request rejected; all 1556 existing document records intact; SQLite integrity ok')
        mark('restore-private-baseline')
        extra_ids = [row[0] for row in sql("SELECT id FROM documents WHERE filename IN ('phase7-left.json','phase7-right.json','phase7-recovery.json')")]
        assert len(extra_ids) == 3
        expect(a, 'documents', 'DELETE', {'ids': extra_ids})
        state['restored_revision'] = converge(a, b)
        assert helper.manifest(database) == source_before['manifest']
        for base in (a, b):
            assert execute_cases(base, cases) == baseline_cases
            assert {view: expect(base, 'stats?view=' + view)[0] for view in ('raw', 'mapped')} == old_stats
        state['checks'].append('test documents deleted through HTTP; both full-data instances return the original manifest, stats and all baseline query responses')
        state['verified'] = True
        mark('complete')
    except BaseException as error:
        state['error'] = repr(error); state['traceback'] = traceback.format_exc()
        mark('failed')
        raise
    finally:
        readers_done.set()
        for thread in readers: thread.join(timeout=35)
        for name in list(processes): terminate(name)
        stop.set(); sampler.join(timeout=30)
        for log in logs: log.close()
        source_after = dict(sha256=sha(source), manifest=helper.manifest(source), inventory=helper.inventory(source),
                            original_jar_sha256=sha(original_jar))
        state['source_after'] = source_after
        state['source_unchanged'] = source_after == source_before
        state['original_port_stopped'] = not port_open(8770)
        state['all_test_processes_stopped'] = all(not port_open(item['port']) for item in state['processes'])
        state['resource_abort'] = abort
        state['rss_peaks'] = memory_peaks
        state['host_available_memory_min'] = min((item['available_memory'] for item in samples), default=0)
        state['verified'] &= state['source_unchanged'] and state['original_port_stopped'] and state['all_test_processes_stopped'] and not abort
        save(run / 'query-samples.json', latencies)
        summaries = {}
        for phase in sorted(set(item['phase'] for item in latencies)):
            entries = [item for item in latencies if item['phase'] == phase]
            milliseconds = sorted(item['milliseconds'] for item in entries if not item['error'])
            summaries[phase] = dict(samples=len(entries), errors=sum(bool(item['error']) for item in entries),
                **{name: milliseconds[max(0, math.ceil(len(milliseconds)*fraction)-1)] if milliseconds else None
                   for name, fraction in [('p50_ms', .5), ('p95_ms', .95), ('p99_ms', .99)]})
        state['query_latency'] = summaries
        save(run / 'result.json', state)
        print('RESULT=' + json.dumps(dict(verified=state['verified'], workspace=str(run), phase=state['phase'])), flush=True)
    assert state['verified'], state


if __name__ == '__main__':
    main()
