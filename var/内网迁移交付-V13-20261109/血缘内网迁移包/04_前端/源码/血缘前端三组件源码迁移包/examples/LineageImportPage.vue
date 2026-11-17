<script setup>
// 将本示例放到宿主 src/views，组件及运行依赖按迁移包原有 src 目录合并。
import { ref, onMounted, onBeforeUnmount } from 'vue';
import { getImportLimits, getMetadata, getApplications, getLineageLines } from '@/api/knowledgeManagement/lineageView/lineage.js';
import LineageResponse from '@/utils/lineage/services/response.js';
import LineageImport from '@/components/lineage/LineageImport.vue';

// defaultApplication 是默认选中值；下拉选项来自下面的 getApplications 接口。
const importOptions = {
  standalone: true,
  defaultApplication: '',
  buttonText: '＋ 导入 JSON',
};
const initialData = ref(null);
const initializationError = ref('');
let initializationController;

async function initialize() {
  initializationController?.abort();
  const controller = new AbortController();
  initializationController = controller;
  initialData.value = null;
  initializationError.value = '';
  const options = { signal: controller.signal, timeout: 20000 };
  try {
    const [limitsResponse, metadataResponse] = await Promise.all([getImportLimits(options), getMetadata(options)]);
    const limits = LineageResponse.data(limitsResponse);
    const metadata = LineageResponse.data(metadataResponse);
    const applications = metadata.enabled ? LineageResponse.data(await getApplications(options)) : null;
    const lines = metadata.enabled ? null : LineageResponse.data(await getLineageLines({}, options));
    if (!controller.signal.aborted) {
      initialData.value = { limits, metadata, applications, lines };
    }
  } catch (error) {
    if (!controller.signal.aborted) {
      initializationError.value = '导入页面初始化失败：' + error.message;
      controller.abort();
    }
  }
}

onMounted(initialize);
onBeforeUnmount(() => initializationController?.abort());
</script>

<template>
  <LineageImport v-if="initialData" v-bind="importOptions" :initial-data="initialData" />
  <section v-else class="lineage-feature">
    <p role="status">{{ initializationError || '正在加载导入配置…' }}</p>
    <button type="button" v-if="initializationError" @click="initialize">重新加载</button>
  </section>
</template>
