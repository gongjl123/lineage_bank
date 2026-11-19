// Keep the established workflow contract fixtures while loading the actual ES-module sources.
// Only module syntax is adapted for vm; production logic is executed unchanged.
const fs = require('node:fs');
const path = require('node:path');
const src = path.resolve(__dirname, '../frontend/src');
const modules = {
  'response.js': ['utils/lineage/services', 'LineageResponse'],
  'consistency.js': ['utils/lineage/services', 'LineageConsistency'],
  'asset-context.js': ['utils/lineage/services', 'LineageAsset'],
  'import.js': ['utils/lineage/controllers', 'LineageImportController'],
  'documents.js': ['utils/lineage/controllers', 'LineageDocumentManager'],
  'config.js': ['utils', 'LineageConfig'],
  'auth.js': ['utils', 'LineageAuth'],
  'errorCode.js': ['utils', 'errorCode'],
  'request.js': ['utils', 'LineageRequest'],
  'lineage.js': ['api', 'LineageApi'],
};

function source(name) {
  const [directory, binding] = modules[name];
  let text = fs.readFileSync(path.join(src, directory, name), 'utf8');
  const exported = text.match(/^export default (\w+);/m)?.[1] || binding;
  const imports = [...text.matchAll(/^import (\w+) from ['"](.+)['"];$/gm)];
  text = text.replace(/^import .+;\r?\n/gm, '').replace(/^export default .+;\r?\n?/gm, '').replace(/^export class /gm, 'class ');
  let dependencies = '';
  for (const [, imported, location] of imports) {
    const key = location === 'axios' ? 'axios' : modules[path.basename(location)][1];
    dependencies += location === 'axios'
      ? 'if (!window.axios) {\n' + fs.readFileSync(path.join(src, '../node_modules/axios/dist/axios.min.js'), 'utf8') + '\nwindow.axios = globalThis.axios;\n}\n'
      : source(path.basename(location));
    text = text.replace(new RegExp('\\b' + imported + '\\b', 'g'), 'window.' + key);
  }
  text = text.replaceAll('import.meta.env', '(window.__testEnv || {})');
  return 'if (!window.' + binding + ') {\n' + dependencies + '\n(() => {\n' + text
    + '\nwindow.' + binding + ' = ' + exported + ';\n})();\n}\n';
}

// Existing workflow fixtures still describe HTTP as fetch replies. Only this test
// adapter translates them; Axios transforms/interceptors and application code run unchanged.
function install(context) {
  const axios = require('../frontend/node_modules/axios/dist/node/axios.cjs');
  context.window.axios = axios.create({ adapter: config => {
    const controller = new AbortController();
    return new Promise((resolve, reject) => {
      const cancel = () => { controller.abort(); reject(new axios.CanceledError()); };
      config.signal?.addEventListener('abort', cancel, { once: true });
      const timer = setTimeout(() => {
        reject(new axios.AxiosError('timeout', 'ECONNABORTED', config)); controller.abort();
      }, config.timeout || 20000);
      const finish = () => { clearTimeout(timer); config.signal?.removeEventListener('abort', cancel); };
      Promise.resolve().then(async () => {
        const response = await context.fetch(config.url, {
          method: config.method.toUpperCase(), body: config.data,
          headers: new Headers(config.headers.toJSON()), signal: controller.signal, cache: 'no-store',
        });
        let data;
        try { data = await response.json(); }
        catch (error) {
          if (error.name !== 'SyntaxError') throw error;
          data = '<invalid-json-fixture>';
        }
        const headers = {};
        for (const key of ['content-type', 'X-Lineage-Epoch', 'X-Lineage-Revision']) {
          const value = response.headers?.get(key);
          if (value != null) headers[key] = value;
        }
        const result = { data, status: response.status || 200, headers, config };
        if (config.validateStatus && !config.validateStatus(result.status)) {
          throw new axios.AxiosError('HTTP ' + result.status, 'ERR_BAD_RESPONSE', config, null, result);
        }
        resolve(result);
      }).catch(reject).finally(finish);
    });
  } });
  // axios.create instances do not inherit these static helpers.
  context.window.axios.isCancel = axios.isCancel;
}

function templates() {
  return fs.readdirSync(path.join(src, 'components')).filter(name => name.endsWith('.vue'))
    .map(name => fs.readFileSync(path.join(src, 'components', name), 'utf8')).join('\n');
}
module.exports = { source, templates, install };
