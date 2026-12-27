"""Publish built RideHud regional packs and catalogs to Cloudflare R2 using rclone."""

from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import re
import secrets
import shlex
from pathlib import Path

from ridehud_region_builder import manifest
from ridehud_region_builder.common import PipelineError, log, require_tools, run, sha256_file

IMMUTABLE_CACHE_CONTROL = "public, max-age=31536000, immutable"
MUTABLE_CACHE_CONTROL = "public, max-age=300"
PROBE_PREFIX = "_ridehud-probe"
PROBE_FILENAME_RE = re.compile(r"([0-9]{8}T[0-9]{6}Z)(?:-[0-9a-f]{16})?\.txt")

CONTENT_TYPES = {
    ".pmtiles": "application/vnd.pmtiles",
    ".zst": "application/zstd",
    ".json": "application/json",
}


def _join_key(prefix: str, key: str) -> str:
    clean_prefix = prefix.strip("/")
    clean_key = key.lstrip("/")
    return f"{clean_prefix}/{clean_key}" if clean_prefix else clean_key


def _content_type(path: Path) -> str:
    content_type = CONTENT_TYPES.get(path.suffix.lower())
    if content_type is None:
        raise PipelineError(f"unsupported upload file extension for {path.name!r}")
    return content_type


def _r2_env() -> dict[str, str]:
    required = ("R2_ACCOUNT_ID", "R2_ACCESS_KEY_ID", "R2_SECRET_ACCESS_KEY")
    missing = [name for name in required if not os.environ.get(name, "").strip()]
    if missing:
        raise PipelineError(f"missing required R2 environment variables: {', '.join(missing)}")
    account_id = os.environ["R2_ACCOUNT_ID"].strip()
    return {
        "RCLONE_CONFIG_R2_TYPE": "s3",
        "RCLONE_CONFIG_R2_PROVIDER": "Cloudflare",
        "RCLONE_CONFIG_R2_ENDPOINT": f"https://{account_id}.r2.cloudflarestorage.com",
        "RCLONE_CONFIG_R2_ACCESS_KEY_ID": os.environ["R2_ACCESS_KEY_ID"].strip(),
        "RCLONE_CONFIG_R2_SECRET_ACCESS_KEY": os.environ["R2_SECRET_ACCESS_KEY"].strip(),
        # Scoped R2 tokens rarely allow CreateBucket/HeadBucket checks.
        "RCLONE_CONFIG_R2_NO_CHECK_BUCKET": "true",
        # R2 returns a version id on upload but answers rclone's follow-up HEAD ?versionId= with 501; sizes are checked by lsjson --stat instead
        "RCLONE_CONFIG_R2_NO_HEAD": "true",
    }


def _copy_cmd(local_path: Path, bucket: str, key: str, *, content_type: str, cache_control: str) -> list[str]:
    return [
        "rclone",
        "--config",
        "/dev/null",
        "copyto",
        "--s3-no-check-bucket",
        "--s3-chunk-size",
        "64M",
        "--s3-upload-concurrency",
        "8",
        "--retries",
        "5",
        "--low-level-retries",
        "10",
        "--header-upload",
        f"Content-Type: {content_type}",
        "--header-upload",
        f"Cache-Control: {cache_control}",
        str(local_path),
        f"r2:{bucket}/{key}",
    ]


def _verify_cmd(bucket: str, key: str) -> list[str]:
    return [
        "rclone",
        "--config",
        "/dev/null",
        "lsjson",
        "--stat",
        "--no-modtime",
        "--no-mimetype",
        f"r2:{bucket}/{key}",
    ]


def _upload_one(
    local_path: Path,
    *,
    bucket: str,
    key: str,
    cache_control: str,
    env: dict[str, str] | None,
    dry_run: bool,
) -> None:
    if not local_path.is_file():
        raise PipelineError(f"cannot publish missing file: {local_path}")
    content_type = _content_type(local_path)
    expected_size = local_path.stat().st_size
    copy_cmd = _copy_cmd(local_path, bucket, key, content_type=content_type, cache_control=cache_control)
    verify_cmd = _verify_cmd(bucket, key)

    if dry_run:
        log(f"[dry-run] key={key} size={expected_size} content_type={content_type} cache_control={cache_control!r}")
        log(f"[dry-run] env: RCLONE_CONFIG_R2_TYPE=s3 RCLONE_CONFIG_R2_PROVIDER=Cloudflare "
            f"RCLONE_CONFIG_R2_ENDPOINT=https://<R2_ACCOUNT_ID>.r2.cloudflarestorage.com "
            f"RCLONE_CONFIG_R2_ACCESS_KEY_ID=<REDACTED> RCLONE_CONFIG_R2_SECRET_ACCESS_KEY=<REDACTED>")
        log(f"[dry-run] $ {shlex.join(copy_cmd)}")
        log(f"[dry-run] $ {shlex.join(verify_cmd)}")
        return

    run(copy_cmd, env=env)
    result = run(verify_cmd, env=env, capture=True)
    try:
        remote_info = json.loads(result.stdout)
    except json.JSONDecodeError as exc:
        raise PipelineError(f"failed to parse rclone lsjson output for {key}: {exc}") from exc
    remote_size = remote_info.get("Size")
    if remote_size != expected_size:
        raise PipelineError(f"upload verification failed for {key}: remote size {remote_size} != local size {expected_size}")
    log(f"verified r2:{bucket}/{key} ({remote_size} bytes)")


def publish_pack(
    pack_dir: Path,
    *,
    region_id: str,
    build_id: str,
    bucket: str,
    prefix: str = "",
    dry_run: bool = False,
) -> list[str]:
    if not bucket.strip():
        raise PipelineError("bucket must not be empty")
    manifest_path = pack_dir / "manifest.json"
    if not manifest_path.is_file():
        raise PipelineError(f"pack manifest not found: {manifest_path}")

    doc = json.loads(manifest_path.read_text(encoding="utf-8"))
    manifest.validate_manifest(doc)
    if doc["region_id"] != region_id or doc["build_id"] != build_id:
        raise PipelineError(
            f"manifest identity {doc['region_id']}/{doc['build_id']} does not match requested {region_id}/{build_id}"
        )

    # Validate all local files before uploading so a partial pack is never published.
    upload_plan: list[tuple[Path, str, str]] = []
    for entry in doc["files"]:
        artifact = pack_dir / entry["filename"]
        if not artifact.is_file():
            raise PipelineError(f"missing artifact referenced by manifest: {artifact}")
        if artifact.stat().st_size != entry["compressed_bytes"]:
            raise PipelineError(
                f"artifact {artifact.name} size {artifact.stat().st_size} != manifest {entry['compressed_bytes']}"
            )
        if sha256_file(artifact) != entry["sha256"]:
            raise PipelineError(f"artifact {artifact.name} does not match its manifest sha256")
        upload_plan.append(
            (artifact, _join_key(prefix, f"packs/{region_id}/{build_id}/{entry['filename']}"), IMMUTABLE_CACHE_CONTROL)
        )

    # Upload manifest only after every binary artifact is verified, then move the mutable latest pointer last.
    upload_plan.append(
        (manifest_path, _join_key(prefix, f"packs/{region_id}/{build_id}/manifest.json"), IMMUTABLE_CACHE_CONTROL)
    )
    upload_plan.append((manifest_path, _join_key(prefix, f"packs/{region_id}/latest.json"), MUTABLE_CACHE_CONTROL))

    env: dict[str, str] | None = None
    if not dry_run:
        require_tools(["rclone"])
        env = _r2_env()

    keys: list[str] = []
    for local_path, key, cache_control in upload_plan:
        _upload_one(local_path, bucket=bucket, key=key, cache_control=cache_control, env=env, dry_run=dry_run)
        keys.append(key)
    return keys


def publish_catalog(catalog_path: Path, *, bucket: str, prefix: str = "", dry_run: bool = False) -> list[str]:
    if not bucket.strip():
        raise PipelineError("bucket must not be empty")
    if not catalog_path.is_file():
        raise PipelineError(f"catalog file not found: {catalog_path}")

    doc = json.loads(catalog_path.read_text(encoding="utf-8"))
    manifest.validate_catalog(doc)

    key = _join_key(prefix, "catalog/v1/catalog.json")
    env: dict[str, str] | None = None
    if not dry_run:
        require_tools(["rclone"])
        env = _r2_env()

    _upload_one(catalog_path, bucket=bucket, key=key, cache_control=MUTABLE_CACHE_CONTROL, env=env, dry_run=dry_run)
    return [key]


def fetch_catalog(dest: Path, *, bucket: str, prefix: str = "") -> bool:
    if not bucket.strip():
        raise PipelineError("bucket must not be empty")
    require_tools(["rclone"])
    env = _r2_env()
    key = _join_key(prefix, "catalog/v1/catalog.json")

    # On S3, lsjson --stat can report a missing object as an empty directory with exit code 0.
    parent, name = key.rsplit("/", 1)
    listing = run(["rclone", "--config", "/dev/null", "lsjson", "--files-only", "--max-depth", "1",
                   "--no-modtime", "--no-mimetype", f"r2:{bucket}/{parent}/"], env=env, capture=True, check=False)
    if listing.returncode in (3, 4):
        entries = []
    elif listing.returncode != 0:
        detail = (listing.stderr or "").strip()[-2000:]
        raise PipelineError(f"failed to check remote catalog r2:{bucket}/{key} (exit {listing.returncode}): {detail}")
    else:
        entries = json.loads(listing.stdout)
        if not isinstance(entries, list) or not all(isinstance(e, dict) and e.get("Name") for e in entries):
            raise PipelineError(f"invalid rclone listing for r2:{bucket}/{parent}")
    if not any(e["Name"] == name for e in entries):
        if dest.exists():
            raise PipelineError(f"remote catalog is absent but {dest} already exists")
        return False

    dest.parent.mkdir(parents=True, exist_ok=True)
    part = dest.with_name(dest.name + ".part")
    try:
        download_cmd = [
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
        ]
        run(download_cmd, env=env)
        try:
            doc = json.loads(part.read_text(encoding="utf-8"))
            manifest.validate_catalog(doc)
        except (json.JSONDecodeError, ValueError) as exc:
            raise PipelineError(f"downloaded catalog r2:{bucket}/{key} is invalid: {exc}") from exc
        part.replace(dest)
    finally:
        part.unlink(missing_ok=True)

    log(f"fetched published catalog r2:{bucket}/{key} -> {dest} ({len(doc['regions'])} regions)")
    return True


def _probe_cmd(*args: str) -> list[str]:
    # one retry only, so a wrong key fails in seconds with R2's own error instead of after minutes of backoff
    return ["rclone", "--config", "/dev/null", "--retries", "1", "--low-level-retries", "2", *args]


def _is_not_found(result) -> bool:
    # rclone 1.60 returns exit 1 with "doesn't exist" on deletefile for a missing S3 object; other commands return 3 or 4.
    stderr = (result.stderr or "").lower()
    if "accessdenied" in stderr or "access denied" in stderr:
        return False
    return result.returncode in (3, 4) or any(
        marker in stderr for marker in ("is a directory or doesn't exist", "object not found", "nosuchkey")
    )


def check_bucket(bucket: str, prefix: str = "", dry_run: bool = False) -> dict:
    if not bucket.strip():
        raise PipelineError("bucket must not be empty")
    now = dt.datetime.now(dt.timezone.utc)
    stamp = now.strftime("%Y%m%dT%H%M%SZ")
    probe_name = f"{stamp}-{secrets.token_hex(8)}.txt"
    probe_dir = _join_key(prefix, PROBE_PREFIX)
    key = f"{probe_dir}/{probe_name}"
    remote = f"r2:{bucket}/{key}"
    clean_prefix = prefix.strip("/")
    listing = f"r2:{bucket}/{clean_prefix}" if clean_prefix else f"r2:{bucket}"
    body = f"ridehud r2 probe {stamp}\n"
    plan = {
        "write": _probe_cmd("rcat", "--s3-no-check-bucket", remote),
        "stat": _probe_cmd("lsjson", "--stat", "--no-modtime", "--no-mimetype", remote),
        "read": _probe_cmd("cat", remote),
        "delete": _probe_cmd("deletefile", remote),
        "list": _probe_cmd("lsjson", "--max-depth", "1", "--no-modtime", "--no-mimetype", listing),
    }
    report: dict = {"bucket": bucket, "key": key, "dry_run": dry_run, "ok": True, "steps": {}}

    if dry_run:
        log("[dry-run] env: RCLONE_CONFIG_R2_TYPE=s3 RCLONE_CONFIG_R2_PROVIDER=Cloudflare "
            "RCLONE_CONFIG_R2_ENDPOINT=https://<R2_ACCOUNT_ID>.r2.cloudflarestorage.com "
            "RCLONE_CONFIG_R2_ACCESS_KEY_ID=<REDACTED> RCLONE_CONFIG_R2_SECRET_ACCESS_KEY=<REDACTED>")
        for name, cmd in plan.items():
            log(f"[dry-run] $ {shlex.join(cmd)}")
            report["steps"][name] = {"ok": None, "cmd": shlex.join(cmd)}
        return report

    require_tools(["rclone"])
    env = _r2_env()

    def step(name: str, judge) -> bool:
        result = run(plan[name], env=env, capture=True, check=False, input_text=body if name == "write" else None)
        if result.returncode == 0 or (name == "list" and result.returncode == 3):
            entry = judge(result.stdout if result.returncode == 0 else "[]")
        else:
            entry = {"ok": False, "error": f"exit {result.returncode}: {(result.stderr or '').strip()[-1000:]}"}
        report["steps"][name] = entry
        if entry["ok"] is False:
            report["ok"] = False
        return bool(entry["ok"])

    def judge_stat(out: str) -> dict:
        try:
            size = json.loads(out).get("Size")
        except (json.JSONDecodeError, AttributeError) as exc:
            return {"ok": False, "error": f"unreadable lsjson output: {exc}"}
        if size != len(body.encode()):
            return {"ok": False, "error": f"remote size {size} != {len(body.encode())} bytes written"}
        return {"ok": True, "bytes": size}

    def judge_read(out: str) -> dict:
        if out != body:
            return {"ok": False, "error": f"read back {len(out)} characters that differ from the probe"}
        return {"ok": True}

    all_listed_names: list[str] = []

    def judge_list(out: str) -> dict:
        try:
            names = sorted(e["Name"] + ("/" if e.get("IsDir") else "") for e in json.loads(out))
        except (json.JSONDecodeError, KeyError, TypeError) as exc:
            return {"ok": False, "error": f"unreadable lsjson output: {exc}"}
        all_listed_names[:] = names
        return {"ok": True, "prefix": clean_prefix, "entries": len(names), "names": names[:20]}

    def cleanup_probe_after_failed_write() -> None:
        # A write can fail after R2 already stored the object (such as rclone's versioned-HEAD 501); try deleting it and accept missing.
        result = run(plan["delete"], env=env, capture=True, check=False)
        if result.returncode == 0:
            report["steps"]["delete"] = {"ok": True, "cleaned_after_failed_write": True}
        elif _is_not_found(result):
            report["steps"]["delete"] = {"ok": None, "skipped": "probe not found after failed write"}
        else:
            report["steps"]["delete"] = {
                "ok": False,
                "error": f"exit {result.returncode}: {(result.stderr or '').strip()[-1000:]}",
            }
            report["ok"] = False

    def stale_probe(name: str) -> bool:
        match = PROBE_FILENAME_RE.fullmatch(name)
        if not match:
            return False
        try:
            created = dt.datetime.strptime(match[1], "%Y%m%dT%H%M%SZ").replace(tzinfo=dt.timezone.utc)
        except ValueError:
            return False
        # Older builders use bare timestamps. Give both generations time to finish reading back.
        return created < now - dt.timedelta(hours=1)

    def sweep_leftover_probes() -> None:
        deletion = report["steps"]["delete"]

        def fail(message: str) -> None:
            deletion.update(ok=False, error=message)
            report["ok"] = False

        probe_list = run(
            _probe_cmd("lsjson", "--files-only", "--max-depth", "1", "--no-modtime", "--no-mimetype", f"r2:{bucket}/{probe_dir}"),
            env=env,
            capture=True,
            check=False,
        )
        if probe_list.returncode == 3:
            return
        if probe_list.returncode != 0:
            return fail(f"failed to list leftover probes: exit {probe_list.returncode}: {(probe_list.stderr or '').strip()[-1000:]}")
        try:
            entries = json.loads(probe_list.stdout)
        except json.JSONDecodeError as exc:
            return fail(f"unreadable leftover probe listing: {exc}")
        if not isinstance(entries, list):
            return fail("expected a list of probe objects")
        leftovers = sorted(
            e["Name"] for e in entries
            if isinstance(e, dict) and not e.get("IsDir") and isinstance(e.get("Name"), str) and stale_probe(e["Name"])
        )
        for name in leftovers:
            res = run(_probe_cmd("deletefile", f"r2:{bucket}/{probe_dir}/{name}"), env=env, capture=True, check=False)
            if res.returncode == 0:
                deletion.setdefault("leftovers_deleted", []).append(f"{probe_dir}/{name}")
            elif not _is_not_found(res):
                return fail(f"failed to delete leftover probe {probe_dir}/{name}: exit {res.returncode}: {(res.stderr or '').strip()[-1000:]}")
        if "leftovers_deleted" in deletion:
            step("list", judge_list)

    if step("write", lambda out: {"ok": True, "bytes": len(body.encode())}):
        try:
            step("stat", judge_stat)
            step("read", judge_read)
        finally:
            # a probe left behind by a failed check would sit in the bucket for good
            step("delete", lambda out: {"ok": True})
    else:
        for name in ("stat", "read"):
            report["steps"][name] = {"ok": None, "skipped": "the write failed"}
        cleanup_probe_after_failed_write()
    # listing runs even after a failed write: a key that can list but not write is a read-only key
    if step("list", judge_list) and report["steps"]["delete"]["ok"] is True and f"{PROBE_PREFIX}/" in all_listed_names:
        sweep_leftover_probes()
    return report


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Publish a RideHud pack or catalog to Cloudflare R2 (dev entry point).")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p = sub.add_parser("pack", help="publish a built pack directory")
    p.add_argument("--pack", type=Path, required=True)
    p.add_argument("--bucket", default=os.environ.get("R2_BUCKET", ""))
    p.add_argument("--prefix", default=os.environ.get("R2_PREFIX", ""))
    p.add_argument("--dry-run", action="store_true")

    p = sub.add_parser("catalog", help="publish catalog.json")
    p.add_argument("--catalog", type=Path, required=True)
    p.add_argument("--bucket", default=os.environ.get("R2_BUCKET", ""))
    p.add_argument("--prefix", default=os.environ.get("R2_PREFIX", ""))
    p.add_argument("--dry-run", action="store_true")

    p = sub.add_parser("fetch-catalog", help="download published catalog.json from R2 if present")
    p.add_argument("--output", type=Path, required=True)
    p.add_argument("--bucket", default=os.environ.get("R2_BUCKET", ""))
    p.add_argument("--prefix", default=os.environ.get("R2_PREFIX", ""))

    args = parser.parse_args(argv)
    if args.cmd == "pack":
        doc = json.loads((args.pack / "manifest.json").read_text(encoding="utf-8"))
        keys = publish_pack(
            args.pack,
            region_id=doc["region_id"],
            build_id=doc["build_id"],
            bucket=args.bucket,
            prefix=args.prefix,
            dry_run=args.dry_run,
        )
        print("\n".join(keys))
    elif args.cmd == "catalog":
        keys = publish_catalog(args.catalog, bucket=args.bucket, prefix=args.prefix, dry_run=args.dry_run)
        print("\n".join(keys))
    else:
        found = fetch_catalog(args.output, bucket=args.bucket, prefix=args.prefix)
        print("FOUND" if found else "ABSENT")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
