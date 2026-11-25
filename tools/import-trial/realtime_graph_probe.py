"""Compare scoped table/column graph identities, directed edges and DQC labels on local Gauss."""

import argparse
import json
import math
import statistics
import time
import threading
from collections import defaultdict
from contextlib import contextmanager
from datetime import datetime
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlencode, urlsplit
from urllib.request import urlopen

import psycopg

from launch_gauss import ROOT, connection_settings


ORG = '@FSIS@YBT.T_EAST_YBT_JGGXB'
CUSTOMER = '@FSIS@BDSP_EDW.S01_INDV_CUST_BASIC_INFO'
PHYSICAL = '@FSIS@EAST_SDATA.S01_INDV_CUST_BASIC_INFO'
CASES = [('table:' + ORG, 1), ('table:' + ORG, 2), ('column:' + ORG + '::JRXKZH', 1),
         ('table:' + CUSTOMER, 1), ('table:' + PHYSICAL, 1), ('column:' + PHYSICAL + '::MOBILE_NUM', 1)]


def parts(node):
    ref = node.split(':', 1)[1]
    table, _, field = ref.partition('::')
    return table, field


def node_id(table, field):
    if field:
        return 'column:' + table + '::' + field
    return 'table:' + table


def current_ids(db, raw):
    parsed = {node: parts(node) for node in raw}
    tables = sorted({table for table, field in parsed.values()})
    mappings = dict(db.execute('SELECT source_table,target_table FROM lineage_fsis_table_mappings '
                               'WHERE source_table=ANY(%s)', (tables,)))
    proposed = {node: node_id(mappings.get(table, table), field) for node, (table, field) in parsed.items()}
    fields = [target for node, target in proposed.items() if target != node and target.startswith('column:')]
    if fields:
        existing = {row[0] for row in db.execute('SELECT id FROM lineage_entities WHERE id=ANY(%s)', (fields,))}
        for node, target in proposed.items():
            if node != target and target.startswith('column:') and target not in existing:
                proposed[node] = node
    return proposed


def members(db, frontier):
    parsed = [parts(node) for node in frontier]
    reverse = defaultdict(list)
    for source, target in db.execute('SELECT source_table,target_table FROM lineage_fsis_table_mappings '
                                     'WHERE target_table=ANY(%s)', (sorted({table for table, field in parsed}),)):
        reverse[target].append(source)
    candidates = set(frontier)
    for table, field in parsed:
        candidates.update(node_id(source, field) for source in reverse[table])
    return sorted(node for node, target in current_ids(db, candidates).items() if target in frontier)


def live_edges(db, frontier, upstream, field_level):
    keys = members(db, frontier)
    if field_level:
        endpoint = 'target' if upstream else 'source'
        statement = f"""SELECT DISTINCT source,target FROM lineage_relations WHERE {endpoint}=ANY(%s)
                        AND source LIKE 'column:%%' AND detail::json->'sql_analysis'->>'supplies_target_value'='true'"""
    else:
        endpoint = 'target_parent' if upstream else 'source_parent'
        statement = f"""SELECT DISTINCT source_parent,target_parent FROM lineage_query_records
                        WHERE view_name='raw' AND kind='EVIDENCE' AND {endpoint}=ANY(%s)
                        AND source_parent IS NOT NULL AND target_parent IS NOT NULL"""
    pairs = db.execute(statement, (keys,)).fetchall()
    if not pairs:
        return set()
    mapped = current_ids(db, {node for pair in pairs for node in pair})
    return {(mapped[source], mapped[target]) for source, target in pairs}


def projected_edges(db, frontier, upstream, field_level):
    endpoint = 'target' if upstream else 'source'
    level = 'column' if field_level else 'table'
    condition = " AND value_edge=1 AND source LIKE 'column:%%'" if field_level else ''
    return set(db.execute(f'SELECT source,target FROM lineage_query_edges WHERE level=%s '
                          f'AND {endpoint}=ANY(%s){condition}', (level, sorted(frontier))))


def lookup_status(rows):
    if len(rows) == 1:
        return 'matched', rows[0][1] or ''
    if rows:
        return 'ambiguous', ''
    return 'unmatched', ''


def live_labels(db, nodes):
    keys = {}
    for node in nodes:
        table, field = parts(node)
        _, app, ref = table.split('@', 2)
        schema, english = ref.rsplit('.', 2)[-2:]
        keys[node] = (app, schema, english, field)
    tables = defaultdict(list)
    for app, schema, english, identity, name in db.execute('''SELECT upper(trim(belong_app)),
            upper(trim(CASE WHEN strpos(db_schema,'@')>0 THEN split_part(db_schema,'@',2) ELSE db_schema END)),
            upper(trim(table_en_name)),id,table_cn_name FROM dqc_obj_table WHERE upper(trim(table_en_name))=ANY(%s)
            AND coalesce(upper(trim(is_use)),'') IN ('Y','')''', (sorted({key[2] for key in keys.values()}),)):
        tables[app, schema, english].append((identity, name))
    wanted = {(tables[key[:3]][0][0], key[3]) for key in keys.values() if key[3] and len(tables[key[:3]]) == 1}
    columns = defaultdict(list)
    if wanted:
        for table_id, english, identity, name in db.execute('''SELECT table_id,upper(trim(column_en_name)),id,
                column_cn_name FROM dqc_obj_column WHERE table_id=ANY(%s) AND upper(trim(column_en_name))=ANY(%s)''',
                (sorted({item[0] for item in wanted}), sorted({item[1] for item in wanted}))):
            columns[table_id, english].append((identity, name))
    labels = {}
    for node, key in keys.items():
        rows = tables[key[:3]]
        status, table_name = lookup_status(rows)
        field_status, name = status, table_name
        if key[3] and status == 'matched':
            field_status, name = lookup_status(columns[rows[0][0], key[3]])
        labels[node] = [name, table_name, field_status, status]
    return labels


def projected_labels(db, nodes):
    rows = db.execute('SELECT id,detail FROM lineage_query_nodes WHERE id=ANY(%s)', (sorted(nodes),))
    return {node: [detail[key] for key in ('chinese_name', 'table_chinese_name', 'name_status', 'table_name_status')]
            for node, text in rows for detail in [json.loads(text)]}


def graph(db, requested, depth, live):
    if live:
        root = current_ids(db, [requested])[requested]
    else:
        result = db.execute('SELECT canonical FROM lineage_query_aliases WHERE id=%s', (requested,)).fetchone()
        root = result[0] if result else requested
    edges = set()
    nodes = {root}
    field = root.startswith('column:')
    query = live_edges if live else projected_edges
    for upstream in (True, False):
        visited = {root}
        frontier = {root}
        for layer in range(depth):
            if not frontier:
                break
            pairs = {(source, target) for source, target in query(db, frontier, upstream, field)
                     if field or source != target}
            edges.update(pairs)
            neighbors = {source if upstream else target for source, target in pairs}
            frontier = neighbors - visited
            visited.update(neighbors)
        nodes.update(visited)
    if len(nodes) > 300 or len(edges) > 1000:
        raise ValueError('Sample exceeds graph comparison limits')
    labels = live_labels(db, nodes) if live else projected_labels(db, nodes)
    return dict(root=root, nodes=labels, edges=sorted([source, target] for source, target in edges))


def fetch(url):
    with urlopen(url, timeout=45) as response:
        return json.load(response)


def java_graph(root, depth):
    params = dict(id=root, depth=depth, direction='both', view='mapped', includeConstants='false',
                  maxNodes=300, maxEdges=1000)
    body = fetch('http://127.0.0.1:8790/lineage-service/graph?' + urlencode(params))
    if str(body['code']) != '0':
        raise ValueError(body.get('msg'))
    data = body['result']
    nodes = {node['id']: [node.get(key) for key in ('chineseName', 'tableChineseName', 'nameStatus', 'tableNameStatus')]
             for node in data['nodes']}
    return dict(root=data['root'], nodes=nodes, edges=sorted([edge['source'], edge['target']] for edge in data['edges']))


class ProbeHandler(BaseHTTPRequestHandler):
    def do_GET(self):
        url = urlsplit(self.path)
        if url.path == '/':
            self.respond('text/html', Path(__file__).with_name('realtime_graph_probe.html').read_bytes())
            return
        try:
            if url.path == '/cases':
                result = CASES
            elif url.path in ('/live', '/projected'):
                index = int(parse_qs(url.query)['case'][0])
                if not 0 <= index < len(CASES):
                    raise ValueError('Unknown case')
                with self.server.db.transaction():
                    self.server.db.execute('SET TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY')
                    result = graph(self.server.db, *CASES[index], url.path == '/live')
            else:
                self.send_error(404)
                return
        except (KeyError, ValueError, IndexError):
            self.send_error(400)
            return
        except psycopg.Error:
            self.send_error(503, 'Database query failed')
            return
        self.respond('application/json', json.dumps(result, ensure_ascii=False).encode('utf-8'))

    def respond(self, mime, payload):
        self.send_response(200)
        self.send_header('Content-Type', mime + '; charset=utf-8')
        self.send_header('Cache-Control', 'no-store')
        self.send_header('Content-Length', str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def log_message(self, format_string, *args):
        pass


@contextmanager
def probe_server(port):
    with psycopg.connect(**connection_settings(), autocommit=True) as db, HTTPServer(('127.0.0.1', port), ProbeHandler) as server:
        db.execute('SET search_path TO lineage_manual_test,pg_catalog')
        db.execute("SET statement_timeout='15s'")
        server.db = db
        worker = threading.Thread(target=server.serve_forever, daemon=True)
        worker.start()
        try:
            yield f'http://127.0.0.1:{server.server_port}'
        finally:
            server.shutdown()
            worker.join()


def mutation_checks():
    with psycopg.connect(**connection_settings(), autocommit=True) as db:
        db.execute('SET search_path TO pg_temp,lineage_manual_test,pg_catalog')
        for table in ('dqc_obj_table', 'dqc_obj_column', 'lineage_fsis_table_mappings'):
            db.execute(f'CREATE TEMP TABLE {table} ON COMMIT PRESERVE ROWS AS SELECT * FROM lineage_manual_test.{table}')
        field = 'column:' + ORG + '::JRXKZH'
        table = 'table:' + ORG
        before = graph(db, field, 1, True)
        with db.transaction():
            rows = db.execute("""UPDATE pg_temp.dqc_obj_table SET table_cn_name='试验机构' WHERE belong_app='FSIS'
                                AND db_schema='YBT' AND table_en_name='T_EAST_YBT_JGGXB' RETURNING id""").fetchall()
            assert len(rows) == 1
            identity = rows[0][0]
            assert db.execute("""UPDATE pg_temp.dqc_obj_column SET column_cn_name='试验字段'
                                WHERE table_id=%s AND column_en_name='JRXKZH'""", (identity,)).rowcount == 1
        after = graph(db, field, 1, True)
        assert before['nodes'][field][:2] != after['nodes'][field][:2] == ['试验字段', '试验机构']
        assert before['edges'] == after['edges'] and before['nodes'].keys() == after['nodes'].keys()
        assert graph(db, table, 1, True)['nodes'][table][0] == '试验机构'
        old = 'table:' + CUSTOMER
        new = 'table:@FSIS@TRIAL.NEW_CUSTOMER'
        old_edges = {tuple(pair) for pair in graph(db, old, 1, True)['edges']}
        assert graph(db, 'table:' + PHYSICAL, 1, True)['root'] == old
        assert db.execute('UPDATE pg_temp.lineage_fsis_table_mappings SET target_table=%s WHERE source_table=%s',
                          (parts(new)[0], PHYSICAL)).rowcount == 1
        moved = graph(db, 'table:' + PHYSICAL, 1, True)
        remaining = {tuple(pair) for pair in graph(db, old, 1, True)['edges']}
        lost = old_edges - remaining
        assert moved['root'] == new and lost
        rekeyed = {tuple(new if node == old else node for node in pair) for pair in lost}
        assert rekeyed <= {tuple(pair) for pair in moved['edges']}
        assert db.execute("UPDATE pg_temp.dqc_obj_table SET is_use='N' WHERE id=%s", (identity,)).rowcount == 1
        assert live_labels(db, [field])[field] == ['', '', 'unmatched', 'unmatched']
        db.execute("UPDATE pg_temp.dqc_obj_table SET is_use='Y' WHERE id=%s", (identity,))
        db.execute('''INSERT INTO pg_temp.dqc_obj_table(id,belong_app,db_schema,table_en_name,is_use)
                      SELECT (SELECT max(id)+1 FROM pg_temp.dqc_obj_table),belong_app,db_schema,table_en_name,is_use
                      FROM pg_temp.dqc_obj_table WHERE id=%s''', (identity,))
        assert live_labels(db, [field])[field] == ['', '', 'ambiguous', 'ambiguous']
        return dict(labelsBefore=before['nodes'][field][:2], labelsAfter=after['nodes'][field][:2],
                    movedEdges=sorted(lost), oldTarget=old, newTarget=new, disabledAndAmbiguousVerified=True)


def summary(samples):
    ordered = sorted(samples)
    return dict(n=len(samples), medianMs=round(statistics.median(ordered), 2),
                p95Ms=round(ordered[math.ceil(.95 * len(ordered)) - 1], 2), samplesMs=samples)


def field_index_comparison(cases, repeats):
    results = {}
    with psycopg.connect(**connection_settings(), autocommit=True) as db:
        db.execute('SET search_path TO pg_temp,lineage_manual_test,pg_catalog')
        for table in ('dqc_obj_table', 'dqc_obj_column', 'lineage_fsis_table_mappings'):
            db.execute(f'CREATE TEMP TABLE {table} (LIKE lineage_manual_test.{table} INCLUDING INDEXES) '
                       'ON COMMIT PRESERVE ROWS')
            db.execute(f'INSERT INTO pg_temp.{table} SELECT * FROM lineage_manual_test.{table}')
            db.execute(f'ANALYZE pg_temp.{table}')
        for phase in ('existingIndexes', 'lookupIndexes'):
            if phase == 'lookupIndexes':
                db.execute('CREATE INDEX ON pg_temp.dqc_obj_table (upper(trim(table_en_name)))')
                db.execute('CREATE INDEX ON pg_temp.dqc_obj_column (table_id,upper(trim(column_en_name)))')
                db.execute('CREATE INDEX ON pg_temp.lineage_fsis_table_mappings (target_table)')
                for table in ('dqc_obj_table', 'dqc_obj_column', 'lineage_fsis_table_mappings'):
                    db.execute(f'ANALYZE pg_temp.{table}')
            results[phase] = {}
            for case in cases:
                root = case['requested']
                if not root.startswith('column:'):
                    continue
                samples = []
                for iteration in range(repeats + 1):
                    start = time.perf_counter()
                    with db.transaction():
                        db.execute('SET TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY')
                        result = graph(db, root, case['depth'], True)
                    elapsed = round((time.perf_counter() - start) * 1000, 3)
                    assert result == case['graph']
                    if iteration:
                        samples.append(elapsed)
                results[phase][root] = summary(samples)
    return results


def measure(base, case, repeats):
    root, depth = CASES[case]
    expected = java_graph(root, depth)
    reads = {'projected': lambda: fetch(f'{base}/projected?case={case}'),
             'live': lambda: fetch(f'{base}/live?case={case}'), 'javaFullHttp': lambda: java_graph(root, depth)}
    samples = {key: [] for key in reads}
    for iteration in range(repeats + 1):
        order = list(reads)[iteration % 3:] + list(reads)[:iteration % 3]
        for key in order:
            start = time.perf_counter()
            actual = reads[key]()
            elapsed = round((time.perf_counter() - start) * 1000, 3)
            if actual != expected:
                raise AssertionError(dict(case=case, mode=key, root=[actual['root'], expected['root']],
                    nodes=[node for node in expected['nodes'].keys() | actual['nodes'].keys()
                           if actual['nodes'].get(node) != expected['nodes'].get(node)],
                    edges=list(set(map(tuple, actual['edges'])) ^ set(map(tuple, expected['edges'])))))
            if iteration:
                samples[key].append(elapsed)
    return dict(requested=root, depth=depth, nodes=len(expected['nodes']), edges=len(expected['edges']),
                graph=expected, timings={key: summary(values) for key, values in samples.items()})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serve', action='store_true')
    parser.add_argument('--repeats', type=int, default=20)
    args = parser.parse_args()
    if args.repeats < 1:
        parser.error('repeats must be positive')
    if args.serve:
        with probe_server(8792) as base:
            print(base, flush=True)
            threading.Event().wait()
        return
    with probe_server(0) as base:
        cases = []
        for index in range(len(CASES)):
            result = measure(base, index, args.repeats)
            cases.append(result)
            print(result['requested'], result['depth'], result['nodes'], result['edges'], flush=True)
    report = dict(at=datetime.now().astimezone().isoformat(), schema='lineage_manual_test', concurrency=1,
                  direction='both', includeConstants=False, maxNodes=300, maxEdges=1000,
                  cases=cases, changes=mutation_checks(), tempFieldGraphMs=field_index_comparison(cases, args.repeats))
    destination = ROOT / 'var/realtime-gauss-graph.json'
    destination.write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding='utf-8')
    print(destination)


if __name__ == '__main__':
    main()
