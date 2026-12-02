"""Render a field-by-field HTTP API reference from the maintained interface content."""
from pathlib import Path
from collections import OrderedDict
from copy import deepcopy
import ast
import json
import re
import shutil
from PIL import Image
from docx import Document
from docx.shared import Cm, Pt, RGBColor
from docx.enum.text import WD_ALIGN_PARAGRAPH
from docx.enum.table import WD_TABLE_ALIGNMENT, WD_CELL_VERTICAL_ALIGNMENT
from docx.oxml import OxmlElement
from docx.oxml.ns import qn

ROOT = Path(__file__).resolve().parents[1]
OUTPUT = ROOT / 'docs/内网集成页面与接口文档_修订版.docx'
QA = ROOT / 'var/word-api-guide-20261110-v2'
QA.mkdir(parents=True, exist_ok=True)
original = ROOT / 'docs/内网集成页面与接口文档.docx'
if original.exists() and not (QA / '改版前.docx').exists():
    shutil.copy2(original, QA / '改版前.docx')

# Read only the declared endpoint and shared-field data, without running the old layout.
apis, models = [], OrderedDict()
def collect_endpoint(number, name, method, path, when, inputs, outputs, notes='', example=None, page=False):
    apis.append(dict(number=number, name=name, method=method, path=path, when=when,
                     inputs=deepcopy(inputs), outputs=deepcopy(outputs), notes=notes, example=example))
def collect_fields(title, rows, response=False):
    if response: models[title.split(' ')[0]] = deepcopy(rows)
env = {'endpoint': collect_endpoint, 'fields': collect_fields}
tree = ast.parse((ROOT / 'tools/build-intranet-api-word.py').read_text(encoding='utf-8'))
for node in tree.body:
    if isinstance(node, ast.Assign) and any(isinstance(t, ast.Name) and t.id in {'ASSET', 'GRAPH_INPUT', 'BUSINESS_INPUT'} for t in node.targets):
        exec(compile(ast.Module(body=[node], type_ignores=[]), '<interface-data>', 'exec'), env)
    elif isinstance(node, ast.Expr) and isinstance(node.value, ast.Call):
        call = node.value
        if isinstance(call.func, ast.Name) and call.func.id in {'endpoint', 'fields'}:
            eval(compile(ast.Expression(call), '<interface-data>', 'eval'), env)
        elif isinstance(call.func, ast.Attribute) and isinstance(call.func.value, ast.Name) and call.func.value.id == 'BUSINESS_INPUT':
            eval(compile(ast.Expression(call), '<interface-data>', 'eval'), env)
assert len(apis) == 25

def reference(text):
    text = re.sub(r'第?\s*3\.(\d+)\s*节', lambda m: 'Q' + m[1].zfill(2), str(text))
    text = re.sub(r'第?\s*4\.(\d+)\s*节', lambda m: 'I' + m[1].zfill(2), text)
    text = re.sub(r'第\s*5\s*章', '公共结构附录', text)
    return re.sub(r'\*\*|`', '', text)

def split_names(value):
    names = [x.strip() for x in value.split(' / ')]
    prefix = names[0].rsplit('.', 1)[0] + '.' if '.' in names[0] else ''
    return [names[0]] + [x if '.' in x else prefix + x for x in names[1:]]

BOOLS = {'dryRun', 'defined', 'unresolved', 'mappingPending', 'graphRebuilt', 'graphAnalysisPending', 'changed', 'enabled',
         'existing', 'uploaded', 'hasLineage', 'truncated', 'waitingForWriter', 'reconcileOnError'}
ARRAYS = {'issues', 'failedFiles', 'skippedEmptyFiles', 'reasons', 'boundary', 'namespaces', 'definedLines', 'referencedLines'}
def primitive(raw, name=''):
    if raw.startswith(('PlainPage', 'map', 'Map')): return 'object'
    if '[]' in raw or raw.startswith('List') or raw == 'array': return 'array'
    if raw in {'integer', 'long', 'int'}: return 'integer'
    if raw in {'string', 'boolean', 'binary', 'number'}: return raw
    if '/' in raw and 'null' in raw: return primitive(raw.split('/')[0].strip(), name)
    return 'object'

SPECIFIC = {
 'upstreamCount':'直接上游数量。', 'downstreamCount':'直接下游数量。', 'fieldCount':'字段数量。',
 'relatedFieldCount':'参与关系的字段数量。', 'branchCount':'加工路径数量。', 'evidenceCount':'来源依据数量。',
 'total':'本批文件总数。', 'totalBytes':'本批总字节数。', 'uploadedBytes':'已确认上传字节数。',
 'pageNum':'当前页码，从 1 开始。', 'pageSize':'每页数量。', 'size':'当前页返回条数。', 'pages':'总页数。',
 'elapsedMillis':'任务已用时，毫秒。', 'idleMillis':'当前步骤无进度更新时长，毫秒。',
 'documentRevision':'文档发布版本。', 'catalogVersion':'目录版本。', 'publicationId':'发布标识，原样使用。',
 'skippedEmpty':'跳过的空文件数量；旧任务缺省按 0 处理。', 'skippedEmptyFiles':'跳过的原文件名列表；缺省按空数组处理。',
 'added':'新增文档数量。', 'updated':'更新文档数量。', 'inputCount':'本批输入文件数，包含空文件。',
 'chineseName':'对象的中文名称。', 'tableChineseName':'所属表的中文名称。',
 'qualifiedName':'带 schema 等范围信息的完整名称。', 'application':'所属应用编码。', 'schema':'业务对象的 schema。', 'namespace':'命名空间。',
 'defined':'是否存在目标定义。', 'unresolved':'是否存在尚未解析的信息。',
 'definedLines':'出现目标定义的范围列表。', 'referencedLines':'引用本对象的范围列表。',
 'mappingPending':'是否有待匹配映射。', 'mappingStatus':'映射匹配状态。',
 'direction':'本次追踪方向。', 'depth':'本次追踪层级。', 'truncated':'结果是否因数量上限被截断。', 'reasons':'范围限制或截断原因列表。',
 'lineageView':'本次结果使用的查询视图。', 'scope':'本次结果的范围口径说明。', 'level':'图结果的对象层级。',
 'processed':'已经处理的文件数。', 'phaseProcessed':'当前阶段已经处理的数量。', 'phaseTotal':'当前阶段处理总量。',
 'operation':'任务操作类型。', 'dryRun':'true 表示仅预校验；false 表示正式导入。',
 'message':'当前阶段说明。', 'startedAt':'任务开始时间，毫秒时间戳。', 'updatedAt':'任务状态更新时间，毫秒时间戳。', 'finishedAt':'任务结束时间，毫秒时间戳。',
 'error':'失败说明。', 'issues':'校验问题或业务提示。', 'failedFiles':'失败文件名列表。',
 'waitingForWriter':'任务是否正在等待写入者。', 'reconcileOnError':'错误后是否进行协调核对。',
 'tableCount':'元数据表数量。', 'columnCount':'元数据字段数量。', 'fingerprint':'元数据内容指纹。',
}
def expand_outputs(rows):
    result = []
    for names_raw, typ, desc in rows:
        names = split_names(names_raw)
        types = [x.strip() for x in typ.split(' / ')]
        for index, name in enumerate(names):
            leaf = name.rsplit('.', 1)[-1]
            raw = types[index] if len(types) == len(names) else types[0]
            if len(types) > 1 and len(types) != len(names):
                if leaf in BOOLS: raw = 'boolean'
                elif leaf in ARRAYS: raw = 'array'
            explanation = SPECIFIC.get(leaf, reference(desc))
            if name.startswith('edges[].'):
                explanation = {'id':'连线 ID。', 'source':'来源节点 ID。', 'target':'目标节点 ID。'}.get(leaf, explanation)
            elif leaf == 'id':
                if '会话标识' in desc: explanation = '上传会话 ID。'
                elif '任务标识' in desc: explanation = '后台任务 ID，与会话 ID 不同。'
                elif '节点标识' in desc: explanation = '图节点 ID，原样用于后续查询。'
            elif leaf == 'type' and '节点标识' in desc: explanation = '节点类型：table、column 或 constant。'
            elif leaf == 'name' and '名称和完整名称' in desc: explanation = '对象名称。'
            elif leaf == 'status' and '会话标识' in desc: explanation = '上传会话当前状态。'
            elif leaf == 'filename': explanation = '原文件名或相对路径。' if '相对文件名' in desc else '当前处理的文件名称。'
            elif leaf == 'version' and '指纹' in desc: explanation = '元数据目录版本，创建会话时作为 catalogVersion。'
            elif leaf == 'size' and '字节数' in desc: explanation = '文件大小，单位为字节。'
            elif leaf == 'lastModified': explanation = '文件修改时间，毫秒时间戳。'
            elif leaf == 'index' and '相对文件名' in desc: explanation = '文件在会话中的位置，从 0 开始。'
            elif leaf == 'uploaded': explanation = '文件是否已上传。' if raw == 'boolean' else '已确认上传的文件数量。'
            elif leaf == 'sha256': explanation = '文件内容的 SHA-256 摘要。'
            if raw.startswith(('map', 'Map')): explanation = '以应用编码为键、schema 字符串数组为值的对象。'
            if raw.startswith('PlainPage'): explanation += ' 分页对象，见模型 PlainPage。'
            elif raw == 'Metadata': explanation += ' 字段见 I02 响应。'
            elif raw == 'BusinessGraph': explanation += ' 字段见 Q10 响应。'
            elif raw in models or raw in {'Graph', 'Node', 'Resolution', 'Revision', 'WriteResult', 'JobStatus'}:
                explanation += ' 结构见模型 ' + raw + '。'
            if raw.endswith('[]') and raw not in {'string[]', 'object[]'}: explanation += ' 单项结构：' + raw.replace('[]', '') + '。'
            if 'null' in typ: explanation += ' 可能为 null。'
            result.append([name, primitive(raw, leaf), explanation])
    return result

def expand_inputs(rows, default_location='Body'):
    result = []
    for label, typ, flags, desc in rows:
        match = re.match(r'^(.*?)\s+(Body|Query|Path|Header)$', label)
        names_raw, location = match.groups() if match else (label, default_location)
        names = split_names(names_raw.strip())
        default_raw = re.sub(r'^(可选|兼容模式)\s*', '', flags).replace('默认', '').strip()
        defaults = [x.strip() for x in default_raw.split(' / ')]
        for index, name in enumerate(names):
            condition = '必填' in flags and flags.strip() != '必填' and not flags.startswith('必填')
            required = '条件' if condition or name == 'incomingHash' else ('是' if '必填' in flags else '否')
            value = defaults[index] if len(defaults) == len(names) else default_raw
            if required != '否' or not flags.startswith(('可选', '兼容模式')): value = '—'
            elif value in {'空', ''}: value = '[]' if typ == 'array' else ('""' if '空' in flags else '—')
            if name == 'decisions': value = '[]'
            if name.endswith('fetchNum') and '/' in value: value = value.rsplit('/', 1)[-1].strip()
            explanation = reference(desc)
            if condition: explanation = flags.replace('必填', '时必填') + '。' + explanation
            if name == 'incomingHash': explanation = '有冲突选择时带回预览返回的 incoming_hash。'
            if name in {'q', 'view', 'namespace', 'line', 'scopeMode', 'businessTag', 'businessRoot', 'begNum', 'fetchNum'}:
                explanation = {
                    'q':'搜索关键词；空值不限制关键词。', 'view':'查询视图：mapped 或 raw。',
                    'namespace':'命名空间筛选；空值不限制。', 'line':'目标定义范围；空值不限制。' if location == 'Body' else explanation,
                    'scopeMode':'业务范围模式。', 'businessTag':'业务标签，原样使用返回值。',
                    'businessRoot':'当前业务的根节点 ID。', 'begNum':'页码，从 1 开始。', 'fetchNum':reference(desc),
                }[name]
            result.append(dict(name=name, type=typ, location=location, required=required, default=value, desc=explanation))
    return result

asset = deepcopy(env['ASSET'])
graph = deepcopy(env['GRAPH_INPUT'])
business = deepcopy(env['BUSINESS_INPUT'])
asset_query = [[r[0].replace('Body', 'Query'), *r[1:]] for r in asset if not r[0].startswith(('begNum', 'fetchNum'))]
for api in apis:
    num = api['number']
    api['id'] = ('Q' if num.startswith('3.') else 'I') + num.split('.')[1].zfill(2)
    if num == '3.2': api['inputs'] = asset
    elif num == '3.11': api['inputs'] = asset_query + [['fieldName  Query','string','可选 空','字段英文名；不传则查询表级血缘。']] + [r for r in graph if not r[0].startswith(('id ', 'view ', 'businessTag'))]
    elif num == '3.12': api['inputs'] = asset + [['fieldName  Body','string','可选 空','按字段查询时传字段英文名。'],['q  Body','string','可选 空','业务关键词。']]
    elif num == '3.13':
        api['inputs'] = asset_query + [['fieldName  Query','string','必填','字段英文名。']] + [r for r in business if not r[0].startswith(('id ', 'view '))]
        for r in api['inputs']:
            if r[0].startswith('direction'): r[2] = '可选 upstream'
    if isinstance(api['inputs'], str): api['input_fields'] = []
    else: api['input_fields'] = expand_inputs(api['inputs'], 'Query' if api['method']=='GET' else 'Body')
    if isinstance(api['outputs'], str):
        if num == '3.4': rows = models['PlainPage']
        elif num == '3.5': rows = models['Node']
        elif num == '3.6': rows = models['Graph']
        elif num == '3.10': rows = models['Graph'] + [['businessCertainty','string','业务确定性提示。'],['businessFilter','object','业务筛选上下文。']]
        elif num in {'4.5','4.6'}: rows = models['UploadSession']
        elif num == '4.9': rows = models['JobStatus']
        else: raise ValueError(num)
    else: rows = api['outputs']
    api['output_fields'] = expand_outputs(rows)
    if num == '3.6':
        api['output_fields'] = [r for r in api['output_fields'] if not r[0].startswith('business') and r[0] not in {'scope','level'}]

doc = Document()
sec = doc.sections[0]
sec.page_width, sec.page_height = Cm(21), Cm(29.7)
sec.top_margin, sec.bottom_margin = Cm(1.6), Cm(1.6)
sec.left_margin, sec.right_margin = Cm(1.7), Cm(1.7)
sec.header_distance, sec.footer_distance = Cm(.6), Cm(.7)
WIDTH = 17.6
def style_font(properties, east='等线', latin='Arial', size=10.5, bold=False):
    properties.font.name = latin
    properties.font.size = Pt(size)
    properties.font.bold = bold
    properties.font.italic = False
    properties.font.color.rgb = RGBColor(0,0,0)
    rpr = properties._element.get_or_add_rPr() if hasattr(properties, '_element') else properties.element.get_or_add_rPr()
    fonts = rpr.get_or_add_rFonts()
    for theme in ('asciiTheme','hAnsiTheme','eastAsiaTheme','csTheme'):
        fonts.attrib.pop(qn('w:'+theme), None)
    for key, val in [('eastAsia',east),('ascii',latin),('hAnsi',latin),('cs',latin),('hint','eastAsia')]: fonts.set(qn('w:'+key),val)
    for old in list(rpr.findall(qn('w:lang'))): rpr.remove(old)
    lang = OxmlElement('w:lang'); lang.set(qn('w:val'),'en-US'); lang.set(qn('w:eastAsia'),'zh-CN'); rpr.append(lang)
for name, size, bold in [('Normal',10.5,False),('Title',22,True),('Subtitle',10.5,False),('Heading 1',16,True),('Heading 2',14,True),('Heading 3',11,True)]:
    style_font(doc.styles[name], east='微软雅黑' if name in {'Title','Heading 1','Heading 2','Heading 3'} else '等线', size=size, bold=bold)
    pf = doc.styles[name].paragraph_format
    pf.space_after = Pt(5)
    pf.line_spacing = 1.12
    if name.startswith('Heading'): pf.space_before=Pt(10); pf.keep_with_next=True
for name in ('Header','Footer'): style_font(doc.styles[name],size=9)
def text(value='', bold=False, code=False, size=None):
    p = doc.add_paragraph()
    run = p.add_run(reference(value))
    style_font(run, latin='Consolas' if code else 'Arial', size=size or (9.5 if code else 10.5), bold=bold)
    return p
def heading(value, level=1, newpage=False):
    p = doc.add_heading(value, level)
    if newpage: p.paragraph_format.page_break_before=True
    return p
def spacer():
    # Headings already provide spacing; an empty paragraph can create a blank page after a full table.
    return None
def grid(headers, rows, widths, mono_cols=(), center_cols=()):
    t=doc.add_table(rows=1,cols=len(headers)); t.autofit=False; t.alignment=WD_TABLE_ALIGNMENT.CENTER
    for col,w in zip(t.columns,widths): col.width=Cm(w)
    borders=OxmlElement('w:tblBorders')
    for edge in ('top','left','bottom','right','insideH','insideV'):
        e=OxmlElement('w:'+edge)
        for k,v in [('val','single'),('sz','4'),('color','D9D9D9')]: e.set(qn('w:'+k),v)
        borders.append(e)
    t._tbl.tblPr.append(borders)
    margins=OxmlElement('w:tblCellMar')
    for edge,v in [('top','70'),('bottom','70'),('left','85'),('right','85')]:
        e=OxmlElement('w:'+edge);e.set(qn('w:w'),v);e.set(qn('w:type'),'dxa');margins.append(e)
    t._tbl.tblPr.append(margins)
    repeat=OxmlElement('w:tblHeader');t.rows[0]._tr.get_or_add_trPr().append(repeat)
    for i,values in enumerate([headers]+list(rows)):
        row=t.rows[0] if i==0 else t.add_row()
        row._tr.get_or_add_trPr().append(OxmlElement('w:cantSplit'))
        for j,(cell,value) in enumerate(zip(row.cells,values)):
            cell.width=Cm(widths[j]);cell.vertical_alignment=WD_CELL_VERTICAL_ALIGNMENT.CENTER
            if i==0:
                fill=OxmlElement('w:shd');fill.set(qn('w:fill'),'EAF0F5');cell._tc.get_or_add_tcPr().append(fill)
            p=cell.paragraphs[0];p.paragraph_format.space_before=Pt(0);p.paragraph_format.space_after=Pt(0);p.paragraph_format.line_spacing=1.08
            if i==0:p.paragraph_format.keep_with_next=True
            if j in center_cols:p.alignment=WD_ALIGN_PARAGRAPH.CENTER
            run=p.add_run(reference(value));style_font(run,latin='Consolas' if i>0 and j in mono_cols else 'Arial',size=9 if i>0 and j in mono_cols else 10.5,bold=i==0)
    spacer()
    return t
def fields_in(fields, location):
    title={'Path':'Path 路径参数','Query':'Query 查询参数','Body':'JSON 请求体','Header':'请求头参数'}[location]
    if location == 'Body' and any(f['type'] == 'binary' for f in fields): title = '二进制请求体'
    heading(title,3)
    grid(['参数名','类型','必填','默认值','说明'],[[f['name'],f['type'],f['required'],f['default'],f['desc']] for f in fields],[4.6,1.7,1.2,2.0,8.1],mono_cols=(0,1,3),center_cols=(1,2,3))
def fields_out(rows,title='响应字段'):
    heading(title,3)
    grid(['字段名','类型','说明'],rows,[5.9,2.0,9.7],mono_cols=(0,1),center_cols=(1,))
def code(value,label):
    heading(label,3)
    p=text(json.dumps(value,ensure_ascii=False,indent=2) if isinstance(value,dict) else value,code=True)
    p.paragraph_format.line_spacing=1.05;p.paragraph_format.keep_together=True
def picture(name,crop=None,maxheight=12):
    source=ROOT/'docs/images/intranet-api-guide'/name
    with Image.open(source) as im: ratio=im.height/im.width
    if crop:ratio*= (1-crop[1]-crop[3])/(1-crop[0]-crop[2])
    width=min(WIDTH,maxheight/ratio)
    p=doc.add_paragraph();p.alignment=WD_ALIGN_PARAGRAPH.CENTER
    pic=p.add_run().add_picture(str(source),width=Cm(width),height=Cm(width*ratio))
    pic._inline.docPr.set('descr','页面调用位置 '+name)
    if crop:
        r=OxmlElement('a:srcRect')
        for k,v in zip(('l','t','r','b'),crop):r.set(k,str(round(v*100000)))
        pic._inline.graphic.graphicData.pic.blipFill.insert(1,r)

visual=(ROOT/'docs/内网集成页面与接口文档.md').read_text(encoding='utf-8').split('## 0.',1)[1].split('## 1.',1)[0]
figures={}
for block in re.split(r'### 图 ',visual)[1:]:
    rows=[]
    for line in block.splitlines():
        if line.startswith('| ') and not line.startswith('| 图中位置'):
            vals=[v.strip() for v in line.strip().strip('|').split('|')]
            if len(vals)==3:rows.append(vals)
    figures[block[0]]=(block.splitlines()[0].split('：',1)[-1],Path(re.search(r'!\[[^\]]*\]\(([^)]+)\)',block)[1]).name,rows)
def figure(letter,newpage=True):
    title,name,rows=figures[letter]
    heading('图 '+letter+' '+title,2,newpage)
    crop={'E':(0,.11,0,.41),'F':(0,.35,0,.05),'G':(0,.51,0,.075)}.get(letter)
    picture(name,crop,maxheight=9.5 if letter=='C' else 12)
    # Location and triggering are separate from request field tables.
    grid(['页面位置','触发时机','调用说明'],rows,[3.2,3.3,11.1])
    if letter=='C':text('当前 embed=1 隐藏业务选择栏；图 D 展示完整查看器已有的业务弹窗。')

EXTRA_RESPONSES={
 'Q01':'{\n  "code": "0",\n  "msg": "success",\n  "result": {\n    "resolution": {"status": "unique", "selected": {"id": "table:YBT.T_ORG"}},\n    "data": {"hasLineage": true, "upstreamCount": 1, "downstreamCount": 0}\n  }\n}',
 'I07':'{"code":"0","msg":"success","result":{"index":0,"uploaded":true,"sha256":"..."}}',
 'I08':'{"code":"0","msg":"success","result":{"id":"任务ID","existing":false}}',
 'I09':'{\n  "code": "0",\n  "msg": "success",\n  "result": {\n    "id": "任务ID", "status": "succeeded", "dryRun": false,\n    "phase": "complete",\n    "result": {"added": 1, "updated": 0, "skippedEmpty": 1}\n  }\n}',
}
def api_block(api):
    heading(api['id']+' '+api['name'],2,True)
    text(api['method']+'  /lineage-service'+api['path'],bold=True,code=True,size=11)
    text('调用位置：'+reference(api['when']))
    status=201 if api['id']=='I05' else 202 if api['id']=='I08' else 200
    content='application/octet-stream' if api['id']=='I07' else ('application/json' if api['method']=='POST' else '无 JSON 请求体')
    text('请求格式：'+content+'    成功 HTTP 状态：'+str(status),size=10)
    if not api['input_fields']:heading('请求参数',3);text('无。')
    for loc in ('Path','Query','Header','Body'):
        fs=[f for f in api['input_fields'] if f['location']==loc]
        if fs:fields_in(fs,loc)
    fields_out(api['output_fields'])
    if api['notes']:
        heading('处理规则',3);text(reference(api['notes']))
    if api['example']:code(api['example'],'请求示例')
    elif api['id']=='I07':code('PUT /lineage-service/import-sessions/{id}/files/0\nContent-Type: application/octet-stream\n\n<对应文件的原始字节，空文件发送空正文>','请求示例')
    if api['id'] in EXTRA_RESPONSES:code(EXTRA_RESPONSES[api['id']],'响应示例')

footer=sec.footer.paragraphs[0];footer.alignment=WD_ALIGN_PARAGRAPH.RIGHT
style_font(footer.add_run('内网血缘接口文档    '),size=9)
fld=OxmlElement('w:fldSimple');fld.set(qn('w:instr'),'PAGE');footer._p.append(fld)
header = sec.header.paragraphs[0]
style_font(header.add_run(''), size=9)
running_title = OxmlElement('w:fldSimple'); running_title.set(qn('w:instr'), 'STYLEREF 2')
header._p.append(running_title)
doc.core_properties.title='内网血缘接口文档'
doc.core_properties.author=''
doc.core_properties.subject='前端接口参考与页面调用说明'
doc.add_paragraph('内网血缘接口文档','Title')
text('前端接口参考  2026年11月10日')
text('用于资产摘要、表与字段血缘、业务筛选及独立 JSON 导入页的接入。接口按请求地址、参数位置、响应字段和示例组织；每个字段独立一行。导入管理本次暂不接入。')
text('先按下表查找接口编号，再看对应独立接口页。页面配图位于所属功能组内。响应字段表中的路径均相对外层 result；固定属性使用 camelCase。')
heading('接口索引',2)
grid(['编号','接口名称','方法','请求路径'],[[a['id'],a['name'],a['method'],a['path']] for a in apis],[1.5,4.1,1.6,10.4],mono_cols=(0,2,3),center_cols=(0,2))

heading('1 通用约定',1,True)
heading('页面入口',2)
grid(['页面','访问地址'],[
 ['资产摘要','/lineage/asset-preview.html?table_name=英文表名'],
 ['资产血缘','/lineage/index.html?embed=1&table_name=英文表名'],
 ['独立 JSON 导入','/lineage/json-import.html'],
 ['完整查看器','/lineage/index.html'],
],[3.5,14.1],mono_cols=(1,))
text('embed=1 隐藏页头、目录、统计、管理入口和业务选择栏。宿主若需要业务筛选，应接入对应组件或接口。截图是当前 Vue 页面的示例数据，用于定位，不是内网宿主截图。')
heading('页面参数与接口参数',2)
grid(['页面参数','接口参数','含义'],[
 ['table_name','tableEnName','当前资产英文表名，资产接入必填。'],['belong_app','belongApp','所属应用编码，例如 FSIS。'],
 ['schema','dbSchema','业务对象的 schema，不是后端存储 schema。'],['node_id','nodeId','用户选定的候选 ID，按返回值原样传回。'],
 ['return_url','不参与业务查询','完整血缘页返回地址，只接受同源 HTTP(S)。'],
],[3.3,3.7,10.6],mono_cols=(0,1))
heading('请求地址与认证',2)
text('本文统一接口前缀为 /lineage-service。若宿主 context-path 为 /val，真实前缀为 /val/lineage-service。通过 HTML meta 的 lineage-api-base 或构建变量 VITE_LINEAGE_API_BASE 设置完整前缀；未设置时默认请求页面目录下的 api/。')
text('沿用宿主登录及 Admin-Token。POST 参数放 JSON Body，GET 参数放 Query，路径占位符为 Path。逐文件上传是原始二进制正文，不使用 multipart。')
heading('统一响应与分页',2)
grid(['字段','类型','含义'],[['code','string / number','0 表示成功；HTTP 200 也必须检查业务码。'],['msg','string','成功说明或错误信息。'],['result','object / array','业务数据；接口响应字段表均以此为根。'],['begNum','integer','分页请求页码，从 1 开始。'],['fetchNum','integer','每页数量；默认值及上限见接口。']],[3.2,3.2,11.2],mono_cols=(0,1))
text('响应示例仅展示关键字段；完整含义以字段表及公共结构为准。接口输出中的 null 或缺省字段应兼容。logic、metadata、SQL、上传 JSON 内容及 issues[].data 保留业务原键名。')

heading('2 资产与血缘接口',1)
text('资产定位调用顺序：摘要 → 唯一匹配或候选选择 → 定位节点 → 血缘图及右侧明细。按资产身份直接取图的 Q11 可替代 resolve 与通用图组合，避免重复调用。')
figure('A',False);figure('B',False)
for api in [a for a in apis if a['id'].startswith('Q')]:
    if api['id']=='Q04':figure('C')
    if api['id']=='Q09':figure('D')
    api_block(api)
heading('3 独立 JSON 导入接口',1,True)
text('读取限制和应用 → 选择文件 → 创建会话 → 逐文件上传 → dryRun=true 预校验 → 处理同名冲突 → 再预校验 → dryRun=false 正式提交 → 查询任务结果。选文件和修改冲突选项仅更新本地状态。')
figure('E',False)
for api in [a for a in apis if a['id'].startswith('I')]:
    if api['id']=='I08':figure('F')
    if api['id']=='I09':figure('G')
    api_block(api)
heading('4 公共响应结构',1,True)
text('以下结构用于接口中出现的嵌套对象。分页对象的 list 元素按具体接口分别为节点、业务标签、来源依据或字段定义。')
for name,rows in models.items():
    heading(name,2)
    grid(['字段名','类型','说明'],expand_outputs(rows),[5.9,2.0,9.7],mono_cols=(0,1),center_cols=(1,))
heading('5 异常处理与联调',1,True)
grid(['情况','识别方式','前端处理'],[
 ['普通业务失败','HTTP 200 且 code 非 0','显示 msg，保留 result 明细。'],
 ['实例未追平','HTTP 409 / SNAPSHOT_REFRESHING','读取 Retry-After，等待后重试原只读请求。'],
 ['请求错误','HTTP 400','核对类型、字段及请求方法。'],['大小或配额超限','HTTP 413 / 429','按上传限制调整或等待，避免重复建批。'],
 ['存储或未知异常','HTTP 503 / 500','恢复后查询原会话、原任务。'],['登录失效','当前封装识别业务码 555','交给宿主登录流程。'],
 ['写入响应丢失','网络中断或超时','不自动重放写请求；先查询已创建会话和任务。'],
],[3.2,5.4,9.0])
text('查询保留 X-Lineage-Revision、X-Lineage-Epoch、X-Lineage-Publication。必要时携带 X-Lineage-Min-Revision 与 X-Lineage-Epoch，避免读取尚未追平的实例。')
heading('导入关键规则',2)
text('HTTP 201 表示会话创建成功；HTTP 202 只表示任务受理。预校验任务成功不能显示为正式导入成功。后台开始处理后离开页面不影响任务，恢复时查询原会话和原 jobId。')
text('同名内容不同需选择 update、add 或 skip；决策带回本次预览的摘要。IMPORT_REVIEW_STALE 时清除旧选择并重查。开放冲突数据的 incoming_hash 等原键名与提交的 incomingHash 不同，不能盲目全局改名。')
text('空文件、仅空白或开头 BOM 加空白的文件自动跳过，不覆盖旧文档；全部为空时不重建图或增加发布版本。非空错误 JSON 仍按校验规则拒绝。失败清单由前端按任务返回生成，无额外下载接口。')
heading('联调检查',2)
for value in ['真实宿主前缀和认证下，三个页面及静态资源可访问。','唯一、同名和无匹配资产处理正确；候选由用户确认。','表与字段查询、连线依据、加工明细和图截断提示正确。','独立导入页不依赖完整查看器或导入管理列表。','验证空文件、三种冲突处理、预校验、正式提交及刷新恢复。']:
    text('• '+value)
text('源码依据：val-web 的三个 lineage Controller，val-api 的 Param 和 DTO，以及前端资产摘要、查看器和导入控制器。真实内网菜单、网关、认证和数据库环境需迁入后联调。')

for part in (doc.element,doc.styles.element):
    for border in list(part.iter(qn('w:pBdr'))):border.getparent().remove(border)
doc.save(OUTPUT)
(QA/'interface-data.json').write_text(json.dumps(apis,ensure_ascii=False,indent=2),encoding='utf-8')
print(json.dumps({'interfaces':len(apis),'tables':len(doc.tables),'images':len(doc.inline_shapes),'output':str(OUTPUT)},ensure_ascii=False))
