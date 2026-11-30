import argparse
import hashlib
import json
import os
import shutil
import socket
import subprocess
import time
import urllib.error
import urllib.request
import webbrowser
from functools import partial
from http.server import ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit

import psycopg
from trial_server import Handler
from launch import HERE, ROOT

SCHEMA = 'lineage_manual_test'
PORT = 8790
ENGINE = 8791
IDENTITY = 'gauss-on-demand-lineage-manual-test'


def connection_settings():
    config = json.loads((ROOT/'var/gaussdb-test/connection.json').read_text(encoding='utf-8-sig'))
    endpoint = urlsplit(config['jdbc_url'].removeprefix('jdbc:'))
    if (endpoint.scheme, endpoint.hostname, endpoint.port, endpoint.path) != ('postgresql', '192.168.127.128', 5432, '/regulation'):
        raise ValueError('本地 GaussDB 验收连接与预期不符')
    return dict(host=endpoint.hostname, port=endpoint.port, dbname='regulation', user=config['username'],
                password=config['password'], connect_timeout=5)


def prepare_history(connect):
    with connect() as db:
        db.execute('SET LOCAL search_path TO lineage_manual_test,pg_catalog')
        state = db.execute('''SELECT current_schema(),(SELECT version FROM lineage_schema_version),
            (SELECT format_version FROM lineage_query_state)''').fetchone()
        if state != (SCHEMA, 14, 5):
            raise ValueError('验收库需要基础 V14 和查询 V5')
        db.execute((HERE.parent.parent/'deploy/lineage-import-history-gauss.sql').read_text(encoding='utf-8'), prepare=False)


def reopen(port):
    try:
        with urllib.request.urlopen(f'http://127.0.0.1:{port}/lineage-service/import-history', timeout=3) as response:
            if response.headers.get('X-Import-Trial-Instance') != IDENTITY:
                raise RuntimeError(f'{port} 端口上的服务与 GaussDB 验收配置不匹配')
            if str(json.load(response).get('code')) != '0':
                raise RuntimeError('GaussDB 历史服务未就绪')
            return True
    except urllib.error.HTTPError:
        raise
    except urllib.error.URLError:
        return False


def check_engine_ready():
    with urllib.request.urlopen(f'http://127.0.0.1:{ENGINE}/lineage-service/import-history', timeout=3) as response:
        if str(json.load(response).get('code')) != '0':
            raise RuntimeError('GaussDB 验收引擎未就绪')


def configure_history(server):
    server.identity = IDENTITY
    server.engine = ENGINE
    server.hosts = {f'127.0.0.1:{server.server_port}', f'localhost:{server.server_port}'}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--open', action='store_true')
    parser.add_argument('--history-only', action='store_true', help='仅启动管理页和历史服务，复用运行中的 8791 验收引擎')
    parser.add_argument('--port', type=int, default=PORT, help='历史服务端口，默认 8790')
    args = parser.parse_args()
    if args.port != PORT and not args.history_only:
        parser.error('自定义端口需配合 --history-only 使用')
    if not 1 <= args.port <= 65535 or args.port == ENGINE:
        parser.error('历史端口须在 1 至 65535 之间，并与引擎端口不同')
    url = f'http://127.0.0.1:{args.port}/'
    if reopen(args.port):
        if args.open:
            webbrowser.open(url)
        return
    config = connection_settings()
    connect = partial(psycopg.connect, **config)
    if args.history_only:
        check_engine_ready()
        with connect() as db:
            db.read_only = True
            count = db.execute('''SELECT count(*) FROM information_schema.tables WHERE table_schema=%s
                AND table_type='BASE TABLE' AND table_name IN ('lineage_import_batch','lineage_import_file',
                    'lineage_import_original','lineage_import_move')''', (SCHEMA,)).fetchone()[0]
            if count != 4:
                parser.error('导入记录表尚未升级，请先停止旧验收服务并使用完整启动器，不要用 --history-only 迁移。')
        with ThreadingHTTPServer(('127.0.0.1', args.port), Handler) as server:
            configure_history(server)
            print('GaussDB 按需导入验收页 '+url, flush=True)
            if args.open:
                webbrowser.open(url)
            server.serve_forever()
        return
    directory = ROOT/'var/import-management-gauss-manual'
    directory.mkdir(exist_ok=True)
    jdbc = f"jdbc:postgresql://{config['host']}:{config['port']}/{config['dbname']}?currentSchema={SCHEMA}&reWriteBatchedInserts=true"
    environment = dict(os.environ, LINEAGE_DB_BACKEND='gaussdb', LINEAGE_DB_URL=jdbc, LINEAGE_DB_SCHEMA=SCHEMA,
                       LINEAGE_DB_USERNAME=config['user'], LINEAGE_DB_PASSWORD=config['password'], LINEAGE_DQC_ENABLED='true',
                       LINEAGE_DQC_SCHEMA=SCHEMA, LINEAGE_INITIALIZE_SCHEMA='false', LINEAGE_QUERY_MODE='on-demand')
    java = Path(os.getenv('JAVA_HOME', 'C:/Program Files/Java/jdk-17'))/'bin/java'
    built = ROOT/'val-start/target/val-start-1.0.0-SNAPSHOT.jar'
    with built.open('rb') as package:
        digest = hashlib.file_digest(package, 'sha256').hexdigest()
    jar = directory/('engine-' + digest + '.jar')
    if not jar.exists():
        shutil.copyfile(built, jar)
    command = [str(java), '-Xms256m', '-Xmx2g', '-Dfile.encoding=UTF-8', '-jar', str(jar), '--server.address=127.0.0.1',
               '--lineage.query.mode=on-demand', f'--server.port={ENGINE}']
    with ThreadingHTTPServer(('127.0.0.1', PORT), Handler) as server, (directory/'engine.log').open('ab') as log:
        with socket.socket() as probe:
            probe.bind(('127.0.0.1', ENGINE))
        prepare_history(connect)
        configure_history(server)
        engine = subprocess.Popen(command, env=environment, cwd=directory, stdout=log, stderr=subprocess.STDOUT)
        try:
            for attempt in range(80):
                if engine.poll() is not None:
                    raise RuntimeError('GaussDB 引擎启动失败，请查看 ' + str(log.name))
                try:
                    check_engine_ready()
                    break
                except OSError:
                    time.sleep(.5)
            else:
                raise RuntimeError('等待 GaussDB 引擎超时')
            print('GaussDB 按需导入验收页 '+url, flush=True)
            if args.open:
                webbrowser.open(url)
            server.serve_forever()
        finally:
            engine.terminate()
            engine.wait(timeout=20)


if __name__ == '__main__':
    main()
