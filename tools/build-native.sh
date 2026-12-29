#!/usr/bin/env bash
# Собирает libupvoice.so (tinyasr + JNI) в app/src/main/jniLibs. Запуск из Git Bash: tools/build-native.sh
# Нужны rustup с целями aarch64-linux-android, x86_64-linux-android и Android NDK.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
sdk="${ANDROID_HOME:-$LOCALAPPDATA/Android/Sdk}"; sdk="$(cygpath -u "$sdk")"
ndk="$(ls -d "$sdk"/ndk/* | sort -V | tail -1)/toolchains/llvm/prebuilt/windows-x86_64/bin"
cargo="$(command -v cargo || echo "$HOME/.cargo/bin/cargo")"
export CARGO_TARGET_DIR="$root/native/target"
build() { # triple abi
  # staticlib линкует не cargo, а clang ниже: компоновщик NDK для rustc не нужен
  "$cargo" rustc --manifest-path "$root/native/tinyasr/Cargo.toml" --lib --release --features c-api \
    --crate-type staticlib --target "$1"
  out="$root/app/src/main/jniLibs/$2"; mkdir -p "$out"
  "$ndk/clang.exe" --target="${1}28" -shared -O2 -Wall -Wextra -fvisibility=hidden -s \
    -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 -Wl,--no-undefined -Wl,-soname,libupvoice.so \
    -I"$root/native/tinyasr/include" "$root/native/glue.c" "$CARGO_TARGET_DIR/$1/release/libtinyasr.a" \
    -ldl -lm -o "$out/libupvoice.so"
  ls -la "$out/libupvoice.so"
}
build aarch64-linux-android arm64-v8a
build x86_64-linux-android x86_64   # для эмулятора; в release-APK не входит
