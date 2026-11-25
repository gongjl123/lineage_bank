"use strict";
const frontend = require("./frontend-test-source.cjs");
// Exercise the shipped page controllers with a minimal DOM and a stateful API.
const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");
const path = require("node:path");
const nodes = new Map(), calls = [];
function element(tag = "div") {
  let id = "", value = "";
  return {tag, hidden:false, disabled:false, textContent:"", children:[],
    get id() { return id; }, set id(v) { id = v; nodes.set(v, this); },
    get value() { return value; }, set value(v) { value = tag === "select" && !this.children.some(o => o.value === v) ? "" : v; },
    get firstChild() { return this.children[0]; },
    get selectedOptions() { return this.children.filter(o => o.value === value); },
    append(...items) { for (let item of items) { if (typeof item === "string") item = {textContent:item}; item.parentElement = this; this.children.push(item); } },
    replaceChildren(...items) { this.children = []; this.append(...items); value = items[0]?.value || ""; },
    setAttribute() {}, before() {}, classList:{toggle() {}, remove() {}, add() {}}};
}
function option(text, value) { return {textContent:text, value}; }
const html = frontend.templates();
for (const match of html.matchAll(/<([a-z][\w-]*)\b[^>]*\bid="([^"]+)"[^>]*>/gi)) {
  const node = element(match[1]); node.id = match[2];
  node.disabled = /\bdisabled\b/.test(match[0]); node.hidden = /\bhidden\b/.test(match[0]);
}
const select = nodes.get("import-line");
assert.ok(select, "Import application select must exist before statistics or directory requests finish");
assert.equal(select.disabled, true, "Import context must stay disabled until its directory has loaded");
const zone = element();
const context = {window:{}, document:{getElementById:id => nodes.get(id), createElement:element, querySelector:selector => selector.startsWith("#") ? nodes.get(selector.slice(1)) : zone},
  Option:option, setTimeout, clearTimeout, localStorage:{getItem() { return null; }, setItem() {}, removeItem() {}}, console};
frontend.install(context); vm.createContext(context);
vm.runInContext(frontend.source("import.js"), context);
vm.runInContext(frontend.source("documents.js"), context);

(async () => {
  const controller = new context.window.LineageImportController(async () => {});
  let version = 2, session = null, applications = ["APP", "OTHER"], tableCount = 3, columnCount = 5;
  const metadata = () => ({enabled:true, version, applications:{OLD:["S"]}, table_count:tableCount, column_count:columnCount});
  controller.request = async (url, method = "GET", body) => {
    calls.push({url, method, body});
    if (url === "import-limits") return {max_files:5000,max_batch_bytes:536870912,max_file_bytes:67108864};
    if (url === "catalogs/metadata") return metadata();
    if (url === "catalogs/applications") return applications;
    if (url === "import-sessions" && method === "POST") return session = {id:"session-" + calls.length, ...body, files:body.documents, status:"uploading"};
    if (url.startsWith("import-sessions/") && method === "DELETE") { session = null; return {}; }
    if (url.startsWith("import-sessions/")) return session;
    throw Error("Unexpected API: " + url);
  };
  await controller.init();
  assert.equal(controller.initError, "");
  assert.equal(nodes.get("import-application-label").textContent, "导入所属应用");
  assert.deepEqual(select.children.map(o => o.value), ["", "APP", "OTHER"]);
  assert.equal(select.disabled, false);
  assert.equal(calls.some(call => call.url === "lines"), false, "DQC import choices must not come from graph scopes");
  assert.equal(calls.some(call => call.url === "catalogs/applications" && call.method === "GET"), true);
  assert.equal(calls.some(call => call.method === "POST"), false, "Opening import must not publish metadata to load applications");
  assert.equal(nodes.has("import-schema"), false, "Import UI must not ask for a schema");
  assert.equal(nodes.has("import-schema-note"), false);
  const errors = [];
  const showError = controller.showError.bind(controller);
  controller.showError = error => { errors.push(error.message); };
  const beforeMissingApplication = calls.length;
  await controller.start(true);
  await controller.start(false);
  assert.deepEqual(errors, ["请先选择导入所属应用。", "请先选择导入所属应用。"]);
  assert.equal(calls.length, beforeMissingApplication, "Missing application must be blocked before creating an upload session");
  controller.showError = showError;
  select.value = "APP";
  controller.files = [{name:"one.json", size:10, lastModified:0}];
  version = 3;
  assert.equal(controller.metadata.version, 2, "The open page still holds the previous catalog version");
  const beforeNewBatch = calls.length;
  await controller.ensureSession();
  assert.deepEqual(calls.slice(beforeNewBatch).map(call => call.url),
    ["catalogs/metadata", "catalogs/applications", "import-sessions"],
    "A new batch must read the published catalog without previewing or publishing metadata");
  let creations = calls.filter(c => c.method === "POST");
  assert.equal(creations.length, 1); assert.equal(creations[0].url, "import-sessions");
  assert.equal(creations[0].body.application, "APP"); assert.equal(creations[0].body.schema, undefined);
  assert.equal(creations[0].body.catalog_version, 3); assert.equal(creations[0].body.line, undefined);
  version = 4;
  const beforeReuse = calls.length;
  await controller.ensureSession(); assert.equal(calls.filter(c => c.method === "POST").length, 1);
  assert.equal(controller.session.catalog_version, 3, "An existing batch keeps its pinned catalog version");
  assert.equal(calls.slice(beforeReuse).some(call => call.url.startsWith("catalogs/")), false,
    "Resuming the same batch must not reload or replace its catalog");
  const cancel = element(); cancel.id = "import-cancel";
  controller.setBusy(false); assert.equal(select.disabled, true);
  version = 4; await controller.loadMetadata(); await controller.ensureSession();
  assert.equal(calls.filter(c => c.method === "DELETE").length, 1);
  assert.equal(calls.filter(c => c.method === "POST").at(-1).body.catalog_version, 4);
  const target = element("select"); target.id = "files-target"; target.replaceChildren(option("OTHER", "OTHER"));
  context.api = async url => url === "document-files" ? {items:[],total:0,all_total:0}
    : url === "lines" ? {items:[]} : {enabled:true,version:4,applications:{APP:["S","Q"],OTHER:["S","R"]}};
  const manager = new context.window.LineageDocumentManager(async () => {}, () => false, { root: context.document, api: context.api, el: context.el });
  manager.render = () => {};
  await manager.load();
  assert.deepEqual(target.children.map(o => o.value), ["", "APP", "OTHER"]);
  const applicationFilter = nodes.get("files-line");
  assert.equal(applicationFilter.children[0].textContent, "全部应用");
  assert.deepEqual(applicationFilter.children.map(o => o.value), ["", "APP", "OTHER"]);
  applicationFilter.value = "APP";
  assert.equal(manager.params().application, "APP"); assert.equal(manager.params().line, undefined);
  assert.equal(nodes.get("files-target-label").textContent, "更正应用");
  target.value = "OTHER";
  manager.metadata = {enabled:true, version:4}; manager.selected.set("document", {dataset_id:"document", hash:"hash"});
  const payload = manager.payload(); assert.equal(payload.application, "OTHER"); assert.equal(payload.schema, undefined);
  assert.equal(payload.catalog_version, 4); assert.equal(payload.target_line, undefined);
  assert.equal(typeof controller.refreshMetadata, "undefined");
  assert.equal(calls.some(call => call.url.startsWith("catalogs/metadata/")), false);
  controller.session = null;
  select.value = "APP";
  applications = ["APP", "NEW"];
  await controller.loadMetadata();
  assert.deepEqual(select.children.map(option => option.value), ["", "APP", "NEW"]);
  assert.equal(select.value, "APP");
  applications = ["OTHER"];
  await controller.loadMetadata();
  assert.deepEqual(select.children.map(o => o.value), ["", "OTHER"]);
  assert.equal(select.value, "", "An application removed from DQC must not remain selected");
  applications = [];
  await controller.loadMetadata();
  assert.equal(select.children[0].textContent, "暂无可用应用");
  assert.equal(nodes.get("import-application-help").hidden, false);
  assert.match(nodes.get("import-application-help").textContent, /暂无可用应用.*元数据采集/);
  controller.showError = error => { errors.push(error.message); };
  const beforeEmptyApplications = calls.length;
  await controller.start(true);
  await controller.start(false);
  assert.match(errors.at(-1), /暂无可用应用/);
  assert.match(errors.at(-2), /暂无可用应用/);
  assert.equal(calls.length, beforeEmptyApplications, "An empty application list must not create or submit an upload session");
  await assert.rejects(controller.ensureSession(), /暂无可用应用/);
  const legacy = new context.window.LineageImportController(async () => {});
  legacy.request = async url => url === "catalogs/metadata" ? {enabled:false, applications:{}}
    : {items:[{id:"east",name:"EAST"},{id:"ybt",name:"YBT"},{id:"scope_hash",name:"APP / S"}]};
  await legacy.loadMetadata();
  assert.equal(nodes.get("import-application-label").textContent, "导入所属条线");
  assert.deepEqual(select.children.map(o => o.value), ["", "east", "ybt"]);
  assert.equal(select.onchange, null);
  assert.equal(nodes.has("import-refresh-metadata"), false);
  console.log("PASS: live application choices, scoped reassignment, immutable upload context and legacy fallback");
})().catch(error => { console.error(error); process.exitCode = 1; });
