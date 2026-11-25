<script setup>
import '@/assets/styles/lineage-components.scss';
import { inject, ref } from 'vue';
import { importKey } from '@/utils/lineage/import-state.js';
defineProps({
  standalone: Boolean,
  showHistory: Boolean,
});
const { actions } = inject(importKey);
const fileInput = ref(null);
const directoryInput = ref(null);
</script>

<template>
  <component
    :is="standalone ? 'section' : 'dialog'"
    id="import-dialog"
    :class="{ 'import-page-panel': standalone }"
    aria-labelledby="import-title"
  >
    <div class="dialog-heading">
      <h2 id="import-title">JSON 数据导入</h2>
      <button
        type="button"
        v-if="!standalone"
        data-close="import-dialog"
        @click="actions.close('import-dialog')"
        aria-label="关闭导入"
      >
        ✕
      </button>
    </div>
    <p>每批选择同一范围的文件。内容相同自动跳过；同名但内容不同时，由您选择更新、新增独立来源或跳过。</p>
    <div class="import-scope">
      <label class="import-line-label"
        ><span id="import-application-label">导入所属应用</span
        ><select id="import-line" aria-label="导入所属应用" disabled>
          <option value="">正在加载应用…</option>
        </select></label
      >
    </div>
    <p id="import-application-help" role="status" aria-live="polite" hidden></p>
    <div class="import-zone">
      <strong>选择 JSON 文件或目录</strong>
      <div class="file-actions">
        <button type="button" id="import-choose-files" @click="fileInput.click()">选择文件</button>
        <input
          id="file-input"
          ref="fileInput"
          @change="actions.chooseFiles($event)"
          type="file"
          multiple
          accept=".json,application/json"
          hidden
        />
        <button type="button" id="import-choose-directory" @click="directoryInput.click()">选择目录</button>
        <input
          id="directory-input"
          ref="directoryInput"
          @change="actions.chooseFiles($event)"
          type="file"
          multiple
          webkitdirectory
          hidden
        />
        <button type="button" id="import-reset">重新选择</button>
      </div>
      <p id="file-count">尚未选择文件</p>
      <small id="import-limits">正在读取上传限制…</small>
    </div>
    <div class="dialog-actions">
      <button type="button" id="import-files" @click="actions.importFiles()" class="primary">确认导入</button
      ><button type="button" id="import-cancel" hidden>取消上传</button
      ><button type="button" id="import-errors" hidden>下载失败清单</button>
    </div>
    <section id="import-progress" hidden aria-label="导入进度">
      <ol id="import-steps">
        <li>上传文件</li>
        <li>校验文件</li>
        <li>构建血缘图</li>
        <li>写入数据</li>
        <li>提交结果</li>
      </ol>
      <div class="import-progress-heading">
        <strong id="import-progress-title">待上传</strong
        ><span>当前阶段 <strong id="import-progress-percent">0%</strong></span>
      </div>
      <progress id="import-progress-bar" aria-label="当前阶段进度"></progress>
      <div class="import-transfer-summary">
        <span id="import-upload-count"></span><span id="import-upload-bytes"></span>
      </div>
      <p id="import-current-file" hidden></p>
      <p id="import-progress-text" aria-live="polite"></p>
      <button v-if="showHistory && !standalone" id="import-view-history" type="button" hidden @click="actions.close()">查看导入记录</button>
    </section>
    <p class="muted">“确认导入”会先校验并检查同名内容，存在冲突时等待您的选择。已上传文件无需重复上传。</p>
    <section id="import-conflicts" hidden aria-label="同名文件处理"></section>
    <pre id="import-result" class="result-box" aria-live="polite">
系统会先校验整批文件；存在结构错误时不会写入数据。</pre>
    <p class="muted">
      上传中可取消。后台开始处理后，离开页面不影响任务；重新打开页面会尝试恢复当前批次。暂存过期后需重新选择文件。
    </p>
  </component>
</template>
