"""Isolated stage-level proof, never an application import or business database writer.

Replays the three persisted projection tables of the preserved SQLite fixture. Full
and partial cases inject a declared diagnostic field into candidate JSON records;
these are controlled row-diff cases, not equivalent to full JSON import workloads.
"""
import argparse
import ctypes
import datetime
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import sqlite3
import subprocess
import time
import zipfile

ROOT = Path(__file__).resolve().parents[1]
TABLES = ("entities", "derivations", "relations")


def save(path, data):
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")


def sha(path):
    result = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            result.update(block)
    return result.hexdigest()


def readonly(path):
    return sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True)


def template(source, target):
    if target.exists():
        raise ValueError("Do not overwrite a prepared fixture")
    counts = {}
    with readonly(source) as old, sqlite3.connect(target) as new:
        new.execute("PRAGMA journal_mode=OFF")
        new.execute("PRAGMA synchronous=OFF")
        new.execute("CREATE TABLE lineage_documents(id TEXT PRIMARY KEY)")
        new.executemany("INSERT INTO lineage_documents VALUES (?)", old.execute("SELECT id FROM lineage_documents ORDER BY id"))
        for name in TABLES:
            table = "lineage_" + name
            new.execute(old.execute("SELECT sql FROM sqlite_master WHERE name=?", (table,)).fetchone()[0])
            order = "CASE WHEN id LIKE 'column:%' THEN 1 ELSE 0 END,id" if name == "entities" else "id"
            cursor = old.execute(f"SELECT * FROM {table} ORDER BY {order}")
            query = f"INSERT INTO {table} VALUES ({','.join('?' for _ in cursor.description)})"
            pending, size, total = [], 0, 0
            for row in cursor:
                weight = sum(3 * len(v) + 64 if isinstance(v, str) else 32 for v in row)
                if pending and (len(pending) >= 500 or size + weight > 4 * 1024**2):
                    new.executemany(query, pending)
                    pending, size = [], 0
                pending.append(row)
                size += weight
                total += 1
            if pending:
                new.executemany(query, pending)
            counts[name] = total
        new.commit()
        assert new.execute("PRAGMA integrity_check").fetchone()[0] == "ok"
        assert not new.execute("PRAGMA foreign_key_check").fetchall()
    return counts


def run_child(command, run):
    spec = importlib.util.spec_from_file_location("memory", ROOT / "tools/check-full-snapshot-memory.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel.OpenProcess.restype = ctypes.c_void_p
    kernel.CloseHandle.argtypes = [ctypes.c_void_p]
    kernel.CreateFileW.restype = ctypes.c_void_p
    kernel.CreateFileW.argtypes = [ctypes.c_wchar_p, ctypes.c_ulong, ctypes.c_ulong, ctypes.c_void_p,
                                  ctypes.c_ulong, ctypes.c_ulong, ctypes.c_void_p]
    kernel.FlushFileBuffers.argtypes = [ctypes.c_void_p]
    psapi = ctypes.WinDLL("psapi", use_last_error=True)
    psapi.GetProcessMemoryInfo.argtypes = [ctypes.c_void_p, ctypes.POINTER(module.Memory), ctypes.c_ulong]
    peak_rss, peak_private, peak_disk, flush_count = 0, 0, 0, 0
    flushed = 0.0
    started = time.monotonic()
    with (run / "java.log").open("wb") as log:
        child = subprocess.Popen(command, cwd=run, stdout=log, stderr=subprocess.STDOUT,
                                 creationflags=subprocess.CREATE_NO_WINDOW)
        save(run / "process.json", {"pid": child.pid, "command": command})
        handle = kernel.OpenProcess(0x0400 | 0x0010, False, child.pid)
        try:
            while child.poll() is None:
                mem = module.Memory()
                mem.cb = ctypes.sizeof(mem)
                if not psapi.GetProcessMemoryInfo(handle, ctypes.byref(mem), mem.cb):
                    raise ctypes.WinError(ctypes.get_last_error())
                peak_rss = max(peak_rss, int(mem.PeakWorkingSetSize))
                peak_private = max(peak_private, int(mem.PrivateUsage))
                now = time.monotonic()
                if now - flushed >= 2:
                    owned = list(run.glob("*.sqlite3*")) + list((run / "work").glob("lineage-work-*/work.sqlite3"))
                    peak_disk = max(peak_disk, sum(p.stat().st_size for p in owned if p.exists()))
                    for path in owned:
                        if path.suffix == ".sqlite3-shm":
                            continue
                        resolved = path.resolve()
                        if not resolved.is_relative_to(run.resolve()):
                            raise ValueError("Unexpected flush path")
                        file = kernel.CreateFileW(str(resolved), 0x40000000, 7, None, 3, 128, None)
                        if file == ctypes.c_void_p(-1).value:
                            error = ctypes.get_last_error()
                            if error in (2, 3):
                                continue
                            raise ctypes.WinError(error)
                        try:
                            if not kernel.FlushFileBuffers(file):
                                raise ctypes.WinError(ctypes.get_last_error())
                            flush_count += 1
                        finally:
                            kernel.CloseHandle(file)
                    host = module.HostMemory()
                    host.length = ctypes.sizeof(host)
                    kernel.GlobalMemoryStatusEx(ctypes.byref(host))
                    if host.available < 700 * 1024**2 or shutil.disk_usage(run).free < 8 * 1024**3:
                        raise RuntimeError("Host memory or disk guard")
                    flushed = time.monotonic()
                if now - started > 1800:
                    raise TimeoutError("Stage proof exceeded 30 minutes")
                time.sleep(.2)
            if child.returncode:
                raise RuntimeError(f"Probe failed ({child.returncode}); see {run / 'java.log'}")
        finally:
            if child.poll() is None:
                child.terminate()
                child.wait(timeout=30)
            kernel.CloseHandle(handle)
    result = json.loads((run / "result.json").read_text(encoding="utf-8"))
    result["rssPeakIncludingVerification"] = peak_rss
    result["privatePeakIncludingVerification"] = peak_private
    result["databaseAndWorkDiskPeak"] = peak_disk
    result["flushCount"] = flush_count
    result["flushOwnedFilesSeconds"] = 2
    peaks = []
    for line in (run / "gc.log").read_text(encoding="utf-8").splitlines():
        match = re.search(r"\[(\d+)ms\].*?\b(\d+)M->\d+M", line)
        if match and result["measurementStartUptimeMillis"] <= int(match[1]) <= result["measurementEndUptimeMillis"]:
            peaks.append(int(match[2]) * 1024**2)
    result["heapPeak"] = max([result["sampledHeapPeak"]] + peaks)
    result["verified"] = True
    save(run / "result.json", result)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--fixture", type=Path, default=ROOT / "var/full-snapshot-p5-20261104/paired-fixture/source.sqlite3")
    parser.add_argument("--workloads", nargs="+", choices=("none", "partial", "full"), default=["none", "partial", "full"])
    parser.add_argument("--selftest-only", action="store_true")
    parser.add_argument("--candidate", choices=("staged", "compact"), default="compact")
    parser.add_argument("--label", default="", help="Separate repeat runs without overwriting evidence")
    parser.add_argument("--reverse-order", action="store_true")
    parser.add_argument("--resume", action="store_true")
    args = parser.parse_args()
    if args.label and not args.label.isalnum():
        raise ValueError("Use an alphanumeric run label")
    phase, fixture, jar = args.out.resolve(), args.fixture.resolve(), args.jar.resolve()
    if not phase.is_relative_to(ROOT / "var") or phase == ROOT / "var":
        raise ValueError("Use an isolated directory under var")
    phase.mkdir(parents=True, exist_ok=True)
    if shutil.disk_usage(phase).free < 12 * 1024**3:
        raise RuntimeError("Insufficient space for isolated proof")
    unpacked, helper = phase / "unpacked", phase / "helper"
    if not unpacked.exists():
        unpacked.mkdir()
        with zipfile.ZipFile(jar) as archive:
            for entry in archive.infolist():
                if entry.filename.startswith(("BOOT-INF/classes/", "BOOT-INF/lib/")):
                    target = (unpacked / entry.filename).resolve()
                    if not target.is_relative_to(unpacked):
                        raise ValueError("Invalid archive entry")
                    archive.extract(entry, unpacked)
    helper.mkdir(exist_ok=True)
    cp = str(unpacked / "BOOT-INF/classes") + os.pathsep + str(unpacked / "BOOT-INF/lib/*")
    java = Path(r"C:\Program Files\Java\jdk-17\bin")
    sources = [ROOT / "tools/prototypes" / name for name in ("StructuredProjectionStage.java", "CompactProjectionStage.java", "ProjectionStageProbe.java")]
    source_hashes = {str(p.relative_to(ROOT)): sha(p) for p in sources}
    if (phase / "fixture.json").exists():
        saved = json.loads((phase / "fixture.json").read_text(encoding="utf-8"))
        if saved["prototypeSources"] != source_hashes or saved["jarSha256"] != sha(jar):
            raise ValueError("Source or baseline changed; use a new proof directory")
    with (phase / "compile.log").open("wb") as log:
        subprocess.run([str(java / "javac.exe"), "-encoding", "UTF-8", "-cp", cp, "-d", str(helper), *map(str, sources)], stdout=log, stderr=subprocess.STDOUT, check=True)
    command = [str(java / "java.exe"), "-Xms256m", "-Xmx1g", "-XX:+ExitOnOutOfMemoryError", "-Dfile.encoding=UTF-8",
               "-Xlog:gc:file=gc.log:uptimemillis", "-cp", str(helper) + os.pathsep + cp,
               "com.icbc.val.infrastructure.lineage.repository.impl.ProjectionStageProbe"]
    selftest = phase / "selftest"
    if not selftest.exists():
        with (phase / "selftest.log").open("wb") as log:
            subprocess.run(command + ["selftest", str(selftest)], cwd=phase, stdout=log, stderr=subprocess.STDOUT, check=True)
    assert json.loads((selftest / "result.json").read_text(encoding="utf-8"))["verified"]
    print(json.dumps({"phase": "selftest-passed"}), flush=True)
    if args.selftest_only:
        return
    snapshot = phase / "projection-fixture.sqlite3"
    if not snapshot.exists():
        counts = template(fixture, snapshot)
        save(phase / "fixture.json", {"source": str(fixture), "sourceBytes": fixture.stat().st_size,
             "sourceMtimeNs": fixture.stat().st_mtime_ns, "projectionRows": counts, "fixtureSha256": sha(snapshot),
             "fixtureBytes": snapshot.stat().st_size, "sourceOpenedReadOnly": True,
             "businessDatabaseConnected": False, "jarSha256": sha(jar),
             "prototypeSources": source_hashes,
             "workloadDefinition": "none: same rows; partial: diagnostic JSON field changed in first 20 documents; full: field changed in every candidate row",
             "excluded": ["JSON import parsing", "graph construction", "query projections", "application version publication", "GaussDB network/driver"]})
    results = {}
    for case_index, workload in enumerate(args.workloads):
        # Alternate order; a second full pair can be requested separately to inspect warm-cache bias.
        engines = ("baseline", args.candidate) if case_index % 2 == 0 else (args.candidate, "baseline")
        if args.reverse_order:
            engines = tuple(reversed(engines))
        for engine in engines:
            run = phase / (workload + "-" + engine + ("-" + args.label if args.label else ""))
            if run.exists():
                if not args.resume:
                    raise ValueError("Existing run requires --resume")
                result = json.loads((run / "result.json").read_text(encoding="utf-8"))
                assert result["verified"]
            else:
                run.mkdir()
                shutil.copyfile(snapshot, run / "target.sqlite3")
                print(json.dumps({"phase": "running", "workload": workload, "engine": engine}), flush=True)
                result = run_child(command + [str(run), str(snapshot), engine, workload], run)
            results[workload + "-" + engine] = result
            print(json.dumps({"phase": "verified", "workload": workload, "engine": engine,
                  "seconds": result["seconds"], "heapMiB": result["heapPeak"] / 1024**2}), flush=True)
        baseline, staged = results[workload + "-baseline"], results[workload + "-" + args.candidate]
        assert baseline["verification"] == staged["verification"]
        assert {k: baseline["changes"].get(k, 0) for k in ("added", "updated", "removed")} == {
            k: staged["changes"].get(k, 0) for k in ("added", "updated", "removed")}
    manifest = json.loads((phase / "fixture.json").read_text(encoding="utf-8"))
    assert sha(snapshot) == manifest["fixtureSha256"]
    assert fixture.stat().st_size == manifest["sourceBytes"] and fixture.stat().st_mtime_ns == manifest["sourceMtimeNs"]
    output = phase / ("comparison" + ("-" + args.label if args.label else "") + ".json")
    save(output, {"verified": True, "scope": "projection row comparison and base-table write only",
         "generatedAt": datetime.datetime.now().astimezone().isoformat(), "results": results,
         "fixtureUnchanged": True, "applicationChanged": False, "formalImportSubmitted": False})
    print(json.dumps({"phase": "all-cases-verified", "output": str(output)}), flush=True)


if __name__ == "__main__":
    main()
