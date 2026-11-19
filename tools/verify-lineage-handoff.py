"""Verify exported lineage sources, package hashes, and ZIP contents."""
import argparse
import csv
from datetime import datetime
import hashlib
import importlib.util
import json
from pathlib import Path
import zipfile


ROOT = Path(__file__).resolve().parents[1]


def digest(data):
    return hashlib.sha256(data).hexdigest()


def read_json(path):
    return json.loads(path.read_text(encoding='utf-8-sig'))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--package', type=Path, required=True)
    args = parser.parse_args()
    package = args.package.resolve()
    backend = package / '01_后端源码'
    checks = package / '06_测试与核对'
    source_manifest = read_json(checks / '后端逐文件清单.json')
    test_manifest = read_json(checks / '测试迁入清单.json')
    verification = read_json(checks / '本地验证结果.json')
    source_hashes = verification['source_hashes']
    for relative, expected_hash in source_hashes.items():
        assert digest((ROOT / relative).read_bytes()) == expected_hash, f'Verified source changed: {relative}'

    source_count = 0
    expected_java = set()
    for row in source_manifest['文件']:
        action = row['处理']
        if action not in ('新增', '逐文件更新'):
            continue
        relative = Path(row['文件'])
        source = ROOT / relative
        category = '新增文件' if action == '新增' else '同名合并'
        packaged = backend / category / relative
        assert source.is_file() and packaged.is_file(), f'Missing source or package file: {relative}'
        source_hash = digest(source.read_bytes())
        assert source_hash == row['源码摘要'], f'Source changed after export: {relative}'
        assert digest(packaged.read_bytes()) == source_hash, f'Package differs from source: {relative}'
        source_count += 1
        if relative.suffix == '.java':
            expected_java.add(packaged.relative_to(backend).as_posix())

    test_count = 0
    for row in test_manifest:
        action = row['运行方式']
        if action.startswith('本地独立回归') or action == '复用内网现有测试':
            continue
        relative = Path(row['文件'])
        source = ROOT / relative
        candidates = [backend / category / relative for category in ('新增文件', '同名合并')]
        packaged_candidates = [path for path in candidates if path.is_file()]
        assert source.is_file() and len(packaged_candidates) == 1, f'Missing or duplicate test source: {relative}'
        packaged = packaged_candidates[0]
        source_hash = digest(source.read_bytes())
        assert source_hash == row['源码摘要'], f'Test changed after export: {relative}'
        assert digest(packaged.read_bytes()) == source_hash, f'Packaged test differs from source: {relative}'
        expected_java.add(packaged.relative_to(backend).as_posix())
        test_count += 1

    actual_java = {path.relative_to(backend).as_posix() for path in backend.rglob('*.java')}
    assert actual_java == expected_java, 'Packaged Java files do not match source and test manifests'
    exporter_spec = importlib.util.spec_from_file_location('lineage_exporter', ROOT / 'tools/export-lineage-sources.py')
    exporter = importlib.util.module_from_spec(exporter_spec)
    exporter_spec.loader.exec_module(exporter)
    for relative in exporter.TEST_RESOURCES:
        candidates = [backend / category / relative for category in ('新增文件', '同名合并')]
        matches = [path for path in candidates if path.is_file()]
        assert len(matches) == 1, f'Missing or duplicate resource: {relative}'
        assert digest(matches[0].read_bytes()) == source_hashes[relative], f'Resource differs: {relative}'
    for relative in verification['new_java_files']:
        assert any((backend / category / relative).is_file() for category in ('新增文件', '同名合并')), f'Missing new type: {relative}'
    assert verification.get('maven_build_success') is True, 'Full Maven verification did not pass'
    totals = verification.get('test_totals', {})
    assert totals['tests'] > 0 and all(totals[key] == 0 for key in ('failures', 'errors', 'skipped')), 'Unexpected full test result'

    quality = checks / '整改证据'
    findings_path = quality / 'quality-after' / 'findings.tsv'
    diagnostics_path = quality / 'quality-after' / 'parse-diagnostics.txt'
    findings = findings_path.read_text(encoding='utf-8-sig').splitlines()[1:]
    remaining_rules = [line.split('\t', 1)[0] for line in findings if line.strip()]
    diagnostics = diagnostics_path.read_text(encoding='utf-8-sig').strip()
    assert not diagnostics, 'Local quality checker has parse diagnostics'
    assert all(rule.endswith('_exemption') for rule in remaining_rules), 'Unexpected local quality findings'

    report = {
        'status': 'passed',
        'date': datetime.now().astimezone().isoformat(timespec='seconds'),
        'package': package.name,
        'source_files_hash_matched': source_count,
        'test_files_hash_matched': test_count,
        'test_resource_files_hash_matched': len(exporter.TEST_RESOURCES),
        'new_java_files_verified': verification['new_java_files'],
        'excluded_production_files': [row for row in source_manifest['文件'] if row['处理'] not in ('新增', '逐文件更新')],
        'excluded_test_files': [row for row in test_manifest if row['运行方式'].startswith('本地独立回归') or row['运行方式'] == '复用内网现有测试'],
        'java_file_set_matches_manifests': True,
        'full_backend_verify': {
            'result': 'BUILD SUCCESS',
            'tests': totals['tests'],
            'failures': totals['failures'],
            'errors': totals['errors'],
            'skipped': totals['skipped'],
            'finished_at': verification['finished_at'],
        },
        'local_quality': {
            'parse_diagnostics': 0,
            'remaining_exemption_candidates': len(remaining_rules),
            'formal_intranet_rescan': 'pending',
        },
        'hash_manifest': '文件SHA256.json; includes every package file except the manifest itself',
        'zip_contents_verified': True,
    }
    (checks / '本轮整改同步核对.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
    version_path = package / '版本说明.json'
    version = read_json(version_path)
    version['backendVerificationFinishedAt'] = verification['finished_at']
    version['backendRemediation'] = '2026-11-18 六类流水线规则整改，含 12 个生产参数类型和 2 个新增测试类'
    version['intranetGate'] = '待正式复扫'
    version_path.write_text(json.dumps(version, ensure_ascii=False, indent=2), encoding='utf-8')
    destinations_path = checks / '文件去向.csv'
    with destinations_path.open(encoding='utf-8-sig', newline='') as stream:
        destinations = list(csv.reader(stream))
    report_relative = '06_测试与核对/本轮整改同步核对.json'
    if not any(row[0] == report_relative for row in destinations):
        destinations.append([report_relative, '迁移工作目录', '本轮源码、清单及 ZIP 同步核对记录'])
    with destinations_path.open('w', encoding='utf-8-sig', newline='') as stream:
        csv.writer(stream).writerows(destinations)

    hashes = {
        path.relative_to(package).as_posix(): digest(path.read_bytes())
        for path in sorted(package.rglob('*'))
        if path.is_file() and path.name != '文件SHA256.json'
    }
    (checks / '文件SHA256.json').write_text(json.dumps(hashes, ensure_ascii=False, indent=2), encoding='utf-8')

    archive = package.with_suffix('.zip')
    with zipfile.ZipFile(archive, 'w', zipfile.ZIP_DEFLATED) as bundle:
        for path in sorted(package.rglob('*')):
            if path.is_file():
                bundle.write(path, path.relative_to(package.parent).as_posix())

    expected_entries = {
        path.relative_to(package.parent).as_posix(): digest(path.read_bytes())
        for path in package.rglob('*')
        if path.is_file()
    }
    with zipfile.ZipFile(archive) as bundle:
        actual_entries = set(bundle.namelist())
        assert actual_entries == set(expected_entries), 'ZIP file inventory differs from package directory'
        for name, expected_hash in expected_entries.items():
            assert digest(bundle.read(name)) == expected_hash, f'ZIP content differs from package: {name}'

    archive_hash = digest(archive.read_bytes())
    archive.with_suffix(archive.suffix + '.sha256').write_text(
        f'{archive_hash}  {archive.name}\n', encoding='utf-8'
    )
    report['archive'] = archive.name
    report['archive_sha256'] = archive_hash
    print(json.dumps({key: value for key, value in report.items() if key not in ('excluded_production_files', 'excluded_test_files', 'new_java_files_verified')}, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
