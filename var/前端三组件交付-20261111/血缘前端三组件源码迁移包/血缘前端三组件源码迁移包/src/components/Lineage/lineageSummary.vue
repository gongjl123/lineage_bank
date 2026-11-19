<script setup>
import '@/assets/styles/lineage-components.scss';
import { ref, computed, watch, onBeforeUnmount } from 'vue';
import AssetResolution from '@/components/Lineage/assetResolution.vue';
import { getLineageSummary } from '@/api/knowledgeManagement/lineageView/lineage.js';
import LineageResponse from '@/utils/lineage/services/response.js';
import { createLineageConsistency } from '@/utils/lineage/services/consistency.js';
const client = createLineageConsistency();
const props = defineProps({
  tableName: {
    type: String,
    required: true,
  },
  belongApp: {
    type: String,
    default: '',
  },
  schema: {
    type: String,
    default: '',
  },
  nodeId: {
    type: String,
    default: '',
  },
  view: {
    type: String,
    default: 'mapped',
  },
});
const emit = defineEmits(['error']);
const message = ref('');
const failed = ref(false);
const resolution = ref(null);
const summary = ref(null);
let identity = {};
let revision = 0;
let pending;
const counts = computed(() =>
  summary.value
    ? [
        summary.value.has_lineage ? '有血缘' : '暂无直接关系',
        '直接上游 ' + summary.value.upstream_count + ' 张表',
        '直接下游 ' + summary.value.downstream_count + ' 张表',
        '直接关系 ' + summary.value.direct_relation_count + ' 条',
      ]
    : [],
);
let requestedInput = [];
function currentInput() {
  return [props.tableName, props.belongApp, props.schema, props.nodeId, props.view];
}
// 只提供当前已确认表的地址参数；由宿主按钮决定是否跳转。
function getDetailParams() {
  if (!summary.value || resolution.value?.status !== 'unique' || !resolution.value.selected?.id) {
    return null;
  }
  if (currentInput().some((value, index) => value !== requestedInput[index])) {
    return null;
  }
  return {
    tableName: identity.table_name,
    belongApp: identity.belong_app,
    schema: identity.schema,
    nodeId: resolution.value.selected.id,
    view: identity.view,
  };
}
async function query(next = identity, offset = null) {
  identity = next;
  requestedInput = currentInput();
  const current = ++revision;
  pending?.abort();
  pending = new AbortController();
  message.value = offset === null ? '正在读取当前资产的血缘摘要…' : '正在读取同名候选…';
  failed.value = false;
  summary.value = null;
  resolution.value = null;
  try {
    if (!identity.table_name) {
      throw new Error('请指定英文表名。');
    }
    const params = {
      ...identity,
      offset: offset ?? 0,
      limit: 50,
    };
    const result = await client.request(getLineageSummary, LineageResponse.pageData(params), {
      signal: pending.signal,
    });
    if (current !== revision) {
      return;
    }
    resolution.value = result.resolution;
    message.value = '';
    if (result.resolution.status !== 'unique' || !result.data) {
      return;
    }
    summary.value = result.data;
  } catch (error) {
    if (current !== revision) {
      return;
    }
    message.value = error.message;
    failed.value = true;
    emit('error', error);
  }
}
function refresh() {
  return query({
    table_name: props.tableName.trim(),
    belong_app: props.belongApp.trim(),
    schema: props.schema.trim(),
    node_id: props.nodeId.trim(),
    view: props.view,
  });
}
watch(() => [props.tableName, props.belongApp, props.schema, props.nodeId, props.view], refresh, {
  immediate: true,
});
onBeforeUnmount(() => {
  ++revision;
  pending?.abort();
});
defineExpose({
  refresh,
  getDetailParams,
});
</script>

<template>
  <section id="asset-summary" class="lineage-feature asset-panel" aria-label="血缘摘要">
    <!-- <div class="asset-summary-heading">
      <div>
        <h2 id="asset-summary-title">血缘摘要</h2>
        <p class="asset-summary-note">展示当前表的直接上下游关系。</p>
      </div>
    </div> -->
    <p id="asset-message" role="status" aria-live="polite" :class="{ error: failed }">{{ message }}</p>
    <div id="asset-candidates" :hidden="!resolution || resolution.status === 'unique'">
      <AssetResolution
        :resolution="resolution"
        @choose="query({ ...identity, node_id: $event.id })"
        @page="query(identity, $event)"
      />
    </div>
    <div id="asset-summary-counts" class="asset-summary-counts" :hidden="!summary">
      <span v-for="(text, index) in counts" :key="index" :class="{ 'has-lineage': text === '有血缘' }">{{ text }}</span>
    </div>
  </section>
</template>
