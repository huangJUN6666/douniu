import io

p = 'F:/牛模块/D牛/app/src/main/java/com/doudi/module/util/BuiltinPersonas.java'
s = io.open(p, encoding='utf-8').read()

pairs = [
    (r'\"整挺好\"', r'\"挺好\"'),
    (r'\"得嘞\",\n      \"嗷\"', r'\"行吧\"'),
    (r'\"得嘞\",\n        \"嗷\"', r'\"行吧\"'),
    (r'\"得嘞\"', r'\"行吧\"'),
]
for a, b in pairs:
    s = s.replace(a, b)

# 兜底：把残留单独出现的 "嗷" 元素去掉
s = s.replace(r',\n      \"嗷\"', '')
s = s.replace('叫我干啥', '叫我干什么')
s = s.replace('该聊啥聊啥', '该聊什么聊什么')
s = s.replace('你倒是说点啥', '你倒是说点什么')
s = s.replace('啥', '什么')
s = s.replace('咋', '怎么')

io.open(p, 'w', encoding='utf-8').write(s)
print('done')
