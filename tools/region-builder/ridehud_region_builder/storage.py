"""Total R2 storage check, so a publish cannot push the Cloudflare account past its free allowance."""

from __future__ import annotations

import json
import math
import os
from pathlib import Path
from typing import Any

from ridehud_region_builder import publish
from ridehud_region_builder.common import PipelineError, require_tools, run


def _bucket_files(bucket: str, env: dict[str, str]) -> dict[str, int]:
    result = run(["rclone", "--config", "/dev/null", "lsjson", "-R", "--files-only", "--no-modtime", "--no-mimetype",
                  f"r2:{bucket}"], env=env, capture=True)
    try:
        files = {entry["Path"]: entry["Size"] for entry in json.loads(result.stdout)}
    except (json.JSONDecodeError, KeyError, TypeError) as exc:
        raise PipelineError(f"unreadable rclone listing for {bucket}: {exc}") from exc
    if not all(isinstance(size, int) and size >= 0 for size in files.values()):
        raise PipelineError(f"rclone reported an object without a usable size in {bucket}")
    return files


def check_storage(packs_root: Path, *, bucket: str, limit_gb: float, prefix: str = "",
                  also_bucket: str | None = None) -> dict[str, Any]:
    if not math.isfinite(limit_gb) or limit_gb <= 0:
        raise PipelineError("the storage limit must be a positive number of GB")
    if also_bucket == bucket:
        raise PipelineError("the other bucket must differ from the publish bucket")
    manifests = sorted(packs_root.glob("*/*/manifest.json"))
    if not manifests:
        raise PipelineError(f"no packs under {packs_root}")
    require_tools(["rclone"])
    env = publish._r2_env()
    target = _bucket_files(bucket, env)
    stored = {bucket: sum(target.values())}
    if also_bucket:
        # R2 bills the whole account, but each key reads only its own bucket.
        names = ("SOURCE_R2_ACCESS_KEY_ID", "SOURCE_R2_SECRET_ACCESS_KEY")
        key, secret = (os.environ.get(name, "").strip() for name in names)
        if not key or not secret:
            raise PipelineError(f"counting {also_bucket} needs {' and '.join(names)}")
        stored[also_bucket] = sum(_bucket_files(also_bucket, {**env, "RCLONE_CONFIG_R2_ACCESS_KEY_ID": key,
                                                              "RCLONE_CONFIG_R2_SECRET_ACCESS_KEY": secret}).values())
    files = [m.parent / name for m in manifests
             for name in ("manifest.json", *(entry["filename"] for entry in json.loads(m.read_text())["files"]))]
    # A re-run publishes builds that may be stored already, and an upload replaces its object instead of adding to it.
    new = sum(f.stat().st_size - target.get(publish._join_key(prefix, f"packs/{f.relative_to(packs_root).as_posix()}"), 0)
              for f in files)
    total = sum(stored.values()) + new
    return {"ok": total <= limit_gb * 1e9, "stored_bytes": stored, "new_bytes": new, "total_bytes": total,
            "limit_bytes": int(limit_gb * 1e9)}
