"""Run a bounded HTTP load test of the local Gauss graph reader."""

import json
import math
import statistics
import threading
import time
import uuid
from collections import Counter
from concurrent.futures import ProcessPoolExecutor, ThreadPoolExecutor
from contextlib import ExitStack, contextmanager
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from queue import Empty, Queue
from urllib.error import HTTPError, URLError
from urllib.request import urlopen

from psycopg import connect
from psycopg.errors import DatabaseError

from realtime_graph_probe import CASES, ROOT, connection_settings, graph, java_graph


TABLES = ('dqc_obj_table', 'dqc_obj_column', 'lineage_fsis_table_mappings')
LEVELS = (1, 4, 8, 16, 32)
POOL_SIZE = 8
REQUESTS = 192


@contextmanager
def shared_fixture(db):
    schema = 'lineage_load_' + uuid.uuid4().hex
    with db.transaction():
        db.execute('SET TRANSACTION ISOLATION LEVEL REPEATABLE READ')
        db.execute(f'CREATE SCHEMA {schema}')
        for table in TABLES:
            db.execute(f'CREATE TABLE {schema}.{table} (LIKE lineage_manual_test.{table} INCLUDING INDEXES)')
            db.execute(f'INSERT INTO {schema}.{table} SELECT * FROM lineage_manual_test.{table}')
    try:
        for table in TABLES:
            db.execute(f'ANALYZE {schema}.{table}')
        yield schema
    finally:
        with db.transaction():
            for table in TABLES:
                db.execute(f'DROP TABLE {schema}.{table}')
            db.execute(f'DROP SCHEMA {schema} RESTRICT')


def add_indexes(db, schema):
    with db.transaction():
        db.execute(f'CREATE INDEX ON {schema}.dqc_obj_table (upper(trim(table_en_name)))')
        db.execute(f'CREATE INDEX ON {schema}.dqc_obj_column (table_id,upper(trim(column_en_name)))')
        db.execute(f'CREATE INDEX ON {schema}.lineage_fsis_table_mappings (target_table)')

    for table in TABLES:
        db.execute(f'ANALYZE {schema}.{table}')


class ConcurrentServer(ThreadingHTTPServer):
    request_queue_size = 128


class GraphHandler(BaseHTTPRequestHandler):
    def do_GET(self):
        try:
            mode, case_text = self.path.strip('/').split('/')
            case = int(case_text)
            if mode not in ('live', 'projected') or not 0 <= case < len(CASES):
                raise ValueError
        except ValueError:
            self.send_error(400)
            return
        start = time.perf_counter()
        try:
            db = self.server.pool.get(timeout=10)
        except Empty:
            self.send_error(503)
            return
        wait_ms = (time.perf_counter() - start) * 1000
        with self.server.lock:
            self.server.active += 1
            self.server.peak = max(self.server.active, self.server.peak)
        try:
            with db.transaction():
                db.execute('SET TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY')
                result = graph(db, *CASES[case], mode == 'live')
        except DatabaseError:
            self.send_error(500)
            return
        finally:
            with self.server.lock:
                self.server.active -= 1
            self.server.pool.put(db)
        payload = json.dumps(result, ensure_ascii=False).encode('utf-8')
        self.send_response(200)
        self.send_header('Content-Type', 'application/json; charset=utf-8')
        self.send_header('Content-Length', str(len(payload)))
        self.send_header('X-Pool-Wait-Ms', f'{wait_ms:.3f}')
        self.end_headers()
        self.wfile.write(payload)

    def log_message(self, format_string, *args):
        pass


@contextmanager
def endpoint(settings, schema):
    with ExitStack() as stack:
        pool = Queue(POOL_SIZE)
        for _ in range(POOL_SIZE):
            db = stack.enter_context(connect(**settings, autocommit=True))
            db.execute(f'SET search_path TO {schema},lineage_manual_test,pg_catalog')
            db.execute("SET statement_timeout='10s'")
            if db.execute('SELECT current_schema()').fetchone()[0] != schema:
                raise RuntimeError('Unexpected fixture schema')
            pool.put(db)
        server = stack.enter_context(ConcurrentServer(('127.0.0.1', 0), GraphHandler))
        server.pool = pool
        server.lock = threading.Lock()
        server.active = server.peak = 0
        worker = threading.Thread(target=server.serve_forever, daemon=True)
        worker.start()
        try:
            yield server
        finally:
            server.shutdown()
            worker.join()


def p95(values):
    return round(sorted(values)[math.ceil(len(values) * .95) - 1], 2) if values else None


def run_clients(port, path, workers, total, expected):
    gate = threading.Barrier(workers + 1, timeout=30)

    def send(lane):
        rows = []
        gate.wait()
        for number in range(lane, total, workers):
            case = number % len(CASES)
            start = time.perf_counter()
            wait = None
            status = 'ok'
            try:
                with urlopen(f'http://127.0.0.1:{port}/{path}/{case}', timeout=25) as response:
                    wire = response.read()
                    elapsed = (time.perf_counter() - start) * 1000
                    wait = float(response.headers['X-Pool-Wait-Ms'])
                if json.loads(wire) != expected[case]:
                    status = 'mismatch'
            except (HTTPError, URLError, OSError, ValueError) as exc:
                status = f'HTTP {exc.code}' if isinstance(exc, HTTPError) else type(exc).__name__
                elapsed = (time.perf_counter() - start) * 1000
            rows.append((case, elapsed, wait, status))
        return rows

    with ThreadPoolExecutor(workers) as executor:
        jobs = [executor.submit(send, lane) for lane in range(workers)]
        start = time.perf_counter()
        gate.wait()
        samples = [row for job in jobs for row in job.result()]
        seconds = time.perf_counter() - start
    elapsed = [row[1] for row in samples if row[3] == 'ok']
    return dict(concurrency=workers, requests=len(samples), outcomes=dict(Counter(row[3] for row in samples)),
                seconds=round(seconds, 3), goodRequestsPerSecond=round(len(elapsed) / seconds, 1),
                medianMs=round(statistics.median(elapsed), 2) if elapsed else None, p95Ms=p95(elapsed),
                poolWaitP95Ms=p95([row[2] for row in samples if row[2] is not None]),
                caseP95Ms=[p95([row[1] for row in samples if row[0] == case and row[3] == 'ok']) for case in range(len(CASES))])


def stage(generator, server, expected, path, workers, total):
    with server.lock:
        server.peak = 0
    output = generator.submit(run_clients, server.server_port, path, workers, total, expected).result()
    with server.lock:
        output['peakDbSessions'] = server.peak
    return output


def publication(db):
    return list(db.execute('SELECT epoch,revision,document_revision,catalog_version FROM lineage_manual_test.lineage_query_state').fetchone())


def main():
    settings = connection_settings()
    report = dict(start=datetime.now().astimezone().isoformat(), poolSize=POOL_SIZE, cases=CASES, runs=[])
    with connect(**settings, autocommit=True) as control:
        report['publicationBefore'] = publication(control)
        expected = [java_graph(*case) for case in CASES]
        with shared_fixture(control) as schema, ProcessPoolExecutor(1) as generator:
            report['rows'] = {table: control.execute(f'SELECT count(*) FROM {schema}.{table}').fetchone()[0] for table in TABLES}
            for indexed in (False, True):
                if indexed:
                    add_indexes(control, schema)
                with endpoint(settings, schema) as server:
                    modes = ['live'] if indexed else ['projected', 'live']
                    for mode in modes:
                        warm = stage(generator, server, expected, mode, 8, 48)
                        if warm['outcomes'] != {'ok': 48}:
                            raise RuntimeError(f'Warmup failed: {warm}')
                    steps = [(level, REQUESTS) for level in LEVELS]
                    if indexed:
                        steps.append((16, 960))
                    for step, (level, total) in enumerate(steps):
                        for mode in (modes if step % 2 == 0 else reversed(modes)):
                            row = stage(generator, server, expected, mode, level, total)
                            row.update(mode=mode, lookupIndexes=indexed)
                            report['runs'].append(row)
                            print(mode, indexed, level, row['outcomes'], row['p95Ms'], row['goodRequestsPerSecond'], flush=True)
        report['fixtureDropped'] = not control.execute('SELECT 1 FROM pg_namespace WHERE nspname=%s', (schema,)).fetchone()
        report['publicationAfter'] = publication(control)
    report['end'] = datetime.now().astimezone().isoformat()
    destination = ROOT / 'var/realtime-gauss-concurrent.json'
    destination.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
    if not report['fixtureDropped'] or report['publicationBefore'] != report['publicationAfter']:
        raise RuntimeError('Fixture or reference publication changed')
    if any(row['outcomes'] != {'ok': row['requests']} for row in report['runs']):
        raise RuntimeError('Request failures or graph mismatches in report')


if __name__ == '__main__':
    main()
