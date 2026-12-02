"use strict";
const frontend = require("./frontend-test-source.cjs");
// Read-only real HTTP checks for the local viewer's current API boundary.
const assert = require("node:assert/strict"), fs = require("node:fs"), path = require("node:path"), vm = require("node:vm");
const root = path.resolve(__dirname, "..");
const base = process.env.LINEAGE_TEST_API || "http://127.0.0.1:8770", requests = [], checks = [];
let observedEpoch = "", observedRevision = "";
const context = {window: {location: new URL(base)}, document: {}, URL, URLSearchParams, Headers,
  AbortController, Date, setTimeout, clearTimeout, fetch: async (url, options) => {
    requests.push({url, method: options.method || "GET", body: options.body});
    const result = await fetch(new URL(url, base), options);
    observedEpoch = result.headers.get("X-Lineage-Epoch") || observedEpoch;
    observedRevision = result.headers.get("X-Lineage-Revision") || observedRevision;
    return result;
  }};
frontend.install(context); vm.createContext(context);
for (const name of ["response.js", "consistency.js", "import.js"]) vm.runInContext(frontend.source(name), context);
const client = context.window.LineageConsistency, response = context.window.LineageResponse;
(async () => {
  const stats = await client.request("/lineage-service/stats?view=mapped");
  for (const key of ["documents", "tables", "columns", "relations", "external_tables", "external_columns", "issues"]) {
    assert.equal(typeof stats[key], "number", key); assert.ok(stats[key].toLocaleString());
  }
  assert.equal(stats.documents, 1556); assert.ok(stats.issue_counts.CYCLE > 0);
  checks.push("Real camelCase statistics supply every numeric field rendered by the viewer, including external counts");
  const nodes = await client.request("/lineage-service/nodes?view=mapped&kind=table&offset=40&limit=40");
  assert.equal(nodes.items.length, 40); assert.equal(nodes.offset, 40); assert.equal(nodes.limit, 40); assert.ok(nodes.total >= 80);
  const sent = requests.at(-1); assert.equal(sent.method, "POST");
  assert.deepEqual(JSON.parse(sent.body), {view:"mapped", kind:"table", begNum:2, fetchNum:40});
  assert.ok(nodes.items.every(node => typeof node.qualified_name === "string"));
  checks.push("GET-style local node search sends POST JSON with the correct second-page number and reads PlainPage results");
  for (const route of ["issues", "table-mappings", "mapping-status", "document-files"]) {
    const data = await client.request("/lineage-service/" + route + "?offset=0&limit=5");
    assert.equal(data.items.length, 5, route); assert.ok(data.total >= 5, route);
    if (route === "document-files") { assert.equal(data.all_total, 1556); assert.ok(data.items[0].dataset_id); assert.ok(Number.isSafeInteger(data.revision.documentRevision)); }
  }
  checks.push("Direct and enriched paging responses work for issues, mapping rules, mapping status and imported documents");
  const summary = await client.request("/lineage-service/asset-lineage/summary?table_name=T_EAST_YBT_JGGXB&view=mapped&limit=1");
  assert.equal(summary.resolution.status, "unique"); assert.ok(summary.data.has_lineage);
  assert.equal(typeof summary.data.upstream_count, "number"); assert.equal(summary.data.relations.items.length, 1);
  const selected = summary.resolution.selected.id;
  const fields = await client.request("/lineage-service/nodes?kind=column&parent_id=" + encodeURIComponent(selected) + "&limit=10");
  assert.ok(fields.items.length > 0); assert.ok(fields.items.every(node => node.parent_id === selected));
  const graph = await client.request("/lineage-service/graph?id=" + encodeURIComponent(selected) + "&depth=2&max_nodes=20&max_edges=20&include_constants=false&view=mapped");
  assert.ok(graph.nodes.length > 0 && graph.nodes.length <= 20); assert.ok(graph.edges.length <= 20);
  checks.push("Asset summary uses tableEnName; field filters and graph bounds use the current camelCase query parameters");
  const definitions = await client.request("/lineage-service/definitions?id=" + encodeURIComponent(fields.items[0].id) + "&limit=5");
  assert.ok(Array.isArray(definitions.items)); assert.equal(typeof definitions.total, "number");
  const tags = await client.request("/lineage-service/business-tags?id=" + encodeURIComponent(fields.items[0].id) + "&limit=12");
  assert.ok(Array.isArray(tags.items)); assert.equal(typeof tags.total, "number");
  checks.push("Field definitions and business-label lists use the same paging boundary");
  await assert.rejects(client.request("/lineage-service/import-jobs/local-ui-missing-job"), error => error.status === 200 && response.isNotFound(error));
  checks.push("Expired jobs returned as HTTP 200 business errors are still recognized as missing records");
  const raw = {customerID: "A", BIZ_LABEL: "", constructor: "kept", nested: {columnName: "ID"}};
  const decoded = response.decode({code:"0", msg:"success", result:{content:raw, metadata:raw, logic:raw,
    transformLogic:raw, before:raw, after:raw, applications:{FsIs:["S"]},
    issues:[{code:"NOTICE", severity:"info", data:raw}]}}).data;
  for (const key of ["content", "metadata", "logic", "transform_logic", "before", "after"]) assert.equal(decoded[key], raw, key);
  assert.equal(decoded.issues[0].data, raw); assert.ok(decoded.applications.FsIs);
  checks.push("Original JSON, SQL logic, metadata, diff payloads, issue details and application codes retain their keys and values");
  const importer = new context.window.LineageImportController(() => {}), body = {decisions:[{filename:"test.json", action:"skip"}]};
  context.fetch = async (url, options) => {
    assert.equal(new URL(url, base).searchParams.get("dryRun"), "true");
    assert.equal(new URL(url, base).searchParams.get("dry_run"), null);
    assert.equal(options.method, "POST"); assert.deepEqual(JSON.parse(options.body), body);
    return {ok:true,status:202,headers:new Headers(),json:async()=>({code:"0",msg:"success",result:{id:"mock-job",dryRun:true}})};
  };
  assert.equal((await importer.request("import-sessions/mock/submit?dry_run=true", "POST", body)).dry_run, true);
  checks.push("Mock-only import submission preserves dryRun=true and the original decision body; no import was sent to the real server");
  let retried = 0;
  const revisionHeaders = new Headers({"X-Lineage-Epoch":observedEpoch,"X-Lineage-Revision":observedRevision});
  context.fetch = async (_url, options) => {
    assert.equal(options.method,"POST"); assert.equal(options.headers.get("X-Lineage-Min-Revision"),observedRevision);
    const waiting = ++retried === 1;
    return {ok:!waiting,status:waiting?409:200,headers:revisionHeaders,json:async()=>waiting
      ? {code:"SNAPSHOT_REFRESHING",msg:"同步中",result:{}}
      : {code:"0",msg:"success",result:{list:[],totalNum:0,pageNum:1,pageSize:1,size:0,pages:0}}};
  };
  assert.equal((await client.request("/lineage-service/nodes?limit=1")).total,0); assert.equal(retried,2);
  checks.push("Read-only POST paging carries the minimum revision and retries a refreshing snapshot");
  const out = process.env.LINEAGE_TEST_OUTPUT || path.join(root, "var/local-ui-fix-20261102"); fs.mkdirSync(out,{recursive:true});
  const report = {status:"passed", checks, real_requests:requests.map(({url,method})=>({url,method})), database_writes:false};
  fs.writeFileSync(path.join(out,"api-contract.json"),JSON.stringify(report,null,2));
  console.log(JSON.stringify(report));
})().catch(error=>{console.error(error);process.exitCode=1;});
