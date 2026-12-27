#!/usr/bin/env bash
# Cross-compiles the Valhalla routing runtime, protobuf-lite and Boost headers into static libraries for each Android ABI.
# Usage: offline-valhalla/native/build-android-deps.sh [abi ...]   (defaults to every ABI in versions.properties)
# Env: ANDROID_HOME (required), RIDEHUD_VALHALLA_WORK_DIR, RIDEHUD_VALHALLA_PREBUILT_DIR, JOBS.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

die() {
  echo "build-android-deps: $*" >&2
  exit 1
}

prop() {
  local value
  value="$(grep -E "^$1=" "$here/versions.properties" | head -n 1 | cut -d= -f2-)"
  [[ -n "$value" ]] || die "versions.properties has no $1"
  printf '%s' "$value"
}

sha256() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | cut -d' ' -f1
  else
    shasum -a 256 "$1" | cut -d' ' -f1
  fi
}

fetch() {
  local url="$1" expected="$2" dest="$3" actual
  if [[ -f "$dest" && "$(sha256 "$dest")" == "$expected" ]]; then
    return 0
  fi
  echo "Downloading $url"
  curl -fsSL --retry 3 -o "$dest.part" "$url"
  actual="$(sha256 "$dest.part")"
  if [[ "$actual" != "$expected" ]]; then
    rm -f "$dest.part"
    die "checksum mismatch for $url (got $actual, want $expected)"
  fi
  mv "$dest.part" "$dest"
}

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
[[ -n "$sdk" && -d "$sdk" ]] || die "set ANDROID_HOME to the Android SDK"
ndk_version="$(prop ndkVersion)"
cmake_version="$(prop cmakeVersion)"
ndk="$sdk/ndk/$ndk_version"
cmake="$sdk/cmake/$cmake_version/bin/cmake"
ninja="$sdk/cmake/$cmake_version/bin/ninja"
if [[ ! -f "$ndk/build/cmake/android.toolchain.cmake" || ! -x "$cmake" ]]; then
  die "install the pinned toolchain first: sdkmanager \"ndk;$ndk_version\" \"cmake;$cmake_version\""
fi
for tool in git curl tar make awk pkg-config; do
  command -v "$tool" >/dev/null 2>&1 || die "missing host tool: $tool"
done

work="${RIDEHUD_VALHALLA_WORK_DIR:-$here/.work}"
out="${RIDEHUD_VALHALLA_PREBUILT_DIR:-$here/prebuilt}"
jobs="${JOBS:-$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)}"
platform="$(prop androidPlatform)"
if (($# > 0)); then
  abis=("$@")
else
  IFS=',' read -r -a abis <<<"$(prop abis)"
fi
mkdir -p "$work/downloads" "$work/src" "$work/build" "$out"

protobuf_src="$work/src/protobuf-$(prop protobufVersion)"
if [[ ! -f "$protobuf_src/CMakeLists.txt" ]]; then
  fetch "$(prop protobufUrl)" "$(prop protobufSha256)" "$work/downloads/protobuf-$(prop protobufVersion).tar.gz"
  rm -rf "$protobuf_src.tmp" && mkdir -p "$protobuf_src.tmp"
  tar -xzf "$work/downloads/protobuf-$(prop protobufVersion).tar.gz" -C "$protobuf_src.tmp" --strip-components=1
  mv "$protobuf_src.tmp" "$protobuf_src"
fi

boost_src="$work/src/boost-$(prop boostVersion)"
if [[ ! -f "$boost_src/boost/version.hpp" ]]; then
  fetch "$(prop boostUrl)" "$(prop boostSha256)" "$work/downloads/boost-$(prop boostVersion).tar.xz"
  rm -rf "$boost_src.tmp" && mkdir -p "$boost_src.tmp"
  # Valhalla only uses header-only Boost libraries, so the headers are all that is unpacked.
  tar -xJf "$work/downloads/boost-$(prop boostVersion).tar.xz" -C "$boost_src.tmp" --strip-components=1 "boost-$(prop boostVersion)/boost"
  mv "$boost_src.tmp" "$boost_src"
fi

valhalla_src="$work/src/valhalla-$(prop valhallaVersion)"
if [[ ! -f "$valhalla_src/.ridehud-ready" ]]; then
  rm -rf "$valhalla_src"
  git clone --quiet --depth 1 --branch "$(prop valhallaVersion)" "$(prop valhallaRepo)" "$valhalla_src"
  commit="$(git -C "$valhalla_src" rev-parse HEAD)"
  [[ "$commit" == "$(prop valhallaCommit)" ]] || die "valhalla tag $(prop valhallaVersion) is $commit, expected $(prop valhallaCommit)"
  IFS=',' read -r -a submodules <<<"$(prop valhallaSubmodules)"
  git -C "$valhalla_src" -c advice.detachedHead=false submodule --quiet update --init --depth 1 -- "${submodules[@]}"
  shopt -s nullglob
  for patch in "$here"/patches/valhalla/*.patch; do
    echo "Applying $(basename "$patch")"
    git -C "$valhalla_src" apply "$patch"
  done
  shopt -u nullglob
  touch "$valhalla_src/.ridehud-ready"
fi

host="$work/host"
if [[ ! -x "$host/bin/protoc" ]]; then
  echo "Building host protoc $(prop protobufVersion)"
  "$cmake" -S "$protobuf_src" -B "$work/build/host-protobuf" -G Ninja -DCMAKE_MAKE_PROGRAM="$ninja" \
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$host" \
    -Dprotobuf_BUILD_TESTS=OFF -Dprotobuf_BUILD_SHARED_LIBS=OFF -Dprotobuf_WITH_ZLIB=OFF >/dev/null
  "$cmake" --build "$work/build/host-protobuf" --target install -j "$jobs" >/dev/null
fi

c_flags="-ffunction-sections -fdata-sections -fvisibility=hidden"
cxx_flags="$c_flags -fvisibility-inlines-hidden"
toolchain_args() {
  local abi="$1"
  printf '%s\n' \
    -G Ninja \
    "-DCMAKE_MAKE_PROGRAM=$ninja" \
    "-DCMAKE_TOOLCHAIN_FILE=$ndk/build/cmake/android.toolchain.cmake" \
    "-DANDROID_ABI=$abi" \
    "-DANDROID_PLATFORM=android-$platform" \
    -DANDROID_STL=c++_static \
    -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
    "-DCMAKE_C_FLAGS=$c_flags" \
    "-DCMAKE_CXX_FLAGS=$cxx_flags" \
    "-DCMAKE_C_FLAGS_RELEASE=-O2 -DNDEBUG -g0" \
    "-DCMAKE_CXX_FLAGS_RELEASE=-O2 -DNDEBUG -g0"
}

for abi in "${abis[@]}"; do
  echo "== $abi"
  build="$work/build/$abi"
  prefix="$work/install/$abi"
  mapfile_args=()
  while IFS= read -r arg; do mapfile_args+=("$arg"); done < <(toolchain_args "$abi")

  echo "Building protobuf-lite $(prop protobufVersion)"
  "$cmake" -S "$protobuf_src" -B "$build/protobuf" "${mapfile_args[@]}" \
    -DCMAKE_INSTALL_PREFIX="$prefix" \
    -Dprotobuf_BUILD_TESTS=OFF -Dprotobuf_BUILD_PROTOC_BINARIES=OFF -Dprotobuf_BUILD_LIBPROTOC=OFF \
    -Dprotobuf_BUILD_SHARED_LIBS=OFF -Dprotobuf_WITH_ZLIB=OFF >/dev/null
  "$cmake" --build "$build/protobuf" --target install -j "$jobs" >/dev/null

  # Valhalla finds zlib through pkg-config; the NDK sysroot provides libz, so the .pc only names it.
  mkdir -p "$prefix/lib/pkgconfig"
  printf 'Name: zlib\nDescription: zlib from the Android NDK sysroot\nVersion: 1.3\nLibs: -lz\nCflags:\n' >"$prefix/lib/pkgconfig/zlib.pc"

  echo "Building valhalla $(prop valhallaVersion)"
  PKG_CONFIG_LIBDIR="$prefix/lib/pkgconfig" PKG_CONFIG_PATH="" "$cmake" -S "$valhalla_src" -B "$build/valhalla" "${mapfile_args[@]}" \
    -DCMAKE_INSTALL_PREFIX="$prefix" \
    -DCMAKE_FIND_ROOT_PATH="$prefix" \
    -DCMAKE_PROJECT_INCLUDE="$here/cmake/host-protoc.cmake" \
    -DRIDEHUD_HOST_PROTOC="$host/bin/protoc" \
    -DProtobuf_DIR="$prefix/lib/cmake/protobuf" \
    -DBoost_INCLUDE_DIR="$boost_src" -DBoost_NO_SYSTEM_PATHS=ON -DBoost_NO_BOOST_CMAKE=ON \
    -DBUILD_SHARED_LIBS=OFF \
    -DENABLE_TOOLS=OFF -DENABLE_DATA_TOOLS=OFF -DENABLE_SERVICES=OFF -DENABLE_HTTP=OFF \
    -DENABLE_PYTHON_BINDINGS=OFF -DENABLE_NODE_BINDINGS=OFF -DENABLE_TESTS=OFF -DENABLE_CCACHE=OFF \
    -DENABLE_GEOTIFF=OFF -DENABLE_LZ4=OFF -DENABLE_SINGLE_FILES_WERROR=OFF -DENABLE_COMPILER_WARNINGS=OFF \
    -DLOGGING_LEVEL=WARN >/dev/null
  "$cmake" --build "$build/valhalla" --target install -j "$jobs"

  staged="$out/$abi.tmp"
  rm -rf "$staged" && mkdir -p "$staged/lib"
  cp "$prefix/lib/libvalhalla.a" "$prefix/lib/libprotobuf-lite.a" "$staged/lib/"
  cp -R "$prefix/include" "$staged/include"
  {
    echo "abi=$abi"
    echo "valhallaVersion=$(prop valhallaVersion)"
    echo "valhallaCommit=$(prop valhallaCommit)"
    echo "protobufVersion=$(prop protobufVersion)"
    echo "boostVersion=$(prop boostVersion)"
    echo "ndkVersion=$ndk_version"
    echo "androidPlatform=$platform"
  } >"$staged/build-info.properties"
  rm -rf "${out:?}/$abi" && mv "$staged" "$out/$abi"
done

if [[ ! -f "$out/boost/boost/version.hpp" ]]; then
  rm -rf "$out/boost.tmp" && mkdir -p "$out/boost.tmp"
  cp -R "$boost_src/boost" "$out/boost.tmp/boost"
  rm -rf "$out/boost" && mv "$out/boost.tmp" "$out/boost"
fi

echo "Prebuilt static libraries are in $out"
