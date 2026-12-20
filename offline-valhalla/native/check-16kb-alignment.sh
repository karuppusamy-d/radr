#!/usr/bin/env bash
# Check ELF segments and APK zip alignment. Only the existing 32-bit Ferrostar and MapLibre APK entries may use 4 KB pages.
# Usage: offline-valhalla/native/check-16kb-alignment.sh <file.so|file.aar|file.apk|dir> ...   Env: ANDROID_HOME (required).
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
[[ -n "$sdk" && -d "$sdk" ]] || { echo "set ANDROID_HOME to the Android SDK" >&2; exit 2; }
ndk_version="$(grep -E '^ndkVersion=' "$here/versions.properties" | cut -d= -f2-)"
readelf="$(ls "$sdk/ndk/$ndk_version"/toolchains/llvm/prebuilt/*/bin/llvm-readelf 2>/dev/null | head -n 1)"
[[ -x "$readelf" ]] || { echo "llvm-readelf not found in NDK $ndk_version" >&2; exit 2; }
zipalign="$(ls -d "$sdk"/build-tools/*/zipalign 2>/dev/null | sort -V | tail -n 1)"

(($# > 0)) || { echo "usage: $0 <file.so|file.aar|file.apk|dir> ..." >&2; exit 2; }

scratch="$(mktemp -d)"
trap 'rm -rf "$scratch"' EXIT
failures=0
checked=0

check_so() {
  local so="$1" label="$2" aligns min_shift=99 align shift
  aligns="$("$readelf" -lW "$so" | awk '$1 == "LOAD" { print $NF }')"
  if [[ -z "$aligns" ]]; then
    echo "FAIL  $label (no PT_LOAD segments)"
    failures=$((failures + 1))
    return
  fi
  for align in $aligns; do
    shift=0
    align=$((align))
    while ((align > 1)); do
      align=$((align >> 1))
      shift=$((shift + 1))
    done
    ((shift < min_shift)) && min_shift=$shift
  done
  checked=$((checked + 1))
  if ((min_shift == 12)); then
    case "$label" in
      *.apk:lib/armeabi-v7a/libferrostar.so | *.apk:lib/armeabi-v7a/libmaplibre.so | \
      *.apk:lib/x86/libferrostar.so | *.apk:lib/x86/libmaplibre.so)
        printf 'WARN  %-70s 2**%d (legacy 32-bit APK dependency)\n' "$label" "$min_shift"
        return 0
        ;;
    esac
  fi
  if ((min_shift >= 14)); then
    printf 'OK    %-70s 2**%d  %s bytes\n' "$label" "$min_shift" "$(wc -c <"$so" | tr -d ' ')"
  else
    printf 'FAIL  %-70s 2**%d (needs 2**14)\n' "$label" "$min_shift"
    failures=$((failures + 1))
  fi
}

check_archive() {
  local archive="$1" dest so
  dest="$scratch/$(basename "$archive").$RANDOM"
  mkdir -p "$dest"
  unzip -q -o "$archive" '*.so' -d "$dest" 2>/dev/null || true
  while IFS= read -r so; do
    check_so "$so" "$(basename "$archive"):${so#"$dest"/}"
  done < <(find "$dest" -name '*.so' -type f | sort)
  if [[ "$archive" == *.apk ]]; then
    if [[ -x "$zipalign" ]]; then
      if "$zipalign" -c -P 16 4 "$archive" >/dev/null; then
        echo "OK    $(basename "$archive"): zipalign -c -P 16 4"
      else
        echo "FAIL  $(basename "$archive"): zipalign -c -P 16 4"
        failures=$((failures + 1))
      fi
    else
      echo "WARN  zipalign not found under $sdk/build-tools; APK zip alignment not checked"
    fi
  fi
}

for target in "$@"; do
  if [[ -d "$target" ]]; then
    while IFS= read -r file; do
      case "$file" in
        *.so) check_so "$file" "${file#"$target"/}" ;;
        *.aar | *.apk) check_archive "$file" ;;
      esac
    done < <(find "$target" -type f \( -name '*.so' -o -name '*.aar' -o -name '*.apk' \) | sort)
  else
    case "$target" in
      *.so) check_so "$target" "$target" ;;
      *.aar | *.apk) check_archive "$target" ;;
      *) echo "skipping $target (not .so, .aar or .apk)" >&2 ;;
    esac
  fi
done

echo "Checked $checked shared libraries, $failures failure(s)."
((checked > 0)) || { echo "No shared libraries found." >&2; exit 1; }
((failures == 0))
