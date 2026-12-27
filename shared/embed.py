"""Copies shared/nothing-models.json into the Android, Mac and Windows sources. Run after changing it."""
import json, os
root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
text = json.dumps(json.load(open(os.path.join(root, 'shared', 'nothing-models.json'))), separators=(',', ':'))
import re
assert '"""' not in text and not re.search(r'\$[{A-Za-z_]', text)
files = {
    'android/app/src/main/java/dev/jigar/buddeck/NothingModels.kt':
        'package dev.jigar.buddeck\n\n// Made by shared/embed.py from shared/nothing-models.json. Do not edit.\nconst val NOTHING_MODELS = """' + text + '"""\n',
    'mac/Sources/BudsCore/NothingModels.swift':
        '// Made by shared/embed.py from shared/nothing-models.json. Do not edit.\nlet nothingModelsJSON = #"""\n' + text + '\n"""#\n',
    'windows/Core/NothingModels.cs':
        '// Made by shared/embed.py from shared/nothing-models.json. Do not edit.\nnamespace BudsCore;\n\npublic static class NothingModelsData\n{\n    public const string Json = """\n' + text + '\n""";\n}\n',
}
for path, body in files.items():
    open(os.path.join(root, path), 'w').write(body)
    print(path, len(body))
