#!/usr/bin/env bash
# Regenerates src/main/resources/.../valhalla-defaults.json from the pinned Valhalla source; run after build-android-deps.sh when valhallaVersion changes.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
version="$(grep -E '^valhallaVersion=' "$here/versions.properties" | cut -d= -f2-)"
work="${RIDEHUD_VALHALLA_WORK_DIR:-$here/.work}"
script="$work/src/valhalla-$version/scripts/valhalla_build_config"
[[ -f "$script" ]] || { echo "missing $script; run build-android-deps.sh first" >&2; exit 1; }

out="$here/../src/main/resources/net/techbuz/ridehud/offline/valhalla/valhalla-defaults.json"
# -I keeps Python from importing modules out of the downloaded source tree.
(cd "$here" && python3 -I "$script") >"$out.part"
mv "$out.part" "$out"
echo "Wrote $out (Valhalla $version defaults)"
