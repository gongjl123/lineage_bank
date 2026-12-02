"""Guarded fixed-corpus read-only search component measurements with optional JFR."""
import argparse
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
import zipfile


def main():
    root=Path(__file__).resolve().parent.parent
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar',type=Path,required=True);parser.add_argument('--label',required=True)
    parser.add_argument('--count',type=int,default=24);parser.add_argument('--profile',action='store_true')
    args=parser.parse_args();assert 20<=args.count<=120 and args.label.replace('-','').isalnum()
    def module(name,file):
        spec=importlib.util.spec_from_file_location(name,root/file);m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m);return m
    common=module('search_common','tools/check-gaussdb-cluster.py');metrics=module('search_metrics','tools/check-http-full.py')
    assert metrics.free_memory()>5*2**30 and shutil.disk_usage(root).free>12*2**30
    assert not metrics.port_open(8770) and not metrics.port_open(8769)
    config=json.loads((root/'var/gaussdb-test/connection.json').read_text(encoding='utf-8'))
    assert config['jdbc_url']=='jdbc:postgresql://192.168.127.128:5432/regulation' and config['schema']=='lineage_java_test'
    run=Path(tempfile.mkdtemp(prefix='cluster-rehearsal-opengauss-search-'+args.label+'-',dir=root/'var')).resolve()
    shutil.copyfile(__file__,run/Path(__file__).name)
    result=dict(verified=False,label=args.label,artifact_sha256=common.sha(args.jar),runner_sha256=common.sha(__file__),
        workspace=str(run),max_heap='3g',database_writes_performed=False,database_primary_standby_switch_performed=False)
    common.save(run/'result.json',result);print('WORKSPACE='+str(run),flush=True)
    with zipfile.ZipFile(args.jar) as archive:
        for name in archive.namelist():
            if name.startswith(('BOOT-INF/classes/','BOOT-INF/lib/')) and not name.endswith('/'):
                target=(run/name).resolve();assert run in target.parents
                target.parent.mkdir(parents=True,exist_ok=True);target.write_bytes(archive.read(name))
    classes=run/'classes';classes.mkdir();cp=os.pathsep.join(str(run/p) for p in ['classes','BOOT-INF/classes','BOOT-INF/lib/*'])
    java=Path(r'C:\Program Files\Java\jdk-17\bin')
    sources=['GaussDbSearchRehearsal.java','SearchRehearsal.java','MemoryWriteRehearsal.java']
    for name in sources:shutil.copyfile(root/'tools'/name,run/name)
    with (run/'compile.log').open('wb') as log:
        subprocess.run([str(java/'javac.exe'),'--release','17','-encoding','UTF-8','-cp',cp,'-d',str(classes)]+[str(run/n) for n in sources],stdout=log,stderr=subprocess.STDOUT,check=True,timeout=90,creationflags=0x08000000)
    command=[str(java/'java.exe'),'-Xms512m','-Xmx3g','-XX:+ExitOnOutOfMemoryError','-Dfile.encoding=UTF-8','-Xlog:gc*:file=gc.log:time,level,tags']
    if args.profile:command.append('-XX:StartFlightRecording=filename=search.jfr,settings=profile,jdk.InitialEnvironmentVariable#enabled=false,jdk.InitialSystemProperty#enabled=false')
    command+=['-cp',cp,'GaussDbSearchRehearsal',str(run/'java-result.json'),str(args.count)]
    done=threading.Event();resources=[];abort=[]
    with (run/'java.log').open('wb') as log:
        process=subprocess.Popen(command,cwd=run,stdin=subprocess.PIPE,stdout=log,stderr=subprocess.STDOUT,creationflags=0x08000000)
        result['pid']=process.pid;common.save(run/'result.json',result)
        def monitor():
            with (run/'resources.jsonl').open('w',encoding='utf-8') as stream:
                while not done.wait(1):
                    row=dict(time=time.time(),available_memory=metrics.free_memory(),free_disk=shutil.disk_usage(root).free,rss=metrics.rss(process.pid))
                    resources.append(row);stream.write(json.dumps(row)+'\n');stream.flush()
                    if row['available_memory']<1.5*2**30 or row['free_disk']<8*2**30:
                        abort.append('Memory/disk guard reached');process.terminate();return
        meter=threading.Thread(target=monitor,daemon=True);meter.start()
        try:process.communicate(input=json.dumps(config).encode(),timeout=900)
        finally:
            if process.poll() is None:process.kill();process.wait(timeout=20)
            done.set();meter.join(timeout=5)
            result['all_test_jvms_stopped']=process.poll() is not None;result['resource_abort']=abort
            result['rss_peak']=max((r['rss']['rss'] for r in resources if r['rss']),default=0)
            result['host_available_min']=min((r['available_memory'] for r in resources),default=0)
            result['java_exit_code']=process.returncode;common.save(run/'result.json',result)
    assert process.returncode==0 and not abort,'Search probe failed; inspect '+str(run)
    measured=json.loads((run/'java-result.json').read_text(encoding='utf-8'))
    accepted=json.loads((root/'var/cluster-rehearsal-opengauss-parity-f0c2wyxq/result.json').read_text(encoding='utf-8'))
    assert measured['verified'] and measured['graph_fingerprints']==accepted['graph_fingerprints']
    for path in run.glob('*.log'):assert config['password'] not in path.read_text(encoding='utf-8',errors='replace')
    result.update(verified=True,measurements=measured['measurements'],compatibility=measured['compatibility'],
        graph_fingerprints=measured['graph_fingerprints'],settled_heap_bytes=measured['settled_heap_bytes'])
    common.save(run/'result.json',result);print(json.dumps(dict(verified=True,workspace=str(run)),ensure_ascii=True),flush=True)


if __name__=='__main__':main()
