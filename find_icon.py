from PIL import Image

src = r'C:\Users\Administrator\.workbuddy\clipboard-images\clipboard-2026-12-03T12-49-33-181Z-e775df02.jpg'
im = Image.open(src).convert('L')
w, h = im.size

# 找出所有深色像素（线条），得到牛头的实际边界
px = im.load()
minx, miny, maxx, maxy = w, h, -1, -1
for y in range(h):
    for x in range(w):
        if px[x, y] < 200:
            if x < minx: minx = x
            if x > maxx: maxx = x
            if y < miny: miny = y
            if y > maxy: maxy = y

print('原图', w, h)
print('深色区域', minx, miny, maxx, maxy, '宽', maxx - minx + 1, '高', maxy - miny + 1)
