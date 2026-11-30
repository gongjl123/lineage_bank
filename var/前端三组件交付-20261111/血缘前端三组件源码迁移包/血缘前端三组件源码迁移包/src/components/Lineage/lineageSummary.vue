<script setup>
import '@/assets/styles/lineage-components.scss';
import { ref, computed, watch, onBeforeUnmount } from 'vue';
import AssetResolution from '@/components/Lineage/assetResolution.vue';
import TableGraphView from '@/components/Lineage/tableGraphView.vue';
import { getLineageSummary } from '@/api/lineageView/lineage.js';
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
let requestedInput = [];
const candidateOffset = ref(null);
const graphIdentity = computed(() => {
  if (resolution.value?.status !== 'unique' || !resolution.value.selected?.id) {
    return null;
  }
  return { node_id: resolution.value.selected.id, view: props.view };
});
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
    if (result.resolution.status === 'ambiguous') {
      candidateOffset.value = result.resolution.offset;
    }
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
  candidateOffset.value = null;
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
    <p id="asset-message" role="status" aria-live="polite" :class="{ error: failed }">{{ message }}</p>
    <div id="asset-candidates" :hidden="!resolution || resolution.status === 'unique'">
      <AssetResolution
        :resolution="resolution"
        @choose="query({ ...identity, node_id: $event.id })"
        @page="query(identity, $event)"
      />
    </div>
    <TableGraphView
      v-if="summary && graphIdentity"
      :key="revision"
      :identity="graphIdentity"
      :reader="client"
      height="clamp(250px, 32vw, 360px)"
      preview
      @error="emit('error', $event)"
    />
    <button v-if="summary && candidateOffset !== null" type="button" @click="query({ ...identity, node_id: '' }, candidateOffset)">
      重新选择同名表
    </button>
  </section>
</template>
