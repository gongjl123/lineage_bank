"""Read-only source DB rehearsal of business-label fixes on a private Java server."""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import re
import shutil
import socket
import sqlite3
import subprocess
import sys
import tempfile
import time
import urllib.parse
import urllib.request

sys.dont_write_bytecode = True
spec = importlib.util.spec_from_file_location("catalog_check", Path(__file__).with_name("check-catalog-maintenance.py"))
catalog = importlib.util.module_from_spec(spec)
spec.loader.exec_module(catalog)


def fetch(base, route, **params):
    url = base + route + ("?" + urllib.parse.urlencode(params) if params else "")
    with urllib.request.urlopen(url, timeout=60) as response:
        return json.load(response)


def tags(base):
    items = []
    for offset in range(0, 20000, 200):
        result = fetch(base, "/lineage-service/business-tags", view="raw", offset=offset, limit=200)
        items.extend(result["items"])
        if len(items) >= result["total"]:
            return items
    raise AssertionError("Unexpectedly large catalog")


def verify(base):
    configuration = fetch(base, "/lineage-service/catalogs")
    names = {"\0".join(row[key] for key in ("source_type", "table_name_en", "field_name_en")): row
             for row in configuration["content"]["names"]}
    canonical = json.dumps(names, sort_keys=True, ensure_ascii=False, separators=(",", ":"))
    assert configuration["name_dictionary"]["configuration_fingerprint"] == hashlib.sha256(canonical.encode("utf-8")).hexdigest()
    root = "column:YBT.T_EAST_YBT_BHYXYZB::HTBH"
    expected = {"国际/国内保函", "国际贸易项下融资性风险参贷", "其他担保类业务（提货担保+提单背书）",
                "国际/国内信用证", "贷款承诺信息"}
    results = {}
    for view in ("raw", "mapped"):
        rows = fetch(base, "/lineage-service/business-tags", id=root, view=view, limit=100)
        assert {row["name"] for row in rows["items"]} == expected, rows
        diagnostics = fetch(base, "/lineage-service/business-label-evidence", id=root, view=view, limit=100)
        assert diagnostics["total"] == 4
        assert all(row["status"] == "partial" and row["issues"] for row in diagnostics["items"]), diagnostics
        for row in diagnostics["items"]:
            assert row["filter_condition"]
            for value in row["labels"]:
                assert value["conditions"] and value["evidence"], value
                assert value["name"] in expected
        for tag in expected:
            lineage = fetch(base, "/lineage-service/business-lineage", id=root, tag=tag, view=view,
                            direction="upstream", depth=2, max_nodes=100)
            assert lineage["candidate_business"] is True
            assert lineage["business_propagated"] is False
            evidence = fetch(base, "/lineage-service/evidence", id=root, business_tag=tag, business_root=root, view=view, limit=100)
            assert evidence["total"] == (2 if tag in {"国际/国内保函", "国际贸易项下融资性风险参贷", "其他担保类业务（提货担保+提单背书）"} else 1)
        results[view] = {"catalog": rows, "diagnostics": diagnostics}
    assert results["raw"]["catalog"] == results["mapped"]["catalog"]
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-db", type=Path, default=Path("var/lineage.sqlite3"))
    parser.add_argument("--jar", type=Path, default=Path("val-start/target/val-start-1.0.0-SNAPSHOT.jar"))
    parser.add_argument("--java", required=True)
    parser.add_argument("--max-heap", default="6g")
    parser.add_argument("--previous-url", default="http://127.0.0.1:8770")
    parser.add_argument("--reference-url", default="http://127.0.0.1:8769")
    parser.add_argument("--parity-reference-cache", type=Path,
                        help="Run the full table/path comparison using an earlier Python V6 snapshot")
    args = parser.parse_args()
    run = Path(tempfile.mkdtemp(prefix="business-label-rehearsal-", dir=Path.cwd() / "var"))
    print(f"WORKSPACE={run}", flush=True)
    before_tags = tags(args.previous_url)
    before_stats = {view: fetch(args.previous_url, "/lineage-service/stats", view=view) for view in ("raw", "mapped")}
    catalog.save(run / "previous-tags.json", before_tags)
    catalog.save(run / "previous-stats.json", before_stats)
    database = run / "rehearsal.sqlite3"
    with sqlite3.connect(args.source_db.resolve().as_uri() + "?mode=ro", uri=True) as source:
        with sqlite3.connect(database) as target:
            source.backup(target)
    inventory = catalog.inventory(database)
    catalog.save(run / "before.json", inventory)
    shutil.copyfile(args.jar, run / "app.jar")
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    base = f"http://127.0.0.1:{port}"
    log = (run / "server.log").open("w", encoding="utf-8")
    command = [args.java, "-Xms512m", "-Xmx" + args.max_heap, "-Dfile.encoding=UTF-8", "-jar", str(run / "app.jar"),
               "--server.address=127.0.0.1", f"--server.port={port}", "--lineage.database.backend=sqlite",
               "--lineage.database.url=jdbc:sqlite:" + database.as_posix(),
               "--lineage.upload.directory=" + (run / "uploads").as_posix(),
               "--lineage.catalog.mapping-file=", "--lineage.catalog.name-dictionary-file="]
    process = subprocess.Popen(command, cwd=run, stdout=log, stderr=subprocess.STDOUT,
                               creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    result = {"workspace": str(run), "max_heap": args.max_heap,
              "jar_sha256": hashlib.sha256((run / "app.jar").read_bytes()).hexdigest()}
    try:
        deadline = time.monotonic() + 360
        while time.monotonic() < deadline:
            if process.poll() is not None:
                raise RuntimeError(f"Private server exited {process.returncode}; see {run / 'server.log'}")
            try:
                health = fetch(base, "/lineage-service/health")
                break
            except OSError:
                time.sleep(1)
        else:
            raise TimeoutError("Private server startup timed out")
        print("Private server ready; checking five business values and evidence", flush=True)
        details = verify(base)
        catalog.save(run / "field-checks.json", details)
        after_tags = tags(base)
        reference_tags = tags(args.reference_url)
        catalog.save(run / "current-tags.json", after_tags)
        catalog.save(run / "reference-tags.json", reference_tags)
        before_names = {row["name"] for row in before_tags}
        after_names = {row["name"] for row in after_tags}
        reference_names = {row["name"] for row in reference_tags}
        for view in ("raw", "mapped"):
            assert fetch(base, "/lineage-service/stats", view=view) == before_stats[view]
        assert catalog.inventory(database) == inventory
        assert health["name_dictionary"]["entries"] == 3870 and health["table_mapping"]["unique_sources"] == 1320
        if args.parity_reference_cache:
            subprocess.run([sys.executable, str(Path(__file__).with_name("check-business-parity.py").resolve()),
                            "--java-url", base, "--python-url", args.reference_url,
                            "--source-db", str(args.source_db.resolve()), "--reference-cache", str(args.parity_reference_cache.resolve()),
                            "--skip-originals", "--out", str(run / "parity")], check=True)
            result["parity_report"] = str(run / "parity" / "result.json")
        result.update(verified=True, unchanged_inventory=inventory, health=health,
                      previous_tags=len(before_names), current_tags=len(after_names), reference_tags=len(reference_names),
                      previous_std_codes=sum(bool(re.fullmatch(r"STD_[A-Z0-9_]+", name, re.I)) for name in before_names),
                      current_std_codes=sum(bool(re.fullmatch(r"STD_[A-Z0-9_]+", name, re.I)) for name in after_names),
                      removed=sorted(before_names - after_names), added=sorted(after_names - before_names),
                      java_only=sorted(after_names-reference_names), python_only=sorted(reference_names-after_names))
        catalog.save(run / "result.json", result)
        print(json.dumps({key: result[key] for key in ("verified", "previous_tags", "current_tags", "reference_tags",
                                                       "previous_std_codes", "current_std_codes")}), flush=True)
    except BaseException as error:
        result.update(verified=False, error=str(error))
        catalog.save(run / "result.json", result)
        raise
    finally:
        if process.poll() is None:
            process.terminate()
            process.wait(timeout=30)
        log.close()


if __name__ == "__main__":
    main()
