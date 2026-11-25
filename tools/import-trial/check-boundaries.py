import json
import time
import urllib.request
import uuid
from pathlib import Path

BASE = 'http://127.0.0.1:8788/lineage-service/'


def request(path, body=None, method=None):
    if isinstance(body, bytes):
        content_type = 'application/octet-stream'
    else:
        content_type = 'application/json'
        body = json.dumps(body).encode() if body is not None else None
    item = urllib.request.Request(BASE + path, data=body, method=method, headers={'Content-Type': content_type})
    with urllib.request.urlopen(item, timeout=15) as response:
        result = json.load(response)
    assert result['code'] == '0', result
    return result['result']


def finish(job_id):
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        job = request('import-jobs/' + job_id)
        if job['status'] in ('failed', 'succeeded'):
            return job
        time.sleep(0.15)
    raise AssertionError('导入任务超时 ' + job_id)


def main():
    initial = request('import-history')['total']
    version = request('catalogs/metadata')['version']
    name = '损坏-' + uuid.uuid4().hex + '.json'
    contents = b'{bad'
    manifest = {'application': '客户信息系统', 'catalogVersion': version,
                'documents': [{'filename': name, 'size': len(contents), 'lastModified': 0}]}
    session = 'import-sessions/' + request('import-sessions', manifest)['id']
    request(session + '/files/0', contents, 'PUT')
    decisions = {'decisions': []}
    preview = request(session + '/submit?dryRun=true', decisions)
    assert finish(preview['id'])['status'] == 'failed'
    assert request('import-history')['total'] == initial
    submission = session + '/submit?dryRun=false'
    task = request(submission, decisions)['id']
    assert finish(task)['status'] == 'failed'
    history = request('import-history')
    assert history['total'] == initial + 1
    batch = next(row for row in history['rows'] if row['id'] == task)
    assert batch['status'] == 'failed' and batch['failed'] == 1 and batch['error']
    detail = request('import-history/' + task + '/files')['rows'][0]
    assert detail['name'] == name and detail['outcome'] == 'failed' and detail['doc'] is None
    with urllib.request.urlopen(BASE + 'import-history/' + task + '/file/0', timeout=5) as response:
        assert response.read() == contents
    retry = request(submission, decisions)['id']
    assert retry != task and finish(retry)['status'] == 'failed'
    assert request('import-history')['total'] == initial + 2
    request(session, method='DELETE')
    sample = (Path(__file__).parent / '客户主表.json').read_bytes()
    manifest['documents'] = [{'filename': '客户主表.json', 'size': len(sample), 'lastModified': 0}]
    session = 'import-sessions/' + request('import-sessions', manifest)['id']
    request(session + '/files/0', sample, 'PUT')
    submission = session + '/submit?dryRun=false'
    task = request(submission, decisions)['id']
    assert finish(task)['status'] == 'succeeded'
    assert request(submission, decisions)['id'] == task
    assert request('import-history')['total'] == initial + 3
    print('PASS: precheck only, failed archive, new attempt after failure, successful submit replay')


if __name__ == '__main__':
    main()
