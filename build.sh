#!/usr/bin/env sh
# Build the exploit and runtime helpers for arm64 Android.
#   NDK=/path/to/android-ndk ./build.sh
# HOST defaults to linux-x86_64; set HOST=darwin-x86_64 on macOS.
set -eu

: "${NDK:?set NDK to your Android NDK root}"
HOST=${HOST:-linux-x86_64}
TC="$NDK/toolchains/llvm/prebuilt/$HOST"
CC="$TC/bin/aarch64-linux-android34-clang"
[ -x "$CC" ] || { echo "missing $CC" >&2; exit 1; }

mkdir -p bin
"$CC" -static -O2 -Wall -pthread -DTARGET_EUREKA  -o bin/Lantern-3  timer_clean.c
"$CC" -static -O2 -Wall -pthread -DTARGET_PANTHER -o bin/Lantern-3s timer_clean.c
# Legacy name: the Quest 3 binary, now device/build-gated.
cp bin/Lantern-3 bin/timer
"$CC" -static -O2 -Wall           -o bin/submount tools/submount.c
"$CC" -static -O2 -Wall           -o bin/asuid    tools/asuid.c
"$CC" -static -O2 -Wall           -o bin/fixdir   tools/fixdir.c

# Stage the freshly built binaries as APK assets.  `timer` is intentionally
# not copied: RootSession pushes the selected Lantern binary under that name.
ASSETS=Rootbeer/app/src/main/assets/payload
mkdir -p "$ASSETS"
for f in Lantern-3 Lantern-3s submount asuid fixdir rb_daemon rb_su librootbeer_su.so; do
  cp "bin/$f" "$ASSETS/$f"
done
rm -f "$ASSETS/timer"

echo "built: bin/Lantern-3 bin/Lantern-3s bin/timer bin/submount bin/asuid bin/fixdir"
echo "staged: $ASSETS"
