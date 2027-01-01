"""Orchestrator: build, verify, catalog and publish RideHud regional packs."""

from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import re
import shutil
import sys
import time
from pathlib import Path

from ridehud_region_builder import PIPELINE_VERSION
from ridehud_region_builder.common import PipelineError, VerificationError, human_bytes, log, run, sha256_file, zstd_decompress

DEFAULT_CONFIG = Path(__file__).resolve().parent.parent / "config" / "regions.json"
PACK_FILES = (("map.pmtiles", "map"), ("valhalla_tiles.tar.zst", "routing"), ("places.sqlite.zst", "search"))
BUILD_ID_FORMAT = "%Y%m%dT%H%M%SZ"


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    if not getattr(args, "func", None):
        parser.print_help()
        return 0
    try:
        return args.func(args)
    except Exception as exc:
        # jsonschema errors are not ValueErrors; report them like any other bad input instead of a traceback.
        if isinstance(exc, (PipelineError, ValueError)) or type(exc).__module__.startswith("jsonschema"):
            log(f"error: {type(exc).__name__}: {exc}")
            return 1
        raise


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="ridehud_region_builder", description=__doc__)
    sub = parser.add_subparsers()

    p = sub.add_parser("build", help="build one region's pack")
    p.add_argument("--region", required=True)
    p.add_argument("--regions-config", type=Path, default=DEFAULT_CONFIG)
    p.add_argument("--pbf", type=Path, action="append",
                   help="local .osm.pbf to use instead of downloading source.url; repeat to stand in for source.extra_urls")
    p.add_argument("--out", type=Path, default=Path("/data/out"))
    p.add_argument("--cache", type=Path, default=Path("/data/cache"))
    p.add_argument("--work", type=Path, default=Path("/data/work"))
    p.add_argument("--threads", type=int, default=int(os.environ.get("RIDEHUD_THREADS") or os.cpu_count() or 4))
    p.add_argument("--java-heap", default=os.environ.get("RIDEHUD_JAVA_HEAP") or "4g")
    p.add_argument("--build-id", help="override the UTC build id (YYYYMMDDTHHMMSSZ)")
    p.add_argument("--keep-work", action="store_true", help="keep intermediate files for debugging")
    p.add_argument("--cached-extracts", action="store_true",
                   help="use the extracts from fetch-extracts without contacting their server")
    p.set_defaults(func=cmd_build)

    p = sub.add_parser("verify", help="re-verify a built pack against its manifest")
    p.add_argument("--pack", type=Path, required=True)
    p.add_argument("--regions-config", type=Path, default=DEFAULT_CONFIG)
    p.add_argument("--work", type=Path, default=Path("/data/work"))
    p.set_defaults(func=cmd_verify)

    p = sub.add_parser("catalog", help="write catalog.json from the newest pack of each region")
    p.add_argument("--out", type=Path, default=Path("/data/out"))
    p.add_argument("--output", type=Path)
    p.add_argument("--pack", type=Path, action="append", help="include only these completed packs (repeatable)")
    p.add_argument("--merge", type=Path, help="published catalog.json whose regions are kept unless rebuilt here")
    p.set_defaults(func=cmd_catalog)

    p = sub.add_parser("fetch-catalog", help="download the currently published catalog.json from R2, if any")
    p.add_argument("--output", type=Path, required=True)
    p.add_argument("--bucket", default=os.environ.get("R2_BUCKET"))
    p.add_argument("--prefix", default=os.environ.get("R2_PREFIX", ""))
    p.set_defaults(func=cmd_fetch_catalog)

    for name, func in (("publish", cmd_publish), ("publish-catalog", cmd_publish_catalog)):
        p = sub.add_parser(name, help=f"{name} to Cloudflare R2")
        if name == "publish":
            p.add_argument("--pack", type=Path, required=True)
        else:
            p.add_argument("--catalog", type=Path, required=True)
        p.add_argument("--bucket", default=os.environ.get("R2_BUCKET"))
        p.add_argument("--prefix", default=os.environ.get("R2_PREFIX", ""))
        p.add_argument("--dry-run", action="store_true")
        p.set_defaults(func=func)

    p = sub.add_parser("check-r2", help="write, stat, read and delete a probe object in R2, then list the prefix")
    p.add_argument("--bucket", default=os.environ.get("R2_BUCKET"))
    p.add_argument("--prefix", default=os.environ.get("R2_PREFIX", ""))
    p.add_argument("--dry-run", action="store_true")
    p.set_defaults(func=cmd_check_r2)

    p = sub.add_parser("fetch-sources", help="download the global map sources every region build shares")
    p.add_argument("--cache", type=Path, default=Path("/data/cache"))
    p.add_argument("--java-heap", default=os.environ.get("RIDEHUD_JAVA_HEAP") or "4g")
    p.set_defaults(func=cmd_fetch_sources)

    p = sub.add_parser("fetch-extracts", help="download each OSM extract the given regions need, once")
    p.add_argument("--regions", required=True, help="comma-separated region ids")
    p.add_argument("--regions-config", type=Path, default=DEFAULT_CONFIG)
    p.add_argument("--cache", type=Path, default=Path("/data/cache"))
    p.set_defaults(func=cmd_fetch_extracts)

    p = sub.add_parser("check-storage", help="fail if publishing these packs would pass a total R2 storage limit")
    p.add_argument("--out", type=Path, required=True, help="folder of <region_id>/<build_id> packs to publish")
    p.add_argument("--limit-gb", type=float, required=True, help="limit in decimal GB for all counted buckets")
    p.add_argument("--bucket", default=os.environ.get("R2_BUCKET"))
    p.add_argument("--prefix", default=os.environ.get("R2_PREFIX", ""))
    p.add_argument("--also-bucket", help="also count this bucket, read with the SOURCE_R2_* key")
    p.set_defaults(func=cmd_check_storage)

    p = sub.add_parser("list-regions", help="list regions in the catalog config")
    p.add_argument("--regions-config", type=Path, default=DEFAULT_CONFIG)
    p.add_argument("--enabled-only", action="store_true")
    p.add_argument("--format", choices=("ids", "json"), default="ids")
    p.set_defaults(func=cmd_list_regions)
    return parser


def find_region(config_path: Path, region_id: str) -> dict:
    from ridehud_region_builder import manifest
    regions = manifest.load_regions(config_path)["regions"]
    for region in regions:
        if region["region_id"] == region_id:
            return region
    raise PipelineError(f"region {region_id} is not in {config_path}")


def builder_versions() -> dict:
    valhalla = run(["valhalla_service", "--version"], capture=True, check=False).stdout.strip().split()
    return {
        "pipeline_version": PIPELINE_VERSION,
        "git_commit": os.environ.get("RIDEHUD_GIT_COMMIT", "unknown"),
        "protomaps_commit": os.environ.get("RIDEHUD_PROTOMAPS_COMMIT", "unknown"),
        "protomaps_tiles_version": os.environ.get("RIDEHUD_PROTOMAPS_TILES_VERSION", "unknown"),
        "planetiler_version": os.environ.get("RIDEHUD_PLANETILER_VERSION", "unknown"),
        "valhalla_version": valhalla[-1] if valhalla else "unknown",
        "pmtiles_version": os.environ.get("RIDEHUD_PMTILES_VERSION", "unknown"),
    }


class StageTimer:
    def __init__(self) -> None:
        self.seconds: dict[str, float] = {}

    def run(self, name: str, fn, *args, **kwargs):
        log(f"== stage {name}")
        started = time.monotonic()
        try:
            return fn(*args, **kwargs)
        finally:
            self.seconds[name] = round(time.monotonic() - started, 1)
            log(f"== stage {name} finished in {self.seconds[name]:.0f}s")


def cmd_build(args: argparse.Namespace) -> int:
    region = find_region(args.regions_config, args.region)
    from ridehud_region_builder import manifest, maptiles, places, routing, source

    started = dt.datetime.now(dt.timezone.utc).replace(microsecond=0)
    build_id = started.strftime(BUILD_ID_FORMAT) if args.build_id is None else args.build_id
    if not re.fullmatch(r"[0-9]{8}T[0-9]{6}Z", build_id):
        raise PipelineError("--build-id must have the form YYYYMMDDTHHMMSSZ")
    build_date = started.isoformat().replace("+00:00", "Z")
    work = args.work / region["region_id"] / build_id
    pack = args.out / region["region_id"] / build_id
    if pack.exists():
        raise PipelineError(f"pack directory already exists: {pack}")
    work.mkdir(parents=True, exist_ok=True)
    staging = work / "pack"
    staging.mkdir(exist_ok=True)
    timer = StageTimer()

    src = timer.run("source", source.prepare_source, region, cache_dir=args.cache, work_dir=work / "source",
                    pbf_override=args.pbf, refresh=not args.cached_extracts)
    contents = {
        "map": timer.run("map", maptiles.build_map, src.pbf, staging / "map.pmtiles", work / "map", args.cache,
                         bbox=src.bbox, clip_geojson=src.clip_geojson, threads=args.threads, java_heap=args.java_heap),
        "routing": timer.run("routing", routing.build_routing, src.pbf, staging / "valhalla_tiles.tar.zst",
                             work / "routing", threads=args.threads, country_code=region["country_code"],
                             admin_fallback_pbf=src.admin_fallback),
        "search": timer.run("search", places.build_places, src.pbf, staging / "places.sqlite.zst", work / "search",
                            region_id=region["region_id"], osm_timestamp=src.osm_timestamp, build_id=build_id,
                            clip_geojson=src.clip_geojson),
    }

    evidence = timer.run("verify", verify_artifacts, staging, region, work / "verify")
    files = timer.run("hash", file_entries, staging, contents, work / "unpacked")
    doc = manifest.build_manifest(region=region, build_id=build_id, build_date=build_date,
                                  osm_timestamp=src.osm_timestamp, bbox=list(src.bbox), files=files,
                                  builder=builder_versions(), source=src.manifest_source())
    manifest.validate_manifest(doc)
    manifest.write_json(staging / "manifest.json", doc)

    report = {"region_id": region["region_id"], "build_id": build_id, "stage_seconds": timer.seconds,
              "evidence": evidence, "files": {f["filename"]: f["compressed_bytes"] for f in files}}
    (staging / "build-report.json").write_text(json.dumps(report, indent=2, ensure_ascii=True, default=str) + "\n")

    # Publish the pack directory in one rename so a half-built pack never sits in the output tree.
    pack.parent.mkdir(parents=True, exist_ok=True)
    staging.rename(pack)
    if not args.keep_work:
        shutil.rmtree(work, ignore_errors=True)
    summarize(doc, timer.seconds)
    print(pack)
    return 0


def verify_artifacts(pack_dir: Path, region: dict, work: Path) -> dict:
    from ridehud_region_builder import maptiles, places, routing

    verify = region.get("verify") or {}
    work.mkdir(parents=True, exist_ok=True)
    try:
        return {
            "map": maptiles.verify_map(pack_dir / "map.pmtiles"),
            "routing": routing.verify_routing(pack_dir / "valhalla_tiles.tar.zst", work / "routing",
                                              sample_route=verify.get("route")),
            "search": places.verify_places(pack_dir / "places.sqlite.zst", work / "search",
                                           queries=verify.get("search")),
        }
    finally:
        shutil.rmtree(work, ignore_errors=True)


def file_entries(pack_dir: Path, contents: dict, unpack_dir: Path) -> list[dict]:
    from ridehud_region_builder import manifest

    unpack_dir.mkdir(parents=True, exist_ok=True)
    entries = []
    try:
        for filename, role in PACK_FILES:
            path = pack_dir / filename
            if not path.is_file():
                raise PipelineError(f"stage {role} did not produce {path}")
            unpacked = None
            if filename.endswith(".zst"):
                unpacked = unpack_dir / filename[: -len(".zst")]
                zstd_decompress(path, unpacked)
            entries.append(manifest.file_entry(path, role=role, content=contents[role], uncompressed_path=unpacked))
            if unpacked is not None:
                unpacked.unlink()
    finally:
        shutil.rmtree(unpack_dir, ignore_errors=True)
    return entries


def summarize(doc: dict, seconds: dict[str, float]) -> None:
    log(f"pack {doc['region_id']}/{doc['build_id']} (osm {doc['osm_timestamp']})")
    for entry in doc["files"]:
        log(f"  {entry['filename']:<24} download {human_bytes(entry['compressed_bytes']):>10}  "
            f"installed {human_bytes(entry['uncompressed_bytes']):>10}")
    total_dl = sum(e["compressed_bytes"] for e in doc["files"])
    total_in = sum(e["uncompressed_bytes"] for e in doc["files"])
    log(f"  total download {human_bytes(total_dl)}, installed {human_bytes(total_in)}; stage seconds {seconds}")


def cmd_verify(args: argparse.Namespace) -> int:
    from ridehud_region_builder import manifest

    doc = json.loads((args.pack / "manifest.json").read_text())
    manifest.validate_manifest(doc)
    for entry in doc["files"]:
        path = args.pack / entry["filename"]
        if path.stat().st_size != entry["compressed_bytes"] or sha256_file(path) != entry["sha256"]:
            raise VerificationError(f"{entry['filename']} does not match its manifest entry")
    region = find_region(args.regions_config, doc["region_id"])
    evidence = verify_artifacts(args.pack, region, args.work / doc["region_id"] / f"verify-{doc['build_id']}")
    print(json.dumps(evidence, indent=2, ensure_ascii=True, default=str))
    return 0


def latest_manifests(out_root: Path) -> list[dict]:
    newest: dict[str, dict] = {}
    for path in sorted(out_root.glob("*/*/manifest.json")):
        doc = json.loads(path.read_text())
        current = newest.get(doc["region_id"])
        if current is None or doc["build_id"] > current["build_id"]:
            newest[doc["region_id"]] = doc
    return [newest[k] for k in sorted(newest)]


def cmd_catalog(args: argparse.Namespace) -> int:
    from ridehud_region_builder import manifest

    if args.pack:
        manifests = [json.loads((pack / "manifest.json").read_text()) for pack in args.pack]
    else:
        manifests = latest_manifests(args.out)
    if not manifests:
        raise PipelineError(f"no packs under {args.out}")
    generated_at = dt.datetime.now(dt.timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")
    doc = manifest.build_catalog(manifests, generated_at=generated_at)
    if args.merge is not None and args.merge.is_file():
        # A partial rebuild must not drop the regions it did not rebuild from the published catalog.
        doc = manifest.merge_catalog(json.loads(args.merge.read_text()), doc, generated_at=generated_at)
    manifest.validate_catalog(doc)
    output = args.output or args.out / "catalog.json"
    manifest.write_json(output, doc)
    log(f"catalog with {len(doc['regions'])} regions written to {output}")
    print(output)
    return 0


def cmd_publish(args: argparse.Namespace) -> int:
    from ridehud_region_builder import manifest, publish

    if not args.bucket:
        raise PipelineError("no bucket: pass --bucket or set R2_BUCKET")
    doc = json.loads((args.pack / "manifest.json").read_text())
    manifest.validate_manifest(doc)
    keys = publish.publish_pack(args.pack, region_id=doc["region_id"], build_id=doc["build_id"], bucket=args.bucket,
                                prefix=args.prefix, dry_run=args.dry_run)
    print("\n".join(keys))
    return 0


def cmd_publish_catalog(args: argparse.Namespace) -> int:
    from ridehud_region_builder import manifest, publish

    if not args.bucket:
        raise PipelineError("no bucket: pass --bucket or set R2_BUCKET")
    manifest.validate_catalog(json.loads(args.catalog.read_text()))
    keys = publish.publish_catalog(args.catalog, bucket=args.bucket, prefix=args.prefix, dry_run=args.dry_run)
    print("\n".join(keys))
    return 0


def cmd_fetch_catalog(args: argparse.Namespace) -> int:
    from ridehud_region_builder import publish

    if not args.bucket:
        raise PipelineError("no bucket: pass --bucket or set R2_BUCKET")
    found = publish.fetch_catalog(args.output, bucket=args.bucket, prefix=args.prefix)
    log(f"published catalog {'saved to ' + str(args.output) if found else 'not found; starting a new one'}")
    return 0


def cmd_check_r2(args: argparse.Namespace) -> int:
    from ridehud_region_builder import publish

    if not args.bucket:
        raise PipelineError("no bucket: pass --bucket or set R2_BUCKET")
    report = publish.check_bucket(args.bucket, prefix=args.prefix, dry_run=args.dry_run)
    print(json.dumps(report, indent=2, ensure_ascii=True))
    log(f"R2 check of {args.bucket}: {'dry run' if args.dry_run else 'passed' if report['ok'] else 'FAILED'}")
    return 0 if report["ok"] else 1


def cmd_fetch_sources(args: argparse.Namespace) -> int:
    from ridehud_region_builder import maptiles

    print(maptiles.fetch_sources(args.cache, java_heap=args.java_heap))
    return 0


def cmd_fetch_extracts(args: argparse.Namespace) -> int:
    from ridehud_region_builder import source

    specs = [find_region(args.regions_config, rid.strip())["source"] for rid in args.regions.split(",") if rid.strip()]
    if not specs:
        raise PipelineError("no regions given")
    for url in dict.fromkeys(url for spec in specs for url in (spec["url"], *spec.get("extra_urls", []))):
        # Every build of the run waits for this one download, so ride out about five minutes of refused connections.
        print(source.download_pbf(url, args.cache / "pbf", retries=30))
    return 0


def cmd_check_storage(args: argparse.Namespace) -> int:
    from ridehud_region_builder import storage

    if not args.bucket:
        raise PipelineError("no bucket: pass --bucket or set R2_BUCKET")
    report = storage.check_storage(args.out, bucket=args.bucket, prefix=args.prefix, also_bucket=args.also_bucket,
                                   limit_gb=args.limit_gb)
    print(json.dumps(report, indent=2, ensure_ascii=True))
    if not report["ok"]:
        raise PipelineError(f"publishing would store {report['total_bytes'] / 1e9:.2f} GB, over the "
                            f"{args.limit_gb:g} GB limit; delete unreferenced old builds first")
    return 0


def cmd_list_regions(args: argparse.Namespace) -> int:
    from ridehud_region_builder import manifest

    regions = manifest.load_regions(args.regions_config)["regions"]
    if args.enabled_only:
        regions = [r for r in regions if r.get("enabled", True)]
    if args.format == "json":
        print(json.dumps(regions, indent=2, ensure_ascii=True))
    else:
        print("\n".join(r["region_id"] for r in regions))
    return 0


if __name__ == "__main__":
    sys.exit(main())
