const normalize = (value) =>
  String(value || '')
    .normalize('NFKC')
    .trim()
    .toLocaleLowerCase();
export function graphNodeLabel(node) {
  return node.display_qualified_name || node.qualified_name || node.id.replace(/^[^:]+:/, '');
}

// 只搜索当前已加载快照；映射前的原始名称也可以定位映射后的节点。
export function searchGraphNodes(nodes, query) {
  const text = normalize(query);
  if (!text) {
    return [];
  }
  const terms = text.split(/\s+/u);
  return nodes
    .map((node) => {
      const values = [
        graphNodeLabel(node),
        node.name,
        node.display_name,
        node.chinese_name,
        node.table_chinese_name,
        node.original_qualified_name,
        ...(node.original_names || []),
        ...(node.original_ids || []),
        ...(node.name_candidates || []),
        ...(node.mapping_members || []).map((member) => member.qualified_name),
      ]
        .map(normalize)
        .filter(Boolean);
      const matches = terms.every((term) => values.some((value) => value.includes(term)));
      const score = values.includes(text) ? 0 : values.some((value) => value.startsWith(text)) ? 1 : 2;
      return {
        node,
        matches,
        score,
      };
    })
    .filter((item) => item.matches)
    .sort(
      (a, b) =>
        a.score - b.score ||
        graphNodeLabel(a.node).localeCompare(graphNodeLabel(b.node)) ||
        a.node.id.localeCompare(b.node.id),
    )
    .map((item) => item.node);
}
