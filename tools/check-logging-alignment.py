"""Archive logging isolation and candidate evidence without claiming 2.17.1 acceptance."""
import importlib.util
import json
from pathlib import Path
import shutil
import xml.etree.ElementTree as ET
import zipfile


def main():
    root = Path(__file__).resolve().parent.parent
    out = root / 'var/logging-alignment-20261027'
    spec = importlib.util.spec_from_file_location('evidence', root / 'tools/check-engineering-alignment.py')
    helper = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(helper)
    read = lambda p: json.loads(p.read_text(encoding='utf-8'))
    for name in ('default-build.log', 'candidate-build.log', 'default-runtime-tree.log'):
        assert 'BUILD SUCCESS' in helper.text(out / name), name
    before = read(out / 'lineage-before.json')
    business = [name for name in before if '/src/main/' in name and name.endswith('.java')]
    assert all(helper.sha(root / name) == before[name] for name in business)
    host = root.parent / 'val-app/val-app'
    host_before = read(out / 'val-app-before.json')
    assert helper.manifest(host) == host_before
    suites = []
    for path in root.glob('val-*/target/surefire-reports/TEST-*.xml'):
        report = ET.parse(path).getroot()
        suites.append(dict(file=path.relative_to(root).as_posix(), **{key: int(report.get(key, 0))
            for key in ('tests', 'failures', 'errors', 'skipped')}))
    totals = {key: sum(row[key] for row in suites) for key in ('tests', 'failures', 'errors', 'skipped')}
    assert totals == dict(tests=174, failures=0, errors=0, skipped=0), totals
    coverage = {}
    for path in root.glob('val-*/target/site/jacoco/jacoco.xml'):
        counters = {n.get('type'): (int(n.get('missed')), int(n.get('covered')))
            for n in ET.parse(path).getroot().findall('./counter')}
        assert counters['METHOD'][0] == 0 and counters['LINE'][1] / sum(counters['LINE']) >= .7
        coverage[path.relative_to(root).parts[0]] = counters
    for module in ('val-web',):
        path = root / module / 'target/logging-runtime-dependencies.txt'
        tree = path.read_text(encoding='utf-8')
        for forbidden in ('logback-', 'log4j-core:', 'log4j-slf4j', 'log4j-to-slf4j:', 'spring-boot-starter-logging:'):
            assert forbidden not in tree, (module, forbidden)
        assert 'org.slf4j:slf4j-api:' in tree
        shutil.copyfile(path, out / (module + '-runtime-dependencies.txt'))
        with zipfile.ZipFile(root / module / 'target' / (module + '-1.0.0-SNAPSHOT.jar')) as archive:
            assert not any(Path(n).name.startswith(('log4j2', 'logback')) for n in archive.namelist())
    default = root / 'val-start/target/val-start-1.0.0-SNAPSHOT.jar'
    candidate = root / 'val-start/target/log4j2-candidate/val-start-1.0.0-SNAPSHOT.jar'
    artifacts = {}
    for label, path in [('default', default), ('candidate', candidate)]:
        digest = helper.sha(path)
        artifacts[label] = digest
        archived = root / 'var/verification-artifacts' / (digest + '.jar')
        if not archived.exists():
            shutil.copyfile(path, archived)
        assert helper.sha(archived) == digest
    default_check = read(out / 'default-bootstrap/result.json')
    assert default_check['verified'] and default_check['artifact_sha256'] == artifacts['default']
    with zipfile.ZipFile(default) as archive:
        names = archive.namelist()
        assert any('/logback-classic-' in n for n in names) and not any('/log4j-core-' in n for n in names)
    originals = {
        'var/lineage.sqlite3': '6631885844685d3d3e7c7a94333ff93f272875355a5296b6b2e017c4f7b90034',
        'var/ha-upgrade-20261026-103005/lineage-bank.jar': '5da8b40da757dba51639ae83a77689218062fed431c8ebe9147c212830b0eada',
    }
    assert all(helper.sha(root / name) == digest for name, digest in originals.items())
    failures = read(out / 'candidate-results.json') + read(out / 'core-preserving-candidate-results.json')
    assert all(not row['verified'] for row in failures)
    minimum = read(out / 'minimum-api-candidate-results.json')
    assert not minimum[0]['verified'] and minimum[1]['verified']
    packages = [(p.stat().st_mtime, p, read(p)) for p in (root / 'var').glob('logging-package-*/result.json')]
    _, package_path, package = max(packages)
    assert package['verified'] and package['artifact_sha256'] == artifacts['candidate']
    assert package['all_test_jvms_stopped'] and package['bootstrap_application_started_and_closed']
    assert package['probe_source_sha256'] == helper.sha(root / 'tools/LoggingCompatibilityProbe.java')
    bridges = [(p.stat().st_mtime, p, read(p)) for p in (root / 'var').glob('val-bridge-*/result.json')]
    _, bridge_path, bridge = max(bridges)
    assert bridge['verified'] and bridge['logging_artifact_sha256'] == artifacts['candidate']
    assert bridge['host_logging_routing_verified']
    assert all(helper.sha(Path(name)) == digest for name, digest in bridge['executed_sources'].items())
    assert all(helper.sha(root / name) == digest for name, digest in bridge['project_main_sources'].items())
    ns = {'m': 'http://maven.apache.org/POM/4.0.0'}
    profiles = ET.parse(root / 'val-start/pom.xml').findall('./m:profiles/m:profile', ns)
    profile = next(p for p in profiles if p.findtext('m:id', '', ns) == 'logging-log4j2-candidate')
    assert profile.find('m:activation', ns) is None
    sources = [root / name for name in ('pom.xml', 'README.md', '.gitignore')]
    for module in root.glob('val-*'):
        if module.is_dir():
            sources.append(module / 'pom.xml')
            sources.extend(p for p in (module / 'src').rglob('*') if p.is_file())
    for directory in ('tools', 'docs', 'integration'):
        sources.extend(p for p in (root / directory).rglob('*') if p.is_file() and '__pycache__' not in p.parts)
    sources = sorted(set(sources))
    password = read(root / 'var/gaussdb-test/connection.json')['password']
    for path in sources + list(out.rglob('*.log')):
        data = path.read_bytes()
        assert all(password.encode(encoding) not in data for encoding in ('utf-8', 'utf-16-le', 'utf-16-be'))
    with zipfile.ZipFile(out / 'review-source.zip', 'w', zipfile.ZIP_DEFLATED) as archive:
        for path in sources:
            archive.write(path, path.relative_to(root).as_posix())
        archive.write(root / 'var/dependency-alignment-20261027/settings-public.xml', 'reproduction/settings-public.xml')
    helper.save(out / 'source-manifest.json', {p.relative_to(root).as_posix(): helper.sha(p) for p in sources})
    helper.save(out / 'test-summary.json', dict(totals=totals, suites=suites))
    helper.save(out / 'coverage-summary.json', coverage)
    result = dict(verified=True, scope='logging dependency isolation and local candidate verification',
        requested_log4j_2171_switch_completed=False, default_backend_changed=False,
        candidate_profile_auto_activated=False, candidate_log4j_version='2.19.0', artifacts=artifacts,
        tests=totals, business_java_sources_unchanged=len(business), host_files_unchanged=len(host_before),
        candidate_package_result=package_path.relative_to(root).as_posix(),
        candidate_host_bridge_result=bridge_path.relative_to(root).as_posix(),
        actual_val_app_modified=False, complete_val_app_build_performed=False,
        external_database_access_performed=False, database_primary_standby_switch_performed=False,
        full_pair_write_refresh_performed=False, original_files=originals,
        source_archive_sha256=helper.sha(out / 'review-source.zip'))
    helper.save(out / 'verification.json', result)
    print(json.dumps(result, ensure_ascii=True))


if __name__ == '__main__':
    main()
