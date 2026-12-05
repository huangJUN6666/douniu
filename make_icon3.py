from PIL import Image, ImageFilter, ImageDraw

src = r'C:\Users\Administrator\.workbuddy\clipboard-images\clipboard-2026-12-03T12-49-33-181Z-e775df02.jpg'
out_dir = r'F:/牛模块/D牛/app/src/main/res/drawable-nodpi'

im = Image.open(src).convert('RGB')
crop = im.crop((29, 280, 136, 383))
side = max(crop.size)
square = Image.new('RGB', (side, side), (255, 255, 255))
square.paste(crop, ((side - crop.width) // 2, (side - crop.height) // 2))


def render(size, radius_ratio, margin_ratio=0.12):
    # 白底圆角矩形铺满整张画布（这样圆角才切在白底上）
    icon = Image.new('RGBA', (size, size), (0, 0, 0, 0))
    draw = ImageDraw.Draw(icon)
    draw.rounded_rectangle([0, 0, size - 1, size - 1],
                           radius=int(size * radius_ratio), fill=(255, 255, 255, 255))

    # 牛头贴进去，四周留白
    inner = int(size * (1 - margin_ratio * 2))
    big = square.resize((inner, inner), Image.LANCZOS)
    big = big.filter(ImageFilter.UnsharpMask(radius=1.2, percent=110, threshold=2))
    off = (size - inner) // 2

    # 用牛头图的白色当遮罩的反向：只贴非白像素，避免盖住圆角
    head = Image.new('RGBA', (inner, inner), (0, 0, 0, 0))
    hp = big.load()
    np_ = head.load()
    for y in range(inner):
        for x in range(inner):
            v = hp[x, y]
            lum = (v[0] * 299 + v[1] * 587 + v[2] * 114) // 1000
            if lum < 235:
                np_[x, y] = (v[0], v[1], v[2], 255)
    icon.paste(head, (off, off), head)
    return icon


launcher = render(432, 0.22)
launcher.save(out_dir + '/ic_launcher.png', 'PNG')
doudi = render(192, 0.22)
doudi.save(out_dir + '/ic_doudi.png', 'PNG')

# 深色桌面观感
bg = Image.new('RGB', (520, 520), (28, 28, 32))
bg.paste(launcher, (44, 44), launcher)
bg.save(r'F:/牛模块/D牛/icon_dark2.png')
print('ok')
