<script setup>
import { computed, getCurrentInstance } from 'vue';
import LineageTableViewer from '@/components/Lineage/lineageTableViewer.vue';
// 挂载到宿主路由时从 $route.query 取参；无路由的独立挂载继续支持 props。
const props = defineProps({
  tableName: {
    type: String,
    default: '',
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
  height: {
    type: String,
    default: '680px',
  },
});
const host = getCurrentInstance().proxy;
const routeQuery = computed(() => host.$route?.query);
function queryText(value) {
  return typeof value === 'string' ? value.trim() : '';
}
const identity = computed(() => {
  const query = routeQuery.value;
  if (!query) {
    return props;
  }
  return {
    tableName: queryText(query.tableName),
    belongApp: queryText(query.belongApp),
    schema: queryText(query.schema),
    nodeId: queryText(query.nodeId),
    view: queryText(query.view) || 'mapped',
    height: props.height,
  };
});
const message = computed(() => {
  const query = routeQuery.value;
  const keys = ['tableName', 'belongApp', 'schema', 'nodeId', 'view'];
  if (query && keys.some((key) => query[key] != null && typeof query[key] !== 'string')) {
    return '血缘详情地址参数重复或格式不正确，请重新从血缘摘要进入。';
  }
  if (!identity.value.tableName.trim()) {
    return '缺少英文表名，请从血缘摘要进入，或在地址中提供 tableName。';
  }
  if (!['mapped', 'raw'].includes(identity.value.view)) {
    return '血缘详情的 view 参数不正确，仅支持 mapped 或 raw。';
  }
  return '';
});
</script>

<template>
  <LineageTableViewer v-if="!message" v-bind="identity" />
  <p v-else class="lineage-feature" role="status">{{ message }}</p>
</template>
