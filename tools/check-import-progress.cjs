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
  const context = {window: {}, document: {getElementById: node, querySelectorAll: () => steps},
    localStorage: {removeItem() {}}, setTimeout: callback => { callback(); }};
  vm.createContext(context);
  vm.runInContext(fs.readFileSync(path.join(__dirname, "../lineage-start/src/main/resources/static/assets/import.js"), "utf8"), context);
  let imported = 0;
  const controller = new context.window.LineageImportController(async () => { imported++; });
  controller.session = {status: "processing"};
  controller.busy = true;
  controller.request = async () => {
    assert.ok(jobs.length, "Polling continued after the terminal response");
    return jobs.shift();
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
  return {controller, node, steps, observations, imported: () => imported};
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
  assert.equal(flow.imported(), 1);

  const failed = harness([running("writing"), {status: "failed", phase: "failed", error: "模拟事务失败"}]);
  await failed.controller.followJob("failed-job");
  assert.equal(failed.node("import-progress").dataset.state, "error");
  assert.equal(failed.node("import-progress-bar").classList.contains("is-indeterminate"), false);
  assert.equal(failed.node("import-progress-percent").textContent, "—");
  assert.equal(failed.imported(), 0);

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
  assert.match(unchanged.node("import-result").textContent, /已跳过构图和写入/);
  assert.equal(unchanged.imported(), 1);
  console.log("PASS: real progress counts, phase order, indeterminate activity, elapsed time, success, failure and validation-only flow");
})().catch(error => { console.error(error); process.exitCode = 1; });
