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
    const catalogReads = [];
    const trackCatalog = request => {
      const path = new URL(request.url()).pathname;
      if (path.startsWith('/lineage-service/catalogs/') || path.endsWith('/import-limits')) {
        catalogReads.push(path.slice('/lineage-service/'.length));
      }
    };
    page.on('request', trackCatalog);
    await page.getByRole('button', { name: '＋ 新建导入' }).click();
    await page.locator('#import-line').selectOption(app);
    if (interruptPolling) {
      assert.deepEqual(catalogReads.sort(), ['catalogs/applications', 'import-limits']);
    } else {
      assert.ok(!catalogReads.includes('catalogs/metadata'));
    }
    catalogReads.length = 0;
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
    page.off('request', trackCatalog);
    assert.equal(catalogReads.filter(path => path === 'catalogs/metadata').length, 1);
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
    await page.route('**/catalogs/applications', route => route.fulfill({json:{code:'0',msg:'success',result:[]}}), {times:1});
    await page.getByRole('button', {name:'＋ 新建导入'}).click();
    await page.locator('#import-application-help').filter({hasText:'暂无可用应用'}).waitFor();
    assert.equal(await page.locator('#import-line option').count(), 1);
    assert.equal(await page.locator('#import-line').inputValue(), '');
    await page.reload();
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
    const applicationReads = [];
    const trackApplications = request => {
      if (new URL(request.url()).pathname === '/lineage-service/catalogs/applications') {
        applicationReads.push(request.method());
      }
    };
    page.on('request', trackApplications);
    await page.reload({waitUntil:'networkidle'});
    assert.deepEqual(applicationReads, [], 'Loading batch history must not initialize the new import dialog');
    const row = page.getByRole('row').filter({ hasText: '共 21 个文件' }).first();
    const batchColumns = await page.getByRole('region', { name: /导入记录/ }).getByRole('columnheader').allTextContents();
    assert.deepEqual(batchColumns.slice(0, 3), ['序号', '导入人', '导入时间']);
    const batchPager = page.getByRole('navigation', {name:'导入记录分页'});
    const opener = row.getByRole('button', {name:'文件明细'});
    const details = page.getByRole('dialog', {name:'文件明细'});
    assert.equal(await details.count(), 0);
    await opener.click();
    await details.waitFor();
    assert.ok(await details.evaluate(element => element.matches(':modal')));
    assert.ok(await opener.evaluate(button => {
      button.focus();
      return document.activeElement.closest('dialog')?.matches(':modal');
    }));
    await page.keyboard.press('Escape');
    await details.waitFor({state:'hidden'});
    assert.ok(await opener.evaluate(element => element === document.activeElement));
    await opener.click();
    const detailsMetadata = await details.locator('.history-meta span').allTextContents();
    assert.deepEqual(detailsMetadata.map(text => text.split(' ')[0]), ['导入人', '导入时间', '导入时应用']);
    assert.equal((await details.getByRole('row').nth(1).getByRole('cell').nth(5).innerText()).trim(), app);
    const filePager = details.getByRole('navigation', {name:'文件明细分页'});
    const sizeSelect = filePager.getByLabel('每页条数');
    const fileRows = details.locator('tbody tr');
    const indexColumn = details.locator('tbody .history-index');
    assert.equal(await sizeSelect.inputValue(), '10');
    assert.deepEqual(await sizeSelect.locator('option').evaluateAll(options => options.map(option => option.value)), ['10','20','30','40','50','100']);
    assert.equal(await fileRows.count(), 10);
    await filePager.getByRole('button', {name:'第 2 页',exact:true}).click();
    await indexColumn.first().filter({hasText:/^11$/}).waitFor();
    const jumpInput = filePager.getByLabel('跳转页码');
    await jumpInput.fill('99');
    await jumpInput.press('Enter');
    await indexColumn.first().filter({hasText:/^21$/}).waitFor();
    assert.equal(await fileRows.count(), 1);
    assert.ok(await filePager.getByRole('button', {name:'下一页'}).isDisabled());
    for (const size of [30,40,50,100,20]) {
      await sizeSelect.selectOption(String(size));
      await indexColumn.first().filter({hasText:/^1$/}).waitFor();
      assert.equal(await fileRows.count(), Math.min(21, size));
    }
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
    assert.equal(await details.getByRole('button', {name: /更正/}).count(), 0);
    await details.getByRole('button', {name:'关闭明细'}).click();
    await details.waitFor({state:'hidden'});
    assert.equal(await batchPager.getByLabel('每页条数').inputValue(), '10');
    const changeReads = [];
    const trackChange = request => {
      const pathname = new URL(request.url()).pathname;
      if (pathname.startsWith('/lineage-service/')) {
        changeReads.push(pathname.slice('/lineage-service/'.length));
      }
    };
    page.on('request', trackChange);
    await row.getByRole('button', {name: '更正整批应用'}).click();
    const dialog = page.getByRole('dialog',{name:'更正整批应用'});
    await dialog.getByText('当前归属：' + app, {exact:true}).waitFor();
    const sharedNotice = dialog.getByText('其他批次中引用同一文档的文件也会显示新的应用归属。', {exact:true});
    assert.equal(await sharedNotice.count(), 0);
    await dialog.getByLabel('目标应用').selectOption('账务系统');
    await dialog.getByRole('button', {name:'取消'}).click();
    assert.deepEqual(applicationReads, ['GET'], 'Exactly one application list read from page reload through first correction');
    page.off('request', trackApplications);
    assert.deepEqual(changeReads, ['catalogs/applications']);
    changeReads.length = 0;
    await row.getByRole('button', {name:'更正整批应用'}).click();
    await dialog.getByLabel('目标应用').selectOption('账务系统');
    assert.deepEqual(changeReads, ['catalogs/applications']);
    assert.equal(await dialog.getByRole('combobox').count(), 1);
    await page.route('**/document-files/reassign/preview', route => route.fulfill({
      json: {code:'0', msg:'success', result:{canApply:false, changed:1, items:[
        {filename:originals[0].name, status:'changed', reason:'可以更正'},
        {filename:originals[20].name, status:'conflict', reason:'目标归属已存在同一文档'},
      ]}},
    }), {times:1});
    await dialog.getByText('检查更正').click();
    await dialog.getByText(originals[20].name + '：目标归属已存在同一文档', {exact:true}).waitFor();
    assert.deepEqual(changeReads.slice(1, -1).sort(), ['catalogs/metadata', 'import-history/' + id + '/documents']);
    assert.equal(changeReads.at(-1), 'document-files/reassign/preview');
    assert.equal(await dialog.getByRole('button', {name:'确认更正'}).count(), 0);
    const preview = page.waitForRequest(request => request.url().endsWith('/document-files/reassign/preview'));
    await dialog.getByText('检查更正').click();
    const reviewed = (await preview).postDataJSON();
    assert.equal(Object.hasOwn(reviewed, 'schema'), false);
    assert.equal(new Set(reviewed.documents.map(doc => doc.datasetId)).size, 21);
    await sharedNotice.waitFor();
    await dialog.getByText('确认将整批应用更正为「账务系统」？', {exact:true}).waitFor();
    assert.doesNotMatch(await dialog.innerText(), /\d+\s*份/);
    const reviewReads = changeReads.length;
    await dialog.getByLabel('目标应用').selectOption(app);
    assert.equal(await dialog.getByRole('button', {name:'确认更正'}).count(), 0);
    assert.equal(await sharedNotice.count(), 0);
    await dialog.getByLabel('目标应用').selectOption('账务系统');
    assert.equal(changeReads.length, reviewReads);
    const finalPreview = page.waitForRequest(request => request.url().endsWith('/document-files/reassign/preview'));
    await dialog.getByText('检查更正').click();
    const finalPayload = (await finalPreview).postDataJSON();
    await dialog.getByText('确认更正').waitFor();
    changeReads.length = 0;
    const submission = page.waitForRequest(request => request.url().endsWith('/document-files/reassign'));
    const statusReads = [];
    let correctionSubmissions = 0;
    page.on('request', request => {
      if (request.method() === 'POST' && request.url().endsWith('/document-files/reassign')) {
        correctionSubmissions++;
      }
    });
    await page.route('**/import-jobs/*', route => {
      statusReads.push({url: route.request().url(), time: performance.now()});
      if (statusReads.length <= 2) {
        return route.fulfill({json: {code:'0', msg:'success', result:{status:'running', phase:'writing', elapsedMillis:statusReads.length * 1000}}});
      }
      if (statusReads.length === 3) {
        return route.fulfill({status:503, json:{code:'503',msg:'模拟进度查询中断'}});
      }
      return route.continue();
    });
    await dialog.getByText('确认更正').click();
    const confirmed = (await submission).postDataJSON();
    assert.equal(changeReads[0], 'document-files/reassign');
    page.off('request', trackChange);
    assert.ok(confirmed.previewToken);
    assert.deepEqual(confirmed, {...finalPayload, previewToken:confirmed.previewToken});
    assert.equal(Object.hasOwn(confirmed, 'schema'), false);
    assert.deepEqual(confirmed.documents, reviewed.documents);
    await dialog.waitFor({state:'hidden'});
    await row.getByText('更正中 · 查看进度', {exact:true}).click();
    await row.getByText('正在写入血缘数据', {exact:false}).waitFor();
    assert.equal(await row.getByRole('button', {name:'更正整批应用'}).count(), 0);
    await row.getByRole('button', {name:'文件明细'}).click();
    await details.getByRole('link', {name:'下载全部 ZIP'}).waitFor();
    await details.getByRole('button', {name:'关闭明细'}).click();
    await row.getByText('已用时 2 秒', {exact:true}).waitFor();
    assert.ok(statusReads[1].time - statusReads[0].time >= 7400, 'Wait for the import job polling interval');
    await page.reload();
    await row.getByText('暂时无法查询进度，后台任务可能仍在执行。', {exact:true}).waitFor();
    assert.equal(await row.getByRole('button', {name:'更正整批应用'}).count(), 0);
    const successNotice = page.getByRole('region', {name:/导入记录/}).locator('header').getByRole('status');
    assert.equal(await successNotice.textContent(), '');
    await row.getByRole('button', {name:'重新查询进度'}).click();
    const completed = successNotice.filter({hasText:'整批应用已更正'});
    await completed.waitFor();
    const actions = row.getByRole('cell').last();
    assert.deepEqual(await actions.getByRole('button').allTextContents(), ['文件明细', '更正整批应用']);
    assert.equal(await actions.getByRole('status').count(), 0);
    assert.equal(correctionSubmissions, 1);
    assert.equal(new Set(statusReads.map(read => read.url)).size, 1);
    assert.ok(statusReads.length >= 4);
    const file = (await history('/'+id+'/files')).rows[0];
    assert.equal(file.application,'账务系统');
    assert.equal(file.schema,'CUSTOMER');
    assert.ok(file.corrected);
    const batch = (await history('')).rows.find(record => record.id === id);
    assert.ok(batch.actor);
    assert.equal(file.correctedBy, batch.actor);
    await row.getByRole('cell', {name:'账务系统', exact:true}).waitFor();
    assert.deepEqual(batch.ownership, [{application:'账务系统',documents:21}]);
    const lastPage = await history('/'+id+'/files?page=2');
    assert.equal(lastPage.rows[0].application, '账务系统');
    const shared = await history('/'+duplicate+'/files');
    assert.ok(shared.rows.every(item => item.application === '账务系统'));
    await row.getByRole('button', {name:'文件明细'}).click();
    await page.getByRole('searchbox').fill(originals[0].name);
    await page.getByRole('button',{name:'搜索',exact:true}).click();
    const correctedRow = details.getByRole('row').filter({hasText: originals[0].name});
    const downloadCell = correctedRow.getByRole('cell').last();
    await downloadCell.getByRole('link', {name:'下载原件', exact:true}).waitFor();
    assert.equal((await downloadCell.innerText()).trim(), '下载原件');
    assert.deepEqual(await fs.readFile(await download(downloadCell.getByRole('link'))), originals[0].buffer);
    assert.equal((await history('/'+duplicate+'/files')).rows[0].doc,file.doc);
    assert.equal((await history('')).rows.find(row=>row.id===id).application,app);
    await details.getByRole('button', {name:'关闭明细'}).click();
    await completed.waitFor({state:'hidden', timeout:8000});
    await page.route('**/document-files/reassign', route => route.fulfill({json:{code:'0',msg:'success',result:{id:'regression-failed-job'}}}), {times:1});
    await page.route('**/import-jobs/regression-failed-job', route => route.fulfill({json:{code:'0',msg:'success',result:{status:'failed',error:'模拟写入失败'}}}));
    await row.getByRole('button', {name:'更正整批应用'}).click();
    await dialog.getByLabel('目标应用').selectOption(app);
    await dialog.getByRole('button', {name:'检查更正'}).click();
    await dialog.getByRole('button', {name:'确认更正'}).click();
    await row.getByRole('alert').filter({hasText:'模拟写入失败'}).waitFor();
    assert.equal(await successNotice.textContent(), '');
    await row.getByRole('button', {name:'重新更正'}).click();
    await dialog.getByLabel('目标应用').selectOption(app);
    await dialog.getByRole('button', {name:'检查更正'}).waitFor();
    assert.equal(await dialog.getByRole('button', {name:'确认更正'}).count(), 0);
    assert.equal(correctionSubmissions, 2);
    await dialog.getByRole('button', {name:'取消'}).click();
    assert.deepEqual(errors,[]);
    console.log('PASS: browser import, duplicate, update, historical bytes, cross-page ZIP, search, batch correction, refresh');
  } finally {
    await browser.close();
  }
}
main().catch(error => { console.error(error); process.exitCode = 1; });
