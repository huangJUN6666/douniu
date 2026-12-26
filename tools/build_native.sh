#!/usr/bin/env bash
# 重新编译 libdouniu_core.so（arm64-v8a / armeabi-v7a / x86_64）
# 依赖：D:/AndroidStudio/Sdk/ndk/28.2.13676358
# 用法：bash tools/build_native.sh
set -e
cd "$(dirname "$0")/.."
NDK=/d/AndroidStudio/Sdk/ndk/28.2.13676358
BIN="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin"
FLAGS="-O2 -fPIC -fvisibility=hidden -Wall -Wextra -Wno-unused-const-variable"
for abi in arm64-v8a:aarch64-linux-android26-clang armeabi-v7a:armv7a-linux-androideabi26-clang x86_64:x86_64-linux-android26-clang; do
  dir=${abi%%:*}
  cc=${abi#*:}
  mkdir -p "app/src/main/jniLibs/$dir"
  "$BIN/$cc" $FLAGS -shared -o "app/src/main/jniLibs/$dir/libdouniu_core.so" app/src/main/cpp/douniu_core.c
  "$BIN/llvm-strip" --strip-unneeded "app/src/main/jniLibs/$dir/libdouniu_core.so"
  echo "$dir ok $(stat -c%s "app/src/main/jniLibs/$dir/libdouniu_core.so")"
done
# 自测可执行文件（推到手机/模拟器 /data/local/tmp 运行，返回 0 表示内置向量自检通过）
"$BIN/aarch64-linux-android26-clang" -O2 -Wno-unused-function -Wno-unused-const-variable -o tools/dn_test_arm64 app/src/main/cpp/dn_test.c
"$BIN/x86_64-linux-android26-clang" -O2 -Wno-unused-function -Wno-unused-const-variable -o tools/dn_test_x86_64 app/src/main/cpp/dn_test.c
echo "native build done"
