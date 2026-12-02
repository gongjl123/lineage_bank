"""Compare full/incremental writes in two newly created openGauss schemas; never clear user data."""
import argparse,json,os,subprocess,uuid,zipfile
from pathlib import Path
from urllib.parse import urlsplit
import psycopg
from psycopg import sql

p=argparse.ArgumentParser(description=__doc__);p.add_argument('--jar',type=Path,required=True);p.add_argument('--out',type=Path,required=True)
args=p.parse_args();root=Path(__file__).resolve().parents[1];run=args.out.resolve();run.mkdir(parents=True,exist_ok=False)
cfg=json.loads((root/'var/gaussdb-test/connection.json').read_text(encoding='utf-8-sig'));assert cfg['schema']=='lineage_java_test'
u=urlsplit(cfg['jdbc_url'][5:]);prefix='lineage_p21_'+uuid.uuid4().hex[:10];schemas=[prefix+'_inc',prefix+'_full']
with psycopg.connect(host=u.hostname,port=u.port,dbname=u.path.lstrip('/'),user=cfg['username'],password=cfg['password'],autocommit=True) as c:
    assert all(not c.execute('SELECT 1 FROM pg_namespace WHERE nspname=%s',(schema,)).fetchall() for schema in schemas)
    for schema in schemas:c.execute(sql.SQL('CREATE SCHEMA {}').format(sql.Identifier(schema)))
(run/'ownership.json').write_text(json.dumps(dict(created_by_this_run=True,schemas=schemas)),encoding='utf-8')
with zipfile.ZipFile(args.jar) as jar:
    for name in jar.namelist():
        if name.startswith(('BOOT-INF/classes/','BOOT-INF/lib/')) and not name.endswith('/'):
            dest=(run/name).resolve();assert run in dest.parents;dest.parent.mkdir(parents=True,exist_ok=True);dest.write_bytes(jar.read(name))
(run/'classes').mkdir();cp=os.pathsep.join(str(run/x) for x in ['classes','BOOT-INF/classes','BOOT-INF/lib/*']);java=Path('C:/Program Files/Java/jdk-17/bin')
env=os.environ.copy();env.update(LINEAGE_DB_URL=cfg['jdbc_url'],LINEAGE_DB_USERNAME=cfg['username'],LINEAGE_DB_PASSWORD=cfg['password'])
with (run/'rehearsal.log').open('wb') as log:
    subprocess.run([str(java/'javac.exe'),'-encoding','UTF-8','-cp',cp,'-d',str(run/'classes'),str(root/'tools/IncrementalStorageRehearsal.java')],check=True,stdout=log,stderr=subprocess.STDOUT,creationflags=0x08000000)
    process=subprocess.Popen([str(java/'java.exe'),'-Xms128m','-Xmx3g','-Dfile.encoding=UTF-8','-cp',cp,'IncrementalStorageRehearsal',
        str(root/'var/lineage.sqlite3'),*schemas,str(run/'result.json')],env=env,stdout=log,stderr=subprocess.STDOUT,creationflags=0x08000000)
    (run/'process.json').write_text(json.dumps(dict(pid=process.pid,schemas=schemas)),encoding='utf-8')
    print(json.dumps(dict(stage='running',pid=process.pid,schemas=schemas)),flush=True)
    try:
        code=process.wait(timeout=3600)
    except subprocess.TimeoutExpired:
        process.terminate();process.wait(timeout=30)
        raise
    assert code==0,'Rehearsal failed; inspect owned rehearsal.log'
print((run/'result.json').read_text(encoding='utf-8'),flush=True)
