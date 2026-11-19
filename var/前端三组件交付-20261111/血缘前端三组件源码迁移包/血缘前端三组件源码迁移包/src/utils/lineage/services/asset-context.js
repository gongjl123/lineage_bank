// 同名表候选的展示工具；表身份由宿主通过组件 props 传入。
function label(node) {
  return (
    (node.chinese_name ? node.chinese_name + ' · ' : '') +
    (node.display_qualified_name || node.qualified_name || node.name)
  );
}
function renderResolution(container, resolution, choose, page) {
  container.replaceChildren();
  container.hidden = resolution.status === 'unique';
  if (container.hidden) {
    return;
  }
  const title = document.createElement('h2');
  title.textContent = resolution.status === 'not_found' ? '未找到对应的血缘表' : '请选择要查看的同名表';
  const note = document.createElement('p');
  note.textContent =
    resolution.status === 'not_found'
      ? '请核对英文表名和已填写的应用、schema；未填写的条件不会限制查询。'
      : '共匹配 ' + resolution.total + ' 张表，请按应用和 schema 选择。';
  container.append(title, note);
  for (const node of resolution.items) {
    const button = document.createElement('button');
    button.className = 'asset-candidate';
    const name = document.createElement('strong');
    const scope = document.createElement('span');
    name.textContent = label(node);
    scope.textContent =
      '应用：' + (node.application || '未记录') + '　schema：' + (node.schema || node.namespace || '未记录');
    button.append(name, scope);
    button.addEventListener('click', () => choose(node));
    container.append(button);
  }
  if (resolution.status === 'ambiguous' && page) {
    const row = document.createElement('div');
    row.className = 'asset-pager';
    const previous = document.createElement('button');
    const next = document.createElement('button');
    const info = document.createElement('span');
    previous.textContent = '上一页';
    next.textContent = '下一页';
    previous.disabled = resolution.offset === 0;
    next.disabled = resolution.offset + resolution.limit >= resolution.total;
    previous.addEventListener('click', () => page(Math.max(0, resolution.offset - resolution.limit)));
    next.addEventListener('click', () => page(resolution.offset + resolution.limit));
    info.textContent =
      Math.floor(resolution.offset / resolution.limit) + 1 + ' / ' + Math.ceil(resolution.total / resolution.limit);
    row.append(previous, info, next);
    container.append(row);
  }
}
export default {
  label,
  renderResolution,
};
