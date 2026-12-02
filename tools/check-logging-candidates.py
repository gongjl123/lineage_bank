"""Exercise fixed Log4j 2.17.1 API/Core with isolated SLF4J bridge candidates."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--core-preserving', action='store_true')
    parser.add_argument('--minimum-api', action='store_true')
    args = parser.parse_args()
    root = Path(__file__).resolve().parent.parent
    out = root / 'var/logging-alignment-20261027'
    report = ET.parse(root / 'val-start/target/surefire-reports/TEST-com.icbc.val.start.config.LineageSourceIntegrationTest.xml')
    props = {p.get('name'): p.get('value', '') for p in report.findall('./properties/property')}
    base = [p for p in props['surefire.test.class.path'].split(os.pathsep)
        if not Path(p).name.startswith(('log4j-', 'logback-', 'jul-to-slf4j-'))]
    libs = out / 'candidate-libs'
    java = Path(r'C:\Program Files\Java\jdk-17\bin')
    source = root / 'tools/LoggingCompatibilityProbe.java'
    environment = {k: v for k, v in os.environ.items() if not k.startswith('LINEAGE_')}
    results = []
    candidates = [('boot-default-bridge', '2.17.1', 'log4j-slf4j2-impl-2.21.1.jar'),
            ('first-stable-slf4j2-bridge', '2.17.1', 'log4j-slf4j2-impl-2.19.0.jar'),
            ('old-binding-negative-control', '2.17.1', 'log4j-slf4j-impl-2.17.1.jar')]
    if args.core_preserving:
        candidates = [('core-2171-api-2211', '2.21.1', 'log4j-slf4j2-impl-2.21.1.jar')]
    if args.minimum_api:
        candidates = [('core-2171-api-2190', '2.19.0', 'log4j-slf4j2-impl-2.19.0.jar'),
                ('matched-2190-control', '2.19.0', 'log4j-slf4j2-impl-2.19.0.jar')]
    for label, api_version, bridge in candidates:
        run = out / label
        run.mkdir(exist_ok=True)
        classes = run / 'classes'
        classes.mkdir(exist_ok=True)
        core_version = '2.19.0' if label == 'matched-2190-control' else '2.17.1'
        common = [str(libs / ('log4j-api-' + api_version + '.jar')), str(libs / ('log4j-core-' + core_version + '.jar'))]
        if args.minimum_api:
            common.append(str(libs / 'log4j-jul-2.19.0.jar'))
        cp = os.pathsep.join([str(classes), *base, *common, str(libs / bridge)])
        (run / 'classpath.txt').write_text(cp, encoding='utf-8')
        (run / 'log4j2.xml').write_text('''<?xml version="1.0" encoding="UTF-8"?>
<Configuration status="WARN"><Appenders>
 <Console name="Console"><PatternLayout charset="UTF-8" pattern="%level %logger %msg request=%X{request} field=%X{probe_field}%n%throwable"/></Console>
 <File name="File" fileName="probe.log" append="false"><PatternLayout charset="UTF-8" pattern="%level %logger %msg request=%X{request} field=%X{probe_field}%n%throwable"/></File>
</Appenders><Loggers><Root level="INFO"><AppenderRef ref="Console"/><AppenderRef ref="File"/></Root></Loggers></Configuration>
''', encoding='utf-8')
        with (run / 'compile.log').open('wb') as log:
            subprocess.run([str(java / 'javac.exe'), '-J-Xmx256m', '-proc:none', '--release', '17', '-encoding', 'UTF-8',
                '-cp', cp, '-d', str(classes), str(source)], stdout=log, stderr=subprocess.STDOUT,
                timeout=60, check=True, creationflags=0x08000000)
        with (run / 'console.log').open('wb') as log:
            process = subprocess.run([str(java / 'java.exe'), '-Xms64m', '-Xmx256m', '-Dfile.encoding=UTF-8',
                '-cp', cp, 'LoggingCompatibilityProbe', str(run)], cwd=run, env=environment,
                stdout=log, stderr=subprocess.STDOUT, timeout=90, creationflags=0x08000000)
        result = json.loads((run / 'result.json').read_text(encoding='utf-8'))
        result.update(candidate=label, bridge=bridge, exit_code=process.returncode)
        results.append(result)
        print(json.dumps(result, ensure_ascii=True), flush=True)
    result_name = 'core-preserving-candidate-results.json' if args.core_preserving else 'candidate-results.json'
    if args.minimum_api:
        result_name = 'minimum-api-candidate-results.json'
    (out / result_name).write_text(json.dumps(results, ensure_ascii=True, indent=2), encoding='utf-8')


if __name__ == '__main__':
    main()
