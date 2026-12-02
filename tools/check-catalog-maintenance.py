"""Rehearse catalog migration and publication on a private SQLite copy, never on the source DB."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import socket
import sqlite3
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request


def save(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def inventory(path):
    with sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True) as connection:
        counts = {name: connection.execute(f'SELECT COUNT(*) FROM "{name}"').fetchone()[0]
                  for name in ("documents", "payloads", "entities", "derivations", "relations", "issues", "import_batches")}
        digest = hashlib.sha256()
        for row in connection.execute("SELECT id,line,filename,hash,original_key,normalized_key,updated_at FROM documents ORDER BY id"):
            digest.update(json.dumps(row, ensure_ascii=False).encode("utf-8"))
        counts["document_manifest_sha256"] = digest.hexdigest()
        return counts


def api(base, path, data=None):
    body = None if data is None else json.dumps(data, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(base + path, data=body, headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=600) as response:
        return json.load(response)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-db", type=Path, required=True)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--java", required=True)
    parser.add_argument("--max-heap", default="6g")
    parser.add_argument("--mapping-file", type=Path, default=Path("var/catalog-seeds/FSIS湖表映射.xlsx"))
    parser.add_argument("--names-file", type=Path, default=Path("var/catalog-seeds/name_dictionary_seed.json"))
    args = parser.parse_args()
    workspace = Path.cwd()
    run = Path(tempfile.mkdtemp(prefix="catalog-rehearsal-", dir=workspace / "var"))
    print(f"WORKSPACE={run}", flush=True)
    database = run / "rehearsal.sqlite3"
    with sqlite3.connect(args.source_db.resolve().as_uri() + "?mode=ro", uri=True) as source:
        with sqlite3.connect(database) as target:
            source.backup(target)
    before = inventory(database)
    save(run / "before.json", before)
    shutil.copyfile(args.jar, run / "app.jar")
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    base = f"http://127.0.0.1:{port}"
    log = (run / "server.log").open("w", encoding="utf-8")
    process = None
    result = {"source_db": str(args.source_db.resolve()), "workspace": str(run), "max_heap": args.max_heap}

    def start(missing_seeds=False):
        command = [args.java, "-Xms512m", f"-Xmx{args.max_heap}", "-Dfile.encoding=UTF-8", "-jar", str(run / "app.jar"),
                   "--server.address=127.0.0.1", f"--server.port={port}", "--lineage.database.backend=sqlite",
                   "--lineage.database.url=jdbc:sqlite:" + database.as_posix(),
                   "--lineage.upload.directory=" + (run / "uploads").as_posix()]
        if missing_seeds:
            command += ["--lineage.catalog.mapping-file=missing.xlsx", "--lineage.catalog.name-dictionary-file=missing.json"]
        else:
            command += ["--lineage.catalog.mapping-file=" + args.mapping_file.resolve().as_posix(),
                        "--lineage.catalog.name-dictionary-file=" + args.names_file.resolve().as_posix()]
        child = subprocess.Popen(command, cwd=run, stdout=log, stderr=subprocess.STDOUT,
                                 creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        try:
            deadline = time.monotonic() + 300
            while time.monotonic() < deadline:
                if child.poll() is not None:
                    raise RuntimeError(f"Private server exited {child.returncode}; see {run / 'server.log'}")
                try:
                    catalog = api(base, "/lineage-service/catalogs")
                    return child, catalog
                except (OSError, ValueError):
                    time.sleep(1)
            raise RuntimeError("Private server startup timed out")
        except BaseException:
            child.terminate()
            child.wait(timeout=30)
            raise

    def stop():
        if process is not None and process.poll() is None:
            process.terminate()
            process.wait(timeout=30)

    def cli(*parts):
        env = dict(os.environ, PYTHONIOENCODING="utf-8")
        command = [sys.executable, str(workspace / "tools/catalog-maintenance.py"), "--url", base, *map(str, parts)]
        completed = subprocess.run(command, capture_output=True, text=True, encoding="utf-8", env=env, timeout=650)
        if completed.returncode:
            raise RuntimeError(completed.stderr)

    try:
        process, catalog = start()
        result["initialized_catalog"] = catalog
        with sqlite3.connect(database) as connection:
            assert connection.execute("SELECT version FROM schema_version").fetchone()[0] == 10
        assert catalog["name_dictionary"]["entries"] == 3870
        assert catalog["table_mapping"]["unique_sources"] == 1320
        assert catalog["name_dictionary"]["storage_source"] == "database"
        state = api(base, "/lineage-service/catalogs")
        assert state["version"] == 1
        initial_fingerprint = state["fingerprint"]
        initial_stats = api(base, "/lineage-service/stats?view=raw")
        result["business_tags"] = api(base, "/lineage-service/business-tags?view=raw&limit=1")["total"]
        print("Initialized 3870 names and 1320 mappings; checking live name lookup", flush=True)
        nodes = api(base, "/lineage-service/nodes?" + urllib.parse.urlencode({"q": "编号", "kind": "column", "limit": 5}))
        assert nodes["total"] > 0
        node = nodes["items"][0]
        basis = node["name_dictionary_basis"][0]
        name_keys = ("source_type", "table_name_en", "table_name_cn", "field_name_en", "field_name_cn", "source_file", "source_locations")
        field = {key: basis[key] for key in name_keys if key in basis}
        assert "field_name_en" in field, basis
        field["field_name_cn"] = "目录维护验收编号"
        patch = {"format_version": 1, "note": "Private-copy verification", "names": [field]}
        save(run / "names-patch.json", patch)
        cli("preview", "--patch", run / "names-patch.json", "--out", run / "names-review.json")
        cli("publish", "--review", run / "names-review.json", "--out", run / "names-result.json")
        refreshed = api(base, "/lineage-service/node?" + urllib.parse.urlencode({"id": node["id"]}))
        assert refreshed["chinese_name"] == field["field_name_cn"]
        repeat = api(base, "/lineage-service/catalogs/preview", patch)
        assert repeat["changed"] is False
        assert api(base, "/lineage-service/catalogs/publish", {"patch": patch, "preview_token": repeat["preview_token"]})["changed"] is False
        try:
            review = json.loads((run / "names-review.json").read_text(encoding="utf-8"))
            api(base, "/lineage-service/catalogs/publish", {"patch": patch, "preview_token": review["preview"]["preview_token"]})
            raise AssertionError("Stale preview was accepted")
        except urllib.error.HTTPError as error:
            assert error.code == 409
        print("Name update/repeat/stale-token checks passed; testing mapping publication", flush=True)
        patch = {"format_version": 1, "mappings": [{"source": "CATALOG_TEST.ONLY", "target": "CATALOG_TEST.ONLY"}]}
        preview = api(base, "/lineage-service/catalogs/preview", patch)
        published = api(base, "/lineage-service/catalogs/publish", {"patch": patch, "preview_token": preview["preview_token"]})
        assert published["version"] == 3
        assert api(base, "/lineage-service/catalogs")["table_mapping"]["unique_sources"] == 1321
        correction = {"format_version": 1, "names": catalog["content"]["names"],
                      "mappings": [{"source": "CATALOG_TEST.ONLY", "operation": "delete"}]}
        preview = api(base, "/lineage-service/catalogs/preview", correction)
        api(base, "/lineage-service/catalogs/publish", {"patch": correction, "preview_token": preview["preview_token"]})
        assert api(base, "/lineage-service/catalogs")["fingerprint"] == initial_fingerprint
        assert api(base, "/lineage-service/stats?view=raw") == initial_stats
        assert inventory(database) == before
        cli("current", "--out", run / "current.json")
        stop()
        print("Publication/correction preserved all documents; restarting without seed files", flush=True)
        process, catalog = start(missing_seeds=True)
        assert catalog["version"] == 4
        assert api(base, "/lineage-service/catalogs")["fingerprint"] == initial_fingerprint
        assert api(base, "/lineage-service/stats?view=raw") == initial_stats
        assert inventory(database) == before
        result.update(verified=True, final_catalog=catalog, unchanged_inventory=before)
        save(run / "result.json", result)
        print(json.dumps({"verified": True, "documents": before["documents"], "version": 4, "workspace": str(run)}, ensure_ascii=True), flush=True)
    except BaseException as error:
        result.update(verified=False, error=str(error))
        save(run / "result.json", result)
        raise
    finally:
        stop()
        log.close()


if __name__ == "__main__":
    main()
