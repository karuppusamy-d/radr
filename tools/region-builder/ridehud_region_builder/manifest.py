"""Manifest, catalog, and region configuration builders and validators."""

from __future__ import annotations

import argparse
import copy
import datetime as dt
import functools
import json
import os
import tempfile
from pathlib import Path
from typing import Any, Sequence

from jsonschema import Draft202012Validator

from ridehud_region_builder.common import sha256_file

SCHEMA_VERSION = 1
ROLE_ORDER = ("map", "routing", "search")
DEFAULT_ATTRIBUTION = "(c) OpenStreetMap contributors, ODbL 1.0; Protomaps (BSD-3-Clause); Natural Earth (Public Domain)"
SCHEMAS_DIR = Path(__file__).resolve().parent.parent / "schemas"


@functools.lru_cache(maxsize=4)
def _validator(schema_filename: str) -> Draft202012Validator:
    schema_path = SCHEMAS_DIR / schema_filename
    schema = json.loads(schema_path.read_text(encoding="ascii"))
    Draft202012Validator.check_schema(schema)
    return Draft202012Validator(schema)


def _validate_schema(doc: Any, schema_filename: str, label: str) -> None:
    validator = _validator(schema_filename)
    errors = sorted(validator.iter_errors(doc), key=lambda err: list(err.absolute_path))
    if errors:
        err = errors[0]
        location = ".".join(str(part) for part in err.absolute_path) or "<root>"
        raise ValueError(f"{label} failed schema validation at {location}: {err.message}")


def _check_bbox(bbox: Sequence[float], label: str) -> None:
    if len(bbox) != 4:
        raise ValueError(f"{label}: bbox must have 4 numbers, got {len(bbox)}")
    min_lon, min_lat, max_lon, max_lat = (float(v) for v in bbox)
    if not (-180.0 <= min_lon <= 180.0 and -180.0 <= max_lon <= 180.0):
        raise ValueError(f"{label}: bbox longitude out of [-180, 180]: {list(bbox)}")
    if not (-90.0 <= min_lat <= 90.0 and -90.0 <= max_lat <= 90.0):
        raise ValueError(f"{label}: bbox latitude out of [-90, 90]: {list(bbox)}")
    if not (min_lon < max_lon and min_lat < max_lat):
        raise ValueError(f"{label}: bbox min must be strictly less than max: {list(bbox)}")


def _check_country_prefixes(region_id: str, country_code: str, subdivision_codes: Sequence[str] | None, label: str) -> None:
    expected_prefix = f"{country_code.lower()}-"
    if not region_id.startswith(expected_prefix):
        raise ValueError(f"{label}: region_id {region_id!r} must start with {expected_prefix!r}")
    for code in subdivision_codes or ():
        if not code.startswith(f"{country_code}-"):
            raise ValueError(f"{label}: subdivision code {code!r} does not match country_code {country_code!r}")


def file_entry(path: Path, *, role: str, content: dict[str, Any], uncompressed_path: Path | None = None) -> dict[str, Any]:
    if role not in ROLE_ORDER:
        raise ValueError(f"unsupported file role {role!r}; expected one of {ROLE_ORDER}")
    if not path.is_file():
        raise FileNotFoundError(f"pack artifact does not exist: {path}")

    compressed_bytes = path.stat().st_size
    digest = sha256_file(path)
    is_zstd = path.name.endswith(".zst") or uncompressed_path is not None

    entry: dict[str, Any] = {
        "filename": path.name,
        "role": role,
        "sha256": digest,
        "compressed_bytes": compressed_bytes,
    }
    if is_zstd:
        if uncompressed_path is None:
            raise ValueError(f"zstd artifact {path.name!r} requires uncompressed_path")
        if not uncompressed_path.is_file():
            raise FileNotFoundError(f"uncompressed artifact does not exist: {uncompressed_path}")
        entry["uncompressed_bytes"] = uncompressed_path.stat().st_size
        entry["compression"] = "zstd"
        entry["uncompressed_sha256"] = sha256_file(uncompressed_path)
    else:
        entry["uncompressed_bytes"] = compressed_bytes
        entry["compression"] = "none"

    entry["content"] = dict(content)
    return entry


def build_manifest(
    *,
    region: dict[str, Any],
    build_id: str,
    build_date: str,
    osm_timestamp: str,
    bbox: list[float],
    files: list[dict[str, Any]],
    builder: dict[str, Any],
    source: dict[str, Any],
) -> dict[str, Any]:
    if len(bbox) != 4:
        raise ValueError(f"bbox must have 4 numbers, got {bbox!r}")
    rounded_bbox = [round(float(v), 6) for v in bbox]

    # Order files deterministically as map, routing, search regardless of caller order.
    role_rank = {role: idx for idx, role in enumerate(ROLE_ORDER)}
    ordered_files = sorted(files, key=lambda item: role_rank.get(item.get("role", ""), len(ROLE_ORDER)))

    doc: dict[str, Any] = {
        "schema_version": SCHEMA_VERSION,
        "region_id": region["region_id"],
        "display_name": region["display_name"],
        "country_code": region["country_code"],
    }
    if region.get("subdivision_codes"):
        doc["subdivision_codes"] = list(region["subdivision_codes"])
    doc.update(
        {
            "build_id": build_id,
            "build_date": build_date,
            "bbox": rounded_bbox,
            "osm_timestamp": osm_timestamp,
            "attribution": region.get("attribution") or DEFAULT_ATTRIBUTION,
        }
    )
    if region.get("min_app_version_code") is not None:
        doc["min_app_version_code"] = int(region["min_app_version_code"])
    doc["source"] = dict(source)
    doc["builder"] = dict(builder)
    doc["files"] = ordered_files
    return doc


def validate_manifest(doc: dict[str, Any]) -> None:
    _validate_schema(doc, "manifest.schema.json", "manifest")
    label = f"manifest {doc['region_id']}"
    _check_bbox(doc["bbox"], label)
    _check_country_prefixes(doc["region_id"], doc["country_code"], doc.get("subdivision_codes"), label)

    filenames: set[str] = set()
    roles: list[str] = []
    for entry in doc["files"]:
        filename = entry["filename"]
        if filename in filenames:
            raise ValueError(f"{label}: duplicate filename {filename!r} in files")
        filenames.add(filename)
        roles.append(entry["role"])
        if entry["compression"] == "none":
            if entry["compressed_bytes"] != entry["uncompressed_bytes"]:
                raise ValueError(
                    f"{label}: uncompressed file {filename!r} must have equal compressed_bytes and uncompressed_bytes"
                )
            if "uncompressed_sha256" in entry and entry["uncompressed_sha256"] != entry["sha256"]:
                raise ValueError(f"{label}: uncompressed file {filename!r} has mismatched uncompressed_sha256")

    if len(set(roles)) != len(ROLE_ORDER) or set(roles) != set(ROLE_ORDER):
        raise ValueError(f"{label}: files must contain exactly one entry for each role {list(ROLE_ORDER)}, got {roles}")


def build_catalog(manifests: list[dict[str, Any]], *, generated_at: str) -> dict[str, Any]:
    newest: dict[str, dict[str, Any]] = {}
    for manifest_doc in manifests:
        validate_manifest(manifest_doc)
        region_id = manifest_doc["region_id"]
        current = newest.get(region_id)
        if current is None or manifest_doc["build_id"] > current["build_id"]:
            newest[region_id] = manifest_doc

    entries: list[dict[str, Any]] = []
    for region_id in sorted(newest):
        m = newest[region_id]
        download_bytes = sum(int(f["compressed_bytes"]) for f in m["files"])
        install_bytes = sum(int(f["uncompressed_bytes"]) for f in m["files"])
        entries.append(
            {
                "region_id": region_id,
                "display_name": m["display_name"],
                "country_code": m["country_code"],
                "subdivision_codes": list(m.get("subdivision_codes") or []),
                "bbox": [round(float(v), 6) for v in m["bbox"]],
                "build_id": m["build_id"],
                "build_date": m["build_date"],
                "osm_timestamp": m["osm_timestamp"],
                "manifest_key": f"packs/{region_id}/{m['build_id']}/manifest.json",
                "download_bytes": download_bytes,
                "install_bytes": install_bytes,
                "tier": "free",
            }
        )

    return {
        "schema_version": SCHEMA_VERSION,
        "generated_at": generated_at,
        "regions": entries,
    }


def merge_catalog(existing: dict[str, Any], fresh: dict[str, Any], *, generated_at: str) -> dict[str, Any]:
    validate_catalog(existing)
    validate_catalog(fresh)

    merged: dict[str, dict[str, Any]] = {
        entry["region_id"]: copy.deepcopy(entry) for entry in existing["regions"]
    }
    for entry in fresh["regions"]:
        region_id = entry["region_id"]
        current = merged.get(region_id)
        # Never let an older rebuild downgrade a newer published build in the catalog.
        if current is None or entry["build_id"] >= current["build_id"]:
            merged[region_id] = copy.deepcopy(entry)

    result = {
        "schema_version": SCHEMA_VERSION,
        "generated_at": generated_at,
        "regions": [merged[rid] for rid in sorted(merged)],
    }
    validate_catalog(result)
    return result


def validate_catalog(doc: dict[str, Any]) -> None:
    _validate_schema(doc, "catalog.schema.json", "catalog")
    seen_ids: set[str] = set()
    for entry in doc["regions"]:
        region_id = entry["region_id"]
        if region_id in seen_ids:
            raise ValueError(f"catalog: duplicate region_id {region_id!r}")
        seen_ids.add(region_id)
        label = f"catalog {region_id}"
        _check_bbox(entry["bbox"], label)
        _check_country_prefixes(region_id, entry["country_code"], entry.get("subdivision_codes"), label)
        expected_key = f"packs/{region_id}/{entry['build_id']}/manifest.json"
        if entry["manifest_key"] != expected_key:
            raise ValueError(f"{label}: manifest_key {entry['manifest_key']!r} must be {expected_key!r}")


def load_regions(path: Path) -> dict[str, Any]:
    doc = json.loads(path.read_text(encoding="utf-8"))
    _validate_schema(doc, "regions.schema.json", f"regions config ({path})")
    seen_ids: set[str] = set()
    for region in doc["regions"]:
        region_id = region["region_id"]
        if region_id in seen_ids:
            raise ValueError(f"regions config: duplicate region_id {region_id!r}")
        seen_ids.add(region_id)
        label = f"regions config {region_id}"
        _check_country_prefixes(region_id, region["country_code"], region.get("subdivision_codes"), label)
        clip = region.get("clip") or {}
        if "bbox" in clip:
            _check_bbox(clip["bbox"], label)
    return doc


def write_json(path: Path, doc: dict[str, Any]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    payload = json.dumps(doc, indent=2, ensure_ascii=True, sort_keys=False) + "\n"
    tmp_path: Path | None = None
    try:
        with tempfile.NamedTemporaryFile(
            mode="w",
            encoding="ascii",
            dir=path.parent,
            prefix=f".{path.name}.",
            suffix=".tmp",
            delete=False,
        ) as fh:
            tmp_path = Path(fh.name)
            fh.write(payload)
            fh.flush()
            os.fsync(fh.fileno())
        # NamedTemporaryFile creates the file 0600; the manifest and catalog are public documents.
        os.chmod(tmp_path, 0o644)
        os.replace(tmp_path, path)
        tmp_path = None
    finally:
        if tmp_path is not None and tmp_path.exists():
            tmp_path.unlink(missing_ok=True)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Validate or build RideHud manifests, catalogs, and region configs.")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p = sub.add_parser("validate-manifest", help="validate a manifest.json file")
    p.add_argument("path", type=Path)

    p = sub.add_parser("validate-catalog", help="validate a catalog.json file")
    p.add_argument("path", type=Path)

    p = sub.add_parser("validate-regions", help="validate a regions.json config file")
    p.add_argument("path", type=Path)

    p = sub.add_parser("build-catalog", help="build catalog.json from manifest files")
    p.add_argument("--manifests", type=Path, nargs="+", required=True)
    p.add_argument("--output", type=Path, required=True)

    args = parser.parse_args(argv)
    if args.cmd == "validate-manifest":
        validate_manifest(json.loads(args.path.read_text(encoding="utf-8")))
        print(f"OK: {args.path}")
    elif args.cmd == "validate-catalog":
        validate_catalog(json.loads(args.path.read_text(encoding="utf-8")))
        print(f"OK: {args.path}")
    elif args.cmd == "validate-regions":
        doc = load_regions(args.path)
        print(f"OK: {args.path} ({len(doc['regions'])} regions)")
    elif args.cmd == "build-catalog":
        manifests = [json.loads(p.read_text(encoding="utf-8")) for p in args.manifests]
        now = dt.datetime.now(dt.timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")
        catalog = build_catalog(manifests, generated_at=now)
        validate_catalog(catalog)
        write_json(args.output, catalog)
        print(f"OK: wrote {args.output} ({len(catalog['regions'])} regions)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
