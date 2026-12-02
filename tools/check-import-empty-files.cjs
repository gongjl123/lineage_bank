const assert = require('node:assert/strict');
const vm = require('node:vm');
const frontend = require('./frontend-test-source.cjs');
const { File } = require('node:buffer');

const nodes = new Map();
const node = id => {
  if (!nodes.has(id)) {
    const attributes = new Map();
    nodes.set(id, { textContent: '', dataset: {}, disabled: false, hidden: false,
      classList: { toggle() {}, remove() {} },
      hasAttribute: name => attributes.has(name), removeAttribute: name => attributes.delete(name) });
  }
  return nodes.get(id);
};
const context = { window: {}, document: { querySelector: selector => node(selector.slice(1)), querySelectorAll: () => [] },
  localStorage: { removeItem() {} }, URL, URLSearchParams, Headers, AbortController,
  setTimeout: callback => callback() };
frontend.install(context); vm.createContext(context);
vm.runInContext(frontend.source('response.js'), context);
vm.runInContext(frontend.source('import.js'), context);
const controller = new context.window.LineageImportController(async () => {});
controller.limits = { max_files: 5000, max_file_bytes: 67108864, max_batch_bytes: 536870912 };
const empty = { name: 'empty.json', size: 0, lastModified: 0 };
const valid = { name: 'valid.json', size: 100, lastModified: 0 };
controller.choose({ target: { files: [empty, valid,
  { name: 'backup.json', webkitRelativePath: 'root/.ipynb_checkpoints/backup.json', size: 0 }] } });
assert.equal(controller.files.length, 2);
assert.equal(controller.selectionError(), '');
assert.equal(node('import-files').disabled, false);
assert.equal(node('validate-files').disabled, false);
assert.match(node('file-count').textContent, /空文件 1 份，将自动跳过/);
assert.match(node('file-count').textContent, /已忽略备份 1 份/);
controller.choose({ target: { files: [empty] } });
assert.equal(controller.selectionError(), '');
assert.equal(node('import-files').disabled, false);
controller.choose({ target: { files: [empty, { ...valid, size: 67108865 }] } });
assert.match(controller.selectionError(), /超过/);
assert.equal(node('import-files').disabled, true);

(async () => {
  const sent = [];
  context.fetch = async (url, options) => {
    sent.push(options.body);
    return { status: 200, json: async () => ({ code: '0', msg: 'success', result: { uploaded: true } }) };
  };
  const diskFile = new File(['normal'], 'valid.json');
  controller.session = { id: 'empty-upload-test' };
  await controller.uploadOne(empty, 0);
  await controller.uploadOne(diskFile, 0);
  assert.equal(sent[0], null, 'Zero-byte uploads must not read the disk File');
  assert.equal(sent[1], diskFile, 'Nonempty uploads must send the original File');
  for (const dry of [true, false]) {
    controller.session = { id: 'empty-test', status: 'processing' };
    controller.request = async () => ({ status: 'succeeded', phase: 'complete', dry_run: dry,
      result: { added: 1, updated: 0, skipped_empty: 3, skipped_empty_files: ['zero.json', 'spaces.json', 'bom.json'],
        issues: [], graph_rebuilt: !dry } });
    await controller.followJob('empty-test', dry);
    assert.match(node('import-result').textContent, /新增 1 份，更新 0 份，失败 0 份/);
    assert.match(node('import-result').textContent, /已自动跳过空文件 3 份/);
  }
  console.log('PASS: zero-byte selection and empty HTTP bodies; normal Files preserved; backup/size limits and skipped-empty counts');
})().catch(error => { console.error(error); process.exitCode = 1; });
