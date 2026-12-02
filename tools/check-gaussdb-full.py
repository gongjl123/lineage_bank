"""Full Python-source import and guarded full-data HTTP validation on the owned openGauss schema.

No source-schema writes, password output, deployment or database primary/standby switching.
"""
import argparse
import hashlib
import importlib.util
import json
import math
import os
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
import threading
import time
import traceback
from urllib.parse import urlsplit
import zipfile
import zlib

import psycopg
from psycopg import sql as pgsql


def loaded_revision(headers):
    headers = {key.lower(): value for key, value in headers.items()}
    result = {key: headers['x-lineage-' + key] for key in ('epoch', 'revision', 'publication')}
    assert all(result.values()), result
    result['revision'] = int(result['revision'])
    return result


def main():
    root=Path(__file__).resolve().parent.parent
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar',type=Path,required=True)
    args=parser.parse_args()
    def module(name,file):
        spec=importlib.util.spec_from_file_location(name,root/file)
        loaded=importlib.util.module_from_spec(spec);spec.loader.exec_module(loaded);return loaded
    common=module('gauss_small','tools/check-gaussdb-cluster.py')
    metrics=module('http_metrics','tools/check-http-full.py')
    http=module('cluster_http','tools/check-cluster.py')
    config=json.loads((root/'var/gaussdb-test/connection.json').read_text(encoding='utf-8'))
    endpoint=urlsplit(config['jdbc_url'][5:]);password=config['password'];schema=config['schema']
    assert endpoint.hostname=='192.168.127.128' and endpoint.port==5432 and endpoint.path=='/regulation'
    assert schema=='lineage_java_test' and config['expected_database']=='regulation'
    owner=json.loads((root/'var/gaussdb-test/schema-owner.json').read_text(encoding='utf-8'))
    assert owner['created_by_this_workflow'] and owner['schema']==schema
    shared=Path(owner.get('shared_upload_directory',str(root/'var/cluster-rehearsal-opengauss-wszzm1ce/uploads'))).resolve()
    assert root/'var' in shared.parents and (shared.parent.name.startswith('cluster-rehearsal-opengauss-') or shared==root/'var/gaussdb-test/uploads')
    assert (shared/'.lineage-storage-id').exists()
    assert metrics.free_memory()>5*2**30 and shutil.disk_usage(root).free>12*2**30
    assert not metrics.port_open(8770)
    run=Path(tempfile.mkdtemp(prefix='cluster-rehearsal-opengauss-full-',dir=root/'var')).resolve()
    shutil.copyfile(__file__,run/Path(__file__).name)
    jar=args.jar.resolve()
    shutil.copyfile(jar,run/'app.jar')
    result=dict(verified=False,phase='export',workspace=str(run),artifact_sha256=common.sha(jar),
        runner_sha256=common.sha(__file__),server='openGauss 6.0.0',database='regulation',schema=schema,
        max_heap_per_jvm='3g',checks=[],database_primary_standby_switch_performed=False,
        commercial_gaussdb_acceptance_performed=False)
    processes={};history=[];logs=[];halt=threading.Event();abort=[];resources=[];samples=[]
    query_stop=threading.Event();readers=[]
    def mark(phase):
        result['phase']=phase;common.save(run/'result.json',result);print('PHASE='+phase,flush=True)
    print('WORKSPACE='+str(run),flush=True);mark('export')
    def connect():
        connection=psycopg.connect(host=endpoint.hostname,port=endpoint.port,dbname='regulation',
            user=config['username'],password=password,connect_timeout=5)
        connection.read_only=True;return connection
    def sql(statement,parameters=()):
        with connect() as connection:
            with connection.cursor() as cursor:cursor.execute(statement,parameters);rows=cursor.fetchall()
            connection.rollback();return rows
    def table(name):return pgsql.Identifier(schema,'lineage_'+name)
    def source_snapshot():
        snapshot={}
        with connect() as connection:
            with connection.cursor() as cursor:
                cursor.execute("SELECT table_name FROM information_schema.tables WHERE table_schema='lineage_v4' AND table_type='BASE TABLE' ORDER BY table_name")
                names=[row[0] for row in cursor.fetchall()];assert len(names)==12
                for name in names:
                    cursor.execute(pgsql.SQL('SELECT md5(row_to_json(t)::text) AS h FROM {} t ORDER BY h').format(pgsql.Identifier('lineage_v4',name)))
                    digest=hashlib.sha256();count=0
                    while rows:=cursor.fetchmany(1000):
                        for (value,) in rows:digest.update(value.encode());digest.update(b'\n');count+=1
                    snapshot[name]=dict(rows=count,row_content_sha256=digest.hexdigest())
            connection.rollback()
        return snapshot
    def canonical(value):return hashlib.sha256(json.dumps(value,ensure_ascii=False,sort_keys=True,separators=(',',':')).encode()).hexdigest()
    def expect(base,url,method='GET',data=None,code=200,headers=None):
        status,body,returned=http.request(base,url,method,data,headers)
        assert status==code,(url,status,str(body)[:1200]);return body,returned
    def healthy():
        if abort:raise RuntimeError(abort[0])
        for name,process in list(processes.items()):
            if process.poll() is not None:raise RuntimeError(name+' exited '+str(process.returncode))
    def monitor():
        with (run/'resources.jsonl').open('w',encoding='utf-8') as log:
            while not halt.wait(1):
                row=dict(time=time.time(),phase=result['phase'],available_memory=metrics.free_memory(),
                    free_disk=shutil.disk_usage(run).free,processes={})
                for name,process in list(processes.items()):
                    if process.poll() is None:
                        value=metrics.rss(process.pid)
                        if value:row['processes'][name]=value
                resources.append(row);log.write(json.dumps(row)+'\n');log.flush()
                if row['available_memory']<1.5*2**30 or row['free_disk']<8*2**30:
                    abort.append('Memory/disk guard reached')
                    for process in list(processes.values()):
                        if process.poll() is None:process.terminate()
                    return
    meter=threading.Thread(target=monitor,daemon=True);meter.start()
    environment={key:value for key,value in os.environ.items() if not key.startswith('LINEAGE_')}
    environment.update(LINEAGE_DB_BACKEND='gaussdb',LINEAGE_DB_URL=config['jdbc_url'],LINEAGE_DB_SCHEMA=schema,
        LINEAGE_DB_TABLE_PREFIX='lineage_',LINEAGE_DB_USERNAME=config['username'],LINEAGE_DB_PASSWORD=password,
        LINEAGE_UPLOAD_DIR=str(shared),LINEAGE_MAPPING_FILE='',LINEAGE_NAME_DICTIONARY_FILE='')
    java=Path(r'C:\Program Files\Java\jdk-17\bin')
    def start(name):
        port=http.port();assert port not in (8770,8769)
        log=(run/(name+'.log')).open('wb');logs.append(log)
        command=[str(java/'java.exe'),'-Xms512m','-Xmx3g','-XX:+ExitOnOutOfMemoryError','-Dfile.encoding=UTF-8',
            '-Xlog:gc*:file='+name+'-gc.log:time,level,tags','-jar',str(run/'app.jar'),
            '--server.address=127.0.0.1','--server.port='+str(port),'--lineage.database.initialize-schema=false',
            '--lineage.cluster.refresh-interval-millis=1000']
        process=subprocess.Popen(command,cwd=run,env=environment,stdout=log,stderr=subprocess.STDOUT,
            creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0));processes[name]=process;history.append(process)
        result.setdefault('processes',[]).append(dict(name=name,pid=process.pid,port=port));common.save(run/'result.json',result)
        base='http://127.0.0.1:'+str(port)
        for _ in range(360):
            healthy()
            try:
                if http.request(base,'stats')[0]==200:return base
            except (OSError,ValueError):pass
            time.sleep(.5)
        raise AssertionError(name+' not ready')
    def stop(name):
        process=processes.pop(name)
        if process.poll() is None:
            process.terminate()
            try:process.wait(timeout=20)
            except subprocess.TimeoutExpired:process.kill();process.wait(timeout=10)
    def await_job(base,identifier):
        deadline=time.monotonic()+900
        while time.monotonic()<deadline:
            healthy();body,_=expect(base,'import-jobs/'+identifier)
            if body['status'] in ('succeeded','failed'):
                assert body['status']=='succeeded',str(body)[:1500];return body
            time.sleep(.5)
        raise AssertionError('Import job timeout')
    def query(base,name,done,blank_only=False):
        routes=['nodes?view='+view+'&kind=column&limit=50&q='+q for view in ('raw','mapped')
                for q in ([''] if blank_only else ['','ID','%E8%B4%A6%E6%88%B7'])]
        index=0
        while not done.is_set():
            url=routes[index%len(routes)];index+=1;started=time.perf_counter();phase=result['phase']
            try:
                value,headers=expect(base,url);assert len(value['items'])<=50 and headers.get('X-Lineage-Revision')
                error=None
            except Exception as failure:error=str(failure).replace(password,'<redacted>')
            samples.append(dict(phase=phase,instance=name,route=url,ms=(time.perf_counter()-started)*1000,error=error))
            if error:abort.append('Concurrent query failed: '+error);return
            done.wait(.1)
    try:
        result['python_before']=source_snapshot();assert result['python_before']['documents']['rows']==1556
        registered=json.loads(sql(pgsql.SQL('SELECT payload FROM {} WHERE kind=%s AND id=%s').format(table('shared_records')),('storage','default'))[0][0])
        assert registered['identity']==(shared/'.lineage-storage-id').read_text(encoding='utf-8').strip()
        owner['shared_upload_directory']=str(shared);common.save(root/'var/gaussdb-test/schema-owner.json',owner)
        result['shared_upload_directory']=str(shared)
        inputs=run/'inputs';inputs.mkdir();documents=[];source_originals={}
        with connect() as connection:
            with connection.cursor(name='source_original_export') as cursor:
                cursor.execute('SELECT d.line,d.filename,p.data FROM lineage_v4.documents d JOIN lineage_v4.payloads p ON p.key=d.original_key ORDER BY d.id')
                for line,filename,data in cursor:
                    raw=zlib.decompress(bytes(data));value=json.loads(raw)
                    file=inputs/(str(len(documents))+'.json');file.write_bytes(raw)
                    documents.append(dict(line=line,filename=filename,path=str(file),size=len(raw)))
                    source_originals[json.dumps([line,filename],ensure_ascii=False)]=canonical(value)
            connection.rollback()
        assert len(documents)==len(source_originals)==1556
        names=[dict(zip(['source_type','table_name_en','table_name_cn','field_name_en','field_name_cn','source_file','source_locations'],row))
            for row in sql('SELECT source_type,table_name_en,table_name_cn,field_name_en,field_name_cn,source_file,source_locations FROM lineage_v4.name_dictionary ORDER BY source_type,table_name_en,field_name_en')]
        for row in names:row['source_locations']=json.loads(row['source_locations'])
        mappings=[dict(source=source,target=target,sheets=json.loads(sheets)) for source,target,sheets in sql('SELECT source_table,target_table,source_sheets FROM lineage_v4.fsis_table_mappings ORDER BY source_table')]
        sources=json.loads(sql('SELECT sources FROM lineage_v4.name_dictionary_config WHERE id=1')[0][0]);assert isinstance(sources,list)
        patch=dict(format_version=1,names=names,mappings=[dict(source='S.A',operation='delete')]+mappings,sources=sources,note='Full-data openGauss Java compatibility rehearsal')
        common.save(run/'source-document-manifest.json',dict(documents=documents,canonical_originals=source_originals))
        result.update(documents=1556,source_mappings=len(mappings),source_names=len(names),source_bytes=sum(d['size'] for d in documents))
        mark('catalog-and-clear-synthetic')
        a=start('importer')
        test_rows=sql(pgsql.SQL('SELECT id,filename FROM {} ORDER BY id').format(table('documents')))
        assert {row[1] for row in test_rows}=={'gauss-routed.json','gauss-left.json','gauss-right.json','gauss-takeover.json'}
        expect(a,'documents','DELETE',dict(ids=[row[0] for row in test_rows]))
        preview,_=expect(a,'catalogs/preview','POST',patch)
        expect(a,'catalogs/publish','POST',dict(patch=patch,preview_token=preview['preview_token']))
        assert sql(pgsql.SQL('SELECT COUNT(*) FROM {}').format(table('fsis_table_mappings')))==[(1320,)]
        assert sql(pgsql.SQL('SELECT COUNT(*) FROM {}').format(table('name_dictionary')))==[(3870,)]
        mark('full-import')
        reader=threading.Thread(target=query,args=(a,'importer',query_stop),daemon=True);reader.start();readers.append(reader)
        imported=0;result['import_jobs']=[]
        for line in sorted({d['line'] for d in documents}):
            group=[d for d in documents if d['line']==line]
            session,_=expect(a,'import-sessions?line='+line,'POST',dict(documents=[dict(filename=d['filename'],size=d['size'],lastModified=0) for d in group]),code=201)
            sid=session['id']
            for index,document in enumerate(group):
                healthy();expect(a,'import-sessions/'+sid+'/files/'+str(index),'PUT',Path(document['path']).read_bytes())
                if index%200==0:print('UPLOAD line='+line+' files='+str(index+1)+'/'+str(len(group)),flush=True)
            job,_=expect(a,'import-sessions/'+sid+'/submit','POST',code=202)
            started=time.monotonic();await_job(a,job['id']);imported+=len(group)
            result['import_jobs'].append(dict(line=line,files=len(group),job_id=job['id'],elapsed_seconds=time.monotonic()-started))
            assert expect(a,'stats?view=raw')[0]['documents']==imported
            common.save(run/'result.json',result);print('IMPORTED='+str(imported),flush=True)
        query_stop.set();reader.join(timeout=30);healthy()
        result['checks'].append('1556 compressed Python originals exported read-only and imported through upload sessions in four business-line batches; real dictionary/mappings published through API')
        mark('full-content-and-http')
        target_originals={}
        with connect() as connection:
            with connection.cursor(name='target_original_compare') as cursor:
                cursor.execute(pgsql.SQL('SELECT d.line,d.filename,p.data FROM {} d JOIN {} p ON p.key=d.original_key ORDER BY d.id').format(table('documents'),table('payloads')))
                for line,filename,data in cursor:target_originals[json.dumps([line,filename],ensure_ascii=False)]=canonical(json.loads(bytes(data)))
            connection.rollback()
        assert target_originals==source_originals
        baseline=json.loads((root/'var/memory-write-phase6-write-3g-sqssli63/result.json').read_text(encoding='utf-8'))
        for view in ('raw','mapped'):
            stats,_=expect(a,'stats?view='+view);result[view+'_stats']=stats
            assert stats==baseline[view+'_stats'],view+' stats differ from accepted full-data baseline'
        cases=json.loads((root/'var/cluster-rehearsal-phase7-00l0vgm9/baseline-http.json').read_text(encoding='utf-8'))['cases']
        for case in cases:
            value,_=expect(a,case['route'],code=case['status']);assert canonical(value)==case['sha256'],case['route']
        result['http_cases_equal']=len(cases);result['checks'].append('all original JSON content, raw/mapped statistics and 50 HTTP cases equal the accepted baseline')
        stop('importer')
        mark('full-two-jvm-readonly')
        result['available_before_pair']=metrics.free_memory()
        if result['available_before_pair']>=6.5*2**30:
            a=start('full-a');b=start('full-b')
            assert loaded_revision(expect(a,'stats')[1])==loaded_revision(expect(b,'stats')[1])
            for base in (a,b):assert expect(base,'stats?view=raw')[0]['documents']==1556
            pair_stop=threading.Event();pair=[]
            for label,base in [('full-a',a),('full-b',b)]:
                thread=threading.Thread(target=query,args=(base,label,pair_stop,True),daemon=True);thread.start();pair.append(thread)
            for _ in range(150):healthy();time.sleep(.1)
            pair_stop.set()
            for thread in pair:thread.join(timeout=30)
            healthy();result['full_two_jvm_readonly_passed']=True
            stop('full-a');stop('full-b')
        else:
            result['full_two_jvm_readonly_passed']=False
            result['full_two_jvm_readonly_not_run_reason']='Less than 6.5 GiB available before two full JVM cold starts'
        result['full_two_jvm_write_refresh_passed']=False
        result['full_two_jvm_write_refresh_not_run_reason']='Conservative resource scope: two full JVMs only tested with reads; simultaneous full graph replacement requires separate capacity run'
        mark('full-graph-fingerprints')
        with zipfile.ZipFile(run/'app.jar') as archive:
            for name in archive.namelist():
                if name.startswith(('BOOT-INF/classes/','BOOT-INF/lib/')) and not name.endswith('/'):
                    target=(run/name).resolve();assert run in target.parents
                    target.parent.mkdir(parents=True,exist_ok=True);target.write_bytes(archive.read(name))
        classes=run/'classes';classes.mkdir()
        classpath=os.pathsep.join(str(run/part) for part in ['classes','BOOT-INF/classes','BOOT-INF/lib/*'])
        for file in ['GaussDbFingerprint.java','MemoryWriteRehearsal.java']:shutil.copyfile(root/'tools'/file,run/file)
        with (run/'fingerprint-compile.log').open('wb') as log:
            subprocess.run([str(java/'javac.exe'),'--release','17','-encoding','UTF-8','-cp',classpath,'-d',str(classes),
                str(root/'tools/GaussDbFingerprint.java'),str(root/'tools/MemoryWriteRehearsal.java')],stdout=log,stderr=subprocess.STDOUT,check=True,timeout=90,creationflags=0x08000000)
        with (run/'fingerprint.log').open('wb') as log:
            process=subprocess.Popen([str(java/'java.exe'),'-Xms512m','-Xmx3g','-Dfile.encoding=UTF-8','-cp',classpath,
                'GaussDbFingerprint',str(run/'graph-fingerprints.json')],cwd=run,stdin=subprocess.PIPE,stdout=log,stderr=subprocess.STDOUT,creationflags=0x08000000)
            processes['fingerprint']=process;history.append(process)
            process.communicate(input=json.dumps(config).encode(),timeout=600);assert process.returncode==0
            processes.pop('fingerprint')
        fingerprints=json.loads((run/'graph-fingerprints.json').read_text(encoding='utf-8'))
        result['historical_graph_fingerprints_equal']=fingerprints['graph_fingerprints']==baseline['graph_fingerprints']
        result['graph_fingerprints']=fingerprints['graph_fingerprints']
        result['requires_fixture_alignment']=not result['historical_graph_fingerprints_equal']
        result['graph_fingerprints_equal']=result['historical_graph_fingerprints_equal']
        result['verified']=result['historical_graph_fingerprints_equal']
        mark('fixture-alignment-required' if result['requires_fixture_alignment'] else 'complete')
    except BaseException as error:
        result['error']=str(error).replace(password,'<redacted>');result['traceback']=traceback.format_exc().replace(password,'<redacted>')
        mark('failed');raise
    finally:
        query_stop.set()
        for reader in readers:reader.join(timeout=30)
        for name in list(processes):stop(name)
        halt.set();meter.join(timeout=5)
        for log in logs:log.close()
        result['python_after']=source_snapshot();result['python_unchanged']=result.get('python_before')==result['python_after']
        result['original_8770_stopped']=not metrics.port_open(8770)
        result['all_test_jvms_stopped']=all(process.poll() is not None for process in history)
        result['resource_abort']=abort
        result['rss_peaks']={name:max(row['processes'].get(name,{}).get('rss',0) for row in resources)
            for name in sorted({name for row in resources for name in row['processes']})}
        result['host_available_memory_min']=min((row['available_memory'] for row in resources),default=0)
        result['query_samples']=len(samples);result['query_errors']=sum(bool(row['error']) for row in samples)
        result['verified'] &= result['python_unchanged'] and result['original_8770_stopped'] and result['all_test_jvms_stopped'] and not abort
        common.save(run/'query-samples.json',samples)
        common.save(run/'result.json',result)
        for path in run.glob('*.log'):assert password not in path.read_text(encoding='utf-8',errors='replace')
        print('STAGE_RESULT='+json.dumps(dict(verified=result['verified'],phase=result['phase'],workspace=str(run))),flush=True)
    if result.get('requires_fixture_alignment'):
        assert result['python_unchanged'] and result['all_test_jvms_stopped'] and result['original_8770_stopped'] and not abort
        subprocess.run([os.sys.executable,str(root/'tools/check-gaussdb-parity.py'),'--import-run',str(run)],cwd=root,check=True)
        link=json.loads((run/'fixture-parity-link.json').read_text(encoding='utf-8'))
        parity_path=Path(link['workspace'])/'result.json'
        assert common.sha(parity_path)==link['result_sha256']
        parity=json.loads(parity_path.read_text(encoding='utf-8'));assert parity['verified'] and parity['all_eight_graph_fingerprints_equal']
        result.update(verified=True,graph_fingerprints_equal=True,fixture_parity_workspace=link['workspace'])
        result['checks'].append('eight full graph fingerprints equal the old-artifact expected graph rebuilt from independent originals with identical input filenames; historical path mismatch retained')
        mark('complete')
    print('RESULT='+json.dumps(dict(verified=result['verified'],phase=result['phase'],workspace=str(run))),flush=True)
    assert result['verified']


if __name__=='__main__':main()
