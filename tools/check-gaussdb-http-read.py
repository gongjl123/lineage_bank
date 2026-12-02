"""Guarded full-corpus HTTP reads against the existing Java openGauss namespace."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import importlib.util
import json
import math
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import threading
import time
from urllib.parse import quote,urlsplit
import psycopg


def loaded_revision(headers):
    headers = {key.lower(): value for key, value in headers.items()}
    result = {key: headers['x-lineage-' + key] for key in ('epoch', 'revision', 'publication')}
    assert all(result.values()), result
    result['revision'] = int(result['revision'])
    return result


def main():
    root=Path(__file__).resolve().parent.parent
    parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('--jar',type=Path,required=True)
    parser.add_argument('--pair',action='store_true');args=parser.parse_args()
    def module(name,file):
        spec=importlib.util.spec_from_file_location(name,root/file);m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m);return m
    common=module('read_common','tools/check-gaussdb-cluster.py');metrics=module('read_metrics','tools/check-http-full.py');http=module('read_http','tools/check-cluster.py')
    config=json.loads((root/'var/gaussdb-test/connection.json').read_text(encoding='utf-8'));endpoint=urlsplit(config['jdbc_url'][5:])
    assert config['jdbc_url']=='jdbc:postgresql://192.168.127.128:5432/regulation' and config['schema']=='lineage_java_test'
    owner=json.loads((root/'var/gaussdb-test/schema-owner.json').read_text(encoding='utf-8'));assert owner['created_by_this_workflow']
    shared=Path(owner['shared_upload_directory']).resolve();assert root/'var' in shared.parents and (shared/'.lineage-storage-id').is_file()
    assert not metrics.port_open(8770) and not metrics.port_open(8769)
    run=Path(tempfile.mkdtemp(prefix='cluster-rehearsal-opengauss-http-read-',dir=root/'var')).resolve()
    shutil.copyfile(__file__,run/Path(__file__).name)
    available=metrics.free_memory();minimum=(6.5 if args.pair else 5)*2**30
    result=dict(verified=False,workspace=str(run),mode='two-full-jvm-reads' if args.pair else 'one-full-jvm-reads',
        artifact_sha256=common.sha(args.jar),available_before_start=available,minimum_start_available=minimum,
        database_primary_standby_switch_performed=False,commercial_gaussdb_acceptance_performed=False)
    if available<minimum or shutil.disk_usage(root).free<12*2**30:
        result.update(not_run=True,reason='Available memory/disk below conservative start threshold')
        common.save(run/'result.json',result);print(json.dumps(dict(not_run=True,workspace=str(run),available_gib=available/2**30,minimum_gib=minimum/2**30),ensure_ascii=True));return
    shutil.copyfile(args.jar,run/'app.jar');processes={};history=[];logs=[];resources=[];abort=[];done=threading.Event()
    def dbstate():
        with psycopg.connect(host=endpoint.hostname,port=endpoint.port,dbname='regulation',user=config['username'],password=config['password'],connect_timeout=5) as conn:
            conn.read_only=True
            with conn.cursor() as c:
                c.execute('SELECT epoch,revision,document_revision,publication_id FROM lineage_java_test.lineage_data_state WHERE id=1');revision=list(c.fetchone())
                c.execute('SELECT COUNT(*) FROM lineage_java_test.lineage_documents');assert c.fetchone()[0]==1556
                c.execute("SELECT payload FROM lineage_java_test.lineage_shared_records WHERE kind='storage' AND id='default'");assert json.loads(c.fetchone()[0])['identity']==(shared/'.lineage-storage-id').read_text(encoding='utf-8').strip()
                c.execute("SELECT COUNT(*) FROM lineage_java_test.lineage_shared_records WHERE kind='jobs' AND active=1");assert c.fetchone()[0]==0
            conn.rollback();return revision
    result['database_before']=dbstate();common.save(run/'result.json',result);print('WORKSPACE='+str(run),flush=True)
    environment={k:v for k,v in os.environ.items() if not k.startswith('LINEAGE_')}
    environment.update(LINEAGE_DB_BACKEND='gaussdb',LINEAGE_DB_URL=config['jdbc_url'],LINEAGE_DB_SCHEMA='lineage_java_test',LINEAGE_DB_TABLE_PREFIX='lineage_',LINEAGE_DB_USERNAME=config['username'],LINEAGE_DB_PASSWORD=config['password'],LINEAGE_UPLOAD_DIR=str(shared),LINEAGE_MAPPING_FILE='',LINEAGE_NAME_DICTIONARY_FILE='')
    def healthy():
        assert not abort,abort
        for process in processes.values():assert process.poll() is None,'Test JVM exited'
    def start(name):
        port=http.port();assert port not in (8770,8769);log=(run/(name+'.log')).open('wb');logs.append(log)
        command=[r'C:\Program Files\Java\jdk-17\bin\java.exe','-Xms512m','-Xmx3g','-XX:+ExitOnOutOfMemoryError','-Dfile.encoding=UTF-8','-Xlog:gc*:file='+name+'-gc.log:time,level,tags','-jar',str(run/'app.jar'),'--server.address=127.0.0.1','--server.port='+str(port),'--lineage.database.initialize-schema=false','--lineage.cluster.refresh-interval-millis=1000']
        process=subprocess.Popen(command,cwd=run,env=environment,stdout=log,stderr=subprocess.STDOUT,creationflags=0x08000000)
        processes[name]=process;history.append(process);result.setdefault('processes',[]).append(dict(name=name,pid=process.pid,port=port));common.save(run/'result.json',result)
        base='http://127.0.0.1:'+str(port)
        for _ in range(360):
            healthy()
            try:
                if http.request(base,'stats')[0]==200:return base
            except (OSError,ValueError):pass
            time.sleep(.5)
        raise AssertionError('Readiness timeout')
    def monitor():
        with (run/'resources.jsonl').open('w',encoding='utf-8') as log:
            while not done.wait(1):
                row=dict(time=time.time(),available_memory=metrics.free_memory(),free_disk=shutil.disk_usage(root).free,processes={k:metrics.rss(p.pid) for k,p in list(processes.items()) if p.poll() is None})
                resources.append(row);log.write(json.dumps(row)+'\n');log.flush()
                if row['available_memory']<1.5*2**30 or row['free_disk']<8*2**30:
                    abort.append('Memory/disk guard reached')
                    for p in list(processes.values()):
                        if p.poll() is None:p.terminate()
                    return
    meter=threading.Thread(target=monitor,daemon=True);meter.start()
    samples=[]
    def canonical(value):return hashlib.sha256(json.dumps(value,ensure_ascii=False,sort_keys=True,separators=(',',':')).encode()).hexdigest()
    def reader(name,base):
        for _ in range(12):
            for view in ['raw','mapped']:
                for q,label in [('', 'empty'),('ID','english'),('\u8d26\u6237','chinese')]:
                    healthy();started=time.perf_counter();status,body,headers=http.request(base,'nodes?view='+view+'&kind=column&limit=50&q='+quote(q))
                    assert status==200 and headers.get('X-Lineage-Revision') and len(body['items'])<=50
                    samples.append(dict(instance=name,route=view+':'+label,ms=(time.perf_counter()-started)*1000,sha256=canonical(body)))
    try:
        bases={'a':start('a')}
        if args.pair:bases['b']=start('b')
        cases=json.loads((root/'var/cluster-rehearsal-phase7-00l0vgm9/baseline-http.json').read_text(encoding='utf-8'))['cases']
        loaded=[]
        for name,base in bases.items():
            status,_,headers=http.request(base,'stats');assert status==200;loaded.append(loaded_revision(headers))
            assert http.request(base,'stats?view=raw')[1]['documents']==1556
            for case in cases:
                status,body,_=http.request(base,case['route']);assert status==case['status'] and canonical(body)==case['sha256'],case['route']
        assert all(v==loaded[0] for v in loaded)
        with ThreadPoolExecutor(max_workers=2*len(bases)) as executor:
            futures=[executor.submit(reader,name,base) for name,base in bases.items() for _ in range(2)]
            for future in futures:future.result()
        healthy();result.update(verified=True,http_cases_per_instance=len(cases),queries=len(samples),query_errors=0,loaded_revision=loaded[0])
    except BaseException as error:
        result['error']=str(error).replace(config['password'],'<redacted>');raise
    finally:
        for p in processes.values():
            if p.poll() is None:
                p.terminate()
                try:p.wait(timeout=20)
                except subprocess.TimeoutExpired:p.kill();p.wait(timeout=10)
        done.set();meter.join(timeout=5)
        for log in logs:log.close()
        result['database_after']=dbstate();result['business_revision_unchanged']=result['database_before']==result['database_after']
        result['all_test_jvms_stopped']=all(p.poll() is not None for p in history);result['resource_abort']=abort
        result['rss_peaks']={name:max((r['processes'].get(name) or {}).get('rss',0) for r in resources) for name in processes} if resources else {}
        result['host_available_min']=min((r['available_memory'] for r in resources),default=0)
        result['verified'] &= result['business_revision_unchanged'] and result['all_test_jvms_stopped'] and not abort
        common.save(run/'samples.json',samples);common.save(run/'result.json',result)
        for p in run.glob('*.log'):assert config['password'] not in p.read_text(encoding='utf-8',errors='replace')
        print(json.dumps(dict(verified=result['verified'],workspace=str(run)),ensure_ascii=True),flush=True)
    assert result['verified']


if __name__=='__main__':main()
