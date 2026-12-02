"""Strict read-only parity with the old artifact after aligning actual import fixture paths."""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import socket
import sqlite3
import subprocess
import tempfile
from urllib.parse import urlsplit
import zipfile
import psycopg


def main():
    root=Path(__file__).resolve().parent.parent
    spec=importlib.util.spec_from_file_location('gauss_common',root/'tools/check-gaussdb-cluster.py')
    common=importlib.util.module_from_spec(spec);spec.loader.exec_module(common)
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--import-run',type=Path,default=root/'var/cluster-rehearsal-opengauss-full-7vr1uht6')
    imported=parser.parse_args().import_run.resolve()
    assert imported.parent==root/'var' and imported.name.startswith('cluster-rehearsal-opengauss-full-')
    full=json.loads((imported/'result.json').read_text(encoding='utf-8'))
    assert full['http_cases_equal']==50 and full['python_unchanged'] and full['all_test_jvms_stopped'] and not full['resource_abort']
    if full['phase']=='failed':
        assert full['error']=='' and "assert fingerprints['graph_fingerprints']==baseline['graph_fingerprints']" in full['traceback']
    else:
        assert full['phase']=='fixture-alignment-required' and full['requires_fixture_alignment']
    metrics_spec=importlib.util.spec_from_file_location('parity_metrics',root/'tools/check-http-full.py')
    metrics=importlib.util.module_from_spec(metrics_spec);metrics_spec.loader.exec_module(metrics)
    assert metrics.free_memory()>5*2**30 and shutil.disk_usage(root).free>8*2**30 and not metrics.port_open(8770)
    actual=json.loads((imported/'graph-fingerprints.json').read_text(encoding='utf-8'))
    config=json.loads((root/'var/gaussdb-test/connection.json').read_text(encoding='utf-8'));u=urlsplit(config['jdbc_url'][5:])
    assert u.hostname=='192.168.127.128' and u.port==5432 and u.path=='/regulation' and config['schema']=='lineage_java_test'
    run=Path(tempfile.mkdtemp(prefix='cluster-rehearsal-opengauss-parity-',dir=root/'var')).resolve()
    for name in [Path(__file__).name,'GaussDbFixtureFingerprint.java','MemoryWriteRehearsal.java']:shutil.copyfile(root/'tools'/name,run/name)
    old=root/'var/verification-artifacts/a75ca3ca392659ff25973ffdc87723443505b88c05bb0c239ceb91b0f9a27fc0.jar'
    assert common.sha(old)==old.stem
    result=dict(verified=False,workspace=str(run),import_workspace=str(imported),
        baseline_artifact_sha256=old.stem,target_artifact_sha256=full['artifact_sha256'],
        runner_sha256=common.sha(__file__),database_writes_performed=False,
        database_primary_standby_switch_performed=False,commercial_gaussdb_acceptance_performed=False)
    common.save(run/'result.json',result)
    print('WORKSPACE='+str(run),flush=True)
    def canonical(value):return hashlib.sha256(json.dumps(value,ensure_ascii=False,sort_keys=True,separators=(',',':')).encode()).hexdigest()
    source=root/'var/lineage.sqlite3';before=common.sha(source);manifest={};headers_changed=0;identity_changed=0;metadata_filename_changed=0;issue_document_changes=0
    with sqlite3.connect(source.as_uri()+'?mode=ro',uri=True) as local:
        source_keys={}
        for identifier,line,filename,data in local.execute('SELECT d.id,d.line,d.filename,p.data FROM documents d JOIN payloads p ON p.key=d.original_key'):
            key=(line,canonical(json.loads(data)));assert key not in source_keys
            source_keys[key]=(identifier,filename)
        assert len(source_keys)==1556
        with psycopg.connect(host=u.hostname,port=u.port,dbname='regulation',user=config['username'],password=config['password'],connect_timeout=5) as remote:
            remote.read_only=True
            with remote.cursor(name='strict_fixture_alignment') as cursor:
                cursor.execute('SELECT d.id,d.line,d.filename,p.data,n.data,d.issues FROM lineage_java_test.lineage_documents d JOIN lineage_java_test.lineage_payloads p ON p.key=d.original_key JOIN lineage_java_test.lineage_payloads n ON n.key=d.normalized_key ORDER BY d.id')
                for identifier,line,filename,original,normalized,issues in cursor:
                    key=(line,canonical(json.loads(bytes(original))));old_id,old_name=source_keys.pop(key)
                    source_normalized,source_issues=local.execute('SELECT p.data,d.issues FROM documents d JOIN payloads p ON p.key=d.normalized_key WHERE d.id=?',(old_id,)).fetchone()
                    expected=json.loads(source_normalized);actual_document=json.loads(bytes(normalized))
                    if old_id!=identifier:
                        assert old_name=='lineage_merged(ybt)/'+filename and line=='ybt'
                        assert 'schema_version' not in json.loads(bytes(original))
                        identity_changed+=1;expected['datasetId']=identifier
                        expected['metadata']['original_dataset_id']=identifier.split(':',1)[1]
                    if old_name!=filename:headers_changed+=1
                    if expected['metadata'].get('format')=='legacy':
                        if expected['metadata']['filename']!=filename:metadata_filename_changed+=1
                        expected['metadata']['filename']=filename
                    assert canonical(expected)==canonical(actual_document),'Unexpected normalized business content difference'
                    expected_issues=json.loads(source_issues)
                    for issue in expected_issues:
                        if old_id!=identifier and issue['document']==old_id:
                            issue['document']=identifier;issue_document_changes+=1
                    assert canonical(expected_issues)==canonical(json.loads(issues)),'Unexpected issue content difference'
                    manifest[old_id]=dict(id=identifier,filename=filename,line=line,canonical_original_sha256=key[1])
            remote.rollback()
        assert not source_keys and len(manifest)==1556
    assert headers_changed==identity_changed==85 and metadata_filename_changed==143 and issue_document_changes==203
    common.save(run/'fixture-input-manifest.json',manifest)
    result.update(documents=1556,canonical_originals_equal=True,legacy_identity_changes=identity_changed,
        filename_header_changes=headers_changed,historical_filename_metadata_changes=metadata_filename_changed,
        issue_document_reference_changes=issue_document_changes,all_other_normalized_content_equal=True)
    common.save(run/'result.json',result)
    with zipfile.ZipFile(old) as archive:
        for name in archive.namelist():
            if name.startswith(('BOOT-INF/classes/','BOOT-INF/lib/')) and not name.endswith('/'):
                target=(run/name).resolve();assert run in target.parents
                target.parent.mkdir(parents=True,exist_ok=True);target.write_bytes(archive.read(name))
    classes=run/'classes';classes.mkdir();cp=os.pathsep.join(str(run/p) for p in ['classes','BOOT-INF/classes','BOOT-INF/lib/*'])
    java=Path(r'C:\Program Files\Java\jdk-17\bin')
    with (run/'compile.log').open('wb') as log:
        subprocess.run([str(java/'javac.exe'),'--release','17','-encoding','UTF-8','-cp',cp,'-d',str(classes),str(run/'GaussDbFixtureFingerprint.java'),str(run/'MemoryWriteRehearsal.java')],stdout=log,stderr=subprocess.STDOUT,check=True,timeout=60,creationflags=0x08000000)
    with (run/'fingerprint.log').open('wb') as log:
        completed=subprocess.run([str(java/'java.exe'),'-Xms512m','-Xmx3g','-Dfile.encoding=UTF-8','-cp',cp,'GaussDbFixtureFingerprint',str(source),str(run/'fixture-input-manifest.json'),str(run/'expected-fingerprints.json')],stdout=log,stderr=subprocess.STDOUT,timeout=600,creationflags=0x08000000)
    assert completed.returncode==0,'Read-only baseline failed; inspect log'
    expected=json.loads((run/'expected-fingerprints.json').read_text(encoding='utf-8'))
    assert expected['graph_fingerprints']==actual['graph_fingerprints']
    assert expected['raw_stats']==actual['raw_stats'] and expected['mapped_stats']==actual['mapped_stats']
    assert common.sha(source)==before
    for path in run.glob('*.log'):assert config['password'] not in path.read_text(encoding='utf-8',errors='replace')
    result.update(verified=True,all_eight_graph_fingerprints_equal=True,graph_fingerprints=actual['graph_fingerprints'],
        windows_source_unchanged=True,all_test_jvms_stopped=True,source_database_sha256=before,
        original_unaligned_historical_comparison_passed=False,
        comparison_scope='Old artifact rebuilds from read-only independent Windows originals with the exact Python-source input filenames; no graph fields excluded')
    common.save(run/'result.json',result)
    common.save(imported/'fixture-parity-link.json',dict(workspace=str(run),result_sha256=common.sha(run/'result.json')))
    print(json.dumps(dict(verified=True,workspace=str(run),documents=1556,all_eight_graph_fingerprints_equal=True),ensure_ascii=True),flush=True)


if __name__=='__main__':main()
