import io

p = 'F:/牛模块/D牛/app/src/main/java/com/doudi/module/util/BuiltinPersonas.java'
s = io.open(p, encoding='utf-8').read()

bad = '不出现怎么/什么/整/老铁/咱/贼/嘎/得嘞这类字眼，一律换成怎么了、干什么、弄、挺、特别。'
good = '不出现那些东北味的口头字眼，一律用普通话说法（怎么了、干什么、弄、挺、特别）。'
s = s.replace(bad, good)

io.open(p, 'w', encoding='utf-8').write(s)
print('fixed')
