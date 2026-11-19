<script setup>
import '@/assets/styles/lineage-components.scss';
import { computed, inject, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { viewerKey } from '@/utils/lineage/viewer-state.js';
import { graphNodeLabel, searchGraphNodes } from '@/utils/lineage/services/graph-search.js';
const { state, ui, actions } = inject(viewerKey);
const input = ref(null);
const results = ref(null);
const open = ref(false);
const active = ref(0);
const holder = ref(null);
const dropdownHeight = ref(360);
function measureDropdown() {
  const panel = holder.value?.closest('.graph-panel');
  if (panel) {
    dropdownHeight.value = Math.max(
      90,
      Math.min(360, panel.getBoundingClientRect().bottom - holder.value.getBoundingClientRect().bottom - 12),
    );
  }
}
function show() {
  measureDropdown();
  open.value = true;
}
let resizeObserver;
onMounted(() => {
  resizeObserver = new ResizeObserver(measureDropdown);
  resizeObserver.observe(holder.value);
  resizeObserver.observe(holder.value.closest('.graph-panel'));
});
onBeforeUnmount(() => resizeObserver?.disconnect());
const matches = computed(() => searchGraphNodes(state.graph?.nodes || [], ui.graphFind.query));
const visible = computed(() => matches.value.slice(0, 20));
const showing = computed(() => open.value && !!ui.graphFind.query.trim() && !!state.graph);
watch(
  () => ui.graphFind.query,
  () => {
    show();
    active.value = 0;
    actions.clearGraphLocate?.();
  },
);
watch(
  () => state.graph,
  () => {
    active.value = 0;
  },
);
watch([matches, active], async () => {
  await nextTick();
  const list = results.value;
  const option = list?.children[active.value];
  if (!option) {
    return;
  }
  const containerBox = list.getBoundingClientRect();
  const optionBox = option.getBoundingClientRect();
  if (optionBox.bottom > containerBox.bottom) {
    list.scrollTop += optionBox.bottom - containerBox.bottom;
  }
  if (optionBox.top < containerBox.top) {
    list.scrollTop -= containerBox.top - optionBox.top;
  }
});
function choose(node) {
  if (!node) {
    return;
  }
  actions.locateGraphNode(node.id);
  open.value = false;
}
function move(delta) {
  show();
  if (visible.value.length) {
    active.value = (active.value + delta + visible.value.length) % visible.value.length;
  }
}
function clear() {
  ui.graphFind.query = '';
  actions.clearGraphLocate();
  input.value?.focus();
}
function leave(event) {
  if (!event.currentTarget.contains(event.relatedTarget)) {
    open.value = false;
  }
}
</script>

<template>
  <div ref="holder" class="graph-finder" @focusout="leave" @keydown.esc.stop="open = false">
    <label :for="ui.markerId + '-find'">图内查找</label>
    <div class="graph-find-input">
      <input
        :id="ui.markerId + '-find'"
        ref="input"
        v-model="ui.graphFind.query"
        :disabled="!state.graph"
        placeholder="表名 / 字段名 / 中文名"
        autocomplete="off"
        role="combobox"
        aria-label="图内查找"
        aria-autocomplete="list"
        :aria-controls="ui.markerId + '-results'"
        :aria-expanded="showing"
        :aria-activedescendant="showing && visible.length ? `${ui.markerId}-option-${active}` : undefined"
        @focus="show"
        @keydown.down.prevent="move(1)"
        @keydown.up.prevent="move(-1)"
        @keydown.enter.prevent="!$event.isComposing && choose(visible[active])"
      />
      <button
        v-if="ui.graphFind.query"
        id="graph-find-clear"
        type="button"
        aria-label="清除图内查找与高亮"
        @click="clear"
      >
        ×
      </button>
    </div>
    <div v-if="showing" class="graph-find-dropdown" :style="{ maxHeight: `${dropdownHeight}px` }">
      <p class="graph-find-scope" aria-live="polite">
        仅查找当前图的 {{ state.graph.nodes.length }} 个节点 · 匹配 {{ matches.length }} 个
      </p>
      <div
        :id="ui.markerId + '-results'"
        class="graph-find-results"
        ref="results"
        role="listbox"
        aria-label="图内查找结果"
      >
        <button
          v-for="(node, index) in visible"
          :id="`${ui.markerId}-option-${index}`"
          :key="node.id"
          type="button"
          role="option"
          tabindex="-1"
          class="graph-find-result"
          :aria-selected="index === active"
          :data-node-id="node.id"
          :title="graphNodeLabel(node)"
          @pointerdown.prevent
          @click="choose(node)"
        >
          <span
            ><small>{{ { table: '表', column: '字段', constant: '常量' }[node.type] || '节点' }}</small
            >{{ node.chinese_name || node.table_chinese_name || node.name }}</span
          >
          <span class="graph-find-name">{{ graphNodeLabel(node) }}</span>
        </button>
      </div>
      <p v-if="!matches.length" id="graph-find-empty" class="graph-find-help">
        当前图中未找到匹配节点。{{
          state.graph.truncated ? '可调整显示上限或追踪层级后重试。' : '可调整追踪方向或层级。'
        }}这不代表该表或字段不存在。
      </p>
      <p v-else-if="matches.length > visible.length" class="graph-find-help">
        显示前 {{ visible.length }} 个结果，请输入更完整的名称缩小范围。
      </p>
      <p v-else class="graph-find-help">选择结果或按 Enter 定位；↑ ↓ 切换结果，Esc 收起。</p>
    </div>
  </div>
</template>
