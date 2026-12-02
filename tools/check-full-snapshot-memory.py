"""Run ONE isolated full-corpus import. Never connects to the business database.

The fixture is produced by prepare-full-snapshot-fixture.py. Use the same heap,
fixture and workload for both engines; keep results even when the child fails.
"""
import argparse
import ctypes
import hashlib
import importlib.util
import json
import os
import re
from pathlib import Path, PureWindowsPath
import shutil
import sqlite3
import subprocess
import time
import zipfile


class Memory(ctypes.Structure):
    _fields_ = [("cb", ctypes.c_ulong), ("PageFaultCount", ctypes.c_ulong)] + [
        (name, ctypes.c_size_t) for name in
        ("PeakWorkingSetSize", "WorkingSetSize", "QuotaPeakPagedPoolUsage", "QuotaPagedPoolUsage",
         "QuotaPeakNonPagedPoolUsage", "QuotaNonPagedPoolUsage", "PagefileUsage", "PeakPagefileUsage", "PrivateUsage")]


class HostMemory(ctypes.Structure):
    _fields_ = [("length", ctypes.c_ulong), ("load", ctypes.c_ulong)] + [
        (name, ctypes.c_ulonglong) for name in
        ("total", "available", "totalPage", "availablePage", "totalVirtual", "availableVirtual", "extended")]


def digest(path):
    result = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            result.update(block)
    return result.hexdigest()


def file_bytes(paths):
    total = 0
    for path in paths:
        try:
            if path.is_file():
                total += path.stat().st_size
        except FileNotFoundError:
            pass  # SQLite can remove a transient WAL/SHM between enumeration and stat.
    return total


def canonical_windows_path(path):
    text = str(path)
    if text[:8].casefold() == "\\\\?\\unc\\":
        text = "\\\\" + text[8:]
    elif text.startswith("\\\\?\\"):
        text = text[4:]
    return PureWindowsPath(text)


def ntfs_delete_pending(path, run):
    windows = canonical_windows_path(path)
    drive = windows.drive.casefold()
    root_drive = canonical_windows_path(run).drive.casefold()
    parts = [part.casefold() for part in windows.parts]
    return drive == root_drive and len(parts) == 4 and parts[1:3] == ["$extend", "$deleted"]


def owned_flush_candidate(target, run):
    r"""Do not follow files which SQLite unlinked while Windows resolved the handle.

    NTFS may report an open, delete-pending WAL as \\?\F:\$Extend\$Deleted\<id>.
    The original parent must still be inside the owned run. A different volume,
    ordinary outside path or redirected parent remains a hard failure.
    """
    root = canonical_windows_path(run)
    if not canonical_windows_path(target).is_relative_to(root):
        raise ValueError("Flush path escaped the owned run directory")
    parent = target.parent.resolve()
    if not canonical_windows_path(parent).is_relative_to(root):
        if ntfs_delete_pending(parent, run):
            return False
        raise ValueError("Flush parent escaped the owned run directory")
    resolved = target.resolve()
    if canonical_windows_path(resolved).is_relative_to(root):
        return True
    if ntfs_delete_pending(resolved, run):
        return False
    raise ValueError("Flush target escaped the owned run directory: "
                     + repr(str(target)) + " -> " + repr(str(resolved))
                     + "; root=" + repr(str(run)))


def select_affinity(allowed, count):
    """Select only CPUs already available to this process; never broaden affinity."""
    bits = [1 << index for index in range(ctypes.sizeof(ctypes.c_size_t) * 8) if allowed & (1 << index)]
    if count <= 0 or count > len(bits):
        raise ValueError("Requested CPU count exceeds the inherited Windows affinity")
    return sum(bits[:count])


def fingerprints(database, tables=("documents", "payloads", "entities", "derivations", "relations", "issues",
                                  "query_nodes", "query_edges", "query_aliases", "query_records")):
    """Streaming semantic multiset hashes; IDs/ordinals are retained except issue UUIDs.

    Volatile coordination tables and timestamps are excluded explicitly. JSON maps
    are canonicalized; arrays retain order. Query-record ordinals are also reported
    separately because JDK immutable-set iteration is salted between JVMs.
    """
    result = {}
    db = sqlite3.connect(f"file:{database.as_posix()}?mode=ro", uri=True)
    assert set(tables)<=set(("documents", "payloads", "entities", "derivations", "relations", "issues",
                            "query_nodes", "query_edges", "query_aliases", "query_records"))
    for suffix in tables:
        table = "lineage_" + suffix
        cols = [r[1] for r in db.execute(f'PRAGMA table_info("{table}")')]
        if not cols:
            continue
        omit = {"updated_at", "created_at", "publication_id", "operation_id"}
        if suffix == "issues":
            omit.add("id")
        if suffix == "query_records":
            omit.update(("id", "ordinal", "search_text"))
        selected = [c for c in cols if c not in omit]
        count, total = 0, 0
        query = "SELECT " + ",".join('"' + c + '"' for c in selected) + f' FROM "{table}"'
        for row in db.execute(query):
            normalized = []
            for value in row:
                if isinstance(value, bytes):
                    value = {"binarySha256": hashlib.sha256(value).hexdigest()}
                elif isinstance(value, str) and value[:1] in ("{", "["):
                    try:
                        value = json.loads(value)
                    except ValueError:
                        pass
                normalized.append(value)
            encoded = json.dumps(normalized, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode()
            total = (total + int.from_bytes(hashlib.sha256(encoded).digest(), "big")) % (1 << 256)
            count += 1
        result[suffix] = {"rows": count, "multisetSha256Sum": f"{total:064x}", "columns": selected}
    result["integrity"] = db.execute("PRAGMA integrity_check").fetchone()[0]
    result["foreignKeyErrors"] = sum(1 for _ in db.execute("PRAGMA foreign_key_check"))
    db.close()
    return result


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--fixture", required=True, type=Path)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--run", required=True, type=Path)
    parser.add_argument("--engine", choices=("legacy", "workspace"), required=True)
    parser.add_argument("--workload", choices=("none", "partial", "full"), required=True)
    parser.add_argument("--heap", default="3g")
    parser.add_argument("--processors", type=int, default=0,
                        help="Windows logical CPU affinity count and JVM ActiveProcessorCount; not a Linux quota")
    parser.add_argument("--timeout-seconds", type=int, default=0,
                        help="Stop only the owned Java process after this duration; zero preserves the previous behavior")
    parser.add_argument("--projection-overlay", choices=("none", "baseline", "compact"), default="none",
                        help="Test-only base/query writer overlays; compact enables ordered merge")
    parser.add_argument("--flush-owned-files-seconds", type=float, default=0,
                        help="Windows SQLite rehearsal only: bound dirty file-cache buildup by syncing only this run's files")
    parser.add_argument("--java-home", type=Path, default=Path(r"C:\Program Files\Java\jdk-17"))
    args = parser.parse_args()
    if args.processors < 0 or args.timeout_seconds < 0:
        raise ValueError("CPU count and timeout must not be negative")
    root = Path(__file__).resolve().parent.parent
    fixture, jar, run = args.fixture.resolve(), args.jar.resolve(), args.run.resolve()
    allowed = (root / "var" / "full-snapshot-p5-20261104").resolve()
    if not run.is_relative_to(allowed) or run.exists():
        raise ValueError("A new, task-owned run directory is required")
    if shutil.disk_usage(allowed).free < 22 * 1024**3:
        raise RuntimeError("Insufficient disk space for isolated DB/WAL/workspace")
    run.mkdir(parents=True)
    print(json.dumps({"phase": "preparing", "run": run.name}), flush=True)
    shutil.copyfile(fixture / "source.sqlite3", run / "test.sqlite3")
    shutil.copytree(fixture / "uploads", run / "uploads")
    classes = run / "unpacked"
    classes.mkdir()
    with zipfile.ZipFile(jar) as archive:
        for entry in archive.infolist():
            if entry.filename.startswith(("BOOT-INF/classes/", "BOOT-INF/lib/")):
                target = (classes / entry.filename).resolve()
                if not target.is_relative_to(classes):
                    raise ValueError("Unsafe JAR path")
                archive.extract(entry, classes)
    cp = str(classes / "BOOT-INF/classes") + os.pathsep + str(classes / "BOOT-INF/lib/*")
    helper = run / "helper"
    helper.mkdir()
    sources = [root / "tools/FullSnapshotImportRehearsal.java"]
    if args.projection_overlay != "none":
        spec = importlib.util.spec_from_file_location("projection_overlay", root / "tools/prototypes/prepare_full_projection_overlay.py")
        overlay = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(overlay)
        sources += overlay.prepare(root, run / "overlay-source", args.projection_overlay == "compact")
    subprocess.run([str(args.java_home / "bin/javac.exe"), "-encoding", "UTF-8", "-cp", cp,
                    "-d", str(helper), *map(str, sources)], check=True)
    command = [str(args.java_home / "bin/java.exe"), "-Xms256m", "-Xmx" + args.heap,
               "-XX:+ExitOnOutOfMemoryError", "-Dfile.encoding=UTF-8",
               "-Xlog:gc*:file=gc.log:time,level,tags",
               "-Dlineage.rehearsal.stage-root=" + str(run / "work/structured"),
               "-cp", str(helper) + os.pathsep + cp,
               "FullSnapshotImportRehearsal", str(run), args.engine, args.workload, str(fixture / "fixture.json")]
    if args.processors:
        command.insert(3, "-XX:ActiveProcessorCount=" + str(args.processors))
    evidence = {"engine": args.engine, "workload": args.workload, "heap": args.heap,
                "jarSha256": digest(jar), "fixtureSha256": digest(fixture / "fixture.json"),
                "backend": "SQLite mirror of consistent SELECT-only openGauss capture",
                "sourceBusinessWrites": False, "command": command}
    evidence["flushOwnedFilesSeconds"] = args.flush_owned_files_seconds
    evidence["projectionOverlay"] = args.projection_overlay
    evidence["processors"] = args.processors
    evidence["timeoutSeconds"] = args.timeout_seconds
    evidence["containerMemoryEnforced"] = False
    evidence["helperSources"] = {str(p.relative_to(root)): digest(p) for p in sources}
    (run / "run-manifest.json").write_text(json.dumps(evidence, indent=2, ensure_ascii=False), encoding="utf-8")
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel.OpenProcess.restype = ctypes.c_void_p
    kernel.CloseHandle.argtypes = [ctypes.c_void_p]
    kernel.GetCurrentProcess.restype = ctypes.c_void_p
    kernel.GetProcessAffinityMask.argtypes = [ctypes.c_void_p, ctypes.POINTER(ctypes.c_size_t), ctypes.POINTER(ctypes.c_size_t)]
    kernel.SetProcessAffinityMask.argtypes = [ctypes.c_void_p, ctypes.c_size_t]
    kernel.CreateFileW.restype = ctypes.c_void_p
    kernel.CreateFileW.argtypes = [ctypes.c_wchar_p,ctypes.c_ulong,ctypes.c_ulong,ctypes.c_void_p,
                                  ctypes.c_ulong,ctypes.c_ulong,ctypes.c_void_p]
    kernel.FlushFileBuffers.argtypes = [ctypes.c_void_p]
    psapi = ctypes.WinDLL("psapi", use_last_error=True)
    psapi.GetProcessMemoryInfo.argtypes = [ctypes.c_void_p, ctypes.POINTER(Memory), ctypes.c_ulong]
    started, peak_rss, peak_private, peak_disk, peak_work = time.monotonic(), 0, 0, 0, 0
    stopped = None
    flush_count, flush_seconds, last_flush = 0, 0.0, 0.0
    affinity = None
    if args.processors:
        inherited, system = ctypes.c_size_t(), ctypes.c_size_t()
        if not kernel.GetProcessAffinityMask(kernel.GetCurrentProcess(), ctypes.byref(inherited), ctypes.byref(system)):
            raise ctypes.WinError(ctypes.get_last_error())
        affinity = select_affinity(inherited.value, args.processors)
        evidence["cpuAffinity"] = {"inheritedMask": inherited.value, "selectedMask": affinity,
                                   "meaning": "Windows logical processor affinity; not a Linux CPU or memory quota"}
    with (run / "java.log").open("wb") as log, (run / "samples.jsonl").open("w", encoding="utf-8") as samples:
        child = subprocess.Popen(command, cwd=run, stdout=log, stderr=subprocess.STDOUT,
                                 creationflags=subprocess.CREATE_NO_WINDOW)
        (run / "process.json").write_text(json.dumps({"pid": child.pid, "command": command}), encoding="utf-8")
        handle = kernel.OpenProcess(0x0400 | 0x0010 | (0x0200 if affinity is not None else 0), False, child.pid)
        print(json.dumps({"phase": "running", "pid": child.pid, "engine": args.engine, "workload": args.workload}), flush=True)
        last_disk = 0
        try:
            if not handle:
                raise ctypes.WinError(ctypes.get_last_error())
            if affinity is not None:
                if not kernel.SetProcessAffinityMask(handle, affinity):
                    raise ctypes.WinError(ctypes.get_last_error())
                observed, system = ctypes.c_size_t(), ctypes.c_size_t()
                if not kernel.GetProcessAffinityMask(handle, ctypes.byref(observed), ctypes.byref(system)):
                    raise ctypes.WinError(ctypes.get_last_error())
                if observed.value != affinity:
                    raise RuntimeError("Java CPU affinity did not take effect")
                evidence["cpuAffinity"]["verifiedMask"] = observed.value
                (run / "run-manifest.json").write_text(json.dumps(evidence, indent=2, ensure_ascii=False), encoding="utf-8")
            while child.poll() is None:
                mem = Memory(); mem.cb = ctypes.sizeof(mem)
                if not psapi.GetProcessMemoryInfo(handle, ctypes.byref(mem), mem.cb):
                    raise ctypes.WinError(ctypes.get_last_error())
                host = HostMemory(); host.length = ctypes.sizeof(host)
                kernel.GlobalMemoryStatusEx(ctypes.byref(host))
                rss, private = int(mem.WorkingSetSize), int(mem.PrivateUsage)
                peak_rss = max(peak_rss, rss, int(mem.PeakWorkingSetSize)); peak_private = max(peak_private, private)
                now = time.monotonic()
                if args.timeout_seconds and now - started > args.timeout_seconds:
                    stopped = "owned-java-timeout"; child.terminate(); break
                if args.flush_owned_files_seconds > 0 and now-last_flush >= args.flush_owned_files_seconds:
                    flush_started=time.monotonic()
                    targets=[run/"test.sqlite3-wal"]
                    if (run/"work").exists():
                        targets.extend((run/"work").glob("lineage-work-*/work.sqlite3"))
                        targets.extend((run/"work/structured").glob("projection-*/*.sqlite3*"))
                    for target in targets:
                        try:
                            if not owned_flush_candidate(target, run):
                                continue
                            # fsync writes no SQL rows or commit markers. Both engines must use the same policy.
                            owned=kernel.CreateFileW(str(target),0x40000000,7,None,3,128,None)
                            if owned==ctypes.c_void_p(-1).value:
                                error=ctypes.get_last_error()
                                if error in (2,3):continue
                                raise ctypes.WinError(error)
                            try:
                                if not kernel.FlushFileBuffers(owned):raise ctypes.WinError(ctypes.get_last_error())
                                flush_count+=1
                            finally:kernel.CloseHandle(owned)
                        except FileNotFoundError:pass
                    flush_seconds+=time.monotonic()-flush_started;last_flush=time.monotonic()
                    kernel.GlobalMemoryStatusEx(ctypes.byref(host))
                if now - last_disk > 2:
                    work = file_bytes((run / "work").rglob("*")) if (run / "work").exists() else 0
                    database = file_bytes(run.glob("test.sqlite3*"))
                    peak_work = max(peak_work, work); peak_disk = max(peak_disk, database + work)
                    last_disk = now
                    if host.available < 700 * 1024**2 or shutil.disk_usage(run).free < 8 * 1024**3:
                        stopped = "host-memory-or-disk-guard"; child.terminate(); break
                samples.write(json.dumps({"seconds": round(now-started, 3), "rss": rss, "private": private,
                                          "availableHostMemory": int(host.available)}) + "\n")
                samples.flush(); time.sleep(.2)
            child.wait(timeout=45)
        finally:
            if child.poll() is None:
                child.kill(); child.wait()
            if handle:
                kernel.CloseHandle(handle)
    evidence.update(exitCode=child.returncode, stopped=stopped, seconds=time.monotonic()-started,
                    rssPeak=peak_rss, privatePeak=peak_private, databaseAndWorkDiskPeak=peak_disk, workspaceDiskPeak=peak_work)
    evidence.update(flushCount=flush_count,flushSeconds=flush_seconds)
    gc = (run / "gc.log").read_text(encoding="utf-8", errors="replace")
    before = [int(x) * 1024**2 for x in re.findall(r"\b(\d+)M->\d+M\(", gc)]
    pauses = [float(x) for x in re.findall(r"\[gc\s*\].*?Pause .*? ([\d.]+)ms", gc)]
    evidence["gc"] = {"heapBeforeGcPeak": max(before, default=0), "pauseCount": len(pauses),
                      "pauseMillis": sum(pauses), "maxPauseMillis": max(pauses, default=0)}
    after = [int(x) * 1024**2 for x in re.findall(r"\b\d+M->(\d+)M\(", gc)]
    evidence["gc"].update(heapAfterGcPeak=max(after, default=0),
                           fullGcCount=len(re.findall(r"\[gc\s*\].*?Pause Full", gc)))
    if (run / "java.log").exists():
        metrics = [json.loads(line[7:]) for line in (run / "java.log").read_text(encoding="utf-8", errors="replace").splitlines()
                   if line.startswith("METRIC ")]
        evidence["lastMetric"] = metrics[-1] if metrics else None
    if child.returncode == 0:
        evidence["java"] = json.loads((run / "java-result.json").read_text(encoding="utf-8"))
        (run / "fingerprints.json").write_text(json.dumps(fingerprints(run / "test.sqlite3"), indent=2, ensure_ascii=False), encoding="utf-8")
    (run / "result.json").write_text(json.dumps(evidence, indent=2, ensure_ascii=False), encoding="utf-8")
    print(json.dumps({"phase": "finished", "exitCode": child.returncode, "rssPeak": peak_rss,
                      "heapPeak": evidence.get("java", {}).get("sampledHeapPeak"), "seconds": evidence["seconds"]}), flush=True)
    if child.returncode:
        raise SystemExit(child.returncode)


if __name__ == "__main__":
    main()
