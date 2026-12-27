#!/usr/bin/env bash
# Rebuild the Android smoke fixture with uv, Docker and zstd. Keep the tar SHA-256 in ValhallaNativeSmokeTest in sync.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
version="$(grep '^valhallaVersion=' "$here/versions.properties" | cut -d= -f2)"
out="$here/../src/androidTest/assets/smoke"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
cd "$work"

# Valhalla only enables the PBF reader in this image. Keep the tiny source graph in readable OSM XML.
uv run --no-project --python 3.12 --with osmium==4.2.0 python - <<'PY'
from xml.etree.ElementTree import Element, SubElement, ElementTree

import osmium

osm = Element("osm", version="0.6", generator="ridehud")
points = [
    (13.052, 80.253), (13.050, 80.253), (13.050, 80.275), (13.050, 80.279),
    (13.048, 80.255), (13.048, 80.273),
    (13.050, 80.283), (13.054, 80.283), (13.054, 80.279), (13.058, 80.279),
    (13.058, 80.287),
]
for i, (lat, lon) in enumerate(points, 1):
    SubElement(osm, "node", id=str(i), version="1", lat=str(lat), lon=str(lon))

def way(i, nodes, name, highway="residential", **tags):
    w = SubElement(osm, "way", id=str(i), version="1")
    for node in nodes:
        SubElement(w, "nd", ref=str(node))
    for key, value in dict(name=name, highway=highway, **tags).items():
        SubElement(w, "tag", k=key, v=value)

way(1, [1, 2], "West Road")
way(2, [2, 3], "Coast Expressway", "motorway", oneway="yes", maxspeed="100")
way(3, [2, 5, 6, 3], "Garden Road", "secondary", maxspeed="65")
way(4, [3, 4], "East Road")
way(5, [4, 9, 10], "Temple Street")
way(6, [4, 7], "Market Road")
way(7, [7, 8, 9], "Market Loop")
way(8, [10, 11], "Orchard Track", "track", surface="unpaved", bicycle="yes", motorcycle="yes")

# Eastbound riders must go around the block to enter Temple Street.
rel = SubElement(osm, "relation", id="1", version="1")
for kind, ref, role in [("way", "4", "from"), ("node", "4", "via"), ("way", "5", "to")]:
    SubElement(rel, "member", type=kind, ref=ref, role=role)
SubElement(rel, "tag", k="type", v="restriction")
SubElement(rel, "tag", k="restriction", v="no_left_turn")
ElementTree(osm).write("smoke.osm")
with osmium.SimpleWriter("smoke.osm.pbf") as writer:
    for entity in osmium.FileProcessor("smoke.osm"):
        writer.add(entity)
PY

docker run --rm -i --network none -w /smoke --entrypoint sh "ghcr.io/valhalla/valhalla:$version" -ec '
    cat > smoke.osm.pbf
    valhalla_build_config --mjolnir-tile-dir /smoke/tiles --mjolnir-tile-extract /smoke/valhalla_tiles.tar > config.json
    valhalla_build_tiles -j 1 -c config.json smoke.osm.pbf >&2
    find tiles -name "*.gph" -exec touch -d @0 {} +
    valhalla_build_extract -c config.json >&2
    cat valhalla_tiles.tar
' < smoke.osm.pbf > valhalla_tiles.tar

# The index contains byte offsets, so normalize its timestamp without repacking the tar.
python3 - <<'PY'
import tarfile
with open("valhalla_tiles.tar", "r+b") as tar:
    index = tarfile.TarInfo.frombuf(tar.read(512), "ascii", "strict")
    assert index.name == "index.bin"
    index.mtime = 0
    tar.seek(0)
    tar.write(index.tobuf())
PY

mkdir -p "$out"
zstd -q -f -19 valhalla_tiles.tar -o "$out/valhalla_tiles.tar.zst"
shasum -a 256 valhalla_tiles.tar
wc -c "$out/valhalla_tiles.tar.zst"
