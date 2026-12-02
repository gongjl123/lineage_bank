"""Full writer/follower rehearsal in the owned openGauss Java namespace; no DB failover.

--prepare-only performs read-only checks and compiles the verifier without starting apps.
--workspace resumes a prepared fixture; --recover-run restores it with one application.
"""
import argparse
from collections import defaultdict
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import threading
import time
import traceback
from urllib.parse import quote
import zipfile
from gaussdb_rehearsal_support import TestContext,canonical,save,sha

PIN='42190b4308535b9554ba47745a2bb73e2f2e07d3f461c772632a2c0c52771333'
JAVA=Path(r'C:\Program Files\Java\jdk-17\bin')


def loaded_revision(headers):
    headers = {key.lower(): value for key, value in headers.items()}
    result = {key: headers['x-lineage-' + key] for key in ('epoch', 'revision', 'publication')}
    assert all(result.values()), result
    result['revision'] = int(result['revision'])
    return result


def compile_verifier(root,run,jar):
    with zipfile.ZipFile(jar) as archive:
        for name in archive.namelist():
            if name.startswith(('BOOT-INF/classes/','BOOT-INF/lib/')) and not name.endswith('/'):
                target=(run/name).resolve();assert run in target.parents
                if not target.exists():target.parent.mkdir(parents=True,exist_ok=True);target.write_bytes(archive.read(name))
    classes=run/'classes';classes.mkdir(exist_ok=True)
    cp=os.pathsep.join(str(run/p) for p in ['classes','BOOT-INF/classes','BOOT-INF/lib/*'])
    for name in ['GaussDbFingerprint.java','MemoryWriteRehearsal.java']:shutil.copyfile(root/'tools'/name,run/name)
    with (run/'verifier-compile.log').open('wb') as log:
        subprocess.run([str(JAVA/'javac.exe'),'-J-Xmx256m','--release','17','-encoding','UTF-8','-cp',cp,'-d',str(classes),
            str(run/'GaussDbFingerprint.java'),str(run/'MemoryWriteRehearsal.java')],stdout=log,stderr=subprocess.STDOUT,
            check=True,timeout=90,creationflags=0x08000000)
    return cp


def main():
    root=Path(__file__).resolve().parent.parent
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar',type=Path,default=root/'var/verification-artifacts'/(PIN+'.jar'))
    parser.add_argument('--workspace',type=Path);parser.add_argument('--recover-run',type=Path)
    parser.add_argument('--prepare-only',action='store_true');args=parser.parse_args()
    assert not (args.workspace and args.recover_run) and not (args.recover_run and args.prepare_only)
    assert sha(args.jar)==PIN,'Use the accepted and tested package'
    context=TestContext(root);identity=context.identity()
    existing=args.workspace or args.recover_run
    if existing:
        run=existing.resolve();assert run.parent==root/'var' and run.name.startswith('cluster-rehearsal-opengauss-write-refresh-')
        prepared=json.loads((run/'prepared.json').read_text(encoding='utf-8'));assert prepared['artifact_sha256']==PIN
    else:
        context.assert_idle()
        run=Path(tempfile.mkdtemp(prefix='cluster-rehearsal-opengauss-write-refresh-',dir=root/'var')).resolve()
        for name in [Path(__file__).name,'gaussdb_rehearsal_support.py']:shutil.copyfile(root/'tools'/name,run/name)
        fixture,original=context.fixture();save(run/'selected-document.json',fixture)
        (run/'selected-original.json').write_bytes(original)
        modified=json.loads(original);modified['script_name']=modified.get('script_name','')+'.pair-write-refresh'
        original_text=original.decode('utf-8');modified_text=json.dumps(modified,ensure_ascii=False,separators=(',',':'))
        for kind,text in [('original',original_text),('modified',modified_text)]:
            body=dict(line=fixture['line'],documents=[dict(filename=fixture['filename'],content=text)])
            assert len(json.dumps(body,ensure_ascii=False).encode())<16*2**20
            assert json.loads(json.dumps(body))['documents'][0]['content']==text
            save(run/('request-'+kind+'.json'),body)
        prepared=dict(prepared=True,artifact_sha256=PIN,runner_sha256=sha(__file__),identity=identity,
            source_before=context.python_snapshot(),target_before=context.target_snapshot(),revision_before=context.revision(),
            application_jvms_started=False,database_writes_performed=False,database_primary_standby_switch_performed=False)
        assert len(prepared['target_before']['documents'])==1556
        accepted=json.loads((root/'var/cluster-rehearsal-opengauss-stability-tmpmxfro/result.json').read_text(encoding='utf-8'))
        assert prepared['target_before']['documents']==accepted['target_before']['documents'],'Java originals no longer match the accepted corpus'
        catalog=json.loads((root/'var/memory-phase8-20261027/catalog-restoration.json').read_text(encoding='utf-8'))
        assert prepared['target_before']['catalog_sha256']==catalog['content_sha256'],'Catalog no longer matches the accepted corpus'
        save(run/'prepared.json',prepared)
    print('WORKSPACE='+str(run),flush=True)
    shutil.copyfile(args.jar,run/'app.jar');cp=compile_verifier(root,run,args.jar)
    recovery=bool(args.recover_run);result_file=run/('recovery-result.json' if recovery else 'result.json')
    result=dict(verified=False,prepared=True,workspace=str(run),artifact_sha256=PIN,runner_sha256=sha(__file__),
        phase='prepared',mode='single-app-recovery' if recovery else 'full-pair-write-refresh',identity=identity,
        minimum_available_gib=5 if recovery else 8.5,available_before_start_gib=context.metrics.free_memory()/2**30,
        max_heap_per_jvm='3g',application_jvms_started=False,database_writes_performed=False,
        execution_started=False,
        database_primary_standby_switch_performed=False,commercial_gaussdb_acceptance_performed=False)
    source_directory=run/('recovery-sources' if recovery else ('prepare-sources' if args.prepare_only else 'execution-sources'))
    source_directory.mkdir(exist_ok=True)
    for name in [Path(__file__).name,'gaussdb_rehearsal_support.py']:shutil.copyfile(root/'tools'/name,source_directory/name)
    result['executed_source_directory']=str(source_directory)
    result['connection_identity_passed']=True;result['verifier_compiled']=True
    save(result_file,result)
    if args.prepare_only:
        context.assert_idle()
        assert context.target_snapshot()==prepared['target_before']
        assert context.python_snapshot()==prepared['source_before']
        result['read_only_preflight_passed']=True;result['verifier_compiled']=True
        save(result_file,result);print(json.dumps(dict(prepared=True,execution_started=False,available_gib=result['available_before_start_gib'],required_gib=8.5,workspace=str(run)),ensure_ascii=True));return
    if context.metrics.free_memory()<result['minimum_available_gib']*2**30 or shutil.disk_usage(root).free<12*2**30:
        result.update(phase='resource-blocked',not_run_reason='Available memory/disk below the predeclared start threshold')
        save(result_file,result);print(json.dumps(dict(execution_started=False,phase=result['phase'],workspace=str(run),available_gib=result['available_before_start_gib'],required_gib=result['minimum_available_gib']),ensure_ascii=True));return
    if not recovery:
        context.assert_idle();assert context.target_snapshot()==prepared['target_before'],'Prepared Java data changed; refused to reuse fixture'
    assert context.python_snapshot()==prepared['source_before'],'Python source changed after preparation'
    result['fixture_revalidated_before_execution']=True
    result['execution_revision_before']=context.revision()
    processes={};history=[];logs=[];resources=[];abort=[];samples=[];query_errors=[]
    finish=threading.Event();query_stop=threading.Event();readers=[]
    result.update(application_jvms_started=True,execution_started=True,phase='startup',submitted_jobs=[])
    save(result_file,result)
    environment={k:v for k,v in os.environ.items() if not k.startswith('LINEAGE_')}
    environment.update(LINEAGE_DB_BACKEND='gaussdb',LINEAGE_DB_URL=context.config['jdbc_url'],LINEAGE_DB_SCHEMA='lineage_java_test',
        LINEAGE_DB_TABLE_PREFIX='lineage_',LINEAGE_DB_USERNAME=context.config['username'],LINEAGE_DB_PASSWORD=context.config['password'],
        LINEAGE_UPLOAD_DIR=str(context.shared),LINEAGE_MAPPING_FILE='',LINEAGE_NAME_DICTIONARY_FILE='')
    def mark(phase):
        result['phase']=phase;save(result_file,result);print('PHASE='+phase,flush=True)
    def healthy():
        assert not abort,abort
        assert not query_errors,query_errors[:1]
        for name,p in list(processes.items()):assert p.poll() is None,name+' exited'
    def stop(name):
        process=processes.pop(name)
        if process.poll() is None:
            process.terminate()
            try:process.wait(timeout=20)
            except subprocess.TimeoutExpired:process.kill();process.wait(timeout=10)
    def start(name):
        port=context.http.port();assert port not in (8770,8769)
        log=(run/(name+'.log')).open('wb');logs.append(log)
        command=[str(JAVA/'java.exe'),'-Xms512m','-Xmx3g','-XX:+ExitOnOutOfMemoryError','-Dfile.encoding=UTF-8',
            '-Xlog:gc*:file='+name+'-gc.log:time,level,tags','-jar',str(run/'app.jar'),
            '--server.address=127.0.0.1','--server.port='+str(port),'--lineage.database.initialize-schema=false',
            '--lineage.cluster.refresh-interval-millis=1000']
        process=subprocess.Popen(command,cwd=run,env=environment,stdout=log,stderr=subprocess.STDOUT,creationflags=0x08000000)
        processes[name]=process;history.append(process);result.setdefault('processes',[]).append(dict(name=name,pid=process.pid,port=port));save(result_file,result)
        base='http://127.0.0.1:'+str(port)
        for _ in range(480):
            healthy()
            try:
                if context.http.request(base,'stats')[0]==200:return base
            except (OSError,ValueError):pass
            time.sleep(.5)
        raise AssertionError(name+' not ready')
    def expect(base,route,method='GET',body=None,code=200,headers=None):
        status,value,returned=context.http.request(base,route,method,body,headers)
        assert status==code,(route,status,str(value)[:600]);return value,returned
    def monitor():
        with (run/('recovery-resources.jsonl' if recovery else 'resources.jsonl')).open('w',encoding='utf-8') as stream:
            while not finish.wait(1):
                row=dict(time=time.time(),phase=result['phase'],available_memory=context.metrics.free_memory(),free_disk=shutil.disk_usage(root).free,
                    processes={name:context.metrics.rss(p.pid) for name,p in list(processes.items()) if p.poll() is None})
                resources.append(row);stream.write(json.dumps(row)+'\n');stream.flush()
                if row['available_memory']<1.5*2**30 or row['free_disk']<8*2**30:
                    abort.append('Memory/disk protection threshold reached')
                    for p in list(processes.values()):
                        if p.poll() is None:p.terminate()
                    return
    meter=threading.Thread(target=monitor,daemon=True);meter.start()
    def await_job(bases,identifier):
        deadline=time.monotonic()+1200;index=0;last_status=None
        while time.monotonic()<deadline:
            healthy();label=sorted(bases)[index%len(bases)];index+=1
            value,_=expect(bases[label],'import-jobs/'+identifier)
            status=value['status']
            if status!=last_status:print('JOB_STATUS='+status,flush=True);last_status=status
            if status in ('succeeded','failed'):
                assert status=='succeeded',str(value)[:1000];return value
            time.sleep(.5)
        raise AssertionError('Durable import job did not complete')
    def converge(bases,expected):
        started=time.monotonic();deadline=started+300
        while time.monotonic()<deadline:
            healthy();loaded=[loaded_revision(expect(base,'stats')[1]) for base in bases.values()]
            if all(v==loaded[0] for v in loaded) and loaded[0]['epoch']==expected['epoch'] and loaded[0]['revision']==expected['revision']:
                for base in bases.values():
                    assert expect(base,'stats?view=raw')[0]['documents']==1556
                    _,headers=expect(base,'nodes?view=mapped&kind=column&limit=50',headers={'X-Lineage-Epoch':expected['epoch'],'X-Lineage-Min-Revision':str(expected['revision'])})
                    assert headers.get('X-Lineage-Revision')==str(expected['revision'])
                return dict(revision=loaded[0],seconds=time.monotonic()-started)
            time.sleep(.3)
        raise AssertionError('Full writer/follower snapshots did not converge')
    def reader(label,base):
        routes=[(view,q,kind) for view in ['raw','mapped'] for q,kind in [('', 'empty'),('ID','english'),('\u8d26\u6237','chinese')]]
        index=0
        while not query_stop.is_set():
            view,q,kind=routes[index%len(routes)];index+=1;started=time.perf_counter();phase=result['phase']
            try:
                value,headers=expect(base,'nodes?view='+view+'&kind=column&limit=50&q='+quote(q))
                assert len(value['items'])<=50 and headers.get('X-Lineage-Epoch') and headers.get('X-Lineage-Revision')
                samples.append(dict(instance=label,route=view+':'+kind,phase=phase,ms=(time.perf_counter()-started)*1000,
                    epoch=headers['X-Lineage-Epoch'],revision=int(headers['X-Lineage-Revision']),sha256=canonical(value)))
            except Exception as error:query_errors.append(str(error).replace(context.config['password'],'<redacted>'));return
            query_stop.wait(.15)
    def submit(base,kind):
        body=json.loads((run/('request-'+kind+'.json')).read_text(encoding='utf-8'))
        result['database_writes_performed']=True;save(result_file,result)
        job,_=expect(base,'import-jobs?line='+quote(body['line']),'POST',body,202)
        result['submitted_jobs'].append(dict(kind=kind,id=job['id']));save(result_file,result);return job['id']
    def stop_readers():
        query_stop.set()
        for thread in readers:thread.join(timeout=10)
    error=None
    try:
        if recovery:
            bases={'recovery':start('recovery')};mark('wait-real-task-recovery')
            deadline=time.monotonic()+1200
            while context.active_jobs():
                healthy();assert time.monotonic()<deadline,'Durable task recovery timeout';time.sleep(1)
            current=context.target_snapshot();fixture=json.loads((run/'selected-document.json').read_text(encoding='utf-8'));identifier=fixture['id']
            assert current['catalog_sha256']==prepared['target_before']['catalog_sha256']
            assert {k:v for k,v in current['documents'].items() if k!=identifier}=={k:v for k,v in prepared['target_before']['documents'].items() if k!=identifier},'Other test data changed; refused to overwrite'
            if current!=prepared['target_before']:
                mark('restore-original');identifier=submit(bases['recovery'],'original');job=await_job(bases,identifier);converge(bases,job['result']['revision'])
        else:
            bases={'a':start('a'),'b':start('b')};baseline=loaded_revision(expect(bases['a'],'stats')[1])
            assert baseline['epoch']==result['execution_revision_before']['epoch'] and baseline['revision']==result['execution_revision_before']['revision']
            result['initial_convergence']=converge(bases,baseline);allowed={(baseline['epoch'],baseline['revision'])}
            for label,base in bases.items():
                for _ in range(2):
                    thread=threading.Thread(target=reader,args=(label,base),daemon=True);thread.start();readers.append(thread)
            result['operations']=[]
            for publisher,kind in [('a','modified'),('b','original')]:
                mark('update-and-refresh' if kind=='modified' else 'restore-and-refresh');started=time.monotonic()
                identifier=submit(bases[publisher],kind);job=await_job(bases,identifier)
                assert context.query('SELECT COUNT(*) FROM lineage_java_test.lineage_operation_publications WHERE operation_id=%s',(identifier,))==[(1,)]
                convergence=converge(bases,job['result']['revision']);allowed.add((job['result']['revision']['epoch'],job['result']['revision']['revision']))
                result['operations'].append(dict(publisher=publisher,kind=kind,job_id=identifier,elapsed_seconds=time.monotonic()-started,convergence=convergence));save(result_file,result)
            stop_readers();healthy();hashes=defaultdict(set)
            for row in samples:
                assert (row['epoch'],row['revision']) in allowed
                hashes[(row['epoch'],row['revision'],row['route'])].add(row['sha256'])
            assert all(len(v)==1 for v in hashes.values()),'Same publication produced different query bodies'
            cases=json.loads((root/'var/cluster-rehearsal-phase7-00l0vgm9/baseline-http.json').read_text(encoding='utf-8'))['cases']
            for base in bases.values():
                for case in cases:
                    value,_=expect(base,case['route'],code=case['status']);assert canonical(value)==case['sha256'],case['route']
            result['http_cases_per_instance']=len(cases)
            after=context.revision()
            assert after['epoch']==baseline['epoch'] and after['revision']==baseline['revision']+2
            assert after['document_revision']==result['execution_revision_before']['document_revision']+2
            result['final_database_revision']=after
        mark('core-data-restoration-check');assert context.target_snapshot()==prepared['target_before']
        assert not context.active_jobs();result['originals_and_catalog_restored']=True
        for name in list(processes):stop(name)
        mark('readonly-full-graph-verification');assert context.metrics.free_memory()>5*2**30
        with (run/('recovery-fingerprints.log' if recovery else 'fingerprints.log')).open('wb') as log:
            process=subprocess.Popen([str(JAVA/'java.exe'),'-Xms512m','-Xmx3g','-XX:+ExitOnOutOfMemoryError','-cp',cp,'GaussDbFingerprint',str(run/'graph-fingerprints.json')],cwd=run,stdin=subprocess.PIPE,stdout=log,stderr=subprocess.STDOUT,creationflags=0x08000000)
            processes['fingerprint']=process;history.append(process)
            process.communicate(input=json.dumps(context.config).encode(),timeout=600);assert process.returncode==0
            processes.pop('fingerprint')
        actual=json.loads((run/'graph-fingerprints.json').read_text(encoding='utf-8'))['graph_fingerprints']
        expected=json.loads((root/'var/cluster-rehearsal-opengauss-parity-f0c2wyxq/result.json').read_text(encoding='utf-8'))['graph_fingerprints']
        assert actual==expected;result.update(verified=True,all_eight_graph_fingerprints_equal=True,graph_fingerprints=actual)
        mark('complete')
    except BaseException as failure:
        error=failure;result['error']=str(failure).replace(context.config['password'],'<redacted>')
        result['traceback']=traceback.format_exc().replace(context.config['password'],'<redacted>');mark('failed')
    finally:
        query_stop.set()
        for name in list(processes):stop(name)
        stop_readers();finish.set();meter.join(timeout=5)
        for log in logs:log.close()
        try:
            result['python_after']=context.python_snapshot();result['python_unchanged']=result['python_after']==prepared['source_before']
            result['target_restored']=context.target_snapshot()==prepared['target_before'];result['active_jobs_after']=[row[0] for row in context.active_jobs()]
        except Exception as postcheck_error:
            result.update(python_unchanged=False,target_restored=False,active_jobs_after=['unknown'])
            result['postcheck_error']=str(postcheck_error).replace(context.config['password'],'<redacted>')
        result['all_test_jvms_stopped']=all(p.poll() is not None for p in history);result['resource_abort']=abort
        result['query_errors']=query_errors;result['queries']=len(samples)
        result['rss_peaks']={name:max((row['processes'].get(name) or {}).get('rss',0) for row in resources) for name in {name for row in resources for name in row['processes']}} if resources else {}
        result['combined_rss_peak']=max((sum((p or {}).get('rss',0) for p in row['processes'].values()) for row in resources),default=0)
        result['host_available_min']=min((row['available_memory'] for row in resources),default=0)
        result['requires_recovery']=not result['target_restored'] or bool(result['active_jobs_after'])
        result['verified'] &= result['python_unchanged'] and result['target_restored'] and result['all_test_jvms_stopped'] and not abort and not query_errors and not result['active_jobs_after']
        save(run/('recovery-samples.json' if recovery else 'samples.json'),samples);save(result_file,result)
        for path in run.glob('*.log'):assert context.config['password'] not in path.read_text(encoding='utf-8',errors='replace')
        print(json.dumps(dict(verified=result['verified'],workspace=str(run),requires_recovery=result['requires_recovery']),ensure_ascii=True),flush=True)
    if error is not None or not result['verified']:raise RuntimeError('Rehearsal failed; inspect sanitized evidence in '+str(run)) from None


if __name__=='__main__':main()
