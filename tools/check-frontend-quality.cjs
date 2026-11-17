// Local checks aligned with the seven rules visible in the intranet screenshots.
const fs = require('node:fs/promises');
const path = require('node:path');
const { pathToFileURL } = require('node:url');
const { createHash } = require('node:crypto');
const { ESLint } = require('../frontend/node_modules/eslint');
const sonar = require('../frontend/node_modules/eslint-plugin-sonarjs');
const vueParser = require('../frontend/node_modules/vue-eslint-parser');
const globals = require('../frontend/node_modules/globals');
const root = path.resolve(__dirname, '..');
const source = path.join(root, 'var/前端三组件交付-20261111/血缘前端三组件源码迁移包/血缘前端三组件源码迁移包');
const output = path.join(root, 'var/frontend-components-validation-20261112');

async function main() {
  const { default: stylistic } = await import(pathToFileURL(require.resolve('../frontend/node_modules/@stylistic/eslint-plugin')).href);
  const rules = {
    'default-param-last': 'error', // S1788
    'sonarjs/no-dead-store': 'error', // S1854
    '@stylistic/no-extra-semi': 'error', // S1116
    'sonarjs/function-name': ['error', { format: '^[a-z][a-zA-Z0-9]*$' }], // S100
    'sonarjs/max-lines-per-function': ['error', { maximum: 200 }], // S138
    'no-debugger': 'error', // S1525 / S4507
    '@stylistic/max-statements-per-line': ['error', { max: 1 }], // S122
    'no-unused-vars': ['error', { args: 'none', caughtErrors: 'none', varsIgnorePattern: '^defineProps$' }],
    'no-undef': 'error',
  };
  const checker = new ESLint({ cwd: source, overrideConfigFile: true, overrideConfig: [
    { files: ['**/*.js', '**/*.vue'], plugins: { sonarjs: sonar, '@stylistic': stylistic },
      languageOptions: { ecmaVersion: 'latest', sourceType: 'module', globals: globals.browser }, rules },
    { files: ['**/*.vue'], languageOptions: { parser: vueParser, parserOptions: { ecmaVersion: 'latest', sourceType: 'module' } } },
  ] });
  const results = await checker.lintFiles(['src/**/*.js', 'src/**/*.vue', 'examples/**/*.vue']);
  const findings = results.flatMap(result => result.messages.map(message => ({
    file: path.relative(source, result.filePath).split(path.sep).join('/'),
    line: message.line, column: message.column, rule: message.ruleId, message: message.message,
  })));
  const sourceHashes = {};
  for (const result of results) sourceHashes[path.relative(source, result.filePath).split(path.sep).join('/')] =
    createHash('sha256').update(await fs.readFile(result.filePath)).digest('hex');
  const counts = {};
  for (const item of findings) counts[item.rule || 'parse-error'] = (counts[item.rule || 'parse-error'] || 0) + 1;
  const report = { status: findings.length ? 'failed' : 'passed', checkedAt: new Date().toISOString(), source,
    scope: '迁移包 src 和 examples 的全部 JavaScript/Vue；未运行内网完整规则集',
    rules, files: results.length, counts, findings, sourceHashes,
    externalFilesNotAvailable: ['dual-label-node.js（截图 S1854）', 'index.vue（截图 S1525）'] };
  await fs.mkdir(output, { recursive: true });
  const filename = process.argv.includes('--baseline') ? 'quality-baseline.json' : 'quality-report.json';
  await fs.writeFile(path.join(output, filename), JSON.stringify(report, null, 2));
  console.log(JSON.stringify({ status: report.status, files: results.length, counts, findings: findings.slice(0, 25), report: path.join(output, filename) }));
  if (findings.length && !process.argv.includes('--baseline')) process.exitCode = 1;
}
main().catch(error => { console.error(error); process.exitCode = 1; });
