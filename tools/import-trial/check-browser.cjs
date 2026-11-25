const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const { execFileSync } = require('node:child_process');
const { chromium } = require('../../frontend/node_modules/playwright');
const base = 'http://127.0.0.1:8788';
const serial = Date.now().toString();
const app = '客户信息系统';
async function acceptanceSamples() {
  const response = await fetch(base + '/acceptance-samples.zip');
  assert.ok(response.ok);
  const read = 'import base64,io,json,sys,zipfile; z=zipfile.ZipFile(io.BytesIO(sys.stdin.buffer.read())); print(json.dumps({name:base64.b64encode(z.read(name)).decode() for name in z.namelist()}))';
  const files = JSON.parse(execFileSync(process.env.PYTHON || 'python', ['-c', read], { input: Buffer.from(await response.arrayBuffer()), encoding: 'utf8' }));
  const group = prefix => Object.entries(files).filter(([name]) => name.startsWith(prefix)).map(([path, bytes]) => ({name:path.split('/')[1], mimeType:'application/json', buffer:Buffer.from(bytes, 'base64')}));
  const originals = group('01-');
  const repeated = group('02-');
  const updates = group('03-');
  assert.equal(originals.length, 21);
  assert.deepEqual(repeated, originals.slice(0, 3));
  assert.equal(updates.length, 1);
  assert.equal(updates[0].name, originals[0].name);
  assert.notDeepEqual(updates[0].buffer, originals[0].buffer);
  const invalid = group('04-');
  assert.equal(invalid.length, 1);
  assert.throws(() => JSON.parse(invalid[0].buffer), SyntaxError);
  return {originals, repeated, update: updates[0]};
}
function sample(index, updated = false) {
  const id = serial + '-' + String(index).padStart(2, '0');
  const document = { schema_version: '1.0', dataset_id: id, script_name: id + '.sql', derivations: [{ target: 'CUSTOMER.CUSTOMER::ID', sources: [], transform_logic: {} }] };
  if (updated) document.script_name = '更新.sql';
  return { name: '客户-' + id + '.json', mimeType: 'application/json', buffer: Buffer.from(JSON.stringify(document, null, 2) + '\r\n') };
}
async function main() {
  const browser = await chromium.launch({ executablePath: process.env.LINEAGE_BROWSER_PATH || 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',headless: true });
  const page = await browser.newPage({ acceptDownloads: true });
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  page.setDefaultTimeout(18000);
  async function upload(files, update = false, skipped = 0, interruptPolling = false) {
    let formalId;
    let submissions = 0;
    let historyReads = 0;
    const observeSubmit = async route => {
      const response = await route.fetch();
      formalId = (await response.json()).result.id;
      submissions++;
      await route.fulfill({ response });
    };
    const interrupt = route => route.request().url().endsWith('/' + formalId)
      ? route.fulfill({ status: 400, contentType: 'application/json', body: JSON.stringify({code:'400',msg:'模拟状态查询中断'}) })
      : route.continue();
    const holdProcessing = async route => {
      historyReads++;
      const response = await route.fetch();
      const body = await response.json();
      const batch = body.result.rows.find(row => row.id === formalId);
      if (batch) {
        batch.status = 'processing';
      }
      await route.fulfill({ response, json: body });
    };
    if (interruptPolling) {
      await page.route('**/submit?dryRun=false', observeSubmit);
      await page.route('**/import-jobs/*', interrupt);
      await page.route('**/import-history?page=*', holdProcessing);
    }
    await page.getByRole('button', { name: '＋ 新建导入' }).click();
    await page.locator('#import-line').selectOption(app);
    await page.locator('#file-input').setInputFiles(files);
    const submitted = page.waitForResponse(res => res.url().includes('/submit?dryRun=false') && res.request().method() === 'POST', { timeout: 45000 });
    await page.locator('#import-files').click();
    if (update) {
      const select = page.locator('#import-conflicts select').first();
      await select.waitFor();
      assert.equal(await page.locator('#import-view-history').isVisible(), false);
      const option = select.locator('option[value^="update:"]').first();
      await select.selectOption(await option.getAttribute('value'));
      await page.locator('#import-files').click();
    }
    const id = (await (await submitted).json()).result.id;
    if (interruptPolling) {
      await page.getByText('暂时无法查询进度', {exact:true}).waitFor();
      await page.getByRole('button', {name:'查看导入记录'}).click();
      const batch = page.getByRole('row').filter({hasText:'共 21 个文件'}).first();
      await batch.getByText('处理中', {exact:true}).waitFor();
      await page.waitForTimeout(1800);
      assert.equal(historyReads, 1, 'History is fetched once on submission and is not polled');
      await page.unroute('**/import-history?page=*', holdProcessing);
      await page.unroute('**/import-jobs/*', interrupt);
      await page.getByRole('button', {name:'＋ 新建导入'}).click();
      await page.locator('#import-files').click();
    }
    await page.waitForFunction(() => document.querySelector('#import-progress-title').textContent === '导入完成', null, { timeout: 45000 });
    if (interruptPolling) {
      assert.equal(submissions, 1);
      await page.unroute('**/submit?dryRun=false', observeSubmit);
    }
    if (skipped) {
      assert.ok((await page.locator('#import-result').textContent()).includes('已跳过 ' + skipped + ' 份'));
    }
    await page.getByRole('button', { name: '关闭导入' }).click();
    if (interruptPolling) {
      await page.getByRole('row').filter({hasText:'共 21 个文件'}).first().getByText('已完成', {exact:true}).waitFor();
    }
    return id;
  }
  async function download(button) {
    const promise = page.waitForEvent('download');
    await button.click();
    const result = await promise;
    assert.equal(await result.failure(), null);
    return result.path();
  }
  const history = async path => (await (await fetch(base + '/lineage-service/import-history' + path)).json()).result;
  try {
    await page.goto(base);
    const kit = process.argv.includes('--acceptance-samples') ? await acceptanceSamples() : null;
    const originals = kit?.originals || Array.from({length: 21}, (_, index) => sample(index));
    const id = await upload(originals, false, 0, true);
    const duplicate = await upload(kit?.repeated || originals.slice(0, 3), false, 3);
    const duplicates = await history('/'+duplicate+'/files');
    assert.deepEqual(duplicates.rows.map(file => file.outcome), ['duplicate', 'duplicate', 'duplicate']);
    await page.getByText('共 3 个文件，重复跳过 3 个', {exact: true}).first().waitFor();
    const update = kit?.update || sample(0,true);
    const updatedId = await upload([update],true);
    const updatedResponse = await fetch(base + '/lineage-service/import-history/' + updatedId + '/file/0');
    assert.ok(updatedResponse.ok);
    assert.deepEqual(Buffer.from(await updatedResponse.arrayBuffer()), update.buffer);
    await page.reload();
    const row = page.getByRole('row').filter({ hasText: '共 21 个文件' }).first();
    await row.getByText('文件明细').click();
    const details = page.getByRole('region', { name: '文件明细' });
    const batchColumns = await page.getByRole('region', { name: /导入记录/ }).getByRole('columnheader').allTextContents();
    assert.deepEqual(batchColumns.slice(0, 2), ['导入人', '导入时间']);
    const detailsMetadata = await details.locator('.history-meta span').allTextContents();
    assert.deepEqual(detailsMetadata.map(text => text.split(' ')[0]), ['导入人', '导入时间', '导入时应用']);
    assert.equal((await details.getByRole('row').nth(1).getByRole('cell').nth(4).innerText()).trim(), app);
    const selectPage = details.getByRole('checkbox', { name: '全选本页', exact: true });
    const firstFile = details.getByRole('checkbox', { name: '选择 ' + originals[0].name, exact: true });
    const selectionBar = details.getByRole('group', {name:'已选文件操作'});
    assert.equal(await selectionBar.count(), 0);
    await firstFile.check();
    await selectionBar.getByRole('button', {name:'下载已选 ZIP'}).waitFor();
    assert.equal(await selectPage.evaluate(input => input.indeterminate), true);
    await selectPage.check();
    await details.getByText('已选 20 个', {exact:false}).waitFor();
    await details.getByRole('button',{name:'下一页'}).click();
    await details.getByText(originals[20].name, {exact:true}).waitFor();
    await selectionBar.getByText('本页已选 0 个', {exact:true}).waitFor();
    assert.equal(await selectPage.isChecked(), false);
    await selectPage.check();
    await details.getByText('已选 21 个', {exact:false}).waitFor();
    await details.getByRole('button', {name:'上一页'}).click();
    await firstFile.waitFor();
    assert.equal(await selectPage.isChecked(), true);
    await selectPage.uncheck();
    await details.getByText('已选 1 个 ·', {exact:false}).waitFor();
    await firstFile.check();
    const zip = await download(page.getByText('下载已选 ZIP'));
    const verify = (archive, expected) => {
      const result = JSON.parse(execFileSync(process.env.PYTHON || 'python',['-c','import hashlib,json,sys,zipfile; z=zipfile.ZipFile(sys.argv[1]);print(json.dumps({n:hashlib.sha256(z.read(n)).hexdigest() for n in z.namelist()}))',archive],{encoding:'utf8'}));
      assert.deepEqual(result, Object.fromEntries(expected.map(file => [file.name, require('node:crypto').createHash('sha256').update(file.buffer).digest('hex')])));
    };
    verify(zip,[originals[0],originals[20]]);
    verify(await download(page.getByText('下载全部 ZIP')), originals);
    await page.getByRole('searchbox').fill(originals[0].name);
    await page.getByRole('button',{name:'搜索',exact:true}).click();
    await details.getByText(originals[0].name, {exact:true}).waitFor();
    assert.deepEqual(await fs.readFile(await download(details.getByText('下载原件'))),originals[0].buffer);
    verify(await download(page.getByText('下载匹配项 ZIP')),[originals[0]]);
    await details.getByText('匹配 1 个文件，原始大小', {exact: false}).waitFor();
    await details.getByText('整批 21 个文件，原始大小', {exact: false}).waitFor();
    assert.equal((await history('')).rows.find(record => record.id === id).bytes, originals.reduce((sum, file) => sum + file.buffer.length, 0));
    verify(await download(page.getByText('下载全部 ZIP')), originals);
    await page.getByRole('searchbox').fill('不存在的文件名');
    await page.getByRole('button',{name:'搜索',exact:true}).click();
    await details.getByText('没有匹配的文件').waitFor();
    assert.equal(await details.getByText('下载匹配项 ZIP').count(), 0);
    verify(await download(page.getByText('下载已选 ZIP')), [originals[0], originals[20]]);
    await page.getByRole('searchbox').fill('');
    await page.getByRole('button',{name:'搜索',exact:true}).click();
    await page.getByText('更正已选应用').click();
    const dialog = page.getByRole('dialog',{name:'更正应用'});
    await dialog.getByLabel('目标应用').selectOption('账务系统');
    assert.equal(await dialog.getByRole('combobox').count(), 1);
    const preview = page.waitForRequest(request => request.url().endsWith('/document-files/reassign/preview'));
    await dialog.getByText('检查更正').click();
    assert.equal(Object.hasOwn((await preview).postDataJSON(), 'schema'), false);
    const submission = page.waitForRequest(request => request.url().endsWith('/document-files/reassign'));
    await dialog.getByText('确认更正').click();
    assert.equal(Object.hasOwn((await submission).postDataJSON(), 'schema'), false);
    await dialog.waitFor({state:'hidden'});
    const file = (await history('/'+id+'/files')).rows[0];
    assert.equal(file.application,'账务系统');
    assert.equal(file.schema,'CUSTOMER');
    assert.ok(file.corrected);
    const batch = (await history('')).rows.find(record => record.id === id);
    assert.ok(batch.actor);
    assert.equal(file.correctedBy, batch.actor);
    await details.getByText(batch.actor + '更正', {exact: false}).waitFor();
    assert.equal((await history('/'+duplicate+'/files')).rows[0].doc,file.doc);
    assert.equal((await history('')).rows.find(row=>row.id===id).application,app);
    assert.deepEqual(errors,[]);
    console.log('PASS: browser import, duplicate, update, historical bytes, cross-page ZIP, search, batch correction, refresh');
  } finally {
    await browser.close();
  }
}
main().catch(error => { console.error(error); process.exitCode = 1; });
