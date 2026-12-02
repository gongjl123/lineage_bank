"""Preview/publish catalog patches through Java APIs; never edits the database directly."""
import argparse
import json
from pathlib import Path
import sys
import urllib.error
import urllib.request


def request(base, path, body=None):
    data = None if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(base.rstrip("/") + "/lineage-service/catalogs" + path, data=data,
                                 headers={"Content-Type": "application/json", "Accept": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=600) as response:
            value = json.load(response)
            if isinstance(value, dict) and "code" in value and "msg" in value:
                if str(value["code"]) != "0":
                    raise RuntimeError(f"Business {value['code']}: {value['msg']}")
                return value.get("result")
            return value
    except urllib.error.HTTPError as error:
        raise RuntimeError(f"HTTP {error.code}: {error.read().decode('utf-8')}") from error


def read(path):
    return json.loads(Path(path).read_text(encoding="utf-8-sig"))


def write(path, value):
    target = Path(path)
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--url", default="http://127.0.0.1:8770")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("current").add_argument("--out", required=True)
    preview = commands.add_parser("preview")
    inputs = preview.add_mutually_exclusive_group(required=True)
    inputs.add_argument("--patch", help="Version 1 incremental catalog patch")
    inputs.add_argument("--names-seed", help="Version 2 dictionary seed; upsert entries without deleting omissions")
    preview.add_argument("--out", required=True)
    command = commands.add_parser("publish")
    command.add_argument("--review", required=True)
    command.add_argument("--out", required=True)
    args = parser.parse_args()
    base = args.url.rstrip("/")
    if args.command == "current":
        result = request(base, "")
    elif args.command == "preview":
        if args.names_seed:
            seed = read(args.names_seed)
            if seed.get("format_version") != 2 or not isinstance(seed.get("entries"), list):
                raise ValueError("Expected a version 2 name dictionary seed")
            patch = {"format_version": 1, "names": seed["entries"], "sources": seed.get("sources", []),
                     "note": f"Incremental dictionary import: {Path(args.names_seed).name}"}
        else:
            patch = read(args.patch)
        result = {"url": base, "action": "publish", "patch": patch,
                  "preview": request(base, "/preview", patch)}
    else:
        review = read(args.review)
        if review.get("url") != base or review.get("action") != args.command:
            raise ValueError("Review target/action differs from this command")
        if Path(args.out).resolve() == Path(args.review).resolve():
            raise ValueError("Keep the review file; use a separate result path")
        body = {"previewToken": review["preview"]["previewToken"]}
        body["patch"] = review["patch"]
        result = {"url": base, "action": args.command, "result": request(base, "/" + args.command, body)}
    write(args.out, result)
    detail = result.get("preview", result.get("result", result))
    summary = {key: detail[key] for key in ("version", "changed", "nameEntries", "mappingEntries") if key in detail}
    print(json.dumps(summary, ensure_ascii=True))
    print(f"Saved: {Path(args.out).resolve()}")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, RuntimeError) as error:
        print(str(error), file=sys.stderr)
        sys.exit(1)
