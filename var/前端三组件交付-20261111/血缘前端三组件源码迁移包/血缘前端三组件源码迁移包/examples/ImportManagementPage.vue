<script setup>
import { ref, computed, watch, onMounted, onBeforeUnmount } from 'vue';
import LineageImport from '@/components/Lineage/lineageImport.vue';
import { getImportHistory, getImportFiles, historyDownload, reviewApplication, changeApplication } from '@/api/lineageView/import-history.js';
import { getApplications, getMetadata, getImportJob } from '@/api/lineageView/lineage.js';
import LineageResponse from '@/utils/lineage/services/response.js';
import '@/assets/styles/lineage-components.scss';
const data = LineageResponse.data;
const batches = ref({ rows: [], total: 0 });
const files = ref({ rows: [], total: 0, bytes: 0 });
const page = ref(1);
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
const busy = ref(true);
const loading = ref(false);
const changeDialog = ref(null);
const applications = ref([]);
let catalogVersion;
const target = ref('');
const changing = ref(false);
const choice = ref([]);
const review = ref(null);
const moveMessage = ref('');
const outcomes = { duplicate: '内容相同，已跳过', imported: '已导入', updated: '已更新', skipped: '手动跳过', empty: '空文件已跳过', failed: '导入失败', uncommitted: '本批未写入' };
let listRequest;
let detailRequest;
let disposed = false;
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
  return new Date(stamp).toLocaleString('zh-CN', { hour12: false });
}
function message(reason) {
  return reason?.message || String(reason);
}
async function loadBatches() {
  listRequest?.abort();
  const request = new AbortController();
  listRequest = request;
  try {
    const result = data(await getImportHistory(page.value, request.signal));
    if (!request.signal.aborted) {
      batches.value = result;
      error.value = '';
    }
  } catch (reason) {
    if (!request.signal.aborted) {
      error.value = message(reason);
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
    const params = { page: filePage.value, q: query.value };
    const result = data(await getImportFiles(active.value, params, request.signal));
    if (!request.signal.aborted) {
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
function downloadSelection() {
  const form = document.createElement('form');
  form.method = 'post';
  form.action = historyDownload(active.value, 'zip');
  const items = document.createElement('input');
  items.name = 'items';
  items.value = JSON.stringify([...selected.value.keys()]);
  form.append(items);
  document.body.append(form);
  form.submit();
  form.remove();
}
async function openChange(rows) {
  choice.value = rows;
  review.value = null;
  target.value = '';
  applications.value = [];
  moveMessage.value = '';
  changeDialog.value.showModal();
  changing.value = true;
  try {
    const [metadata, available] = await Promise.all([getMetadata(), getApplications()]);
    catalogVersion = data(metadata).version;
    applications.value = data(available);
  } catch (reason) {
    moveMessage.value = message(reason);
  } finally {
    changing.value = false;
  }
}
function chooseTarget() {
  review.value = null;
  moveMessage.value = '';
}
async function move() {
  changing.value = true;
  try {
    const documents = [...new Map(choice.value.map((file) => [file.doc, { datasetId: file.doc, hash: file.hash }])).values()];
    const payload = { documents, application: target.value, catalogVersion };
    if (!review.value) {
      const result = data(await reviewApplication(payload));
      if (result.can_apply && result.changed > 0) {
        review.value = result;
        moveMessage.value = '可以更正 ' + result.changed + ' 份文件。请确认目标应用。';
      } else {
        moveMessage.value = result.items?.find((item) => item.reason)?.reason || '当前选择无需更正，请核对目标应用。';
      }
      return;
    }
    const job = data(await changeApplication({ ...payload, previewToken: review.value.preview_token }));
    review.value = null;
    moveMessage.value = '已提交，正在更正…';
    while (!disposed) {
      const status = data(await getImportJob(job.id));
      if (status.status === 'succeeded') {
        selected.value.clear();
        changeDialog.value?.close();
        refresh();
        return;
      }
      if (status.status === 'failed') {
        throw new Error(status.error || '更正失败');
      }
      await new Promise((resolve) => setTimeout(resolve, 600));
    }
  } catch (reason) {
    review.value = null;
    moveMessage.value = message(reason);
  } finally {
    changing.value = false;
  }
}
watch(page, () => {
  openFiles('');
  loadBatches();
});
watch([active, filePage, query], loadFiles);
onMounted(loadBatches);
onBeforeUnmount(() => {
  disposed = true;
  listRequest?.abort();
  detailRequest?.abort();
});
</script>

<template>
  <main class="lineage-feature history-page">
    <header class="history-top"><div><small>血缘管理</small><h1>导入管理</h1></div>
      <LineageImport show-history button-text="＋ 新建导入" @submitted="onSubmit" @finished="refresh" />
    </header>
    <section class="history-panel" aria-labelledby="batch-title">
      <header><h2 id="batch-title">导入记录 <small>共 {{ batches.total }} 批</small></h2><button type="button" @click="refresh">刷新</button></header>
      <p v-if="error" role="alert">{{ error }}</p>
      <div v-else-if="!batches.rows.length" class="history-empty"><strong>{{ busy ? '正在加载…' : '暂无导入记录' }}</strong><p v-if="!busy">点击「新建导入」，正式提交后即可在这里查看记录。</p></div>
      <div v-else class="history-scroll"><table><thead><tr><th>导入人</th><th>导入时间</th><th>导入时应用</th><th>批次结果</th><th>文件摘要</th><th>操作</th></tr></thead>
        <tbody><tr v-for="batch in batches.rows" :key="batch.id" :class="{ 'history-current': batch.id === active }">
          <td>{{ batch.actor }}</td><td>{{ dateText(batch.submitted) }}</td><td>{{ batch.application || '—' }}</td>
          <td><span :class="'history-state ' + batch.status">{{ { succeeded: '已完成', failed: '失败', processing: '处理中' }[batch.status] }}</span></td>
          <td>共 {{ batch.total }} 个文件<span v-for="part in summaryParts(batch)" :key="part">，{{ part }}</span></td>
          <td><button type="button" class="history-link" @click="openFiles(batch.id)">文件明细</button></td>
        </tr></tbody></table></div>
      <footer v-if="batches.total > 20"><button :disabled="page === 1" @click="page--">上一页</button> 第 {{ page }} / {{ Math.ceil(batches.total / 20) }} 页 <button :disabled="page * 20 >= batches.total" @click="page++">下一页</button></footer>
    </section>
    <section v-if="current" class="history-panel history-details" aria-labelledby="files-title">
      <header class="history-details-header">
        <h2 id="files-title">文件明细</h2>
        <small class="history-meta">
          <span>导入人 <b>{{ current.actor }}</b></span>
          <span>导入时间 <b>{{ dateText(current.submitted) }}</b></span>
          <span>导入时应用 <b>{{ current.application || '—' }}</b></span>
        </small>
        <button type="button" @click="openFiles('')">关闭明细</button>
      </header>
      <p v-if="current.error" role="alert">{{ current.error }}</p>
      <div class="history-file-toolbar">
        <form class="history-file-search" @submit.prevent="filter">
          <input v-model="search" type="search" aria-label="文件名" placeholder="搜索本批次文件名" @search="filter" />
          <button type="submit">搜索</button>
        </form>
        <div v-if="query && !loading && !fileError" class="history-download-group">
          <small>匹配 {{ files.total }} 个文件，原始大小 {{ sizeText(files.bytes) }}</small>
          <a v-if="files.total" :href="historyDownload(active, 'zip') + '?q=' + encodeURIComponent(query)">下载匹配项 ZIP</a>
        </div>
        <div v-if="current.total && (current.bytes != null || (!query && !loading && !fileError))" class="history-download-group history-batch-download">
          <small>整批 {{ current.total }} 个文件，原始大小 {{ sizeText(current.bytes ?? files.bytes) }}</small>
          <a class="history-download-action" :href="historyDownload(active, 'zip')">下载全部 ZIP</a>
        </div>
      </div>
      <div v-if="selected.size" class="history-selection" role="group" aria-label="已选文件操作">
        <div class="history-selection-info">
          <strong>已选 {{ selected.size }} 个 · {{ sizeText(selectedBytes) }}</strong>
          <small v-if="!loading && !fileError && selected.size > pageSelectedCount">本页已选 {{ pageSelectedCount }} 个</small>
          <button type="button" class="history-link" @click="selected.clear()">清空选择</button>
        </div>
        <div class="history-selection-actions">
          <button type="button" @click="downloadSelection">下载已选 ZIP</button>
          <button type="button" :disabled="[...selected.values()].some(file => !file.doc)" @click="openChange([...selected.values()])">更正已选应用</button>
        </div>
      </div>
      <p v-if="fileError" role="alert">{{ fileError }}</p><p v-else-if="loading">正在加载文件…</p><p v-else-if="!files.rows.length">{{ query ? '没有匹配的文件' : '暂无文件明细' }}</p>
      <div v-else class="history-scroll">
        <table class="history-files">
          <thead>
            <tr>
              <th scope="col" class="history-file-select" aria-label="选择">
                <input type="checkbox" aria-label="全选本页" title="全选本页" :checked="allPageSelected"
                  :indeterminate.prop="pageSelectedCount > 0 && !allPageSelected" @change="setPageSelection($event.target.checked)" />
              </th>
              <th scope="col">文件名</th>
              <th scope="col" class="history-file-size">原始大小</th>
              <th scope="col" class="history-file-result">处理结果</th>
              <th scope="col" class="history-file-app">当前归属</th>
              <th scope="col" class="history-file-controls">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="file in files.rows" :key="file.item">
              <td class="history-file-select"><input type="checkbox" :aria-label="'选择 ' + file.name" :checked="selected.has(file.item)" @change="toggle(file)" /></td>
              <td>{{ file.name }}</td>
              <td class="history-file-size">{{ sizeText(file.size) }}</td>
              <td>{{ outcomes[file.outcome] || '处理中' }}</td>
              <td>{{ file.application || '—' }}</td>
              <td>
                <div class="history-file-actions">
                  <a :href="historyDownload(active, 'file/' + file.item)">下载原件</a>
                  <button v-if="file.doc" type="button" class="history-link" @click="openChange([file])">更正应用</button>
                </div>
                <small v-if="file.corrected" class="history-stamp">{{ dateText(file.corrected) }} · {{ file.corrected_by }}更正</small>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <footer v-if="files.total > 20"><button :disabled="filePage === 1" @click="filePage--">上一页</button> 第 {{ filePage }} / {{ Math.ceil(files.total / 20) }} 页 <button :disabled="filePage * 20 >= files.total" @click="filePage++">下一页</button></footer>
    </section>
    <dialog ref="changeDialog" aria-label="更正应用" class="history-change" @cancel="changing && $event.preventDefault()"><h2>更正应用</h2><p>调整所选 {{ choice.length }} 个文件对应的当前文档。历史记录保留导入时的应用。</p>
      <label>目标应用<select v-model="target" :disabled="changing" @change="chooseTarget"><option value="">请选择应用</option><option v-for="name in applications" :key="name">{{ name }}</option></select></label>
      <p role="status">{{ moveMessage }}</p><footer><button :disabled="changing" @click="changeDialog.close()">取消</button><button class="primary" :disabled="changing || !target" @click="move">{{ review ? '确认更正' : '检查更正' }}</button></footer>
    </dialog>
  </main>
</template>
