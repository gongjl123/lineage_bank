"""Archive and verify the engineering alignment without contacting openGauss or starting applications.

Requires the before manifests, completed Maven build, bridge and frontend reports.
Historical performance/capacity results are deliberately not promoted to the new artifact.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import socket
import xml.etree.ElementTree as ET
import zipfile


def sha(path):
    digest = hashlib.sha256()
    with Path(path).open('rb') as stream:
        for chunk in iter(lambda: stream.read(2 ** 20), b''):
            digest.update(chunk)
    return digest.hexdigest()


def save(path, value):
    path.write_text(json.dumps(value, ensure_ascii=True, indent=2), encoding='utf-8')


def text(path):
    data = path.read_bytes()
    return data.decode('utf-16' if data.startswith((b'\xff\xfe', b'\xfe\xff')) else 'utf-8', errors='replace')


def manifest(base):
    result = {}
    for current, directories, names in os.walk(base):
        directories[:] = [d for d in directories if d not in {'var', 'target', '.git', 'node_modules', '.venv'}]
        for name in names:
            path = Path(current) / name
            relative = path.relative_to(base)
            if name == 'pom.xml' or ('src' in relative.parts and path.suffix in {'.java', '.yml', '.xml', '.properties'}):
                result[relative.as_posix()] = sha(path)
    return dict(sorted(result.items()))


def main():
    root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--evidence', type=Path, default=root / 'var/engineering-alignment-20261027')
    args = parser.parse_args()
    out = args.evidence.resolve()
    assert out.parent == root / 'var' and out.name.startswith('engineering-alignment-')
    assert 'BUILD SUCCESS' in text(out / 'build-final-170.log')
    assert 'BUILD SUCCESS' in text(out / 'dependencies.log')
    before = json.loads((out / 'lineage-before.json').read_text(encoding='utf-8'))
    after = manifest(root)
    host = root.parent / 'val-app' / 'val-app'
    host_before = json.loads((out / 'val-app-before.json').read_text(encoding='utf-8'))
    assert manifest(host) == host_before, 'Reference sources or POM changed'
    assert all(name in after for name in before), 'An existing source/POM was removed'
    changed = [name for name in before if before[name] != after[name]]
    graph_sources = [name for name in before if '/domain/graph/' in name and '/src/main/' in name]
    assert graph_sources and all(before[name] == after[name] for name in graph_sources), 'Graph algorithms changed'
    suites = []
    for path in sorted(root.glob('val-*/target/surefire-reports/TEST-*.xml')):
        report = ET.parse(path).getroot()
        suites.append(dict(file=str(path.relative_to(root)), **{key: int(report.get(key, 0))
            for key in ('tests', 'failures', 'errors', 'skipped')}))
    totals = {key: sum(suite[key] for suite in suites) for key in ('tests', 'failures', 'errors', 'skipped')}
    assert totals['tests'] >= 170 and totals['failures'] == totals['errors'] == totals['skipped'] == 0, totals
    coverage = {}
    for path in sorted(root.glob('val-*/target/site/jacoco/jacoco.xml')):
        report = ET.parse(path).getroot()
        counters = {c.get('type'): dict(missed=int(c.get('missed')), covered=int(c.get('covered')))
            for c in report.findall('./counter')}
        assert counters['METHOD']['missed'] == 0
        lines = counters['LINE']
        assert lines['covered'] / max(1, lines['covered'] + lines['missed']) >= .7
        coverage[path.parts[-5]] = counters
    assert coverage
    embedding_tree = (root / 'val-web/target/engineering-dependencies.txt').read_text(encoding='utf-8')
    start_tree = (root / 'val-start/target/engineering-dependencies.txt').read_text(encoding='utf-8')
    assert 'org.postgresql:postgresql:' not in embedding_tree
    assert 'org.postgresql:postgresql:' in start_tree
    with zipfile.ZipFile(root / 'val-start/target/val-start-1.0.0-SNAPSHOT.jar') as archive:
        libraries = [name for name in archive.namelist() if name.startswith('BOOT-INF/lib/')]
        assert any('/postgresql-' in name for name in libraries)
        assert sum('/logback-classic-' in name for name in libraries) == 1
        assert not any('/log4j-slf4j2-impl-' in name for name in libraries)
    bridges = []
    for path in (root / 'var').glob('val-bridge-*/result.json'):
        value = json.loads(path.read_text(encoding='utf-8'))
        if value.get('verified') and 'real host PlainResult type and idempotence' in value.get('checks', []):
            bridges.append((path.stat().st_mtime, path, value))
    assert bridges
    _, bridge_path, bridge = max(bridges, key=lambda item: item[0])
    assert len(bridge['host_common_sources']) == 6
    assert bridge.get('executed_sources')
    for name, expected in bridge['executed_sources'].items():
        assert sha(Path(name)) == expected, 'Bridge evidence is stale'
    assert bridge.get('project_main_sources')
    for name, expected in bridge['project_main_sources'].items():
        assert sha(root / name) == expected, 'Bridge runtime sources changed'
    for relative, expected in bridge['host_common_sources'].items():
        assert sha(host / 'val-common/src/main/java' / relative) == expected
    frontend = {name: text(out / name).strip() for name in ('frontend-consistency.log', 'frontend-import.log')}
    assert all(value.startswith('PASS:') for value in frontend.values())
    protected = {
        'var/lineage.sqlite3': '6631885844685d3d3e7c7a94333ff93f272875355a5296b6b2e017c4f7b90034',
        'var/ha-upgrade-20261026-103005/lineage-bank.jar': '5da8b40da757dba51639ae83a77689218062fed431c8ebe9147c212830b0eada',
    }
    for name, expected in protected.items():
        assert sha(root / name) == expected, 'Original data/package changed'
    ports = {}
    for port in (8770, 8769):
        with socket.socket() as check:
            check.settimeout(.5)
            ports[str(port)] = 'listening' if check.connect_ex(('127.0.0.1', port)) == 0 else 'closed'
    artifact = root / 'val-start/target/val-start-1.0.0-SNAPSHOT.jar'
    digest = sha(artifact)
    archived = root / 'var/verification-artifacts' / (digest + '.jar')
    if not archived.exists():
        shutil.copyfile(artifact, archived)
    assert sha(archived) == digest
    candidates = [root / 'pom.xml', root / 'README.md', root / '.gitignore']
    for module in root.glob('val-*'):
        if module.is_dir():
            candidates.append(module / 'pom.xml')
            candidates += [p for p in (module / 'src').rglob('*') if p.is_file()]
    for directory in ('docs', 'integration', 'tools'):
        candidates += [p for p in (root / directory).rglob('*') if p.is_file() and '__pycache__' not in p.parts]
    candidates = sorted(set(candidates))
    private = json.loads((root / 'var/gaussdb-test/connection.json').read_text(encoding='utf-8'))
    secret = private.get('password', '')
    assert secret
    needles = [secret.encode(), secret.encode('utf-16-le'), secret.encode('utf-16-be')]
    for path in candidates + [p for p in out.glob('*.log')]:
        data = path.read_bytes()
        assert not any(needle in data for needle in needles), 'Credential found in ' + path.name
    archive_path = out / 'accepted-source.zip'
    with zipfile.ZipFile(archive_path, 'w', zipfile.ZIP_DEFLATED) as archive:
        for path in candidates:
            relative = path.relative_to(root)
            assert 'var' not in relative.parts and 'target' not in relative.parts
            archive.write(path, relative.as_posix())
    with zipfile.ZipFile(out / 'before-source.zip') as archive:
        assert not any(needle in archive.read(name) for name in archive.namelist() for needle in needles)
    save(out / 'source-manifest.json', {p.relative_to(root).as_posix(): sha(p) for p in candidates})
    save(out / 'test-summary.json', dict(totals=totals, suites=suites))
    save(out / 'coverage-summary.json', coverage)
    save(out / 'source-changes.json', dict(changed=changed, added=[name for name in after if name not in before]))
    save(out / 'verification.json', dict(verified=True, scope='engineering alignment, unit regression and isolated host template',
        artifact_sha256=digest, artifact_archive=str(archived), source_archive_sha256=sha(archive_path),
        tests=totals, reference_source_and_pom_files_unchanged=len(host_before),
        graph_algorithm_sources_unchanged=len(graph_sources), coverage_checks_passed=True,
        standalone_driver_present=True, embedding_postgresql_driver_absent=True, standalone_single_logging_binding=True,
        host_template_result=str(bridge_path), frontend_checks=frontend, credential_scan_passed=True,
        original_files=protected, original_service_port_observation=ports,
        original_services_started_or_stopped_by_workflow=False, opengauss_access_performed=False,
        isolated_unit_and_template_databases=True, full_pair_write_refresh_performed=False,
        full_pair_write_refresh_status='deferred at user request', database_primary_standby_switch_performed=False,
        actual_val_app_migration_performed=False, deployment_performed=False))
    print(json.dumps(dict(verified=True, tests=totals, artifact_sha256=digest,
        reference_files_unchanged=len(host_before), evidence=str(out)), ensure_ascii=True))


if __name__ == '__main__':
    main()
