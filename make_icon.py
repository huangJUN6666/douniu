from PIL import Image, ImageFilter, ImageOps

src = r'C:\Users\Administrator\.workbuddy\clipboard-images\clipboard-2026-12-03T12-49-33-181Z-e775df02.jpg'
out_dir = r'F:/牛模块/D牛/app/src/main/res/drawable-nodpi'

im = Image.open(src).convert('RGB')
crop = im.crop((29, 280, 136, 383))          # 牛头实际边界
side = max(crop.size)
# 补成正方形（居中），避免放大后变形
square = Image.new('RGB', (side, side), (255, 255, 255))
square.paste(crop, ((side - crop.width) // 2, (side - crop.height) // 2))

def make(size, margin_ratio):
    inner = int(size * (1 - margin_ratio * 2))
    big = square.resize((inner, inner), Image.LANCZOS)
    # 小图放大后线条会发虚，做一次轻锐化把边缘找回来
    big = big.filter(ImageFilter.UnsharpMask(radius=1.2, percent=110, threshold=2))
    canvas = Image.new('RGB', (size, size), (255, 255, 255))
    off = (size - inner) // 2
    canvas.paste(big, (off, off))
    return canvas

icon432 = make(432, 0.11)
icon432.save(out_dir + '/ic_launcher.png', 'PNG')
print('saved ic_launcher 432')

icon192 = make(192, 0.11)
icon192.save(out_dir + '/ic_doudi.png', 'PNG')
print('saved ic_doudi 192')

# 预览图，方便肉眼确认
preview = Image.new('RGB', (432 + 20 + 192, 432), (240, 240, 240))
preview.paste(icon432, (0, 0))
preview.paste(icon192, (452, 0))
preview.save(r'F:/牛模块/D牛/icon_preview.png')
print('preview saved')
