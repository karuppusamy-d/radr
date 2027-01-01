#!/usr/bin/env bash
# Exercise the APK warning policy with real ELF files and a compressed, zip-aligned archive.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
ndk="$(grep '^ndkVersion=' "$here/versions.properties" | cut -d= -f2-)"
bin=("$sdk/ndk/$ndk"/toolchains/llvm/prebuilt/*/bin)
scratch="$(mktemp -d)"
trap 'rm -rf "$scratch"' EXIT
cd "$scratch"

build_so() {
  mkdir -p "lib/$1"
  echo 'int answer(void) { return 42; }' | "$bin/clang" --target="$2" -x c - -shared -nostdlib \
    -Wl,-z,max-page-size=4096 -o "lib/$1/$3.so"
}

expect_failure() {
  if "$here/check-16kb-alignment.sh" "$@" >result 2>&1; then
    echo "Unexpected success for $*" >&2
    exit 1
  fi
  grep -q '^FAIL ' result
}

build_so armeabi-v7a armv7a-linux-androideabi25 libferrostar
build_so x86 i686-linux-android25 libmaplibre
zip -qr legacy.apk lib
"$here/check-16kb-alignment.sh" legacy.apk >result || { cat result; exit 1; }
test "$(grep -c '^WARN .*2\*\*12' result)" -eq 2
cp legacy.apk strict.aar
expect_failure strict.aar

build_so armeabi-v7a armv7a-linux-androideabi25 libridehud_valhalla
zip -q routing.apk lib/armeabi-v7a/libridehud_valhalla.so
expect_failure routing.apk
build_so arm64-v8a aarch64-linux-android25 libferrostar
zip -q arm64.apk lib/arm64-v8a/libferrostar.so
expect_failure arm64.apk
echo "Alignment checks passed"
