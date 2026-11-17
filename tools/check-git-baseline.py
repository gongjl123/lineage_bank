"""Check the confirmed source scope and write a reviewable Git path list; never stage or push."""
import fnmatch
import hashlib
import json
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[1]


def git_files(*args):
    result = subprocess.run(['git', *args, '-z'], cwd=ROOT, check=True, capture_output=True)
    return {p.decode('utf-8') for p in result.stdout.split(b'\0') if p}


def main():
    scope = json.loads((ROOT / 'tools/git-baseline-scope.json').read_text(encoding='utf-8'))
    available = git_files('ls-files', '--cached', '--others', '--exclude-standard')
    selected = set(scope['files'])
    for tree in scope['trees']:
        assert (ROOT / tree).is_dir(), 'Missing source tree: ' + tree
        selected.update(name for name in available if name.startswith(tree + '/') and (ROOT / name).is_file())
    for file in (ROOT / scope['sqlTree']).glob('*.sql'):
        if not file.name.startswith(('血缘首次建表', '血缘系统初始化')) or file.name in scope['currentInstallSql']:
            selected.add(file.relative_to(ROOT).as_posix())
    manifest_file = ROOT / scope['deliveryManifest']
    manifest = json.loads(manifest_file.read_text(encoding='utf-8'))
    package = manifest_file.parent.parent
    for name, expected in manifest.items():
        path = (package / name).resolve()
        assert path.is_relative_to(package.resolve()), 'Invalid manifest path'
        assert path.is_file(), 'Missing package file: ' + name
        assert hashlib.sha256(path.read_bytes()).hexdigest() == expected, 'Package hash mismatch: ' + name
        selected.add(path.relative_to(ROOT).as_posix())
    selected.add(scope['deliveryManifest'])
    selected = {p for p in selected if not any(fnmatch.fnmatch(p, pattern) for pattern in scope['excludedPatterns'])}
    for name in selected:
        assert name in available, 'Selected file is missing or ignored: ' + name
        assert (ROOT / name).is_file(), 'Missing selected file: ' + name
        assert not any(part in {'node_modules', 'target', '.git', 'WPS云盘'} for part in Path(name).parts), name
        assert not name.endswith(('.zip', '.jar', '.class', '.docx', '.db', '.sqlite3')), name
    for module in ('val-api', 'val-app', 'val-common', 'val-domain', 'val-infrastructure', 'val-web', 'val-start'):
        assert module + '/pom.xml' in selected, 'Missing module: ' + module
        assert any(p.startswith(module + '/src/') for p in selected), 'Missing module source: ' + module
    removed = git_files('ls-files', '--deleted') | git_files('diff', '--cached', '--no-renames', '--diff-filter=D', '--name-only')
    deleted = {p for p in removed if p.split('/')[0].startswith(scope['retiredModulePrefix'])}
    output = ROOT / 'var/git-maintenance-20261117'
    output.mkdir(parents=True, exist_ok=True)
    paths = sorted(selected | deleted)
    (output / 'git-paths.txt').write_text('\n'.join(paths) + '\n', encoding='utf-8')
    (output / 'git-paths.nul').write_bytes(b'\0'.join(p.encode('utf-8') for p in paths) + b'\0')
    details = {name: {'bytes': (ROOT / name).stat().st_size,
                      'sha256': hashlib.sha256((ROOT / name).read_bytes()).hexdigest()} for name in sorted(selected)}
    report = dict(status='passed', files=len(selected), deletedOldModuleFiles=len(deleted),
                  bytes=sum(row['bytes'] for row in details.values()), selected=details, deleted=sorted(deleted),
                  note='仅核对文件范围和交付摘要；未执行 git add、commit 或 push。')
    (output / 'git-scope-report.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
    print(json.dumps({k: v for k, v in report.items() if k not in {'selected', 'deleted'}}, ensure_ascii=False))


if __name__ == '__main__':
    main()
