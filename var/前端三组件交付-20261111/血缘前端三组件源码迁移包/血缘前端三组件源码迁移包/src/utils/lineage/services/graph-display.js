// 接口查询与前端邻域合并共用同一显示预算，保持节点和连线上限一致。
export const GRAPH_LIMIT_OPTIONS = [300, 500, 800, 1000];
const EDGE_LIMITS = {
  300: 1000,
  500: 2500,
  800: 4000,
  1000: 5000,
};
export function graphLimits(value) {
  const maxNodes = GRAPH_LIMIT_OPTIONS.includes(Number(value)) ? Number(value) : 300;
  return {
    maxNodes,
    maxEdges: EDGE_LIMITS[maxNodes],
  };
}
export function graphNotice(graph, depthOptions = []) {
  if (!graph?.truncated) {
    return null;
  }
  const reasons = new Set(graph.reasons || []);
  const limits = graph.displayLimits || graphLimits(300);
  const capacity = reasons.has('node_limit') || reasons.has('edge_limit');
  const causes = [];
  if (reasons.has('node_limit')) {
    causes.push('还有节点未展示');
  }
  if (reasons.has('edge_limit')) {
    causes.push('还有连线未展示');
  }
  if (reasons.has('depth_limit')) {
    causes.push(graph.expanded ? '已展开的节点之外仍有相邻关系' : `${graph.depth} 层追踪范围之外仍有关系`);
  }
  const hints = [];
  if (capacity) {
    const largerLimits = GRAPH_LIMIT_OPTIONS.filter((value) => value > limits.maxNodes);
    hints.push(
      largerLimits.length
        ? `可在上方“显示上限”选择 ${largerLimits.join('／')} 个节点，切换后自动重新查询。`
        : `当前已选最高上限（${limits.maxNodes} 个节点）。可切换表名或选择右侧字段，分别查看其上下游关系。`,
    );
  } else if (reasons.has('depth_limit')) {
    const nextDepth = depthOptions.filter((value) => value > graph.depth).sort((a, b) => a - b)[0];
    hints.push(
      !graph.expanded && nextDepth
        ? `可将“追踪层级”提高至 ${nextDepth} 层，或双击节点继续展开。`
        : '可双击节点继续展开相邻关系，也可切换表名或选择右侧字段查看。',
    );
  }
  return {
    title: capacity
      ? reasons.has('depth_limit')
        ? '数量及层级受限'
        : '数量受限'
      : reasons.has('depth_limit')
        ? '层级受限'
        : '部分显示',
    detail: (causes.length ? causes.join('；') : '部分关系尚未显示') + '。',
    hint: hints.join(''),
  };
}
export function mergeGraphExpansion(previous, adjacent, id, limits) {
  const nodes = new Map();
  const root = previous.nodes.find((node) => node.id === previous.root);
  if (root) {
    nodes.set(root.id, root);
  }
  const level = previous.nodes.find((node) => node.id === id)?.distance || 0;
  let limited = false;
  const add = (node) => {
    if (nodes.has(node.id)) {
      return;
    }
    if (nodes.size >= limits.maxNodes) {
      limited = true;
      return;
    }
    nodes.set(node.id, node);
  };
  previous.nodes.forEach(add);
  adjacent.nodes.forEach((node) =>
    add({
      ...node,
      distance: level + (node.distance || 0),
    }),
  );
  const edges = new Map();
  for (const edge of [...previous.edges, ...adjacent.edges]) {
    if (nodes.has(edge.source) && nodes.has(edge.target)) {
      edges.set(edge.id, edge);
    }
  }
  // 补充一个邻域不能证明先前截断的其他分支完整，因此保留原有截断提示。
  const reasons = new Set([...(previous.reasons || []), ...(adjacent.reasons || [])]);
  if (limited) {
    reasons.add('node_limit');
  }
  if (edges.size > limits.maxEdges) {
    reasons.add('edge_limit');
  }
  return {
    ...previous,
    nodes: [...nodes.values()],
    edges: [...edges.values()].slice(0, limits.maxEdges),
    total_edges: edges.size,
    reasons: [...reasons],
    truncated: reasons.size > 0 || Boolean(previous.truncated || adjacent.truncated),
    expanded: true,
    displayLimits: limits,
  };
}
