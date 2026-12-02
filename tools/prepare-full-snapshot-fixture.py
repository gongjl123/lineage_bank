"""SELECT-only capture into an isolated SQLite mirror for paired JVM import measurements.

The original database is never initialized or written. Both variants use the same mirror,
catalog, input bytes and JVM settings; results are not GaussDB throughput/capacity claims.
"""
import argparse
import datetime
import hashlib
import json
from pathlib import Path
import shutil
import sqlite3
import time
from urllib.parse import urlsplit
import psycopg
from psycopg import sql

ROOT=Path(__file__).resolve().parents[1]

def sha(path):
    digest=hashlib.sha256()
    with path.open('rb') as stream:
        for data in iter(lambda:stream.read(1024*1024),b''):digest.update(data)
    return digest.hexdigest()

def value(item):
    if isinstance(item,memoryview):return bytes(item)
    if isinstance(item,datetime.datetime):
        if item.tzinfo is None:item=item.replace(tzinfo=datetime.timezone.utc)
        return int(item.timestamp()*1000)
    if isinstance(item,bool):return int(item)
    return item

def changed(original):
    document=json.loads(original.decode('utf-8-sig'));paths=0
    def path(text):
        first,*tail=text.split('-',1)
        return first+'_P5'+('-'+tail[0] if tail else '')
    for derivation in document.get('derivations',[]):
        for index,source in enumerate(derivation.get('sources',[])):
            if isinstance(source,dict):
                source['path']=path(source['path']);paths+=1
            elif isinstance(source,str) and source.startswith('<') and '>' in source:
                end=source.index('>');derivation['sources'][index]='<'+path(source[1:end])+source[end:];paths+=1
        logic=derivation.get('transform_logic',{})
        derivation['transform_logic']={path(key):entry for key,entry in logic.items()}
    if paths==0 and not any(row.get('transform_logic') for row in document.get('derivations',[])):
        document['script_name']=document.get('script_name','')+' [P5 snapshot]'
    return json.dumps(document,ensure_ascii=False,separators=(',',':')).encode(),paths

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--config',type=Path,required=True)
    parser.add_argument('--sqlite-template',type=Path,required=True)
    parser.add_argument('--baseline-jar',type=Path,required=True)
    parser.add_argument('--out',type=Path,required=True)
    args=parser.parse_args();out=args.out.resolve();out.mkdir(parents=True,exist_ok=True)
    assert out.is_relative_to(ROOT/'var'), 'Keep private fixtures inside the ignored var directory'
    database=out/'source.sqlite3';assert not database.exists(),'Do not overwrite an existing fixture'
    config=json.loads(args.config.read_text(encoding='utf-8-sig'));endpoint=urlsplit(config['jdbc_url'][5:])
    assert config['schema']=='lineage_java_test' and endpoint.path=='/regulation'
    assert args.sqlite_template.is_file() and args.baseline_jar.is_file()
    with sqlite3.connect(args.sqlite_template.resolve().as_uri()+'?mode=ro',uri=True) as source,sqlite3.connect(database) as target:
        source.backup(target)
    target=sqlite3.connect(database);target.execute('PRAGMA foreign_keys=OFF')
    target.execute('PRAGMA journal_mode=OFF');target.execute('PRAGMA synchronous=OFF')
    target.execute('PRAGMA cache_size=-16384');target.commit()
    copied={};started=time.monotonic()
    with psycopg.connect(host=endpoint.hostname,port=endpoint.port,dbname=endpoint.path[1:],
            user=config['username'],password=config['password'],connect_timeout=10,
            application_name='lineage-paired-fixture-select-only') as connection:
        connection.read_only=True;connection.isolation_level=psycopg.IsolationLevel.REPEATABLE_READ
        with connection.cursor() as cursor:
            cursor.execute(sql.SQL('SELECT * FROM {} WHERE id=1').format(sql.Identifier(config['schema'],'lineage_data_state')))
            state=dict(zip([column.name for column in cursor.description],cursor.fetchone()))
            cursor.execute("SELECT table_name FROM information_schema.tables WHERE table_schema=%s AND table_type='BASE TABLE'",(config['schema'],))
            names=sorted(row[0] for row in cursor.fetchall() if row[0].startswith('lineage_'))
            assert set(names)=={row[0] for row in target.execute("SELECT name FROM sqlite_master WHERE type='table'") if row[0].startswith('lineage_')}
            cursor.execute(sql.SQL('SELECT version FROM {}').format(sql.Identifier(config['schema'],'lineage_schema_version')));assert cursor.fetchall()==[(12,)]
        for ordinal,name in enumerate(names):
            target.execute('DELETE FROM "'+name+'"')
            columns=[row[1] for row in target.execute('PRAGMA table_info("'+name+'")')]
            statement='INSERT INTO "'+name+'" ('+','.join('"'+column+'"' for column in columns)+') VALUES ('+','.join('?' for _ in columns)+')'
            count=0
            with connection.cursor(name='fixture_table_'+str(ordinal)) as cursor:
                cursor.itersize=16
                cursor.execute(sql.SQL('SELECT {} FROM {}').format(sql.SQL(',').join(map(sql.Identifier,columns)),sql.Identifier(config['schema'],name)))
                batch=[];batch_bytes=0
                for row in cursor:
                    normalized=tuple(value(cell) for cell in row);batch.append(normalized)
                    batch_bytes+=sum(len(cell) for cell in normalized if isinstance(cell,(bytes,str)))
                    if len(batch)>=128 or batch_bytes>=4*1024*1024:
                        target.executemany(statement,batch);count+=len(batch);batch=[];batch_bytes=0
                if batch:target.executemany(statement,batch);count+=len(batch)
            target.commit();copied[name]=count
            print(json.dumps(dict(phase='mirror',table=name,rows=count)),flush=True)
        documents=[];rawdir=out/'raw';changedir=out/'full-change';rawdir.mkdir();changedir.mkdir()
        with connection.cursor(name='fixture_original_json') as cursor:
            cursor.itersize=8
            cursor.execute(sql.SQL('SELECT d.id,d.line,d.filename,d.hash,d.application,d.import_schema,p.data FROM {} d JOIN {} p ON p.key=d.original_key ORDER BY d.id').format(
                sql.Identifier(config['schema'],'lineage_documents'),sql.Identifier(config['schema'],'lineage_payloads')))
            for index,row in enumerate(cursor):
                identifier,line,filename,current_hash,application,schema,data=row;raw=bytes(data)
                assert len(raw)<=64*1024*1024,'The paired workload exceeds the existing per-file limit'
                path=rawdir/(str(index)+'.json');path.write_bytes(raw)
                modified,paths=changed(raw);newpath=changedir/(str(index)+'.json');newpath.write_bytes(modified)
                documents.append(dict(id=identifier,line=line,filename=filename,hash=current_hash,application=application,schema=schema,
                    catalogVersion=state['catalog_version'],path=path.relative_to(out).as_posix(),bytes=len(raw),sha256=sha(path),
                    changedPath=newpath.relative_to(out).as_posix(),changedBytes=len(modified),changedSha256=sha(newpath),relationPathsChanged=paths))
        with connection.cursor() as cursor:
            cursor.execute(sql.SQL('SELECT payload FROM {} WHERE kind=\'storage\' AND id=\'default\'').format(sql.Identifier(config['schema'],'lineage_shared_records')))
            identity=json.loads(cursor.fetchone()[0])['identity']
    # Coordination belongs to this private mirror, never to the original application.
    target.execute("UPDATE lineage_write_coordination SET owner='',lease_until=0,fence=fence+1")
    target.execute("DELETE FROM lineage_shared_records WHERE kind<>'storage'")
    target.execute('DELETE FROM lineage_operation_publications');target.execute('DELETE FROM lineage_shared_record_locks')
    target.commit();assert target.execute('PRAGMA foreign_key_check').fetchall()==[]
    assert target.execute('PRAGMA integrity_check').fetchall()==[('ok',)]
    target.execute('ANALYZE');target.commit();target.execute('PRAGMA journal_mode=DELETE');target.close()
    shutil.copyfile(args.baseline_jar,out/'baseline.jar')
    uploads=out/'uploads';uploads.mkdir();(uploads/'.lineage-storage-id').write_text(identity,encoding='utf8')
    manifest=dict(status='passed',sourceState=state,documents=documents,tableRows=copied,
        sqliteBytes=database.stat().st_size,baselineJarSha256=sha(out/'baseline.jar'),sourceDatabaseWrites=False,
        captureSeconds=round(time.monotonic()-started,2),workloadScope='All files supplied. Full-change renames every source path and matching logic path; graph topology is preserved.',
        relationPathsChanged=sum(row['relationPathsChanged'] for row in documents),
        filesWithoutSourceRelations=sum(row['relationPathsChanged']==0 for row in documents))
    (out/'fixture.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2,default=str),encoding='utf8')
    print(json.dumps(dict(status='passed',documents=len(documents),sqliteBytes=manifest['sqliteBytes'],relationPathsChanged=manifest['relationPathsChanged'],sourceDatabaseWrites=False)),flush=True)

if __name__=='__main__':main()
