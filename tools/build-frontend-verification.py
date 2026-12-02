"""Export a Vue frontend for developing against a separate intranet backend."""
import argparse
import json
from pathlib import Path
import shutil

ROOT=Path(__file__).resolve().parents[1]

def add_workflow_tools(out):
    names=['response-contract','consistency','import-progress','import-batch-result','import-conflicts',
           'import-request-flow','import-empty-files','document-manager','dqc-ui']
    (out/'tools').mkdir(exist_ok=True)
    for name in names:shutil.copy2(ROOT/'tools'/('check-'+name+'.cjs'),out/'tools'/('check-'+name+'.cjs'))
    helper=(ROOT/'tools/frontend-test-source.cjs').read_text(encoding='utf-8')
    helper=helper.replace('../frontend/src','../src').replace('../frontend/node_modules','../node_modules')
    (out/'tools/frontend-test-source.cjs').write_bytes(helper.encode('utf-8'))
    fixture=(ROOT/'frontend/tests/workflows.test.mjs').read_text(encoding='utf-8').replace("new URL('../../',", "new URL('../',")
    (out/'tests/workflows.test.mjs').write_bytes(fixture.encode('utf-8'))

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--out',type=Path,required=True)
    out=parser.parse_args().out.resolve();out.mkdir(parents=True,exist_ok=True)
    assert not any(out.iterdir()),'Use an empty output directory'
    for name in ['src','tests']:shutil.copytree(ROOT/'frontend'/name,out/name)
    for name in ['package.json','package-lock.json','vite.config.js','index.html','asset-preview.html','json-import.html','import-dialog-preview.html']:
        shutil.copy2(ROOT/'frontend'/name,out/name)
    package=json.loads((out/'package.json').read_text(encoding='utf-8'))
    for name in ['build:java','test:browser','test:components']:package['scripts'].pop(name,None)
    (out/'package.json').write_bytes((json.dumps(package,ensure_ascii=False,indent=2)+'\n').encode('utf-8'))
    for source in (ROOT/'integration/standalone-frontend').iterdir():
        if source.is_file():shutil.copy2(source,out/source.name)
    add_workflow_tools(out)
    print(json.dumps(dict(passed=True,files=sum(p.is_file() for p in out.rglob('*')),directory=str(out)),ensure_ascii=True))

if __name__=='__main__':main()
