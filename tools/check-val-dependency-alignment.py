"""Verify version alignment evidence without modifying val-app or starting applications."""
import importlib.util
import json
from pathlib import Path
import shutil
import socket
import xml.etree.ElementTree as ET
import zipfile


def main():
    root = Path(__file__).resolve().parent.parent
    out = root / 'var/dependency-alignment-20261027'
    spec = importlib.util.spec_from_file_location('engineering_evidence', root / 'tools/check-engineering-alignment.py')
    helper = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(helper)
    for name in ('aligned-build.log', 'aligned-dependencies.log'):
        assert 'BUILD SUCCESS' in helper.text(out / name), name
    before = json.loads((out / 'lineage-before.json').read_text(encoding='utf-8'))
    java_sources = [name for name in before if name.endswith('.java')]
    assert all(helper.sha(root / name) == before[name] for name in java_sources), 'Existing Java sources changed'
    host = root.parent / 'val-app' / 'val-app'
    host_before = json.loads((out / 'val-app-before.json').read_text(encoding='utf-8'))
    assert all(helper.sha(host / name) == digest for name, digest in host_before.items())
    summaries = []
    for path in sorted(root.glob('val-*/target/surefire-reports/TEST-*.xml')):
        report = ET.parse(path).getroot()
        summaries.append(dict(file=str(path.relative_to(root)), **{key: int(report.get(key, 0))
            for key in ('tests', 'failures', 'errors', 'skipped')}))
    totals = {key: sum(row[key] for row in summaries) for key in ('tests', 'failures', 'errors', 'skipped')}
    assert totals == dict(tests=170, failures=0, errors=0, skipped=0), totals
    coverage = {}
    for path in root.glob('val-*/target/site/jacoco/jacoco.xml'):
        counters = {node.get('type'): (int(node.get('missed')), int(node.get('covered')))
            for node in ET.parse(path).getroot().findall('./counter')}
        assert counters['METHOD'][0] == 0
        assert counters['LINE'][1] / sum(counters['LINE']) >= .7
        coverage[path.parts[-5]] = counters
    tree = (root / 'val-start/target/val-aligned-dependencies.txt').read_text(encoding='utf-8')
    expected = {
        'jackson-core': ('com.fasterxml.jackson.core', '2.21.5'),
        'jackson-databind': ('com.fasterxml.jackson.core', '2.21.5'),
        'jackson-annotations': ('com.fasterxml.jackson.core', '2.21'),
        'jackson-datatype-jsr310': ('com.fasterxml.jackson.datatype', '2.21.5'),
        'jackson-datatype-jdk8': ('com.fasterxml.jackson.datatype', '2.21.5'),
        'jackson-module-parameter-names': ('com.fasterxml.jackson.module', '2.21.5'),
        'commons-io': ('commons-io', '2.14.0'),
        'spring-boot-starter-validation': ('org.springframework.boot', '3.5.7'),
        'spring-boot': ('org.springframework.boot', '3.2.3'),
        'spring-boot-autoconfigure': ('org.springframework.boot', '3.2.3'),
        'spring-context': ('org.springframework', '6.1.4'),
        'hibernate-validator': ('org.hibernate.validator', '8.0.1.Final'),
        'tomcat-embed-el': ('org.apache.tomcat.embed', '10.1.19'),
        'druid': ('com.alibaba', '1.2.16'),
        'poi-ooxml': ('org.apache.poi', '5.2.5'),
        'byte-buddy': ('net.bytebuddy', '1.9.3'),
        'hamcrest-core': ('org.hamcrest', '1.3'),
        'hamcrest-library': ('org.hamcrest', '1.3'),
    }
    for artifact, (group, version) in expected.items():
        assert group + ':' + artifact + ':jar:' + version + ':' in tree, artifact
    assert 'org.hamcrest:hamcrest:jar:' not in tree and 'mockito-junit-jupiter' not in tree
    artifact = root / 'val-start/target/val-start-1.0.0-SNAPSHOT.jar'
    digest = helper.sha(artifact)
    with zipfile.ZipFile(artifact) as archive:
        libraries = [Path(name).name for name in archive.namelist() if name.startswith('BOOT-INF/lib/')]
        assert 'commons-io-2.14.0.jar' in libraries and 'jackson-core-2.21.5.jar' in libraries
        assert not any(name.startswith(('byte-buddy-', 'hamcrest-', 'mockito-', 'junit-')) for name in libraries)
    bridges = []
    for path in (root / 'var').glob('val-bridge-*/result.json'):
        value = json.loads(path.read_text(encoding='utf-8'))
        if value.get('verified') and value.get('project_main_sources'):
            bridges.append((path.stat().st_mtime, path, value))
    _, bridge_path, bridge = max(bridges, key=lambda item: item[0])
    for name, value in bridge['executed_sources'].items():
        assert helper.sha(Path(name)) == value
    for name, value in bridge['project_main_sources'].items():
        assert helper.sha(root / name) == value
    named_probe = json.loads((out / 'named-byte-buddy-probe/result.json').read_text(encoding='utf-8'))
    assert len(named_probe) == 4 and all(row['passed'] for row in named_probe)
    reads = []
    for path in (root / 'var').glob('cluster-rehearsal-dependency-readonly-*/result.json'):
        value = json.loads(path.read_text(encoding='utf-8'))
        if value.get('artifact_sha256') == digest:
            reads.append((path.stat().st_mtime, path, value))
    _, readonly_path, readonly = max(reads, key=lambda item: item[0])
    if readonly['verified']:
        assert readonly['documents'] == 1556 and len(readonly['graph_fingerprints']) == 8
        assert readonly['all_test_jvms_stopped'] and not readonly['resource_abort']
    else:
        assert readonly.get('not_run_reason') and not readonly.get('pid'), 'An actual read-only failure needs investigation'
    assert readonly['database_writes_performed'] is False
    original = {
        'var/lineage.sqlite3': '6631885844685d3d3e7c7a94333ff93f272875355a5296b6b2e017c4f7b90034',
        'var/ha-upgrade-20261026-103005/lineage-bank.jar': '5da8b40da757dba51639ae83a77689218062fed431c8ebe9147c212830b0eada',
    }
    assert all(helper.sha(root / name) == value for name, value in original.items())
    copied = root / 'var/verification-artifacts' / (digest + '.jar')
    if not copied.exists():
        shutil.copyfile(artifact, copied)
    assert helper.sha(copied) == digest
    candidates = [root / name for name in ('pom.xml', 'README.md', '.gitignore')]
    for module in root.glob('val-*'):
        if module.is_dir():
            candidates.append(module / 'pom.xml')
            candidates += [path for path in (module / 'src').rglob('*') if path.is_file()]
    for name in ('tools', 'docs', 'integration'):
        candidates += [path for path in (root / name).rglob('*') if path.is_file() and '__pycache__' not in path.parts]
    candidates = sorted(set(candidates))
    private = json.loads((root / 'var/gaussdb-test/connection.json').read_text(encoding='utf-8'))['password']
    for path in candidates + list(out.glob('*.log')):
        data = path.read_bytes()
        assert all(private.encode(encoding) not in data for encoding in ('utf-8', 'utf-16-le', 'utf-16-be')), path.name
    with zipfile.ZipFile(out / 'accepted-source.zip', 'w', zipfile.ZIP_DEFLATED) as archive:
        for path in candidates:
            relative = path.relative_to(root)
            assert 'var' not in relative.parts and 'target' not in relative.parts
            archive.write(path, relative.as_posix())
        archive.write(out / 'settings-public.xml', 'reproduction/settings-public.xml')
    helper.save(out / 'source-manifest.json', {path.relative_to(root).as_posix(): helper.sha(path) for path in candidates})
    helper.save(out / 'test-summary.json', dict(totals=totals, suites=summaries))
    helper.save(out / 'coverage-summary.json', coverage)
    helper.save(out / 'verification.json', dict(verified=True, scope='dependency versions, unit tests and isolated host template',
        artifact_sha256=digest, source_archive_sha256=helper.sha(out / 'accepted-source.zip'),
        versions={name: value[1] for name, value in expected.items()}, tests=totals,
        existing_java_sources_unchanged=len(java_sources), host_source_and_pom_files_unchanged=len(host_before),
        host_template_result=str(bridge_path), readonly_result=str(readonly_path), readonly_full_content_verified=readonly['verified'],
        original_files=original, private_credentials_excluded=True, commercial_gaussdb_acceptance_performed=False,
        full_pair_write_refresh_performed=False, database_primary_standby_switch_performed=False,
        actual_val_app_modified=False, complete_val_app_build_performed=False, private_ctp_bom_available=False))
    print(json.dumps(dict(verified=True, artifact_sha256=digest, tests=totals,
        readonly_full_content_verified=readonly['verified'], reference_files_unchanged=len(host_before)), ensure_ascii=True))


if __name__ == '__main__':
    main()
