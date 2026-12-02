"""Compare original JSON retention in two packaged builds using a read-only source database.

The Java probe checks every original against persisted JSON, then reports heap after
explicit GC. It excludes normalization, graphs, HTTP and all production capacity claims.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source-db', required=True, type=Path)
    parser.add_argument('--before-jar', required=True, type=Path)
    parser.add_argument('--after-jar', required=True, type=Path)
    parser.add_argument('--java-home', default=r'C:\Program Files\Java\jdk-17', type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parent.parent
    run = Path(tempfile.mkdtemp(prefix='original-retention-', dir=root / 'var'))
    print('WORKSPACE=' + str(run), flush=True)
    result = {'scope': __doc__, 'source_db': str(args.source_db.resolve())}
    for label, jar in [('before', args.before_jar), ('after', args.after_jar)]:
        case = run / label
        case.mkdir()
        shutil.copyfile(jar, case / 'app.jar')
        with zipfile.ZipFile(case / 'app.jar') as archive:
            for name in archive.namelist():
                if name.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')) and not name.endswith('/'):
                    target = (case / name).resolve()
                    if case not in target.parents:
                        raise ValueError('Unsafe JAR member')
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes(archive.read(name))
        classes = case / 'probe-classes'
        classes.mkdir()
        cp = os.pathsep.join(str(case / path) for path in ('probe-classes', 'BOOT-INF/classes', 'BOOT-INF/lib/*'))
        java_suffix = '.exe' if os.name == 'nt' else ''
        subprocess.run([str(args.java_home / ('bin/javac' + java_suffix)), '-encoding', 'UTF-8', '-cp', cp,
                        '-d', str(classes), str(root / 'tools/OriginalRetentionProbe.java')], check=True)
        command = [str(args.java_home / ('bin/java' + java_suffix)), '-Xms128m', '-Xmx1g',
                   '-XX:+ExitOnOutOfMemoryError', '-Dfile.encoding=UTF-8', '-cp', cp,
                   'OriginalRetentionProbe', str(args.source_db.resolve())]
        completed = subprocess.run(command, cwd=case, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                   text=True, encoding='utf-8', errors='replace', timeout=300,
                                   creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        (case / 'probe.log').write_text(completed.stdout, encoding='utf-8')
        if completed.returncode:
            raise RuntimeError(label + ' failed; inspect ' + str(case / 'probe.log'))
        row = json.loads(next(line for line in reversed(completed.stdout.splitlines()) if line.startswith('{')))
        row['jar_sha256'] = hashlib.sha256((case / 'app.jar').read_bytes()).hexdigest()
        result[label] = row
        print(label + ': ' + json.dumps(row), flush=True)
    assert result['before']['documents'] == result['after']['documents']
    assert result['before']['source_json_bytes'] == result['after']['source_json_bytes']
    result['verified'] = result['before']['verified'] and result['after']['verified']
    result['retained_delta_reduction'] = 1 - result['after']['retained_delta'] / result['before']['retained_delta']
    (run / 'result.json').write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding='utf-8')
    print('RESULT=' + str(run / 'result.json'), flush=True)


if __name__ == '__main__':
    main()
