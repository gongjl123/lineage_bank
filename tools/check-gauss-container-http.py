"""Real Spring HTTP baseline with a separately owned openGauss Docker database."""
import importlib.util,json,os,re,shutil,subprocess,sys,time,uuid
from pathlib import Path

root=Path(sys.argv[1]).resolve()
assert root in [Path('/home/gjlgpt')/name for name in ('lineage-gauss-container-20261106','lineage-gauss-rewrite-20261106')]
rewrite_batches=root.name=='lineage-gauss-rewrite-20261106'
old=Path('/home/gjlgpt/lineage-container-budget-20261105-2138')
spec=importlib.util.spec_from_file_location('meter',old/'tools/check-import-container-budget.py')
meter=importlib.util.module_from_spec(spec);spec.loader.exec_module(meter)
command=meter.command;save=meter.save
assert json.loads((root/'seed/seed-result.json').read_text())['verified']
assert json.loads((root/'seed-controller.json').read_text())['phase']=='complete'
assert meter.available_memory()>4*1024**3 and shutil.disk_usage(root).free>10*1024**3
provision=json.loads((root/'provision.json').read_text());db=provision['databaseContainerId']
database=json.loads(command(['docker','inspect',db]).stdout)[0]
assert database['State']['Running'] and not database['HostConfig']['Privileged'] and database['HostConfig']['NetworkMode']=='none'
secret=json.loads((root/'private/jdbc.json').read_text());assert secret['schema']=='lineage_budget'
run=root/'http';run.mkdir();client=run/'client';client.mkdir()
shutil.copytree(old/'fixture/uploads',run/'uploads')
jar=root/'app.jar';assert meter.digest(jar)=='2ed384ade6e7fc4f65c7accbc959830731de3c3093ccecb566b7e24e26dcc6e0'
image='sha256:a003685ad68e19717785c27075f99d892b1e89b80e1bd73d5318bdeb6be3c4fa'
environment={
 'LINEAGE_PORT':'8770','LINEAGE_DB_BACKEND':'gaussdb','LINEAGE_DB_URL':secret['url']+'?ApplicationName=lineage-http-baseline'+('&reWriteBatchedInserts=true' if rewrite_batches else ''),
 'LINEAGE_DB_SCHEMA':secret['schema'],'LINEAGE_DB_TABLE_PREFIX':'lineage_','LINEAGE_DB_USERNAME':secret['username'],
 'LINEAGE_INITIALIZE_SCHEMA':'false','LINEAGE_UPLOAD_DIR':'/work/uploads','LINEAGE_DQC_ENABLED':'false',
 'LINEAGE_MAPPING_FILE':'','LINEAGE_NAME_DICTIONARY_FILE':'','LINEAGE_QUERY_MODE':'on-demand','LINEAGE_PUBLICATION_ENGINE':'legacy',
 'LINEAGE_PUBLICATION_MAX_CALCULATION_SECONDS':'2400','LINEAGE_PUBLICATION_WORK_DIRECTORY':'/work/publication-work'}
envfile=root/'private/application.env';envfile.write_text(''.join(k+'='+v+'\n' for k,v in environment.items())+'LINEAGE_DB_PASSWORD='+secret['password']+'\n');envfile.chmod(0o600)
args=['docker','create','--name','lineage-gauss-http-'+uuid.uuid4().hex[:10],'--label','lineage.rehearsal=gauss-budget-http',
 '--network','container:'+db,'--cpus','4','--memory','3g','--memory-swap','3g','--restart','no','--read-only',
 '--user',str(os.getuid())+':'+str(os.getgid()),'--workdir','/work','--tmpfs','/tmp:rw,exec,nosuid,nodev,mode=1777,size=64m',
 '--env-file',str(envfile),'--mount','type=bind,src='+str(run)+',dst=/work',
 '--mount','type=bind,src='+str(jar)+',dst=/app.jar,readonly','--entrypoint','java',image,
 '-Xms256m','-Xmx2g','-XX:ActiveProcessorCount=4','-XX:+ExitOnOutOfMemoryError','-Dfile.encoding=UTF-8',
 '-Xlog:gc*:file=/work/gc.log:time,level,tags','-jar','/app.jar','--server.address=127.0.0.1']
server=command(args).stdout.strip()
client_args=['docker','create','--label','lineage.rehearsal=gauss-budget-http-client','--network','container:'+db,
 '--cpus','1','--memory','256m','--memory-swap','256m','--restart','no','--read-only','--user',str(os.getuid())+':'+str(os.getgid()),
 '--tmpfs','/tmp:rw,exec,nosuid,nodev,mode=1777,size=32m',
 '--mount','type=bind,src='+str(old/'fixture')+',dst=/fixture,readonly',
 '--mount','type=bind,src='+str(root/'helper')+',dst=/helper,readonly',
 '--mount','type=bind,src='+str(old/'legacy-2g/unpacked')+',dst=/app,readonly',
 '--mount','type=bind,src='+str(root/'private/jdbc.json')+',dst=/jdbc.json,readonly',
 '--mount','type=bind,src='+str(client)+',dst=/client','--entrypoint','java',image,
 '-Xms32m','-Xmx128m','-XX:ActiveProcessorCount=1','-Dfile.encoding=UTF-8','-cp','/helper:/app/BOOT-INF/lib/*',
 'GaussHttpBudgetClient','/fixture','/client','table:YBT.T_EAST_YBT_BHYXYZB']
proof={'phase':'starting','serverId':server,'databaseContainerId':db,'imageId':image,'jarSha256':meter.digest(jar),
 'fixtureSha256':meter.digest(old/'fixture/fixture.json'),'environment':environment,'clientIds':[],
 'applicationMemory':3*1024**3,'applicationHeap':2*1024**3,'applicationCpu':4,
 'databaseMemory':3*1024**3,'databaseCpu':2,'startedAt':time.time(),'businessDatabaseWrites':False,
 'sourceState':['3d2adba8-bd58-42f4-ac1d-3597f9e32345',50,26,24],
 'reWriteBatchedInserts':rewrite_batches,'pairedBaselineRoot':'/home/gjlgpt/lineage-gauss-container-20261106' if rewrite_batches else None}
save(run/'controller.json',proof);command(['docker','start',server]);started=time.monotonic();rss_peak=0;work_peak=0;diagnostic_taken=False
try:
 active=command(client_args+['smoke']).stdout.strip();proof['clientIds'].append(active);command(['docker','start',active]);proof['phase']='smoke';save(run/'controller.json',proof)
 with (run/'resources.jsonl').open('w') as output:
  while True:
   server_state=json.loads(command(['docker','inspect',server]).stdout)[0]
   client_state=json.loads(command(['docker','inspect',active]).stdout)[0]
   row={'seconds':time.monotonic()-started,'availableMemory':meter.available_memory(),'freeDiskBytes':shutil.disk_usage(root).free,'containers':{}}
   for identifier in [server,db,active]:
    value=json.loads(command(['docker','inspect',identifier]).stdout)[0]
    if identifier in (server,db):assert value['State']['Running'],value['State']
    if value['State']['Running']:
     pid=value['State']['Pid'];location,version=meter.cgroup_location(pid)
     sample=meter.cgroup_sample(location,version);sample['cpuLimits']=meter.cpu_limits(pid,4 if identifier==server else 2 if identifier==db else 1)
     assert sample['memory.limit_in_bytes']==(256*1024**2 if identifier==active else 3*1024**3)
     assert sample['memory.memsw.limit_in_bytes']==sample['memory.limit_in_bytes']
     row['containers'][identifier]=sample
     if identifier==server:
      found=re.search(r'VmHWM:\s+(\d+) kB',Path('/proc/'+str(pid)+'/status').read_text())
      if found:rss_peak=max(rss_peak,int(found[1])*1024)
   workspace=0
   for path in (run/'publication-work').rglob('*'):
    try:
     if path.is_file():workspace+=path.stat().st_size
    except FileNotFoundError:pass
   row['preparationWorkspaceBytes']=workspace;work_peak=max(work_peak,workspace)
   output.write(json.dumps(row)+'\n');output.flush()
   progress=client/'http-progress.json'
   if progress.exists() and not diagnostic_taken:
    current=json.loads(progress.read_text())
    if current['phase']=='next-session-check' and time.time()*1000-current['timeMillis']>20000:
     diagnostic_taken=True;diagnostic=command(['docker','exec',server,'/opt/java/openjdk/bin/jcmd','-J-Xmx32m','1','Thread.print'],check=False)
     (run/'waiting-thread-dump.txt').write_text(diagnostic.stdout+diagnostic.stderr)
   if not client_state['State']['Running']:
    assert client_state['State']['ExitCode']==0 and not client_state['State']['OOMKilled'],client_state['State']
    if proof['phase']=='smoke':
     assert json.loads((client/'http-smoke.json').read_text())['verified']
     # The smoke client and workload each keep their own sampler result.
     for name in ('database-activity.jsonl','database-activity-result.json'):
      f=client/name
      if f.exists():f.rename(client/('smoke-'+name))
     active=command(client_args).stdout.strip();proof['clientIds'].append(active);command(['docker','start',active])
     proof['phase']='importing-four-lines';save(run/'controller.json',proof)
    else:
     assert json.loads((client/'http-result.json').read_text())['verified'];break
   if row['availableMemory']<512*1024**2 or row['freeDiskBytes']<3*1024**3:raise RuntimeError('Host resource guard')
   if row['seconds']>100*60:raise RuntimeError('HTTP deadline exceeded')
   time.sleep(1)
 proof['phase']='http-complete-awaiting-audit';proof['httpWorkflowVerified']=True
except Exception as failure:
 proof.update(phase='failed',error=str(failure));raise
finally:
 for identifier in proof['clientIds']+[server]:
  state=json.loads(command(['docker','inspect',identifier]).stdout)[0]['State']
  if state['Running']:command(['docker','stop','--time','180' if identifier==server else '20',identifier])
  logs=command(['docker','logs',identifier],check=False)
  text=(logs.stdout+logs.stderr).replace(secret['password'],'<redacted>')
  (run/('server.log' if identifier==server else identifier[:12]+'.log')).write_text(text)
 proof.update(seconds=time.monotonic()-started,rssPeak=rss_peak,preparationWorkspacePeak=work_peak,
  finalServerState=json.loads(command(['docker','inspect',server]).stdout)[0]['State'])
 save(run/'controller.json',proof)
