import io
import json
import zipfile
from pathlib import Path


def sample_archive():
    template = json.loads(Path(__file__).with_name('客户主表.json').read_text(encoding='utf-8'))
    output = io.BytesIO()
    with zipfile.ZipFile(output, 'w', zipfile.ZIP_DEFLATED) as archive:
        for number in range(1, 22):
            stem = f'客户主表-{number:02d}'
            document = dict(template, dataset_id=f'manual-customer-{number:02d}', script_name=stem + '.sql')
            original = encode_document(document)
            archive.writestr(f'01-首次导入/{stem}.json', original)
            if number <= 3:
                archive.writestr(f'02-重复提交/{stem}.json', original)
            if number == 1:
                document['script_name'] = stem + '-修订.sql'
                archive.writestr(f'03-同名更新/{stem}.json', encode_document(document))
        archive.writestr('04-预校验失败/格式错误.json', b'{')
    return output.getvalue()


def encode_document(document):
    return (json.dumps(document, ensure_ascii=False, indent=2) + '\r\n').encode('utf-8')
