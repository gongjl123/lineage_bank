"use strict";
const frontend = require("./frontend-test-source.cjs");
// Exercise the real URL helper, response decoder and import controller together.
const assert = require("node:assert/strict"), fs = require("node:fs"), vm = require("node:vm"), path = require("node:path");
class Element {
  constructor(tag = "div", text = "", value = "") {
    this.tagName = tag; this.textContent = text; this.value = value; this.children = []; this.dataset = {};
    this.attributes = new Map(); this.classes = new Set();
    this.classList = {
      toggle:(name,force)=>{ const enabled=force ?? !this.classes.has(name); enabled ? this.classes.add(name) : this.classes.delete(name); },
      remove:(...names)=>names.forEach(name=>this.classes.delete(name)),
      add:(...names)=>names.forEach(name=>this.classes.add(name)),
    };
  }
  append(...children) { this.children.push(...children); }
  replaceChildren(...children) { this.children = children; }
  setAttribute(key,value) { this.attributes.set(key,value); }
  removeAttribute(key) { this.attributes.delete(key); }
  hasAttribute(key) { return this.attributes.has(key); }
}
function harness({conflict = false, invalidSubmission = false, wrongMode = false, queued = false, emptyFile = false} = {}) {
  const nodes = new Map(), calls = [];
  const steps = Array.from({length:5},()=>new Element("li")), progress = [], polls = new Map();
  const node = id => { if (!nodes.has(id)) nodes.set(id,new Element()); return nodes.get(id); };
  const session = {id:"retained-upload",status:"uploading",application:"FSIS",catalog_version:5,
    uploaded:1,total:1,uploaded_bytes:10,total_bytes:10,
    files:[{index:0,filename:"job.json",size:10,last_modified:0,uploaded:true}]};
  if (emptyFile) {
    session.total=session.uploaded=2;
    session.files.push({index:1,filename:"empty.json",size:0,last_modified:1794045510798,uploaded:true});
  }
  let submitted = 0, imported = 0, choices = [];
  const context = {window:{location:new URL("http://localhost/lineage/index.html")},
    document:{currentScript:{src:"http://localhost/lineage/assets/asset-context.js"},documentElement:new Element(),
      getElementById:node,createElement:tag=>new Element(tag),querySelector:selector => selector.startsWith("#") ? node(selector.slice(1)) : null,
      querySelectorAll:selector=>selector === "#import-steps li" ? steps : []},
    Option:class extends Element { constructor(text,value) { super("option",text,value); } },
    URL,URLSearchParams,Headers,AbortController,setTimeout,clearTimeout,localStorage:{setItem(){},removeItem(){}}};
  context.fetch = async (url,options) => {
    const request = new URL(url,"http://localhost");
    calls.push({url:request,method:options.method,body:options.body && JSON.parse(options.body)});
    let result;
    if (request.pathname.endsWith("/import-sessions/retained-upload")) result = session;
    else if (request.pathname.endsWith("/submit")) {
      submitted++;
      choices = JSON.parse(options.body).decisions;
      result = invalidSubmission ? null : {id:request.searchParams.get("dryRun") === "true" ? "preview" : "commit"};
    } else if (request.pathname.includes("/import-jobs/")) {
      const dry = request.pathname.endsWith("/preview") && !wrongMode;
      result = {id:dry?"preview":"commit",total:session.total,status:"succeeded",phase:"complete",dry_run:dry,
        result:{added:0,updated:0,unchanged:1,graph_rebuilt:false,stats:{documents:1349,tables:3104},
          issues:dry && conflict && !choices.length ? [{code:"IMPORT_NAME_CONFLICT",data:{files:[{
            filename:"job.json",incoming_hash:"incoming",derivations:1,candidates:[{id:"existing",hash:"stored",filename:"old/job.json",derivations:2}]
          }]}}] : []}};
      const count = polls.get(request.pathname) || 0;
      polls.set(request.pathname,count+1);
      if (queued && count === 0) { result.status="running"; result.phase="queued"; }
    } else throw Error("Unexpected request: " + request);
    return {ok:true,status:200,headers:{get:()=>null},json:async()=>result === session
      ? {code:"0",msg:"success",result:JSON.parse(JSON.stringify(session))} : {code:"0",msg:"success",result}};
  };
  frontend.install(context); vm.createContext(context);
  for (const file of ["asset-context.js","response.js","import.js"]) vm.runInContext(frontend.source(file),context);
  const controller = new context.window.LineageImportController(async()=>imported++);
  const updateProgress = controller.progress.bind(controller);
  controller.progress = (...args) => {
    updateProgress(...args);
    progress.push({phase:args[0],uploadDone:steps[0].classes.has("done"),uploadActive:steps[0].classes.has("active")});
  };
  controller.limits = {max_files:5000,max_file_bytes:67108864,max_batch_bytes:536870912};
  controller.files = [{name:"job.json",size:10,lastModified:0}]; controller.hasSelection = true;
  if (emptyFile) {
    let modified=1794045656766;
    controller.files.push({name:"empty.json",size:0,get lastModified(){return modified++;}});
  }
  controller.session = JSON.parse(JSON.stringify(session)); controller.metadata = {enabled:true,version:5};
  node("import-line").value = "FSIS";
  return {controller,context,calls,node,progress,steps,imported:()=>imported,submitted:()=>submitted};
}
(async()=>{
  const confirm = harness();
  await confirm.controller.start(false);
  assert.deepEqual(confirm.calls.filter(c=>c.url.pathname.endsWith("/submit")).map(c=>c.url.searchParams.get("dryRun")),["true","false"],
    "Confirmation must preview first and submit only after a successful preview");
  assert.equal(confirm.imported(),1); assert.equal(confirm.controller.session,null);
  assert.doesNotMatch(confirm.node("import-result").textContent,/Cannot read|处理暂停/);
  assert.ok(confirm.calls.every(c=>c.url.pathname.startsWith("/lineage-service/")),"API paths must come from the shared API module");
  const helper = confirm.context.window.LineageAsset;
  assert.equal(helper.apiPath("import-sessions?line=ybt"),"/lineage-service/import-sessions?line=ybt");
  assert.equal(helper.apiPath("evidence?q=a%26b&offset=20#ignored"),"/lineage-service/evidence?q=a%26b&offset=20");

  const preview = harness();
  await preview.controller.start(true);
  assert.equal(preview.imported(),0); assert.equal(preview.controller.session.status,"validated");
  assert.deepEqual(preview.calls.filter(c=>c.url.pathname.endsWith("/submit")).map(c=>c.url.searchParams.get("dryRun")),["true"]);
  await preview.controller.start(false);
  assert.equal(preview.imported(),1);
  assert.equal(preview.calls.some(c=>c.method === "PUT"),false,"Already staged files must not upload again");

  const conflicting = harness({conflict:true});
  await conflicting.controller.start(false);
  assert.equal(conflicting.imported(),0); assert.equal(conflicting.controller.conflicts.length,1);
  assert.equal(conflicting.submitted(),1);
  conflicting.controller.decisions.set("job.json",{filename:"job.json",incoming_hash:"incoming",action:"skip"});
  await conflicting.controller.start(false);
  assert.equal(conflicting.imported(),1);
  const submissions = conflicting.calls.filter(c=>c.url.pathname.endsWith("/submit"));
  assert.deepEqual(submissions.slice(1).map(c=>c.url.searchParams.get("dryRun")),["true","false"]);
  assert.deepEqual(submissions[1].body.decisions,submissions[2].body.decisions);

  for (const action of ["add","update","skip"]) {
    const review = harness({conflict:true,emptyFile:true});
    await review.controller.start(false);
    const decision = {filename:"job.json",incoming_hash:"incoming",action};
    if (action === "update") Object.assign(decision,{target_id:"existing",expected_hash:"stored"});
    review.controller.decisions.set("job.json",decision);
    review.progress.length=0;
    await review.controller.start(false);
    assert.equal(review.imported(),1);
    assert.equal(review.calls.some(call=>call.method === "DELETE" ||
      call.method === "POST" && call.url.pathname.endsWith("/import-sessions")),false,
      "An empty file's changing timestamp must not replace the retained upload session");
    assert.equal(review.calls.some(call=>call.method === "PUT"),false);
    assert.equal(review.progress[0].phase,"validating");
    assert.ok(review.progress.every(step=>step.uploadDone && !step.uploadActive),
      "Uploaded files must stay complete while confirming " + action);
    assert.ok(review.progress.every(step=>!["preparing","uploading"].includes(step.phase)));
    const submitted=review.calls.filter(call=>call.url.pathname.endsWith("/submit")).slice(1);
    assert.deepEqual(submitted.map(call=>call.body.decisions),[[decision],[decision]]);
  }
  const waiting = harness({queued:true});
  await waiting.controller.start(false);
  assert.equal(waiting.imported(),1);
  assert.ok(waiting.progress.some(step=>step.phase === "queued"));
  assert.ok(waiting.progress.every(step=>step.uploadDone && !step.uploadActive),
    "Queued preview and import jobs must retain the completed upload step");

  const changed = harness();
  changed.controller.files[0].lastModified=1;
  const sessionCalls=[];
  changed.controller.request=async(route,method,body)=>{
    sessionCalls.push({route,method,body});
    if (route === "catalogs/metadata") return {enabled:true,version:6,applications:{FSIS:["S"]}};
    if (route === "catalogs/applications") return ["FSIS"];
    if (method === "DELETE") return {status:"cancelled"};
    if (method === "POST") return {id:"replacement-upload",files:[]};
    return {id:"retained-upload",status:"validated",application:"FSIS",catalog_version:5,
      files:[{filename:"job.json",size:10,last_modified:0,uploaded:true}]};
  };
  await changed.controller.ensureSession();
  assert.equal(changed.controller.session.id,"replacement-upload",
    "A changed non-empty file must still create a fresh upload session");
  assert.equal(sessionCalls.find(call=>call.method === "POST").body.catalog_version,6,
    "A replacement batch must also read the latest published catalog before creating its session");

  const invalid = harness({invalidSubmission:true});
  await invalid.controller.start(false);
  assert.match(invalid.node("import-result").textContent,/有效任务编号/);
  assert.equal(invalid.imported(),0); assert.ok(invalid.controller.session);
  const mismatch = harness({wrongMode:true});
  await mismatch.controller.start(false);
  assert.equal(mismatch.submitted(),1); assert.equal(mismatch.imported(),0);
  assert.match(mismatch.node("import-result").textContent,/任务类型/);
  assert.ok(mismatch.controller.session,"An unexpected task must not clear the retained upload");
  console.log("PASS: real prefixed URLs preserve dryRun and filters; preview is read-only; confirm submits once; conflict decisions and staged files survive; invalid/wrong-mode jobs stop safely");
})().catch(error=>{console.error(error);process.exitCode=1;});
