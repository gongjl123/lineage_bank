"""Audit the complete isolated openGauss HTTP publication against fixed semantic references."""
import importlib.util,json,os,shutil,sys,time,uuid
from pathlib import Path

root=Path(sys.argv[1]).resolve()
assert root in [Path('/home/gjlgpt')/name for name in ('lineage-gauss-container-20261106','lineage-gauss-rewrite-20261106')]
old=Path('/home/gjlgpt/lineage-container-budget-20261105-2138')
def module(name,path):
 spec=importlib.util.spec_from_file_location(name,path);value=importlib.util.module_from_spec(spec);spec.loader.exec_module(value);return value
meter=module('audit_meter',old/'tools/check-import-container-budget.py');command=meter.command;save=meter.save
http=json.loads((root/'http/controller.json').read_text());assert http['httpWorkflowVerified'] and http['phase']=='http-complete-awaiting-audit'
assert not http['finalServerState']['Running']
db=http['databaseContainerId'];state=json.loads(command(['docker','inspect',db]).stdout)[0]
assert state['State']['Running'] and state['Config']['Labels']['lineage.rehearsal']=='gauss-budget'
assert shutil.disk_usage(root).free>2*1024**3
run=root/'audit';run.mkdir();save(run/'status.json',{'phase':'export','startedAt':time.time()})
args=['docker','create','--name','lineage-gauss-audit-'+uuid.uuid4().hex[:10],'--label','lineage.rehearsal=gauss-budget-audit',
 '--network','container:'+db,'--cpus','2','--memory','1g','--memory-swap','1g','--read-only','--restart','no',
 '--user',str(os.getuid())+':'+str(os.getgid()),'--tmpfs','/tmp:rw,exec,nosuid,nodev,mode=1777,size=64m',
 '--mount','type=bind,src='+str(old/'fixture')+',dst=/fixture,readonly','--mount','type=bind,src='+str(root/'helper')+',dst=/helper,readonly',
 '--mount','type=bind,src='+str(old/'legacy-2g/unpacked')+',dst=/app,readonly',
 '--mount','type=bind,src='+str(root/'private/jdbc.json')+',dst=/jdbc.json,readonly','--mount','type=bind,src='+str(run)+',dst=/work',
 '--entrypoint','java',http['imageId'],'-Xms64m','-Xmx512m','-XX:ActiveProcessorCount=2','-XX:+ExitOnOutOfMemoryError','-Dfile.encoding=UTF-8',
 '-cp','/helper:/app/BOOT-INF/lib/*','GaussBudgetAuditExport','/fixture','/work']
cid=command(args).stdout.strip();save(run/'container.json',{'id':cid});command(['docker','start',cid]);started=time.monotonic()
try:
 while True:
  state=json.loads(command(['docker','inspect',cid]).stdout)[0]['State']
  if not state['Running']:
   assert state['ExitCode']==0 and not state['OOMKilled'],state;break
  if shutil.disk_usage(root).free<1024**3 or meter.available_memory()<512*1024**2:raise RuntimeError('Audit resource guard')
  if time.monotonic()-started>1800:raise RuntimeError('Audit export timeout')
  time.sleep(2)
finally:
 state=json.loads(command(['docker','inspect',cid]).stdout)[0]['State']
 if state['Running']:command(['docker','stop','--time','20',cid])
 logs=command(['docker','logs',cid],check=False);(run/'export.log').write_text(logs.stdout+logs.stderr)
assert json.loads((run/'export-result.json').read_text())['verified']
archive=run/'tables.jsonl.gz'
save(run/'transfer.json',{'path':str(archive),'bytes':archive.stat().st_size,'sha256':meter.digest(archive)})
save(run/'status.json',{'phase':'awaiting-local-verification','exportSeconds':time.monotonic()-started,
 'source':'isolated openGauss; full read-only JDBC export and separate source FK checks'})
