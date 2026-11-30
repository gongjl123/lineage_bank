import { reactive, onBeforeUnmount } from 'vue';
import { getImportJob } from '@/api/lineageView/lineage.js';
import LineageResponse from '@/utils/lineage/services/response.js';
import { waitForNextJobPoll } from '@/utils/lineage/services/job-polling.js';

const prefix = 'lineage-batch-correction-v1:';
const phases = { queued: '等待执行', validating: '正在核对应用归属', building: '正在构建血缘', writing: '正在写入血缘数据', committing: '正在提交更正' };

function savedJob(batchId) {
  try {
    return localStorage.getItem(prefix + batchId);
  } catch {
    return null;
  }
}

function saveJob(batchId, jobId) {
  try {
    localStorage.setItem(prefix + batchId, jobId);
  } catch {
    return;
  }
}

function clearJob(batchId, jobId) {
  try {
    if (savedJob(batchId) === jobId) {
      localStorage.removeItem(prefix + batchId);
    }
  } catch {
    return;
  }
}

export function useBatchCorrections(refresh, onSucceeded) {
  const jobs = reactive(new Map());
  const readers = new Map();
  let disposed = false;

  async function follow(batchId, jobId) {
    if (disposed) {
      return;
    }
    readers.get(batchId)?.abort();
    const reader = new AbortController();
    readers.set(batchId, reader);
    jobs.set(batchId, { jobId, state: 'running', message: '正在查询进度', elapsed: '' });
    const job = jobs.get(batchId);
    try {
      while (!reader.signal.aborted) {
        const status = LineageResponse.data(await getImportJob(jobId, { signal: reader.signal }));
        if (reader.signal.aborted) {
          return;
        }
        if (status.status === 'succeeded') {
          job.state = 'succeeded';
          clearJob(batchId, jobId);
          onSucceeded();
          refresh();
          return;
        }
        if (status.status === 'failed') {
          job.state = 'failed';
          job.message = status.error || status.message || '更正失败';
          return;
        }
        if (!['preparing', 'queued', 'running', 'reconciling'].includes(status.status)) {
          throw new Error('任务状态暂不可用');
        }
        job.message = phases[status.phase] || status.message || '正在更正';
        if (Number.isFinite(status.elapsed_millis)) {
          job.elapsed = '已用时 ' + Math.floor(status.elapsed_millis / 1000) + ' 秒';
        }
        await waitForNextJobPoll();
      }
    } catch (reason) {
      if (!reader.signal.aborted) {
        if (LineageResponse.isNotFound(reason)) {
          job.state = 'expired';
          job.message = '任务记录已过期，请核对当前归属后再操作。';
          clearJob(batchId, jobId);
          refresh();
        } else {
          job.state = 'interrupted';
          job.message = '暂时无法查询进度，后台任务可能仍在执行。';
        }
      }
    } finally {
      if (readers.get(batchId) === reader) {
        readers.delete(batchId);
      }
    }
  }

  function restore(batchId) {
    const jobId = savedJob(batchId);
    if (jobId && jobId !== jobs.get(batchId)?.jobId) {
      void follow(batchId, jobId);
    }
  }

  function pending(batchId) {
    restore(batchId);
    return ['running', 'interrupted'].includes(jobs.get(batchId)?.state);
  }

  async function submit(batchId, send) {
    const register = async () => {
      if (disposed || pending(batchId)) {
        return;
      }
      const job = await send();
      if (!job?.id) {
        throw new Error('未取得更正任务编号，请刷新导入记录核对当前归属。');
      }
      saveJob(batchId, job.id);
      void follow(batchId, job.id);
    };
    if (navigator.locks) {
      await navigator.locks.request(prefix + batchId, register);
    } else {
      await register();
    }
  }

  onBeforeUnmount(() => {
    disposed = true;
    for (const reader of readers.values()) {
      reader.abort();
    }
  });
  return { jobs, restore, pending, submit, follow };
}
