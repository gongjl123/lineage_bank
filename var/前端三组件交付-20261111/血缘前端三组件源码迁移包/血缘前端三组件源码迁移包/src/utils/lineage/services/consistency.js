import LineageResponse from '@/utils/lineage/services/response.js';

// 只用于读取；每个组件实例自己的版本状态，不共享页面业务状态。
export function createLineageConsistency() {
  let minimum = null;
  function headerVersion(response) {
    const headers = response.headers;
    const get = (name) => (headers?.get ? headers.get(name) : (headers?.[name.toLowerCase()] ?? headers?.[name]));
    const epoch = get('X-Lineage-Epoch');
    const raw = get('X-Lineage-Revision');
    return epoch && raw != null && /^\d+$/.test(String(raw))
      ? {
          epoch,
          revision: Number(raw),
        }
      : null;
  }
  async function request(apiCall, params, options = {}) {
    const deadline = Date.now() + 120000;
    for (;;) {
      options.signal?.throwIfAborted();
      const headers = {
        ...options.headers,
      };
      if (minimum) {
        headers['X-Lineage-Epoch'] = minimum.epoch;
        headers['X-Lineage-Min-Revision'] = String(minimum.revision);
      }
      let response;
      try {
        response = await apiCall(params, {
          ...options,
          headers,
          rawResponse: true,
        });
      } catch (error) {
        if (error.status !== 409 || error.code !== 'SNAPSHOT_REFRESHING') {
          throw error;
        }
        if (Date.now() >= deadline) {
          throw new Error('数据仍在同步，请稍后重新查询。');
        }
        await pause(options.signal);
        continue;
      }
      const data = LineageResponse.data(response);
      const loaded = headerVersion(LineageResponse.unwrap(response));
      if (loaded && minimum && loaded.epoch !== minimum.epoch) {
        throw new Error('数据版本已变化，请刷新页面后重新查询。');
      }
      if (loaded && minimum && loaded.revision < minimum.revision) {
        if (Date.now() >= deadline) {
          throw new Error('数据仍在同步，请稍后重新查询。');
        }
        await pause(options.signal);
        continue;
      }
      // 宿主仅返回响应体时正常展示；保留响应头时才启用跨实例版本核验。
      if (loaded) {
        minimum = loaded;
      }
      return data;
    }
  }
  function pause(signal) {
    signal?.throwIfAborted();
    return new Promise((resolve, reject) => {
      const abort = () => {
        clearTimeout(timer);
        reject(signal.reason);
      };
      const timer = setTimeout(() => {
        signal?.removeEventListener('abort', abort);
        resolve();
      }, 1000);
      signal?.addEventListener('abort', abort, {
        once: true,
      });
    });
  }
  return {
    request,
  };
}
