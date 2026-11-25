// Validate the exported source in an isolated host; all HTTP responses are fixtures.
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const path = require('node:path');
const { pathToFileURL } = require('node:url');
const { spawn } = require('node:child_process');
const { createHash } = require('node:crypto');
const { chromium } = require('../frontend/node_modules/playwright');
const { parse: parseJs } = require('../frontend/node_modules/@babel/parser');
const { parse: parseVue } = require('../frontend/node_modules/@vue/compiler-sfc');
const root = path.resolve(__dirname, '..');
const source = path.join(root, 'var/前端三组件交付-20261111/血缘前端三组件源码迁移包/血缘前端三组件源码迁移包');
const output = path.join(root, 'var/frontend-components-validation-20261112');
const browserPath = process.env.LINEAGE_BROWSER_PATH || 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';

async function main() {
  async function pruneGenerated(directory, allowed, base = directory) {
    assert.ok(path.resolve(directory).startsWith(output + path.sep), 'Only generated verification sources can be pruned');
    for (const entry of await fs.readdir(directory, { withFileTypes: true })) {
      assert.ok(!entry.isSymbolicLink(), 'Do not follow links while pruning verification sources');
      const file = path.join(directory, entry.name);
      if (entry.isDirectory()) {
        await pruneGenerated(file, allowed, base);
        if (!(await fs.readdir(file)).length) await fs.rmdir(file);
      }
      else if (!allowed.has(path.relative(base, file).split(path.sep).join('/'))) await fs.unlink(file);
    }
  }
  async function fingerprints(directory = source) {
    const result = {};
    for (const entry of await fs.readdir(directory, { withFileTypes: true })) {
      const file = path.join(directory, entry.name);
      if (file === path.join(source, '交付清单.json')) continue;
      if (entry.isDirectory()) Object.assign(result, await fingerprints(file));
      else result[path.relative(source, file).split(path.sep).join('/')] = createHash('sha256').update(await fs.readFile(file)).digest('hex');
    }
    return result;
  }
  const sourceHashes = await fingerprints();
  assert.deepEqual((await fs.readdir(path.join(source, 'src'))).filter(directory => directory !== 'styles').sort(), ['api', 'assets', 'components', 'utils']);
  assert.deepEqual(await fs.readdir(path.join(source, 'src/components')), ['Lineage']);
  assert.deepEqual((await fs.readdir(path.join(source, 'examples'))).sort(), ['ImportManagementPage.vue', 'LineageDetailPage.vue', 'LineageImportPage.vue', 'LineageSummaryPage.vue']);
  assert.ok(!sourceHashes['src/utils/request.js'] && !sourceHashes['src/utils/errorCode.js'], 'Host utilities must stay outside the delivery');
  assert.ok(sourceHashes['src/assets/styles/lineage-components.scss']);
  assert.ok(sourceHashes['src/api/lineageView/lineage.js'] && sourceHashes['src/api/knowledgeManagement/lineageView/lineage.js']);
  assert.ok(!Object.keys(sourceHashes).some(file => file.startsWith('src/styles/') || file === 'src/api/lineage.js'));
  assert.ok(!Object.keys(sourceHashes).some(file => file.endsWith('/auth.js') || file.endsWith('.css')));
  for (const file of Object.keys(sourceHashes).filter(file => /\.(js|vue)$/.test(file))) {
    const content = await fs.readFile(path.join(source, file), 'utf8');
    const descriptor = file.endsWith('.vue') ? parseVue(content).descriptor : null;
    const script = descriptor ? [descriptor.script?.content, descriptor.scriptSetup?.content].filter(Boolean).join('\n') : content;
    for (const declaration of parseJs(script, { sourceType: 'module' }).program.body) {
      const dependency = declaration.source?.value;
      if (!dependency) continue;
      assert.ok(!dependency.startsWith('.'), file + ' must use @/ for local imports and exports');
      if (dependency.startsWith('@/')) {
        if (dependency === '@/utils/request') continue;
        const target = 'src/' + dependency.slice(2) + (path.extname(dependency) ? '' : '.js');
        assert.ok(Object.hasOwn(sourceHashes, target), file + ': missing or incorrectly cased import ' + dependency);
      }
    }
  }
  const runtimePaths = new Set(Object.keys(sourceHashes).filter(file => file.startsWith('src/')).map(file => file.slice(4)));
  await fs.mkdir(path.join(output, 'src'), { recursive: true });
  await pruneGenerated(path.join(output, 'src'), runtimePaths);
  await fs.cp(path.join(source, 'src'), path.join(output, 'src'), { recursive: true });
  let host = await fs.readFile(path.join(root, 'frontend/tests/fixtures/ComponentHost.vue'), 'utf8');
  host = host.replace("import { LineageImport, LineageTableViewer, LineageSummary } from '../../src/components/index.js';", `import LineageImport from './src/components/Lineage/lineageImport.vue';
import LineageTableViewer from './src/components/Lineage/lineageTableViewer.vue';
import LineageSummary from './src/components/Lineage/lineageSummary.vue';`)
    .replace('<div>\n', '<div>\n    <button id="host-native">Host button</button>\n')
    .replace("opened = ref('');", "opened = ref(''), summaryName = ref('FIRST');")
    .replace('<output id="host-opened">{{ opened }}</output>', '<input id="host-summary-table" v-model="summaryName" aria-label="Summary table" />')
    .replace('<LineageSummary :table-name="tableName"', '<LineageSummary :table-name="summaryName"')
    .replace(' @open-lineage="opened = $event.table_name"', '');
  await fs.writeFile(path.join(output, 'Host.vue'), host);
  for (const [entry, component] of [['index', 'Host']]) {
    await fs.writeFile(path.join(output, entry + '.js'), `import {createApp} from 'vue'; import App from './${component}.vue'; createApp(App).mount('#app');`);
    await fs.writeFile(path.join(output, entry + '.html'), `<!doctype html><html><head><meta charset="UTF-8"><meta name="viewport" content="width=device-width, initial-scale=1"><style>body{margin:19px;background:rgb(242, 238, 233)} #host-native{background:rgb(10, 20, 30);color:white;border-radius:17px}</style></head><body><div id="app"></div><script type="module" src="./${entry}.js"></script></body></html>`);
  }
  await fs.writeFile(path.join(output, 'Import.vue'), `<script setup>import LineageImport from './src/components/Lineage/lineageImport.vue';</script><template><LineageImport standalone /></template>`);
  await fs.writeFile(path.join(output, 'import.js'), `import {createApp} from 'vue'; import App from './Import.vue'; createApp(App).mount('#app');`);
  await fs.writeFile(path.join(output, 'json-import.html'), '<!doctype html><html><head><meta charset="UTF-8"><meta name="viewport" content="width=device-width, initial-scale=1"></head><body><div id="app"></div><script type="module" src="./import.js"></script></body></html>');
  // Exercise the host contract: Vue Router exposes a reactive $route; this fixture
  // supplies that property from the hash without adding a router to the delivery.
  for (const name of ['LineageSummaryPage', 'LineageDetailPage']) {
    await fs.writeFile(path.join(output, name + '.vue'),
      await fs.readFile(path.join(source, 'examples', name + '.vue'), 'utf8'));
  }
  await fs.writeFile(path.join(output, 'NavigationHost.vue'), `<script setup>
import { ref, getCurrentInstance } from 'vue';
import Summary from './LineageSummaryPage.vue';
import Detail from './LineageDetailPage.vue';
const host = getCurrentInstance().proxy;
const name = ref('DUPLICATE'), summary = ref(null), captured = ref('');
function capture() { captured.value = JSON.stringify(summary.value?.getDetailParams() ?? null); }
function openDetail() {
  const query = summary.value?.getDetailParams();
  if (query) location.hash = '/knowledgeManagement/dataAssetLibrary/lineageView?' + new URLSearchParams({ embed: '1', ...query });
}
function mutateCopy() { const value = summary.value?.getDetailParams(); if (value) value.nodeId = 'WRONG'; capture(); }
</script><template><div>
<Detail v-if="host.$route.path.endsWith('/lineageView')" table-name="PROP_MUST_NOT_WIN" node-id="OLD_PROP_ID" />
<template v-else><input id="navigation-table" v-model="name" />
<Summary ref="summary" :table-name="name" belong-app="APP & 中文" schema="S" view="raw" />
<button id="capture" @click="capture">capture</button><button id="mutate-copy" @click="mutateCopy">mutate</button>
<button id="open-detail" @click="openDetail">查询血缘详情</button><output id="captured">{{ captured }}</output></template>
</div></template>`);
  await fs.writeFile(path.join(output, 'navigation.js'), `import { createApp, shallowRef } from 'vue';
import App from './NavigationHost.vue';
function readRoute() {
  const hash = location.hash.slice(1), separator = hash.indexOf('?');
  const params = new URLSearchParams(separator < 0 ? '' : hash.slice(separator + 1)), query = {};
  for (const key of new Set(params.keys())) { const values = params.getAll(key); query[key] = values.length > 1 ? values : values[0]; }
  return { path: separator < 0 ? hash : hash.slice(0, separator), query };
}
const route = shallowRef(readRoute()), app = createApp(App);
Object.defineProperty(app.config.globalProperties, '$route', { get: () => route.value });
addEventListener('hashchange', () => { route.value = readRoute(); });
app.mount('#app');`);
  await fs.writeFile(path.join(output, 'navigation.html'), '<!doctype html><html><head><meta charset="UTF-8"></head><body><div id="app"></div><script type="module" src="./navigation.js"></script></body></html>');
  const { build, preview } = await import(pathToFileURL(path.join(root, 'frontend/node_modules/vite/dist/node/index.js')).href);
  const { default: vue } = await import(pathToFileURL(path.join(root, 'frontend/node_modules/@vitejs/plugin-vue/dist/index.mjs')).href);
  const config = { root: output, configFile: false, plugins: [vue()], base: './', logLevel: 'warn',
    resolve: { alias: { '@/utils/request': path.join(root, 'frontend/tests/fixtures/host-utils/request.js'), '@': path.join(output, 'src'), vue: path.join(root, 'frontend/node_modules/vue/dist/vue.runtime.esm-bundler.js'), axios: path.join(root, 'frontend/node_modules/axios/index.js') } },
    build: { outDir: path.join(output, 'dist'), emptyOutDir: true,
      rollupOptions: { input: { host: path.join(output, 'index.html'), import: path.join(output, 'json-import.html'), navigation: path.join(output, 'navigation.html') } } },
    preview: { host: '127.0.0.1', port: 0, open: false } };
  await build(config);
  // Simulate a host's existing request entry: its own prefix, interceptors and body-only return.
  await fs.writeFile(path.join(output, 'HostRequest.js'), `import axios from 'axios';
const host = axios.create({ baseURL: '/unified-entry' });
host.interceptors.response.use(({ data }) => {
  if (data.code === '0') return data;
  if (data.code === '555') return Promise.reject('会话已过期，请重新登录。');
  if (data.code === '500' || data.code === '601') return Promise.reject(new Error(data.msg));
  return Promise.reject('error');
});
export default config => host({ ...config, headers: { ...config.headers, 'X-Host-Transport': 'unified' } });
`);
  const independent = [ ['lineage-summary', 'LineageSummaryPage', 'lineageSummary'], ['lineage-import', 'LineageImportPage', 'lineageImport'], ['lineage-detail', 'LineageDetailPage', 'lineageTableViewer'] ];
  for (const [feature, example, component] of independent) {
    const isolated = path.join(output, 'isolated', feature);
    await fs.mkdir(path.join(isolated, 'src'), { recursive: true });
    await pruneGenerated(path.join(isolated, 'src'), runtimePaths);
    const copied = new Set();
    async function copyRuntime(file) {
      if (copied.has(file)) return;
      assert.ok(!file.startsWith('../'), 'Dependency must remain inside src');
      copied.add(file);
      const content = await fs.readFile(path.join(source, 'src', file), 'utf8');
      const target = path.join(isolated, 'src', file);
      await fs.mkdir(path.dirname(target), { recursive: true });
      await fs.writeFile(target, content);
      const vue = file.endsWith('.vue') ? parseVue(content).descriptor : null;
      const script = vue ? [vue.script?.content, vue.scriptSetup?.content].filter(Boolean).join('\n') : file.endsWith('.js') ? content : '';
      for (const node of parseJs(script, { sourceType: 'module' }).program.body) {
        const dependency = node.source?.value;
        if (dependency === '@/utils/request') continue;
        if (dependency?.startsWith('.')) await copyRuntime(path.posix.normalize(path.posix.join(path.posix.dirname(file), dependency)));
        else if (dependency?.startsWith('@/')) await copyRuntime(dependency.slice(2) + (path.extname(dependency) ? '' : '.js'));
      }
    }
    await copyRuntime('components/Lineage/' + component + '.vue');
    await pruneGenerated(path.join(isolated, 'src'), copied);
    for (const [, , other] of independent) {
      assert.equal(copied.has('components/Lineage/' + other + '.vue'), component === other, 'Feature must not import another feature');
    }
    const page = await fs.readFile(path.join(source, 'examples', example + '.vue'), 'utf8');
    await fs.writeFile(path.join(isolated, 'Page.vue'), page);
    const hostProps = feature === 'lineage-import' ? {} : { tableName: 'FIRST', belongApp: 'APP', schema: 'S' };
    await fs.writeFile(path.join(isolated, 'main.js'), `import {createApp} from 'vue'; import App from './Page.vue'; createApp(App, ${JSON.stringify(hostProps)}).mount('#app');`);
    await fs.writeFile(path.join(isolated, 'index.html'), '<!doctype html><html><head><meta charset="UTF-8"><meta name="viewport" content="width=device-width, initial-scale=1"></head><body><div id="app"></div><script type="module" src="./main.js"></script></body></html>');
    await build({ ...config, root: isolated,
      resolve: { alias: { ...config.resolve.alias, '@/utils/request': path.join(output, 'HostRequest.js'), '@': path.join(isolated, 'src') } },
      build: { outDir: path.join(isolated, 'dist'), emptyOutDir: true } });
    await fs.cp(path.join(isolated, 'dist'), path.join(output, 'dist', feature), { recursive: true });
  }
  const server = await preview(config), origin = 'http://127.0.0.1:' + server.httpServer.address().port;
  const browser = await chromium.launch({ headless: true, executablePath: browserPath });
  const calls = [], errors = [], checks = ['目录符合约定：三个页面位于 examples，组件位于 src/components/Lineage，样式位于 assets/styles，API 位于 api/lineageView；本地引用统一使用 @/ 且实际文件存在', '三个独立页面分别生产构建，仅依赖自身组件和通用工具，不引用其他功能组件'];
  try {
    const page = await browser.newPage({ viewport: { width: 1440, height: 1100 } });
    await page.context().addCookies([{ name: 'Admin-Token', value: 'MUST_NOT_BE_READ_BY_COMPONENTS', url: origin }]);
    page.on('pageerror', error => errors.push(error.message));
    page.on('console', message => { if (message.type() === 'error') errors.push(message.text()); });
    const table = (name, id = 'table:S.' + name) => ({ id, type: 'table', name, qualified_name: 'S.' + name,
      application: 'APP', schema: 'S', namespace: 'S', defined: true, field_count: 1,
      defined_lines: ['east'], referenced_lines: [], upstream_count: 1, downstream_count: 0 });
    const field = parent => ({ ...table('ID', 'column:' + parent.replace(/^table:/, '') + '.ID'),
      type: 'column', parent_id: parent, qualified_name: parent.replace(/^table:/, '') + '.ID', chinese_name: '编号' });
    let session, dryRun, failUpload = false;
    let metadataEnabled = true, availableApplications = ['APP'], applicationFailure = false, applicationsGate;
    await page.route(url => url.origin === origin && /^\/(?:unified-entry\/)?lineage-service\//.test(url.pathname), async route => {
      const req = route.request(), url = new URL(req.url()), endpoint = url.pathname.replace(/^\/(?:unified-entry\/)?lineage-service\//, '');
      const multipart = (req.headers()['content-type'] || '').startsWith('multipart/form-data; boundary=');
      const indices = multipart ? [...req.postDataBuffer().toString('latin1').matchAll(/Content-Disposition: form-data; name="(\d+)"; filename=/gi)].map(match => Number(match[1])) : [];
      const params = req.method() === 'POST' && !multipart ? req.postDataJSON() : Object.fromEntries(url.searchParams);
      assert.equal(req.headers()['admin-token'], undefined, 'Components must not handle authentication');
      calls.push({ endpoint, method: req.method(), params, query: Object.fromEntries(url.searchParams), epoch: req.headers()['x-lineage-epoch'],
        path: url.pathname, hostTransport: req.headers()['x-host-transport'], indices });
      let result;
      if (endpoint === 'import-limits') result = { max_files: 5000, max_batch_bytes: 536870912, max_file_bytes: 67108864 };
      else if (endpoint === 'catalogs/metadata') result = { enabled: metadataEnabled, version: 1, applications: { APP: ['S'] }, table_count: 2, column_count: 4 };
      else if (endpoint === 'catalogs/applications') {
        if (applicationsGate) await applicationsGate;
        if (applicationFailure) {
          await route.fulfill({ contentType: 'application/json', body: JSON.stringify({ code: '555', msg: '模拟应用列表加载失败', result: null }) });
          return;
        }
        result = availableApplications;
      }
      else if (endpoint === 'catalogs/metadata/preview') result = { changed: true, preview_token: 'preview' };
      else if (endpoint === 'catalogs/metadata/publish') result = { changed: true };
      else if (endpoint === 'import-sessions') result = session = { id: 'independent', status: 'uploading', application: 'APP', catalog_version: 1,
        files: params.documents.map((file, index) => ({ ...file, index, uploaded: false })), total: params.documents.length,
        uploaded: 0, uploaded_bytes: 0, total_bytes: params.documents.reduce((sum, file) => sum + file.size, 0) };
      else if (endpoint === 'import-sessions/independent') result = session;
      else if (endpoint === 'import-sessions/independent/files/batch') {
        assert.equal(req.method(), 'POST');
        assert.ok(multipart && indices.length > 0 && indices.length <= 150);
        for (const index of failUpload ? indices.slice(0, 1) : indices) {
          const file = session.files[index];
          assert.equal(file.uploaded, false);
          file.uploaded = true;
          session.uploaded++;
          session.uploaded_bytes += file.size;
        }
        if (failUpload) {
          await route.fulfill({ contentType: 'application/json', body: JSON.stringify({ code: 'UPLOAD_FAILED', msg: '模拟上传业务失败', result: null }) });
          return;
        }
        result = indices.length;
      }
      else if (endpoint.startsWith('import-sessions/independent/files/')) {
        const file = session.files[Number(endpoint.split('/').at(-1))];
        assert.equal(req.method(), 'PUT'); assert.equal(req.postDataBuffer()?.length || 0, file.size);
        if (failUpload) {
          await route.fulfill({ contentType: 'application/json', body: JSON.stringify({ code: 'UPLOAD_FAILED', msg: '模拟上传业务失败', result: null }) });
          return;
        }
        file.uploaded = true; session.uploaded++; session.uploaded_bytes += file.size; result = { uploaded: true };
      } else if (endpoint === 'import-sessions/independent/submit') {
        dryRun = url.searchParams.get('dryRun') === 'true';
        assert.ok(session.files.every(file => file.uploaded)); session.status = 'processing';
        result = { id: dryRun ? 'preview' : 'commit' };
      } else if (endpoint.startsWith('import-jobs/')) {
        session.status = dryRun ? 'validated' : 'succeeded';
        result = { id: endpoint.split('/').at(-1), status: 'succeeded', phase: 'complete', dry_run: dryRun,
          result: { added: 1, updated: 0, graph_rebuilt: !dryRun, issues: [] } };
      }
      else if (endpoint === 'lines') result = { items: [{ id: 'east', name: 'EAST' }] };
      else if (endpoint === 'asset-lineage/resolve' || endpoint === 'asset-lineage/summary') {
        if (params.tableEnName === 'SLOW') await new Promise(resolve => setTimeout(resolve, 300));
        if (params.nodeId === 'STALE' || params.tableEnName === 'FAILED') {
          await route.fulfill({ contentType: 'application/json', body: JSON.stringify({ code: 'INVALID', msg: '所选表已失效或不符合查询条件，请重新选择', result: null }) });
          return;
        }
        const selected = table(params.tableEnName, params.nodeId || 'table:S.' + params.tableEnName);
        const ambiguous = params.tableEnName === 'DUPLICATE' && !params.nodeId;
        const absent = params.tableEnName === 'MISSING';
        const offset = (Number(params.begNum) - 1) * Number(params.fetchNum);
        const resolution = { status: absent ? 'not_found' : ambiguous ? 'ambiguous' : 'unique', selected,
          items: absent ? [] : ambiguous ? [table('DUPLICATE', 'table:S.DUPLICATE_' + offset)] : [selected],
          total: absent ? 0 : ambiguous ? 51 : 1, offset, limit: Number(params.fetchNum) };
        result = endpoint.endsWith('/summary') ? { resolution, data: !ambiguous && !absent ? { has_lineage: true, upstream_count: 2, downstream_count: 1, direct_relation_count: 3 } : null } : resolution;
      } else if (endpoint === 'graph') {
        const selected = params.id.startsWith('column:') ? field('table:' + params.id.slice(7).split('.').slice(0, -1).join('.')) : table(params.id.split('.').at(-1), params.id);
        const upstream = { ...table('SOURCE'), distance: -1 };
        result = { root: selected.id, nodes: [{ ...selected, distance: 0 }, upstream],
          edges: [{ id: 'edge', source: upstream.id, target: selected.id, evidence_count: 1 }], reasons: [], depth: Number(params.depth), direction: params.direction };
      } else if (endpoint === 'node') result = table(params.id.split('.').at(-1), params.id);
      else if (endpoint === 'nodes') result = { items: [field(params.parentId)], total: 1, offset: 0, limit: 15 };
      else if (endpoint === 'evidence') result = { items: [{ source: 'column:S.SOURCE.ID', target: 'column:S.FIRST.ID', path: 'P1', document: 'fixture.json', script_name: 'fixture.sql', logic: { expression: 'SOURCE.ID' }, metadata: {} }], total: 1, offset: 0, direct_upstream: 1, direct_downstream: 0 };
      else if (endpoint === 'definitions') result = { items: [], total: 0, offset: 0, limit: 5 };
      else { errors.push('Unexpected API ' + req.method() + ' ' + endpoint); await route.abort(); return; }
      const epoch = endpoint === 'asset-lineage/summary' ? 'summary-epoch' : /^(import-|catalogs\/)/.test(endpoint) ? 'import-epoch' : 'detail-epoch';
      if (req.headers()['x-lineage-epoch']) assert.equal(req.headers()['x-lineage-epoch'], epoch, 'Feature version state leaked');
      await route.fulfill({ contentType: 'application/json', headers: { 'X-Lineage-Epoch': epoch, 'X-Lineage-Revision': '1' }, body: JSON.stringify({ code: '0', msg: 'success', result }) });
    });
    await page.goto(origin + '/index.html?table_name=URL_MUST_NOT_WIN&embed=1', { waitUntil: 'networkidle' });
    await page.locator('#host-viewer .graph-node').first().waitFor({ timeout: 10000 }).catch(async error => {
      console.error(JSON.stringify({ errors, calls, body: await page.locator('body').innerText() })); throw error;
    });
    assert.match(await page.locator('#host-viewer #graph-title').textContent(), /FIRST/);
    assert.match(await page.locator('#host-second #graph-title').textContent(), /SECOND/);
    assert.equal(await page.locator('.topbar,.catalog,#files-dialog,#business-dialog,#stats-dialog').count(), 0);
    assert.match(await page.locator('#host-summary').textContent(), /直接上游 2 张表/);
    assert.deepEqual(await page.evaluate(() => ({ margin: getComputedStyle(document.body).margin,
      background: getComputedStyle(document.body).backgroundColor, radius: getComputedStyle(document.querySelector('#host-native')).borderRadius })),
      { margin: '19px', background: 'rgb(242, 238, 233)', radius: '17px' });
    const markers = await page.locator('marker').evaluateAll(nodes => nodes.map(n => n.id));
    assert.equal(new Set(markers).size, 2);
    for (const id of ['host-viewer', 'host-second']) {
      const marker = await page.locator('#' + id + ' marker').getAttribute('id');
      assert.equal(await page.locator('#' + id + ' .graph-edge').getAttribute('marker-end'), 'url(#' + marker + ')');
    }
    checks.push('宿主样式隔离、双图谱实例、独立 SVG 箭头、组件 props 优先于 URL');
    assert.equal(await page.locator('#host-summary #asset-open').count(), 0, 'Summary must have no detail action');
    assert.match(page.url(), /table_name=URL_MUST_NOT_WIN/);
    await page.locator('#host-viewer .edge-group').press('Enter');
    await page.locator('#host-viewer .evidence-card').filter({ hasText: 'fixture.sql' }).waitFor();
    assert.match(await page.locator('#host-viewer #details-content').textContent(), /当前连线详情/);
    await page.locator('#host-viewer .graph-node[data-node-id="table:S.FIRST"]').click();
    await page.locator('#host-viewer .field-button').click();
    await page.waitForFunction(() => document.querySelector('#host-viewer #graph-title').textContent.includes('.ID'));
    await page.locator('#host-viewer #details-content').getByRole('button', { name: '查看所属表' }).click();
    await page.waitForFunction(() => document.querySelector('#host-viewer #graph-title').textContent === 'S.FIRST');
    await page.locator('#host-viewer [aria-label="图内查找"]').fill('SOURCE');
    await page.locator('#host-viewer .graph-find-result').click();
    assert.equal(await page.locator('#host-viewer .graph-node.located').getAttribute('data-node-id'), 'table:S.SOURCE');
    const box = await page.locator('#host-viewer #graph').getAttribute('viewBox');
    await page.locator('#host-viewer #zoom-in').click();
    assert.notEqual(await page.locator('#host-viewer #graph').getAttribute('viewBox'), box);
    await page.locator('#host-viewer #fit').click();
    await page.locator('#host-viewer #graph').scrollIntoViewIfNeeded();
    const dragStart = await page.locator('#host-viewer #graph').evaluate(graph => {
      const rect = graph.getBoundingClientRect();
      for (const [rx, ry] of [[0.9, 0.2], [0.1, 0.2], [0.5, 0.1]]) {
        const x = rect.x + rect.width * rx, y = rect.y + rect.height * ry;
        const target = document.elementFromPoint(x, y);
        if (target?.closest('svg') === graph && !target.closest('.graph-node,.edge-group')) return { x, y };
      }
      return null;
    });
    assert.ok(dragStart, 'Choose an exposed canvas point, avoiding the controls and legend overlays');
    const beforeDrag = await page.locator('#host-viewer #graph').getAttribute('viewBox');
    const secondView = await page.locator('#host-second #graph').getAttribute('viewBox');
    await page.mouse.move(dragStart.x, dragStart.y);
    await page.mouse.down();
    await page.mouse.move(dragStart.x - 40, dragStart.y + 30, { steps: 4 });
    await page.mouse.up();
    assert.notEqual(await page.locator('#host-viewer #graph').getAttribute('viewBox'), beforeDrag);
    const beforeWheel = await page.locator('#host-viewer #graph').getAttribute('viewBox');
    await page.mouse.wheel(0, -120);
    await page.waitForFunction(value => document.querySelector('#host-viewer #graph').getAttribute('viewBox') !== value, beforeWheel);
    assert.equal(await page.locator('#host-second #graph').getAttribute('viewBox'), secondView, 'Graph gestures must stay within the current instance');
    await page.locator('#host-viewer #fit').click();
    await page.locator('#host-viewer #depth').selectOption('2');
    await page.locator('#host-viewer #graph-status').filter({ hasText: '2 层' }).waitFor();
    await page.locator('#host-viewer [data-trace="upstream"]').click();
    await page.waitForFunction(() => document.querySelector('#host-viewer [data-trace="upstream"]').classList.contains('active'));
    await page.locator('#host-viewer .graph-node[data-node-id="table:S.SOURCE"]').dblclick();
    await page.locator('#host-viewer #graph-status').filter({ hasText: '已展开相邻关系' }).waitFor();
    checks.push('摘要无跳转入口；详情独立完成连线依据、字段/所属表切换、查找、缩放、拖动/滚轮、层级、方向、展开');
    await page.locator('#host-import #import-open').click();
    assert.equal(await page.locator('#host-import #import-dialog').evaluate(node => node.open), true);
    await page.waitForLoadState('networkidle');
    const beforeImport = calls.length;
    assert.equal(await page.locator('#host-import').getByRole('button', { name: /刷新(?:应用列表|元数据)/ }).count(), 0);
    await page.locator('#host-import #import-line').selectOption('APP');
    const fileButton = page.locator('#host-import').getByRole('button', { name: '选择文件' });
    const [fileChooser] = await Promise.all([page.waitForEvent('filechooser'), fileButton.click()]);
    await fileChooser.setFiles({ name: 'fixture.json', mimeType: 'application/json', buffer: Buffer.from('{}') });
    assert.match(await page.locator('#host-import #file-count').textContent(), /1 份 JSON/);
    assert.equal(await page.locator('#host-import #file-input').isVisible(), false,
      'Hide the file input to suppress its browser tooltip');
    await page.locator('#host-import #import-files').click();
    await page.locator('#host-import #import-progress-text').filter({ hasText: '导入完成' }).waitFor();
    await page.waitForLoadState('networkidle');
    const importCalls = calls.slice(beforeImport);
    assert.deepEqual(importCalls.filter(call => call.endpoint.endsWith('/submit')).map(call => call.query.dryRun), ['true', 'false']);
    assert.ok(importCalls.every(call => /^(import-|catalogs\/)/.test(call.endpoint)), 'Import completion must not refresh summary or detail');
    assert.match(await page.locator('#host-viewer #graph-title').textContent(), /FIRST/);
    checks.push('直接点击确认导入自动校验并正式提交 dryRun=false；导入成功不触发摘要或详情请求');
    await page.screenshot({ path: path.join(output, 'import-dialog.png'), fullPage: true });
    await page.locator('#host-import [data-close="import-dialog"]').click();
    await page.locator('#host-table').fill('SLOW');
    await page.waitForRequest(req => req.url().endsWith('/resolve') && req.postDataJSON()?.tableEnName === 'SLOW');
    await page.locator('#host-table').fill('LATEST');
    await page.waitForFunction(() => document.querySelector('#host-viewer #graph-title').textContent.includes('LATEST'));
    await page.waitForTimeout(400);
    assert.match(await page.locator('#host-viewer #graph-title').textContent(), /LATEST/);
    assert.match(await page.locator('#host-second #graph-title').textContent(), /SECOND/);
    assert.equal(calls.some(call => call.endpoint.endsWith('/summary') && ['SLOW', 'LATEST'].includes(call.params.tableEnName)), false);
    await page.locator('#host-table').fill('DUPLICATE');
    await page.locator('#host-summary-table').fill('DUPLICATE');
    await page.locator('#host-viewer .asset-candidate').waitFor();
    await page.locator('#host-viewer .asset-pager').getByRole('button', { name: '下一页' }).click();
    await page.waitForFunction(() => document.querySelector('#host-viewer .asset-pager span')?.textContent === '2 / 2');
    await page.locator('#host-viewer .asset-candidate').click();
    await page.locator('#host-viewer .graph-node').first().waitFor();
    await page.waitForLoadState('networkidle');
    const summaryCallStart = calls.length;
    await page.locator('#host-summary .asset-pager').getByRole('button', { name: '下一页' }).click();
    await page.waitForFunction(() => document.querySelector('#host-summary .asset-pager span')?.textContent === '2 / 2');
    await page.locator('#host-summary .asset-pager').getByRole('button', { name: '上一页' }).click();
    await page.waitForFunction(() => document.querySelector('#host-summary .asset-pager span')?.textContent === '1 / 2');
    await page.locator('#host-summary .asset-pager').getByRole('button', { name: '下一页' }).click();
    await page.waitForFunction(() => document.querySelector('#host-summary .asset-pager span')?.textContent === '2 / 2');
    await page.locator('#host-summary .asset-candidate').click();
    await page.locator('#host-summary #asset-summary-counts').filter({ hasText: '直接上游' }).waitFor();
    assert.equal(await page.getByRole('region', { name: '血缘摘要' }).count(), 1);
    assert.equal(await page.locator('#host-summary h2').count(), 0);
    const summaryCalls = calls.slice(summaryCallStart).filter(call => call.endpoint.startsWith('asset-lineage/'));
    assert.equal(summaryCalls.length, 4, JSON.stringify(summaryCalls));
    assert.ok(summaryCalls.every(call => call.endpoint === 'asset-lineage/summary'));
    assert.deepEqual(summaryCalls.map(call => call.params.begNum), [2, 1, 2, 1]);
    assert.ok(summaryCalls.every(call => call.params.fetchNum === 50));
    assert.equal(summaryCalls.at(-1).params.nodeId, 'table:S.DUPLICATE_50');
    checks.push('摘要组件同名候选前后翻页、选择与摘要展示均只调用 summary');
    await page.locator('#host-table').fill('MISSING');
    await page.locator('#host-summary-table').fill('MISSING');
    await page.locator('#host-viewer #asset-entry').filter({ hasText: '未找到对应的血缘表' }).waitFor();
    await page.locator('#host-summary').filter({ hasText: '未找到对应的血缘表' }).waitFor();
    await page.locator('#host-table').fill('LATEST');
    await page.locator('#host-viewer .graph-node').first().waitFor();
    await page.locator('#host-toggle').click();
    assert.equal(await page.locator('#host-viewer').count(), 0);
    await page.locator('#host-toggle').click();
    await page.locator('#host-viewer .graph-node').first().waitFor();
    checks.push('导入弹框、表名变化、旧响应隔离、同名候选分页/选择、未找到提示、卸载重挂载');
    await page.screenshot({ path: path.join(output, 'host-desktop.png'), fullPage: true });
    await page.setViewportSize({ width: 390, height: 844 });
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'Narrow host must not overflow');
    await page.screenshot({ path: path.join(output, 'host-mobile.png'), fullPage: true });
    for (const [feature] of independent) {
      const start = calls.length;
      if (feature === 'lineage-import') {
        let releaseApplications;
        applicationsGate = new Promise(resolve => { releaseApplications = resolve; });
        const requested = page.waitForRequest(request => new URL(request.url()).pathname.endsWith('/catalogs/applications'));
        await page.goto(origin + '/' + feature + '/index.html', { waitUntil: 'domcontentloaded' });
        await requested;
        await page.getByRole('status').filter({ hasText: '正在加载导入配置' }).waitFor();
        assert.equal(await page.locator('#import-line').count(), 0, 'The page loads application options before mounting the import component');
        releaseApplications();
        applicationsGate = null;
        await page.locator('#import-line').waitFor();
        await page.waitForLoadState('networkidle');
        for (const endpoint of ['import-limits', 'catalogs/metadata', 'catalogs/applications']) {
          assert.equal(calls.slice(start).filter(call => call.endpoint === endpoint).length, 1, 'The child must reuse page initialization: ' + endpoint);
        }
        assert.equal(await page.locator('#import-line').inputValue(), '', 'Application options do not select a default application');
      } else {
        await page.goto(origin + '/' + feature + '/index.html', { waitUntil: 'networkidle' });
      }
      if (feature === 'lineage-import') {
        assert.equal(await page.locator('#asset-summary, #graph').count(), 0);
        assert.equal(await page.locator('#validate-files').count(), 0);
        await page.locator('#import-line').selectOption('APP');
        await page.locator('#file-input').setInputFiles(Array.from({ length: 209 }, (_, index) => ({
          name: 'independent-' + String(index).padStart(3, '0') + '.json', mimeType: 'application/json', buffer: Buffer.from('{}')
        })));
        await page.locator('#import-files').click();
        await page.locator('#import-progress-text').filter({ hasText: '导入完成' }).waitFor();
        const groups = calls.slice(start).filter(call => call.endpoint.includes('/files/'));
        assert.deepEqual(groups.map(call => call.indices.length), [50, 50, 50, 50, 9]);
        assert.deepEqual(groups.flatMap(call => call.indices), Array.from({ length: 209 }, (_, index) => index));
        assert.ok(calls.slice(start).every(call => /^(import-|catalogs\/)/.test(call.endpoint)));
      } else {
        assert.equal(await page.locator('form,input[placeholder="请输入英文表名"]').count(), 0);
        await page.locator(feature === 'lineage-summary' ? '#asset-summary-counts' : '.graph-node').first().waitFor();
        await page.waitForLoadState('networkidle');
        assert.equal(await page.locator('#import-dialog').count(), 0);
        if (feature === 'lineage-summary') assert.ok(calls.slice(start).every(call => call.endpoint === 'asset-lineage/summary'));
        else assert.ok(calls.slice(start).every(call => ['asset-lineage/resolve', 'lines', 'graph', 'nodes', 'evidence', 'definitions'].includes(call.endpoint)));
      }
      assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), feature + ' must not overflow');
      assert.ok(calls.slice(start).length > 0);
      assert.ok(calls.slice(start).every(call => call.path.startsWith('/unified-entry/') && call.hostTransport === 'unified'),
        'API functions must use the host request entry without overriding its baseURL');
      await page.screenshot({ path: path.join(output, feature + '.png'), fullPage: true });
      if (feature === 'lineage-import') {
        const tinyFiles = count => Array.from({ length: count }, (_, index) => ({
          name: String(index).padStart(4, '0') + '.json', mimeType: 'application/json', buffer: Buffer.from('{}')
        }));
        const uploadCalls = since => calls.slice(since).filter(call => call.endpoint.includes('/files/'));
        const beforeUnreadable = calls.length;
        await page.locator('#file-input').evaluate(input => {
          const transfer = new DataTransfer();
          const unreadable = new File([], 'unreadable.json');
          unreadable.arrayBuffer = async () => { throw new DOMException('Not readable', 'NotFoundError'); };
          transfer.items.add(unreadable);
          input.files = transfer.files;
          input.dispatchEvent(new Event('change', { bubbles: true }));
        });
        await page.locator('#import-result').filter({ hasText: '无法读取文件“unreadable.json”' }).waitFor();
        assert.equal(await page.locator('#import-files').isDisabled(), true);
        assert.doesNotMatch(await page.locator('#file-count').textContent(), /自动跳过/);
        assert.ok(calls.slice(beforeUnreadable).every(call => call.method === 'GET'));
        const beforeSmall = calls.length;
        await page.locator('#file-input').setInputFiles(tinyFiles(999));
        await page.locator('#import-files').click();
        await page.locator('#import-progress-text').filter({ hasText: '导入完成' }).waitFor();
        assert.deepEqual(uploadCalls(beforeSmall).map(call => call.indices.length), [...Array(19).fill(50), 49]);
        failUpload = true;
        const beforeFailure = calls.length;
        await page.locator('#file-input').setInputFiles(tinyFiles(1000));
        await page.locator('#import-files').click();
        await page.locator('#import-result').filter({ hasText: '请求失败，请查看系统提示后重试。' }).waitFor();
        assert.equal(calls.slice(beforeFailure).some(call => call.endpoint.endsWith('/submit')), false, 'A body-only upload business error must stop import before commit');
        assert.deepEqual(uploadCalls(beforeFailure).map(call => call.indices.length), [50]);
        failUpload = false;
        const beforeRetry = calls.length;
        await page.locator('#import-files').click();
        await page.locator('#import-progress-text').filter({ hasText: '导入完成' }).waitFor();
        const retryGroups = uploadCalls(beforeRetry);
        assert.deepEqual(retryGroups.map(call => call.indices.length), [50, ...Array(6).fill(150), 49]);
        assert.deepEqual(retryGroups.flatMap(call => call.indices), Array.from({ length: 999 }, (_, index) => index + 1));
        const beforeByteLimit = calls.length;
        const mib = 1024 * 1024;
        await page.locator('#file-input').setInputFiles([8 * mib, 8 * mib, 1, 16 * mib + 1, 0].map((size, index) => ({
          name: index + '.json', mimeType: 'application/json', buffer: Buffer.alloc(size)
        })));
        await page.locator('#import-files').click();
        await page.locator('#import-progress-text').filter({ hasText: '导入完成' }).waitFor();
        assert.deepEqual(uploadCalls(beforeByteLimit).map(call => [call.method, call.indices]),
          [['POST', [0, 1]], ['POST', [2]], ['PUT', []], ['POST', [4]]]);
        const original = await fs.mkdtemp(path.join(output, 'resume-directory-'));
        try {
          await fs.mkdir(path.join(original, 'nested'));
          await fs.writeFile(path.join(original, '01.json'), '{}');
          await fs.writeFile(path.join(original, 'nested', '02.json'), '{"ok":true}');
          await fs.writeFile(path.join(original, 'nested', '03.json'), '');
          failUpload = true;
          const directoryButton = page.getByRole('button', { name: '选择目录' });
          const [directoryChooser] = await Promise.all([page.waitForEvent('filechooser'), directoryButton.click()]);
          await directoryChooser.setFiles(original);
          assert.equal(await page.locator('#directory-input').isVisible(), false,
            'Hide the directory input to suppress its browser tooltip');
          await page.locator('#import-files').click();
          await page.locator('#import-result').filter({ hasText: '请求失败' }).waitFor();
          assert.equal(session.uploaded, 1);
          failUpload = false;
          const beforeRestore = calls.length;
          await page.reload({ waitUntil: 'networkidle' });
          const confirm = page.locator('#import-files');
          assert.equal(await confirm.isDisabled(), true);
          assert.match(await page.locator('#file-count').textContent(), /暂存批次共 3 份/);
          assert.match(await page.locator('#import-progress-text').textContent(), /选择目录/);
          await page.locator('#file-input').setInputFiles(tinyFiles(3));
          assert.equal(await confirm.isDisabled(), true);
          assert.match(await page.locator('#import-result').textContent(), /不一致/);
          await page.locator('#directory-input').setInputFiles(original);
          await page.locator('#import-result').filter({ hasText: '剩余 2 份' }).waitFor();
          assert.equal(await confirm.isEnabled(), true);
          assert.match(await page.locator('#import-upload-count').textContent(), /1 \/ 3/);
          assert.match(await page.locator('#import-result').textContent(), /剩余 2 份/);
          assert.ok(calls.slice(beforeRestore).every(call => call.method === 'GET'));
          await confirm.click();
          await page.locator('#import-progress-text').filter({ hasText: '导入完成' }).waitFor();
          assert.deepEqual(uploadCalls(beforeRestore).flatMap(call => call.indices), [1, 2]);
          assert.ok(!calls.slice(beforeRestore).some(call => call.method === 'DELETE' || call.endpoint === 'import-sessions'));
          session.status = 'uploading';
          await page.evaluate(id => sessionStorage.setItem('lineage-independent-import-v1', id), session.id);
          const beforeFullyUploaded = calls.length;
          await page.reload({ waitUntil: 'networkidle' });
          assert.equal(await confirm.isEnabled(), true);
          await confirm.click();
          await page.locator('#import-progress-text').filter({ hasText: '导入完成' }).waitFor();
          assert.deepEqual(uploadCalls(beforeFullyUploaded), []);
        } finally {
          await fs.rm(original, { recursive: true });
        }
      }
    }
    await page.evaluate(() => sessionStorage.clear());
    const importUrl = origin + '/lineage-import/index.html';
    applicationFailure = true;
    const beforeInitializationFailure = calls.length;
    await page.goto(importUrl, { waitUntil: 'networkidle' });
    await page.getByRole('status').filter({ hasText: '会话已过期，请重新登录。' }).waitFor();
    assert.equal(await page.locator('#import-line').count(), 0);
    assert.ok(calls.slice(beforeInitializationFailure).every(call => call.method === 'GET'));
    applicationFailure = false;
    await page.getByRole('button', { name: '重新加载', exact: true }).click();
    await page.locator('#import-line option[value="APP"]').waitFor({ state: 'attached' });
    await page.waitForLoadState('networkidle');
    assert.equal(calls.slice(beforeInitializationFailure).filter(call => call.endpoint === 'catalogs/applications').length, 2);
    assert.equal(await page.locator('#import-line').inputValue(), '');
    availableApplications = [];
    const beforeEmptyApplications = calls.length;
    await page.reload({ waitUntil: 'networkidle' });
    assert.equal(await page.locator('#import-line option').textContent(), '暂无可用应用');
    assert.equal(calls.slice(beforeEmptyApplications).filter(call => call.endpoint === 'catalogs/applications').length, 1,
      'An empty supplied array must not trigger a second application request');
    await page.locator('#file-input').setInputFiles({ name: 'no-application.json', mimeType: 'application/json', buffer: Buffer.from('{}') });
    await page.locator('#import-files').click();
    await page.locator('#import-result').filter({ hasText: '暂无可用应用' }).waitFor();
    assert.ok(calls.slice(beforeEmptyApplications).every(call => call.method === 'GET'));
    availableApplications = ['APP'];
    metadataEnabled = false;
    const beforeLegacyScope = calls.length;
    await page.reload({ waitUntil: 'networkidle' });
    await page.locator('#import-line option[value="east"]').waitFor({ state: 'attached' });
    assert.equal(await page.locator('#import-application-label').textContent(), '导入所属条线');
    assert.equal(calls.slice(beforeLegacyScope).filter(call => call.endpoint === 'lines').length, 1);
    assert.equal(calls.slice(beforeLegacyScope).some(call => call.endpoint === 'catalogs/applications'), false);
    assert.equal(await page.locator('#asset-summary, #graph').count(), 0);
    metadataEnabled = true;
    checks.push('独立导入页先请求配置和应用列表，再挂载组件；首次请求各一次，保留空选中值；加载失败可重试，空应用阻止写入，兼容条线模式不重复读取，不关联其他页面');
    await page.goto(origin + '/navigation.html#/summary', { waitUntil: 'networkidle' });
    const capture = async () => {
      await page.locator('#capture').click();
      return JSON.parse(await page.locator('#captured').textContent());
    };
    assert.equal(await capture(), null, 'Unresolved same-name tables cannot open details');
    await page.locator('.asset-pager').getByRole('button', { name: '下一页' }).click();
    await page.waitForFunction(() => document.querySelector('.asset-pager span')?.textContent === '2 / 2');
    await page.locator('.asset-candidate').filter({ hasText: 'DUPLICATE' }).click();
    await page.locator('#asset-summary-counts').filter({ hasText: '直接上游' }).waitFor();
    const identity = await capture();
    assert.deepEqual(identity, { tableName: 'DUPLICATE', belongApp: 'APP & 中文', schema: 'S', nodeId: 'table:S.DUPLICATE_50', view: 'raw' });
    await page.locator('#mutate-copy').click();
    assert.deepEqual(JSON.parse(await page.locator('#captured').textContent()), identity, 'Host must receive a detached value');
    const beforeNavigation = calls.length;
    await page.locator('#open-detail').click();
    await page.locator('.graph-node').first().waitFor();
    await page.waitForLoadState('networkidle');
    const fromSummary = new URLSearchParams(new URL(page.url()).hash.split('?')[1]);
    assert.equal(fromSummary.get('nodeId'), identity.nodeId);
    assert.equal(fromSummary.get('belongApp'), identity.belongApp);
    assert.equal(await page.locator('.asset-candidate').count(), 0, 'Detail must reuse the selected same-name table');
    assert.deepEqual(calls.slice(beforeNavigation).find(call => call.endpoint === 'asset-lineage/resolve').params,
      { tableEnName: 'DUPLICATE', belongApp: 'APP & 中文', dbSchema: 'S', nodeId: 'table:S.DUPLICATE_50', view: 'raw', begNum: 1, fetchNum: 50 });
    assert.ok(calls.slice(beforeNavigation).every(call => call.endpoint !== 'asset-lineage/summary'));
    assert.equal(calls.slice(beforeNavigation).find(call => call.endpoint === 'graph').params.id, identity.nodeId);
    await page.reload({ waitUntil: 'networkidle' });
    await page.locator('.graph-node').first().waitFor();
    assert.equal(await page.locator('.asset-candidate').count(), 0);
    await page.evaluate(() => { location.hash = '/knowledgeManagement/dataAssetLibrary/lineageView?tableName=SECOND&nodeId=table%3AS.SECOND'; });
    await page.waitForFunction(() => document.querySelector('#graph-title')?.textContent === 'S.SECOND');
    await page.waitForLoadState('networkidle');
    const switched = calls.findLast(call => call.endpoint === 'asset-lineage/resolve');
    assert.equal(switched.params.view, 'mapped');
    assert.equal(switched.params.belongApp, '');
    assert.equal(switched.params.schema, undefined);
    assert.equal(switched.params.dbSchema, '');
    await page.evaluate(() => { location.hash = '/knowledgeManagement/dataAssetLibrary/lineageView?tableName=DUPLICATE'; });
    await page.locator('.asset-candidate').waitFor();
    assert.equal(calls.findLast(call => call.endpoint === 'asset-lineage/resolve').params.nodeId, '', 'Do not reuse an old route or prop nodeId');
    for (const [query, message] of [['embed=1', '缺少英文表名'], ['tableName=FIRST&nodeId=A&nodeId=B', '地址参数重复'], ['tableName=FIRST&view=bad', 'view 参数不正确']]) {
      const start = calls.length;
      await page.evaluate(query => { location.hash = '/knowledgeManagement/dataAssetLibrary/lineageView?' + query; }, query);
      await page.getByRole('status').filter({ hasText: message }).waitFor();
      await page.waitForLoadState('networkidle');
      assert.equal(calls.length, start, 'Invalid route parameters must not request data');
      assert.equal(await page.locator('#graph').count(), 0);
    }
    const staleStart = calls.length;
    await page.evaluate(() => { location.hash = '/knowledgeManagement/dataAssetLibrary/lineageView?tableName=FIRST&nodeId=STALE'; });
    await page.locator('#asset-entry').filter({ hasText: '所选表已失效' }).waitFor();
    assert.equal(calls.slice(staleStart).some(call => call.endpoint === 'graph'), false);
    await page.goto(origin + '/navigation.html#/summary', { waitUntil: 'networkidle' });
    await page.locator('#navigation-table').fill('FIRST');
    await page.locator('#asset-summary-counts').filter({ hasText: '直接上游' }).waitFor();
    assert.equal((await capture()).tableName, 'FIRST');
    await page.locator('#navigation-table').fill('SLOW');
    assert.equal(await capture(), null, 'Loading must invalidate the previous table immediately');
    await page.locator('#navigation-table').fill('LATEST');
    await page.locator('#asset-summary-counts').filter({ hasText: '直接上游' }).waitFor();
    await page.waitForTimeout(350);
    assert.equal((await capture()).tableName, 'LATEST', 'Late results must not restore an old jump identity');
    for (const name of ['MISSING', 'FAILED']) {
      await page.locator('#navigation-table').fill(name);
      await page.locator('#asset-summary').filter({ hasText: name === 'MISSING' ? '未找到对应的血缘表' : '所选表已失效' }).waitFor();
      assert.equal(await capture(), null);
    }
    checks.push('宿主摘要按钮取值后通过 hash 路由进入详情；同名选择和特殊字符保持一致；仅传表标识，详情独立请求；刷新、切表、缺参、重复参数、非法 view、失效节点均验证');
    checks.push('摘要 getDetailParams 返回独立副本；未选定、加载中、失败、未找到返回 null；过期响应不会恢复旧跳转参数；使用响应式 $route 宿主契约模拟，未接入真实内网路由工程');
    assert.deepEqual(errors, []);
    checks.push('三个独立页面分别运行；摘要/详情由宿主传参且无测试查询栏；导入仅通过确认导入自动校验和提交；390px 无溢出；各功能版本状态隔离');
    checks.push('SCSS 实际编译通过；无 auth.js/Token 读取；三个页面通过宿主统一 request 的地址前缀和拦截器，兼容仅返回响应体；上传业务失败时不提交入库');
  } finally { await browser.close(); await new Promise(resolve => server.httpServer.close(resolve)); }
  await new Promise((resolve, reject) => {
    const child = spawn(process.execPath, [path.join(root, 'tools/check-standalone-import.cjs')], {
      cwd: root, windowsHide: true, stdio: 'inherit', env: { ...process.env,
        LINEAGE_BROWSER_PATH: browserPath, LINEAGE_FRONTEND_DIST: path.join(output, 'dist'), LINEAGE_TEST_OUTPUT: path.join(output, 'import-flow'),
        LINEAGE_IMPORT_STORAGE: 'sessionStorage', LINEAGE_IMPORT_STORAGE_KEY: 'lineage-independent-import-v1' } });
    child.on('exit', code => code === 0 ? resolve() : reject(Error('Import flow validation failed: ' + code)));
    child.on('error', reject);
  });
  checks.push('导入完整流程：自动加载应用列表、原始/空文件上传、校验、恢复、提交、空应用阻止写入、空应用提示');
  checks.push('同名选择完成后直接正式提交，不再全量预校验；未选完阻止提交；暂存恢复复用校验结果；空文件不触发重传');
  const report = { status: 'passed', checkedAt: new Date().toISOString(), source, productionBuild: true,
    sourceHashes, checks, errors, databaseWrites: false, note: '按约定目录验证三个独立页面的依赖、生产构建、正式提交及无联动；接口为模拟后端，未连接业务数据库。', apiCalls: calls };
  assert.deepEqual(await fingerprints(), sourceHashes, 'Source changed during validation');
  await fs.writeFile(path.join(output, 'report.json'), JSON.stringify(report, null, 2));
  console.log(JSON.stringify({ status: report.status, checks, report: path.join(output, 'report.json') }));
}
main().catch(error => { console.error(error); process.exitCode = 1; });
