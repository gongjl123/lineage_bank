"use strict";

const business = { tag: "", root: "", summary: null, fieldId: "", availableCount: null, offset: 0, revision: 0, choiceRevision: 0 };

function resetBusinessSelection() {
  ++business.choiceRevision; ++business.revision;
  business.tag = ""; business.root = ""; business.summary = null;
  business.fieldId = ""; business.availableCount = null;
  $("business-dialog").close();
}

function renderBusinessBar() {
  const root = state.graph?.nodes.find(n => n.id === state.graph.root);
  const fieldId = root?.type === "column" ? root.id : "";
  if (fieldId !== business.fieldId) business.availableCount = null;
  business.fieldId = fieldId;
  const table = (root?.table_chinese_name ? root.table_chinese_name + " · " : "") + displayTableName(root);
  $("business-table").textContent = table || "请在左侧选表";
  $("business-table").title = table || "";
  $("business-field").textContent = fieldId ? displayNodeName(root) : "请在右侧选择字段";
  $("business-field").title = fieldId ? nodeTooltip(root) : "";
  $("business-open").disabled = !fieldId || business.availableCount === 0;
  $("business-open").textContent = business.tag || (business.availableCount === 0 ? "此字段未记录业务" : "选择字段业务");
  $("business-clear").hidden = !business.tag;
  $("business-query").disabled = !business.tag || !fieldId;
  $("business-query").textContent = business.tag ? "查询业务上游" : "查询上下游";
  document.querySelector('[data-trace="both"]').hidden = Boolean(business.tag);
  $("catalog-title").textContent = "选择数据表";
  $("business-summary").textContent = business.summary
    ? "当前字段：" + business.summary.branch_count + " 条加工路径 · " + business.summary.evidence_count + " 条来源依据"
    : fieldId ? "请选择字段业务，再查询对应上游。" : "操作顺序：选表 → 找字段 → 选业务 → 查询上下游";
  document.querySelector('[data-trace="upstream"]').textContent = business.tag ? "业务上游" : "查看上游";
  document.querySelector('[data-trace="downstream"]').textContent = business.tag ? "字段下游引用" : "查看下游";
}

async function loadBusinessTags(reset = false) {
  if (reset) business.offset = 0;
  const revision = ++business.revision, fieldId = $("business-dialog").dataset.fieldId;
  if (!fieldId) return;
  const data = await api("business-tags", { id: fieldId, q: $("business-search").value.trim(), offset: business.offset, limit: 12 });
  if (revision !== business.revision || fieldId !== $("business-dialog").dataset.fieldId) return;
  $("business-count").textContent = "该字段匹配 " + data.total + " 个业务";
  const list = $("business-list"); list.replaceChildren();
  for (const item of data.items) {
    const row = button("", () => chooseBusinessTag(item, fieldId), "business-item" + (business.root === fieldId && business.tag === item.name ? " selected" : ""));
    row.dataset.tag = item.name;
    row.append(el("strong", item.name), el("small", item.branch_count + " 条加工路径 · " + item.evidence_count + " 条来源依据" + (item.candidate_branch_count ? " · 含条件候选" : "")));
    list.append(row);
  }
  if (!data.total) list.append(el("p", "该字段没有匹配的业务。空白业务不列出，仍可直接查看字段上下游。", "muted"));
  $("business-page").textContent = (business.offset / 12 + 1) + " / " + Math.max(1, Math.ceil(data.total / 12));
  $("business-prev").disabled = business.offset === 0;
  $("business-next").disabled = business.offset + 12 >= data.total;
}

async function openFieldBusiness(fieldId = business.fieldId) {
  if (!fieldId) return notify("请先选择数据表，再在字段目录中选择字段。");
  $("business-dialog").dataset.fieldId = fieldId;
  const field = state.selected?.id === fieldId ? state.selected : state.graph?.nodes.find(node => node.id === fieldId);
  $("business-dialog-field").textContent = field ? displayBusinessQualified(field) : fieldId.replace("column:", "");
  $("business-search").value = "";
  $("business-list").replaceChildren(el("p", "正在读取当前字段业务…", "muted"));
  $("business-dialog").showModal();
  await loadBusinessTags(true);
}

async function chooseBusinessTag(item, fieldId = business.fieldId) {
  if (!fieldId) return;
  const previous = { tag: business.tag, root: business.root, summary: business.summary };
  const choice = ++business.choiceRevision;
  business.tag = item.name; business.root = fieldId; business.summary = item;
  $("business-dialog").close();
  try {
    await loadGraph(fieldId, "upstream");
  } catch (error) {
    if (choice === business.choiceRevision) { Object.assign(business, previous); renderBusinessBar(); }
    throw error;
  }
}

async function clearBusinessTag() {
  const root = business.root || state.graph?.root;
  resetBusinessSelection(); renderBusinessBar();
  if (root) await loadGraph(root);
}

function businessGraphNote() {
  const data = state.graph, active = Boolean(data?.business_tag);
  $("business-graph-note").hidden = !active;
  $("graph").classList.toggle("business-view", active);
  if (!active) return;
  const prefix = "当前业务：" + data.business_tag + "。";
  const proven = data.business_filter?.status === "applied";
  const upstreamScope = proven
    ? "已按标签及透传依据筛选上游业务分支；更远上游按字段来源展示。"
    : "已按标签筛选对应分支，并追溯其上游字段来源；业务归属尚需核查的来源保留展示。";
  const scope = data.direction === "downstream"
    ? "当前单独展示字段下游引用；这些节点不属于所选业务标签。"
    : upstreamScope + (data.direction === "both" ? "下游展示字段引用关系。" : "");
  $("business-graph-note").textContent = prefix + scope + "点击连线可查看依据。";
  if (data.business_constants_auto_shown) $("business-graph-note").textContent += "当前业务的直接来源是常量，已自动显示常量节点。";
  if (!data.business_summary?.evidence_count) $("business-graph-note").textContent += "此业务只有加工说明，未记录来源连线。";
}

async function refreshBusinessAvailability(node, revision) {
  if (node.type !== "column" || state.graph?.root !== node.id) return;
  const data = await api("business-tags", {id:node.id, limit:1});
  if (revision !== detailRevision || state.graph?.root !== node.id) return;
  business.availableCount = data.total;
  renderBusinessBar();
}

function labelStatus(status) {
  return ({resolved: "明确业务", candidate: "条件候选", partial: "部分解析，待核实", unresolved: "待解析", technical: "技术来源标签", empty: "空值标签"})[status] || status;
}

function appendLabelEvidence(container, row) {
  const method = ({direct:"直接记录", ancestor:"父路径继承", branch_group:"加工分支组传播", reference:"上游标签字段追溯", rule:"标签规则解析"})[row.method] || row.method;
  container.append(el("small", "标签方式：" + method + (row.source_path ? "，来自 " + row.source_path : "")));
  if (row.basis) container.append(el("small", row.basis));
  if (row.driver_table) container.append(el("small", "本段主表：" + row.driver_table));
  if (row.filter_condition) container.append(jsonDisclosure("本段取数条件", row.filter_condition));
  for (const value of row.labels || []) {
    container.append(el("b", value.name));
    if (value.conditions?.length) container.append(jsonDisclosure("适用条件（未执行业务数据）", value.conditions));
    if (value.evidence?.length) container.append(jsonDisclosure("标签上游出处", value.evidence));
  }
  for (const issue of row.issues || []) container.append(el("small", issue, "mapping-pending"));
}

function setupBusiness() {
  $("business-open").onclick = run(() => openFieldBusiness());
  $("business-clear").onclick = run(clearBusinessTag);
  $("business-query").onclick = run(() => loadGraph(business.root, "upstream"));
  $("business-search").oninput = debounce(() => loadBusinessTags(true));
  $("business-prev").onclick = run(() => { business.offset -= 12; return loadBusinessTags(); });
  $("business-next").onclick = run(() => { business.offset += 12; return loadBusinessTags(); });
  renderBusinessBar();
}
