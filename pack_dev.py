import os, zipfile, time

src_root = r'F:/牛模块/D牛'
out_zip = r'F:/牛模块/抖牛开发版-源码-v1.39.1-20261203.zip'

# 只带工程必需的东西，截图/日志/编译产物一律不进包
include_dirs = ['app/src', 'libs', 'gradle']
include_files = [
    'app/build.gradle.kts',
    'build.gradle.kts',
    'settings.gradle.kts',
    'gradle.properties',
    'gradlew',
    'gradlew.bat',
    'snapshots',
]
skip_ext = ('.png', '.jpg', '.jpeg', '.webp', '.heic', '.log', '.mp4', '.apk', '.zip')

added = 0
with zipfile.ZipFile(out_zip, 'w', zipfile.ZIP_DEFLATED, compresslevel=6) as z:
    for d in include_dirs:
        base = os.path.join(src_root, d)
        if not os.path.isdir(base):
            continue
        for root, dirs, files in os.walk(base):
            dirs[:] = [x for x in dirs if x not in ('build', '.gradle', '.idea')]
            for f in files:
                if f.lower().endswith(skip_ext):
                    continue
                full = os.path.join(root, f)
                rel = os.path.relpath(full, src_root).replace('\\', '/')
                z.write(full, rel)
                added += 1
    for f in include_files:
        full = os.path.join(src_root, f)
        if os.path.isfile(full):
            z.write(full, f)
            added += 1
        elif os.path.isdir(full):
            for root, dirs, files in os.walk(full):
                for x in files:
                    if x.lower().endswith(skip_ext):
                        continue
                    p = os.path.join(root, x)
                    z.write(p, os.path.relpath(p, src_root).replace('\\', '/'))
                    added += 1

size = os.path.getsize(out_zip) / 1024.0 / 1024.0
print('files:', added, ' size: %.1f MB' % size)
