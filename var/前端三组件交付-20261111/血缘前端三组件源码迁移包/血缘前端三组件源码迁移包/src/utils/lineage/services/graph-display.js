export const SUMMARY_GRAPH_LIMITS = Object.freeze({ maxNodes: 1000, maxEdges: 1000 });
export const DETAIL_GRAPH_LIMITS = Object.freeze({ maxNodes: 1000, maxEdges: 5000 });

export function graphResultNotice(graph, depthOptions) {
  if (graph?.truncated === false && !graph.reasons?.length && Array.isArray(graph.edges)) {
    return graph.edges.length ? '当前查询的血缘关系已全部展示。' : '当前查询未发现血缘关系。';
  }
  if (!graph?.truncated || !graph.reasons?.includes('depth_limit')) {
    return '';
  }
  const nextDepth = depthOptions.find((value) => value > graph.depth);
  const detail = `超过 ${graph.depth} 层的关系未展示。`;
  if (nextDepth) {
    return detail + `可将追踪上限调至 ${nextDepth} 层。`;
  }
  return detail + '已达最高可选层级。';
}
