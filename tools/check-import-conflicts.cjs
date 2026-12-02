const frontend = require("./frontend-test-source.cjs");
// Exercise actual import decisions and submit flow without touching a running service.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const nodes = new Map();
class Element {
  constructor(tag = 'div', text = '', value = '') { this.tagName = tag; this.textContent = text; this.value = value; this.children = []; this.dataset = {}; this.attributes = new Map(); this.classList = {toggle(){},remove(){}}; }
  set id(value) { this._id = value; nodes.set(value, this); } get id() { return this._id; }
  append(...children) { this.children.push(...children); }
  replaceChildren(...children) { this.children = children; }
  setAttribute(name,value) { this.attributes.set(name,value); }
  removeAttribute(name) { this.attributes.delete(name); }
  hasAttribute(name) { return this.attributes.has(name); }
}
const element = id => { if (!nodes.has(id)) { const n = new Element(); n.id = id; } return nodes.get(id); };
const context = {window:{}, document:{getElementById:element,querySelector:selector=>element(selector.slice(1)),createElement:tag=>new Element(tag),querySelectorAll:()=>[]},
  Option:class extends Element { constructor(text,value) { super('option',text,value); } },
  localStorage:{setItem(){},removeItem(){}},setTimeout:fn=>fn()};
frontend.install(context); vm.createContext(context);
vm.runInContext(frontend.source("import.js"),context);
const Controller = context.window.LineageImportController;
const walk = node => [node,...node.children.flatMap(walk)];
const conflict = (filename='folder/job.json', inBatch=false) => ({filename,incoming_hash:'incoming',derivations:4,candidates:[
  {id:'existing-id',hash:'stored-hash',filename:'old/job.json',derivations:196,in_batch:inBatch,added_targets:4,removed_targets:196,modified_targets:0,removed_examples:['S.FINAL::C']} ]});
const result = (dry, conflicts=[]) => ({id:dry?'preview':'commit',total:1,status:'succeeded',phase:'complete',dry_run:dry,result:{added:1,updated:0,unchanged:0,
  stats:{documents:2,tables:2},issues:conflicts.length ? [{code:'IMPORT_NAME_CONFLICT',data:{files:conflicts}}] : []}});
(async()=>{
  let imported=0;
  const controller=new Controller(async()=>imported++);
  element('import-line').value='east';
  controller.selectionError=()=>''; controller.ensureSession=async()=>{};
  controller.session={id:'session',status:'uploading',files:[{index:0,filename:'folder/job.json',size:1,uploaded:true}],uploaded:1,total:1,uploaded_bytes:1,total_bytes:1};
  const calls=[];
  controller.request=async(path,method,body)=>{
    calls.push({path,method,body:body && JSON.parse(JSON.stringify(body))});
    if(path.includes('/submit'))return{id:path.includes('true')?'preview':'commit'};
    if(path==='import-jobs/preview')return result(true,controller.decisions.size?[]:[conflict()]);
    if(path==='import-jobs/commit')return result(false);
    throw Error(path);
  };
  await controller.start(false);
  assert.equal(controller.conflicts.length,1);
  const comparisonText=walk(element('import-conflicts')).map(n=>n.textContent).join('\n');
  assert.match(comparisonText,/本次文件相对该已有文件：目标字段新增 4 个、不再包含 196 个、定义变化 0 个/);
  assert.match(comparisonText,/对比文件有、本次文件不再包含的目标字段示例/);
  assert.equal(calls.filter(c=>c.path.includes('dry_run=false')).length,0);
  const before=calls.length;
  await controller.start(false);
  assert.equal(calls.length,before,'Unresolved files must not be submitted');
  assert.match(element('import-result').textContent,/先为每份同名文件选择/);
  let select=walk(element('import-conflicts')).find(n=>n.tagName==='select');
  select.value='update:existing-id'; select.onchange();
  assert.equal(controller.decisions.get('folder/job.json').expected_hash,'stored-hash');
  select=walk(element('import-conflicts')).find(n=>n.tagName==='select');
  select.value='add'; select.onchange();
  await controller.start(false);
  const commit=calls.find(c=>c.path.includes('dry_run=false'));
  assert.deepEqual(commit.body.decisions,[{filename:'folder/job.json',incoming_hash:'incoming',action:'add'}]);
  assert.deepEqual(calls.filter(c=>c.path.includes('/submit')).map(c=>c.path.split('dry_run=')[1]), ['true','false'],
    'Selecting an add action after a successful preview must proceed directly to commit');
  assert.equal(imported,1); assert.equal(controller.session,null);

  // Use the real controller with a fresh fixture for each transition. Formal jobs
  // still validate the submitted hashes and can reject stale choices.
  async function reviewedController() {
    const instance=new Controller(async()=>{}), submitted=[];
    instance.selectionError=()=>''; instance.ensureSession=async()=>{};
    instance.session={id:'reviewed',status:'uploading',files:[{index:0,filename:'folder/job.json',size:1,uploaded:true}],uploaded:1,total:1,uploaded_bytes:1,total_bytes:1};
    instance.request=async(path,method,body)=>{
      if(path.includes('/submit')) {
        submitted.push({dry:path.includes('dry_run=true'),body:JSON.parse(JSON.stringify(body))});
        return {id:path.includes('dry_run=true')?'preview':'commit'};
      }
      if(path==='import-jobs/preview') return result(true,[conflict()]);
      if(path==='import-jobs/commit') return instance.commitFailure || result(false);
      throw Error(path);
    };
    await instance.start(false);
    return {instance,submitted};
  }
  for(const action of ['skip','update']) {
    const {instance,submitted}=await reviewedController();
    instance.chooseAllConflicts(action);
    await instance.start(false);
    assert.deepEqual(submitted.map(call=>call.dry),[true,false]);
    assert.equal(submitted[1].body.decisions[0].action,action);
    assert.equal(submitted[1].body.decisions[0].incoming_hash,'incoming');
    if(action==='update') assert.equal(submitted[1].body.decisions[0].expected_hash,'stored-hash');
  }
  for(const change of ['explicit-validation','new-session','failed-session','restored-without-preview']) {
    const {instance,submitted}=await reviewedController();
    instance.chooseAllConflicts('add');
    if(change==='new-session') instance.session.id='other-session';
    if(change==='failed-session') instance.session.status='failed';
    if(change==='restored-without-preview') instance.validatedSessionId=null;
    await instance.start(change==='explicit-validation');
    assert.deepEqual(submitted.map(call=>call.dry),[true,true],change+' must not bypass preview');
  }
  const stale=await reviewedController();
  stale.instance.chooseAllConflicts('update');
  stale.instance.commitFailure={status:'failed',phase:'validating',dry_run:false,error:'changed',issues:[{code:'IMPORT_REVIEW_STALE',message:'refresh'}]};
  await stale.instance.start(false);
  assert.deepEqual(stale.submitted.map(call=>call.dry),[true,false]);
  assert.equal(stale.instance.validatedSessionId,null);
  assert.equal(stale.instance.decisions.size,0);
  await stale.instance.start(false);
  assert.deepEqual(stale.submitted.map(call=>call.dry),[true,false,true], 'Stale choices require a fresh preview');

  const many=new Controller(async()=>{});
  many.conflicts=Array.from({length:43},(_,n)=>conflict('part'+n+'/job.json',n===0));
  many.renderConflicts();
  const selects=walk(element('import-conflicts')).filter(n=>n.tagName==='select');
  assert.equal(selects.length,20);
  assert.ok(!selects[0].children.some(n=>n.value==='update:existing-id'),'Cannot update an uncommitted batch member');
  selects[1].value='skip'; selects[1].onchange();
  assert.equal(many.decisions.get('part1/job.json').action,'skip');
  let next=walk(element('import-conflicts')).find(n=>n.textContent==='下一页'); next.onclick();
  assert.equal(many.conflictPage,1);
  let previous=walk(element('import-conflicts')).find(n=>n.textContent==='上一页'); previous.onclick();
  assert.equal(walk(element('import-conflicts')).filter(n=>n.tagName==='select')[1].value,'skip');
  walk(element('import-conflicts')).find(n=>n.textContent==='全部跳过本次同名文件').onclick();
  assert.equal(many.decisions.size,43);
  assert.ok([...many.decisions.values()].every(d=>d.action==='skip'&&d.incoming_hash==='incoming'));
  walk(element('import-conflicts')).find(n=>n.textContent==='全部新增独立来源').onclick();
  assert.equal(many.decisions.size,43);
  assert.ok([...many.decisions.values()].every(d=>d.action==='add'&&d.incoming_hash==='incoming'));
  assert.equal(walk(element('import-conflicts')).find(n=>n.textContent==='批量更新唯一匹配项').disabled,true,
    'Multiple incoming files must not silently update the same existing target');

  const bulk=new Controller(async()=>{throw Error('Bulk choice must not submit');});
  bulk.conflicts=Array.from({length:67},(_,n)=>{
    const file=conflict('part'+n+'/job.json');
    Object.assign(file.candidates[0],{id:'existing-'+n,hash:'hash-'+n});return file;
  });
  bulk.renderConflicts();
  walk(element('import-conflicts')).find(n=>n.textContent==='批量更新唯一匹配项').onclick();
  assert.equal(bulk.decisions.size,67,'Bulk choice must include all pages');
  for(let n=0;n<67;n++) assert.deepEqual(JSON.parse(JSON.stringify(bulk.decisions.get('part'+n+'/job.json'))),{
    filename:'part'+n+'/job.json',incoming_hash:'incoming',action:'update',target_id:'existing-'+n,expected_hash:'hash-'+n});
  walk(element('import-conflicts')).find(n=>n.textContent==='下一页').onclick();
  assert.equal(bulk.conflictPage,1);
  assert.ok(walk(element('import-conflicts')).filter(n=>n.tagName==='select').every(n=>n.value.startsWith('update:existing-')));
  walk(element('import-conflicts')).find(n=>n.textContent==='全部新增独立来源').onclick();
  assert.ok([...bulk.decisions.values()].every(d=>d.action==='add'));
  bulk.busy=true;bulk.chooseAllConflicts('skip');
  assert.ok([...bulk.decisions.values()].every(d=>d.action==='add'),'Busy controls must not change submitted choices');

  const guarded=new Controller(async()=>{});
  const single=conflict('single/job.json'),ambiguous=conflict('ambiguous/job.json'),pending=conflict('pending/job.json',true);
  ambiguous.candidates.push({...ambiguous.candidates[0],id:'second-id',hash:'second-hash'});
  guarded.conflicts=[single,ambiguous,pending];
  guarded.chooseAllConflicts('update');
  assert.equal(guarded.decisions.size,1);assert.equal(guarded.decisions.get(single.filename).action,'update');
  guarded.decisions.clear();
  guarded.decisions.set(ambiguous.filename,{filename:ambiguous.filename,action:'update',target_id:'existing-id',expected_hash:'stored-hash',incoming_hash:'incoming'});
  guarded.chooseAllConflicts('update');
  assert.equal(guarded.decisions.size,1,'A manual update target must not be assigned again by a bulk choice');
  many.session={}; many.request=async()=>({status:'failed',phase:'validating',dry_run:false,error:'changed',issues:[{code:'IMPORT_REVIEW_STALE',message:'refresh'}]});
  await many.followJob('stale');
  assert.equal(many.decisions.size,0); assert.equal(many.conflicts.length,0);
  console.log('PASS: preflight; update/add/skip bindings; 67-file bulk choices across pages; ambiguous/shared/manual/pending target guards; comparison direction; stale-choice reset.');
})().catch(e=>{console.error(e);process.exitCode=1;});
