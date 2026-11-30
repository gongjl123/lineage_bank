"""Export only incremental source files, with per-file add/update/reuse decisions."""
import argparse
from collections import Counter
import difflib
import hashlib
import json
import re
from pathlib import Path
import shutil
import xml.etree.ElementTree as ET
import zipfile

ROOT=Path(__file__).resolve().parents[1]
NS={'m':'http://maven.apache.org/POM/4.0.0'}
TEST_RESOURCES = (
    'val-api/src/test/resources/intranet-response-contracts.json',
    'val-app/src/test/resources/intranet-response-contracts.json',
    'val-app/src/test/resources/typed-response-contracts.json',
    'val-app/src/test/resources/business-scope.json',
)

def digest(path):return hashlib.sha256(path.read_bytes()).hexdigest()

def host_path(reference, relative):
    relative = Path(relative)
    module = relative.parts[0]
    if module.startswith('val-') and (reference / module / module / 'pom.xml').is_file():
        return reference / module / relative
    return reference / relative

def same_text(source, existing):
    return source.read_bytes().replace(b'\r\n', b'\n') == existing.read_bytes().replace(b'\r\n', b'\n')

def same_shared_java(source, existing):
    # 公共分页类型只有说明文字不同，不要求业务迁移修改宿主公共类。
    if source.name == 'AuditRequestAttributes.java':
        for name, suffix in [('OPERATOR_ID', 'operatorId'), ('OPERATOR_NAME', 'operatorName')]:
            declaration = rf'public\s+static\s+final\s+String\s+{name}\s*=\s*AuditRequestAttributes\.class\.getName\(\)\s*\+\s*"\.{suffix}"\s*;'
            if not re.search(declaration, existing.read_text(encoding='utf-8-sig')):
                raise ValueError(f'请核对宿主审计属性 {name} 与登录拦截器的约定')
        return True
    if source.name not in {'PlainPage.java', 'PageQueryParam.java'}:return False
    without_javadoc=lambda p: re.sub(r'/\*\*.*?\*/', '', p.read_text(encoding='utf-8-sig'), flags=re.S).split()
    return without_javadoc(source)==without_javadoc(existing)

def dependencies(pom):
    if not pom.is_file():return []
    document=ET.parse(pom)
    entries=document.findall('m:dependencies/m:dependency',NS)
    return [{name:entry.findtext('m:'+name,default='',namespaces=NS)
             for name in ('groupId','artifactId','version','scope')} for entry in entries]

def validate_module_graph(reference):
    """Validate the graph after merging increments, not the local aggregate classpath."""
    modules={p.name for root in (ROOT,reference) for p in root.glob('val-*') if host_path(root, Path(p.name)/'pom.xml').is_file()}
    graph={name:set() for name in modules}
    for root in (reference,ROOT):
        for module in modules:
            pom = host_path(root, Path(module) / 'pom.xml')
            for dep in dependencies(pom):
                if dep['scope'] not in ('test','runtime') and dep['artifactId'] in modules:
                    graph[pom.parent.name].add(dep['artifactId'])
    visiting=[];finished=set()
    def visit(name):
        if name in visiting:raise ValueError('Merged Maven dependency cycle: '+' -> '.join(visiting+[name]))
        if name in finished:return
        visiting.append(name)
        for dependency in sorted(graph[name]):visit(dependency)
        visiting.pop();finished.add(name)
    for name in sorted(graph):visit(name)
    if 'val-common' in graph.get('val-domain',set()):
        raise ValueError('val-domain must not depend on val-common in the host')
    return {name:sorted(deps) for name,deps in sorted(graph.items())}

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--reference-root',type=Path,default=ROOT.parent/'val-app'/'val-app')
    parser.add_argument('--out',type=Path,default=ROOT/'var/state-merge-20261102/内网增量迁入包')
    parser.add_argument('--check-only',action='store_true')
    parser.add_argument('--verification',type=Path,help='Include the validation summary for this source version')
    args=parser.parse_args();out=args.out.resolve();out.mkdir(parents=True,exist_ok=True)
    reference=args.reference_root.resolve()
    assert not out.is_relative_to(reference), 'Never export into the reference project'
    graph=validate_module_graph(reference)
    if args.check_only:
        print(json.dumps(dict(status='passed',merged_module_graph=graph,scope='dependency graph; not a full host build'),ensure_ascii=False))
        return
    entries=[];written=set()
    for source in sorted(ROOT.glob('val-*/src/main/java/**/*.java'))+sorted((ROOT/'val-infrastructure/src/main/resources').rglob('*')):
        if not source.is_file() or source.name == 'package-info.java':continue
        relative=source.relative_to(ROOT);rel=relative.as_posix();existing=host_path(reference,relative)
        item=dict(文件=rel,源码摘要=digest(source))
        if '/start/local/' in rel or '/infrastructure/lineage/local/' in rel:
            item.update(处理='仅本地验证，不迁入',原因='本地启动、建表或文件种子工具，内网复用现有启动类、数据源及已初始化数据库')
        elif existing.exists():
            item['内网原文件摘要']=digest(existing)
            if same_text(source,existing) or same_shared_java(source,existing):
                item.update(处理='复用内网，不覆盖',原因='复用同内容文件或已核对契约的宿主公共类')
            else:
                item.update(处理='逐文件更新',原因='内网同路径已有文件，必须按差异合并')
                dest=out/'待更新文件'/relative;dest.parent.mkdir(parents=True,exist_ok=True);shutil.copyfile(source,dest);written.add(dest)
                diff=''.join(difflib.unified_diff(existing.read_text(encoding='utf-8-sig').splitlines(True),
                     source.read_text(encoding='utf-8-sig').splitlines(True),fromfile='内网/'+rel,tofile='本次/'+rel))
                diffpath=dest.with_suffix(dest.suffix+'.diff');diffpath.write_text(diff,encoding='utf-8');written.add(diffpath)
        else:
            item.update(处理='新增',原因='参考内网工程中不存在该路径')
            dest=out/'新增文件'/relative;dest.parent.mkdir(parents=True,exist_ok=True);shutil.copyfile(source,dest);written.add(dest)
        entries.append(item)
    (out/'需要合并配置').mkdir(parents=True,exist_ok=True)
    # Existing POMs are not shipped. List exact direct dependency differences instead.
    dependency_entries=[]
    root_pom=ET.parse(ROOT/'pom.xml')
    properties={element.tag.split('}')[-1]:element.text for element in root_pom.find('m:properties',NS)}
    managed={}
    for element in root_pom.findall('m:dependencyManagement/m:dependencies/m:dependency',NS):
        group=element.findtext('m:groupId',namespaces=NS);artifact=element.findtext('m:artifactId',namespaces=NS)
        version=element.findtext('m:version',default='',namespaces=NS)
        if version.startswith('${') and version.endswith('}'):
            version=properties.get(version[2:-1],version)
        managed[(group,artifact)]=version
    for pom in sorted(ROOT.glob('val-*/pom.xml')):
        if pom.parent.name=='val-start':continue
        current=dependencies(pom);host=dependencies(host_path(reference,pom.relative_to(ROOT)))
        existing={(d['groupId'],d['artifactId']) for d in host}
        needed=[d for d in current if d['scope'] != 'test']
        fragments=[]
        for dep in needed:
            version=dep['version'] or managed.get((dep['groupId'],dep['artifactId']),'由现有 BOM 管理')
            dependency_entries.append(dict(模块=pom.parent.name,**dep,
                本轮验证版本=version,
                处理='已有直接依赖，复用内网版本' if (dep['groupId'],dep['artifactId']) in existing else '核对现有传递依赖后，按需补充直接依赖'))
            if (dep['groupId'],dep['artifactId']) not in existing:
                if dep['groupId']=='com.icbc.val':version='${project.version}'
                version_tag='' if version=='由现有 BOM 管理' else '<version>'+version+'</version>'
                scope_tag='<scope>'+dep['scope']+'</scope>' if dep['scope'] else ''
                fragments.append('  <dependency><groupId>'+dep['groupId']+'</groupId><artifactId>'+dep['artifactId']+'</artifactId>'+version_tag+scope_tag+'</dependency>')
        if fragments:
            fragment=out/'需要合并配置'/(pom.parent.name+'-dependencies.xml')
            fragment.write_text('<!-- 只将缺失项合并到现有 dependencies；已有依赖和 BOM 以内网为准。 -->\n<dependencies>\n'+'\n'.join(fragments)+'\n</dependencies>\n',encoding='utf-8')
            written.add(fragment)
    depfile=out/'需要合并配置/模块依赖核对.json'
    depfile.write_text(json.dumps(dependency_entries,ensure_ascii=False,indent=2),encoding='utf-8');written.add(depfile)
    graphfile=out/'需要合并配置/合并后模块依赖图.json'
    graphfile.write_text(json.dumps(graph,ensure_ascii=False,indent=2),encoding='utf-8');written.add(graphfile)
    # A previous lineage increment may already have been merged. Never delete unrelated host files.
    retired_history=ROOT/'integration/val-app/retired-lineage-files.json'
    target=out/'历次血缘源码变更.json'
    shutil.copyfile(retired_history,target);written.add(target)
    for doc in ['内网血缘接口对接说明.md','MIGRATION_AND_DEPLOYMENT.md','内网手工迁移指南.md',
                '后端目录迁移说明.md','查询记录增量写入优化说明.md','GaussDB空字符串兼容整改说明.md','内网迁移对齐复核.md','血缘功能开发规范.md']:
        target=out/'对接说明'/doc;target.parent.mkdir(parents=True,exist_ok=True)
        shutil.copyfile(ROOT/'docs'/doc,target);written.add(target)
    for name in ['PrepareQueryProjection.java','prepare-query-projection.py']:
        target=out/'离线维护工具/tools'/name;target.parent.mkdir(parents=True,exist_ok=True)
        shutil.copyfile(ROOT/'tools'/name,target);written.add(target)
    test_config=out/'需要合并配置/测试发现与覆盖率.xml'
    test_config.write_text('''<!-- 合并到宿主现有插件配置；保留旧测试规则，同时执行 ClassNameTest。 -->
<plugins>
  <plugin>
    <groupId>org.apache.maven.plugins</groupId><artifactId>maven-surefire-plugin</artifactId>
    <configuration><includes><include>**/test*.java</include><include>**/*Test.java</include></includes></configuration>
  </plugin>
  <plugin>
    <groupId>org.jacoco</groupId><artifactId>jacoco-maven-plugin</artifactId>
    <executions>
    <execution><id>report</id><phase>verify</phase><goals><goal>report</goal></goals></execution>
    <execution><id>coverage-check</id><phase>verify</phase><goals><goal>check</goal></goals>
      <configuration><rules><rule><element>BUNDLE</element><limits>
        <limit><counter>METHOD</counter><value>COVEREDRATIO</value><minimum>1.00</minimum></limit>
        <limit><counter>LINE</counter><value>COVEREDRATIO</value><minimum>0.70</minimum></limit>
      </limits></rule></rules></configuration>
    </execution></executions>
  </plugin>
</plugins>
''',encoding='utf-8');written.add(test_config)
    for source in sorted((ROOT/'integration/val-app/sql').glob('lineage-schema-*.sql')):
        if 'sqlite' in source.name:continue
        target=out/'数据库升级'/source.name;target.parent.mkdir(parents=True,exist_ok=True)
        shutil.copyfile(source,target);written.add(target)
    for source in sorted((ROOT/'deploy').glob('*.sql')):
        target=out/'数据库升级'/source.name
        shutil.copyfile(source,target);written.add(target)
    retired=ROOT/'integration/val-app/retired-workspace-files.json'
    if retired.is_file():
        target=out/'本轮上传暂存源码变更.json'
        shutil.copyfile(retired,target);written.add(target)
    tests=[]
    # Include shared test fixtures as well as *Test classes. A test depending on a
    # local-only fixture also stays local; otherwise the exported tests cannot compile.
    test_sources={p:p.read_text(encoding='utf-8-sig') for p in sorted(ROOT.glob('val-*/src/test/java/**/*.java'))}
    local_tests={p for p,code in test_sources.items() if any(marker in code for marker in
                 ('org.sqlite','LineageLocalStorage','LineageLocalMyBatis','start.local','"deploy"'))}
    while True:
        local_names={p.stem for p in local_tests}
        dependents={p for p,code in test_sources.items() if set(re.findall(r'\b\w+\b',code)) & local_names}
        if dependents <= local_tests:break
        local_tests.update(dependents)
    for source,code in test_sources.items():
        local=source in local_tests
        relative=source.relative_to(ROOT)
        existing=host_path(reference,relative)
        action='本地独立回归，依赖 SQLite 或本地初始化' if local else (
            '复用内网现有测试' if existing.is_file() and same_text(source,existing) else
            '按差异合并到内网同名测试' if existing.is_file() else '必须迁入对应模块 src/test 目录')
        tests.append(dict(文件=relative.as_posix(),运行方式=action,
                          命名='IntegrationTest' if source.stem.endswith('IntegrationTest') else 'ClassNameTest' if source.stem.endswith('Test') else '共享测试夹具',源码摘要=digest(source)))
        if action=='复用内网现有测试':continue
        if not local:
            target=out/'待核对测试'/relative;target.parent.mkdir(parents=True,exist_ok=True)
            shutil.copyfile(source,target);written.add(target)
            if existing.is_file():
                diff=''.join(difflib.unified_diff(existing.read_text(encoding='utf-8-sig').splitlines(True),
                     code.splitlines(True),fromfile='内网/'+relative.as_posix(),tofile='本次/'+relative.as_posix()))
                diffpath=target.with_suffix('.java.diff');diffpath.write_text(diff,encoding='utf-8');written.add(diffpath)
    # Only samples used by the exported tests belong in the migration package.
    for relative in TEST_RESOURCES:
        target=out/'待核对测试'/relative;target.parent.mkdir(parents=True,exist_ok=True)
        shutil.copyfile(ROOT/relative,target);written.add(target)
    testfile=out/'测试迁入清单.json'
    testfile.write_text(json.dumps(tests,ensure_ascii=False,indent=2),encoding='utf-8');written.add(testfile)
    test_dependencies=[]
    for pom in [ROOT/'pom.xml']+sorted(ROOT.glob('val-*/pom.xml')):
        if pom.parent.name=='val-start':continue
        host={(d['groupId'],d['artifactId']) for d in dependencies(host_path(reference,pom.relative_to(ROOT)))}
        for dep in dependencies(pom):
            if dep['scope']!='test' or dep['artifactId']=='sqlite-jdbc':continue
            test_dependencies.append(dict(模块='父POM（由各模块继承）' if pom.parent==ROOT else pom.parent.name,**dep,
                处理='复用内网已声明依赖' if (dep['groupId'],dep['artifactId']) in host else '核对宿主已继承依赖后补充缺失 test 依赖；版本以内网 BOM 为准'))
    testdepfile=out/'需要合并配置/测试依赖核对.json'
    testdepfile.write_text(json.dumps(test_dependencies,ensure_ascii=False,indent=2),encoding='utf-8');written.add(testdepfile)
    manifest=dict(参考工程=str(reference),说明='按相对路径增量合入；公共类复用；不覆盖内网 Application、公共异常、POM 或整个配置文件。',
                  统计=dict(Counter(item['处理'] for item in entries)),文件=entries,
                  已有配置合并=['接口路径固定为 /lineage-service，无需新增 lineage.web 配置', '按模块依赖核对补充缺失依赖，复用内网 BOM',
                             '将新接口和页面资源纳入现有登录鉴权与权限配置，沿用真实登录身份', '复用现有 OperationAuditAspect、操作者提供器和审计记录服务'])
    manifestfile=out/'迁移清单.json';manifestfile.write_text(json.dumps(manifest,ensure_ascii=False,indent=2),encoding='utf-8');written.add(manifestfile)
    instruction=out/'迁移说明.txt'
    instruction.write_text('当前后端增量迁入说明\n\n基础结构 V14、查询格式 V5，26 张血缘表（含 4 张导入历史表）、150 个字段。首次安装用当前 V14/V5 的完整建表、系统初始化及湖表映射 SQL；已有库按版本升级，不能重复执行首次初始化。基础 V13 先升 V14，查询 V4 再升 V5并补中文注释。详情见“对接说明/内网手工迁移指南.md”。\n\n新增文件按模块相同路径迁入；同名差异文件按 diff 合并；公共类和启动入口复用宿主。合并缺少的 POM 依赖及测试发现/覆盖率配置，保留对应测试和夹具。不要整体覆盖宿主工程。\n\n接口前缀固定 /lineage-service；复用宿主 primaryDataSource、sqlSessionTemplate、事务和鉴权。血缘 MVC 拦截器位于登录拦截器之后。JSON 通过上传会话和后台任务导入；GaussDB 保存暂存文件，运行不依赖 SQLite、共享文件盘或 OAAS。\n\n默认按需查询，发布时临时计算并原子维护 V5 查询数据；公共记录共享、稳定 ID 和差异写入逻辑保留全部现有查询功能。已有 V4 数据由升级 SQL 补齐排序表，下次发布转换稳定 ID。完整启动和回退条件见对应文档，不手改版本号。\n\n历次移除清单由仓库 integration/val-app 中的固定清单生成，仅供已迁过旧血缘包的环境核对；不删除宿主原有业务文件。源码未变化的公共类复用内网，逐文件摘要在迁移清单中。\n\n本导出只含后端增量；完整包的前端来自 var/前端三组件交付-20261111 的当前维护源。测试报告仅代表注明的运行环境，商业 GaussDB、宿主构建、网关和容量由目标环境验收。\n',encoding='utf-8');written.add(instruction)
    with instruction.open('a', encoding='utf-8') as guide:
        guide.write('\n2026-11-28 导入管理接入\n已有 V14/V5 库在备份并停止导入后，按同一事务设置实际 schema 的 search_path，再执行“数据库升级/lineage-import-history-gauss.sql”。该脚本建立或迁入四张导入历史表。应用及湖表实时查询所需索引见“数据库升级/实时元数据查询索引.sql”。\n批次和下载接口沿用 CommonInterceptor 登录校验和 AuditRequestAttributes 的账号、姓名属性，将 /lineage-service/import-history 及子路径接入现有权限。原有同名类按 diff 合并，保留宿主扩展。\n参考工程的 Surefire 若仅包含 **/test*.java，请保留原规则并加入 **/*Test.java，再从 Surefire XML 核对 domain 用例实际执行数。依赖本地启动、SQLite 或独立数据库夹具的测试见测试迁入清单。\n')
    if args.verification:
        target = out / '本地验证结果.json'
        shutil.copyfile(args.verification, target)
        written.add(target)
    checksums = out / 'SHA256SUMS.txt'
    checksums.write_text(''.join(f'{digest(path)}  {path.relative_to(out).as_posix()}\n' for path in sorted(written)), encoding='utf-8')
    written.add(checksums)
    unexpected=[p for p in out.rglob('*') if p.is_file() and p not in written]
    assert not unexpected, f'Unexpected files in export directory: {unexpected}'
    archive=out.parent/'内网血缘增量迁入包.zip'
    with zipfile.ZipFile(archive,'w',zipfile.ZIP_DEFLATED) as bundle:
        for path in sorted(written):bundle.write(path,path.relative_to(out).as_posix())
    print(json.dumps(dict(status='passed',counts=manifest['统计'],archive=str(archive),sha256=digest(archive)),ensure_ascii=True))

if __name__=='__main__':main()
