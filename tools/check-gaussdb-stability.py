"""Guarded real transactions and reclamation checks in the owned Java test namespace only."""
import argparse
from collections import Counter
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import threading
import time
from urllib.parse import urlsplit
import zipfile
import zlib
import psycopg
from psycopg import sql


def main():
    root=Path(__file__).resolve().parent.parent
    parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('--jar',type=Path,required=True)
    parser.add_argument('--restore-run',type=Path);parser.add_argument('--dictionary-only',action='store_true');args=parser.parse_args()
    assert not (args.restore_run and args.dictionary_only)
    def module(name,file):
        spec=importlib.util.spec_from_file_location(name,root/file);m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m);return m
    common=module('stability_common','tools/check-gaussdb-cluster.py');metrics=module('stability_metrics','tools/check-http-full.py')
    assert metrics.free_memory()>5*2**30 and shutil.disk_usage(root).free>12*2**30
    assert not metrics.port_open(8770) and not metrics.port_open(8769)
    config=json.loads((root/'var/gaussdb-test/connection.json').read_text(encoding='utf-8'));endpoint=urlsplit(config['jdbc_url'][5:])
    assert config['jdbc_url']=='jdbc:postgresql://192.168.127.128:5432/regulation' and config['schema']=='lineage_java_test'
    owner=json.loads((root/'var/gaussdb-test/schema-owner.json').read_text(encoding='utf-8'));assert owner['created_by_this_workflow'] and owner['schema']==config['schema']
    if args.restore_run:
        run=args.restore_run.resolve();assert run.parent==root/'var' and run.name.startswith('cluster-rehearsal-opengauss-stability-')
    else:
        run=Path(tempfile.mkdtemp(prefix='cluster-rehearsal-opengauss-stability-',dir=root/'var')).resolve()
        shutil.copyfile(__file__,run/Path(__file__).name)
    result=dict(verified=False,workspace=str(run),artifact_sha256=common.sha(args.jar),runner_sha256=common.sha(__file__),
        max_heap='3g',database='regulation',schema='lineage_java_test',database_primary_standby_switch_performed=False)
    if not args.restore_run:common.save(run/'result.json',result)
    print('WORKSPACE='+str(run),flush=True)
    def connect():
        conn=psycopg.connect(host=endpoint.hostname,port=endpoint.port,dbname='regulation',user=config['username'],password=config['password'],connect_timeout=5)
        conn.read_only=True;return conn
    def canonical(value):return hashlib.sha256(json.dumps(value,ensure_ascii=False,sort_keys=True,separators=(',',':')).encode()).hexdigest()
    def target_snapshot():
        documents={}
        with connect() as conn:
            with conn.cursor(name='target_content') as cursor:
                cursor.execute('SELECT d.id,d.line,d.filename,d.hash,p.data,n.data,d.issues FROM lineage_java_test.lineage_documents d JOIN lineage_java_test.lineage_payloads p ON p.key=d.original_key JOIN lineage_java_test.lineage_payloads n ON n.key=d.normalized_key ORDER BY d.id')
                for identifier,line,filename,content_hash,original,normalized,issues in cursor:
                    documents[identifier]=canonical([line,filename,content_hash,json.loads(bytes(original)),json.loads(bytes(normalized)),json.loads(issues)])
            with conn.cursor() as cursor:
                cursor.execute('SELECT source_type,table_name_en,table_name_cn,field_name_en,field_name_cn,source_file,source_locations FROM lineage_java_test.lineage_name_dictionary ORDER BY source_type,table_name_en,field_name_en')
                names=canonical([list(row[:-1])+[json.loads(row[-1])] for row in cursor.fetchall()])
                cursor.execute('SELECT source_table,target_table,source_sheets FROM lineage_java_test.lineage_fsis_table_mappings ORDER BY source_table')
                mappings=canonical([[a,b,json.loads(c)] for a,b,c in cursor.fetchall()])
            conn.rollback()
        return dict(documents=documents,names_sha256=names,mappings_sha256=mappings)
    def python_snapshot():
        snapshot={}
        with connect() as conn:
            with conn.cursor() as cursor:
                cursor.execute("SELECT table_name FROM information_schema.tables WHERE table_schema='lineage_v4' AND table_type='BASE TABLE' ORDER BY table_name")
                names=[r[0] for r in cursor.fetchall()];assert len(names)==12
                for name in names:
                    cursor.execute(sql.SQL('SELECT md5(row_to_json(t)::text) AS h FROM {} t ORDER BY h').format(sql.Identifier('lineage_v4',name)))
                    count=0;digest=hashlib.sha256()
                    while rows:=cursor.fetchmany(1000):
                        for (value,) in rows:digest.update(value.encode()+b'\n');count+=1
                    snapshot[name]=dict(rows=count,row_content_sha256=digest.hexdigest())
            conn.rollback()
        return snapshot
    if not args.restore_run:
        result['python_before']=python_snapshot();result['target_before']=target_snapshot();assert len(result['target_before']['documents'])==1556
        with connect() as conn:
            with conn.cursor() as cursor:
                cursor.execute("SELECT COUNT(*) FROM lineage_java_test.lineage_shared_records WHERE kind='jobs' AND active=1");assert cursor.fetchone()[0]==0
                cursor.execute("SELECT COUNT(*) FROM lineage_java_test.lineage_write_coordination WHERE owner<>'' AND lease_until>(EXTRACT(EPOCH FROM clock_timestamp())*1000)::bigint");assert cursor.fetchone()[0]==0
                cursor.execute('SELECT version FROM lineage_java_test.lineage_catalog_state WHERE id=1');version=cursor.fetchone()[0]
                cursor.execute('SELECT d.id,d.line,d.filename,d.hash,p.data FROM lineage_java_test.lineage_documents d JOIN lineage_java_test.lineage_payloads p ON p.key=d.original_key ORDER BY d.id')
                candidates=[];aliases=Counter()
                def basename(value):return str(value or '').replace('\\','/').rsplit('/',1)[-1].lower()
                for identifier,line,filename,content_hash,data in cursor:
                    parsed=json.loads(bytes(data));standard='schema_version' in parsed
                    alias=(line.lower(),basename(filename),basename(parsed.get('script_name','')))
                    if not standard:aliases[alias]+=1
                    candidates.append((identifier,line,filename,content_hash,standard,alias))
                for identifier,line,filename,content_hash,standard,alias in candidates:
                    if standard or (identifier==line+':legacy:'+filename.replace('\\','/') and aliases[alias]==1):break
                else:raise AssertionError('No document with a safely restorable and unambiguous import identity')
                cursor.execute('SELECT p.data FROM lineage_java_test.lineage_documents d JOIN lineage_java_test.lineage_payloads p ON p.key=d.original_key WHERE d.id=%s',(identifier,));data=cursor.fetchone()[0]
                cursor.execute('SELECT p.data FROM lineage_v4.documents d JOIN lineage_v4.payloads p ON p.key=d.original_key WHERE d.line=%s AND d.filename=%s',(line,filename))
                source=cursor.fetchall();assert len(source)==1;original=zlib.decompress(bytes(source[0][0]))
                assert hashlib.sha256(original).hexdigest()==content_hash and json.loads(original)==json.loads(bytes(data))
            conn.rollback()
        common.save(run/'selected-document.json',dict(id=identifier,line=line,filename=filename,hash=content_hash,initial_catalog_version=version))
        (run/'selected-original.json').write_bytes(original)
        common.save(run/'result.json',result)
        with zipfile.ZipFile(args.jar) as archive:
            for name in archive.namelist():
                if name.startswith(('BOOT-INF/classes/','BOOT-INF/lib/')) and not name.endswith('/'):
                    path=(run/name).resolve();assert run in path.parents
                    path.parent.mkdir(parents=True,exist_ok=True);path.write_bytes(archive.read(name))
        (run/'classes').mkdir()
    else:result=json.loads((run/'result.json').read_text(encoding='utf-8'))
    java=Path(r'C:\Program Files\Java\jdk-17\bin');cp=os.pathsep.join(str(run/p) for p in ['classes','BOOT-INF/classes','BOOT-INF/lib/*'])
    sources=['GaussDbStabilityRehearsal.java','MemoryWriteRehearsal.java']
    for name in sources:shutil.copyfile(root/'tools'/name,run/name)
    with (run/'compile.log').open('wb') as log:
        subprocess.run([str(java/'javac.exe'),'--release','17','-encoding','UTF-8','-cp',cp,'-d',str(run/'classes')]+[str(run/n) for n in sources],stdout=log,stderr=subprocess.STDOUT,check=True,timeout=90,creationflags=0x08000000)
    command=[str(java/'java.exe'),'-Xms512m','-Xmx3g','-XX:+ExitOnOutOfMemoryError','-Dfile.encoding=UTF-8',
        '-Xlog:gc*:file=gc.log:time,level,tags','-cp',cp,'GaussDbStabilityRehearsal',str(run)]
    if args.restore_run:command.append('--restore')
    elif args.dictionary_only:command.append('--dictionary-only')
    done=threading.Event();resources=[];abort=[]
    with (run/('restore.log' if args.restore_run else 'java.log')).open('wb') as log:
        process=subprocess.Popen(command,cwd=run,stdin=subprocess.PIPE,stdout=log,stderr=subprocess.STDOUT,creationflags=0x08000000)
        result['pid']=process.pid;common.save(run/'result.json',result)
        def monitor():
            with (run/('restore-resources.jsonl' if args.restore_run else 'resources.jsonl')).open('w',encoding='utf-8') as stream:
                while not done.wait(1):
                    row=dict(time=time.time(),available_memory=metrics.free_memory(),free_disk=shutil.disk_usage(root).free,rss=metrics.rss(process.pid))
                    resources.append(row);stream.write(json.dumps(row)+'\n');stream.flush()
                    if row['available_memory']<1.5*2**30 or row['free_disk']<8*2**30:
                        abort.append('Memory/disk guard reached');process.terminate();return
        meter=threading.Thread(target=monitor,daemon=True);meter.start()
        try:process.communicate(input=json.dumps(config).encode(),timeout=3600)
        finally:
            if process.poll() is None:process.kill();process.wait(timeout=20)
            done.set();meter.join(timeout=5)
            result['all_test_jvms_stopped']=process.poll() is not None;result['java_exit_code']=process.returncode;result['resource_abort']=abort
            result['rss_peak']=max((r['rss']['rss'] for r in resources if r['rss']),default=0)
            result['host_available_min']=min((r['available_memory'] for r in resources),default=0)
            result['python_after']=python_snapshot();result['python_unchanged']=result['python_before']==result['python_after']
            after=target_snapshot();result['target_restored']=after==result['target_before']
            common.save(run/'result.json',result)
    for path in run.glob('*.log'):assert config['password'] not in path.read_text(encoding='utf-8',errors='replace')
    assert process.returncode==0 and not abort and result['python_unchanged'] and result['target_restored'],'Stability run failed or needs restoration; inspect '+str(run)
    if not args.restore_run:
        measured=json.loads((run/'java-result.json').read_text(encoding='utf-8'));assert measured['verified']
        expected=json.loads((root/'var/cluster-rehearsal-opengauss-parity-f0c2wyxq/result.json').read_text(encoding='utf-8'))
        assert measured['graph_fingerprints']==expected['graph_fingerprints'];result['measurements']=measured;result['verified']=True
    else:result['recovered_after_failure']=True
    common.save(run/'result.json',result);print(json.dumps(dict(verified=result['verified'],target_restored=result['target_restored'],workspace=str(run)),ensure_ascii=True),flush=True)


if __name__=='__main__':main()
