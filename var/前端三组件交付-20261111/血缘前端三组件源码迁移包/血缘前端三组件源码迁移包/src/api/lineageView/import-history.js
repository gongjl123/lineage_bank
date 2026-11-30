import request from '@/utils/request';
const history = '/lineage-service/import-history';
const reassign = '/lineage-service/document-files/reassign';
const batchCheckTimeout = 180000;
export function getImportHistory(page, signal, pageSize) {
  return request({ url: history, method: 'get', params: { page, pageSize }, signal });
}
export function getImportFiles(batch, params, signal) {
  return request({ url: history + '/' + encodeURIComponent(batch) + '/files', method: 'get', params, signal });
}
export function getBatchDocuments(batch, signal) {
  return request({ url: history + '/' + encodeURIComponent(batch) + '/documents', method: 'get', signal });
}
export function historyDownload(batch, action) {
  return history + '/' + encodeURIComponent(batch) + '/' + action;
}
export function reviewApplication(data) {
  return request({ url: reassign + '/preview', method: 'post', data, timeout: batchCheckTimeout });
}
export function changeApplication(data) {
  return request({ url: reassign, method: 'post', data, timeout: batchCheckTimeout });
}
