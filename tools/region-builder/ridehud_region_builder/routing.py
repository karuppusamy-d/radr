"""Routing stage: Valhalla 3.9.3 tiles packed as an indexed tile extract, zstd-compressed for the pack."""

from __future__ import annotations

import argparse
import json
import shutil
import sqlite3
import sys
import tarfile
import time
from pathlib import Path
from typing import Any

from ridehud_region_builder.common import (
    PipelineError,
    VerificationError,
    human_bytes,
    log,
    require_tools,
    run,
    zstd_compress,
    zstd_decompress,
)

VALHALLA_VERSION = "3.9.3"
TAR_FILENAME = "valhalla_tiles.tar"
COSTINGS = ("motorcycle", "bicycle")
TILE_EXTRACT_PLACEHOLDER = "{pack_dir}/" + TAR_FILENAME
LEVEL_NAMES = {0: "highway", 1: "arterial", 2: "local"}

# Riders never use pedestrian-only ways, platforms or construction; driveways stay because riders start and end there.
INCLUDE_FLAGS: dict[str, bool] = {
    "include_driving": True,
    "include_bicycle": True,
    "include_pedestrian": False,
    "include_platforms": False,
    "include_construction": False,
    "include_driveways": True,
}
BUILD_FLAGS: dict[str, bool] = {"hierarchy": True, "shortcuts": True}

# Build inputs that must stay empty: no traffic, transit, elevation, landmarks or timezone polygons in the pack.
UNUSED_INPUTS = ("traffic_extract", "transit_dir", "transit_feeds_dir", "landmarks", "timezone")

# Threaded 3.9.3 builds segfaulted in 6 of 25 runs, mostly in the filter stage that dropping pedestrian ways enables.
# With filter single-threaded 1 of 66 runs crashed (in enhance), and 0 of 40 fully single-threaded runs did.
TILE_STAGES: tuple[tuple[str, str, bool], ...] = (
    ("initialize", "enhance", True),
    ("filter", "filter", False),
    ("transit", "cleanup", True),
)


def _flag(value: bool) -> str:
    return "True" if value else "False"


def build_config_args(work_dir: Path, *, threads: int, include_pedestrian: bool = False) -> list[str]:
    flags = {**INCLUDE_FLAGS, "include_pedestrian": include_pedestrian}
    # Valhalla logs to stdout by default, which would bury the CLI's stdout result.
    args = [
        "valhalla_build_config",
        "--logging-type", "std_err",
        "--logging-color", "False",
        "--mjolnir-tile-dir", str(work_dir / "tiles"),
        "--mjolnir-tile-extract", str(work_dir / TAR_FILENAME),
        "--mjolnir-admin", str(work_dir / "admin.sqlite"),
        "--mjolnir-concurrency", str(max(1, threads)),
        "--mjolnir-hierarchy", _flag(BUILD_FLAGS["hierarchy"]),
        "--mjolnir-shortcuts", _flag(BUILD_FLAGS["shortcuts"]),
        "--mjolnir-data-processing-use-admin-db", "True",
        "--additional-data-elevation", "",
    ]
    for key, value in flags.items():
        args += ["--mjolnir-" + key.replace("_", "-"), _flag(value)]
    for key in UNUSED_INPUTS:
        args += ["--mjolnir-" + key.replace("_", "-"), ""]
    return args


def valhalla_config(work_dir: Path, *, threads: int, include_pedestrian: bool = False) -> dict[str, Any]:
    result = run(build_config_args(work_dir, threads=threads, include_pedestrian=include_pedestrian), capture=True)
    config = json.loads(result.stdout)
    mjolnir = config["mjolnir"]
    expected = {**INCLUDE_FLAGS, "include_pedestrian": include_pedestrian, **BUILD_FLAGS}
    wrong = {k: mjolnir.get(k) for k, v in expected.items() if mjolnir.get(k) is not v}
    if wrong or mjolnir["data_processing"].get("use_admin_db") is not True:
        raise PipelineError(f"valhalla_build_config ignored settings: {wrong}")
    if config["additional_data"].get("elevation") or any(mjolnir.get(k) for k in UNUSED_INPUTS):
        raise PipelineError("valhalla config still points at elevation, traffic, transit, landmark or timezone inputs")
    return config


def runtime_config(tar_path: Path) -> dict[str, Any]:
    import valhalla

    config = valhalla.get_config(tile_extract=str(tar_path), tile_dir="")
    for key in ("admin", *UNUSED_INPUTS):
        config["mjolnir"][key] = ""
    config["additional_data"]["elevation"] = ""
    config["logging"]["type"] = ""
    return config


def config_hints() -> dict[str, Any]:
    # Admin polygons are baked into the tiles at build time, so the phone needs only the tar.
    return {
        "mjolnir": {
            "tile_extract": TILE_EXTRACT_PLACEHOLDER,
            "tile_dir": "",
            "traffic_extract": "",
            "admin": "",
            "timezone": "",
            "landmarks": "",
            **BUILD_FLAGS,
        },
        "placeholders": {"{pack_dir}": "directory holding the decompressed pack files on the device"},
    }


def tar_summary(tar_path: Path) -> dict[str, Any]:
    levels: dict[int, int] = {}
    has_index = False
    with tarfile.open(tar_path, "r") as tar:
        for member in tar.getmembers():
            if member.name == "index.bin":
                has_index = True
            elif member.name.endswith(".gph"):
                level = int(member.name.split("/", 1)[0])
                levels[level] = levels.get(level, 0) + 1
    return {
        "tile_count": sum(levels.values()),
        "tiles_per_level": {str(k): levels[k] for k in sorted(levels)},
        "hierarchy_levels": sorted(levels),
        "has_index": has_index,
    }


def admin_summary(admin_db: Path) -> list[dict[str, Any]]:
    if not admin_db.is_file():
        return []
    con = sqlite3.connect(f"file:{admin_db}?mode=ro", uri=True)
    try:
        rows = con.execute(
            "SELECT admin_level, iso_code, name, drive_on_right FROM admins ORDER BY admin_level, iso_code, name").fetchall()
    finally:
        con.close()
    return [{"admin_level": lvl, "iso_code": iso, "name": name, "drive_on_right": None if dor is None else bool(dor)}
            for lvl, iso, name, dor in rows]


def _timed(label: str, timings: dict[str, float], fn, *args, **kwargs):
    started = time.monotonic()
    result = fn(*args, **kwargs)
    timings[label] = round(time.monotonic() - started, 2)
    return result


def _has_country(admins: list[dict[str, Any]], country_code: str | None) -> bool:
    return any(a["admin_level"] == 2 and (country_code is None or (a["iso_code"] or "").upper() == country_code.upper())
               for a in admins)


def _build_admins(config_path: Path, inputs: list[Path], work_dir: Path) -> list[dict[str, Any]]:
    admin_db = work_dir / "admin.sqlite"
    admin_db.unlink(missing_ok=True)
    run(["valhalla_build_admins", "-c", config_path, *inputs])
    admins = admin_summary(admin_db)
    log("routing: admins " + (", ".join(f"L{a['admin_level']} {a['iso_code'] or a['name']} rhd={a['drive_on_right']}"
                                       for a in admins) or "none"))
    return admins


def _build_tiles(config_path: Path, pbf: Path, tiles_dir: Path, threads: int) -> None:
    for cap in (max(1, threads), 1):
        # build_extract packs every tile it finds, and earlier runs or a crashed attempt leave tiles and .bin files here.
        shutil.rmtree(tiles_dir, ignore_errors=True)
        for first, last, threaded in TILE_STAGES:
            jobs = cap if threaded else 1
            result = run(["valhalla_build_tiles", "-c", config_path, "-j", str(jobs), "-s", first, "-e", last, pbf],
                         check=False)
            if result.returncode:
                break
        else:
            return
        crashed = result.returncode < 0 or result.returncode >= 128
        if not crashed or cap == 1:
            raise PipelineError(f"valhalla_build_tiles stages {first}..{last} failed ({result.returncode})")
        log(f"routing: valhalla_build_tiles stages {first}..{last} died on signal ({result.returncode}), "
            "rebuilding single-threaded")


def build_routing(pbf: Path, out_path: Path, work_dir: Path, *, threads: int, country_code: str | None = None,
                  admin_fallback_pbf: Path | None = None, admin_pbfs: list[Path] | None = None,
                  include_pedestrian: bool = False) -> dict:
    require_tools(["valhalla_build_config", "valhalla_build_admins", "valhalla_build_tiles", "valhalla_build_extract"])
    if not pbf.is_file():
        raise PipelineError(f"input PBF not found: {pbf}")
    work_dir.mkdir(parents=True, exist_ok=True)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    tar_path = work_dir / TAR_FILENAME
    for stale in (tar_path, work_dir / "admin.sqlite"):
        stale.unlink(missing_ok=True)
    timings: dict[str, float] = {}

    config = valhalla_config(work_dir, threads=threads, include_pedestrian=include_pedestrian)
    config_path = work_dir / "valhalla.json"
    config_path.write_text(json.dumps(config, indent=2) + "\n")

    admin_inputs = [Path(p) for p in (admin_pbfs or [pbf])]
    admins = _timed("build_admins_s", timings, _build_admins, config_path, admin_inputs, work_dir)
    admin_source = "osm" if _has_country(admins, country_code) else "none"
    # Only when OSM lacks the country: a second level-2 polygon over a real one would make the state's parent ambiguous.
    if admin_source == "none" and admin_fallback_pbf is not None:
        log(f"routing: no level-2 admin for {country_code or 'the region'}, rebuilding admins with {admin_fallback_pbf}")
        admins = _timed("build_admins_fallback_s", timings, _build_admins, config_path,
                        [*admin_inputs, Path(admin_fallback_pbf)], work_dir)
        admin_source = "fallback" if _has_country(admins, country_code) else "none"
    if admin_source == "none":
        # Measured on 3.9.3: an edge outside every country polygon is built left-hand, whatever the real drive side.
        log("routing: WARNING no country polygon was built; Valhalla marks every edge left-hand and drops admin names")

    _timed("build_tiles_s", timings, _build_tiles, config_path, pbf, work_dir / "tiles", threads)
    _timed("build_extract_s", timings, run, ["valhalla_build_extract", "-c", config_path, "-O"])
    if not tar_path.is_file():
        raise PipelineError(f"valhalla_build_extract did not write {tar_path}")
    summary = tar_summary(tar_path)
    if summary["tile_count"] == 0:
        raise PipelineError("valhalla tile extract is empty: the PBF has no routable ways")
    tar_bytes = tar_path.stat().st_size

    _timed("compress_s", timings, zstd_compress, tar_path, out_path, threads=threads)
    log(f"routing: {summary['tile_count']} tiles, tar {human_bytes(tar_bytes)}, "
        f"zst {human_bytes(out_path.stat().st_size)}, timings {timings}")

    return {
        "format": "valhalla-tile-extract",
        "valhalla_version": VALHALLA_VERSION,
        "tar_filename": TAR_FILENAME,
        **summary,
        "hierarchy_level_names": [LEVEL_NAMES.get(level, str(level)) for level in summary["hierarchy_levels"]],
        "include": {**INCLUDE_FLAGS, "include_pedestrian": include_pedestrian},
        "hierarchy": BUILD_FLAGS["hierarchy"],
        "shortcuts": BUILD_FLAGS["shortcuts"],
        "admin_db": True,
        "admin_source": admin_source,
        "timezones": False,
        "elevation": False,
        "traffic": False,
        "transit": False,
        "landmarks": False,
        "admins": [{k: a[k] for k in ("admin_level", "iso_code", "drive_on_right")} for a in admins if a["admin_level"] == 2],
        "costing_models": list(COSTINGS),
        "config_hints": config_hints(),
        "build_timings_s": timings,
    }


def _candidate_pairs(summary_tar: Path) -> list[tuple[list[float], list[float]]]:
    # Without a sample route, route across the densest local tiles, where roads are certain to exist.
    sizes: list[tuple[int, int]] = []
    with tarfile.open(summary_tar, "r") as tar:
        for member in tar.getmembers():
            if member.name.startswith("2/") and member.name.endswith(".gph"):
                sizes.append((member.size, int(member.name[2:-4].replace("/", ""))))
    sizes.sort(reverse=True)
    centers = []
    for _, tile_id in sizes[:3]:
        per_row = int(360 / 0.25)
        row, col = divmod(tile_id, per_row)
        centers.append([col * 0.25 - 180 + 0.125, row * 0.25 - 90 + 0.125])
    pairs = [(centers[0], centers[1])] if len(centers) > 1 else []
    for lon, lat in centers:
        pairs.append(([lon - 0.03, lat - 0.02], [lon + 0.03, lat + 0.02]))
        pairs.append(([lon - 0.01, lat + 0.01], [lon + 0.01, lat - 0.01]))
    return pairs


def _route(actor, costing: str, start: list[float], end: list[float]) -> dict[str, Any]:
    request = {
        "locations": [{"lon": start[0], "lat": start[1]}, {"lon": end[0], "lat": end[1]}],
        "costing": costing,
        "directions_options": {"units": "kilometers", "language": "en-US"},
    }
    return actor.route(request)


def _edge_attributes(actor, costing: str, shape: str) -> tuple[dict[str, int], list[str]]:
    # The admins list stays empty unless node.admin_index is requested too.
    response = actor.trace_attributes({
        "encoded_polyline": shape,
        "shape_match": "edge_walk",
        "costing": costing,
        "filters": {"attributes": ["edge.drive_on_right", "node.admin_index", "admin.country_code", "admin.state_code"],
                    "action": "include"},
    })
    sides = {"right": 0, "left": 0}
    for edge in response.get("edges", []):
        sides["right" if edge.get("drive_on_right", True) else "left"] += 1
    admins = {"/".join(filter(None, (a.get("country_code"), a.get("state_code")))) or "none"
              for a in response.get("admins") or []}
    return sides, sorted(admins)


def _route_evidence(actor, costing: str, start: list[float], end: list[float]) -> dict[str, Any]:
    response = _route(actor, costing, start, end)
    trip = response["trip"]
    legs = trip.get("legs") or []
    maneuvers = [m for leg in legs for m in leg.get("maneuvers", [])]
    summary = trip.get("summary", {})
    named = [m for m in maneuvers if m.get("street_names")]
    roundabouts = [m for m in maneuvers if m.get("roundabout_exit_count") or m.get("type") in (26, 27)]
    sides, admins = _edge_attributes(actor, costing, legs[0]["shape"]) if legs else ({}, [])
    return {
        "length_km": round(float(summary.get("length", 0.0)), 3),
        "time_s": round(float(summary.get("time", 0.0)), 1),
        "maneuvers": len(maneuvers),
        "named_maneuvers": len(named),
        "roundabout_maneuvers": len(roundabouts),
        "instructions": [m.get("instruction", "") for m in maneuvers[:6]],
        "roundabout_instructions": [m.get("instruction", "") for m in roundabouts[:2]],
        "drive_sides": sides,
        "admins": admins,
    }


def verify_routing(path: Path, work_dir: Path, *, sample_route: dict | None = None) -> dict:
    import valhalla

    if not path.is_file():
        raise VerificationError(f"routing file missing: {path}")
    work_dir.mkdir(parents=True, exist_ok=True)
    tar_path = work_dir / TAR_FILENAME
    zstd_decompress(path, tar_path)
    summary = tar_summary(tar_path)
    if summary["tile_count"] == 0:
        raise VerificationError("tile extract holds no graph tiles")
    if not summary["has_index"]:
        raise VerificationError("tile extract has no index.bin, so the phone would have to scan the whole tar")

    actor = valhalla.Actor(runtime_config(tar_path))
    expect_right = (sample_route or {}).get("expect_drive_on_right")
    if sample_route and sample_route.get("from") and sample_route.get("to"):
        pairs = [(list(sample_route["from"]), list(sample_route["to"]))]
    else:
        pairs = _candidate_pairs(tar_path)

    errors: list[str] = []
    for start, end in pairs:
        evidence: dict[str, Any] = {}
        try:
            for costing in COSTINGS:
                evidence[costing] = _route_evidence(actor, costing, start, end)
        except Exception as exc:  # noqa: BLE001 - Valhalla raises plain RuntimeError for "no route"
            errors.append(f"{start}->{end}: {exc}")
            continue
        if all(e["length_km"] > 0 and e["maneuvers"] >= 2 for e in evidence.values()):
            break
        errors.append(f"{start}->{end}: empty route {evidence}")
    else:
        raise VerificationError("no sample route could be computed: " + "; ".join(errors[-3:]))

    for costing, e in evidence.items():
        if e["named_maneuvers"] == 0:
            raise VerificationError(f"{costing} route has no street names in its maneuvers: {e['instructions']}")
        sides = e["drive_sides"]
        if expect_right is not None:
            wrong = sides.get("left" if expect_right else "right", 0)
            if wrong or not sum(sides.values()):
                raise VerificationError(
                    f"{costing} route drive side {sides} does not match expect_drive_on_right={expect_right}")
    return {"route": {"from": start, "to": end}, **{k: summary[k] for k in ("tile_count", "hierarchy_levels")},
            "tar_bytes": tar_path.stat().st_size, "costings": evidence}


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Build or verify the Valhalla routing file of a RideHud pack.")
    parser.add_argument("--pbf", type=Path, help="input .osm.pbf (omit with --verify-only)")
    parser.add_argument("--out", type=Path, required=True, help="output valhalla_tiles.tar.zst")
    parser.add_argument("--work", type=Path, required=True, help="scratch directory")
    parser.add_argument("--threads", type=int, default=4)
    parser.add_argument("--country-code", help="ISO 3166-1 alpha-2 code the admins must contain, for example IN")
    parser.add_argument("--admin-fallback-pbf", type=Path, help="synthetic country PBF used only when OSM lacks it")
    parser.add_argument("--admin-pbf", type=Path, action="append", help="PBF(s) for valhalla_build_admins")
    parser.add_argument("--include-pedestrian", action="store_true", help="comparison builds only")
    parser.add_argument("--verify-only", action="store_true")
    parser.add_argument("--from", dest="start", help="lon,lat")
    parser.add_argument("--to", dest="end", help="lon,lat")
    parser.add_argument("--expect-drive-on-right", choices=("true", "false"))
    args = parser.parse_args(argv)

    if not args.verify_only:
        if args.pbf is None:
            parser.error("--pbf is required unless --verify-only")
        content = build_routing(args.pbf, args.out, args.work / "build", threads=args.threads,
                                country_code=args.country_code, admin_fallback_pbf=args.admin_fallback_pbf,
                                admin_pbfs=args.admin_pbf, include_pedestrian=args.include_pedestrian)
        print(json.dumps(content, indent=2))
    sample = None
    if args.start and args.end:
        sample = {"from": [float(v) for v in args.start.split(",")], "to": [float(v) for v in args.end.split(",")],
                  "expect_drive_on_right": None if args.expect_drive_on_right is None
                  else args.expect_drive_on_right == "true"}
    evidence = verify_routing(args.out, args.work / "verify", sample_route=sample)
    print(json.dumps(evidence, indent=2, ensure_ascii=True))
    return 0


if __name__ == "__main__":
    sys.exit(main())
