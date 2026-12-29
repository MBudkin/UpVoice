#!/usr/bin/env bash
# Собирает libmedia.so (FFmpeg только со звуком + native/media.c) в app/src/main/jniLibs. Запуск из Git Bash: tools/build-media.sh
# Нужен Android NDK. Исходники FFmpeg скачиваются сами в native/target, около 12 МБ.
set -euo pipefail
version=9.1
sha=1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433
root="$(cd "$(dirname "$0")/.." && pwd)"
sdk="${ANDROID_HOME:-$LOCALAPPDATA/Android/Sdk}"; sdk="$(cygpath -u "$sdk")"
ndk="$(ls -d "$sdk"/ndk/* | sort -V | tail -1)"
bin="$ndk/toolchains/llvm/prebuilt/windows-x86_64/bin"
work="$root/native/target/media"; mkdir -p "$work/tmp"
export TMPDIR="$work/tmp" # из Windows сюда приходит путь с обратными слешами, configure его не понимает
tar="$work/ffmpeg-$version.tar.xz"
[ -f "$tar" ] || curl -fL "https://ffmpeg.org/releases/ffmpeg-$version.tar.xz" -o "$tar"
echo "$sha  $tar" | sha256sum -c -

. "$root/tools/ffmpeg-parts.sh"

build() { # triple abi arch
  local dir="$work/$2"
  if [ ! -f "$dir/done-$sha" ]; then ffmpeg_libs "$@"; touch "$dir/done-$sha"; fi # FFmpeg пересобирается, только если удалить native/target
  cd "$dir"
  local out="$root/app/src/main/jniLibs/$2"; mkdir -p "$out"
  "$bin/clang.exe" --target="${1}28" -shared -O2 -Wall -Wextra -fvisibility=hidden -s \
    -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 -Wl,--no-undefined -Wl,-Bsymbolic -Wl,-soname,libmedia.so \
    -I. "$(cygpath -m "$root/native/media.c")" libavformat/libavformat.a libavcodec/libavcodec.a \
    libswresample/libswresample.a libavutil/libavutil.a -lm -o "$(cygpath -m "$out/libmedia.so")"
  ls -la "$out/libmedia.so"
}

ffmpeg_libs() {
  local dir="$work/$2" cc
  rm -rf "$dir"; mkdir -p "$dir"
  tar xf "$tar" -C "$dir" --strip-components=1
  cd "$dir" # пути относительные: make и clang здесь программы Windows
  cc="$(cygpath -m "$bin/clang.exe") --target=${1}28"
  ./configure --enable-cross-compile --target-os=android --arch="$3" --cc="$cc" --ld="$cc" --host-cc="$cc" --ar="$(cygpath -m "$bin/llvm-ar.exe")" \
    --nm="$(cygpath -m "$bin/llvm-nm.exe")" --ranlib="$(cygpath -m "$bin/llvm-ranlib.exe")" --strip="$(cygpath -m "$bin/llvm-strip.exe")" \
    --enable-pic --disable-x86asm "${parts[@]}" > configure.log
  "$ndk/prebuilt/windows-x86_64/bin/make.exe" -j"${JOBS:-4}" libavformat/libavformat.a libavcodec/libavcodec.a \
    libswresample/libswresample.a libavutil/libavutil.a > make.log 2>&1 || { tail -30 make.log; exit 1; }
}

if [ $# -gt 0 ]; then build "$@"; else
  build aarch64-linux-android arm64-v8a aarch64
  build x86_64-linux-android x86_64 x86_64
fi
