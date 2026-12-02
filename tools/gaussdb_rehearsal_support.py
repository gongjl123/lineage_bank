"""Read-only identity, fixtures and content checks for the owned local Java test schema."""
from collections import Counter
import hashlib
import importlib.util
import json
from pathlib import Path
from urllib.parse import urlsplit
import zlib
import psycopg
from psycopg import sql


def canonical(value):
    return hashlib.sha256(json.dumps(value,ensure_ascii=False,sort_keys=True,separators=(',',':')).encode()).hexdigest()


def save(path,value):
    temporary=path.with_suffix(path.suffix+'.tmp')
    temporary.write_text(json.dumps(value,ensure_ascii=False,indent=2),encoding='utf-8');temporary.replace(path)


def sha(path):
    digest=hashlib.sha256()
    with Path(path).open('rb') as stream:
        for block in iter(lambda:stream.read(4*1024*1024),b''):digest.update(block)
    return digest.hexdigest()


class TestContext:
    def __init__(self,root):
        self.root=root
        self.config=json.loads((root/'var/gaussdb-test/connection.json').read_text(encoding='utf-8'))
        self.endpoint=urlsplit(self.config['jdbc_url'][5:])
        assert self.config['jdbc_url']=='jdbc:postgresql://192.168.127.128:5432/regulation'
        assert self.config['schema']=='lineage_java_test' and self.config['username']=='gaussdb'
        owner=json.loads((root/'var/gaussdb-test/schema-owner.json').read_text(encoding='utf-8'))
        assert owner['created_by_this_workflow'] and owner['schema']=='lineage_java_test' and owner['database']=='regulation'
        self.shared=Path(owner['shared_upload_directory']).resolve()
        assert root/'var' in self.shared.parents and (self.shared/'.lineage-storage-id').is_file()
        self.metrics=self.module('pair_metrics','tools/check-http-full.py')
        self.http=self.module('pair_http','tools/check-cluster.py')

    def module(self,name,file):
        spec=importlib.util.spec_from_file_location(name,self.root/file)
        loaded=importlib.util.module_from_spec(spec);spec.loader.exec_module(loaded);return loaded

    def connect(self):
        conn=psycopg.connect(host=self.endpoint.hostname,port=self.endpoint.port,dbname='regulation',
            user=self.config['username'],password=self.config['password'],connect_timeout=5)
        conn.read_only=True;return conn

    def query(self,statement,parameters=()):
        with self.connect() as conn:
            with conn.cursor() as cursor:cursor.execute(statement,parameters);rows=cursor.fetchall()
            conn.rollback();return rows

    def identity(self):
        version,database,user,readonly=self.query('SELECT version(),current_database(),current_user,current_setting(\'transaction_read_only\')')[0]
        assert 'opengauss' in version.lower() and database=='regulation' and user=='gaussdb' and readonly=='on'
        assert self.query('SELECT version FROM lineage_java_test.lineage_schema_version')==[(9,)]
        assert self.query('SELECT COUNT(*) FROM lineage_java_test.lineage_documents')==[(1556,)]
        stored=json.loads(self.query("SELECT payload FROM lineage_java_test.lineage_shared_records WHERE kind='storage' AND id='default'")[0][0])
        assert stored['identity']==(self.shared/'.lineage-storage-id').read_text(encoding='utf-8').strip()
        assert not self.metrics.port_open(8770) and not self.metrics.port_open(8769)
        return dict(server_version=version,database=database,schema='lineage_java_test',user=user,read_only=readonly)

    def active_jobs(self):
        return self.query("SELECT id,payload FROM lineage_java_test.lineage_shared_records WHERE kind='jobs' AND active=1 ORDER BY id")

    def assert_idle(self):
        assert not self.active_jobs(),'Active durable task exists'
        assert self.query("SELECT COUNT(*) FROM lineage_java_test.lineage_write_coordination WHERE owner<>'' AND lease_until>(EXTRACT(EPOCH FROM clock_timestamp())*1000)::bigint")==[(0,)],'Application writer lease is active'

    def revision(self):
        row=self.query('SELECT epoch,revision,document_revision,publication_id FROM lineage_java_test.lineage_data_state WHERE id=1')[0]
        return dict(epoch=row[0],revision=row[1],document_revision=row[2],publication_id=row[3])

    def python_snapshot(self):
        snapshot={}
        with self.connect() as conn:
            with conn.cursor() as cursor:
                cursor.execute("SELECT table_name FROM information_schema.tables WHERE table_schema='lineage_v4' AND table_type='BASE TABLE' ORDER BY table_name")
                names=[r[0] for r in cursor.fetchall()];assert len(names)==12
                for name in names:
                    cursor.execute(sql.SQL('SELECT md5(row_to_json(t)::text) AS h FROM {} t ORDER BY h').format(sql.Identifier('lineage_v4',name)))
                    count=0;digest=hashlib.sha256()
                    while rows:=cursor.fetchmany(1000):
                        for (value,) in rows:digest.update(value.encode()+b'\n');count+=1
                    snapshot[name]=dict(rows=count,row_content_sha256=digest.hexdigest())
            conn.rollback()
        return snapshot

    def target_snapshot(self):
        documents={}
        with self.connect() as conn:
            with conn.cursor(name='owned_target_content') as cursor:
                cursor.execute('SELECT d.id,d.line,d.filename,d.hash,p.data,n.data,d.issues FROM lineage_java_test.lineage_documents d JOIN lineage_java_test.lineage_payloads p ON p.key=d.original_key JOIN lineage_java_test.lineage_payloads n ON n.key=d.normalized_key ORDER BY d.id')
                for identifier,line,filename,content_hash,original,normalized,issues in cursor:
                    documents[identifier]=canonical([line,filename,content_hash,json.loads(bytes(original)),json.loads(bytes(normalized)),json.loads(issues)])
            with conn.cursor() as cursor:
                cursor.execute('SELECT r.payload FROM lineage_java_test.lineage_catalog_releases r JOIN lineage_java_test.lineage_catalog_state s ON s.version=r.version WHERE s.id=1')
                catalog=canonical(json.loads(cursor.fetchone()[0]))
            conn.rollback()
        return dict(documents=documents,catalog_sha256=catalog)

    def fixture(self):
        def basename(value):return str(value or '').replace('\\','/').rsplit('/',1)[-1].lower()
        with self.connect() as conn:
            with conn.cursor() as cursor:
                cursor.execute('SELECT d.id,d.line,d.filename,d.hash,p.data FROM lineage_java_test.lineage_documents d JOIN lineage_java_test.lineage_payloads p ON p.key=d.original_key ORDER BY d.id')
                candidates=[];aliases=Counter()
                for identifier,line,filename,content_hash,data in cursor:
                    value=json.loads(bytes(data));standard='schema_version' in value
                    alias=(line.lower(),basename(filename),basename(value.get('script_name','')))
                    if not standard:aliases[alias]+=1
                    candidates.append((identifier,line,filename,content_hash,standard,alias))
                for identifier,line,filename,content_hash,standard,alias in candidates:
                    if standard or (identifier==line+':legacy:'+filename.replace('\\','/') and aliases[alias]==1):break
                else:raise AssertionError('No unambiguous restorable document')
                cursor.execute('SELECT p.data FROM lineage_v4.documents d JOIN lineage_v4.payloads p ON p.key=d.original_key WHERE d.line=%s AND d.filename=%s',(line,filename))
                rows=cursor.fetchall();assert len(rows)==1;original=zlib.decompress(bytes(rows[0][0]))
                assert hashlib.sha256(original).hexdigest()==content_hash
                cursor.execute('SELECT p.data FROM lineage_java_test.lineage_documents d JOIN lineage_java_test.lineage_payloads p ON p.key=d.original_key WHERE d.id=%s',(identifier,));assert json.loads(bytes(cursor.fetchone()[0]))==json.loads(original)
                cursor.execute('SELECT version FROM lineage_java_test.lineage_catalog_state WHERE id=1');catalog_version=cursor.fetchone()[0]
            conn.rollback()
        return dict(id=identifier,line=line,filename=filename,hash=content_hash,initial_catalog_version=catalog_version,legacy_alias_unambiguous=True),original
