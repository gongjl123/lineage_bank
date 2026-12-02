"""Verify and archive the intranet validator selection and existing host-driver references."""
import importlib.util
import json
from pathlib import Path
import shutil
import xml.etree.ElementTree as ET
import zipfile


def main():
    root = Path(__file__).resolve().parent.parent
    out = root / 'var/intranet-dependency-selection-20261027'
    spec = importlib.util.spec_from_file_location('evidence', root / 'tools/check-engineering-alignment.py')
    helper = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(helper)
    for name in ('build-final.log', 'dependencies.log'):
        assert 'BUILD SUCCESS' in helper.text(out / name), name
    before = json.loads((out / 'lineage-before.json').read_text(encoding='utf-8'))
    changed = [name for name, digest in before.items() if helper.sha(root / name) != digest]
    assert set(changed) == {'pom.xml', 'val-start/pom.xml', 'integration/val-app/pom-profile.xml',
        'val-infrastructure/src/main/java/com/icbc/val/infrastructure/lineage/validator/LineageSchemaValidator.java'}, changed
    host = root.parent / 'val-app/val-app'
    host_before = json.loads((out / 'val-app-before.json').read_text(encoding='utf-8'))
    assert helper.manifest(host) == host_before, 'Reference host source/POM changed'
    ns = {'m': 'http://maven.apache.org/POM/4.0.0'}
    host_parent = ET.parse(host / 'pom.xml')
    managed = [node for node in host_parent.findall('./m:dependencyManagement/m:dependencies/m:dependency', ns)
        if node.findtext('m:artifactId', '', ns) == 'GaussDBV5']
    assert len(managed) == 1
    coordinate = {key: managed[0].findtext('m:' + key, '', ns) for key in ('groupId', 'artifactId', 'version')}
    assert coordinate == dict(groupId='org.postgresql.Driver', artifactId='GaussDBV5',
        version='505.2.1.SPC0600_26.2.2')
    host_module = ET.parse(host / 'val-app/pom.xml')
    references = [node for node in host_module.findall('./m:dependencies/m:dependency', ns)
        if node.findtext('m:artifactId', '', ns) == 'GaussDBV5']
    assert len(references) == 1 and references[0].findtext('m:groupId', '', ns) == coordinate['groupId']
    assert references[0].find('m:version', ns) is None
    parent = ET.parse(root / 'pom.xml')
    assert parent.findtext('./m:properties/m:json-schema-validator.version', '', ns) == '2.0.0'
    artifact = root / 'val-start/target/val-start-1.0.0-SNAPSHOT.jar'
    digest = helper.sha(artifact)
    trees = {}
    for name in ('val-start', 'val-web'):
        path = root / name / 'target/intranet-selected-dependencies.txt'
        tree = path.read_text(encoding='utf-8')
        for expected in ('com.networknt:json-schema-validator:jar:2.0.0:',
                'com.fasterxml.jackson.core:jackson-databind:jar:2.21.5:',
                'com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:jar:2.21.5:',
                'com.ethlo.time:itu:jar:1.14.0:'):
            assert expected in tree, (name, expected)
        assert 'tools.jackson' not in tree
        assert ('org.postgresql:postgresql:jar:' in tree) == (name == 'val-start')
        target = out / (name + '-dependencies.txt')
        shutil.copyfile(path, target)
        trees[name] = helper.sha(target)
    with zipfile.ZipFile(artifact) as archive:
        libraries = [Path(name).name for name in archive.namelist() if name.startswith('BOOT-INF/lib/')]
        assert 'json-schema-validator-2.0.0.jar' in libraries
        assert 'json-schema-validator-1.0.76.jar' not in libraries
        assert 'jackson-databind-2.21.5.jar' in libraries
    suites = []
    for path in root.glob('val-*/target/surefire-reports/TEST-*.xml'):
        report = ET.parse(path).getroot()
        suites.append(dict(file=path.relative_to(root).as_posix(), **{key: int(report.get(key, 0))
            for key in ('tests', 'failures', 'errors', 'skipped')}))
    totals = {key: sum(row[key] for row in suites) for key in ('tests', 'failures', 'errors', 'skipped')}
    assert totals == dict(tests=174, failures=0, errors=0, skipped=0), totals
    coverage = {}
    for path in root.glob('val-*/target/site/jacoco/jacoco.xml'):
        counters = {node.get('type'): (int(node.get('missed')), int(node.get('covered')))
            for node in ET.parse(path).getroot().findall('./counter')}
        assert counters['METHOD'][0] == 0 and counters['LINE'][1] / sum(counters['LINE']) >= .7
        coverage[path.relative_to(root).parts[0]] = counters
    corpus_path = out / 'schema-compatibility-final/result.json'
    corpus = json.loads(corpus_path.read_text(encoding='utf-8'))
    assert corpus['verified'] and corpus['documents'] == 1556 and corpus['all_test_jvms_stopped']
    assert corpus['identical_validation_normalization_and_semantic_issues']
    assert corpus['summaries'][1]['artifact_sha256'] == digest
    bridges = []
    for path in (root / 'var').glob('val-bridge-*/result.json'):
        value = json.loads(path.read_text(encoding='utf-8'))
        if value.get('verified') and value.get('project_main_sources'):
            bridges.append((path.stat().st_mtime, path, value))
    _, bridge_path, bridge = max(bridges, key=lambda row: row[0])
    assert all(helper.sha(root / name) == value for name, value in bridge['project_main_sources'].items())
    assert all(helper.sha(Path(name)) == value for name, value in bridge['executed_sources'].items())
    original = root / 'var/ha-upgrade-20261026-103005/lineage-bank.jar'
    assert helper.sha(original) == '5da8b40da757dba51639ae83a77689218062fed431c8ebe9147c212830b0eada'
    copied = root / 'var/verification-artifacts' / (digest + '.jar')
    if not copied.exists():
        shutil.copyfile(artifact, copied)
    assert helper.sha(copied) == digest
    sources = [root / name for name in ('pom.xml', 'README.md', '.gitignore')]
    for module in root.glob('val-*'):
        if module.is_dir():
            sources.append(module / 'pom.xml')
            sources += [p for p in (module / 'src').rglob('*') if p.is_file()]
    for directory in ('tools', 'docs', 'integration'):
        sources += [p for p in (root / directory).rglob('*') if p.is_file() and '__pycache__' not in p.parts]
    sources = sorted(set(sources))
    password = json.loads((root / 'var/gaussdb-test/connection.json').read_text(encoding='utf-8'))['password']
    logs = [p for p in out.rglob('*.log') if p.is_file()]
    for path in sources + logs:
        data = path.read_bytes()
        assert all(password.encode(encoding) not in data for encoding in ('utf-8', 'utf-16-le', 'utf-16-be'))
    with zipfile.ZipFile(out / 'accepted-source.zip', 'w', zipfile.ZIP_DEFLATED) as archive:
        for path in sources:
            relative = path.relative_to(root)
            assert 'var' not in relative.parts and 'target' not in relative.parts
            archive.write(path, relative.as_posix())
        archive.write(root / 'var/dependency-alignment-20261027/settings-public.xml', 'reproduction/settings-public.xml')
    helper.save(out / 'source-manifest.json', {p.relative_to(root).as_posix(): helper.sha(p) for p in sources})
    helper.save(out / 'test-summary.json', dict(totals=totals, suites=suites))
    helper.save(out / 'coverage-summary.json', coverage)
    result = dict(verified=True, artifact_sha256=digest, tests=totals, changed_existing_sources=changed,
        host_source_and_pom_files_unchanged=len(host_before), existing_host_driver=coordinate,
        validator_version='2.0.0', jackson_major=2, corpus_result=corpus_path.relative_to(root).as_posix(),
        host_template_result=bridge_path.relative_to(root).as_posix(), actual_val_app_modified=False,
        gaussdbv5_driver_runtime_test_performed=False, running_opengauss_validation_performed=False,
        database_primary_standby_switch_performed=False, full_pair_write_refresh_performed=False,
        database_writes_performed=False, dependency_trees=trees, private_credentials_excluded=True,
        source_archive_sha256=helper.sha(out / 'accepted-source.zip'))
    helper.save(out / 'verification.json', result)
    print(json.dumps(dict(verified=True, artifact_sha256=digest, tests=totals, corpus_documents=1556,
        host_files_unchanged=len(host_before)), ensure_ascii=True))


if __name__ == '__main__':
    main()
