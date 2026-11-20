// Exercise the production standalone page against isolated HTTP fixtures, without a business database.
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const os = require('node:os');
const path = require('node:path');
const http = require('node:http');
const { chromium } = require('../frontend/node_modules/playwright');
const root = path.resolve(__dirname, '..');
const dist = path.resolve(process.env.LINEAGE_FRONTEND_DIST || path.join(root, 'frontend/dist'));
const out = process.env.LINEAGE_TEST_OUTPUT || path.join(root, 'var/standalone-import');
const calls = [], errors = [];
let session, lastDryRun, lastChoices = [], previewExecutions = 0, conflictMode = false;
let refreshed = false, applications = ['FSIS'], emptyMetadata = false;
let catalogVersion = 5;
const wrap = result => JSON.stringify({ code: '0', msg: 'success', result });
const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url, 'http://localhost');
    if (url.pathname === '/favicon.ico') { res.statusCode = 204; res.end(); return; }
    const route = url.pathname.replace(/^\/(?:api\/lineage|lineage-service)\//, '');
    if (route !== url.pathname) {
      const chunks = []; for await (const chunk of req) chunks.push(chunk);
      const bytes = Buffer.concat(chunks);
      const body = req.headers['content-type']?.includes('application/json') && bytes.length ? JSON.parse(bytes) : null;
      calls.push({ route, method: req.method, body, bytes: bytes.length, dryRun: url.searchParams.get('dryRun') });
      let result;
      if (route === 'import-limits') result = { maxFiles: 20, maxBatchBytes: 100000, maxFileBytes: 50000 };
      else if (route === 'catalogs/metadata') result = { enabled: true, version: catalogVersion,
        applications: refreshed ? { FSIS: ['YBT'] } : {}, tableCount: emptyMetadata ? 0 : 2, columnCount: emptyMetadata ? 0 : 4 };
      else if (route === 'catalogs/applications') result = applications;
      else if (route === 'catalogs/metadata/preview') result = { changed: true, previewToken: 'review' };
      else if (route === 'catalogs/metadata/publish') {
        assert.equal(body.previewToken, 'review'); refreshed = true; catalogVersion++; result = { changed: true, version: catalogVersion };
      } else if (route === 'import-sessions' && req.method === 'POST') {
        lastDryRun = undefined; lastChoices = [];
        assert.equal(body.application, 'FSIS');
        assert.equal(body.catalog_version, catalogVersion, 'New batches must use the latest published catalog');
        session = { id: 'session', application: 'FSIS', catalogVersion, status: 'uploading', total: body.documents.length,
          files: body.documents.map((file, index) => ({ ...file, index, uploaded: false })), uploaded: 0, uploadedBytes: 0,
          totalBytes: body.documents.reduce((sum, file) => sum + file.size, 0), jobId: null };
        result = session; res.statusCode = 201;
      } else if (route === 'import-sessions/session' && req.method === 'GET') result = session;
      else if (route === 'import-sessions/session/files/batch') {
        assert.equal(req.method, 'POST');
        const parts = await new Response(bytes, { headers: { 'content-type': req.headers['content-type'] } }).formData();
        for (const [index, file] of parts) {
          assert.equal(file.size, session.files[index].size);
          assert.equal(file.name, path.posix.basename(session.files[index].filename));
          assert.equal(session.files[index].uploaded, false);
          session.files[index].uploaded = true;
          session.uploaded++;
          session.uploadedBytes += file.size;
        }
        result = [...parts].length;
      } else if (route === 'import-sessions/session/submit') {
        const existing = session.status === 'validated' && lastDryRun === true &&
          url.searchParams.get('dryRun') === 'true' && JSON.stringify(lastChoices) === JSON.stringify(body.decisions);
        lastDryRun = url.searchParams.get('dryRun') === 'true';
        assert.ok(session.files.every(file => file.uploaded));
        if (!conflictMode) assert.deepEqual(body.decisions, []);
        lastChoices = body.decisions;
        if (lastDryRun && !existing) previewExecutions++;
        session.status = 'processing'; session.jobId = lastDryRun ? 'preview' : 'commit';
        result = { id: session.jobId, existing }; res.statusCode = 202;
      } else if (route.startsWith('import-jobs/')) {
        session.status = lastDryRun ? 'validated' : 'succeeded';
        const conflicts = conflictMode && lastDryRun && !lastChoices.length ? session.files.filter(file => file.size).map((file, index) => ({
          filename: file.filename, incoming_hash: 'incoming-' + index, derivations: 1,
          candidates: [{ id: 'batch-member', filename: 'other/job.json', hash: 'existing', in_batch: true, derivations: 1,
            added_targets: 1, removed_targets: 0, modified_targets: 0 }],
        })) : [];
        if (conflictMode && !lastDryRun) assert.deepEqual(lastChoices, session.files.filter(file => file.size).map((file, index) => ({
          filename: file.filename, action: 'add', incoming_hash: 'incoming-' + index,
        })));
        result = { id: route.split('/').at(-1), status: 'succeeded', phase: 'complete', dryRun: lastDryRun,
          result: { added: session.files.filter(file => file.size).length - conflicts.length, updated: 0, inputCount: session.total,
            skippedEmpty: 1, skippedEmptyFiles: ['empty.json'], graphRebuilt: !lastDryRun,
            issues: conflicts.length ? [{ code: 'IMPORT_NAME_CONFLICT', data: { files: conflicts } }] : [] } };
      } else throw new Error('Unexpected API: ' + req.method + ' ' + url.pathname);
      res.setHeader('Content-Type', 'application/json'); res.end(wrap(result)); return;
    }
    const file = path.resolve(dist, '.' + url.pathname.replace(/^\/lineage/, ''));
    if (!file.startsWith(dist + path.sep)) throw new Error('Invalid static path');
    res.setHeader('Content-Type', ({ '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css' })[path.extname(file)] || 'application/octet-stream');
    res.end(await fs.readFile(file));
  } catch (error) { errors.push(error.message); res.statusCode = 500; res.end(error.message); }
});
(async () => {
  await fs.mkdir(out, { recursive: true });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  let browser;
  const fixtures = await fs.mkdtemp(path.join(os.tmpdir(), 'lineage-import-fixtures-'));
  try {
    browser = await chromium.launch({ headless: true, ...(process.env.LINEAGE_BROWSER_PATH ? { executablePath: process.env.LINEAGE_BROWSER_PATH } : {}) });
    const page = await browser.newPage({ viewport: { width: 1280, height: 1000 } });
    page.on('pageerror', error => errors.push(error.message));
    await page.goto('http://127.0.0.1:' + server.address().port + '/lineage/json-import.html');
    await page.locator('#import-line:not([disabled])').waitFor();
    assert.deepEqual(await page.locator('#import-line option').allTextContents(), ['请选择应用', 'FSIS']);
    assert.ok(calls.some(call => call.route === 'catalogs/applications' && call.method === 'GET'));
    assert.equal(calls.some(call => call.route === 'catalogs/metadata/preview'), false,
      'Application choices must load before refreshing names');
    assert.equal(await page.locator('#import-dialog').evaluate(el => el.tagName), 'SECTION');
    assert.equal(await page.locator('#files-dialog, #graph, #files-open').count(), 0);
    await page.locator('#import-files').click();
    await page.locator('#import-result').filter({ hasText: '请先选择导入所属应用。' }).waitFor();
    assert.equal(calls.some(call => call.route === 'import-sessions'), false);
    await page.locator('#import-refresh-metadata').click();
    await page.getByText('元数据刷新完成。', { exact: true }).waitFor();
    assert.equal(await page.locator('#import-refresh-metadata').textContent(), '刷新元数据');
    assert.equal(await page.getByText('已上传的批次请先完成或重新选择', { exact: false }).count(), 0);
    await page.locator('#import-line').selectOption('FSIS');
    const regularFile = path.join(fixtures, 'one.json');
    const emptyFile = path.join(fixtures, 'empty.json');
    await fs.writeFile(regularFile, '{"fixture":true}');
    await fs.writeFile(emptyFile, '');
    await page.locator('#file-input').setInputFiles([regularFile, emptyFile]);
    await page.locator('#file-count').filter({ hasText: '空文件 1 份' }).waitFor();
    // The selected zero-byte disk handle becomes unreadable before the group is sent.
    await fs.unlink(emptyFile);
    // Another page or operator publishes while this page still shows the older version.
    catalogVersion++;
    const beforeCatalogRenewal = calls.length;
    const separateValidation = await page.locator('#validate-files').count() > 0;
    await page.locator(separateValidation ? '#validate-files' : '#import-files').click();
    if (separateValidation) {
      await page.locator('#import-result').filter({ hasText: '校验通过，尚未写入数据' }).waitFor();
      assert.equal(calls.filter(call => call.route.endsWith('/submit')).length, 1);
      await page.reload();
      await page.locator('#import-result').filter({ hasText: '已恢复暂存文件' }).waitFor();
      await page.locator('#import-files').click();
    }
    await page.locator('#import-progress-text').filter({ hasText: '导入完成' }).waitFor();
    assert.deepEqual(calls.slice(beforeCatalogRenewal, beforeCatalogRenewal + 3).map(call => call.route),
      ['catalogs/metadata', 'catalogs/applications', 'import-sessions']);
    assert.equal(calls.slice(beforeCatalogRenewal).some(call => /catalogs\/metadata\/(preview|publish)/.test(call.route)), false,
      'Renewing the batch version must not rebuild metadata');
    assert.match(await page.locator('#import-result').textContent(), /新增 1 份，更新 0 份/);
    assert.match(await page.locator('#import-result').textContent(), /跳过空文件 1 份/);
    const uploads = () => calls.filter(call => call.route.endsWith('/files/batch')).length;
    assert.equal(uploads(), 1, 'Restored files must not upload twice');
    assert.deepEqual(calls.filter(call => call.route.endsWith('/submit')).map(call => call.dryRun),
      separateValidation ? ['true', 'true', 'false'] : ['true', 'false'], 'Confirm import must validate before committing');
    assert.equal(await page.evaluate(({ storage, key }) => window[storage].getItem(key), {
      storage: process.env.LINEAGE_IMPORT_STORAGE || 'localStorage', key: process.env.LINEAGE_IMPORT_STORAGE_KEY || 'lineage-upload-v6',
    }), null);
    await page.screenshot({ path: path.join(out, 'desktop.png'), fullPage: true });
    await page.setViewportSize({ width: 390, height: 844 });
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'Mobile page must not overflow');
    await page.screenshot({ path: path.join(out, 'mobile.png'), fullPage: true });
    conflictMode = true;
    for (const restore of [false, true]) {
      const previewBefore = previewExecutions;
      const uploadBefore = uploads();
      await page.locator('#import-line').selectOption('FSIS');
      await page.locator('#file-input').setInputFiles([
        { name: 'job-a.json', mimeType: 'application/json', buffer: Buffer.from('{"part":1}') },
        { name: 'job-b.json', mimeType: 'application/json', buffer: Buffer.from('{"part":2}') },
        { name: 'empty.json', mimeType: 'application/json', buffer: Buffer.alloc(0) },
      ]);
      await page.locator('#import-files').click();
      await page.locator('#import-conflicts select').nth(1).waitFor();
      if (restore) {
        await page.reload();
        await page.locator('#import-result').filter({ hasText: '已恢复暂存文件' }).waitFor();
        await page.locator('#import-files').click();
        await page.locator('#import-conflicts select').nth(1).waitFor();
      }
      await page.locator('#import-conflicts select').first().selectOption('add');
      const beforePartial = calls.filter(call => call.route.endsWith('/submit')).length;
      await page.locator('#import-files').click();
      await page.locator('#import-result').filter({ hasText: '请先为每份同名文件选择' }).waitFor();
      assert.equal(calls.filter(call => call.route.endsWith('/submit')).length, beforePartial);
      await page.getByRole('button', { name: '全部新增独立来源', exact: true }).click();
      const beforeCommit = calls.length;
      await page.locator('#import-files').click();
      await page.locator('#import-progress-text').filter({ hasText: '导入完成' }).waitFor();
      assert.deepEqual(calls.slice(beforeCommit).filter(call => call.route.endsWith('/submit')).map(call => call.dryRun), ['false'],
        'Resolved conflicts must go directly to formal import, including after recovery');
      assert.equal(previewExecutions - previewBefore, 1, 'Only one full preview may run for the batch');
      assert.equal(uploads() - uploadBefore, 1, 'Empty files and restored files must not upload twice');
      assert.match(await page.locator('#import-result').textContent(), /新增 2 份，更新 0 份/);
      assert.match(await page.locator('#import-result').textContent(), /跳过空文件 1 份/);
    }
    conflictMode = false;
    await page.reload();
    await page.locator('#import-line:not([disabled])').waitFor();
    await page.locator('#import-line').selectOption('FSIS');
    await page.locator('#file-input').setInputFiles([
      { name: 'removed-app.json', mimeType: 'application/json', buffer: Buffer.from('{}') },
    ]);
    applications = [];
    const beforeRemovedApplication = calls.length;
    await page.locator('#import-files').click();
    await page.locator('#import-result').filter({ hasText: '暂无可用应用，请先完成元数据采集' }).waitFor();
    assert.equal(calls.slice(beforeRemovedApplication).some(call => ['POST', 'PUT', 'DELETE'].includes(call.method)), false,
      'An application removed after page load must be rejected before creating or uploading a batch');
    assert.equal(await page.locator('#file-input').evaluate(input => input.files.length), 1,
      'A failed catalog renewal must preserve the selected local files');
    applications = []; emptyMetadata = true;
    await page.reload();
    await page.locator('#import-application-help').filter({ hasText: '暂无可用应用' }).waitFor();
    assert.deepEqual(await page.locator('#import-line option').allTextContents(), ['暂无可用应用']);
    await page.locator('#file-input').setInputFiles([
      { name: 'one.json', mimeType: 'application/json', buffer: Buffer.from('{"fixture":true}') },
    ]);
    const writesBeforeEmptyApplications = calls.filter(call => ['POST', 'PUT', 'DELETE'].includes(call.method)).length;
    for (const button of ['#validate-files', '#import-files']) {
      if (await page.locator(button).count() === 0) continue;
      await page.locator(button).click();
      await page.locator('#import-result').filter({ hasText: '暂无可用应用，请先完成元数据采集' }).waitFor();
    }
    assert.equal(calls.filter(call => ['POST', 'PUT', 'DELETE'].includes(call.method)).length, writesBeforeEmptyApplications,
      'An empty application list must block validation and import before sending any write request');
    await page.getByRole('button', { name: '刷新元数据', exact: true }).click();
    await page.locator('#import-metadata-result').filter({ hasText: '未查询到表、字段元数据' }).waitFor();
    assert.doesNotMatch(await page.locator('#import-metadata-result').textContent(), /刷新完成|已生效|已是最新/);
    await page.screenshot({ path: path.join(out, 'empty-applications.png'), fullPage: true });
    assert.deepEqual(errors, []);
    console.log('PASS: independent import page, fresh catalog before new batches, removed application protection, metadata refresh, raw/empty upload, preview, recovery, resolved conflicts commit without another full preview, incomplete decisions block commit, mobile layout.');
  } finally {
    await browser?.close();
    await new Promise(resolve => server.close(resolve));
    await fs.rm(fixtures, { recursive: true, force: true });
  }
})().catch(error => { console.error(error); process.exitCode = 1; });
