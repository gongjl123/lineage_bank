"use strict";
const frontend = require("./frontend-test-source.cjs");
// Exercise the shipped controller, including the real API's 200-row limit.
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const source = frontend.source("documents.js");

function element() {
  const attributes = new Map(), classes = new Set();
  return {dataset: {}, children: [], value: "", textContent: "", hidden: false, disabled: false,
    classList: {toggle(name, on) { on ? classes.add(name) : classes.delete(name); }, contains(name) { return classes.has(name); }},
    append(...children) { this.children.push(...children); }, replaceChildren(...children) { this.children = children; },
    setAttribute(name, value) { attributes.set(name, value); }, removeAttribute(name) { attributes.delete(name); },
    hasAttribute(name) { return attributes.has(name); }, querySelectorAll() { return []; }, showModal() {}, focus() {}};
}
function harness(handler) {
  const nodes = new Map(), storage = new Map(), calls = [];
  let changed = 0;
  const node = id => { if (!nodes.has(id)) nodes.set(id, element()); return nodes.get(id); };
  node("files-line").value = "east";
  node("files-search").value = "job";
  node("files-target").value = "standard";
  const context = {Option: function(text, value) { return {text, value}; }, window: {}, document: {getElementById: node, querySelector: selector => node(selector.slice(1)), createElement: element},
    localStorage: {getItem: key => storage.get(key) || null, setItem: (key, value) => storage.set(key, value), removeItem: key => storage.delete(key)},
    el(tag, text, className) { const result = element(); result.tag = tag; result.textContent = text; result.className = className; return result; },
    setTimeout(callback) { queueMicrotask(callback); }, clearTimeout() {},
    api: async (url, params = {}, body) => {
      calls.push({url, params: {...params}, body});
      assert.ok(calls.length <= 60, "Unexpected repeated polling/pagination");
      return handler(url, params, body, calls.length);
    }};
  frontend.install(context); vm.createContext(context);
  vm.runInContext(frontend.source("response.js"), context);
  vm.runInContext(source, context);
  const manager = new context.window.LineageDocumentManager(async () => { changed++; }, () => false, { root: context.document, api: context.api, el: context.el });
  manager.init();
  return {manager, node, calls, storage, changed: () => changed};
}
function item(index) {
  return {dataset_id: "east:job-" + String(index).padStart(4, "0"), hash: "hash-" + index,
    filename: "job-" + index + ".json", script_name: "job.sql", line: "east"};
}
function page(total, offset, limit, docVersion = 3, epoch = "database-one") {
  return {total, all_total: total, offset,
    revision: {epoch, revision: 7, documentRevision: docVersion, catalogVersion: 1, publicationId: "publication"},
    items: Array.from({length: Math.max(0, Math.min(limit, total - offset))}, (_, i) => item(offset + i))};
}
function completed() {
  return {operation: "reassign", status: "succeeded", phase: "complete",
    result: {changed: 1, unchanged: 0, target_line: "standard"}};
}
function loaded(url) {
  if (url === "document-files") return page(1, 0, 30);
  if (url === "lines") return {items: []};
  if (url === "catalogs/metadata") return {enabled:false, applications:{}};
  throw new Error("Unexpected request: " + url);
}
let checks = 0;
async function check(name, action) { await action(); checks++; console.log("PASS: " + name); }

(async () => {
  for (const total of [0, 1, 199, 200, 201, 5000]) {
    await check("select all " + total + " documents within 200-row API limit", async () => {
      const flow = harness((url, params, body) => {
        assert.equal(url, "document-files"); assert.equal(body, undefined);
        if (params.limit > 200) throw Object.assign(new Error("Value must be between 1 and 200"), {status: 422});
        assert.equal(params.line, "east"); assert.equal(params.q, "job");
        return page(total, params.offset, params.limit);
      });
      flow.manager.offset = 30; flow.manager.total = total;
      await flow.manager.selectAll();
      assert.equal(flow.manager.selected.size, total);
      assert.equal(flow.calls.length, Math.max(1, Math.ceil(total / 200)));
      assert.deepEqual(flow.calls.map(call => call.params.offset), Array.from({length: flow.calls.length}, (_, i) => i * 200));
      assert.equal(flow.manager.offset, 30); assert.equal(flow.manager.busy, false);
    });
  }
  await check("catalog-only changes keep the same document selection version", async () => {
    const flow = harness((url, params, body, count) => {
      const result = page(201, params.offset, params.limit);
      result.revision.revision += count; result.revision.catalogVersion += count;
      return result;
    });
    await flow.manager.selectAll(); assert.equal(flow.manager.selected.size, 201);
  });
  await check("application filter persists through search and every selected page", async () => {
    const flow = harness((url, params) => {
      assert.equal(url, "document-files");
      assert.equal(params.application, "APP"); assert.equal(params.line, undefined);
      assert.equal(params.q, "job");
      const result = page(201, params.offset, params.limit);
      result.items.forEach((row, index) => { row.application = "APP"; row.schema = index % 2 ? "S" : "Q"; });
      return result;
    });
    flow.manager.metadata = {enabled:true}; flow.node("files-line").value = "APP";
    flow.manager.total = 201;
    await flow.manager.selectAll();
    assert.equal(flow.manager.selected.size, 201); assert.equal(flow.calls.length, 2);
    assert.deepEqual(flow.calls.map(call => call.params.offset), [0, 200]);
  });
  for (const scenario of ["too-many", "version", "epoch", "total", "duplicate", "empty-page", "bad-page", "network"]) {
    await check("selection remains intact on " + scenario, async () => {
      const flow = harness((url, params, body, count) => {
        const result = page(scenario === "too-many" ? 5001 : 201, params.offset, params.limit);
        if (count > 1) {
          if (scenario === "version") result.revision.documentRevision++;
          if (scenario === "epoch") result.revision.epoch = "database-two";
          if (scenario === "total") result.total++;
          if (scenario === "duplicate") result.items[0] = item(0);
          if (scenario === "empty-page") result.items = [];
          if (scenario === "bad-page") result.items = null;
          if (scenario === "network") throw new Error("connection interrupted");
        }
        return result;
      });
      const previous = new Map([[item(999).dataset_id, item(999)]]);
      flow.manager.selected = previous;
      flow.manager.preview = {can_apply: true, items: []};
      await assert.rejects(flow.manager.selectAll());
      assert.equal(flow.manager.selected, previous);
      assert.equal(flow.manager.preview, null);
      assert.equal(flow.manager.busy, false);
      assert.ok(flow.calls.length <= 2);
    });
  }
  for (const counts of [{conflicts: 0, stale: 1, missing: 0}, {conflicts: 0, stale: 0, missing: 1}, {conflicts: 1, stale: 1, missing: 1}]) {
    await check("preview explains all blocked selections " + JSON.stringify(counts), async () => {
      const flow = harness(url => {
        assert.equal(url, "document-files/reassign/preview");
        return {...counts, can_apply: false, total: 4, changed: 1, unchanged: 0, target_line: "standard", items: []};
      });
      flow.manager.selected.set(item(0).dataset_id, item(0));
      await flow.manager.check();
      const message = flow.node("files-message").textContent;
      assert.match(message, /尚未更正/);
      assert.match(message, new RegExp("内容已变化 " + counts.stale + " 份"));
      assert.match(message, new RegExp("文件不存在 " + counts.missing + " 份"));
      assert.equal(flow.node("files-message").classList.contains("error"), true);
      assert.equal(flow.node("files-confirm").disabled, true);
      await flow.manager.confirm(); assert.equal(flow.calls.length, 1);
      assert.match(flow.node("files-preview-summary").textContent, /内容已变化/);
    });
  }
  await check("successful preview, one submission, progress and refresh", async () => {
    const jobs = [{operation: "reassign", status: "running", phase: "building"}, completed()];
    const flow = harness((url, params, body) => {
      if (url === "document-files/reassign/preview") return {total: 1, changed: 1, unchanged: 0, conflicts: 0, stale: 0, missing: 0,
        can_apply: true, preview_token: "reviewed", target_line: "standard", items: []};
      if (url === "document-files/reassign") { assert.equal(body.preview_token, "reviewed"); assert.equal(body.documents[0].hash, "hash-0"); return {id: "accepted-job"}; }
      if (url === "import-jobs/accepted-job") return jobs.shift();
      return loaded(url);
    });
    flow.manager.selected.set(item(0).dataset_id, item(0));
    await flow.manager.check(); await flow.manager.confirm();
    assert.equal(flow.manager.job, null); assert.equal(flow.storage.size, 0);
    assert.equal(flow.manager.selected.size, 0); assert.equal(flow.manager.busy, false);
    assert.equal(flow.changed(), 1); assert.match(flow.node("files-message").textContent, /已将 1 份文件更正/);
    assert.equal(flow.calls.filter(call => call.url === "document-files/reassign").length, 1);
  });
  for (const first of [null, {operation: "reassign", status: "unknown", phase: "building"},
    {operation: "reassign", status: "succeeded", phase: "complete"}, new Error("response timeout"),
    Object.assign(new Error("temporarily unavailable"), {status: 503})]) {
    await check("invalid/interrupted polling retains the job and resumes without another write", async () => {
      let recovered = false;
      const flow = harness(url => {
        if (url === "import-jobs/same-job") {
          if (recovered) return completed();
          if (first instanceof Error) throw first;
          return first;
        }
        return loaded(url);
      });
      flow.manager.remember("same-job");
      await assert.rejects(flow.manager.follow("same-job"));
      assert.equal(flow.calls.length, 1); assert.equal(flow.manager.busy, false);
      assert.equal(flow.manager.job, "same-job"); assert.equal(flow.storage.get(flow.manager.storageKey), "same-job");
      recovered = true; await flow.manager.open();
      assert.equal(flow.manager.job, null); assert.equal(flow.changed(), 1);
      assert.ok(flow.calls.every(call => call.body === undefined));
    });
  }
  await check("HTTP 404 clears an expired task regardless of error language", async () => {
    const flow = harness(() => { throw Object.assign(new Error("job expired"), {status: 404}); });
    flow.manager.remember("expired-job"); await assert.rejects(flow.manager.follow("expired-job"));
    assert.equal(flow.manager.job, null); assert.equal(flow.storage.size, 0); assert.equal(flow.manager.busy, false);
  });
  await check("HTTP 200 NOT_FOUND business errors clear an expired task", async () => {
    const flow = harness(() => { throw Object.assign(new Error("job expired"), {status: 200, code: "LINEAGE_NOT_FOUND"}); });
    flow.manager.remember("expired-job"); await assert.rejects(flow.manager.follow("expired-job"));
    assert.equal(flow.manager.job, null); assert.equal(flow.storage.size, 0); assert.equal(flow.manager.busy, false);
  });
  await check("failed tasks are terminal and do not refresh as successful writes", async () => {
    const flow = harness(() => ({operation: "reassign", status: "failed", phase: "failed", error: "selection changed"}));
    flow.manager.remember("failed-job"); await flow.manager.follow("failed-job");
    assert.equal(flow.calls.length, 1); assert.equal(flow.manager.job, null); assert.equal(flow.changed(), 0);
    assert.match(flow.node("files-message").textContent, /selection changed/); assert.equal(flow.manager.busy, false);
  });
  console.log("PASS: " + checks + " document manager scenarios; no external services used");
})().catch(error => { console.error(error); process.exitCode = 1; });
