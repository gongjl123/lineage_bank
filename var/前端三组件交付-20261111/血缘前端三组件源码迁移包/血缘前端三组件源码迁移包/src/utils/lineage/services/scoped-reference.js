// 应用前缀保持可读；后端只转义身份分隔符，此处还原后用于展示。
export function displayScopedReference(value) {
  const reference = String(value || '').replace(/^(table|column):/, '');
  const scoped = reference.match(/^@([^@]+)@(.+)$/);
  if (!scoped) {
    return reference;
  }
  const application = scoped[1].replaceAll('%3A', ':').replaceAll('%40', '@').replaceAll('%25', '%');
  return application + ' / ' + scoped[2];
}
