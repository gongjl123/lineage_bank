"""Sequential paired rehearsals. Reclaim only task-generated, verified database copies."""
import ctypes
import json
from pathlib import Path
import subprocess
import sys


def clean_verified(root,run):
    run=run.resolve()
    assert run.is_relative_to(root.resolve()) and not run.is_symlink()
    result=json.loads((run/"result.json").read_text(encoding="utf-8"))
    assert result["exitCode"]==0 and result["java"]["verified"]
    kernel=ctypes.WinDLL("kernel32",use_last_error=True)
    kernel.CreateFileW.restype=ctypes.c_void_p
    kernel.CreateFileW.argtypes=[ctypes.c_wchar_p,ctypes.c_ulong,ctypes.c_ulong,ctypes.c_void_p,ctypes.c_ulong,ctypes.c_ulong,ctypes.c_void_p]
    kernel.CloseHandle.argtypes=[ctypes.c_void_p]
    removed=[]
    for name in ("test.sqlite3","test.sqlite3-wal","test.sqlite3-shm","test.sqlite3-journal"):
        path=run/name
        if not path.exists():continue
        assert not path.is_symlink() and path.resolve().parent==run
        handle=kernel.CreateFileW(str(path),0xC0000000,0,None,3,128,None)
        if handle==ctypes.c_void_p(-1).value:raise ctypes.WinError(ctypes.get_last_error())
        kernel.CloseHandle(handle)
        removed.append({"file":name,"bytes":path.stat().st_size});path.unlink()
    (run/"verified-disk-cleanup.json").write_text(json.dumps(removed,indent=2),encoding="utf-8")


def main():
    repo=Path(__file__).resolve().parent.parent;root=repo/"var/full-snapshot-p5-20261104"
    full=json.loads((root/"full-comparison.json").read_text(encoding="utf-8"));assert full["verified"]
    for name in ("legacy-full-4","workspace-full-v2"):clean_verified(root,root/name)
    for workload in ("none","partial"):
        runs=[]
        for engine,jar in (("legacy",root/"paired-fixture/baseline.jar"),("workspace",root/"workspace-v2.jar")):
            run=root/(engine+"-"+workload+"-v2");runs.append(run)
            print(json.dumps({"phase":"starting","engine":engine,"workload":workload}),flush=True)
            with (root/(run.name+"-run.log")).open("wb") as log:
                subprocess.run([sys.executable,str(repo/"tools/check-full-snapshot-memory.py"),"--fixture",str(root/"paired-fixture"),
                                "--jar",str(jar),"--run",str(run),"--engine",engine,"--workload",workload,
                                "--flush-owned-files-seconds","2"],stdout=log,stderr=subprocess.STDOUT,check=True)
        with (root/(workload+"-comparison.log")).open("wb") as log:
            subprocess.run([sys.executable,str(repo/"tools/compare-full-snapshot-results.py"),"--left",str(runs[0]),"--right",str(runs[1]),
                            "--fixture",str(root/"paired-fixture/fixture.json"),"--out",str(root/(workload+"-comparison.json"))],
                           stdout=log,stderr=subprocess.STDOUT,check=True)
        print(json.dumps({"phase":"pair-verified","workload":workload}),flush=True)
        for run in runs:clean_verified(root,run)
    print(json.dumps({"phase":"all-pairs-verified"}),flush=True)


if __name__=="__main__":main()
