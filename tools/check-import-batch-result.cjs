"use strict";
const frontend = require("./frontend-test-source.cjs");
// Execute the actual completion renderer; unchanged counts remain backend-only.
const assert = require("node:assert/strict"), fs = require("node:fs"), vm = require("node:vm");
async function completed({total,added=0,updated=0,dry=false}) {
  const nodes = new Map(), node = id => {
    if (!nodes.has(id)) nodes.set(id,{textContent:"",dataset:{},classList:{toggle(){},remove(){}},
      hasAttribute:()=>false,removeAttribute(){}});
    return nodes.get(id);
  };
  const context = {window:{},document:{getElementById:node, querySelector: selector => node(selector.slice(1)),querySelectorAll:()=>[]},
    localStorage:{removeItem(){}},setTimeout:fn=>fn()};
  frontend.install(context); vm.createContext(context);
  vm.runInContext(frontend.source("import.js"),context);
  let imported=0;
  const controller=new context.window.LineageImportController(async()=>imported++);
  controller.session={id:"test-batch",total,status:"processing"};
  controller.request=async()=>({id:"test-job",total,status:"succeeded",phase:"complete",dry_run:dry,
    result:{added,updated,unchanged:total-added-updated,graph_rebuilt:added+updated>0,
      stats:{documents:1349,tables:3104},issues_returned:100,issues:[]}});
  await controller.followJob("test-job",dry);
  return {text:node("import-result").textContent,imported,session:controller.session};
}
(async()=>{
  for(const total of [209,26]) {
    const result=await completed({total});
    assert.equal(result.text,"新增 0 份，更新 0 份，失败 0 份。");
    assert.equal(result.imported,1);assert.equal(result.session,null);
    assert.doesNotMatch(result.text,/未变化|跳过|当前共|整批|209|26/);
  }
  const mixed=await completed({total:209,added:20,updated:9});
  assert.equal(mixed.text,"新增 20 份，更新 9 份，失败 0 份。");
  const preview=await completed({total:209,dry:true});
  assert.match(preview.text,/校验通过，尚未写入数据/);
  assert.match(preview.text,/预计：新增 0 份，更新 0 份，失败 0 份/);
  assert.doesNotMatch(preview.text,/未变化或跳过/);
  assert.equal(preview.imported,0);assert.equal(preview.session.status,"validated");
  console.log("PASS: 209/26 unchanged batches show only added/updated/failed; changed counts retained; preview remains read-only and clearly labelled");
})().catch(error=>{console.error(error);process.exitCode=1;});
