"""Validate the existing import engine at decreasing heap limits, on owned copies.

Windows affinity is recorded separately from Linux/Docker limits. This tool does
not deploy an application or modify the source business database.
"""
import argparse
import ctypes
import datetime
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import urllib.request
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[1]


def now():
    return datetime.datetime.now().astimezone().isoformat()


def read(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def save(path, value):
    temporary = path.with_suffix(path.suffix + ".tmp")
    temporary.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding="utf-8")
    temporary.replace(path)


def sha(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(4 * 1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def module(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    loaded = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(loaded)
    return loaded


def code_manifest():
    production = {str(p.relative_to(ROOT)): sha(p) for p in sorted(ROOT.glob("val-*/src/main/java/**/*.java"))}
    reference = (ROOT.parent / "val-app/val-app").resolve()
    intranet = {str(p.relative_to(reference)): sha(p) for p in sorted(reference.glob("val-*/src/main/java/**/*.java"))}
    startup = {str(p.relative_to(ROOT)): sha(p) for p in (
        ROOT / "tools/start-local-gaussdb.ps1", ROOT / "var/gaussdb-test/local-start.json",
        ROOT / "var/gaussdb-test/application-local.yml", ROOT / "var/local-java-service-latest.json") if p.exists()}
    return {"productionJava": production, "intranetReferenceJava": intranet, "startup": startup}


def live_snapshot():
    result = {"observedAt": now(), "businessDatabaseReadOnly": True}
    try:
        with urllib.request.urlopen("http://127.0.0.1:8770/", timeout=3) as response:
            result["httpStatus"] = response.status
    except Exception as error:
        result["httpStatus"] = None
        result["httpErrorType"] = type(error).__name__
    try:
        import psycopg
        config = read(ROOT / "var/gaussdb-test/connection.json")
        endpoint = urlsplit(config["jdbc_url"][5:])
        assert config["schema"] == "lineage_java_test"
        assert endpoint.hostname == "192.168.127.128" and endpoint.path == "/regulation"
        with psycopg.connect(host=endpoint.hostname, port=endpoint.port, dbname="regulation",
                             user=config["username"], password=config["password"], connect_timeout=5) as connection:
            connection.read_only = True
            with connection.cursor() as cursor:
                cursor.execute("SET LOCAL statement_timeout = 10000")
                cursor.execute("SELECT epoch,revision,document_revision,publication_id,catalog_version FROM lineage_java_test.lineage_data_state WHERE id=1")
                result["dataState"] = list(cursor.fetchone())
                cursor.execute("SELECT id,line,filename,hash FROM lineage_java_test.lineage_documents ORDER BY id")
                rows = cursor.fetchall()
                result["documents"] = len(rows)
                result["documentHeadersSha256"] = hashlib.sha256(json.dumps(rows, ensure_ascii=False, separators=(",", ":")).encode()).hexdigest()
                cursor.execute("SELECT COUNT(*) FROM lineage_java_test.lineage_shared_records WHERE kind='jobs' AND active=1")
                result["activeJobs"] = cursor.fetchone()[0]
            connection.rollback()
    except Exception as error:
        result["databaseErrorType"] = type(error).__name__
    return result


def summarize(run):
    value = read(run / "result.json")
    java = value.get("java", {})
    log = (run / "java.log").read_text(encoding="utf-8", errors="replace")
    succeeded = value["exitCode"] == 0 and not value["stopped"] and java.get("verified", False)
    return {"completed": succeeded, "exitCode": value["exitCode"], "stopped": value["stopped"],
            "outOfMemory": "OutOfMemoryError" in log or "Java heap space" in log,
            "heapLimit": value["heap"], "importSeconds": java.get("seconds"),
            "heapPeak": max(java.get("sampledHeapPeak", 0), value["gc"]["heapBeforeGcPeak"]),
            "rssPeak": value["rssPeak"], "privatePeak": value["privatePeak"], "gc": value["gc"],
            "diskPeak": value["databaseAndWorkDiskPeak"], "readerErrors": java.get("readerErrors"),
            "readerRequests": java.get("readerRequests"), "readerVersionRetries": java.get("readerVersionRetries"),
            "maxHeap": java.get("maxHeap"), "availableProcessors": java.get("availableProcessors"),
            "cpuAffinity": value.get("cpuAffinity"), "containerMemoryEnforced": False}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--fixture", type=Path, default=ROOT / "var/full-snapshot-p5-20261104/paired-fixture")
    parser.add_argument("--processors", type=int, default=4)
    args = parser.parse_args()
    phase, jar, fixture = args.out.resolve(), args.jar.resolve(), args.fixture.resolve()
    allowed = (ROOT / "var/full-snapshot-p5-20261104").resolve()
    if not phase.is_relative_to(allowed) or phase == allowed or phase.exists():
        raise ValueError("Use a fresh owned directory under the isolated rehearsal area")
    phase.mkdir(parents=True)
    save(ROOT / "var/import-resource-budget-latest.json", {"path": str(phase), "startedAt": now(), "controllerPid": os.getpid()})
    save(phase / "status.json", {"phase": "preflight", "at": now()})
    helpers = ("tools/check-import-resource-budget.py", "tools/check-full-snapshot-memory.py",
               "tools/FullSnapshotImportRehearsal.java", "tools/compare-full-snapshot-results.py", "tools/check-full-projection.py")
    sources = {name: sha(ROOT / name) for name in helpers}
    before_code = code_manifest()
    save(phase / "source-before.json", before_code)
    before_live = live_snapshot()
    save(phase / "live-before.json", before_live)
    if before_live.get("activeJobs", 0):
        raise RuntimeError("An actual import is active; do not compete with it")
    manifest = {"createdAt": now(), "jarSha256": sha(jar), "fixtureSha256": sha(fixture / "fixture.json"),
                "sourceDatabaseSha256": sha(fixture / "source.sqlite3"), "helperSources": sources,
                "engine": "legacy", "queryMode": "on-demand", "workload": "full", "heaps": ["3g", "2g", "1536m"],
                "processors": args.processors, "flushOwnedFilesSeconds": 2, "javaTimeoutSeconds": 2400,
                "sourceBusinessWrites": False, "containerMemoryEnforced": False,
                "environment": "Windows / Java 17 / owned SQLite mirror / affinity-bound logical CPUs",
                "scope": "complete component import; excludes HTTP, target GaussDB and container limits"}
    save(phase / "matrix-manifest.json", manifest)
    reports = {}
    projection = module("resource_projection", ROOT / "tools/check-full-projection.py")
    try:
        for heap in manifest["heaps"]:
            if heap == "1536m" and not reports["2g"]["completed"]:
                reports[heap] = {"skipped": "2g did not complete; a smaller heap is not attempted"}
                break
            run = phase / ("legacy-" + heap)
            save(phase / "status.json", {"phase": "running", "heap": heap, "at": now(), "finished": reports})
            command = [sys.executable, str(ROOT / "tools/check-full-snapshot-memory.py"), "--fixture", str(fixture),
                       "--jar", str(jar), "--run", str(run), "--engine", "legacy", "--workload", "full", "--heap", heap,
                       "--processors", str(args.processors), "--timeout-seconds", "2400", "--flush-owned-files-seconds", "2"]
            with (phase / ("legacy-" + heap + "-controller.log")).open("wb") as log:
                exit_code = subprocess.run(command, stdout=log, stderr=subprocess.STDOUT).returncode
            if not (run / "result.json").exists():
                raise RuntimeError("Monitor failed before recording a result for " + heap)
            report = summarize(run)
            assert (exit_code == 0) == report["completed"], "Controller and Java success differ"
            reports[heap] = report
            if heap == "3g" and not report["completed"]:
                raise RuntimeError("Baseline failed; inspect before testing smaller heaps")
            if report["completed"]:
                assert report["availableProcessors"] == args.processors
                save(phase / "status.json", {"phase": "verifying", "heap": heap, "at": now(), "finished": reports})
                search = projection.search_fingerprints(run / "test.sqlite3")
                save(run / "search-fingerprints.json", search)
                if heap != "3g":
                    comparison = phase / ("comparison-" + heap + ".json")
                    command = [sys.executable, str(ROOT / "tools/compare-full-snapshot-results.py"),
                               "--left", str(phase / "legacy-3g"), "--right", str(run), "--fixture", str(fixture / "fixture.json"),
                               "--out", str(comparison), "--compare-heap-limits"]
                    with (phase / ("comparison-" + heap + ".log")).open("wb") as log:
                        subprocess.run(command, stdout=log, stderr=subprocess.STDOUT, check=True)
                    assert search == read(phase / "legacy-3g/search-fingerprints.json"), "Search fields differ"
                    report["semanticsVerified"] = read(comparison)["verified"]
                    report["searchGroupsVerified"] = len(search)
                    ratio = report["importSeconds"] / reports["3g"]["importSeconds"]
                    report["timeRatioTo3g"] = ratio
                    report["withinPreliminary25PercentSlowdown"] = ratio <= 1.25
                else:
                    fp = read(run / "fingerprints.json")
                    assert fp["integrity"] == "ok" and fp["foreignKeyErrors"] == 0
            save(phase / "summary.json", {"localMatrix": reports, "containerVerified": False, "at": now()})
        assert sources == {name: sha(ROOT / name) for name in helpers}, "Helper code changed during the matrix"
        after_code, after_live = code_manifest(), live_snapshot()
        save(phase / "source-after.json", after_code)
        save(phase / "live-after.json", after_live)
        assert before_code == after_code, "Application code or startup configuration changed"
        assert manifest["sourceDatabaseSha256"] == sha(fixture / "source.sqlite3"), "Original SQLite fixture changed"
        preserved = all(before_live.get(key) == after_live.get(key) for key in ("dataState", "documents", "documentHeadersSha256"))
        verified_live = preserved and "dataState" in before_live and "dataState" in after_live
        save(phase / "summary.json", {"localMatrix": reports, "containerVerified": False, "sourceUnchanged": True,
                                      "fixtureUnchanged": True, "liveDataUnchangedVerified": verified_live, "at": now()})
        save(phase / "status.json", {"phase": "local-matrix-complete", "finished": reports, "containerVerified": False, "at": now()})
        print(json.dumps({"localMatrixCompleted": True, "results": reports, "containerVerified": False}), flush=True)
    except Exception as error:
        save(phase / "status.json", {"phase": "failed", "error": str(error), "finished": reports, "at": now()})
        raise


if __name__ == "__main__":
    main()
