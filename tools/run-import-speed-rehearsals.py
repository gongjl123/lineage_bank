"""Run optimized import cases sequentially and reclaim only verified private copies."""
import argparse
import importlib.util
import json
from pathlib import Path
import subprocess
import sys


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("--jar",type=Path,required=True)
    parser.add_argument("--label",default="v3")
    parser.add_argument("--workloads",nargs="+",choices=("full","none","partial"),default=["full","none","partial"])
    args=parser.parse_args()
    if not args.label.isalnum():raise ValueError("Simple run label required")
    repo=Path(__file__).resolve().parent.parent;root=repo/"var/full-snapshot-p5-20261104"
    phase=root/"speed-optimization"
    spec=importlib.util.spec_from_file_location("owned_cleanup",repo/"tools/run-full-snapshot-remaining-cases.py")
    cleanup=importlib.util.module_from_spec(spec);spec.loader.exec_module(cleanup)
    for workload in args.workloads:
        run=root/("workspace-"+workload+"-"+args.label)
        print(json.dumps({"phase":"starting","workload":workload,"run":run.name}),flush=True)
        with (phase/(run.name+".log")).open("wb") as log:
            subprocess.run([sys.executable,str(repo/"tools/check-full-snapshot-memory.py"),"--fixture",str(root/"paired-fixture"),
                            "--jar",str(args.jar.resolve()),"--run",str(run),"--engine","workspace","--workload",workload,
                            "--flush-owned-files-seconds","2"],stdout=log,stderr=subprocess.STDOUT,check=True)
        report=phase/(workload+"-"+args.label+"-comparison.json")
        with (phase/(workload+"-"+args.label+"-comparison.log")).open("wb") as log:
            subprocess.run([sys.executable,str(repo/"tools/compare-import-speed-results.py"),"--run",str(run),
                            "--baseline-proof",str(root/(workload+"-comparison.json")),
                            "--fixture",str(root/"paired-fixture/fixture.json"),"--out",str(report)],
                           stdout=log,stderr=subprocess.STDOUT,check=True)
        verified=json.loads(report.read_text(encoding="utf-8"));assert verified["verified"]
        print(json.dumps({"phase":"verified","workload":workload,"comparison":verified["comparison"]}),flush=True)
        cleanup.clean_verified(root,run)
    print(json.dumps({"phase":"all-requested-cases-verified","label":args.label}),flush=True)


if __name__=="__main__":main()
