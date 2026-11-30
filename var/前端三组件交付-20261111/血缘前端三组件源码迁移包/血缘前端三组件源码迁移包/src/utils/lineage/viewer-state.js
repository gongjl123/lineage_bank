import { reactive, shallowReactive } from 'vue';
export const viewerKey = Symbol('lineage-viewer');
export function createViewerState() {
  const state = shallowReactive({
    selected: null,
    graph: null,
    graphReady: false,
    originalTrace: null,
    direction: 'both',
    lineageView: 'mapped',
    scopeLabels: new Map(),
  });
  const ui = reactive({
    depth: '1',
    depths: [1, 2, 3, 5, 10, 15],
    constants: false,
    graphTitle: '血缘关系图',
    graphTooltip: '',
    markerId: '',
    graphFind: {
      query: '',
      locatedId: '',
    },
    notice: {
      text: '',
      error: false,
      visible: false,
    },
  });
  return {
    state,
    ui,
    actions: shallowReactive({}),
  };
}
