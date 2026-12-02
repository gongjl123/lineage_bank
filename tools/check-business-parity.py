"""Compare business labels by original document, field and path against Python V6 (GET/read-only)."""
import argparse
import collections
import concurrent.futures
import datetime
import gzip
import hashlib
import importlib.util
import json
from pathlib import Path
import sqlite3
import sys
import threading
import urllib.parse
import urllib.request

sys.dont_write_bytecode = True


def fetch(base, route, **params):
    with urllib.request.urlopen(base.rstrip('/') + route + '?' + urllib.parse.urlencode(params), timeout=120) as response:
        return json.load(response)


def save(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding='utf-8')


def encode(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(',', ':'))


def pages(base, route, **params):
    items = []
    for offset in range(0, 1000000, 100):
        page = fetch(base, route, offset=offset, limit=100, **params)
        items.extend(page['items'])
        if len(items) >= page['total']:
            assert len(items) == page['total']
            return items
    raise AssertionError('Unexpectedly large result')


def visible(row):
    return sorted({value['name'] for value in row.get('labels', [])}) if row.get('status') in {'resolved', 'candidate', 'partial'} else []


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-url', default='http://127.0.0.1:8770')
    parser.add_argument('--python-url', default='http://127.0.0.1:8769')
    parser.add_argument('--source-db', type=Path, default=Path('var/lineage.sqlite3'))
    parser.add_argument('--out', type=Path)
    parser.add_argument('--reference-cache', type=Path)
    parser.add_argument('--offline-reference', action='store_true', help='Use only the frozen Python reference; never call Python')
    parser.add_argument('--skip-originals', action='store_true')
    args = parser.parse_args()
    if args.offline_reference and not args.reference_cache:
        parser.error('--offline-reference requires --reference-cache')
    def cached(name):
        return json.loads((args.reference_cache / name).read_text(encoding='utf-8'))
    out = args.out or Path('var') / ('business-v6-parity-' + datetime.datetime.now().strftime('%Y%m%d-%H%M%S'))
    out.mkdir(parents=True, exist_ok=True)
    (out / 'tables').mkdir(exist_ok=True)
    print('WORKSPACE=' + str(out.resolve()), flush=True)
    if args.offline_reference:
        frozen_mapping = cached('document-mapping.json')
        python_manifest = {frozen_mapping[key]: value for key, value in cached('manifest.json').items()}
    else:
        documents = fetch(args.python_url, '/lineage-service/documents')
        python_manifest = {row['dataset_id']: {key: row[key] for key in ('line', 'filename', 'script_name')} for row in documents}
    spec = importlib.util.spec_from_file_location('catalog', Path(__file__).with_name('check-catalog-maintenance.py'))
    helper = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(helper)
    inventory = helper.inventory(args.source_db)
    with sqlite3.connect(args.source_db.resolve().as_uri() + '?mode=ro', uri=True) as db:
        java_manifest = {row[0]: {'line': row[1], 'filename': row[2], 'script_name': json.loads(row[3])['script_name']}
                         for row in db.execute('SELECT d.id,d.line,d.filename,p.data FROM documents d JOIN payloads p ON d.original_key=p.key')}
        tables = sorted({row[0].split('::', 1)[0].replace('column:', 'table:', 1) for row in db.execute('SELECT target FROM derivations')})
    def legacy_key(row):
        return (row['line'], row['filename'].replace('\\', '/').rsplit('/', 1)[-1],
                row['script_name'].replace('\\', '/').rsplit('/', 1)[-1])

    document_mapping = {key: key for key in java_manifest.keys() & python_manifest.keys()}
    unmatched_python = collections.defaultdict(list)
    for key in python_manifest.keys() - java_manifest.keys():
        unmatched_python[legacy_key(python_manifest[key])].append(key)
    for key in java_manifest.keys() - python_manifest.keys():
        candidates = unmatched_python.get(legacy_key(java_manifest[key]), [])
        assert len(candidates) == 1, 'Missing/ambiguous counterpart: ' + key
        document_mapping[key] = candidates.pop()
    assert len(set(document_mapping.values())) == len(python_manifest)
    assert all(legacy_key(meta) == legacy_key(python_manifest[document_mapping[key]] ) for key, meta in java_manifest.items())
    python_to_java = {value: key for key, value in document_mapping.items()}
    save(out / 'manifest.json', java_manifest)
    save(out / 'document-mapping.json', document_mapping)
    if args.reference_cache:
        assert json.loads((args.reference_cache / 'manifest.json').read_text(encoding='utf-8')) == java_manifest
        assert json.loads((args.reference_cache / 'document-mapping.json').read_text(encoding='utf-8')) == document_mapping
    stats = {'java': fetch(args.java_url, '/lineage-service/stats', view='raw'), 'python': cached('stats.json')['python'] if args.offline_reference else fetch(args.python_url, '/lineage-service/stats', view='raw')}
    for key in ('documents', 'entities', 'tables', 'columns', 'constants', 'relations', 'derivations', 'table_edges', 'column_edges'):
        assert stats['java'][key] == stats['python'][key], key
    save(out / 'stats.json', stats)

    local = threading.local()
    frozen_originals = {row['document']: row for row in cached('original-inputs.json')} if args.offline_reference else {}
    if args.offline_reference and not args.skip_originals:
        assert set(frozen_originals) == set(java_manifest)
        assert all(row['equal'] for row in frozen_originals.values())

    def compare_original(doc_id):
        if not hasattr(local, 'db'):
            local.db = sqlite3.connect(args.source_db.resolve().as_uri() + '?mode=ro', uri=True)
        data = local.db.execute('SELECT p.data FROM documents d JOIN payloads p ON d.original_key=p.key WHERE d.id=?', (doc_id,)).fetchone()[0]
        java = json.loads(data)
        java_hash = hashlib.sha256(encode(java).encode()).hexdigest()
        python_hash = frozen_originals[doc_id]['python_sha256'] if args.offline_reference else hashlib.sha256(encode(fetch(args.python_url, '/lineage-service/document', id=document_mapping[doc_id], original='true')).encode()).hexdigest()
        return {'document': doc_id, 'equal': java_hash == python_hash,
                'java_sha256': java_hash, 'python_sha256': python_hash}

    if not args.skip_originals:
        originals = []
        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
            for row in pool.map(compare_original, sorted(java_manifest)):
                originals.append(row)
                if len(originals) % 200 == 0:
                    print(f'Original inputs {len(originals)}/{len(java_manifest)}', flush=True)
        save(out / 'original-inputs.json', originals)
        assert all(row['equal'] for row in originals), 'Original JSON contents differ; inspect original-inputs.json'

    def compare_table(table):
        cache_file = hashlib.sha256(table.encode()).hexdigest() + '.json.gz'
        try:
            java = pages(args.java_url, '/lineage-service/business-label-evidence', id=table, view='raw')
            if args.reference_cache:
                with gzip.open(args.reference_cache / 'tables' / cache_file, 'rt', encoding='utf-8') as stream:
                    python = json.load(stream)['python']
            else:
                python = pages(args.python_url, '/lineage-service/business-label-evidence', id=table, view='raw')
                for row in python:
                    row['document'] = python_to_java.get(row['document'], row['document'])
                    for label in row.get('labels', []):
                        for evidence in label.get('evidence', []):
                            evidence['document'] = python_to_java.get(evidence.get('document'), evidence.get('document'))
            with gzip.open(out / 'tables' / cache_file, 'wt', encoding='utf-8') as stream:
                json.dump({'table': table, 'java': java, 'python': python}, stream, ensure_ascii=False)
            indexed = []
            for rows in (java, python):
                index = {}
                for row in rows:
                    key = (row['document'], row['target'], row['path'])
                    assert key not in index, 'Duplicate diagnostic coordinate: ' + str(key)
                    index[key] = row
                indexed.append(index)
            j, p = indexed
            differences = []
            counts = collections.Counter()
            for key in sorted(j.keys() | p.keys()):
                a, b = j.get(key, {}), p.get(key, {})
                kinds = []
                if visible(a) != visible(b):
                    kinds.append('labels')
                if a.get('status') != b.get('status'):
                    kinds.append('status')
                if a.get('method') != b.get('method'):
                    kinds.append('method')
                if a.get('raw_value') != b.get('raw_value'):
                    kinds.append('raw_value')
                if a.get('source_count') != b.get('source_count'):
                    kinds.append('source_count')
                if kinds:
                    counts.update(kinds)
                    differences.append({'document': key[0], 'target': key[1], 'path': key[2], 'kinds': kinds,
                                        'java': a, 'python': b})
            return {'table': table, 'java_rows': len(java), 'python_rows': len(python), 'differences': differences,
                    'difference_counts': dict(counts),
                    'java_statuses': dict(collections.Counter(row['status'] for row in java)),
                    'python_statuses': dict(collections.Counter(row['status'] for row in python))}
        except Exception as error:
            return {'table': table, 'error': repr(error)}

    summary_rows = []
    differences = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
        for row in pool.map(compare_table, tables):
            differences.extend(dict(item, table=row['table']) for item in row.pop('differences', []))
            summary_rows.append(row)
            if len(summary_rows) % 200 == 0:
                print(f'Business paths {len(summary_rows)}/{len(tables)} tables', flush=True)
    save(out / 'tables.json', summary_rows)
    save(out / 'differences.json', differences)
    catalog = {'java': pages(args.java_url, '/lineage-service/business-tags', view='raw'), 'python': cached('catalogs.json')['python'] if args.offline_reference else pages(args.python_url, '/lineage-service/business-tags', view='raw')}
    save(out / 'catalogs.json', catalog)
    totals = collections.Counter()
    java_statuses, python_statuses = collections.Counter(), collections.Counter()
    for row in summary_rows:
        totals.update(row.get('difference_counts', {}))
        java_statuses.update(row.get('java_statuses', {}))
        python_statuses.update(row.get('python_statuses', {}))
    java_names, python_names = ({row['name'] for row in catalog[k]} for k in ('java', 'python'))
    assert helper.inventory(args.source_db) == inventory
    result = {'reference_mode': 'frozen' if args.offline_reference else 'live',
              'reference_cache': str(args.reference_cache.resolve()) if args.reference_cache else None,
              'documents': len(java_manifest), 'input_manifest_equal_after_path_alignment': True,
              'aligned_document_paths': sum(key != value for key, value in document_mapping.items()),
              'original_contents_checked': not args.skip_originals,
              'tables': len(tables), 'errors': [row for row in summary_rows if 'error' in row],
              'different_tables': sum(bool(row.get('difference_counts')) for row in summary_rows),
              'different_label_tables': sum(bool(row.get('difference_counts', {}).get('labels')) for row in summary_rows),
              'different_paths': len(differences), 'difference_counts': dict(totals),
              'java_rows': sum(row.get('java_rows', 0) for row in summary_rows),
              'python_rows': sum(row.get('python_rows', 0) for row in summary_rows),
              'java_statuses': dict(java_statuses), 'python_statuses': dict(python_statuses),
              'java_catalog': len(java_names), 'python_catalog': len(python_names),
              'java_only_names': sorted(java_names-python_names), 'python_only_names': sorted(python_names-java_names),
              'inventory_unchanged': True}
    save(out / 'result.json', result)
    print(json.dumps(result, ensure_ascii=False), flush=True)
    assert not result['errors']


if __name__ == '__main__':
    main()
