"use strict";
const frontend = require("./frontend-test-source.cjs");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");
const source = frontend.source("consistency.js");
function setup(fetch) {
  const context = {window: {}, Headers, AbortController, fetch, Date, URL, URLSearchParams,
    setTimeout: (fn, ms) => ms === 1000 ? setTimeout(fn, 0) : setTimeout(fn, ms), clearTimeout};
  frontend.install(context); vm.createContext(context);
  vm.runInContext(frontend.source("response.js"), context);
  vm.runInContext(source, context);
  return {api: context.window.LineageConsistency, context};
}
function reply(revision, data = {}, status = 200, epoch = "one") {
  return {ok: status >= 200 && status < 300, status,
    headers: new Headers({"X-Lineage-Epoch": epoch, "X-Lineage-Revision": String(revision)}),
    json: async () => data};
}
(async () => {
  let calls = 0;
  const first = setup(async (url, options) => {
    assert.equal(options.headers.get("X-Lineage-Min-Revision"), "4");
    calls++;
    if (calls === 1) return reply(3, {code: "SNAPSHOT_REFRESHING"}, 409);
    if (calls === 2) return reply(3, {old: true});
    return reply(4, {current: true});
  });
  first.api.observe(reply(3), {result: {revision: {epoch: "one", revision: 4}}});
  assert.equal((await first.api.request("/lineage-service/stats")).current, true);
  assert.equal(calls, 3);
  first.context.fetch = async (url, options) => {
    assert.equal(options.headers.get("X-Lineage-Min-Revision"), null);
    return reply(2, {status: "running"});
  };
  await first.api.request("/lineage-service/import-jobs/other");
  let writes = 0;
  first.context.fetch = async () => { writes++; return reply(4, {code: "SNAPSHOT_REFRESHING", detail: "busy"}, 409); };
  await assert.rejects(first.api.request("/lineage-service/import", {method: "POST"}), error => error.status === 409);
  assert.equal(writes, 1);
  first.context.fetch = async () => reply(0, {}, 200, "restored-database");
  await assert.rejects(first.api.request("/lineage-service/stats"), /版本/);
  let resolveRead;
  const concurrent = setup(() => new Promise(resolve => { resolveRead = resolve; }));
  const pending = concurrent.api.request("/lineage-service/stats");
  while (!resolveRead) await new Promise(resolve => setImmediate(resolve));
  concurrent.api.observe(reply(7), {});
  concurrent.context.fetch = async (url, options) => {
    assert.equal(options.headers.get("X-Lineage-Min-Revision"), "7");
    return reply(7, {current: true});
  };
  resolveRead(reply(6, {old: true}));
  assert.equal((await pending).current, true);
  console.log("PASS: job result version, stale response retry, concurrent read, control polling, no write replay and database epoch change");
})().catch(error => { console.error(error); process.exitCode = 1; });
