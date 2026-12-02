// Capture the actual Vue build with isolated example responses and numbered DOM overlays.
// No business service, database, login session or production write is used.
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const path = require('node:path');
const http = require('node:http');
const { chromium } = require('../frontend/node_modules/playwright');
const root = path.resolve(__dirname, '..');
const dist = path.join(root, 'frontend/dist');
const out = path.join(root, 'docs/images/intranet-api-guide');
const calls = [], errors = [], captures = [];
const table = (id = 'table:YBT.T_ORG', name = 'T_ORG', chineseName = '机构信息表') => ({ id, name, chineseName,
  type: 'table', qualifiedName: 'YBT.' + name, application: 'FSIS', schema: 'YBT', namespace: 'YBT',
  defined: true, fieldCount: 2, definedLines: ['ybt'], referencedLines: [], upstreamCount: 1, downstreamCount: 0 });
const fields = ['ORG_ID', 'ORG_NAME'].map((name, index) => ({ ...table('column:YBT.T_ORG.' + name, name, index ? '机构名称' : '机构编号'),
  type: 'column', parentId: 'table:YBT.T_ORG', qualifiedName: 'YBT.T_ORG.' + name, tableChineseName: '机构信息表' }));
const pageOf = (list, size = 50, total = list.length) => ({ list, totalNum: total, pageNum: 1, pageSize: size, size: list.length, pages: Math.ceil(total / size) });
const resolution = params => {
  const ambiguous = params.tableEnName === 'SAME' && !params.nodeId;
  const list = ambiguous ? [table(), { ...table('table:STD.T_ORG'), schema: 'STD', qualifiedName: 'STD.T_ORG' }] : [table(params.nodeId || undefined)];
  return { status: ambiguous ? 'ambiguous' : 'unique', selected: ambiguous ? null : list[0], page: pageOf(list, 50) };
};
let session, job = 0;
const jobs = new Map();
const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url, 'http://localhost');
    if (url.pathname === '/favicon.ico') { res.statusCode = 204; res.end(); return; }
    const file = path.resolve(dist, '.' + url.pathname.replace(/^\/lineage/, ''));
    if (!file.startsWith(dist + path.sep)) throw new Error('Invalid static path');
    res.setHeader('Content-Type', ({ '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css' })[path.extname(file)] || 'application/octet-stream');
    res.end(await fs.readFile(file));
  } catch (error) { errors.push(error.message); res.statusCode = 404; res.end(error.message); }
});
async function fixtures(page) {
  page.on('pageerror', error => errors.push(error.message));
  await page.route('**/lineage-service/**', async route => {
    try {
      const req = route.request(), url = new URL(req.url());
      const endpoint = url.pathname.replace(/^\/api\/lineage\//, '');
      const body = req.headers()['content-type']?.includes('application/json') ? req.postDataJSON() : null;
      const params = body || Object.fromEntries(url.searchParams);
      calls.push({ endpoint, method: req.method(), params });
      let result;
      if (endpoint === 'asset-lineage/summary') result = { resolution: resolution(params), data: { table: table(), hasLineage: true, upstreamCount: 1, downstreamCount: 0, directRelationCount: 1 } };
      else if (endpoint === 'asset-lineage/resolve') result = resolution(params);
      else if (endpoint === 'stats') result = { documents: 12, tables: 2, columns: 4, relations: 2, issues: 0, externalTables: 0, externalColumns: 0, namespaces: ['YBT'], issueCounts: {} };
      else if (endpoint === 'lines') result = { items: [{ id: 'ybt', name: '一表通', tables: 2 }] };
      else if (endpoint === 'nodes') result = pageOf(params.kind === 'column' ? fields : [table()], Number(params.fetchNum || 50));
      else if (endpoint === 'node') result = fields.find(field => field.id === params.id) || table(params.id);
      else if (['graph', 'business-lineage'].includes(endpoint)) {
        const target = fields.find(field => field.id === params.id) || table(params.id);
        const source = target.type === 'column' ? { ...fields[0], id: 'column:YBT.S_ORG.ORG_ID', qualifiedName: 'YBT.S_ORG.ORG_ID', chineseName: '来源机构编号' }
          : table('table:YBT.S_ORG', 'S_ORG', '机构来源表');
        result = { root: target.id, nodes: [{ ...source, distance: -1 }, { ...target, distance: 0 }],
          edges: [{ id: 'example-edge', source: source.id, target: target.id, evidenceCount: 1 }],
          depth: Number(params.depth || 1), direction: params.direction || 'both', reasons: [],
          ...(params.tag ? { businessTag: params.tag, businessSummary: { branchCount: 2, evidenceCount: 1 } } : {}) };
      } else if (endpoint === 'business-tags') result = { page: pageOf([{ name: '机构管理', branchCount: 2, evidenceCount: 1 }, { name: '客户管理', branchCount: 1, evidenceCount: 1 }]), root: fields[0].id };
      else if (endpoint === 'evidence') result = { page: pageOf([], Number(params.fetchNum)), directUpstream: 1, directDownstream: 0, internal: 0, unfilteredTotal: 0 };
      else if (endpoint === 'definitions') result = { page: pageOf([], Number(params.fetchNum)), unfilteredTotal: 0 };
      else if (endpoint === 'catalogs/metadata') result = { enabled: true, version: 5, applications: { FSIS: ['YBT', 'STD'] }, tableCount: 2, columnCount: 4 };
      else if (endpoint === 'catalogs/applications') result = ['FSIS'];
      else if (endpoint === 'import-limits') result = { maxFiles: 5000, maxBatchBytes: 536870912, maxFileBytes: 67108864 };
      else if (endpoint === 'import-sessions') {
        session = { id: 'example-session', status: 'uploading', application: 'FSIS', catalogVersion: 5,
          files: params.documents.map((file, index) => ({ ...file, index, uploaded: false })), total: params.documents.length,
          totalBytes: params.documents.reduce((sum, file) => sum + file.size, 0), uploaded: 0, uploadedBytes: 0 };
        result = session;
      } else if (/import-sessions\/example-session\/files\/\d+$/.test(endpoint)) {
        const index = Number(endpoint.split('/').at(-1)); session.files[index].uploaded = true;
        result = { index, uploaded: true, sha256: 'example-hash' };
      } else if (endpoint === 'import-sessions/example-session') result = session;
      else if (endpoint.endsWith('/submit')) {
        const id = 'example-job-' + ++job, dryRun = url.searchParams.get('dryRun') === 'true';
        const conflict = dryRun && !params.decisions?.length;
        jobs.set(id, { id, status: 'succeeded', phase: 'complete', dryRun,
          result: { added: 0, updated: 1, skippedEmpty: 1, skippedEmptyFiles: ['empty.json'], inputCount: 2, graphRebuilt: !dryRun,
            issues: conflict ? [{ code: 'IMPORT_NAME_CONFLICT', severity: 'warning', data: { files: [{ filename: 'org.json', incoming_hash: 'incoming-example', derivations: 2,
              candidates: [{ id: 'old-document', hash: 'old-hash', filename: 'org.json', derivations: 1, added_targets: 1, removed_targets: 0, modified_targets: 1, script_name: 'org.sql' }] }] } }] : [] } });
        result = { id, existing: false };
      } else if (endpoint.startsWith('import-jobs/')) result = jobs.get(endpoint.split('/').at(-1));
      else throw new Error('Unexpected fixture request: ' + req.method() + ' ' + endpoint);
      await route.fulfill({ contentType: 'application/json', body: JSON.stringify({ code: '0', msg: 'success', result }) });
    } catch (error) { errors.push(error.message); await route.fulfill({ status: 500, body: error.message }); }
  });
}
async function capture(page, name, title, marks, scope) {
  await page.evaluate(({ marks, scope }) => {
    document.querySelectorAll('[data-api-guide]').forEach(node => node.remove());
    const host = scope ? document.querySelector(scope) : document.body;
    for (const mark of marks) {
      const element = document.querySelector(mark.selector);
      if (!element || !element.getClientRects().length) throw new Error('Missing callout target: ' + mark.selector);
      const rect = element.getBoundingClientRect(), parent = host.getBoundingClientRect();
      const box = document.createElement('div'); box.dataset.apiGuide = 'true';
      const x = rect.left - (scope ? parent.left + host.clientLeft : 0) + (scope ? host.scrollLeft : scrollX);
      const y = rect.top - (scope ? parent.top + host.clientTop : 0) + (scope ? host.scrollTop : scrollY);
      if (scope) host.style.position = 'relative';
      box.style.cssText = `position:absolute;pointer-events:none;z-index:99999;left:${x - 3}px;top:${y - 3}px;width:${rect.width + 6}px;height:${rect.height + 6}px;border:2px solid #bb2540;border-radius:4px;box-sizing:border-box;`;
      const badge = document.createElement('span'); badge.textContent = mark.id;
      badge.style.cssText = `position:absolute;left:${mark.dx || 0}px;top:-17px;padding:2px 7px;background:#bb2540;color:white;border:2px solid white;border-radius:4px;font:bold 13px Arial;line-height:18px;white-space:nowrap;`;
      box.append(badge); host.append(box);
    }
  }, { marks, scope });
  const target = scope ? page.locator(scope) : page;
  await target.screenshot({ path: path.join(out, name + '.png'), ...(scope ? {} : { fullPage: true }) });
  captures.push({ file: name + '.png', title, callouts: marks.map(({ id, selector }) => ({ id, selector })) });
  await page.evaluate(() => document.querySelectorAll('[data-api-guide]').forEach(node => node.remove()));
}
(async () => {
  await fs.mkdir(out, { recursive: true });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  let browser;
  try {
    browser = await chromium.launch({ headless: true, ...(process.env.LINEAGE_BROWSER_PATH ? { executablePath: process.env.LINEAGE_BROWSER_PATH } : {}) });
    const context = await browser.newContext({ viewport: { width: 1440, height: 1040 } });
    const page = await context.newPage(); await fixtures(page);
    const origin = 'http://127.0.0.1:' + server.address().port;
    await page.goto(origin + '/lineage/asset-preview.html?table_name=T_ORG', { waitUntil: 'networkidle' });
    await capture(page, '01-asset-summary', '资产摘要', [{ id: 'A1', selector: '#asset-summary-counts' }, { id: 'A2', selector: '#asset-open' }], '#asset-summary');
    await page.goto(origin + '/lineage/asset-preview.html?table_name=SAME', { waitUntil: 'networkidle' });
    await capture(page, '02-asset-candidates', '同名候选', [{ id: 'B1', selector: '.asset-candidate' }, { id: 'B2', selector: '.asset-pager' }], '#asset-summary');
    await page.goto(origin + '/lineage/index.html?embed=1&table_name=T_ORG', { waitUntil: 'networkidle' });
    await page.locator('.field-button').first().waitFor();
    await capture(page, '03-lineage-viewer', '资产血缘与字段入口', [
      { id: 'C1', selector: '.graph-toolbar' }, { id: 'C2', selector: '#graph' },
      { id: 'C3', selector: '.field-search' }, { id: 'C4', selector: '.field-button' },
      { id: 'C5', selector: '.graph-finder' }, { id: 'C6', selector: '.canvas-controls' },
      { id: 'C7', selector: '.evidence-search' }, { id: 'C8', selector: '.definition-search' },
    ]);
    // The current embedded mode hides business selection; capture the actual full-viewer dialog separately.
    // Capture only the existing dialog; the embedded page intentionally has no business menu.
    await page.goto(origin + '/lineage/index.html', { waitUntil: 'networkidle' });
    await page.locator('#node-list .catalog-node').first().click();
    await page.locator('.field-button').first().click();
    await page.waitForFunction(() => !document.querySelector('#business-open').disabled);
    await page.locator('#business-open').click(); await page.locator('.business-item').first().waitFor();
    await capture(page, '04-business-selection', '字段业务选择', [
      { id: 'D1', selector: '#business-search' }, { id: 'D2', selector: '.business-item' }, { id: 'D3', selector: '#business-dialog .pager' },
    ], '#business-dialog');
    await page.goto(origin + '/lineage/json-import.html', { waitUntil: 'networkidle' });
    await page.locator('#import-line:not([disabled])').waitFor();
    await page.locator('#import-line').selectOption('FSIS');
    await page.locator('#file-input').setInputFiles([
      { name: 'org.json', mimeType: 'application/json', buffer: Buffer.from('{"example":true}') },
      { name: 'empty.json', mimeType: 'application/json', buffer: Buffer.alloc(0) },
    ]);
    await capture(page, '05-json-import', '独立 JSON 导入', [
      { id: 'E1', selector: '.import-line-label' }, { id: 'E2', selector: '#import-refresh-metadata' },
      { id: 'E3', selector: '.file-actions' }, { id: 'E4', selector: '#import-limits' },
      { id: 'E5', selector: '#validate-files' }, { id: 'E6', selector: '#import-files' },
    ], '#import-dialog');
    await page.locator('#validate-files').click();
    await page.locator('#import-conflicts:not([hidden])').waitFor();
    await capture(page, '06-import-conflicts', '同名冲突选择', [
      { id: 'F1', selector: '#import-conflicts .dialog-actions' }, { id: 'F2', selector: '#import-conflicts select' },
      { id: 'F3', selector: '#import-files' }, { id: 'F4', selector: '#import-result' },
    ], '#import-dialog');
    await page.locator('#import-conflicts select').selectOption('update:old-document');
    await page.locator('#import-files').click();
    await page.locator('#import-progress-text').filter({ hasText: '导入完成' }).waitFor();
    await capture(page, '07-import-result', '导入进度与结果', [
      { id: 'G1', selector: '#import-progress' }, { id: 'G2', selector: '#import-result' },
    ], '#import-dialog');
    assert.equal(captures.length, 7); assert.deepEqual(errors, []);
    assert.ok(calls.some(call => call.endpoint === 'graph'));
    assert.ok(calls.some(call => call.endpoint.endsWith('/submit') && call.params.decisions?.[0]?.action === 'update'));
    await fs.writeFile(path.join(out, 'capture-manifest.json'), JSON.stringify({ source: 'Current Vue production build with isolated example responses; numbered DOM overlays only.', captures, calls, errors }, null, 2) + '\n');
    console.log('PASS: captured seven annotated page images with verified selectors and isolated API fixtures.');
  } finally { await browser?.close(); await new Promise(resolve => server.close(resolve)); }
})().catch(error => { console.error(error); process.exitCode = 1; });
