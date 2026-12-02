// Real browser disk Files -> shipped uploadOne -> HTTP; no business database or import task.
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const path = require('node:path');
const http = require('node:http');
const crypto = require('node:crypto');
const { chromium } = require('../frontend/node_modules/playwright');
const frontend = require('./frontend-test-source.cjs');
const out = process.env.LINEAGE_TEST_OUTPUT;
assert.ok(out, 'Use an explicit private test output directory');

(async () => {
  await fs.mkdir(out, { recursive: true });
  const empty = path.join(out, 'browser-disk-empty.json');
  const valid = path.join(out, 'browser-disk-valid.json');
  await fs.writeFile(empty, '');
  await fs.writeFile(valid, '{"probe":true}');
  const received = [], failures = [];
  const server = http.createServer(async (req, res) => {
    if (req.url.startsWith('/source/')) {
      res.setHeader('Content-Type', 'text/javascript; charset=utf-8');
      res.end(frontend.source(req.url.split('/').at(-1))); return;
    }
    if (req.method === 'GET') {
      res.setHeader('Content-Type', 'text/html; charset=utf-8');
      res.end('<input id="disk" type="file"><script src="/source/response.js"></script><script src="/source/import.js"></script>');
      return;
    }
    assert.equal(req.method, 'PUT');
    assert.equal(req.url, '/lineage-service/import-sessions/empty-probe/files/0');
    let bytes = 0; const digest = crypto.createHash('sha256');
    for await (const block of req) { bytes += block.length; digest.update(block); }
    received.push({ method: req.method, bytes, sha256: digest.digest('hex'), contentLength: req.headers['content-length'],
      token: req.headers['admin-token'] });
    res.setHeader('Content-Type', 'application/json');
    res.end(JSON.stringify({ code: '0', msg: 'success', result: { uploaded: true, index: 0 } }));
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const browser = await chromium.launch({ headless: true,
    ...(process.env.LINEAGE_BROWSER_PATH ? { executablePath: process.env.LINEAGE_BROWSER_PATH } : {}) });
  try {
    const page = await browser.newPage();
    await page.context().addCookies([{ name: 'Admin-Token', value: 'upload-test-token',
      url: 'http://127.0.0.1:' + server.address().port }]);
    page.on('requestfailed', req => failures.push({ url: req.url(), error: req.failure()?.errorText }));
    await page.goto('http://127.0.0.1:' + server.address().port, { waitUntil: 'networkidle' });
    const send = () => page.evaluate(async () => {
      const file = document.querySelector('#disk').files[0];
      const controller = new window.LineageImportController(async () => {});
      controller.session = { id: 'empty-probe', files: [{ filename: file.name, size: file.size }] };
      const progress = [];
      controller.uploadProgress = (item, loaded) => progress.push(loaded);
      try { await controller.uploadOne(file, 0); return { status: 'passed', fileBytes: file.size, progress }; }
      catch (error) { return { status: 'failed', fileBytes: file.size, message: error.message }; }
    });
    await page.locator('#disk').setInputFiles(empty);
    const ordinaryEmpty = await send();
    await page.locator('#disk').setInputFiles(empty);
    // A zero-byte declaration requires no disk bytes, even if its File handle becomes unreadable.
    await fs.rename(empty, empty + '.moved');
    const unavailableEmpty = await send();
    await fs.rename(empty + '.moved', empty);
    await page.locator('#disk').setInputFiles(valid);
    const normal = await send();
    const baseline = process.argv.includes('--baseline');
    const report = { ordinaryEmpty, unavailableEmpty, normal, received, failures,
      databaseWrites: false, importSubmitted: false, baseline };
    await fs.writeFile(path.join(out, baseline ? 'disk-file-baseline.json' : 'disk-file-verification.json'), JSON.stringify(report, null, 2));
    console.log(JSON.stringify(report));
    assert.equal(ordinaryEmpty.status, 'passed'); assert.equal(normal.status, 'passed');
    assert.equal(unavailableEmpty.status, baseline ? 'failed' : 'passed');
    assert.deepEqual(received.map(item => item.bytes), baseline ? [0, 14] : [0, 0, 14]);
    if (!baseline) {
      assert.deepEqual(failures, []);
      assert.ok(received.every(item => item.token === 'upload-test-token'));
      assert.equal(normal.progress.at(-1), 14);
    }
  } finally { await browser.close(); await new Promise(resolve => server.close(resolve)); }
})().catch(error => { console.error(error); process.exitCode = 1; });
