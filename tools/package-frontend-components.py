"""Package the reviewed source directly from the user-designated delivery directory."""
import hashlib
import json
from datetime import datetime, timezone
from pathlib import Path
import zipfile
import shutil

ROOT = Path(__file__).resolve().parent.parent
DESTINATION = ROOT / "var/前端三组件交付-20261111"
SOURCE = DESTINATION / "血缘前端三组件源码迁移包/血缘前端三组件源码迁移包"
REPORT = ROOT / "var/frontend-components-validation-20261112/report.json"
QUALITY = ROOT / "var/frontend-components-validation-20261112/quality-report.json"


def sha256(content):
    return hashlib.sha256(content).hexdigest()


def main():
    report = json.loads(REPORT.read_text(encoding="utf-8"))
    if report["status"] != "passed":
        raise RuntimeError("Browser verification must pass before packaging")
    quality = json.loads(QUALITY.read_text(encoding="utf-8"))
    if quality["status"] != "passed" or quality["findings"]:
        raise RuntimeError("Frontend quality checks must pass before packaging")
    for verification in (report, quality):
        if not verification.get("source") or Path(verification["source"]).resolve() != SOURCE.resolve():
            raise RuntimeError("Verification must use the user-designated delivery source")
    DESTINATION.mkdir(parents=True, exist_ok=True)
    allowed_roots = {"src", "examples"}
    allowed_files = {"README.md", "dependencies.json"}
    payload = {}
    for file in sorted(SOURCE.rglob("*")):
        if not file.is_file():
            continue
        relative = file.relative_to(SOURCE)
        if relative.as_posix() == "交付清单.json":
            continue
        if relative.parts[0] not in allowed_roots and relative.as_posix() not in allowed_files:
            raise RuntimeError("Unexpected delivery content: " + str(relative))
        if any(part in {"node_modules", "dist", "tests", "tools", "target"} for part in relative.parts):
            raise RuntimeError("Non-runtime content in source: " + str(relative))
        payload[relative.as_posix()] = file.read_bytes()
    if {name: sha256(content) for name, content in payload.items()} != report.get("sourceHashes"):
        raise RuntimeError("Delivery source differs from the browser-verified source")
    checked_source = {name: sha256(content) for name, content in payload.items() if name.endswith((".js", ".vue"))}
    if checked_source != quality.get("sourceHashes"):
        raise RuntimeError("Delivery JavaScript/Vue differs from the quality-checked source")
    files = [{"path": name, "bytes": len(content), "sha256": sha256(content)} for name, content in payload.items()]
    manifest = {
        "name": "血缘前端三组件源码迁移包",
        "createdAt": datetime.now(timezone.utc).isoformat(),
        "publicComponents": ["LineageImport", "LineageTableViewer", "LineageSummary"],
        "independentEntries": {"import": "src/components/Lineage/lineageImport.vue", "summary": "src/components/Lineage/lineageSummary.vue", "detail": "src/components/Lineage/lineageTableViewer.vue"},
        "examplePages": ["examples/LineageImportPage.vue", "examples/LineageSummaryPage.vue", "examples/LineageDetailPage.vue"],
        "crossPageInteraction": False,
        "runtimeFiles": sum(name.startswith("src/") for name in payload),
        "files": files,
        "note": "清单不包含自身；仅交付前端源码、接入示例和依赖说明。",
    }
    payload["交付清单.json"] = json.dumps(manifest, ensure_ascii=False, indent=2).encode("utf-8")
    archive = DESTINATION / "血缘前端三组件源码迁移包.zip"
    backup = DESTINATION / "血缘前端三组件源码迁移包-拆分前备份.zip"
    if archive.exists() and not backup.exists():
        shutil.copy2(archive, backup)
    # Source files are maintained here directly. Packaging only generates artifacts.
    pending_archive = archive.with_suffix(".zip.tmp")
    with zipfile.ZipFile(pending_archive, "w", zipfile.ZIP_DEFLATED) as bundle:
        for name, content in payload.items():
            bundle.writestr("血缘前端三组件源码迁移包/" + name, content)
    with zipfile.ZipFile(pending_archive) as bundle:
        assert bundle.testzip() is None
        assert len(bundle.namelist()) == len(payload)
        for file in files:
            assert sha256(bundle.read("血缘前端三组件源码迁移包/" + file["path"])) == file["sha256"]
            assert sha256((SOURCE / file["path"]).read_bytes()) == file["sha256"]
    pending_archive.replace(archive)
    (SOURCE / "交付清单.json").write_bytes(payload["交付清单.json"])
    digest = sha256(archive.read_bytes())
    (DESTINATION / "SHA256.txt").write_text(digest + "  " + archive.name + "\n", encoding="utf-8")
    concise_report = {key: report[key] for key in ["status", "checkedAt", "source", "productionBuild", "checks", "errors", "databaseWrites", "note"]}
    concise_report["archiveSha256"] = digest
    concise_report["codeQuality"] = {key: quality[key] for key in ["status", "checkedAt", "scope", "files", "rules", "counts", "externalFilesNotAvailable"]}
    (DESTINATION / "验证报告.json").write_text(json.dumps(concise_report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({"archive": str(archive), "bytes": archive.stat().st_size, "files": len(payload),
                      "runtimeFiles": manifest["runtimeFiles"], "sha256": digest}, ensure_ascii=False))


if __name__ == "__main__":
    main()
