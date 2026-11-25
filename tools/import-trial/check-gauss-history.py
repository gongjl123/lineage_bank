import io
import json
import time
import urllib.request
import uuid
import zipfile
from pathlib import Path

BASE = 'http://127.0.0.1:18830/lineage-service/'


def request(path, body=None, method=None):
    binary = isinstance(body, bytes)
    payload = body if binary or body is None else json.dumps(body).encode()
    content_type = 'application/octet-stream' if binary else 'application/json'
    req = urllib.request.Request(BASE+path, data=payload, headers={'Content-Type':content_type}, method=method)
    with urllib.request.urlopen(req, timeout=40) as response:
        result = json.load(response)
    assert str(result['code']) == '0', result
    return result['result']


def submit(name, content, dry_run):
    version = request('catalogs/metadata')['version']
    manifest = {'application':'FSIS','catalogVersion':version,'documents':[{'filename':name,'size':len(content),'lastModified':0}]}
    session = 'import-sessions/'+request('import-sessions',manifest)['id']
    request(session+'/files/0',content,'PUT')
    job = request(session+'/submit?dryRun='+str(dry_run).lower(),{'decisions':[]})
    deadline = time.monotonic()+70
    while time.monotonic() < deadline:
        state = request('import-jobs/'+job['id'])
        if state['status'] in ('failed','succeeded'):
            return state
        time.sleep(.2)
    raise TimeoutError(job['id'])


def main():
    with urllib.request.urlopen(BASE+'import-history') as response:
        assert response.headers.get('X-Import-Trial-Instance') == 'isolated'
    initial = request('import-history')['total']
    name = 'isolated-'+uuid.uuid4().hex+'.json'
    sample = json.loads((Path(__file__).parent/'客户主表.json').read_text(encoding='utf-8'))
    sample['dataset_id'] = name
    sample['derivations'][0]['target'] = 'EAST.TRIAL_CUSTOMER::ID'
    content = json.dumps(sample, ensure_ascii=False).encode()
    state = submit(name, content, True)
    assert state['status'] == 'succeeded', state.get('error')
    assert request('import-history')['total'] == initial
    for data, status, outcome in [(content,'succeeded','imported'),(content,'succeeded','duplicate'),(b'{bad','failed','failed')]:
        state = submit(name, data, False)
        assert state['status'] == status, state.get('error')
        batch = next(row for row in request('import-history')['rows'] if row['id']==state['id'])
        assert batch['status']==status and batch['total']==1 and batch['bytes']==len(data), batch
        prefix = 'import-history/'+state['id']+'/'
        detail = request(prefix+'files?q=isolated')['rows'][0]
        assert detail['name']==name and detail['outcome']==outcome, detail
        assert request(prefix+'files?q=absent')['total']==0
        assert urllib.request.urlopen(BASE+prefix+'file/0').read()==data
        with urllib.request.urlopen(BASE+prefix+'zip',data=b'items=%5B0%5D') as response:
            with zipfile.ZipFile(io.BytesIO(response.read())) as archive:
                assert archive.namelist()==[name] and archive.read(name)==data
    assert request('import-history')['total']==initial+3
    print('PASS: Gauss precheck, formal publish, duplicate, failure, history, search, original bytes and selected ZIP')


if __name__=='__main__':
    main()
