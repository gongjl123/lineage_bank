<script setup>
import { ref, computed, watch, onMounted, onBeforeUnmount } from 'vue';
import NewImportButton from '@/components/Lineage/newImportButton.vue';
import HistoryPagination from '@/components/Lineage/historyPagination.vue';
import { getImportHistory, getImportFiles, getBatchDocuments, downloadImportFile, downloadImportZip, reviewApplication, changeApplication } from '@/api/lineageView/import-history.js';
import { downFileByKey } from '@/utils/downFile';
import { getApplications, getMetadata } from '@/api/lineageView/lineage.js';
import LineageResponse from '@/utils/lineage/services/response.js';
import { useBatchCorrections } from '@/utils/lineage/services/batch-corrections.js';
import '@/assets/styles/lineage-components.scss';
const data = LineageResponse.data;
const batches = ref({ rows: [], total: 0 });
const files = ref({ rows: [], total: 0, bytes: 0 });
const page = ref(1);
const pageSize = ref(10);
const filePageSize = ref(10);
const batchOffset = ref(0);
const filePage = ref(1);
const active = ref('');
const search = ref('');
const query = ref('');
const selected = ref(new Map());
const selectedBytes = computed(() => Array.from(selected.value.values()).reduce((sum, file) => sum + file.size, 0));
const pageSelectedCount = computed(() => files.value.rows.filter((file) => selected.value.has(file.item)).length);
const allPageSelected = computed(() => files.value.rows.length > 0 && pageSelectedCount.value === files.value.rows.length);
const current = computed(() => batches.value.rows.find((row) => row.id === active.value));
const error = ref('');
const fileError = ref('');
const downloadError = ref('');
const downloading = ref(false);
let downloadRequest;
const busy = ref(true);
const loading = ref(false);
const filesDialog = ref(null);
const changeDialog = ref(null);
const applications = ref([]);
const changeBatch = ref(null);
const target = ref('');
const changing = ref(false);
const documents = ref(null);
const ownership = computed(() => changeBatch.value?.ownership ?? []);
const hasDocuments = computed(() => documents.value === null ? ownership.value.some((group) => group.documents > 0) : documents.value.length > 0);
const sourceApplications = computed(() => [...new Set((documents.value ?? ownership.value).map((item) => item.application || '未记录'))].join('、'));
const affectsOtherBatches = computed(() => documents.value?.some((doc) => doc.shared && doc.application !== target.value));
let scopeRequest;
const review = ref(null);
const moveMessage = ref('');
const outcomes = { duplicate: '内容相同，已跳过', imported: '已导入', updated: '已更新', skipped: '手动跳过', empty: '空文件已跳过', failed: '导入失败', uncommitted: '本批未写入' };
let listRequest;
let detailRequest;
const correctionNotice = ref('');
let noticeTimer;
const corrections = useBatchCorrections(refresh, showCorrectionSuccess);
const jobs = corrections.jobs;
function showCorrectionSuccess() {
  clearTimeout(noticeTimer);
  correctionNotice.value = '整批应用已更正';
  noticeTimer = setTimeout(() => {
    correctionNotice.value = '';
  }, 5000);
}
function summaryParts(batch) {
  const labels = { duplicate: '重复跳过', added: '新增', updated: '更新', skipped: '手动跳过', empty: '空文件跳过', failed: '失败', uncommitted: '本批未写入' };
  return Object.entries(labels).filter(([key]) => batch[key] > 0).map(([key, label]) => label + ' ' + batch[key] + ' 个');
}
function sizeText(bytes) {
  if (bytes < 1024) {
    return bytes + ' B';
  }
  if (bytes < 1048576) {
    return (bytes / 1024).toFixed(1) + ' KiB';
  }
  return (bytes / 1048576).toFixed(1) + ' MiB';
}
function dateText(stamp) {
  return new Date(stamp).toLocaleString('zh-CN', { hour12: false, timeZone: 'Asia/Shanghai' });
}
function message(reason) {
  return reason?.message || String(reason);
}
function batchPage(result) {
  if (result == null || (result.total === 0 && result.rows == null)) {
    return { rows: [], total: 0 };
  }
  if (!Array.isArray(result.rows) || !Number.isSafeInteger(result.total) || result.total < 0) {
    throw new Error('导入记录返回格式异常，请刷新重试。');
  }
  return result;
}
async function loadBatches() {
  listRequest?.abort();
  const request = new AbortController();
  listRequest = request;
  busy.value = !batches.value.rows.length;
  error.value = '';
  try {
    const result = batchPage(data(await getImportHistory(page.value, request.signal, pageSize.value)));
    if (!request.signal.aborted) {
      const last = Math.max(1, Math.ceil(result.total / pageSize.value));
      if (page.value > last) {
        page.value = last;
        return;
      }
      batchOffset.value = (page.value - 1) * pageSize.value;
      batches.value = result;
      for (const batch of result.rows) {
        corrections.restore(batch.id);
      }
    }
  } catch (reason) {
    if (!request.signal.aborted) {
      const detail = typeof reason === 'string' ? reason.trim() : reason?.message;
      error.value = detail && !/^error$/i.test(detail) ? detail : '导入记录加载失败，请刷新重试。';
    }
  } finally {
    if (!request.signal.aborted) {
      busy.value = false;
    }
  }
}
async function loadFiles() {
  detailRequest?.abort();
  if (!active.value) {
    return;
  }
  const request = new AbortController();
  detailRequest = request;
  loading.value = true;
  try {
    const params = { page: filePage.value, pageSize: filePageSize.value, q: query.value };
    const result = data(await getImportFiles(active.value, params, request.signal));
    if (!request.signal.aborted) {
      const last = Math.max(1, Math.ceil(result.total / filePageSize.value));
      if (filePage.value > last) {
        filePage.value = last;
        return;
      }
      files.value = result;
      fileError.value = '';
    }
  } catch (reason) {
    if (!request.signal.aborted) {
      fileError.value = message(reason);
    }
  } finally {
    if (!request.signal.aborted) {
      loading.value = false;
    }
  }
}
function refresh() {
  loadBatches();
  loadFiles();
}
function onSubmit() {
  if (page.value === 1) {
    loadBatches();
  } else {
    page.value = 1;
  }
}
function openFiles(id) {
  if (id && id === active.value) {
    loadFiles();
    return;
  }
  active.value = id;
  downloadRequest?.abort();
  downloading.value = false;
  downloadError.value = '';
  filePage.value = 1;
  selected.value = new Map();
  search.value = '';
  query.value = '';
  files.value = { rows: [], total: 0, bytes: 0 };
  fileError.value = '';
}
function filter() {
  filePage.value = 1;
  query.value = search.value.trim();
}
function toggle(file) {
  if (selected.value.has(file.item)) {
    selected.value.delete(file.item);
  } else {
    selected.value.set(file.item, file);
  }
}
function setPageSelection(checked) {
  for (const file of files.value.rows) {
    if (checked) {
      selected.value.set(file.item, file);
    } else {
      selected.value.delete(file.item);
    }
  }
}
async function download(selection) {
  if (downloading.value) {
    return;
  }
  const controller = new AbortController();
  const batch = active.value;
  downloadRequest = controller;
  downloading.value = true;
  downloadError.value = '';
  try {
    let response;
    let filename;
    if (selection.file) {
      response = await downloadImportFile(batch, selection.file.item, controller.signal);
      filename = selection.file.name.split(/[\\/]/).pop() || '导入原件';
    } else {
      response = await downloadImportZip(batch, selection, controller.signal);
      filename = '导入原件-' + batch.slice(0, 8) + '.zip';
    }
    const blob = response?.data;
    const type = blob?.type?.split(';')[0].toLowerCase();
    if (!(blob instanceof Blob) || !['application/octet-stream', 'application/zip'].includes(type)) {
      throw new Error('下载接口未返回文件，请检查登录状态和接口地址。');
    }
    if (!controller.signal.aborted) {
      downFileByKey(response, filename);
    }
  } catch (reason) {
    if (!controller.signal.aborted) {
      downloadError.value = message(reason);
    }
  } finally {
    if (downloadRequest === controller) {
      downloading.value = false;
    }
  }
}
async function openChange(batch) {
  if (corrections.pending(batch.id)) {
    return;
  }
  scopeRequest?.abort();
  const request = new AbortController();
  scopeRequest = request;
  changeBatch.value = batch;
  documents.value = null;
  review.value = null;
  target.value = '';
  applications.value = [];
  moveMessage.value = '正在读取应用列表…';
  changeDialog.value.showModal();
  changing.value = true;
  try {
    const { signal } = request;
    const available = await getApplications({ signal });
    if (signal.aborted) {
      return;
    }
    applications.value = data(available);
    moveMessage.value = applications.value.length ? '' : '暂无可选应用。';
  } catch (reason) {
    if (!request.signal.aborted) {
      moveMessage.value = message(reason);
    }
  } finally {
    if (!request.signal.aborted) {
      changing.value = false;
    }
  }
}
function chooseTarget() {
  documents.value = null;
  review.value = null;
  moveMessage.value = '';
}
async function checkChange() {
  const { signal } = scopeRequest;
  moveMessage.value = '正在检查应用归属…';
  const [metadata, scope] = await Promise.all([getMetadata({ signal }), getBatchDocuments(changeBatch.value.id, signal)]);
  if (signal.aborted) {
    return;
  }
  documents.value = data(scope).documents;
  if (!documents.value.length) {
    moveMessage.value = '这批没有可更正的生效文档。';
    return;
  }
  const payload = {
    documents: documents.value.map((doc) => ({ datasetId: doc.doc, hash: doc.hash })),
    application: target.value,
    catalogVersion: data(metadata).version,
  };
  const result = data(await reviewApplication(payload));
  if (result.can_apply && result.changed > 0) {
    review.value = { ...payload, previewToken: result.preview_token };
    moveMessage.value = '确认将整批应用更正为「' + target.value + '」？';
  } else {
    const blocked = result.items?.find((item) => ['conflict', 'stale', 'missing'].includes(item.status));
    moveMessage.value = blocked ? (blocked.filename || blocked.dataset_id) + '：' + blocked.reason : '整批文档已属于目标应用。';
  }
}
async function move() {
  if (changing.value) {
    return;
  }
  changing.value = true;
  try {
    if (!review.value) {
      await checkChange();
      return;
    }
    moveMessage.value = '正在复核并提交整批更正…';
    const payload = review.value;
    await corrections.submit(changeBatch.value.id, async () => data(await changeApplication(payload)));
    review.value = null;
    changeDialog.value?.close();
  } catch (reason) {
    review.value = null;
    moveMessage.value = message(reason);
  } finally {
    changing.value = false;
  }
}
watch([page, pageSize], () => {
  openFiles('');
  loadBatches();
});
watch(filesDialog, (dialog) => {
  dialog?.showModal();
}, { flush: 'post' });
watch([active, filePage, filePageSize, query], loadFiles);
onMounted(loadBatches);
onBeforeUnmount(() => {
  clearTimeout(noticeTimer);
  scopeRequest?.abort();
  listRequest?.abort();
  detailRequest?.abort();
  downloadRequest?.abort();
});
</script>

<template>
  <main class="lineage-feature history-page">
    <header class="history-top"><div><small>血缘管理</small><h1>导入管理</h1></div>
      <NewImportButton show-history @submitted="onSubmit" @finished="refresh" />
    </header>
    <section class="history-panel" aria-labelledby="batch-title">
      <header>
        <div class="history-list-title">
          <h2 id="batch-title">导入记录 <small>共 {{ batches.total }} 批</small></h2>
          <span role="status" class="succeeded">{{ correctionNotice }}</span>
        </div>
        <button type="button" @click="refresh">刷新</button>
      </header>
      <div class="history-scroll"><table class="history-batches"><thead><tr>
        <th scope="col" class="history-index">序号</th>
        <th scope="col">导入人</th><th scope="col">导入时间</th><th scope="col">导入时应用</th><th scope="col">当前归属</th>
        <th scope="col">批次结果</th><th scope="col" class="history-text">文件摘要</th><th scope="col">操作</th>
      </tr></thead>
        <tbody v-if="error || !batches.rows.length"><tr><td colspan="8">
          <div class="history-empty">
            <strong v-if="error" role="alert">{{ error }}</strong>
            <strong v-else role="status">{{ busy ? '正在加载…' : '暂无导入记录' }}</strong>
          </div>
        </td></tr></tbody>
        <tbody v-else><tr v-for="(batch, index) in batches.rows" :key="batch.id" :class="{ 'history-current': batch.id === active }">
          <td class="history-index">{{ batchOffset + index + 1 }}</td>
          <td>{{ batch.actor }}</td><td>{{ dateText(batch.submitted) }}</td><td>{{ batch.application || '—' }}</td>
          <td>{{ batch.ownership?.map((group) => group.application || '未记录').join('、') || '—' }}</td>
          <td><span :class="'history-state ' + batch.status">{{ { succeeded: '已完成', failed: '失败', processing: '处理中' }[batch.status] }}</span></td>
          <td class="history-text">共 {{ batch.total }} 个文件<span v-for="part in summaryParts(batch)" :key="part">，{{ part }}</span></td>
          <td><div class="history-batch-actions"><button type="button" class="history-link" aria-haspopup="dialog" @click="openFiles(batch.id)">文件明细</button>
            <template v-if="jobs.get(batch.id)?.state === 'running'">
              <details class="history-job"><summary>更正中 · 查看进度</summary>
                <p role="status">{{ jobs.get(batch.id).message }} <small>{{ jobs.get(batch.id).elapsed }}</small></p>
              </details>
            </template>
            <template v-else-if="jobs.get(batch.id)?.state === 'interrupted'">
              <span role="status">{{ jobs.get(batch.id).message }}</span>
              <button type="button" class="history-link" @click="corrections.follow(batch.id, jobs.get(batch.id).jobId)">重新查询进度</button>
            </template>
            <template v-else>
              <span v-if="jobs.get(batch.id)?.state === 'failed'" role="alert">更正失败：{{ jobs.get(batch.id).message }}</span>
              <span v-if="jobs.get(batch.id)?.state === 'expired'" role="status">{{ jobs.get(batch.id).message }}</span>
              <button v-if="batch.status === 'succeeded' && batch.ownership?.length" type="button" class="history-link" @click="openChange(batch)">{{ jobs.get(batch.id)?.state === 'failed' ? '重新更正' : '更正整批应用' }}</button>
            </template>
          </div></td>
        </tr></tbody></table></div>
      <footer v-if="!busy && !error"><HistoryPagination v-model:page="page" v-model:page-size="pageSize" :total="batches.total" label="导入记录分页" /></footer>
    </section>
    <dialog v-if="current" ref="filesDialog" class="history-panel history-details" aria-labelledby="files-title" @close="openFiles('')">
      <header class="history-details-header">
        <h2 id="files-title">文件明细</h2>
        <small class="history-meta">
          <span>导入人 <b>{{ current.actor }}</b></span>
          <span>导入时间 <b>{{ dateText(current.submitted) }}</b></span>
          <span>导入时应用 <b>{{ current.application || '—' }}</b></span>
        </small>
        <button type="button" autofocus @click="filesDialog.close()">关闭明细</button>
      </header>
      <p v-if="current.error" role="alert">{{ current.error }}</p>
      <div class="history-file-toolbar">
        <form class="history-file-search" @submit.prevent="filter">
          <input v-model="search" type="search" aria-label="文件名" placeholder="搜索本批次文件名" @search="filter" />
          <button type="submit" class="primary">搜索</button>
        </form>
        <div v-if="query && !loading && !fileError" class="history-download-group">
          <small>匹配 {{ files.total }} 个文件，原始大小 {{ sizeText(files.bytes) }}</small>
          <button v-if="files.total" type="button" class="history-link" :disabled="downloading" @click="download({ q: query })">下载匹配项 ZIP</button>
        </div>
        <div v-if="current.total && (current.bytes != null || (!query && !loading && !fileError))" class="history-download-group history-batch-download">
          <small>整批 {{ current.total }} 个文件，原始大小 {{ sizeText(current.bytes ?? files.bytes) }}</small>
          <button type="button" class="history-download-action" :disabled="downloading" @click="download({})">下载全部 ZIP</button>
        </div>
      </div>
      <div v-if="selected.size" class="history-selection" role="group" aria-label="已选文件操作">
        <div class="history-selection-info">
          <strong>已选 {{ selected.size }} 个 · {{ sizeText(selectedBytes) }}</strong>
          <small v-if="!loading && !fileError && selected.size > pageSelectedCount">本页已选 {{ pageSelectedCount }} 个</small>
          <button type="button" class="history-link" @click="selected.clear()">清空选择</button>
        </div>
        <div class="history-selection-actions">
          <button type="button" :disabled="downloading" @click="download({ items: [...selected.keys()] })">下载已选 ZIP</button>
        </div>
      </div>
      <p v-if="downloadError" role="alert">{{ downloadError }}</p>
      <p v-if="fileError" role="alert">{{ fileError }}</p><p v-else-if="loading">正在加载文件…</p><p v-else-if="!files.rows.length">{{ query ? '没有匹配的文件' : '暂无文件明细' }}</p>
      <div v-else class="history-scroll">
        <table class="history-files">
          <thead>
            <tr>
              <th scope="col" class="history-file-select" aria-label="选择">
                <input type="checkbox" aria-label="全选本页" title="全选本页" :checked="allPageSelected"
                  :indeterminate.prop="pageSelectedCount > 0 && !allPageSelected" @change="setPageSelection($event.target.checked)" />
              </th>
              <th scope="col" class="history-index">序号</th>
              <th scope="col" class="history-text">文件名</th>
              <th scope="col" class="history-file-size">原始大小</th>
              <th scope="col" class="history-file-result">处理结果</th>
              <th scope="col" class="history-file-app">当前归属</th>
              <th scope="col" class="history-file-controls">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(file, index) in files.rows" :key="file.item">
              <td class="history-file-select"><input type="checkbox" :aria-label="'选择 ' + file.name" :checked="selected.has(file.item)" @change="toggle(file)" /></td>
              <td class="history-index">{{ (filePage - 1) * filePageSize + index + 1 }}</td>
              <td class="history-text">{{ file.name }}</td>
              <td class="history-file-size">{{ sizeText(file.size) }}</td>
              <td>{{ outcomes[file.outcome] || '处理中' }}</td>
              <td>{{ file.application || '—' }}</td>
              <td><button type="button" class="history-link" :disabled="downloading" @click="download({ file })">下载原件</button></td>
            </tr>
          </tbody>
        </table>
      </div>
      <footer v-if="!fileError && (files.total > 0 || !loading)"><HistoryPagination v-model:page="filePage" v-model:page-size="filePageSize" :total="files.total" label="文件明细分页" /></footer>
    </dialog>
    <dialog ref="changeDialog" aria-label="更正整批应用" class="history-change" @cancel="changing && $event.preventDefault()"><h2>更正整批应用</h2>
      <p v-if="hasDocuments">当前归属：{{ sourceApplications }}</p>
      <p v-if="review && affectsOtherBatches">其他批次中引用同一文档的文件也会显示新的应用归属。</p>
      <label>目标应用<select v-model="target" :disabled="changing" @change="chooseTarget"><option value="">请选择应用</option><option v-for="name in applications" :key="name">{{ name }}</option></select></label>
      <p role="status">{{ moveMessage }}</p><footer><button :disabled="changing" @click="changeDialog.close()">取消</button><button class="primary" :disabled="changing || !target || !hasDocuments" @click="move">{{ review ? '确认更正' : '检查更正' }}</button></footer>
    </dialog>
  </main>
</template>
