"""Load a private SQLite snapshot and inspect ordered Java object roots with a test-only size agent."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import sqlite3
import subprocess
import tempfile
import zipfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source-db', required=True, type=Path)
    parser.add_argument('--jar', required=True, type=Path)
    parser.add_argument('--max-heap', default='3g')
    parser.add_argument('--label', default='run')
    parser.add_argument('--java-home', type=Path, default=Path(r'C:\Program Files\Java\jdk-17'))
    args = parser.parse_args()
    root = Path(__file__).resolve().parent.parent
    run = Path(tempfile.mkdtemp(prefix='graph-footprint-' + args.label + '-', dir=root / 'var'))
    print('WORKSPACE=' + str(run), flush=True)
    with sqlite3.connect(args.source_db.resolve().as_uri() + '?mode=ro', uri=True) as source:
        with sqlite3.connect(run / 'test.sqlite3') as target:
            source.backup(target)
    shutil.copyfile(args.jar, run / 'app.jar')
    with zipfile.ZipFile(run / 'app.jar') as archive:
        for name in archive.namelist():
            if name.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')) and not name.endswith('/'):
                target = (run / name).resolve()
                if run not in target.parents: raise ValueError('Unsafe archive path')
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(archive.read(name))
    classes = run / 'classes'
    classes.mkdir()
    cp = os.pathsep.join(str(run / p) for p in ('classes', 'BOOT-INF/classes', 'BOOT-INF/lib/*'))
    binary = lambda name: str(args.java_home / ('bin/' + name + ('.exe' if os.name == 'nt' else '')))
    subprocess.run([binary('javac'), '-encoding', 'UTF-8', '-cp', cp, '-d', str(classes),
        str(root / 'tools/GraphFootprintAgent.java'), str(root / 'tools/GraphFootprintProbe.java')], check=True)
    (run / 'agent-manifest.txt').write_text('Premain-Class: GraphFootprintAgent\n\n', encoding='utf-8')
    subprocess.run([binary('jar'), '--create', '--file', str(run / 'agent.jar'), '--manifest', str(run / 'agent-manifest.txt'),
        '-C', str(classes), 'GraphFootprintAgent.class'], check=True)
    opens = ['java.lang', 'java.util', 'java.util.concurrent', 'java.util.concurrent.atomic', 'java.util.regex',
             'java.time', 'java.math', 'java.lang.ref', 'java.nio']
    command = [binary('java'), '-Xms256m', '-Xmx' + args.max_heap, '-XX:+ExitOnOutOfMemoryError',
        '-Dfile.encoding=UTF-8', '-Xlog:gc:file=gc.log:time,level,tags', '-javaagent:' + str(run / 'agent.jar')]
    for package in opens: command += ['--add-opens', 'java.base/' + package + '=ALL-UNNAMED']
    command += ['-cp', cp, 'GraphFootprintProbe', str(run)]
    (run / 'command.json').write_text(json.dumps(command), encoding='utf-8')
    with (run / 'probe.log').open('w', encoding='utf-8') as log:
        completed = subprocess.run(command, cwd=run, stdout=log, stderr=subprocess.STDOUT, timeout=900,
            creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
    result = dict(exit_code=completed.returncode, jar_sha256=hashlib.sha256((run / 'app.jar').read_bytes()).hexdigest(),
                  max_heap=args.max_heap, source_db=str(args.source_db.resolve()))
    if (run / 'java-result.json').exists():
        result.update(json.loads((run / 'java-result.json').read_text(encoding='utf-8')))
    result['verified'] = completed.returncode == 0 and result.get('verified', False)
    (run / 'result.json').write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding='utf-8')
    print(json.dumps({k:v for k,v in result.items() if k not in ('roots','raw_stats','mapped_stats')},ensure_ascii=False),flush=True)
    print('RESULT=' + str(run / 'result.json'), flush=True)
    if not result['verified']: raise SystemExit(1)


if __name__ == '__main__': main()
