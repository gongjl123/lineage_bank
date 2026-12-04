// Build and preview the maintained delivery source, without copying code back to it.
const fs = require('node:fs/promises');
const path = require('node:path');
const { pathToFileURL } = require('node:url');

const root = path.resolve(__dirname, '..');
const source = path.join(root, 'var/前端三组件交付-20261111/血缘前端三组件源码迁移包/血缘前端三组件源码迁移包');
const dependencies = path.join(root, 'frontend/node_modules');
const generated = path.join(root, 'var/frontend-preview');
const pages = {
  'import-management': ['importManagementPage.vue', '导入管理'],
  'new-import-button': ['newImportButtonExample.vue', '新建导入按钮接入示例'],
  index: ['lineageDetailPage.vue', '血缘查询'],
  'asset-preview': ['lineageDetailPage.vue', '血缘详情'],
  'json-import': ['lineageImportPage.vue', '血缘导入'],
  'import-dialog-preview': ['lineageImport.vue', '导入弹框'],
  'lineage-import': ['lineageImportPage.vue', '血缘导入'],
  'lineage-detail': ['lineageDetailPage.vue', '血缘详情'],
  'lineage-summary': ['lineageSummaryPage.vue', '血缘摘要'],
};

async function main() {
  const { build, createServer, preview } = await import(pathToFileURL(path.join(dependencies, 'vite/dist/node/index.js')).href);
  const { default: vue } = await import(pathToFileURL(path.join(dependencies, '@vitejs/plugin-vue/dist/index.mjs')).href);
  await fs.mkdir(generated, { recursive: true });
  for (const [entry, [file, title]] of Object.entries(pages)) {
    const component = path.join(source, file === 'lineageImport.vue' ? 'src/components/Lineage' : 'examples', file);
    await fs.access(component);
    const modulePath = path.relative(generated, component).split(path.sep).join('/');
    const routeSetup = file === 'lineageDetailPage.vue' ? `
const search = new URLSearchParams(window.location.search);
const query = {};
for (const key of ['tableName', 'belongApp', 'schema', 'nodeId', 'view']) {
  const values = search.getAll(key);
  query[key] = values.length > 1 ? values : values[0];
}
app.config.globalProperties.$route = { query };
` : '';
    const appSetup = file === 'lineageSummaryPage.vue' ? `
const search = new URLSearchParams(window.location.search);
const keys = ['tableName', 'belongApp', 'schema', 'nodeId', 'view'];
const props = Object.fromEntries(keys.filter(key => search.has(key)).map(key => [key, search.get(key)]));
const app = createApp(Page, props);
` : 'const app = createApp(Page);';
    await fs.writeFile(path.join(generated, entry + '.js'), `import { createApp } from 'vue';
import Page from ${JSON.stringify(modulePath)};
${appSetup}
${routeSetup}app.mount('#app');
`);
    await fs.writeFile(path.join(generated, entry + '.html'), `<!doctype html><html lang="zh-CN"><head><meta charset="UTF-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>${title}</title></head><body><div id="app"></div><script type="module" src="./${entry}.js"></script></body></html>`);
  }
  const proxy = { '/lineage-service': { target: process.env.LINEAGE_DEV_API || 'http://127.0.0.1:8770', changeOrigin: true } };
  const config = {
    configFile: false, root: generated, base: './', plugins: [vue()],
    cacheDir: path.join(dependencies, '.vite-lineage-preview'),
    resolve: { alias: {
      '@/utils/request': path.join(root, 'frontend/tests/fixtures/host-utils/request.js'),
      '@/utils/downFile': path.join(root, 'frontend/tests/fixtures/host-utils/downFile.js'),
      '@': path.join(source, 'src'),
      vue: path.join(dependencies, 'vue/dist/vue.esm-bundler.js'),
      axios: path.join(dependencies, 'axios/index.js'),
    } },
    server: { host: '127.0.0.1', port: 5173, strictPort: true, proxy, fs: { allow: [source, dependencies, generated, path.join(root, 'frontend/tests/fixtures/host-utils')] } },
    preview: { host: '127.0.0.1', port: 5173, strictPort: true, proxy },
    build: { outDir: path.join(root, 'frontend/dist'), emptyOutDir: true, assetsDir: 'assets/vue',
      rollupOptions: { input: Object.fromEntries(Object.keys(pages).map(name => [name, path.join(generated, name + '.html')])) } },
  };
  if (process.argv.includes('--build')) {
    await build(config);
    return;
  }
  const server = process.argv.includes('--preview') ? await preview(config) : await createServer(config);
  if (!process.argv.includes('--preview')) await server.listen();
  server.printUrls();
  console.log('Source: ' + source);
  console.log('Pages: /import-management.html, /lineage-import.html, /lineage-detail.html, /lineage-summary.html');
  for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, async () => {
    if (server.close) await server.close();
    else await new Promise(resolve => server.httpServer.close(resolve));
    process.exit(0);
  });
}
main().catch(error => { console.error(error); process.exitCode = 1; });
