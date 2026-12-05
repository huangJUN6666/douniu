from PIL import Image, ImageFilter, ImageDraw

src = r'C:\Users\Administrator\.workbuddy\clipboard-images\clipboard-2026-12-03T12-49-33-181Z-e775df02.jpg'
out_dir = r'F:/牛模块/D牛/app/src/main/res/drawable-nodpi'

im = Image.open(src).convert('RGB')
crop = im.crop((29, 280, 136, 383))
side = max(crop.size)
square = Image.new('RGB', (side, side), (255, 255, 255))
square.paste(crop, ((side - crop.width) // 2, (side - crop.height) // 2))


def render(size, radius_ratio, margin_ratio=0.11):
    """白底 + 圆角 + 居中牛头。"""
    inner = int(size * (1 - margin_ratio * 2))
    big = square.resize((inner, inner), Image.LANCZOS)
    big = big.filter(ImageFilter.UnsharpMask(radius=1.2, percent=110, threshold=2))

    icon = Image.new('RGBA', (size, size), (0, 0, 0, 0))
    off = (size - inner) // 2
    icon.paste(big, (off, off))

    # 圆角遮罩：四角切掉
    mask = Image.new('L', (size, size), 0)
    draw = ImageDraw.Draw(mask)
    draw.rounded_rectangle([0, 0, size - 1, size - 1],
                           radius=int(size * radius_ratio), fill=255)
    icon.putalpha(mask)
    return icon


launcher = render(432, 0.22)
launcher.save(out_dir + '/ic_launcher.png', 'PNG')

doudi = render(192, 0.22)
doudi.save(out_dir + '/ic_doudi.png', 'PNG')

# 预览：左方角（旧）右圆角（新），放在深色和浅色两种底色上
square_icon = render(432, 0.0)
preview = Image.new('RGB', (900, 460), (250, 250, 250))
preview.paste(square_icon, (10, 14), square_icon)
preview.paste(launcher, (460, 14), launcher)
# 深色背景测试（圆角图标在深色桌面的观感）
dark = Image.new('RGB', (432, 432), (32, 32, 36))
dark.paste(launcher, (0, 0), launcher)
preview.paste(dark, (10, 14), None)
preview.save(r'F:/牛模块/D牛/icon_round.png')
print('ok')
