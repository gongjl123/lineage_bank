"""Run one complete import in a resource-limited Linux Docker container.

Requires a local Java 17 image, a frozen JAR, the existing rehearsal fixture and
the compiled FullSnapshotImportRehearsal helper. Never connects to business DBs.
Use --preflight-only first. Existing containers, volumes and images are untouched.
"""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time
import uuid
import zipfile


def command(args, check=True):
    result = subprocess.run(args, capture_output=True, text=True, check=False)
    if check and result.returncode:
        raise RuntimeError(result.stderr.strip() or "Command failed: " + args[0])
    return result


def save(path, value):
    temporary = path.with_suffix(path.suffix + ".tmp")
    temporary.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding="utf-8")
    temporary.replace(path)


def digest(path):
    value = hashlib.sha256()
    with path.open("rb") as stream:
        for data in iter(lambda: stream.read(4 * 1024 * 1024), b""):
            value.update(data)
    return value.hexdigest()


def size(value):
    match = re.fullmatch(r"([1-9][0-9]*)([mMgG])", value)
    if not match:
        raise ValueError("Use a positive integer followed by m or g")
    return int(match[1]) * 1024 ** (2 if match[2].lower() == "m" else 3)


def available_memory():
    for line in Path("/proc/meminfo").read_text().splitlines():
        if line.startswith("MemAvailable:"):
            return int(line.split()[1]) * 1024
    raise RuntimeError("Cannot read host available memory")


def cgroup_location(pid):
    for line in Path(f"/proc/{pid}/cgroup").read_text().splitlines():
        _, controllers, relative = line.split(":", 2)
        if "memory" in controllers.split(","):
            return Path("/sys/fs/cgroup/memory") / relative.lstrip("/"), 1
        if not controllers:
            unified = Path("/sys/fs/cgroup") / relative.lstrip("/")
            if (unified / "memory.current").exists():
                return unified, 2
    raise RuntimeError("Container memory cgroup is unavailable")


def cgroup_sample(location, version):
    values = {}
    names = ("memory.usage_in_bytes", "memory.max_usage_in_bytes", "memory.failcnt", "memory.limit_in_bytes", "memory.memsw.limit_in_bytes") if version == 1 else ("memory.current", "memory.peak", "memory.max", "memory.swap.max")
    for name in names:
        path = location / name
        if path.exists():
            text = path.read_text().strip()
            values[name] = int(text) if text.isdecimal() else text
    for name in ("memory.stat", "memory.oom_control" if version == 1 else "memory.events"):
        path = location / name
        if path.exists():
            values[name] = {parts[0]: int(parts[1]) for line in path.read_text().splitlines() if len(parts := line.split()) == 2}
    return values


def cpu_limits(pid, processors):
    for line in Path(f"/proc/{pid}/cgroup").read_text().splitlines():
        _, controllers, relative = line.split(":", 2)
        if "cpu" in controllers.split(","):
            for base in ("cpu,cpuacct", "cpu"):
                location = Path("/sys/fs/cgroup") / base / relative.lstrip("/")
                if (location / "cpu.cfs_quota_us").exists():
                    quota = int((location / "cpu.cfs_quota_us").read_text())
                    period = int((location / "cpu.cfs_period_us").read_text())
                    assert quota == processors * period, "Kernel CPU quota differs"
                    return {"quota": quota, "period": period, "version": 1}
        elif not controllers:
            location = Path("/sys/fs/cgroup") / relative.lstrip("/")
            if (location / "cpu.max").exists():
                quota, period = (location / "cpu.max").read_text().split()
                assert int(quota) == processors * int(period), "Kernel CPU quota differs"
                return {"quota": int(quota), "period": int(period), "version": 2}
    raise RuntimeError("Cannot verify the actual kernel CPU quota")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--preflight-only", action="store_true")
    parser.add_argument("--work-root", type=Path, required=True)
    parser.add_argument("--fixture", type=Path)
    parser.add_argument("--jar", type=Path)
    parser.add_argument("--helper", type=Path)
    parser.add_argument("--image", help="Existing local image name or digest with Java 17 on PATH; never pulled automatically")
    parser.add_argument("--run-name", default="legacy-2g")
    parser.add_argument("--heap", default="2g")
    parser.add_argument("--memory", default="3g")
    parser.add_argument("--cpus", type=int, default=4)
    parser.add_argument("--timeout-seconds", type=int, default=2400)
    args = parser.parse_args()
    if os.name != "posix" or not Path("/proc/meminfo").exists():
        raise RuntimeError("Run on the Linux Docker host, not on Windows")
    root = args.work_root.resolve()
    if not root.is_dir() or root == Path("/"):
        raise ValueError("Select an existing dedicated work directory")
    if not re.fullmatch(r"[a-z0-9][a-z0-9-]{0,60}", args.run_name):
        raise ValueError("Use a simple owned run name")
    if args.cpus < 1 or args.timeout_seconds < 1 or size(args.heap) >= size(args.memory):
        raise ValueError("CPU/time limits must be positive and the heap must be below container memory")
    info = json.loads(command(["docker", "info", "--format", "{{json .}} " ]).stdout)
    report = {"workRoot": str(root), "diskFree": shutil.disk_usage(root).free,
              "availableMemory": available_memory(), "dockerVersion": info["ServerVersion"],
              "dockerCpus": info["NCPU"], "dockerMemory": info["MemTotal"], "cgroupVersion": info.get("CgroupVersion"),
              "limitSupport": {key: info.get(key, False) for key in ("MemoryLimit", "SwapLimit", "CpuCfsQuota")},
              "minimumFreeDiskBeforeCopy": 22 * 1024**3,
              "planned": {"cpus": args.cpus, "memory": size(args.memory), "heap": size(args.heap), "swapEnabled": False},
              "containers": command(["docker", "ps", "--format", "{{.Names}} | {{.Image}} | {{.Status}} "]).stdout.splitlines()}
    report["diskReady"] = report["diskFree"] >= report["minimumFreeDiskBeforeCopy"]
    print(json.dumps(report, ensure_ascii=False), flush=True)
    if args.preflight_only:
        return
    if not report["diskReady"]:
        raise RuntimeError("Insufficient free disk for the isolated complete import")
    if not all(report["limitSupport"].values()):
        raise RuntimeError("Docker host does not support every requested memory, swap and CPU limit")
    if report["availableMemory"] < size(args.memory) + 1024**3:
        raise RuntimeError("Insufficient available host memory to preserve headroom for existing services")
    if not all((args.fixture, args.jar, args.helper, args.image)):
        raise ValueError("fixture, jar, helper and an existing Java 17 image are required")
    fixture, jar, helper = args.fixture.resolve(), args.jar.resolve(), args.helper.resolve()
    assert (fixture / "source.sqlite3").is_file() and (fixture / "fixture.json").is_file()
    assert (helper / "FullSnapshotImportRehearsal.class").is_file()
    assert (helper / "ContainerRuntimeProbe.class").is_file()
    image_info = json.loads(command(["docker", "image", "inspect", args.image]).stdout)[0]
    image_id = image_info["Id"]
    probe = command(["docker", "run", "--rm", "--network", "none", "--cpus", "1", "--memory", "256m",
                     "--memory-swap", "256m", "--entrypoint", "java", image_id, "-version"])
    version = probe.stdout + probe.stderr
    if not re.search(r'version "17[.\"]', version):
        raise RuntimeError("Use a Java 17 image to match this experiment")
    run = root / args.run_name
    run.mkdir()  # Never reuse or overwrite an existing result.
    app = run / "unpacked"
    app.mkdir()
    with zipfile.ZipFile(jar) as archive:
        for entry in archive.infolist():
            if entry.filename.startswith(("BOOT-INF/classes/", "BOOT-INF/lib/")):
                if app not in (app / entry.filename).resolve().parents:
                    raise ValueError("Unsafe JAR member")
                archive.extract(entry, app)
    runtime_probe = command(["docker", "run", "--rm", "--network", "none", "--cpus", "1",
        "--memory", "256m", "--memory-swap", "256m", "--read-only",
        "--tmpfs", "/tmp:rw,exec,nosuid,nodev,mode=1777,size=64m", "--user", f"{os.getuid()}:{os.getgid()}",
        "--mount", f"type=bind,src={app},dst=/app,readonly",
        "--mount", f"type=bind,src={helper},dst=/helper,readonly", "--entrypoint", "java", image_id,
        "-Xmx128m", "-cp", "/helper:/app/BOOT-INF/lib/*", "ContainerRuntimeProbe"])
    save(run / "runtime-probe.json", {"exitCode": runtime_probe.returncode,
        "stdout": runtime_probe.stdout, "stderr": runtime_probe.stderr})
    shutil.copyfile(fixture / "source.sqlite3", run / "test.sqlite3")
    shutil.copytree(fixture / "uploads", run / "uploads")
    container_name = "lineage-budget-" + uuid.uuid4().hex[:12]
    java_args = ["-Xms256m", "-Xmx" + args.heap, "-XX:ActiveProcessorCount=" + str(args.cpus),
                 "-XX:+ExitOnOutOfMemoryError", "-Dfile.encoding=UTF-8",
                 "-Xlog:gc*:file=gc.log:time,level,tags", "-cp", "/helper:/app/BOOT-INF/classes:/app/BOOT-INF/lib/*",
                 "FullSnapshotImportRehearsal", "/work", "legacy", "full", "/fixture/fixture.json"]
    create = ["docker", "create", "--name", container_name, "--label", "lineage.rehearsal=resource-budget",
              "--network", "none", "--cpus", str(args.cpus), "--memory", args.memory, "--memory-swap", args.memory,
              "--restart", "no", "--read-only", "--tmpfs", "/tmp:rw,exec,nosuid,nodev,mode=1777,size=64m",
              "--user", f"{os.getuid()}:{os.getgid()}", "--workdir", "/work", "--entrypoint", "java",
              "--mount", f"type=bind,src={run},dst=/work", "--mount", f"type=bind,src={app},dst=/app,readonly",
              "--mount", f"type=bind,src={fixture},dst=/fixture,readonly",
              "--mount", f"type=bind,src={helper},dst=/helper,readonly", image_id, *java_args]
    identifier = command(create).stdout.strip()
    evidence = {"containerId": identifier, "containerName": container_name, "imageId": image_id,
                "javaVersion": version.strip(), "jarSha256": digest(jar), "fixtureSha256": digest(fixture / "fixture.json"),
                "helperClassSha256": digest(helper / "FullSnapshotImportRehearsal.class"), "preflight": report,
                "engine": "legacy", "queryMode": "on-demand", "heap": args.heap, "sourceBusinessWrites": False,
                "backend": "isolated SQLite mirror", "containerMemoryEnforced": True, "command": create}
    save(run / "container-manifest.json", evidence)
    # Evict only our newly copied database pages, so pre-copying outside the
    # container does not intentionally leave its complete working file warm.
    with (run / "test.sqlite3").open("rb") as handle:
        os.fsync(handle.fileno())
        os.posix_fadvise(handle.fileno(), 0, 0, os.POSIX_FADV_DONTNEED)
    evidence["ownedDatabaseCacheEvictionRequested"] = True
    started, rss_peak, memory_peak, stopped = time.monotonic(), 0, 0, None
    disk_peak = 0
    location = None
    command(["docker", "start", identifier])
    try:
        with (run / "container-samples.jsonl").open("w", encoding="utf-8") as stream:
            while True:
                inspected = json.loads(command(["docker", "inspect", identifier]).stdout)[0]
                limits = inspected["HostConfig"]
                assert limits["Memory"] == size(args.memory) and limits["MemorySwap"] == size(args.memory)
                assert limits["NanoCpus"] == args.cpus * 1000000000
                if not inspected["State"]["Running"]:
                    break
                pid = inspected["State"]["Pid"]
                try:
                    if location is None:
                        location, cgroup_version = cgroup_location(pid)
                        evidence["kernelCpuLimits"] = cpu_limits(pid, args.cpus)
                    sample = cgroup_sample(location, cgroup_version)
                    assert sample.get("memory.limit_in_bytes" if cgroup_version == 1 else "memory.max") == size(args.memory), "Kernel memory limit differs from the requested limit"
                    assert sample.get("memory.memsw.limit_in_bytes" if cgroup_version == 1 else "memory.swap.max") == (size(args.memory) if cgroup_version == 1 else 0), "Kernel swap limit differs from the requested limit"
                    sample["seconds"] = time.monotonic() - started
                    proc = Path(f"/proc/{pid}/status").read_text()
                    found = re.search(r"VmHWM:\s+(\d+) kB", proc)
                    if found:
                        rss_peak = max(rss_peak, int(found[1]) * 1024)
                    memory_peak = max(memory_peak, *(sample.get(key, 0) for key in (
                        "memory.max_usage_in_bytes", "memory.usage_in_bytes", "memory.peak", "memory.current")))
                    disk_bytes = 0
                    for path in run.glob("test.sqlite3*"):
                        try:
                            disk_bytes += path.stat().st_size
                        except FileNotFoundError:
                            pass
                    disk_peak = max(disk_peak, disk_bytes)
                    sample["databaseDiskBytes"] = disk_bytes
                    stream.write(json.dumps(sample) + "\n"); stream.flush()
                except FileNotFoundError:
                    pass  # The container can exit between inspect and cgroup/proc reads.
                if time.monotonic() - started > args.timeout_seconds:
                    stopped = "owned-container-timeout"
                elif available_memory() < 512 * 1024**2 or shutil.disk_usage(root).free < 1024**3:
                    stopped = "host-memory-or-disk-guard"
                if stopped:
                    command(["docker", "stop", "--time", "10", identifier]); break
                time.sleep(1)
    finally:
        final = json.loads(command(["docker", "inspect", identifier]).stdout)[0]
        if final["State"]["Running"]:
            command(["docker", "stop", "--time", "10", identifier])
            final = json.loads(command(["docker", "inspect", identifier]).stdout)[0]
        logs = command(["docker", "logs", identifier], check=False)
        (run / "java.log").write_text(logs.stdout + logs.stderr, encoding="utf-8")
        evidence.update(state=final["State"], limits={key: final["HostConfig"][key] for key in (
            "Memory", "MemorySwap", "NanoCpus", "NetworkMode")}, stopped=stopped,
            rssPeak=rss_peak, cgroupMemoryPeak=memory_peak, databaseDiskPeak=disk_peak,
            monitorSeconds=time.monotonic()-started)
        if (run / "java-result.json").exists():
            evidence["java"] = json.loads((run / "java-result.json").read_text())
        evidence["componentCompleted"] = final["State"]["ExitCode"] == 0 and not final["State"]["OOMKilled"] and not stopped and evidence.get("java", {}).get("verified", False)
        evidence["semanticComparisonPending"] = True
        save(run / "container-result.json", evidence)
        print(json.dumps({key: evidence[key] for key in ("componentCompleted", "rssPeak", "cgroupMemoryPeak", "state", "stopped")}), flush=True)
    if not evidence["componentCompleted"]:
        raise SystemExit(1)
    # Reuse the established semantic comparison tools after timed import ends.
    tool_root = Path(__file__).resolve().parent
    def load_tool(name, filename):
        spec = importlib.util.spec_from_file_location(name, tool_root / filename)
        loaded = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(loaded)
        return loaded
    monitor = load_tool("container_fingerprints", "check-full-snapshot-memory.py")
    projection = load_tool("container_search", "check-full-projection.py")
    comparison = load_tool("container_comparison", "compare-full-snapshot-results.py")
    gc = (run / "gc.log").read_text(encoding="utf-8", errors="replace")
    before_gc = [int(value) * 1024**2 for value in re.findall(r"\b(\d+)M->\d+M\(", gc)]
    after_gc = [int(value) * 1024**2 for value in re.findall(r"\b\d+M->(\d+)M\(", gc)]
    pauses = [float(value) for value in re.findall(r"\[gc\s*\].*?Pause .*? ([\d.]+)ms", gc)]
    normalized = {"engine": "legacy", "workload": "full", "heap": args.heap, "processors": args.cpus,
                  "projectionOverlay": "none", "flushOwnedFilesSeconds": 0, "exitCode": 0, "stopped": None,
                  "jarSha256": evidence["jarSha256"], "fixtureSha256": evidence["fixtureSha256"],
                  "helperSources": {"FullSnapshotImportRehearsal.class": evidence["helperClassSha256"]},
                  "java": evidence["java"], "rssPeak": rss_peak, "workspaceDiskPeak": 0,
                  "containerMemoryEnforced": True, "containerMemoryLimit": size(args.memory),
                  "cgroupMemoryPeak": memory_peak, "gc": {"heapBeforeGcPeak": max(before_gc, default=0),
                  "heapAfterGcPeak": max(after_gc, default=0), "pauseCount": len(pauses),
                  "pauseMillis": sum(pauses), "maxPauseMillis": max(pauses, default=0),
                  "fullGcCount": len(re.findall(r"\[gc\s*\].*?Pause Full", gc))}}
    save(run / "result.json", normalized)
    save(run / "fingerprints.json", monitor.fingerprints(run / "test.sqlite3"))
    save(run / "search-fingerprints.json", projection.search_fingerprints(run / "test.sqlite3"))
    save(run / "semantic-fingerprints.json", {
        table: comparison.semantic_table(run / "test.sqlite3", table) for table in ("payloads", "query_nodes")})
    state = comparison.verify_inputs(run, json.loads((fixture / "fixture.json").read_text()), normalized)
    save(run / "published-input-proof.json", {"allInputHashesVerified": True, "publishedState": state,
        "fixtureSha256": evidence["fixtureSha256"], "documents": evidence["java"]["documents"],
        "databaseSha256": digest(run / "test.sqlite3")})
    print(json.dumps({"fingerprintsRecorded": True, "crossRunSemanticComparisonPending": True}), flush=True)


if __name__ == "__main__":
    main()
