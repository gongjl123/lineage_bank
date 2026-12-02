"""Read-only SQL classification comparison against the user's Python V6 implementation."""
import argparse, collections, hashlib, importlib.util, json, os, sqlite3, subprocess, sys, zipfile
from pathlib import Path

sys.dont_write_bytecode = True
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--v6', type=Path, required=True)
parser.add_argument('--jar', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
parser.add_argument('--corpus', type=Path)
args = parser.parse_args()
root = Path(__file__).resolve().parents[1]
run = args.out.resolve(); run.mkdir(parents=True, exist_ok=True)
spec = importlib.util.spec_from_file_location('v6_value_lineage', args.v6 / 'lineage/value_lineage.py')
v6 = importlib.util.module_from_spec(spec); spec.loader.exec_module(v6)
corpus = args.corpus or run / 'corpus.jsonl'
if not args.corpus:
    unique = {}
    with sqlite3.connect((root/'var/lineage.sqlite3').as_uri()+'?mode=ro', uri=True) as db:
        db.execute('PRAGMA query_only=ON')
        for detail, filename in db.execute('SELECT r.detail,d.filename FROM relations r JOIN documents d ON d.id=r.document_id'):
            row = json.loads(detail); logic = row.get('logic') or {}
            target = row.get('original_target', row['target'])
            key = json.dumps([target, logic], sort_keys=True, ensure_ascii=False)
            if key in unique:
                unique[key]['occurrences'] += 1
            else:
                unique[key] = dict(id=hashlib.sha256(key.encode()).hexdigest(), target=target, logic=logic,
                    filename=filename, occurrences=1,
                    v6_parsed=v6._parse_sql(str(logic.get('sql_fragment') or '').strip()) is not None,
                    v6_supplies=v6.logic_supplies_target_value(target, logic))
    with corpus.open('w', encoding='utf-8') as out:
        for row in unique.values(): out.write(json.dumps(row, ensure_ascii=False)+'\n')
    print(json.dumps(dict(stage='corpus', pairs=len(unique))), flush=True)
with zipfile.ZipFile(args.jar) as jar:
    for name in jar.namelist():
        if name.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')) and not name.endswith('/'):
            dest = (run/name).resolve(); assert run in dest.parents
            dest.parent.mkdir(parents=True, exist_ok=True); dest.write_bytes(jar.read(name))
classes = run/'classes'; classes.mkdir(exist_ok=True)
java = Path('C:/Program Files/Java/jdk-17/bin')
cp = os.pathsep.join(str(run/p) for p in ['classes', 'BOOT-INF/classes', 'BOOT-INF/lib/*'])
with (run/'probe.log').open('wb') as log:
    subprocess.run([str(java/'javac.exe'), '-encoding', 'UTF-8', '-cp', cp, '-d', str(classes),
        str(root/'tools/SqlCompatibilityProbe.java')], check=True, stdout=log, stderr=subprocess.STDOUT, creationflags=0x08000000)
    subprocess.run([str(java/'java.exe'), '-Xmx768m', '-Dfile.encoding=UTF-8', '-cp', cp,
        'SqlCompatibilityProbe', str(corpus.resolve()), str(run/'outcomes.jsonl')], check=True,
        stdout=log, stderr=subprocess.STDOUT, timeout=600, creationflags=0x08000000)
rows = {r['id']:r for r in map(json.loads, corpus.read_text(encoding='utf-8').splitlines())}
outcomes = list(map(json.loads, (run/'outcomes.jsonl').read_text(encoding='utf-8').splitlines()))
assert len(outcomes) == len(rows)
gaps=[]; differences=[]; reasons=collections.Counter()
for actual in outcomes:
    expected=rows[actual['id']]; reasons[actual['reason']]+=expected['occurrences']
    item=dict(**expected, java=actual)
    if actual['reason']=='parse_failed' and expected['v6_parsed']: gaps.append(item)
    if actual['supplies_target_value']!=expected['v6_supplies']: differences.append(item)
summary=dict(pairs=len(rows), relations=sum(r['occurrences'] for r in rows.values()),
    v6_parsed_java_failed=len(gaps), decision_differences=len(differences), reasons=dict(reasons),
    source_database_read_only=True, jar_sha256=hashlib.file_digest(args.jar.open('rb'),'sha256').hexdigest())
for name,value in [('summary',summary),('parse-gaps',gaps),('decision-differences',differences)]:
    (run/(name+'.json')).write_text(json.dumps(value,ensure_ascii=False,indent=2),encoding='utf-8')
print(json.dumps(summary,ensure_ascii=False),flush=True)
