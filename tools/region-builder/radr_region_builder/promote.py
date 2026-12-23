"""Promote verified region packs from a source R2 bucket into an isolated staging bucket."""

from __future__ import annotations

import argparse
import contextlib
import datetime as dt
import json
import os
import re
import sys
from pathlib import Path
from typing import Any, Iterator

from radr_region_builder import manifest, publish
from radr_region_builder.common import PipelineError, log, require_tools, run, sha256_file

REGION_ID_RE = re.compile(r"^[a-z]{2}-[a-z0-9]+(-[a-z0-9]+)*$")
BUILD_ID_RE = re.compile(r"^[0-9]{8}T[0-9]{6}Z$")


def parse_region_specs(raw: str) -> list[tuple[str, str | None]]:
    """Parse comma-separated '<region_id>' or '<region_id>/<build_id>' entries."""
    specs: list[tuple[str, str | None]] = []
    seen: set[str] = set()
    for token in raw.split(","):
        item = token.strip()
        if not item:
            continue
        if "/" in item:
            parts = item.split("/")
            if len(parts) != 2:
                raise PipelineError(f"invalid region spec {item!r}: expected '<region_id>' or '<region_id>/<build_id>'")
            region_id, build_id = parts[0].strip(), parts[1].strip()
            if not BUILD_ID_RE.fullmatch(build_id):
                raise PipelineError(f"invalid build_id in region spec {item!r}: expected YYYYMMDDTHHMMSSZ")
        else:
            region_id, build_id = item, None
        if not REGION_ID_RE.fullmatch(region_id):
            raise PipelineError(f"invalid region_id {region_id!r}")
        if region_id in seen:
            raise PipelineError(f"duplicate region_id in regions list: {region_id!r}")
        seen.add(region_id)
        specs.append((region_id, build_id))
    if not specs:
        raise PipelineError("at least one region_id is required")
    return specs


def validate_buckets(
    *,
    source_bucket: str,
    source_prefix: str,
    target_bucket: str,
    target_prefix: str,
) -> tuple[str, str, str, str]:
    src_bucket = source_bucket.strip()
    dst_bucket = target_bucket.strip()
    src_prefix = source_prefix.strip().strip("/")
    dst_prefix = target_prefix.strip().strip("/")
    if not src_bucket or not dst_bucket:
        raise PipelineError("source_bucket and target_bucket must be non-empty")
    # This tool seeds isolated non-production buckets; production updates must come from region builds.
    if dst_bucket == "radr-packs":
        raise PipelineError("refusing to promote into production bucket 'radr-packs'")
    if src_bucket == dst_bucket and src_prefix == dst_prefix:
        raise PipelineError("source and target bucket/prefix must be different")
    if dst_bucket == "radr-packs-staging" and not dst_prefix:
        raise PipelineError("target_prefix must be set (for example 'staging') when targeting 'radr-packs-staging'")
    return src_bucket, src_prefix, dst_bucket, dst_prefix


@contextlib.contextmanager
def _scoped_r2_credentials(access_key_id: str, secret_access_key: str) -> Iterator[None]:
    """Temporarily bind R2 S3 credentials for a single bucket so source and target keys never mix."""
    prev_key = os.environ.get("R2_ACCESS_KEY_ID")
    prev_secret = os.environ.get("R2_SECRET_ACCESS_KEY")
    os.environ["R2_ACCESS_KEY_ID"] = access_key_id
    os.environ["R2_SECRET_ACCESS_KEY"] = secret_access_key
    try:
        yield
    finally:
        if prev_key is None:
            os.environ.pop("R2_ACCESS_KEY_ID", None)
        else:
            os.environ["R2_ACCESS_KEY_ID"] = prev_key
        if prev_secret is None:
            os.environ.pop("R2_SECRET_ACCESS_KEY", None)
        else:
            os.environ["R2_SECRET_ACCESS_KEY"] = prev_secret


def _require_env(name: str, fallback: str | None = None) -> str:
    value = os.environ.get(name, "").strip()
    if value:
        return value
    if fallback:
        alt = os.environ.get(fallback, "").strip()
        if alt:
            return alt
    raise PipelineError(f"missing required environment variable: {name}")


def _download_object(bucket: str, key: str, dest: Path, *, env: dict[str, str]) -> None:
    dest.parent.mkdir(parents=True, exist_ok=True)
    part = dest.with_name(dest.name + ".part")
    try:
        run(
            [
                "rclone",
                "--config",
                "/dev/null",
                "copyto",
                "--s3-no-check-bucket",
                "--retries",
                "5",
                "--low-level-retries",
                "10",
                f"r2:{bucket}/{key}",
                str(part),
            ],
            env=env,
        )
        part.replace(dest)
    finally:
        part.unlink(missing_ok=True)


def _resolve_builds(
    specs: list[tuple[str, str | None]],
    *,
    source_bucket: str,
    source_prefix: str,
    work_dir: Path,
) -> list[tuple[str, str]]:
    if all(build_id is not None for _, build_id in specs):
        return [(region_id, build_id) for region_id, build_id in specs if build_id is not None]

    catalog_path = work_dir / "source-catalog.json"
    found = publish.fetch_catalog(catalog_path, bucket=source_bucket, prefix=source_prefix)
    if not found:
        raise PipelineError(f"source catalog not found in {source_bucket}/{publish._join_key(source_prefix, 'catalog/v1/catalog.json')}")
    source_catalog = json.loads(catalog_path.read_text(encoding="utf-8"))
    by_region = {entry["region_id"]: entry["build_id"] for entry in source_catalog.get("regions", [])}

    resolved: list[tuple[str, str]] = []
    for region_id, build_id in specs:
        chosen = build_id or by_region.get(region_id)
        if not chosen:
            raise PipelineError(f"region {region_id!r} not found in source catalog of {source_bucket}")
        resolved.append((region_id, chosen))
    return resolved


def promote_regions(
    *,
    regions_raw: str,
    source_bucket: str,
    source_prefix: str,
    target_bucket: str,
    target_prefix: str,
    work_dir: Path,
    merge: bool = False,
    dry_run: bool = False,
) -> dict[str, Any]:
    specs = parse_region_specs(regions_raw)
    src_bucket, src_prefix, dst_bucket, dst_prefix = validate_buckets(
        source_bucket=source_bucket,
        source_prefix=source_prefix,
        target_bucket=target_bucket,
        target_prefix=target_prefix,
    )
    _require_env("R2_ACCOUNT_ID")
    src_key = _require_env("SOURCE_R2_ACCESS_KEY_ID")
    src_secret = _require_env("SOURCE_R2_SECRET_ACCESS_KEY")
    dst_key = _require_env("TARGET_R2_ACCESS_KEY_ID", fallback="R2_ACCESS_KEY_ID")
    dst_secret = _require_env("TARGET_R2_SECRET_ACCESS_KEY", fallback="R2_SECRET_ACCESS_KEY")

    work_dir.mkdir(parents=True, exist_ok=True)
    require_tools(["rclone"])

    with _scoped_r2_credentials(src_key, src_secret):
        resolved = _resolve_builds(specs, source_bucket=src_bucket, source_prefix=src_prefix, work_dir=work_dir)
        plan_items = [
            {
                "region_id": region_id,
                "build_id": build_id,
                "source_pack_prefix": publish._join_key(src_prefix, f"packs/{region_id}/{build_id}"),
                "target_pack_prefix": publish._join_key(dst_prefix, f"packs/{region_id}/{build_id}"),
            }
            for region_id, build_id in resolved
        ]
        if dry_run:
            return {
                "dry_run": True,
                "source_bucket": src_bucket,
                "source_prefix": src_prefix,
                "target_bucket": dst_bucket,
                "target_prefix": dst_prefix,
                "merge": merge,
                "catalog_key": publish._join_key(dst_prefix, "catalog/v1/catalog.json"),
                "packs": plan_items,
            }

        src_env = publish._r2_env()
        downloaded_packs: list[tuple[str, str, Path, dict[str, Any]]] = []
        for region_id, build_id in resolved:
            pack_dir = work_dir / "packs" / region_id / build_id
            manifest_key = publish._join_key(src_prefix, f"packs/{region_id}/{build_id}/manifest.json")
            manifest_path = pack_dir / "manifest.json"
            _download_object(src_bucket, manifest_key, manifest_path, env=src_env)
            doc = json.loads(manifest_path.read_text(encoding="utf-8"))
            manifest.validate_manifest(doc)
            if doc["region_id"] != region_id or doc["build_id"] != build_id:
                raise PipelineError(
                    f"source manifest identity {doc['region_id']}/{doc['build_id']} does not match {region_id}/{build_id}"
                )
            for entry in doc["files"]:
                filename = entry["filename"]
                obj_key = publish._join_key(src_prefix, f"packs/{region_id}/{build_id}/{filename}")
                local_file = pack_dir / filename
                _download_object(src_bucket, obj_key, local_file, env=src_env)
                if local_file.stat().st_size != entry["compressed_bytes"]:
                    raise PipelineError(
                        f"downloaded {region_id}/{filename} size {local_file.stat().st_size} != manifest {entry['compressed_bytes']}"
                    )
                if sha256_file(local_file) != entry["sha256"]:
                    raise PipelineError(f"downloaded {region_id}/{filename} failed sha256 verification")
            log(f"verified downloaded pack {region_id}/{build_id}")
            downloaded_packs.append((region_id, build_id, pack_dir, doc))

    with _scoped_r2_credentials(dst_key, dst_secret):
        generated_at = dt.datetime.now(dt.timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")
        fresh_catalog = manifest.build_catalog([doc for _, _, _, doc in downloaded_packs], generated_at=generated_at)
        if merge:
            existing_path = work_dir / "target-catalog.json"
            if publish.fetch_catalog(existing_path, bucket=dst_bucket, prefix=dst_prefix):
                existing_catalog = json.loads(existing_path.read_text(encoding="utf-8"))
                fresh_catalog = manifest.merge_catalog(existing_catalog, fresh_catalog, generated_at=generated_at)
        manifest.validate_catalog(fresh_catalog)
        target_catalog_path = work_dir / "staging-catalog.json"
        manifest.write_json(target_catalog_path, fresh_catalog)

        published_keys: list[str] = []
        for region_id, build_id, pack_dir, _ in downloaded_packs:
            published_keys.extend(
                publish.publish_pack(
                    pack_dir,
                    region_id=region_id,
                    build_id=build_id,
                    bucket=dst_bucket,
                    prefix=dst_prefix,
                )
            )
        published_keys.extend(
            publish.publish_catalog(
                target_catalog_path,
                bucket=dst_bucket,
                prefix=dst_prefix,
            )
        )

    return {
        "dry_run": False,
        "source_bucket": src_bucket,
        "source_prefix": src_prefix,
        "target_bucket": dst_bucket,
        "target_prefix": dst_prefix,
        "merge": merge,
        "catalog_regions": [
            {"region_id": r["region_id"], "build_id": r["build_id"], "download_bytes": r["download_bytes"]}
            for r in fresh_catalog["regions"]
        ],
        "published_keys": published_keys,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Promote verified region packs between R2 buckets.")
    parser.add_argument("--regions", required=True, help="Comma-separated region_id or region_id/build_id list.")
    parser.add_argument("--source-bucket", default="radr-packs")
    parser.add_argument("--source-prefix", default="")
    parser.add_argument("--target-bucket", default=os.environ.get("R2_BUCKET", "radr-packs-staging"))
    parser.add_argument("--target-prefix", default=os.environ.get("R2_PREFIX", "staging"))
    parser.add_argument("--work-dir", type=Path, required=True)
    parser.add_argument("--merge", action="store_true", help="Keep other existing target catalog regions.")
    parser.add_argument("--dry-run", action="store_true", help="Resolve source builds and print plan without uploading.")
    args = parser.parse_args(argv)

    try:
        summary = promote_regions(
            regions_raw=args.regions,
            source_bucket=args.source_bucket,
            source_prefix=args.source_prefix,
            target_bucket=args.target_bucket,
            target_prefix=args.target_prefix,
            work_dir=args.work_dir,
            merge=args.merge,
            dry_run=args.dry_run,
        )
    except (PipelineError, ValueError) as exc:
        log(f"error: {type(exc).__name__}: {exc}")
        return 1

    print(json.dumps(summary, indent=2, ensure_ascii=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
