import LineageAsset from '@/utils/lineage/services/asset-context.js';
import {
  resolveLineageTable,
  getLineageGraph,
  getLineageLines,
  getLineageNodes,
  getLineageEvidence,
  getLineageDefinitions,
} from '@/api/knowledgeManagement/lineageView/lineage.js';
import LineageResponse from '@/utils/lineage/services/response.js';
import { createLineageConsistency } from '@/utils/lineage/services/consistency.js';
import { displayScopedReference } from '@/utils/lineage/services/scoped-reference.js';
import { definitionJson } from '@/utils/lineage/services/definition-json.js';
import { DETAIL_GRAPH_LIMITS, SUMMARY_GRAPH_LIMITS } from '@/utils/lineage/services/graph-display.js';

// 每个组件独立管理图谱、查询及监听；所有 DOM 查询限制在该组件 root 内。
class LineageTableController {
  constructor(root, { state, ui }, { identity: getIdentity, preview, reader, onError }) {
    this.root = root;
    this.state = state;
    this.ui = ui;
    this.getIdentity = getIdentity;
    this.bindMethods();
    this.reader = reader || createLineageConsistency();
    this.preview = preview;
    this.limits = preview ? SUMMARY_GRAPH_LIMITS : DETAIL_GRAPH_LIMITS;
    this.onError = onError;
    this.abortController = new AbortController();
    this.timers = new Set();
    this.cleanups = [];
    this.disposed = false;
    this.graphRevision = 0;
    this.detailRevision = 0;
    this.assetRevision = 0;
    this.panelRequestRevision = new WeakMap();
    this.view = {
      x: 0,
      y: 0,
      w: 1000,
      h: 600,
    };
    this.bounds = {
      ...this.view,
    };
    this.graphPositions = new Map();
    this.sqlFallbackReasons = {
      parse_failed: 'SQL 不完整或当前语法解析未通过',
      analysis_failed: '语法树处理未完成，需要核查原始 SQL',
      multiple_statements: '包含多条 SQL，需要结合完整加工过程核查',
      positional_insert: '目标列按位置赋值，需要核查 INSERT 列与 SELECT 输出的对应关系',
      positional_create: '建表语句指定了目标列，需要核查列与查询输出的对应关系',
      incomplete_sql_fragment: '只有部分 SQL，无法确认目标字段',
      unresolved_statement: '当前语句或表达式无法完成值来源判定',
      missing_target: '缺少可核对的目标字段',
    };
    this.actions = {
      nodeTooltip: this.nodeTooltip,
      focusNode: this.run(this.focusNode),
      returnToOriginal: this.run(this.returnToOriginal),
      trace: this.run((direction) => this.loadGraph(this.state.graph?.root || this.state.selected?.id, direction)),
      graphChanged: this.run(() => this.loadGraph(this.state.graph?.root)),
      zoom: this.zoom,
      fitView: this.fitView,
      locateGraphNode: this.locateGraphNode,
      clearGraphLocate: this.clearGraphLocate,
    };
    this.start = this.run(async () => {
      const resize = new ResizeObserver(
        this.debounce(() => {
          if (this.state.graph) {
            this.fitView();
          }
        }),
      );
      resize.observe(this.root);
      this.cleanups.push(() => resize.disconnect());
      await this.initializeAssetViewer();
    });
    this.registerGraphListeners();
  }
  findElement(id) {
    return this.root.querySelector('#' + id);
  }
  pretty(data) {
    return JSON.stringify(data, null, 2);
  }
  run(fn) {
    return (...args) =>
      Promise.resolve()
        .then(() => fn(...args))
        .catch((error) => this.notify(error.message, true));
  }
  displayQualified(node) {
    return node?.display_qualified_name || node?.qualified_name || '';
  }
  displayNodeName(node) {
    return (node?.chinese_name ? node.chinese_name + ' · ' : '') + (node?.display_name || node?.name || '');
  }
  displayBusinessQualified(node) {
    return (node?.chinese_name ? node.chinese_name + ' · ' : '') + this.displayQualified(node);
  }
  displayNamespace(node) {
    return node?.display_namespace || node?.namespace || '';
  }
  displayTableName(node) {
    return (
      node?.display_table ||
      (node?.type === 'table' ? this.displayQualified(node) : node?.parent_id?.replace('table:', '')) ||
      ''
    );
  }
  short(text, limit = 28) {
    return text.length > limit ? text.slice(0, limit - 1) + '…' : text;
  }
  listen(target, type, handler, options) {
    target.addEventListener(type, handler, options);
    this.cleanups.push(() => target.removeEventListener(type, handler, options));
  }
  labelStatus(status) {
    return (
      {
        resolved: '明确业务',
        candidate: '条件候选',
        partial: '部分解析，待核实',
        unresolved: '待解析',
        technical: '技术来源标签',
        empty: '空值标签',
      }[status] || status
    );
  }
  appendLabelEvidence(container, row) {
    const method =
      {
        direct: '直接记录',
        ancestor: '父路径继承',
        branch_group: '加工分支组传播',
        reference: '上游标签字段追溯',
        rule: '标签规则解析',
      }[row.method] || row.method;
    container.append(this.el('small', '标签方式：' + method + (row.source_path ? '，来自 ' + row.source_path : '')));
    if (row.basis) {
      container.append(this.el('small', row.basis));
    }
    if (row.driver_table) {
      container.append(this.el('small', '本段主表：' + row.driver_table));
    }
    if (row.filter_condition) {
      container.append(this.jsonDisclosure('本段取数条件', row.filter_condition));
    }
    for (const value of row.labels || []) {
      container.append(this.el('b', value.name));
      if (value.conditions?.length) {
        container.append(this.jsonDisclosure('适用条件（未执行业务数据）', value.conditions));
      }
      if (value.evidence?.length) {
        container.append(this.jsonDisclosure('标签上游出处', value.evidence));
      }
    }
    for (const issue of row.issues || []) {
      container.append(this.el('small', issue, 'mapping-pending'));
    }
  }
  displayScope(id) {
    const value = String(id || '').trim();
    return (
      this.state.scopeLabels.get(value.toLowerCase()) ||
      (/^scope_/i.test(value) ? '应用范围待识别' : value.toUpperCase())
    );
  }
  displayScopes(ids, empty = '无') {
    return [...new Set((ids || []).map(this.displayScope).filter(Boolean))].join('、') || empty;
  }
  displayDocument(id, scriptName = '') {
    const nativeId = String(id || '')
      .trim()
      .replace(/^(?:scope_[^:]+|east|standard|std|ybt)(?::|$)/i, '');
    const filename = nativeId.startsWith('legacy:') ? nativeId.slice(7) : '';
    return String(filename || scriptName || nativeId || '来源文档').replace(/\\/g, '/');
  }
  readableLineageDetails(value, key = '') {
    if (Array.isArray(value)) {
      return value.map((item) => this.readableLineageDetails(item, key));
    }
    if (value && typeof value === 'object') {
      return Object.fromEntries(
        Object.entries(value).map(([name, item]) => {
          if (['logic', 'transform_logic', 'metadata'].includes(name)) {
            return [name, item];
          }
          if (name === 'document') {
            return [name, this.displayDocument(item, value.script_name)];
          }
          if (name === 'business_line') {
            return [name, this.displayScope(item)];
          }
          return [name, this.readableLineageDetails(item, name)];
        }),
      );
    }
    if (
      typeof value === 'string' &&
      [
        'ref',
        'source',
        'target',
        'original_source',
        'original_target',
        'id',
        'node_id',
        'parent_id',
        'qualified_name',
        'original_qualified_name',
        'original_ids',
        'original_names',
        'source_table',
        'target_table',
        'business_table',
      ].includes(key)
    ) {
      return displayScopedReference(value);
    }
    if (typeof value === 'string' && ['defined_lines', 'referenced_lines'].includes(key)) {
      return this.displayScope(value);
    }
    return value;
  }
  nodeTooltip(node) {
    const displayed = this.displayBusinessQualified(node);
    return (
      displayed +
      (node?.type === 'table' ? '\n应用：' + (node.application || '未记录') + '　schema：' + (node.schema || node.namespace || '未记录') : '') +
      (node?.mapping_pending ? '\n待匹配：' + node.mapping_message : '') +
      (node?.mapping_changed ? '\n原始成员：' + (node.original_names || [node.original_qualified_name]).join('、') : '')
    );
  }
  displayEntityId(id, nodes = this.state.graph?.nodes || []) {
    const node = nodes.find((item) => item.id === id);
    return node ? this.displayBusinessQualified(node) : displayScopedReference(id);
  }
  el(tag, text, className) {
    const node = document.createElement(tag);
    if (text !== undefined && text !== null) {
      node.textContent = text;
    }
    if (className) {
      node.className = className;
    }
    return node;
  }
  button(text, handler, className) {
    const node = this.el('button', text, className);
    node.type = 'button';
    node.addEventListener('click', this.run(handler));
    return node;
  }
  notify(message, error = false, persistent = false) {
    if (this.disposed) {
      return;
    }
    clearTimeout(this.noticeTimer);
    Object.assign(this.ui.notice, {
      text: message,
      error,
      visible: true,
    });
    if (!persistent) {
      this.noticeTimer = setTimeout(
        () => {
          this.ui.notice.visible = false;
        },
        error ? 9000 : 4000,
      );
    }
  }
  async api(apiCall, params = {}) {
    const data = {
      view: this.state.lineageView,
      ...params,
    };
    const paged = [resolveLineageTable, getLineageNodes, getLineageEvidence, getLineageDefinitions].includes(apiCall);
    return this.reader.request(apiCall, paged ? LineageResponse.pageData(data) : LineageResponse.queryParams(data), {
      signal: this.abortController.signal,
    });
  }
  debounce(fn, delay = 220) {
    let timer;
    return (...args) => {
      clearTimeout(timer);
      this.timers.delete(timer);
      timer = setTimeout(() => {
        this.timers.delete(timer);
        if (!this.disposed) {
          this.run(() => fn(...args))();
        }
      }, delay);
      this.timers.add(timer);
    };
  }
  pager(container, offset, limit, total, change) {
    const row = this.el('div', null, 'pager');
    const prev = this.button('上一页', () => change(Math.max(0, offset - limit)));
    const next = this.button('下一页', () => change(offset + limit));
    prev.disabled = offset === 0;
    next.disabled = offset + limit >= total;
    row.append(
      prev,
      this.el('span', Math.floor(offset / limit) + 1 + ' / ' + Math.max(1, Math.ceil(total / limit))),
      next,
    );
    container.append(row);
  }
  async focusNode(id, direction = 'both') {
    await this.loadGraph(id, direction);
  }
  async returnToOriginal() {
    const original = this.state.originalTrace;
    if (original && this.state.graph?.root !== original.id) {
      await this.loadGraph(original.id, original.direction, original);
    }
  }
  async loadGraph(id, direction = this.state.direction, { depth, constants } = this.ui) {
    if (!id) {
      return this.notify('请先指定数据表。');
    }
    const revision = ++this.graphRevision;
    this.state.graphReady = false;
    const limits = this.limits;
    const data = await this.api(getLineageGraph, {
      id,
      direction,
      depth,
      max_nodes: limits.maxNodes,
      max_edges: limits.maxEdges,
      include_constants: constants,
    });
    if (revision !== this.graphRevision || this.disposed) {
      return;
    }
    const selected = data.nodes.find((node) => node.id === data.root);
    if (!selected) {
      throw new Error('当前表暂无可展示的图谱节点。');
    }
    this.state.graph = data;
    this.state.direction = direction;
    this.ui.depth = depth;
    this.ui.constants = constants;
    this.ui.graphTitle = this.displayBusinessQualified(selected);
    if (!this.preview && (!this.state.originalTrace || this.state.originalTrace.id === selected.id)) {
      this.state.originalTrace = { id: selected.id, title: this.ui.graphTitle, direction, depth, constants };
    }
    this.ui.graphTooltip = this.nodeTooltip(selected);
    this.findElement('graph-empty').hidden = true;
    this.drawGraph(true);
    this.state.graphReady = true;
    await this.selectNode(selected);
  }
  svg(tag, attributes = {}, text = '') {
    const node = document.createElementNS('http://www.w3.org/2000/svg', tag);
    for (const [key, value] of Object.entries(attributes)) {
      node.setAttribute(key, value);
    }
    if (text !== undefined) {
      node.textContent = text;
    }
    return node;
  }
  drawGraph(fit = false) {
    if (!this.state.graph) {
      return;
    }
    this.ui.graphFind.locatedId = '';
    const data = this.state.graph;
    const content = this.findElement('graph-content');
    content.replaceChildren();
    const columns = new Map();
    for (const node of data.nodes) {
      const key = node.distance || 0;
      if (!columns.has(key)) {
        columns.set(key, []);
      }
      columns.get(key).push(node);
    }
    const positions = new Map();
    const graphNodes = new Map(data.nodes.map((node) => [node.id, node]));
    const levels = [...columns.keys()].sort((a, b) => a - b);
    const height = Math.max(220, ...[...columns.values()].map((items) => items.length * 98));
    levels.forEach((level, col) => {
      const items = columns.get(level).sort((a, b) => a.id.localeCompare(b.id));
      items.forEach((node, row) =>
        positions.set(node.id, {
          x: col * 335 + 30,
          y: (height - items.length * 98) / 2 + row * 98 + 25,
        }),
      );
    });
    this.graphPositions = positions;
    this.bounds = {
      x: -10,
      y: -25,
      w: Math.max(380, levels.length * 335),
      h: height + 110,
    };
    this.drawGraphEdges(data, positions, graphNodes, content);
    this.drawGraphNodes(data, positions, content);
    if (fit) {
      this.fitView();
    }
  }
  applyView() {
    this.findElement('graph').setAttribute('viewBox', [this.view.x, this.view.y, this.view.w, this.view.h].join(' '));
  }
  clearGraphLocate() {
    this.ui.graphFind.locatedId = '';
    this.root.querySelectorAll('.graph-node.located').forEach((node) => node.classList.remove('located'));
  }
  locateGraphNode(id) {
    const node = this.state.graph?.nodes.find((item) => item.id === id);
    const position = this.graphPositions.get(id);
    if (!node || !position) {
      return this.notify('当前图中未找到该节点，请重新查找。');
    }
    this.clearGraphLocate();
    this.ui.graphFind.locatedId = id;
    this.root
      .querySelectorAll('#graph-content [data-node-id]')
      .forEach((item) => item.classList.toggle('located', item.dataset.nodeId === id));
    const box = this.findElement('graph').getBoundingClientRect();
    const width = Math.max(1, box.width);
    const height = Math.max(1, box.height);
    const w = Math.max(460, width / 1.2);
    const h = (w * height) / width;
    this.view = {
      x: position.x + 115 - w / 2,
      y: position.y + 34 - h / 2,
      w,
      h,
    };
    this.applyView();
    this.notify('已定位：' + this.displayBusinessQualified(node));
  }
  fitView() {
    const box = this.findElement('graph').getBoundingClientRect();
    const ratio = box.width / Math.max(1, box.height);
    const w = Math.max(this.bounds.w, this.bounds.h * ratio);
    const h = w / ratio;
    this.view = {
      x: this.bounds.x - (w - this.bounds.w) / 2,
      y: this.bounds.y - (h - this.bounds.h) / 2,
      w,
      h,
    };
    this.applyView();
  }
  zoom(factor, cx = 0.5, cy = 0.5) {
    const w = Math.max(200, Math.min(50000, this.view.w * factor));
    const h = (this.view.h * w) / this.view.w;
    this.view = {
      x: this.view.x + (this.view.w - w) * cx,
      y: this.view.y + (this.view.h - h) * cy,
      w,
      h,
    };
    this.applyView();
  }
  async selectNode(node) {
    this.state.selected = node;
    const revision = ++this.detailRevision;
    this.root
      .querySelectorAll('#graph-content [data-node-id]')
      .forEach((item) => item.classList.toggle('selected', item.dataset.nodeId === node.id));
    if (this.preview) {
      return;
    }
    const box = this.findElement('details-content');
    box.replaceChildren(this.el('h3', this.displayBusinessQualified(node)));
    this.renderNodeHeader(node, box);
    if (revision !== this.detailRevision) {
      return;
    }
    if (node.type === 'table') {
      const section = this.el('section', null, 'detail-section');
      section.append(this.el('h3', '字段目录 · ' + node.field_count));
      section.append(
        this.el('p', '在本表中搜索并选择字段，查看字段上下游。目录包含已定义字段和仅被引用的字段。', 'detail-kv'),
      );
      const input = this.el('input', null, 'field-search');
      input.placeholder = '输入字段英文或中文名';
      input.setAttribute('aria-label', '筛选此表字段');
      const list = this.el('div');
      section.append(input, list);
      box.append(section);
      let fieldRevision = 0;
      const load = async (offset = 0) => {
        const requestRevision = ++fieldRevision;
        const fields = await this.api(getLineageNodes, {
          kind: 'column',
          parent_id: node.id,
          q: input.value,
          limit: 15,
          offset,
        });
        if (revision !== this.detailRevision || requestRevision !== fieldRevision) {
          return;
        }
        list.replaceChildren();
        for (const field of fields.items) {
          const item = this.button('', () => this.focusNode(field.id), 'field-button');
          item.dataset.fieldId = field.id;
          item.title = this.nodeTooltip(field);
          const status = field.mapping_pending
            ? '待匹配 · ' + field.original_table
            : field.defined
              ? '查看字段血缘'
              : '仅被引用 · 查看血缘';
          item.append(
            this.el('span', this.displayNodeName(field)),
            this.el('small', status, field.mapping_pending ? 'mapping-pending' : ''),
          );
          list.append(item);
        }
        this.pager(list, offset, 15, fields.total, load);
      };
      input.addEventListener(
        'input',
        this.debounce(() => load()),
      );
      await load();
    }
    if (revision !== this.detailRevision) {
      return;
    }
    const evidence = this.el('section', null, 'detail-section');
    box.append(evidence);
    await this.evidencePanel(evidence, node.id, {}, revision);
    if (revision !== this.detailRevision) {
      return;
    }
    const definitions = this.el('section', null, 'detail-section');
    box.append(definitions);
    await this.definitionsPanel(definitions, node.id, revision);
  }
  jsonDisclosure(title, value) {
    const item = this.el('details');
    item.append(
      this.el('summary', title),
      this.el('pre', typeof value === 'string' ? value : this.pretty(value), 'code-block'),
    );
    return item;
  }
  async evidencePanel(container, id, filter, revision, offset = 0, q = '') {
    const requestRevision = (this.panelRequestRevision.get(container) || 0) + 1;
    this.panelRequestRevision.set(container, requestRevision);
    const refocus = document.activeElement?.classList.contains('evidence-search');
    const data = await this.api(getLineageEvidence, {
      id,
      ...filter,
      q,
      offset,
      limit: 8,
    });
    if (revision !== this.detailRevision || this.panelRequestRevision.get(container) !== requestRevision) {
      return;
    }
    const filtered = Boolean(filter.source && filter.target);
    const count = q ? data.total + ' / ' + data.unfiltered_total : data.total;
    container.replaceChildren(this.el('h3', filtered ? '当前连线依据 · ' + count : '直接关系依据 · ' + count));
    const search = this.el('input', null, 'detail-search evidence-search');
    search.type = 'search';
    search.value = q;
    search.placeholder = '搜索来源、目标、业务、脚本或 SQL';
    search.setAttribute('aria-label', '搜索直接关系依据');
    search.addEventListener(
      'input',
      this.debounce(() => this.evidencePanel(container, id, filter, revision, 0, search.value.trim())),
    );
    container.append(search);
    if (refocus) {
      queueMicrotask(() => {
        search.focus();
        search.setSelectionRange(search.value.length, search.value.length);
      });
    }
    if (!filtered) {
      const counts = ['上游字段关系 ' + data.direct_upstream, '下游字段关系 ' + data.direct_downstream];
      if (data.internal) {
        counts.push((id.startsWith('table:') ? '表内字段关系 ' : '自身引用关系 ') + data.internal);
      }
      container.append(this.el('p', counts.join(' · '), 'evidence-counts'));
      container.append(this.el('p', '仅统计与当前对象直接相连的一跳关系，不包含第二层及更远的间接链路。', 'detail-kv'));
    }
    if (!data.total) {
      container.append(
        this.el(
          'p',
          q
            ? '没有匹配的关系依据，请调整搜索关键词。'
            : '当前没有直接关系记录，可在字段加工明细中核对来源列表和原始逻辑。',
          'muted',
        ),
      );
      return;
    }
    const disclosure = this.el('details', null, 'evidence-disclosure');
    disclosure.open = filtered || offset > 0;
    disclosure.append(this.el('summary', filtered ? '查看具体依据' : '展开查看 ' + data.total + ' 条来源依据'));
    const list = this.el('div');
    disclosure.append(list);
    container.append(disclosure);
    for (const evidence of data.items) {
      list.append(this.createEvidenceCard(evidence));
    }
    this.pager(list, offset, 8, data.total, (next) => this.evidencePanel(container, id, filter, revision, next, q));
  }
  async definitionsPanel(container, id, revision, offset = 0, q = '') {
    const requestRevision = (this.panelRequestRevision.get(container) || 0) + 1;
    this.panelRequestRevision.set(container, requestRevision);
    const refocus = document.activeElement?.classList.contains('definition-search');
    const data = await this.api(getLineageDefinitions, {
      id,
      q,
      offset,
      limit: 5,
    });
    if (revision !== this.detailRevision || this.panelRequestRevision.get(container) !== requestRevision) {
      return;
    }
    const count = q ? data.total + ' / ' + data.unfiltered_total : data.total;
    container.replaceChildren(this.el('h3', '字段加工明细 · ' + count));
    container.append(
      this.el(
        'p',
        '这里按原始 JSON 的 target 记录展示。一个字段在多个文件或多个分支中出现时，会保留多条定义；仅被下游引用、但没有本表 target 定义的字段不会出现在这里。',
        'detail-kv',
      ),
    );
    const search = this.el('input', null, 'detail-search definition-search');
    search.type = 'search';
    search.value = q;
    search.placeholder = '搜索目标字段、表达式、SQL 或脚本';
    search.setAttribute('aria-label', '搜索字段加工明细');
    search.addEventListener(
      'input',
      this.debounce(() => this.definitionsPanel(container, id, revision, 0, search.value.trim())),
    );
    container.append(search);
    if (refocus) {
      queueMicrotask(() => {
        search.focus();
        search.setSelectionRange(search.value.length, search.value.length);
      });
    }
    if (!data.total) {
      container.append(
        this.el('p', q ? '没有匹配的字段加工明细，请调整搜索关键词。' : '当前对象没有目标字段加工定义。', 'muted'),
      );
    }
    for (const record of data.items) {
      const card = this.el('article', null, 'evidence-card');
      if (record.business_line) {
        card.append(this.el('small', '来源范围：' + this.displayScope(record.business_line)));
      }
      if (record.mapping_basis?.rows?.length) {
        card.append(
          this.el('small', '原始目标：' + displayScopedReference(record.original_target)),
          this.jsonDisclosure('表映射依据', this.readableLineageDetails(record.mapping_basis)),
        );
      }
      const documentName = this.displayDocument(record.document, record.script_name);
      card.append(
        this.el(
          'b',
          (record.target_chinese_name ? record.target_chinese_name + ' · ' : '') +
            (record.target_display_name || displayScopedReference(record.target)),
        ),
        this.el('small', documentName + ' · 第 ' + (Number(record.index) + 1) + ' 条加工记录'),
        this.el('small', this.definitionSourceCount(record)),
        this.jsonDisclosure('查看来源与加工详情', this.readableLineageDetails(definitionJson(record, documentName))),
      );
      container.append(card);
    }
    this.pager(container, offset, 5, data.total, (next) => this.definitionsPanel(container, id, revision, next, q));
  }
  definitionSourceCount(record) {
    if (record.sources?.length) {
      return record.sources.length + ' 条来源';
    }
    if (Object.keys(record.transform_logic || {}).length) {
      return '有加工逻辑，未提供来源列表';
    }
    return '来源与加工逻辑均为空（正常）';
  }
  async edgeDetails(edge) {
    const revision = ++this.detailRevision;
    const box = this.findElement('details-content');
    const internal = edge.source === edge.target;
    box.replaceChildren(
      this.el('h3', internal ? (edge.source.startsWith('table:') ? '表内字段依赖' : '字段自身引用') : '当前连线详情'),
      this.el('p', this.displayEntityId(edge.source) + ' → ' + this.displayEntityId(edge.target), 'detail-kv'),
    );
    if (internal) {
      box.append(this.el('p', '以下内容来自原始字段依赖记录，具体业务含义需结合 SQL 判断。', 'detail-kv'));
    }
    await this.evidencePanel(
      box.appendChild(this.el('section')),
      edge.source,
      {
        source: edge.source,
        target: edge.target,
      },
      revision,
    );
  }
  async initializeAssetViewer(nodeId = '', offset = 0) {
    const revision = ++this.assetRevision;
    ++this.graphRevision;
    ++this.detailRevision;
    this.state.graph = null;
    this.state.graphReady = false;
    this.state.originalTrace = null;
    this.state.selected = null;
    this.findElement('graph-content').replaceChildren();
    this.findElement('details-content')?.replaceChildren();
    const loading = this.findElement('graph-empty');
    loading.hidden = false;
    const identity = this.getIdentity();
    if (nodeId) {
      identity.node_id = nodeId;
    }
    this.state.lineageView = identity.view;
    const entry = this.findElement('asset-entry');
    entry.hidden = true;
    entry.replaceChildren();
    try {
      if (this.preview) {
        await this.focusNode(identity.node_id);
        return;
      }
      if (!identity.table_name) {
        throw Error('请通过 tableName 传入英文表名。');
      }
      const result = await this.api(resolveLineageTable, {
        ...identity,
        offset,
        limit: 50,
      });
      if (revision !== this.assetRevision) {
        return;
      }
      LineageAsset.renderResolution(
        entry,
        result,
        (node) => this.run(() => this.initializeAssetViewer(node.id))(),
        (start) => this.run(() => this.initializeAssetViewer(nodeId, start))(),
      );
      if (result.status !== 'unique') {
        loading.hidden = true;
        return;
      }
      if (!this.state.scopeLabels.size) {
        const lines = await this.api(getLineageLines);
        if (revision !== this.assetRevision) {
          return;
        }
        this.state.scopeLabels = new Map(lines.items.map((item) => [item.id.toLowerCase(), item.name]));
      }
      await this.focusNode(result.selected.id);
    } catch (error) {
      if (revision !== this.assetRevision) {
        return;
      }
      loading.hidden = true;
      this.onError?.(error);
      entry.hidden = false;
      entry.replaceChildren(
        this.el('h2', '血缘暂未显示'),
        this.el('p', error.message),
        this.button('重新查询', () => this.initializeAssetViewer(nodeId, offset)),
      );
    }
  }
  dispose() {
    this.disposed = true;
    ++this.graphRevision;
    ++this.detailRevision;
    ++this.assetRevision;
    this.abortController.abort();
    clearTimeout(this.noticeTimer);
    for (const timer of this.timers) {
      clearTimeout(timer);
    }
    for (const cleanup of this.cleanups) {
      cleanup();
    }
  }
  drawGraphEdges(data, positions, graphNodes, content) {
    for (const edge of data.edges) {
      const source = positions.get(edge.source);
      const target = positions.get(edge.target);
      if (!source || !target) {
        continue;
      }
      const sameLevel =
        edge.source !== edge.target && graphNodes.get(edge.source)?.distance === graphNodes.get(edge.target)?.distance;
      let path;
      if (edge.source === edge.target) {
        path =
          'M ' +
          (source.x + 160) +
          ' ' +
          source.y +
          ' C ' +
          (source.x + 240) +
          ' ' +
          (source.y - 40) +
          ' ' +
          (source.x + 270) +
          ' ' +
          (source.y + 30) +
          ' ' +
          (source.x + 230) +
          ' ' +
          (source.y + 35);
      } else {
        const forward = target.x > source.x;
        const same = target.x === source.x;
        const x1 = source.x + (forward || same ? 230 : 0);
        const x2 = target.x + (forward ? 0 : 230);
        const y1 = source.y + 34;
        const y2 = target.y + 34;
        const curve = same ? 80 : Math.max(45, Math.abs(x2 - x1) / 2);
        path =
          'M ' +
          x1 +
          ' ' +
          y1 +
          ' C ' +
          (x1 + (forward || same ? curve : -curve)) +
          ' ' +
          y1 +
          ' ' +
          (x2 + (forward ? -curve : curve)) +
          ' ' +
          y2 +
          ' ' +
          x2 +
          ' ' +
          y2;
      }
      const edgeTitle = this.preview ? '血缘方向：来源 → 目标' : '点击查看关系明细';
      const group = this.svg('g', {
        class: 'edge-group' + (sameLevel ? ' same-level-edge' : ''),
        ...(this.preview ? {} : { tabindex: 0, role: 'button' }),
        'data-source': edge.source,
        'data-target': edge.target,
        'aria-label': (sameLevel ? '同层补充关系，' : '') + edgeTitle,
      });
      group.append(
        this.svg('title', {}, edgeTitle),
        this.svg('path', {
          d: path,
          class: 'graph-edge',
          'marker-end': 'url(#' + this.ui.markerId + ')',
        }),
        this.svg('path', {
          d: path,
          class: 'edge-hit',
        }),
      );
      content.append(group);
      if (this.preview) {
        continue;
      }
      group.addEventListener(
        'click',
        this.run(() => this.edgeDetails(edge)),
      );
      group.addEventListener(
        'keydown',
        this.run((event) => {
          if (event.key === 'Enter') {
            return this.edgeDetails(edge);
          }
        }),
      );
    }
  }
  drawGraphNodes(data, positions, content) {
    const tableNames = new Set();
    const duplicateNames = new Set();
    for (const node of data.nodes) {
      if (node.type === 'table') {
        const name = this.displayNodeName(node);
        if (tableNames.has(name)) {
          duplicateNames.add(name);
        }
        tableNames.add(name);
      }
    }
    for (const node of data.nodes) {
      const p = positions.get(node.id);
      const duplicate = node.type === 'table' && duplicateNames.has(this.displayNodeName(node));
      const kind = node.type === 'constant' ? 'constant' : node.defined ? 'defined' : 'external';
      const group = this.svg('g', {
        class:
          'graph-node ' +
          kind +
          (node.mapping_pending ? ' mapping-pending-node' : '') +
          (this.state.selected?.id === node.id ? ' selected' : ''),
        transform: 'translate(' + p.x + ',' + p.y + ')',
        ...(this.preview ? {} : { tabindex: 0, role: 'button' }),
        'aria-label': duplicate ? this.nodeTooltip(node) : this.displayBusinessQualified(node),
        'data-node-id': node.id,
      });
      group.append(
        this.svg(
          'title',
          {},
          this.nodeTooltip(node) +
            (node.source_review_required ? ' · 来源待核查（有下游使用）' : node.unresolved ? ' · 未提供来源信息' : ''),
        ),
        this.svg('rect', {
          width: 230,
          height: 68,
          rx: 7,
        }),
        this.svg('circle', {
          cx: 14,
          cy: 21,
          r: 3,
          class: 'node-dot',
        }),
      );
      group.append(
        this.svg(
          'text',
          {
            x: 25,
            y: 25,
            class: 'node-label',
          },
          this.short(this.displayNodeName(node), 28),
        ),
        this.svg(
          'text',
          {
            x: 14,
            y: 49,
            class: 'node-meta',
          },
          this.short(this.nodeMeta(node, duplicate), 26),
        ),
      );
      group.append(
        this.svg(
          'text',
          {
            x: 217,
            y: 49,
            class: 'node-meta',
            'text-anchor': 'end',
          },
          node.mapping_pending
            ? '待匹配'
            : !node.defined
              ? '仅引用'
              : node.type === 'table'
                ? node.field_count + ' 字段'
                : node.self_reference_count
                  ? '自身引用'
                  : node.multi_node_cycle
                    ? '循环依赖'
                    : '',
        ),
      );
      content.append(group);
      if (this.preview) {
        continue;
      }
      const select = this.run(() => this.selectNode(node));
      group.addEventListener('click', (event) => {
        if (event.detail <= 1) {
          select();
        }
      });
      group.addEventListener('keydown', (event) => {
        if (event.key === 'Enter' || event.key === ' ') {
          event.preventDefault();
          select();
        }
      });
    }
  }
  nodeMeta(node, duplicate) {
    if (duplicate) {
      return (node.application || '未记录') + ' · ' + (node.schema || node.namespace || '未记录');
    }
    if (node.type === 'column') {
      return this.displayTableName(node);
    }
    return this.displayScopes(node.defined_lines, '仅引用') + ' · ' + this.displayNamespace(node);
  }
  renderNodeHeader(node, box) {
    const chips = this.el('div', null, 'chips');
    chips.append(
      this.el(
        'span',
        {
          table: '数据表',
          column: '字段',
          constant: '常量',
        }[node.type],
        'chip',
      ),
      this.el('span', node.defined ? '已定义' : '仅引用', 'chip ' + (node.defined ? 'teal' : 'amber')),
    );
    if (node.unresolved) {
      chips.append(
        this.el(
          'span',
          node.source_review_required
            ? '来源待核查（有下游使用）'
            : node.type === 'table'
              ? '部分字段未提供来源信息'
              : '未提供来源信息',
          node.source_review_required ? 'chip amber' : 'chip',
        ),
      );
    }
    const showSelfReferences = node.type !== 'table' && node.self_reference_count > 0;
    if (showSelfReferences) {
      chips.append(this.el('span', `字段自身引用 ${node.self_reference_count} 条`, 'chip'));
    }
    if (node.multi_node_cycle) {
      chips.append(this.el('span', node.type === 'table' ? '涉及多表依赖环' : '涉及多字段依赖环', 'chip amber'));
    }
    if (node.mapping_changed) {
      chips.append(this.el('span', '湖表映射', 'chip teal'));
    }
    if (node.mapping_grouped) {
      chips.append(this.el('span', node.mapping_member_count + ' 个原始成员', 'chip teal'));
    }
    if (node.mapping_pending || node.pending_field_count) {
      chips.append(
        this.el('span', node.mapping_pending ? '待匹配' : node.pending_field_count + ' 个字段待匹配', 'chip amber'),
      );
    }
    box.append(
      chips,
      this.el('p', '全部直接上游：' + node.upstream_count + '　全部直接下游：' + node.downstream_count, 'detail-kv'),
    );
    if (node.name_status === 'unmatched') {
      box.append(this.el('p', '当前中英文对照未覆盖此对象，暂显示英文标识。', 'detail-kv'));
    }
    if (node.name_status === 'conflict' || node.name_status === 'ambiguous') {
      box.append(
        this.el('p', '原始成员的中文名称不一致，待核对：' + node.name_candidates.join(' / '), 'mapping-pending-note'),
      );
    }
    if (node.application) {
      box.append(this.el('p', '所属应用：' + node.application, 'detail-kv'));
    }
    if (node.name_missing) {
      box.append(this.el('p', '已匹配元数据记录，中文名称为空。', 'detail-kv'));
    }
    if (node.name_status === 'not_applicable' && node.type !== 'constant') {
      box.append(this.el('p', '历史文档尚未绑定应用，暂无法匹配 DQC 中文名称。', 'detail-kv'));
    }
    if (node.mapping_changed) {
      box.append(
        this.el(
          'p',
          '按 ' +
            node.mapping_sheets.join(' / ') +
            ' 的 A → B 关系归组，汇集原始成员的上下游。来源依据保留原始名称、归属范围和加工路径。',
          'mapping-origin',
        ),
      );
      const members = this.el('details', null, 'mapping-members');
      members.append(this.el('summary', '查看映射成员'));
      for (const member of node.mapping_members || []) {
        const row = this.el('div', null, 'mapping-member');
        row.append(
          this.el('small', member.qualified_name),
          this.el(
            'small',
            '定义范围：' +
              this.displayScopes(member.defined_lines, '未采集') +
              '；引用范围：' +
              this.displayScopes(member.referenced_lines),
          ),
        );
        members.append(row);
      }
      box.append(members);
    }
    if (node.mapping_pending) {
      box.append(
        this.el(
          'p',
          '原始字段：' +
            node.original_qualified_name +
            '；候选业务字段：' +
            node.mapping_candidate +
            '。' +
            node.mapping_message +
            '；保留原来的连接，暂不合并此字段。',
          'mapping-pending-note',
        ),
      );
    } else if (node.pending_field_count) {
      box.append(
        this.el(
          'p',
          '本表有 ' +
            node.pending_field_count +
            ' 个字段待匹配。表级上下游已汇集；这些字段尚不能借助映射连接 B 的字段路径。',
          'mapping-pending-note',
        ),
      );
    }
    const actions = this.el('div', null, 'detail-actions');
    if (node.type === 'table' && node.id !== this.state.graph.root) {
      actions.append(this.button('查看该表血缘', () => this.focusNode(node.id)));
    }
    if (node.parent_id) {
      actions.append(this.button('查看所属表', () => this.focusNode(node.parent_id)));
    }
    if (showSelfReferences) {
      actions.append(this.button('查看自身引用', () => this.edgeDetails({ source: node.id, target: node.id })));
    }
    if (actions.childElementCount) {
      box.append(actions);
    }
  }
  createEvidenceCard(evidence) {
    const card = this.el('article', null, 'evidence-card');
    const effectiveTag = (evidence.effective_business_tags || [evidence.effective_business_tag || '']).join('、');
    if (evidence.business_line) {
      card.append(this.el('small', '来源文件所属范围：' + this.displayScope(evidence.business_line)));
    }
    const inheritedCaption = evidence.business_tag_inherited
      ? '（' +
        (evidence.business_label_method === 'branch_group' ? '分支组传播自 ' : '继承自 ') +
        evidence.business_tag_source_path +
        '）'
      : '';
    const resolution = evidence.business_label_resolution;
    const indirectCandidate =
      resolution?.method === 'reference' && ['candidate', 'partial'].includes(resolution.status);
    const tagCaption = effectiveTag
      ? (indirectCandidate ? ' · 候选（间接追溯）：' : ' · ') + effectiveTag + inheritedCaption
      : '';
    const sourceLabel =
      (evidence.source_chinese_name ? evidence.source_chinese_name + ' · ' : '') +
      (evidence.source_display_name || displayScopedReference(evidence.source));
    const targetLabel =
      (evidence.target_chinese_name ? evidence.target_chinese_name + ' · ' : '') +
      (evidence.target_display_name || displayScopedReference(evidence.target));
    card.append(
      this.el('b', evidence.path + tagCaption),
      this.el('small', sourceLabel + ' → ' + targetLabel),
      this.el('small', '文档：' + this.displayDocument(evidence.document, evidence.script_name)),
      this.el('small', '脚本：' + evidence.script_name),
    );
    if (evidence.value_lineage_correction) {
      card.append(this.el('small', evidence.value_lineage_correction.message, 'mapping-pending'));
    }
    if (indirectCandidate) {
      card.append(
        this.el(
          'small',
          '当前 JSON 仅记录 ' +
            (resolution.raw_key || '业务标签字段') +
            ' = ' +
            resolution.raw_value +
            '；上述中文名称来自上游标签字段定义，尚未执行行级条件。',
          'mapping-pending',
        ),
      );
    }
    if (evidence.mapping_basis?.rows?.length) {
      card.append(
        this.el(
          'small',
          '原始关系：' +
            displayScopedReference(evidence.original_source) +
            ' → ' +
            displayScopedReference(evidence.original_target),
        ),
        this.jsonDisclosure('表映射依据（不属于 SQL 加工步骤）', this.readableLineageDetails(evidence.mapping_basis)),
      );
    }
    if (evidence.source_mapping_pending || evidence.target_mapping_pending) {
      card.append(this.el('small', '涉及待匹配字段，当前保留原连接。', 'mapping-pending'));
    }
    if (evidence.sql_analysis?.requires_review) {
      card.append(
        this.el(
          'small',
          'SQL 来源待核查：' +
            (this.sqlFallbackReasons[evidence.sql_analysis.reason] || '当前无法完成值来源判定') +
            '。当前保留 JSON 中的显式血缘关系。',
          'mapping-pending',
        ),
      );
    }
    if (evidence.logic.expression) {
      card.append(this.jsonDisclosure('转换表达式', evidence.logic.expression));
    }
    if (resolution) {
      const labelDetails = this.el('details');
      labelDetails.append(
        this.el(
          'summary',
          '标签解析依据 · ' +
            this.labelStatus(resolution.status) +
            (resolution.method === 'reference' ? ' · 上游字段追溯' : ''),
        ),
      );
      this.appendLabelEvidence(labelDetails, resolution);
      card.append(labelDetails);
    }
    card.append(this.jsonDisclosure('SQL / 条件 / 完整逻辑', evidence.logic));
    if (Object.keys(evidence.metadata).length) {
      card.append(this.jsonDisclosure('转换来源定位', evidence.metadata));
    }
    return card;
  }
  bindMethods() {
    for (const name of Object.getOwnPropertyNames(LineageTableController.prototype)) {
      if (name !== 'constructor') {
        this[name] = this[name].bind(this);
      }
    }
  }
  registerGraphListeners() {
    this.listen(
      this.findElement('graph'),
      'wheel',
      (event) => {
        event.preventDefault();
        const box = this.findElement('graph').getBoundingClientRect();
        this.zoom(
          event.deltaY > 0 ? 1.12 : 0.89,
          (event.clientX - box.left) / box.width,
          (event.clientY - box.top) / box.height,
        );
      },
      {
        passive: false,
      },
    );
    this.listen(this.findElement('graph'), 'pointerdown', (event) => {
      if (!this.preview && event.target.closest('.graph-node,.edge-group')) {
        return;
      }
      this.dragging = {
        x: event.clientX,
        y: event.clientY,
        view: {
          ...this.view,
        },
      };
      this.findElement('graph').setPointerCapture(event.pointerId);
    });
    this.listen(this.findElement('graph'), 'pointermove', (event) => {
      if (!this.dragging) {
        return;
      }
      const box = this.findElement('graph').getBoundingClientRect();
      this.view.x = this.dragging.view.x - ((event.clientX - this.dragging.x) * this.view.w) / box.width;
      this.view.y = this.dragging.view.y - ((event.clientY - this.dragging.y) * this.view.h) / box.height;
      this.applyView();
    });
    this.listen(this.findElement('graph'), 'pointerup', () => {
      this.dragging = null;
    });
    this.listen(this.findElement('graph'), 'pointercancel', () => {
      this.dragging = null;
    });
  }
  publicApi() {
    return {
      actions: this.actions,
      start: this.start,
      dispose: this.dispose,
      refresh: this.run(this.initializeAssetViewer),
    };
  }
}
export function createLineageViewer(root, context, options) {
  return new LineageTableController(root, context, options).publicApi();
}
