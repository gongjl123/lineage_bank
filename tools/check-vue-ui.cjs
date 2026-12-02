// Test the compiled Vue bundle. API writes are blocked; --live also checks the local Java service.
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const path = require('node:path');
const http = require('node:http');
const { chromium } = require('../frontend/node_modules/playwright');
const root = path.resolve(__dirname, '..'), dist = path.resolve(process.env.LINEAGE_FRONTEND_DIST || path.join(root, 'frontend/dist'));
const out = process.env.LINEAGE_TEST_OUTPUT || path.join(root, 'var/vue-migration');
const liveTable = process.env.LINEAGE_TEST_TABLE || 'T_EAST_YBT_JGGXB';
const checks = [], errors = [], externalRequests = [], graphLimitProof = [];
const readPosts = new Set(['nodes', 'issues', 'document-files', 'table-mappings', 'mapping-status',
  'business-tags', 'business-branches', 'business-label-evidence', 'evidence', 'definitions', 'resolve', 'summary']);
const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url, 'http://localhost'), pathname = url.pathname.replace(/^\/lineage(?=\/)/, '');
    if (pathname.startsWith('/lineage-service/')) {
      if (req.method !== 'GET' && !(req.method === 'POST' && readPosts.has(pathname.split('/').at(-1)))) {
        res.writeHead(403); res.end('Read-only test proxy'); return;
      }
      const chunks = []; for await (const chunk of req) chunks.push(chunk);
      const response = await fetch((process.env.LINEAGE_TEST_API || 'http://127.0.0.1:8770') + pathname + url.search, {
        method: req.method, headers: { 'Content-Type': 'application/json' },
        body: req.method === 'POST' ? Buffer.concat(chunks) : undefined,
      });
      res.writeHead(response.status, Object.fromEntries([...response.headers].filter(([key]) =>
        ['content-type', 'x-lineage-epoch', 'x-lineage-revision'].includes(key))));
      res.end(Buffer.from(await response.arrayBuffer())); return;
    }
    const file = path.resolve(dist, '.' + (pathname.endsWith('/') ? pathname + 'index.html' : pathname));
    if (!file.startsWith(dist + path.sep)) { res.writeHead(403); res.end(); return; }
    const content = await fs.readFile(file);
    res.setHeader('Content-Type', ({ '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css' })[path.extname(file)] || 'application/octet-stream');
    res.end(content);
  } catch (error) { res.writeHead(404); res.end(error.message); }
});
const table = (id = 'table:S.T', name = 'T') => ({ id, type: 'table', name, qualified_name: 'S.' + name,
  application: 'APP', schema: 'S', namespace: 'S', defined: true, field_count: 1,
  defined_lines: ['east'], referenced_lines: [], upstream_count: 1, downstream_count: 0 });
const field = { ...table('column:S.T.ID', 'ID'), type: 'column', parent_id: 'table:S.T', qualified_name: 'S.T.ID' };
const paged = (items, total = items.length, offset = 0, limit = 40) => ({ items, total, offset, limit });
function resolution(params) {
  const missing = params.tableEnName === 'MISSING', ambiguous = params.tableEnName === 'SAME' && !params.nodeId;
  const limit = 50, offset = (Number(params.begNum || 1) - 1) * Number(params.fetchNum || limit);
  const items = missing ? [] : ambiguous
    ? Array.from({ length: Math.min(50, 51 - offset) }, (_, i) => table('table:S.T' + (offset + i), 'T' + (offset + i)))
    : [table(params.nodeId || 'table:S.T')];
  return { ...paged(items, ambiguous ? 51 : items.length, offset, limit),
    status: missing ? 'not_found' : ambiguous ? 'ambiguous' : 'unique', selected: ambiguous || missing ? null : items[0] };
}
async function fixtures(page, calls, scenario = {}) {
  await page.route('**/lineage-service/**', async route => {
    const req = route.request(), url = new URL(req.url()), endpoint = url.pathname.split('/').at(-1);
    const params = req.method() === 'POST' ? req.postDataJSON() : Object.fromEntries(url.searchParams);
    calls.push({ endpoint, method: req.method(), params });
    let result;
    if (endpoint === 'stats') result = { documents: 81, tables: 81, columns: 81, relations: 80,
      external_tables: 0, external_columns: 0, namespaces: ['S'], issues: 0, issue_counts: {} };
    else if (endpoint === 'lines') result = { items: [{ id: 'east', name: 'EAST', tables: 81 }] };
    else if (endpoint === 'metadata') result = { enabled: true, version: 1, applications: { APP: ['S'] } };
    else if (endpoint === 'applications') result = ['APP'];
    else if (endpoint === 'import-limits') result = { max_files: 5000, max_batch_bytes: 536870912, max_file_bytes: 67108864 };
    else if (endpoint === 'nodes') {
      const limit = Number(params.fetchNum || 40), offset = (Number(params.begNum || 1) - 1) * limit;
      if (params.q === 'SLOW') await new Promise(resolve => setTimeout(resolve, 650));
      const items = params.kind === 'column' ? [field] : params.q ? [table('table:S.' + params.q, params.q)]
        : Array.from({ length: Math.min(limit, 81 - offset) }, (_, i) => table('table:S.T' + (offset + i), 'T' + (offset + i)));
      result = paged(items, params.q || params.kind === 'column' ? 1 : 81, offset, limit);
    } else if (endpoint === 'graph' || endpoint === 'business-lineage') {
      const selected = params.id.startsWith('column:') ? field : table(params.id), source = { ...table('table:S.SOURCE', 'SOURCE'), chinese_name: '来源表' };
      result = { root: selected.id, nodes: [{ ...source, distance: -1 }, { ...selected, distance: 0 }],
        edges: [{ id: 'e1', source: source.id, target: selected.id, evidence_count: 1 }],
        reasons: [], depth: Number(params.depth || 1), direction: params.direction || 'both',
        ...(params.tag ? { business_tag: params.tag, business_summary: { evidence_count: 0 } } : {}) };
      if (scenario.largeGraph && endpoint === 'graph') {
        const expansion = params.id === source.id && Number(params.depth) === 1;
        const candidates = expansion
          ? [source, ...Array.from({ length: 450 }, (_, i) => table('table:S.EXTRA' + i, 'EXTRA' + i))]
          : [selected, source, ...Array.from({ length: 299 }, (_, i) => table('table:S.N' + i, 'N' + i))];
        const limit = Number(params.maxNodes || 300), nodes = candidates.slice(0, limit);
        result = { ...result, nodes: nodes.map((node, i) => ({ ...node, distance: i ? -1 : 0 })),
          edges: nodes.slice(1).map(node => ({ id: node.id + '->' + selected.id, source: node.id, target: selected.id, evidence_count: 1 })),
          truncated: candidates.length > limit, reasons: candidates.length > limit ? ['node_limit'] : [] };
      }
    } else if (endpoint === 'node') result = table(params.id);
    else if (endpoint === 'business-tags') result = paged([{ name: '贷款', branch_count: 1, evidence_count: 0 }]);
    else if (endpoint === 'document-files') result = { ...paged([{ dataset_id: 'east:one', filename: 'one.json', script_name: 'one.sql', line: 'east', application: 'APP', schema: 'S' }], 1, 0, 30), all_total: 1 };
    else if (endpoint === 'summary') result = { resolution: resolution(params), data: { has_lineage: true, upstream_count: 2, downstream_count: 1, direct_relation_count: 3 } };
    else if (endpoint === 'resolve') result = resolution(params);
    else if (endpoint === 'evidence') result = { ...paged([]), direct_upstream: 0, direct_downstream: 0, internal: 0 };
    else if (['definitions', 'business-branches', 'business-label-evidence', 'issues'].includes(endpoint)) result = paged([]);
    else throw new Error('Unexpected fixture request: ' + req.method() + ' ' + url);
    await route.fulfill({ contentType: 'application/json', body: JSON.stringify({ code: '0', msg: 'success', result }) });
  });
}
async function noError(page) {
  assert.equal(await page.locator('#notice').evaluate(node => !node.hidden && node.classList.contains('error') ? node.textContent : ''), '');
}
async function assertLocated(page, id) {
  await page.waitForFunction(id => document.querySelector('.graph-node.located')?.dataset.nodeId === id, id);
  const node = await page.locator('.graph-node.located').boundingBox(), canvas = await page.locator('#graph').boundingBox();
  assert.ok(Math.abs(node.x + node.width / 2 - canvas.x - canvas.width / 2) < 3);
  assert.ok(Math.abs(node.y + node.height / 2 - canvas.y - canvas.height / 2) < 3);
  assert.ok(node.width >= 180 && node.width <= 350, 'Located node should be readable');
  const panel = await page.locator('.graph-panel').boundingBox();
  assert.ok(node.y >= panel.y && node.y + node.height <= panel.y + panel.height, 'Located node must be within the visible panel');
}

(async () => {
  await fs.mkdir(out, { recursive: true });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const origin = 'http://127.0.0.1:' + server.address().port;
  const browser = await chromium.launch({ headless: true, ...(process.env.LINEAGE_BROWSER_PATH ? { executablePath: process.env.LINEAGE_BROWSER_PATH } : {}) });
  try {
    const context = await browser.newContext({ viewport: { width: 1500, height: 1000 } });
    context.on('page', page => {
      page.on('pageerror', error => errors.push(error.message));
      page.on('request', request => { if (!request.url().startsWith(origin)) externalRequests.push(request.url()); });
    });
    const page = await context.newPage(), calls = [];
    await fixtures(page, calls);
    await page.goto(origin + '/lineage/index.html', { waitUntil: 'networkidle' });
    assert.equal(await page.locator('#stat-documents').textContent(), '81');
    assert.equal(await page.locator('#node-list .catalog-node').count(), 40);
    await page.locator('#search-next').click();
    await page.waitForFunction(() => document.querySelector('#search-page').textContent.includes('2 / 3'));
    assert.ok(calls.some(call => call.endpoint === 'nodes' && call.method === 'POST' && call.params.begNum === 2));
    await page.locator('#search').fill('SLOW');
    await page.waitForRequest(request => request.url().endsWith('/nodes') && request.postDataJSON()?.q === 'SLOW');
    await page.locator('#search').fill('FAST');
    await page.waitForTimeout(1000);
    assert.match(await page.locator('#node-list').textContent(), /FAST/);
    assert.doesNotMatch(await page.locator('#node-list').textContent(), /SLOW/);
    checks.push('Vue search, POST pagination and stale search response isolation');
    await page.locator('#node-list .catalog-node').first().click();
    await page.locator('.field-button').first().waitFor();
    await page.locator('#depth').selectOption('3');
    await page.waitForFunction(() => document.querySelector('#graph-status .graph-range')?.textContent.includes('3 层'));
    await page.locator('#constants').check();
    await page.waitForTimeout(100);
    const view = await page.locator('#graph').getAttribute('viewBox');
    await page.locator('#zoom-in').click();
    assert.notEqual(await page.locator('#graph').getAttribute('viewBox'), view);
    await page.locator('#graph-limit').selectOption('500');
    await page.locator('.field-button').first().click();
    await page.waitForFunction(() => !document.querySelector('#business-open').disabled);
    await page.locator('#business-open').click();
    await page.locator('.business-item').first().click();
    await page.waitForFunction(() => document.querySelector('#business-open').textContent === '贷款');
    assert.ok(calls.some(call => call.endpoint === 'business-lineage' && call.params.maxNodes === '500' && call.params.maxEdges === '2500'));
    assert.equal(await page.locator('[data-trace="both"]').isVisible(), false);
    await page.locator('#business-clear').click();
    await page.locator('[data-trace="both"]').waitFor();
    await noError(page);
    checks.push('Graph depth, constants, zoom and field business selection/clear');
    await page.locator('#stats-open').click();
    assert.equal(await page.locator('#stats-dialog').evaluate(node => node.open), true);
    await page.locator('[data-close="stats-dialog"]').click();
    await page.locator('#import-open').click();
    await page.locator('#import-line').selectOption('APP');
    await page.locator('#file-input').setInputFiles({ name: 'fixture.json', mimeType: 'application/json', buffer: Buffer.from('{}') });
    assert.match(await page.locator('#file-count').textContent(), /1 份 JSON/);
    assert.equal(await page.locator('#import-files').isEnabled(), true);
    await page.locator('#file-input').setInputFiles([
      { name: 'empty.json', mimeType: 'application/json', buffer: Buffer.alloc(0) },
      { name: 'valid.json', mimeType: 'application/json', buffer: Buffer.from('{}') },
    ]);
    assert.match(await page.locator('#file-count').textContent(), /2 份 JSON/);
    assert.match(await page.locator('#file-count').textContent(), /空文件 1 份，将自动跳过/);
    assert.equal(await page.locator('#import-files').isEnabled(), true);
    assert.equal(await page.locator('#validate-files').isEnabled(), true);
    await page.locator('#file-input').setInputFiles({ name: 'only-empty.json', mimeType: 'application/json', buffer: Buffer.alloc(0) });
    assert.equal(await page.locator('#import-files').isEnabled(), true);
    await page.locator('[data-close="import-dialog"]').click();
    await page.locator('#files-open').click();
    await page.locator('#files-items tr').first().waitFor();
    await page.locator('#files-page-select').check();
    assert.match(await page.locator('#files-selected').textContent(), /1 份/);
    await page.locator('[data-close="files-dialog"]').click();
    checks.push('Vue dialogs, file selection and document selection without submitting writes');
    await page.screenshot({ path: path.join(out, 'production-main.png'), fullPage: true });
    const summaryCallStart = calls.length;
    await page.goto(origin + '/lineage/asset-preview.html?table_name=SAME', { waitUntil: 'networkidle' });
    assert.equal(await page.locator('.asset-candidate').count(), 50);
    await page.locator('.asset-pager button').last().click();
    await page.waitForFunction(() => document.querySelectorAll('.asset-candidate').length === 1);
    await page.locator('.asset-candidate').click();
    await page.locator('#asset-open').waitFor();
    const summaryCalls = calls.slice(summaryCallStart).filter(call => ['resolve', 'summary'].includes(call.endpoint));
    assert.deepEqual(summaryCalls.map(call => call.endpoint), ['summary', 'summary', 'summary']);
    assert.deepEqual(summaryCalls.map(call => call.params.begNum), [1, 2, 1]);
    assert.ok(summaryCalls.every(call => call.params.fetchNum === 50));
    assert.equal(summaryCalls.at(-1).params.nodeId, 'table:S.T50');
    assert.match(await page.locator('#asset-open').getAttribute('href'), /\/lineage\/index\.html\?embed=1/);
    await page.locator('#asset-open').click();
    await page.waitForFunction(() => document.querySelector('#graph-empty')?.hidden === true);
    for (const selector of ['.topbar', '.business-bar', 'footer']) assert.equal(await page.locator(selector).isVisible(), false);
    assert.equal(await page.locator('#asset-back').isVisible(), true);
    await noError(page);
    await page.screenshot({ path: path.join(out, 'production-embedded.png'), fullPage: true });
    checks.push('Nested-path assets, ambiguous asset pagination, summary and embedded return link');
    await page.goto(origin + '/lineage/index.html?embed=1&table_name=MISSING&return_url=https://example.com', { waitUntil: 'networkidle' });
    assert.match(await page.locator('#asset-entry').textContent(), /未找到/);
    assert.equal(await page.locator('#asset-back').isVisible(), false);
    await page.goto(origin + '/lineage/index.html?embed=1', { waitUntil: 'networkidle' });
    assert.match(await page.locator('#asset-entry').textContent(), /table_name/);
    checks.push('Missing asset identity, missing table and external return URL rejection');
    const limitsPage = await context.newPage(), limitCalls = [];
    await fixtures(limitsPage, limitCalls, { largeGraph: true });
    await limitsPage.goto(origin + '/lineage/index.html', { waitUntil: 'networkidle' });
    await limitsPage.waitForFunction(() => document.querySelectorAll('.graph-node').length === 300);
    assert.match(await limitsPage.locator('#graph-limit-notice').textContent(), /还有节点未展示/);
    assert.match(await limitsPage.locator('#graph-status').textContent(), /未显示不代表没有关系/);
    assert.equal(await limitsPage.locator('#graph-status').count(), 1);
    assert.equal(await limitsPage.locator('#graph-status #graph-limit-notice').count(), 1);
    assert.equal(await limitsPage.locator('.canvas-wrap ~ #graph-status').count(), 0);
    assert.equal(await limitsPage.locator('.graph-result-state').textContent(), '数量受限');
    assert.match(await limitsPage.locator('#graph-limit-notice').textContent(), /选择 500／800／1000 个节点，切换后自动重新查询/);
    await limitsPage.locator('.graph-panel').screenshot({ path: path.join(out, 'graph-limit-300.png') });
    const originalTitle = await limitsPage.locator('#graph-title').textContent(), callsBeforeFind = limitCalls.length;
    await limitsPage.locator('#graph-find').fill('来源表');
    await limitsPage.locator('.graph-find-result').click();
    await assertLocated(limitsPage, 'table:S.SOURCE');
    assert.equal(limitCalls.length, callsBeforeFind, 'Finding and locating nodes must make no API requests');
    assert.equal(await limitsPage.locator('#graph-title').textContent(), originalTitle);
    assert.equal(await limitsPage.locator('.graph-node').count(), 300);
    await limitsPage.locator('#graph-find-clear').click();
    assert.equal(await limitsPage.locator('.graph-node.located').count(), 0);
    await limitsPage.locator('#graph-find').fill('S.N');
    assert.equal(await limitsPage.locator('.graph-find-result').count(), 20);
    const secondId = await limitsPage.locator('.graph-find-result').nth(1).getAttribute('data-node-id');
    await limitsPage.locator('#graph-find').press('ArrowDown');
    await limitsPage.locator('#graph-find').press('Enter');
    await assertLocated(limitsPage, secondId);
    await limitsPage.locator('#graph-find').fill('S.N298');
    assert.match(await limitsPage.locator('#graph-find-empty').textContent(), /当前图中未找到.*调整显示上限.*不代表/);
    await limitsPage.locator('#graph-find').press('Escape');
    assert.equal(await limitsPage.locator('.graph-find-dropdown').count(), 0);
    await limitsPage.locator('#graph-limit').selectOption('500');
    await limitsPage.waitForFunction(() => document.querySelectorAll('.graph-node').length === 301 && !document.querySelector('#graph-limit-notice'));
    assert.ok(limitCalls.some(call => call.endpoint === 'graph' && call.params.maxNodes === '500' && call.params.maxEdges === '2500'));
    assert.equal(await limitsPage.locator('#graph-find').inputValue(), 'S.N298');
    assert.equal(await limitsPage.locator('.graph-node.located').count(), 0);
    await limitsPage.locator('#graph-find').focus();
    await limitsPage.locator('#graph-find').press('Enter');
    await assertLocated(limitsPage, 'table:S.N298');
    await limitsPage.locator('#graph-find-clear').click();
    await limitsPage.locator('.graph-node[data-node-id="table:S.SOURCE"]').dispatchEvent('dblclick');
    await limitsPage.waitForFunction(() => document.querySelectorAll('.graph-node').length === 500);
    assert.match(await limitsPage.locator('#graph-limit-notice').textContent(), /还有节点未展示/);
    assert.match(await limitsPage.locator('.graph-range').textContent(), /初始追踪.*已展开相邻关系/);
    assert.match(await limitsPage.locator('#graph-limit-notice').textContent(), /选择 800／1000 个节点/);
    assert.ok(limitCalls.some(call => call.endpoint === 'graph' && call.params.id === 'table:S.SOURCE' && call.params.depth === '1' && call.params.maxNodes === '500' && call.params.maxEdges === '2500'));
    for (const [maxNodes, maxEdges] of [['800', '4000'], ['1000', '5000']]) {
      await limitsPage.locator('#graph-limit').selectOption(maxNodes);
      await limitsPage.waitForFunction(() => document.querySelectorAll('.graph-node').length === 301 && !document.querySelector('#graph-limit-notice'));
      assert.ok(limitCalls.some(call => call.endpoint === 'graph' && call.params.maxNodes === maxNodes && call.params.maxEdges === maxEdges));
      await limitsPage.locator('.graph-node[data-node-id="table:S.SOURCE"]').dispatchEvent('dblclick');
      await limitsPage.waitForFunction(() => document.querySelectorAll('.graph-node').length === 751);
      assert.equal(await limitsPage.locator('#graph-limit-notice').count(), 0);
      assert.equal(await limitsPage.locator('.graph-result-state').textContent(), '当前范围已完整显示');
      assert.ok(limitCalls.some(call => call.endpoint === 'graph' && call.params.id === 'table:S.SOURCE' && call.params.depth === '1' && call.params.maxNodes === maxNodes && call.params.maxEdges === maxEdges));
    }
    await limitsPage.setViewportSize({ width: 1000, height: 900 });
    await limitsPage.locator('#graph-find').fill('S.N');
    const finderBox = await limitsPage.locator('.graph-find-dropdown').boundingBox(), panelBox = await limitsPage.locator('.graph-panel').boundingBox();
    assert.ok(finderBox.x >= panelBox.x && finderBox.x + finderBox.width <= panelBox.x + panelBox.width);
    assert.ok(finderBox.y + finderBox.height <= panelBox.y + panelBox.height);
    for (let i = 0; i < 8; i++) await limitsPage.locator('#graph-find').press('ArrowDown');
    const activeId = await limitsPage.locator('.graph-find-result[aria-selected="true"]').getAttribute('data-node-id');
    const optionBox = await limitsPage.locator('.graph-find-result[aria-selected="true"]').boundingBox();
    assert.ok(optionBox.y >= finderBox.y && optionBox.y + optionBox.height <= finderBox.y + finderBox.height);
    await limitsPage.locator('#graph-find').press('Enter');
    await assertLocated(limitsPage, activeId);
    await noError(limitsPage);
    checks.push('Display limits: visible truncation, paired API budgets, 500/800/1000-node expansion and clearing stale notices');
    checks.push('Local graph finder: Chinese lookup, keyboard selection, readable centered highlight, no API calls, clear and refreshed snapshot');
    await limitsPage.close();
    if (process.argv.includes('--graph-limits-live')) {
      const live = await context.newPage();
      await live.goto(origin + '/lineage/index.html', { waitUntil: 'networkidle' });
      async function selectTable(name) {
        const response = live.waitForResponse(response => response.url().endsWith('/nodes') && response.request().postDataJSON()?.q === name);
        await live.locator('#search').fill(name); await response;
        await live.waitForFunction(() => document.querySelectorAll('#node-list .catalog-node').length === 1);
        const graphResponse = live.waitForResponse(response => new URL(response.url()).pathname.endsWith('/graph') && new URL(response.url()).searchParams.get('id') === 'table:' + name);
        await live.locator('#node-list .catalog-node').first().click();
        const data = (await (await graphResponse).json()).result;
        await live.waitForFunction(name => document.querySelector('#graph-title').textContent.includes(name), name);
        return data;
      }
      await selectTable('BDSP_EDW.BD_ODS_KHMC');
      const khmcResponse = live.waitForResponse(response => new URL(response.url()).pathname.endsWith('/graph') && new URL(response.url()).searchParams.get('depth') === '15');
      await live.locator('#depth').selectOption('15');
      const khmc = (await (await khmcResponse).json()).result;
      assert.ok(khmc.nodes.some(node => node.id === 'table:YBT.T_EAST_YBT_GWXXB'));
      const small = await selectTable('YBT.T_EAST_YBT_GWXXB');
      await live.locator('#graph-limit-notice').waitFor();
      assert.equal(small.nodes.length, 300); assert.ok(small.reasons.includes('node_limit'));
      await live.locator('.graph-panel').screenshot({ path: path.join(out, 'live-gwxxb-300.png') });
      await live.locator('#graph-find').fill('BDSP_EDW.BD_ODS_KHMC');
      assert.match(await live.locator('#graph-find-empty').textContent(), /当前图中未找到/);
      const started = Date.now();
      const largeResponse = live.waitForResponse(response => new URL(response.url()).pathname.endsWith('/graph') && new URL(response.url()).searchParams.get('maxNodes') === '1000');
      await live.locator('#graph-limit').selectOption('1000');
      const response = await largeResponse, large = (await response.json()).result;
      await live.waitForFunction(count => document.querySelectorAll('.graph-node').length === count && !document.querySelector('#graph-limit-notice'), large.nodes.length);
      for (const id of ['table:BDSP_EDW.BD_ODS_KHMC', 'table:BDSP_EDW.S02_TBOND_ACCT_INFO_RGLTY', 'table:GSIS_STAT.STD_NBZZHXXB']) assert.ok(large.nodes.some(node => node.id === id), id);
      assert.equal(large.truncated, false);
      graphLimitProof.push({ table: 'YBT.T_EAST_YBT_GWXXB', small: { nodes: small.nodes.length, edges: small.edges.length, reasons: small.reasons },
        large: { nodes: large.nodes.length, edges: large.edges.length, truncated: large.truncated, query_and_render_ms: Date.now() - started },
        revision: response.headers()['x-lineage-revision'], restored_khmc_chain: true });
      const beforeZoom = await live.locator('#graph').getAttribute('viewBox');
      await live.locator('#zoom-in').click();
      assert.notEqual(await live.locator('#graph').getAttribute('viewBox'), beforeZoom);
      await live.locator('#fit').click();
      await live.locator('.graph-panel').screenshot({ path: path.join(out, 'live-gwxxb-1000.png') });
      await live.waitForLoadState('networkidle');
      const findRequests = [];
      live.on('request', request => { if (request.url().includes('/lineage-service/')) findRequests.push(request.url()); });
      await live.locator('#graph-find').focus();
      await live.locator('.graph-find-result').click();
      await assertLocated(live, 'table:BDSP_EDW.BD_ODS_KHMC');
      assert.match(await live.locator('#graph-title').textContent(), /T_EAST_YBT_GWXXB/);
      assert.equal(await live.locator('.graph-node').count(), 769);
      assert.equal(await live.locator('.graph-edge').count(), 1438);
      assert.deepEqual(findRequests, []);
      await live.locator('.graph-panel').screenshot({ path: path.join(out, 'live-khmc-located.png') });
      graphLimitProof.push({ graph_find: 'BDSP_EDW.BD_ODS_KHMC', centered: true, root_unchanged: true, api_requests: findRequests.length });
      await noError(live); await live.close();
      checks.push('Read-only real tables: 300-node truncation, 1000-node completion, restored KHMC chain and large-graph zoom');
    }
    if (process.argv.includes('--live')) {
      const live = await context.newPage();
      await live.goto(origin + '/lineage/index.html', { waitUntil: 'networkidle' });
      await live.locator('#node-list .catalog-node').first().waitFor(); await noError(live);
      assert.ok(Number((await live.locator('#stat-documents').textContent()).replaceAll(',', '')) > 0);
      await live.locator('#search').fill(liveTable); await live.waitForTimeout(500);
      await live.locator('#node-list .catalog-node').first().click();
      await live.waitForLoadState('networkidle'); await noError(live);
      await live.locator('#files-open').click(); await live.locator('#files-items tr').first().waitFor();
      await live.locator('#files-select-all').click();
      await live.waitForFunction(() => !document.querySelector('#files-select-all').disabled);
      assert.doesNotMatch(await live.locator('#files-selected').textContent(), /已选择 0 份/);
      await live.screenshot({ path: path.join(out, 'live-main.png'), fullPage: true });
      await live.goto(origin + '/lineage/asset-preview.html?table_name=' + encodeURIComponent(liveTable), { waitUntil: 'networkidle' });
      await live.locator('#asset-open').click();
      await live.waitForFunction(() => document.querySelector('#graph-empty')?.hidden === true);
      await live.waitForLoadState('networkidle'); await noError(live);
      await live.screenshot({ path: path.join(out, 'live-embedded.png'), fullPage: true });
      checks.push('Read-only Java API: statistics/search/graph/documents/select-all/asset navigation');
    }
    assert.deepEqual(errors, []); assert.deepEqual(externalRequests, []);
    const report = { status: 'passed', checks, errors, externalRequests, graphLimitProof, database_writes: false };
    await fs.writeFile(path.join(out, 'vue-browser.json'), JSON.stringify(report, null, 2));
    console.log(JSON.stringify(report));
  } finally { await browser.close(); }
})().catch(error => { console.error(error); process.exitCode = 1; }).finally(() => server.close());
