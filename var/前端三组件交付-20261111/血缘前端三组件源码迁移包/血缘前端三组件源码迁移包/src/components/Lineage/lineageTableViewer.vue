<script setup>
import { computed, ref } from 'vue';
import TableGraphView from '@/components/Lineage/tableGraphView.vue';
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
const graph = ref(null);
const identity = computed(() => ({
  table_name: props.tableName.trim(),
  belong_app: props.belongApp.trim(),
  schema: props.schema.trim(),
  node_id: props.nodeId.trim(),
  view: props.view,
}));
function refresh() {
  return graph.value?.refresh();
}
defineExpose({ refresh });
</script>

<template>
  <TableGraphView ref="graph" :identity="identity" :height="height" />
</template>
