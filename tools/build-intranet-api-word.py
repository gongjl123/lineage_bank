"""Create the frontend handoff DOCX with embedded callout screenshots and typed API tables."""
from pathlib import Path
import json
import re
from PIL import Image
from docx import Document
from docx.shared import Cm, Pt, RGBColor
from docx.enum.text import WD_ALIGN_PARAGRAPH
from docx.enum.table import WD_TABLE_ALIGNMENT, WD_CELL_VERTICAL_ALIGNMENT
from docx.oxml import OxmlElement
from docx.oxml.ns import qn

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'docs/内网集成页面与接口文档.md'
OUTPUT = ROOT / 'docs/内网集成页面与接口文档.docx'
IMAGE_ROOT = ROOT / 'docs/images/intranet-api-guide'
doc = Document()
section = doc.sections[0]
section.page_width, section.page_height = Cm(21), Cm(29.7)
section.top_margin, section.bottom_margin = Cm(1.65), Cm(1.65)
section.left_margin, section.right_margin = Cm(1.7), Cm(1.7)
section.header_distance, section.footer_distance = Cm(.6), Cm(.7)
WIDTH = 17.6

def font(run, size=10, bold=False, color='000000'):
    run.font.name = 'Calibri'
    run.font.size = Pt(size)
    run.font.bold = bold
    run.font.color.rgb = RGBColor.from_string(color)
    fonts = run._element.get_or_add_rPr().get_or_add_rFonts()
    fonts.set(qn('w:eastAsia'), 'Microsoft YaHei')
    return run

for name, size in [('Normal', 10), ('Title', 23), ('Subtitle', 11), ('Heading 1', 15), ('Heading 2', 12), ('Heading 3', 10.5), ('Caption', 9)]:
    style = doc.styles[name]
    style.font.name = 'Calibri'
    style.font.size = Pt(size)
    style.font.color.rgb = RGBColor(0, 0, 0)
    style.font.italic = False
    style.element.get_or_add_rPr().get_or_add_rFonts().set(qn('w:eastAsia'), 'Microsoft YaHei')
    style.paragraph_format.space_after = Pt(6)
    style.paragraph_format.line_spacing = 1.12
    if name.startswith('Heading'):
        style.paragraph_format.space_before = Pt(12)
        style.paragraph_format.keep_with_next = True
doc.styles['Normal'].paragraph_format.space_after = Pt(5)

def p(text='', style=None, bold=False):
    paragraph = doc.add_paragraph(style=style)
    for index, part in enumerate(re.split(r'(\*\*.*?\*\*|`[^`]*`)', str(text))):
        if not part: continue
        strong = part.startswith('**')
        code = part.startswith('`')
        value = part[2:-2] if strong else part[1:-1] if code else part
        font(paragraph.add_run(value), 9 if code else 10, bold or strong)
    return paragraph

def h(text, level=1, new_page=False):
    para = doc.add_heading(text, level)
    if new_page: para.paragraph_format.page_break_before = True
    return para

def table(headers, rows, widths=None, small=False):
    t = doc.add_table(rows=1, cols=len(headers))
    t.alignment = WD_TABLE_ALIGNMENT.CENTER
    t.autofit = False
    widths = widths or [WIDTH / len(headers)] * len(headers)
    for column, width in zip(t.columns, widths): column.width = Cm(width)
    pr = t._tbl.tblPr
    borders = OxmlElement('w:tblBorders')
    for edge in ('top', 'left', 'bottom', 'right', 'insideH', 'insideV'):
        element = OxmlElement('w:' + edge)
        for key, value in [('val', 'single'), ('sz', '5'), ('color', 'D9D9D9')]: element.set(qn('w:' + key), value)
        borders.append(element)
    pr.append(borders)
    margins = OxmlElement('w:tblCellMar')
    for edge, value in [('top', '70'), ('bottom', '70'), ('left', '100'), ('right', '100')]:
        e = OxmlElement('w:' + edge); e.set(qn('w:w'), value); e.set(qn('w:type'), 'dxa'); margins.append(e)
    pr.append(margins)
    header_repeat = OxmlElement('w:tblHeader'); t.rows[0]._tr.get_or_add_trPr().append(header_repeat)
    for i, values in enumerate([headers] + list(rows)):
        cells = t.rows[0].cells if i == 0 else t.add_row().cells
        cant_split = OxmlElement('w:cantSplit'); cells[0]._tc.getparent().get_or_add_trPr().append(cant_split)
        for j, (cell, value) in enumerate(zip(cells, values)):
            cell.width = Cm(widths[j]); cell.vertical_alignment = WD_CELL_VERTICAL_ALIGNMENT.CENTER
            shading = OxmlElement('w:shd'); shading.set(qn('w:fill'), '24435F' if i == 0 else ('F3F6F9' if i % 2 == 0 else 'FFFFFF'))
            cell._tc.get_or_add_tcPr().append(shading)
            para = cell.paragraphs[0]
            para.paragraph_format.space_after = Pt(1)
            para.paragraph_format.space_before = Pt(1)
            para.paragraph_format.line_spacing = 1.05
            if i == 0: para.paragraph_format.keep_with_next = True
            if j and len(str(value)) <= 8: para.alignment = WD_ALIGN_PARAGRAPH.CENTER
            value = re.sub(r'\*\*|`', '', str(value))
            font(para.add_run(value), 8.5 if small else 9, i == 0, 'FFFFFF' if i == 0 else '000000')
    p().paragraph_format.space_after = Pt(1)
    return t

def fields(title, rows, response=False):
    p(title, bold=True).paragraph_format.keep_with_next = True
    if response:
        return table(['出参路径', '类型', '说明'], rows, [5.4, 2.3, 9.9])
    return table(['入参及位置', '类型', '必填和默认', '说明'], rows, [4.2, 2.0, 3.1, 8.3])

def endpoint(number, name, method, path, when, inputs, outputs, notes='', example=None, page=False):
    h(f'{number} {name}', 2, page)
    table(['请求方法', '请求接口', '页面位置及触发时机'], [[method, '/lineage-service' + path, when]], [2.0, 7.1, 8.5], True)
    if isinstance(inputs, str): p('入参：' + inputs)
    else: fields('请求参数', inputs)
    if isinstance(outputs, str): p('出参：' + outputs)
    else: fields('返回数据  以下路径相对外层 result', outputs, True)
    if notes: p('处理规则：' + notes)
    if example:
        p('请求示例', bold=True).paragraph_format.keep_with_next = True
        code = p(json.dumps(example, ensure_ascii=False, indent=2) if isinstance(example, dict) else example)
        code.paragraph_format.line_spacing = 1
        code.paragraph_format.keep_together = True
        for run in code.runs: font(run, 8)

def image(name, maximum_height=12.5, crop=None):
    source = IMAGE_ROOT / name
    with Image.open(source) as im:
        ratio = im.height / im.width
        if crop: ratio *= (1 - crop[1] - crop[3]) / (1 - crop[0] - crop[2])
    width = min(WIDTH, maximum_height / ratio)
    para = doc.add_paragraph(); para.alignment = WD_ALIGN_PARAGRAPH.CENTER
    run = para.add_run(); picture = run.add_picture(str(source), width=Cm(width), height=Cm(width * ratio))
    if crop:
        rect = OxmlElement('a:srcRect')
        for edge, value in zip(('l', 't', 'r', 'b'), crop): rect.set(edge, str(round(value * 100000)))
        picture._inline.graphic.graphicData.pic.blipFill.insert(1, rect)
    picture._inline.docPr.set('descr', '页面接口调用位置编号示意 ' + name)
    return para

footer = section.footer.paragraphs[0]
footer.alignment = WD_ALIGN_PARAGRAPH.CENTER
font(footer.add_run('第 '), 8)
field = OxmlElement('w:fldSimple'); field.set(qn('w:instr'), 'PAGE'); footer._p.append(field)
font(footer.add_run(' 页'), 8)
doc.core_properties.title = '内网血缘页面集成接口文档'
doc.core_properties.subject = '前端接入接口参数与页面调用位置'
doc.core_properties.author = ''
doc.core_properties.keywords = '内网 血缘 接口 JSON 导入'

title = doc.add_paragraph('内网血缘页面集成接口文档', 'Title')
for run in title.runs: font(run, 23)
p('前端联调版  2026年11月10日', 'Subtitle')
p('本文用于资产血缘摘要、表与字段血缘、业务筛选及独立 JSON 导入页的前端接入。先按页面截图找到调用位置，再根据接口表核对请求方法、入参、出参和处理规则。导入管理、删除文档和归属更正暂不纳入本次接入。')
table(['阅读顺序', '内容', '使用方式'], [
    ['第1章', '页面入口和通用协议', '先确认页面参数、接口前缀、鉴权及返回体'],
    ['第2章', '7张页面配图和27处编号', '将按钮或展示区域与接口调用一一对应'],
    ['第3章', '资产摘要与血缘查询接口', '按接口表实现资产定位、图与明细展示'],
    ['第4章', '独立 JSON 导入接口', '按建批、上传、预校验、选择、提交及轮询的顺序接入'],
    ['第5章', '公共返回结构和联调检查', '核对节点、分页、会话、任务及异常处理'],
], [2.5, 5.4, 9.7])
p('截图取自当前 Vue 页面，所示表名和数量为示例；红框编号用于定位。字段以当前 Controller、Param 和 DTO 为准，新请求及固定返回属性采用 camelCase。')

h('1 页面入口与通用协议')
table(['页面', '入口', '接入范围'], [
    ['资产血缘摘要', '/lineage/asset-preview.html?table_name=英文表名', '摘要计数、同名候选、完整血缘跳转'],
    ['资产完整血缘', '/lineage/index.html?embed=1&table_name=英文表名', '表和字段上下游、对象详情及连线依据'],
    ['JSON 导入独立菜单', '/lineage/json-import.html', '应用、文件选择、上传、校验、冲突处理、任务恢复'],
    ['完整查看器', '/lineage/index.html', '已有业务选择入口；原管理入口兼容保留'],
], [3.1, 8.3, 6.2])
p('当前 embed=1 隐藏页头、目录、统计、管理入口和业务选择栏。若宿主在资产页增加业务筛选，需接入对应组件或接口；不能将完整查看器已有的业务弹窗视为嵌入页已展示。')
fields('HTML 链接参数与接口参数对应关系', [
    ['table_name', 'string', '资产接入必填', '接口 tableEnName，传当前资产英文表名'],
    ['belong_app', 'string', '可选', '接口 belongApp，原应用编码，例如 FSIS'],
    ['schema', 'string', '可选', '查询接口 dbSchema；指业务对象 schema，不是后端存储 schema'],
    ['node_id', 'string', '可选', '接口 nodeId，取同名候选返回的 id'],
    ['embed', 'string', '完整血缘填1', '开启资产嵌入布局'],
    ['return_url', 'string', '可选', '同源 HTTP(S) 返回地址，使用 URLSearchParams 编码'],
])
h('1.1 接口前缀与认证', 2)
p('本文接口使用 /lineage-service。宿主存在 context-path 时应加实际前缀，例如 /val/lineage-service。三个 HTML 入口可通过 meta name="lineage-api-base" 设置完整 API 前缀，也可在构建时设置 VITE_LINEAGE_API_BASE。未配置时默认请求页面目录下的 api/。')
p('沿用宿主登录和 Admin-Token；现有请求封装从 Cookie 读取 Token。iframe 接入需确认认证 Cookie 可读或复用宿主请求封装。普通 JSON 请求使用 Content-Type: application/json；逐文件上传使用 application/octet-stream。')
h('1.2 统一响应和分页', 2)
table(['字段', '类型', '说明'], [
    ['code', 'string 或 number', '0 表示成功，HTTP 200 仍须检查业务码'],
    ['msg', 'string', '成功说明或错误提示'],
    ['result', 'object / array', '实际业务数据；各接口表的出参路径均相对此字段'],
    ['begNum', 'integer', 'POST JSON 分页入参，从1开始的页码'],
    ['fetchNum', 'integer', '每页条数，具体默认值与上限见接口'],
], [3.5, 3.2, 10.9])
p('原始 JSON 内容、SQL、logic、metadata、issues[].data 等开放业务数据保留原字段，不进行全局大小写转换。写入响应丢失后先查原会话或原任务，不能自动新建批次或重复正式提交。')

# Preserve the seven visual guides and their actual numbered trigger mapping tables.
source = SOURCE.read_text(encoding='utf-8')
visual = source.split('## 0.', 1)[1].split('## 1.', 1)[0]
blocks = re.split(r'### 图 ', visual)[1:]
h('2 页面调用位置图解', new_page=True)
p('每张图下的编号表说明触发位置、调用接口及返回处理。接口省略 /lineage-service；本地操作明确标记为不请求接口。')
for index, block in enumerate(blocks):
    letter = block[0]
    title = block.splitlines()[0].split('：', 1)[-1]
    h('图 ' + letter + ' ' + title, 2, new_page=letter in ('C', 'E', 'F', 'G'))
    img_match = re.search(r'!\[[^\]]*\]\(([^)]+)\)', block)
    if img_match:
        crop = {'E': (0, .11, 0, .41), 'F': (0, .35, 0, .05), 'G': (0, .51, 0, .075)}.get(letter)
        image(Path(img_match.group(1)).name, 12.2 if letter != 'F' else 14, crop)
    rows = []
    for line in block.splitlines():
        if line.startswith('| ') and not line.startswith('| 图中位置'):
            values = [v.strip() for v in line.strip().strip('|').split('|')]
            if len(values) == 3: rows.append(values)
    table(['编号和位置', '触发时机', '接口调用及处理'], rows, [3.3, 3.2, 11.1], True)
    if letter == 'C': p('当前截图为资产嵌入模式，业务选择入口隐藏。图 D 的业务弹窗来自完整查看器。')
    if letter == 'E': p('取消上传在上传阶段显示，调用 DELETE /import-sessions/{id}；重新打开页面先 GET 会话，必要时按 jobId 继续查询任务。')
    if letter == 'G': p('截图中的更新数量和空文件数量为示例。只有正式任务 status=succeeded 才代表正式导入完成；dryRun=true 的成功仍是预校验。')

ASSET = [
    ['tableEnName  Body', 'string', '必填', '英文表名，支持当前映射视图中的原表名或映射名'],
    ['belongApp  Body', 'string', '可选 默认空', '所属应用编码，空值不限制'],
    ['dbSchema  Body', 'string', '可选 默认空', '业务 schema，空值不限制'],
    ['nodeId  Body', 'string', '可选 默认空', '选定同名候选后原样传回其 id'],
    ['view  Body', 'string', '可选 mapped', 'mapped 或 raw，现有查看器固定业务映射视图'],
    ['begNum  Body', 'integer', '可选 1', '页码，从1开始'],
    ['fetchNum  Body', 'integer', '可选 50', '每页数量，上限200'],
]
PAGING = '分页字段均位于 JSON Body：begNum 默认1；fetchNum 的默认值和上限见各接口。'
h('3 资产与血缘查询接口', new_page=True)
p('先按资产身份定位节点，再查询图和详情。按表名直接取图的接口用于宿主自行绘图，可替代 resolve 与通用图组合；无需同时调用两套入口。')
endpoint('3.1', '资产血缘摘要', 'POST', '/asset-lineage/summary', '图 A1 打开或切换资产', ASSET, [
    ['resolution', 'object', '资产解析对象，结构见第5章'], ['data.table', 'Node', '唯一定位后的目标表'],
    ['data.hasLineage', 'boolean', '是否存在血缘关系'], ['data.upstreamCount / downstreamCount', 'integer', '直接上游和直接下游表数量'],
    ['data.directRelationCount', 'integer', '直接关系数量'], ['data.fieldCount / relatedFieldCount', 'integer', '字段数量和关联字段数量'],
    ['data.relations', 'PlainPage', '关系分页，每项为 object 和 direction'],
], '先判断 resolution.status；ambiguous 展示候选，not_found 提示核对条件，只有 unique 才展示 data。',
    {'tableEnName': 'T_EAST_YBT_JGGXB', 'belongApp': 'FSIS', 'dbSchema': 'YBT', 'begNum': 1, 'fetchNum': 20})
endpoint('3.2', '同名候选解析', 'POST', '/asset-lineage/resolve', '图 B 候选页及完整血缘初始化', '使用第3.1节的全部入参表，位置为 Body。', [
    ['status', 'string', 'unique / ambiguous / not_found'], ['selected', 'Node / null', '唯一匹配表，候选未确定时不能随意选择首项'],
    ['page', 'PlainPage<Node>', '同名候选分页'], ['tableEnName / belongApp / dbSchema', 'string', '回显定位条件'], ['lineageView', 'string', '当前查询视图'],
], '本接口 result 直接是解析对象；摘要接口则将其放在 result.resolution。')
endpoint('3.3', '范围名称', 'GET', '/lines', '嵌入页范围显示及无DQC的导入选项', [['view  Query', 'string', '可选 mapped', '当前视图']], [
    ['items[].id / name', 'string', '范围编码及名称'], ['items[].tables / columns / documents', 'integer', '该范围统计，按实际响应展示'], ['lineageView', 'string', '查询视图'],
])
endpoint('3.4', '节点或字段目录分页', 'POST', '/nodes', '图 C3 搜索、表下字段目录、完整页检索', [
    ['q  Body', 'string', '可选 空', '英文、中文关键词'], ['kind  Body', 'string', '可选 table', 'table / column / constant，字段目录传 column'],
    ['parentId  Body', 'string', '可选 空', '查询表下字段时传表节点 id'], ['namespace / line  Body', 'string', '可选 空', '命名空间和定义范围筛选'],
    ['status  Body', 'string', '可选 all', 'all / defined / external'], ['businessTag  Body', 'string', '可选 空', '业务标签筛选'],
    ['view  Body', 'string', '可选 mapped', '查询视图'], ['begNum / fetchNum  Body', 'integer', '可选 1 / 50', '每页上限200；现有字段目录发送15'],
], 'result 自身为 PlainPage<Node>。Node 常用字段和分页结构见第5章。', example={'kind':'column','parentId':'服务端返回的表节点id','q':'ORG','begNum':1,'fetchNum':15})
endpoint('3.5', '单节点详情', 'GET', '/node', '切换查询起点或选中字段', [['id  Query', 'string', '必填', '服务端返回的表或字段 id'], ['view  Query', 'string', '可选 mapped', '查询视图']], 'result 为 Node，字段见第5章。')
GRAPH_INPUT = [
    ['id  Query', 'string', '必填', '表或字段 id'], ['direction  Query', 'string', '可选 both', 'upstream / downstream / both'],
    ['depth  Query', 'integer', '可选 1', '向外追踪层级'], ['maxNodes  Query', 'integer', '可选 120', '节点上限，当前页面默认传300'],
    ['maxEdges  Query', 'integer', '可选 1000', '连线上限，页面档位见说明'], ['includeConstants  Query', 'boolean', '可选 false', '是否展示常量'],
    ['businessTag  Query', 'string', '可选 空', '可选业务标签'], ['view  Query', 'string', '可选 mapped', '查询视图'],
]
endpoint('3.6', '上下游血缘图', 'GET', '/graph', '图 C1 方向层级上限及 C2 双击扩展', GRAPH_INPUT, 'result 为 Graph，包含 root、nodes、edges、truncated、reasons 等，见第5章。',
    '页面节点档位300/500/800/1000，对应边上限1000/2500/4000/5000。双击扩展传该节点及depth=1；truncated=true必须提示截断，未展示不等于不存在。')
endpoint('3.7', '直接来源和连线依据', 'POST', '/evidence', '图 C2 连线或 C7 来源搜索翻页', [
    ['id  Body', 'string', '节点模式必填', '查看当前节点直接关系'], ['source / target  Body', 'string', '连线模式必填', '查看选中连线的来源和目标 id'],
    ['q  Body', 'string', '可选 空', '来源、目标、业务、脚本或 SQL 关键词'], ['businessTag / businessRoot  Body', 'string', '可选 空', '当前业务标签及业务根节点上下文'],
    ['scopeMode / view  Body', 'string', '可选 proven / mapped', '业务范围模式和查询视图'], ['begNum / fetchNum  Body', 'integer', '可选 1 / 30', '每页上限100；页面明细发送8'],
], [['page', 'PlainPage<Evidence>', '单条含 source、target、path、document、scriptName、logic、metadata 等'],
    ['directUpstream / directDownstream / internal', 'integer', '直接上下游和内部关系计数'], ['unfilteredTotal', 'integer', '搜索筛选前总数'], ['lineageView / query / scope', 'string', '查询视图、关键词和范围'],
], '字段中 logic、metadata 等原始业务对象保持原键名，不做递归全局改名。')
endpoint('3.8', '字段加工定义', 'POST', '/definitions', '图 C8 对象选择及加工明细搜索翻页', [
    ['id  Body', 'string', '业务使用时必填', '当前表或字段节点 id'], ['q / view  Body', 'string', '可选 空 / mapped', '关键词及查询视图'],
    ['begNum / fetchNum  Body', 'integer', '可选 1 / 20', '每页上限100；页面明细发送5'],
], [['page', 'PlainPage<Definition>', '列表项含 id、target、sources、transformLogic、document、index、scriptName、metadata 等'],
    ['unfilteredTotal', 'integer', '筛选前总数'], ['lineageView / query', 'string', '视图和关键词'],
], '一个字段在多个文件或分支中定义时保留多条；仅被引用但无target定义的字段可能无加工明细。')
endpoint('3.9', '字段业务标签', 'POST', '/business-tags', '图 D1 业务搜索及 D3 分页', [
    ['id  Body', 'string', '字段业务时必填', '先选定字段，再传该字段 id'], ['q / view  Body', 'string', '可选 空 / mapped', '业务关键词及查询视图'],
    ['begNum / fetchNum  Body', 'integer', '可选 1 / 50', '每页上限200；页面选择弹窗发送12'],
], [['root', 'string', '当前根节点'], ['page', 'PlainPage<Tag>', '业务分页'], ['page.list[].name', 'string', '标签原值，选择后原样传给tag'],
    ['page.list[].branchCount / evidenceCount', 'integer', '加工路径数及来源依据数'], ['page.list[].candidateBranchCount', 'integer', '候选分支数，存在时提示需核查'],
])
BUSINESS_INPUT = [row for row in GRAPH_INPUT if not row[0].startswith('businessTag')]
BUSINESS_INPUT.insert(1, ['tag  Query', 'string', '必填', '业务标签原值'])
BUSINESS_INPUT.append(['scopeMode  Query', 'string', '可选 proven', '业务范围模式'])
endpoint('3.10', '业务血缘图', 'GET', '/business-lineage', '图 D2 选业务或查询业务上游', BUSINESS_INPUT, 'Graph 基础结构外，可能返回 businessTag、businessSummary、businessScope、businessCertainty、businessFilter 等业务解释属性。', '现有页面选定业务时按upstream查询；接口未传direction的默认值为both。不能把候选业务范围展示为确定关系。')
endpoint('3.11', '按资产身份直接取图', 'GET', '/asset-lineage/graph', '宿主自绘图时使用', '第3.1节的tableEnName、belongApp、dbSchema、nodeId、view改为Query；不传分页。增加可选fieldName。再加第3.6节的direction、depth、maxNodes、maxEdges、includeConstants；不接收id/businessTag。',
    [['resolution', 'Resolution', '同名资产解析'], ['data', 'Graph / null', '唯一匹配后的图数据']], '与resolve加node/graph组合二选一，避免重复查询。')
endpoint('3.12', '按资产身份查业务标签', 'POST', '/asset-lineage/business-tags', '宿主资产业务筛选区域', '使用第3.1节Body参数；增加fieldName和q，均为string、默认空。按字段查询时传fieldName，分页默认1/50、上限200。',
    [['resolution', 'Resolution', '资产解析结果'], ['data.root', 'string', '业务标签根节点'], ['data.page', 'PlainPage<Tag>', '业务标签分页，单条字段同第3.9节']])
endpoint('3.13', '按资产身份查业务图', 'GET', '/asset-lineage/business-lineage', '宿主选定资产字段及业务后', 'tableEnName、fieldName、tag必填；belongApp、dbSchema、nodeId可选。其余Query参数同第3.10节，但direction默认upstream，不接收通用id。',
    [['resolution', 'Resolution', '资产解析结果'], ['data', 'BusinessGraph', '业务图，结构同第3.10节']])
endpoint('3.14', '完整查看器统计', 'GET', '/stats', '可选完整查看器页头，embed入口不调用', [['view  Query', 'string', '可选 mapped', '查询视图']],
    [['documents / tables / columns / relations', 'integer', '文档、表、字段、来源依据数'], ['externalTables / externalColumns', 'integer', '仅被引用的表和字段'], ['issues / issueCounts', 'integer / map', '问题总数及分类'], ['namespaces', 'string[]', '命名空间选项']], '来源依据数量不等于画布连线数量；全局统计不随当前画布筛选而改变。')

h('4 独立 JSON 导入接口')
p('推荐调用顺序：读取限制、元数据状态和当前应用列表 → 选择应用与文件 → 创建会话 → 逐文件上传 → 预校验任务 → 同名冲突选择 → 重新预校验 → 正式任务 → 查询最终结果。文件选择和冲突选项变化仅更新本地状态。')
endpoint('4.1', '上传限制', 'GET', '/import-limits', '图 E4 页面初始化', '无。', [[name, 'integer', description] for name, description in [
    ('maxFiles', '整批文件数量上限'), ('maxFileBytes', '单文件字节上限'), ('maxBatchBytes', '整批字节上限'), ('maxStagedBytes', '服务端暂存配额'), ('maxSessions', '上传会话数量上限'), ('expiresSeconds', '会话过期秒数')]], '限制由后端配置返回，不写死在前端。')
endpoint('4.2', '已发布元数据', 'GET', '/catalogs/metadata', '图 E1 初始化及元数据刷新后', '无。', [
    ['enabled', 'boolean', '是否启用DQC元数据'], ['version / fingerprint', 'integer / string', '目录版本与指纹'], ['applications', 'map<string,string[]>', '应用编码到schema列表的映射'],
    ['tableCount / columnCount', 'integer', '元数据表、字段数量'], ['unboundMappingCount / legacyDocumentCount', 'integer', '未绑定映射和历史文档数量'], ['issues', 'object[]', '元数据提示'],
], 'applications反映已发布快照；下拉选项使用当前应用列表接口。建会话带version作为catalogVersion；schema从JSON目标表识别。enabled=false时才用GET /lines兼容条线。')
endpoint('4.11', '当前所属应用列表', 'GET', '/catalogs/applications', '图 E1 打开导入页时直接加载', '无。', [
    ['[]', 'string', 'result为应用编码数组，例如["FSIS"]；直接查询当前DQC表的有效belong_app，去空、去重、排序'],
], '无需先刷新元数据。没有可用应用或未选择应用时，校验及导入在上传前提示并拦截；不创建上传会话。DQC同schema时沿用主连接currentSchema，跨schema时才配置dqc-schema。')
endpoint('4.5', '创建上传会话', 'POST', '/import-sessions', '图 E5或E6首次开始处理文件', [
    ['application  Body', 'string', 'DQC模式必填', '当前所属应用列表接口返回的原应用编码，例如FSIS'], ['catalogVersion  Body', 'integer', 'DQC模式必填', 'metadata.version，不是数据库结构版本'],
    ['schema  Body', 'string', '可选', '范围限制，现有页面不手工指定'], ['documents  Body', 'array', '必填 非空', '文件清单，不是文件内容'],
    ['documents[].filename', 'string', '必填', '文件名或相对路径'], ['documents[].size', 'integer', '必填', '实际字节数，允许0'],
    ['documents[].lastModified', 'integer', '必填', '文件修改时间毫秒，页面对空文件传0'], ['line  Query', 'string', '兼容模式 east', '仅DQC未启用时用east/standard/std/ybt，不传应用编码'],
], 'HTTP 201；result 为 UploadSession，完整字段见第5章。', '目录上传保留分片相对路径，忽略.ipynb_checkpoints。',
    {'application':'FSIS','catalogVersion':5,'documents':[{'filename':'part/org.json','size':1024,'lastModified':1794182400000}]})
endpoint('4.6', '查询或恢复上传会话', 'GET', '/import-sessions/{id}', '刷新页面、响应丢失或继续处理前', [['id  Path', 'string', '必填', '原会话id，不是任务id']], 'result 为 UploadSession，见第5章。',
    '按files[].uploaded判断缺少位置；processing时根据jobId查询原任务。只在浏览器保存会话id，缺失的File需用户重新选择原批次。')
endpoint('4.7', '逐文件上传', 'PUT', '/import-sessions/{id}/files/{index}', '图 E5或E6上传尚未完成的位置', [
    ['id  Path', 'string', '必填', '原上传会话id'], ['index  Path', 'integer', '必填 从0开始', '会话返回的文件位置'],
    ['Content-Type  Header', 'string', '必填', 'application/octet-stream'], ['文件原始字节  Body', 'binary', '必填 可空正文', '直接发送对应File；空文件发送空正文，不是multipart或JSON'],
], [['index', 'integer', '被确认的文件位置'], ['uploaded', 'boolean', '是否接收成功'], ['sha256', 'string', '文件摘要']], '逐份上传，避免读取整批字符串。上传响应丢失先GET会话核对该位置，再决定重传。')
endpoint('4.8', '提交预校验或正式导入', 'POST', '/import-sessions/{id}/submit', '图 E5 E6及F3提交选择后', [
    ['id  Path', 'string', '必填', '原会话id'], ['dryRun  Query', 'boolean', '可选 false', 'true仅预校验；false正式导入，前端应显式指定'],
    ['decisions  Body', 'array', '可选 默认空', '同名处理选择，无冲突时为空数组'], ['decisions[].filename', 'string', '有决策必填', '与本次清单的原文件名一致'],
    ['decisions[].action', 'string', '有决策必填', 'update / add / skip'], ['decisions[].targetId', 'string', 'update必填', '选中的已有文档id'],
    ['decisions[].expectedHash', 'string', 'update必填', '已有候选的hash'], ['decisions[].incomingHash', 'string', '有决策时带回', '本次预览返回的incoming_hash'],
], [['id', 'string', 'HTTP 202返回的任务id，用于第4.9节'], ['existing', 'boolean', '是否返回已有任务']],
    '202只表示受理。每次提交都核对任务dryRun类型；预校验成功且无未选择冲突后再正式提交。',
    {'decisions':[{'filename':'part/org.json','action':'update','targetId':'已有文档id','expectedHash':'候选hash','incomingHash':'本次摘要'}]})
endpoint('4.9', '查询任务进度及结果', 'GET', '/import-jobs/{id}', '图 G1轮询及G2结果展示', [['id  Path', 'string', '必填', 'submit返回的任务id，不是会话id']], 'result 为 JobStatus；内部result为WriteResult，完整字段见第5章。',
    'preparing/queued/running/reconciling继续查询；succeeded/failed为终态。dryRun=true的成功只代表校验通过。读取失败时优先查询同一任务，不能创建新批次替代。')
endpoint('4.10', '取消上传会话', 'DELETE', '/import-sessions/{id}', '上传阶段取消或重新选择前清理', [['id  Path', 'string', '必填', '可取消的上传会话id']],
    [['id', 'string', '被取消的会话id'], ['status', 'string', 'cancelled']], '只用于可取消的上传会话，不是终止后台写入任务的接口。前端停止轮询或关闭页面不等于取消后台任务。')
h('4.11 冲突与空文件规则', 2)
table(['情况', '前端操作', '接口处理'], [
    ['同名原文相同', '展示未变化或跳过结果', '后端自动跳过，不覆盖旧数据'],
    ['同名内容不同', '展示issues[].data.files及候选差异', '用户选择update/add/skip后重新预校验'],
    ['预览过期', '清除旧decisions，重新预校验', '识别IMPORT_REVIEW_STALE'],
    ['空文件或仅空白/BOM加空白', '显示skippedEmpty及skippedEmptyFiles', '跳过，不替换已有同名文档'],
    ['整批为空', '展示零变更', 'graphRebuilt=false，发布版本不增加'],
    ['非空错误JSON或不合规结构', '展示error/issues/failedFiles', '仍按原校验规则拒绝'],
], [3.8, 6.9, 6.9])
p('冲突开放数据保留原键名：issues[].data.files[].incoming_hash；candidates中使用id/hash/filename/derivations/added_targets/removed_targets/modified_targets等。提交decisions时转换为targetId/expectedHash/incomingHash，不对开放数据盲目全局改名。失败清单由前端根据任务返回生成，不另调下载接口。')

h('5 公共出参结构与联调检查', new_page=True)
h('5.1 分页与资产解析', 2)
fields('PlainPage', [
    ['list', 'array', '当前页记录'], ['totalNum', 'integer', '全部匹配记录数，不是当前页条数'], ['pageNum / pageSize', 'integer', '当前页码和每页数'],
    ['size / pages', 'integer', '当前页条数及总页数'],
], True)
fields('Resolution', [
    ['status', 'string', 'unique / ambiguous / not_found'], ['tableEnName / belongApp / dbSchema', 'string', '资产身份回显'],
    ['lineageView', 'string', '查询视图'], ['selected', 'Node / null', '唯一匹配时可使用的目标表'], ['page', 'PlainPage<Node>', '候选分页'],
], True)
h('5.2 节点和图', 2)
fields('Node 常用字段', [
    ['id / type', 'string', '节点标识和table/column/constant类型'], ['name / qualifiedName', 'string', '名称和完整名称'],
    ['chineseName / tableChineseName', 'string', '对象和所属表中文名'], ['application / schema / namespace', 'string', '所属应用、业务schema和命名空间'],
    ['parentId', 'string / null', '字段的所属表id，返回可空值时应兼容'], ['defined / unresolved', 'boolean', '是否有定义及是否待解析'],
    ['fieldCount / upstreamCount / downstreamCount', 'integer', '字段数和直接上下游数量'], ['definedLines / referencedLines', 'string[]', '定义及引用范围'],
    ['mappingPending / mappingStatus', 'boolean / string', '映射匹配状态，存在时按返回提示展示'],
], True)
fields('Graph 与 Edge 常用字段', [
    ['root', 'string', '本次图起点'], ['nodes', 'Node[]', '图节点'], ['edges[].id / source / target', 'string', '连线及其两端节点id'],
    ['edges[].evidenceCount', 'integer', '连线汇总的来源依据数量'], ['direction / depth', 'string / integer', '本次追踪设置'],
    ['truncated / reasons', 'boolean / string[]', '截断标识及原因，不能静默忽略'], ['lineageView / scope / level', 'string', '视图和查询范围说明'],
    ['businessTag / businessSummary', 'string / object', '业务筛选上下文，业务图按实际响应返回'],
], True)
h('5.3 上传会话', 2)
fields('UploadSession', [
    ['id / status', 'string', '会话标识及阶段状态'], ['application / schema / line', 'string', '应用、业务schema或兼容条线'],
    ['catalogVersion', 'integer', '本批目录版本'], ['files', 'UploadFile[]', '会话中全部文件位置'], ['total / totalBytes', 'integer', '文件总数和总字节'],
    ['uploaded / uploadedBytes', 'integer', '已确认上传数量和字节'], ['jobId', 'string / null', '关联后台任务，存在时可继续查询'],
    ['inflight', 'integer / null', '正在处理的位置'], ['received / ignored', 'integer', '当前接收计数及忽略数量，按服务端返回展示'],
], True)
fields('UploadFile', [
    ['index / filename', 'integer / string', '从0开始的位置和相对文件名'], ['size / lastModified', 'integer', '字节数和修改时间毫秒'],
    ['uploaded / sha256', 'boolean / string', '确认是否上传及内容摘要'],
], True)
h('5.4 任务与正式结果', 2)
fields('JobStatus', [
    ['id / operation / dryRun', 'string / boolean', '任务标识、操作和是否仅校验'], ['status', 'string', '运行状态；succeeded/failed为终态'],
    ['phase', 'string', 'queued/validating/building/writing/committing/complete等阶段'], ['processed / total', 'integer', '已处理和总文件数'],
    ['phaseProcessed / phaseTotal', 'integer', '当前阶段进度，不是上传字节数'], ['filename / message', 'string', '当前文件和阶段说明'],
    ['elapsedMillis / idleMillis', 'integer', '已用时和当前空闲毫秒'], ['startedAt / updatedAt / finishedAt', 'integer', '任务时间戳毫秒'],
    ['error / issues / failedFiles', 'string / array', '失败说明、校验问题及文件清单'], ['result', 'WriteResult', '成功后的结果；预校验为预计变更'],
    ['waitingForWriter / reconcileOnError', 'boolean', '等待写入及错误协调状态，按返回展示'],
], True)
fields('WriteResult 常用字段', [
    ['inputCount / added / updated', 'integer', '本批文件数量、新增和更新数量'], ['unchanged / changed', 'integer', '未变化及变更统计，按返回使用'],
    ['dryRun', 'boolean', '是否预校验结果'], ['skippedEmpty / skippedEmptyFiles', 'integer / string[]', '跳过空文件数量和原文件名；旧任务缺省按0或空列表'],
    ['graphRebuilt / graphAnalysisPending', 'boolean', '图是否重建及是否尚待分析'], ['issues / issuesReturned', 'array / integer', '结果提示及返回数量'],
    ['revision', 'Revision', '已发布版本标识'], ['elapsedMillis', 'integer', '耗时毫秒'],
], True)
fields('Revision', [
    ['revision / documentRevision / catalogVersion', 'integer', '查询、文档和目录版本'], ['epoch / publicationId', 'string', '数据时期与发布标识，原样使用'],
], True)
h('5.5 一致性和错误处理', 2)
table(['情况', '返回或识别方式', '前端处理'], [
    ['查询版本', 'X-Lineage-Revision / Epoch / Publication', '保留响应头；可带Min-Revision和Epoch要求读取追平实例'],
    ['实例未追平', 'HTTP409 SNAPSHOT_REFRESHING及Retry-After', '等待后重试同一只读请求'],
    ['业务校验或冲突', '通常HTTP200且code非0', '显示msg，保留result明细，不能当作空结果'],
    ['请求格式错误', 'HTTP400', '核对字段、类型及请求方法'],
    ['大小或配额超限', 'HTTP413 / HTTP429', '按限制调整或等待；避免重复新建会话'],
    ['存储或未知异常', 'HTTP503 / HTTP500', '保留错误，恢复后查询原会话/原任务'],
    ['登录失效', '当前封装识别业务码555', '交给宿主登录流程'],
    ['写入响应丢失', '超时、断网或响应中断', '不自动重放写请求，先查已创建的会话和任务'],
], [3.3, 6.6, 7.7])
h('5.6 接入边界和验收', 2, new_page=True)
p('本次不新增导入管理、文档删除、归属更正或目录维护页面。后端已有相关接口保留；同步/import、/validate及内联/import-jobs也不作为独立页的必需调用。')
for item in [
    '在真实宿主前缀和登录下验证三个页面及静态资源；不要将HTML参数与接口参数混用。',
    '验证唯一、同名、无匹配三种资产；同名需由用户确认候选。',
    '验证表与字段上下游、节点详情、来源依据、加工明细和图截断提示。',
    '从独立菜单打开JSON导入，不需先加载完整查看器，也不请求文件管理列表。',
    '验证文件与目录、空文件、三种冲突处理、预校验和正式任务；校验成功不等于正式成功。',
    '验证刷新和短暂断网后的会话恢复，不重复上传已确认位置或新建重复任务。',
    '验证DQC刷新后应用和版本重读；真实网关、认证、菜单、数据库和容量需在内网完成联调。',
]: p('• ' + item)
p('源码依据：val-web中的AssetLineageController、LineageController、LineageCatalogController；val-api中的lineage/param与lineage/dto；frontend中的AssetPreview、ImportPage、导入控制器及血缘查看器。')

for part in (doc.element, doc.styles.element):
    for border in list(part.iter(qn('w:pBdr'))): border.getparent().remove(border)
doc.save(OUTPUT)
print(json.dumps({'output': str(OUTPUT), 'tables': len(doc.tables), 'images': len(doc.inline_shapes)}, ensure_ascii=False))
