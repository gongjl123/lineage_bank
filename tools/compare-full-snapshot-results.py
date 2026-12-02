"""Verify completed paired imports before reporting any memory reduction."""
import argparse
import hashlib
import json
from pathlib import Path
import sqlite3


def semantic_table(database, suffix):
    """Known non-semantic differences only: JSON key order and search-term set order."""
    db=sqlite3.connect(f"file:{database.as_posix()}?mode=ro",uri=True)
    table="lineage_"+suffix
    columns=[row[1] for row in db.execute(f'PRAGMA table_info("{table}")')]
    if suffix=="query_nodes":
        selected=columns
    elif suffix=="payloads":
        selected=columns
    else:
        raise ValueError("No additional normalization is allowed for this table")
    count,total=0,0
    sql="SELECT "+",".join('"'+c+'"' for c in selected)+f' FROM "{table}"'
    for row in db.execute(sql):
        values=[]
        for column,value in zip(selected,row):
            if isinstance(value,bytes):
                try:value=json.loads(value.decode("utf-8"))
                except (ValueError,UnicodeDecodeError):value={"binarySha256":hashlib.sha256(value).hexdigest()}
            elif isinstance(value,str) and value[:1] in ("{","["):
                try:value=json.loads(value)
                except ValueError:pass
            if column=="search_terms" and isinstance(value,list):value=sorted(set(value))
            values.append(value)
        encoded=json.dumps(values,sort_keys=True,ensure_ascii=False,separators=(",",":")).encode()
        total=(total+int.from_bytes(hashlib.sha256(encoded).digest(),"big"))%(1<<256);count+=1
    db.close()
    return {"rows":count,"multisetSha256Sum":f"{total:064x}"}


def verify_inputs(run,fixture,result):
    db=sqlite3.connect(f"file:{(run/'test.sqlite3').as_posix()}?mode=ro",uri=True)
    hashes=dict(db.execute('SELECT id,hash FROM lineage_documents'))
    assert len(hashes)==len(fixture["documents"]),"Published document count differs"
    for index,row in enumerate(fixture["documents"]):
        changed=result["workload"]=="full" or result["workload"]=="partial" and index<20
        assert hashes.get(row["id"])==row["changedSha256"] if changed else hashes.get(row["id"])==row["hash"],"Published input hash differs"
    state=db.execute('SELECT epoch,revision,document_revision,catalog_version FROM lineage_data_state WHERE id=1').fetchone()
    db.close()
    return list(state)


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("--left",type=Path,required=True)
    parser.add_argument("--right",type=Path,required=True)
    parser.add_argument("--fixture",type=Path,required=True)
    parser.add_argument("--out",type=Path,required=True)
    parser.add_argument("--compare-heap-limits",action="store_true",
                        help="Opt in to a heap-size comparison; require the same JAR, engine and CPU settings")
    args=parser.parse_args()
    left,right=args.left.resolve(),args.right.resolve()
    fixture=json.loads(args.fixture.read_text(encoding="utf-8"))
    results=[json.loads((run/"result.json").read_text(encoding="utf-8")) for run in (left,right)]
    fingerprints=[json.loads((run/"fingerprints.json").read_text(encoding="utf-8")) for run in (left,right)]
    for result,fp in zip(results,fingerprints):
        assert result["exitCode"]==0 and not result["stopped"] and result["java"]["verified"]
        assert not result["java"]["readerErrors"] and fp["integrity"]=="ok" and fp["foreignKeyErrors"]==0
    paired=("workload","fixtureSha256","flushOwnedFilesSeconds")
    paired += ("jarSha256","engine","processors","projectionOverlay") if args.compare_heap_limits else ("heap",)
    for key in paired:
        assert results[0][key]==results[1][key],f"Unpaired benchmark setting: {key}"
    if args.compare_heap_limits:
        assert results[0].get("cpuAffinity")==results[1].get("cpuAffinity"),"CPU affinity differs"
        assert results[0]["helperSources"]==results[1]["helperSources"],"Helper code differs"
    states=[verify_inputs(run,fixture,result) for run,result in zip((left,right),results)]
    assert states[0]==states[1],"Published revision differs"
    comparisons={}
    for table in fingerprints[0]:
        if table in ("integrity","foreignKeyErrors"):continue
        equal=fingerprints[0][table]==fingerprints[1][table]
        entry={"strictCanonicalRowsEqual":equal}
        if not equal and table in ("payloads","query_nodes"):
            semantic=[semantic_table(run/"test.sqlite3",table) for run in (left,right)]
            entry.update(semanticRowsEqual=semantic[0]==semantic[1],semantic=semantic,
                         normalization="JSON object key order; query_nodes.search_terms is an unordered search-term set")
            equal=semantic[0]==semantic[1]
        entry["verified"]=equal;comparisons[table]=entry
    verified=all(item["verified"] for item in comparisons.values())
    report={"verified":verified,"workload":results[0]["workload"],"heap":results[0]["heap"],
            "publishedState":states[0],"publishedInputHashesVerified":True,"tables":comparisons,
            "left":str(left),"right":str(right)}
    report["heapLimitComparison"]={"enabled":args.compare_heap_limits,"left":results[0]["heap"],"right":results[1]["heap"]}
    if verified:
        old,new=results
        old_heap=max(old["java"]["sampledHeapPeak"],old["gc"]["heapBeforeGcPeak"])
        new_heap=max(new["java"]["sampledHeapPeak"],new["gc"]["heapBeforeGcPeak"])
        report["comparison"]={"oldHeapPeak":old_heap,"newHeapPeak":new_heap,
                              "heapReductionPercent":100*(1-new_heap/old_heap),
                              "oldRssPeak":old["rssPeak"],"newRssPeak":new["rssPeak"],
                              "rssReductionPercent":100*(1-new["rssPeak"]/old["rssPeak"]),
                              "oldImportSeconds":old["java"]["seconds"],"newImportSeconds":new["java"]["seconds"],
                              "newWorkspaceDiskPeak":new["workspaceDiskPeak"]}
    args.out.write_text(json.dumps(report,indent=2,ensure_ascii=False),encoding="utf-8")
    print(json.dumps({"verified":verified,"workload":report["workload"],"differentTables":[t for t,r in comparisons.items() if not r["verified"]]}))
    if not verified:raise SystemExit(1)


if __name__=="__main__":main()
