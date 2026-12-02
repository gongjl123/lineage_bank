"""Sequential paired full-data checks; mutations stay in per-run SQLite copies."""
import argparse
import datetime
import hashlib
import importlib.util
import json
from pathlib import Path
import shutil
import statistics
import subprocess
import sys


ROOT = Path(__file__).resolve().parent.parent
VERSIONS = {
    'A': '65cd4c706872abe4adc61e25a5db2a754c56c237b20abf9ebb059c11b90c5cce',
    'B': '5221f58123e87d2f2fded1f97dd3d45d883fd2da6ea31c6efd3ba803051ec0b0',
}


def read(path):
    return json.loads(path.read_text(encoding='utf-8'))


def save(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding='utf-8')


def phases(path):
    rows = [json.loads(line[7:]) for line in path.read_text(encoding='utf-8').splitlines()
            if line.startswith('METRIC ')]
    previous = dict(elapsed_ms=0, main_cpu_ms=0, process_cpu_ms=0, gc_ms=0, gc_count=0)
    result = []
    phase = 'startup'
    for row in rows:
        result.append(dict(phase=phase, **{key: row[key] - previous[key]
                      for key in previous}))
        phase = row['phase']
        previous = {key: row[key] for key in previous}
    assert rows and rows[-1]['phase'] == 'complete'
    return rows, result


def summarize(result_path, expected):
    data = read(result_path)
    assert data['verified'] and data['source_inventory_unchanged'], str(result_path)
    for key in ('documents', 'source_manifest', 'raw_stats', 'mapped_stats', 'graph_fingerprints'):
        assert data[key] == expected[key], (key, result_path)
    assert len(data['graph_fingerprints']) == 8
    events, durations = phases(result_path.parent / 'workload.log')
    return dict(result=result_path.relative_to(ROOT).as_posix(), verified=True,
                elapsed_ms=events[-1]['elapsed_ms'], main_cpu_ms=events[-1]['main_cpu_ms'],
                process_cpu_ms=events[-1]['process_cpu_ms'], gc_ms=events[-1]['gc_ms'],
                gc_count=events[-1]['gc_count'], phases=durations,
                heap_peak=max(data['heap_peaks'].values()), rss_peak=max(data['rss_peaks'].values()),
                queries=data['queries'], query_latency=data['query_latency'],
                query_latency_by_start_phase=data['query_latency_by_start_phase'],
                jar_sha256=data['jar_sha256'], helper_sha256=data['helper_sha256'],
                runner_sha256=data['runner_sha256'], eight_fingerprints_equal=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    assert not (out / 'progress.json').exists(), 'Use a fresh output directory'
    baseline = read(ROOT / 'var/memory-write-phase4-before-yh2s9oic/result.json')
    for label, sha in VERSIONS.items():
        jar = ROOT / 'var/verification-artifacts' / (sha + '.jar')
        assert hashlib.sha256(jar.read_bytes()).hexdigest() == sha, label
    spec = importlib.util.spec_from_file_location('memory_check', ROOT / 'tools/check-memory-write.py')
    helper = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(helper)
    source = ROOT / 'var/lineage.sqlite3'
    assert helper.manifest(source) == baseline['source_manifest'], 'Source data changed since phase 4'
    java = Path(r'C:\Program Files\Java\jdk-17\bin\java.exe')
    version = subprocess.run([str(java), '-version'], capture_output=True, text=True, check=True)
    state = dict(started=datetime.datetime.now().astimezone().isoformat(), state='running',
                 order=['A', 'B', 'B', 'A', 'A', 'B'], max_heap='4g', jfr=False,
                 java_version=version.stderr, source_manifest=baseline['source_manifest'], runs=[])
    save(out / 'progress.json', state)
    try:
        for index, label in enumerate(state['order'], 1):
            free = shutil.disk_usage(ROOT).free
            assert free >= 12 * 2**30, 'Disk free below 12 GiB; clean completed copies before retry'
            tag = f'phase5-repeat-{index}-{label.lower()}'
            state.update(current=dict(index=index, version=label, label=tag,
                                      started=datetime.datetime.now().astimezone().isoformat(), free_bytes=free))
            save(out / 'progress.json', state)
            print(f'START {index}/6 {label} free={free/2**30:.2f}GiB', flush=True)
            command = [sys.executable, '-u', str(ROOT / 'tools/check-memory-write.py'),
                       '--source-db', str(source), '--jar',
                       str(ROOT / 'var/verification-artifacts' / (VERSIONS[label] + '.jar')),
                       '--max-heap', '4g', '--label', tag]
            previous_workspaces = set((ROOT / 'var').glob('memory-write-' + tag + '-*'))
            with (out / f'run-{index}-{label}.log').open('w', encoding='utf-8') as log:
                subprocess.run(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT,
                               check=True, timeout=1800)
            workspaces = list(set((ROOT / 'var').glob('memory-write-' + tag + '-*')) - previous_workspaces)
            assert len(workspaces) == 1, workspaces
            row = summarize(workspaces[0] / 'result.json', baseline)
            assert row['jar_sha256'] == VERSIONS[label]
            if state['runs']:
                assert row['helper_sha256'] == state['runs'][0]['helper_sha256']
                assert row['runner_sha256'] == state['runs'][0]['runner_sha256']
            row.update(index=index, version=label)
            state['runs'].append(row)
            save(out / 'progress.json', state)
            print(f"DONE {index}/6 {label} elapsed={row['elapsed_ms']/1000:.2f}s "
                  f"CPU={row['main_cpu_ms']/1000:.2f}s p95={row['query_latency']['p95_ms']:.2f}ms", flush=True)
        groups = {label: [r for r in state['runs'] if r['version'] == label] for label in VERSIONS}
        summary = {label: {key: dict(median=statistics.median(r[key] for r in rows),
                                    min=min(r[key] for r in rows), max=max(r[key] for r in rows))
                           for key in ('elapsed_ms', 'main_cpu_ms', 'process_cpu_ms', 'gc_ms',
                                       'heap_peak', 'rss_peak')}
                   for label, rows in groups.items()}
        pairs = []
        for index in range(0, 6, 2):
            pair = {row['version']: row for row in state['runs'][index:index+2]}
            pairs.append(pair['B']['elapsed_ms']/pair['A']['elapsed_ms']-1)
        change = summary['B']['elapsed_ms']['median']/summary['A']['elapsed_ms']['median']-1
        state.update(state='complete', verified=True, summary=summary, paired_elapsed_changes=pairs,
                     median_elapsed_change=change,
                     investigate_regression=change > .05 and sum(v > 0 for v in pairs) >= 2,
                     finished=datetime.datetime.now().astimezone().isoformat())
        save(out / 'progress.json', state)
        print('COMPLETE ' + json.dumps(dict(median_elapsed_change=change, pairs=pairs,
                                           investigate=state['investigate_regression'])), flush=True)
    except BaseException as error:
        state.update(state='failed', error=repr(error))
        save(out / 'progress.json', state)
        raise


if __name__ == '__main__':
    main()
