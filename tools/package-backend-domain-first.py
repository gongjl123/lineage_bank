"""Assemble the full backend handoff when only domain is already installed."""
import argparse
import hashlib
import json
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile


ROOT = Path(__file__).resolve().parents[1]


def checksum(data):
    return hashlib.sha256(data).hexdigest()


def assemble(verified, verification):
    files = {}
    entries = []
    input_hashes = dict(line.split('  ', 1)[::-1] for line in verified.read('SHA256SUMS.txt').decode().splitlines())
    names = set(verified.namelist())
    if names != set(input_hashes) | {'SHA256SUMS.txt'} or len(names) != len(verified.namelist()):
        raise ValueError('Input archive inventory mismatch')
    for name, expected in input_hashes.items():
        if checksum(verified.read(name)) != expected:
            raise ValueError(name)
    manifest = json.loads(verified.read('迁移清单.json'))
    tests = json.loads(verified.read('测试迁入清单.json'))
    records = manifest['文件'] + tests
    inventory = {path.relative_to(ROOT).as_posix() for path in ROOT.glob('val-*/src/*/java/**/*.java')
                 if path.name != 'package-info.java'}
    inventory.update(path.relative_to(ROOT).as_posix() for path in
                     (ROOT / 'val-infrastructure/src/main/resources').rglob('*') if path.is_file())
    if inventory != {row['文件'] for row in records}:
        raise ValueError('Regenerate the verified source inventory')
    policies = {'新增': '新增文件', '逐文件更新': '待更新文件', '必须迁入对应模块 src/test 目录': '待核对测试',
                '按差异合并到内网同名测试': '待核对测试', '复用内网，不覆盖': None, '复用内网现有测试': None,
                '仅本地验证，不迁入': None, '本地独立回归，依赖 SQLite 或本地初始化': None}
    for row in records:
        relative = row['文件']
        if row['源码摘要'] != checksum((ROOT / relative).read_bytes()):
            raise ValueError(f'Regenerate the verified package for {relative}')
        action = row.get('处理', row.get('运行方式'))
        directory = policies[action]
        record = dict(row)
        entries.append(record)
        if directory is None:
            continue
        source = f'{directory}/{relative}'
        is_merge = action in {'逐文件更新', '按差异合并到内网同名测试'}
        prefix = '02_其他模块首次迁入'
        if relative.startswith('val-domain/'):
            prefix = '01_domain变更/同名合并' if is_merge else '01_domain变更/新增'
        target = f'{prefix}/{relative}'
        files[target] = verified.read(source)
        if checksum(files[target]) != row['源码摘要']:
            raise ValueError(target)
        record['包内位置'] = target
        if is_merge:
            record['差异'] = f'03_同名文件差异/{relative}.diff'
            files[record['差异']] = verified.read(source + '.diff')
    for name in names:
        if '/src/test/resources/' in name:
            relative = name.split('/', 1)[1]
            data = verified.read(name)
            if data != (ROOT / relative).read_bytes():
                raise ValueError(name)
            target = f'02_其他模块首次迁入/{relative}'
            files[target] = data
            entries.append({'文件': relative, '处理': '迁入测试夹具', '源码摘要': checksum(data), '包内位置': target})
        if name.startswith('需要合并配置/'):
            files['04_配置与依赖/' + name.split('/', 1)[1]] = verified.read(name)
    first = {'血缘首次建表V14查询V5.sql': '首次接入/01_完整建表.sql',
             '血缘系统初始化V14查询V5.sql': '首次接入/02_系统初始化.sql',
             '湖表映射初始化FSIS.sql': '首次接入/03_湖表映射初始化.sql',
             '实时元数据查询索引.sql': '按需索引/实时元数据查询索引.sql'}
    for filename, destination in first.items():
        sql = (ROOT / 'deploy' / filename).read_bytes()
        if sql != verified.read('数据库升级/' + filename):
            raise ValueError(filename)
        files['05_数据库/' + destination] = sql
    files['05_数据库/按需索引/lineage-reference-indexes.sql'] = (ROOT / 'integration/val-app/sql/lineage-reference-indexes.sql').read_bytes()
    files['05_数据库/统计维护.sql'] = (ROOT / 'integration/val-app/sql/lineage-statistics.sql').read_bytes()
    files['00_从这里开始.md'] = (ROOT / 'docs/后端全量迁入说明.md').read_bytes()
    files['06_核对/本地验证结果.json'] = verification.read_bytes()
    files['06_核对/迁入清单.json'] = json.dumps({
        '基线': Path(manifest['参考工程']).name, '已迁入模块': ['val-domain'], '文件': entries,
        '数据库交付': '目标 schema 首次接入全部血缘表。05_数据库/首次接入中的三份脚本按编号执行。',
        '排除说明': ['包级说明 package-info.java 仅含文档。', 'val-start 的本地启动、配置及静态页面由宿主和独立前端交付替代。',
                 '测试环境专用类及其依赖见逐文件运行方式。', '已有库升级、回退与离线重建工具适用于历史部署。']
    }, ensure_ascii=False, indent=2).encode('utf8')
    files['SHA256SUMS.txt'] = ''.join(f'{checksum(data)}  {name}\n' for name, data in sorted(files.items())).encode('utf8')
    return files


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('verified_zip', type=Path)
    parser.add_argument('verification', type=Path)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    with ZipFile(args.verified_zip) as verified:
        files = assemble(verified, args.verification)
    output = args.output.resolve()
    archive = output.with_suffix('.zip')
    if archive.exists() or output.exists():
        raise FileExistsError(output)
    output.mkdir(parents=True)
    with ZipFile(archive, 'x', ZIP_DEFLATED) as bundle:
        for name, data in sorted(files.items()):
            path = output / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)
            bundle.write(path, name)
    with ZipFile(archive) as bundle:
        if len(bundle.namelist()) != len(files) or set(bundle.namelist()) != set(files) or bundle.testzip():
            raise ValueError('Output archive inventory mismatch')
        for name, data in files.items():
            if bundle.read(name) != data or (output / name).read_bytes() != data:
                raise ValueError(name)
    print(f'{archive}\n{len(files)} files\nSHA-256 {checksum(archive.read_bytes())}')


if __name__ == '__main__':
    main()
