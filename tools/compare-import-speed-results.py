"""Compare a completed optimization run with a previously verified, archived pair.

The old private DB copies may have been reclaimed. Approved row hashes remain the
baseline; unknown differences fail closed. No business database is contacted.
"""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path


def module(name, filename):
    spec=importlib.util.spec_from_file_location(name,Path(__file__).with_name(filename))
    result=importlib.util.module_from_spec(spec);spec.loader.exec_module(result);return result


def read(path):return json.loads(path.read_text(encoding="utf-8"))


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run",type=Path,required=True)
    parser.add_argument("--baseline-proof",type=Path,required=True)
    parser.add_argument("--fixture",type=Path,required=True)
    parser.add_argument("--out",type=Path,required=True)
    args=parser.parse_args()
    pair=module("verified_pairs","compare-full-snapshot-results.py")
    monitor=module("verified_rows","check-full-snapshot-memory.py")
    proof=read(args.baseline_proof);assert proof["verified"] and proof["publishedInputHashesVerified"]
    assert all(item["verified"] for item in proof["tables"].values())
    previous=Path(proof["right"]);old=read(previous/"result.json");new=read(args.run/"result.json")
    before=read(previous/"fingerprints.json");after=read(args.run/"fingerprints.json")
    for result,fp in ((old,before),(new,after)):
        assert result["exitCode"]==0 and not result["stopped"] and result["java"]["verified"]
        assert not result["java"]["readerErrors"] and fp["integrity"]=="ok" and fp["foreignKeyErrors"]==0
        assert result["engine"]=="workspace"
    for key in ("workload","heap","fixtureSha256","flushOwnedFilesSeconds"):
        assert old[key]==new[key],"Unpaired setting: "+key
    assert set(before)==set(after)==set(proof["tables"])|{"integrity","foreignKeyErrors"}
    state=pair.verify_inputs(args.run,read(args.fixture),new)
    assert state==proof["publishedState"],"Published state differs"
    comparisons={}
    for table in proof["tables"]:
        equal=before[table]==after[table];entry={"strictCanonicalRowsEqual":equal}
        if not equal and table in ("payloads","query_nodes"):
            approved=proof["tables"][table].get("semantic")
            if approved:
                assert approved[0]==approved[1]
                expected=approved[1]
                entry["baselineSource"]="prior verified semantic comparison"
            else:
                # Reuse a table from the unchanged fixture ONLY if its entire canonical
                # hash equals the approved old published table; never infer equivalence.
                source=args.fixture.parent/"source.sqlite3"
                original=monitor.fingerprints(source,(table,))[table]
                assert original==before[table],"No archived semantic baseline for "+table
                expected=pair.semantic_table(source,table)
                entry["baselineSource"]="fixture table matched approved canonical hash"
            actual=pair.semantic_table(args.run/"test.sqlite3",table)
            equal=expected==actual
            entry.update(semantic=[expected,actual],semanticRowsEqual=equal,
                         normalization="JSON object key order; query_nodes.search_terms is an unordered set")
        entry["verified"]=equal;comparisons[table]=entry
    verified=all(item["verified"] for item in comparisons.values())
    report={"verified":verified,"workload":new["workload"],"publishedInputHashesVerified":True,
            "publishedState":state,"tables":comparisons,"baselineRun":str(previous),"run":str(args.run.resolve()),
            "baselineProofSha256":hashlib.sha256(args.baseline_proof.read_bytes()).hexdigest(),
            "oldJarSha256":old["jarSha256"],"newJarSha256":new["jarSha256"],
            "scope":"one local component run per case; archived baseline; not target container capacity"}
    if verified:
        old_heap=max(old["java"]["sampledHeapPeak"],old["gc"]["heapBeforeGcPeak"])
        new_heap=max(new["java"]["sampledHeapPeak"],new["gc"]["heapBeforeGcPeak"])
        old_seconds=old["java"]["seconds"];new_seconds=new["java"]["seconds"]
        report["comparison"]={"beforeSeconds":old_seconds,"afterSeconds":new_seconds,
                              "timeReductionPercent":100*(1-new_seconds/old_seconds),
                              "beforeHeapPeak":old_heap,"afterHeapPeak":new_heap,
                              "beforeRssPeak":old["rssPeak"],"afterRssPeak":new["rssPeak"],
                              "beforeDiskPeak":old["databaseAndWorkDiskPeak"],"afterDiskPeak":new["databaseAndWorkDiskPeak"],
                              "beforeWorkspaceDiskPeak":old["workspaceDiskPeak"],"afterWorkspaceDiskPeak":new["workspaceDiskPeak"],
                              "originalLegacySeconds":proof["comparison"]["oldImportSeconds"],
                              "originalLegacyHeapPeak":proof["comparison"]["oldHeapPeak"]}
    args.out.write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding="utf-8")
    print(json.dumps({"verified":verified,"workload":new["workload"],"comparison":report.get("comparison"),
                      "differentTables":[key for key,value in comparisons.items() if not value["verified"]]}))
    if not verified:raise SystemExit(1)


if __name__=="__main__":main()
