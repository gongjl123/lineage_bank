"""Linux-only isolated component matrix using persisted complete semantic proofs."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time


def read(path):
    return json.loads(path.read_text(encoding='utf-8'))


def save(path, value):
    temporary = path.with_suffix('.tmp')
    temporary.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding='utf-8')
    temporary.replace(path)


def digest(path):
    value = hashlib.sha256()
    with path.open('rb') as handle:
        for chunk in iter(lambda: handle.read(4 * 1024**2), b''):
            value.update(chunk)
    return value.hexdigest()


def compare_semantics(left, right):
    strict = [read(path / 'fingerprints.json') for path in (left, right)]
    semantic = [read(path / 'semantic-fingerprints.json') for path in (left, right)]
    searches = [read(path / 'search-fingerprints.json') for path in (left, right)]
    tables = ('documents', 'payloads', 'entities', 'derivations', 'relations', 'issues',
              'query_nodes', 'query_edges', 'query_aliases', 'query_records')
    assert set(strict[0]) == set(strict[1]) == set(tables) | {'integrity', 'foreignKeyErrors'}
    assert all(item['integrity'] == 'ok' and item['foreignKeyErrors'] == 0 for item in strict)
    compared = {}
    for table in tables:
        equal = strict[0][table] == strict[1][table]
        normalized = table in ('payloads', 'query_nodes')
        if not equal and normalized:
            assert strict[0][table]['columns'] == strict[1][table]['columns']
            equal = semantic[0][table] == semantic[1][table]
        compared[table] = {'verified': equal, 'normalizedJsonAndUnorderedTerms': normalized}
    result = {'tables': compared, 'searchGroupsEqual': searches[0] == searches[1],
              'searchGroups': len(searches[0])}
    result['verified'] = all(item['verified'] for item in compared.values()) and result['searchGroupsEqual']
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, required=True)
    parser.add_argument('--image', required=True)
    args = parser.parse_args()
    root = args.root.resolve()
    assert os.name == 'posix' and root.name == 'lineage-container-budget-20261105-2138'
    assert args.image.startswith('sha256:')
    assert not (root / 'matrix-status.json').exists(), 'Use a fresh matrix; never overwrite an existing run'
    status = {'phase': 'starting', 'pid': os.getpid(), 'startedAt': time.time(), 'runs': {}}
    save(root / 'matrix-status.json', status)
    try:
        for name, heap, memory in (('legacy-3g', '3g', '4g'), ('legacy-2g', '2g', '3g')):
            status['phase'] = name
            save(root / 'matrix-status.json', status)
            command = [sys.executable, str(root / 'tools/check-import-container-budget.py'),
                       '--work-root', str(root), '--fixture', str(root / 'fixture'),
                       '--jar', str(root / 'app.jar'), '--helper', str(root / 'helper'),
                       '--image', args.image, '--run-name', name, '--heap', heap,
                       '--memory', memory, '--cpus', '4', '--timeout-seconds', '2400']
            with (root / (name + '-controller.log')).open('w', encoding='utf-8') as log:
                completed = subprocess.run(command, stdout=log, stderr=subprocess.STDOUT, check=False)
            run = root / name
            status['runs'][name] = {'exitCode': completed.returncode}
            save(root / 'matrix-status.json', status)
            if completed.returncode:
                raise RuntimeError(name + ' did not complete; preserve its database for failure analysis')
            evidence = read(run / 'container-result.json')
            proof = read(run / 'published-input-proof.json')
            assert evidence['componentCompleted'] and proof['allInputHashesVerified']
            assert proof['publishedState'] == read(root / 'reference/published-input-proof.json')['publishedState']
            assert proof['fixtureSha256'] == read(root / 'reference/result.json')['fixtureSha256']
            native = compare_semantics(root / 'reference', run)
            native['scope'] = 'Correctness only across Windows/Linux; performance is not paired'
            save(run / 'native-parity.json', native)
            assert native['verified'], 'Results differ from the validated native baseline'
            state = json.loads(subprocess.check_output(['docker', 'inspect', evidence['containerId']], text=True))[0]
            assert not state['State']['Running'] and state['Config']['Labels']['lineage.rehearsal'] == 'resource-budget'
            files = []
            for suffix in ('', '-wal', '-shm'):
                path = run / ('test.sqlite3' + suffix)
                if path.exists():
                    assert path.resolve().parent == run and path.is_file() and not path.is_symlink()
                    checksum = digest(path)
                    if not suffix:
                        assert checksum == proof['databaseSha256']
                    item = {'path': str(path), 'bytes': path.stat().st_size, 'sha256': checksum}
                    path.unlink()
                    files.append(item)
            save(run / 'owned-database-cleanup.json', {'files': files, 'diskFreeAfter': shutil.disk_usage(root).free,
                                                       'semanticProofsRetained': True})
            status['runs'][name].update(nativeParityVerified=True, seconds=evidence['java']['seconds'])
            save(root / 'matrix-status.json', status)
        left, right = root / 'legacy-3g', root / 'legacy-2g'
        records = [read(path / 'container-result.json') for path in (left, right)]
        for key in ('imageId', 'javaVersion', 'jarSha256', 'fixtureSha256', 'helperClassSha256', 'engine', 'queryMode'):
            assert records[0][key] == records[1][key], key
        assert records[0]['limits']['NanoCpus'] == records[1]['limits']['NanoCpus'] == 4000000000
        assert [r['limits']['Memory'] for r in records] == [4 * 1024**3, 3 * 1024**3]
        assert all(r['limits']['Memory'] == r['limits']['MemorySwap'] and r['limits']['NetworkMode'] == 'none' for r in records)
        assert read(left / 'published-input-proof.json')['publishedState'] == read(right / 'published-input-proof.json')['publishedState']
        comparison = compare_semantics(left, right)
        comparison.update(imageId=records[0]['imageId'], leftSeconds=records[0]['java']['seconds'],
                          rightSeconds=records[1]['java']['seconds'],
                          timeRatio=records[1]['java']['seconds']/records[0]['java']['seconds'],
                          actualContainerLimitsVerified=True)
        comparison['withinPreliminarySlowdownBudget'] = comparison['timeRatio'] <= 1.25
        save(root / 'container-comparison.json', comparison)
        assert comparison['verified']
        status['phase'] = 'complete'
        status['completedAt'] = time.time()
        save(root / 'matrix-status.json', status)
    except Exception as error:
        status.update(phase='failed', error=str(error), failedAt=time.time())
        save(root / 'matrix-status.json', status)
        raise


if __name__ == '__main__':
    main()
