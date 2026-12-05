import io, json, re

p = 'F:/牛模块/D牛/app/src/main/java/com/doudi/module/util/BuiltinPersonas.java'
s = io.open(p, encoding='utf-8').read()

# 找到所有 Java 字符串字面量里的 JSON（以 {\n  \"id\" 开头）
start = s.find('{\\n  \\"id\\"')
if start < 0:
    print('找不到人设 JSON 起点')
    raise SystemExit(1)

end = s.find('\\n}"', start)
if end < 0:
    print('找不到结尾')
    raise SystemExit(1)

raw = s[start:end + len('\\n}')]
# 反转义 Java 字符串
text = raw.replace('\\"', '"').replace('\\n', '\n').replace('\\\\', '\\')

try:
    data = json.loads(text)
    print('JSON 合法')
    print('name  =', data['name'])
    print('tone  =', data['style']['tone'][:60], '...')
    print('口头禅=', data['style']['catchphrase'])
    print('whenAt=', data['group']['whenAt'])
    print('话术  =', [x['do'] for x in data['scenes']][:6])
    print('避免  =', data['avoid'][:3])
except Exception as e:
    print('JSON 非法：', e)
