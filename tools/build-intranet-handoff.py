"""Build one self-contained directory for manually merging lineage into the existing val-app."""
import argparse
import csv
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
FRONTEND_SOURCE = ROOT / 'var/前端三组件交付-20261111/血缘前端三组件源码迁移包/血缘前端三组件源码迁移包'


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def copy_tree(source, target):
    if source.exists():
        shutil.copytree(source, target, dirs_exist_ok=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--reference-root', type=Path, default=ROOT.parent / 'val-app/val-app')
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--mapping-patch', type=Path, required=True, help='Reviewed catalog patch containing lake mappings only')
    parser.add_argument('--verification', type=Path, required=True, help='Current local validation summary')
    parser.add_argument('--frontend-source', type=Path, default=FRONTEND_SOURCE,
                        help='Frontend source directory to retain in this delivery')
    parser.add_argument('--skip-word-guides', action='store_true', help='Ship Markdown guides while Word review is deferred')
    parser.add_argument('--include-preview-assets', action='store_true', help='Optionally include standalone preview assets; intranet integration uses source code')
    args = parser.parse_args()
    assert args.verification.is_file() and args.mapping_patch.is_file(), 'Provide current verification and mapping files'
    out, reference = args.out.resolve(), args.reference_root.resolve()
    frontend_source = args.frontend_source.resolve()
    assert frontend_source.is_dir(), 'Missing frontend source directory'
    assert not out.is_relative_to(reference), 'The reference project is read-only'
    out.mkdir(parents=True, exist_ok=True)
    assert not any(out.iterdir()), 'Choose an empty delivery directory to avoid mixing releases'
    patch = json.loads(args.mapping_patch.read_text(encoding='utf-8-sig'))
    assert set(patch) <= {'format_version', 'mappings', 'note'} and patch['format_version'] == 1
    assert isinstance(patch['mappings'], list) and patch['mappings']

    work = Path(tempfile.mkdtemp(prefix='handoff-export-', dir=ROOT / 'var')).resolve()
    assert work.parent == (ROOT / 'var').resolve()
    try:
        legacy = work / 'backend'
        result = subprocess.run([sys.executable, '-X', 'utf8', str(ROOT / 'tools/export-lineage-sources.py'),
                                 '--reference-root', str(reference), '--out', str(legacy)],
                                cwd=ROOT, capture_output=True, text=True, encoding='utf-8')
        assert result.returncode == 0, result.stderr
        manifest = json.loads((legacy / '迁移清单.json').read_text(encoding='utf-8'))
        backend = out / '01_后端源码'
        copy_tree(legacy / '新增文件', backend / '新增文件')
        copy_tree(legacy / '待更新文件', backend / '同名合并')
        (backend / '同名合并').mkdir(parents=True, exist_ok=True)
        (backend / '同名合并/说明.txt').write_text('该目录仅在参考内网工程有同路径差异文件时提供源码和diff。目标内网实际存在同名文件时仍须先比较，不能直接覆盖。\n', encoding='utf-8')
        copy_tree(legacy / '需要合并配置', out / '02_配置与依赖')
        tests = legacy / '待核对测试'
        for source in tests.rglob('*'):
            if not source.is_file():
                continue
            relative = source.relative_to(tests)
            original = relative.with_suffix('') if relative.suffix == '.diff' else relative
            destination = backend / ('同名合并' if (reference / original).is_file() else '新增文件') / relative
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(source, destination)
        (out / '06_测试与核对').mkdir(parents=True, exist_ok=True)
        for name in ('测试迁入清单.json', '测试依赖核对.json'):
            source = legacy / name if name == '测试迁入清单.json' else legacy / '需要合并配置' / name
            if source.exists():
                shutil.copy2(source, out / '06_测试与核对' / name)
        (out / '06_测试与核对/后端逐文件清单.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding='utf-8')
        reuse = ['# 复用内网文件清单', '', '以下同路径文件已与参考工程核对为相同实现；公共分页类型允许仅有说明注释或空白差异，交付目录不再提供副本。逐文件摘要及处理理由见后端逐文件清单。', '', '| 内网相对路径 | 处理 |', '|---|---|']
        for row in manifest['文件']:
            if row['处理'] == '复用内网，不覆盖': reuse.append('| `' + row['文件'] + '` | 保留内网原文件 |')
        (out / '06_测试与核对/复用内网文件清单.md').write_text('\n'.join(reuse) + '\n', encoding='utf-8')
        retired = {}
        for path in legacy.glob('*源码变更.json'):
            for row in json.loads(path.read_text(encoding='utf-8')):
                if '移除' in row['处理']: retired[row['文件']] = row
        for area, name in [('dto', 'LineageCatalogReleaseDTO'), ('dto', 'LineageCatalogReleaseSummaryDTO'), ('param', 'LineageCatalogRollbackParam')]:
            for tree, suffix in [('main', ''), ('test', 'Test')]:
                relative = f'val-api/src/{tree}/java/com/icbc/val/api/lineage/{area}/{name}{suffix}.java'
                retired[relative] = dict(文件=relative, 处理='已迁过旧血缘包才需移除', 原因='历史查看和回退功能已移除')
        direct_retired = [
            'val-web/src/main/java/com/icbc/val/web/filter/LineageInlineJsonRequestFilter.java',
            'val-web/src/test/java/com/icbc/val/web/filter/LineageInlineJsonRequestFilterTest.java',
            'val-app/src/test/java/com/icbc/val/app/api/impl/lineage/InlineImportIdempotencyIntegrationTest.java',
        ]
        for name in ['LineageImportParam', 'LineageImportDocumentParam']:
            for tree, suffix in [('main', ''), ('test', 'Test')]:
                direct_retired.append(f'val-api/src/{tree}/java/com/icbc/val/api/lineage/param/{name}{suffix}.java')
        for relative in direct_retired:
            retired[relative] = dict(文件=relative, 处理='已迁过旧血缘包才需移除', 原因='JSON正文直传入口及专用逻辑已移除，保留文件上传与后台任务')
        relative = 'val-web/src/main/java/com/icbc/val/web/utils/LineageApiPath.java'
        retired[relative] = dict(文件=relative, 处理='已迁过旧血缘包才需移除', 原因='接口路径固定，读取请求识别由 LineageSnapshotReadInterceptor 承担')
        for tree, suffix in [('main', ''), ('test', 'Test')]:
            relative = f'val-web/src/{tree}/java/com/icbc/val/web/filter/LineageSnapshotReadFilter{suffix}.java'
            retired[relative] = dict(文件=relative, 处理='已迁过旧血缘包才需移除', 原因='改为登录校验之后执行的 LineageSnapshotReadInterceptor，避免重复注册')
        (out / '06_测试与核对/旧版血缘移除候选.json').write_text(json.dumps(list(retired.values()), ensure_ascii=False, indent=2), encoding='utf-8')
    finally:
        assert work.parent == (ROOT / 'var').resolve() and work.name.startswith('handoff-export-')
        shutil.rmtree(work)

    database = out / '03_数据库'
    first = database / '首次接入'; first.mkdir(parents=True)
    shutil.copy2(ROOT / 'docs/GaussDB空字符串兼容整改说明.md', out / 'GaussDB空字符串兼容整改说明.md')
    shutil.copy2(ROOT / 'docs/查询记录增量写入优化说明.md', out / '查询记录增量写入优化说明.md')
    first_sql = {'血缘首次建表V14查询V5.sql': '01_完整建表.sql',
                 '血缘系统初始化V14查询V5.sql': '02_系统初始化.sql',
                 '湖表映射初始化FSIS.sql': '03_湖表映射初始化.sql'}
    for source_name, target_name in first_sql.items():
        shutil.copy2(ROOT / 'deploy' / source_name, first / target_name)
    lake_sql = (ROOT / 'deploy/湖表映射初始化FSIS.sql').read_text(encoding='utf-8')
    assert '-- source-patch-sha256: ' + digest(args.mapping_patch) in lake_sql, 'Regenerate the lake INSERT SQL when changing the reviewed patch'
    upgrades = database / '已有库升级'; upgrades.mkdir()
    for path in sorted((ROOT / 'integration/val-app/sql').glob('lineage-schema-*.sql')):
        if 'sqlite' not in path.name: shutil.copy2(path, upgrades / path.name)
    for path in sorted((ROOT / 'deploy').glob('*.sql')):
        if path.name not in first_sql and not path.name.startswith(('血缘首次建表', '血缘系统初始化')): shutil.copy2(path, upgrades / path.name)
    shutil.copy2(ROOT / 'integration/val-app/sql/lineage-reference-indexes.sql', upgrades / 'lineage-reference-indexes.sql')
    shutil.copy2(ROOT / 'integration/val-app/sql/lineage-acceptance.sql', database / '验收查询.sql')
    shutil.copy2(ROOT / 'integration/val-app/sql/lineage-statistics.sql', database / '统计维护.sql')

    frontend = out / '04_前端/源码/血缘前端三组件源码迁移包'; frontend.mkdir(parents=True)
    for name in ('src', 'examples'):
        assert (frontend_source / name).is_dir(), 'Missing component source'
        copy_tree(frontend_source / name, frontend / name)
    for name in ('README.md', 'dependencies.json'):
        shutil.copy2(frontend_source / name, frontend / name)
    if args.include_preview_assets:
        copy_tree(ROOT / 'frontend/dist', out / '04_前端/本地预览产物/lineage')
    shutil.copy2(ROOT / 'docs/内网集成页面与接口文档.md', out / '04_前端/内网集成页面与接口文档.md')
    shutil.copy2(ROOT / 'docs/内网血缘接口对接说明.md', out / '04_前端/内网血缘接口对接说明.md')
    guide_word = ROOT / 'docs/内网集成页面与接口文档.docx'
    if guide_word.is_file() and not args.skip_word_guides:
        shutil.copy2(guide_word, out / '04_前端/内网集成页面与接口文档.docx')
    revised_word = ROOT / 'docs/内网集成页面与接口文档_修订版.docx'
    if revised_word.is_file() and not args.skip_word_guides:
        shutil.copy2(revised_word, out / '04_前端/内网集成页面与接口文档_修订版.docx')
    (out / '版本说明.json').write_text(json.dumps(dict(
        schemaVersion=14, queryFormatVersion=5, lineageTables=26,
        frontendSource=str(frontend_source),
        note='目录名称中的V13是保留的历史名称，实际版本以本文件、源码及SQL为准；前端来自 frontendSource 指定目录。'
    ), ensure_ascii=False, indent=2), encoding='utf-8')

    initialization = out / '05_初始化与业务配置'
    (initialization / 'tools').mkdir(parents=True)
    for name in ('PrepareQueryProjection.java', 'prepare-query-projection.py'):
        shutil.copy2(ROOT / 'tools' / name, initialization / 'tools' / name)
    (initialization / '连接配置.example.json').write_text(json.dumps(dict(
        jdbc_url='jdbc:postgresql://数据库地址:端口/数据库名?currentSchema=fsisval&batchMode=off&reWriteBatchedInserts=true',
        schema='fsisval', username='填写内网账号', password='填写内网密码', table_prefix='lineage_'), ensure_ascii=False, indent=2), encoding='utf-8')
    shutil.copy2(args.mapping_patch, initialization / '湖表映射补丁.json')
    shutil.copy2(ROOT / 'integration/val-app/lineage-requests.http', initialization / '接口调用示例.http')
    guide = (ROOT / 'docs/内网手工迁移指南.md').read_text(encoding='utf-8').replace('1320', str(len(patch['mappings'])))
    guide = guide.replace('](内网集成页面与接口文档.md)', '](04_前端/内网集成页面与接口文档.md)')
    guide = guide.replace('](后端目录迁移说明.md)', '](01_后端源码/后端目录迁移说明.md)')
    (out / '00_迁移指南.md').write_text(guide, encoding='utf-8')
    backend_guide = (ROOT / 'docs/后端目录迁移说明.md').read_text(encoding='utf-8')
    backend_guide = backend_guide.replace('](内网手工迁移指南.md)', '](../00_迁移指南.md)')
    backend_guide = backend_guide.replace('](血缘功能开发规范.md)', '](../06_测试与核对/血缘功能开发规范.md)')
    (out / '01_后端源码/后端目录迁移说明.md').write_text(backend_guide, encoding='utf-8')
    shutil.copy2(ROOT / 'docs/内网迁移对齐复核.md', out / '06_测试与核对/对齐复核.md')
    shutil.copy2(ROOT / 'docs/无文件服务环境导入改造实施记录.md', out / '06_测试与核对/无文件服务环境实施记录.md')
    shutil.copy2(args.verification, out / '06_测试与核对/本地验证结果.json')

    quality_dir = out / '06_测试与核对'
    standards = (ROOT / 'docs/血缘功能开发规范.md').read_text(encoding='utf-8')
    standards = standards.replace('../tools/CheckBackendQuality.java', '本地规则检查/CheckBackendQuality.java')
    standards = standards.replace('[本地开发与验证](本地开发与验证.md)', '仓库的本地开发与验证文档')
    (quality_dir / '血缘功能开发规范.md').write_text(standards, encoding='utf-8')
    remediation_report = (ROOT / 'docs/后端流水线门禁整改实施结果.md').read_text(encoding='utf-8')
    remediation_report = remediation_report.replace('../tools/CheckBackendQuality.java', '本地规则检查/CheckBackendQuality.java')
    remediation_report = remediation_report.replace('../var/pipeline-remediation-20261118/', '整改证据/')
    for name in ('verify-final.log', 'contract-check.log'):
        remediation_report = remediation_report.replace('整改证据/' + name, '整改证据/' + name + '.txt')
    (quality_dir / '后端流水线门禁整改实施结果.md').write_text(remediation_report, encoding='utf-8')
    quality_tool = quality_dir / '本地规则检查'
    quality_tool.mkdir(parents=True)
    shutil.copy2(ROOT / 'tools/CheckBackendQuality.java', quality_tool / 'CheckBackendQuality.java')
    evidence_dir = quality_dir / '整改证据'
    evidence_dir.mkdir()
    evidence_files = [
        'final-validation.json', 'verify-final.log', 'contract-check.log',
        'probe-compile-summary.json', 'unit-gate-all11-recheck.json',
        'unit-gate-pages23-recheck.log', 'domain-only-verify.log',
        'package-verify.log',
    ]
    for name in evidence_files:
        source = ROOT / 'var/pipeline-remediation-20261118' / name
        if source.is_file():
            target_name = name + '.txt' if name.endswith('.log') else name
            shutil.copy2(source, evidence_dir / target_name)
    for name in ('quality-before', 'quality-after'):
        source_dir_name = 'package-quality' if name == 'quality-after' else name
        source_dir = ROOT / 'var/pipeline-remediation-20261118' / source_dir_name
        target_dir = evidence_dir / name
        for filename in ('findings.tsv', 'inventory.txt', 'parse-diagnostics.txt'):
            source = source_dir / filename
            if source.is_file():
                target_dir.mkdir(parents=True, exist_ok=True)
                shutil.copy2(source, target_dir / filename)

    destinations = []
    for path in sorted(out.rglob('*')):
        if not path.is_file(): continue
        relative = path.relative_to(out).as_posix()
        if relative.startswith('01_后端源码/新增文件/'):
            target, action = relative.removeprefix('01_后端源码/新增文件/'), '按原路径新增；目标已有时先比较'
        elif relative.startswith('01_后端源码/同名合并/'):
            target, action = relative.removeprefix('01_后端源码/同名合并/'), '按diff手动合并，不整目录覆盖'
        elif relative.startswith('04_前端/本地预览产物/'):
            target, action = '本地独立预览环境', '仅用于对照；内网按源码集成，不复制到Java静态目录'
        elif relative.startswith('02_配置与依赖/'):
            target, action = '内网对应模块POM', '只合并缺少的依赖及测试发现、覆盖率配置'
        elif relative.startswith('03_数据库/'):
            target, action = '目标GaussDB的现有schema', '按指南选择首次或升级分支，手动执行'
        elif relative.startswith('04_前端/源码/血缘前端三组件源码迁移包/src/'):
            target, action = '内网现有前端工程的血缘功能模块', '合并Vue组件、assets、API及运行逻辑，复用宿主路由、菜单和构建流程'
        elif relative.startswith('04_前端/源码/'):
            target, action = '内网前端接入示例和依赖说明', '示例按需接入宿主路由，依赖按需合并'
        else:
            target, action = '迁移工作目录', '按指南使用，不复制到宿主公共目录'
        destinations.append([relative, target, action])
    with (out / '06_测试与核对/文件去向.csv').open('w', encoding='utf-8-sig', newline='') as stream:
        writer = csv.writer(stream); writer.writerow(['交付包路径', '内网目标或用途', '处理方式']); writer.writerows(destinations)
    assert not list(out.rglob('node_modules')) and not list(out.rglob('.env.local'))
    assert not list(out.glob('01_后端源码/**/start/local/*.java'))
    assert not list(out.glob('01_后端源码/**/lineage/local/*.java'))
    for path in out.rglob('*.java'):
        if '01_后端源码' in path.parts:
            assert path.name not in {'Application.java', 'GlobalExceptionHandler.java', 'PrimmaryDataSourceConfig.java'}
    hashes = {p.relative_to(out).as_posix(): digest(p) for p in sorted(out.rglob('*')) if p.is_file()}
    (out / '06_测试与核对/文件SHA256.json').write_text(json.dumps(hashes, ensure_ascii=False, indent=2), encoding='utf-8')
    archive = out.with_suffix('.zip')
    with zipfile.ZipFile(archive, 'w', zipfile.ZIP_DEFLATED) as bundle:
        for path in sorted(out.rglob('*')):
            if path.is_file(): bundle.write(path, path.relative_to(out.parent).as_posix())
    print(json.dumps(dict(passed=True, directory=str(out), archive=str(archive), sha256=digest(archive),
                         files=len(hashes) + 1, backendCounts=manifest['统计'], mappingRows=len(patch['mappings'])), ensure_ascii=False))


if __name__ == '__main__':
    main()
