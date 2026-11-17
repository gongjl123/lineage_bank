"""Compile actual host entry/public classes and exercise only the incremental lineage sources.

The reference project is read-only. Uses an owned schema in the explicitly configured test GaussDB.
"""
import argparse
import hashlib
import json
import os
import re
from pathlib import Path
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import urllib.parse
import uuid
import psycopg
from psycopg import sql

ROOT = Path(__file__).resolve().parents[1]

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--reference-root',type=Path,default=ROOT.parent/'val-app'/'val-app')
    parser.add_argument('--build-root',type=Path,default=ROOT)
    parser.add_argument('--java-home',type=Path,default=Path('C:/Program Files/Java/jdk-17'))
    parser.add_argument('--gauss-config',type=Path,default=ROOT/'var/gaussdb-test/connection.json')
    args=parser.parse_args()
    reports=list((args.build_root/'val-web/target/surefire-reports').glob('TEST-com.icbc.val.*.xml'))
    assert reports, 'Build the current source reactor first'
    report=ET.parse(reports[0])
    props={p.attrib['name']:p.attrib.get('value','') for p in report.findall('./properties/property')}
    cp=[p for p in props['surefire.test.class.path'].split(os.pathsep) if p]
    cp=[p for p in cp if 'sqlite' not in p.lower() and '/target/test-classes' not in p.replace('\\','/')
        and '/val-start/target/' not in p.replace('\\','/')]
    start_reports=list((args.build_root/'val-start/target/surefire-reports').glob('TEST-*.xml'))
    assert start_reports, 'Build the current local GaussDB start tests first'
    start_props={p.attrib['name']:p.attrib.get('value','') for p in ET.parse(start_reports[0]).findall('./properties/property')}
    cp.extend(p for p in start_props['surefire.test.class.path'].split(os.pathsep) if 'postgresql-' in Path(p).name and p not in cp)
    classpath=os.pathsep.join(cp)
    run=Path(tempfile.mkdtemp(prefix='val-source-',dir=ROOT/'var'))
    classes=run/'classes';classes.mkdir()
    sources=[args.reference_root/'val-start/src/main/java/com/icbc/val/start/Application.java',
             args.reference_root/'val-web/src/main/java/com/icbc/val/web/exception/GlobalExceptionHandler.java',
             args.reference_root/'val-web/src/main/java/com/icbc/val/web/audit/expression/AuditValueExpressionEvaluator.java']
    # Compile the reference public contract instead of relying on the local source copies.
    for local in args.build_root.glob('val-*/src/main/java/**/*.java'):
        relative=local.relative_to(args.build_root)
        reference=args.reference_root/relative
        if reference.is_file():
            # Compile the actual host classes below; documentation-only differences do not change their contract.
            host_code = re.sub(r'/\*\*.*?\*/', '', reference.read_text(encoding='utf-8'), flags=re.S)
            local_code = re.sub(r'/\*\*.*?\*/', '', local.read_text(encoding='utf-8'), flags=re.S)
            assert host_code == local_code, f'Existing host class differs beyond Javadoc: {relative}'
            sources.append(reference)
    sources.append(ROOT/'tools/ValSourceIntegrationProbe.java')
    env={k:v for k,v in os.environ.items() if not k.startswith('LINEAGE_')}
    with (run/'compile.log').open('wb') as log:
        subprocess.run([str(args.java_home/'bin/javac.exe'),'--release','17','-encoding','UTF-8','-parameters',
                        '-cp',classpath,'-d',str(classes),*[str(p) for p in sources]],
                       stdout=log,stderr=subprocess.STDOUT,env=env,check=True)
    config=json.loads(args.gauss_config.read_text(encoding='utf-8-sig'))
    endpoint=urllib.parse.urlsplit(config['jdbc_url'][5:])
    schema='lineage_host_'+uuid.uuid4().hex
    query=dict(urllib.parse.parse_qsl(endpoint.query));query['currentSchema']=schema
    private=dict(config,schema=schema,jdbc_url='jdbc:'+urllib.parse.urlunsplit(endpoint._replace(query=urllib.parse.urlencode(query))))
    with psycopg.connect(host=endpoint.hostname,port=endpoint.port,dbname=endpoint.path[1:],user=config['username'],password=config['password'],autocommit=True) as db:
        db.execute(sql.SQL('CREATE SCHEMA {}').format(sql.Identifier(schema)))
        try:
            with (run/'run.log').open('wb') as log:
                subprocess.run([str(args.java_home/'bin/java.exe'),'-Xmx768m','-Dfile.encoding=UTF-8',
                                '-cp',str(classes)+os.pathsep+classpath,'com.icbc.val.tools.ValSourceIntegrationProbe',schema],
                               input=json.dumps(private).encode(),cwd=run,env=env,
                               stdout=log,stderr=subprocess.STDOUT,timeout=180,check=True)
        finally:
            assert schema.startswith('lineage_host_') and len(schema)==45
            db.execute(sql.SQL('DROP SCHEMA {} CASCADE').format(sql.Identifier(schema)))
    result=dict(status='passed',workspace=str(run),reference_modified=False,
                scope='actual host Application and GlobalExceptionHandler; isolated source integration, not full host build',
                sources={str(p):hashlib.sha256(p.read_bytes()).hexdigest() for p in sources},
                checks=['host component scan discovers lineage without an adapter', 'same PlainResult and BizException classes',
                        'existing primaryDataSource reused without a second pool',
                        'bounded read repository shares the host pool and reads the committed publication',
                        'on-demand property starts a second actual host context without resident documents or graphs',
                        'GaussDB only; HTTP import reuses the host data source without upload or workspace directories',
                        'on-demand import and asset queries keep only committed metadata',
                        'existing GET/POST and global errors remain unchanged',
                        'retired diagnostic and direct JSON routes, session upload and asset summary',
                        'actual host audit expression evaluator reads task IDs and publication IDs from typed records'])
    (run/'result.json').write_text(json.dumps(result,ensure_ascii=False,indent=2),encoding='utf-8')
    print(json.dumps({k:v for k,v in result.items() if k!='sources'},ensure_ascii=True))

if __name__=='__main__':main()
