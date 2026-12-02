"""Run the sampled batch-write experiment only after the full HTTP and data audit."""
import importlib.util,json,os,shutil,sys,time,uuid
from pathlib import Path
root=Path(sys.argv[1]).resolve();assert root.name=='lineage-gauss-container-20261106'
old=Path('/home/gjlgpt/lineage-container-budget-20261105-2138')
spec=importlib.util.spec_from_file_location('probe_meter',old/'tools/check-import-container-budget.py')
meter=importlib.util.module_from_spec(spec);spec.loader.exec_module(meter);command=meter.command;save=meter.save
assert json.loads((root/'audit/status.json').read_text())['phase']=='complete'
http=json.loads((root/'http/controller.json').read_text());assert not http['finalServerState']['Running']
assert meter.available_memory()>1536*1024**2 and shutil.disk_usage(root).free>2*1024**3
db=http['databaseContainerId'];assert json.loads(command(['docker','inspect',db]).stdout)[0]['State']['Running']
run=root/'batch-probe';run.mkdir()
args=['docker','create','--name','lineage-gauss-batch-'+uuid.uuid4().hex[:10],'--label','lineage.rehearsal=gauss-budget-probe',
 '--network','container:'+db,'--cpus','2','--memory','1g','--memory-swap','1g','--read-only','--restart','no',
 '--user',str(os.getuid())+':'+str(os.getgid()),'--tmpfs','/tmp:rw,exec,nosuid,nodev,mode=1777,size=64m',
 '--mount','type=bind,src='+str(old/'fixture')+',dst=/fixture,readonly','--mount','type=bind,src='+str(root/'probe-helper')+',dst=/helper,readonly',
 '--mount','type=bind,src='+str(old/'legacy-2g/unpacked')+',dst=/app,readonly',
 '--mount','type=bind,src='+str(root/'private/jdbc.json')+',dst=/jdbc.json,readonly','--mount','type=bind,src='+str(run)+',dst=/work',
 '--entrypoint','java',http['imageId'],'-Xms64m','-Xmx512m','-XX:ActiveProcessorCount=2','-XX:+ExitOnOutOfMemoryError','-Dfile.encoding=UTF-8',
 '-cp','/helper:/app/BOOT-INF/lib/*','com.icbc.val.infrastructure.lineage.repository.impl.GaussBatchRewriteProbe','/fixture','/work']
cid=command(args).stdout.strip();proof={'id':cid,'phase':'running','startedAt':time.time()};save(run/'controller.json',proof)
command(['docker','start',cid]);start=time.monotonic()
try:
 with (run/'resources.jsonl').open('w') as output:
  while True:
   state=json.loads(command(['docker','inspect',cid]).stdout)[0]['State']
   if not state['Running']:
    assert state['ExitCode']==0 and not state['OOMKilled'],state;break
   location,version=meter.cgroup_location(state['Pid']);sample=meter.cgroup_sample(location,version)
   output.write(json.dumps({'seconds':time.monotonic()-start,'resources':sample})+'\n');output.flush()
   if time.monotonic()-start>600:raise RuntimeError('Probe timeout')
   if meter.available_memory()<512*1024**2 or shutil.disk_usage(root).free<1024**3:raise RuntimeError('Probe resource guard')
   time.sleep(1)
 assert json.loads((run/'probe-result.json').read_text())['verified'];proof['phase']='complete'
except Exception as failure:proof.update(phase='failed',error=str(failure));raise
finally:
 state=json.loads(command(['docker','inspect',cid]).stdout)[0]['State']
 if state['Running']:command(['docker','stop','--time','20',cid])
 logs=command(['docker','logs',cid],check=False);(run/'probe.log').write_text(logs.stdout+logs.stderr)
 proof.update(seconds=time.monotonic()-start,finalState=json.loads(command(['docker','inspect',cid]).stdout)[0]['State'])
 save(run/'controller.json',proof)
