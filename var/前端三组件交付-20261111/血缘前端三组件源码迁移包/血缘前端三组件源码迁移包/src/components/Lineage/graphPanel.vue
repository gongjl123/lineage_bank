<script setup>
import '@/assets/styles/lineage-components.scss';
import { computed, inject } from 'vue';
import { viewerKey } from '@/utils/lineage/viewer-state.js';
import { GRAPH_LIMIT_OPTIONS, graphLimits, graphNotice } from '@/utils/lineage/services/graph-display.js';
import GraphFinder from '@/components/Lineage/graphFinder.vue';
const { state, ui, actions } = inject(viewerKey);
const notice = computed(() => graphNotice(state.graph, ui.depths));
const displayLimits = computed(() => graphLimits(ui.maxNodes));
const resultLimits = computed(() => state.graph?.displayLimits || graphLimits(300));
</script>

<template>
  <section class="graph-panel panel">
    <div class="graph-heading">
      <div>
        <h1 id="graph-title" :title="ui.graphTooltip">{{ ui.graphTitle }}</h1>
      </div>
      <GraphFinder />
    </div>
    <div class="graph-toolbar">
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
      <label title="控制从起点沿关系向外追踪多少层，与显示的节点数量分别设置。"
        >追踪层级
        <select id="depth" v-model="ui.depth" aria-label="追踪层级" @change="actions.graphChanged()">
          <option v-for="depth in ui.depths" :key="depth" :value="String(depth)">{{ depth }}</option>
        </select></label
      >
      <label
        :title="`最多显示 ${displayLimits.maxNodes} 个节点、${displayLimits.maxEdges} 条连线。切换后自动重新查询；未显示不代表没有关系。`"
        >显示上限
        <select id="graph-limit" v-model="ui.maxNodes" aria-label="显示上限" @change="actions.graphChanged()">
          <option v-for="limit in GRAPH_LIMIT_OPTIONS" :key="limit" :value="String(limit)">{{ limit }} 个节点</option>
        </select></label
      >
    </div>
    <div v-if="state.graph" id="graph-status" class="graph-status" role="status" aria-live="polite">
      <div class="graph-status-summary">
        <span class="graph-range" title="本次查询设置的追踪范围，不表示实际已展示这么多层。"
          >{{ state.graph.expanded ? '初始追踪' : '追踪范围' }} <b>{{ state.graph.depth }} 层</b
          ><span v-if="state.graph.expanded"> · 已展开相邻关系</span></span
        >
        <span
          :title="`本次结果最多保留 ${resultLimits.maxNodes} 个节点、${resultLimits.maxEdges} 条连线，可通过上方“显示上限”调整。`"
          >本次节点上限 <b>{{ resultLimits.maxNodes }} 个</b></span
        >
        <span class="graph-counts"
          >已显示 <b>{{ state.graph.nodes.length }} 个节点 · {{ state.graph.edges.length }} 条连线</b></span
        >
        <span class="graph-result-state" :class="{ 'is-limited': notice }">{{
          notice ? notice.title : '当前范围已完整显示'
        }}</span>
      </div>
      <div v-if="notice" id="graph-limit-notice" class="graph-limit-notice">
        <span>{{ notice.detail }}</span><span>{{ notice.hint }}</span>
      </div>
      <p class="graph-scope-note">
        <span v-if="notice">未显示不代表没有关系。 </span
        >{{ state.graph.approximation ? '表内字段依赖可在右侧详情查看。' : '关系范围以已导入的来源记录为准。' }}
      </p>
    </div>
    <div class="canvas-wrap">
      <svg id="graph" role="img" aria-label="血缘关系图，箭头从来源指向目标，节点可单击选择或双击展开">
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
      <div id="graph-empty" class="empty-canvas">
        <h3>请选择数据对象</h3>
        <p>指定英文表名后查看上下游，点击右侧字段可查看字段血缘。</p>
      </div>
      <div class="canvas-controls">
        <button type="button" id="zoom-in" @click="actions.zoom(0.8)" aria-label="放大">＋</button
        ><button type="button" id="zoom-out" @click="actions.zoom(1.25)" aria-label="缩小">−</button
        ><button type="button" id="fit" @click="actions.fitView()">适应画布</button
        ><label
          ><input
            id="constants"
            v-model="ui.constants"
            @change="actions.graphChanged()"
            type="checkbox"
          />显示常量</label
        >
      </div>
      <div class="legend">
        <span><i class="defined"></i>已定义</span><span><i class="external"></i>仅引用</span
        ><span><i class="constant"></i>常量</span><span>双击节点展开相邻关系；拖动和滚轮可调整画布</span>
      </div>
    </div>
  </section>
</template>
