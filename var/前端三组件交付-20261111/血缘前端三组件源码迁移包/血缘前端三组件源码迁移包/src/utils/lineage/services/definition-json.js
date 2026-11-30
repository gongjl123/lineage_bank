function omitEmpty(value) {
  if (Array.isArray(value)) {
    const items = value.map(omitEmpty).filter((item) => item !== undefined);
    return items.length ? items : undefined;
  }
  if (value !== null && typeof value === 'object') {
    const entries = [];
    for (const [key, item] of Object.entries(value)) {
      if (key === 'value' && value.kind === 'CONSTANT') {
        entries.push([key, item]);
      } else {
        const cleaned = omitEmpty(item);
        if (cleaned !== undefined) {
          entries.push([key, cleaned]);
        }
      }
    }
    return entries.length ? Object.fromEntries(entries) : undefined;
  }
  if (value == null || (typeof value === 'string' && !value.trim())) {
    return undefined;
  }
  return value;
}

function sameSources(sources, originals) {
  return sources?.length === originals?.length && (originals || []).every((original, index) =>
    ['kind', 'path', 'ref', 'value'].every((key) => original?.[key] === sources[index]?.[key]),
  );
}

export function definitionJson(record, displayedDocument) {
  const details = { sources: record.sources, transform_logic: record.transform_logic, ...record };
  for (const key of ['id', 'target', 'target_display_name', 'target_chinese_name', 'business_line', 'document', 'index']) {
    delete details[key];
  }
  if (record.script_name?.replaceAll('\\', '/') === displayedDocument) {
    delete details.script_name;
  }
  if (sameSources(record.sources, record.original_sources)) {
    delete details.original_sources;
  }
  if (record.target === record.original_target) {
    delete details.original_target;
  }
  if (record.mapping_basis?.rows?.length) {
    delete details.original_target;
    delete details.mapping_basis;
  }
  return omitEmpty(details) || {};
}
