import hostRequest from '@/utils/request';

function request(config) {
  return hostRequest(config).catch((reason) => {
    if (typeof reason === 'string') {
      throw new Error(reason.trim() && reason !== 'error' ? reason : '请求失败，请查看系统提示后重试。');
    }
    throw reason;
  });
}

// 仅配置业务接口路径；服务地址、端口和认证复用宿主 request。
const lineage = '/lineage-service';
export function getLineageSummary(data = {}, options = {}) {
  return request({
    ...options,
    url: lineage + '/asset-lineage/summary',
    method: 'post',
    headers: {
      ...options.headers,
      'Content-Type': 'application/json;charset=UTF-8',
    },
    data,
  });
}
export function resolveLineageTable(data = {}, options = {}) {
  return request({
    ...options,
    url: lineage + '/asset-lineage/resolve',
    method: 'post',
    headers: {
      ...options.headers,
      'Content-Type': 'application/json;charset=UTF-8',
    },
    data,
  });
}
export function getLineageGraph(params = {}, options = {}) {
  return request({
    ...options,
    url: lineage + '/graph',
    method: 'get',
    params,
  });
}
export function getLineageLines(params = {}, options = {}) {
  return request({
    ...options,
    url: lineage + '/lines',
    method: 'get',
    params,
  });
}
export function getLineageNodes(data = {}, options = {}) {
  return request({
    ...options,
    url: lineage + '/nodes',
    method: 'post',
    headers: {
      ...options.headers,
      'Content-Type': 'application/json;charset=UTF-8',
    },
    data,
  });
}
export function getLineageEvidence(data = {}, options = {}) {
  return request({
    ...options,
    url: lineage + '/evidence',
    method: 'post',
    headers: {
      ...options.headers,
      'Content-Type': 'application/json;charset=UTF-8',
    },
    data,
  });
}
export function getLineageDefinitions(data = {}, options = {}) {
  return request({
    ...options,
    url: lineage + '/definitions',
    method: 'post',
    headers: {
      ...options.headers,
      'Content-Type': 'application/json;charset=UTF-8',
    },
    data,
  });
}
export function getImportLimits(options = {}) {
  return request({
    ...options,
    url: lineage + '/import-limits',
    method: 'get',
  });
}
export function getApplications(options = {}) {
  return request({
    ...options,
    url: lineage + '/catalogs/applications',
    method: 'get',
  });
}
export function getMetadata(options = {}) {
  return request({
    ...options,
    url: lineage + '/catalogs/metadata',
    method: 'get',
  });
}
export function previewMetadata(options = {}) {
  return request({
    ...options,
    url: lineage + '/catalogs/metadata/preview',
    method: 'post',
    headers: {
      ...options.headers,
      'Content-Type': 'application/json;charset=UTF-8',
    },
  });
}
export function publishMetadata(data = {}, options = {}) {
  return request({
    ...options,
    url: lineage + '/catalogs/metadata/publish',
    method: 'post',
    headers: {
      ...options.headers,
      'Content-Type': 'application/json;charset=UTF-8',
    },
    data,
  });
}
export function createImportSession(data, params = {}, options = {}) {
  return request({
    ...options,
    url: lineage + '/import-sessions',
    method: 'post',
    headers: {
      ...options.headers,
      'Content-Type': 'application/json;charset=UTF-8',
    },
    data,
    params,
  });
}
export function getImportSession(sessionId, options = {}) {
  return request({
    ...options,
    url: lineage + '/import-sessions/' + encodeURIComponent(sessionId),
    method: 'get',
  });
}
export function deleteImportSession(sessionId, options = {}) {
  return request({
    ...options,
    url: lineage + '/import-sessions/' + encodeURIComponent(sessionId),
    method: 'delete',
  });
}
export function uploadImportFile(sessionId, index, file, options = {}) {
  return request({
    timeout: 600000,
    ...options,
    url: lineage + '/import-sessions/' + encodeURIComponent(sessionId) + '/files/' + index,
    method: 'put',
    headers: {
      ...options.headers,
      'Content-Type': 'application/octet-stream',
    },
    data: file.size === 0 ? null : file,
  });
}
export function uploadImportFileGroup(sessionId, data, options = {}) {
  return request({
    timeout: 600000,
    ...options,
    url: lineage + '/import-sessions/' + encodeURIComponent(sessionId) + '/files/batch',
    method: 'post',
    data,
  });
}
export function submitImportSession(sessionId, data, dryRun, options = {}) {
  return request({
    ...options,
    url: lineage + '/import-sessions/' + encodeURIComponent(sessionId) + '/submit',
    method: 'post',
    headers: {
      ...options.headers,
      'Content-Type': 'application/json;charset=UTF-8',
    },
    params: {
      dryRun,
    },
    data,
  });
}
export function getImportJob(jobId, options = {}) {
  return request({
    ...options,
    url: lineage + '/import-jobs/' + encodeURIComponent(jobId),
    method: 'get',
  });
}
