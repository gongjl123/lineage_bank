"""Read-only publication audit, separate from HTTP workflow acceptance."""
import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import time

def module(name, path):
    spec=importlib.util.spec_from_file_location(name,path)
    value=importlib.util.module_from_spec(spec);spec.loader.exec_module(value);return value

root=Path(sys.argv[1]).resolve()
assert root.name=='lineage-container-budget-20261105-2138'
run=root/'http-resume-2g';database=run/'test.sqlite3'
result=json.loads((run/'http-container-result.json').read_text())
assert result['phase']=='failed'
for identifier in result['clientIds']+[result['serverId']]:
    state=json.loads(subprocess.check_output(['docker','inspect',identifier],text=True))[0]
    assert not state['State']['Running'] and state['Config']['Labels']['lineage.rehearsal'].startswith('resource-budget-http')
monitor=module('audit_monitor',root/'tools/check-import-container-budget.py')
fingerprints=module('audit_fingerprints',root/'tools/check-full-snapshot-memory.py')
search=module('audit_search',root/'tools/check-full-projection.py')
comparison=module('audit_comparison',root/'tools/compare-full-snapshot-results.py')
paired=module('audit_paired',root/'tools/run-container-budget-matrix.py')
fixture=json.loads((root/'fixture/fixture.json').read_text())
state=comparison.verify_inputs(run,fixture,{'workload':'full'})
assert state==[result['sourceState'][0],54,30,24]
monitor.save(run/'published-input-proof.json',{'allInputHashesVerified':True,'publishedState':state,'documents':1556,
    'scope':'published data only; continuous HTTP workflow failed'})
started=time.time()
monitor.save(run/'publication-audit-status.json',{'phase':'fingerprints','startedAt':started})
monitor.save(run/'fingerprints.json',fingerprints.fingerprints(database))
monitor.save(run/'publication-audit-status.json',{'phase':'semantic-fingerprints','startedAt':started})
monitor.save(run/'semantic-fingerprints.json',{table:comparison.semantic_table(database,table) for table in ('payloads','query_nodes')})
monitor.save(run/'publication-audit-status.json',{'phase':'search','startedAt':started})
monitor.save(run/'search-fingerprints.json',search.search_fingerprints(database))
parity=paired.compare_semantics(root/'reference',run)
monitor.save(run/'native-parity.json',parity)
assert parity['verified']
monitor.save(run/'publication-audit-status.json',{'phase':'complete','publishedDataVerified':True,
    'continuousHttpWorkflowPassed':False,'seconds':time.time()-started,'publishedState':state})
