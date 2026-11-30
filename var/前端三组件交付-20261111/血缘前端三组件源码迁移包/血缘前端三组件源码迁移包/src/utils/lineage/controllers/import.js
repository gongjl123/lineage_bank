import LineageResponse from '@/utils/lineage/services/response.js';
import { waitForNextJobPoll } from '@/utils/lineage/services/job-polling.js';
import {
  getImportLimits,
  getMetadata,
  getApplications,
  getLineageLines,
  createImportSession,
  getImportSession,
  deleteImportSession,
  uploadImportFile,
  uploadImportFileGroup,
  submitImportSession,
  getImportJob,
} from '@/api/lineageView/lineage.js';

const largeSelectionThreshold = 1000;
const maxGroupBytes = 16 * 1024 * 1024;
const standardGroupFiles = 50;

function pendingUploadGroups(files) {
  const subsequentGroupFiles = files.length >= largeSelectionThreshold ? 150 : standardGroupFiles;
  const groups = [];
  let group = null;
  for (const item of files) {
    if (item.uploaded) {
      continue;
    }
    const limit = groups.length <= 1 ? standardGroupFiles : subsequentGroupFiles;
    if (!group || group.items.length === limit || group.bytes + item.size > maxGroupBytes) {
      group = { items: [], bytes: 0 };
      groups.push(group);
    }
    group.items.push(item);
    group.bytes += item.size;
  }
  return groups;
}

export class LineageImportController {
  constructor(root, applicationOnly = false) {
    this.applicationOnly = applicationOnly;
    this.files = [];
    this.hasSelection = false;
    this.fileReadError = '';
    this.ignored = 0;
    this.session = null;
    this.busy = false;
    this.phase = '';
    this.uploadController = null;
    this.cancelled = false;
    this.failure = null;
    this.initError = '';
    this.confirmedJob = '';
    this.storageKey = 'lineage-independent-import-v1';
    this.requestTimeoutMs = 20000;
    this.pollRetryLimit = 4;
    this.conflicts = [];
    this.decisions = new Map();
    this.conflictPage = 0;
    this.validatedSessionId = null;
    this.root = root;
    this.byId = (id) => root.querySelector('#' + id);
    this.disposed = false;
    this.pendingRequests = new Set();
  }
  dispose() {
    this.disposed = true;
    this.uploadController?.abort();
    for (const request of this.pendingRequests) {
      request.abort();
    }
  }
  async request(call, timeout = this.requestTimeoutMs) {
    if (this.disposed) {
      throw new DOMException('Viewer unmounted', 'AbortError');
    }
    const controller = new AbortController();
    this.pendingRequests.add(controller);
    try {
      return LineageResponse.data(
        await call({
          signal: controller.signal,
          timeout,
        }),
      );
    } catch (e) {
      if (['ECONNABORTED', 'ETIMEDOUT'].includes(e.code)) {
        e.message = '等待服务响应超时。后台任务可能仍在运行，请恢复连接后继续查看。';
      }
      throw e;
    } finally {
      this.pendingRequests.delete(controller);
    }
  }
  remember(id) {
    try {
      id ? sessionStorage.setItem(this.storageKey, id) : sessionStorage.removeItem(this.storageKey);
    } catch {
      /* Storage is optional. */
    }
  }
  size(bytes) {
    return (bytes / 1024 / 1024).toFixed(2) + ' MiB';
  }
  filename(file) {
    const parts = (file.webkitRelativePath || file.name).replaceAll('\\', '/').split('/');
    return file.webkitRelativePath ? parts.slice(1).join('/') : parts.join('/');
  }
  ignoredFile(file) {
    return (file.webkitRelativePath || file.name)
      .replaceAll('\\', '/')
      .split('/')
      .some((part) => part.toLowerCase() === '.ipynb_checkpoints');
  }
  async init(initialData) {
    this.byId('import-files').disabled = true;
    this.byId('import-cancel').onclick = () => this.cancel();
    this.byId('import-reset').onclick = () => this.reset();
    this.byId('import-errors').onclick = () => this.downloadErrors();
    try {
      this.limits = initialData?.limits ?? (await this.request(getImportLimits));
      this.metadata = initialData?.metadata;
      if (!this.applicationOnly && !this.metadata) {
        this.metadata = await this.request(getMetadata);
      }
      await this.loadScopeOptions(initialData?.applications, initialData?.lines);
      this.byId('import-limits').textContent =
        '每批最多 ' +
        this.limits.max_files +
        ' 份、合计 ' +
        this.size(this.limits.max_batch_bytes) +
        '；单文件最多 ' +
        this.size(this.limits.max_file_bytes) +
        '。';
      let saved;
      try {
        saved = sessionStorage.getItem(this.storageKey);
      } catch {
        /* optional */
      }
      if (saved) {
        try {
          this.session = await this.request((options) => getImportSession(saved, options));
          this.byId('import-line').value = this.session.application || this.session.line;
          this.byId('import-line').disabled = true;
          this.selectionInfo();
          this.transferSummary(
            this.session.uploaded,
            this.session.total,
            this.session.uploaded_bytes,
            this.session.total_bytes,
          );
          if (this.session.status === 'processing' || (this.session.status === 'failed' && this.session.job_id)) {
            this.setBusy(true, 'validating');
            void this.followJob(this.session.job_id)
              .catch((e) => this.showError(e))
              .finally(() => this.setBusy(false));
          } else if (this.session.status === 'succeeded' || this.session.status === 'cancelled') {
            this.session = null;
            this.remember(null);
            this.selectionInfo();
          } else if (this.pendingUpload()) {
            this.showResumeProgress(this.selectionError());
          } else {
            this.progress(
              'ready',
              '已恢复暂存进度，上传完成后还需校验和确认导入。',
              this.session.uploaded_bytes,
              this.session.total_bytes,
            );
            this.byId('import-result').textContent =
              this.session.uploaded === this.session.total
                ? '已恢复暂存文件，可以直接确认导入。'
                : '已恢复 ' + this.session.uploaded + ' 份已上传文件。重新选择同一目录后，可继续上传剩余文件。';
          }
          this.byId('import-line').disabled = this.busy || !!this.session;
        } catch (e) {
          if (LineageResponse.isNotFound(e)) {
            this.remember(null);
          } else {
            this.showError(e);
          }
        }
      }
    } catch (e) {
      this.initError =
        e.status === 404
          ? '导入功能已更新，请重启应用服务后刷新页面。'
          : '暂时无法取得上传限制，请检查服务连接后刷新页面。';
      this.byId('import-limits').textContent = this.initError;
      this.showError(new Error(this.initError));
    } finally {
      this.byId('import-files').disabled = this.busy || ((this.pendingUpload() || this.hasSelection) && !!this.selectionError());
    }
  }
  get applicationMode() {
    return this.applicationOnly || this.metadata?.enabled;
  }
  async loadScopeOptions(applications, lines) {
    const select = this.byId('import-line');
    const previous = select.value;
    if (this.applicationMode) {
      const availableApplications = applications ?? (await this.request(getApplications));
      this.applications = availableApplications;
      this.byId('import-application-label').textContent = '导入所属应用';
      select.setAttribute('aria-label', '导入所属应用');
      select.replaceChildren(
        new Option(availableApplications.length ? '请选择应用' : '暂无可用应用', ''),
        ...availableApplications.map((app) => new Option(app, app)),
      );
      select.value = previous;
      select.onchange = null;
    } else {
      this.applications = null;
      const availableLines = lines ?? (await this.request((options) => getLineageLines({}, options)));
      this.byId('import-application-label').textContent = '导入所属条线';
      select.setAttribute('aria-label', '导入所属条线');
      select.replaceChildren(
        new Option('请选择条线', ''),
        ...availableLines.items
          .filter((item) => ['east', 'standard', 'std', 'ybt'].includes(item.id))
          .map((item) => new Option(item.name, item.id)),
      );
      select.value = previous;
      select.onchange = null;
    }
    const help = this.byId('import-application-help');
    if (help) {
      help.hidden = !this.applicationMode || this.applications.length > 0;
      help.textContent = help.hidden ? '' : this.scopeError();
    }
    select.disabled = this.busy || !!this.session;
  }
  scopeError() {
    if (this.byId('import-line').value) {
      return '';
    }
    if (!this.applicationMode) {
      return '请选择这些文件所属的条线。';
    }
    return this.applications?.length === 0
      ? '暂无可用应用，请先完成元数据采集后重新打开页面。'
      : '请先选择导入所属应用。';
  }
  async choose(event) {
    if (this.busy || this.confirmedJob) {
      return;
    }
    this.hasSelection = true;
    this.setHistoryLink(false);
    this.validatedSessionId = null;
    this.conflicts = [];
    this.decisions.clear();
    this.renderConflicts();
    const jsonFiles = [...event.target.files].filter((f) => f.name.toLowerCase().endsWith('.json'));
    this.files = jsonFiles
      .filter((f) => !this.ignoredFile(f))
      .sort((a, b) => this.filename(a).localeCompare(this.filename(b)));
    this.ignored = jsonFiles.length - this.files.length;
    this.failure = null;
    this.byId('import-errors').hidden = true;
    const selected = this.files;
    this.fileReadError = '';
    const empty = selected.filter((file) => file.size === 0);
    if (empty.length) {
      this.fileReadError = '正在检查浏览器报告为 0 字节的文件。';
      this.byId('import-files').disabled = true;
      this.byId('import-result').textContent = this.fileReadError;
      let failed = null;
      for (const file of empty) {
        try {
          await file.arrayBuffer();
        } catch {
          failed = file;
        }
        if (this.disposed || this.files !== selected) {
          return;
        }
        if (failed) {
          break;
        }
      }
      this.fileReadError = failed
        ? '无法读取文件“' + this.filename(failed) + '”。请检查文件是否可访问，或从较短的目录路径重新选择。'
        : '';
    }
    this.selectionInfo();
    const error = this.selectionError();
    this.byId('import-files').disabled = !!error;
    if (this.pendingUpload()) {
      this.showResumeProgress(error);
      return;
    }
    this.byId('import-result').textContent = error || '文件已选择。确认导入时将开始上传，上传完成后统一校验。';
    if (error) {
      this.byId('import-progress').hidden = true;
    } else {
      const total = this.files.reduce((n, file) => n + file.size, 0);
      this.transferSummary(0, this.files.length, 0, total);
      this.progress('ready', '点击“确认导入”开始上传。', 0, total);
    }
  }
  selectionInfo() {
    const files = this.hasSelection ? this.files : this.session?.files || [];
    const source = this.hasSelection ? '已选择 ' : '暂存批次共 ';
    this.byId('import-reset').textContent = this.pendingUpload() ? '放弃本批并重新选择' : '重新选择';
    const total = files.reduce((n, f) => n + f.size, 0);
    const largest = files.reduce((n, f) => Math.max(n, f.size), 0);
    const empty = files.filter((file) => file.size === 0).length;
    this.byId('file-count').textContent = files.length
      ? source +
        files.length +
        ' 份 JSON · 合计 ' +
        this.size(total) +
        ' · 最大文件 ' +
        this.size(largest) +
        (empty && !this.fileReadError && this.hasSelection ? ' · 空文件 ' + empty + ' 份，将自动跳过' : '') +
        (this.ignored ? ' · 已忽略备份 ' + this.ignored + ' 份' : '')
      : this.ignored
        ? '已忽略 .ipynb_checkpoints 中 ' + this.ignored + ' 份备份，没有可导入文件。'
        : '尚未选择文件';
  }
  pendingUpload() {
    return this.session?.status === 'uploading' && this.session.uploaded < this.session.total;
  }
  matchesSessionFiles() {
    return this.files.length === this.session.files.length && this.files.every((file, index) => {
      const previous = this.session.files[index];
      return this.filename(file) === previous.filename && file.size === previous.size &&
        (file.size === 0 || file.lastModified === previous.last_modified);
    });
  }
  showResumeProgress(error) {
    const { uploaded, total, uploaded_bytes: bytes, total_bytes: totalBytes } = this.session;
    const text = error || '点击“确认导入”继续上传剩余 ' + (total - uploaded) + ' 份文件。';
    this.transferSummary(uploaded, total, bytes, totalBytes);
    this.progress('ready', text, bytes, totalBytes);
    this.byId('import-result').textContent = text;
  }
  selectionError() {
    if (!this.limits) {
      return this.initError || '暂时无法取得上传限制，请刷新后重试。';
    }
    if (this.fileReadError) {
      return this.fileReadError;
    }
    if (this.pendingUpload()) {
      if (!this.hasSelection) {
        return '请点击“选择目录”或“选择文件”，重新选中原批次的文件以继续上传。';
      }
      if (this.session.uploaded > 0 && !this.matchesSessionFiles()) {
        return '所选文件与暂存批次不一致，请选择原来的文件或目录。';
      }
    }
    const files = this.hasSelection ? this.files : this.session?.files || [];
    if (!files.length) {
      return '请先选择有效 JSON 文件或目录。';
    }
    if (files.length > this.limits.max_files) {
      return '文件数量超过本批上限，请分批选择。';
    }
    if (files.some((f) => f.size < 0 || f.size > this.limits.max_file_bytes)) {
      return '存在大小无效或超过 ' + this.size(this.limits.max_file_bytes) + ' 的单个文件，请检查后重新选择。';
    }
    if (files.reduce((n, f) => n + f.size, 0) > this.limits.max_batch_bytes) {
      return '文件合计超过 ' + this.size(this.limits.max_batch_bytes) + '，请分批选择。';
    }
    return '';
  }
  setBusy(value, phase = this.phase) {
    this.busy = value;
    this.phase = phase;
    for (const id of [
      'import-files', 'import-line', 'file-input', 'directory-input',
      'import-choose-files', 'import-choose-directory', 'import-reset',
    ]) {
      if (this.byId(id)) {
        this.byId(id).disabled = value || (id !== 'import-files' && !!this.confirmedJob) || (id === 'import-line' && !!this.session);
      }
    }
    this.byId('import-files').disabled = value || ((this.pendingUpload() || this.hasSelection) && !!this.selectionError());
    this.byId('import-cancel').hidden = !value || phase !== 'uploading';
    if (this.byId('import-conflict-options')) {
      this.byId('import-conflict-options').disabled = value;
    }
  }
  bulkUpdateChoices() {
    const unique = new Map();
    const uses = new Map();
    const reserved = new Set();
    for (const file of this.conflicts) {
      const candidates = file.candidates.filter((candidate) => !candidate.in_batch);
      if (candidates.length === 1) {
        const candidate = candidates[0];
        unique.set(file.filename, {
          filename: file.filename,
          incoming_hash: file.incoming_hash,
          action: 'update',
          target_id: candidate.id,
          expected_hash: candidate.hash,
        });
        uses.set(candidate.id, (uses.get(candidate.id) || 0) + 1);
      } else {
        const chosen = this.decisions.get(file.filename);
        if (chosen?.action === 'update') {
          reserved.add(chosen.target_id);
        }
      }
    }
    return [...unique.values()].filter((choice) => uses.get(choice.target_id) === 1 && !reserved.has(choice.target_id));
  }
  chooseAllConflicts(action) {
    if (this.busy) {
      return;
    }
    const choices =
      action === 'update'
        ? this.bulkUpdateChoices()
        : this.conflicts.map((file) => ({
            filename: file.filename,
            action,
            incoming_hash: file.incoming_hash,
          }));
    for (const choice of choices) {
      this.decisions.set(choice.filename, choice);
    }
    this.renderConflicts();
  }
  renderConflicts() {
    const panel = this.byId('import-conflicts');
    if (!panel) {
      return;
    }
    panel.hidden = !this.conflicts.length;
    if (!this.conflicts.length) {
      return;
    }
    panel.replaceChildren();
    const make = (tag, text) => {
      const node = document.createElement(tag);
      if (text !== undefined) {
        node.textContent = text;
      }
      return node;
    };
    panel.append(
      make('h3', '同名文件需要选择处理方式'),
      make('p', '更新会替换选定文件；新增独立来源会保留两份，共同参与当前血缘。'),
    );
    const options = make('fieldset');
    options.id = 'import-conflict-options';
    options.disabled = this.busy;
    const selected = this.conflicts.filter((file) => this.decisions.has(file.filename)).length;
    const selectionSummary = selected === this.conflicts.length
      ? '已选完 ' + selected + ' 份。点击「确认导入」提交这些处理方式。'
      : '共 ' + this.conflicts.length + ' 份待选择，已选择 ' + selected + ' 份。';
    options.append(make('p', selectionSummary));
    const addAll = make('button', '全部新增独立来源');
    const updateAll = make('button', '批量更新唯一匹配项');
    const skipAll = make('button', '全部跳过本次同名文件');
    addAll.type = updateAll.type = skipAll.type = 'button';
    addAll.onclick = () => this.chooseAllConflicts('add');
    updateAll.onclick = () => this.chooseAllConflicts('update');
    skipAll.onclick = () => this.chooseAllConflicts('skip');
    const updateCount = this.bulkUpdateChoices().length;
    updateAll.disabled = updateCount === 0;
    const actions = make('div');
    actions.className = 'dialog-actions';
    actions.append(addAll, updateAll, skipAll);
    options.append(
      actions,
      make(
        'p',
        '可批量更新 ' +
          updateCount +
          ' 份。存在多个已有候选或同一旧文件被多份本次文件匹配的项，请逐份选择。以上按钮只设置处理方式，点击确认导入后才会提交。',
      ),
    );
    const pages = Math.ceil(this.conflicts.length / 20);
    this.conflictPage = Math.max(0, Math.min(this.conflictPage, pages - 1));
    for (const file of this.conflicts.slice(this.conflictPage * 20, (this.conflictPage + 1) * 20)) {
      const card = make('div');
      card.className = 'import-conflict-card';
      card.append(make('strong', file.filename), make('p', '本次文件：' + file.derivations + ' 条派生记录。'));
      const details = make('details');
      details.append(make('summary', '查看已有文件与变化'));
      const select = make('select');
      select.setAttribute('aria-label', file.filename + '处理方式');
      select.append(
        new Option('请选择处理方式', ''),
        new Option('新增独立来源（共同参与当前血缘）', 'add'),
        new Option('跳过本次文件', 'skip'),
      );
      for (const candidate of file.candidates) {
        const label =
          candidate.filename +
          '（' +
          candidate.derivations +
          ' 条）' +
          (candidate.updated_at && !candidate.in_batch
            ? ' · ' + candidate.updated_at.replace('T', ' ').slice(0, 19)
            : '');
        if (!candidate.in_batch) {
          select.append(new Option('更新：' + label, 'update:' + candidate.id));
        }
        details.append(make('p', (candidate.in_batch ? '本批其他文件：' : '已有文件：') + label));
        details.append(
          make(
            'p',
            '本次文件相对该' +
              (candidate.in_batch ? '本批其他文件' : '已有文件') +
              '：目标字段新增 ' +
              candidate.added_targets +
              ' 个、不再包含 ' +
              candidate.removed_targets +
              ' 个、定义变化 ' +
              candidate.modified_targets +
              ' 个。',
          ),
        );
        if (candidate.script_name) {
          details.append(make('small', '脚本：' + candidate.script_name));
        }
        if (candidate.removed_examples?.length) {
          details.append(
            make('small', '对比文件有、本次文件不再包含的目标字段示例：' + candidate.removed_examples.join('、')),
          );
        }
      }
      const chosen = this.decisions.get(file.filename);
      select.value = chosen ? (chosen.action === 'update' ? 'update:' + chosen.target_id : chosen.action) : '';
      select.onchange = () => {
        if (!select.value) {
          this.decisions.delete(file.filename);
        } else {
          const choice = {
            filename: file.filename,
            incoming_hash: file.incoming_hash,
            action: select.value,
          };
          if (select.value.startsWith('update:')) {
            const candidate = file.candidates.find((item) => item.id === select.value.slice(7));
            Object.assign(choice, {
              action: 'update',
              target_id: candidate.id,
              expected_hash: candidate.hash,
            });
          }
          this.decisions.set(file.filename, choice);
        }
        this.renderConflicts();
      };
      card.append(details, select);
      options.append(card);
    }
    if (pages > 1) {
      const previous = make('button', '上一页');
      const next = make('button', '下一页');
      previous.type = next.type = 'button';
      previous.disabled = this.conflictPage === 0;
      next.disabled = this.conflictPage + 1 === pages;
      previous.onclick = () => {
        this.conflictPage--;
        this.renderConflicts();
      };
      next.onclick = () => {
        this.conflictPage++;
        this.renderConflicts();
      };
      options.append(previous, make('span', ' ' + (this.conflictPage + 1) + ' / ' + pages + ' '), next);
    }
    panel.append(options);
  }
  progress(phase, text, current, total) {
    this.phase = phase;
    const panel = this.byId('import-progress');
    panel.hidden = false;
    panel.dataset.phase = phase;
    panel.dataset.state = 'running';
    const names = {
      ready: '待上传 / 待确认',
      preparing: '准备上传',
      uploading: '上传文件',
      queued: '等待处理',
      validating: '校验文件',
      writing: '写入数据',
      building: '构建血缘图',
      committing: '提交结果',
      complete: '处理完成',
    };
    this.byId('import-progress-title').textContent = phase === 'complete' ? text : names[phase] || '处理中';
    if (phase === 'ready') {
      this.byId('import-progress-title').textContent =
        current === 0 ? '待上传' : current === total ? '文件已上传，待确认' : '待继续上传';
    }
    const steps = ['uploading', 'validating', 'building', 'writing', 'committing'];
    const index = steps.indexOf(phase === 'queued' ? 'validating' : phase);
    this.root.querySelectorAll('#import-steps li').forEach((node, i) => {
      node.classList.toggle('active', i === index);
      node.classList.toggle('done', i < index || phase === 'complete');
    });
    const bar = this.byId('import-progress-bar');
    bar.classList.toggle('is-indeterminate', !(total > 0));
    if (total > 0) {
      bar.max = total;
      bar.value = Math.max(0, Math.min(current, total));
      this.byId('import-progress-percent').textContent = Math.floor((bar.value / total) * 100) + '%';
    } else {
      bar.removeAttribute('value');
      this.byId('import-progress-percent').textContent = '处理中';
    }
    if (phase !== 'uploading') {
      this.byId('import-current-file').hidden = true;
    }
    this.byId('import-progress-text').textContent = text;
    this.byId('import-cancel').hidden = !this.busy || phase !== 'uploading';
  }
  transferSummary(completed, count, bytes, totalBytes, filename = '') {
    this.byId('import-upload-count').textContent = '已上传 ' + completed + ' / ' + count + ' 份';
    this.byId('import-upload-bytes').textContent = '已传输 ' + this.size(bytes) + ' / ' + this.size(totalBytes);
    const current = this.byId('import-current-file');
    current.textContent = filename ? '当前文件：' + filename : '';
    current.hidden = !filename;
  }
  uploadProgress(item = null, loaded = 0) {
    const s = this.session;
    const bytes = s.uploaded_bytes + (item ? Math.min(loaded, item.size) : 0);
    this.transferSummary(s.uploaded, s.total, bytes, s.total_bytes, item?.filename);
    const text = item
      ? loaded >= item.size
        ? '文件已发出，等待服务器确认。'
        : '正在上传第 ' + (item.index + 1) + ' / ' + s.total + ' 份文件。'
      : s.uploaded === s.total
        ? '文件已上传，接下来进行校验；尚未写入数据库。'
        : '正在准备上传剩余文件。';
    this.progress('uploading', text, bytes, s.total_bytes);
  }
  pauseProgress(title, state = 'error') {
    this.byId('import-progress').dataset.state = state;
    this.byId('import-progress-title').textContent = title;
    const bar = this.byId('import-progress-bar');
    bar.classList.remove('is-indeterminate');
    if (!bar.hasAttribute('value')) {
      bar.value = 0;
      this.byId('import-progress-percent').textContent = '—';
    }
    this.root.querySelectorAll('#import-steps li').forEach((node) => node.classList.remove('active'));
  }
  async ensureSession() {
    const scopeError = this.scopeError();
    if (scopeError) {
      throw new Error(scopeError);
    }
    const line = this.byId('import-line').value;
    if (this.session) {
      try {
        this.session = await this.request((options) => getImportSession(this.session.id, options));
      } catch (e) {
        if (LineageResponse.isNotFound(e)) {
          this.session = null;
          this.remember(null);
        } else {
          throw e;
        }
      }
    }
    if (this.session?.status === 'processing') {
      return;
    }
    const manifest = this.files.map((f) => ({
      filename: this.filename(f),
      size: f.size,
      last_modified: f.size === 0 ? 0 : f.lastModified,
    }));
    let freshMetadata;
    if (this.applicationOnly && !this.metadata) {
      freshMetadata = await this.request(getMetadata);
      this.metadata = freshMetadata;
    }
    const sameScope = this.applicationMode
      ? this.session?.application === line && this.session?.catalog_version === this.metadata.version
      : this.session?.line === line;
    const reusable =
      this.session &&
      sameScope &&
      !['succeeded', 'cancelled'].includes(this.session.status) &&
      (!manifest.length || this.matchesSessionFiles());
    if (this.pendingUpload() && this.session.uploaded > 0 && !reusable) {
      throw new Error('应用目录版本或文件已变化，无法续传。已上传进度仍保留。');
    }
    if (reusable) {
      return;
    }
    if (!manifest.length) {
      throw new Error('目录或文件范围已变化，请重新选择原文件后校验；已暂存文件仍保留。');
    }
    // 新批次使用最新已发布目录；已暂存的同一批次继续保留原来的目录版本。
    if (this.applicationMode) {
      this.metadata = freshMetadata ?? (await this.request(getMetadata));
      await this.loadScopeOptions();
      const refreshedScopeError = this.scopeError();
      if (refreshedScopeError) {
        throw new Error(refreshedScopeError);
      }
    }
    const scope = this.applicationMode
      ? {
          application: line,
          catalog_version: this.metadata.version,
        }
      : {};
    if (this.session) {
      await this.request((options) => deleteImportSession(this.session.id, options));
    }
    this.session = null;
    this.remember(null);
    if (!manifest.length) {
      throw new Error('暂存文件已过期，请重新选择文件。');
    }
    this.session = await this.request((options) =>
      createImportSession(
        {
          documents: manifest,
          ...scope,
        },
        this.applicationMode
          ? {}
          : {
              line,
            },
        options,
      ),
    );
    this.remember(this.session.id);
  }
  groupProgress(group, loaded = 0, sent = false) {
    if (group.items.length === 1) {
      this.uploadProgress(group.items[0], loaded);
      return;
    }
    const { uploaded, total, uploaded_bytes: confirmed, total_bytes: totalBytes } = this.session;
    const bytes = confirmed + loaded;
    const text = sent
      ? '本组 ' + group.items.length + ' 份文件已发出，等待服务器暂存完成。'
      : '正在上传本组 ' + group.items.length + ' 份文件。';
    this.transferSummary(uploaded, total, bytes, totalBytes);
    this.progress('uploading', text, bytes, totalBytes);
  }
  async uploadGroup(group) {
    if (this.disposed) {
      throw new DOMException('Viewer unmounted', 'AbortError');
    }
    const data = new FormData();
    for (const item of group.items) {
      const file = this.files[item.index];
      if (!file) {
        throw new Error('请重新选择原来的文件或目录，以继续剩余上传。');
      }
      // 已知为空的文件无需再次读取磁盘，避免文件句柄失效中断整组上传。
      const part = file.size === 0 ? new Blob([], { type: file.type }) : file;
      data.append(String(item.index), part, file.name);
    }
    const controller = new AbortController();
    this.uploadController = controller;
    const options = {
      signal: controller.signal,
      onUploadProgress: (event) => {
        if (this.disposed || this.cancelled) {
          return;
        }
        const fraction = event.total ? Math.min(1, event.loaded / event.total) : 0;
        this.groupProgress(group, Math.floor(fraction * group.bytes), fraction === 1);
      },
    };
    this.groupProgress(group);
    try {
      if (group.bytes > maxGroupBytes) {
        const { index } = group.items[0];
        LineageResponse.data(await uploadImportFile(this.session.id, index, this.files[index], options));
      } else {
        LineageResponse.data(await uploadImportFileGroup(this.session.id, data, options));
      }
    } catch (error) {
      if (error?.name === 'AbortError') {
        error.message = '上传已取消。';
      } else if (error?.retryable) {
        error.message = '上传连接中断。可点击确认导入，继续上传未完成的文件。';
      }
      throw error;
    } finally {
      if (this.uploadController === controller) {
        this.uploadController = null;
      }
    }
  }
  async start(dryRun) {
    if (this.busy) {
      return;
    }
    if (this.confirmedJob) {
      this.setBusy(true);
      try {
        await this.followJob(this.confirmedJob, false);
      } finally {
        this.setBusy(false);
      }
      return;
    }
    const selectionError = this.scopeError() || this.selectionError();
    if (selectionError) {
      this.showError(new Error(selectionError));
      return;
    }
    this.cancelled = false;
    this.setHistoryLink(false);
    this.failure = null;
    this.byId('import-errors').hidden = true;
    const uploaded = this.session?.files?.length && this.session.files.every((file) => file.uploaded);
    const phase = uploaded ? 'validating' : 'preparing';
    this.setBusy(true, phase);
    this.progress(phase, uploaded ? '正在核对已上传文件和处理选择…' : '正在准备上传批次…', 0, 0);
    try {
      await this.ensureSession();
      if (this.cancelled) {
        if (this.session) {
          await this.request((options) => deleteImportSession(this.session.id, options));
        }
        return;
      }
      if (this.session.status === 'processing') {
        await this.followJob(this.session.job_id);
        return;
      }
      this.byId('import-result').textContent =
        '上传完成的文件保留在本批次中；上传中断后可继续。全部校验通过后才会写入数据库。';
      this.transferSummary(
        this.session.uploaded,
        this.session.total,
        this.session.uploaded_bytes,
        this.session.total_bytes,
      );
      if (this.session.files.some((file) => !file.uploaded)) {
        this.setBusy(true, 'uploading');
        this.uploadProgress();
      }
      for (const group of pendingUploadGroups(this.session.files)) {
        if (this.cancelled || this.disposed) {
          return;
        }
        try {
          await this.uploadGroup(group);
        } catch (error) {
          if (this.cancelled || this.disposed) {
            return;
          }
          try {
            this.session = await this.request((options) => getImportSession(this.session.id, options));
          } catch {
            throw error;
          }
          this.uploadProgress();
          const missing = group.items.find((item) => !this.session.files[item.index].uploaded);
          if (missing) {
            if (error instanceof Error) {
              error.filename = missing.filename;
            }
            throw error;
          }
          continue;
        }
        if (this.cancelled || this.disposed) {
          return;
        }
        for (const item of group.items) {
          this.session.files[item.index].uploaded = true;
          this.session.uploaded += 1;
          this.session.uploaded_bytes += item.size;
        }
        this.uploadProgress();
      }
      if (this.cancelled || this.disposed) {
        return;
      }
      if (!dryRun && this.conflicts.some((file) => !this.decisions.has(file.filename))) {
        throw new Error('请先为每份同名文件选择更新、新增独立来源或跳过，再点击确认导入。');
      }
      this.setBusy(true, 'validating');
      const body = {
        decisions: [...this.decisions.values()],
      };
      // 同一批已完成预校验且已选完同名处理方式，交给正式导入做最终复核。
      // 新批次和失败重试仍执行预校验。
      const reviewedConflicts =
        !dryRun &&
        this.conflicts.length > 0 &&
        this.session.status === 'validated' &&
        this.validatedSessionId === this.session.id;
      if (!reviewedConflicts) {
        this.progress('validating', '文件已上传，正在提交校验任务…', 0, 0);
        const preview = await this.request((options) => submitImportSession(this.session.id, body, true, options));
        const checked = await this.followJob(preview?.id, true);
        if (!checked || checked.status !== 'succeeded' || dryRun || this.conflicts.length) {
          return;
        }
      }
      const job = await this.request((options) => submitImportSession(this.session.id, body, false, options));
      if (job?.id) {
        this.trackFormalJob(job.id);
      }
      await this.followJob(job?.id, false);
    } catch (e) {
      if (!this.cancelled) {
        this.showError(e);
      }
    } finally {
      this.setBusy(false);
    }
  }
  setHistoryLink(visible) {
    const button = this.byId('import-view-history');
    if (button) {
      button.hidden = !visible;
    }
  }
  trackFormalJob(id) {
    if (this.confirmedJob === id) {
      return;
    }
    this.confirmedJob = id;
    this.conflicts = [];
    this.renderConflicts();
    this.setHistoryLink(true);
    this.byId('import-result').textContent = '已正式提交。关闭弹窗后，后台会继续处理。';
    this.progress('queued', '已提交，正在查询后台任务进度。', 0, 0);
    this.onSubmitted?.(id);
  }
  async followJob(id, expectedDryRun) {
    if (!id) {
      throw new Error('服务未返回有效任务编号，请点击确认导入重新查询。');
    }
    let readFailures = 0;
    for (;;) {
      if (this.disposed) {
        return;
      }
      let job;
      try {
        job = await this.request((options) => getImportJob(id, options));
      } catch (reason) {
        const e = reason instanceof Error ? reason : new Error(String(reason));
        if (this.confirmedJob === id && LineageResponse.isNotFound(e)) {
          this.confirmedJob = '';
          throw new Error('任务状态已过期，请查看导入记录核对最终结果。');
        }
        const temporary =
          e.retryable === true ||
          [429, 502, 503, 504].includes(e.status) ||
          (e.status === 409 && e.data?.code === 'SNAPSHOT_REFRESHING');
        if (temporary && readFailures < this.pollRetryLimit) {
          readFailures++;
          this.byId('import-progress-title').textContent = '正在恢复任务进度';
          this.byId('import-progress-text').textContent =
            '连接暂时不可用，正在重新查询原任务（' + readFailures + ' / ' + this.pollRetryLimit + '），请稍候。';
          await new Promise((resolve) => setTimeout(resolve, Math.min(1000 * 2 ** (readFailures - 1), 8000)));
          continue;
        }
        if (!e.message.includes('后台任务')) {
          e.message += ' 后台任务可能仍在运行。';
        }
        e.message += ' 点击“确认导入”可重新查询任务状态。';
        throw e;
      }
      readFailures = 0;
      if (
        !job ||
        !['preparing', 'queued', 'running', 'reconciling', 'failed', 'succeeded'].includes(job.status) ||
        typeof job.phase !== 'string'
      ) {
        throw new Error('服务返回的任务状态异常，请点击确认导入重新查询。');
      }
      if (typeof expectedDryRun === 'boolean' && job.dry_run !== expectedDryRun) {
        throw new Error(
          '服务返回的任务类型与' +
            (expectedDryRun ? '校验' : '正式导入') +
            '请求不一致，请刷新页面核对处理结果后再继续。',
        );
      }
      const names = {
        queued: '等待处理',
        validating: '校验文件',
        writing: '写入数据',
        building: '构建血缘图',
        committing: '提交结果',
        complete: '处理完成',
      };
      if (job.dry_run === false) {
        this.trackFormalJob(id);
        if (job.status === 'succeeded' || job.status === 'failed') {
          this.confirmedJob = '';
          this.onFinished?.(id);
        }
      }
      const total = job.phase === 'validating' ? job.total : job.phase_total || 0;
      const current = job.phase_processed ?? job.processed;
      const elapsed = Number.isFinite(job.elapsed_millis)
        ? ' · 已用时 ' + Math.floor(job.elapsed_millis / 1000) + ' 秒'
        : '';
      const stalled =
        job.status === 'running' && job.idle_millis >= 30000
          ? ' · 服务连接正常，当前步骤已等待 ' +
            Math.floor(job.idle_millis / 1000) +
            ' 秒；长时间无变化时请核对服务日志。'
          : '';
      this.progress(
        job.phase,
        (job.message || names[job.phase] || '处理中') +
          (total ? ' · ' + current + ' / ' + total + (job.phase === 'writing' ? ' 条变更' : '') : '') +
          (job.filename ? ' · ' + job.filename : '') +
          elapsed +
          stalled,
        current,
        total,
      );
      if (job.status === 'failed') {
        return this.showJobFailure(job);
      }
      if (job.status === 'succeeded') {
        return this.showJobSuccess(job);
      }
      await waitForNextJobPoll();
    }
  }
  showError(error) {
    if (this.confirmedJob) {
      this.pauseProgress('暂时无法查询进度');
      this.byId('import-progress-text').textContent = '已正式提交，可查看导入记录或点击「确认导入」重新查询原任务。';
      this.byId('import-result').textContent = error?.message || String(error);
      return;
    }
    if (this.phase === 'uploading' && this.session) {
      this.uploadProgress();
    }
    this.pauseProgress(this.phase === 'uploading' ? '上传已暂停' : '处理暂停');
    this.byId('import-result').textContent = (error.filename ? '文件：' + error.filename + '\n' : '') + error.message;
    this.byId('import-progress-text').textContent = '处理暂停，请查看下方提示。';
  }
  async cancel() {
    this.cancelled = true;
    this.uploadController?.abort();
    try {
      if (this.session) {
        await this.request((options) => deleteImportSession(this.session.id, options));
      }
      this.remember(null);
      this.session = null;
      this.pauseProgress('上传已取消', 'cancelled');
      this.byId('import-progress-text').textContent = '本次上传已取消，未写入数据库。';
      this.byId('import-result').textContent = '本次上传已取消，未写入数据库。已上传的临时文件会清理。';
    } catch (e) {
      this.showError(e);
    }
  }
  async reset() {
    if (this.busy) {
      return;
    }
    try {
      if (this.session) {
        await this.request((options) => deleteImportSession(this.session.id, options));
      }
    } catch (e) {
      if (!LineageResponse.isNotFound(e)) {
        this.showError(e);
        return;
      }
    }
    this.session = null;
    this.remember(null);
    this.files = [];
    this.setHistoryLink(false);
    this.hasSelection = false;
    this.fileReadError = '';
    this.ignored = 0;
    this.validatedSessionId = null;
    this.conflicts = [];
    this.decisions.clear();
    this.renderConflicts();
    this.byId('file-input').value = '';
    this.byId('directory-input').value = '';
    this.byId('import-progress').hidden = true;
    this.byId('import-errors').hidden = true;
    this.selectionInfo();
    this.setBusy(false);
    this.byId('import-result').textContent = '请重新选择文件或目录。';
  }
  downloadErrors() {
    if (!this.failure) {
      return;
    }
    const lines = [
      '导入失败清单',
      '本批未写入。',
      '',
      ...(this.failure.failed_files || []),
      '',
      ...(this.failure.issues || []).map((i) =>
        [i.filename || i.document, i.location, i.message].filter(Boolean).join(' | '),
      ),
      '',
      '详细错误最多列出 200 条；失败文件清单列出本批发现的全部失败文件。',
    ];
    const url = URL.createObjectURL(
      new Blob(['\ufeff' + lines.join('\r\n')], {
        type: 'text/plain;charset=utf-8',
      }),
    );
    const a = document.createElement('a');
    a.href = url;
    a.download = '导入失败清单.txt';
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }
  showJobFailure(job) {
    this.validatedSessionId = null;
    this.pauseProgress(job.dry_run || job.phase === 'validating' ? '校验失败' : '导入失败');
    this.failure = job;
    this.byId('import-progress-text').textContent = String(job.error || '请查看下方错误详情。').includes('OutOfMemoryError')
      ? '导入引擎内存不足，本批未写入。请核对服务内存配置后重试。'
      : job.error || '请查看下方错误详情。';
    this.byId('import-errors').hidden = !(job.issues?.length || job.failed_files?.length);
    let details =
      job.error +
      (job.failed_files?.length
        ? '\n失败文件 ' + job.failed_files.length + ' 份：\n' + job.failed_files.slice(0, 20).join('\n')
        : '');
    if (job.issues?.length) {
      details +=
        '\n\n' +
        job.issues
          .slice(0, 5)
          .map((i) => (i.filename || i.document || '') + '：' + i.message)
          .join('\n');
    }
    this.byId('import-result').textContent = details;
    if (job.issues?.some((issue) => issue.code === 'IMPORT_REVIEW_STALE')) {
      this.decisions.clear();
      this.conflicts = [];
      this.renderConflicts();
    }
    return job;
  }
  showJobSuccess(job) {
    const r = job.result;
    const skippedEmpty = r.skipped_empty ? '\n已自动跳过空文件 ' + r.skipped_empty + ' 份。' : '';
    const skipped = r.unchanged ? '\n已跳过 ' + r.unchanged + ' 份（内容相同或手动跳过）。' : '';
    this.conflicts = job.dry_run
      ? r.issues?.find((issue) => issue.code === 'IMPORT_NAME_CONFLICT')?.data?.files || []
      : [];
    this.renderConflicts();
    this.byId('import-result').textContent =
      (job.dry_run ? '校验通过，尚未写入数据。可以直接点击确认导入，无需重复上传。\n预计：' : '') +
      '新增 ' +
      r.added +
      ' 份，更新 ' +
      r.updated +
      ' 份，失败 0 份。' +
      skipped +
      skippedEmpty +
      (job.dry_run ? '\n本次仅校验文件结构和语义；确认导入时才构建完整血缘图并保存。' : '') +
      (job.dry_run && r.issues_returned ? '\n另有数据提示；这些提示不影响本次成功结果。' : '');
    this.progress('complete', job.dry_run ? '校验完成，等待确认导入' : '导入完成', 1, 1);
    if (job.dry_run || r.graph_rebuilt === false) {
      this.root.querySelectorAll('#import-steps li').forEach((node, i) => node.classList.toggle('done', i < 2));
    }
    if (job.dry_run) {
      this.session.status = 'validated';
      this.validatedSessionId = this.session.id;
      if (this.conflicts.length) {
        this.byId('import-result').textContent =
          '文件结构校验通过；发现 ' +
          this.conflicts.length +
          ' 份同名但内容不同的文件。请在上方逐份选择处理方式，当前尚未写入数据。' +
          skippedEmpty;
      }
    } else {
      this.validatedSessionId = null;
      this.decisions.clear();
      this.remember(null);
      this.session = null;
    }
    return job;
  }
}
