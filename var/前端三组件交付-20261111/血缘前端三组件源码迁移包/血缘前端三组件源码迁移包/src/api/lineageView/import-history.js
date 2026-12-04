import request from '@/utils/request';
const history = '/lineage-service/import-history';
const reassign = '/lineage-service/document-files/reassign';
const batchCheckTimeout = 180000;
export function getImportHistory(page, signal, pageSize, filters = {}) {
  return request({ url: history, method: 'post', data: { begNum: page, fetchNum: pageSize, ...filters }, signal });
}
export function getImportFiles(batch, params, signal) {
  return request({ url: history + '/' + encodeURIComponent(batch) + '/files', method: 'get', params, signal });
}
export function getBatchDocuments(batch, signal) {
  return request({ url: history + '/' + encodeURIComponent(batch) + '/documents', method: 'get', signal });
}
export function downloadImportFile(batch, item, signal) {
  const url = history + '/' + encodeURIComponent(batch) + '/file/' + encodeURIComponent(item);
  return request({ url, method: 'get', responseType: 'blob', timeout: batchCheckTimeout, signal });
}
export function downloadImportZip(batch, selection, signal) {
  const url = history + '/' + encodeURIComponent(batch) + '/zip';
  const config = { url, responseType: 'blob', timeout: batchCheckTimeout, signal };
  if (selection.items) {
    const body = new URLSearchParams({ items: JSON.stringify(selection.items) });
    return request({ ...config, method: 'post', data: body.toString(), headers: { 'Content-Type': 'application/x-www-form-urlencoded' } });
  }
  return request({ ...config, method: 'get', params: { q: selection.q } });
}
export function reviewApplication(data) {
  return request({ url: reassign + '/preview', method: 'post', data, timeout: batchCheckTimeout });
}
export function changeApplication(data) {
  return request({ url: reassign, method: 'post', data, timeout: batchCheckTimeout });
}
