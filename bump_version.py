import io

p = 'F:/牛模块/D牛/app/src/main/java/com/doudi/module/util/BuiltinPersonas.java'
s = io.open(p, encoding='utf-8').read()

# Java 源码里是 \"version\": 3（反斜杠是字面字符）
old = 'version\\": 3'
new = 'version\\": 4'
count = s.count(old)
s = s.replace(old, new)
io.open(p, 'w', encoding='utf-8').write(s)
print('replaced', count)
