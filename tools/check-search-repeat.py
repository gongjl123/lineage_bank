"""Cross-version search fingerprints and three fixed-count query measurements per artifact."""
import argparse
import datetime
import hashlib
import json
import os
from pathlib import Path
import shutil
import statistics
import subprocess
import sys


ROOT=Path(__file__).resolve().parent.parent

def read(path):return json.loads(path.read_text(encoding='utf-8'))
def save(path,data):path.write_text(json.dumps(data,ensure_ascii=False,indent=2),encoding='utf-8')

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--before',type=Path,required=True)
    parser.add_argument('--after',type=Path,required=True)
    parser.add_argument('--out',type=Path,required=True)
    args=parser.parse_args()
    out=args.out.resolve();out.mkdir(parents=True,exist_ok=True)
    assert not (out/'query-progress.json').exists(),'Use a fresh result directory'
    versions={'old':args.before.resolve(),'new':args.after.resolve()}
    hashes={k:hashlib.sha256(p.read_bytes()).hexdigest() for k,p in versions.items()}
    state=dict(state='running',started=datetime.datetime.now().astimezone().isoformat(),
               order=['old','new','new','old','old','new'],max_heap='4g',jfr=False,
               artifact_hashes=hashes,runs=[])
    save(out/'query-progress.json',state)
    expected=None
    try:
        for index,label in enumerate(state['order'],1):
            assert shutil.disk_usage(ROOT).free>=12*2**30,'Insufficient free space for another isolated run'
            tag=f'phase6-search-{index}-{label}'
            previous=set((ROOT/'var').glob('memory-write-'+tag+'-*'))
            state['current']=dict(index=index,version=label,started=datetime.datetime.now().astimezone().isoformat())
            save(out/'query-progress.json',state)
            print(f'START {index}/6 {label}',flush=True)
            with (out/f'query-{index}-{label}.log').open('w',encoding='utf-8') as log:
                subprocess.run([sys.executable,'-u',str(ROOT/'tools/check-memory-write.py'),
                    '--source-db',str(ROOT/'var/lineage.sqlite3'),'--jar',str(versions[label]),
                    '--workload','search','--max-heap','4g','--label',tag],cwd=ROOT,
                    stdout=log,stderr=subprocess.STDOUT,check=True,timeout=900,
                    env={**os.environ,'PYTHONUTF8':'1'})
            runs=list(set((ROOT/'var').glob('memory-write-'+tag+'-*'))-previous)
            assert len(runs)==1,runs
            path=runs[0]/'result.json';data=read(path)
            assert data['verified'] and data['source_inventory_unchanged'] and data['documents']==1556
            assert data['jar_sha256']==hashes[label]
            assert len(data['query_fingerprints'])==44
            if expected is None:expected=data
            for key in ['source_manifest','raw_stats','mapped_stats','query_fingerprints','helper_sha256','runner_sha256']:
                assert data[key]==expected[key],(key,path)
            row=dict(index=index,version=label,result=path.relative_to(ROOT).as_posix(),verified=True,
                     query_cases_equal=True,source_manifest=data['source_manifest'],
                     jar_sha256=data['jar_sha256'],helper_sha256=data['helper_sha256'],runner_sha256=data['runner_sha256'],
                     measurements=data['measurements'],settled_heap_before=data['settled_heap_before'],
                     settled_heap_after=data['settled_heap_after'])
            state['runs'].append(row);save(out/'query-progress.json',state)
            print(f"DONE {index}/6 {label} mapped_p95={data['measurements']['mapped']['p95_ms']:.3f}ms "
                  f"raw_p95={data['measurements']['raw']['p95_ms']:.3f}ms",flush=True)
        summary={}
        for label in versions:
            rows=[row for row in state['runs'] if row['version']==label]
            summary[label]={view:{key:dict(median=statistics.median(row['measurements'][view][key] for row in rows),
                                               min=min(row['measurements'][view][key] for row in rows),
                                               max=max(row['measurements'][view][key] for row in rows))
                                  for key in ['p50_ms','p95_ms','p99_ms','thread_cpu_ms','allocated_bytes_per_query']}
                            for view in ['mapped','raw']}
            summary[label]['settled_heap_after']={key:fn(row['settled_heap_after'] for row in rows)
                    for key,fn in [('median',statistics.median),('min',min),('max',max)]}
        state.update(state='complete',verified=True,summary=summary,
                     finished=datetime.datetime.now().astimezone().isoformat())
        save(out/'query-progress.json',state)
        print('COMPLETE '+json.dumps(summary),flush=True)
    except BaseException as error:
        state.update(state='failed',error=repr(error));save(out/'query-progress.json',state);raise

if __name__=='__main__':main()
