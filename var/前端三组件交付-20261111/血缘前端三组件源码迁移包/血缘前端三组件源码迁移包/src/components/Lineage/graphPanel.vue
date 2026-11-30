<script setup>
import '@/assets/styles/lineage-components.scss';
import { computed, inject } from 'vue';
import { viewerKey } from '@/utils/lineage/viewer-state.js';
import { graphResultNotice } from '@/utils/lineage/services/graph-display.js';
import GraphFinder from '@/components/Lineage/graphFinder.vue';
defineProps({ preview: Boolean });
const { state, ui, actions } = inject(viewerKey);
const resultNotice = computed(() => state.graphReady ? graphResultNotice(state.graph, ui.depths) : '');
</script>

<template>
  <section class="graph-panel panel">
    <div v-if="!preview" class="graph-heading">
      <div>
        <h1 id="graph-title" :title="ui.graphTooltip">{{ ui.graphTitle }}</h1>
      </div>
      <GraphFinder />
    </div>
    <div v-if="!preview" class="graph-toolbar">
      <div class="button-group">
        <button
          type="button"
          data-trace="both"
          :class="{ active: state.direction === 'both' }"
          @click="actions.trace('both')"
        >
          {{ '上下游' }}</button
        ><button
          type="button"
          data-trace="upstream"
          :class="{ active: state.direction === 'upstream' }"
          @click="actions.trace('upstream')"
        >
          查看上游</button
        ><button
          type="button"
          data-trace="downstream"
          :class="{ active: state.direction === 'downstream' }"
          @click="actions.trace('downstream')"
        >
          查看下游
        </button>
      </div>
      <label title="从起点向外追踪的层数上限，不是图中的实际层数。"
        >最多追踪
        <select id="depth" v-model="ui.depth" aria-label="最多追踪" @change="actions.graphChanged()">
          <option v-for="depth in ui.depths" :key="depth" :value="String(depth)">{{ depth }} 层</option>
        </select></label
      >
      <button
        v-if="state.originalTrace && state.graph?.root !== state.originalTrace.id"
        type="button"
        :title="'返回原表：' + state.originalTrace.title"
        @click="actions.returnToOriginal()"
      >返回原表</button>
    </div>
    <div v-if="!preview && resultNotice" id="graph-status" class="graph-status" role="status" aria-live="polite">
      <p v-if="state.graph.truncated" id="graph-limit-notice" class="graph-limit-notice">{{ resultNotice }}</p>
      <span v-else>{{ resultNotice }}</span>
    </div>
    <div class="canvas-wrap">
      <svg
        id="graph"
        role="img"
        :aria-label="preview ? '一级上下游血缘关系图，箭头从来源指向目标' : '血缘关系图，箭头从来源指向目标，选择节点可查看详情'"
      >
        <defs>
          <marker
            :id="ui.markerId"
            viewBox="0 0 10 10"
            refX="9"
            refY="5"
            markerWidth="7"
            markerHeight="7"
            orient="auto-start-reverse"
          >
            <path d="M 0 0 L 10 5 L 0 10 z" fill="#889cb1" />
          </marker>
        </defs>
        <g id="graph-content"></g>
      </svg>
      <div id="graph-empty" class="empty-canvas" role="status" hidden>
        <h3>正在加载血缘图…</h3>
      </div>
      <div class="canvas-controls">
        <button type="button" id="zoom-in" @click="actions.zoom(0.8)" aria-label="放大">＋</button
        ><button type="button" id="zoom-out" @click="actions.zoom(1.25)" aria-label="缩小">−</button
        ><button type="button" id="fit" @click="actions.fitView()">适应画布</button
        ><label v-if="!preview"
          ><input
            id="constants"
            v-model="ui.constants"
            @change="actions.graphChanged()"
            type="checkbox"
          />显示常量</label
        >
      </div>
      <div v-if="!preview" class="legend">
        <span><i class="defined" aria-hidden="true"></i>已定义</span>
        <span><i class="external" aria-hidden="true"></i>仅引用</span>
        <span><i class="constant" aria-hidden="true"></i>常量</span>
        <span>拖动和滚轮可调整画布</span>
      </div>
    </div>
  </section>
</template>
