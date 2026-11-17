"""Explicitly prepare the optional mapped projection after its DDL has been installed.

This transitional offline command still builds the full legacy graph. Supply a previously
validated heap size and stop application writers. It does not install tables or enable queries.
"""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import xml.etree.ElementTree as ET


def main():
    root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--config', required=True, type=Path)
    parser.add_argument('--out', required=True, type=Path)
    parser.add_argument('--heap', required=True, help='Explicit tested JVM heap, for example 3072m; no implicit deployment recommendation')
    parser.add_argument('--apply', action='store_true', help='Write the derived projection and its publication marker')
    parser.add_argument('--rebuild-application-ids', action='store_true',
                        help='Offline upgrade from hex prefixes: rebuild raw/mapped identities and lake mappings atomically; preserve source documents')
    parser.add_argument('--initialize-empty', action='store_true',
                        help='First install only: initialize system rows in 22 empty lineage tables before publishing an empty V5 projection')
    parser.add_argument('--classpath-file', type=Path, help='Use an existing application runtime classpath instead of test reports')
    parser.add_argument('--java-home', type=Path,
                        default=Path(os.environ['JAVA_HOME']) if os.environ.get('JAVA_HOME') else None)
    args = parser.parse_args()
    if not args.apply or not re.fullmatch(r'[1-9][0-9]*[mMgG]', args.heap):
        parser.error('Provide --apply and a valid explicit --heap before publishing')
    java = str(args.java_home / 'bin' / ('java.exe' if os.name == 'nt' else 'java')) if args.java_home else shutil.which('java')
    if not java or not Path(java).is_file():
        parser.error('Set JAVA_HOME, provide --java-home, or put JDK 17+ java on PATH')
    if args.classpath_file:
        cp = args.classpath_file.read_text(encoding='utf-8-sig').strip()
    else:
        files = sorted((root / 'val-start/target/surefire-reports').glob('TEST-*.xml'))
        if not files:
            parser.error('Run the full Maven verify first')
        cp = next(p.get('value') for p in ET.parse(files[0]).getroot().find('properties') if p.get('name') == 'java.class.path')
        modules = ['val-domain', 'val-common', 'val-api', 'val-infrastructure', 'val-app', 'val-web', 'val-start']
        deps = [p for p in cp.split(os.pathsep) if not any(Path(p).name.startswith(m + '-') and p.endswith('.jar') for m in modules)]
        cp = os.pathsep.join(dict.fromkeys([str(root / m / 'target/classes') for m in modules] + deps))
    config = json.loads(args.config.read_text(encoding='utf-8-sig'))
    if not all(config.get(k) for k in ('jdbc_url', 'schema', 'username', 'password')):
        parser.error('Connection file must contain jdbc_url, schema, username and password')
    config['rebuild_application_ids'] = args.rebuild_application_ids
    config['initialize_empty'] = args.initialize_empty
    args.out.mkdir(parents=True, exist_ok=True)
    with (args.out / 'preparation.log').open('w', encoding='utf-8') as output:
        completed = subprocess.run([java, '-Xmx' + args.heap, '-Dfile.encoding=UTF-8',
                                    '--class-path', cp, str(root / 'tools/PrepareQueryProjection.java')],
                                   input=json.dumps(config), stdout=output, stderr=subprocess.STDOUT, encoding='utf-8', cwd=root,
                                   creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
    rows = [line for line in (args.out / 'preparation.log').read_text(encoding='utf-8').splitlines() if line.startswith('{')]
    report = json.loads(rows[-1]) if rows else {'status': 'no_preparation_report', 'publication_status': 'check_operation_before_retry'}
    report['process_exit_code'] = completed.returncode
    (args.out / 'query-projection-preparation.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
    print(json.dumps({'status': report['status'], 'output': str(args.out / 'query-projection-preparation.json')}, ensure_ascii=False))
    return 0 if report['status'] == 'passed' else 1


if __name__ == '__main__':
    raise SystemExit(main())
