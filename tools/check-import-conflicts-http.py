"""Verify the packaged HTTP import flow in a new, isolated SQLite instance."""
import json
import hashlib
import os
from pathlib import Path
import socket
import subprocess
import tempfile
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parents[1]
PORT = 18771
BASE = f"http://127.0.0.1:{PORT}/lineage-service/"
ARTIFACTS = ROOT / "var/p30-import-conflicts-20261030"
ARTIFACTS.mkdir(parents=True, exist_ok=True)
WORK = Path(tempfile.mkdtemp(prefix="http-", dir=ARTIFACTS))
JAR = ROOT / "val-start/target/val-start-1.0.0-SNAPSHOT.jar"
JAVA = Path("C:/Program Files/Java/jdk-17/bin/java.exe")
process = None
logfile = None


def request(path, method="GET", body=None, expected=200, raw=None):
    data = raw if raw is not None else (None if body is None else json.dumps(body).encode("utf-8"))
    headers = {} if data is None else {"Content-Type": "application/octet-stream" if raw is not None else "application/json"}
    req = Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urlopen(req, timeout=15) as response:
            status, value = response.status, json.load(response)
    except HTTPError as exc:
        status, value = exc.code, json.load(exc)
    assert status == expected, (path, status, value)
    if expected < 400:
        assert value["code"] == "0", value
    return value["result"]


def start():
    global process, logfile
    env = dict(os.environ)
    env.update(LINEAGE_PORT=str(PORT), LINEAGE_DB_BACKEND="sqlite",
               LINEAGE_DB_URL="jdbc:sqlite:" + (WORK / "isolated.sqlite3").as_posix(),
               LINEAGE_DB_SCHEMA="lineage", LINEAGE_DB_TABLE_PREFIX="", LINEAGE_INITIALIZE_SCHEMA="true",
               LINEAGE_UPLOAD_DIR=str(WORK / "uploads"), LINEAGE_DQC_ENABLED="false",
               LINEAGE_DQC_SCHEMA="", LINEAGE_MAPPING_FILE="", LINEAGE_NAME_DICTIONARY_FILE="")
    logfile = (WORK / "server.log").open("ab")
    process = subprocess.Popen([str(JAVA), "-Xms64m", "-Xmx768m", "-jar", str(JAR), "--server.address=127.0.0.1"],
                               cwd=ROOT, env=env, stdout=logfile, stderr=subprocess.STDOUT,
                               creationflags=subprocess.CREATE_NO_WINDOW)
    for _ in range(60):
        if process.poll() is not None:
            raise RuntimeError("Isolated test application exited; inspect server.log")
        try:
            statistics = request("stats")
            assert isinstance(statistics["documents"], int)
            return statistics
        except (URLError, TimeoutError):
            time.sleep(1)
    raise RuntimeError("Isolated test application did not start")


def stop():
    global process, logfile
    if process is not None and process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait(timeout=5)
    process = None
    if logfile is not None:
        logfile.close()
        logfile = None


def document(source, target="S.OUT::C"):
    return {"script_name": "job.sql", "derivations": [{"target": target,
            "sources": ["<p>" + source], "transform_logic": {"p": {"expression": "C"}}}]}


def inline(filename, content, decision=None):
    item = dict(filename=filename, content=content)
    if decision is not None:
        item["decision"] = decision
    return {"documents": [item], "line": "east"}


def await_job(job_id):
    for _ in range(150):
        value = request("import-jobs/" + job_id)
        if value["status"] in ("succeeded", "failed"):
            assert value["status"] == "succeeded", value
            return value["result"]
        time.sleep(0.2)
    raise RuntimeError("Test import job did not complete")


try:
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", PORT))
    start()
    assert request("stats")["documents"] == 0
    a, b, c = document("S.A::C"), document("S.B::C"), document("S.C::C")
    assert request("import", "POST", inline("a/job.json", a))["added"] == 1
    review = request("validate", "POST", inline("b/job.json", b))
    issue = next(i for i in review["issues"] if i["code"] == "IMPORT_NAME_CONFLICT")
    file = issue["data"]["files"][0]
    blocked = request("import", "POST", inline("b/job.json", b), expected=422)
    assert blocked["issues"][0]["code"] == "IMPORT_NAME_CONFLICT", blocked
    assert request("stats")["documents"] == 1
    assert request("import", "POST", inline("b/job.json", b, dict(action="add", incoming_hash=file["incoming_hash"])))["added"] == 1
    assert request("stats")["documents"] == 2
    graph = request("graph?id=column%3AS.OUT%3A%3AC&direction=upstream&depth=1")
    assert {edge["source"] for edge in graph["edges"]} == {"column:S.A::C", "column:S.B::C"}
    review = request("validate", "POST", inline("c/job.json", c))
    file = next(i for i in review["issues"] if i["code"] == "IMPORT_NAME_CONFLICT")["data"]["files"][0]
    selected = next(row for row in file["candidates"] if row["filename"] == "a/job.json")
    decision = dict(action="update", target_id=selected["id"], expected_hash=selected["hash"], incoming_hash=file["incoming_hash"])
    assert request("import", "POST", inline("c/job.json", c, decision))["updated"] == 1
    graph = request("graph?id=column%3AS.OUT%3A%3AC&direction=upstream&depth=1")
    assert {edge["source"] for edge in graph["edges"]} == {"column:S.B::C", "column:S.C::C"}
    stale = request("import", "POST", inline("c/job.json", c, decision), expected=422)
    assert stale["issues"][0]["code"] == "IMPORT_REVIEW_STALE"
    assert request("import", "POST", inline("b/job.json", b))["unchanged"] == 1
    print("PASS: packaged inline review/add/update/duplicate/stale binding", flush=True)

    content = json.dumps(document("S.D::C", "S.TMP::C")).encode("utf-8")
    upload = request("import-sessions?line=east", "POST", {"documents": [{"filename": "staged/job.json", "size": len(content), "last_modified": 0}]}, expected=201)
    session = "import-sessions/" + upload["id"]
    request(session + "/files/0", "PUT", raw=content)
    job = request(session + "/submit?dry_run=true", "POST", {}, expected=202)
    checked = await_job(job["id"])
    conflict = next(i for i in checked["issues"] if i["code"] == "IMPORT_NAME_CONFLICT")["data"]["files"][0]
    assert len(conflict["candidates"]) == 2
    choices = {"decisions": [dict(filename="staged/job.json", action="add", incoming_hash=conflict["incoming_hash"])]}
    preview = request(session + "/submit?dry_run=true", "POST", choices, expected=202)
    assert await_job(preview["id"])["added"] == 1
    commit = request(session + "/submit?dry_run=false", "POST", choices, expected=202)
    assert await_job(commit["id"])["added"] == 1
    assert request("stats")["documents"] == 3
    assert request(session + "/submit?dry_run=false", "POST", choices, expected=202)["id"] == commit["id"]
    print("PASS: packaged upload preview/decisions/job persistence/idempotent submit", flush=True)
    stop()
    start()
    assert request("stats")["documents"] == 3
    assert request("import", "POST", inline("b/job.json", b))["unchanged"] == 1
    graph = request("graph?id=column%3AS.OUT%3A%3AC&direction=upstream&depth=1")
    assert {edge["source"] for edge in graph["edges"]} == {"column:S.B::C", "column:S.C::C"}
    result = dict(status="passed", port=PORT, isolated_database=str(WORK / "isolated.sqlite3"),
                  jar_sha256=hashlib.sha256(JAR.read_bytes()).hexdigest(), final_documents=3, restart_verified=True, live_data_modified=False)
    (ARTIFACTS / "http-verification.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
    print(json.dumps(result), flush=True)
finally:
    stop()
