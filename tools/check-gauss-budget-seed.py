"""Seed an owned isolated openGauss database using the fixed read-only fixture."""
import importlib.util,json,os,re,shutil,subprocess,sys,time,uuid
from pathlib import Path

root=Path(sys.argv[1]).resolve()
assert root in [Path('/home/gjlgpt')/name for name in ('lineage-gauss-container-20261106','lineage-gauss-rewrite-20261106')]
old=Path('/home/gjlgpt/lineage-container-budget-20261105-2138')
spec=importlib.util.spec_from_file_location('meter',old/'tools/check-import-container-budget.py')
meter=importlib.util.module_from_spec(spec);spec.loader.exec_module(meter)
run=root/'seed';run.mkdir()
for index in range(3):shutil.copyfile(root/('projection-'+str(index)+'.sql'),run/('projection-'+str(index)+'.sql'))
provision=json.loads((root/'provision.json').read_text());db=provision['databaseContainerId']
image='sha256:a003685ad68e19717785c27075f99d892b1e89b80e1bd73d5318bdeb6be3c4fa'
command=meter.command;save=meter.save
assert json.loads(command(['docker','inspect',db]).stdout)[0]['State']['Running']
args=['docker','create','--label','lineage.rehearsal=gauss-budget-seed','--name','lineage-gauss-seed-'+uuid.uuid4().hex[:10],
 '--network','container:'+db,'--cpus','2','--memory','1g','--memory-swap','1g','--read-only','--restart','no',
 '--user',str(os.getuid())+':'+str(os.getgid()),'--tmpfs','/tmp:rw,exec,nosuid,nodev,mode=1777,size=64m',
 '--mount','type=bind,src='+str(old/'fixture')+',dst=/fixture,readonly',
 '--mount','type=bind,src='+str(root/'helper')+',dst=/helper,readonly',
 '--mount','type=bind,src='+str(old/'legacy-2g/unpacked')+',dst=/app,readonly',
 '--mount','type=bind,src='+str(root/'private/jdbc.json')+',dst=/jdbc.json,readonly',
 '--mount','type=bind,src='+str(run)+',dst=/work','--entrypoint','java',image,
 '-Xms64m','-Xmx512m','-XX:ActiveProcessorCount=2','-XX:+ExitOnOutOfMemoryError','-Dfile.encoding=UTF-8',
 '-cp','/helper:/app/BOOT-INF/lib/*','GaussBudgetFixture','/fixture','/jdbc.json','/work']
cid=command(args).stdout.strip();result={'seedContainerId':cid,'databaseContainerId':db,'phase':'running','startedAt':time.time()}
save(root/'seed-controller.json',result);command(['docker','start',cid]);started=time.monotonic()
try:
 with (root/'seed-resources.jsonl').open('w') as log:
  while True:
   state=json.loads(command(['docker','inspect',cid]).stdout)[0]
   row={'seconds':time.monotonic()-started,'freeDiskBytes':shutil.disk_usage(root).free,'availableMemory':meter.available_memory(),'containers':{}}
   for identifier in [cid,db]:
    x=json.loads(command(['docker','inspect',identifier]).stdout)[0]
    if x['State']['Running']:
     path,version=meter.cgroup_location(x['State']['Pid']);row['containers'][identifier]=meter.cgroup_sample(path,version)
   log.write(json.dumps(row)+'\n');log.flush()
   if not state['State']['Running']:
    assert state['State']['ExitCode']==0 and not state['State']['OOMKilled'],state['State'];break
   if row['freeDiskBytes']<3*1024**3 or row['availableMemory']<512*1024**2:raise RuntimeError('Host resource guard')
   if row['seconds']>2400:raise RuntimeError('Seed deadline exceeded')
   time.sleep(2)
 assert json.loads((run/'seed-result.json').read_text())['verified']
 result['phase']='complete'
except Exception as failure:
 result.update(phase='failed',error=str(failure));raise
finally:
 state=json.loads(command(['docker','inspect',cid]).stdout)[0]['State']
 if state['Running']:command(['docker','stop','--time','20',cid])
 logs=command(['docker','logs',cid],check=False);(run/'seed.log').write_text(logs.stdout+logs.stderr)
 result['state']=json.loads(command(['docker','inspect',cid]).stdout)[0]['State'];result['seconds']=time.monotonic()-started
 save(root/'seed-controller.json',result)
