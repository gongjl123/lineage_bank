// 统一适配独立页面和 val-app 的 code/msg/result 响应协议。
const LineageResponse = (() => {
  // 以下字段存放原始业务数据或字典，其内部键名不是 DTO 属性，不能参与自动字段改名。
  const opaque = new Set([
    'content',
    'metadata',
    'logic',
    'transformLogic',
    'transform_logic',
    'before',
    'after',
    'revision',
    'applications',
    'issueCounts',
    'issue_counts',
    'statusCounts',
    'status_counts',
    'statuses',
    'cycles',
    'sourceTypeCounts',
    'source_type_counts',
    'sheetUniqueSourceCounts',
    'sheet_unique_source_counts',
    'pendingReasons',
    'pending_reasons',
    'nameDictionaryBasis',
    'name_dictionary_basis',
  ]);
  const viewKey = (key) =>
    key === 'tableEnName'
      ? 'table_name'
      : key === 'dbSchema'
        ? 'schema'
        : /[a-z0-9][A-Z]/.test(key)
          ? key.replace(/([a-z0-9])([A-Z])/g, '$1_$2').toLowerCase()
          : key;
  const paramKey = (key) =>
    key === 'table_name'
      ? 'tableEnName'
      : key === 'schema'
        ? 'dbSchema'
        : key.replace(/_([a-z])/g, (_, letter) => letter.toUpperCase());
  function pageValues(page) {
    return {
      items: page.list,
      total: page.total_num,
      offset: (page.page_num - 1) * page.page_size,
      limit: page.page_size,
    };
  }
  function pageShape(value) {
    return (
      value &&
      Array.isArray(value.list) &&
      Number.isSafeInteger(value.total_num) &&
      Number.isSafeInteger(value.page_num) &&
      Number.isSafeInteger(value.page_size)
    );
  }
  function displayData(value) {
    if (Array.isArray(value)) {
      return value.map(displayData);
    }
    if (!value || typeof value !== 'object') {
      return value;
    }
    const result = Object.fromEntries(
      Object.entries(value).map(([key, item]) => [
        viewKey(key),
        opaque.has(key) || (key === 'data' && 'code' in value && 'severity' in value) ? item : displayData(item),
      ]),
    );
    if (pageShape(result)) {
      Object.assign(result, pageValues(result));
    } else if (pageShape(result.page)) {
      Object.assign(result, pageValues(result.page));
    }
    return result;
  }
  function queryParams(params = {}) {
    return Object.fromEntries(Object.entries(params).map(([key, value]) => [paramKey(key), value]));
  }
  function pageData(params = {}, defaultSize = 50) {
    const data = queryParams(params);
    const size = Number(data.fetchNum ?? data.limit ?? defaultSize);
    const offset = Number(data.offset ?? 0);
    if (!Number.isSafeInteger(size) || size < 1 || !Number.isSafeInteger(offset) || offset < 0 || offset % size !== 0) {
      throw new Error('分页参数无效，请重新查询。');
    }
    data.begNum = Number(data.begNum ?? offset / size + 1);
    data.fetchNum = size;
    delete data.offset;
    delete data.limit;
    return data;
  }
  // 兼容宿主返回 code/msg/result，以及 rawResponse 返回的 Axios 响应。
  function unwrap(response) {
    return response && typeof response.status === 'number' && response.headers && 'data' in response
      ? response
      : {
          data: response,
          headers: null,
        };
  }
  function data(response) {
    const raw = unwrap(response);
    const decoded = decode(raw.data);
    if (decoded.failed) {
      throw error(decoded, raw.status);
    }
    return decoded.data;
  }
  function decode(body) {
    const wrapped =
      body !== null &&
      typeof body === 'object' &&
      Object.prototype.hasOwnProperty.call(body, 'code') &&
      Object.prototype.hasOwnProperty.call(body, 'msg');
    return wrapped
      ? {
          data: displayData(body.result ?? null),
          code: String(body.code),
          message: body.msg,
          failed: String(body.code) !== '0',
        }
      : {
          data: displayData(body),
          code: body?.code,
          message: body?.detail,
          failed: false,
        };
  }
  function error(decoded, status, fallback = '请求失败，请稍后重试。') {
    const message =
      typeof decoded.message === 'string' && decoded.message
        ? decoded.message
        : decoded.data?.detail || decoded.data?.issues?.[0]?.message || fallback;
    const failure = new Error(typeof message === 'string' ? message : fallback);
    failure.status = status;
    failure.code = decoded.code;
    failure.data = decoded.data;
    return failure;
  }
  const isNotFound = (failure) => failure.status === 404 || failure.code === 'LINEAGE_NOT_FOUND';
  return {
    decode,
    error,
    isNotFound,
    queryParams,
    pageData,
    unwrap,
    data,
  };
})();
export default LineageResponse;
