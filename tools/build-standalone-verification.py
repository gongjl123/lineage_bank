"""Export an IDEA-ready standalone project using the intranet Maven coordinates."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
NS = {'m': 'http://maven.apache.org/POM/4.0.0'}
URI = NS['m']
ET.register_namespace('', URI)
ET.register_namespace('xsi', 'http://www.w3.org/2001/XMLSchema-instance')


def element(tag, text=None):
    node = ET.Element('{'+URI+'}'+tag)
    node.text = text
    return node


def dependency(group, artifact, version=None, scope=None, kind=None):
    node = element('dependency')
    for tag, value in [('groupId', group), ('artifactId', artifact), ('version', version), ('type', kind), ('scope', scope)]:
        if value is not None:node.append(element(tag, value))
    return node


def write_xml(tree, path):
    ET.indent(tree, space='    ')
    tree.write(path, encoding='utf-8', xml_declaration=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    assert not any(out.iterdir()), 'Use an empty output directory'
    host = ROOT.parent/'val-app/val-app'
    work = Path(tempfile.mkdtemp(prefix='standalone-export-', dir=ROOT/'var')).resolve()
    try:
        exported = work/'export'
        result = subprocess.run([sys.executable, '-X', 'utf8', str(ROOT/'tools/export-lineage-sources.py'), '--out', str(exported)],
                                cwd=ROOT, capture_output=True, text=True, encoding='utf-8')
        assert result.returncode == 0, result.stderr
        manifest = json.loads((exported/'迁移清单.json').read_text(encoding='utf-8'))
        for row in manifest['文件']:
            if row['处理'] == '仅本地验证，不迁入':continue
            base = host if row['处理'] == '复用内网，不覆盖' else exported/('新增文件' if row['处理']=='新增' else '待更新文件')
            target = out/row['文件']
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(base/row['文件'], target)
        for source in (exported/'待核对测试').rglob('*'):
            if source.is_file() and not source.name.endswith('.diff'):
                target = out/source.relative_to(exported/'待核对测试')
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(source, target)
        test_manifest = json.loads((exported/'测试迁入清单.json').read_text(encoding='utf-8'))
        for row in test_manifest:
            if row['运行方式'] == '复用内网现有测试':
                target = out/row['文件'];target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(host/row['文件'], target)
    finally:
        assert work.is_relative_to(ROOT/'var') and work.name.startswith('standalone-export-')
        shutil.rmtree(work)
    for source in (ROOT/'integration/standalone').rglob('*'):
        if source.is_file():
            target = out/source.relative_to(ROOT/'integration/standalone')
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(source, target)
    shutil.copy2(ROOT/'docs/GaussDB空字符串兼容整改说明.md', out/'GaussDB空字符串兼容整改说明.md')
    shutil.copy2(ROOT/'docs/查询记录增量写入优化说明.md', out/'查询记录增量写入优化说明.md')

    root_pom = ET.parse(ROOT/'pom.xml')
    root_pom.find('m:artifactId', NS).text = 'lineage-bank-standalone'
    root_pom.find('m:version', NS).text = '1.0.0-standalone-SNAPSHOT'
    properties = root_pom.find('m:properties', NS)
    for key in ['sqlite-jdbc.version', 'poi.version']:
        node = properties.find('m:'+key, NS)
        if node is not None:properties.remove(node)
    properties.append(element('ctp7.dependencies.version', '7.00.1000050.0-SNAPSHOT'))
    managed = root_pom.find('m:dependencyManagement/m:dependencies', NS)
    for node in list(managed):
        artifact = node.findtext('m:artifactId', namespaces=NS)
        if artifact in {'sqlite-jdbc', 'poi-ooxml', 'spring-boot-dependencies'}:managed.remove(node)
    managed.insert(0, dependency('com.icbc.ctp', 'ctp7-dependencies', '${ctp7.dependencies.version}', 'import', 'pom'))
    managed.append(dependency('org.postgresql.Driver', 'GaussDBV5', '505.2.1.SPC0600_26.2.2'))
    # Match the reference host test engine: JUnit 4, without the optional Jupiter bridge.
    for node in managed:
        if node.findtext('m:artifactId', namespaces=NS) == 'spring-boot-starter-test':
            exclusions = node.find('m:exclusions', NS)
            item = element('exclusion');item.extend([element('groupId','org.junit.jupiter'), element('artifactId','junit-jupiter')])
            exclusions.append(item)
    write_xml(root_pom, out/'pom.xml')
    modules = ['val-api','val-app','val-common','val-domain','val-infrastructure','val-web']
    for module in modules:
        tree = ET.parse(ROOT/module/'pom.xml')
        tree.find('m:parent/m:artifactId',NS).text='lineage-bank-standalone'
        tree.find('m:parent/m:version',NS).text='1.0.0-standalone-SNAPSHOT'
        deps = tree.find('m:dependencies',NS)
        for node in list(deps):
            artifact = node.findtext('m:artifactId',namespaces=NS)
            if artifact in {'sqlite-jdbc','mybatis','mybatis-spring','junit-vintage-engine'}:deps.remove(node)
        if module == 'val-infrastructure':
            deps.append(dependency('org.mybatis.spring.boot','mybatis-spring-boot-starter'))
        write_xml(tree, out/module/'pom.xml')
    start_pom = element('project')
    start_pom.append(element('modelVersion','4.0.0'))
    parent = element('parent')
    parent.extend([element('groupId','com.icbc.val'),element('artifactId','lineage-bank-standalone'),element('version','1.0.0-standalone-SNAPSHOT')])
    start_pom.append(parent);start_pom.append(element('artifactId','val-start'))
    deps=element('dependencies')
    for dep in [('com.icbc.val','val-web'),('com.icbc.val','val-infrastructure'),
                ('com.zaxxer','HikariCP'),('org.springframework.boot','spring-boot-starter')]:
        deps.append(dependency(*dep))
    deps.append(dependency('org.postgresql.Driver','GaussDBV5',scope='runtime'))
    deps.append(dependency('org.springframework.boot','spring-boot-starter-test',scope='test'))
    start_pom.append(deps)
    build=element('build');build.append(element('finalName','lineage-standalone'))
    plugins=element('plugins');plugin=element('plugin')
    plugin.extend([element('groupId','org.springframework.boot'),element('artifactId','spring-boot-maven-plugin')])
    conf=element('configuration');conf.append(element('mainClass','com.icbc.val.start.standalone.LineageStandaloneApplication'));plugin.append(conf)
    executions=element('executions');execution=element('execution');goals=element('goals');goals.append(element('goal','repackage'))
    execution.append(goals);executions.append(execution);plugin.append(executions);plugins.append(plugin);build.append(plugins);start_pom.append(build)
    write_xml(ET.ElementTree(start_pom), out/'val-start/pom.xml')

    sql=out/'数据库';sql.mkdir()
    for source, target in {
        '血缘首次建表V14查询V5.sql': '01_完整建表.sql',
        '血缘系统初始化V14查询V5.sql': '02_系统初始化.sql',
        '湖表映射初始化FSIS.sql': '03_湖表映射初始化.sql',
        '血缘空值兼容V13升级V14.sql': '已有库升级/血缘空值兼容V13升级V14.sql',
        '查询投影V4升级V5.sql': '已有库升级/查询投影V4升级V5.sql',
        '查询投影V5回退V4.sql': '已有库升级/查询投影V5回退V4.sql',
        '血缘表及字段中文注释.sql': '已有库升级/血缘表及字段中文注释.sql',
    }.items():
        (sql/target).parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(ROOT/'deploy'/source, sql/target)
    for source,target in [('lineage-statistics.sql','统计维护.sql'),('lineage-acceptance.sql','验收查询.sql')]:
        shutil.copy2(ROOT/'integration/val-app/sql'/source,sql/target)
    (out/'.gitignore').write_bytes(b'**/target/\n.idea/workspace.xml\nconfig/application-intranet.yml\n*.log\n')
    assert not (out/'frontend').exists() and not (out/'val-start/src/main/resources/static').exists()
    assert not list(out.rglob('*sqlite*'))
    assert not any('new DruidDataSource(' in p.read_text(encoding='utf-8') for p in out.glob('val-*/src/main/java/**/*.java'))
    for pom in out.glob('**/pom.xml'):
        assert 'sqlite-jdbc' not in pom.read_text(encoding='utf-8')
    print(json.dumps(dict(passed=True,directory=str(out),businessSourceFiles=sum(1 for _ in out.glob('val-*/src/main/java/**/*.java')),
                         testClasses=sum(1 for _ in out.glob('val-*/src/test/java/**/*Test.java')),intranetCoordinates=True),ensure_ascii=True))


if __name__ == '__main__':main()
