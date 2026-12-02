"""Run a paired complete import with an opt-in, test-only ordered-merge overlay.

Uses only the preserved local SQLite mirror and copied JSON files. Neither the
running application nor the business database is an input/output endpoint.
"""
import argparse
import datetime
import hashlib
import importlib.util
import json
import re
from pathlib import Path
import sqlite3
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def save(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding="utf-8")


def sha(path):
    result = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            result.update(block)
    return result.hexdigest()


def search_fingerprints(database):
    """Include every search field. Normalize JSON key order only for JSON text.

    Non-JSON search text stays byte-for-byte significant. Physical query-record
    ordinals/IDs have JVM-dependent ordering and are checked by existing tests.
    """
    groups = {}
    with sqlite3.connect(database.resolve().as_uri() + "?mode=ro", uri=True) as db:
        columns = "view_name,kind,source,target,source_parent,target_parent,code,severity,search_text"
        for row in db.execute("SELECT " + columns + " FROM lineage_query_records"):
            values = list(row)
            if row[1] in ("EVIDENCE", "DEFINITION"):
                values[-1] = json.loads(values[-1])
            data = json.dumps(values, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode()
            key = row[0] + ":" + row[1]
            count, total = groups.get(key, (0, 0))
            groups[key] = (count + 1, (total + int.from_bytes(hashlib.sha256(data).digest(), "big")) % (1 << 256))
        state = db.execute("SELECT epoch,revision,document_revision,catalog_version,publication_id FROM lineage_data_state WHERE id=1").fetchone()
        marker = db.execute("SELECT epoch,revision,document_revision,catalog_version,publication_id FROM lineage_query_state WHERE id=1").fetchone()
        assert state == marker, "Query projection and business publication differ"
        assert db.execute("SELECT format_version FROM lineage_query_state WHERE id=1").fetchone()[0] == 3
    return {key: {"rows": count, "multisetSha256Sum": f"{total:064x}"} for key, (count, total) in groups.items()}


def phases(run):
    result = {}
    log = (run / "java.log").read_text(encoding="utf-8", errors="replace")
    for kind, millis in re.findall(r"IMPORT_STAGE ([a-z-]+) ms=(\d+)", log):
        result[kind] = int(millis) / 1000
    raw = re.search(r"stage=raw-built documents=\d+ elapsed_ms=(\d+)", log)
    mapped = re.search(r"stage=mapped-built documents=\d+ elapsed_ms=(\d+)", log)
    if raw:
        result["raw-graph"] = int(raw[1]) / 1000
    if mapped and raw:
        result["mapping-and-business-tags"] = (int(mapped[1]) - int(raw[1])) / 1000
    for line in log.splitlines():
        if line.startswith("COMPACT_STAGE "):
            result["compactWorkspace"] = json.loads(line[len("COMPACT_STAGE "):])
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--fixture", type=Path, default=ROOT / "var/full-snapshot-p5-20261104/paired-fixture")
    parser.add_argument("--resume", action="store_true")
    args = parser.parse_args()
    phase, fixture, jar = args.out.resolve(), args.fixture.resolve(), args.jar.resolve()
    allowed = (ROOT / "var/full-snapshot-p5-20261104").resolve()
    if not phase.is_relative_to(allowed) or phase == allowed:
        raise ValueError("Use a task-owned directory under the isolated rehearsal area")
    phase.mkdir(parents=True, exist_ok=True)
    assert read(phase / "smoke/result.json")["verified"], "Complete overlay integration checks first"
    sources = [ROOT / p for p in ("tools/check-full-snapshot-memory.py", "tools/FullSnapshotImportRehearsal.java",
               "tools/prototypes/CompactProjectionStage.java", "tools/prototypes/prepare_full_projection_overlay.py")]
    source_hashes = {str(p.relative_to(ROOT)): sha(p) for p in sources}
    manifest = {"jarSha256": sha(jar), "fixtureSha256": sha(fixture / "fixture.json"), "helperSources": source_hashes,
                "workload": "full", "heap": "3g", "flushOwnedFilesSeconds": 2,
                "businessDatabaseConnected": False, "liveApplicationModified": False,
                "scope": "component import including parsing, both graphs, business tags, base/query writes and publication; excludes HTTP upload and queue"}
    if (phase / "pair-manifest.json").exists():
        assert args.resume and read(phase / "pair-manifest.json") == manifest, "Pair inputs or sources changed"
    else:
        save(phase / "pair-manifest.json", manifest)
    try:
        for mode in ("baseline", "compact"):
            run = phase / (mode + "-full")
            if run.exists():
                assert args.resume and read(run / "result.json")["exitCode"] == 0, "Inspect the interrupted run before resuming"
                continue
            save(phase / "status.json", {"phase": "running", "variant": mode, "startedAt": datetime.datetime.now().astimezone().isoformat()})
            print(json.dumps({"phase": "starting-full-import", "variant": mode}), flush=True)
            command = [sys.executable, str(ROOT / "tools/check-full-snapshot-memory.py"), "--fixture", str(fixture),
                       "--jar", str(jar), "--run", str(run), "--engine", "workspace", "--workload", "full",
                       "--projection-overlay", mode, "--flush-owned-files-seconds", "2"]
            with (phase / (mode + "-controller.log")).open("wb") as log:
                code = subprocess.run(command, stdout=log, stderr=subprocess.STDOUT).returncode
            if code:
                raise RuntimeError(mode + " complete import failed; inspect its controller and Java logs")
        save(phase / "status.json", {"phase": "comparing", "startedAt": datetime.datetime.now().astimezone().isoformat()})
        comparison = phase / "comparison.json"
        command = [sys.executable, str(ROOT / "tools/compare-full-snapshot-results.py"), "--left", str(phase / "baseline-full"),
                   "--right", str(phase / "compact-full"), "--fixture", str(fixture / "fixture.json"), "--out", str(comparison)]
        with (phase / "comparison.log").open("wb") as log:
            code = subprocess.run(command, stdout=log, stderr=subprocess.STDOUT).returncode
        if code:
            raise RuntimeError("Published results differ; inspect comparison.json before reporting performance")
        searches = {mode: search_fingerprints(phase / (mode + "-full/test.sqlite3")) for mode in ("baseline", "compact")}
        save(phase / "search-comparison.json", {"verified": searches["baseline"] == searches["compact"], "groups": searches})
        assert searches["baseline"] == searches["compact"], "Search projection content differs"
        report = read(comparison)
        report["phases"] = {mode: phases(phase / (mode + "-full")) for mode in ("baseline", "compact")}
        report["searchProjectionVerified"] = True
        report["timeReductionPercent"] = 100 * (1 - report["comparison"]["newImportSeconds"] / report["comparison"]["oldImportSeconds"])
        save(comparison, report)
        assert source_hashes == {str(p.relative_to(ROOT)): sha(p) for p in sources}, "Sources changed during paired timing"
        save(phase / "status.json", {"phase": "verified", "completedAt": datetime.datetime.now().astimezone().isoformat()})
        print(json.dumps({"verified": True, "comparison": report["comparison"], "phases": report["phases"]}), flush=True)
    except Exception as error:
        save(phase / "status.json", {"phase": "failed", "error": str(error), "at": datetime.datetime.now().astimezone().isoformat()})
        raise


if __name__ == "__main__":
    main()
