const frontend = require("./frontend-test-source.cjs");
// Exercise the actual frontend controller with polled job states, without browser dependencies.
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

function element() {
  const classes = new Set();
  const attributes = new Map();
  return {
    dataset: {}, hidden: false, textContent: "", max: 1,
    classList: {
      toggle(name, enabled) { enabled ? classes.add(name) : classes.delete(name); },
      remove(name) { classes.delete(name); },
      contains(name) { return classes.has(name); }
    },
    get value() { return attributes.get("value") || 0; },
    set value(value) { attributes.set("value", value); },
    removeAttribute(name) { attributes.delete(name); },
    hasAttribute(name) { return attributes.has(name); }
  };
}

function harness(jobs) {
  const nodes = new Map();
  const steps = Array.from({length: 5}, element);
  const node = id => {
    if (!nodes.has(id)) nodes.set(id, element());
    return nodes.get(id);
  };
  const context = {window: {}, document: {getElementById: node, querySelector: selector => node(selector.slice(1)), querySelectorAll: () => steps},
    localStorage: {removeItem() {}}, setTimeout: callback => { callback(); }};
  frontend.install(context); vm.createContext(context);
  vm.runInContext(frontend.source("response.js"), context);
  vm.runInContext(frontend.source("import.js"), context);
  let imported = 0;
  const requests = [];
  const controller = new context.window.LineageImportController(async () => { imported++; });
  node("import-line").value = "east";
  controller.session = {status: "processing"};
  controller.busy = true;
  controller.request = async (route, method = "GET") => {
    requests.push({route, method});
    assert.ok(jobs.length, "Polling continued after the terminal response");
    const next = jobs.shift();
    if (next instanceof Error) throw next;
    return next;
  };
  const observations = [];
  const progress = controller.progress.bind(controller);
  controller.progress = (...args) => {
    progress(...args);
    observations.push({phase: args[0], percent: node("import-progress-percent").textContent,
      text: node("import-progress-text").textContent, determinate: node("import-progress-bar").hasAttribute("value"),
      animated: node("import-progress-bar").classList.contains("is-indeterminate"),
      active: steps.findIndex(step => step.classList.contains("active"))});
  };
  return {controller, context, node, steps, observations, requests, imported: () => imported};
}

function running(phase, completed = 0, total = 0) {
  return {phase, status: "running", total: 10, phase_processed: completed, phase_total: total,
    filename: phase === "validating" ? "six.json" : "", elapsed_millis: 3200,
    message: phase === "writing" ? "正在写入血缘关系" : ""};
}

function success(dryRun) {
  return {status: "succeeded", phase: "complete", phase_processed: 10, phase_total: 10, dry_run: dryRun,
    result: {added: 10, updated: 0, unchanged: 0, stats: {documents: 10, tables: 20}}};
}

(async () => {
  const flow = harness([running("validating", 5, 10), running("building"), running("writing"), running("committing"), success(false)]);
  await flow.controller.followJob("test-job");
  const validation = flow.observations[0];
  assert.equal(validation.percent, "50%");
  assert.match(validation.text, /six\.json/);
  assert.match(validation.text, /已用时 3 秒/);
  for (const [phase, active] of [["building", 2], ["writing", 3], ["committing", 4]]) {
    const observation = flow.observations.find(item => item.phase === phase);
    assert.equal(observation.determinate, false);
    assert.equal(observation.animated, true);
    assert.equal(observation.percent, "处理中");
    assert.equal(observation.active, active);
  }
  assert.match(flow.observations.find(item => item.phase === "writing").text, /正在写入血缘关系/);
  assert.equal(flow.node("import-progress-percent").textContent, "100%");
  assert.equal(flow.node("import-progress-bar").classList.contains("is-indeterminate"), false);

  const counted = harness([running("writing", 500, 1200), running("writing", 1200, 1200), running("committing"), success(false)]);
  await counted.controller.followJob("counted-write");
  const partial = counted.observations.find(item => item.phase === "writing" && item.percent === "41%");
  assert.ok(partial && partial.determinate && !partial.animated);
  assert.match(partial.text, /500 \/ 1200 条变更/);
  assert.ok(counted.observations.some(item => item.phase === "committing"));
  assert.equal(flow.imported(), 1);

  const failed = harness([running("writing"), {status: "failed", phase: "failed", error: "模拟事务失败"}]);
  await failed.controller.followJob("failed-job");
  assert.equal(failed.node("import-progress").dataset.state, "error");
  assert.equal(failed.node("import-progress-bar").classList.contains("is-indeterminate"), false);
  assert.equal(failed.node("import-progress-percent").textContent, "—");
  assert.equal(failed.imported(), 0);

  const failedPreview = harness([{status: "failed", phase: "failed", dry_run: true, error: "invalid JSON"}]);
  await failedPreview.controller.followJob("failed-preview-job");
  assert.equal(failedPreview.node("import-progress-title").textContent, "校验失败");
  assert.equal(failedPreview.imported(), 0);

  const preview = harness([running("validating", 10, 10), success(true)]);
  await preview.controller.followJob("preview-job");
  assert.equal(preview.controller.session.status, "validated");
  assert.deepEqual(preview.steps.map(step => step.classList.contains("done")), [true, true, false, false, false]);
  assert.match(preview.node("import-result").textContent, /仅校验文件结构和语义/);
  assert.equal(preview.imported(), 0);
  const unchangedJob = success(false);
  unchangedJob.result.graph_rebuilt = false;
  unchangedJob.result.added = 0;
  unchangedJob.result.unchanged = 10;
  const unchanged = harness([running("validating", 10, 10), unchangedJob]);
  await unchanged.controller.followJob("unchanged-job");
  assert.deepEqual(unchanged.steps.map(step => step.classList.contains("done")), [true, true, false, false, false]);
  assert.equal(unchanged.node("import-result").textContent, "新增 0 份，更新 0 份，失败 0 份。");
  assert.equal(unchanged.imported(), 1);

  const stalledJob = running("validating", 0, 10);
  stalledJob.idle_millis = 45000;
  const stalled = harness([stalledJob, success(true)]);
  await stalled.controller.followJob("slow-job");
  assert.match(stalled.observations[0].text, /当前步骤已等待 45 秒/);
  const invalid = harness([{}]);
  await assert.rejects(invalid.controller.followJob("invalid-job"), /任务状态异常/);
  await assert.rejects(invalid.controller.followJob(""), /有效任务编号/);

  // Exercise real fetch cancellation, including an incomplete response body.
  const recovery = harness([]);
  recovery.controller.pollRetryLimit = 0; // This case checks manual recovery after a timeout.
  Object.assign(recovery.context, {AbortController, URL, URLSearchParams, Headers, setTimeout, clearTimeout});
  delete recovery.controller.request;
  recovery.controller.requestTimeoutMs = 25;
  const pending = signal => new Promise((resolve, reject) => signal.addEventListener("abort",
    () => reject(new Error("aborted")), {once: true}));
  recovery.context.fetch = async (url, options) => {
    assert.equal(options.cache, "no-store");
    return {ok: true, json: () => pending(options.signal)};
  };
  await assert.rejects(recovery.controller.request("import-jobs/body"), /等待服务响应超时/);
  recovery.context.fetch = async () => ({ok: true, json: async () => { throw new SyntaxError("html"); }});
  await assert.rejects(recovery.controller.request("import-jobs/html"), /服务响应异常/);
  recovery.context.fetch = async () => ({ok: false, status: 404, json: async () => ({detail: "expired"})});
  await assert.rejects(recovery.controller.request("import-jobs/expired"), error => error.status === 404);

  const session = {id: "kept-upload", job_id: "same-job", status: "processing", uploaded: 264};
  recovery.controller.session = session;
  recovery.controller.busy = false;
  recovery.controller.selectionError = () => "";
  recovery.controller.ensureSession = async () => {};
  recovery.context.fetch = (url, options) => pending(options.signal);
  await recovery.controller.start(false);
  assert.equal(recovery.controller.busy, false);
  assert.equal(recovery.node("import-files").disabled, false);
  assert.equal(recovery.controller.session, session);
  assert.equal(session.uploaded, 264);
  assert.match(recovery.node("import-result").textContent, /等待服务响应超时/);
  recovery.context.fetch = async (url, options) => {
    assert.equal(url, "/lineage-service/import-jobs/same-job");
    assert.equal(options.method, "GET");
    return {ok: true, json: async () => success(false)};
  };
  await recovery.controller.start(false);
  assert.equal(recovery.imported(), 1);
  assert.equal(recovery.controller.session, null);
  const temporary = status => Object.assign(new Error("temporarily unavailable"), {status});
  const automatic = harness([running("writing"), temporary(503), temporary(503), success(false)]);
  await automatic.controller.followJob("same-auto-job");
  assert.equal(automatic.imported(), 1);
  assert.equal(automatic.requests.length, 4);
  assert.ok(automatic.requests.every(request => request.method === "GET" && request.route === "import-jobs/same-auto-job"));

  const resetBudget = harness([
    ...Array.from({length: 4}, () => temporary(503)), running("writing"),
    ...Array.from({length: 4}, () => temporary(503)), success(false)
  ]);
  await resetBudget.controller.followJob("budget-reset");
  assert.equal(resetBudget.imported(), 1);
  const bounded = harness([...Array.from({length: 5}, () => temporary(503)), success(false)]);
  const keptSession = bounded.controller.session;
  await assert.rejects(bounded.controller.followJob("retained-job"), error => error.status === 503);
  assert.equal(bounded.requests.length, 5);
  assert.equal(bounded.controller.session, keptSession);
  assert.equal(bounded.imported(), 0);
  await bounded.controller.followJob("retained-job");
  assert.equal(bounded.imported(), 1);
  assert.ok(bounded.requests.every(request => request.method === "GET" && request.route === "import-jobs/retained-job"));

  for (const status of [429, 502, 503, 504]) {
    const flow = harness([temporary(status), success(true)]);
    await flow.controller.followJob("transient-" + status);
    assert.equal(flow.requests.length, 2);
    assert.equal(flow.controller.session.status, "validated");
  }
  const interrupted = harness([Object.assign(new Error("network error"), {retryable: true}), success(false)]);
  await interrupted.controller.followJob("network-recovery");
  assert.equal(interrupted.imported(), 1);
  const refreshing = temporary(409);
  refreshing.data = {code: "SNAPSHOT_REFRESHING"};
  const synchronizing = harness([refreshing, success(false)]);
  await synchronizing.controller.followJob("refreshing");
  assert.equal(synchronizing.imported(), 1);
  for (const status of [400, 403, 404, 409, 422, 500]) {
    const flow = harness([temporary(status)]);
    await assert.rejects(flow.controller.followJob("permanent-" + status), error => error.status === status);
    assert.equal(flow.requests.length, 1);
  }
  recovery.context.fetch = async () => ({ok: false, status: 503, json: async () => { throw new SyntaxError("html"); }});
  await assert.rejects(recovery.controller.request("import-jobs/html-503"), error => error.status === 503);
  recovery.context.fetch = async () => { throw new TypeError("network failed"); };
  await assert.rejects(recovery.controller.request("import-jobs/network"), error => error.retryable === true);
  recovery.context.fetch = (url, options) => pending(options.signal);
  await assert.rejects(recovery.controller.request("import-jobs/timeout"), error => error.retryable === true);
  console.log("PASS: progress, phase order, success/failure, preview, stalled step, invalid response, header/body timeout and same-job recovery without reupload");
})().catch(error => { console.error(error); process.exitCode = 1; });
