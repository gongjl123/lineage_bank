"""Restart the new app on the owned large rehearsal schema and update one real JSON via HTTP."""
import argparse,hashlib,json,os,socket,subprocess,time
from pathlib import Path
from urllib.parse import urlsplit
from urllib.request import Request,urlopen
import psycopg
from psycopg import sql

p=argparse.ArgumentParser(description=__doc__);p.add_argument('--jar',type=Path,required=True);p.add_argument('--rehearsal',type=Path,required=True)
args=p.parse_args();root=Path(__file__).resolve().parents[1];run=args.rehearsal.resolve();owned=json.loads((run/'ownership.json').read_text())
assert owned['created_by_this_run'];schema=owned['schemas'][0];assert schema.startswith('lineage_p21_') and schema.endswith('_inc')
assert json.loads((run/'result.json').read_text())['status']=='passed'
cfg=json.loads((root/'var/gaussdb-test/connection.json').read_text(encoding='utf-8-sig'));u=urlsplit(cfg['jdbc_url'][5:])
def database():return psycopg.connect(host=u.hostname,port=u.port,dbname=u.path.lstrip('/'),user=cfg['username'],password=cfg['password'],connect_timeout=5)
def documents():
    with database() as c:
        c.execute('SET TRANSACTION READ ONLY')
        return {row[0]:row[1:] for row in c.execute(sql.SQL('SELECT id,hash,ctid::text,xmin::text FROM {}.lineage_documents ORDER BY id').format(sql.Identifier(schema)))}
before=documents();assert len(before)==1555
with database() as c:
    c.execute('SET TRANSACTION READ ONLY')
    id,line,filename,data=c.execute(sql.SQL('SELECT d.id,d.line,d.filename,p.data FROM {}.lineage_documents d JOIN {}.lineage_payloads p ON p.key=d.original_key ORDER BY d.id LIMIT 1').format(sql.Identifier(schema),sql.Identifier(schema))).fetchone()
original=json.loads(bytes(data));changed=False
for derivation in original.get('derivations',[]):
    for logic in derivation.get('transform_logic',{}).values():
        if isinstance(logic,dict) and isinstance(logic.get('sql_fragment'),str) and logic['sql_fragment'].strip():
            logic['sql_fragment']+=' /* incremental HTTP verification */';changed=True;break
    if changed:break
assert changed,'Need a real SQL fragment in the selected fixture'
payload=json.dumps(original,ensure_ascii=False)
with socket.socket() as sock:sock.bind(('127.0.0.1',0));port=sock.getsockname()[1]
env=os.environ.copy();env.update(LINEAGE_DB_BACKEND='gaussdb',LINEAGE_DB_URL=cfg['jdbc_url'],LINEAGE_DB_USERNAME=cfg['username'],LINEAGE_DB_PASSWORD=cfg['password'],
    LINEAGE_DB_SCHEMA=schema,LINEAGE_DB_TABLE_PREFIX='lineage_',LINEAGE_INITIALIZE_SCHEMA='false',LINEAGE_DQC_ENABLED='false',
    LINEAGE_UPLOAD_DIR=str(run/'http-uploads'),LINEAGE_MAPPING_FILE='',LINEAGE_NAME_DICTIONARY_FILE='',LINEAGE_API_BASE='/lineage-service')
def api(path,body=None):
    req=Request('http://127.0.0.1:'+str(port)+'/lineage-service/'+path,data=None if body is None else json.dumps(body).encode(),headers={'Content-Type':'application/json'})
    with urlopen(req,timeout=20) as response:
        value=json.load(response);assert value['code']=='0',value;return value['result']
worker=None
try:
    with (run/'http-large.log').open('wb') as log:
        worker=subprocess.Popen(['C:/Program Files/Java/jdk-17/bin/java.exe','-Xms128m','-Xmx3g','-Dfile.encoding=UTF-8','-jar',str(args.jar.resolve()),
            '--server.address=127.0.0.1','--server.port='+str(port)],cwd=run,env=env,stdout=log,stderr=subprocess.STDOUT,creationflags=0x08000000)
    print(json.dumps(dict(stage='starting',pid=worker.pid,port=port,schema=schema)),flush=True)
    started=time.monotonic()
    while time.monotonic()-started<240:
        assert worker.poll() is None,'Large fixture application exited during startup'
        try:
            if isinstance(api('stats')['documents'], int):break
        except OSError:pass
        time.sleep(.5)
    else:raise AssertionError('Large fixture app not ready')
    assert api('stats')['documents']==1555
    assert documents()==before,'Startup rewrote documents'
    job=api('import-jobs',dict(line=line,documents=[dict(filename=filename,content=payload)]));job_id=job['id']
    phases=[];started=time.monotonic();last_report=-1
    while time.monotonic()-started<360:
        status=api('import-jobs/'+job_id);phase={k:status.get(k) for k in ['phase','phase_processed','phase_total','status']}
        if not phases or phase!=phases[-1]:phases.append(phase)
        if int(time.monotonic()-started)//10!=last_report:
            last_report=int(time.monotonic()-started)//10;print(json.dumps(phase),flush=True)
        if status['status'] in ['failed','succeeded']:break
        time.sleep(.15)
    assert status['status']=='succeeded',status
    report=status['result'];assert report['updated']==1 and report['added']==0,report
    after=documents();assert after.keys()==before.keys()
    unchanged=sum(after[k]==v for k,v in before.items());assert unchanged==1554
    assert after[id][0]==hashlib.sha256(payload.encode()).hexdigest()
    repeat=api('import',dict(line=line,documents=[dict(filename=filename,content=payload)]))
    assert repeat['unchanged']==1 and repeat['changed']==0 and not repeat['graph_rebuilt']
    assert documents()==after
    assert isinstance(api('stats')['documents'], int)
    result=dict(status='passed',schema=schema,documents=1555,updated=1,unchanged_documents_not_rewritten=unchanged,
        submitted_content_sha256_preserved=True,reimport_skipped=True,job=status,observed_phases=phases,max_heap='3g')
    (run/'http-result.json').write_text(json.dumps(result,ensure_ascii=False,indent=2),encoding='utf-8')
    print(json.dumps({k:v for k,v in result.items() if k not in ['job','observed_phases']},ensure_ascii=False),flush=True)
finally:
    if worker is not None and worker.poll() is None:worker.terminate();worker.wait(timeout=30)
