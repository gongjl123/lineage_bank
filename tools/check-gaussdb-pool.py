"""Read-only physical Druid timeout probe; keep credentials off argv and output."""
import argparse
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar',type=Path,required=True)
    args=parser.parse_args()
    root=Path(__file__).resolve().parent.parent
    config=json.loads((root/'var/gaussdb-test/connection.json').read_text(encoding='utf-8'))
    assert config['jdbc_url']=='jdbc:postgresql://192.168.127.128:5432/regulation'
    run=Path(tempfile.mkdtemp(prefix='cluster-rehearsal-opengauss-pool-',dir=root/'var'))
    shutil.copyfile(__file__,run/Path(__file__).name)
    shutil.copyfile(root/'tools/GaussDbPoolProbe.java',run/'GaussDbPoolProbe.java')
    with zipfile.ZipFile(args.jar) as archive:
        for name in archive.namelist():
            if name.startswith(('BOOT-INF/classes/','BOOT-INF/lib/')) and not name.endswith('/'):
                target=(run/name).resolve();assert run in target.parents
                target.parent.mkdir(parents=True,exist_ok=True);target.write_bytes(archive.read(name))
    classes=run/'classes';classes.mkdir()
    cp=os.pathsep.join(str(run/p) for p in ['classes','BOOT-INF/classes','BOOT-INF/lib/*'])
    java=Path(r'C:\Program Files\Java\jdk-17\bin')
    with (run/'compile.log').open('wb') as log:
        subprocess.run([str(java/'javac.exe'),'--release','17','-cp',cp,'-d',str(classes),str(run/'GaussDbPoolProbe.java')],stdout=log,stderr=subprocess.STDOUT,check=True,timeout=60,creationflags=0x08000000)
    with (run/'probe.log').open('wb') as log:
        result=subprocess.run([str(java/'java.exe'),'-Xmx256m','-cp',cp,'GaussDbPoolProbe',str(run/'result.json')],input=json.dumps(config).encode(),stdout=log,stderr=subprocess.STDOUT,timeout=45,creationflags=0x08000000)
    assert config['password'] not in (run/'probe.log').read_text(encoding='utf-8',errors='replace')
    assert result.returncode==0,'Probe failed; inspect sanitized log in '+str(run)
    value=json.loads((run/'result.json').read_text(encoding='utf-8'))
    assert value['verified'] and value['read_only_sleep_seconds']>=11
    print(json.dumps(dict(workspace=str(run),**value),ensure_ascii=True))


if __name__=='__main__':main()
