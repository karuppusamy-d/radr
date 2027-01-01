"""Source stage: fetch the OSM extract, read its snapshot time, and clip it to the region."""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import time
import urllib.parse
from xml.sax.saxutils import quoteattr
from dataclasses import dataclass, field
from pathlib import Path

from ridehud_region_builder.common import BBox, PipelineError, log, require_tools, run, sha256_file

# Simplifying after a multi-km buffer keeps osmium extract fast without visibly moving the clip edge.
SIMPLIFY_M = 100.0
MAX_BUFFER_KM = 50.0
# Synthetic admin objects use ids far above real OSM ids so they never collide with the region's data.
SYNTHETIC_ID_BASE = 8_000_000_000_000
# A failed freshness check may reuse an extract this young; older ones could publish weeks-old data unnoticed.
CACHED_EXTRACT_MAX_AGE_S = 2 * 24 * 3600


@dataclass
class SourceResult:
    pbf: Path
    source_pbf: Path
    source_url: str | None
    source_sha256: str
    source_bytes: int
    osm_timestamp: str
    bbox: BBox
    clip_geojson: Path | None
    clip: dict = field(default_factory=dict)
    extra: list[dict] = field(default_factory=list)
    admin_fallback: Path | None = None

    def manifest_source(self) -> dict:
        doc = {"sha256": self.source_sha256, "bytes": self.source_bytes, "clip": self.clip or {"mode": "none"}}
        if self.source_url:
            doc["url"] = self.source_url
        if self.extra:
            doc["extra"] = [dict(e) for e in self.extra]
        return doc


def prepare_source(region: dict, *, cache_dir: Path, work_dir: Path,
                   pbf_override: Path | list[Path] | None = None, refresh: bool = True) -> SourceResult:
    require_tools(["osmium"])
    work_dir.mkdir(parents=True, exist_ok=True)
    spec = region.get("source") or {}
    urls = [spec["url"], *spec.get("extra_urls", [])] if spec.get("url") else []
    if pbf_override:
        sources = [pbf_override] if isinstance(pbf_override, Path) else list(pbf_override)
        for pbf in sources:
            if not pbf.is_file():
                raise PipelineError(f"--pbf {pbf} does not exist")
        urls = []
    elif urls:
        sources = [download_pbf(u, cache_dir / "pbf", refresh=refresh) for u in urls]
    else:
        raise PipelineError(f"region {region.get('region_id')} has no source.url and no --pbf was given")

    osm_timestamp = common_osm_timestamp(sources)
    digests = [{"sha256": sha256_file(pbf), "bytes": pbf.stat().st_size} for pbf in sources]
    for entry, url in zip(digests, urls):
        entry["url"] = url
    clip_spec = region.get("clip") or {}

    if "iso3166_2" in clip_spec:
        polygon = boundary_polygon(sources, clip_spec["iso3166_2"], work_dir,
                                   buffer_km=float(clip_spec.get("buffer_km", 0)),
                                   fill_holes=bool(clip_spec.get("fill_holes", False)))
        clip_geojson = write_clip_geojson(polygon, work_dir / "clip.geojson")
        bbox = round_bbox(polygon.bounds)
        pbf = extract_all(sources, work_dir, polygon_path=clip_geojson, osm_timestamp=osm_timestamp)
        clip = {"mode": "iso3166_2", "codes": list(clip_spec["iso3166_2"]),
                "buffer_km": float(clip_spec.get("buffer_km", 0)), "fill_holes": bool(clip_spec.get("fill_holes", False))}
    elif "bbox" in clip_spec:
        bbox = validate_bbox(clip_spec["bbox"])
        from shapely.geometry import box
        clip_geojson = write_clip_geojson(box(*bbox), work_dir / "clip.geojson")
        pbf = extract_all(sources, work_dir, bbox=bbox, osm_timestamp=osm_timestamp)
        clip = {"mode": "bbox", "bbox": list(bbox)}
    else:
        boxes = [read_bbox(s) for s in sources]
        bbox = (min(b[0] for b in boxes), min(b[1] for b in boxes), max(b[2] for b in boxes), max(b[3] for b in boxes))
        clip_geojson = None
        pbf = sources[0] if len(sources) == 1 else merge(sources, work_dir / "region.osm.pbf", osm_timestamp)
        clip = {"mode": "none"}

    admin_fallback = None
    if region.get("country_code"):
        from shapely.geometry import box
        area = country_area(pbf, polygon if "iso3166_2" in clip_spec else box(*bbox), region["country_code"], work_dir)
        admin_fallback = write_admin_fallback(area, country_tags(sources, region["country_code"], work_dir),
                                              work_dir / "admin-fallback.osm.pbf")

    log(f"source ready: {pbf} bbox={list(bbox)} osm_timestamp={osm_timestamp}")
    primary = digests[0]
    return SourceResult(pbf=pbf, source_pbf=sources[0], source_url=primary.get("url"), source_sha256=primary["sha256"],
                        source_bytes=primary["bytes"], osm_timestamp=osm_timestamp, bbox=bbox,
                        clip_geojson=clip_geojson, clip=clip, extra=digests[1:], admin_fallback=admin_fallback)


def common_osm_timestamp(sources: list[Path]) -> str:
    stamps = {pbf: read_osm_timestamp(pbf) for pbf in sources}
    # Extracts from different snapshots hold different versions of shared objects, which merge would both keep.
    if len(set(stamps.values())) > 1:
        detail = ", ".join(f"{p.name}={t}" for p, t in stamps.items())
        raise PipelineError(f"source extracts come from different OSM snapshots ({detail}); rerun to refetch them")
    return next(iter(stamps.values()))


def download_pbf(url: str, dest_dir: Path, *, refresh: bool = True, retries: int = 5) -> Path:
    parsed = urllib.parse.urlparse(url)
    if parsed.scheme != "https" or not parsed.path.endswith(".osm.pbf"):
        raise PipelineError(f"source url must be an https .osm.pbf URL: {url}")
    dest_dir.mkdir(parents=True, exist_ok=True)
    dest = dest_dir / Path(parsed.path).name
    if not refresh:
        if not dest.is_file():
            raise PipelineError(f"no cached extract {dest}; run fetch-extracts first")
        return dest
    part = dest.with_name(dest.name + ".part")
    # A 304 leaves the output untouched, including any partial file from a failed attempt.
    part.unlink(missing_ok=True)
    # -z refetches only when the server copy is newer, so regions sharing a zone extract download it once.
    # Geofabrik briefly 404s while it swaps in a new daily extract, and plain --retry skips 4xx responses.
    cmd = ["curl", "-fsSL", "--retry", str(retries), "--retry-delay", "10", "--retry-all-errors", "-R", "-o", str(part)]
    if dest.exists():
        cmd += ["-z", str(dest)]
    try:
        run(cmd + [url])
    except PipelineError as exc:
        if not cached_extract_is_recent(dest):
            raise
        part.unlink(missing_ok=True)
        log(f"warning: could not check {url} for a newer extract, using the cached {dest.name}: {exc}")
        return dest
    if part.exists() and part.stat().st_size > 0:
        verify_geofabrik_md5(url, part)
        part.replace(dest)
    elif not dest.exists():
        raise PipelineError(f"download produced no file: {url}")
    part.unlink(missing_ok=True)
    return dest


def cached_extract_is_recent(path: Path) -> bool:
    # curl -R sets mtime to the server's Last-Modified, so this bounds the age of the data, not of the download.
    return path.is_file() and time.time() - path.stat().st_mtime < CACHED_EXTRACT_MAX_AGE_S


def verify_geofabrik_md5(url: str, path: Path) -> None:
    if "download.geofabrik.de" not in url:
        return
    result = run(["curl", "-fsSL", "--retry", "3", url + ".md5"], capture=True, check=False)
    if result.returncode != 0 or not result.stdout.strip():
        log(f"warning: no md5 published for {url}; skipping checksum")
        return
    expected = result.stdout.split()[0].lower()
    digest = hashlib.md5()
    with path.open("rb") as fh:
        while block := fh.read(4 * 1024 * 1024):
            digest.update(block)
    if digest.hexdigest() != expected:
        raise PipelineError(f"md5 mismatch for {url}: got {digest.hexdigest()}, want {expected}")


def read_osm_timestamp(pbf: Path) -> str:
    for key in ("header.option.osmosis_replication_timestamp", "header.option.timestamp"):
        value = run(["osmium", "fileinfo", "-g", key, str(pbf)], capture=True, check=False).stdout.strip()
        if value:
            return value
    # Hand-made extracts carry no header time; the newest object is the honest snapshot time.
    value = run(["osmium", "fileinfo", "-e", "-g", "data.timestamp.last", str(pbf)], capture=True).stdout.strip()
    if not value:
        raise PipelineError(f"cannot determine OSM timestamp of {pbf}")
    return value


def read_bbox(pbf: Path) -> BBox:
    info = json.loads(run(["osmium", "fileinfo", "-j", str(pbf)], capture=True).stdout)
    boxes = info.get("header", {}).get("boxes") or []
    if not boxes:
        info = json.loads(run(["osmium", "fileinfo", "-e", "-j", str(pbf)], capture=True).stdout)
        boxes = [info.get("data", {}).get("bbox")] if info.get("data", {}).get("bbox") else []
    if not boxes:
        raise PipelineError(f"cannot determine bbox of {pbf}")
    xs = [b[0] for b in boxes] + [b[2] for b in boxes]
    ys = [b[1] for b in boxes] + [b[3] for b in boxes]
    return round_bbox((min(xs), min(ys), max(xs), max(ys)))


def round_bbox(bounds) -> BBox:
    # Round outward so the published bbox always covers the data.
    return (math.floor(bounds[0] * 1e6) / 1e6, math.floor(bounds[1] * 1e6) / 1e6,
            math.ceil(bounds[2] * 1e6) / 1e6, math.ceil(bounds[3] * 1e6) / 1e6)


def validate_bbox(values) -> BBox:
    if len(values) != 4:
        raise PipelineError(f"bbox needs 4 numbers, got {values}")
    min_lon, min_lat, max_lon, max_lat = (float(v) for v in values)
    if not (-180 <= min_lon < max_lon <= 180 and -90 <= min_lat < max_lat <= 90):
        raise PipelineError(f"bbox out of range or inverted: {values}")
    return (min_lon, min_lat, max_lon, max_lat)


def boundary_polygon(pbfs: list[Path], codes: list[str], work_dir: Path, *, buffer_km: float, fill_holes: bool):
    if not codes:
        raise PipelineError("clip.iso3166_2 is empty")
    parts = []
    for i, pbf in enumerate(pbfs):
        part = work_dir / f"boundaries-{i}.osm.pbf"
        run(["osmium", "tags-filter", "--overwrite", "-o", str(part), str(pbf)] + [f"r/ISO3166-2={c}" for c in codes])
        parts.append(part)
    filtered = parts[0] if len(parts) == 1 else merge(parts, work_dir / "boundaries.osm.pbf")
    exported = work_dir / "boundaries.geojsonseq"
    run(["osmium", "export", "--overwrite", "-f", "geojsonseq", "--geometry-types=polygon", "-o", str(exported), str(filtered)])
    features = [json.loads(line.lstrip("\x1e")) for line in exported.read_text().splitlines() if line.strip()]
    return polygon_from_features(features, codes, buffer_km=buffer_km, fill_holes=fill_holes)


def polygon_from_features(features: list[dict], codes: list[str], *, buffer_km: float, fill_holes: bool):
    from shapely import make_valid
    from shapely.geometry import MultiPolygon, Polygon, shape
    from shapely.ops import unary_union

    if not 0 <= buffer_km <= MAX_BUFFER_KM:
        raise PipelineError(f"clip.buffer_km must be between 0 and {MAX_BUFFER_KM}")
    found: dict[str, list] = {}
    for feature in features:
        props = feature.get("properties") or {}
        code = props.get("ISO3166-2")
        if code in codes and props.get("boundary") in ("administrative", None):
            found.setdefault(code, []).append(make_valid(shape(feature["geometry"])))
    missing = [c for c in codes if c not in found]
    if missing:
        raise PipelineError(f"no closed boundary polygon for {', '.join(missing)} in the source extract "
                            "(relation missing, or its ways cut by the extract edge: add the neighbouring extract "
                            "to source.extra_urls)")
    merged = unary_union([g for parts in found.values() for g in parts])
    polygons = [g for g in getattr(merged, "geoms", [merged]) if isinstance(g, Polygon)]
    if fill_holes:
        polygons = [Polygon(p.exterior) for p in polygons]
    merged = unary_union(polygons)
    if buffer_km > 0:
        merged = buffer_meters(merged, buffer_km * 1000.0)
    merged = simplify_meters(merged, SIMPLIFY_M)
    if merged.is_empty:
        raise PipelineError(f"clip polygon for {codes} is empty")
    return merged if isinstance(merged, MultiPolygon) else MultiPolygon([merged])


def _local_projection(geom):
    # Equirectangular around the centroid: under 0.5% distance error at state scale, enough for a clip buffer.
    lat0 = geom.centroid.y
    kx = 111_320.0 * math.cos(math.radians(lat0))
    ky = 110_574.0
    forward = lambda x, y, z=None: (x * kx, y * ky)
    inverse = lambda x, y, z=None: (x / kx, y / ky)
    return forward, inverse


def buffer_meters(geom, meters: float):
    from shapely.ops import transform
    forward, inverse = _local_projection(geom)
    return transform(inverse, transform(forward, geom).buffer(meters, quad_segs=8))


def simplify_meters(geom, meters: float):
    from shapely.ops import transform
    forward, inverse = _local_projection(geom)
    return transform(inverse, transform(forward, geom).simplify(meters, preserve_topology=True))


def write_clip_geojson(geom, path: Path) -> Path:
    from shapely.geometry import mapping
    doc = {"type": "FeatureCollection", "features": [{"type": "Feature", "properties": {}, "geometry": mapping(geom)}]}
    path.write_text(json.dumps(doc, separators=(",", ":")) + "\n")
    return path


def extract(source_pbf: Path, out_pbf: Path, *, polygon_path: Path | None = None, bbox: BBox | None = None,
            osm_timestamp: str) -> Path:
    cmd = ["osmium", "extract", "--overwrite", "--set-bounds", "--strategy", "smart",
           # Complete boundary relations let valhalla_build_admins assemble the country polygon (driving side).
           "-S", "types=multipolygon,boundary",
           f"--output-header=osmosis_replication_timestamp={osm_timestamp}", "-o", str(out_pbf)]
    if polygon_path is not None:
        cmd += ["--polygon", str(polygon_path)]
    elif bbox is not None:
        cmd += ["--bbox", ",".join(str(v) for v in bbox)]
    else:
        raise PipelineError("extract needs a polygon or a bbox")
    run(cmd + [str(source_pbf)])
    return out_pbf


def country_tags(sources: list[Path], country_code: str, work_dir: Path) -> dict[str, str]:
    import osmium

    filtered = work_dir / "country.osm.pbf"
    # -R skips the members: only the tags are needed, and Valhalla derives the drive side from name or name:en.
    run(["osmium", "tags-filter", "-R", "--overwrite", "-o", str(filtered), str(sources[0]),
         f"r/ISO3166-1={country_code}", f"r/ISO3166-1:alpha2={country_code}"])
    found: dict[str, str] = {}

    class Handler(osmium.SimpleHandler):
        def relation(self, rel):
            if not found and rel.tags.get("admin_level") == "2" and rel.tags.get("boundary") == "administrative":
                found.update({tag.k: tag.v for tag in rel.tags})

    Handler().apply_file(str(filtered))
    if not found:
        log(f"warning: no admin_level=2 relation for {country_code} in {sources[0].name}; "
            "the admin fallback carries only the ISO code, so Valhalla gives it right-hand traffic")
        found = {"name": country_code, "ISO3166-1": country_code}
    return {**found, "type": "boundary", "boundary": "administrative", "admin_level": "2"}


def country_area(region_pbf: Path, clip_area, country_code: str, work_dir: Path):
    from shapely import make_valid
    from shapely.geometry import MultiPolygon, Polygon, shape
    from shapely.ops import unary_union

    filtered = work_dir / "states.osm.pbf"
    exported = work_dir / "states.geojsonseq"
    run(["osmium", "tags-filter", "--overwrite", "-o", str(filtered), str(region_pbf), "r/admin_level=4"])
    run(["osmium", "export", "--overwrite", "-f", "geojsonseq", "--geometry-types=polygon", "-o", str(exported), str(filtered)])
    parts = [clip_area]
    for line in exported.read_text().splitlines():
        feature = json.loads(line.lstrip("\x1e")) if line.strip() else {}
        if str((feature.get("properties") or {}).get("ISO3166-2", "")).startswith(country_code + "-"):
            parts.append(make_valid(shape(feature["geometry"])))
    # Valhalla parents a state only if the country polygon ST_Covers all of it, so take whole states and pad 1 km.
    merged = unary_union(parts)
    merged = unary_union([Polygon(g.exterior) for g in getattr(merged, "geoms", [merged]) if isinstance(g, Polygon)])
    merged = simplify_meters(buffer_meters(merged, 1000.0), SIMPLIFY_M)
    return merged if isinstance(merged, MultiPolygon) else MultiPolygon([merged])


def write_admin_fallback(area, tags: dict[str, str], out_pbf: Path) -> Path:
    """Country polygon for valhalla_build_admins when the extract cuts the real country relation's ways."""
    from shapely.geometry import MultiPolygon

    polygons = area.geoms if isinstance(area, MultiPolygon) else [area]
    nodes, ways, members = [], [], []
    next_node = SYNTHETIC_ID_BASE
    for way_id, poly in enumerate(polygons, start=SYNTHETIC_ID_BASE):
        refs = []
        for lon, lat in list(poly.exterior.coords)[:-1]:
            nodes.append(f'<node id="{next_node}" version="1" lat="{lat:.7f}" lon="{lon:.7f}"/>')
            refs.append(next_node)
            next_node += 1
        nds = "".join(f'<nd ref="{r}"/>' for r in refs + refs[:1])
        ways.append(f'<way id="{way_id}" version="1">{nds}</way>')
        members.append(f'<member type="way" ref="{way_id}" role="outer"/>')
    tag_xml = "".join(f"<tag k={quoteattr(k)} v={quoteattr(v)}/>" for k, v in sorted(tags.items()))
    relation = f'<relation id="{SYNTHETIC_ID_BASE}" version="1">{"".join(members)}{tag_xml}</relation>'
    xml_path = out_pbf.with_name(out_pbf.name.removesuffix(".pbf"))
    xml_path.write_text('<?xml version="1.0" encoding="UTF-8"?>\n<osm version="0.6" generator="ridehud-region-builder">\n'
                        + "\n".join(nodes + ways + [relation]) + "\n</osm>\n")
    run(["osmium", "cat", "--overwrite", "-o", str(out_pbf), str(xml_path)])
    xml_path.unlink()
    log(f"admin fallback: {tags.get('name:en') or tags.get('name')} ({tags.get('ISO3166-1')}) -> {out_pbf}")
    return out_pbf


def extract_all(sources: list[Path], work_dir: Path, *, polygon_path: Path | None = None, bbox: BBox | None = None,
                osm_timestamp: str) -> Path:
    out = work_dir / "region.osm.pbf"
    if len(sources) == 1:
        return extract(sources[0], out, polygon_path=polygon_path, bbox=bbox, osm_timestamp=osm_timestamp)
    parts = [extract(s, work_dir / f"region-{i}.osm.pbf", polygon_path=polygon_path, bbox=bbox, osm_timestamp=osm_timestamp)
             for i, s in enumerate(sources)]
    merge(parts, out, osm_timestamp)
    for part in parts:
        part.unlink()
    return out


def merge(inputs: list[Path], out: Path, osm_timestamp: str | None = None) -> Path:
    # osmium merge writes an object that several inputs share (same id and version) only once.
    cmd = ["osmium", "merge", "--overwrite", "-o", str(out)]
    if osm_timestamp:
        cmd.append(f"--output-header=osmosis_replication_timestamp={osm_timestamp}")
    run(cmd + [str(p) for p in inputs])
    return out


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Fetch and clip one region's OSM extract (dev entry point).")
    parser.add_argument("--region", required=True)
    parser.add_argument("--regions-config", type=Path, default=Path("/opt/region-builder/config/regions.json"))
    parser.add_argument("--pbf", type=Path, action="append", help="local extract instead of the source urls; repeatable")
    parser.add_argument("--cache", type=Path, default=Path("/data/cache"))
    parser.add_argument("--work", type=Path, required=True)
    args = parser.parse_args(argv)
    regions = json.loads(args.regions_config.read_text())["regions"]
    region = next((r for r in regions if r["region_id"] == args.region), None)
    if region is None:
        raise SystemExit(f"unknown region {args.region}")
    result = prepare_source(region, cache_dir=args.cache, work_dir=args.work, pbf_override=args.pbf)
    print(json.dumps({"pbf": str(result.pbf), "bbox": result.bbox, "osm_timestamp": result.osm_timestamp,
                      "admin_fallback": str(result.admin_fallback) if result.admin_fallback else None,
                      "source": result.manifest_source()}, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
