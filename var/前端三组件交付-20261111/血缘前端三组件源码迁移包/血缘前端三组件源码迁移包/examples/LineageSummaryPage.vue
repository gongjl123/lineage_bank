<script setup>
import { ref } from 'vue';
import LineageSummary from '@/components/Lineage/lineageSummary.vue';
// 由宿主业务页面传入当前表的信息，不提供测试查询表单。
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
});
const summary = ref(null);
function getDetailParams() {
  return props.tableName.trim() ? (summary.value?.getDetailParams() ?? null) : null;
}
defineExpose({
  getDetailParams,
});
</script>

<template>
  <LineageSummary v-if="props.tableName.trim()" ref="summary" v-bind="props" />
</template>
