import json
import re
from urllib.parse import parse_qs

import psycopg
from psycopg import sql
from psycopg.rows import dict_row

from trial_server import Handler, batch_documents, batch_ownership, page_window


def row_dicts(db, query, values):
    with db.cursor(row_factory=dict_row) as cursor:
        return cursor.execute(query, values).fetchall()


class GaussHandler(Handler):
    def show_history(self, route, params):
        try:
            with self.server.connect_db() as db:
                db.read_only = True
                db.execute(sql.SQL('SET LOCAL search_path TO {},pg_catalog').format(sql.Identifier(self.server.history_schema)))
                self.read_history(db, route, params)
        except psycopg.Error as error:
            self.log_error('Gauss history read failed: %s', error)
            if not getattr(self, 'streaming', False):
                self.reply(503, {'code': '503', 'msg': 'GaussDB 导入记录暂时不可用'})

    def read_history(self, db, route, params):
        if not route and self.command == 'GET':
            total = db.execute('SELECT count(*) FROM lineage_import_batch').fetchone()[0]
            rows = row_dicts(db, '''SELECT id,submitted,actor,status,total,application,error,
                coalesce((summary::json->>'added')::int,0) AS added,
                coalesce((summary::json->>'updated')::int,0) AS updated
                FROM lineage_import_batch ORDER BY submitted DESC,id LIMIT %s OFFSET %s''', page_window(params))
            for record in rows:
                record['ownership'] = batch_ownership(db, record['id'], '%s')
                counts = db.execute('SELECT outcome,count(*),sum(size) FROM lineage_import_file WHERE batch=%s GROUP BY outcome', (record['id'],)).fetchall()
                record['bytes'] = sum(int(size) for _, _, size in counts)
                outcomes = {kind: count for kind, count, _ in counts}
                for kind in ('duplicate','skipped','empty','failed','uncommitted'):
                    record[kind] = outcomes.get(kind, 0) if record['status'] != 'processing' else 0
            self.ok({'rows': rows, 'total': total})
            return
        match = re.fullmatch(r'/([0-9a-f]{32})/(files|documents|zip|file/\d+)', route)
        if not match or not db.execute('SELECT 1 FROM lineage_import_batch WHERE id=%s', (match[1],)).fetchone():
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
            self.ok({'documents': batch_documents(db, batch, '%s')})
            return
        where = 'f.batch=%s AND strpos(lower(f.name),lower(%s))>0'
        values = [batch, params.get('q', [''])[0]]
        if 'items' in params:
            items = json.loads(params['items'][0])
            if not isinstance(items, list) or not 0 < len(items) <= 5000 or any(type(item) is not int or item < 0 for item in items):
                raise ValueError('请选择需要下载的文件')
            where += ' AND f.item=ANY(%s::int[])'
            values.append(items)
        if action == 'files':
            count, size = db.execute('SELECT count(*),coalesce(sum(size),0) FROM lineage_import_file f WHERE '+where, values).fetchone()
            query = '''SELECT f.item,f.name,f.size,f.outcome,f.corrected,f.corrected_by,f.original_schema AS "originalSchema",
                d.id AS doc,d.hash,d.application,d.import_schema AS schema FROM lineage_import_file f LEFT JOIN lineage_documents d ON d.id=f.doc
                WHERE '''+where+' ORDER BY f.item LIMIT %s OFFSET %s'
            rows = row_dicts(db, query, [*values, *page_window(params)])
            self.ok({'total': count, 'bytes': int(size), 'rows': rows})
            return
        if action.startswith('file/'):
            where += ' AND f.item=%s'
            values.append(int(action.split('/')[1]))
        entries = db.execute('SELECT f.digest,f.name,f.size FROM lineage_import_file f WHERE '+where+' ORDER BY f.item', values).fetchall()

        def copy_original(entry, target):
            digest, _, size = entry
            offset = 0
            while offset < size:
                block = db.execute('SELECT substring(content from %s::int for %s::int) FROM lineage_import_original WHERE digest=%s',
                                   (offset+1, min(1024*1024, size-offset), digest)).fetchone()
                if not block or not block[0]:
                    raise OSError('归档原件不完整')
                target.write(block[0])
                offset += len(block[0])

        self.send_originals(batch, action, entries, copy_original)
