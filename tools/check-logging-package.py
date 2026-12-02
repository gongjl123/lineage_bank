"""Verify the optional standalone Log4j2 candidate using bounded isolated JVMs and SQLite.

No HTTP listener, external database, original runtime or original data is touched.
"""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile


def main():
    root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', type=Path, required=True)
    args = parser.parse_args()
    jar = args.jar.resolve()
    spec = importlib.util.spec_from_file_location('resources', root / 'tools/check-schema-compatibility.py')
    resource = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(resource)
    assert resource.available_memory() >= 2 * 2 ** 30 and shutil.disk_usage(root).free >= 8 * 2 ** 30
    run = Path(tempfile.mkdtemp(prefix='logging-package-', dir=root / 'var')).resolve()
    result = dict(verified=False, artifact_sha256=hashlib.sha256(jar.read_bytes()).hexdigest(),
        scope='optional local candidate; not the confirmed intranet version',
        workspace=str(run), existing_database_writes_performed=False, external_database_access_performed=False,
        http_listener_started=False, database_primary_standby_switch_performed=False)
    save = lambda: (run / 'result.json').write_text(json.dumps(result, ensure_ascii=True, indent=2), encoding='utf-8')
    save()
    with zipfile.ZipFile(jar) as archive:
        for name in archive.namelist():
            if name.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')) and not name.endswith('/'):
                target = (run / name).resolve()
                assert run in target.parents
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(archive.read(name))
    logging_libs = sorted(p.name for p in (run / 'BOOT-INF/lib').iterdir()
        if p.name.startswith(('log4j-', 'logback-', 'jul-to-slf4j-')))
    assert logging_libs == ['log4j-api-2.19.0.jar', 'log4j-core-2.19.0.jar',
        'log4j-jul-2.19.0.jar', 'log4j-slf4j2-impl-2.19.0.jar'], logging_libs
    result['logging_libraries'] = logging_libs
    classes = run / 'classes'
    classes.mkdir()
    cp = os.pathsep.join(str(run / p) for p in ('classes', 'BOOT-INF/classes', 'BOOT-INF/lib/*'))
    java = Path(r'C:\Program Files\Java\jdk-17\bin')
    source = run / 'LoggingCompatibilityProbe.java'
    shutil.copyfile(root / 'tools/LoggingCompatibilityProbe.java', source)
    environment = {key: value for key, value in os.environ.items() if not key.startswith(('LINEAGE_', 'SPRING_'))
        and key not in ('JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS')}

    def execute(command, log_file, workdir):
        with log_file.open('wb') as log:
            subprocess.run(command, cwd=workdir, env=environment, stdout=log, stderr=subprocess.STDOUT,
                timeout=120, check=True, creationflags=0x08000000)

    execute([str(java / 'javac.exe'), '-J-Xmx256m', '-proc:none', '--release', '17', '-encoding', 'UTF-8',
        '-cp', cp, '-d', str(classes), str(source)], run / 'compile.log', run)
    probe = run / 'probe'
    probe.mkdir()
    execute([str(java / 'java.exe'), '-Xms64m', '-Xmx256m', '-Dfile.encoding=UTF-8', '-cp', cp,
        'LoggingCompatibilityProbe', str(probe), 'classpath:log4j2-spring.xml',
        str(probe / 'logs/lineage.log'), 'standalone'], run / 'probe-console.log', probe)
    checks = json.loads((probe / 'result.json').read_text(encoding='utf-8'))
    assert checks['verified'] and checks['rollover_backups'] <= 2
    console = (run / 'probe-console.log').read_text(encoding='utf-8')
    for marker in ('PROBE_CLASSIC', 'PROBE_FLUENT', 'PROBE_MDC', 'PROBE_EXCEPTION', 'PROBE_LOG4J_API',
            'PROBE_JUL', 'PROBE_OPERATION'):
        assert console.count(marker) == 1, marker
    app = run / 'application'
    app.mkdir()
    execute([str(java / 'java.exe'), '-Xms64m', '-Xmx512m', '-Dfile.encoding=UTF-8', '-jar', str(jar),
        '--spring.main.web-application-type=none', '--lineage.bootstrap-only=true',
        '--lineage.database.backend=sqlite', '--lineage.database.url=jdbc:sqlite:' + (app / 'isolated.sqlite3').as_posix(),
        '--lineage.upload.directory=' + str(app / 'uploads'), '--logging.file.path=' + str(app / 'logs')],
        run / 'application-console.log', app)
    app_log = (app / 'logs/lineage.log').read_text(encoding='utf-8')
    assert app_log.count('Started LineageLocalApplication') == 1
    for path in (run / 'probe-console.log', run / 'application-console.log'):
        log = path.read_text(encoding='utf-8')
        for unexpected in ('ERROR StatusLogger', 'NoSuchMethodError', 'NoClassDefFoundError', 'multiple SLF4J'):
            assert unexpected not in log, (path.name, unexpected)
    result.update(verified=True, bootstrap_application_started_and_closed=True, all_test_jvms_stopped=True,
        startup_exception_operation_jul_and_rollover_checks=checks,
        probe_source_sha256=hashlib.sha256(source.read_bytes()).hexdigest())
    save()
    print(json.dumps(dict(verified=True, workspace=str(run), artifact_sha256=result['artifact_sha256'],
        logging_libraries=logging_libs), ensure_ascii=True))


if __name__ == '__main__':
    main()
