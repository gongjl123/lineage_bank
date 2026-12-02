"use strict";
const frontend = require('./frontend-test-source.cjs');
// Real shipped JS -> HTTP -> isolated Java/SQLite. No browser or production writes.
const assert = require("node:assert/strict"), vm = require("node:vm"), fs = require("node:fs"), path = require("node:path");
const base = new URL(process.argv[2]);
assert.equal(base.hostname,"127.0.0.1"); assert.equal(base.port,"18773");
const urls = [];
class Element {
  constructor(tag="div",text="",value="") {
    this.tagName=tag; this.textContent=text; this.value=value; this.children=[]; this.dataset={}; this.attributes=new Map();
    this.classList={toggle(){},remove(){},add(){}};
  }
  append(...children) { this.children.push(...children); }
  replaceChildren(...children) { this.children=children; }
  setAttribute(key,value) { this.attributes.set(key,value); }
  removeAttribute(key) { this.attributes.delete(key); }
  hasAttribute(key) { return this.attributes.has(key); }
}
async function api(route,method="GET",body) {
  const response=await fetch(new URL("api/"+route,base),{method,
    headers:body === undefined?{}:{"Content-Type":"application/json"},body:body === undefined?undefined:JSON.stringify(body)});
  const envelope=await response.json(); assert.equal(response.ok,true,JSON.stringify(envelope)); assert.equal(envelope.code,"0");
  return envelope.result;
}
async function controller(savedId=null) {
  const nodes=new Map(), node=id=>{if(!nodes.has(id))nodes.set(id,new Element());return nodes.get(id);};
  let imported=0;
  const context={window:{location:new URL("index.html",base)},document:{currentScript:{src:new URL("assets/asset-context.js",base).href},
      documentElement:new Element(),querySelector:selector=>selector.startsWith('#')?node(selector.slice(1)):null,querySelectorAll:()=>[],getElementById:node,createElement:tag=>new Element(tag)},
    Option:class extends Element {constructor(text,value){super("option",text,value);}},
    URL,URLSearchParams,Headers,AbortController,setTimeout,clearTimeout,
    localStorage:{getItem:()=>savedId,setItem(key,value){savedId=value;},removeItem(){savedId=null;}}};
  context.fetch=(url,options)=>{const target=new URL(url,base);urls.push({url:target,method:options.method});return fetch(target,options);};
  frontend.install(context); vm.createContext(context);
  for(const name of ["asset-context.js","response.js","import.js"]) {
    vm.runInContext(frontend.source(name),context);
  }
  const value=new context.window.LineageImportController(async()=>imported++);
  value.limits=await api("import-limits"); value.metadata={enabled:false}; node("import-line").value="ybt";
  return {value,node,imported:()=>imported};
}
async function stage(content,filename="folder/job.json",count=1) {
  const test=await controller(), bytes=Buffer.from(JSON.stringify(content));
  const documents=Array.from({length:count},(_,i)=>({filename:count===1?filename:"part"+i+"/job.json",size:bytes.length,last_modified:0}));
  const upload=await test.value.request("import-sessions?line=ybt","POST",{documents});
  assert.equal(upload.line,"ybt");
  for(let index=0;index<count;index++) {
    const response=await fetch(new URL("api/import-sessions/"+upload.id+"/files/"+index,base),
      {method:"PUT",headers:{"Content-Type":"application/octet-stream"},body:bytes});
    assert.equal(response.ok,true);
  }
  test.value.session=await test.value.request("import-sessions/"+upload.id);
  test.value.files=documents.map(item=>({name:"job.json",webkitRelativePath:"root/"+item.filename,size:item.size,lastModified:0}));
  test.value.hasSelection=true;
  return test;
}
const content=source=>({script_name:"job.sql",derivations:[{target:"S.OUT::C",sources:["<p>"+source],transform_logic:{p:{expression:"C"}}}]});
function noError(test) {assert.notEqual(test.node("import-progress").dataset.state,"error",test.node("import-result").textContent);}
const walk=node=>[node,...node.children.flatMap(walk)];
function chooseAll(test,label) {
  const button=walk(test.node("import-conflicts")).find(node=>node.textContent===label);
  assert.ok(button,"Missing bulk button: "+label);assert.notEqual(button.disabled,true);button.onclick();
}
async function restoreAfterPrivateRestart(test) {
  if(!process.argv[3])return test;
  const checkpoint=process.argv[3],before=test.value.session;
  fs.writeFileSync(path.join(checkpoint,"restart-request.json"),JSON.stringify({id:before.id,total:before.total}));
  const deadline=Date.now()+90000;
  while(!fs.existsSync(path.join(checkpoint,"restart-done.json"))) {
    assert.ok(Date.now()<deadline,"Private restart did not complete");
    await new Promise(resolve=>setTimeout(resolve,250));
  }
  const restored=await controller(before.id);
  await restored.value.init();noError(restored);
  assert.equal(restored.value.session.id,before.id);
  assert.equal(restored.value.session.total,before.total);
  assert.equal(restored.value.session.uploaded,before.total);
  assert.equal(restored.value.files.length,0,"Resume must use the durable staged files");
  await restored.value.start(false);noError(restored);
  assert.equal(restored.value.conflicts.length,test.value.conflicts.length);
  return restored;
}
(async()=>{
  assert.equal((await api("stats")).documents,0);
  const first=await stage(content("S.A::C"));
  await first.value.start(true); noError(first);
  assert.equal(first.imported(),0); assert.equal(first.value.session.status,"validated");
  assert.equal((await api("stats")).documents,0,"Preview must never import a new file");
  await first.value.start(false); noError(first);
  assert.equal(first.imported(),1); assert.equal((await api("stats")).documents,1);
  const repeated=await stage(content("S.A::C"));
  await repeated.value.start(false); noError(repeated);
  assert.equal(repeated.imported(),1); assert.equal(repeated.value.session,null);
  assert.equal(repeated.node("import-result").textContent,"新增 0 份，更新 0 份，失败 0 份。");
  assert.equal((await api("stats")).documents,1);
  const full=await stage(content("S.A::C"),"folder/job.json",209);
  await full.value.start(false); noError(full);
  assert.equal(full.node("import-result").textContent,"新增 0 份，更新 0 份，失败 0 份。");
  const subset=await stage(content("S.A::C"),"folder/job.json",26);
  await subset.value.start(false); noError(subset);
  assert.equal(subset.node("import-result").textContent,"新增 0 份，更新 0 份，失败 0 份。");
  assert.equal(full.node("import-result").textContent,"新增 0 份，更新 0 份，失败 0 份。");
  assert.equal((await api("stats")).documents,1);
  const changed=await stage(content("S.B::C"));
  await changed.value.start(false); noError(changed);
  assert.equal(changed.imported(),0); assert.equal(changed.value.conflicts.length,1);
  assert.equal((await api("stats")).documents,1,"Unresolved conflict must not write");
  chooseAll(changed,"全部跳过本次同名文件");
  await changed.value.start(false); noError(changed);
  assert.equal(changed.imported(),1); assert.equal((await api("stats")).documents,1);
  let update=await stage(content("S.B::C"));
  await update.value.start(false);noError(update);assert.equal(update.value.conflicts.length,1);
  update=await restoreAfterPrivateRestart(update);
  const existing=update.value.conflicts[0].candidates[0];
  chooseAll(update,"批量更新唯一匹配项");
  assert.equal(update.value.decisions.get("folder/job.json").target_id,existing.id);
  assert.equal(update.value.decisions.get("folder/job.json").expected_hash,existing.hash);
  await update.value.start(false);noError(update);
  assert.equal(update.node("import-result").textContent,"新增 0 份，更新 1 份，失败 0 份。");
  assert.equal((await api("stats")).documents,1);
  const add=await stage(content("S.C::C"));
  await add.value.start(false);noError(add);assert.equal(add.value.conflicts.length,1);
  chooseAll(add,"全部新增独立来源");
  await add.value.start(false);noError(add);
  assert.equal(add.node("import-result").textContent,"新增 1 份，更新 0 份，失败 0 份。");
  assert.equal((await api("stats")).documents,2);
  const submissions=urls.filter(item=>item.url.pathname.endsWith("/submit"));
  assert.ok(submissions.every(item=>["true","false"].includes(item.url.searchParams.get("dry_run"))));
  console.log(JSON.stringify({status:"passed",preview_read_only:true,unchanged_reimport:true,conflict_wait:true,
    explicit_skip:true,bulk_update:true,bulk_add:true,pending_conflict_restart:!!process.argv[3],legacy_line_preserved:true,batch_209_unchanged:true,separate_batch_26:true,submit_modes:submissions.map(item=>item.url.searchParams.get("dry_run")),
    final_documents:2,production_writes:false}));
})().catch(error=>{console.error(error);process.exitCode=1;});
