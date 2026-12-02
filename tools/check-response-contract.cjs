"use strict";
const frontend = require("./frontend-test-source.cjs");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");
const path = require("node:path");
const context = {window: {}, document: {}, Headers, AbortController, setTimeout, clearTimeout, Date, URL, URLSearchParams};
frontend.install(context); vm.createContext(context);
for (const name of ["response.js", "consistency.js", "import.js"]) {
  vm.runInContext(frontend.source(name), context);
}
const envelope = (result, code = "0", msg = "success") => ({code, msg, result});
const reply = (body, status = 200, revision = 4) => ({ok: status >= 200 && status < 300, status,
  json: async () => body, headers: new Headers({"X-Lineage-Epoch": "test", "X-Lineage-Revision": String(revision)})});
(async () => {
  const client = context.window.LineageConsistency;
  const importer = new context.window.LineageImportController(() => {});
  let calls = 0;
  context.fetch = async () => { calls++; return reply(envelope({documents: 3})); };
  assert.equal((await client.request("/lineage-service/stats")).documents, 3);
  context.fetch = async () => reply(envelope({id: "job", result: {revision: {epoch: "test", revision: 5}}}));
  assert.equal((await importer.request("import-jobs/job")).id, "job");
  context.fetch = async (url, options) => {
    assert.equal(options.headers.get("X-Lineage-Min-Revision"), "5");
    return reply(envelope({documents: 4}), 200, 5);
  };
  assert.equal((await client.request("/lineage-service/stats")).documents, 4);
  let retried = 0;
  context.fetch = async () => ++retried === 1
    ? reply(envelope({loaded_revision: 4}, "SNAPSHOT_REFRESHING", "同步中"), 409)
    : reply(envelope({documents: 4}), 200, 5);
  assert.equal((await client.request("/lineage-service/stats")).documents, 4);
  assert.equal(retried, 2);
  for (const response of [{code: "555", msg: "登录已失效"}, envelope({issues: [{message: "invalid"}]}, "422", "校验失败")]) {
    calls = 0;
    context.fetch = async () => { calls++; return reply(response, 200, 5); };
    await assert.rejects(client.request("/lineage-service/stats"), e => e.message === response.msg && e.code === response.code);
    await assert.rejects(importer.request("import-sessions", "POST", {}), e => e.message === response.msg && e.status === 200);
    assert.equal(calls, 2, "business failures must not be retried or submitted twice");
  }
  context.fetch = async () => reply(envelope({issues: [{message: "bad document"}]}, "LINEAGE_VALIDATION_FAILED", "校验失败"), 422, 5);
  await assert.rejects(importer.request("import-sessions/x/submit", "POST"), e => e.data.issues[0].message === "bad document");
  // HTTP 200 alone must not mark a failed upload as complete.
  let xhrReply = envelope({uploaded: true});
  context.fetch = async () => reply(xhrReply, 200, 5);
  importer.session = {id: "batch"};
  await importer.uploadOne({}, 0);
  xhrReply = {code: "555", msg: "登录已失效"};
  await assert.rejects(importer.uploadOne({}, 0), e => e.code === "555" && e.message === "登录已失效");
  // Keep old raw payloads readable during a local restart / cached-page transition.
  context.fetch = async () => reply({id: "old-job"}, 200, 5);
  assert.equal((await importer.request("import-jobs/old-job")).id, "old-job");
  console.log("PASS: success/error envelopes, nested job revision, 409 retry, HTTP-200 business failure, XHR failure and legacy transition");
})().catch(error => { console.error(error); process.exitCode = 1; });
