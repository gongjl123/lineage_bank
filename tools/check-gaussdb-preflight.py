"""Compile and run a SELECT-only GaussDB identity/namespace probe.

Credentials are read from a local JSON file or referenced environment variables,
passed on stdin, and never stored in the rehearsal directory or command line.
--prepare-only loads the packaged driver without attempting a database login.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import zipfile


def sha(path):
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(8 * 1024 * 1024), b''):
            digest.update(block)
    return digest.hexdigest()


def main():
    root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--config', type=Path, help='Private JSON connection file; never copied to output')
    parser.add_argument('--prepare-only', action='store_true')
    parser.add_argument('--jar', type=Path, default=root / 'var/verification-artifacts/a75ca3ca392659ff25973ffdc87723443505b88c05bb0c239ceb91b0f9a27fc0.jar')
    parser.add_argument('--java-home', type=Path, default=Path(r'C:\Program Files\Java\jdk-17'))
    parser.add_argument('--driver-class', default='org.postgresql.Driver')
    parser.add_argument('--expected-product', choices=('GaussDB', 'openGauss'),
                        help='Defaults to GaussDB, or the explicit expected_product in the private config')
    parser.add_argument('--driver-jar', type=Path, help='Optional existing vendor JDBC JAR; not downloaded by this tool')
    args = parser.parse_args()
    payload = dict(driver_class=args.driver_class, inspect_driver_only=args.prepare_only,
                   expected_product=args.expected_product or 'GaussDB')
    if not args.prepare_only:
        if not args.config: parser.error('--config is required unless --prepare-only is selected')
        config = json.loads(args.config.read_text(encoding='utf-8-sig'))
        payload['expected_product'] = args.expected_product or config.get('expected_product', 'GaussDB')
        if payload['expected_product'] not in ('GaussDB', 'openGauss'):
            parser.error('expected_product must be GaussDB or openGauss')
        for key in ('jdbc_url', 'schema', 'expected_database'):
            payload[key] = config.get(key, '')
        for key in ('username', 'password'):
            payload[key] = os.environ.get(config.get(key + '_env', ''), '') or config.get(key, '')
        if not all(isinstance(payload[key], str) and payload[key].strip()
                   for key in ('jdbc_url', 'schema', 'expected_database', 'username', 'password')):
            parser.error('Connection, schema, expected_database and credential values must be configured')
        if not payload['jdbc_url'].startswith(('jdbc:postgresql://', 'jdbc:gaussdb://')):
            parser.error('Expected an explicitly configured PostgreSQL/GaussDB JDBC URL')
        if not re.fullmatch(r'[A-Za-z_][A-Za-z0-9_]{0,62}', payload['schema']):
            parser.error('Invalid schema identifier')
        if any('REPLACE_' in str(value) for value in payload.values()):
            parser.error('Replace example placeholders before connecting')
    run = Path(tempfile.mkdtemp(prefix='gaussdb-preflight-', dir=root / 'var')).resolve()
    library = run / 'lib'; library.mkdir(); classes = run / 'classes'; classes.mkdir()
    selected = []
    with zipfile.ZipFile(args.jar) as archive:
        for name in archive.namelist():
            if not name.startswith('BOOT-INF/lib/'): continue
            filename = Path(name).name
            if filename.startswith(('postgresql-', 'jackson-databind-', 'jackson-core-', 'jackson-annotations-')) and filename.endswith('.jar'):
                target = library / filename
                target.write_bytes(archive.read(name)); selected.append(target)
    assert any(path.name.startswith('postgresql-') for path in selected), 'Packaged JDBC driver missing'
    if args.driver_jar:
        target = library / ('vendor-' + args.driver_jar.name)
        shutil.copyfile(args.driver_jar, target); selected.append(target)
    classpath = os.pathsep.join(str(path) for path in [classes] + selected)
    source = root / 'tools/GaussDbPreflight.java'
    shutil.copyfile(source, run / source.name)
    shutil.copyfile(__file__, run / Path(__file__).name)
    flags = getattr(subprocess, 'CREATE_NO_WINDOW', 0)
    with (run / 'compile.log').open('wb') as log:
        subprocess.run([str(args.java_home / 'bin/javac.exe'), '--release', '17', '-encoding', 'UTF-8',
            '-cp', classpath, '-d', str(classes), str(source)], stdout=log, stderr=subprocess.STDOUT,
            check=True, timeout=90, creationflags=flags)
    command = [str(args.java_home / 'bin/java.exe'), '-Xms32m', '-Xmx256m', '-Dfile.encoding=UTF-8',
               '-cp', classpath, 'GaussDbPreflight', str(run / 'probe.json')]
    result = dict(workspace=str(run), prepare_only=args.prepare_only, jar_sha256=sha(args.jar),
        helper_sha256=sha(source), runner_sha256=sha(Path(__file__)),
        libraries={path.name: sha(path) for path in selected},
        database_writes_performed=False, primary_standby_switch_performed=False)
    completed = subprocess.run(command, input=json.dumps(payload), capture_output=True, encoding='utf-8',
                               timeout=60, creationflags=flags)
    (run / 'probe.log').write_text(completed.stdout, encoding='utf-8')
    # The helper returns sanitized JSON rather than an exception dump containing connection details.
    result['exit_code'] = completed.returncode
    if (run / 'probe.json').exists():
        result['probe'] = json.loads((run / 'probe.json').read_text(encoding='utf-8'))
    else:
        result['probe'] = dict(status='probe_did_not_produce_sanitized_output')
    (run / 'result.json').write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding='utf-8')
    print('WORKSPACE=' + str(run), flush=True)
    print(json.dumps(dict(status=result['probe']['status'], exit_code=completed.returncode,
                         connected=result['probe'].get('connected', False),
                         database_writes_performed=False, primary_standby_switch_performed=False)), flush=True)
    if completed.returncode: raise SystemExit(completed.returncode)


if __name__ == '__main__':
    main()
