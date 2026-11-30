import { cp, mkdir, readFile, readdir, rm } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const project = fileURLToPath(new URL('../../', import.meta.url));
const dist = path.join(project, 'frontend/dist');
const target = path.join(project, 'val-start/src/main/resources/static');
const generated = path.join(target, 'assets/vue');
const entries = ['index.html', 'asset-preview.html', 'json-import.html', 'import-dialog-preview.html',
  'lineage-import.html', 'lineage-detail.html', 'lineage-summary.html', 'import-management.html', 'new-import-button.html'];

// Validate all entry files first. Never empty the Java static directory: it may contain host resources.
for (const entry of entries) {
  const html = await readFile(path.join(dist, entry), 'utf8');
  if (!html.includes('type="module"') || !html.includes('assets/vue/')) throw new Error('Invalid Vue entry: ' + entry);
}
const assets = await readdir(path.join(dist, 'assets/vue'));
if (!assets.some(name => name.endsWith('.js'))) throw new Error('Build assets are missing');
if (!generated.startsWith(target + path.sep) || path.relative(target, generated) !== path.join('assets', 'vue')) {
  throw new Error('Refusing to clean a path outside the generated asset directory');
}
await mkdir(generated, { recursive: true });
// Only this generated subdirectory belongs to the Vue build.
await rm(generated, { recursive: true, force: true });
await cp(path.join(dist, 'assets/vue'), generated, { recursive: true });
for (const entry of entries) await cp(path.join(dist, entry), path.join(target, entry));

// Exact filenames from the retired standalone UI; current source lives in the component delivery tree.
for (const name of ['app.js', 'asset-context.js', 'asset-preview.js', 'business.js', 'consistency.js',
  'documents.js', 'import.js', 'response.js', 'style.css', 'asset-preview.css']) {
  await rm(path.join(target, 'assets', name), { force: true });
}
console.log('Vue production assets synchronized to val-start/src/main/resources/static');
