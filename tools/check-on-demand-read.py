"""Run the read-only JDBC query probe against an explicitly supplied private connection file.

Requires a completed local Maven verify so its classpath uses the current source build.
Credentials are passed on stdin and never copied into the report or command line.
"""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile
import xml.etree.ElementTree as ET


def main():
    root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--config', required=True, type=Path)
    parser.add_argument('--out', type=Path)
    parser.add_argument('--mapped-rehearsal', action='store_true',
                        help='Write/test/remove a unique temporary schema; never write the configured business schema')
    parser.add_argument('--business-rehearsal',action='store_true',help='Verify published business proofs in an owned temporary schema')
    parser.add_argument('--mode-rehearsal',action='store_true',help='Verify metadata-only mode and controlled publication in an owned temporary schema')
    parser.add_argument('--java-home', type=Path, default=Path(r'C:\Program Files\Java\jdk-17'))
    args = parser.parse_args()
    if sum((args.mapped_rehearsal,args.business_rehearsal,args.mode_rehearsal))>1:
        parser.error('Select one isolated rehearsal per invocation')
    files = sorted((root / 'val-start/target/surefire-reports').glob('TEST-*.xml'))
    if not files:
        parser.error('Run Maven verify before this probe')
    properties = ET.parse(files[0]).getroot().find('properties')
    classpath = next(item.attrib['value'] for item in properties if item.attrib.get('name') == 'java.class.path')
    # Reactor reports may refer to the last packaged module JARs. Prefer the freshly compiled source classes.
    modules = ['val-domain', 'val-common', 'val-api', 'val-infrastructure', 'val-app', 'val-web', 'val-start']
    dependencies = [item for item in classpath.split(os.pathsep)
                    if not any(Path(item).name.startswith(module + '-') and item.endswith('.jar') for module in modules)]
    classpath = os.pathsep.join(dict.fromkeys([str(root / module / 'target/classes') for module in modules] + dependencies))
    config = json.loads(args.config.read_text(encoding='utf-8-sig'))
    if not all(config.get(key) for key in ('jdbc_url', 'schema', 'username', 'password')):
        parser.error('Connection file must contain jdbc_url, schema, username and password')
    output = args.out.resolve() if args.out else Path(tempfile.mkdtemp(prefix='on-demand-read-', dir=root / 'var'))
    output.mkdir(parents=True, exist_ok=True)
    command = [str(args.java_home / 'bin/java.exe'), '-Xmx256m', '-Dfile.encoding=UTF-8', '--class-path', classpath,
               str(root / ('tools/OnDemandModeProbe.java' if args.mode_rehearsal else 'tools/BusinessReadProbe.java' if args.business_rehearsal else 'tools/MappedReadProbe.java' if args.mapped_rehearsal else 'tools/OnDemandReadProbe.java'))]
    try:
        completed = subprocess.run(command, input=json.dumps(config), capture_output=True, encoding='utf-8',
                                   cwd=root, timeout=120 if args.mapped_rehearsal or args.business_rehearsal or args.mode_rehearsal else 60,
                                   creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        rows = [line for line in completed.stdout.splitlines() if line.startswith('{')]
        report = json.loads(rows[-1]) if rows else {'status': 'no_probe_report'}
        report['process_exit_code'] = completed.returncode
    except subprocess.TimeoutExpired:
        report = {'status': 'probe_timeout'}
    report['business_schema_writes'] = False
    if not args.mapped_rehearsal and not args.business_rehearsal and not args.mode_rehearsal:
        report['database_writes'] = False
    filename = 'gauss-mode-probe.json' if args.mode_rehearsal else 'gauss-business-probe.json' if args.business_rehearsal else 'gauss-mapped-probe.json' if args.mapped_rehearsal else 'gauss-read-probe.json'
    (output / filename).write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
    print(json.dumps({'status': report['status'], 'output': str(output / filename), 'business_schema_writes': False}))
    return 0 if report['status'] == 'passed' else 1


if __name__ == '__main__':
    raise SystemExit(main())
