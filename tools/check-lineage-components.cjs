// Mount the reusable components in a host application instead of their preview entries.
const assert = require('node:assert/strict');
const path = require('node:path');
const fs = require('node:fs/promises');
const { pathToFileURL } = require('node:url');
const { chromium } = require('../frontend/node_modules/playwright');

(async () => {
  const root = path.resolve(__dirname, '..'), calls = [], errors = [], writes = [];
  const { createServer } = await import(pathToFileURL(path.join(root, 'frontend/node_modules/vite/dist/node/index.js')).href);
  const server = await createServer({ root: path.join(root, 'frontend'),
    configFile: path.join(root, 'frontend/vite.config.js'), logLevel: 'silent',
    server: { host: '127.0.0.1', port: 0, open: false, strictPort: false } });
  await server.listen();
  const origin = 'http://127.0.0.1:' + server.httpServer.address().port;
  const browser = await chromium.launch({ headless: true,
    ...(process.env.LINEAGE_BROWSER_PATH ? { executablePath: process.env.LINEAGE_BROWSER_PATH } : {}) });
  try {
    const page = await browser.newPage({ viewport: { width: 1440, height: 1100 } });
    page.on('pageerror', error => errors.push(error.message));
    page.on('console', message => { if (message.type() === 'warning' || message.type() === 'error') errors.push(message.text()); });
    const table = (name, id = 'table:S.' + name) => ({ id, type: 'table', name, qualified_name: 'S.' + name,
      application: 'APP', schema: 'S', namespace: 'S', defined: true, field_count: 0,
      defined_lines: ['east'], referenced_lines: [], upstream_count: 0, downstream_count: 0 });
    await page.route(origin + '/lineage-service/**', async route => {
      const req = route.request(), url = new URL(req.url());
      const endpoint = url.pathname.slice('/lineage-service/'.length);
      const params = req.method() === 'POST' ? req.postDataJSON() : Object.fromEntries(url.searchParams);
      calls.push({ endpoint, params });
      let result;
      if (endpoint === 'import-limits') result = { max_files: 5000, max_batch_bytes: 536870912, max_file_bytes: 67108864 };
      else if (endpoint === 'catalogs/metadata') result = { enabled: true, version: 1, applications: { APP: ['S'] } };
      else if (endpoint === 'catalogs/applications') result = ['APP'];
      else if (endpoint === 'lines') result = { items: [{ id: 'east', name: 'EAST' }] };
      else if (endpoint === 'asset-lineage/resolve' || endpoint === 'asset-lineage/summary') {
        if (params.tableEnName === 'SLOW') await new Promise(resolve => setTimeout(resolve, 300));
        const selected = table(params.tableEnName, params.nodeId || 'table:S.' + params.tableEnName);
        const ambiguous = params.tableEnName === 'DUPLICATE' && !params.nodeId;
        const offset = (params.begNum - 1) * params.fetchNum;
        const total = ambiguous ? 51 : 1;
        const list = ambiguous ? Array.from({ length: Math.min(params.fetchNum, total - offset) },
          (_, index) => table('DUPLICATE', 'table:S.DUPLICATE_' + (offset + index))) : [selected];
        const resolution = { status: ambiguous ? 'ambiguous' : 'unique', selected: ambiguous ? null : selected,
          page: { list, totalNum: total, pageNum: params.begNum, pageSize: params.fetchNum } };
        result = endpoint.endsWith('/summary') ? { resolution, data: ambiguous ? null :
          { hasLineage: true, upstreamCount: 2, downstreamCount: 1, directRelationCount: 3 } } : resolution;
      } else if (endpoint === 'graph') {
        const selected = table(params.id.split('.').at(-1), params.id);
        result = { root: selected.id, nodes: [{ ...selected, distance: 0 }], edges: [], reasons: [], depth: Number(params.depth), direction: params.direction };
      } else if (endpoint === 'node') result = table(params.id.split('.').at(-1), params.id);
      else if (['nodes', 'evidence', 'definitions', 'business-tags'].includes(endpoint)) result = { items: [], total: 0, offset: 0, limit: 40 };
      else { writes.push(req.method() + ' ' + endpoint); await route.abort(); return; }
      await route.fulfill({ contentType: 'application/json', body: JSON.stringify({ code: '0', msg: 'success', result }) });
    });
    await page.goto(origin + '/tests/fixtures/components.html?table_name=URL_MUST_NOT_WIN&embed=1', { waitUntil: 'networkidle' });
    await page.locator('#host-viewer .graph-node').waitFor({ timeout: 10000 }).catch(async error => {
      console.error(JSON.stringify({ errors, calls, body: await page.locator('body').innerText() }));
      throw error;
    });
    assert.match(await page.locator('#host-viewer #graph-title').textContent(), /FIRST/);
    assert.match(await page.locator('#host-second #graph-title').textContent(), /SECOND/);
    assert.equal(await page.locator('#host-viewer .topbar').count(), 0);
    assert.match(await page.locator('#host-summary').textContent(), /直接上游 2 张表/);
    assert.equal(await page.evaluate(() => document.documentElement.classList.contains('lineage-embedded')), false);
    await page.locator('#host-summary #asset-open').click();
    assert.equal(await page.locator('#host-opened').textContent(), 'FIRST');
    assert.match(page.url(), /table_name=URL_MUST_NOT_WIN/);
    await page.locator('#host-import #import-open').click();
    assert.equal(await page.locator('#host-import #import-dialog').evaluate(node => node.open), true);
    await page.locator('#host-import #import-line').selectOption('APP');
    await page.locator('#host-import #file-input').setInputFiles({ name: 'fixture.json', mimeType: 'application/json', buffer: Buffer.from('{}') });
    assert.match(await page.locator('#host-import #file-count').textContent(), /1 份 JSON/);
    await page.locator('#host-import [data-close="import-dialog"]').click();
    await page.locator('#host-table').fill('SLOW');
    await page.waitForRequest(req => req.url().endsWith('/summary') && req.postDataJSON()?.tableEnName === 'SLOW');
    await page.locator('#host-table').fill('LATEST');
    await page.waitForFunction(() => document.querySelector('#host-viewer #graph-title').textContent.includes('LATEST'));
    await page.waitForTimeout(400);
    assert.match(await page.locator('#host-second #graph-title').textContent(), /SECOND/);
    await page.locator('#host-summary #asset-open').click();
    assert.equal(await page.locator('#host-opened').textContent(), 'LATEST');
    await Promise.all([
      page.waitForResponse(response => {
        const url = new URL(response.url());
        return url.pathname.endsWith('/graph') && url.searchParams.get('id') === 'table:S.LATEST'
          && url.searchParams.get('direction') === 'upstream';
      }),
      page.locator('#host-viewer [data-trace="upstream"]').click(),
    ]);
    assert.ok(calls.some(call => call.endpoint === 'graph' && call.params.id === 'table:S.LATEST' && call.params.direction === 'upstream'));
    await page.locator('#host-toggle').click();
    assert.equal(await page.locator('#host-viewer').count(), 0);
    await page.locator('#host-toggle').click();
    await page.locator('#host-viewer .graph-node').waitFor();
    assert.match(await page.locator('#host-viewer #graph-title').textContent(), /LATEST/);
    await page.locator('#host-table').fill('DUPLICATE');
    await page.locator('#host-summary .asset-candidate').first().waitFor();
    await page.locator('#host-viewer .asset-candidate').first().waitFor();
    await page.waitForLoadState('networkidle');
    const summaryCallStart = calls.length;
    assert.equal(await page.locator('#host-summary .asset-candidate').count(), 50);
    await page.locator('#host-summary .asset-pager').getByRole('button', { name: '下一页' }).click();
    await page.waitForFunction(() => document.querySelector('#host-summary .asset-pager span')?.textContent === '2 / 2');
    assert.equal(await page.locator('#host-summary .asset-candidate').count(), 1);
    await page.locator('#host-summary .asset-candidate').click();
    await page.locator('#host-summary #asset-open').click();
    assert.equal(await page.locator('#host-opened').textContent(), 'DUPLICATE');
    const summaryCalls = calls.slice(summaryCallStart);
    assert.deepEqual(summaryCalls.map(call => call.endpoint), ['asset-lineage/summary', 'asset-lineage/summary']);
    assert.deepEqual(summaryCalls.map(call => call.params.begNum), [2, 1]);
    assert.equal(summaryCalls.at(-1).params.nodeId, 'table:S.DUPLICATE_50');
    assert.match(await page.locator('#host-summary').textContent(), /直接上游 2 张表/);
    assert.deepEqual(errors, []); assert.deepEqual(writes, []);
    const report = { status: 'passed', checks: ['Import button/dialog in a host without viewer context',
      'Summary props and host navigation event without URL mutation', 'Two independent graph instances with toolbar and details',
      'Reactive table changes, stale response isolation, unmount and remount',
      'Summary candidate pagination and selection use only summary with PlainPage responses'], errors, database_writes: false };
    await fs.mkdir(path.join(root, 'var'), { recursive: true });
    await fs.writeFile(path.join(root, 'var/components-20261110-host.json'), JSON.stringify(report, null, 2));
    console.log(JSON.stringify(report));
  } finally { await browser.close(); await server.close(); }
})().catch(error => { console.error(error); process.exitCode = 1; });
