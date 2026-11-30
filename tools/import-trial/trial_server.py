import http.client
import json
import mimetypes
import re
import shutil
import sqlite3
import zipfile
from contextlib import closing
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path, PurePosixPath
from urllib.parse import parse_qs, quote, unquote, urlsplit

from acceptance_samples import sample_archive

HERE = Path(__file__).resolve().parent
DIST = HERE.parents[1] / 'frontend' / 'dist'
HISTORY = '/lineage-service/import-history'
BLOCK = 64 * 1024


def page_window(params):
    value = int(params.get('page', ['1'])[0])
    if not 1 <= value <= 10000000:
        raise ValueError('页码无效')
    size = int(params.get('pageSize', ['20'])[0])
    if size not in (10, 20, 30, 40, 50, 100):
        raise ValueError('每页条数无效')
    return size, (value - 1) * size


def batch_ownership(db, batch, marker):
    query = '''SELECT d.application, count(DISTINCT d.id) FROM lineage_import_file f
               JOIN lineage_documents d ON d.id=f.doc WHERE f.batch=''' + marker + ' GROUP BY d.application ORDER BY d.application'
    return [{'application': name, 'documents': count} for name, count in db.execute(query, (batch,))]


def batch_documents(db, batch, marker):
    query = '''SELECT DISTINCT d.id,d.hash,d.application,
               EXISTS(SELECT 1 FROM lineage_import_file other WHERE other.doc=d.id AND other.batch<>f.batch) AS shared
               FROM lineage_import_file f JOIN lineage_documents d ON d.id=f.doc
               JOIN lineage_import_batch b ON b.id=f.batch WHERE b.status='succeeded' AND f.batch=''' + marker + ' ORDER BY d.id'
    return [{'doc': doc, 'hash': digest, 'application': app, 'shared': bool(shared)}
            for doc, digest, app, shared in db.execute(query, (batch,))]


def file_filter(batch, params):
    where = 'f.batch=? AND instr(lower(f.name),lower(?))>0'
    values = [batch, params.get('q', [''])[0]]
    if 'items' in params:
        indices = json.loads(params['items'][0])
        if not isinstance(indices, list) or not 0 < len(indices) <= 5000 or any(type(index) is not int or index < 0 for index in indices):
            raise ValueError('请选择需要下载的文件')
        where += ' AND f.item IN (SELECT value FROM json_each(?))'
        values.append(json.dumps(indices))
    return where, values


def safe_name(name):
    parts = [re.sub(r'[\x00-\x1f<>:"|?*]', '_', part).rstrip('. ') for part in name.replace('\\', '/').split('/') if part not in ('', '.', '..')]
    return '/'.join(part for part in parts if part) or '文件.json'


def zip_name(name, used):
    candidate = safe_name(name)
    path = PurePosixPath(candidate)
    number = 1
    while candidate.casefold() in used:
        number += 1
        candidate = str(path.with_name(f'{path.stem} ({number}){path.suffix}'))
    used.add(candidate.casefold())
    return candidate


class Handler(BaseHTTPRequestHandler):
    def show_history(self, route, params):
        with closing(sqlite3.connect(self.server.database, timeout=20)) as db:
            db.row_factory = sqlite3.Row
            self.history(db, route, params)

    def reply(self, status, message):
        body = json.dumps(message, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header('Content-Type', 'application/json;charset=utf-8')
        self.send_header('X-Import-Trial-Instance', self.server.identity)
        self.send_header('Cache-Control', 'no-store')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def ok(self, result):
        self.reply(200, {'code': '0', 'msg': '', 'result': result})

    def dispatch(self):
        try:
            route = urlsplit(self.path)
            host = self.headers.get('Host', '')
            if host not in self.server.hosts or self.headers.get('Origin') not in (None, 'http://' + host):
                self.send_error(403)
                return
            if route.path.startswith('/lineage-service/'):
                self.proxy()
            elif self.command == 'GET':
                self.static(route.path)
            else:
                self.send_error(404)
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            pass
        except (ValueError, KeyError) as error:
            self.reply(400, {'code': '400', 'msg': str(error)})
        except (OSError, sqlite3.Error, http.client.HTTPException) as error:
            self.log_error('%s', error)
            if not getattr(self, 'streaming', False):
                self.reply(503, {'code': '503', 'msg': '本地试用服务暂时不可用，请重试。'})

    do_GET = do_POST = do_PUT = do_DELETE = dispatch

    def static(self, raw):
        if raw == '/acceptance-samples.zip':
            body = sample_archive()
            self.send_response(200)
            self.send_header('Content-Type', 'application/zip')
            self.send_header('Content-Disposition', "attachment; filename*=UTF-8''" + quote('导入管理验收样例.zip'))
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if raw == '/sample.json':
            sample = HERE / '客户主表.json'
            self.send_response(200)
            self.send_header('Content-Type', 'application/octet-stream')
            self.send_header('Content-Disposition', "attachment; filename*=UTF-8''" + quote(sample.name))
            self.send_header('Content-Length', str(sample.stat().st_size))
            self.end_headers()
            self.wfile.write(sample.read_bytes())
            return
        target = (DIST / (unquote(raw).lstrip('/') or 'import-management.html')).resolve()
        if not target.is_relative_to(DIST.resolve()) or not target.is_file():
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header('Content-Type', mimetypes.guess_type(target.name)[0] or 'application/octet-stream')
        self.send_header('Content-Length', str(target.stat().st_size))
        self.end_headers()
        with target.open('rb') as source:
            shutil.copyfileobj(source, self.wfile, BLOCK)

    def proxy(self):
        length = int(self.headers.get('Content-Length', 0))
        if length < 0 or length > 256 * 1024 * 1024 or self.headers.get('Transfer-Encoding'):
            self.send_error(413)
            return
        with closing(http.client.HTTPConnection('127.0.0.1', self.server.engine, timeout=180)) as engine:
            engine.putrequest(self.command, self.path)
            for name in ('Content-Type', 'Content-Length', 'Accept', 'X-Lineage-Revision'):
                if name in self.headers:
                    engine.putheader(name, self.headers[name])
            engine.endheaders()
            while length:
                block = self.rfile.read(min(length, BLOCK))
                if not block:
                    return
                engine.send(block)
                length -= len(block)
            result = engine.getresponse()
            self.send_response(result.status)
            self.send_header('X-Import-Trial-Instance', self.server.identity)
            for name, value in result.getheaders():
                if name.lower() not in ('transfer-encoding', 'connection', 'date', 'server'):
                    self.send_header(name, value)
            self.end_headers()
            self.streaming = True
            shutil.copyfileobj(result, self.wfile, BLOCK)

    def history(self, db, route, params):
        if not route and self.command == 'GET':
            count = db.execute('SELECT count(*) FROM lineage_import_batch').fetchone()[0]
            query = '''SELECT id,submitted,actor,status,total,application,error,
                       coalesce(json_extract(summary,'$.added'),0) AS added,
                       coalesce(json_extract(summary,'$.updated'),0) AS updated FROM lineage_import_batch
                       ORDER BY submitted DESC,id LIMIT ? OFFSET ?'''
            records = [dict(row) for row in db.execute(query, page_window(params))]
            for record in records:
                record['ownership'] = batch_ownership(db, record['id'], '?')
                outcomes = db.execute('SELECT outcome,count(*),sum(size) FROM lineage_import_file WHERE batch=? GROUP BY outcome', (record['id'],)).fetchall()
                record['bytes'] = sum(row[2] for row in outcomes)
                counts = {row[0]: row[1] for row in outcomes}
                for outcome in ('duplicate', 'skipped', 'empty', 'failed', 'uncommitted'):
                    record[outcome] = counts.get(outcome, 0) if record['status'] != 'processing' else 0
            self.ok({'total': count, 'rows': records})
            return
        match = re.fullmatch(r'/([0-9a-f]{32})/(files|documents|zip|file/\d+)', route)
        if not match or not db.execute('SELECT 1 FROM lineage_import_batch WHERE id=?', (match[1],)).fetchone():
            self.send_error(404)
            return
        batch, action = match.groups()
        if action == 'zip' and self.command == 'POST':
            length = int(self.headers.get('Content-Length', 0))
            if not 0 <= length <= 100000:
                raise ValueError('下载选择过大')
            params = parse_qs(self.rfile.read(length).decode())
        elif self.command != 'GET':
            self.send_error(405)
            return
        if action == 'documents':
            self.ok({'documents': batch_documents(db, batch, '?')})
            return
        where, values = file_filter(batch, params)
        if action == 'files':
            count, size = db.execute('SELECT count(*),coalesce(sum(f.size),0) FROM lineage_import_file f WHERE '+where, values).fetchone()
            query = '''SELECT f.item,f.name,f.size,f.outcome,f.corrected,f.original_schema AS originalSchema,
                CASE WHEN f.corrected IS NOT NULL THEN coalesce(f.corrected_by,'本地试用用户') END AS correctedBy,
                d.id AS doc,d.hash,d.application,d.import_schema AS schema FROM lineage_import_file f LEFT JOIN lineage_documents d ON d.id=f.doc
                WHERE '''+where+' ORDER BY f.item LIMIT ? OFFSET ?'
            records = [dict(row) for row in db.execute(query, [*values, *page_window(params)])]
            self.ok({'total': count, 'bytes': size, 'rows': records})
            return
        if action.startswith('file/'):
            where += ' AND f.item=?'
            values.append(int(action.split('/')[1]))
        entries = list(db.execute('SELECT o.rowid,f.name,f.size FROM lineage_import_file f JOIN lineage_import_original o ON o.digest=f.digest WHERE '+where+' ORDER BY f.item', values))
        def copy_original(entry, target):
            with db.blobopen('lineage_import_original', 'content', entry[0], readonly=True) as source:
                shutil.copyfileobj(source, target, BLOCK)

        self.send_originals(batch, action, entries, copy_original)

    def send_originals(self, batch, action, entries, copy_original):
        if not entries:
            self.send_error(404)
            return
        is_zip = action == 'zip'
        filename = f'导入原件-{batch[:8]}.zip' if is_zip else PurePosixPath(safe_name(entries[0][1])).name
        self.send_response(200)
        self.send_header('Content-Type', 'application/zip' if is_zip else 'application/octet-stream')
        self.send_header('Content-Disposition', "attachment; filename*=UTF-8''" + quote(filename, safe=''))
        self.send_header('Cache-Control', 'no-store')
        if not is_zip:
            self.send_header('Content-Length', str(entries[0][2]))
        self.end_headers()
        self.streaming = True
        if is_zip:
            used = set()
            with zipfile.ZipFile(self.wfile, 'w', zipfile.ZIP_DEFLATED, compresslevel=1) as archive:
                for entry in entries:
                    with archive.open(zip_name(entry[1], used), 'w') as target:
                        copy_original(entry, target)
        else:
            copy_original(entries[0], self.wfile)


def initialize_history(database):
    with closing(sqlite3.connect(database, timeout=20)) as db:
        db.execute('BEGIN IMMEDIATE')
        tables = {name for name, in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        for trigger in ('trial_register', 'trial_archive', 'trial_finish', 'trial_move_start', 'trial_move_finish'):
            db.execute(f'DROP TRIGGER IF EXISTS {trigger}')
        for suffix in ('batch', 'file', 'original', 'move', 'operator'):
            old = 'trial_' + suffix
            new = 'lineage_import_' + suffix
            if old in tables:
                if new in tables:
                    raise ValueError(f'Import history table name conflict: {old} and {new}')
                db.execute(f'ALTER TABLE {old} RENAME TO {new}')
        for table, column in [('lineage_import_file', 'corrected_by'), ('lineage_import_move', 'actor'),
                              ('lineage_import_move', 'target_application'), ('lineage_import_move', 'target_schema')]:
            columns = {row[1] for row in db.execute(f'PRAGMA table_info({table})')}
            if columns and column not in columns:
                db.execute(f'ALTER TABLE {table} ADD COLUMN {column} TEXT')
        statement = ''
        for line in (HERE / 'lineage-import-history-sqlite.sql').read_text(encoding='utf-8').splitlines(keepends=True):
            statement += line
            if sqlite3.complete_statement(statement):
                db.execute(statement)
                statement = ''
        if statement.strip():
            raise ValueError('Incomplete import history SQL')
        db.commit()


def serve(home, port, engine, identity, open_browser=False):
    database = home / 'trial.sqlite3'
    initialize_history(database)
    with ThreadingHTTPServer(('127.0.0.1', port), Handler) as server:
        server.database = database
        server.identity = identity
        server.engine = engine
        server.hosts = {f'127.0.0.1:{port}', f'localhost:{port}'}
        print(f'导入管理试用页 http://127.0.0.1:{port}/', flush=True)
        if open_browser:
            import webbrowser
            webbrowser.open(f'http://127.0.0.1:{port}/')
        server.serve_forever()
