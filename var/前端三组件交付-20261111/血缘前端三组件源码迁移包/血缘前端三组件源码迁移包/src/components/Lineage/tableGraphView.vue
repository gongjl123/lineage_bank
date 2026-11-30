<script setup>
import { ref, provide, watch, onMounted, onBeforeUnmount, getCurrentInstance } from 'vue';
import { createViewerState, viewerKey } from '@/utils/lineage/viewer-state.js';
import { createLineageViewer } from '@/utils/lineage/controllers/table-viewer.js';
import GraphPanel from '@/components/Lineage/graphPanel.vue';
import '@/assets/styles/lineage-components.scss';
const props = defineProps({
  identity: { type: Object, required: true },
  preview: Boolean,
  reader: Object,
  height: {
    type: String,
    default: '680px',
  },
});
const emit = defineEmits(['error']);
const root = ref(null);
const context = createViewerState();
context.ui.markerId = 'lineage-arrow-' + getCurrentInstance().uid;
provide(viewerKey, context);
let viewer;
function refresh() {
  return viewer?.refresh();
}
onMounted(() => {
  viewer = createLineageViewer(root.value, context, {
    identity: () => ({ ...props.identity }),
    preview: props.preview,
    reader: props.reader,
    onError: (error) => emit('error', error),
  });
  Object.assign(context.actions, viewer.actions);
  void viewer.start();
});
watch(() => props.identity, refresh);
onBeforeUnmount(() => viewer?.dispose());
defineExpose({
  refresh,
});
</script>

<template>
  <div ref="root" class="lineage-feature lineage-app lineage-embedded" :class="{ 'summary-canvas': preview }" :style="{ height }">
    <section id="asset-entry" class="asset-entry" hidden aria-live="polite"></section>
    <div class="workspace">
      <GraphPanel :preview="preview" />
      <aside v-if="!preview" class="details panel">
        <div class="panel-heading">
          <h2>对象详情</h2>
        </div>
        <div id="details-content" class="details-content">
          <p class="muted">选择节点查看字段和加工逻辑；点击连线查看来源与目标之间的关系依据。</p>
        </div>
      </aside>
    </div>
    <div
      id="notice"
      role="status"
      aria-live="polite"
      :hidden="!context.ui.notice.visible"
      :class="{ error: context.ui.notice.error }"
    >
      {{ context.ui.notice.text }}
    </div>
  </div>
</template>
