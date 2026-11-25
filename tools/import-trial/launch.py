import argparse
import getpass
import hashlib
import json
import os
from pathlib import Path
import shutil
import sqlite3
import subprocess
import socket
import time
import urllib.request
import webbrowser
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent


def instance_key(home, engine_port):
    identity = f'{os.path.normcase(str(home.resolve()))}|{engine_port}'
    return hashlib.sha256(identity.encode('utf-8')).hexdigest()


def prepare_java(home, jar, driver, jdk):
    runtime = home / 'java'
    classes = runtime / 'classes'
    libs = runtime / 'lib'
    libs.mkdir(parents=True, exist_ok=True)
    classes.mkdir(exist_ok=True)
    stamp = runtime / 'jar.version'
    version = str((jar.stat().st_size, jar.stat().st_mtime_ns))
    if not stamp.exists() or stamp.read_text() != version:
        with zipfile.ZipFile(jar) as archive:
            for item in archive.infolist():
                folder, prefix = (libs, 'BOOT-INF/lib/') if item.filename.startswith('BOOT-INF/lib/') else (classes, 'BOOT-INF/classes/')
                if item.is_dir() or not item.filename.startswith(prefix):
                    continue
                dest = folder / item.filename[len(prefix):]
                dest.parent.mkdir(parents=True, exist_ok=True)
                with archive.open(item) as source, dest.open('wb') as target:
                    shutil.copyfileobj(source, target)
        stamp.write_text(version)
    classpath = os.pathsep.join(map(str, [classes, driver, libs / '*']))
    subprocess.run([str(jdk / 'bin' / 'javac'), '-encoding', 'UTF-8', '-cp', classpath, '-d', str(classes), str(HERE / 'LocalTrialApplication.java')], check=True)
    return classpath


def prepare_directory(database):
    with sqlite3.connect(database) as db:
        db.execute('PRAGMA journal_mode=WAL')
        db.execute('CREATE TABLE IF NOT EXISTS dqc_obj_table(id INTEGER PRIMARY KEY,belong_app TEXT,db_schema TEXT,table_en_name TEXT,table_cn_name TEXT,table_version TEXT,is_use TEXT)')
        db.execute('CREATE TABLE IF NOT EXISTS dqc_obj_column(id INTEGER PRIMARY KEY,table_id INTEGER,column_en_name TEXT,column_cn_name TEXT,column_version TEXT)')
        for number, name in enumerate(['客户信息系统','账务系统','支付系统'], 1):
            db.execute('INSERT OR IGNORE INTO dqc_obj_table VALUES (?,?,?,?,?,?,?)', (number,name,'database@CUSTOMER','CUSTOMER','客户主表','1','Y'))
            db.execute('INSERT OR IGNORE INTO dqc_obj_column VALUES (?,?,?,?,?)', (number,number,'ID','编号','1'))


def prepare_query_tables(database):
    names = ('映射查询投影V1.sql', '查询投影V1升级V2.sql', '查询投影V2升级V3.sql', '查询明细索引精简.sql',
             '查询投影V3升级V4.sql', '查询投影V4升级V5.sql')
    with sqlite3.connect(database) as db:
        if db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='lineage_query_state'").fetchone():
            return
        statements = []
        for name in names:
            ddl = '\n'.join(line for line in (ROOT/'deploy'/name).read_text(encoding='utf-8').splitlines() if not line.strip().startswith('--'))
            statements.extend(item.strip() for item in ddl.split(';') if item.strip() not in ('', 'BEGIN', 'COMMIT'))
        db.executescript('BEGIN;\n' + ';\n'.join(statements) + ';\nCOMMIT;')


def catalog(port, path, body=None):
    payload = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(f'http://127.0.0.1:{port}/lineage-service/catalogs/metadata'+path, data=payload, headers={'Content-Type':'application/json'})
    with urllib.request.urlopen(req, timeout=12) as response:
        data = json.load(response)
        if str(data['code']) != '0':
            raise RuntimeError(data)
        return data['result']


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--home', type=Path, default=ROOT / 'var/import-management-trial')
    parser.add_argument('--port', type=int, default=8786)
    parser.add_argument('--engine-port', type=int, default=8787)
    parser.add_argument('--heap-mib', type=int, default=2048, help='本地快照引擎的最大堆（MiB），默认 %(default)s')
    parser.add_argument('--open', action='store_true', help='在本机浏览器打开试用页')
    parser.add_argument('--jdk', type=Path, default=Path(os.getenv('JAVA_HOME','C:/Program Files/Java/jdk-17')))
    parser.add_argument('--driver', type=Path, default=Path.home() / '.m2/repository/org/xerial/sqlite-jdbc/3.47.0.0/sqlite-jdbc-3.47.0.0.jar')
    parser.add_argument('--operator', help='本次试用的经办人，默认为启动服务的系统账号')
    args = parser.parse_args()
    if args.heap_mib < 256:
        parser.error('--heap-mib 不能小于 256 MiB')
    url = f'http://127.0.0.1:{args.port}/'
    home = args.home.resolve()
    identity = instance_key(home, args.engine_port)
    if args.open:
        try:
            with urllib.request.urlopen(url + 'lineage-service/import-history', timeout=2) as response:
                history = json.load(response)
                running = response.headers.get('X-Import-Trial-Instance')
            if str(history.get('code')) == '0' and isinstance(history.get('result', {}).get('rows'), list):
                legacy_default = running is None and home == ROOT / 'var/import-management-trial' and args.port == 8786 and args.engine_port == 8787
                if running != identity and not legacy_default:
                    parser.error('此端口已运行另一个实例，请核对数据目录和端口。')
                webbrowser.open(url)
                return
        except (OSError, ValueError):
            pass
    operator = args.operator
    if operator is None:
        try:
            operator = getpass.getuser()
        except (ImportError, OSError):
            try:
                operator = os.getlogin()
            except OSError:
                parser.error('无法读取系统账号，请用 --operator 指定试用经办人。')
    operator = operator.strip()
    if not operator:
        parser.error('请提供试用经办人')
    if args.port == args.engine_port:
        parser.error('页面和引擎需要使用不同端口')
    for port in (args.port, args.engine_port):
        with socket.socket() as probe:
            try:
                probe.bind(('127.0.0.1', port))
            except OSError:
                parser.error(f'本机端口 {port} 已被占用，请检查正在运行的实例。')
    if not (ROOT / 'frontend/dist/import-management.html').is_file():
        parser.error('缺少页面构建产物，请先在 frontend 目录运行 npm run build。')
    jar = ROOT / 'val-start/target/val-start-1.0.0-SNAPSHOT.jar'
    if not jar.is_file() or not args.driver.is_file():
        parser.error('缺少 Java 引擎 JAR 或 SQLite JDBC 驱动，请查看 tools/import-trial/README.md。')
    home.mkdir(parents=True, exist_ok=True)
    database = home / 'trial.sqlite3'
    prepare_directory(database)
    prepare_query_tables(database)
    classpath = prepare_java(home, jar, args.driver, args.jdk)
    env = dict(os.environ, LINEAGE_DB_BACKEND='sqlite', LINEAGE_DB_URL='jdbc:sqlite:'+database.as_posix()+'?busy_timeout=20000', LINEAGE_DB_SCHEMA='', LINEAGE_DQC_SCHEMA='', LINEAGE_DQC_ENABLED='true', LINEAGE_INITIALIZE_SCHEMA='true', LINEAGE_DB_TABLE_PREFIX='lineage_', LINEAGE_UPLOAD_DIR=str(home/'uploads'))
    with (home/'engine.log').open('ab') as log:
        engine_command = [
            str(args.jdk / 'bin/java'), '-Xms256m', f'-Xmx{args.heap_mib}m', '-Dfile.encoding=UTF-8',
            '-cp', classpath, 'trial.LocalTrialApplication', '--lineage.query.mode=on-demand',
            '--server.address=127.0.0.1', '--server.port=' + str(args.engine_port),
        ]
        worker = subprocess.Popen(engine_command, cwd=home, env=env, stdout=log, stderr=subprocess.STDOUT)
    try:
        for attempt in range(100):
            if worker.poll() is not None:
                raise RuntimeError('导入引擎启动失败，见 '+str(home/'engine.log'))
            try:
                catalog(args.engine_port,'')
                break
            except OSError:
                time.sleep(.5)
        else:
            raise RuntimeError('引擎启动超时')
        from trial_server import serve
        serve(home, args.port, args.engine_port, operator, identity, open_browser=args.open)
    finally:
        worker.terminate()
        worker.wait(timeout=20)


if __name__=='__main__':
    main()
